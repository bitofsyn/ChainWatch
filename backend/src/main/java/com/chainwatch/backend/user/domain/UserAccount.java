package com.chainwatch.backend.user.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import java.time.Instant;

/**
 * 운영 콘솔 사용자 계정. 계정은 ADMIN이 발급하며 자가입은 없다.
 * 비밀번호는 DelegatingPasswordEncoder 포맷({bcrypt}... 등)으로만 저장한다.
 * 테이블명은 Postgres 예약어 user를 피해 user_accounts를 쓴다.
 */
@Entity
@Table(
        name = "user_accounts",
        indexes = {
                @Index(name = "idx_user_accounts_username", columnList = "username", unique = true)
        }
)
public class UserAccount {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 100, unique = true)
    private String username;

    @Column(name = "password_hash", nullable = false, length = 200)
    private String passwordHash;

    @Column(name = "current_password_fingerprint", length = 64)
    private String currentPasswordFingerprint;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private UserRole role;

    @Column(name = "display_name", length = 100)
    private String displayName;

    @Column(nullable = false)
    private boolean active = true;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Column(name = "last_login_at")
    private Instant lastLoginAt;

    /** 사용자별 JWT 세대. 비밀번호 복구 시 증가시켜 기존 Access Token만 선별 폐기한다. */
    @Column(name = "access_token_version")
    private Long accessTokenVersion;

    @Column(name = "password_change_required", nullable = false, columnDefinition = "boolean default false")
    private boolean passwordChangeRequired;

    protected UserAccount() {
    }

    public UserAccount(String username, String passwordHash, UserRole role, String displayName) {
        this.username = username;
        this.passwordHash = passwordHash;
        this.role = role;
        this.displayName = displayName;
        this.active = true;
    }

    @PrePersist
    void onCreate() {
        Instant now = Instant.now();
        this.createdAt = now;
        this.updatedAt = now;
    }

    @PreUpdate
    void onUpdate() {
        this.updatedAt = Instant.now();
    }

    public void changePassword(String newPasswordHash, String fingerprint) {
        this.passwordHash = newPasswordHash;
        this.currentPasswordFingerprint = fingerprint;
    }

    public void requirePasswordChange() { this.passwordChangeRequired = true; }

    public void completePasswordChange() { this.passwordChangeRequired = false; }

    public boolean isPasswordChangeRequired() { return passwordChangeRequired; }

    public void setCurrentPasswordFingerprint(String fingerprint) {
        this.currentPasswordFingerprint = fingerprint;
    }

    public void changeRole(UserRole newRole) {
        this.role = newRole;
    }

    public void changeDisplayName(String newDisplayName) {
        this.displayName = newDisplayName;
    }

    public void activate() {
        this.active = true;
    }

    public void deactivate() {
        this.active = false;
    }

    public void markLogin(Instant at) {
        this.lastLoginAt = at;
    }

    public long getAccessTokenVersion() {
        return accessTokenVersion == null ? 0L : accessTokenVersion;
    }

    public void invalidateAccessTokens() {
        this.accessTokenVersion = getAccessTokenVersion() + 1L;
    }

    public Long getId() {
        return id;
    }

    public String getUsername() {
        return username;
    }

    public String getPasswordHash() {
        return passwordHash;
    }

    public String getCurrentPasswordFingerprint() {
        return currentPasswordFingerprint;
    }

    public UserRole getRole() {
        return role;
    }

    public String getDisplayName() {
        return displayName;
    }

    public boolean isActive() {
        return active;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public Instant getLastLoginAt() {
        return lastLoginAt;
    }
}
