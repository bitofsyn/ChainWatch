package com.chainwatch.backend.common.web;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpServletRequest;

class ClientIpResolverTest {

    private static final String SECRET = "test-proxy-secret";
    private final ClientIpResolver resolver = new ClientIpResolver(SECRET);

    @Test
    void ignoresForwardedHeadersSentByVisitor() {
        MockHttpServletRequest request = requestFrom("172.18.0.5");
        request.addHeader("X-Forwarded-For", "203.0.113.99");
        request.addHeader("X-Real-IP", "203.0.113.99");
        assertThat(resolver.resolve(request).value()).isEqualTo("172.18.0.5");

        request.addHeader("CF-Connecting-IP", "198.51.100.7");
        assertThat(resolver.resolve(request)).isEqualTo(new ClientAddress("198.51.100.7", false));
    }

    @Test
    void ignoresCloudflareHeaderFromPublicPeer() {
        MockHttpServletRequest request = requestFrom("198.51.100.20");
        request.addHeader("CF-Connecting-IP", "203.0.113.99");
        assertThat(resolver.resolve(request).value()).isEqualTo("198.51.100.20");
    }

    @Test
    void usesWorkerVisitorIpOnlyWithMatchingSecret() {
        MockHttpServletRequest trusted = fromWorker();
        trusted.addHeader(ClientIpResolver.PROXY_SECRET_HEADER, SECRET);
        assertThat(resolver.resolve(trusted)).isEqualTo(new ClientAddress("198.51.100.7", false));

        MockHttpServletRequest wrong = fromWorker();
        wrong.addHeader(ClientIpResolver.PROXY_SECRET_HEADER, "guess");
        assertThat(resolver.resolve(wrong).shared()).isTrue();
        assertThat(resolver.resolve(fromWorker()).shared()).isTrue();
    }

    @Test
    void blankConfiguredSecretNeverMatches() {
        MockHttpServletRequest request = fromWorker();
        request.addHeader(ClientIpResolver.PROXY_SECRET_HEADER, "");
        assertThat(new ClientIpResolver("").resolve(request).shared()).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"example.com", "1.2.3", "1.2.3.4.5", "999.1.1.1", "1.2.3.4, 5.6.7.8", "::zz", "a:b", ""})
    void fallsBackToPeerWhenHeaderIsNotAnIp(String value) {
        MockHttpServletRequest request = requestFrom("127.0.0.1");
        request.addHeader("CF-Connecting-IP", value);
        assertThat(resolver.resolve(request).value()).isEqualTo("127.0.0.1");
    }

    private static MockHttpServletRequest fromWorker() {
        MockHttpServletRequest request = requestFrom("172.18.0.5");
        request.addHeader("CF-Connecting-IP", "2a06:98c0:3600::103");
        request.addHeader(ClientIpResolver.PROXY_CLIENT_IP_HEADER, "198.51.100.7");
        return request;
    }

    private static MockHttpServletRequest requestFrom(String peer) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr(peer);
        return request;
    }
}
