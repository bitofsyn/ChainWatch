package com.chainwatch.backend.detection.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.chainwatch.backend.audit.domain.AuditLog;
import com.chainwatch.backend.audit.repository.AuditLogRepository;
import com.chainwatch.backend.detection.config.DetectionAddressLists;
import com.chainwatch.backend.detection.config.DetectionThresholds;
import com.chainwatch.backend.detection.domain.DetectionThresholdSettings;
import com.chainwatch.backend.detection.repository.DetectionThresholdSettingsRepository;
import com.chainwatch.backend.detection.rule.LargeTransferDetectionRule;
import com.chainwatch.backend.detection.service.DetectionThresholdSettingsService;
import com.chainwatch.backend.security.JwtTokenProvider;
import com.chainwatch.backend.transaction.domain.Transaction;
import com.chainwatch.backend.user.domain.UserAccount;
import com.chainwatch.backend.user.domain.UserRole;
import com.chainwatch.backend.user.repository.UserAccountRepository;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/**
 * PATCH /api/detection/rules/thresholds 를 요청 경로 전체로 확인한다(권한, 400 응답, 저장, 즉시 반영, 감사 로그).
 *
 * <p>탐지 기준은 DB에 한 행만 있고 테스트 DB는 다른 테스트와 함께 쓴다. 바뀐 값이 남으면 뒤에 도는
 * 탐지 테스트가 깨지므로, 매 테스트 뒤에 행을 지우고 서비스가 yml 값을 다시 읽게 한다.
 */
@SpringBootTest(properties = {
        "chainwatch.security.jwt-enabled=true",
        "chainwatch.security.jwt-secret=test-secret-key-for-refresh-rotation-tests-0123456789"
})
@AutoConfigureMockMvc
class DetectionThresholdApiTest {

    private static final String THRESHOLDS_PATH = "/api/detection/rules/thresholds";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JwtTokenProvider jwtTokenProvider;

    @Autowired
    private UserAccountRepository userAccountRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private DetectionThresholdSettingsService thresholdSettingsService;

    @Autowired
    private DetectionThresholdSettingsRepository thresholdSettingsRepository;

    @Autowired
    private AuditLogRepository auditLogRepository;

    @Autowired
    private LargeTransferDetectionRule largeTransferRule;

    private DetectionThresholds thresholdsBefore;
    private DetectionAddressLists addressesBefore;

    @BeforeEach
    void rememberCurrentSettings() {
        // 다른 테스트가 남긴 행이 있으면 이 테스트의 정리 단계가 그 값을 지우게 되므로 전제를 확인한다
        assertThat(thresholdSettingsRepository.findById(DetectionThresholdSettings.SINGLETON_ID)).isEmpty();
        thresholdsBefore = thresholdSettingsService.current();
        addressesBefore = thresholdSettingsService.currentAddresses();
    }

    @AfterEach
    void restoreYmlDefaults() {
        thresholdSettingsRepository.deleteAll();
        // 서비스는 @Transactional 프록시라서 실제 객체를 꺼내 기동 시 로딩을 다시 실행한다
        Object target = AopTestUtils.getUltimateTargetObject(thresholdSettingsService);
        ReflectionTestUtils.invokeMethod(target, "load");
        // load()는 행이 없을 때 변경 이력을 지우지 않으므로 직접 비운다
        ((AtomicReference<?>) ReflectionTestUtils.getField(target, "meta")).set(null);
        assertThat(thresholdSettingsService.current()).isEqualTo(thresholdsBefore);
        assertThat(thresholdSettingsService.currentAddresses()).isEqualTo(addressesBefore);
    }

