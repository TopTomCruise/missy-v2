import { ApiError } from "../errors";
import type { Env } from "../env";
import type { ChatWeb } from "../chatWeb";
import type { FileReaderClient, LlmClient, PlanAttachment, PlanRecipient } from "./llm";
import { createWebPageReader } from "./webPage";
import type { SttClient } from "./stt";
import {
  createFakeCallJudgementClient,
  createGeminiCallJudgementClient,
  type CallJudgementClient,
  type FakeCallJudgementOptions,
} from "./callJudgement";
import { createFakeProfileAudioClient, createGeminiProfileAudioClient, type FakeProfileAudioOptions, type ProfileAudioClient } from "./profileAudio";
import { createFakeLlmClient, type FakeLlmOptions } from "./llm";
import { createOpenkodoLlmClient, type OpenkodoOptions } from "./openkodo";
import { createFakeSttClient, createSonioxSttClient, type FakeSttOptions } from "./stt";
import {
  ZdrEndpoint,
  llmApiKeyName,
  llmSpecOf,
  resolveLlmProvider,
  whitelistedSpecs,
  type LlmProviderName,
  type ProviderKind,
} from "./zdr";
import { createFakePushClient, createFcmPushClient, type FakePushClient, type PushClient } from "./fcm";

export interface Providers {
  readonly stt: SttClient;
  readonly llm: LlmClient;
  /** 票 #530：抓公開網頁＋讀網頁的模型（Muse Ember）；沒設定 OpenKodo 金鑰就沒有，其他照常。 */
  readonly web?: ChatWeb;
  /** 票 #527：讀他傳的檔案（同一個 Muse Ember）；沒設定 OpenKodo 金鑰就沒有。 */
  readonly files?: FileReaderClient;
  readonly judgement: CallJudgementClient;
  /** 票 #495：只給自我介紹錄音。 */
  readonly profileAudio?: ProfileAudioClient;
  /** 票 #487：FCM 無內容門鈴；沒設定憑據時 configured=false，不發真推播。 */
  readonly push?: PushClient;
}

export interface FakeProviders extends Providers {
  readonly profileAudio: ProfileAudioClient;
  readonly push: FakePushClient;
}

export interface FakeProviderOptions {
  readonly stt?: FakeSttOptions;
  readonly llm?: FakeLlmOptions;
  readonly judgement?: FakeCallJudgementOptions;
  readonly profileAudio?: FakeProfileAudioOptions;
}

function endpointOf(kind: ProviderKind): ZdrEndpoint {
  const spec = whitelistedSpecs().find((candidate) => candidate.kind === kind);
  if (!spec) throw new Error(`ZDR 白名單缺少 ${kind} endpoint`);
  return ZdrEndpoint.approve(spec);
}

/**
 * 測試與本機整合入口注入的假供應商：依 workspace 記住最後一次請求用的 providers，
 * 讓 DO alarm 的非同步轉錄／摘要也用同一組假供應商，不打外部 API，也不互相污染其他測試的計數器。
 * 正式入口沒有設定時走 env 建構正式 client。
 */
const providerOverrides = new Map<string, Providers>();

export function setProviderOverride(workspaceId: string, providers: Providers | null): void {
  if (providers === null) providerOverrides.delete(workspaceId);
  else providerOverrides.set(workspaceId, providers);
}

function requiredKey(value: string | undefined, name: string): string {
  if (value === undefined || value.length === 0) {
    throw new ApiError("internal", `伺服器設定錯誤：${name} 未設定`, { status: 500 });
  }
  return value;
}

export function configuredLlmProvider(env: Env): LlmProviderName {
  try {
    return resolveLlmProvider(env.LLM_PROVIDER);
  } catch (error) {
    throw new ApiError("internal", `伺服器設定錯誤：${error instanceof Error ? error.message : "LLM_PROVIDER 設定無效"}`, {
      status: 500,
    });
  }
}

