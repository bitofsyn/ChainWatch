package com.chainwatch.backend.collector.util;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.math.BigInteger;
import org.junit.jupiter.api.Test;

class GasFeesTest {

    private static final BigInteger GWEI = BigInteger.valueOf(1_000_000_000L);
    private static final BigInteger TRANSFER_GAS = BigInteger.valueOf(21_000);

    @Test
    void multipliesGasLimitByGasPrice() {
        // 21,000 gas × 20 gwei = 0.00042 ETH
        BigDecimal fee = GasFees.estimateFeeEth(GWEI.multiply(BigInteger.valueOf(20)), null, TRANSFER_GAS);

        assertThat(fee).isEqualByComparingTo("0.00042");
    }

    @Test
    void prefersGasPriceOverMaxFeeWhenBothArePresent() {
        // 노드가 계산해 준 실제 단가가 있으면 상한(maxFeePerGas)보다 그것을 쓴다
        BigDecimal fee = GasFees.estimateFeeEth(
                GWEI.multiply(BigInteger.valueOf(20)), GWEI.multiply(BigInteger.valueOf(30)), TRANSFER_GAS);

        assertThat(fee).isEqualByComparingTo("0.00042");
    }

    @Test
    void fallsBackToMaxFeeWhenGasPriceIsMissing() {
        BigDecimal fee = GasFees.estimateFeeEth(null, GWEI.multiply(BigInteger.valueOf(30)), TRANSFER_GAS);

        assertThat(fee).isEqualByComparingTo("0.00063");
    }

    @Test
    void returnsZeroWhenPriceOrGasIsUnknown() {
        assertThat(GasFees.estimateFeeEth(null, null, TRANSFER_GAS)).isEqualByComparingTo(BigDecimal.ZERO);
        assertThat(GasFees.estimateFeeEth(GWEI, GWEI, null)).isEqualByComparingTo(BigDecimal.ZERO);
        assertThat(GasFees.estimateFeeEth(null, null, null)).isEqualByComparingTo(BigDecimal.ZERO);
    }

    @Test
    void zeroPriceOrZeroGasGivesZeroFee() {
        assertThat(GasFees.estimateFeeEth(BigInteger.ZERO, GWEI, TRANSFER_GAS)).isEqualByComparingTo(BigDecimal.ZERO);
        assertThat(GasFees.estimateFeeEth(GWEI, null, BigInteger.ZERO)).isEqualByComparingTo(BigDecimal.ZERO);
    }

    @Test
    void keepsWeiPrecision() {
        // 1 wei × 1 gas = 10^-18 ETH. 반올림으로 0이 되면 안 된다.
        BigDecimal fee = GasFees.estimateFeeEth(BigInteger.ONE, null, BigInteger.ONE);

        assertThat(fee).isEqualByComparingTo("0.000000000000000001");
    }

    @Test
    void doesNotOverflowOnVeryLargeValues() {
        // long 곱셈이었다면 넘쳤을 크기
        BigInteger price = new BigInteger("1000000000000000000000");
        BigInteger gas = BigInteger.valueOf(30_000_000);

        BigDecimal fee = GasFees.estimateFeeEth(price, null, gas);

        assertThat(fee).isEqualByComparingTo("30000000000");
    }
}
