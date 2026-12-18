package com.chainwatch.backend.event.repository;

import com.chainwatch.backend.event.domain.DetectionEvent;
import com.chainwatch.backend.event.domain.EventStatus;
import com.chainwatch.backend.event.domain.EventType;
import com.chainwatch.backend.event.domain.RiskLevel;
import jakarta.persistence.criteria.Predicate;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.springframework.data.jpa.domain.Specification;

/** null 파라미터는 조건 자체를 생성하지 않아 DB 타입 추론 문제를 원천 차단한다. */
public final class DetectionEventSpecifications {

    private DetectionEventSpecifications() {
    }

    public static Specification<DetectionEvent> search(
            EventType eventType,
            RiskLevel riskLevel,
            EventStatus status,
            String wallet,
            String assignee,
            boolean unassignedOnly,
            String network,
            Instant from,
            Instant to
    ) {
        return (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (eventType != null) {
                predicates.add(cb.equal(root.get("eventType"), eventType));
            }
            if (riskLevel != null) {
                predicates.add(cb.equal(root.get("riskLevel"), riskLevel));
            }
            if (network != null && !network.isBlank()) {
                // 레거시 행(network=null)은 기본 체인으로 간주하므로, 기본 체인 필터는 null도 포함한다.
                if (network.equalsIgnoreCase(com.chainwatch.backend.transaction.domain.Transaction.DEFAULT_NETWORK)) {
                    predicates.add(cb.or(
                            root.get("network").isNull(),
                            cb.equal(cb.lower(root.get("network")), network.toLowerCase())
                    ));
                } else {
                    predicates.add(cb.equal(cb.lower(root.get("network")), network.toLowerCase()));
                }
            }
            if (status != null) {
                // status 컬럼은 nullable이고 null은 NEW로 간주하므로 NEW 필터는 null도 포함한다.
                if (status == EventStatus.NEW) {
                    predicates.add(cb.or(
                            root.get("status").isNull(),
                            cb.equal(root.get("status"), EventStatus.NEW)
                    ));
                } else {
                    predicates.add(cb.equal(root.get("status"), status));
                }
            }
            if (wallet != null && !wallet.isBlank()) {
                predicates.add(cb.equal(root.get("walletAddress"), wallet.trim().toLowerCase(java.util.Locale.ROOT)));
            }
            // 미할당 필터가 우선한다. assignee 컬럼은 nullable이며 빈 문자열도 미할당으로 본다.
            if (unassignedOnly) {
                predicates.add(cb.or(
                        root.get("assignee").isNull(),
                        cb.equal(cb.trim(root.get("assignee")), "")
                ));
            } else if (assignee != null && !assignee.isBlank()) {
                predicates.add(cb.equal(cb.lower(root.get("assignee")), assignee.toLowerCase()));
            }
            if (from != null) {
                predicates.add(cb.greaterThanOrEqualTo(root.get("detectedAt"), from));
            }
            if (to != null) {
                predicates.add(cb.lessThanOrEqualTo(root.get("detectedAt"), to));
            }
            return cb.and(predicates.toArray(Predicate[]::new));
        };
    }
}
