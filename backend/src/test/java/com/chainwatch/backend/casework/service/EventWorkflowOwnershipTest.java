package com.chainwatch.backend.casework.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.chainwatch.backend.audit.service.AuditLogService;
import com.chainwatch.backend.casework.repository.EventActivityRepository;
import com.chainwatch.backend.event.api.EventStatusUpdateRequest;
import com.chainwatch.backend.event.domain.DetectionEvent;
import com.chainwatch.backend.event.domain.EventStatus;
import com.chainwatch.backend.event.domain.EventType;
import com.chainwatch.backend.event.domain.RiskLevel;
import com.chainwatch.backend.event.repository.DetectionEventRepository;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.server.ResponseStatusException;

/** restrict-analysts-to-own-cases 설정: 담당자가 있는 이벤트는 그 담당자와 관리자만 바꾼다. */
class EventWorkflowOwnershipTest {

    private static final EventStatusUpdateRequest INVESTIGATE =
            new EventStatusUpdateRequest(EventStatus.INVESTIGATING, null, null, null, null);

    private final DetectionEventRepository events = mock(DetectionEventRepository.class);

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void analystCannotChangeAnEventAssignedToSomeoneElse() {
        assigned("alice");
        signIn("bob", "ROLE_ANALYST");

        assertThatThrownBy(() -> service(true).changeStatus(1L, INVESTIGATE))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        denied -> assertThat(denied.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN));
    }

    @Test
    void bulkChangeIsRefusedWhenAnyEventBelongsToSomeoneElse() {
        DetectionEvent mine = event("bob");
        DetectionEvent theirs = event("alice");
        when(events.findAllById(List.of(1L, 2L).stream().collect(java.util.stream.Collectors.toCollection(
                java.util.LinkedHashSet::new)))).thenReturn(List.of(mine, theirs));
        signIn("bob", "ROLE_ANALYST");

        assertThatThrownBy(() -> service(true).changeStatusInBulk(List.of(1L, 2L), INVESTIGATE))
                .isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void assigneeAdminAndUnassignedEventsAreAllowed() {
        DetectionEvent own = assigned("alice");
        signIn("alice", "ROLE_ANALYST");
        service(true).changeStatus(1L, INVESTIGATE);
        assertThat(own.getStatus()).isEqualTo(EventStatus.INVESTIGATING);

        DetectionEvent others = assigned("alice");
        signIn("root", "ROLE_ADMIN");
        service(true).changeStatus(1L, INVESTIGATE);
        assertThat(others.getStatus()).isEqualTo(EventStatus.INVESTIGATING);

        DetectionEvent unassigned = assigned(null);
        signIn("bob", "ROLE_ANALYST");
        service(true).changeStatus(1L, INVESTIGATE);
        assertThat(unassigned.getStatus()).isEqualTo(EventStatus.INVESTIGATING);
    }

    @Test
    void restrictionIsOffByDefault() {
        DetectionEvent event = assigned("alice");
        signIn("bob", "ROLE_ANALYST");

        service(false).changeStatus(1L, INVESTIGATE);

        assertThat(event.getStatus()).isEqualTo(EventStatus.INVESTIGATING);
    }

    private EventWorkflowService service(boolean restricted) {
        return new EventWorkflowService(
                events, mock(EventActivityRepository.class), mock(AuditLogService.class), restricted);
    }

    private DetectionEvent assigned(String assignee) {
        DetectionEvent event = event(assignee);
        when(events.findById(1L)).thenReturn(Optional.of(event));
        return event;
    }

    private static DetectionEvent event(String assignee) {
        DetectionEvent event = new DetectionEvent(
                EventType.LARGE_TRANSFER, RiskLevel.HIGH, 85, "요약", "0xwallet", Instant.now(), null);
        if (assignee != null) {
            event.applyStatusChange(EventStatus.ACKNOWLEDGED, assignee, null, null, null);
        }
        return event;
    }

    private static void signIn(String name, String role) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                name, "n/a", List.of(new SimpleGrantedAuthority(role))));
    }
}
