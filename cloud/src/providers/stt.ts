import type { Ephemeral } from "../ephemeral";
import { Ephemeral as EphemeralValue } from "../ephemeral";
import type { TraceId, WorkspaceId } from "../ids";
import { TranscriptionFailure } from "../../../contract/gen/ts/missy/v2/transcription_pb.js";
import { logUpstreamCleanup } from "../log";
import { readJson, record, stringField, upstreamFetch, type RetryPolicy } from "./http";
import type { ZdrEndpoint } from "./zdr";

/** 逐段轉寫的輸入：音訊只以 `Ephemeral` 進來，client 用完即丟。 */
export interface SttInput {
  readonly workspaceId: WorkspaceId;
  readonly traceId: TraceId;
  readonly audio: Ephemeral<Uint8Array>;
  readonly index: number;
  readonly startMs: number;
  readonly endMs: number;
  /** 「記住的詞」的正確寫法；送上游當 context 提示，不是逐字稿內容。 */
  readonly hints: readonly string[];
}

/** 上游刪除的結果；`skipped` 代表那個資源根本沒建立（不是成功，也不是失敗）。 */
export type CleanupState = "deleted" | "failed" | "skipped";

export interface CleanupReport {
  readonly transcription: CleanupState;
  readonly file: CleanupState;
  readonly attempts: number;
}

export type SttResult =
  | { readonly ok: true; readonly text: Ephemeral<string>; readonly cleanup: CleanupReport }
  | { readonly ok: false; readonly failure: TranscriptionFailure; readonly cleanup: CleanupReport };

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

const NO_CLEANUP: CleanupReport = { transcription: "skipped", file: "skipped", attempts: 0 };

async function sleep(ms: number): Promise<void> {
  if (ms <= 0) return;
  await new Promise<void>((resolve) => setTimeout(resolve, ms));
}

export function createFakeSttClient(endpoint: ZdrEndpoint, options: FakeSttOptions = {}): SttClient {
  if (endpoint.kind !== "stt") throw new Error("STT client 只能用 kind=stt 的 ZDR endpoint 建構");
  return {
    async transcribe() {
      await sleep(options.delayMs ?? 0);
      if (options.failure !== undefined) return { ok: false, failure: options.failure, cleanup: NO_CLEANUP };
      return { ok: true, text: EphemeralValue.seal(options.transcript ?? DEFAULT_FAKE_TRANSCRIPT), cleanup: NO_CLEANUP };
    },
  };
}

export interface SonioxOptions {
  /** 來自 `.dev.vars`；只放進 Authorization 標頭，不進日誌或回應。 */
  readonly apiKey: string;
  /** 測試注入固定回應的假伺服器；正式路徑就是全域 fetch。 */
  readonly fetch?: typeof fetch;
  readonly requestTimeoutMs?: number;
  readonly pollIntervalMs?: number;
  readonly pollTimeoutMs?: number;
  readonly retryDelayMs?: number;
  readonly cleanupAttempts?: number;
}

const MAX_CONTEXT_TERMS = 200;
/** Soniox 對「這份音檔聽不懂」的狀態碼；其他一律算上游暫時不可用。 */
const AUDIO_STATUS: ReadonlySet<number> = new Set([400, 413, 415, 422]);

function failureFor(status: number | null): TranscriptionFailure {
  return status !== null && AUDIO_STATUS.has(status)
    ? TranscriptionFailure.AUDIO_UNREADABLE
    : TranscriptionFailure.UPSTREAM_UNAVAILABLE;
}

/** 只把「正確的詞」當提示，去重、去空白、限長，避免把手機來的任意字串整包送上游。 */
export function contextTerms(hints: readonly string[]): string[] {
  const seen = new Set<string>();
  const terms: string[] = [];
  for (const hint of hints) {
    const term = hint.trim();
    if (term.length === 0 || term.length > 40 || seen.has(term)) continue;
    seen.add(term);
    terms.push(term);
    if (terms.length >= MAX_CONTEXT_TERMS) break;
  }
  return terms;
}

function textOf(tokens: unknown): string | null {
  if (!Array.isArray(tokens)) return null;
  let text = "";
  for (const token of tokens) {
    const recordToken = record(token);
    const piece = recordToken === null ? null : stringField(recordToken, "text");
    if (piece !== null) text += piece;
  }
  return text.length === 0 ? null : text;
}

