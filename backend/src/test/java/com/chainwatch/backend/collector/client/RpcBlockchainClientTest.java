package com.chainwatch.backend.collector.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chainwatch.backend.collector.dto.BlockDto;
import com.chainwatch.backend.collector.dto.TransactionDto;
import com.chainwatch.backend.collector.exception.CollectorConfigurationException;
import com.chainwatch.backend.collector.exception.RpcClientException;
import com.chainwatch.backend.collector.mapper.EthereumBlockMapper;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Instant;
import java.util.concurrent.TimeUnit;
import okhttp3.OkHttpClient;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import okhttp3.mockwebserver.SocketPolicy;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.web3j.protocol.Web3j;
import org.web3j.protocol.http.HttpService;

/**
 * Web3j JSON-RPC 클라이언트를 로컬 가짜 노드(MockWebServer)에 붙여 확인한다.
 * 어떤 실패든 재시도 대상인 RpcClientException으로 바뀌어야 재시도 데코레이터가 제대로 동작한다.
 */
class RpcBlockchainClientTest {

    private static final String NETWORK = "ethereum-mainnet";

    private MockWebServer server;
    private Web3j web3j;
    private RpcBlockchainClient client;

    @BeforeEach
    void setUp() throws Exception {
        server = new MockWebServer();
        server.start();
        // 응답 없는 노드 테스트가 오래 걸리지 않도록 읽기 제한 시간을 짧게 둔다
        OkHttpClient httpClient = new OkHttpClient.Builder()
                .readTimeout(300, TimeUnit.MILLISECONDS)
                .build();
        web3j = Web3j.build(new HttpService(server.url("/").toString(), httpClient));
        client = new RpcBlockchainClient(web3j, new EthereumBlockMapper(), NETWORK);
    }

    @AfterEach
    void tearDown() throws Exception {
        web3j.shutdown();
        server.shutdown();
    }

    @Test
    void fetchesLatestBlockNumber() throws Exception {
        enqueueJson("""
                {"jsonrpc":"2.0","id":1,"result":"0x10"}
                """);

        assertThat(client.fetchLatestBlockNumber()).isEqualTo(16L);

        RecordedRequest request = server.takeRequest();
        assertThat(request.getMethod()).isEqualTo("POST");
        assertThat(request.getBody().readUtf8()).contains("\"method\":\"eth_blockNumber\"");
    }

    @Test
    void fetchesBlockWithTransactions() throws Exception {
        enqueueJson("""
                {"jsonrpc":"2.0","id":1,"result":{
                  "number":"0x10",
                  "hash":"0xblockhash",
                  "parentHash":"0xparenthash",
                  "timestamp":"0x6553f100",
                  "miner":"0xminer",
                  "gasUsed":"0x5208",
                  "gasLimit":"0x1c9c380",
                  "transactions":[{
                    "hash":"0xtxhash",
                    "from":"0xfrom",
                    "to":"0xto",
                    "value":"0xde0b6b3a7640000",
                    "gas":"0x5208",
                    "gasPrice":"0x4a817c800",
                    "nonce":"0x7",
                    "input":"0x",
                    "type":"0x0"
                  },{
                    "hash":"0xdeploy",
                    "from":"0xdeployer",
                    "to":null,
                    "value":"0x0",
                    "gas":"0x5208",
                    "gasPrice":"0x4a817c800",
                    "nonce":"0x8",
                    "input":"0x6080",
                    "type":"0x0"
                  }]
                }}
                """);

        BlockDto block = client.fetchBlock(16L);

        assertThat(block.blockNumber()).isEqualTo(16L);
        assertThat(block.blockHash()).isEqualTo("0xblockhash");
        assertThat(block.parentHash()).isEqualTo("0xparenthash");
        assertThat(block.timestamp()).isEqualTo(Instant.ofEpochSecond(0x6553f100L));
        assertThat(block.network()).isEqualTo(NETWORK);
        assertThat(block.transactionCount()).isEqualTo(2);
        TransactionDto transfer = block.transactions().get(0);
        assertThat(transfer.txHash()).isEqualTo("0xtxhash");
        assertThat(transfer.toAddress()).isEqualTo("0xto");
        assertThat(transfer.valueEth()).isEqualByComparingTo(BigDecimal.ONE);
        assertThat(transfer.gasPriceWei()).isEqualTo(BigInteger.valueOf(20_000_000_000L));
        assertThat(transfer.blockNumber()).isEqualTo(16L);
        // 컨트랙트 생성 거래는 받는 주소가 없다
        TransactionDto deployment = block.transactions().get(1);
        assertThat(deployment.toAddress()).isNull();
        assertThat(deployment.valueEth()).isEqualByComparingTo(BigDecimal.ZERO);

        // 거래 본문까지 받도록 두 번째 인자를 true로 보낸다
        String body = server.takeRequest().getBody().readUtf8();
        assertThat(body).contains("\"method\":\"eth_getBlockByNumber\"").contains("[\"0x10\",true]");
    }

    @Test
    void fetchesBlockWithoutTransactions() {
        enqueueJson("""
                {"jsonrpc":"2.0","id":1,"result":{
                  "number":"0x0","hash":"0xgenesis","parentHash":"0x00","timestamp":"0x0",
                  "miner":"0xminer","gasUsed":"0x0","gasLimit":"0x1388","transactions":[]
                }}
                """);

        BlockDto block = client.fetchBlock(0L);

        assertThat(block.blockNumber()).isZero();
        assertThat(block.transactions()).isEmpty();
    }

