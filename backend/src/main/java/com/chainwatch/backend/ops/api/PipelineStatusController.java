package com.chainwatch.backend.ops.api;

import com.chainwatch.backend.ops.config.InfraProperties;
import com.chainwatch.backend.analysis.config.AiAnalysisProperties;
import com.chainwatch.backend.auth.demo.DemoDataContext;
import com.chainwatch.backend.collector.config.CollectorProperties;
import com.chainwatch.backend.collector.service.BlockCollectionService;
import com.chainwatch.backend.detection.config.DetectionProperties;
import com.chainwatch.backend.detection.config.DetectionThresholds;
import com.chainwatch.backend.detection.config.DetectionThresholdsProvider;
import com.chainwatch.backend.event.repository.DetectionEventRepository;
import com.chainwatch.backend.notification.config.NotificationProperties;
import com.chainwatch.backend.ops.api.PipelineStatusResponse.ComponentStatus;
import com.chainwatch.backend.ops.service.OperationalSettingsService;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.DescribeClusterOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.reactive.function.client.WebClient;

@RestController
@RequestMapping("/api/ops/pipeline")
public class PipelineStatusController {

    private static final Duration PROBE_TIMEOUT = Duration.ofSeconds(3);
    private static final Duration CACHE_TTL = Duration.ofSeconds(10);

    private final java.util.Map<String, CachedStatus> cached = new java.util.concurrent.ConcurrentHashMap<>();

    private final DetectionEventRepository detectionEventRepository;
    private final StringRedisTemplate stringRedisTemplate;
    private final KafkaAdmin kafkaAdmin;
    private final BlockCollectionService blockCollectionService;
    private final CollectorProperties collectorProperties;
    private final DetectionProperties detectionProperties;
    private final DetectionThresholdsProvider detectionThresholds;
    private final AiAnalysisProperties aiAnalysisProperties;
    private final NotificationProperties notificationProperties;
    private final OperationalSettingsService operationalSettings;
    private final WebClient.Builder webClientBuilder;
    private final InfraProperties infraProperties;

    public PipelineStatusController(
            DetectionEventRepository detectionEventRepository,
            StringRedisTemplate stringRedisTemplate,
            KafkaAdmin kafkaAdmin,
            BlockCollectionService blockCollectionService,
            CollectorProperties collectorProperties,
            DetectionProperties detectionProperties,
            DetectionThresholdsProvider detectionThresholds,
            AiAnalysisProperties aiAnalysisProperties,
            NotificationProperties notificationProperties,
            OperationalSettingsService operationalSettings,
            WebClient.Builder webClientBuilder,
            InfraProperties infraProperties
    ) {
        this.detectionEventRepository = detectionEventRepository;
        this.stringRedisTemplate = stringRedisTemplate;
        this.kafkaAdmin = kafkaAdmin;
        this.blockCollectionService = blockCollectionService;
        this.collectorProperties = collectorProperties;
        this.detectionProperties = detectionProperties;
        this.detectionThresholds = detectionThresholds;
        this.aiAnalysisProperties = aiAnalysisProperties;
        this.notificationProperties = notificationProperties;
        this.operationalSettings = operationalSettings;
        this.webClientBuilder = webClientBuilder;
        this.infraProperties = infraProperties;
    }

    /**
     * 점검은 Kafka 관리 연결·AI 서버 호출·전체 건수 조회를 매번 새로 한다. 조회자(둘러보기 포함)도 부를 수
     * 있으므로 결과를 잠깐 재사용해 반복 호출이 외부 연결을 계속 만들지 못하게 한다.
     * 운영과 둘러보기 데이터의 건수가 섞이지 않도록 스키마별로 따로 둔다.
     */
    @GetMapping
    public PipelineStatusResponse getPipelineStatus() {
        String schema = DemoDataContext.currentSchema();
        String scope = schema == null ? "" : schema;
        long nowNanos = System.nanoTime();
        CachedStatus current = cached.get(scope);
        if (current != null && nowNanos < current.expiresAtNanos()) {
            return current.response();
        }
        synchronized (this) {
            current = cached.get(scope);
            if (current != null && System.nanoTime() < current.expiresAtNanos()) {
                return current.response();
            }
            PipelineStatusResponse response = probe();
            cached.put(scope, new CachedStatus(response, System.nanoTime() + CACHE_TTL.toNanos()));
            return response;
        }
    }

    private record CachedStatus(PipelineStatusResponse response, long expiresAtNanos) {
    }

    private PipelineStatusResponse probe() {
        List<ComponentStatus> components = new ArrayList<>();
        components.add(checkDatabase());
        components.add(checkRedis());
        components.add(checkKafka());
        components.add(checkAiServer());
        components.add(checkCollector());
        components.add(describeDetection());
        components.add(describeNotification());
        return new PipelineStatusResponse(Instant.now(), components);
    }

    private ComponentStatus checkDatabase() {
        try {
            long count = detectionEventRepository.count();
            return ComponentStatus.up("database", "PostgreSQL 연결 정상, 탐지 이벤트 " + count + "건 저장");
        } catch (RuntimeException exception) {
            return ComponentStatus.down("database", "DB 조회 실패: " + exception.getClass().getSimpleName());
        }
    }

