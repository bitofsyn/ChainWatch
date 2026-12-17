package com.chainwatch.backend.auth.reset;

import com.chainwatch.backend.common.web.ClientAddress;
import com.chainwatch.backend.common.web.ClientIpResolver;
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
    private final ClientIpResolver clientIpResolver;
    public PasswordResetRequestController(PasswordResetRequestService service, ClientIpResolver clientIpResolver) {
        this.service = service; this.clientIpResolver = clientIpResolver;
    }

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

    /** 여러 방문자가 함께 쓰는 주소는 IP별 요청 제한에 쓰지 않도록 null로 둔다. 계정별 제한은 그대로 적용된다. */
    private String clientIp(HttpServletRequest request) {
        ClientAddress client = clientIpResolver.resolve(request);
        return client.shared() ? null : client.value();
    }
}
