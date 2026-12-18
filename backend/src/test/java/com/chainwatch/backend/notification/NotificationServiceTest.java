package com.chainwatch.backend.notification;

import static org.assertj.core.api.Assertions.assertThat;

import com.chainwatch.backend.common.metrics.ChainWatchMetrics;
import com.chainwatch.backend.notification.channel.NotificationChannel;
import com.chainwatch.backend.notification.domain.NotificationHistory;
import com.chainwatch.backend.notification.domain.NotificationMessage;
import com.chainwatch.backend.notification.repository.NotificationHistoryRepository;
import com.chainwatch.backend.notification.service.NotificationDeduplicator;
import com.chainwatch.backend.notification.service.NotificationHistoryRecorder;
import com.chainwatch.backend.notification.service.NotificationService;
import com.chainwatch.backend.ops.service.OperationalSettingsService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.mockito.Mockito;

class NotificationServiceTest {

    private static class RecordingChannel implements NotificationChannel {
        private final String name;
        private final boolean configured;
        private final boolean failing;
        final List<NotificationMessage> sent = new ArrayList<>();

        RecordingChannel(String name, boolean configured, boolean failing) {
            this.name = name;
            this.configured = configured;
            this.failing = failing;
        }

        @Override
        public String name() {
            return name;
        }

        @Override
        public boolean isConfigured() {
            return configured;
        }

        @Override
        public void send(NotificationMessage message) {
            if (failing) {
                throw new IllegalStateException("simulated channel failure");
            }
            sent.add(message);
        }
    }

    private static class RecordingDeduplicator implements NotificationDeduplicator {
        final Set<String> sentKeys = new HashSet<>();

        @Override
        public boolean isDuplicate(String key) {
            return sentKeys.contains(key);
        }

        @Override
        public void markSent(String key) {
            sentKeys.add(key);
        }

        @Override
        public boolean tryClaim(String key) {
            return sentKeys.add(key);
        }

        @Override
        public void release(String key) {
            sentKeys.remove(key);
        }
    }

    private static NotificationMessage message(long eventId, int riskScore) {
        return new NotificationMessage(
                eventId, "LARGE_TRANSFER", "HIGH", riskScore,
                "고액 이체 탐지", "0xabc", "0xdef", Instant.now());
    }

    private static OperationalSettingsService settings(boolean enabled, int minRiskScore) {
        OperationalSettingsService settings = Mockito.mock(OperationalSettingsService.class);
        Mockito.when(settings.current()).thenReturn(new OperationalSettingsService.Snapshot(
                false, enabled, minRiskScore, "https://slack", "https://discord", null, null));
        return settings;
    }

    private final List<NotificationHistory> savedHistory = new ArrayList<>();

    private NotificationService service(
            OperationalSettingsService operationalSettings,
            NotificationDeduplicator deduplicator,
            List<NotificationChannel> channels
    ) {
        NotificationHistoryRepository historyRepository = Mockito.mock(NotificationHistoryRepository.class);
        Mockito.when(historyRepository.save(ArgumentMatchers.any(NotificationHistory.class)))
                .thenAnswer(invocation -> {
                    NotificationHistory history = invocation.getArgument(0);
                    savedHistory.add(history);
                    return history;
                });
        return new NotificationService(
                deduplicator,
                channels,
                new NotificationHistoryRecorder(historyRepository),
                new ChainWatchMetrics(new SimpleMeterRegistry()),
                operationalSettings
        );
    }

    @Test
    void sendsToAllConfiguredChannels() {
        RecordingChannel slack = new RecordingChannel("slack", true, false);
        RecordingChannel discord = new RecordingChannel("discord", true, false);
        NotificationService service =
                service(settings(true, 70), new RecordingDeduplicator(), List.of(slack, discord));

        service.notify(message(1, 90));

        assertThat(slack.sent).hasSize(1);
        assertThat(discord.sent).hasSize(1);
    }

