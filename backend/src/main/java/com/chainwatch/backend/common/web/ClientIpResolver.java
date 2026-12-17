package com.chainwatch.backend.common.web;

import jakarta.servlet.http.HttpServletRequest;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 감사 로그와 요청 제한에 쓰는 클라이언트 IP를 정한다. 방문자가 값을 정할 수 있는 헤더(X-Forwarded-For 등)는 쓰지 않는다.
 * <ol>
 *   <li>프런트엔드 Worker가 공유 비밀값과 함께 보낸 방문자 IP</li>
 *   <li>Cloudflare가 넣는 CF-Connecting-IP. 터널·호스팅 프록시처럼 사설 주소에서 온 연결일 때만 쓴다</li>
 *   <li>연결한 상대의 주소</li>
 * </ol>
 * Worker가 다른 존의 백엔드를 부르면 CF-Connecting-IP는 방문자와 무관한 Workers 공용 주소가 된다.
 * 공유 비밀값이 없거나 다르면 이 주소만 남으므로 {@link ClientAddress#shared()}로 구분한다.
 */
@Component
public class ClientIpResolver {

    public static final String PROXY_SECRET_HEADER = "X-ChainWatch-Proxy-Secret";
    public static final String PROXY_CLIENT_IP_HEADER = "X-ChainWatch-Client-IP";
    static final String CLOUDFLARE_CLIENT_IP_HEADER = "CF-Connecting-IP";

    /** Cloudflare Workers가 다른 존을 부를 때 쓰는 공용 대역(문서상 주소는 2a06:98c0:3600::103). */
    private static final byte[] WORKERS_PREFIX = {0x2a, 0x06, (byte) 0x98, (byte) 0xc0, 0x36, 0x00};
    private static final Pattern IPV4 =
            Pattern.compile("((25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)(\\.(?!$)|$)){4}");
    private static final Pattern IPV6_CHARS = Pattern.compile("[0-9a-fA-F:.]{2,45}");

    private final byte[] proxySecret;

    public ClientIpResolver(@Value("${chainwatch.security.proxy-secret:}") String proxySecret) {
        this.proxySecret = proxySecret.trim().getBytes(StandardCharsets.UTF_8);
    }

    public ClientAddress resolve(HttpServletRequest request) {
        if (hasProxySecret(request)) {
            InetAddress visitor = parse(request.getHeader(PROXY_CLIENT_IP_HEADER));
            if (visitor != null) {
                return toClientAddress(visitor);
            }
        }
        InetAddress peer = parse(request.getRemoteAddr());
        if (peer == null) {
            return new ClientAddress(null, true);
        }
        if (isPrivate(peer)) {
            InetAddress cloudflare = parse(request.getHeader(CLOUDFLARE_CLIENT_IP_HEADER));
            if (cloudflare != null) {
                return toClientAddress(cloudflare);
            }
        }
        return toClientAddress(peer);
    }

    private boolean hasProxySecret(HttpServletRequest request) {
        String presented = request.getHeader(PROXY_SECRET_HEADER);
        return proxySecret.length > 0 && presented != null
                && MessageDigest.isEqual(proxySecret, presented.getBytes(StandardCharsets.UTF_8));
    }

    private static ClientAddress toClientAddress(InetAddress address) {
        return new ClientAddress(address.getHostAddress(), isWorkersAddress(address));
    }

    private static boolean isPrivate(InetAddress address) {
        byte[] bytes = address.getAddress();
        boolean uniqueLocalIpv6 = bytes.length == 16 && (bytes[0] & 0xfe) == 0xfc;
        return address.isLoopbackAddress() || address.isSiteLocalAddress()
                || address.isLinkLocalAddress() || uniqueLocalIpv6;
    }

    private static boolean isWorkersAddress(InetAddress address) {
        byte[] bytes = address.getAddress();
        if (bytes.length != 16) {
            return false;
        }
        for (int i = 0; i < WORKERS_PREFIX.length; i++) {
            if (bytes[i] != WORKERS_PREFIX[i]) {
                return false;
            }
        }
        return true;
    }

    /** IP 주소 형식만 받는다. 호스트 이름은 걸러 DNS 조회가 일어나지 않게 한다. */
    private static InetAddress parse(String value) {
        if (value == null) {
            return null;
        }
        String candidate = value.trim();
        int zone = candidate.indexOf('%');
        if (zone > 0) {
            candidate = candidate.substring(0, zone);
        }
        boolean literal = candidate.indexOf(':') >= 0
                ? IPV6_CHARS.matcher(candidate).matches()
                : IPV4.matcher(candidate).matches();
        if (!literal) {
            return null;
        }
        try {
            return InetAddress.getByName(candidate);
        } catch (UnknownHostException exception) {
            return null;
        }
    }
}
