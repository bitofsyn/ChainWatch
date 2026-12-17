import { afterEach, describe, expect, it, vi } from "vitest";
import * as entry from "./index.js";
import { WAKE_TARGETS_PATH, isWakingResponse, wakeTargets } from "./wake.js";

const worker = entry.default;

const env = {
  BACKEND_URL: "https://chainwatch-backend.onrender.com",
  AI_HEALTH_URL: "https://chainwatch-ai-analysis.onrender.com/health",
  ASSETS: { fetch: vi.fn(async () => new Response("<html>app</html>")) },
};

function backendReturns(response) {
  const fetchMock = vi.fn(async () => response);
  vi.stubGlobal("fetch", fetchMock);
  return fetchMock;
}

afterEach(() => {
  vi.unstubAllGlobals();
});

describe("entry module", () => {
  it("default export만 둔다(이름 있는 export는 Workers가 엔트리포인트로 해석해 기동에 실패한다)", () => {
    expect(Object.keys(entry)).toEqual(["default"]);
  });
});

describe("wake targets", () => {
  it("백엔드 상태 확인 주소와 AI 서버 주소를 알려 준다", () => {
    expect(wakeTargets(env)).toEqual([
      "https://chainwatch-backend.onrender.com/api/health",
      "https://chainwatch-ai-analysis.onrender.com/health",
    ]);
  });

  it("AI 서버를 쓰지 않으면 백엔드만 알려 준다", () => {
    expect(wakeTargets({ BACKEND_URL: env.BACKEND_URL })).toEqual([
      "https://chainwatch-backend.onrender.com/api/health",
    ]);
  });

  it("백엔드를 부르지 않고 Worker가 바로 답한다", async () => {
    const fetchMock = backendReturns(new Response("unused"));

    const response = await worker.fetch(new Request(`https://chainwatch.example${WAKE_TARGETS_PATH}`), env);

    expect(fetchMock).not.toHaveBeenCalled();
    expect(response.headers.get("Cache-Control")).toBe("no-store");
    expect(await response.json()).toEqual({ targets: wakeTargets(env) });
  });
});

describe("backend proxy", () => {
  it("잠든 서버의 챌린지 HTML은 깨우는 중이라는 JSON 503으로 바꾼다", async () => {
    backendReturns(new Response("<title>Just a moment...</title>", {
      status: 429,
      headers: { "Content-Type": "text/html; charset=UTF-8", "cf-mitigated": "challenge" },
    }));

    const response = await worker.fetch(new Request("https://chainwatch.example/api/health"), env);

    expect(response.status).toBe(503);
    expect(response.headers.get("Retry-After")).toBe("30");
    expect(await response.json()).toMatchObject({ waking: true });
  });

  it("백엔드에 연결하지 못해도 HTML 오류 대신 깨우는 중 JSON 503을 돌려준다", async () => {
    vi.stubGlobal("fetch", vi.fn(async () => {
      throw new TypeError("connection refused");
    }));

    const response = await worker.fetch(new Request("https://chainwatch.example/api/auth/demo", { method: "POST" }), env);

    expect(response.status).toBe(503);
    expect(await response.json()).toMatchObject({ waking: true });
  });

  it("백엔드가 직접 보낸 JSON 오류는 그대로 전달한다", async () => {
    backendReturns(new Response(JSON.stringify({ message: "too many" }), {
      status: 429,
      headers: { "Content-Type": "application/json" },
    }));

    const response = await worker.fetch(new Request("https://chainwatch.example/api/events"), env);

    expect(response.status).toBe(429);
    expect(await response.json()).toEqual({ message: "too many" });
  });

  it("정상 응답은 그대로 전달하고 백엔드 주소로 보낸다", async () => {
    const fetchMock = backendReturns(new Response("{}", { status: 200, headers: { "Content-Type": "application/json" } }));

    const response = await worker.fetch(new Request("https://chainwatch.example/api/events?page=1"), env);

    expect(response.status).toBe(200);
    expect(String(fetchMock.mock.calls[0][0])).toBe("https://chainwatch-backend.onrender.com/api/events?page=1");
  });

  it("방문자가 보낸 IP 헤더를 버리고 Cloudflare가 확인한 IP를 공유 비밀값과 함께 전달한다", async () => {
    const forged = {
      "CF-Connecting-IP": "198.51.100.7",
      "X-Forwarded-For": "203.0.113.99",
      "X-Real-IP": "203.0.113.99",
      "X-ChainWatch-Client-IP": "203.0.113.99",
      "X-ChainWatch-Proxy-Secret": "guess",
    };
    const request = () => new Request("https://chainwatch.example/api/auth/login", { method: "POST", headers: forged });

    let fetchMock = backendReturns(Response.json({}));
    await worker.fetch(request(), { ...env, PROXY_SECRET: "shared" });
    let sent = fetchMock.mock.calls[0][1].headers;
    expect(sent.get("X-Forwarded-For")).toBeNull();
    expect(sent.get("X-Real-IP")).toBeNull();
    expect(sent.get("X-ChainWatch-Client-IP")).toBe("198.51.100.7");
    expect(sent.get("X-ChainWatch-Proxy-Secret")).toBe("shared");

    fetchMock = backendReturns(Response.json({}));
    await worker.fetch(request(), env);
    sent = fetchMock.mock.calls[0][1].headers;
    expect(sent.get("X-ChainWatch-Client-IP")).toBeNull();
    expect(sent.get("X-ChainWatch-Proxy-Secret")).toBeNull();
  });

  it("/api가 아닌 요청은 정적 자산으로 보낸다", async () => {
    const response = await worker.fetch(new Request("https://chainwatch.example/"), env);

    expect(env.ASSETS.fetch).toHaveBeenCalled();
    expect(await response.text()).toBe("<html>app</html>");
  });
});

describe("isWakingResponse", () => {
  it("JSON이 아닌 429·502·503·504만 호스팅 응답으로 본다", () => {
    const html = { "Content-Type": "text/html" };
    expect(isWakingResponse(new Response("", { status: 429, headers: html }))).toBe(true);
    expect(isWakingResponse(new Response("", { status: 502, headers: html }))).toBe(true);
    expect(isWakingResponse(new Response("", { status: 500, headers: html }))).toBe(false);
    expect(isWakingResponse(new Response("{}", { status: 503, headers: { "Content-Type": "application/json" } }))).toBe(false);
  });
});
