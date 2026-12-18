package com.chainwatch.backend.collector.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chainwatch.backend.collector.config.CollectorProperties;
import com.chainwatch.backend.collector.dto.BlockDto;
import com.chainwatch.backend.collector.exception.CollectorConfigurationException;
import com.chainwatch.backend.collector.exception.CollectorException;
import com.chainwatch.backend.collector.exception.RpcClientException;
import com.chainwatch.backend.collector.metrics.CollectorMetrics;
import com.chainwatch.backend.collector.util.BackoffRetryExecutor;
import com.chainwatch.backend.collector.util.RequestThrottle;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

/** 재시도·요청 간격·지연 시간 기록 데코레이터가 호출을 그대로 넘기면서 각자 할 일만 더하는지 확인한다. */
class BlockchainClientDecoratorsTest {

    private static final String NETWORK = "ethereum-mainnet";

    /** 정해 둔 횟수만큼 실패한 뒤 성공하는 가짜 클라이언트. */
    private static class ScriptedClient implements BlockchainClient {
        final List<String> calls = new ArrayList<>();
        int failuresBeforeSuccess;
        RuntimeException failure = new RpcClientException("transient");

        @Override
        public long fetchLatestBlockNumber() {
            calls.add("latest");
            failIfScripted();
            return 42L;
        }

        @Override
        public BlockDto fetchBlock(long blockNumber) {
            calls.add("block:" + blockNumber);
            failIfScripted();
            return block(blockNumber);
        }

        @Override
        public String network() {
            calls.add("network");
            return NETWORK;
        }

        private void failIfScripted() {
            if (failuresBeforeSuccess > 0) {
                failuresBeforeSuccess--;
                throw failure;
            }
        }
    }

    private static BlockDto block(long blockNumber) {
        return new BlockDto(blockNumber, "0xhash" + blockNumber, "0xparent", Instant.EPOCH, "0xminer",
                null, null, NETWORK, List.of());
    }

    private final ScriptedClient delegate = new ScriptedClient();

    // ---- RetryingBlockchainClient ----

    private final List<Long> delays = new ArrayList<>();
    private final List<String> retriedOperations = new ArrayList<>();

    private RetryingBlockchainClient retrying() {
        return new RetryingBlockchainClient(delegate, new BackoffRetryExecutor(
                new CollectorProperties.Backoff(3, 100, 2.0, 1_000), delays::add, retriedOperations::add));
    }

    @Test
    void retryingClientReturnsResultWithoutRetryWhenCallSucceeds() {
        RetryingBlockchainClient client = retrying();

        assertThat(client.fetchLatestBlockNumber()).isEqualTo(42L);
        assertThat(client.fetchBlock(7L).blockNumber()).isEqualTo(7L);

        assertThat(delegate.calls).containsExactly("latest", "block:7");
        assertThat(delays).isEmpty();
    }

    @Test
    void retryingClientRetriesTransientFailuresWithBackoff() {
        delegate.failuresBeforeSuccess = 2;
        RetryingBlockchainClient client = retrying();

        BlockDto block = client.fetchBlock(7L);

        assertThat(block.blockHash()).isEqualTo("0xhash7");
        assertThat(delegate.calls).containsExactly("block:7", "block:7", "block:7");
        assertThat(delays).containsExactly(100L, 200L);
        // 재시도 지표·로그에서 어떤 블록인지 알 수 있어야 한다
        assertThat(retriedOperations).containsExactly("fetchBlock(7)", "fetchBlock(7)");
    }

    @Test
    void retryingClientGivesUpAfterMaxAttempts() {
        delegate.failuresBeforeSuccess = 10;
        RetryingBlockchainClient client = retrying();

        assertThatThrownBy(client::fetchLatestBlockNumber)
                .isInstanceOf(CollectorException.class)
                .hasMessageContaining("fetchLatestBlockNumber")
                .hasMessageContaining("3 attempts")
                .hasCauseInstanceOf(RpcClientException.class);

        assertThat(delegate.calls).hasSize(3);
        assertThat(retriedOperations).containsExactly("fetchLatestBlockNumber", "fetchLatestBlockNumber");
    }

    @Test
    void retryingClientDoesNotRetryConfigurationErrors() {
        delegate.failuresBeforeSuccess = 10;
        delegate.failure = new CollectorConfigurationException("RPC URL is not configured");
        RetryingBlockchainClient client = retrying();

        assertThatThrownBy(() -> client.fetchBlock(7L))
                .isInstanceOf(CollectorConfigurationException.class)
                .hasMessage("RPC URL is not configured");

        assertThat(delegate.calls).containsExactly("block:7");
        assertThat(delays).isEmpty();
    }

    @Test
    void retryingClientReadsNetworkWithoutRetryMachinery() {
        assertThat(retrying().network()).isEqualTo(NETWORK);
        assertThat(delays).isEmpty();
    }

    // ---- ThrottledBlockchainClient ----