    @Test
    void skipsWhenDisabled() {
        RecordingChannel slack = new RecordingChannel("slack", true, false);
        NotificationService service =
                service(settings(false, 70), new RecordingDeduplicator(), List.of(slack));

        service.notify(message(1, 90));

        assertThat(slack.sent).isEmpty();
    }

    @Test
    void skipsBelowRiskThreshold() {
        RecordingChannel slack = new RecordingChannel("slack", true, false);
        NotificationService service =
                service(settings(true, 70), new RecordingDeduplicator(), List.of(slack));

        service.notify(message(1, 69));

        assertThat(slack.sent).isEmpty();
    }

    @Test
    void suppressesDuplicateNotifications() {
        RecordingChannel slack = new RecordingChannel("slack", true, false);
        NotificationService service =
                service(settings(true, 70), new RecordingDeduplicator(), List.of(slack));

        service.notify(message(1, 90));
        service.notify(message(1, 90));

        assertThat(slack.sent).hasSize(1);
    }

    @Test
    void skipsUnconfiguredChannels() {
        RecordingChannel unconfigured = new RecordingChannel("slack", false, false);
        NotificationService service =
                service(settings(true, 70), new RecordingDeduplicator(), List.of(unconfigured));

        service.notify(message(1, 90));

        assertThat(unconfigured.sent).isEmpty();
    }

    @Test
    void channelFailureDoesNotBlockOtherChannels() {
        RecordingChannel failing = new RecordingChannel("slack", true, true);
        RecordingChannel healthy = new RecordingChannel("discord", true, false);
        RecordingDeduplicator deduplicator = new RecordingDeduplicator();
        NotificationService service =
                service(settings(true, 70), deduplicator, List.of(failing, healthy));

        service.notify(message(1, 90));

        assertThat(healthy.sent).hasSize(1);
        assertThat(deduplicator.sentKeys).contains("event:1");
    }

    @Test
    void recordsHistoryForSuccessAndFailure() {
        RecordingChannel failing = new RecordingChannel("slack", true, true);
        RecordingChannel healthy = new RecordingChannel("discord", true, false);
        NotificationService service =
                service(settings(true, 70), new RecordingDeduplicator(), List.of(failing, healthy));

        service.notify(message(1, 90));

        assertThat(savedHistory).hasSize(2);
        assertThat(savedHistory).anySatisfy(history -> {
            assertThat(history.getChannel()).isEqualTo("slack");
            assertThat(history.getSuccess()).isFalse();
            assertThat(history.getErrorMessage()).contains("simulated channel failure");
        });
        assertThat(savedHistory).anySatisfy(history -> {
            assertThat(history.getChannel()).isEqualTo("discord");
            assertThat(history.getSuccess()).isTrue();
            assertThat(history.getErrorMessage()).isNull();
        });
    }

    @Test
    void doesNotMarkSentWhenEveryChannelFails() {
        RecordingChannel failing = new RecordingChannel("slack", true, true);
        RecordingDeduplicator deduplicator = new RecordingDeduplicator();
        NotificationService service =
                service(settings(true, 70), deduplicator, List.of(failing));

        service.notify(message(1, 90));

        assertThat(deduplicator.sentKeys).isEmpty();
    }

    @Test
    void failureDescriptionNeverCarriesTheWebhookUrl() {
        String url = "https://hooks.example.test/services/team/channel/secret-path";
        var timeout = new org.springframework.web.client.ResourceAccessException(
                "I/O error on POST request for \"" + url + "\": Read timed out");
        var rejected = org.springframework.web.client.HttpClientErrorException.create(
                org.springframework.http.HttpStatus.NOT_FOUND, "Not Found", null,
                ("no_team " + url).getBytes(java.nio.charset.StandardCharsets.UTF_8), null);

        assertThat(NotificationService.describeFailure(timeout))
                .doesNotContain("secret-path").contains("Read timed out");
        assertThat(NotificationService.describeFailure(rejected)).isEqualTo("HTTP 404");
    }
}
