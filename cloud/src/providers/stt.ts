import type { Ephemeral } from "../ephemeral";
import { Ephemeral as EphemeralValue } from "../ephemeral";
import type { TraceId, WorkspaceId } from "../ids";
import { TranscriptionFailure } from "../../../contract/gen/ts/missy/v2/transcription_pb.js";
import { logUpstreamCleanup } from "../log";
import { readJson, record, stringField, upstreamFetch, type RetryPolicy } from "./http";
import { createSonioxCleanupClient, type CleanupResource, type CleanupState } from "./soniox-cleanup";
import { MAX_STT_CONTEXT_TERMS, MAX_STT_TERM_LENGTH } from "../sttHints";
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

/** 非同步提交結果：只拿到上游 id，不輪詢。 */
export type SttSubmitResult =
  | { readonly ok: true; readonly transcriptionId: string; readonly fileId: string; readonly cleanup: CleanupReport }
  | { readonly ok: false; readonly failure: TranscriptionFailure; readonly cleanup: CleanupReport };

/** 非同步輪詢的輸入：用提交時拿到的 id 續查，音訊不再需要。 */
export interface SttPollInput {
  readonly workspaceId: WorkspaceId;
  readonly traceId: TraceId;
  readonly transcriptionId: string;
  readonly fileId: string;
  readonly index: number;
  readonly startMs: number;
  readonly endMs: number;
  readonly cleanup?: CleanupLedger;
}

export type SttPollResult =
  | { readonly kind: "pending"; readonly audioMs: number | null }
  | {
      readonly kind: "completed";
      readonly text: Ephemeral<string>;
      readonly segments: Ephemeral<readonly SpeakerSegment[]>;
      readonly audioMs: number | null;
      readonly cleanup: CleanupReport;
    }
  | {
      readonly kind: "failed";
      readonly failure: TranscriptionFailure;
      /** 暫時性失敗（網路／上游 5xx）可再輪詢；上游明確說失敗就不重試。 */
      readonly retryable: boolean;
      readonly audioMs: number | null;
      readonly cleanup: CleanupReport;
    };

/**
 * 供應商介面：之後接真供應商只換實作，不改呼叫端。
 * `submit` 立刻回上游 id；`poll` 一次查詢並在完成／失敗時刪除上游資源；`transcribe` 保留給直接呼叫與舊測試。
 */
export interface SttClient {
  transcribe(input: SttInput): Promise<SttResult>;
  submit(input: SttInput): Promise<SttSubmitResult>;
  poll(input: SttPollInput): Promise<SttPollResult>;
  discard(input: SttPollInput): Promise<CleanupReport>;
}

