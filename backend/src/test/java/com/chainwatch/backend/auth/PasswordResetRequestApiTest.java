package com.chainwatch.backend.auth;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.chainwatch.backend.security.JwtTokenProvider;
import com.chainwatch.backend.auth.reset.PasswordResetRequestRepository;
import com.chainwatch.backend.auth.reset.PasswordResetRequestService;
import com.chainwatch.backend.auth.reset.PasswordResetStatus;
import com.chainwatch.backend.auth.reset.PasswordResetRequestEntity;
import com.chainwatch.backend.user.api.UserCreateRequest;
import com.chainwatch.backend.user.domain.UserRole;
import com.chainwatch.backend.user.service.UserService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(properties = {"chainwatch.security.jwt-enabled=true",
        "chainwatch.security.jwt-secret=test-secret-key-for-reset-request-tests-0123456789"})
@AutoConfigureMockMvc
class PasswordResetRequestApiTest {
    @Autowired MockMvc mvc; @Autowired ObjectMapper json; @Autowired UserService users; @Autowired JwtTokenProvider jwt;
    @Autowired PasswordResetRequestService resetRequests;
    @Autowired PasswordResetRequestRepository resetRequestRepository;
    @Autowired com.chainwatch.backend.user.repository.UserAccountRepository accountRepository;

    @Test void publicResponseDoesNotRevealAccountExistence() throws Exception {
        submit("missing-" + UUID.randomUUID()).andExpect(status().isAccepted()).andExpect(content().string(""));
        submit("admin").andExpect(status().isAccepted()).andExpect(content().string(""));
    }

    @Test void repeatedAndConcurrentRequestsCreateOnlyOneLivePendingRequest() throws Exception {
        String username = "duplicate-reset-" + UUID.randomUUID();
        long userId = users.create(new UserCreateRequest(
                username, UserRole.ANALYST, "Duplicate reset", "Original-password-123!"))
                .user().id();
        resetRequests.submit(username, "192.0.2.10");
        resetRequests.submit(username, "192.0.2.10");
        org.assertj.core.api.Assertions.assertThat(resetRequestRepository.countByUserIdAndStatus(
                userId, PasswordResetStatus.PENDING)).isEqualTo(1);

        String concurrentUsername = "concurrent-reset-" + UUID.randomUUID();
        long concurrentUserId = users.create(new UserCreateRequest(
                concurrentUsername, UserRole.VIEWER, "Concurrent reset", "Original-password-456!"))
                .user().id();
        CountDownLatch start = new CountDownLatch(1);
        CompletableFuture<Void> first = CompletableFuture.runAsync(() -> submitAfter(start, concurrentUsername));
        CompletableFuture<Void> second = CompletableFuture.runAsync(() -> submitAfter(start, concurrentUsername));
        start.countDown();
        CompletableFuture.allOf(first, second).join();
        org.assertj.core.api.Assertions.assertThat(resetRequestRepository.countByUserIdAndStatus(
                concurrentUserId, PasswordResetStatus.PENDING)).isEqualTo(1);
    }

    @Test void approvalForcesChangeAndInvalidatesTemporarySessionAfterChange() throws Exception {
        String username = "reset-" + UUID.randomUUID();
        users.create(new UserCreateRequest(username, UserRole.VIEWER, "Reset user", "Original-password-123!"));
        submit(username).andExpect(status().isAccepted());
        var account = accountRepository.findByUsername(username).orElseThrow();
        long duplicateId = resetRequestRepository.save(new PasswordResetRequestEntity(
                account, "duplicate-history-lookup", "192.0.2.30", java.time.Instant.now())).getId();
        String admin = jwt.createToken("admin", List.of("ROLE_ADMIN"));
        String list = mvc.perform(get("/api/admin/password-reset-requests").header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        JsonNode item = json.readTree(list).findValues("username").stream()
                .filter(node -> node.asText().equals(username)).findFirst().orElseThrow();
        JsonNode array = json.readTree(list); long id = 0;
        for (JsonNode row : array) if (row.get("username").asText().equals(item.asText())) id = row.get("id").asLong();
        String approved = mvc.perform(patch("/api/admin/password-reset-requests/" + id + "/approve")
                        .header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andReturn().getResponse().getContentAsString();
        String temporary = json.readTree(approved).get("temporaryPassword").asText();
        org.assertj.core.api.Assertions.assertThat(resetRequestRepository.findById(id).orElseThrow().getStatus())
                .isEqualTo(PasswordResetStatus.APPROVED);
        mvc.perform(patch("/api/admin/password-reset-requests/" + id + "/approve")
                        .header("Authorization", "Bearer " + admin))
                .andExpect(status().isConflict());
        org.assertj.core.api.Assertions.assertThat(resetRequestRepository.findById(duplicateId).orElseThrow().getStatus())
                .isEqualTo(PasswordResetStatus.CANCELLED);
        mvc.perform(patch("/api/admin/password-reset-requests/" + duplicateId + "/approve")
                        .header("Authorization", "Bearer " + admin))
                .andExpect(status().isConflict());
        JsonNode login = login(username, temporary);
        String access = login.get("accessToken").asText();
        mvc.perform(get("/api/events").header("Authorization", "Bearer " + access)).andExpect(status().isForbidden());
        mvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + access))
                .andExpect(status().isOk()).andExpect(jsonPath("$.passwordChangeRequired").value(true));
        mvc.perform(patch("/api/auth/password").header("Authorization", "Bearer " + access)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currentPassword\":\"" + temporary + "\",\"newPassword\":\"Final-password-456!\"}"))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + access)).andExpect(status().isUnauthorized());
        login(username, "Final-password-456!");
    }

    private org.springframework.test.web.servlet.ResultActions submit(String username) throws Exception {
        return mvc.perform(post("/api/auth/password-reset-requests").contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"" + username + "\"}"));
    }
    private JsonNode login(String username, String password) throws Exception {
        return json.readTree(mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"" + username + "\",\"password\":\"" + password + "\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    }

    private void submitAfter(CountDownLatch start, String username) {
        try { start.await(); resetRequests.submit(username, "192.0.2.20"); }
        catch (InterruptedException exception) { Thread.currentThread().interrupt(); throw new RuntimeException(exception); }
    }

}
