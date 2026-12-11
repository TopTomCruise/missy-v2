import type { Ephemeral } from "../ephemeral";
import { Ephemeral as EphemeralValue } from "../ephemeral";
import type { WorkspaceId } from "../ids";
import { TranscriptionFailure } from "../../../contract/gen/ts/missy/v2/transcription_pb.js";
import type { ZdrEndpoint } from "./zdr";

/** 逐段轉寫的輸入：音訊只以 `Ephemeral` 進來，client 用完即丟。 */
export interface SttInput {
  readonly workspaceId: WorkspaceId;
  readonly audio: Ephemeral<Uint8Array>;
  readonly index: number;
  readonly startMs: number;
  readonly endMs: number;
}

export type SttResult =
  | { readonly ok: true; readonly text: Ephemeral<string> }
  | { readonly ok: false; readonly failure: TranscriptionFailure };

/**
 * 供應商介面：之後接真供應商只換實作，不改呼叫端。
 * 回傳的正文一樣是 `Ephemeral`，呼叫端只能把它交給手機，不能存。
 */
export interface SttClient {
  transcribe(input: SttInput): Promise<SttResult>;
}

export interface FakeSttOptions {
  /** 注入失敗（C3），預設成功。 */
  readonly failure?: TranscriptionFailure;
  /** 注入延遲（毫秒），讓「超時後重試」有東西可等。 */
  readonly delayMs?: number;
  /** 覆寫固定輸出；濫用測試用它模擬逐字稿裡的提示詞注入。 */
  readonly transcript?: string;
}

export const DEFAULT_FAKE_TRANSCRIPT = "（假 STT 固定輸出）門市這邊的欄位跟我們不太一樣，下週三再對一次。";

async function sleep(ms: number): Promise<void> {
  if (ms <= 0) return;
  await new Promise<void>((resolve) => setTimeout(resolve, ms));
}

export function createFakeSttClient(endpoint: ZdrEndpoint, options: FakeSttOptions = {}): SttClient {
  if (endpoint.kind !== "stt") throw new Error("STT client 只能用 kind=stt 的 ZDR endpoint 建構");
  return {
    async transcribe() {
      await sleep(options.delayMs ?? 0);
      if (options.failure !== undefined) return { ok: false, failure: options.failure };
      return { ok: true, text: EphemeralValue.seal(options.transcript ?? DEFAULT_FAKE_TRANSCRIPT) };
    },
  };
}
