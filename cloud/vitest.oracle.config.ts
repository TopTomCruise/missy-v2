import { defineConfig } from "vitest/config";

// Oracle 檔案跑在 Node，不進 workerd：`@tanstack/oracles` 需要 `node:async_hooks`
// 等內建模組，與 `vitest.config.ts` 的 Workers plugin 不相容。既有 `npm test`
// 的 include 不含 `oracle/`，兩套測試互不干擾。
export default defineConfig({
  test: {
    include: ["oracle/**/*.oracle.test.ts"],
    environment: "node",
  },
});