    @Test
    void throttledClientSpacesConsecutiveRequests() {
        AtomicLong clock = new AtomicLong(1_000);
        List<Long> waits = new ArrayList<>();
        ThrottledBlockchainClient client = new ThrottledBlockchainClient(
                delegate, new RequestThrottle(200, waits::add, clock::get));

        // 시계가 멈춰 있으므로 두 번째 요청부터는 최소 간격만큼 기다려야 한다
        assertThat(client.fetchLatestBlockNumber()).isEqualTo(42L);
        assertThat(client.fetchBlock(1L).blockNumber()).isEqualTo(1L);
        assertThat(client.fetchBlock(2L).blockNumber()).isEqualTo(2L);

        assertThat(delegate.calls).containsExactly("latest", "block:1", "block:2");
        assertThat(waits).containsExactly(200L, 400L);
    }

    @Test
    void throttledClientDoesNotWaitWhenRequestsAreAlreadyFarApart() {
        AtomicLong clock = new AtomicLong(1_000);
        List<Long> waits = new ArrayList<>();
        ThrottledBlockchainClient client = new ThrottledBlockchainClient(
                delegate, new RequestThrottle(200, waits::add, clock::get));

        client.fetchLatestBlockNumber();
        clock.addAndGet(200);
        client.fetchLatestBlockNumber();

        assertThat(waits).isEmpty();
    }

    @Test
    void throttledClientCountsFailedRequestsAgainstTheRateLimit() {
        // 실패한 요청도 공급자 쪽에서는 한 번의 요청이다
        AtomicLong clock = new AtomicLong(1_000);
        List<Long> waits = new ArrayList<>();
        ThrottledBlockchainClient client = new ThrottledBlockchainClient(
                delegate, new RequestThrottle(200, waits::add, clock::get));
        delegate.failuresBeforeSuccess = 1;

        assertThatThrownBy(client::fetchLatestBlockNumber).isInstanceOf(RpcClientException.class);
        client.fetchLatestBlockNumber();

        assertThat(waits).containsExactly(200L);
    }

    @Test
    void throttledClientDoesNotThrottleNetworkLookupOrWhenIntervalIsZero() {
        AtomicLong clock = new AtomicLong(1_000);
        List<Long> waits = new ArrayList<>();
        ThrottledBlockchainClient throttled = new ThrottledBlockchainClient(
                delegate, new RequestThrottle(200, waits::add, clock::get));
        throttled.fetchLatestBlockNumber();
        // network()는 원격 호출이 아니다
        assertThat(throttled.network()).isEqualTo(NETWORK);
        assertThat(throttled.network()).isEqualTo(NETWORK);
        assertThat(waits).isEmpty();

        ThrottledBlockchainClient unthrottled = new ThrottledBlockchainClient(
                delegate, new RequestThrottle(0, waits::add, clock::get));
        unthrottled.fetchLatestBlockNumber();
        unthrottled.fetchLatestBlockNumber();
        assertThat(waits).isEmpty();
    }

    // ---- MeteredBlockchainClient ----

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();

    private long recordedRpcCalls() {
        return registry.get("chainwatch.collector.rpc.latency").timer().count();
    }

    @Test
    void meteredClientRecordsLatencyForEachRemoteCall() {
        MeteredBlockchainClient client = new MeteredBlockchainClient(delegate, new CollectorMetrics(registry));

        assertThat(client.fetchLatestBlockNumber()).isEqualTo(42L);
        assertThat(client.fetchBlock(9L).blockNumber()).isEqualTo(9L);

        assertThat(recordedRpcCalls()).isEqualTo(2);
        assertThat(delegate.calls).containsExactly("latest", "block:9");
    }

    @Test
    void meteredClientRecordsLatencyOfFailedCallsAndRethrows() {
        // 실패(특히 시간 초과)한 호출이 빠지면 지연 시간 지표가 실제보다 좋게 보인다
        MeteredBlockchainClient client = new MeteredBlockchainClient(delegate, new CollectorMetrics(registry));
        delegate.failuresBeforeSuccess = 1;

        assertThatThrownBy(() -> client.fetchBlock(9L))
                .isInstanceOf(RpcClientException.class)
                .hasMessage("transient");

        assertThat(recordedRpcCalls()).isEqualTo(1);
    }

    @Test
    void meteredClientDoesNotTimeNetworkLookup() {
        MeteredBlockchainClient client = new MeteredBlockchainClient(delegate, new CollectorMetrics(registry));

        assertThat(client.network()).isEqualTo(NETWORK);

        assertThat(recordedRpcCalls()).isZero();
    }

    // ---- 조합 ----

    @Test
    void stackedDecoratorsThrottleAndMeterEveryRetryAttempt() {
        // 운영 구성(BlockchainClientConfig)과 같은 순서: 재시도( 간격 제한( 지연 기록( 실제 클라이언트 ) ) )
        AtomicLong clock = new AtomicLong(1_000);
        List<Long> waits = new ArrayList<>();
        BlockchainClient stacked = new RetryingBlockchainClient(
                new ThrottledBlockchainClient(
                        new MeteredBlockchainClient(delegate, new CollectorMetrics(registry)),
                        new RequestThrottle(200, waits::add, clock::get)),
                new BackoffRetryExecutor(
                        new CollectorProperties.Backoff(3, 100, 2.0, 1_000), delays::add, retriedOperations::add));
        delegate.failuresBeforeSuccess = 2;

        assertThat(stacked.fetchLatestBlockNumber()).isEqualTo(42L);

        assertThat(delegate.calls).hasSize(3);
        assertThat(recordedRpcCalls()).isEqualTo(3);
        assertThat(waits).hasSize(2);
        assertThat(delays).containsExactly(100L, 200L);
    }
}
