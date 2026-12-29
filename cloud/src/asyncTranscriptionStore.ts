import { create, toJson } from "@bufbuild/protobuf";
import { timestampFromDate } from "@bufbuild/protobuf/wkt";

import { SummarizeFailure } from "../../contract/gen/ts/missy/v2/summarization_pb.js";
import {
  ConfirmTranscriptionResponseSchema,
  PendingTranscriptSchema,
  RecordingSegmentSchema,
  SegmentState,
  TranscriptSegmentSchema,
  TranscriptionFailure,
  TranscriptionJobSchema,
  TranscriptionJobState,
  TranscriptionPullResponseSchema,
  type RecordingSegment,
  type TranscriptionJobState as JobState,
} from "../../contract/gen/ts/missy/v2/transcription_pb.js";
import type { WorkspaceContext } from "./auth";
import { DIRECTORY_OBJECT_NAME } from "./directory-do";
import type { Env } from "./env";
import { DEFAULT_LLM_TOKENS_PER_DAY, positiveInt } from "./env";
import { ApiError } from "./errors";
import { BrandId, DealId, RecordingId, brandIdFor, mintTraceId, type WorkspaceId } from "./ids";
import type { SqlExecutor } from "./migrations";
import { isPrivatelyDeleted, rejectIfPrivatelyDeleted } from "./privateDeletion";
import type { Providers } from "./providers/index";
import type { DraftIngest, DraftIngestResult } from "./workspace-do";
import { Ephemeral } from "./ephemeral";
import { compileDraftLines, estimateDraftTokens, type DraftSourceKind, type PlanContact } from "./draftProtocol";
import type { PlanBrand, PlanDeal } from "./providers/llm";
import type { ContactCandidate } from "./contacts";
import { maybeNum, maybeText, num, text } from "./rows";
import {
  ASYNC_DRAFT_CLAIM_PREFIX,
  initialPollDelayMs,
  segmentReplayDecision,
  transcriptionActionDecision,
  transcriptionJobState,
  type AsyncDraftContext,
  type AsyncJobAction,
  type AsyncJobDecision,
  type AsyncJobGuardInput,
} from "./asyncTranscriptionRules";

type Row = Record<string, unknown>;


export function stripLineNameFromContext(raw: string | null): string | null {
  const parsed = parseDraftContext(raw);
  if (parsed === null || parsed.counterpartLineName === undefined) return raw;
  const { counterpartLineName: _removed, ...rest } = parsed;
  return JSON.stringify(rest);
}

export function parseDraftContext(raw: string | null): AsyncDraftContext | null {
  if (raw === null || raw.length === 0) return null;
  try {
    const value = JSON.parse(raw) as unknown;
    if (typeof value !== "object" || value === null || Array.isArray(value)) return null;
    const record = value as Record<string, unknown>;
    const brandId = typeof record["brandId"] === "string" ? record["brandId"] : "";
    const dealId = typeof record["dealId"] === "string" ? record["dealId"] : "";
    const startedAt = typeof record["startedAt"] === "string" ? record["startedAt"] : "";
    const timezone = typeof record["timezone"] === "string" ? record["timezone"] : "";
    const durationMs = typeof record["durationMs"] === "number" && Number.isFinite(record["durationMs"]) ? Math.max(0, Math.trunc(record["durationMs"])) : 0;
    const segmentCount = typeof record["segmentCount"] === "number" && Number.isFinite(record["segmentCount"]) ? Math.max(0, Math.trunc(record["segmentCount"])) : 0;
    const sourceRaw = record["source"];
    const source: DraftSourceKind =
      sourceRaw === "phone_call" || sourceRaw === "line_call" || sourceRaw === "imported_audio" || sourceRaw === "meeting" ? sourceRaw : "unspecified";
    const lineNameRaw = record["counterpartLineName"];
    const counterpartLineName =
      source === "line_call" && typeof lineNameRaw === "string" && lineNameRaw.trim().length > 0
        ? lineNameRaw.trim()
        : undefined;
    if (brandId.length === 0 || startedAt.length === 0 || timezone.length === 0) return null;
    if (!Number.isFinite(Date.parse(startedAt))) return null;
    return {
      brandId,
      dealId,
      startedAt,
      timezone,
      durationMs,
      segmentCount,
      source,
      ...(counterpartLineName === undefined ? {} : { counterpartLineName }),
    };
  } catch {
    return null;
  }
}

export function parseSegments(raw: string): { speakerLabel: string; startMs: number; endMs: number; text: string }[] {
  try {
    const value = JSON.parse(raw) as unknown;
    if (!Array.isArray(value)) return [];
    const out: { speakerLabel: string; startMs: number; endMs: number; text: string }[] = [];
    for (const item of value) {
      if (typeof item !== "object" || item === null) continue;
      const record = item as Record<string, unknown>;
      const speakerLabel = typeof record["speakerLabel"] === "string" ? record["speakerLabel"] : "";
      const startMs = typeof record["startMs"] === "number" ? record["startMs"] : Number(record["startMs"]);
      const endMs = typeof record["endMs"] === "number" ? record["endMs"] : Number(record["endMs"]);
      const text = typeof record["text"] === "string" ? record["text"] : "";
      if (!Number.isFinite(startMs) || !Number.isFinite(endMs)) continue;
      out.push({ speakerLabel, startMs, endMs, text });
    }
    return out;
  } catch {
    return [];
  }
}

