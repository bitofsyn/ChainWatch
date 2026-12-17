import { beforeEach, describe, expect, it, vi } from "vitest";
import { ApiError, isServerWakingError, requestJson } from "./api";

beforeEach(() => {
  const values = new Map<string, string>();
  vi.stubGlobal("sessionStorage", {
    getItem: (key: string) => values.get(key) ?? null,
    setItem: (key: string, value: string) => values.set(key, value),
    removeItem: (key: string) => values.delete(key)
  });
  vi.stubGlobal("window", { dispatchEvent: vi.fn() });
});

describe("isServerWakingError", () => {
  it("잠든 서버의 챌린지·깨우는 중 응답과 연결 실패는 다시 시도할 대상이다", () => {
    expect([429, 502, 503, 504].every((status) => isServerWakingError(new ApiError(status)))).toBe(true);
    expect(isServerWakingError(new TypeError("Failed to fetch"))).toBe(true);
  });

  it("백엔드가 코드를 담아 보낸 429는 요청 횟수 제한이라 다시 시도하지 않는다", () => {
    expect(isServerWakingError(new ApiError(429, "Too many", "LOGIN_RATE_LIMITED", 60))).toBe(false);
  });

  it("인증 실패·일반 오류·요청 취소는 다시 시도하지 않는다", () => {
    expect([400, 401, 403, 404, 500].some((status) => isServerWakingError(new ApiError(status)))).toBe(false);
    expect(isServerWakingError(new DOMException("aborted", "AbortError"))).toBe(false);
    expect(isServerWakingError(new Error("other"))).toBe(false);
  });
});

describe("requestJson success response parsing", () => {
  it.each([202, 204])("accepts an explicitly allowed empty %s response", async (status) => {
    vi.stubGlobal("fetch", vi.fn().mockResolvedValue(new Response(null, { status })));
    await expect(requestJson<void>("/empty", {}, { allowEmptyResponse: true })).resolves.toBeUndefined();
  });

  it("still parses a JSON body on a 202 response", async () => {
    vi.stubGlobal("fetch", vi.fn().mockResolvedValue(
      new Response('{"accepted":true}', { status: 202, headers: { "Content-Type": "application/json" } })
    ));
    await expect(requestJson<{ accepted: boolean }>("/accepted", {}, { allowEmptyResponse: true }))
      .resolves.toEqual({ accepted: true });
  });

  it("parses an ordinary 200 JSON response", async () => {
    vi.stubGlobal("fetch", vi.fn().mockResolvedValue(
      new Response('{"value":7}', { status: 200, headers: { "Content-Type": "application/json" } })
    ));
    await expect(requestJson<{ value: number }>("/json")).resolves.toEqual({ value: 7 });
  });

  it("rejects empty or malformed bodies when JSON is required", async () => {
    vi.stubGlobal("fetch", vi.fn().mockResolvedValueOnce(new Response(null, { status: 200 })));
    await expect(requestJson("/required")).rejects.toBeInstanceOf(SyntaxError);
    vi.stubGlobal("fetch", vi.fn().mockResolvedValueOnce(new Response("not-json", { status: 200 })));
    await expect(requestJson("/malformed")).rejects.toBeInstanceOf(SyntaxError);
  });

  it("preserves ApiError parsing for unsuccessful responses", async () => {
    vi.stubGlobal("fetch", vi.fn().mockResolvedValue(new Response(
      '{"code":"BAD_REQUEST","message":"invalid"}',
      { status: 400, headers: { "Content-Type": "application/json" } }
    )));
    await expect(requestJson("/error")).rejects.toMatchObject({
      status: 400, serverCode: "BAD_REQUEST", serverMessage: "invalid"
    });
  });
});
