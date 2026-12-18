package com.chainwatch.backend.ops.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.chainwatch.backend.audit.service.AuditLogService;
import com.chainwatch.backend.collector.config.CollectorProperties;
import com.chainwatch.backend.notification.config.NotificationProperties;
import com.chainwatch.backend.ops.domain.OperationalSettings;
import com.chainwatch.backend.ops.repository.OperationalSettingsRepository;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/**
 * 운영 설정 변경 규칙. 웹훅 주소는 서버가 직접 요청을 보내는 대상이라 허용된 서비스의 HTTPS 주소만 받는다.
 * 저장소를 mock으로 두어 공유 테스트 DB의 단일 설정 행을 건드리지 않는다.
 * 주소 값은 실제 웹훅처럼 보이지 않는 경로를 쓴다.
 */
class OperationalSettingsServiceTest {

    private static final String SLACK_URL = "https://hooks.slack.com/fixture/slack-path";
    private static final String DISCORD_URL = "https://discord.com/fixture/discord-path";

    private final OperationalSettingsRepository repository = mock(OperationalSettingsRepository.class);
    private final AuditLogService audit = mock(AuditLogService.class);
    private OperationalSettingsService service;

    @BeforeEach
    void setUp() {
        CollectorProperties collectorDefaults = new CollectorProperties(
                null, null, true, 0, 0, 0, 0, 0, null, null, null, 0);
        NotificationProperties notificationDefaults = new NotificationProperties(false, 70, 30, "memory", "", "");
        service = new OperationalSettingsService(repository, collectorDefaults, notificationDefaults, audit);
        when(repository.findById(OperationalSettings.SINGLETON_ID)).thenReturn(Optional.empty());
    }

    private static OperationalSettingsService.Update slack(String url) {
        return new OperationalSettingsService.Update(null, null, null, url, null);
    }

    private static OperationalSettingsService.Update discord(String url) {
        return new OperationalSettingsService.Update(null, null, null, null, url);
    }

    private void assertRejected(OperationalSettingsService.Update update) {
        assertThatThrownBy(() -> service.update(update, "ops-admin"))
                .as("update %s", update)
                .isInstanceOf(IllegalArgumentException.class);
        verify(repository, never()).save(any(OperationalSettings.class));
        verify(audit, never()).record(anyString(), anyString(), anyString(), anyString());
    }

    @Test
    void fallsBackToYmlDefaultsWhenNothingIsStored() {
        OperationalSettingsService.Snapshot current = service.current();

        assertThat(current.collectorEnabled()).isTrue();
        assertThat(current.notificationEnabled()).isFalse();
        assertThat(current.minRiskScore()).isEqualTo(70);
        assertThat(current.updatedBy()).isNull();
    }

    @Test
    void acceptsHttpsWebhooksOnAllowedHostsAndStoresThemTrimmed() {
        OperationalSettingsService.Snapshot saved = service.update(
                new OperationalSettingsService.Update(false, true, 80, "  " + SLACK_URL + "  ", DISCORD_URL),
                "ops-admin");

        assertThat(saved.slackWebhookUrl()).isEqualTo(SLACK_URL);
        assertThat(saved.discordWebhookUrl()).isEqualTo(DISCORD_URL);
        assertThat(saved.collectorEnabled()).isFalse();
        assertThat(saved.notificationEnabled()).isTrue();
        assertThat(saved.minRiskScore()).isEqualTo(80);
        assertThat(saved.updatedBy()).isEqualTo("ops-admin");
        ArgumentCaptor<OperationalSettings> entity = ArgumentCaptor.forClass(OperationalSettings.class);
        verify(repository).save(entity.capture());
        assertThat(entity.getValue().getSlackWebhookUrl()).isEqualTo(SLACK_URL);
    }

    @Test
    void acceptsEveryAllowedDiscordHostAndExplicitDefaultPort() {
        for (String url : List.of(
                "https://discord.com/fixture/a",
                "https://discordapp.com/fixture/a",
                "https://ptb.discord.com/fixture/a",
                "https://canary.discord.com/fixture/a",
                "https://discord.com:443/fixture/a",
                "HTTPS://DISCORD.COM/fixture/a")) {
            assertThat(service.update(discord(url), "ops-admin").discordWebhookUrl()).isEqualTo(url);
        }
        assertThat(service.update(slack("https://hooks.slack.com:443/fixture/a"), "ops-admin").slackWebhookUrl())
                .isEqualTo("https://hooks.slack.com:443/fixture/a");
    }

    @Test
    void rejectsHostsOutsideTheAllowlist() {
        for (String url : List.of(
                "https://hooks.example.test/fixture",
                "https://slack.com/fixture",
                "https://api.slack.com/fixture",
                "https://hooks.slack.com.example.test/fixture",
                "https://example.test/hooks.slack.com/fixture",
                "https://xhooks.slack.com/fixture",
                "https://localhost/fixture",
                "https://127.0.0.1/fixture",
                "https://169.254.169.254/latest/meta-data",
                "https://[::1]/fixture",
                // 채널별 목록이 섞이지 않는다
                "https://discord.com/fixture")) {
            assertRejected(slack(url));
        }
        for (String url : List.of(
                "https://hooks.slack.com/fixture",
                "https://evil.discord.com/fixture",
                "https://discord.com.example.test/fixture",
                "https://discord.gg/fixture")) {
            assertRejected(discord(url));
        }
    }