    private ComponentStatus checkRedis() {
        if (!infraProperties.redisEnabled()) {
            return ComponentStatus.disabled("redis", "Redis 미사용 구성. 최근 피드 캐시 없이 동작");
        }
        try {
            String pong = stringRedisTemplate.execute(connection -> connection.ping(), true);
            if ("PONG".equalsIgnoreCase(pong)) {
                return ComponentStatus.up("redis", "Redis PING 응답 정상 (최근 피드 캐시)");
            }
            return ComponentStatus.down("redis", "Redis PING 응답 이상: " + pong);
        } catch (RuntimeException exception) {
            return ComponentStatus.down("redis", "Redis 연결 실패: " + exception.getClass().getSimpleName());
        }
    }

    private ComponentStatus checkKafka() {
        if (!infraProperties.kafkaEnabled()) {
            return ComponentStatus.disabled("kafka", "Kafka 미사용 구성. 탐지는 수집과 같은 요청에서 동기 실행");
        }
        try (AdminClient adminClient = AdminClient.create(kafkaAdmin.getConfigurationProperties())) {
            var cluster = adminClient.describeCluster(
                    new DescribeClusterOptions().timeoutMs((int) PROBE_TIMEOUT.toMillis()));
            int nodeCount = cluster.nodes().get(PROBE_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS).size();
            return ComponentStatus.up("kafka", "브로커 " + nodeCount + "대 응답 (raw-transactions/detected-events 토픽)");
        } catch (Exception exception) {
            return ComponentStatus.down("kafka", "브로커 연결 실패: " + exception.getClass().getSimpleName());
        }
    }

    private ComponentStatus checkAiServer() {
        if (!aiAnalysisProperties.enabled()) {
            return ComponentStatus.disabled("aiServer",
                    "AI 분석 비활성 (chainwatch.ai.enabled=false). 탐지 파이프라인은 AI 없이도 동작");
        }
        if (aiAnalysisProperties.baseUrl() == null || aiAnalysisProperties.baseUrl().isBlank()) {
            return ComponentStatus.down("aiServer", "chainwatch.ai.base-url 미설정");
        }
        try {
            webClientBuilder.baseUrl(aiAnalysisProperties.baseUrl()).build()
                    .get()
                    .uri("/health")
                    .retrieve()
                    .toBodilessEntity()
                    .block(PROBE_TIMEOUT);
            return ComponentStatus.up("aiServer", "분석 서버 헬스 체크 정상 (" + aiProviderLabel() + ")");
        } catch (RuntimeException exception) {
            // 무료 호스팅의 AI 서버는 요청이 없으면 잠든다. 이 점검 요청이 서버를 깨우므로 잠시 뒤에는 정상으로 바뀐다.
            return ComponentStatus.down("aiServer", "분석 서버 응답 없음"
                    + ". 잠들어 있던 서버라면 1분쯤 뒤 다시 점검하면 정상으로 바뀝니다");
        }
    }

    /** 백엔드에서 제공자·모델을 지정하지 않으면 AI 서버의 기본 설정이 고른다. */
    private String aiProviderLabel() {
        String provider = aiAnalysisProperties.provider();
        String model = aiAnalysisProperties.model();
        boolean hasProvider = provider != null && !provider.isBlank();
        boolean hasModel = model != null && !model.isBlank();
        if (!hasProvider && !hasModel) {
            return "제공자·모델은 AI 서버 설정을 따름";
        }
        if (hasProvider && hasModel) {
            return provider + " · " + model;
        }
        return hasProvider ? provider : model;
    }

    private ComponentStatus checkCollector() {
        long lastBlock = blockCollectionService.lastCollectedBlockNumber();
        String detail = String.format(
                "provider=%s, mode=%s, 마지막 수집 블록=%s, 재시도 최대 %d회, reorg 되감기 %d블록, 확정 기준 %d confirmations",
                collectorProperties.provider(),
                collectorProperties.mode(),
                lastBlock >= 0 ? lastBlock : "없음",
                collectorProperties.retry().maxAttempts(),
                collectorProperties.reorgRewindDepth(),
                collectorProperties.confirmationDepth()
        );
        if (!operationalSettings.current().collectorEnabled()) {
            return ComponentStatus.disabled("collector", "자동 수집 비활성 (수동 트리거만 가능). " + detail);
        }
        return ComponentStatus.up("collector", detail);
    }

    private ComponentStatus describeDetection() {
        DetectionThresholds current = detectionThresholds.current();
        String detail = String.format(
                "mode=%s, 대규모 이체 %s ETH↑, 자사 지갑 입출금 %s ETH↑, 반복 이체 %d회/%d분",
                detectionProperties.mode(),
                current.largeTransferThresholdEth(),
                current.exchangeFlowThresholdEth(),
                current.rapidTransferThresholdCount(),
                current.rapidTransferWindowMinutes()
        );
        return ComponentStatus.up("detection", detail);
    }

    private ComponentStatus describeNotification() {
        var current = operationalSettings.current();
        boolean slackConfigured = current.slackWebhookUrl() != null && !current.slackWebhookUrl().isBlank();
        boolean discordConfigured = current.discordWebhookUrl() != null && !current.discordWebhookUrl().isBlank();
        String detail = String.format(
                "위험 점수 %d점 이상 알림, 중복 억제 %d분, Slack %s, Discord %s",
                current.minRiskScore(),
                notificationProperties.dedupTtlMinutes(),
                slackConfigured ? "연결됨" : "미설정",
                discordConfigured ? "연결됨" : "미설정"
        );
        if (!current.notificationEnabled()) {
            return ComponentStatus.disabled("notification", "알림 비활성. " + detail);
        }
        return ComponentStatus.up("notification", detail);
    }
}
