package com.chainwatch.backend.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import com.chainwatch.backend.auth.demo.DemoAccountRunner;
import com.chainwatch.backend.auth.demo.DemoDataContext;
import com.chainwatch.backend.auth.demo.DemoDataService;
import com.chainwatch.backend.user.repository.UserAccountRepository;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    private static final String AUTHORIZATION_HEADER = "Authorization";
    private static final String BEARER_PREFIX = "Bearer ";

    private final JwtTokenProvider jwtTokenProvider;
    private final UserAccountRepository userAccountRepository;
    private final DemoDataService demoDataService;

    public JwtAuthenticationFilter(
            JwtTokenProvider jwtTokenProvider,
            UserAccountRepository userAccountRepository,
            DemoDataService demoDataService
    ) {
        this.demoDataService = demoDataService;
        this.jwtTokenProvider = jwtTokenProvider;
        this.userAccountRepository = userAccountRepository;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        String header = request.getHeader(AUTHORIZATION_HEADER);
        boolean[] demoSession = {false};
        if (header != null && header.startsWith(BEARER_PREFIX)) {
            String token = header.substring(BEARER_PREFIX.length());
            jwtTokenProvider.parse(token).ifPresent(payload -> {
                var current = userAccountRepository.findByUsername(payload.username())
                        .filter(user -> user.isActive()
                                && user.getAccessTokenVersion() == payload.accessTokenVersion());
                if (current.isEmpty()) {
                    return;
                }
                if (DemoAccountRunner.isDemoAccount(payload.username())) {
                    // 체험 데이터를 쓸 수 없으면(꺼짐·준비 전·안전하지 않은 연결) 운영 데이터로 흘려보내지 않고 인증하지 않는다.
                    if (!demoDataService.isAvailable()) {
                        return;
                    }
                    demoSession[0] = true;
                }
                List<SimpleGrantedAuthority> authorities = current.get().isPasswordChangeRequired()
                        ? List.of(new SimpleGrantedAuthority("ROLE_PASSWORD_CHANGE_REQUIRED"))
                        : payload.roles().stream().map(SimpleGrantedAuthority::new).toList();
                UsernamePasswordAuthenticationToken authentication =
                        new UsernamePasswordAuthenticationToken(payload.username(), null, authorities);
                SecurityContextHolder.getContext().setAuthentication(authentication);
            });
        }
        // 세션 발급·폐기(/api/auth/**)는 운영 계정 테이블을 써야 하므로 그대로 둔다.
        if (demoSession[0] && !request.getRequestURI().startsWith("/api/auth/")) {
            try (DemoDataContext.Scope ignored = DemoDataContext.open(DemoDataContext.SCHEMA)) {
                filterChain.doFilter(request, response);
            }
            return;
        }
        filterChain.doFilter(request, response);
    }
}
