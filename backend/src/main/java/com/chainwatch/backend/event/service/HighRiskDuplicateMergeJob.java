package com.chainwatch.backend.event.service;

import com.chainwatch.backend.audit.service.AuditLogService;
import com.chainwatch.backend.casework.domain.EventActivity;
import com.chainwatch.backend.casework.repository.EventActivityRepository;
import com.chainwatch.backend.event.config.EventTriageProperties;
import com.chainwatch.backend.event.domain.DetectionEvent;
import com.chainwatch.backend.event.domain.RiskLevel;
import com.chainwatch.backend.event.repository.DetectionEventRepository;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 같은 지갑·같은 규칙으로 먼저 쌓여 있던 HIGH 미처리 중복 이벤트를, 가장 먼저 탐지된 열린 이벤트로 합치는 잡.
 *
 * <p>탐지 서비스는 재탐지를 열린 이벤트에 합치므로 새 중복은 생기지 않는다. 이 잡은 그 전에 쌓인 중복과,
 * 동시 처리로 드물게 생긴 중복을 정리한다. 저위험 트리아지({@link DuplicateEventTriageJob})는 옛 건을 닫지만,
 * 고위험 사안은 사람이 처리해야 하므로 여기서는 대표 이벤트 하나로 <em>합친다</em>. 대표는 열린 채 분석가 큐에
 * 남고, 합친 건수·마지막 탐지 시각·합친 이벤트 번호가 대표에 기록된다. 먼저 탐지된 이벤트를 대표로 삼아
 * "언제부터 대기했는지"도 그대로 남긴다. 접수·조사 중인 이벤트와 CRITICAL(제재 주소)은 건드리지 않는다.
 */
@Component
public class HighRiskDuplicateMergeJob {

    private static final Logger log = LoggerFactory.getLogger(HighRiskDuplicateMergeJob.class);

    static final String AUDIT_ACTION = "EVENT_AUTO_MERGE";
    private static final int MAX_IDS_IN_DETAIL = 30;

    private final EventTriageProperties properties;
    private final DetectionEventRepository detectionEventRepository;
    private final EventActivityRepository eventActivityRepository;
    private final AuditLogService auditLogService;

    public HighRiskDuplicateMergeJob(
            EventTriageProperties properties,
            DetectionEventRepository detectionEventRepository,
            EventActivityRepository eventActivityRepository,
            AuditLogService auditLogService
    ) {
        this.properties = properties;
        this.detectionEventRepository = detectionEventRepository;
        this.eventActivityRepository = eventActivityRepository;
        this.auditLogService = auditLogService;
    }

    @Scheduled(fixedDelayString = "${chainwatch.events.triage.interval-ms:600000}")
    @Transactional
    public void merge() {
        if (!properties.enabled()) {
            return;
        }
        int merged = mergeNow(Instant.now());
        if (merged > 0) {
            log.info("[EVENT_MERGE] merged {} duplicate high-risk event(s) into the oldest open event per wallet/rule",
                    merged);
        }
    }

    /** 스케줄과 분리된 실행 본체 (테스트에서 기준 시각을 주입해 호출). */
    @Transactional
    public int mergeNow(Instant now) {
        Map<String, List<DetectionEvent>> groups = detectionEventRepository.findHighRiskDuplicatesToMerge().stream()
                .collect(Collectors.groupingBy(
                        event -> event.getWalletAddress() + "|" + event.getEventType(),
                        LinkedHashMap::new,
                        Collectors.toList()));
        int merged = 0;
        for (List<DetectionEvent> duplicates : groups.values()) {
            merged += mergeGroup(duplicates, now);
        }
        if (merged > 0) {
            auditLogService.record(EventActivity.SYSTEM_ACTOR, null, AUDIT_ACTION, "DETECTION_EVENTS", "duplicates",
                    "고위험 중복 이벤트 " + merged + "건을 지갑·규칙별로 먼저 탐지된 이벤트에 병합");
        }
        return merged;
    }

    private int mergeGroup(List<DetectionEvent> duplicates, Instant now) {
        DetectionEvent first = duplicates.get(0);
        DetectionEvent representative = detectionEventRepository.findOpenByWalletAndTypeOldestFirst(
                        first.getWalletAddress(), first.getEventType(), List.of(RiskLevel.HIGH), PageRequest.of(0, 1))
                .stream()
                .findFirst()
                .orElse(null);
        if (representative == null) {
            return 0;
        }
        List<DetectionEvent> toMerge = new ArrayList<>(duplicates.stream()
                .filter(event -> !event.getId().equals(representative.getId()))
                .toList());
        if (toMerge.isEmpty()) {
            return 0;
        }
        toMerge.sort(Comparator.comparing(DetectionEvent::getDetectedAt).thenComparing(DetectionEvent::getId));

        int occurrences = toMerge.stream().mapToInt(event -> 1 + event.getRedetectionCount()).sum();
        Instant latest = toMerge.stream()
                .map(DetectionEvent::getLastDetectedAt)
                .max(Comparator.naturalOrder())
                .orElse(null);
        toMerge.forEach(event -> event.mergeInto(representative.getId(), now));
        representative.absorbDuplicates(occurrences, latest);
        detectionEventRepository.saveAll(toMerge);
        detectionEventRepository.save(representative);
        eventActivityRepository.save(new EventActivity(
                representative.getId(), EventActivity.SYSTEM_ACTOR, EventActivity.TYPE_MERGED,
                mergeDetail(toMerge)));
        return toMerge.size();
    }

    private static String mergeDetail(List<DetectionEvent> merged) {
        String ids = merged.stream()
                .limit(MAX_IDS_IN_DETAIL)
                .map(event -> "#" + event.getId())
                .collect(Collectors.joining(", "));
        String rest = merged.size() > MAX_IDS_IN_DETAIL ? " 외 " + (merged.size() - MAX_IDS_IN_DETAIL) + "건" : "";
        return "먼저 쌓여 있던 같은 지갑·규칙의 이벤트 " + merged.size() + "건을 이 이벤트로 합쳤습니다: " + ids + rest;
    }
}
