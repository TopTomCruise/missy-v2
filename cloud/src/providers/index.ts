import type { LlmClient, PlanAttachment, PlanRecipient } from "./llm";
import type { SttClient } from "./stt";
import { createFakeLlmClient, type FakeLlmOptions } from "./llm";
import { createFakeSttClient, type FakeSttOptions } from "./stt";
import { ZdrEndpoint, whitelistedSpecs } from "./zdr";

export interface Providers {
  readonly stt: SttClient;
  readonly llm: LlmClient;
}

export interface FakeProviderOptions {
  readonly stt?: FakeSttOptions;
  readonly llm?: FakeLlmOptions;
}

function endpointOf(kind: "stt" | "llm"): ZdrEndpoint {
  const spec = whitelistedSpecs().find((candidate) => candidate.kind === kind);
  if (!spec) throw new Error(`ZDR 白名單缺少 ${kind} endpoint`);
  return ZdrEndpoint.approve(spec);
}

/**
 * T1 只有假供應商：固定輸出、可注入失敗與延遲，不會連任何外部 API。
 * 呼叫端一律經過這裡拿 client，所以「只能由 ZDR 白名單型別建 client」是唯一的建構路徑。
 */
export function createFakeProviders(options: FakeProviderOptions = {}): Providers {
  return {
    stt: createFakeSttClient(endpointOf("stt"), options.stt),
    llm: createFakeLlmClient(endpointOf("llm"), options.llm),
  };
}

export type { PlanAttachment, PlanRecipient };
