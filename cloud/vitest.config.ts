import { defineConfig } from "vitest/config";
import { cloudflareTest } from "@cloudflare/vitest-plugin";

export default defineConfig({
  plugins: [
    cloudflareTest({
      wrangler: { configPath: "./wrangler.toml" },
      miniflare: {
        // 測試用固定密鑰；正式 dev token 密鑰只放本機 .dev.vars（不進版控）。
        bindings: { DEV_TOKEN_SECRET: "test-secret-do-not-use-anywhere-else" },
      },
    }),
  ],
  test: {
    include: ["test/**/*.test.ts"],
    // fast-check 的逐步 HTTP 序列在 workerd 內跑；縮短單一案例上限避免卡住。
    testTimeout: 60_000,
  },
});
