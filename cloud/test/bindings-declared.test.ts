import { describe, expect, it } from "vitest";

import config from "../cloudflare.config";
import { REQUIRED_BINDING_NAMES } from "../src/env";

/** 只能來自 `.dev.vars`／Cloudflare secret 的金鑰；宣告成文字就等於把金鑰寫進版控。 */
const SECRET_NAMES = [
  "DEV_TOKEN_SECRET",
  "GOOGLE_OAUTH_CLIENT_ID",
  "GOOGLE_OAUTH_CLIENT_SECRET",
  "GMAIL_TOKEN_ENCRYPTION_KEY",
  "SONIOX_API_KEY",
  "OPENDESIGN_API_KEY",
  "GEMINI_API_KEY",
] as const;

/**
 * cf 只把 `cloudflare.config.ts` 宣告過的 binding 帶進 Worker：沒宣告的設定，`.dev.vars` 填了也拿不到。
 * eabd511 把部署搬到 cf 時漏了 `ENV` 與四個金鑰，於是 `POST /v1/dev/session` 從 200 變 404。
 */
function workerBindings(mode: string): Record<string, { readonly type: string }> {
  return (config({ mode, isPreview: false }).worker.env ?? {}) as Record<string, { readonly type: string }>;
}

describe("cloudflare.config.ts 宣告 Worker 需要的設定", () => {
  it.each(["local", "staging"])("%s 模式：每個必要設定都宣告了", (mode) => {
    const declared = workerBindings(mode);
    for (const name of REQUIRED_BINDING_NAMES) {
      expect(declared[name], `${name} 沒有在 cloudflare.config.ts 宣告，Worker 拿不到它`).toBeDefined();
    }
  });

  it.each(["local", "staging"])("%s 模式：金鑰都只能從 .dev.vars 取值", (mode) => {
    const declared = workerBindings(mode);
    for (const name of SECRET_NAMES) expect(declared[name]?.type, name).toBe("secret");
  });

  // Google 登入白名單不是金鑰，但真實信箱不該進版控，所以也只能從 secret 讀。
  // 漏宣告就是部署後所有人 Google 登入都 403（fail closed 生效），這條把它擋在 CI。
  it.each(["local", "staging"])("%s 模式：Google 登入白名單有宣告，且只從 secret 取值", (mode) => {
    expect(workerBindings(mode).ALLOWED_GOOGLE_EMAILS?.type).toBe("secret");
  });

  it("staging 的 ENV 是寫死的 staging", () => {
    expect(workerBindings("staging").ENV).toEqual({ type: "text", value: "staging" });
  });

  // 任何非 staging 的 mode 都只能從 `.dev.vars` 取 ENV；寫死成 local 會讓打錯 mode 的 deploy 打開 dev 登入。
  it.each(["local", "production", "development", ""])("非 staging 的 ENV（mode=%s）不是寫死的文字", (mode) => {
    expect(workerBindings(mode).ENV?.type).toBe("secret");
  });
});
