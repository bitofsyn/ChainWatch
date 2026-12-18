import { clearTokens, getAccessToken, getRefreshToken, getSessionEpoch, setTokens } from "./auth";
import { suggestsSleepingServer, wakeServers } from "./wake";

export class ApiError extends Error {
  constructor(
    public status: number,
    public serverMessage: string | null = null,
    public serverCode: string | null = null,
    /** 서버가 Retry-After로 알려 준 대기 시간(초). */
    public retryAfterSeconds: number | null = null
  ) {
    super(serverMessage ?? `API request failed: ${status}`);
  }
}

/**
 * 서버가 잠들었거나 깨어나는 중이라 생긴 실패인지. 호스팅·Worker가 돌려준 429·502·503·504와
 * 연결 자체의 실패(fetch가 던지는 TypeError)가 해당한다. 요청 취소(AbortError)는 아니다.
 * 백엔드가 오류 코드를 담아 직접 보낸 429는 요청 횟수 제한이므로 다시 시도하지 않는다.
 */
export function isServerWakingError(error: unknown): boolean {
  if (error instanceof ApiError) {
    return suggestsSleepingServer(error.status) && !(error.status === 429 && error.serverCode != null);
  }
  return error instanceof TypeError;
}

/** 세션이 완전히 만료됐을 때(리프레시 실패) AuthProvider가 수신하는 이벤트. */
export const LOGOUT_EVENT = "chainwatch:logout";

/**
 * 동시 401 다발 시 refresh 요청이 한 번만 나가도록 하는 단일 비행 프라미스.
 * 세션 세대를 함께 기억해, 이전 세션의 리프레시에 새 세션의 요청이 편승하지 않게 한다.
 */
let refreshInFlight: { epoch: number; promise: Promise<boolean> } | null = null;

async function refreshOnce(): Promise<boolean> {
  const epoch = getSessionEpoch();
  if (refreshInFlight?.epoch === epoch) {
    return refreshInFlight.promise;
  }
  const promise = (async () => {
    const refreshToken = getRefreshToken();
    if (!refreshToken) {
      return false;
    }
    try {
      const response = await fetch("/api/auth/refresh", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ refreshToken })
      });
      if (!response.ok) {
        return false;
      }
      const body = (await response.json()) as { accessToken: string; refreshToken: string };
      // 기다리는 사이 로그아웃·재로그인했다면 지난 세션의 토큰을 되살리지 않는다.
      if (getSessionEpoch() !== epoch) {
        return false;
      }
      setTokens(body.accessToken, body.refreshToken);
      return true;
    } catch {
      return false;
    }
  })();
  const flight = { epoch, promise };
  refreshInFlight = flight;
  void promise.finally(() => {
    if (refreshInFlight === flight) {
      refreshInFlight = null;
    }
  });
  return promise;
}

async function parseError(response: Response): Promise<ApiError> {
  let serverMessage: string | null = null;
  let serverCode: string | null = null;
  try {
    const body = (await response.json()) as { code?: string; message?: string };
    serverMessage = typeof body.message === "string" ? body.message : null;
    serverCode = typeof body.code === "string" ? body.code : null;
  } catch {
    // 본문이 JSON이 아니면 상태 코드만으로 오류를 만든다.
  }
  const retryAfter = Number.parseInt(response.headers.get("Retry-After") ?? "", 10);
  return new ApiError(response.status, serverMessage, serverCode, Number.isNaN(retryAfter) ? null : retryAfter);
}

export async function requestJson<T>(
  url: string,
  init: RequestInit = {},
  options: { allowEmptyResponse?: boolean } = {}
): Promise<T> {
  const doFetch = async (): Promise<Response> => {
    const headers = new Headers(init.headers);
    const token = getAccessToken();
    if (token) {
      headers.set("Authorization", `Bearer ${token}`);
    }
    try {
      const response = await fetch(url, { ...init, headers });
      // JSON 429는 깨어 있는 백엔드가 보낸 요청 횟수 제한이다.
      const rateLimited =
        response.status === 429 && (response.headers.get("Content-Type") ?? "").includes("application/json");
      if (suggestsSleepingServer(response.status) && !rateLimited) {
        void wakeServers();
      }
      return response;
    } catch (cause) {
      // 연결 자체가 실패해도 서버가 잠들었을 수 있다. 호출자가 취소한 요청은 실패가 아니다.
      if (!init.signal?.aborted) {
        void wakeServers();
      }
      throw cause;
    }
  };

  // 응답이 늦게 와도 어느 세션의 요청이었는지 알 수 있게 시작 시점의 세대를 잡아 둔다.
  const epoch = getSessionEpoch();
  let response = await doFetch();
  // 취소된 요청의 늦은 401이 토큰 갱신·로그아웃을 일으키지 않게 여기서 끝낸다.
  init.signal?.throwIfAborted();

  // 액세스 토큰 만료로 보이는 401은 리프레시 후 1회만 재시도한다.
  // 인증 엔드포인트 자체(로그인/리프레시)는 재시도 대상에서 제외.
  const isAuthEndpoint =
    url.startsWith("/api/auth/login") || url.startsWith("/api/auth/demo") || url.startsWith("/api/auth/refresh");
  if (response.status === 401 && !isAuthEndpoint && getSessionEpoch() === epoch && getRefreshToken()) {
    const refreshed = await refreshOnce();
    if (refreshed) {
      response = await doFetch();
    }
  }

  if (!response.ok) {
    if (response.status === 401 && !isAuthEndpoint && getSessionEpoch() === epoch) {
      // 리프레시로도 복구 불가: 세션 종료를 앱 전역에 알린다.
      // 이전 세션의 요청이 늦게 받은 401이면 지금 세션은 그대로 둔다.
      clearTokens();
      window.dispatchEvent(new Event(LOGOUT_EVENT));
    }
    throw await parseError(response);
  }

  const text = await response.text();
  if (text.trim().length === 0) {
    if (options.allowEmptyResponse) {
      return undefined as T;
    }
    throw new SyntaxError(`Expected a JSON response from ${url}, but the response body was empty`);
  }
  return JSON.parse(text) as T;
}

/** JSON 본문을 싣는 요청. 헤더와 직렬화를 엔드포인트마다 되풀이하지 않게 한다. */
function sendJson<T>(
  method: "POST" | "PATCH",
  url: string,
  body: unknown,
  options?: { allowEmptyResponse?: boolean }
): Promise<T> {
  return requestJson<T>(
    url,
    { method, headers: { "Content-Type": "application/json" }, body: JSON.stringify(body) },
    options
  );
}

export function postJson<T>(url: string, body: unknown, options?: { allowEmptyResponse?: boolean }) {
  return sendJson<T>("POST", url, body, options);
}

export function patchJson<T>(url: string, body: unknown, options?: { allowEmptyResponse?: boolean }) {
  return sendJson<T>("PATCH", url, body, options);
}
