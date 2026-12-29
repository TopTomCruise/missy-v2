import { defineConfig } from "vitest/config";
import { cloudflareTest } from "@cloudflare/vitest-plugin";

export default defineConfig({
  plugins: [
    cloudflareTest({
      config: true,
      miniflare: {
        // Vitest 的模擬環境使用固定測試值，部署環境使用 cloudflare.config.ts 的 staging 設定。
        bindings: {
          ENV: "local",
          DEV_TOKEN_SECRET: "test-secret-do-not-use-anywhere-else",
          // config 已把四個金鑰宣告成 secret；測試預設未設定（空字串）才算得出「沒 client ID 就 fail closed」。
          GOOGLE_OAUTH_CLIENT_ID: "",
          // 預設白名單就是 Google 測試 claims 用的那個 @.example 信箱；
          // 「名單未設／空字串／只有逗號」的失敗案例自己用 bindings 覆寫。
          ALLOWED_GOOGLE_EMAILS: "tom@qinghe.example",
          // 音訊與 Token 上限都是全域計數：同一個測試檔共用 DO storage，若不調高，幾段音訊或
          // 幾份草稿就會撞到正式預設而讓不相關的測試紅掉。配額測試自己用 bindings 覆寫成小值。
          AUDIO_MINUTES_PER_DAY: "100000",
          LLM_TOKENS_PER_DAY: "100000000",
          // 假金鑰：alarm 重試測試要讓 WorkspaceDO 建得起 Soniox cleanup client。
          SONIOX_API_KEY: "test-soniox-key-not-real",
          LLM_PROVIDER: "commandcode",
          OPENKODO_API_KEY: "test-openkodo-key-not-real",
          COMMANDCODE_API_KEY: "test-commandcode-key-not-real",
          FCM_SERVICE_ACCOUNT_JSON: "",
          GEMINI_API_KEY: "test-gemini-key-not-real",
          // 票 #433：背景讀信在 DO 裡解密權杖，吃的是 DO 自己的綁定。
          GOOGLE_OAUTH_CLIENT_SECRET: "test-web-client-secret",
          GMAIL_TOKEN_ENCRYPTION_KEY: "test-gmail-token-encryption-key-not-real",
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
