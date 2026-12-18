/**
 * 토큰 저장소. sessionStorage 사용(탭 닫으면 소멸) — XSS에 노출되면 토큰도 노출되는
 * 트레이드오프는 내부 운영 콘솔 특성상 수용한다(프로젝트 결정).
 * 액세스 토큰(60분)과 회전식 리프레시 토큰(14일)을 분리 보관한다.
 */
const ACCESS_TOKEN_KEY = "chainwatch-access-token";
const REFRESH_TOKEN_KEY = "chainwatch-refresh-token";
/** 구버전 단일 토큰 키 — 발견 시 제거만 한다(재사용 불가: 응답 형식이 다름). */
const LEGACY_TOKEN_KEY = "chainwatch-admin-token";

/**
 * 세션 세대. 로그인·로그아웃마다 올라간다. 이전 세션에서 시작한 리프레시나 늦게 도착한 401이
 * 지금 세션의 토큰을 되살리거나 지우지 못하게, 시작할 때의 값과 비교하는 데 쓴다.
 */
let sessionEpoch = 0;

export function getSessionEpoch(): number {
  return sessionEpoch;
}

export function getAccessToken(): string | null {
  sessionStorage.removeItem(LEGACY_TOKEN_KEY);
  return sessionStorage.getItem(ACCESS_TOKEN_KEY);
}

export function getRefreshToken(): string | null {
  return sessionStorage.getItem(REFRESH_TOKEN_KEY);
}

export function setTokens(accessToken: string, refreshToken: string) {
  sessionStorage.setItem(ACCESS_TOKEN_KEY, accessToken);
  sessionStorage.setItem(REFRESH_TOKEN_KEY, refreshToken);
}

/** 로그인으로 새 세션을 시작한다. 리프레시의 토큰 교체(setTokens)와 달리 세대를 올린다. */
export function startSession(accessToken: string, refreshToken: string) {
  sessionEpoch += 1;
  setTokens(accessToken, refreshToken);
}

export function clearTokens() {
  sessionEpoch += 1;
  sessionStorage.removeItem(ACCESS_TOKEN_KEY);
  sessionStorage.removeItem(REFRESH_TOKEN_KEY);
  sessionStorage.removeItem(LEGACY_TOKEN_KEY);
}

export function hasTokens(): boolean {
  return getAccessToken() !== null;
}