export interface FakeSttOptions {
  /** 注入失敗（C3），預設成功。 */
  readonly failure?: TranscriptionFailure;
  /** 注入延遲（毫秒），讓「超時後重試」有東西可等。 */
  readonly delayMs?: number;
  /** 覆寫固定輸出；濫用測試用它模擬逐字稿裡的提示詞注入。 */
  readonly transcript?: string;
  /** 前幾次 poll 回 pending，模擬背景轉錄還沒好。 */
  readonly pendingPolls?: number;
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
  let counter = 0;
  const pending = new Map<string, number>();
  const completed = (input: { startMs: number; endMs: number }): SttPollResult => {
    const text = options.transcript ?? DEFAULT_FAKE_TRANSCRIPT;
    return {
      kind: "completed",
      text: EphemeralValue.seal(text),
      segments: EphemeralValue.seal([{ speakerLabel: "講者 1", startMs: input.startMs, endMs: input.endMs, text }]),
      audioMs: Math.max(0, input.endMs - input.startMs),
      cleanup: { transcription: "deleted", file: "deleted", attempts: 2, pendingTranscriptionId: null, pendingFileId: null },
    };
  };
  const client: SttClient = {
    async submit() {
      if (options.failure !== undefined) {
        return { ok: false, failure: options.failure, cleanup: NO_CLEANUP };
      }
      counter += 1;
      const transcriptionId = `tr_fake_${counter}`;
      const fileId = `file_fake_${counter}`;
      const remaining = options.pendingPolls ?? 0;
      if (remaining > 0) pending.set(transcriptionId, remaining);
      return { ok: true, transcriptionId, fileId, cleanup: NO_CLEANUP };
    },
    async poll(input) {
      await sleep(options.delayMs ?? 0);
      if (options.failure !== undefined) {
        return { kind: "failed", failure: options.failure, retryable: false, audioMs: null, cleanup: NO_CLEANUP };
      }
      const left = pending.get(input.transcriptionId) ?? 0;
      if (left > 0) {
        pending.set(input.transcriptionId, left - 1);
        return { kind: "pending", audioMs: null };
      }
      pending.delete(input.transcriptionId);
      return completed(input);
    },
    async discard() {
      return NO_CLEANUP;
    },
    async transcribe(input) {
      if (options.failure !== undefined) {
        await sleep(options.delayMs ?? 0);
        return { ok: false, failure: options.failure, audioMs: Math.max(0, input.endMs - input.startMs), cleanup: NO_CLEANUP };
      }
      let polls = options.pendingPolls ?? 0;
      while (polls > 0) {
        await sleep(options.delayMs ?? 0);
        polls -= 1;
      }
      await sleep(options.delayMs ?? 0);
      const result = completed(input);
      if (result.kind !== "completed") throw new Error("假 STT 應該完成");
      return { ok: true, text: result.text, segments: result.segments, audioMs: result.audioMs, cleanup: result.cleanup };
    },
  };
  return client;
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
const MAX_CONTEXT_TERMS = MAX_STT_CONTEXT_TERMS;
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
    if (term.length === 0 || term.length > MAX_STT_TERM_LENGTH || seen.has(term)) continue;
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

function emptyCleanupReport(): {
  transcription: CleanupState;
  file: CleanupState;
  attempts: number;
  pendingTranscriptionId: string | null;
  pendingFileId: string | null;
} {
  return {
    transcription: "skipped",
    file: "skipped",
    attempts: 0,
    pendingTranscriptionId: null,
    pendingFileId: null,
  };
}

/**
 * Soniox `stt-async-v6`（美國區）：上傳檔案 → 建轉寫 → 非同步輪詢 → 取逐字稿 → 立刻刪轉寫與檔案。
 *
 * Soniox 沒有零留存開關（最長 30 天自動刪除），所以「上游不留」唯一能執行的是刪除；
 * 刪除先用有界重試，最終失敗把 id 放進 `CleanupReport`，由 WorkspaceDO 的 alarm 繼續退避重試。
 * `submit` 只上傳與建轉寫；`poll` 一次查狀態，完成才取逐字稿並刪除。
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

  const reportFor = async (input: {
    workspaceId: WorkspaceId;
    traceId: TraceId;
    transcriptionId: string | null;
    fileId: string | null;
    cleanup?: CleanupLedger;
  }): Promise<CleanupReport> => {
    const report = emptyCleanupReport();
    // 轉寫先刪，檔案再刪；最終失敗留下 id 讓 alarm 接手（只存 id，不存內容）。
    if (input.transcriptionId !== null) {
      const removed = await cleanup.deleteTranscription(input.transcriptionId);
      report.transcription = removed.state;
      report.attempts += removed.attempts;
      if (removed.state === "deleted") await input.cleanup?.clear("transcription", input.transcriptionId).catch(() => undefined);
      if (removed.state === "failed") {
        report.pendingTranscriptionId = input.transcriptionId;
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
    if (input.fileId !== null) {
      const removed = await cleanup.deleteFile(input.fileId);
      report.file = removed.state;
      report.attempts += removed.attempts;
      if (removed.state === "deleted") await input.cleanup?.clear("file", input.fileId).catch(() => undefined);
      if (removed.state === "failed") {
        report.pendingFileId = input.fileId;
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
    return { ...report };
  };

  const client: SttClient = {
    async submit(input) {
      let fileId: string | null = null;
      let transcriptionId: string | null = null;
      let failure: TranscriptionFailure | null = null;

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

      if (failure !== null || transcriptionId === null || fileId === null) {
        // 建不起來就把已建立的檔案刪掉；最終刪不掉仍留給 alarm。
        const cleanupReport = await reportFor({
          workspaceId: input.workspaceId,
          traceId: input.traceId,
          transcriptionId,
          fileId,
          ...(input.cleanup === undefined ? {} : { cleanup: input.cleanup }),
        });
        return { ok: false, failure: failure ?? TranscriptionFailure.UPSTREAM_UNAVAILABLE, cleanup: cleanupReport };
      }
      return { ok: true, transcriptionId, fileId, cleanup: NO_CLEANUP };
    },

    async poll(input) {
      const outcome = await upstreamFetch(
        fetchImpl,
        `${base}/v1/transcriptions/${encodeURIComponent(input.transcriptionId)}`,
        { headers },
        readPolicy,
      );
      if (!outcome.ok || !outcome.response.ok) {
        const status = outcome.ok ? outcome.response.status : null;
        const retryable = status === null || status >= 500 || status === 429;
        return {
          kind: "failed",
          failure: failureFor(status),
          retryable,
          audioMs: null,
          cleanup: NO_CLEANUP,
        };
      }
      const body = record(await readJson(outcome.response));
      const status = body === null ? null : stringField(body, "status");
      const duration = body === null ? null : body["audio_duration_ms"];
      const audioMs = typeof duration === "number" && Number.isFinite(duration) && duration >= 0 ? Math.round(duration) : null;
      if (status === "completed") {
        let text: string | null = null;
        let segments: readonly SpeakerSegment[] = [];
        let failure: TranscriptionFailure | null = null;
        let finalAudioMs = audioMs;
        try {
          const fetched = await upstreamFetch(
            fetchImpl,
            `${base}/v1/transcriptions/${encodeURIComponent(input.transcriptionId)}/transcript`,
            { headers },
            readPolicy,
          );
          if (!fetched.ok) {
            failure = TranscriptionFailure.UPSTREAM_UNAVAILABLE;
          } else if (!fetched.response.ok) {
            failure = failureFor(fetched.response.status);
          } else {
            const transcriptBody = record(await readJson(fetched.response));
            const tokens = transcriptBody === null ? undefined : transcriptBody["tokens"];
            text = transcriptBody === null ? null : transcriptText(transcriptBody);
            segments = Array.isArray(tokens) ? speakerSegments(tokens, input.startMs) : [];
            if (finalAudioMs === null && transcriptBody !== null) {
              const reported = transcriptBody["audio_duration_ms"];
              finalAudioMs =
                typeof reported === "number" && Number.isFinite(reported) && reported >= 0 ? Math.round(reported) : null;
            }
            if (text === null) failure = TranscriptionFailure.UPSTREAM_UNAVAILABLE;
            else {
              // 逐字稿行與全文都在回手機前轉正體；時間碼與講者不動。
              text = toTaiwanTraditional(text);
              segments = segments.map((segment) => ({ ...segment, text: toTaiwanTraditional(segment.text) }));
            }
          }
        } finally {
          const cleanupReport = await reportFor({
            workspaceId: input.workspaceId,
            traceId: input.traceId,
            transcriptionId: input.transcriptionId,
            fileId: input.fileId,
            ...(input.cleanup === undefined ? {} : { cleanup: input.cleanup }),
          });
          if (failure !== null || text === null) {
            return {
              kind: "failed",
              failure: failure ?? TranscriptionFailure.UPSTREAM_UNAVAILABLE,
              retryable: false,
              audioMs: finalAudioMs,
              cleanup: cleanupReport,
            };
          }
          return {
            kind: "completed",
            text: EphemeralValue.seal(text),
            segments: EphemeralValue.seal(segments),
            audioMs: finalAudioMs,
            cleanup: cleanupReport,
          };
        }
      }
      if (status === "failed" || status === "error") {
        const cleanupReport = await reportFor({
          workspaceId: input.workspaceId,
          traceId: input.traceId,
          transcriptionId: input.transcriptionId,
          fileId: input.fileId,
          ...(input.cleanup === undefined ? {} : { cleanup: input.cleanup }),
        });
        return { kind: "failed", failure: TranscriptionFailure.UPSTREAM_UNAVAILABLE, retryable: false, audioMs, cleanup: cleanupReport };
      }
      return { kind: "pending", audioMs };
    },

    async discard(input) {
      return reportFor({
        workspaceId: input.workspaceId,
        traceId: input.traceId,
        transcriptionId: input.transcriptionId,
        fileId: input.fileId,
        ...(input.cleanup === undefined ? {} : { cleanup: input.cleanup }),
      });
    },

    async transcribe(input) {
      const submitted = await client.submit(input);
      if (!submitted.ok) {
        return { ok: false, failure: submitted.failure, audioMs: null, cleanup: submitted.cleanup };
      }
      const deadline = Date.now() + pollTimeoutMs;
      for (;;) {
        const polled = await client.poll({
          workspaceId: input.workspaceId,
          traceId: input.traceId,
          transcriptionId: submitted.transcriptionId,
          fileId: submitted.fileId,
          index: input.index,
          startMs: input.startMs,
          endMs: input.endMs,
          ...(input.cleanup === undefined ? {} : { cleanup: input.cleanup }),
        });
        if (polled.kind === "completed") {
          return {
            ok: true,
            text: polled.text,
            segments: polled.segments,
            audioMs: polled.audioMs,
            cleanup: polled.cleanup,
          };
        }
        if (polled.kind === "failed") {
          return { ok: false, failure: polled.failure, audioMs: polled.audioMs, cleanup: polled.cleanup };
        }
        if (Date.now() >= deadline) {
          const cleanupReport = await client.discard({
            workspaceId: input.workspaceId,
            traceId: input.traceId,
            transcriptionId: submitted.transcriptionId,
            fileId: submitted.fileId,
            index: input.index,
            startMs: input.startMs,
            endMs: input.endMs,
            ...(input.cleanup === undefined ? {} : { cleanup: input.cleanup }),
          });
          return { ok: false, failure: TranscriptionFailure.UPSTREAM_UNAVAILABLE, audioMs: null, cleanup: cleanupReport };
        }
        await sleep(pollIntervalMs);
      }
    },
  };
  return client;
}
