package com.chainwatch.backend.common;

import java.util.Locale;

/** 지갑 주소 표기 통일. 저장과 조회가 같은 표기를 써야 인덱스를 그대로 탄다. */
public final class Addresses {

    private Addresses() {
    }

    /**
     * 16진 주소(0x...)는 소문자로 바꾼다. EIP-55 체크섬 표기와 소문자 표기가 같은 지갑으로 묶이게 한다.
     * 주소가 아닌 표식 값(CONTRACT_CREATION 등)과 null은 그대로 둔다.
     */
    public static String normalize(String address) {
        if (address == null) {
            return null;
        }
        String trimmed = address.trim();
        if (trimmed.length() >= 2 && trimmed.charAt(0) == '0' && (trimmed.charAt(1) == 'x' || trimmed.charAt(1) == 'X')) {
            return trimmed.toLowerCase(Locale.ROOT);
        }
        return address;
    }
}
