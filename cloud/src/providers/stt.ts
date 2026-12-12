import type { Ephemeral } from "../ephemeral";
import { Ephemeral as EphemeralValue } from "../ephemeral";
import type { TraceId, WorkspaceId } from "../ids";
import { TranscriptionFailure } from "../../../contract/gen/ts/missy/v2/transcription_pb.js";
import { logUpstreamCleanup } from "../log";
import { readJson, record, stringField, upstreamFetch, type RetryPolicy } from "./http";
import { createSonioxCleanupClient, type CleanupResource, type CleanupState } from "./soniox-cleanup";
import { toTaiwanTraditional } from "./opencc";
import type { ZdrEndpoint } from "./zdr";

/** 供應商拿到上游 id 就登記、刪除成功才銷帳；由 app 接到 WorkspaceDO。 */
export interface CleanupLedger {
  track(resource: CleanupResource, externalId: string): Promise<void>;
  clear(resource: CleanupResource, externalId: string): Promise<void>;
}

/** 逐段轉寫的輸入：音訊只以 `Ephemeral` 進來，client 用完即丟。 */
export interface SttInput {
  readonly workspaceId: WorkspaceId;
  readonly traceId: TraceId;
  readonly audio: Ephemeral<Uint8Array>;
  readonly index: number;
  readonly startMs: number;
  readonly endMs: number;
  /** 手機這次帶上來的「記住的詞」正確寫法；只送上游當 context，雲端不存。 */
  readonly hints: readonly string[];
  /** 資源建立當下就登記待刪；沒有 ledger 的測試 client 可以省略。 */
  readonly cleanup?: CleanupLedger;
}

/** 上游講者分離的一段。時間碼已換成整場錄音的毫秒（呼叫端加上段偏移）。 */
export interface SpeakerSegment {
  readonly speakerLabel: string;
  readonly startMs: number;
  readonly endMs: number;
  readonly text: string;
}

/**
 * 刪除結果。`pendingTranscriptionId`／`pendingFileId` 只在最終刪不掉時有值；
 * 正常路徑已在拿到 id 時由 CleanupLedger 登記，這裡留給測試與觀測（只存 id，不存內容）。
 */
export interface CleanupReport {
  readonly transcription: CleanupState;
  readonly file: CleanupState;
  readonly attempts: number;
  readonly pendingTranscriptionId: string | null;
  readonly pendingFileId: string | null;
}

export type SttResult =
  | {
      readonly ok: true;
      readonly text: Ephemeral<string>;
      /** 只在這次回應回手機；不進 DO、不進日誌。 */
      readonly segments: Ephemeral<readonly SpeakerSegment[]>;
      /** Soniox 回報的實際音訊長度；沒有回報時為 null（配額保留預留上界）。 */
      readonly audioMs: number | null;
      readonly cleanup: CleanupReport;
    }
  | {
      readonly ok: false;
      readonly failure: TranscriptionFailure;
      readonly audioMs: number | null;
      readonly cleanup: CleanupReport;
    };

/**
 * 供應商介面：之後接真供應商只換實作，不改呼叫端。
 * 回傳的正文與講者分段都是 `Ephemeral`，呼叫端只能把它交給手機，不能存。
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

export const NO_CLEANUP: CleanupReport = {
  transcription: "skipped",
  file: "skipped",
  attempts: 0,
  pendingTranscriptionId: null,
  pendingFileId: null,
};

async function sleep(ms: number): Promise<void> {
  if (ms <= 0) return;
  await new Promise<void>((resolve) => setTimeout(resolve, ms));
}

export function createFakeSttClient(endpoint: ZdrEndpoint, options: FakeSttOptions = {}): SttClient {
  if (endpoint.kind !== "stt") throw new Error("STT client 只能用 kind=stt 的 ZDR endpoint 建構");
  return {
    async transcribe(input) {
      await sleep(options.delayMs ?? 0);
      if (options.failure !== undefined) {
        return { ok: false, failure: options.failure, audioMs: Math.max(0, input.endMs - input.startMs), cleanup: NO_CLEANUP };
      }
      const text = options.transcript ?? DEFAULT_FAKE_TRANSCRIPT;
      return {
        ok: true,
        text: EphemeralValue.seal(text),
        segments: EphemeralValue.seal([
          { speakerLabel: "講者 1", startMs: input.startMs, endMs: input.endMs, text },
        ]),
        audioMs: Math.max(0, input.endMs - input.startMs),
        cleanup: NO_CLEANUP,
      };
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

/** Soniox context 提示只帶前 200 個正確寫法；超過的留在手機，不影響逐字稿主流程。 */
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

