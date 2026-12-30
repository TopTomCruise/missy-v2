import { bindings, defineConfig, exports } from "cf/config";

const workerName = "missy-cloud-staging";

// 為什麼：付費專案金鑰與 #239 虛構音檔煙霧測試已通過，staging 宣告此 secret 啟用通話判斷。
export const DECLARE_GEMINI_API_KEY_IN_STAGING = true;

export function workerConfigForMode(
  mode: string | undefined,
  declareGeminiInStaging: boolean = DECLARE_GEMINI_API_KEY_IN_STAGING,
) {
  return {
    worker: {
      name: workerName,
      entrypoint: "src/index.ts",
      compatibilityDate: "2026-12-01",
      // `global_fetch_strictly_public`（票 #530，抓使用者給的網址）：對外 fetch 一律走公開網路，
      // 不走同一個 zone 的內部捷徑直打來源伺服器。
      compatibilityFlags: ["nodejs_compat", "global_fetch_strictly_public"],
      workersDev: true,
      previewUrls: false,
      // 只有 staging 保存紀錄（票 #401，查草稿耗時與失敗原因）。呼叫紀錄關掉：它會帶請求標頭，
      // 標頭裡有使用者記住的詞。紀錄平台仍替 `src/log.ts` 的每一行附上請求方法、網址與路徑：
      // 網址參數用 `redactQueryString` 去掉；路徑會留下，可以接受，因為路徑參數都是編號
      // （隨機、摘要、序號或固定代碼，不含名稱與文字），雲端也不從網址參數讀資料（checkRules 守著）。
      ...(mode === "staging"
        ? {
            observability: {
              enabled: true,
              redactQueryString: true,
              logs: { enabled: true, invocationLogs: false, persist: true },
              traces: { enabled: false },
            },
          }
        : {}),
      env: {
        // staging 的 `ENV` 由這裡決定；其他 mode 一律當 secret 宣告，值只能來自 `.dev.vars`，
        // 沒給值就不是 `local`，維持 fail closed——寫死成 `local` 會讓打錯 mode 的 deploy 打開 dev 登入。
        ENV: mode === "staging" ? bindings.text("staging") : bindings.secret(),
        // cf 只把這裡宣告過的 binding 帶進 Worker；漏一個就是本機與 staging 都靜默拿不到值。
        DEV_TOKEN_SECRET: bindings.secret(),
        GOOGLE_OAUTH_CLIENT_ID: bindings.secret(),
        // Gmail 連接用：Web client 的 secret（換權杖）與權杖的加密金鑰。兩者都只從 secret 讀。
        GOOGLE_OAUTH_CLIENT_SECRET: bindings.secret(),
        GMAIL_TOKEN_ENCRYPTION_KEY: bindings.secret(),
        // 允許登入的 Google 信箱清單；repo 公開後不把真實信箱寫進版控，只從 secret 讀。
        ALLOWED_GOOGLE_EMAILS: bindings.secret(),
        SONIOX_API_KEY: bindings.secret(),
        // 票 #560：改這一行即可在 commandcode 與 openkodo 之間切換，兩邊密鑰都保留。
        LLM_PROVIDER: bindings.text("commandcode"),
        OPENKODO_API_KEY: bindings.secret(),
        COMMANDCODE_API_KEY: bindings.secret(),
        FCM_SERVICE_ACCOUNT_JSON: bindings.secret(),
        // Gemini Decision 2 付費層金鑰；只准付費層，免費層會拿資料改善產品。
        ...(mode !== "staging" || declareGeminiInStaging ? { GEMINI_API_KEY: bindings.secret() } : {}),
        WORKSPACE: bindings.durableObject({ worker: workerName, exportName: "WorkspaceDO" }),
        DIRECTORY: bindings.durableObject({ worker: workerName, exportName: "DirectoryDO" }),
      },
      // cf 依此宣告建立或遷移 Durable Object 的 SQLite namespaces。
      exports: {
        WorkspaceDO: exports.durableObject({ storage: "sqlite" }),
        DirectoryDO: exports.durableObject({ storage: "sqlite" }),
      },
    },
  };
}

export default defineConfig(({ mode }) => workerConfigForMode(mode));