    @Test
    void rpcErrorResponseBecomesRetryableExceptionWithCodeAndMessage() {
        enqueueJson("""
                {"jsonrpc":"2.0","id":1,"error":{"code":-32005,"message":"rate limit exceeded"}}
                """);

        assertThatThrownBy(() -> client.fetchLatestBlockNumber())
                .isInstanceOf(RpcClientException.class)
                .isNotInstanceOf(CollectorConfigurationException.class)
                .hasMessageContaining("eth_blockNumber")
                .hasMessageContaining("-32005")
                .hasMessageContaining("rate limit exceeded");
    }

    @Test
    void rpcErrorOnBlockFetchNamesTheMethod() {
        enqueueJson("""
                {"jsonrpc":"2.0","id":1,"error":{"code":-32000,"message":"header not found"}}
                """);

        assertThatThrownBy(() -> client.fetchBlock(16L))
                .isInstanceOf(RpcClientException.class)
                .hasMessageContaining("eth_getBlockByNumber")
                .hasMessageContaining("header not found");
    }

    @Test
    void blockNotYetAvailableBecomesRetryableException() {
        // 노드가 아직 받지 못한 블록은 result가 null로 온다
        enqueueJson("""
                {"jsonrpc":"2.0","id":1,"result":null}
                """);

        assertThatThrownBy(() -> client.fetchBlock(999L))
                .isInstanceOf(RpcClientException.class)
                .hasMessageContaining("Block not found: 999");
    }

    @Test
    void httpErrorBecomesRetryableException() {
        server.enqueue(new MockResponse().setResponseCode(503).setBody("upstream unavailable"));
        server.enqueue(new MockResponse().setResponseCode(429).setBody("too many requests"));

        assertThatThrownBy(() -> client.fetchLatestBlockNumber())
                .isInstanceOf(RpcClientException.class)
                .hasMessageContaining("Failed to fetch latest block number");
        assertThatThrownBy(() -> client.fetchBlock(16L))
                .isInstanceOf(RpcClientException.class)
                .hasMessageContaining("Failed to fetch block 16");
    }

    @Test
    void unresponsiveNodeBecomesRetryableException() {
        server.enqueue(new MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE));

        assertThatThrownBy(() -> client.fetchLatestBlockNumber())
                .isInstanceOf(RpcClientException.class)
                .hasCauseInstanceOf(java.io.IOException.class);
    }

    @Test
    void droppedConnectionBecomesRetryableException() {
        server.enqueue(new MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START));

        assertThatThrownBy(() -> client.fetchBlock(16L))
                .isInstanceOf(RpcClientException.class);
    }

    @Test
    void nonJsonBodyBecomesRetryableException() {
        // 프록시·게이트웨이가 200과 함께 HTML 오류 화면을 돌려주는 경우
        server.enqueue(new MockResponse()
                .setHeader("Content-Type", "text/html")
                .setBody("<html>Bad Gateway</html>"));

        assertThatThrownBy(() -> client.fetchLatestBlockNumber())
                .isInstanceOf(RpcClientException.class);
    }

    @Test
    void malformedOrMissingBlockNumberBecomesRetryableException() {
        enqueueJson("""
                {"jsonrpc":"2.0","id":1,"result":"0xzz"}
                """);
        enqueueJson("""
                {"jsonrpc":"2.0","id":1,"result":null}
                """);

        assertThatThrownBy(() -> client.fetchLatestBlockNumber()).isInstanceOf(RpcClientException.class);
        assertThatThrownBy(() -> client.fetchLatestBlockNumber()).isInstanceOf(RpcClientException.class);
    }

    @Test
    void blockNumberBeyondLongRangeBecomesRetryableException() {
        // long으로 조용히 잘려 엉뚱한 블록 번호가 되면 안 된다
        enqueueJson("""
                {"jsonrpc":"2.0","id":1,"result":"0xffffffffffffffffff"}
                """);

        assertThatThrownBy(() -> client.fetchLatestBlockNumber())
                .isInstanceOf(RpcClientException.class)
                .hasCauseInstanceOf(ArithmeticException.class);
    }

    @Test
    void blockWithMalformedFieldBecomesRetryableException() {
        enqueueJson("""
                {"jsonrpc":"2.0","id":1,"result":{
                  "number":"0x10","hash":"0xblockhash","parentHash":"0xparenthash","timestamp":"not-hex",
                  "miner":"0xminer","gasUsed":"0x5208","gasLimit":"0x1c9c380","transactions":[]
                }}
                """);

        assertThatThrownBy(() -> client.fetchBlock(16L))
                .isInstanceOf(RpcClientException.class)
                .hasMessageContaining("Failed to fetch block 16");
    }

    @Test
    void reportsConfiguredNetwork() {
        assertThat(client.network()).isEqualTo(NETWORK);
        assertThat(server.getRequestCount()).isZero();
    }

    private void enqueueJson(String body) {
        server.enqueue(new MockResponse()
                .setHeader("Content-Type", "application/json")
                .setBody(body));
    }
}
