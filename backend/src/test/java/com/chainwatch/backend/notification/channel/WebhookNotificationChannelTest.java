package com.chainwatch.backend.notification.channel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chainwatch.backend.common.metrics.ChainWatchMetrics;
import com.chainwatch.backend.notification.config.NotificationProperties;
import com.chainwatch.backend.notification.domain.NotificationHistory;
import com.chainwatch.backend.notification.domain.NotificationMessage;
import com.chainwatch.backend.notification.repository.NotificationHistoryRepository;
import com.chainwatch.backend.notification.service.InMemoryNotificationDeduplicator;
import com.chainwatch.backend.notification.service.NotificationHistoryRecorder;
import com.chainwatch.backend.notification.service.NotificationService;
import com.chainwatch.backend.ops.service.OperationalSettingsService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import okhttp3.mockwebserver.SocketPolicy;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.mockito.Mockito;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Slack·Discord 채널이 실제로 보내는 HTTP 요청과, 웹훅 서버가 실패·무응답일 때의 동작을
 * 로컬 가짜 서버(MockWebServer)로 확인한다. 외부 네트워크는 쓰지 않는다.
 */
class WebhookNotificationChannelTest {

    /** 웹훅 주소의 경로는 그 자체가 비밀값이다. 이력·로그에 남으면 안 되는지 확인하는 데 쓴다. */
    private static final String SLACK_PATH_SECRET = "slack-hook-path-fixture";
    private static final String DISCORD_PATH_SECRET = "discord-hook-path-fixture";

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final OperationalSettingsService settings = Mockito.mock(OperationalSettingsService.class);
    private final List<NotificationHistory> savedHistory = new ArrayList<>();

    private MockWebServer server;
    private SlackNotificationChannel slack;
    private DiscordNotificationChannel discord;

    @BeforeEach
    void setUp() throws Exception {
        server = new MockWebServer();
        server.start();
        configure(server.url("/hooks/" + SLACK_PATH_SECRET).toString(),
                server.url("/hooks/" + DISCORD_PATH_SECRET).toString());
        slack = new SlackNotificationChannel(restClientBuilder(), settings);
        discord = new DiscordNotificationChannel(restClientBuilder(), settings);
    }

    @AfterEach
    void tearDown() throws Exception {
        server.shutdown();
    }

    /** 무응답 서버 테스트가 오래 걸리지 않도록 읽기 제한 시간을 짧게 둔다. */
    private static RestClient.Builder restClientBuilder() {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(Duration.ofSeconds(2));
        requestFactory.setReadTimeout(Duration.ofMillis(300));
        return RestClient.builder().requestFactory(requestFactory);
    }

    private void configure(String slackUrl, String discordUrl) {
        Mockito.when(settings.current()).thenReturn(new OperationalSettingsService.Snapshot(
                false, true, 70, slackUrl, discordUrl, null, null));
    }

    private static NotificationMessage message(long eventId) {
        return new NotificationMessage(
                eventId, "LARGE_TRANSFER", "HIGH", 85,
                "대규모 이체: 250 ETH", "0xwallet", "0xtxhash", Instant.parse("2026-06-01T12:00:00Z"));
    }

    private NotificationService service() {
        NotificationHistoryRepository historyRepository = Mockito.mock(NotificationHistoryRepository.class);
        Mockito.when(historyRepository.save(ArgumentMatchers.any(NotificationHistory.class)))
                .thenAnswer(invocation -> {
                    NotificationHistory history = invocation.getArgument(0);
                    savedHistory.add(history);
                    return history;
                });
        return new NotificationService(
                new InMemoryNotificationDeduplicator(new NotificationProperties(true, 70, 30, "memory", null, null)),
                List.of(slack, discord),
                new NotificationHistoryRecorder(historyRepository),
                new ChainWatchMetrics(new SimpleMeterRegistry()),
                settings);
    }

    // ---- 요청 모양 ----

