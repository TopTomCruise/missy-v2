import { ApiError } from "../errors";
import type { Env } from "../env";
import type { LlmClient, PlanAttachment, PlanRecipient } from "./llm";
import type { SttClient } from "./stt";
import {
  createFakeCallJudgementClient,
  createGeminiCallJudgementClient,
  type CallJudgementClient,
  type FakeCallJudgementOptions,
} from "./callJudgement";
import { createFakeLlmClient, type FakeLlmOptions } from "./llm";
import { createOpendesignLlmClient } from "./opendesign";
import { createFakeSttClient, createSonioxSttClient, type FakeSttOptions } from "./stt";
import { ZdrEndpoint, whitelistedSpecs, type ProviderKind } from "./zdr";

export interface Providers {
  readonly stt: SttClient;
  readonly llm: LlmClient;
  readonly judgement: CallJudgementClient;
}

export interface FakeProviderOptions {
  readonly stt?: FakeSttOptions;
  readonly llm?: FakeLlmOptions;
  readonly judgement?: FakeCallJudgementOptions;
}

function endpointOf(kind: ProviderKind): ZdrEndpoint {
  const spec = whitelistedSpecs().find((candidate) => candidate.kind === kind);
  if (!spec) throw new Error(`ZDR 白名單缺少 ${kind} endpoint`);
  return ZdrEndpoint.approve(spec);
}

function requiredKey(value: string | undefined, name: string): string {
  if (value === undefined || value.length === 0) {
    throw new ApiError("internal", `伺服器設定錯誤：${name} 未設定`, { status: 500 });
  }
  return value;
}

/**
 * 正式供應商：只從 `ZdrEndpoint`（已驗證 endpoint × model × region）建 client。
 * 白名單有 `trust` 分級，但建構路徑完全相同：`owner-accepted-risk` 不是執行期分支，
 * 而是 `/healthz` 與日誌要說清楚的標記。
 */
export function createProviders(env: Env, fetchImpl?: typeof fetch): Providers {
  return {
    stt: createSonioxSttClient(endpointOf("stt"), {
      apiKey: requiredKey(env.SONIOX_API_KEY, "SONIOX_API_KEY"),
      ...(fetchImpl === undefined ? {} : { fetch: fetchImpl }),
    }),
    llm: createOpendesignLlmClient(endpointOf("llm"), {
      apiKey: requiredKey(env.OPENDESIGN_API_KEY, "OPENDESIGN_API_KEY"),
      ...(fetchImpl === undefined ? {} : { fetch: fetchImpl }),
    }),
    // 沒設定 GEMINI_API_KEY 不會讓其他供應商建立失敗；只有通話判斷端點回明確的未設定錯誤。
    judgement: createGeminiCallJudgementClient(endpointOf("call_judgement"), {
      apiKey: env.GEMINI_API_KEY ?? "",
      ...(fetchImpl === undefined ? {} : { fetch: fetchImpl }),
    }),
  };
}

/**
 * 測試與本機單元測試用的假供應商：固定輸出、可注入失敗與延遲，不會連任何外部 API。
 * 呼叫端一律經過 `ZdrEndpoint`，所以「只能由白名單型別建 client」對真假都成立。
 */
export function createFakeProviders(options: FakeProviderOptions = {}): Providers {
  return {
    stt: createFakeSttClient(endpointOf("stt"), options.stt),
    llm: createFakeLlmClient(endpointOf("llm"), options.llm),
    judgement: createFakeCallJudgementClient(endpointOf("call_judgement"), options.judgement),
  };
}

export type { PlanAttachment, PlanRecipient };
