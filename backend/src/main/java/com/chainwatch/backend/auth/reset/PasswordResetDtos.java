package com.chainwatch.backend.auth.reset;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Instant;

public final class PasswordResetDtos {
    private PasswordResetDtos() {}
    public record Submit(@NotBlank @Size(max=100) String username) {}
    public record Reject(@Size(max=500) String note) {}
    public record View(Long id, String username, String displayName, String status, Instant createdAt,
            Instant expiresAt, Instant reviewedAt, String reviewedBy, String reviewNote) {
        static View from(PasswordResetRequestEntity r) {
            return new View(r.getId(), r.getUser().getUsername(), r.getUser().getDisplayName(), r.getStatus().name(),
                    r.getCreatedAt(), r.getExpiresAt(), r.getReviewedAt(), r.getReviewedBy(), r.getReviewNote());
        }
    }
    public record Approval(View request, String temporaryPassword) {}
}
