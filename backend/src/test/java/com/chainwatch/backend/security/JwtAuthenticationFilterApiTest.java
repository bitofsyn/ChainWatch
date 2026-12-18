package com.chainwatch.backend.security;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.chainwatch.backend.user.domain.UserAccount;
import com.chainwatch.backend.user.domain.UserRole;
import com.chainwatch.backend.user.repository.UserAccountRepository;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import javax.crypto.SecretKey;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;

/**
 * 잘못된 액세스 토큰은 어떤 모양이든 "인증 안 됨(401)"으로 끝나야 하고 500이 되면 안 된다.
 * 컨텍스트를 새로 띄우지 않도록 RefreshTokenRotationTest와 같은 속성을 쓴다.
 */
@SpringBootTest(properties = {
        "chainwatch.security.jwt-enabled=true",
        "chainwatch.security.jwt-secret=test-secret-key-for-refresh-rotation-tests-0123456789"
})
@AutoConfigureMockMvc
class JwtAuthenticationFilterApiTest {

    private static final String SECRET = "test-secret-key-for-refresh-rotation-tests-0123456789";
    private static final String PROTECTED_ENDPOINT = "/api/events";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JwtTokenProvider jwtTokenProvider;

    @Autowired
    private UserAccountRepository userAccountRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Test
    void validTokenIsAccepted() throws Exception {
        // 아래 거부 테스트들이 "엔드포인트가 원래 막혀 있어서" 통과하는 게 아님을 보여주는 대조군
        UserAccount user = freshUser();

        mockMvc.perform(get(PROTECTED_ENDPOINT).header("Authorization", "Bearer " + tokenFor(user)))
                .andExpect(status().isOk());
    }

    @Test
    void expiredTokenIsRejected() throws Exception {
        UserAccount user = freshUser();
        Instant issuedAt = Instant.now().minus(2, ChronoUnit.HOURS);
        String expired = Jwts.builder()
                .subject(user.getUsername())
                .claim("roles", List.of("ROLE_ANALYST"))
                .claim("accessTokenVersion", user.getAccessTokenVersion())
                .issuedAt(Date.from(issuedAt))
                .expiration(Date.from(issuedAt.plus(1, ChronoUnit.HOURS)))
                .signWith(key(SECRET))
                .compact();

        expectUnauthorized("Bearer " + expired);
    }

    @Test
    void tamperedSignatureIsRejected() throws Exception {
        String token = tokenFor(freshUser());
        // 서명 부분의 글자 하나만 바꾼다
        int index = token.lastIndexOf('.') + 5;
        char replacement = token.charAt(index) == 'A' ? 'B' : 'A';
        String tampered = token.substring(0, index) + replacement + token.substring(index + 1);

        expectUnauthorized("Bearer " + tampered);
    }

