import { beforeEach, describe, expect, it, vi } from "vitest";
import { LOGOUT_EVENT, requestJson } from "./api";
import { clearTokens, getAccessToken, getRefreshToken, startSession } from "./lib/auth";

const REFRESH_URL = "/api/auth/refresh";

let dispatchEvent: ReturnType<typeof vi.fn>;

beforeEach(() => {
  const values = new Map<string, string>();
  vi.stubGlobal("sessionStorage", {
    getItem: (key: string) => values.get(key) ?? null,
    setItem: (key: string, value: string) => values.set(key, value),
    removeItem: (key: string) => values.delete(key)
  });
  dispatchEvent = vi.fn();
  vi.stubGlobal("window", { dispatchEvent });
});

function json(body: unknown, status = 200) {
  return new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } });
}

function unauthorized() {
  return json({ code: "UNAUTHORIZED", message: "expired" }, 401);
}

function bearer(init?: RequestInit) {
  return new Headers(init?.headers).get("Authorization");
}

/** 테스트가 원하는 순간에 응답을 풀어 주기 위한 지연 프라미스. */
function deferred<T>() {
  let resolve!: (value: T) => void;
  const promise = new Promise<T>((r) => {
    resolve = r;
  });
  return { promise, resolve };
}

function callsTo(fetchMock: ReturnType<typeof vi.fn>, url: string) {
  return fetchMock.mock.calls.filter(([calledUrl]) => calledUrl === url);
}

function logoutEvents() {
  return dispatchEvent.mock.calls.filter(([event]) => (event as Event).type === LOGOUT_EVENT);
}

describe("requestJson token refresh", () => {
  it("동시에 온 401 여러 건에도 refresh는 한 번만 나가고, 각 요청은 새 토큰으로 한 번씩 재시도한다", async () => {
    startSession("old-access", "old-refresh");
    const fetchMock = vi.fn(async (url: string, init?: RequestInit) => {
      if (url === REFRESH_URL) {
        return json({ accessToken: "new-access", refreshToken: "new-refresh" });
      }
      return bearer(init) === "Bearer new-access" ? json({ url }) : unauthorized();
    });
    vi.stubGlobal("fetch", fetchMock);

    const results = await Promise.all([requestJson("/api/a"), requestJson("/api/b"), requestJson("/api/c")]);

    expect(results).toEqual([{ url: "/api/a" }, { url: "/api/b" }, { url: "/api/c" }]);
    const refreshCalls = callsTo(fetchMock, REFRESH_URL);
    expect(refreshCalls).toHaveLength(1);
    expect(JSON.parse(refreshCalls[0][1]?.body as string)).toEqual({ refreshToken: "old-refresh" });
    for (const url of ["/api/a", "/api/b", "/api/c"]) {
      expect(callsTo(fetchMock, url).map(([, init]) => bearer(init))).toEqual([
        "Bearer old-access",
        "Bearer new-access"
      ]);
    }
    expect(getAccessToken()).toBe("new-access");
    expect(getRefreshToken()).toBe("new-refresh");
    expect(logoutEvents()).toHaveLength(0);
  });

  it("재시도도 401이면 다시 refresh하지 않고 세션을 끝낸다", async () => {
    startSession("old-access", "old-refresh");
    const fetchMock = vi.fn(async (url: string) =>
      url === REFRESH_URL ? json({ accessToken: "new-access", refreshToken: "new-refresh" }) : unauthorized()
    );
    vi.stubGlobal("fetch", fetchMock);

    await expect(requestJson("/api/a")).rejects.toMatchObject({ status: 401 });

    expect(callsTo(fetchMock, REFRESH_URL)).toHaveLength(1);
    expect(callsTo(fetchMock, "/api/a")).toHaveLength(2);
    expect(getAccessToken()).toBeNull();
    expect(logoutEvents()).toHaveLength(1);
  });

  it("refresh가 실패하면 토큰을 지우고 로그아웃 이벤트를 알린다", async () => {
    startSession("old-access", "old-refresh");
    const fetchMock = vi.fn(async () => unauthorized());
    vi.stubGlobal("fetch", fetchMock);

    await expect(requestJson("/api/a")).rejects.toMatchObject({ status: 401, serverCode: "UNAUTHORIZED" });

    expect(callsTo(fetchMock, REFRESH_URL)).toHaveLength(1);
    // refresh가 실패했으므로 원 요청은 재시도하지 않는다.
    expect(callsTo(fetchMock, "/api/a")).toHaveLength(1);
    expect(getAccessToken()).toBeNull();
    expect(getRefreshToken()).toBeNull();
    expect(logoutEvents()).toHaveLength(1);
  });

  it.each(["/api/auth/login", "/api/auth/refresh"])("인증 엔드포인트 %s의 401은 refresh하지 않는다", async (url) => {
    startSession("old-access", "old-refresh");
    const fetchMock = vi.fn(async () => unauthorized());
    vi.stubGlobal("fetch", fetchMock);

    await expect(requestJson(url, { method: "POST" })).rejects.toMatchObject({ status: 401 });

    expect(fetchMock).toHaveBeenCalledTimes(1);
    expect(getAccessToken()).toBe("old-access");
    expect(getRefreshToken()).toBe("old-refresh");
    expect(logoutEvents()).toHaveLength(0);
  });
});