    @Test
    void anonymousPatchReturns401() throws Exception {
        mockMvc.perform(patch(THRESHOLDS_PATH)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"largeTransferThresholdEth\":1}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

        assertNothingChanged();
    }

    @Test
    void analystAndViewerPatchReturns403() throws Exception {
        for (UserRole role : List.of(UserRole.ANALYST, UserRole.VIEWER)) {
            patchAs(tokenFor(freshUser(role)), "{\"largeTransferThresholdEth\":1}")
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        }

        assertNothingChanged();
    }

    @Test
    void analystCanStillReadRules() throws Exception {
        mockMvc.perform(get("/api/detection/rules")
                        .header("Authorization", "Bearer " + tokenFor(freshUser(UserRole.ANALYST))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.thresholds.rapidTransferThresholdCount")
                        .value(thresholdsBefore.rapidTransferThresholdCount()))
                .andExpect(jsonPath("$.thresholdsUpdatedBy").doesNotExist());
    }

    @Test
    void adminUpdateIsPersistedAppliedAndAudited() throws Exception {
        Transaction transaction = new Transaction(
                "0xtx", "0xfrom", "0xto", new BigDecimal("150"), BigDecimal.ZERO, 100L, Instant.now(), null);
        // 기본 기준(100 ETH)에서는 150 ETH 거래가 발화한다
        assertThat(largeTransferRule.evaluate(transaction)).isPresent();
        String watched = "0x" + "c".repeat(40);
        Instant startedAt = Instant.now().minusSeconds(1);

        patchAs(adminToken(), """
                {"largeTransferThresholdEth":250.5,"ruleCooldownMinutes":45,"watchlistAddresses":["%s"]}
                """.formatted(watched.toUpperCase().replace("0X", "0x")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.thresholds.largeTransferThresholdEth").value(250.5))
                .andExpect(jsonPath("$.thresholds.ruleCooldownMinutes").value(45))
                // 보내지 않은 필드는 그대로
                .andExpect(jsonPath("$.thresholds.rapidTransferThresholdCount")
                        .value(thresholdsBefore.rapidTransferThresholdCount()))
                .andExpect(jsonPath("$.watchlistAddresses.length()").value(1))
                .andExpect(jsonPath("$.watchlistAddresses[0]").value(watched))
                .andExpect(jsonPath("$.thresholdsUpdatedBy").value("admin"));

        // 저장: 재기동 뒤에도 남도록 DB 행에 들어갔는지
        DetectionThresholdSettings stored =
                thresholdSettingsRepository.findById(DetectionThresholdSettings.SINGLETON_ID).orElseThrow();
        assertThat(stored.toThresholds().largeTransferThresholdEth()).isEqualByComparingTo("250.5");
        assertThat(stored.toThresholds().ruleCooldownMinutes()).isEqualTo(45);
        assertThat(stored.toAddressLists().watchlistAddresses()).containsExactly(watched);
        assertThat(stored.toAddressLists().exchangeAddresses()).isEqualTo(addressesBefore.exchangeAddresses());
        assertThat(stored.getUpdatedBy()).isEqualTo("admin");

        // 즉시 반영: 같은 거래가 새 기준(250.5 ETH)에서는 발화하지 않는다
        assertThat(largeTransferRule.evaluate(transaction)).isEmpty();
        mockMvc.perform(get("/api/detection/rules").header("Authorization", "Bearer " + adminToken()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rules[0].threshold").value("250.5 ETH 이상"));

        // 감사 로그
        AuditLog audit = auditLogRepository
                .findByActorAndAction("admin", "DETECTION_THRESHOLD_UPDATE",
                        PageRequest.of(0, 1, Sort.by(Sort.Direction.DESC, "id")))
                .getContent().get(0);
        assertThat(audit.getCreatedAt()).isAfterOrEqualTo(startedAt);
        assertThat(audit.getRole()).isEqualTo("ROLE_ADMIN");
        assertThat(audit.getDetail())
                .contains("largeTransferThresholdEth")
                .contains("ruleCooldownMinutes 30→45")
                .contains("watchlistAddresses");
    }

    @Test
    void invalidValuesReturn400AndChangeNothing() throws Exception {
        String adminToken = adminToken();

        for (String body : List.of(
                "{\"largeTransferThresholdEth\":0}",
                "{\"largeTransferThresholdEth\":-1}",
                "{\"largeTransferThresholdEth\":1000000000.1}",
                "{\"exchangeFlowThresholdEth\":0}",
                "{\"exchangeFlowThresholdEth\":-0.5}",
                "{\"exchangeFlowThresholdEth\":1e12}",
                "{\"rapidTransferThresholdCount\":1}",
                "{\"rapidTransferThresholdCount\":100001}",
                "{\"rapidTransferWindowMinutes\":0}",
                "{\"rapidTransferWindowMinutes\":1441}",
                "{\"fanOutThresholdRecipients\":-3}",
                "{\"fanOutThresholdRecipients\":100001}",
                "{\"fanOutWindowMinutes\":0}",
                "{\"fanOutWindowMinutes\":1441}",
                "{\"ruleCooldownMinutes\":-1}",
                "{\"ruleCooldownMinutes\":10081}",
                "{\"watchlistAddresses\":[\"not-an-address\"]}",
                "{\"exchangeAddresses\":[\"0x1234\"]}",
                // 유효한 값과 섞여 있어도 일부만 반영되지 않는다
                "{\"largeTransferThresholdEth\":500,\"rapidTransferThresholdCount\":0}")) {
            patchAs(adminToken, body)
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("BAD_REQUEST"));
        }

        assertNothingChanged();
    }

    @Test
    void malformedBodiesReturn400NotServerError() throws Exception {
        String adminToken = adminToken();

        for (String body : List.of(
                "",
                "{",
                "[]",
                "{\"largeTransferThresholdEth\":\"many\"}",
                "{\"rapidTransferThresholdCount\":99999999999}",
                "{\"rapidTransferWindowMinutes\":99999999999999999999}",
                "{\"watchlistAddresses\":\"0xabc\"}",
                "{\"watchlistAddresses\":[{}]}")) {
            patchAs(adminToken, body).andExpect(status().isBadRequest());
        }

        assertNothingChanged();
    }

    private void assertNothingChanged() {
        assertThat(thresholdSettingsRepository.findById(DetectionThresholdSettings.SINGLETON_ID)).isEmpty();
        assertThat(thresholdSettingsService.current()).isEqualTo(thresholdsBefore);
        assertThat(thresholdSettingsService.currentAddresses()).isEqualTo(addressesBefore);
        assertThat(thresholdSettingsService.lastUpdate()).isNull();
    }

    private ResultActions patchAs(String token, String body) throws Exception {
        return mockMvc.perform(patch(THRESHOLDS_PATH)
                .header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }

    private String tokenFor(UserAccount user) {
        return jwtTokenProvider.createToken(
                user.getUsername(), List.of(user.getRole().authority()), user.getAccessTokenVersion());
    }

    /**
     * 관리자 계정을 새로 만들면 "마지막 활성 관리자" 규칙을 보는 다른 테스트에 영향을 주므로,
     * 초기 admin 계정을 바꾸지 않고 토큰만 발급해 쓴다.
     */
    private String adminToken() {
        return tokenFor(userAccountRepository.findByUsername("admin").orElseThrow());
    }

    /** 권한이 낮은 계정은 이 테스트만 쓰는 것을 만든다. */
    private UserAccount freshUser(UserRole role) {
        String username = "thresholds-" + UUID.randomUUID().toString().substring(0, 8);
        return userAccountRepository.save(new UserAccount(
                username, passwordEncoder.encode("thresholds-password"), role, "thresholds api test"));
    }
}
