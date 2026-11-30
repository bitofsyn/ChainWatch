package com.chainwatch.backend.event.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.chainwatch.backend.casework.domain.EventActivity;
import com.chainwatch.backend.casework.repository.EventActivityRepository;
import com.chainwatch.backend.event.domain.DetectionEvent;
import com.chainwatch.backend.event.domain.EventStatus;
import com.chainwatch.backend.event.domain.EventType;
import com.chainwatch.backend.event.domain.RiskLevel;
import com.chainwatch.backend.event.repository.DetectionEventRepository;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * 고위험 중복 병합 검증: 같은 지갑·같은 규칙의 HIGH 미처리 중복은 먼저 탐지된 열린 HIGH 이벤트로 합쳐지고,
 * 대표는 열린 채 합친 건수·마지막 탐지 시각·처리 이력을 얻는다. 사람이 맡은 이벤트, 위험도가 다른 이벤트,
 * CRITICAL, 다른 규칙은 건드리지 않는다.
 */
@SpringBootTest
class HighRiskDuplicateMergeJobTest {

    @Autowired
    private HighRiskDuplicateMergeJob mergeJob;

    @Autowired
    private DetectionEventRepository detectionEventRepository;

    @Autowired
    private EventActivityRepository eventActivityRepository;

    @AfterEach
    void cleanUp() {
        eventActivityRepository.deleteAll();
        detectionEventRepository.deleteAll();
    }

    @Test
    void mergesNewerDuplicatesIntoOldestOpenEventOfSameWalletAndRule() {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        DetectionEvent oldest = save("0xw1", EventType.FAN_OUT, RiskLevel.HIGH, now.minus(Duration.ofHours(3)), EventStatus.NEW);
        DetectionEvent legacy = save("0xw1", EventType.FAN_OUT, RiskLevel.HIGH, now.minus(Duration.ofHours(2)), null);
        DetectionEvent newest = save("0xw1", EventType.FAN_OUT, RiskLevel.HIGH, now.minus(Duration.ofHours(1)), EventStatus.NEW);
        // 같은 지갑이라도 규칙이 다르면 별개 사안이다.
        DetectionEvent otherRule = save("0xw1", EventType.LARGE_TRANSFER, RiskLevel.HIGH, now.minus(Duration.ofHours(2)), EventStatus.NEW);
        DetectionEvent single = save("0xw2", EventType.FAN_OUT, RiskLevel.HIGH, now.minus(Duration.ofHours(2)), EventStatus.NEW);

        int merged = mergeJob.mergeNow(now);

        assertThat(merged).isEqualTo(2);
        DetectionEvent representative = reload(oldest);
        assertThat(representative.getStatus()).isEqualTo(EventStatus.NEW);
        assertThat(representative.getRedetectionCount()).isEqualTo(2);
        assertThat(representative.getLastDetectedAt()).isEqualTo(newest.getDetectedAt());
        for (DetectionEvent duplicate : List.of(legacy, newest)) {
            DetectionEvent reloaded = reload(duplicate);
            assertThat(reloaded.getStatus()).isEqualTo(EventStatus.RESOLVED);
            assertThat(reloaded.getResolutionReason()).contains("#" + oldest.getId());
        }
        assertThat(reload(otherRule).getStatus()).isEqualTo(EventStatus.NEW);
        assertThat(reload(single).getStatus()).isEqualTo(EventStatus.NEW);

        List<EventActivity> history = eventActivityRepository.findByEventIdOrderByCreatedAtDescIdDesc(oldest.getId());
        assertThat(history).hasSize(1);
        assertThat(history.get(0).getType()).isEqualTo(EventActivity.TYPE_MERGED);
        assertThat(history.get(0).getDetail()).contains("2건").contains("#" + legacy.getId()).contains("#" + newest.getId());
    }