describe("requestJson session races", () => {
  it("refresh가 진행 중일 때 로그아웃하면 늦게 끝난 refresh가 세션을 되살리지 않는다", async () => {
    startSession("old-access", "old-refresh");
    const refreshResponse = deferred<Response>();
    const fetchMock = vi.fn((url: string) =>
      url === REFRESH_URL ? refreshResponse.promise : Promise.resolve(unauthorized())
    );
    vi.stubGlobal("fetch", fetchMock);

    const pending = requestJson("/api/a");
    const settled = expect(pending).rejects.toMatchObject({ status: 401 });
    await vi.waitFor(() => expect(callsTo(fetchMock, REFRESH_URL)).toHaveLength(1));

    clearTokens();
    refreshResponse.resolve(json({ accessToken: "new-access", refreshToken: "new-refresh" }));
    await settled;

    expect(getAccessToken()).toBeNull();
    expect(getRefreshToken()).toBeNull();
    expect(callsTo(fetchMock, "/api/a")).toHaveLength(1);
    // 이미 사용자가 끝낸 세션이라 만료 알림을 또 보내지 않는다.
    expect(logoutEvents()).toHaveLength(0);
  });

  it("이전 세션의 요청이 늦게 받은 401은 새로 로그인한 세션을 지우지 않는다", async () => {
    startSession("old-access", "old-refresh");
    const lateResponse = deferred<Response>();
    const fetchMock = vi.fn(() => lateResponse.promise);
    vi.stubGlobal("fetch", fetchMock);

    const pending = requestJson("/api/a");
    const settled = expect(pending).rejects.toMatchObject({ status: 401 });

    clearTokens();
    startSession("fresh-access", "fresh-refresh");
    lateResponse.resolve(unauthorized());
    await settled;

    expect(getAccessToken()).toBe("fresh-access");
    expect(getRefreshToken()).toBe("fresh-refresh");
    // 새 세션의 리프레시 토큰을 지난 요청 때문에 소모하지 않는다.
    expect(fetchMock).toHaveBeenCalledTimes(1);
    expect(logoutEvents()).toHaveLength(0);
  });

  it("이전 세션의 refresh가 끝나지 않았어도 새 세션의 401은 자기 refresh를 따로 보낸다", async () => {
    startSession("old-access", "old-refresh");
    const oldRefresh = deferred<Response>();
    const fetchMock = vi.fn(async (url: string, init?: RequestInit) => {
      if (url === REFRESH_URL) {
        const { refreshToken } = JSON.parse(init?.body as string) as { refreshToken: string };
        return refreshToken === "old-refresh"
          ? oldRefresh.promise
          : json({ accessToken: "fresh-access-2", refreshToken: "fresh-refresh-2" });
      }
      return bearer(init) === "Bearer fresh-access-2" ? json({ ok: true }) : unauthorized();
    });
    vi.stubGlobal("fetch", fetchMock);

    const oldRequest = requestJson("/api/old");
    const oldSettled = expect(oldRequest).rejects.toMatchObject({ status: 401 });
    await vi.waitFor(() => expect(callsTo(fetchMock, REFRESH_URL)).toHaveLength(1));

    clearTokens();
    startSession("fresh-access", "fresh-refresh");
    await expect(requestJson("/api/new")).resolves.toEqual({ ok: true });
    expect(callsTo(fetchMock, REFRESH_URL)).toHaveLength(2);

    oldRefresh.resolve(json({ accessToken: "stale-access", refreshToken: "stale-refresh" }));
    await oldSettled;

    expect(getAccessToken()).toBe("fresh-access-2");
    expect(getRefreshToken()).toBe("fresh-refresh-2");
    expect(logoutEvents()).toHaveLength(0);
  });
});