function segmentMessage(workspaceId: WorkspaceId, recordingId: string, row: unknown, stateOverride?: SegmentState): RecordingSegment {
  const transcribedAt = maybeText(row, "transcribed_at");
  const failure = maybeNum(row, "failure");
  return create(RecordingSegmentSchema, {
    workspaceId,
    recordingId,
    index: num(row, "idx"),
    startMs: BigInt(num(row, "start_ms")),
    endMs: BigInt(num(row, "end_ms")),
    localDigest: text(row, "local_digest"),
    state: stateOverride ?? (num(row, "state") as SegmentState),
    attempts: num(row, "attempts"),
    ...(failure === null || failure === 0 ? {} : { failure: failure as TranscriptionFailure }),
    ...(transcribedAt === null ? {} : { transcribedAt: timestampFromDate(new Date(transcribedAt)) }),
  });
}

function segmentJson(workspaceId: WorkspaceId, recordingId: string, index: number, row: unknown, stateOverride?: SegmentState): string {
  return JSON.stringify(toJson(RecordingSegmentSchema, segmentMessage(workspaceId, recordingId, row, stateOverride)));
}

export function segmentRow(sql: SqlExecutor, recordingId: string, index: number): Row | undefined {
  return sql.exec("SELECT * FROM segment WHERE recording_id = ? AND idx = ?", recordingId, index).toArray()[0] as Row | undefined;
}

function jobRow(sql: SqlExecutor, recordingId: string): Row | undefined {
  return sql.exec("SELECT * FROM transcription_job WHERE recording_id = ?", recordingId).toArray()[0] as Row | undefined;
}

/** 暫存逐字稿的期限到了沒：只看時間，不看清理 alarm 跑過沒有。 */
function transcriptDue(sql: SqlExecutor, job: Row, nowIso: string): boolean {
  const expiresAt = maybeText(job, "expires_at");
  if (expiresAt !== null && expiresAt <= nowIso) return true;
  return (
    sql.exec("SELECT 1 AS due FROM pending_transcript WHERE recording_id = ? AND expires_at <= ? LIMIT 1", text(job, "recording_id"), nowIso).toArray().length > 0
  );
}

/** 「已過期」只在這裡判斷；已確認或整場失敗的不會再變成過期。 */
function jobExpired(sql: SqlExecutor, job: Row, nowIso: string): boolean {
  if (num(job, "expired") === 1) return true;
  if (maybeText(job, "confirmed_at") !== null || num(job, "job_failure") !== 0) return false;
  return transcriptDue(sql, job, nowIso);
}

function transcriptionGuardSnapshot(sql: SqlExecutor, recordingId: string, nowIso: string): AsyncJobGuardInput {
  const job = jobRow(sql, recordingId);
  const deleted = isPrivatelyDeleted(sql, recordingId);
  const drafting =
    sql
      .exec(
        "SELECT 1 AS held FROM mutation_claim WHERE claim_key = ? AND operation = 'async_draft' AND result_json IS NULL",
        `${ASYNC_DRAFT_CLAIM_PREFIX}${recordingId}`,
      )
      .toArray().length > 0;
  if (job === undefined) {
    return { expired: false, jobFailure: 0, segmentStates: [], draftId: "", confirmed: false, deleted, drafting };
  }
  const segments = sql.exec("SELECT state FROM segment WHERE recording_id = ?", recordingId).toArray() as Row[];
  return {
    expired: jobExpired(sql, job, nowIso),
    jobFailure: num(job, "job_failure"),
    segmentStates: segments.map((segment) => num(segment, "state")),
    draftId: maybeText(job, "draft_id") ?? "",
    confirmed: maybeText(job, "confirmed_at") !== null,
    deleted,
    drafting,
  };
}

/** 所有轉錄入口共用的狀態轉換守門；實際決策在 asyncTranscriptionRules，期限一律用當下時間判斷。 */
export function transcriptionTransition(
  sql: SqlExecutor,
  recordingId: string,
  action: AsyncJobAction,
  nowIso: string = new Date().toISOString(),
): AsyncJobDecision {
  return transcriptionActionDecision(transcriptionGuardSnapshot(sql, recordingId, nowIso), action);
}

