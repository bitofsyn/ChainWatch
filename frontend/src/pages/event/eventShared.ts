import { ApiError } from "../../api";

/** AI 분석 요청과 상태 변경이 같은 기준으로 오류 문구를 고른다. */
export function resolveActionError(cause: unknown, fallback: string): string {
  if (cause instanceof ApiError && cause.status === 401) {
    return "인증이 만료되었습니다. 관리자 페이지에서 다시 로그인해주세요.";
  }
  if (cause instanceof ApiError && cause.status === 403) {
    return "이 작업을 수행할 권한이 없습니다.";
  }
  if (cause instanceof ApiError && cause.serverMessage) {
    return cause.serverMessage;
  }
  return fallback;
}
