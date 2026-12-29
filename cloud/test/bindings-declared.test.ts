import { CloudflareConfigSchema, convertToWranglerConfig } from "@cloudflare/config";
import { describe, expect, it } from "vitest";

import config, {
  DECLARE_GEMINI_API_KEY_IN_STAGING,
  workerConfigForMode,
} from "../cloudflare.config";
import { REQUIRED_BINDING_NAMES } from "../src/env";

/** 只能來自 `.dev.vars`／Cloudflare secret 的金鑰；宣告成文字就等於把金鑰寫進版控。 */
const SECRET_NAMES = [
  "DEV_TOKEN_SECRET",
  "GOOGLE_OAUTH_CLIENT_ID",
  "GOOGLE_OAUTH_CLIENT_SECRET",
  "GMAIL_TOKEN_ENCRYPTION_KEY",
  "SONIOX_API_KEY",
  "OPENKODO_API_KEY",
  "COMMANDCODE_API_KEY",
  "FCM_SERVICE_ACCOUNT_JSON",
  "GEMINI_API_KEY",
] as const;

/**
 * cf 只把 `cloudflare.config.ts` 宣告過的 binding 帶進 Worker：沒宣告的設定，`.dev.vars` 填了也拿不到。
 * eabd511 把部署搬到 cf 時漏了 `ENV` 與四個金鑰，於是 `POST /v1/dev/session` 從 200 變 404。
 */
function workerBindings(mode: string): Record<string, { readonly type: string }> {
  return (config({ mode, isPreview: false }).worker.env ?? {}) as Record<string, { readonly type: string }>;
}

function parsedConfig(configValue: unknown): ReturnType<typeof CloudflareConfigSchema.parse> {
  return CloudflareConfigSchema.parse(configValue);
}

function requiredSecrets(configValue: unknown): readonly string[] {
  const wrangler = convertToWranglerConfig(parsedConfig(configValue)) as {
    readonly secrets?: { readonly required?: readonly string[] };
  };
  return wrangler.secrets?.required ?? [];
}

describe("cloudflare.config.ts 宣告 Worker 需要的設定", () => {
  it.each(["local", "staging"])("%s 模式：每個必要設定都宣告了", (mode) => {
    const declared = workerBindings(mode);
    const optionalInStaging = mode === "staging" && !DECLARE_GEMINI_API_KEY_IN_STAGING;
    for (const name of REQUIRED_BINDING_NAMES) {
      if (optionalInStaging && name === "GEMINI_API_KEY") {
        expect(declared[name], "staging 在開關關閉時不應宣告 GEMINI_API_KEY").toBeUndefined();
        continue;
      }
      expect(declared[name], `${name} 沒有在 cloudflare.config.ts 宣告，Worker 拿不到它`).toBeDefined();
    }
  });

  it.each(["local", "staging"])("%s 模式：金鑰都只能從 .dev.vars 取值", (mode) => {
    const declared = workerBindings(mode);
    const skipGemini = mode === "staging" && !DECLARE_GEMINI_API_KEY_IN_STAGING;
    for (const name of SECRET_NAMES) {
      if (skipGemini && name === "GEMINI_API_KEY") continue;
      expect(declared[name]?.type, name).toBe("secret");
    }
  });

  it("staging 開關為 false：轉成 Wrangler 設定後必要 secret 清單沒有 GEMINI_API_KEY，其他金鑰都還在", () => {
    const required = requiredSecrets(workerConfigForMode("staging", false));
    expect(required).not.toContain("GEMINI_API_KEY");
    for (const name of SECRET_NAMES.filter((secret) => secret !== "GEMINI_API_KEY")) {
      expect(required, `${name} 不應被拿掉`).toContain(name);
    }
  });

  it("staging 開關為 true：轉成 Wrangler 設定後必要 secret 清單有 GEMINI_API_KEY，且型別是 secret", () => {
    const configValue = workerConfigForMode("staging", true);
    const parsed = parsedConfig(configValue);
    const env = parsed.worker?.env as Record<string, { readonly type?: string }> | undefined;
    expect(env?.["GEMINI_API_KEY"]?.type).toBe("secret");
    expect(requiredSecrets(configValue)).toContain("GEMINI_API_KEY");
  });

  it("非 staging 的模式照常宣告 GEMINI_API_KEY secret", () => {
    for (const mode of ["local", "production", "development", ""]) {
      const configValue = workerConfigForMode(mode, false);
      const parsed = parsedConfig(configValue);
      const env = parsed.worker?.env as Record<string, { readonly type?: string }> | undefined;
      expect(env?.["GEMINI_API_KEY"]?.type, mode).toBe("secret");
      expect(requiredSecrets(configValue), mode).toContain("GEMINI_API_KEY");
    }
  });

  it("目前 staging 預設設定宣告 GEMINI_API_KEY（付費金鑰已就緒）", () => {
    expect(DECLARE_GEMINI_API_KEY_IN_STAGING).toBe(true);
    const required = requiredSecrets(config({ mode: "staging", isPreview: false }));
    expect(required).toContain("GEMINI_API_KEY");
  });

  // Google 登入白名單不是金鑰，但真實信箱不該進版控，所以也只能從 secret 讀。
  // 漏宣告就是部署後所有人 Google 登入都 403（fail closed 生效），這條把它擋在 CI。
  it.each(["local", "staging"])("%s 模式：Google 登入白名單有宣告，且只從 secret 取值", (mode) => {
    expect(workerBindings(mode).ALLOWED_GOOGLE_EMAILS?.type).toBe("secret");
  });

  it.each(["local", "staging"])("%s 模式：只宣告清單內的設定，沒有殘留第二套供應商金鑰", (mode) => {
    expect(Object.keys(workerBindings(mode)).sort()).toEqual(
      [...REQUIRED_BINDING_NAMES, "ALLOWED_GOOGLE_EMAILS"].sort(),
    );
  });

  it("staging 的 ENV 是寫死的 staging", () => {
    expect(workerBindings("staging").ENV).toEqual({ type: "text", value: "staging" });
  });

  // 任何非 staging 的 mode 都只能從 `.dev.vars` 取 ENV；寫死成 local 會讓打錯 mode 的 deploy 打開 dev 登入。
  it.each(["local", "production", "development", ""])("非 staging 的 ENV（mode=%s）不是寫死的文字", (mode) => {
    expect(workerBindings(mode).ENV?.type).toBe("secret");
  });
});

describe("Workers 紀錄保存（票 #401）", () => {
  function observability(mode: string): unknown {
    const wrangler = convertToWranglerConfig(parsedConfig(config({ mode, isPreview: false }))) as {
      readonly observability?: unknown;
    };
    return wrangler.observability;
  }

  it("staging 保存自己寫的紀錄；呼叫紀錄關掉、網址參數去掉（紀錄平台替每一行附上請求網址）", () => {
    expect(observability("staging")).toEqual({
      enabled: true,
      redact_query_string: true,
      logs: { enabled: true, invocation_logs: false, persist: true },
      traces: { enabled: false },
    });
  });

  it.each(["local", "production"])("%s 模式不開", (mode) => {
    expect(observability(mode)).toBeUndefined();
  });
});