/** 整場已結束，或宣告的段數都到齊且草稿已經出來，就不再收音檔。 */
function rejectClosedUpload(sql: SqlExecutor, recordingId: string, nowIso: string): void {
  if (transcriptionTransition(sql, recordingId, "resend", nowIso) !== "allow") {
    throw ApiError.conflict("這場錄音的轉寫已結束，不能再上傳或重送");
  }
  const job = jobRow(sql, recordingId);
  if (job !== undefined && num(job, "expected_segment_count") > 0 && (maybeText(job, "draft_id") ?? "").length > 0) {
    // 沒宣告總段數的場次照舊收：那時還不知道後面有沒有下一段。
    throw ApiError.conflict("這場錄音的段落已經到齊並整理好，不能再加新的段落");
  }
}

/**
 * 兩條上傳路徑（新版非同步、舊版同步）共用的逐段核對，扣額度前就要通過；不能收就回 409。
 * 回 existing 代表同一份音檔已經收過。
 */
function authorizeSegmentUpload(sql: SqlExecutor, recordingId: string, index: number, localDigest: string, nowIso: string): "existing" | "accept" {
  const existing = segmentRow(sql, recordingId, index);
  const replay = segmentReplayDecision({
    existing: existing !== undefined,
    existingDigest: existing === undefined ? "" : text(existing, "local_digest"),
    existingState: existing === undefined ? 0 : num(existing, "state"),
    incomingDigest: localDigest,
  });
  if (replay === "conflict") throw ApiError.conflict("這一段已經有不同內容，請用原本的音檔重送");
  if (replay === "existing") return "existing";
  rejectClosedUpload(sql, recordingId, nowIso);
  return "accept";
}

/** 舊版同步上傳：同一份音檔重送要再回一次逐字稿（雲端不留正文），所以整場還開著才放行。 */
export function assertLegacyUploadAllowed(sql: SqlExecutor, recordingId: string, index: number, localDigest: string, nowIso: string): void {
  if (authorizeSegmentUpload(sql, recordingId, index, localDigest, nowIso) === "accept") return;
  rejectClosedUpload(sql, recordingId, nowIso);
  const existing = segmentRow(sql, recordingId, index);
  if (existing !== undefined && num(existing, "state") === SegmentState.UPLOADED) {
    throw ApiError.conflict("這一段已經在背景轉錄，不用再送一次");
  }
  if (existing !== undefined && num(existing, "state") === SegmentState.SKIPPED) {
    throw ApiError.conflict("這一段已經略過，不會再轉一次");
  }
}

function jobState(sql: SqlExecutor, row: Row, segments: readonly Row[], nowIso: string): JobState {
  const name = transcriptionJobState({
    expired: jobExpired(sql, row, nowIso),
    jobFailure: num(row, "job_failure"),
    segmentStates: segments.map((segment) => num(segment, "state")),
    draftId: maybeText(row, "draft_id") ?? "",
    confirmed: maybeText(row, "confirmed_at") !== null,
  });
  switch (name) {
    case "ACTIVE":
      return TranscriptionJobState.ACTIVE;
    case "COMPLETED":
      return TranscriptionJobState.COMPLETED;
    case "PARTIAL":
      return TranscriptionJobState.PARTIAL;
    case "WAITING_PULL":
      return TranscriptionJobState.WAITING_PULL;
    case "FAILED":
      return TranscriptionJobState.FAILED;
    case "EXPIRED":
      return TranscriptionJobState.EXPIRED;
  }
}

function jobFailureOf(row: Row, segments: readonly Row[]): TranscriptionFailure {
  const jobFailure = maybeNum(row, "job_failure") ?? 0;
  if (jobFailure !== 0) return jobFailure as TranscriptionFailure;
  const failed = segments.find((segment) => num(segment, "state") === SegmentState.FAILED);
  const failure = failed === undefined ? null : maybeNum(failed, "failure");
  return failure === null || failure === 0 ? TranscriptionFailure.UNSPECIFIED : (failure as TranscriptionFailure);
}

export function getTranscriptionJson(sql: SqlExecutor, workspaceId: WorkspaceId, recordingIdRaw: string, nowIso: string = new Date().toISOString()): string {
  const recording = RecordingId.parse(recordingIdRaw);
  if (!recording) throw ApiError.badRequest("recording_id 格式不正確");
  const job = jobRow(sql, recording);
  if (job === undefined) throw ApiError.notFound("這場錄音還沒有任何轉寫紀錄");
  const rows = sql.exec("SELECT * FROM segment WHERE recording_id = ? ORDER BY idx", recording).toArray() as Row[];
  const segments = rows.map((row) => segmentMessage(workspaceId, recording, row));
  const lastIndex = rows.length === 0 ? -1 : num(rows[rows.length - 1] as Row, "idx");
  const done = segments.filter((segment) => segment.state === SegmentState.TRANSCRIBED).length;
  const expiresAt = maybeText(job, "expires_at");
  const draftId = maybeText(job, "draft_id") ?? "";
  const failure = jobFailureOf(job, rows);
  return JSON.stringify(
    toJson(
      TranscriptionJobSchema,
      create(TranscriptionJobSchema, {
        workspaceId,
        recordingId: recording,
        state: jobState(sql, job, rows, nowIso),
        segmentsTotal: lastIndex + 1,
        segmentsDone: done,
        startedAt: timestampFromDate(new Date(text(job, "started_at"))),
        segments,
        ...(draftId.length === 0 ? {} : { draftId }),
        ...(failure === TranscriptionFailure.UNSPECIFIED ? {} : { failure }),
        ...(expiresAt === null ? {} : { expiresAt: timestampFromDate(new Date(expiresAt)) }),
      }),
    ),
  );
}

