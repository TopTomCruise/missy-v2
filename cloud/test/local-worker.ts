import type { ExecutionContext } from "@cloudflare/workers-types";

import { createApp } from "../src/app";
import type { Env } from "../src/env";
import { createFakeProviders } from "../src/providers/index";

/**
 * 本機跨端整合測試專用入口（不是正式部署入口）：供應商固定用假 STT／LLM，
 * 密鑰用這裡自編的測試值，不讀 `.dev.vars`、不連任何外部 API。
 * `cloud/vite.integration.config.mts` 把 Worker entrypoint 換成這個檔案，跑在 8797。
 */
export const LOCAL_TEST_SECRET = "missy-local-integration-secret-not-a-real-key";
export const LOCAL_TEST_ENV: Env["ENV"] = "local";

// 假的期限解析：說「再看看」算看不出（4xx），其餘回固定日期，讓跨端測試能分別走成功與被拒絕。
const app = createApp({
  providers: createFakeProviders({
    llm: {
      todoReply: (request) => (request.replyText.includes("再看看") ? {} : { dueDate: "2026-01-09" }),
    },
  }),
});

export { WorkspaceDO } from "../src/workspace-do";
export { DirectoryDO } from "../src/directory-do";

export default {
  fetch(request: Request, env: Env, ctx: ExecutionContext): Response | Promise<Response> {
    // Durable Object 與佇列用的 binding 從正式設定來；只有純量設定換成測試值。
    const testEnv: Env = {
      ...env,
      ENV: LOCAL_TEST_ENV,
      DEV_TOKEN_SECRET: LOCAL_TEST_SECRET,
      GOOGLE_OAUTH_CLIENT_ID: env.GOOGLE_OAUTH_CLIENT_ID ?? "",
      SONIOX_API_KEY: "local-integration-soniox-not-a-real-key",
      LLM_PROVIDER: "commandcode",
      OPENKODO_API_KEY: "local-integration-llm-not-a-real-key",
      COMMANDCODE_API_KEY: "local-integration-commandcode-not-a-real-key",
      FCM_SERVICE_ACCOUNT_JSON: "",
      GEMINI_API_KEY: "local-integration-gemini-not-a-real-key",
      AUDIO_MINUTES_PER_DAY: "100000",
      LLM_TOKENS_PER_DAY: "100000000",
    };
    return app.fetch(request, testEnv, ctx);
  },
};
