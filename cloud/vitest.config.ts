import { defineConfig } from "vitest/config";
import { cloudflareTest } from "@cloudflare/vitest-plugin";

export default defineConfig({
  plugins: [
    cloudflareTest({
      wrangler: { configPath: "./wrangler.toml" },
      miniflare: {
        // 測試用固定密鑰與 ENV：正式環境的 ENV 只來自部署設定，不寫在 wrangler.toml。
        bindings: { ENV: "local", DEV_TOKEN_SECRET: "test-secret-do-not-use-anywhere-else" },
      },
    }),
  ],
  test: {
    include: ["test/**/*.test.ts"],
    // fast-check 的逐步 HTTP 序列在 workerd 內跑；縮短單一案例上限避免卡住。
    testTimeout: 60_000,
  },
});
