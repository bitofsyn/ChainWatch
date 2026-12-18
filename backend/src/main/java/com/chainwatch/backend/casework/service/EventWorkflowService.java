package com.chainwatch.backend.casework.service;

import com.chainwatch.backend.audit.service.AuditLogService;
import com.chainwatch.backend.casework.domain.EventActivity;
import com.chainwatch.backend.casework.repository.EventActivityRepository;
import com.chainwatch.backend.common.exception.ResourceNotFoundException;
import com.chainwatch.backend.event.api.EventStatusUpdateRequest;
import com.chainwatch.backend.event.domain.DetectionEvent;
import com.chainwatch.backend.event.domain.EventStatus;
import com.chainwatch.backend.event.repository.DetectionEventRepository;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 분석가의 이벤트 처리(상태 변경, 담당자 지정, 코멘트, 일괄 처리)를 수행하고
 * 그 내용을 이벤트 처리 이력으로 남긴다.
 */
@Service
public class EventWorkflowService {

    public static final int MAX_BULK_SIZE = 200;

    private static final String AUDIT_ACTION_STATUS_CHANGE = "EVENT_STATUS_CHANGE";
    private static final String AUDIT_ACTION_BULK_STATUS_CHANGE = "EVENT_BULK_STATUS_CHANGE";
    private static final String AUDIT_TARGET_TYPE_EVENT = "DETECTION_EVENT";

    private static final Map<EventStatus, String> STATUS_LABELS = Map.of(
            EventStatus.NEW, "신규",
            EventStatus.ACKNOWLEDGED, "접수",
            EventStatus.INVESTIGATING, "조사중",
            EventStatus.RESOLVED, "해결",
            EventStatus.FALSE_POSITIVE, "오탐 종결"
    );

    private final DetectionEventRepository detectionEventRepository;
    private final EventActivityRepository activityRepository;
    private final AuditLogService auditLogService;
    /** true면 분석가는 미배정이거나 자신에게 배정된 이벤트만 바꿀 수 있다. 관리자는 제한받지 않는다. */
    private final boolean restrictAnalystsToOwnCases;

    public EventWorkflowService(
            DetectionEventRepository detectionEventRepository,
            EventActivityRepository activityRepository,
            AuditLogService auditLogService,
            @org.springframework.beans.factory.annotation.Value(
                    "${chainwatch.casework.restrict-analysts-to-own-cases:false}") boolean restrictAnalystsToOwnCases
    ) {
        this.restrictAnalystsToOwnCases = restrictAnalystsToOwnCases;
        this.detectionEventRepository = detectionEventRepository;
        this.activityRepository = activityRepository;
        this.auditLogService = auditLogService;
    }

    /** 일괄 처리 결과. missingIds는 존재하지 않아 건너뛴 이벤트. */
    public record BulkResult(int updated, List<Long> missingIds) {
    }

    @Transactional
    public DetectionEvent changeStatus(Long id, EventStatusUpdateRequest request) {
        DetectionEvent event = detectionEventRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Detection event not found: " + id));
        EventStatus previousStatus = event.getStatus();
        apply(event, request);
        auditLogService.record(
                AUDIT_ACTION_STATUS_CHANGE,
                AUDIT_TARGET_TYPE_EVENT,
                String.valueOf(id),
                previousStatus + " -> " + request.status()
                        + (request.assignee() != null ? ", assignee=" + request.assignee() : "")
        );
        return event;
    }

    /** 여러 이벤트에 같은 상태 변경을 적용한다. 사유 검증 실패는 전체를 되돌린다(부분 적용 없음). */
    @Transactional
    public BulkResult changeStatusInBulk(List<Long> ids, EventStatusUpdateRequest request) {
        Set<Long> uniqueIds = new LinkedHashSet<>(ids);
        if (uniqueIds.isEmpty()) {
            throw new IllegalArgumentException("ids must not be empty");
        }
        if (uniqueIds.size() > MAX_BULK_SIZE) {
            throw new IllegalArgumentException("한 번에 처리할 수 있는 이벤트는 최대 " + MAX_BULK_SIZE + "건입니다.");
        }
        List<DetectionEvent> events = detectionEventRepository.findAllById(uniqueIds);
        List<Long> missing = new ArrayList<>(uniqueIds);
        for (DetectionEvent event : events) {
            apply(event, request);
            missing.remove(event.getId());
        }
        auditLogService.record(
                AUDIT_ACTION_BULK_STATUS_CHANGE,
                AUDIT_TARGET_TYPE_EVENT,
                events.size() + " events",
                "-> " + request.status()
                        + (request.assignee() != null ? ", assignee=" + request.assignee() : "")
                        + ", ids=" + events.stream().map(DetectionEvent::getId).toList()
        );
        return new BulkResult(events.size(), missing);
    }