export function pullTranscriptionJson(sql: SqlExecutor, workspaceId: WorkspaceId, recordingIdRaw: string, nowIso: string = new Date().toISOString()): string {
  const recording = RecordingId.parse(recordingIdRaw);
  if (!recording) throw ApiError.badRequest("recording_id 格式不正確");
  const job = jobRow(sql, recording);
  if (job === undefined) throw ApiError.notFound("這場錄音還沒有任何轉寫紀錄");
  const segments = sql.exec("SELECT * FROM segment WHERE recording_id = ? ORDER BY idx", recording).toArray() as Row[];
  const transcriptRows = sql.exec("SELECT * FROM pending_transcript WHERE recording_id = ? ORDER BY idx", recording).toArray() as Row[];
  const expiresAt = maybeText(job, "expires_at");
  const state = jobState(sql, job, segments, nowIso);
  const draftId = state === TranscriptionJobState.EXPIRED ? "" : maybeText(job, "draft_id") ?? "";
  const failure = jobFailureOf(job, segments);
  const terminal =
    state === TranscriptionJobState.EXPIRED ||
    state === TranscriptionJobState.COMPLETED ||
    state === TranscriptionJobState.PARTIAL ||
    state === TranscriptionJobState.FAILED;
  const visibleTranscripts = terminal ? [] : transcriptRows;
  return JSON.stringify(
    toJson(
      TranscriptionPullResponseSchema,
      create(TranscriptionPullResponseSchema, {
        workspaceId,
        recordingId: recording,
        state,
        transcripts: visibleTranscripts.map((row) => {
          const parts = parseSegments(text(row, "segments_json"));
          return create(PendingTranscriptSchema, {
            index: num(row, "idx"),
            text: text(row, "text"),
            segments: parts.map((part) =>
              create(TranscriptSegmentSchema, {
                speakerLabel: part.speakerLabel,
                startMs: BigInt(Math.trunc(part.startMs)),
                endMs: BigInt(Math.trunc(part.endMs)),
                text: part.text,
              }),
            ),
          });
        }),
        ...(draftId.length === 0 ? {} : { draftId }),
        ...(failure === TranscriptionFailure.UNSPECIFIED ? {} : { failure }),
        ...(expiresAt === null ? {} : { expiresAt: timestampFromDate(new Date(expiresAt)) }),
      }),
    ),
  );
}

export function confirmTranscriptionJson(
  sql: SqlExecutor,
  recordingIdRaw: string,
  request: { readonly draftId: string; readonly segmentIndices: readonly number[] },
  nowIso: string,
): string {
  const recording = RecordingId.parse(recordingIdRaw);
  if (!recording) throw ApiError.badRequest("recording_id 格式不正確");
  const job = jobRow(sql, recording);
  if (job === undefined) throw ApiError.notFound("這場錄音還沒有任何轉寫紀錄");
  const draftId = maybeText(job, "draft_id") ?? "";
  if (draftId.length === 0) {
    throw ApiError.conflict("草稿還沒整理好，不能先確認清除暫存逐字稿");
  }
  if (request.draftId !== draftId) {
    throw ApiError.conflict("草稿還沒拉回本機或編號不符，先拉回並儲存草稿再確認");
  }
  const decision = transcriptionTransition(sql, recording, "confirm", nowIso);
  if (decision === "noop") {
    return JSON.stringify(
      toJson(
        ConfirmTranscriptionResponseSchema,
        create(ConfirmTranscriptionResponseSchema, { recordingId: recording, clearedSegments: 0, draftConfirmed: true }),
      ),
    );
  }
  if (decision !== "allow") throw ApiError.conflict("這場錄音的轉寫已結束，不能再確認");
  const rows = sql.exec("SELECT idx FROM pending_transcript WHERE recording_id = ? ORDER BY idx", recording).toArray() as Row[];
  const requested = request.segmentIndices.length === 0 ? null : new Set(request.segmentIndices.map((index) => Math.trunc(index)));
  let cleared = 0;
  for (const row of rows) {
    const index = num(row, "idx");
    if (requested !== null && !requested.has(index)) continue;
    sql.exec("DELETE FROM pending_transcript WHERE recording_id = ? AND idx = ?", recording, index);
    cleared += 1;
  }
  const remaining = sql.exec("SELECT COUNT(*) AS count FROM pending_transcript WHERE recording_id = ?", recording).one() as Row;
  if (num(remaining, "count") === 0 && draftId.length > 0 && maybeText(job, "confirmed_at") === null) {
    sql.exec("UPDATE transcription_job SET confirmed_at = ?, updated_at = ? WHERE recording_id = ?", nowIso, nowIso, recording);
  }
  const draftConfirmed = draftId.length > 0 && request.draftId === draftId;
  return JSON.stringify(
    toJson(
      ConfirmTranscriptionResponseSchema,
      create(ConfirmTranscriptionResponseSchema, {
        recordingId: recording,
        clearedSegments: cleared,
        draftConfirmed,
      }),
    ),
  );
}