/**
 * 逐字稿正文：`text` 或 `tokens` 有出現且形狀正常就是成功，空字串／空陣列代表這段真的沒人聲。
 * 只有兩個欄位都缺失或型別壞掉才回 null（呼叫端記成上游失敗）。
 */
function transcriptText(body: Record<string, unknown>): string | null {
  const rawText = body["text"];
  if (typeof rawText === "string" && rawText.length > 0) return rawText;
  const tokens = body["tokens"];
  if (tokens !== undefined && !Array.isArray(tokens)) return null;
  if (Array.isArray(tokens)) {
    let text = "";
    for (const token of tokens) {
      const recordToken = record(token);
      if (recordToken === null) return null;
      const piece = recordToken["text"];
      if (typeof piece !== "string") return null;
      text += piece;
    }
    if (text.length > 0) return text;
  }
  return typeof rawText === "string" || Array.isArray(tokens) ? "" : null;
}

/**
 * 把 Soniox 的 token 串成講者分段：連續同一講者的 token 合成一段，時間碼加上這一場的偏移。
 * 手機要顯示時間碼與改講者，所以分段只在回應裡出現，不寫進任何儲存。
 */
export function speakerSegments(tokens: unknown, offsetMs: number): SpeakerSegment[] {
  if (!Array.isArray(tokens)) return [];
  const segments: SpeakerSegment[] = [];
  let current: { speaker: string; startMs: number; endMs: number; text: string } | null = null;
  const flush = (): void => {
    if (current === null) return;
    const text = current.text.trim();
    if (text.length > 0) {
      segments.push({ speakerLabel: `講者 ${current.speaker}`, startMs: current.startMs, endMs: current.endMs, text });
    }
    current = null;
  };
  for (const token of tokens) {
    const recordToken = record(token);
    if (recordToken === null) continue;
    const text = stringField(recordToken, "text");
    const startMs = typeof recordToken["start_ms"] === "number" ? recordToken["start_ms"] : null;
    const endMs = typeof recordToken["end_ms"] === "number" ? recordToken["end_ms"] : null;
    if (text === null || startMs === null || endMs === null) continue;
    const rawSpeaker = recordToken["speaker"];
    const speaker =
      typeof rawSpeaker === "string" && rawSpeaker.length > 0
        ? rawSpeaker
        : typeof rawSpeaker === "number"
          ? String(rawSpeaker)
          : "1";
    if (current === null || current.speaker !== speaker) {
      flush();
      current = { speaker, startMs: startMs + offsetMs, endMs: endMs + offsetMs, text };
    } else {
      current.endMs = endMs + offsetMs;
      current.text += text;
    }
  }
  flush();
  return segments;
}

/**
 * Soniox `stt-async-v6`（美國區）：上傳檔案 → 建轉寫 → 輪詢 → 取逐字稿 → 立刻刪轉寫與檔案。
 *
 * Soniox 沒有零留存開關（最長 30 天自動刪除），所以「上游不留」唯一能執行的是刪除；
 * 刪除先用有界重試，最終失敗把 id 放進 `CleanupReport`，由 WorkspaceDO 的 alarm 繼續退避重試。
 * 逐字稿與講者分段只回手機，不進 DO 也不進日誌。
 */
