import { beforeEach, describe, expect, it, vi } from "vitest";
import {
  WAKE_MIN_INTERVAL_MS,
  WAKE_RETRY_DEADLINE_MS,
  WAKE_RETRY_DELAY_MS,
  WAKE_TARGETS_PATH,
  resetWakeThrottle,
  retryWhileWaking,
  suggestsSleepingServer,
  wakeServers
} from "./wake";

const NOW = 1_795_947_000_000;
const BACKEND = "https://chainwatch-backend.onrender.com/api/health";
const AI = "https://chainwatch-ai-analysis.onrender.com/health";

function fetchReturning(targetsBody: unknown, status = 200) {
  return vi.fn(async (input: RequestInfo | URL) => {
    if (input === WAKE_TARGETS_PATH) {
      return new Response(JSON.stringify(targetsBody), { status, headers: { "Content-Type": "application/json" } });
    }
    return new Response(null, { status: 200 });
  });
}

describe("wakeServers", () => {
  beforeEach(() => {
    resetWakeThrottle();
  });

  it("Worker가 알려 준 서버마다 no-cors 요청을 보낸다", async () => {
    const fetchImpl = fetchReturning({ targets: [BACKEND, AI] });

    await expect(wakeServers(NOW, fetchImpl)).resolves.toBe(true);

    expect(fetchImpl).toHaveBeenCalledWith(WAKE_TARGETS_PATH, { cache: "no-store" });
    expect(fetchImpl).toHaveBeenCalledWith(BACKEND, { mode: "no-cors", cache: "no-store" });
    expect(fetchImpl).toHaveBeenCalledWith(AI, { mode: "no-cors", cache: "no-store" });
  });

  it("최소 간격 안에서는 다시 보내지 않고, 지나면 다시 보낸다", async () => {
    const fetchImpl = fetchReturning({ targets: [BACKEND] });

    await wakeServers(NOW, fetchImpl);
    await expect(wakeServers(NOW + WAKE_MIN_INTERVAL_MS - 1, fetchImpl)).resolves.toBe(false);
    expect(fetchImpl).toHaveBeenCalledTimes(2);

    await expect(wakeServers(NOW + WAKE_MIN_INTERVAL_MS, fetchImpl)).resolves.toBe(true);
    expect(fetchImpl).toHaveBeenCalledTimes(4);
  });

  it("로컬 개발처럼 깨울 주소가 없으면(404) 아무 서버도 부르지 않는다", async () => {
    const fetchImpl = fetchReturning({ message: "Not Found" }, 404);

    await wakeServers(NOW, fetchImpl);

    expect(fetchImpl).toHaveBeenCalledTimes(1);
  });

  it("http(s) 주소가 아닌 값은 무시한다", async () => {
    const fetchImpl = fetchReturning({ targets: ["javascript:alert(1)", 42, BACKEND] });

    await wakeServers(NOW, fetchImpl);

    expect(fetchImpl).toHaveBeenCalledTimes(2);
    expect(fetchImpl).toHaveBeenLastCalledWith(BACKEND, { mode: "no-cors", cache: "no-store" });
  });

  it("깨우기 요청이 실패해도 예외를 던지지 않는다", async () => {
    const fetchImpl = vi.fn(async (input: RequestInfo | URL) => {
      if (input === WAKE_TARGETS_PATH) {
        return new Response(JSON.stringify({ targets: [BACKEND] }), { status: 200 });
      }
      throw new TypeError("Failed to fetch");
    });

    await expect(wakeServers(NOW, fetchImpl)).resolves.toBe(true);
  });
});

describe("suggestsSleepingServer", () => {
  it("잠든 서버의 챌린지·기동 중 응답은 깨우기 대상이다", () => {
    expect([429, 502, 503, 504].every(suggestsSleepingServer)).toBe(true);
  });

  it("인증 실패나 일반 오류는 깨우기 대상이 아니다", () => {
    expect([200, 400, 401, 403, 404, 500].some(suggestsSleepingServer)).toBe(false);
  });
});

describe("retryWhileWaking", () => {
  class WakingError extends Error {}

  /** 가짜 시계: sleep이 호출될 때만 시간이 흐른다. */
  function fakeClock() {
    let current = NOW;
    return {
      now: () => current,
      sleep: vi.fn(async (ms: number) => {
        current += ms;
      })
    };
  }

  const isWaking = (error: unknown) => error instanceof WakingError;

  it("서버가 깨어나는 동안 실패하면 기다렸다가 다시 시도해 결과를 돌려준다", async () => {
    const clock = fakeClock();
    const task = vi
      .fn<() => Promise<string>>()
      .mockRejectedValueOnce(new WakingError())
      .mockRejectedValueOnce(new WakingError())
      .mockResolvedValue("ok");

    await expect(retryWhileWaking(task, { isWaking, ...clock })).resolves.toBe("ok");

    expect(task).toHaveBeenCalledTimes(3);
    expect(clock.sleep).toHaveBeenCalledTimes(2);
    expect(clock.sleep).toHaveBeenCalledWith(WAKE_RETRY_DELAY_MS);
  });

  it("깨우기와 상관없는 실패는 다시 시도하지 않는다", async () => {
    const clock = fakeClock();
    const failure = new Error("401");
    const task = vi.fn<() => Promise<string>>().mockRejectedValue(failure);

    await expect(retryWhileWaking(task, { isWaking, ...clock })).rejects.toBe(failure);

    expect(task).toHaveBeenCalledTimes(1);
    expect(clock.sleep).not.toHaveBeenCalled();
  });

  it("기한을 넘기면 마지막 오류를 던진다", async () => {
    const clock = fakeClock();
    const task = vi.fn<() => Promise<string>>().mockRejectedValue(new WakingError());

    await expect(retryWhileWaking(task, { isWaking, ...clock })).rejects.toBeInstanceOf(WakingError);

    // 기한 안에서 기다린 시간만큼만 다시 시도한다.
    expect(clock.now() - NOW).toBeLessThanOrEqual(WAKE_RETRY_DEADLINE_MS);
    expect(task).toHaveBeenCalledTimes(WAKE_RETRY_DEADLINE_MS / WAKE_RETRY_DELAY_MS + 1);
  });
});