export type ClaimSegmentResult =
  | { readonly kind: "existing"; readonly segmentJson: string }
  | { readonly kind: "claimed" };

export function claimSegmentUpload(
  sql: SqlExecutor,
  input: {
    readonly workspaceId: WorkspaceId;
    readonly recordingId: RecordingId;
    readonly index: number;
    readonly deviceId: string | null;
    readonly startMs: number;
    readonly endMs: number;
    readonly localDigest: string;
    readonly draftContextJson: string;
    readonly nowIso: string;
  },
): ClaimSegmentResult {
  const existing = segmentRow(sql, input.recordingId, input.index);
  const authorized = authorizeSegmentUpload(sql, input.recordingId, input.index, input.localDigest, input.nowIso);
  if (existing !== undefined && authorized === "existing") {
    // 重送時若已轉完，仍回 202 UPLOADED 讓手機走拉回流程（不把空正文當成同步逐字稿）。
    const existingState = num(existing, "state") as SegmentState;
    return {
      kind: "existing",
      segmentJson: segmentJson(
        input.workspaceId,
        input.recordingId,
        input.index,
        existing,
        existingState === SegmentState.TRANSCRIBED ? SegmentState.UPLOADED : undefined,
      ),
    };
  }
  const declared = parseDraftContext(input.draftContextJson);
  const expectedCount = declared?.segmentCount ?? 0;
  sql.exec(
    "INSERT OR IGNORE INTO transcription_job (recording_id, device_id, started_at, draft_context_json, expected_segment_count, updated_at) VALUES (?, ?, ?, ?, ?, ?)",
    input.recordingId,
    input.deviceId,
    input.nowIso,
    input.draftContextJson,
    expectedCount,
    input.nowIso,
  );
  // 每次上傳都更新整理上下文（最後一次帶上來的會議時間／品牌／時長為準）；不改已建立的草稿。
  const uploadedAtMs = Math.max(0, Date.parse(input.nowIso) || 0);
  sql.exec(
    "UPDATE transcription_job SET device_id = COALESCE(?, device_id), draft_context_json = ?, expected_segment_count = CASE WHEN ? > 0 THEN MAX(expected_segment_count, ?) ELSE expected_segment_count END, audio_uploaded_at_ms = MAX(audio_uploaded_at_ms, ?), updated_at = ? WHERE recording_id = ?",
    input.deviceId,
    input.draftContextJson,
    expectedCount,
    expectedCount,
    uploadedAtMs,
    input.nowIso,
    input.recordingId,
  );
  const attempts = existing === undefined ? 0 : num(existing, "attempts");
  sql.exec(
    `INSERT INTO segment (recording_id, idx, device_id, start_ms, end_ms, local_digest, state, attempts, failure, transcribed_at)
     VALUES (?, ?, ?, ?, ?, ?, ?, ?, NULL, NULL)
     ON CONFLICT (recording_id, idx) DO UPDATE SET
       device_id = excluded.device_id,
       start_ms = excluded.start_ms,
       end_ms = excluded.end_ms,
       local_digest = excluded.local_digest,
       state = excluded.state,
       attempts = excluded.attempts,
       failure = NULL,
       transcribed_at = NULL`,
    input.recordingId,
    input.index,
    input.deviceId,
    input.startMs,
    input.endMs,
    input.localDigest,
    SegmentState.UPLOADED,
    attempts,
  );
  sql.exec(
    `INSERT INTO async_transcription_job
       (recording_id, idx, transcription_id, file_id, state, poll_attempts, polls, next_poll_at, quota_day, reserved_ms, settled, created_at, updated_at)
     VALUES (?, ?, NULL, NULL, 'submitting', 0, 0, 0, '', 0, 0, ?, ?)
     ON CONFLICT (recording_id, idx) DO UPDATE SET
       transcription_id = NULL, file_id = NULL, state = 'submitting', poll_attempts = 0, polls = 0,
       next_poll_at = 0, quota_day = '', reserved_ms = 0, settled = 0, created_at = excluded.created_at, updated_at = excluded.updated_at`,
    input.recordingId,
    input.index,
    input.nowIso,
    input.nowIso,
  );
  return { kind: "claimed" };
}