    @Test
    void mergesIntoEventAlreadyBeingInvestigatedButNeverMergesWorkedEvents() {
        Instant now = Instant.now();
        // 사람이 조사 중인 먼저 탐지된 이벤트가 대표가 되고, 그 뒤의 미처리 중복이 그쪽으로 합쳐진다.
        DetectionEvent investigating = save("0xw3", EventType.FAN_OUT, RiskLevel.HIGH, now.minus(Duration.ofHours(3)), EventStatus.INVESTIGATING);
        DetectionEvent newer = save("0xw3", EventType.FAN_OUT, RiskLevel.HIGH, now.minus(Duration.ofHours(1)), EventStatus.NEW);
        // 더 최근 건을 사람이 맡고 있으면 그 건은 합치지 않는다(먼저 탐지된 미처리 건도 대표라서 그대로).
        DetectionEvent olderNew = save("0xw4", EventType.FAN_OUT, RiskLevel.HIGH, now.minus(Duration.ofHours(3)), EventStatus.NEW);
        DetectionEvent newerAcknowledged = save("0xw4", EventType.FAN_OUT, RiskLevel.HIGH, now.minus(Duration.ofHours(1)), EventStatus.ACKNOWLEDGED);

        int merged = mergeJob.mergeNow(now);

        assertThat(merged).isEqualTo(1);
        assertThat(reload(investigating).getStatus()).isEqualTo(EventStatus.INVESTIGATING);
        assertThat(reload(investigating).getRedetectionCount()).isEqualTo(1);
        assertThat(reload(newer).getStatus()).isEqualTo(EventStatus.RESOLVED);
        assertThat(reload(olderNew).getStatus()).isEqualTo(EventStatus.NEW);
        assertThat(reload(newerAcknowledged).getStatus()).isEqualTo(EventStatus.ACKNOWLEDGED);
    }

    @Test
    void leavesOtherRiskLevelsAndSanctionsUntouched() {
        Instant now = Instant.now();
        // 먼저 탐지된 열린 이벤트가 MEDIUM이면 HIGH를 거기에 묻지 않는다.
        DetectionEvent medium = save("0xw5", EventType.FAN_OUT, RiskLevel.MEDIUM, now.minus(Duration.ofHours(3)), EventStatus.NEW);
        DetectionEvent high = save("0xw5", EventType.FAN_OUT, RiskLevel.HIGH, now.minus(Duration.ofHours(1)), EventStatus.NEW);
        // 제재 주소(CRITICAL)는 거래마다 건별로 남긴다.
        DetectionEvent sanctionOld = save("0xw6", EventType.SANCTIONED_ADDRESS, RiskLevel.CRITICAL, now.minus(Duration.ofHours(3)), EventStatus.NEW);
        DetectionEvent sanctionNew = save("0xw6", EventType.SANCTIONED_ADDRESS, RiskLevel.CRITICAL, now.minus(Duration.ofHours(1)), EventStatus.NEW);

        assertThat(mergeJob.mergeNow(now)).isZero();
        for (DetectionEvent event : List.of(medium, high, sanctionOld, sanctionNew)) {
            assertThat(reload(event).getStatus()).isEqualTo(EventStatus.NEW);
            assertThat(reload(event).getRedetectionCount()).isZero();
        }
    }

    @Test
    void secondRunIsIdempotent() {
        Instant now = Instant.now();
        save("0xw1", EventType.FAN_OUT, RiskLevel.HIGH, now.minus(Duration.ofHours(2)), EventStatus.NEW);
        save("0xw1", EventType.FAN_OUT, RiskLevel.HIGH, now.minus(Duration.ofHours(1)), EventStatus.NEW);

        assertThat(mergeJob.mergeNow(now)).isEqualTo(1);
        assertThat(mergeJob.mergeNow(now)).isZero();
    }

    /** 재탐지 시각도 cooldown에 반영돼야 열린 이벤트가 있는 지갑을 거래마다 다시 평가하지 않는다. */
    @Test
    void cooldownQueryCountsRedetectionTime() {
        Instant now = Instant.now();
        DetectionEvent old = save("0xw7", EventType.FAN_OUT, RiskLevel.HIGH, now.minus(Duration.ofHours(5)), EventStatus.NEW);
        Instant cutoff = now.minus(Duration.ofMinutes(30));

        assertThat(detectionEventRepository.existsDetectedSince("0xw7", EventType.FAN_OUT, cutoff)).isFalse();

        DetectionEvent reloaded = reload(old);
        reloaded.recordRedetection(now.minus(Duration.ofMinutes(5)));
        detectionEventRepository.save(reloaded);

        assertThat(detectionEventRepository.existsDetectedSince("0xw7", EventType.FAN_OUT, cutoff)).isTrue();
        assertThat(detectionEventRepository.existsDetectedSince("0xw7", EventType.LARGE_TRANSFER, cutoff)).isFalse();
    }

    private DetectionEvent reload(DetectionEvent event) {
        return detectionEventRepository.findById(event.getId()).orElseThrow();
    }

    private DetectionEvent save(String wallet, EventType type, RiskLevel level, Instant detectedAt, EventStatus status) {
        DetectionEvent event = new DetectionEvent(type, level, 78, "merge test event", wallet, detectedAt, null);
        if (status != null) {
            event.changeStatus(status);
        }
        return detectionEventRepository.save(event);
    }
}
