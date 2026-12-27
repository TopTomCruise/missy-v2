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
    if (brandId.length === 0 || startedAt.length === 0 || timezone.length === 0) return null;
    if (!Number.isFinite(Date.parse(startedAt))) return null;
    return { brandId, dealId, startedAt, timezone, durationMs, segmentCount, source };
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

function transcriptionGuardSnapshot(sql: SqlExecutor, recordingId: string): AsyncJobGuardInput {
  const job = jobRow(sql, recordingId);
  const deleted = isPrivatelyDeleted(sql, recordingId);
  if (job === undefined) {
    return { expired: false, jobFailure: 0, segmentStates: [], draftId: "", confirmed: false, deleted };
  }
  const segments = sql.exec("SELECT state FROM segment WHERE recording_id = ?", recordingId).toArray() as Row[];
  return {
    expired: num(job, "expired") === 1,
    jobFailure: num(job, "job_failure"),
    segmentStates: segments.map((segment) => num(segment, "state")),
    draftId: maybeText(job, "draft_id") ?? "",
    confirmed: maybeText(job, "confirmed_at") !== null,
    deleted,
  };
}

/** 所有轉錄入口共用的狀態轉換守門；實際決策在 asyncTranscriptionRules。 */
export function transcriptionTransition(sql: SqlExecutor, recordingId: string, action: AsyncJobAction): AsyncJobDecision {
  return transcriptionActionDecision(transcriptionGuardSnapshot(sql, recordingId), action);
}

