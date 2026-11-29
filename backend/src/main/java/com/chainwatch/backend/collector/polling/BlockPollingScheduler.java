package com.chainwatch.backend.collector.polling;

import com.chainwatch.backend.collector.config.CollectionMode;
import com.chainwatch.backend.collector.config.CollectorProperties;
import com.chainwatch.backend.collector.metrics.CollectorMetrics;
import com.chainwatch.backend.collector.service.BlockCollectionService;
import com.chainwatch.backend.collector.util.DuplicateCollection;
import com.chainwatch.backend.ops.service.OperationalSettingsService;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 폴링 모드 수집기. WebSocket을 쓸 수 없는 환경에서 설정 주기로 최신 블록까지 따라잡는다.
 */
@Component
public class BlockPollingScheduler {

    private static final Logger log = LoggerFactory.getLogger(BlockPollingScheduler.class);

    private final CollectorProperties collectorProperties;
    private final BlockCollectionService blockCollectionService;
    private final CollectorMetrics metrics;
    private final OperationalSettingsService operationalSettings;

    public BlockPollingScheduler(
            CollectorProperties collectorProperties,
            BlockCollectionService blockCollectionService,
            CollectorMetrics metrics,
            OperationalSettingsService operationalSettings
    ) {
        this.collectorProperties = collectorProperties;
        this.blockCollectionService = blockCollectionService;
        this.metrics = metrics;
        this.operationalSettings = operationalSettings;
    }

    @Scheduled(fixedDelayString = "${chainwatch.collector.poll-interval-ms:15000}")
    public void poll() {
        if (!operationalSettings.current().collectorEnabled() || collectorProperties.mode() != CollectionMode.POLLING) {
            return;
        }
        try {
            // 주기 도중 관리자가 자동 수집을 끄면 다음 블록부터 멈춘다.
            int collected = blockCollectionService.collectUpToLatest(
                    () -> operationalSettings.current().collectorEnabled());
            if (collected > 0) {
                log.debug("Polling cycle collected {} block(s)", collected);
            }
        } catch (RuntimeException exception) {
            // 배포 중 옛·새 인스턴스가 같은 블록을 동시에 저장한 경합은 정상 상황이다. 블록은 롤백되고
            // 다음 사이클이 저장된 위치부터 이어 가므로 오류로 세지 않고 한 줄만 남긴다.
            Optional<String> duplicate = DuplicateCollection.uniqueViolationMessage(exception);
            if (duplicate.isPresent()) {
                log.warn("[WARN] Polling cycle skipped: block already stored by another instance, "
                        + "resuming from saved state next cycle ({})", duplicate.get());
                return;
            }
            // 그 밖의 런타임 예외도 흡수해 에러 메트릭에 남기고, 다음 폴링 사이클이 재시도하게 한다.
            metrics.incrementError();
            log.error("[ERROR] Polling cycle failed: {}", exception.getMessage(), exception);
        }
    }
}
