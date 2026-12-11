import { describe, expect, it } from "vitest";
import { ApiError } from "../api";
import { describePasswordChangeError, validatePasswordChange } from "./password";

describe("validatePasswordChange", () => {
  it("서버와 같은 길이 범위 및 필수값을 검증한다", () => {
    expect(validatePasswordChange({ currentPassword: "", newPassword: "", confirmation: "" }))
      .toContain("모든");
    expect(validatePasswordChange({ currentPassword: "old-password", newPassword: "short", confirmation: "short" }))
      .toContain("8자");
    const tooLong = "a".repeat(101);
    expect(validatePasswordChange({ currentPassword: "old-password", newPassword: tooLong, confirmation: tooLong }))
      .toContain("100자");
  });

  it("확인값 불일치와 현재 비밀번호 재사용을 차단한다", () => {
    expect(validatePasswordChange({ currentPassword: "old-password", newPassword: "new-password", confirmation: "different" }))
      .toContain("일치하지");
    expect(validatePasswordChange({ currentPassword: "same-password", newPassword: "same-password", confirmation: "same-password" }))
      .toContain("현재 사용 중");
  });

  it("유효한 입력을 허용한다", () => {
    expect(validatePasswordChange({ currentPassword: "old-password", newPassword: "new-password", confirmation: "new-password" }))
      .toBeNull();
  });
});

describe("describePasswordChangeError", () => {
  it("현재 비밀번호와 이력 재사용 오류를 구분한다", () => {
    expect(describePasswordChangeError(new ApiError(400, "wrong", "CURRENT_PASSWORD_MISMATCH")))
      .toContain("현재 비밀번호");
    expect(describePasswordChangeError(new ApiError(400, "최근 5개 비밀번호입니다.", "PASSWORD_POLICY_VIOLATION")))
      .toBe("최근 5개 비밀번호입니다.");
  });
});
