import { readFileSync } from "node:fs";
import { expect, test } from "vitest";

const read = (path) => readFileSync(new URL(path, import.meta.url), "utf8");
const workersCsp = read("../public/_headers").match(/Content-Security-Policy: (.+)/)[1];

test("Cloudflare와 홈서버(nginx)가 같은 CSP를 쓴다", () => {
  expect(read("../nginx.conf").match(/Content-Security-Policy "([^"]+)"/)[1]).toBe(workersCsp);
});

test("브라우저가 깨우는 AI 서버 주소를 CSP가 허용한다", () => {
  const aiHealthUrl = read("../wrangler.jsonc").match(/"AI_HEALTH_URL": "([^"]+)"/)[1];
  expect(workersCsp).toContain(new URL(aiHealthUrl).origin);
});

test("인라인 스크립트를 허용하지 않는다", () => {
  expect(workersCsp).toContain("script-src 'self';");
  expect(workersCsp).not.toContain("unsafe-");
});
