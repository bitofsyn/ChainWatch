// 잠든 서버 깨우기를 돕는 Worker 쪽 함수들.
// Workers는 진입 파일(index.js)의 이름 있는 export를 엔트리포인트로 해석하므로 상수·보조 함수는 이 파일에 둔다.

/** 방문자 브라우저가 직접 깨울 서버 주소를 알려 주는 경로. 백엔드로 전달하지 않고 Worker가 답한다. */
export const WAKE_TARGETS_PATH = "/api/wake-targets";

export const WAKING_MESSAGE = "서버를 깨우는 중입니다. 1~2분 뒤 다시 시도해주세요.";

/**
 * 잠든 무료 서버(Render)는 Worker 같은 데이터센터에서 온 요청에 429 챌린지 페이지를 돌려주고 기동하지 않는다
 * (2026-11-29 운영에서 확인: Worker 요청 14회로 3.5분 동안 백엔드가 깨지 않았고, 브라우저의 직접 요청 한 번에 깨어났다).
 * 그래서 서버를 깨우는 일은 방문자 브라우저가 맡고, Worker는 깨울 주소만 알려 준다.
 */
export function wakeTargets(env) {
  const targets = [];
  if (env.BACKEND_URL) {
    targets.push(new URL("/api/health", env.BACKEND_URL).toString());
  }
  if (env.AI_HEALTH_URL) {
    targets.push(env.AI_HEALTH_URL);
  }
  return targets;
}

/** 백엔드가 아니라 호스팅이 돌려준 응답(잠든 서버의 챌린지·기동 중 페이지)인지. 백엔드 오류는 JSON이다. */
export function isWakingResponse(response) {
  const waking = [429, 502, 503, 504].includes(response.status);
  const contentType = response.headers.get("content-type") ?? "";
  return waking && !contentType.includes("application/json");
}
