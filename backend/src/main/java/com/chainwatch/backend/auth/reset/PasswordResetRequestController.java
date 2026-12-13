package com.chainwatch.backend.auth.reset;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
public class PasswordResetRequestController {
    private final PasswordResetRequestService service;
    public PasswordResetRequestController(PasswordResetRequestService service) { this.service = service; }

    @PostMapping("/api/auth/password-reset-requests")
    public ResponseEntity<Void> submit(@Valid @RequestBody PasswordResetDtos.Submit body, HttpServletRequest request) {
        service.submit(body.username(), clientIp(request));
        return ResponseEntity.accepted().cacheControl(CacheControl.noStore()).build();
    }

    @GetMapping("/api/admin/password-reset-requests")
    public List<PasswordResetDtos.View> list() { return service.list(); }

    @PatchMapping("/api/admin/password-reset-requests/{id}/approve")
    public ResponseEntity<PasswordResetDtos.Approval> approve(@PathVariable Long id, Authentication auth) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.approve(id, auth.getName()));
    }

    @PatchMapping("/api/admin/password-reset-requests/{id}/reject")
    public PasswordResetDtos.View reject(@PathVariable Long id, @Valid @RequestBody PasswordResetDtos.Reject body,
            Authentication auth) { return service.reject(id, auth.getName(), body.note()); }

    private static String clientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        String value = forwarded == null || forwarded.isBlank() ? request.getRemoteAddr() : forwarded.split(",")[0].trim();
        return value == null ? null : value.substring(0, Math.min(64, value.length()));
    }
}
