package com.chainwatch.backend.auth.demo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.chainwatch.backend.analysis.repository.AiAnalysisReportRepository;
import com.chainwatch.backend.audit.repository.AuditLogRepository;
import com.chainwatch.backend.casework.repository.EventActivityRepository;
import com.chainwatch.backend.event.domain.DetectionEvent;
import com.chainwatch.backend.event.domain.EventStatus;
import com.chainwatch.backend.event.domain.EventType;
import com.chainwatch.backend.event.domain.RiskLevel;
import com.chainwatch.backend.event.repository.DetectionEventRepository;
import com.chainwatch.backend.security.JwtTokenProvider;
import com.chainwatch.backend.transaction.domain.Transaction;
import com.chainwatch.backend.transaction.repository.TransactionRepository;
import tools.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

/**
 * 둘러보기 세션은 매일 새로 만드는 체험 스키마만 읽고 쓴다.
 * 분석가 체험으로 바꾼 상태·코멘트·AI 분석이 운영 데이터와 관리자 화면(감사 로그·사용자 목록)에 남지 않는지 확인한다.
 */
@SpringBootTest(properties = {
        "chainwatch.security.jwt-enabled=true",
        "chainwatch.security.jwt-secret=test-secret-key-for-demo-isolation-tests-0123456789abcdef",
        "chainwatch.demo.login-enabled=true",
        "chainwatch.infra.kafka-enabled=false"
})
@AutoConfigureMockMvc
class DemoDataIsolationTest {

    private static final String WALLET = "0x2222222222222222222222222222222222222222";

    @Autowired MockMvc mockMvc;
    @Autowired ObjectMapper objectMapper;
    @Autowired JwtTokenProvider jwtTokenProvider;
    @Autowired DemoDataService demoDataService;
    @Autowired DetectionEventRepository eventRepository;
    @Autowired TransactionRepository transactionRepository;
    @Autowired EventActivityRepository activityRepository;
    @Autowired AiAnalysisReportRepository reportRepository;
    @Autowired AuditLogRepository auditLogRepository;
    @Autowired com.chainwatch.backend.ops.service.OperationalSettingsService operationalSettings;
    @Autowired org.springframework.jdbc.core.JdbcTemplate jdbc;

    @AfterEach
    void cleanUp() {
        reportRepository.deleteAll();
        activityRepository.deleteAll();
        eventRepository.deleteAll();
        transactionRepository.deleteAll();
        demoDataService.reset();
    }

