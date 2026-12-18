package com.chainwatch.backend.collector.util;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigInteger;
import org.junit.jupiter.api.Test;

class HexValuesTest {

    @Test
    void parsesHexQuantities() {
        assertThat(HexValues.toBigIntegerOrNull("0x0")).isEqualTo(BigInteger.ZERO);
        assertThat(HexValues.toBigIntegerOrNull("0x10")).isEqualTo(BigInteger.valueOf(16));
        assertThat(HexValues.toBigIntegerOrNull("0xFF")).isEqualTo(BigInteger.valueOf(255));
        assertThat(HexValues.toBigInteger("0xde0b6b3a7640000")).isEqualTo(new BigInteger("1000000000000000000"));
        assertThat(HexValues.toLong("0x5208")).isEqualTo(21_000L);
    }

    @Test
    void optionalFieldsPassThroughAsNull() {
        // EIP-1559 수수료처럼 legacy 거래에는 없는 필드
        assertThat(HexValues.toBigIntegerOrNull(null)).isNull();
        assertThat(HexValues.toBigIntegerOrNull("")).isNull();
        assertThat(HexValues.toBigIntegerOrNull("   ")).isNull();
    }

    @Test
    void requiredFieldsRejectMissingValue() {
        assertThatThrownBy(() -> HexValues.toBigInteger(null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("missing");
        assertThatThrownBy(() -> HexValues.toBigInteger(" ")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> HexValues.toLong(null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> HexValues.toLong("")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void malformedHexIsRejectedInsteadOfBecomingZero() {
        for (String malformed : new String[] {"0x", "0xzz", "0x-1", "xyz", "0x 10", "0x1g"}) {
            assertThatThrownBy(() -> HexValues.toBigIntegerOrNull(malformed))
                    .as("input %s", malformed)
                    .isInstanceOf(RuntimeException.class);
            assertThatThrownBy(() -> HexValues.toLong(malformed))
                    .as("input %s", malformed)
                    .isInstanceOf(RuntimeException.class);
        }
    }

    @Test
    void parsesValuesLargerThanLongAsBigInteger() {
        // uint256 최댓값(wei 금액 필드의 상한)
        String maxUint256 = "0x" + "f".repeat(64);

        assertThat(HexValues.toBigInteger(maxUint256))
                .isEqualTo(BigInteger.TWO.pow(256).subtract(BigInteger.ONE));
    }

    @Test
    void toLongRejectsValuesThatDoNotFitInsteadOfTruncating() {
        assertThat(HexValues.toLong("0x7fffffffffffffff")).isEqualTo(Long.MAX_VALUE);

        assertThatThrownBy(() -> HexValues.toLong("0x8000000000000000")).isInstanceOf(ArithmeticException.class);
        assertThatThrownBy(() -> HexValues.toLong("0x" + "f".repeat(64))).isInstanceOf(ArithmeticException.class);
    }

    @Test
    void encodesBlockNumbersWithoutLeadingZeros() {
        assertThat(HexValues.toHex(0)).isEqualTo("0x0");
        assertThat(HexValues.toHex(16)).isEqualTo("0x10");
        assertThat(HexValues.toHex(Long.MAX_VALUE)).isEqualTo("0x7fffffffffffffff");
    }

    @Test
    void negativeNumbersCannotBeEncoded() {
        assertThatThrownBy(() -> HexValues.toHex(-1)).isInstanceOf(RuntimeException.class);
    }

    @Test
    void encodedValueRoundTrips() {
        for (long value : new long[] {0, 1, 255, 21_000, 18_000_000, Long.MAX_VALUE}) {
            assertThat(HexValues.toLong(HexValues.toHex(value))).isEqualTo(value);
        }
    }
}
