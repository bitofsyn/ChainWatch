// @vitest-environment jsdom
import { act, cleanup, renderHook, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { LOGOUT_EVENT, requestJson } from "../lib/http";
import { WAKE_TARGETS_PATH } from "../lib/wake";
import type { OpsOverview } from "../types";
import { useOverviewData, type OpsRange } from "./useOverviewData";

function overview(range: string): OpsOverview {
  return {
    generatedAt: "2026-12-18T00:00:00Z",
    range,
    bucket: "1h",
    collector: { chainHead: 100, lastCollectedBlock: 100, lagBlocks: 0, confirmationDepth: 12, status: "UP" },
    kpis: {
      transactionsPerMinute: 0,
      transactionsDeltaPercent: null,
      detectionRatePercent: null,
      detectedLast5m: 0,
      backlogCount: 0,
      oldestBacklogAgeSeconds: null,
      dltCount: null
    },
    series: [],
    riskStatusMatrix: [],
    eventTypes: []
  };
}

const json = (body: unknown, status = 200) =>
  new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } });

interface PendingCall {
  url: string;
  signal: AbortSignal | null;
  resolve: (response: Response) => void;
}

/** overview 요청만 붙잡아 두고 나머지 위젯은 바로 응답한다. */
let pending: PendingCall[] = [];
/** false면 abort를 무시하는 fetch(늦게 도착한 응답)를 흉내 낸다. */
let honorAbort = true;
const fetchMock = vi.fn<typeof fetch>();

function installFetch() {
  fetchMock.mockImplementation((input, init) => {
    const url = String(input);
    const signal = init?.signal ?? null;
    if (!url.startsWith("/api/ops/overview")) {
      if (url.startsWith("/api/events?")) {
        return Promise.resolve(json({ content: [] }));
      }
      return Promise.resolve(json(url.startsWith("/api/feed/") ? [] : {}));
    }
    return new Promise<Response>((resolve, reject) => {
      pending.push({ url, signal, resolve });
      if (honorAbort) {
        signal?.addEventListener("abort", () => reject(new DOMException("aborted", "AbortError")));
      }
    });
  });
}

const overviewCall = (range: string) => {
  const call = pending.find((item) => item.url.includes(`range=${range}`));
  if (!call) {
    throw new Error(`no pending overview request for ${range}`);
  }
  return call;
};

beforeEach(() => {
  sessionStorage.clear();
  pending = [];
  honorAbort = true;
  fetchMock.mockReset();
  installFetch();
  vi.stubGlobal("fetch", fetchMock);
});

afterEach(() => {
  cleanup();
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
});

describe("useOverviewData 요청 취소", () => {
  it("range가 바뀌면 이전 조회를 취소하고, 늦게 도착한 이전 응답이 새 데이터를 덮어쓰지 않는다", async () => {
    honorAbort = false;
    const { result, rerender } = renderHook(({ range }: { range: OpsRange }) => useOverviewData(range), {
      initialProps: { range: "1h" }
    });
    await waitFor(() => expect(pending).toHaveLength(1));
    const stale = overviewCall("1h");

    rerender({ range: "24h" });
    await waitFor(() => expect(pending).toHaveLength(2));
    expect(stale.signal?.aborted).toBe(true);

    await act(async () => {
      overviewCall("24h").resolve(json(overview("24h")));
    });
    await waitFor(() => expect(result.current.overview?.range).toBe("24h"));

    await act(async () => {
      stale.resolve(json(overview("1h")));
    });
    expect(result.current.overview?.range).toBe("24h");
    expect(result.current.overviewError).toBe(false);
  });

  it("언마운트하면 진행 중인 요청을 모두 취소하고 이후 상태를 바꾸지 않는다", async () => {
    honorAbort = false;
    let renders = 0;
    const { result, unmount } = renderHook(() => {
      renders += 1;
      return useOverviewData("1h");
    });
    await waitFor(() => expect(pending).toHaveLength(1));
    const signals = fetchMock.mock.calls.map(([, init]) => init?.signal);
    expect(signals).toHaveLength(7);

    unmount();
    expect(signals.every((signal) => signal?.aborted === true)).toBe(true);

    const rendersAtUnmount = renders;
    const stateAtUnmount = result.current;
    await act(async () => {
      overviewCall("1h").resolve(json(overview("1h")));
    });
    expect(renders).toBe(rendersAtUnmount);
    expect(result.current).toBe(stateAtUnmount);
    expect(result.current.overview).toBeNull();
    // 언마운트 뒤에는 다음 polling도 예약돼 있지 않다.
    expect(fetchMock).toHaveBeenCalledTimes(7);
  });

  it("취소된 요청(AbortError)은 오류 상태로 드러나지 않고 서버 깨우기도 부르지 않는다", async () => {
    const { result, rerender } = renderHook(({ range }: { range: OpsRange }) => useOverviewData(range), {
      initialProps: { range: "1h" }
    });
    await waitFor(() => expect(pending).toHaveLength(1));

    // 1h 조회는 AbortError로 끝나고 24h 조회는 아직 진행 중이다.
    rerender({ range: "24h" });
    await waitFor(() => expect(pending).toHaveLength(2));
    await act(async () => {});
    expect(result.current.overviewError).toBe(false);
    expect(result.current.allFailed).toBe(false);
    expect(result.current.loading).toBe(true);

    await act(async () => {
      overviewCall("24h").resolve(json(overview("24h")));
    });
    await waitFor(() => expect(result.current.overview?.range).toBe("24h"));
    expect(result.current.overviewError).toBe(false);
    expect(fetchMock.mock.calls.some(([input]) => String(input) === WAKE_TARGETS_PATH)).toBe(false);
  });
});

describe("requestJson 요청 취소", () => {
  it("취소된 요청이 늦게 받은 401은 토큰 갱신·로그아웃으로 이어지지 않는다", async () => {
    sessionStorage.setItem("chainwatch-access-token", "access");
    sessionStorage.setItem("chainwatch-refresh-token", "refresh");
    const onLogout = vi.fn();
    window.addEventListener(LOGOUT_EVENT, onLogout);
    const controller = new AbortController();
    fetchMock.mockReset();
    fetchMock.mockImplementation(async () => {
      controller.abort();
      return json({ message: "expired" }, 401);
    });

    await expect(requestJson("/api/events/stats", { signal: controller.signal })).rejects.toMatchObject({
      name: "AbortError"
    });
    expect(fetchMock).toHaveBeenCalledTimes(1);
    expect(onLogout).not.toHaveBeenCalled();
    expect(sessionStorage.getItem("chainwatch-access-token")).toBe("access");
    window.removeEventListener(LOGOUT_EVENT, onLogout);
  });
});
