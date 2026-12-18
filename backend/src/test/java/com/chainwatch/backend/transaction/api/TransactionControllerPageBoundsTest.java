package com.chainwatch.backend.transaction.api;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.chainwatch.backend.security.JwtTokenProvider;
import com.chainwatch.backend.user.domain.UserAccount;
import com.chainwatch.backend.user.domain.UserRole;
import com.chainwatch.backend.user.repository.UserAccountRepository;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;

/**
 * 거래 목록의 페이지 범위. 아주 큰 page는 DB가 그만큼의 행을 건너뛰어야 해서 상한(10,000)을 넘으면 400으로 거부한다.
 * 조회만 하므로 다른 테스트와 함께 쓰는 DB를 바꾸지 않는다.
 */
@SpringBootTest(properties = {
        "chainwatch.security.jwt-enabled=true",
        "chainwatch.security.jwt-secret=test-secret-key-for-refresh-rotation-tests-0123456789"
})
@AutoConfigureMockMvc
class TransactionControllerPageBoundsTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JwtTokenProvider jwtTokenProvider;

    @Autowired
    private UserAccountRepository userAccountRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    private String token;

    @BeforeEach
    void createViewer() {
        // 조회자 권한이면 충분하다. admin 대신 이 테스트만 쓰는 계정을 만든다.
        String username = "txpage-" + UUID.randomUUID().toString().substring(0, 8);
        UserAccount viewer = userAccountRepository.save(new UserAccount(
                username, passwordEncoder.encode("tx-page-password"), UserRole.VIEWER, "tx page test"));
        token = jwtTokenProvider.createToken(
                viewer.getUsername(), List.of(viewer.getRole().authority()), viewer.getAccessTokenVersion());
    }

    @Test
    void pageAboveMaxReturns400() throws Exception {
        for (String page : List.of("10001", "50000", "2147483647")) {
            mockMvc.perform(get("/api/transactions").param("page", page).header("Authorization", "Bearer " + token))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("BAD_REQUEST"))
                    .andExpect(jsonPath("$.message").value("page must be between 0 and 10000"));
        }
    }

    @Test
    void negativePageReturns400() throws Exception {
        for (String page : List.of("-1", "-2147483648")) {
            mockMvc.perform(get("/api/transactions").param("page", page).header("Authorization", "Bearer " + token))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("BAD_REQUEST"));
        }
    }

    @Test
    void pageExactlyAtMaxIsAccepted() throws Exception {
        mockMvc.perform(get("/api/transactions").param("page", "10000").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content").isArray())
                .andExpect(jsonPath("$.content.length()").value(0));
    }

    @Test
    void maxPageWithMaxSizeDoesNotOverflow() throws Exception {
        mockMvc.perform(get("/api/transactions")
                        .param("page", "10000")
                        .param("size", "100")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());
    }

    @Test
    void firstPageIsAcceptedWithDefaults() throws Exception {
        mockMvc.perform(get("/api/transactions").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content").isArray());
        mockMvc.perform(get("/api/transactions").param("page", "0").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());
    }

    @Test
    void pageThatIsNotAnIntegerReturns400() throws Exception {
        // 99999999999는 int 범위를 넘는다. 잘려서 엉뚱한 페이지가 되지 않고 거부되어야 한다.
        for (String page : List.of("abc", "1.5", "99999999999")) {
            mockMvc.perform(get("/api/transactions").param("page", page).header("Authorization", "Bearer " + token))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("BAD_REQUEST"));
        }
    }

    @Test
    void emptyPageParameterFallsBackToFirstPage() throws Exception {
        mockMvc.perform(get("/api/transactions").param("page", "").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());
    }

    @Test
    void outOfRangeSizeIsClampedInsteadOfRejected() throws Exception {
        // size는 거부하지 않고 1~100으로 맞춘다
        for (String size : List.of("0", "-5", "1", "100", "101", "1000000")) {
            mockMvc.perform(get("/api/transactions").param("size", size).header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk());
        }
    }

    @Test
    void pageBoundIsCheckedEvenWhenSizeIsClamped() throws Exception {
        mockMvc.perform(get("/api/transactions")
                        .param("page", "10001")
                        .param("size", "1000000")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isBadRequest());
    }

    @Test
    void invalidFilterValuesReturn400() throws Exception {
        mockMvc.perform(get("/api/transactions")
                        .param("blockNumber", "not-a-number")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/transactions").param("from", "yesterday").header("Authorization", "Bearer " + token))
                .andExpect(status().isBadRequest());
    }

    @Test
    void unknownOrMalformedIdDoesNotReturn500() throws Exception {
        mockMvc.perform(get("/api/transactions/{id}", Long.MAX_VALUE).header("Authorization", "Bearer " + token))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
        mockMvc.perform(get("/api/transactions/not-a-number").header("Authorization", "Bearer " + token))
                .andExpect(status().isBadRequest());
    }
}
