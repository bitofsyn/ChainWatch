package com.chainwatch.backend.casework.repository;

import com.chainwatch.backend.casework.domain.EventActivity;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface EventActivityRepository extends JpaRepository<EventActivity, Long> {

    List<EventActivity> findByEventIdOrderByCreatedAtDescIdDesc(Long eventId);

    /** 같은 거래의 재탐지가 이미 기록됐는지 (재전달·재수집 시 한 번만 남기기 위해 detail에 담긴 거래 해시로 확인). */
    boolean existsByEventIdAndTypeAndDetailContaining(Long eventId, String type, String detailFragment);
}
