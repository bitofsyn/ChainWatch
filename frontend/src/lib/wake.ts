// 잠든 무료 서버를 방문자의 브라우저가 직접 깨운다.
//
// 무료 호스팅(Render)은 15분간 요청이 없으면 서버를 재운다. 잠든 서버는 Cloudflare Worker 같은 데이터센터에서
// 온 요청에 429 챌린지를 돌려주고 기동하지 않아, /api를 Worker로만 부르면 백엔드도 AI 서버도 깨어나지 않는다
// (2026-11-29 운영에서 확인). 방문자 브라우저가 보낸 요청은 깨우므로, 페이지가 열릴 때와 서버가 잠든 듯한
// 응답을 받았을 때 Worker가 알려 준 주소로 no-cors 요청을 보낸다. 응답 내용은 필요 없고 도착하기만 하면 된다.
// 주기적으로 깨워 두지는 않는다. 실제 방문이 있을 때만 서버를 쓴다.

/** Worker가 깨울 주소 목록을 돌려주는 경로. 로컬 개발(Vite·nginx)에서는 404라 아무것도 하지 않는다. */
export const WAKE_TARGETS_PATH = "/api/wake-targets";

/** 깨우기 요청 사이의 최소 간격. 여러 API 호출이 한꺼번에 실패해도 한 번만 보낸다. */
export const WAKE_MIN_INTERVAL_MS = 30_000;

let lastWakeAt = Number.NEGATIVE_INFINITY;

/** 서버가 잠들었거나 깨어나는 중일 때 받는 응답인지. */
export function suggestsSleepingServer(status: number): boolean {
  return status === 429 || status === 502 || status === 503 || status === 504;
}

/**
 * 깨울 주소를 받아 각각 no-cors 요청을 보낸다. 최소 간격 안에서는 다시 보내지 않고 false를 돌려준다.
 * 잠든 서버로 간 요청은 기동이 끝날 때까지(1분 안팎) 붙잡혀 있으므로 호출한 쪽은 기다리지 않는다.
 */
export async function wakeServers(now: number = Date.now(), fetchImpl: typeof fetch = fetch): Promise<boolean> {
  if (now - lastWakeAt < WAKE_MIN_INTERVAL_MS) {
    return false;
  }
  lastWakeAt = now;
  try {
    const response = await fetchImpl(WAKE_TARGETS_PATH, { cache: "no-store" });
    if (!response.ok) {
      return true;
    }
    const body = (await response.json()) as { targets?: unknown };
    const targets = Array.isArray(body.targets)
      ? body.targets.filter((target): target is string => typeof target === "string" && /^https?:\/\//.test(target))
      : [];
    await Promise.all(
      targets.map((target) => fetchImpl(target, { mode: "no-cors", cache: "no-store" }).catch(() => undefined))
    );
  } catch {
    // 깨울 주소를 받지 못해도 화면 동작에는 영향이 없다.
  }
  return true;
}

/**
 * 서버가 깨어나는 동안 다시 시도하는 최대 시간. 잠든 서버로 간 요청은 기동이 끝날 때까지 붙잡혀 있거나
 * (2026-12-02 운영: 둘러보기 요청이 1분 넘게 응답 없이 기다렸다) Worker가 "깨우는 중" 503으로 바꿔 돌려준다.
 */
export const WAKE_RETRY_DEADLINE_MS = 180_000;

/** "깨우는 중" 응답을 받은 뒤 다시 시도하기까지 기다리는 시간. */
export const WAKE_RETRY_DELAY_MS = 5_000;

export interface WakeRetryOptions {
  /** 서버가 잠들었거나 깨어나는 중이라 생긴 실패인지. 이런 실패만 다시 시도한다. */
  isWaking: (error: unknown) => boolean;
  deadlineMs?: number;
  delayMs?: number;
  now?: () => number;
  sleep?: (ms: number) => Promise<void>;
}

/**
 * 서버가 깨어나는 중이라 실패하면 기한까지 다시 시도한다. 방문자가 같은 버튼을 여러 번 누르지 않아도
 * 서버가 준비되는 대로 들어가게 하려는 것이다. 다른 실패이거나 기한을 넘기면 마지막 오류를 그대로 던진다.
 */
export async function retryWhileWaking<T>(task: () => Promise<T>, options: WakeRetryOptions): Promise<T> {
  const deadlineMs = options.deadlineMs ?? WAKE_RETRY_DEADLINE_MS;
  const delayMs = options.delayMs ?? WAKE_RETRY_DELAY_MS;
  const now = options.now ?? Date.now;
  const sleep = options.sleep ?? ((ms: number) => new Promise<void>((resolve) => setTimeout(resolve, ms)));
  const startedAt = now();
  for (;;) {
    try {
      return await task();
    } catch (error) {
      if (!options.isWaking(error) || now() - startedAt + delayMs > deadlineMs) {
        throw error;
      }
      await sleep(delayMs);
    }
  }
}

/** 테스트에서 최소 간격 상태를 초기화한다. */
export function resetWakeThrottle(): void {
  lastWakeAt = Number.NEGATIVE_INFINITY;
}
