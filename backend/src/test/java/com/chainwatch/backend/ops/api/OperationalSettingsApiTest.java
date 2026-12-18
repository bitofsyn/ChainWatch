package com.chainwatch.backend.ops.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.chainwatch.backend.ops.domain.OperationalSettings;
import com.chainwatch.backend.ops.repository.OperationalSettingsRepository;
import com.chainwatch.backend.security.JwtTokenProvider;
import com.chainwatch.backend.user.domain.UserAccount;
import com.chainwatch.backend.user.domain.UserRole;
import com.chainwatch.backend.user.repository.UserAccountRepository;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;

/**
 * 운영 설정 API의 권한과 거부 응답. 운영 설정은 DB에 한 행만 있고 테스트 DB를 다른 테스트와 함께 쓰므로
 * 여기서는 값을 바꾸지 않는 요청(권한 거부·검증 실패·조회)만 보낸다. 저장 규칙은 OperationalSettingsServiceTest가 본다.
 */
@SpringBootTest(properties = {
        "chainwatch.security.jwt-enabled=true",
        "chainwatch.security.jwt-secret=test-secret-key-for-refresh-rotation-tests-0123456789"
})
@AutoConfigureMockMvc
class OperationalSettingsApiTest {

    private static final String SETTINGS_PATH = "/api/admin/operational-settings";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JwtTokenProvider jwtTokenProvider;

    @Autowired
    private UserAccountRepository userAccountRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private OperationalSettingsRepository repository;

    @Test
    void anonymousIsRejected() throws Exception {
        mockMvc.perform(get(SETTINGS_PATH)).andExpect(status().isUnauthorized());
        mockMvc.perform(patch(SETTINGS_PATH)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"collectorEnabled\":true}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void analystAndViewerCanNeitherReadNorChange() throws Exception {
        Instant storedBefore = storedUpdatedAt();
        for (UserRole role : List.of(UserRole.ANALYST, UserRole.VIEWER)) {
            String token = tokenFor(freshUser(role));

            mockMvc.perform(get(SETTINGS_PATH).header("Authorization", "Bearer " + token))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("FORBIDDEN"));
            mockMvc.perform(patch(SETTINGS_PATH)
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"collectorEnabled\":true}"))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        }

        assertThat(storedUpdatedAt()).isEqualTo(storedBefore);
    }

    @Test
    void adminReadShowsOnlyWhetherWebhooksAreSetNotTheirValues() throws Exception {
        // 웹훅 주소는 경로가 곧 비밀값이라 화면으로 다시 내려주지 않는다
        mockMvc.perform(get(SETTINGS_PATH).header("Authorization", "Bearer " + adminToken()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.collectorEnabled").isBoolean())
                .andExpect(jsonPath("$.notificationEnabled").isBoolean())
                .andExpect(jsonPath("$.minRiskScore").isNumber())
                .andExpect(jsonPath("$.slackConfigured").isBoolean())
                .andExpect(jsonPath("$.discordConfigured").isBoolean())
                .andExpect(jsonPath("$.slackWebhookUrl").doesNotExist())
                .andExpect(jsonPath("$.discordWebhookUrl").doesNotExist());
    }

    @Test
    void invalidUpdatesReturn400AndStoreNothing() throws Exception {
        Instant storedBefore = storedUpdatedAt();
        String adminToken = adminToken();

        for (String body : List.of(
                "{\"slackWebhookUrl\":\"https://hooks.example.test/fixture\"}",
                "{\"slackWebhookUrl\":\"http://hooks.slack.com/fixture\"}",
                "{\"slackWebhookUrl\":\"https://user:pass@hooks.slack.com/fixture\"}",
                "{\"slackWebhookUrl\":\"https://hooks.slack.com:8443/fixture\"}",
                "{\"slackWebhookUrl\":\"https://hooks.slack.com/fixture/" + "a".repeat(500) + "\"}",
                "{\"discordWebhookUrl\":\"https://hooks.slack.com/fixture\"}",
                "{\"discordWebhookUrl\":\"https://127.0.0.1/fixture\"}",
                "{\"minRiskScore\":-1}",
                "{\"minRiskScore\":101}",
                // 유효한 값과 섞여 있어도 일부만 반영되지 않는다
                "{\"minRiskScore\":55,\"discordWebhookUrl\":\"https://localhost/fixture\"}")) {
            mockMvc.perform(patch(SETTINGS_PATH)
                            .header("Authorization", "Bearer " + adminToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("BAD_REQUEST"));
        }

        assertThat(storedUpdatedAt()).isEqualTo(storedBefore);
    }

    @Test
    void malformedBodyReturns400() throws Exception {
        for (String body : List.of("", "{", "{\"minRiskScore\":\"high\"}", "{\"collectorEnabled\":\"maybe\"}")) {
            mockMvc.perform(patch(SETTINGS_PATH)
                            .header("Authorization", "Bearer " + adminToken())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body))
                    .andExpect(status().isBadRequest());
        }
    }

    /** 저장된 행의 변경 시각(행이 없으면 null). 요청 전후로 같으면 아무것도 저장되지 않은 것이다. */
    private Instant storedUpdatedAt() {
        return repository.findById(OperationalSettings.SINGLETON_ID)
                .map(OperationalSettings::getUpdatedAt)
                .orElse(null);
    }

    /**
     * 관리자 계정을 새로 만들면 "마지막 활성 관리자" 규칙을 보는 다른 테스트에 영향을 주므로,
     * 초기 admin 계정을 바꾸지 않고 토큰만 발급해 쓴다.
     */
    private String adminToken() {
        return tokenFor(userAccountRepository.findByUsername("admin").orElseThrow());
    }

    private String tokenFor(UserAccount user) {
        return jwtTokenProvider.createToken(
                user.getUsername(), List.of(user.getRole().authority()), user.getAccessTokenVersion());
    }

    private UserAccount freshUser(UserRole role) {
        String username = "opssettings-" + UUID.randomUUID().toString().substring(0, 8);
        return userAccountRepository.save(new UserAccount(
                username, passwordEncoder.encode("ops-settings-password"), role, "ops settings api test"));
    }
}
