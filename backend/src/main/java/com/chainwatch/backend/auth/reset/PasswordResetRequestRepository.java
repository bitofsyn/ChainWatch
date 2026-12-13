package com.chainwatch.backend.auth.reset;

import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface PasswordResetRequestRepository extends JpaRepository<PasswordResetRequestEntity, Long> {
    long countByLookupFingerprintAndCreatedAtAfter(String fingerprint, Instant after);
    long countByClientIpAndCreatedAtAfter(String clientIp, Instant after);
    @Query("select r from PasswordResetRequestEntity r join fetch r.user where r.user is not null order by r.createdAt desc")
    List<PasswordResetRequestEntity> findReviewable();
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from PasswordResetRequestEntity r join fetch r.user where r.id = :id")
    Optional<PasswordResetRequestEntity> findLocked(@Param("id") Long id);
}