    @Test
    void rejectsNonHttpsSchemes() {
        for (String url : List.of(
                "http://hooks.slack.com/fixture",
                "ftp://hooks.slack.com/fixture",
                "file:///etc/passwd",
                "gopher://hooks.slack.com/fixture",
                "//hooks.slack.com/fixture",
                "hooks.slack.com/fixture")) {
            assertRejected(slack(url));
        }
    }

    @Test
    void rejectsUserInfoThatCouldHideTheRealHost() {
        assertRejected(slack("https://user:pass@hooks.slack.com/fixture"));
        assertRejected(slack("https://hooks.slack.com@internal.example.test/fixture"));
        assertRejected(discord("https://discord.com:443@internal.example.test/fixture"));
    }

    @Test
    void rejectsPortsOtherThanHttpsDefault() {
        assertRejected(slack("https://hooks.slack.com:8443/fixture"));
        assertRejected(slack("https://hooks.slack.com:80/fixture"));
        assertRejected(discord("https://discord.com:22/fixture"));
    }

    @Test
    void rejectsUnparseableValues() {
        assertRejected(slack("not a url"));
        assertRejected(slack("https://hooks.slack.com/fix ture"));
        assertRejected(slack("https://"));
        assertRejected(slack("https://hooks.slack.com\\@internal.example.test/fixture"));
    }

    @Test
    void lengthLimitIsFiveHundredCharactersInclusive() {
        String prefix = "https://hooks.slack.com/fixture/";
        String exactlyAtLimit = prefix + "a".repeat(500 - prefix.length());

        assertRejected(slack(exactlyAtLimit + "a"));

        assertThat(service.update(slack(exactlyAtLimit), "ops-admin").slackWebhookUrl()).hasSize(500);
    }

    @Test
    void rejectionMessageNamesAllowedHostsButNeverEchoesTheSubmittedUrl() {
        assertThatThrownBy(() -> service.update(slack("https://internal.example.test/secret-path-fixture"), "ops-admin"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("hooks.slack.com")
                .hasMessageNotContaining("secret-path-fixture");
    }

    @Test
    void blankWebhookClearsTheStoredValueWhileNullKeepsIt() {
        when(repository.findById(OperationalSettings.SINGLETON_ID)).thenReturn(Optional.of(
                new OperationalSettings(true, false, 70, SLACK_URL, DISCORD_URL, "earlier", java.time.Instant.now())));

        OperationalSettingsService.Snapshot saved = service.update(slack("   "), "ops-admin");

        assertThat(saved.slackWebhookUrl()).isNull();
        assertThat(saved.discordWebhookUrl()).isEqualTo(DISCORD_URL);
    }

    @Test
    void notificationsCannotBeEnabledWithoutAnyWebhook() {
        assertRejected(new OperationalSettingsService.Update(null, true, null, null, null));
        assertRejected(new OperationalSettingsService.Update(null, true, null, " ", ""));
    }

    @Test
    void lastWebhookCannotBeRemovedWhileNotificationsStayEnabled() {
        when(repository.findById(OperationalSettings.SINGLETON_ID)).thenReturn(Optional.of(
                new OperationalSettings(true, true, 70, SLACK_URL, null, "earlier", java.time.Instant.now())));

        assertRejected(slack(""));
    }

    @Test
    void oneWebhookIsEnoughToEnableNotifications() {
        assertThat(service.update(new OperationalSettingsService.Update(null, true, null, null, DISCORD_URL), "ops-admin")
                .notificationEnabled()).isTrue();
    }

    @Test
    void riskScoreMustBeBetweenZeroAndHundredInclusive() {
        assertRejected(new OperationalSettingsService.Update(null, null, -1, null, null));
        assertRejected(new OperationalSettingsService.Update(null, null, 101, null, null));

        assertThat(service.update(new OperationalSettingsService.Update(null, null, 0, null, null), "ops-admin")
                .minRiskScore()).isZero();
        assertThat(service.update(new OperationalSettingsService.Update(null, null, 100, null, null), "ops-admin")
                .minRiskScore()).isEqualTo(100);
    }

    @Test
    void auditLogRecordsSwitchesButNotWebhookUrls() {
        service.update(new OperationalSettingsService.Update(false, true, 85, SLACK_URL, null), "ops-admin");

        ArgumentCaptor<String> detail = ArgumentCaptor.forClass(String.class);
        verify(audit).record(eq("OPERATIONAL_SETTINGS_UPDATE"), eq("OPERATIONAL_SETTINGS"), eq("1"), detail.capture());
        assertThat(detail.getValue())
                .contains("collector=false")
                .contains("notification=true")
                .contains("minRiskScore=85")
                .doesNotContain("slack-path")
                .doesNotContain("hooks.slack.com");
        verify(audit, never()).record(anyString(), anyString(), anyString(), contains("https://"));
    }
}
