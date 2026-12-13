package com.chainwatch.backend.auth.reset;

import com.chainwatch.backend.user.domain.UserAccount;
import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "password_reset_requests", indexes = {
        @Index(name = "idx_password_reset_lookup_created", columnList = "lookup_fingerprint,created_at"),
        @Index(name = "idx_password_reset_status_created", columnList = "status,created_at")
})
public class PasswordResetRequestEntity {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) private Long id;
    @ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name = "user_id") private UserAccount user;
    @Column(name = "lookup_fingerprint", nullable = false, length = 64) private String lookupFingerprint;
    @Column(name = "client_ip", length = 64) private String clientIp;
    @Enumerated(EnumType.STRING) @Column(nullable = false, length = 20) private PasswordResetStatus status;
    @Column(name = "created_at", nullable = false) private Instant createdAt;
    @Column(name = "expires_at", nullable = false) private Instant expiresAt;
    @Column(name = "reviewed_at") private Instant reviewedAt;
    @Column(name = "reviewed_by", length = 100) private String reviewedBy;
    @Column(name = "review_note", length = 500) private String reviewNote;

    protected PasswordResetRequestEntity() {}
    public PasswordResetRequestEntity(UserAccount user, String fingerprint, String clientIp, Instant now) {
        this.user = user; this.lookupFingerprint = fingerprint; this.clientIp = clientIp;
        this.status = PasswordResetStatus.PENDING; this.createdAt = now; this.expiresAt = now.plusSeconds(86400);
    }
    public void approve(String actor, Instant now) { status = PasswordResetStatus.APPROVED; reviewedBy = actor; reviewedAt = now; }
    public void reject(String actor, String note, Instant now) { status = PasswordResetStatus.REJECTED; reviewedBy = actor; reviewNote = note; reviewedAt = now; }
    public void expire() { status = PasswordResetStatus.EXPIRED; }
    public Long getId() { return id; } public UserAccount getUser() { return user; }
    public PasswordResetStatus getStatus() { return status; } public Instant getCreatedAt() { return createdAt; }
    public Instant getExpiresAt() { return expiresAt; } public Instant getReviewedAt() { return reviewedAt; }
    public String getReviewedBy() { return reviewedBy; } public String getReviewNote() { return reviewNote; }
}
