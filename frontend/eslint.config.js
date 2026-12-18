import js from "@eslint/js";
import globals from "globals";
import reactHooks from "eslint-plugin-react-hooks";
import tseslint from "typescript-eslint";

export default tseslint.config(
  { ignores: ["dist", "node_modules", ".wrangler"] },
  js.configs.recommended,
  tseslint.configs.recommended,
  {
    files: ["src/**/*.{ts,tsx}"],
    extends: [reactHooks.configs.flat.recommended],
    languageOptions: { globals: globals.browser },
    rules: {
      "react-hooks/rules-of-hooks": "error",
      "react-hooks/exhaustive-deps": "warn",
      // React Compiler 계열 규칙. 지금 코드에서 걸리는 곳은 고치려면 동작(렌더·조회 시점)이 달라지므로
      // 경고로만 남기고, 로직을 손볼 때 함께 정리한다.
      "react-hooks/set-state-in-effect": "warn",
      "react-hooks/refs": "warn",
      "react-hooks/purity": "warn",
      "react-hooks/immutability": "warn"
    }
  },
  {
    // Cloudflare Worker와 그 테스트는 브라우저가 아닌 런타임에서 돈다.
    files: ["worker/**/*.js"],
    languageOptions: { globals: { ...globals.serviceworker, ...globals.node } }
  },
  {
    files: ["*.config.{js,ts}"],
    languageOptions: { globals: globals.node }
  }
);
