import { describe, expect, it } from "vitest";
import { ApiError, isServerWakingError } from "./api";

describe("isServerWakingError", () => {
  it("잠든 서버의 챌린지·깨우는 중 응답과 연결 실패는 다시 시도할 대상이다", () => {
    expect([429, 502, 503, 504].every((status) => isServerWakingError(new ApiError(status)))).toBe(true);
    expect(isServerWakingError(new TypeError("Failed to fetch"))).toBe(true);
  });

  it("인증 실패·일반 오류·요청 취소는 다시 시도하지 않는다", () => {
    expect([400, 401, 403, 404, 500].some((status) => isServerWakingError(new ApiError(status)))).toBe(false);
    expect(isServerWakingError(new DOMException("aborted", "AbortError"))).toBe(false);
    expect(isServerWakingError(new Error("other"))).toBe(false);
  });
});
