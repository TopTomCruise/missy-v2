/**
 * STT／LLM 的上游白名單。
 *
 * 規則：client 只能由 `ZdrEndpoint` 建出，而 `ZdrEndpoint` 只能由 `approve()` 針對白名單內
 * 「endpoint × model × region」三重條件產生。因此在型別上不可能出現「臨時接一個沒驗證過的供應商」。
 *
 * `trust` 分兩級：
 * - `zdr`：書面保證不留存，或（Soniox）以「取回後立刻刪轉寫＋刪檔」執行不留承諾。
 * - `owner-accepted-risk`：沒有零留存保證，由 Tom 於 2026-12-11 明確接受風險（ARCHITECTURE 4 的例外）。
 * 兩級都能建 client；差別只在 `/healthz` 與日誌要說清楚是哪一種，不是執行期分支。
 */
export type ProviderKind = "stt" | "llm" | "web_reader" | "call_judgement" | "profile_audio";

export type ProviderTrust = "zdr" | "owner-accepted-risk";

export type LlmProviderName = "openkodo" | "commandcode";

/** 票 #560：OpenKodo 每週額度 2026-12-29 用完，預設先切到 Command Code；改 `LLM_PROVIDER` 可隨時切回。 */
export const DEFAULT_LLM_PROVIDER: LlmProviderName = "commandcode";

export interface ZdrSpec {
  readonly kind: ProviderKind;
  readonly provider?: LlmProviderName;
  readonly endpoint: string;
  readonly model: string;
  readonly region: string;
  readonly trust: ProviderTrust;
}

const ZDR_WHITELIST: readonly ZdrSpec[] = [
  {
    kind: "stt",
    endpoint: "https://api.soniox.com",
    model: "stt-async-v6",
    // Tom 的 Soniox 帳號在美國區；EU 是 api.eu.soniox.com，換區必須改這一行。
    region: "us",
    // Soniox 沒有零留存開關（最長 30 天自動刪除），不留是靠 stt.ts 取回後立刻刪轉寫與檔案執行。
    trust: "zdr",
  },
  {
    kind: "llm",
    provider: "openkodo",
    endpoint: "https://api.openkodo.ai/v1",
    model: "deepseek-v4.1-flash-1214",
    region: "us",
    // OpenKodo 官方文件：全部模型 0 天（ZDR）、不用於訓練；DeepSeek V4.1 Flash 1214 上游亦列 0 天。
    trust: "zdr",
  },
  {
    kind: "llm",
    provider: "commandcode",
    endpoint: "https://api.commandcode.ai/provider/v1",
    model: "deepseek/deepseek-v4.1-flash",
    region: "global",
    // Command Code：每個請求必帶 x-cmd-zdr: 1（不留存、不訓練，做不到回 422 不轉送別家）。
    trust: "zdr",
  },
  {
    kind: "web_reader",
    provider: "openkodo",
    endpoint: "https://api.openkodo.ai/v1",
    model: "muse-ember-1.1",
    region: "us",
    // Tom 2026-12-29 定（票 #530、#527）：讀網址與讀他傳的檔案用 Muse Ember 1.1；同上一筆 OpenKodo，0 天留存。不隨 `LLM_PROVIDER` 切換。
    trust: "zdr",
  },
  {
    kind: "call_judgement",
    endpoint: "https://generativelanguage.googleapis.com",
    model: "gemini-decision-2",
    region: "global",
    // Tom 2026-12-20 接受：只准付費層金鑰；付費層不拿資料改善產品，但 Google 短期保留供濫用稽核。
    trust: "owner-accepted-risk",
  },
  {
    kind: "profile_audio",
    endpoint: "https://generativelanguage.googleapis.com",
    model: "gemini-helium",
    region: "global",
    // Tom 2026-12-29 同意（票 #495）：只用於自我介紹錄音，條件同上一筆（付費層金鑰、不改善產品、短期濫用稽核留存）。
    // 不代表其他錄音可以走這裡；請求一律 store=false。
    trust: "owner-accepted-risk",
  },
];

export class ZdrEndpoint {
  readonly kind: ProviderKind;
  readonly provider?: LlmProviderName;
  readonly endpoint: string;
  readonly model: string;
  readonly region: string;
  readonly trust: ProviderTrust;

  private constructor(spec: ZdrSpec) {
    this.kind = spec.kind;
    if (spec.provider !== undefined) this.provider = spec.provider;
    this.endpoint = spec.endpoint;
    this.model = spec.model;
    this.region = spec.region;
    this.trust = spec.trust;
  }

  static approve(spec: ZdrSpec): ZdrEndpoint {
    const match = ZDR_WHITELIST.find(
      (entry) =>
        entry.kind === spec.kind &&
        entry.endpoint === spec.endpoint &&
        entry.model === spec.model &&
        entry.region === spec.region,
    );
    if (!match) throw new Error(`ZDR 白名單沒有 ${spec.kind}：${spec.endpoint}／${spec.model}／${spec.region}`);
    return new ZdrEndpoint(match);
  }
}

export function resolveLlmProvider(raw: string | undefined): LlmProviderName {
  if (raw === undefined || raw === "") return DEFAULT_LLM_PROVIDER;
  if (raw === "openkodo" || raw === "commandcode") return raw;
  throw new Error("LLM_PROVIDER 只能是 openkodo 或 commandcode");
}

export function llmSpecOf(provider: LlmProviderName): ZdrSpec {
  const spec = ZDR_WHITELIST.find((entry) => entry.kind === "llm" && entry.provider === provider);
  if (!spec) throw new Error(`ZDR 白名單缺少 llm 供應商：${provider}`);
  return spec;
}

export function llmProviderOf(endpoint: ZdrEndpoint): LlmProviderName {
  if (endpoint.provider === "commandcode" || endpoint.provider === "openkodo") return endpoint.provider;
  const match = ZDR_WHITELIST.find((entry) => entry.kind === "llm" && entry.endpoint === endpoint.endpoint);
  if (match?.provider === "commandcode" || match?.provider === "openkodo") return match.provider;
  throw new Error(`未知的 LLM 供應商端點：${endpoint.endpoint}`);
}

export function llmApiKeyName(provider: LlmProviderName): "OPENKODO_API_KEY" | "COMMANDCODE_API_KEY" {
  return provider === "commandcode" ? "COMMANDCODE_API_KEY" : "OPENKODO_API_KEY";
}

export function whitelistedSpecs(): readonly ZdrSpec[] {
  return ZDR_WHITELIST;
}
