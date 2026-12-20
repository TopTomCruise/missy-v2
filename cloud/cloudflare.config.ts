import { bindings, defineConfig, exports } from "cf/config";

const workerName = "missy-cloud-staging";

// 為什麼：Gemini 付費金鑰還沒備好；staging 若宣告這個 secret，部署會因缺少必要 secret 被擋。
// 金鑰備好後把這個常數改成 true 走一般 PR。
export const DECLARE_GEMINI_API_KEY_IN_STAGING = false;

export function workerConfigForMode(
  mode: string | undefined,
  declareGeminiInStaging: boolean = DECLARE_GEMINI_API_KEY_IN_STAGING,
) {
  return {
    worker: {
      name: workerName,
      entrypoint: "src/index.ts",
      compatibilityDate: "2026-12-01",
      compatibilityFlags: ["nodejs_compat"],
      workersDev: true,
      previewUrls: false,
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
        OPENDESIGN_API_KEY: bindings.secret(),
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
