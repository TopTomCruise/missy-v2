import { defineConfig } from "vitest/config";
import { cloudflareTest } from "@cloudflare/vitest-plugin";

export default defineConfig({
  plugins: [
    cloudflareTest({
      wrangler: { configPath: "./wrangler.toml" },
      miniflare: {
        // 測試用固定密鑰與 ENV：正式環境的 ENV 只來自部署設定，不寫在 wrangler.toml。
        bindings: {
          ENV: "local",
          DEV_TOKEN_SECRET: "test-secret-do-not-use-anywhere-else",
          // 音訊上限是全域計數：同一個測試檔共用 DO storage，若不調高，幾十段上傳就會撞到
          // 正式預設（240 分鐘）而讓不相關的測試紅掉。配額測試自己用 bindings 覆寫成小值。
          AUDIO_MINUTES_PER_DAY: "100000",
          // 假金鑰：alarm 重試測試要讓 WorkspaceDO 建得起 Soniox cleanup client。
          SONIOX_API_KEY: "test-soniox-key-not-real",
          OPENDESIGN_API_KEY: "test-opendesign-key-not-real",
        },
      },
    }),
  ],
  test: {
    include: ["test/**/*.test.ts"],
    // fast-check 的逐步 HTTP 序列在 workerd 內跑；縮短單一案例上限避免卡住。
    testTimeout: 60_000,
  },
});