    @Transactional
    public EventActivity addComment(Long eventId, String text) {
        if (!detectionEventRepository.existsById(eventId)) {
            throw new ResourceNotFoundException("Detection event not found: " + eventId);
        }
        return activityRepository.save(
                new EventActivity(eventId, CurrentActor.name(), EventActivity.TYPE_COMMENT, text.strip()));
    }

    @Transactional(readOnly = true)
    public List<EventActivity> activities(Long eventId) {
        return activityRepository.findByEventIdOrderByCreatedAtDescIdDesc(eventId);
    }

    /** 도메인 규칙으로 상태를 바꾸고, 실제로 달라진 항목만 처리 이력에 남긴다. */
    private void apply(DetectionEvent event, EventStatusUpdateRequest request) {
        EventStatus previousStatus = event.getStatus();
        String previousAssignee = event.getAssignee();
        String previousNotes = event.getNotes();
        requireMayChange(event);

        event.applyStatusChange(
                request.status(),
                request.assignee(),
                request.resolutionReason(),
                request.falsePositiveReason(),
                request.notes()
        );

        String actor = CurrentActor.name();
        if (previousStatus != event.getStatus()) {
            String detail = label(previousStatus) + " → " + label(event.getStatus());
            if (event.getStatus() == EventStatus.RESOLVED) {
                detail += " · 사유: " + event.getResolutionReason();
            } else if (event.getStatus() == EventStatus.FALSE_POSITIVE) {
                detail += " · 사유: " + event.getFalsePositiveReason();
            } else if (previousStatus == EventStatus.RESOLVED || previousStatus == EventStatus.FALSE_POSITIVE) {
                detail += " · 재오픈 (이전 종결 사유 해제)";
            }
            activityRepository.save(new EventActivity(event.getId(), actor, EventActivity.TYPE_STATUS, detail));
        }
        if (!Objects.equals(previousAssignee, event.getAssignee())) {
            activityRepository.save(new EventActivity(event.getId(), actor, EventActivity.TYPE_ASSIGNMENT,
                    orUnassigned(previousAssignee) + " → " + orUnassigned(event.getAssignee())));
        }
        if (event.getNotes() != null && !Objects.equals(previousNotes, event.getNotes())) {
            activityRepository.save(
                    new EventActivity(event.getId(), actor, EventActivity.TYPE_COMMENT, event.getNotes()));
        }
    }

    private static String label(EventStatus status) {
        return STATUS_LABELS.getOrDefault(status, String.valueOf(status));
    }

    private static String orUnassigned(String assignee) {
        return assignee == null || assignee.isBlank() ? "미지정" : assignee;
    }

    /**
     * 담당자가 있는 이벤트를 다른 분석가가 종결하거나 가져가지 못하게 한다(설정으로 켠 경우).
     * 인증이 없는 개발 모드와 관리자는 그대로 통과한다.
     */
    private void requireMayChange(DetectionEvent event) {
        if (!restrictAnalystsToOwnCases) {
            return;
        }
        String assignee = event.getAssignee();
        if (assignee == null || assignee.isBlank()) {
            return;
        }
        var authentication = org.springframework.security.core.context.SecurityContextHolder
                .getContext().getAuthentication();
        if (authentication == null
                || authentication instanceof org.springframework.security.authentication.AnonymousAuthenticationToken) {
            return;
        }
        boolean admin = authentication.getAuthorities().stream()
                .anyMatch(authority -> "ROLE_ADMIN".equals(authority.getAuthority()));
        if (!admin && !assignee.equals(authentication.getName())) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.FORBIDDEN,
                    "다른 담당자에게 배정된 이벤트(#" + event.getId() + ")입니다. 관리자에게 재배정을 요청하세요.");
        }
    }
}