function jobState(sql: SqlExecutor, recordingId: string, row: Row, segments: readonly Row[]): JobState {
  const name = transcriptionJobState({
    expired: num(row, "expired") === 1,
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

export function getTranscriptionJson(sql: SqlExecutor, workspaceId: WorkspaceId, recordingIdRaw: string): string {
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
        state: jobState(sql, recording, job, rows),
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

export function pullTranscriptionJson(sql: SqlExecutor, workspaceId: WorkspaceId, recordingIdRaw: string): string {
  const recording = RecordingId.parse(recordingIdRaw);
  if (!recording) throw ApiError.badRequest("recording_id 格式不正確");
  const job = jobRow(sql, recording);
  if (job === undefined) throw ApiError.notFound("這場錄音還沒有任何轉寫紀錄");
  const segments = sql.exec("SELECT * FROM segment WHERE recording_id = ? ORDER BY idx", recording).toArray() as Row[];
  const transcriptRows = sql.exec("SELECT * FROM pending_transcript WHERE recording_id = ? ORDER BY idx", recording).toArray() as Row[];
  const expiresAt = maybeText(job, "expires_at");
  const state = jobState(sql, recording, job, segments);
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
  const decision = transcriptionTransition(sql, recording, "confirm");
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
  const replay = segmentReplayDecision({
    existing: existing !== undefined,
    existingDigest: existing === undefined ? "" : text(existing, "local_digest"),
    existingState: existing === undefined ? 0 : num(existing, "state"),
    incomingDigest: input.localDigest,
  });
  if (existing !== undefined && replay === "existing") {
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
  if (existing !== undefined && replay === "conflict") {
    throw ApiError.conflict("這一段已經有不同內容，請用原本的音檔重送");
  }
  if (transcriptionTransition(sql, input.recordingId, "resend") !== "allow") {
    throw ApiError.conflict("這場錄音的轉寫已結束，不能再上傳或重送");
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
  sql.exec(
    "UPDATE transcription_job SET device_id = COALESCE(?, device_id), draft_context_json = ?, expected_segment_count = CASE WHEN ? > 0 THEN MAX(expected_segment_count, ?) ELSE expected_segment_count END, updated_at = ? WHERE recording_id = ?",
    input.deviceId,
    input.draftContextJson,
    expectedCount,
    expectedCount,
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

export function releaseSegmentClaim(sql: SqlExecutor, recordingId: string, index: number): void {
  if (transcriptionTransition(sql, recordingId, "resend") !== "allow") return;
  sql.exec("DELETE FROM async_transcription_job WHERE recording_id = ? AND idx = ? AND state = 'submitting'", recordingId, index);
  sql.exec("DELETE FROM segment WHERE recording_id = ? AND idx = ? AND state = ?", recordingId, index, SegmentState.UPLOADED);
  const left = sql.exec("SELECT COUNT(*) AS count FROM segment WHERE recording_id = ?", recordingId).one() as Row;
  if (num(left, "count") === 0) sql.exec("DELETE FROM transcription_job WHERE recording_id = ?", recordingId);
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
): string {
  if (transcriptionTransition(sql, input.recordingId, "resend") !== "allow") {
    const existing = segmentRow(sql, input.recordingId, input.index);
    if (existing !== undefined) return segmentJson(input.workspaceId, input.recordingId, input.index, existing);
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
  return segmentJson(input.workspaceId, input.recordingId, input.index, row);
}

export function failSegmentClaim(
  sql: SqlExecutor,
  workspaceId: WorkspaceId,
  recordingId: RecordingId,
  index: number,
  failure: TranscriptionFailure,
  nowIso: string,
): string {
  if (transcriptionTransition(sql, recordingId, "resend") !== "allow") {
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
  if (transcriptionTransition(sql, input.recordingId, "resend") !== "allow") {
    const existing = segmentRow(sql, input.recordingId, input.index);
    if (existing !== undefined) return segmentJson(input.workspaceId, input.recordingId, input.index, existing);
    throw ApiError.conflict("這場錄音的轉寫已結束，不能再上傳或重送");
  }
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
 * 手機按「再試一次」時，雲端只重開一次額度／草稿失敗的任務；私人刪除、已撤銷（在 DO authorize 擋）、
 * 已過期或已有草稿都不重開，重複呼叫第二次也因 job_failure 已清或 draft_id 已寫而不再動作。
 */
export function expireTranscriptIfDue(sql: SqlExecutor, recordingId: string, nowIso: string, action: "expire" | "retry" = "expire"): boolean {
  const decision = transcriptionTransition(sql, recordingId, action);
  const job = jobRow(sql, recordingId);
  if (job === undefined) return false;
  if (decision !== "allow") {
    // 終態不轉成 EXPIRED；但已到期的暫存正文仍要清掉，不能讓正文越界留存。
    sql.exec("DELETE FROM pending_transcript WHERE recording_id = ? AND expires_at <= ?", recordingId, nowIso);
    return false;
  }
  const jobExpires = maybeText(job, "expires_at");
  const jobDue = num(job, "expired") === 1 || (jobExpires !== null && jobExpires <= nowIso);
  if (jobDue) {
    sql.exec("DELETE FROM pending_transcript WHERE recording_id = ?", recordingId);
    sql.exec("UPDATE transcription_job SET expired = 1, updated_at = ? WHERE recording_id = ?", nowIso, recordingId);
    return true;
  }
  const pendingDue = sql
    .exec("SELECT 1 AS due FROM pending_transcript WHERE recording_id = ? AND expires_at <= ? LIMIT 1", recordingId, nowIso)
    .toArray();
  if (pendingDue.length === 0) return false;
  sql.exec("DELETE FROM pending_transcript WHERE recording_id = ? AND expires_at <= ?", recordingId, nowIso);
  const left = sql.exec("SELECT COUNT(*) AS count FROM pending_transcript WHERE recording_id = ?", recordingId).one() as Row;
  if (num(left, "count") === 0) {
    sql.exec("UPDATE transcription_job SET expired = 1, updated_at = ? WHERE recording_id = ?", nowIso, recordingId);
  }
  return true;
}

export function prepareDraftRetry(sql: SqlExecutor, recordingId: string, nowIso: string): boolean {
  const job = jobRow(sql, recordingId);
  if (job === undefined) return false;
  if (transcriptionTransition(sql, recordingId, "retry") !== "allow") return false;
  if (expireTranscriptIfDue(sql, recordingId, nowIso, "retry")) return false;
  if (num(job, "expired") === 1) return false;
  if ((maybeText(job, "draft_id") ?? "").length > 0) return false;
  if (num(job, "job_failure") !== TranscriptionFailure.DRAFT_UNAVAILABLE) return false;
  if (maybeText(job, "draft_context_json") === null) return false;
  sql.exec(
    "UPDATE transcription_job SET job_failure = 0, draft_attempts = 0, next_draft_at = 0, updated_at = ? WHERE recording_id = ?",
    nowIso,
    recordingId,
  );
  return true;
}
