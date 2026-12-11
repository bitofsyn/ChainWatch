package com.chainwatch.backend.auth;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.chainwatch.backend.user.domain.UserRole;
import com.chainwatch.backend.user.service.PasswordChangeService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest(properties = {
        "chainwatch.security.jwt-enabled=true",
        "chainwatch.security.jwt-secret=test-secret-key-for-password-change-tests-0123456789"
})
@AutoConfigureMockMvc
@Transactional
class PasswordChangeApiTest {

    @Autowired MockMvc mockMvc;
    @Autowired ObjectMapper objectMapper;
    @Autowired PasswordChangeService passwordChanges;

    @Test
    void everyRoleCanChangeOwnPasswordAndAllPreviousTokensAreInvalidated() throws Exception {
        for (UserRole role : UserRole.values()) {
            String username = createUser(role, "Current-password-123!");
            JsonNode login = login(username, "Current-password-123!");
            String accessToken = login.get("accessToken").asText();
            String refreshToken = login.get("refreshToken").asText();

            mockMvc.perform(patch("/api/auth/password")
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"currentPassword":"Current-password-123!", "newPassword":"Changed-password-456!"}
                                    """))
                    .andExpect(status().isNoContent());

            mockMvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isUnauthorized());
            mockMvc.perform(post("/api/auth/refresh")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"refreshToken\":\"" + refreshToken + "\"}"))
                    .andExpect(status().isUnauthorized());
            mockMvc.perform(post("/api/auth/login")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"username\":\"" + username
                                    + "\",\"password\":\"Changed-password-456!\"}"))
                    .andExpect(status().isOk());
        }
    }

    @Test
    void wrongCurrentPasswordReturnsSpecificErrorWithoutEndingValidSession() throws Exception {
        String username = createUser(UserRole.VIEWER, "Current-password-123!");
        String accessToken = login(username, "Current-password-123!").get("accessToken").asText();

        mockMvc.perform(patch("/api/auth/password")
                        .header("Authorization", "Bearer " + accessToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"currentPassword":"not-the-current-password", "newPassword":"Changed-password-456!"}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("CURRENT_PASSWORD_MISMATCH"));

        mockMvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + accessToken))
                .andExpect(status().isOk());
    }

    @Test
    void recentlyUsedPasswordIsRejectedByExistingPasswordPolicy() throws Exception {
        String username = createUser(UserRole.ANALYST, "Original-password-123!");
        String firstAccessToken = login(username, "Original-password-123!").get("accessToken").asText();
        change(firstAccessToken, "Original-password-123!", "Changed-password-456!")
                .andExpect(status().isNoContent());

        String secondAccessToken = login(username, "Changed-password-456!").get("accessToken").asText();
        change(secondAccessToken, "Changed-password-456!", "Original-password-123!")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("PASSWORD_POLICY_VIOLATION"));
    }

    private org.springframework.test.web.servlet.ResultActions change(
            String accessToken, String currentPassword, String newPassword) throws Exception {
        return mockMvc.perform(patch("/api/auth/password")
                .header("Authorization", "Bearer " + accessToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"currentPassword\":\"" + currentPassword
                        + "\",\"newPassword\":\"" + newPassword + "\"}"));
    }

    private String createUser(UserRole role, String password) {
        String username = "password-" + role.name().toLowerCase() + "-" + UUID.randomUUID();
        passwordChanges.create(username, password, role, role.name());
        return username;
    }

    private JsonNode login(String username, String password) throws Exception {
        String body = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"" + username + "\",\"password\":\"" + password + "\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(body);
    }
}