    @Test
    void slackPostsJsonWithTextField() throws Exception {
        server.enqueue(new MockResponse().setBody("ok"));

        slack.send(message(1));

        RecordedRequest request = server.takeRequest();
        assertThat(request.getMethod()).isEqualTo("POST");
        assertThat(request.getPath()).isEqualTo("/hooks/" + SLACK_PATH_SECRET);
        assertThat(request.getHeader("Content-Type")).startsWith("application/json");
        JsonNode payload = objectMapper.readTree(request.getBody().readUtf8());
        // Slack incoming webhook은 "text" 필드만 본다
        assertThat(payload.size()).isEqualTo(1);
        assertThat(payload.has("text")).isTrue();
        assertThat(payload.get("text").asText())
                .contains("LARGE_TRANSFER")
                .contains("HIGH")
                .contains("85")
                .contains("0xwallet")
                .contains("0xtxhash")
                .contains("대규모 이체: 250 ETH");
    }

    @Test
    void discordPostsJsonWithContentField() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(204));

        discord.send(message(1));

        RecordedRequest request = server.takeRequest();
        assertThat(request.getMethod()).isEqualTo("POST");
        assertThat(request.getPath()).isEqualTo("/hooks/" + DISCORD_PATH_SECRET);
        assertThat(request.getHeader("Content-Type")).startsWith("application/json");
        JsonNode payload = objectMapper.readTree(request.getBody().readUtf8());
        // Discord webhook은 "content" 필드를 본다
        assertThat(payload.size()).isEqualTo(1);
        assertThat(payload.has("content")).isTrue();
        assertThat(payload.get("content").asText()).isEqualTo(NotificationTextFormatter.format(message(1)));
    }

    @Test
    void channelNamesMatchHistoryAndMetricLabels() {
        assertThat(slack.name()).isEqualTo("slack");
        assertThat(discord.name()).isEqualTo("discord");
    }

    @Test
    void textWithQuotesAndNewlinesStaysValidJson() throws Exception {
        server.enqueue(new MockResponse());
        NotificationMessage tricky = new NotificationMessage(
                1L, "LARGE_TRANSFER", "HIGH", 85, "요약에 \"따옴표\"와 \\ 역슬래시\n줄바꿈", "0xwallet", "0xtx", Instant.now());

        slack.send(tricky);

        JsonNode payload = objectMapper.readTree(server.takeRequest().getBody().readUtf8());
        assertThat(payload.get("text").asText()).contains("\"따옴표\"와 \\ 역슬래시\n줄바꿈");
    }

    @Test
    void missingFieldsAreShownAsNotAvailable() {
        String text = NotificationTextFormatter.format(
                new NotificationMessage(null, null, " ", 0, null, "", null, null));

        assertThat(text).doesNotContain("null");
        assertThat(text.split("N/A", -1)).hasSize(6);
    }

    // ---- 설정 여부 ----

    @Test
    void channelIsConfiguredOnlyWhenItsOwnUrlHasText() {
        assertThat(slack.isConfigured()).isTrue();
        assertThat(discord.isConfigured()).isTrue();

        configure("  ", null);

        assertThat(slack.isConfigured()).isFalse();
        assertThat(discord.isConfigured()).isFalse();
    }

    @Test
    void webhookUrlChangedAtRuntimeIsUsedForTheNextSend() throws Exception {
        // 관리자 화면에서 주소를 바꾸면 재기동 없이 다음 알림부터 새 주소로 간다
        server.enqueue(new MockResponse());
        server.enqueue(new MockResponse());
        slack.send(message(1));
        configure(server.url("/hooks/rotated").toString(), null);

        slack.send(message(2));

        assertThat(server.takeRequest().getPath()).isEqualTo("/hooks/" + SLACK_PATH_SECRET);
        assertThat(server.takeRequest().getPath()).isEqualTo("/hooks/rotated");
    }

    // ---- 실패 처리 ----

    @Test
    void sendThrowsOnNon2xxSoTheServiceCanRecordIt() {
        for (int status : new int[] {400, 404, 429, 500, 503}) {
            server.enqueue(new MockResponse().setResponseCode(status).setBody("no_service"));

            assertThatThrownBy(() -> slack.send(message(1)))
                    .as("status %d", status)
                    .isInstanceOfSatisfying(RestClientResponseException.class,
                            exception -> assertThat(exception.getStatusCode().value()).isEqualTo(status));
        }
    }

    @Test
    void sendThrowsWhenServerNeverAnswers() {
        server.enqueue(new MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE));

        assertThatThrownBy(() -> discord.send(message(1))).isInstanceOf(ResourceAccessException.class);
    }

    @Test
    void non2xxIsRecordedAsFailureWithoutLeakingUrlAndDoesNotBlockTheOtherChannel() {
        server.enqueue(new MockResponse().setResponseCode(500).setBody("slack is down"));
        server.enqueue(new MockResponse().setResponseCode(204));

        // 예외가 알림 서비스 밖으로 나가면 탐지 흐름(Kafka consumer·수집)이 함께 실패한다
        service().notify(message(1));

        assertThat(server.getRequestCount()).isEqualTo(2);
        assertThat(savedHistory).hasSize(2);
        NotificationHistory slackHistory = savedHistory.get(0);
        assertThat(slackHistory.getChannel()).isEqualTo("slack");
        assertThat(slackHistory.getSuccess()).isFalse();
        assertThat(slackHistory.getErrorMessage()).isEqualTo("HTTP 500");
        NotificationHistory discordHistory = savedHistory.get(1);
        assertThat(discordHistory.getChannel()).isEqualTo("discord");
        assertThat(discordHistory.getSuccess()).isTrue();
        assertThat(discordHistory.getErrorMessage()).isNull();
    }

    @Test
    void timeoutIsRecordedAsFailureWithoutLeakingUrl() {
        configure(server.url("/hooks/" + SLACK_PATH_SECRET).toString(), null);
        server.enqueue(new MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE));

        service().notify(message(1));

        assertThat(savedHistory).hasSize(1);
        NotificationHistory history = savedHistory.get(0);
        assertThat(history.getSuccess()).isFalse();
        assertThat(history.getErrorMessage())
                .startsWith("ResourceAccessException")
                .doesNotContain(SLACK_PATH_SECRET)
                .doesNotContain("localhost")
                .doesNotContain("127.0.0.1");
    }

    @Test
    void unreachableServerIsRecordedAsFailureWithoutLeakingUrl() throws Exception {
        // 서버를 내린 뒤의 포트로 보내 연결 거부를 만든다
        String deadUrl = server.url("/hooks/" + SLACK_PATH_SECRET).toString();
        server.shutdown();
        configure(deadUrl, null);

        service().notify(message(1));

        assertThat(savedHistory).hasSize(1);
        assertThat(savedHistory.get(0).getSuccess()).isFalse();
        assertThat(savedHistory.get(0).getErrorMessage()).doesNotContain(SLACK_PATH_SECRET);
    }

    // ---- 중복 억제 ----

    @Test
    void sameEventIsSentOnlyOnceAfterSuccess() {
        configure(server.url("/hooks/" + SLACK_PATH_SECRET).toString(), null);
        server.enqueue(new MockResponse());
        server.enqueue(new MockResponse());
        NotificationService service = service();

        service.notify(message(1));
        service.notify(message(1));

        assertThat(server.getRequestCount()).isEqualTo(1);

        // 다른 이벤트는 억제 대상이 아니다
        service.notify(message(2));
        assertThat(server.getRequestCount()).isEqualTo(2);
    }

    @Test
    void failedDeliveryIsRetriedOnRedelivery() {
        // 모든 채널이 실패했으면 "보냄"으로 표시하지 않아 다음 전달 때 다시 시도한다
        configure(server.url("/hooks/" + SLACK_PATH_SECRET).toString(), null);
        server.enqueue(new MockResponse().setResponseCode(503));
        server.enqueue(new MockResponse());
        NotificationService service = service();

        service.notify(message(1));
        service.notify(message(1));

        assertThat(server.getRequestCount()).isEqualTo(2);
        assertThat(savedHistory).extracting(NotificationHistory::getSuccess).containsExactly(false, true);
    }

    @Test
    void partialSuccessMarksEventSentSoWorkingChannelIsNotSpammed() {
        server.enqueue(new MockResponse().setResponseCode(500));
        server.enqueue(new MockResponse().setResponseCode(204));
        NotificationService service = service();

        service.notify(message(1));
        service.notify(message(1));

        // 두 번째 전달은 통째로 억제된다(실패했던 Slack도 다시 보내지 않는다)
        assertThat(server.getRequestCount()).isEqualTo(2);
    }

    @Test
    void dedupKeyUsesEventIdAndFallsBackToTransactionAndType() {
        assertThat(message(7).dedupKey()).isEqualTo("event:7");
        assertThat(new NotificationMessage(null, "FAN_OUT", "HIGH", 78, "s", "0xw", "0xtx", null).dedupKey())
                .isEqualTo("tx:0xtx:FAN_OUT");
    }
}