    @Test
    void payloadSwappedUnderOriginalSignatureIsRejected() throws Exception {
        // ANALYST 토큰의 서명을 그대로 두고 본문만 ADMIN 것으로 바꿔 권한을 올리려는 시도
        UserAccount user = freshUser();
        String[] analystParts = tokenFor(user).split("\\.");
        String[] adminParts = jwtTokenProvider
                .createToken(user.getUsername(), List.of("ROLE_ADMIN"), user.getAccessTokenVersion())
                .split("\\.");
        String forged = analystParts[0] + "." + adminParts[1] + "." + analystParts[2];

        mockMvc.perform(get("/api/users").header("Authorization", "Bearer " + forged))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void tokenSignedWithAnotherKeyIsRejected() throws Exception {
        UserAccount user = freshUser();
        String foreign = Jwts.builder()
                .subject(user.getUsername())
                .claim("roles", List.of("ROLE_ANALYST"))
                .claim("accessTokenVersion", user.getAccessTokenVersion())
                .expiration(Date.from(Instant.now().plus(1, ChronoUnit.HOURS)))
                .signWith(key("some-other-signing-key-that-this-server-never-used-0123456789"))
                .compact();

        expectUnauthorized("Bearer " + foreign);
    }

    @Test
    void unsignedTokenIsRejected() throws Exception {
        // alg=none 토큰을 받아들이면 누구나 토큰을 만들 수 있다
        UserAccount user = freshUser();
        String unsigned = Jwts.builder()
                .subject(user.getUsername())
                .claim("roles", List.of("ROLE_ADMIN"))
                .claim("accessTokenVersion", user.getAccessTokenVersion())
                .expiration(Date.from(Instant.now().plus(1, ChronoUnit.HOURS)))
                .compact();

        expectUnauthorized("Bearer " + unsigned);
    }

    @Test
    void garbageTokensAreRejected() throws Exception {
        for (String garbage : List.of("not-a-jwt", "a.b.c", "....", "", " ", "null", "eyJhbGciOiJIUzI1NiJ9")) {
            expectUnauthorized("Bearer " + garbage);
        }
    }

    @Test
    void tokenWithoutBearerPrefixIsRejected() throws Exception {
        String token = tokenFor(freshUser());

        expectUnauthorized(token);
        expectUnauthorized("Token " + token);
        expectUnauthorized("Basic " + token);
        // 접두어 뒤 공백이 없는 경우
        expectUnauthorized("Bearer" + token);
    }

    @Test
    void tokenOfDeletedUserIsRejected() throws Exception {
        UserAccount user = freshUser();
        String token = tokenFor(user);
        userAccountRepository.delete(user);

        expectUnauthorized("Bearer " + token);
    }

    @Test
    void tokenOfUnknownUserIsRejected() throws Exception {
        String token = jwtTokenProvider.createToken(
                "ghost-" + UUID.randomUUID().toString().substring(0, 8), List.of("ROLE_ADMIN"));

        expectUnauthorized("Bearer " + token);
    }

    @Test
    void tokenOfDeactivatedUserIsRejected() throws Exception {
        UserAccount user = freshUser();
        String token = tokenFor(user);
        user.deactivate();
        userAccountRepository.save(user);

        expectUnauthorized("Bearer " + token);
    }

    @Test
    void tokenWithStaleAccessTokenVersionIsRejected() throws Exception {
        UserAccount user = freshUser();
        String oldToken = tokenFor(user);
        user.invalidateAccessTokens();
        userAccountRepository.save(user);

        expectUnauthorized("Bearer " + oldToken);
        // 버전을 올린 뒤 새로 발급한 토큰은 통과한다
        mockMvc.perform(get(PROTECTED_ENDPOINT).header("Authorization", "Bearer " + tokenFor(user)))
                .andExpect(status().isOk());
    }

    @Test
    void tokenWithFutureAccessTokenVersionIsRejected() throws Exception {
        // 버전 비교가 "이상"이 아니라 "같음"이어야 한다
        UserAccount user = freshUser();
        String token = jwtTokenProvider.createToken(
                user.getUsername(), List.of("ROLE_ANALYST"), user.getAccessTokenVersion() + 1);

        expectUnauthorized("Bearer " + token);
    }

    @Test
    void correctlySignedTokenWithoutSubjectIsRejected() throws Exception {
        String token = Jwts.builder()
                .claim("roles", List.of("ROLE_ADMIN"))
                .claim("accessTokenVersion", 0)
                .expiration(Date.from(Instant.now().plus(1, ChronoUnit.HOURS)))
                .signWith(key(SECRET))
                .compact();

        expectUnauthorized("Bearer " + token);
    }

    @Test
    void correctlySignedTokenWithWrongClaimTypesIsRejected() throws Exception {
        // 서명은 맞지만 claim 타입이 다른 토큰(옛 버전·다른 서비스 발급)이 500을 내면 안 된다
        UserAccount user = freshUser();
        String rolesAsText = Jwts.builder()
                .subject(user.getUsername())
                .claim("roles", "ROLE_ADMIN")
                .claim("accessTokenVersion", user.getAccessTokenVersion())
                .expiration(Date.from(Instant.now().plus(1, ChronoUnit.HOURS)))
                .signWith(key(SECRET))
                .compact();
        String versionAsText = Jwts.builder()
                .subject(user.getUsername())
                .claim("roles", List.of("ROLE_ANALYST"))
                .claim("accessTokenVersion", "zero")
                .expiration(Date.from(Instant.now().plus(1, ChronoUnit.HOURS)))
                .signWith(key(SECRET))
                .compact();

        expectUnauthorized("Bearer " + rolesAsText);
        expectUnauthorized("Bearer " + versionAsText);
    }

    private void expectUnauthorized(String authorizationHeader) throws Exception {
        mockMvc.perform(get(PROTECTED_ENDPOINT).header("Authorization", authorizationHeader))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    }

    private String tokenFor(UserAccount user) {
        return jwtTokenProvider.createToken(
                user.getUsername(), List.of(user.getRole().authority()), user.getAccessTokenVersion());
    }

    /** 테스트 DB를 다른 테스트와 함께 쓰므로 admin을 건드리지 않고 이 테스트만 쓰는 계정을 만든다. */
    private UserAccount freshUser() {
        String username = "jwtfilter-" + UUID.randomUUID().toString().substring(0, 8);
        return userAccountRepository.save(new UserAccount(
                username, passwordEncoder.encode("jwt-filter-password"), UserRole.ANALYST, "jwt filter test"));
    }

    private static SecretKey key(String secret) {
        return Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
    }
}
