package com.chainwatch.backend.messaging.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.chainwatch.backend.collector.kafka.RawTransactionEvent;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.support.serializer.JacksonJsonDeserializer;

/** 같은 토픽을 읽는 archiver(Python)와 이미 쌓인 메시지를 위해 메시지 형식이 바뀌지 않는지 확인한다. */
class KafkaMessageFormatTest {

    private static final RawTransactionEvent EVENT = new RawTransactionEvent(
            "0xabc", 42L, "0xfrom", "0xto", new BigDecimal("1.500000000000000001"), BigInteger.valueOf(21000),
            new BigInteger("99999999999999999999"), null, null, BigInteger.ONE, "0x", "0x2", null,
            Instant.ofEpochSecond(1797464903L, 123456789), "ethereum-mainnet", Instant.ofEpochSecond(1797464904L));

    @Test
    void writesTimesAsEpochSecondsAndReadsThemBack() {
        byte[] payload = serialize();

        assertThat(new String(payload, StandardCharsets.UTF_8))
                .contains("\"timestamp\":1797464903.123456789")
                .contains("\"collectedAt\":1797464904.000000000")
                .contains("\"valueEth\":1.500000000000000001")
                .contains("\"gasPriceWei\":99999999999999999999");
        assertThat(deserialize(payload)).isEqualTo(EVENT);
    }

    /** 업그레이드 전(Jackson 2) 백엔드가 남긴 메시지도 배포 직후 그대로 읽어야 한다. */
    @Test
    void readsMessageWrittenBeforeJackson3() {
        String payload = "{\"txHash\":\"0xabc\",\"blockNumber\":42,\"fromAddress\":\"0xfrom\",\"toAddress\":\"0xto\","
                + "\"valueEth\":1.500000000000000001,\"gas\":21000,\"gasPriceWei\":99999999999999999999,"
                + "\"maxFeePerGasWei\":null,\"maxPriorityFeePerGasWei\":null,\"nonce\":1,\"inputData\":\"0x\","
                + "\"transactionType\":\"0x2\",\"contractAddress\":null,\"timestamp\":1797464903.123456789,"
                + "\"network\":\"ethereum-mainnet\",\"collectedAt\":1797464904.000000000}";

        assertThat(deserialize(payload.getBytes(StandardCharsets.UTF_8))).isEqualTo(EVENT);
    }

    private static byte[] serialize() {
        try (EpochTimeJsonSerializer serializer = new EpochTimeJsonSerializer()) {
            serializer.configure(Map.of("spring.json.add.type.headers", false), false);
            return serializer.serialize("raw-transactions", EVENT);
        }
    }

    private static RawTransactionEvent deserialize(byte[] payload) {
        try (JacksonJsonDeserializer<RawTransactionEvent> deserializer =
                new JacksonJsonDeserializer<>(RawTransactionEvent.class, false)) {
            return deserializer.deserialize("raw-transactions", payload);
        }
    }
}