/**
 * Soniox `stt-async-v6`（美國區）：上傳檔案 → 建轉寫 → 輪詢 → 取逐字稿 → 立刻刪轉寫與檔案。
 *
 * Soniox 沒有零留存開關（最長 30 天自動刪除），所以「上游不留」唯一能執行的是刪除；
 * 刪除用有界重試，最終失敗會留下 `upstream_cleanup` 日誌事件（含 resource／attempts／status），
 * 不允許默默把檔案留在上游。逐字稿本體只回手機，不進 DO 也不進日誌。
 */
export function createSonioxSttClient(endpoint: ZdrEndpoint, options: SonioxOptions): SttClient {
  if (endpoint.kind !== "stt") throw new Error("STT client 只能用 kind=stt 的 ZDR endpoint 建構");
  if (options.apiKey.length === 0) throw new Error("Soniox client 缺少 SONIOX_API_KEY");
  const fetchImpl = options.fetch ?? fetch;
  const base = endpoint.endpoint.replace(/\/$/, "");
  const apiKey = options.apiKey;
  const headers: Record<string, string> = { authorization: `Bearer ${apiKey}` };
  const timeoutMs = options.requestTimeoutMs ?? 30_000;
  const retryDelayMs = options.retryDelayMs ?? 250;
  // 讀取與刪除可重送；上傳檔案與建轉寫不是（重送會在 Soniox 多留一份），所以只送一次。
  const readPolicy: RetryPolicy = { timeoutMs, attempts: 2, retryDelayMs };
  const oncePolicy: RetryPolicy = { timeoutMs, attempts: 1, retryDelayMs };
  const pollIntervalMs = options.pollIntervalMs ?? 1_000;
  const pollTimeoutMs = options.pollTimeoutMs ?? 10 * 60_000;
  const cleanupAttempts = Math.max(1, Math.min(3, options.cleanupAttempts ?? 3));

  /** 刪除單一資源；404 視為已刪（重試前可能已成功）。逾時也照重試，因為沒有副作用的 DELETE。 */
  async function remove(path: string): Promise<{ state: CleanupState; attempts: number; status: number | null }> {
    let status: number | null = null;
    for (let attempt = 1; attempt <= cleanupAttempts; attempt++) {
      const outcome = await upstreamFetch(fetchImpl, `${base}${path}`, { method: "DELETE", headers }, {
        timeoutMs,
        attempts: 1,
        retryDelayMs: 0,
      });
      if (outcome.ok) {
        status = outcome.response.status;
        if (outcome.response.ok || outcome.response.status === 404) return { state: "deleted", attempts: attempt, status };
      } else {
        status = null;
      }
      if (attempt < cleanupAttempts) await sleep(retryDelayMs * attempt);
    }
    return { state: "failed", attempts: cleanupAttempts, status };
  }

  async function pollCompleted(transcriptionId: string): Promise<{ completed: boolean; status: number | null }> {
    const deadline = Date.now() + pollTimeoutMs;
    for (;;) {
      const outcome = await upstreamFetch(
        fetchImpl,
        `${base}/v1/transcriptions/${encodeURIComponent(transcriptionId)}`,
        { headers },
        readPolicy,
      );
      if (!outcome.ok) return { completed: false, status: null };
      if (!outcome.response.ok) return { completed: false, status: outcome.response.status };
      const body = record(await readJson(outcome.response));
      const status = body === null ? null : stringField(body, "status");
      if (status === "completed") return { completed: true, status: 200 };
      if (status === "failed" || status === "error") return { completed: false, status: null };
      if (Date.now() >= deadline) return { completed: false, status: null };
      await sleep(pollIntervalMs);
    }
  }

  return {
    async transcribe(input) {
      let fileId: string | null = null;
      let transcriptionId: string | null = null;
      let text: string | null = null;
      let failure: TranscriptionFailure | null = null;
      const cleanup = { transcription: "skipped" as CleanupState, file: "skipped" as CleanupState, attempts: 0 };

      try {
        // 1. 上傳：multipart 的檔名固定，不帶會議名稱或客戶資訊。
        const form = new FormData();
        const bytes = input.audio.use((value) => value);
        form.set("file", new Blob([bytes], { type: "audio/m4a" }), `segment-${input.index}.m4a`);
        const uploaded = await upstreamFetch(fetchImpl, `${base}/v1/files`, { method: "POST", headers, body: form }, oncePolicy);
        if (!uploaded.ok) {
          failure = TranscriptionFailure.UPSTREAM_UNAVAILABLE;
        } else if (!uploaded.response.ok) {
          failure = failureFor(uploaded.response.status);
        } else {
          const uploadedBody = record(await readJson(uploaded.response));
          fileId = uploadedBody === null ? null : stringField(uploadedBody, "id");
          if (fileId === null) failure = TranscriptionFailure.UPSTREAM_UNAVAILABLE;
        }

        // 2. 建轉寫：語言提示 zh+en、自動語言辨識、講者分離，記住的詞放 context。
        if (failure === null && fileId !== null) {
          const terms = contextTerms(input.hints);
          const body = {
            file_id: fileId,
            model: endpoint.model,
            language_hints: ["zh", "en"],
            enable_language_identification: true,
            enable_speaker_diarization: true,
            client_reference_id: `${input.workspaceId}-seg-${input.index}`,
            ...(terms.length === 0 ? {} : { context: { terms } }),
          };
          const created = await upstreamFetch(
            fetchImpl,
            `${base}/v1/transcriptions`,
            { method: "POST", headers: { ...headers, "content-type": "application/json" }, body: JSON.stringify(body) },
            oncePolicy,
          );
          if (!created.ok) {
            failure = TranscriptionFailure.UPSTREAM_UNAVAILABLE;
          } else if (!created.response.ok) {
            failure = failureFor(created.response.status);
          } else {
            const createdBody = record(await readJson(created.response));
            transcriptionId = createdBody === null ? null : stringField(createdBody, "id");
            if (transcriptionId === null) failure = TranscriptionFailure.UPSTREAM_UNAVAILABLE;
          }
        }

        // 3. 輪詢完成，取回逐字稿本體（只放記憶體，交給手機）。
        if (failure === null && transcriptionId !== null) {
          const polled = await pollCompleted(transcriptionId);
          if (!polled.completed) failure = TranscriptionFailure.UPSTREAM_UNAVAILABLE;
          else {
            const fetched = await upstreamFetch(
              fetchImpl,
              `${base}/v1/transcriptions/${encodeURIComponent(transcriptionId)}/transcript`,
              { headers },
              readPolicy,
            );
            if (!fetched.ok) failure = TranscriptionFailure.UPSTREAM_UNAVAILABLE;
            else if (!fetched.response.ok) failure = failureFor(fetched.response.status);
            else {
              const transcriptBody = record(await readJson(fetched.response));
              text = transcriptBody === null ? null : stringField(transcriptBody, "text") ?? textOf(transcriptBody["tokens"]);
              if (text === null) failure = TranscriptionFailure.UPSTREAM_UNAVAILABLE;
            }
          }
        }
      } finally {
        // 4. 無論成敗都要刪：轉寫先刪，檔案再刪；兩個都各自重試，任何一個失敗都留下可觀測事件。
        if (transcriptionId !== null) {
          const removed = await remove(`/v1/transcriptions/${encodeURIComponent(transcriptionId)}`);
          cleanup.transcription = removed.state;
          cleanup.attempts += removed.attempts;
          if (removed.state === "failed") {
            logUpstreamCleanup({
              evt: "upstream_cleanup",
              traceId: input.traceId,
              workspaceId: input.workspaceId,
              upstream: "soniox",
              resource: "transcription",
              status: removed.status,
              attempts: removed.attempts,
              errorClass: "delete_failed",
            });
          }
        }
        if (fileId !== null) {
          const removed = await remove(`/v1/files/${encodeURIComponent(fileId)}`);
          cleanup.file = removed.state;
          cleanup.attempts += removed.attempts;
          if (removed.state === "failed") {
            logUpstreamCleanup({
              evt: "upstream_cleanup",
              traceId: input.traceId,
              workspaceId: input.workspaceId,
              upstream: "soniox",
              resource: "file",
              status: removed.status,
              attempts: removed.attempts,
              errorClass: "delete_failed",
            });
          }
        }
      }

      const report: CleanupReport = { ...cleanup };
      if (text === null) return { ok: false, failure: failure ?? TranscriptionFailure.UPSTREAM_UNAVAILABLE, cleanup: report };
      return { ok: true, text: EphemeralValue.seal(text), cleanup: report };
    },
  };
}
