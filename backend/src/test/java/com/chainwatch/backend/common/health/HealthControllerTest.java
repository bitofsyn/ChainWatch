package com.chainwatch.backend.common.health;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import org.junit.jupiter.api.Test;

class HealthControllerTest {

    @Test
    void reportsRunningCommitSoDeploysCanBeConfirmed() {
        assertThat(new HealthController("9f56e29abc").health())
                .containsEntry("status", "UP")
                .containsEntry("commit", "9f56e29abc");
    }

    /** 같은 커밋을 다시 배포해도 새 인스턴스가 떴는지 알 수 있도록 프로세스 시작 시각을 알려 준다. */
    @Test
    void reportsProcessStartTimeSoSameCommitRedeploysCanBeConfirmed() {
        Instant startedAt = Instant.parse("2026-11-29T07:56:24Z");

        assertThat(new HealthController("9f56e29abc", startedAt).health())
                .containsEntry("startedAt", "2026-11-29T07:56:24Z");
    }

    @Test
    void defaultsStartTimeToThisJvmStart() {
        Object startedAt = new HealthController("9f56e29abc").health().get("startedAt");

        assertThat(Instant.parse((String) startedAt)).isBefore(Instant.now().plusSeconds(1));
    }
}
