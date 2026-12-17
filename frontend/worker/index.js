// Cloudflare Workers 진입점. 정적 자산은 그대로 제공하고 /api 요청만 백엔드로 전달한다.
// 프런트엔드가 같은 출처의 /api를 호출하므로(nginx.conf와 동일한 구조) CORS 설정이 필요 없다.
// 이 파일은 default export만 둔다. 이름 있는 export는 Workers가 엔트리포인트로 해석해 기동에 실패한다.

import { WAKE_TARGETS_PATH, WAKING_MESSAGE, isWakingResponse, wakeTargets } from "./wake.js";

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    if (!url.pathname.startsWith("/api/")) {
      return env.ASSETS.fetch(request);
    }
    if (url.pathname === WAKE_TARGETS_PATH) {
      return Response.json({ targets: wakeTargets(env) }, { headers: { "Cache-Control": "no-store" } });
    }
    if (!env.BACKEND_URL) {
      return Response.json(
        { message: "BACKEND_URL이 설정되지 않았습니다." },
        { status: 503 },
      );
    }

    const target = new URL(url.pathname + url.search, env.BACKEND_URL);
    const headers = new Headers(request.headers);
    headers.set("X-Forwarded-Host", url.host);
    headers.set("X-Forwarded-Proto", url.protocol.replace(":", ""));
    setVisitorIp(headers, request.headers.get("CF-Connecting-IP"), env.PROXY_SECRET);

    let response;
    try {
      response = await fetch(target, {
        method: request.method,
        headers,
        body: request.body,
        redirect: "manual",
      });
    } catch {
      return wakingResponse();
    }
    if (isWakingResponse(response)) {
      // 챌린지 HTML 대신 프런트엔드가 읽을 수 있는 JSON으로 바꾼다. 프런트엔드는 이 응답을 받으면 서버를 깨운다.
      return wakingResponse();
    }
    return response;
  },
};

/**
 * 백엔드에 방문자 IP를 알린다. 다른 존의 백엔드는 CF-Connecting-IP로 Workers 공용 주소를 받으므로 따로 전달하고,
 * Worker가 보낸 값임을 백엔드와 공유한 PROXY_SECRET으로 확인하게 한다. 방문자가 보낸 같은 이름의 헤더는 버린다.
 */
function setVisitorIp(headers, visitorIp, proxySecret) {
  headers.delete("X-Forwarded-For");
  headers.delete("X-Real-IP");
  headers.delete("X-ChainWatch-Client-IP");
  headers.delete("X-ChainWatch-Proxy-Secret");
  if (visitorIp && proxySecret) {
    headers.set("X-ChainWatch-Client-IP", visitorIp);
    headers.set("X-ChainWatch-Proxy-Secret", proxySecret);
  }
}

function wakingResponse() {
  return Response.json(
    { message: WAKING_MESSAGE, waking: true },
    { status: 503, headers: { "Retry-After": "30", "Cache-Control": "no-store" } },
  );
}
