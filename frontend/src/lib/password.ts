import { ApiError } from "../api";

export const PASSWORD_MIN_LENGTH = 8;
export const PASSWORD_MAX_LENGTH = 100;

export interface PasswordChangeValues {
  currentPassword: string;
  newPassword: string;
  confirmation: string;
}

/** 서버의 길이 정책과 클라이언트에서 확인 가능한 일치 조건만 선검증한다. */
export function validatePasswordChange(values: PasswordChangeValues): string | null {
  if (!values.currentPassword || !values.newPassword || !values.confirmation) {
    return "모든 비밀번호 입력란을 채워주세요.";
  }
  if (values.newPassword.length < PASSWORD_MIN_LENGTH || values.newPassword.length > PASSWORD_MAX_LENGTH) {
    return `새 비밀번호는 ${PASSWORD_MIN_LENGTH}자 이상 ${PASSWORD_MAX_LENGTH}자 이하여야 합니다.`;
  }
  if (values.newPassword !== values.confirmation) {
    return "새 비밀번호 확인값이 일치하지 않습니다.";
  }
  if (values.currentPassword === values.newPassword) {
    return "현재 사용 중인 비밀번호로 변경할 수 없습니다.";
  }
  return null;
}

export function describePasswordChangeError(cause: unknown): string {
  if (cause instanceof ApiError) {
    if (cause.serverCode === "CURRENT_PASSWORD_MISMATCH") {
      return "현재 비밀번호가 올바르지 않습니다.";
    }
    if (cause.serverCode === "PASSWORD_POLICY_VIOLATION" && cause.serverMessage) {
      return cause.serverMessage;
    }
    if (cause.status === 401) {
      return "세션이 만료되었습니다. 다시 로그인해주세요.";
    }
    if (cause.serverMessage) {
      return cause.serverMessage;
    }
  }
  return "비밀번호를 변경하지 못했습니다. 잠시 후 다시 시도해주세요.";
}
