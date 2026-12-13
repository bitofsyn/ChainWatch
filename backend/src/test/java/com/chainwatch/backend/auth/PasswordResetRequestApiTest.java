package com.chainwatch.backend.auth;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.chainwatch.backend.security.JwtTokenProvider;
import com.chainwatch.backend.user.api.UserCreateRequest;
import com.chainwatch.backend.user.domain.UserRole;
import com.chainwatch.backend.user.service.UserService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest(properties = {"chainwatch.security.jwt-enabled=true",
        "chainwatch.security.jwt-secret=test-secret-key-for-reset-request-tests-0123456789"})
@AutoConfigureMockMvc
@Transactional
class PasswordResetRequestApiTest {
    @Autowired MockMvc mvc; @Autowired ObjectMapper json; @Autowired UserService users; @Autowired JwtTokenProvider jwt;

    @Test void publicResponseDoesNotRevealAccountExistence() throws Exception {
        submit("missing-" + UUID.randomUUID()).andExpect(status().isAccepted()).andExpect(content().string(""));
        submit("admin").andExpect(status().isAccepted()).andExpect(content().string(""));
    }

    @Test void approvalForcesChangeAndInvalidatesTemporarySessionAfterChange() throws Exception {
        String username = "reset-" + UUID.randomUUID();
        users.create(new UserCreateRequest(username, UserRole.VIEWER, "Reset user", "Original-password-123!"));
        submit(username).andExpect(status().isAccepted());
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
}