/** 佔位後還沒送上游就中止（例如當天額度用完）：退回佔位前的樣子。 */
export function releaseSegmentClaim(sql: SqlExecutor, recordingId: string, index: number): void {
  if (!holdsSubmittingClaim(sql, recordingId, index)) return;
  sql.exec("DELETE FROM async_transcription_job WHERE recording_id = ? AND idx = ?", recordingId, index);
  const claimed = segmentRow(sql, recordingId, index);
  if (claimed !== undefined && num(claimed, "attempts") > 0) {
    // 這是失敗段落的補送：回到失敗、記得原本那份音檔，不能整列刪掉讓別的音檔頂替。
    sql.exec(
      "UPDATE segment SET state = ?, failure = ? WHERE recording_id = ? AND idx = ?",
      SegmentState.FAILED,
      TranscriptionFailure.UPSTREAM_UNAVAILABLE,
      recordingId,
      index,
    );
    return;
  }
  sql.exec("DELETE FROM segment WHERE recording_id = ? AND idx = ? AND state = ?", recordingId, index, SegmentState.UPLOADED);
  const left = sql.exec("SELECT COUNT(*) AS count FROM segment WHERE recording_id = ?", recordingId).one() as Row;
  if (num(left, "count") === 0) sql.exec("DELETE FROM transcription_job WHERE recording_id = ?", recordingId);
}

/** 佔位可能已被逾時清理或私人刪除收走；晚回來的提交結果只有還握著佔位時才能寫入。 */
function holdsSubmittingClaim(sql: SqlExecutor, recordingId: string, index: number): boolean {
  return sql.exec("SELECT 1 AS held FROM async_transcription_job WHERE recording_id = ? AND idx = ? AND state = 'submitting'", recordingId, index).toArray().length > 0;
}

export interface CompleteSegmentResult {
  readonly json: string;
  /** 佔位還握著才會有後續輪詢；false 代表提交途中已被略過／清掉，呼叫端要清上游並退回預留。 */
  readonly accepted: boolean;
}

export function completeSegmentSubmission(
  sql: SqlExecutor,
  input: {
    readonly workspaceId: WorkspaceId;
    readonly recordingId: RecordingId;
    readonly index: number;
    readonly nowIso: string;
    readonly outcome:
      | { readonly ok: true; readonly transcriptionId: string; readonly fileId: string; readonly quotaDay: string; readonly reservedMs: number }
      | { readonly ok: false; readonly failure: TranscriptionFailure };
  },
): CompleteSegmentResult {
  if (!holdsSubmittingClaim(sql, input.recordingId, input.index) || transcriptionTransition(sql, input.recordingId, "resend", input.nowIso) !== "allow") {
    const existing = segmentRow(sql, input.recordingId, input.index);
    if (existing !== undefined) return { json: segmentJson(input.workspaceId, input.recordingId, input.index, existing), accepted: false };
    throw ApiError.notFound("找不到這段錄音");
  }
  if (input.outcome.ok) {
    sql.exec(
      `UPDATE async_transcription_job SET transcription_id = ?, file_id = ?, state = 'active', quota_day = ?, reserved_ms = ?,
         next_poll_at = ?, updated_at = ? WHERE recording_id = ? AND idx = ?`,
      input.outcome.transcriptionId,
      input.outcome.fileId,
      input.outcome.quotaDay,
      input.outcome.reservedMs,
      Date.parse(input.nowIso) + initialPollDelayMs(),
      input.nowIso,
      input.recordingId,
      input.index,
    );
    sql.exec(
      "UPDATE segment SET state = ?, failure = NULL, transcribed_at = NULL WHERE recording_id = ? AND idx = ?",
      SegmentState.UPLOADED,
      input.recordingId,
      input.index,
    );
    sql.exec("UPDATE transcription_job SET updated_at = ? WHERE recording_id = ?", input.nowIso, input.recordingId);
  } else {
    sql.exec("DELETE FROM async_transcription_job WHERE recording_id = ? AND idx = ?", input.recordingId, input.index);
    const existing = segmentRow(sql, input.recordingId, input.index);
    const attempts = (existing === undefined ? 0 : num(existing, "attempts")) + 1;
    sql.exec(
      "UPDATE segment SET state = ?, failure = ?, attempts = ?, transcribed_at = NULL WHERE recording_id = ? AND idx = ?",
      SegmentState.FAILED,
      input.outcome.failure,
      attempts,
      input.recordingId,
      input.index,
    );
    sql.exec("UPDATE transcription_job SET updated_at = ? WHERE recording_id = ?", input.nowIso, input.recordingId);
  }
  const row = segmentRow(sql, input.recordingId, input.index);
  if (row === undefined) throw ApiError.notFound("找不到這段錄音");
  return { json: segmentJson(input.workspaceId, input.recordingId, input.index, row), accepted: true };
}

