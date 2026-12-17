package com.chainwatch.backend.auth.ratelimit;

import java.time.Duration;

/** 로그인 시도 횟수 저장소. 횟수는 첫 시도부터 window가 지나면 사라진다. */
public interface LoginAttemptStore {

    /** 시도를 1회 더하고 더한 뒤의 횟수와 남은 시간을 돌려준다. 더하기와 읽기는 원자적이다. */
    Attempts increment(String key, Duration window);

    /** 실패가 아닌 것으로 밝혀진 시도 1회를 되돌린다. */
    void decrement(String key);

    void reset(String key);

    record Attempts(long count, Duration remaining) {
    }
}
