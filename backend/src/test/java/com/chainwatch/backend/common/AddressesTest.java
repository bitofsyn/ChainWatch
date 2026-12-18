package com.chainwatch.backend.common;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class AddressesTest {

    @Test
    void lowercasesHexAddressesSoChecksumAndPlainSpellingsMatch() {
        assertThat(Addresses.normalize("0xAbCdEF0000000000000000000000000000000001"))
                .isEqualTo("0xabcdef0000000000000000000000000000000001");
        assertThat(Addresses.normalize(" 0XABC ")).isEqualTo("0xabc");
    }

    @Test
    void leavesMarkersAndNullUntouched() {
        // 대문자 표식 값은 쿼리에서 문자열 그대로 비교한다.
        assertThat(Addresses.normalize("CONTRACT_CREATION")).isEqualTo("CONTRACT_CREATION");
        assertThat(Addresses.normalize(null)).isNull();
    }
}