export function failSegmentClaim(
  sql: SqlExecutor,
  workspaceId: WorkspaceId,
  recordingId: RecordingId,
  index: number,
  failure: TranscriptionFailure,
  nowIso: string,
): string {
  if (!holdsSubmittingClaim(sql, recordingId, index) || transcriptionTransition(sql, recordingId, "resend", nowIso) !== "allow") {
    const existing = segmentRow(sql, recordingId, index);
    if (existing !== undefined) return segmentJson(workspaceId, recordingId, index, existing);
    throw ApiError.notFound("找不到這段錄音");
  }
  sql.exec("DELETE FROM async_transcription_job WHERE recording_id = ? AND idx = ?", recordingId, index);
  const existing = segmentRow(sql, recordingId, index);
  const attempts = (existing === undefined ? 0 : num(existing, "attempts")) + 1;
  sql.exec(
    "UPDATE segment SET state = ?, failure = ?, attempts = ?, transcribed_at = NULL WHERE recording_id = ? AND idx = ?",
    SegmentState.FAILED,
    failure,
    attempts,
    recordingId,
    index,
  );
  sql.exec("UPDATE transcription_job SET updated_at = ? WHERE recording_id = ?", nowIso, recordingId);
  const row = segmentRow(sql, recordingId, index);
  if (row === undefined) throw ApiError.notFound("找不到這段錄音");
  return segmentJson(workspaceId, recordingId, index, row);
}

/**
 * 舊版同步分段上傳（沒有 x-recording-started-at 的舊 APK）只記進度、不建非同步工作；
 * 保留 200 與同步正文回應，讓舊版手機在雲端升級後仍能照原本流程完成草稿。
 */
export function recordLegacySegment(
  sql: SqlExecutor,
  input: {
    readonly workspaceId: WorkspaceId;
    readonly recordingId: RecordingId;
    readonly index: number;
    readonly deviceId: string | null;
    readonly startMs: number;
    readonly endMs: number;
    readonly localDigest: string;
    readonly state: SegmentState;
    readonly failure: TranscriptionFailure | null;
    readonly transcribedAt: string | null;
    readonly nowIso: string;
  },
): string {
  // 同步轉寫要等一陣子：寫入前再核對一次，這期間換了音檔或整場已結束就不寫。
  assertLegacyUploadAllowed(sql, input.recordingId, input.index, input.localDigest, input.nowIso);
  sql.exec(
    "INSERT OR IGNORE INTO transcription_job (recording_id, device_id, started_at, updated_at) VALUES (?, ?, ?, ?)",
    input.recordingId,
    input.deviceId,
    input.nowIso,
    input.nowIso,
  );
  const existing = segmentRow(sql, input.recordingId, input.index);
  if (existing !== undefined) {
    const existingState = num(existing, "state") as SegmentState;
    if (text(existing, "local_digest") === input.localDigest && existingState === SegmentState.TRANSCRIBED) {
      return segmentJson(input.workspaceId, input.recordingId, input.index, existing);
    }
    if (existingState === SegmentState.TRANSCRIBED && input.state === SegmentState.FAILED) {
      return segmentJson(input.workspaceId, input.recordingId, input.index, existing);
    }
    // 略過是使用者的決定：同步轉寫晚回來也不能把已略過的段改回有內容。
    if (existingState === SegmentState.SKIPPED) {
      return segmentJson(input.workspaceId, input.recordingId, input.index, existing);
    }
  }
  const attempts = (existing === undefined ? 0 : num(existing, "attempts")) + (input.state === SegmentState.FAILED ? 1 : 0);
  sql.exec(
    `INSERT INTO segment (recording_id, idx, device_id, start_ms, end_ms, local_digest, state, attempts, failure, transcribed_at)
     VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
     ON CONFLICT (recording_id, idx) DO UPDATE SET
       device_id = excluded.device_id, start_ms = excluded.start_ms, end_ms = excluded.end_ms,
       local_digest = excluded.local_digest, state = excluded.state, attempts = excluded.attempts,
       failure = excluded.failure, transcribed_at = COALESCE(excluded.transcribed_at, segment.transcribed_at)`,
    input.recordingId,
    input.index,
    input.deviceId,
    input.startMs,
    input.endMs,
    input.localDigest,
    input.state,
    attempts,
    input.failure,
    input.transcribedAt,
  );
  sql.exec("UPDATE transcription_job SET updated_at = ? WHERE recording_id = ?", input.nowIso, input.recordingId);
  const row = segmentRow(sql, input.recordingId, input.index);
  if (row === undefined) throw ApiError.notFound("找不到這段錄音");
  return segmentJson(input.workspaceId, input.recordingId, input.index, row);
}

/**
 * 到期清掉暫存正文，並把還開著的整場標成 EXPIRED；回傳這場是不是已經過期。
 * 整場失敗的平常維持 FAILED，只有使用者按重試（action = retry）時才會因為正文沒了而變成過期。
 */
