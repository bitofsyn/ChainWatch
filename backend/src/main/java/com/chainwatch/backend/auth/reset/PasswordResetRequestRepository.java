package com.chainwatch.backend.auth.reset;

import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface PasswordResetRequestRepository extends JpaRepository<PasswordResetRequestEntity, Long> {
    long countByLookupFingerprintAndCreatedAtAfter(String fingerprint, Instant after);
    long countByClientIpAndCreatedAtAfter(String clientIp, Instant after);
    long countByClientIpIsNullAndCreatedAtAfter(Instant after);
    long countByCreatedAtAfter(Instant after);
    long countByUserIdAndStatus(Long userId, PasswordResetStatus status);
    boolean existsByUserIdAndStatusAndExpiresAtAfter(Long userId, PasswordResetStatus status, Instant now);
    @Modifying
    @Query("update PasswordResetRequestEntity r set r.status = :expired "
            + "where r.status = :pending and r.expiresAt <= :now")
    int expirePending(@Param("now") Instant now, @Param("pending") PasswordResetStatus pending,
            @Param("expired") PasswordResetStatus expired);
    @Modifying
    @Query("update PasswordResetRequestEntity r set r.status = :expired "
            + "where r.user.id = :userId and r.status = :pending and r.expiresAt <= :now")
    int expirePendingForUser(@Param("userId") Long userId, @Param("now") Instant now,
            @Param("pending") PasswordResetStatus pending, @Param("expired") PasswordResetStatus expired);
    @Modifying
    @Query("update PasswordResetRequestEntity r set r.status = :cancelled, r.reviewedAt = :now, "
            + "r.reviewedBy = :actor, r.reviewNote = :note "
            + "where r.user.id = :userId and r.status = :pending")
    int cancelPendingForUser(@Param("userId") Long userId, @Param("now") Instant now,
            @Param("actor") String actor, @Param("note") String note,
            @Param("pending") PasswordResetStatus pending, @Param("cancelled") PasswordResetStatus cancelled);
    @Modifying
    @Query("update PasswordResetRequestEntity r set r.status = :cancelled, r.reviewedAt = :now, "
            + "r.reviewedBy = :actor, r.reviewNote = :note "
            + "where r.user.id = :userId and r.status = :pending and r.id <> :keepId")
    int cancelPendingForUserExcept(@Param("userId") Long userId, @Param("keepId") Long keepId,
            @Param("now") Instant now, @Param("actor") String actor, @Param("note") String note,
            @Param("pending") PasswordResetStatus pending, @Param("cancelled") PasswordResetStatus cancelled);
    @Query("select r from PasswordResetRequestEntity r join fetch r.user where r.user is not null order by r.createdAt desc")
    List<PasswordResetRequestEntity> findReviewable();
    @Query("select r.user.id from PasswordResetRequestEntity r where r.id = :id")
    Optional<Long> findUserId(@Param("id") Long id);
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from PasswordResetRequestEntity r join fetch r.user where r.id = :id")
    Optional<PasswordResetRequestEntity> findLocked(@Param("id") Long id);
}
