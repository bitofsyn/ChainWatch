// 잠든 AI 분석 서버를 Worker가 밖에서 깨우는 보조 기능.

// AI 서버를 깨우는 요청 사이의 최소 간격. 무료 호스팅은 15분간 요청이 없으면 잠들므로 그보다 짧게 둔다.
const AI_WAKE_INTERVAL_MS = 5 * 60 * 1000;
let lastAiWakeAt = 0;

/**
 * 무료 호스팅의 AI 분석 서버는 요청이 없으면 잠든다. 같은 호스팅 안의 백엔드가 보낸 요청은
 * 잠든 서버에서 즉시 실패하고 서버를 깨우지도 못했다(2026-11-29 운영에서 확인: 자동 분석이
 * 30분 동안 전부 실패). 그래서 사용자의 API 요청이 들어올 때 Worker가 밖에서 상태 확인 주소를
 * 한 번씩 불러 깨워 둔다. AI_HEALTH_URL이 없으면 아무것도 하지 않는다.
 */
export function wakeAiServer(env, ctx, now = Date.now()) {
  if (!env.AI_HEALTH_URL || now - lastAiWakeAt < AI_WAKE_INTERVAL_MS) {
    return false;
  }
  lastAiWakeAt = now;
  // 응답을 기다리지 않는다. 요청이 도착하기만 하면 서버가 기동을 시작한다.
  ctx.waitUntil(fetch(env.AI_HEALTH_URL).catch(() => undefined));
  return true;
}