export function llmApiKeyFor(env: Env, provider: LlmProviderName): string | undefined {
  return provider === "commandcode" ? env.COMMANDCODE_API_KEY : env.OPENKODO_API_KEY;
}

export function createConfiguredLlmClient(
  env: Env,
  options: Omit<OpenkodoOptions, "apiKey"> = {},
): ReturnType<typeof createOpenkodoLlmClient> {
  const provider = configuredLlmProvider(env);
  const keyName = llmApiKeyName(provider);
  const apiKey = requiredKey(llmApiKeyFor(env, provider), keyName);
  return createOpenkodoLlmClient(ZdrEndpoint.approve(llmSpecOf(provider)), { ...options, apiKey });
}

/** 讀網頁與讀檔同一個模型（Muse Ember）。沒設定 OpenKodo 金鑰就兩個都沒有。 */
function openkodoReaders(env: Env, fetchImpl: typeof fetch | undefined): Pick<Providers, "web" | "files"> {
  const apiKey = env.OPENKODO_API_KEY ?? "";
  if (apiKey === "") return {};
  const reader = createOpenkodoLlmClient(endpointOf("web_reader"), {
    apiKey,
    reasoningEffort: "low",
    ...(fetchImpl === undefined ? {} : { fetch: fetchImpl }),
  });
  return { web: { pages: createWebPageReader(fetchImpl === undefined ? {} : { fetch: fetchImpl }), reader }, files: reader };
}

/**
 * 正式供應商：只從 `ZdrEndpoint`（已驗證 endpoint × model × region）建 client。
 * 白名單有 `trust` 分級，但建構路徑完全相同：`owner-accepted-risk` 不是執行期分支，
 * 而是 `/healthz` 與日誌要說清楚的標記。
 */
export function createProviders(env: Env, fetchImpl?: typeof fetch, workspaceId?: string): Providers {
  if (fetchImpl === undefined && workspaceId !== undefined) {
    const override = providerOverrides.get(workspaceId);
    if (override !== undefined) return override;
  }
  return {
    stt: createSonioxSttClient(endpointOf("stt"), {
      apiKey: requiredKey(env.SONIOX_API_KEY, "SONIOX_API_KEY"),
      ...(fetchImpl === undefined ? {} : { fetch: fetchImpl }),
    }),
    llm: createConfiguredLlmClient(env, fetchImpl === undefined ? {} : { fetch: fetchImpl }),
    ...openkodoReaders(env, fetchImpl),
    // 沒設定 GEMINI_API_KEY 不會讓其他供應商建立失敗；只有通話判斷端點回明確的未設定錯誤。
    judgement: createGeminiCallJudgementClient(endpointOf("call_judgement"), {
      apiKey: env.GEMINI_API_KEY ?? "",
      ...(fetchImpl === undefined ? {} : { fetch: fetchImpl }),
    }),
    profileAudio: createGeminiProfileAudioClient(endpointOf("profile_audio"), {
      apiKey: env.GEMINI_API_KEY ?? "",
      ...(fetchImpl === undefined ? {} : { fetch: fetchImpl }),
    }),
    push: createFcmPushClient(env, fetchImpl ?? fetch),
  };
}

/**
 * 測試與本機單元測試用的假供應商：固定輸出、可注入失敗與延遲，不會連任何外部 API。
 * 呼叫端一律經過 `ZdrEndpoint`，所以「只能由白名單型別建 client」對真假都成立。
 */
export function createFakeProviders(options: FakeProviderOptions = {}): FakeProviders {
  return {
    stt: createFakeSttClient(endpointOf("stt"), options.stt),
    llm: createFakeLlmClient(endpointOf("llm"), options.llm),
    judgement: createFakeCallJudgementClient(endpointOf("call_judgement"), options.judgement),
    profileAudio: createFakeProfileAudioClient(endpointOf("profile_audio"), options.profileAudio),
    push: createFakePushClient(),
  };
}

export type { PlanAttachment, PlanRecipient };
