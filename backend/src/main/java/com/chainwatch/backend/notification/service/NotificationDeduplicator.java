package com.chainwatch.backend.notification.service;

public interface NotificationDeduplicator {

    /** Returns true if a notification for this key was already sent within the TTL window. */
    boolean isDuplicate(String key);

    void markSent(String key);

    /**
     * 이 키의 발송 권한을 원자적으로 잡는다. 이미 잡혀 있으면(TTL 안에 발송됨·발송 중) false.
     * 확인과 기록을 따로 하면 같은 이벤트를 동시에 처리하는 두 소비자가 모두 "처음"으로 보고 중복 발송한다.
     */
    boolean tryClaim(String key);

    /** 어느 채널로도 나가지 못했을 때 권한을 돌려놓아, 다음 시도가 억제되지 않게 한다. */
    void release(String key);
}