export function expireTranscriptIfDue(sql: SqlExecutor, recordingId: string, nowIso: string, action: "expire" | "retry" = "expire"): boolean {
  const job = jobRow(sql, recordingId);
  if (job === undefined) return false;
  const expired =
    !isPrivatelyDeleted(sql, recordingId) && (jobExpired(sql, job, nowIso) || (action === "retry" && transcriptDue(sql, job, nowIso)));
  if (!expired) {
    // 已確認、整場失敗或已刪除不轉成 EXPIRED；但到期的正文仍要清掉，不能越界留存。
    sql.exec("DELETE FROM pending_transcript WHERE recording_id = ? AND expires_at <= ?", recordingId, nowIso);
    if (isPrivatelyDeleted(sql, recordingId)) {
      sql.exec("UPDATE transcription_job SET draft_context_json = NULL WHERE recording_id = ? AND draft_context_json IS NOT NULL", recordingId);
    }
    return false;
  }
  sql.exec("DELETE FROM pending_transcript WHERE recording_id = ?", recordingId);
  if (num(job, "expired") !== 1) {
    sql.exec("UPDATE transcription_job SET expired = 1, draft_context_json = NULL, updated_at = ? WHERE recording_id = ?", nowIso, recordingId);
  }
  return true;
}

/**
 * 手機按「再試一次」時，雲端只重開一次額度／草稿失敗的任務；私人刪除、已撤銷（在 DO authorize 擋）、
 * 已過期或已有草稿都不重開，重複呼叫第二次也因 job_failure 已清或 draft_id 已寫而不再動作。
 */
export interface SkipSegmentResult {
  readonly json: string;
  readonly refund: { readonly day: string; readonly reservedMs: number } | null;
  readonly discard: {
    readonly transcriptionId: string;
    readonly fileId: string;
    readonly index: number;
    readonly startMs: number;
    readonly endMs: number;
  } | null;
}

/**
 * 票 #503：使用者明確略過某一段。狀態與晚到結果的守門都在這一格裡完成：
 * 刪掉待拉回的正文與進行中的輪詢，記下 SKIPPED；還在轉的上游與未結算的預留一併交回去退還／清理。
 * 重送已略過的同一段是冪等成功；整場已結束或草稿已產出則拒絕，不能倒回去改已整理好的內容。
 */
export function skipTranscriptionSegment(
  sql: SqlExecutor,
  workspaceId: WorkspaceId,
  recordingId: RecordingId,
  index: number,
  nowIso: string,
): SkipSegmentResult {
  const job = jobRow(sql, recordingId);
  const segment = segmentRow(sql, recordingId, index);
  if (job === undefined || segment === undefined) throw ApiError.notFound("找不到這段錄音");
  if (num(segment, "state") === SegmentState.SKIPPED) {
    return { json: getTranscriptionJson(sql, workspaceId, recordingId, nowIso), refund: null, discard: null };
  }
  if (transcriptionTransition(sql, recordingId, "skip", nowIso) !== "allow") {
    throw ApiError.conflict("這場錄音的轉寫已結束，不能再略過段落");
  }
  const active = sql
    .exec("SELECT * FROM async_transcription_job WHERE recording_id = ? AND idx = ?", recordingId, index)
    .toArray()[0] as Row | undefined;
  let refund: SkipSegmentResult["refund"] = null;
  let discard: SkipSegmentResult["discard"] = null;
  if (active !== undefined) {
    const day = maybeText(active, "quota_day") ?? "";
    const reservedMs = num(active, "reserved_ms");
    if (num(active, "settled") === 0 && day.length > 0 && reservedMs > 0) refund = { day, reservedMs };
    const transcriptionId = maybeText(active, "transcription_id");
    const fileId = maybeText(active, "file_id");
    if (transcriptionId !== null && fileId !== null) {
      discard = {
        transcriptionId,
        fileId,
        index,
        startMs: num(segment, "start_ms"),
        endMs: num(segment, "end_ms"),
      };
    }
  }
  sql.exec("DELETE FROM pending_transcript WHERE recording_id = ? AND idx = ?", recordingId, index);
  sql.exec("DELETE FROM async_transcription_job WHERE recording_id = ? AND idx = ?", recordingId, index);
  sql.exec(
    "UPDATE segment SET state = ?, failure = NULL, transcribed_at = NULL WHERE recording_id = ? AND idx = ?",
    SegmentState.SKIPPED,
    recordingId,
    index,
  );
  const nextDraftAt = Math.max(Date.parse(nowIso) + initialPollDelayMs(), num(job, "next_draft_at"));
  sql.exec(
    "UPDATE transcription_job SET next_draft_at = ?, updated_at = ? WHERE recording_id = ?",
    nextDraftAt,
    nowIso,
    recordingId,
  );
  return { json: getTranscriptionJson(sql, workspaceId, recordingId, nowIso), refund, discard };
}

export function prepareDraftRetry(sql: SqlExecutor, recordingId: string, nowIso: string): boolean {
  const job = jobRow(sql, recordingId);
  if (job === undefined) return false;
  if (transcriptionTransition(sql, recordingId, "retry", nowIso) !== "allow") return false;
  if (expireTranscriptIfDue(sql, recordingId, nowIso, "retry")) return false;
  if (maybeText(job, "draft_context_json") === null) return false;
  sql.exec(
    "UPDATE transcription_job SET job_failure = 0, draft_attempts = 0, next_draft_at = 0, updated_at = ? WHERE recording_id = ?",
    nowIso,
    recordingId,
  );
  return true;
}
