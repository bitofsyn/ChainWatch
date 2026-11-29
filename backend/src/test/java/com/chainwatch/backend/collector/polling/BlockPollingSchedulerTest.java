package com.chainwatch.backend.collector.polling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.chainwatch.backend.collector.config.CollectionMode;
import com.chainwatch.backend.collector.config.CollectorProperties;
import com.chainwatch.backend.collector.config.ProviderType;
import com.chainwatch.backend.collector.exception.CollectorException;
import com.chainwatch.backend.collector.metrics.CollectorMetrics;
import com.chainwatch.backend.collector.service.BlockCollectionService;
import com.chainwatch.backend.ops.service.OperationalSettingsService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.sql.SQLException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;

@ExtendWith(MockitoExtension.class)
class BlockPollingSchedulerTest {

    @Mock
    private BlockCollectionService blockCollectionService;

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final CollectorMetrics metrics = new CollectorMetrics(registry);

    @Test
    void doesNothingWhenCollectorDisabled() {
        BlockPollingScheduler scheduler = scheduler(false, CollectionMode.POLLING);

        scheduler.poll();

        verifyNoInteractions(blockCollectionService);
    }

    @Test
    void doesNothingInWebsocketMode() {
        BlockPollingScheduler scheduler = scheduler(true, CollectionMode.WEBSOCKET);

        scheduler.poll();

        verifyNoInteractions(blockCollectionService);
    }

    @Test
    void collectsUpToLatestInPollingMode() {
        BlockPollingScheduler scheduler = scheduler(true, CollectionMode.POLLING);
        when(blockCollectionService.collectUpToLatest(org.mockito.ArgumentMatchers.any())).thenReturn(2);

        scheduler.poll();

        verify(blockCollectionService).collectUpToLatest(org.mockito.ArgumentMatchers.any());
    }

    @Test
    void survivesCollectorFailures() {
        BlockPollingScheduler scheduler = scheduler(true, CollectionMode.POLLING);
        when(blockCollectionService.collectUpToLatest(org.mockito.ArgumentMatchers.any())).thenThrow(new CollectorException("rpc down"));

        scheduler.poll();

        assertThat(registry.counter("chainwatch.collector.errors").count()).isEqualTo(1.0);
    }

    @Test
    void doesNotCountDuplicateBlockRaceAsError() {
        // 배포 중 옛·새 인스턴스가 같은 블록을 동시에 저장하면 tx_hash 유일 제약에 걸린다.
        BlockPollingScheduler scheduler = scheduler(true, CollectionMode.POLLING);
        SQLException duplicate = new SQLException(
                "ERROR: duplicate key value violates unique constraint \"uk_tx\"", "23505");
        when(blockCollectionService.collectUpToLatest(org.mockito.ArgumentMatchers.any()))
                .thenThrow(new DataIntegrityViolationException("could not execute statement", duplicate));

        scheduler.poll();

        assertThat(registry.counter("chainwatch.collector.errors").count()).isZero();
    }

    private BlockPollingScheduler scheduler(boolean enabled, CollectionMode mode) {
        CollectorProperties properties = new CollectorProperties(
                ProviderType.RPC, mode, enabled, 15_000, 0, 5, 6, 12, null, null, null, 0);
        OperationalSettingsService operationalSettings = Mockito.mock(OperationalSettingsService.class);
        Mockito.lenient().when(operationalSettings.current()).thenReturn(new OperationalSettingsService.Snapshot(
                enabled, false, 70, null, null, null, null));
        return new BlockPollingScheduler(properties, blockCollectionService, metrics, operationalSettings);
    }
}