    @Test
    void analystDemoChangesStayInTheDemoCopyAndResetRestoresIt() throws Exception {
        DetectionEvent event = savedEvent();
        EventStatus original = event.getStatus();
        demoDataService.reset();
        long auditLogs = auditLogRepository.count();

        String token = demoLogin("ANALYST");
        mockMvc.perform(get("/api/events/" + event.getId()).header("Authorization", token))
                .andExpect(status().isOk());
        mockMvc.perform(patch("/api/events/" + event.getId() + "/status").header("Authorization", token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"INVESTIGATING\",\"assignee\":\"demo-analyst\"}"))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/events/" + event.getId() + "/comments").header("Authorization", token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\":\"체험 코멘트\"}"))
                .andExpect(status().isOk());
        // 체험 세션은 외부 AI를 부르지 않고 예시 분석을 받는다.
        mockMvc.perform(post("/api/events/" + event.getId() + "/analysis").header("Authorization", token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.provider").value("demo"))
                .andExpect(jsonPath("$.structured").value(true));

        // 운영 데이터와 관리자 감사 로그는 그대로다.
        assertThat(eventRepository.findById(event.getId()).orElseThrow().getStatus()).isEqualTo(original);
        assertThat(activities(event)).isZero();
        assertThat(reportRepository.findByDetectionEventId(event.getId())).isEmpty();
        assertThat(auditLogRepository.count()).isEqualTo(auditLogs);

        // 바뀐 값은 체험 사본에만 있다.
        assertThat(inDemo(() -> eventRepository.findById(event.getId()).orElseThrow().getStatus()))
                .isEqualTo(EventStatus.INVESTIGATING);
        assertThat(inDemo(() -> activities(event))).isPositive();
        assertThat(inDemo(() -> reportRepository.findByDetectionEventId(event.getId()))).isPresent();

        // 매일 초기화하면 체험 중 바꾼 내용이 사라진다.
        demoDataService.reset();
        assertThat(inDemo(() -> eventRepository.findById(event.getId()).orElseThrow().getStatus()))
                .isEqualTo(original);
        assertThat(inDemo(() -> activities(event))).isZero();
    }

    @Test
    void webhookUrlsAreNotCopiedIntoTheDemoData() {
        // 웹훅 주소는 아는 사람이 채널에 글을 쓸 수 있는 비밀이다.
        operationalSettings.update(new com.chainwatch.backend.ops.service.OperationalSettingsService.Update(
                null, null, null, "https://hooks.slack.com/services/team/channel/secret-path", null), "test");
        try {
            demoDataService.reset();

            assertThat(jdbc.queryForObject(
                    "SELECT COUNT(*) FROM public.operational_settings WHERE slack_webhook_url IS NOT NULL",
                    Long.class)).isEqualTo(1L);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM " + DemoDataContext.SCHEMA
                    + ".operational_settings WHERE slack_webhook_url IS NOT NULL OR discord_webhook_url IS NOT NULL",
                    Long.class)).isZero();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM " + DemoDataContext.SCHEMA
                    + ".operational_settings", Long.class)).isEqualTo(1L);
        } finally {
            operationalSettings.update(new com.chainwatch.backend.ops.service.OperationalSettingsService.Update(
                    null, null, null, "", null), "test");
        }
    }

    @Test
    void newCommentIdsDoNotCollideWithCopiedRows() throws Exception {
        DetectionEvent event = savedEvent();
        String admin = "Bearer " + jwtTokenProvider.createToken("admin", List.of("ROLE_ADMIN"));
        mockMvc.perform(post("/api/events/" + event.getId() + "/comments").header("Authorization", admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\":\"운영 코멘트\"}"))
                .andExpect(status().isOk());
        demoDataService.reset();
        assertThat(inDemo(() -> activities(event))).isEqualTo(activities(event));

        String token = demoLogin("ANALYST");
        mockMvc.perform(post("/api/events/" + event.getId() + "/comments").header("Authorization", token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\":\"체험 코멘트\"}"))
                .andExpect(status().isOk());
        assertThat(inDemo(() -> activities(event))).isEqualTo(activities(event) + 1);
    }

    @Test
    void demoSessionOnlySeesTheDailyCopy() throws Exception {
        demoDataService.reset();
        DetectionEvent later = savedEvent();
        String token = demoLogin("VIEWER");

        mockMvc.perform(get("/api/events/" + later.getId()).header("Authorization", token))
                .andExpect(status().isNotFound());
        demoDataService.reset();
        mockMvc.perform(get("/api/events/" + later.getId()).header("Authorization", token))
                .andExpect(status().isOk());
    }

    @Test
    void adminUserListLeavesOutDemoAccounts() throws Exception {
        String admin = "Bearer " + jwtTokenProvider.createToken("admin", List.of("ROLE_ADMIN"));
        String body = mockMvc.perform(get("/api/users").header("Authorization", admin))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(objectMapper.readTree(body).findValuesAsString("username"))
                .contains("admin")
                .doesNotContain(DemoAccountRunner.VIEWER_USERNAME, DemoAccountRunner.ANALYST_USERNAME);
    }

    private DetectionEvent savedEvent() {
        Transaction transaction = transactionRepository.save(new Transaction(
                "0x" + Long.toHexString(System.nanoTime()), WALLET, "0x3333333333333333333333333333333333333333",
                new BigDecimal("12.5"), new BigDecimal("0.000021"), 1L, Instant.now(), null));
        return eventRepository.save(new DetectionEvent(
                EventType.FAN_OUT, RiskLevel.HIGH, 78, "Fan-out pattern detected", WALLET, Instant.now(), transaction));
    }

    private String demoLogin(String role) throws Exception {
        String body = mockMvc.perform(post("/api/auth/demo").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"role\":\"" + role + "\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return "Bearer " + objectMapper.readTree(body).path("accessToken").asText();
    }

    private long activities(DetectionEvent event) {
        return activityRepository.findAll().stream().filter(a -> event.getId().equals(a.getEventId())).count();
    }

    private static <T> T inDemo(Supplier<T> query) {
        try (DemoDataContext.Scope ignored = DemoDataContext.open(DemoDataContext.SCHEMA)) {
            return query.get();
        }
    }
}