export function createSonioxSttClient(endpoint: ZdrEndpoint, options: SonioxOptions): SttClient {
  if (endpoint.kind !== "stt") throw new Error("STT client 只能用 kind=stt 的 ZDR endpoint 建構");
  if (options.apiKey.length === 0) throw new Error("Soniox client 缺少 SONIOX_API_KEY");
  const fetchImpl = options.fetch ?? fetch;
  const base = endpoint.endpoint.replace(/\/$/, "");
  const headers: Record<string, string> = { authorization: `Bearer ${options.apiKey}` };
  const timeoutMs = options.requestTimeoutMs ?? 30_000;
  const retryDelayMs = options.retryDelayMs ?? 250;
  // 讀取可重送；上傳檔案與建轉寫不是（重送會在 Soniox 多留一份），所以只送一次。
  const readPolicy: RetryPolicy = { timeoutMs, attempts: 2, retryDelayMs };
  const oncePolicy: RetryPolicy = { timeoutMs, attempts: 1, retryDelayMs };
  const pollIntervalMs = options.pollIntervalMs ?? 1_000;
  const pollTimeoutMs = options.pollTimeoutMs ?? 10 * 60_000;
  const cleanup = createSonioxCleanupClient(endpoint, {
    apiKey: options.apiKey,
    ...(options.fetch === undefined ? {} : { fetch: options.fetch }),
    timeoutMs,
    retryDelayMs,
    attempts: options.cleanupAttempts ?? 3,
  });

  async function pollCompleted(
    transcriptionId: string,
  ): Promise<{ completed: boolean; status: number | null; audioMs: number | null }> {
    const deadline = Date.now() + pollTimeoutMs;
    for (;;) {
      const outcome = await upstreamFetch(
        fetchImpl,
        `${base}/v1/transcriptions/${encodeURIComponent(transcriptionId)}`,
        { headers },
        readPolicy,
      );
      if (!outcome.ok) return { completed: false, status: null, audioMs: null };
      if (!outcome.response.ok) return { completed: false, status: outcome.response.status, audioMs: null };
      const body = record(await readJson(outcome.response));
      const status = body === null ? null : stringField(body, "status");
      const duration = body === null ? null : body["audio_duration_ms"];
      const audioMs = typeof duration === "number" && Number.isFinite(duration) && duration >= 0 ? Math.round(duration) : null;
      if (status === "completed") return { completed: true, status: 200, audioMs };
      if (status === "failed" || status === "error") return { completed: false, status: null, audioMs };
      if (Date.now() >= deadline) return { completed: false, status: null, audioMs: null };
      await sleep(pollIntervalMs);
    }
  }

  return {
    async transcribe(input) {
      let fileId: string | null = null;
      let transcriptionId: string | null = null;
      let text: string | null = null;
      let segments: readonly SpeakerSegment[] = [];
      let audioMs: number | null = null;
      let failure: TranscriptionFailure | null = null;
      const report = {
        transcription: "skipped" as CleanupState,
        file: "skipped" as CleanupState,
        attempts: 0,
        pendingTranscriptionId: null as string | null,
        pendingFileId: null as string | null,
      };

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
          else await input.cleanup?.track("file", fileId);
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
            else await input.cleanup?.track("transcription", transcriptionId);
          }
        }

        // 3. 輪詢完成，取回逐字稿與講者分段（只放記憶體，交給手機）。
        if (failure === null && transcriptionId !== null) {
          const polled = await pollCompleted(transcriptionId);
          audioMs = polled.audioMs;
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
              const tokens = transcriptBody === null ? undefined : transcriptBody["tokens"];
              text = transcriptBody === null ? null : transcriptText(transcriptBody);
              segments = Array.isArray(tokens) ? speakerSegments(tokens, input.startMs) : [];
              if (audioMs === null && transcriptBody !== null) {
                const reported = transcriptBody["audio_duration_ms"];
                audioMs =
                  typeof reported === "number" && Number.isFinite(reported) && reported >= 0 ? Math.round(reported) : null;
              }
              if (text === null) failure = TranscriptionFailure.UPSTREAM_UNAVAILABLE;
              else {
                // 逐字稿行與全文都在回手機前轉正體；時間碼與講者不動。
                text = toTaiwanTraditional(text);
                segments = segments.map((segment) => ({ ...segment, text: toTaiwanTraditional(segment.text) }));
              }
            }
          }
        }
      } finally {
        // 4. 無論成敗都要刪：轉寫先刪，檔案再刪；最終失敗留下 id 讓 alarm 接手（只存 id，不存內容）。
        if (transcriptionId !== null) {
          const removed = await cleanup.deleteTranscription(transcriptionId);
          report.transcription = removed.state;
          report.attempts += removed.attempts;
          if (removed.state === "deleted") await input.cleanup?.clear("transcription", transcriptionId).catch(() => undefined);
          if (removed.state === "failed") {
            report.pendingTranscriptionId = transcriptionId;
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
          const removed = await cleanup.deleteFile(fileId);
          report.file = removed.state;
          report.attempts += removed.attempts;
          if (removed.state === "deleted") await input.cleanup?.clear("file", fileId).catch(() => undefined);
          if (removed.state === "failed") {
            report.pendingFileId = fileId;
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

      const cleanupReport: CleanupReport = { ...report };
      if (text === null) {
        return {
          ok: false,
          failure: failure ?? TranscriptionFailure.UPSTREAM_UNAVAILABLE,
          audioMs,
          cleanup: cleanupReport,
        };
      }
      return {
        ok: true,
        text: EphemeralValue.seal(text),
        segments: EphemeralValue.seal(segments),
        audioMs,
        cleanup: cleanupReport,
      };
    },
  };
}
