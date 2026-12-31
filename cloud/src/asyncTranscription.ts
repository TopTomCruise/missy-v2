import { SummarizeFailure } from "../../contract/gen/ts/missy/v2/summarization_pb.js";
import { SegmentState, TranscriptionFailure } from "../../contract/gen/ts/missy/v2/transcription_pb.js";
import { companyInfoForDraft, MAX_COMPANY_INFO_TOTAL_ACTIVE, searchCompanyInfo } from "./companyInfo";
import { readProfile } from "./userProfile";
import type { WorkspaceContext } from "./auth";
import { DIRECTORY_OBJECT_NAME } from "./directory-do";
import type { Env } from "./env";
import { DEFAULT_LLM_TOKENS_PER_DAY, positiveInt } from "./env";
import { BrandId, DealId, RecordingId, brandIdFor, mintTraceId, type WorkspaceId } from "./ids";
import type { SqlExecutor } from "./migrations";
import type { Providers } from "./providers/index";
import type { PushClient } from "./providers/fcm";
import { sendDraftDoorbell } from "./push";
import { tryAutoEvaluateDraftInDo } from "./todoAskRoute";
import type { DraftIngest, DraftIngestResult } from "./workspace-do";
import { Ephemeral } from "./ephemeral";
import { compileDraftLines, estimateDraftTokens, type DraftSourceKind, type PlanContact } from "./draftProtocol";
import { logMeetingTiming } from "./log";
import type { PlanBrand, PlanDeal } from "./providers/llm";
import type { ContactCandidate } from "./contacts";
import { maybeNum, maybeText, num, text } from "./rows";
import { expireTranscriptIfDue, parseDraftContext, parseSegments, segmentRow, stripLineNameFromContext, transcriptionTransition } from "./asyncTranscriptionStore";
import {
  ASYNC_DRAFT_CLAIM_PREFIX,
  INITIAL_POLL_DELAY_MS,
  MAX_DRAFT_ATTEMPTS,
  MAX_SEGMENT_POLL_ATTEMPTS,
  SEGMENT_POLL_TIMEOUT_MS,
  TRANSCRIPT_TTL_MS,
  draftAttemptsExhausted,
  draftRetryDelayMs,
  pollBudgetExhausted,
  pollRetryDelayMs,
} from "./asyncTranscriptionRules";

type Row = Record<string, unknown>;

export {
  INITIAL_POLL_DELAY_MS,
  MAX_DRAFT_ATTEMPTS,
  MAX_SEGMENT_POLL_ATTEMPTS,
  SEGMENT_POLL_TIMEOUT_MS,
  TRANSCRIPT_TTL_MS,
  type AsyncDraftContext,
} from "./asyncTranscriptionRules";
export {
  claimSegmentUpload,
  completeSegmentSubmission,
  confirmTranscriptionJson,
  failSegmentClaim,
  getTranscriptionJson,
  parseDraftContext,
  parseSegments,
  pullTranscriptionJson,
  releaseSegmentClaim,
  type ClaimSegmentResult,
} from "./asyncTranscriptionStore";

const SUBMITTING_STALE_MS = 2 * 60_000;
const DRAFT_CLAIM_STALE_MS = 5 * 60_000;
const DRAFT_CLAIM_RETRY_MS = 60_000;

/** 與 alarm 共用的製稿互斥領取：mutation_claim 的單次原子寫入決定唯一贏家。 */
function acquireDraftClaim(sql: SqlExecutor, recordingId: string, nowMs: number): string | null {
  const key = `${ASYNC_DRAFT_CLAIM_PREFIX}${recordingId}`;
  const token = new Date(nowMs).toISOString();
  const staleBefore = new Date(nowMs - DRAFT_CLAIM_STALE_MS).toISOString();
  const cursor = sql.exec(
    `INSERT INTO mutation_claim (claim_key, operation, entity_id, claimed_at, result_json)
     VALUES (?, 'async_draft', ?, ?, NULL)
     ON CONFLICT (claim_key) DO UPDATE SET claimed_at = excluded.claimed_at, operation = excluded.operation, entity_id = excluded.entity_id
     WHERE mutation_claim.result_json IS NULL AND mutation_claim.claimed_at < ?`,
    key,
    recordingId,
    token,
    staleBefore,
  );
  return cursor.rowsWritten > 0 ? token : null;
}

function releaseDraftClaim(sql: SqlExecutor, recordingId: string, token: string): void {
  sql.exec(
    "DELETE FROM mutation_claim WHERE claim_key = ? AND operation = 'async_draft' AND claimed_at = ? AND result_json IS NULL",
    `${ASYNC_DRAFT_CLAIM_PREFIX}${recordingId}`,
    token,
  );
}

export interface AsyncRunDeps {
  readonly sql: SqlExecutor;
  readonly workspaceId: WorkspaceId;
  readonly env: Env;
  readonly nowMs: number;
  /** 只有手機按重試時指定單一場次；一般 alarm 不帶，處理整個 workspace。 */
  readonly onlyRecordingId?: RecordingId;
  readonly providers: Providers;
  readonly transaction: <T>(work: () => T) => T;
  readonly makeContext: (deviceId: string | null) => WorkspaceContext;
  readonly brandCandidates: (ctx: WorkspaceContext) => Promise<PlanBrand[]>;
  readonly dealCandidates: (ctx: WorkspaceContext, brandId: string | null) => Promise<PlanDeal[]>;
  readonly contactCandidates: (ctx: WorkspaceContext, brandId: string | null) => Promise<ContactCandidate[]>;
  readonly createDraft: (ctx: WorkspaceContext, input: DraftIngest) => Promise<DraftIngestResult>;
  /** 票 #487：草稿完成後的無內容門鈴；undefined 或未設定憑據時不送。 */
  readonly push?: PushClient;
  readonly ownedPushTokens?: (tokens: readonly string[]) => Promise<readonly string[]>;
  readonly releaseOwnedPushTokens?: (tokens: readonly string[]) => Promise<void>;
}

async function settleAudio(deps: AsyncRunDeps, day: string, reservedMs: number, actualMs: number | null): Promise<void> {
  if (day.length === 0 || actualMs === null) return;
  const delta = actualMs - reservedMs;
  if (delta === 0) return;
  const directory = deps.env.DIRECTORY.get(deps.env.DIRECTORY.idFromName(DIRECTORY_OBJECT_NAME));
  await directory.settle({ day, audioMsDelta: delta });
}

async function settleAudioOnce(
  deps: AsyncRunDeps,
  recordingId: string,
  index: number,
  day: string,
  reservedMs: number,
  actualMs: number | null,
): Promise<void> {
  if (day.length === 0 || actualMs === null) return;
  const delta = actualMs - reservedMs;
  if (delta === 0) return;
  const claimed = deps.transaction(() => {
    const row = deps.sql
      .exec("SELECT settled FROM async_transcription_job WHERE recording_id = ? AND idx = ?", recordingId, index)
      .toArray()[0] as Row | undefined;
    if (row === undefined || num(row, "settled") === 1) return false;
    deps.sql.exec("UPDATE async_transcription_job SET settled = 1 WHERE recording_id = ? AND idx = ?", recordingId, index);
    return true;
  });
  if (!claimed) return;
  await settleAudio(deps, day, reservedMs, actualMs);
}

async function settleTokens(deps: AsyncRunDeps, day: string, reservedTokens: number, actualTokens: number | null): Promise<void> {
  if (day.length === 0) return;
  const delta = (actualTokens ?? 0) - reservedTokens;
  if (delta === 0) return;
  const directory = deps.env.DIRECTORY.get(deps.env.DIRECTORY.idFromName(DIRECTORY_OBJECT_NAME));
  await directory.settle({ day, audioMsDelta: 0, tokensDelta: delta });
}

export function cleanupLedger(sql: SqlExecutor): {
  track(resource: "transcription" | "file", externalId: string): Promise<void>;
  clear(resource: "transcription" | "file", externalId: string): Promise<void>;
} {
  return {
    async track(resource, externalId) {
      sql.exec(
        "INSERT OR IGNORE INTO pending_cleanup (resource, external_id, created_at, attempts) VALUES (?, ?, ?, 0)",
        resource,
        externalId,
        new Date().toISOString(),
      );
    },
    async clear(resource, externalId) {
      sql.exec("DELETE FROM pending_cleanup WHERE resource = ? AND external_id = ?", resource, externalId);
    },
  };
}

/**
 * DO alarm 的背景工作：輪詢非同步轉錄、取回後立刻刪上游、全部完成後產生草稿、清理過期暫存。
 * 每一步都從 SQLite 現況推導，重跑或中途中斷都收斂到同一個結果。
 */
export async function runAsyncTranscription(deps: AsyncRunDeps): Promise<void> {
  const { sql, nowMs } = deps;
  const nowIso = new Date(nowMs).toISOString();
  const ledger = cleanupLedger(sql);

  const only = deps.onlyRecordingId ?? null;
  // 1. 提交中途死掉的佔位（超過 2 分鐘）收成失敗，讓手機可重送。
  const staleBefore = new Date(nowMs - SUBMITTING_STALE_MS).toISOString();
  const stale = (only === null
    ? sql.exec("SELECT * FROM async_transcription_job WHERE state = 'submitting' AND created_at <= ?", staleBefore)
    : sql.exec("SELECT * FROM async_transcription_job WHERE state = 'submitting' AND created_at <= ? AND recording_id = ?", staleBefore, only)
  ).toArray() as Row[];
  for (const row of stale) {
    const recordingId = text(row, "recording_id");
    const index = num(row, "idx");
    if (transcriptionTransition(sql, recordingId, "alarm") !== "allow") {
      deps.transaction(() => sql.exec("DELETE FROM async_transcription_job WHERE recording_id = ? AND idx = ?", recordingId, index));
      continue;
    }
    deps.transaction(() => {
      sql.exec("DELETE FROM async_transcription_job WHERE recording_id = ? AND idx = ?", recordingId, index);
      const existing = segmentRow(sql, recordingId, index);
      if (existing !== undefined && num(existing, "state") === SegmentState.UPLOADED) {
        sql.exec(
          "UPDATE segment SET state = ?, failure = ?, attempts = attempts + 1 WHERE recording_id = ? AND idx = ?",
          SegmentState.FAILED,
          TranscriptionFailure.UPSTREAM_UNAVAILABLE,
          recordingId,
          index,
        );
      }
    });
  }

  // 2. 輪詢已提交的 Soniox 轉寫。
  const active = (only === null
    ? sql.exec("SELECT * FROM async_transcription_job WHERE state = 'active' AND next_poll_at <= ? ORDER BY created_at, recording_id, idx", nowMs)
    : sql.exec("SELECT * FROM async_transcription_job WHERE state = 'active' AND next_poll_at <= ? AND recording_id = ? ORDER BY created_at, recording_id, idx", nowMs, only)
  ).toArray() as Row[];
  for (const row of active) {
    const recordingId = text(row, "recording_id") as RecordingId;
    const index = num(row, "idx");
    if (transcriptionTransition(sql, recordingId, "alarm") !== "allow") {
      deps.transaction(() => sql.exec("DELETE FROM async_transcription_job WHERE recording_id = ? AND idx = ?", recordingId, index));
      continue;
    }
    const transcriptionId = maybeText(row, "transcription_id");
    const fileId = maybeText(row, "file_id");
    if (transcriptionId === null || fileId === null) {
      deps.transaction(() => {
        sql.exec("DELETE FROM async_transcription_job WHERE recording_id = ? AND idx = ?", recordingId, index);
        sql.exec(
          "UPDATE segment SET state = ?, failure = ?, attempts = attempts + 1 WHERE recording_id = ? AND idx = ?",
          SegmentState.FAILED,
          TranscriptionFailure.UPSTREAM_UNAVAILABLE,
          recordingId,
          index,
        );
      });
      continue;
    }
    const segment = segmentRow(sql, recordingId, index);
    if (segment === undefined || num(segment, "state") === SegmentState.SKIPPED) {
      deps.transaction(() => sql.exec("DELETE FROM async_transcription_job WHERE recording_id = ? AND idx = ?", recordingId, index));
      continue;
    }
    const polled = await deps.providers.stt.poll({
      workspaceId: deps.workspaceId,
      traceId: mintTraceId(),
      transcriptionId,
      fileId,
      index,
      startMs: num(segment, "start_ms"),
      endMs: num(segment, "end_ms"),
      cleanup: ledger,
    });
    const pollsMade = num(row, "polls") + 1;
    const afterPoll = segmentRow(sql, recordingId, index);
    if (afterPoll === undefined || num(afterPoll, "state") === SegmentState.SKIPPED) {
      deps.transaction(() => sql.exec("DELETE FROM async_transcription_job WHERE recording_id = ? AND idx = ?", recordingId, index));
      continue;
    }
    if (transcriptionTransition(sql, recordingId, "alarm") !== "allow") {
      if (polled.kind !== "completed") {
        await deps.providers.stt.discard({
          workspaceId: deps.workspaceId,
          traceId: mintTraceId(),
          transcriptionId,
          fileId,
          index,
          startMs: num(segment, "start_ms"),
          endMs: num(segment, "end_ms"),
          cleanup: ledger,
        });
      }
      deps.transaction(() => {
        sql.exec("DELETE FROM async_transcription_job WHERE recording_id = ? AND idx = ?", recordingId, index);
      });
      continue;
    }
    if (polled.kind === "pending") {
      const createdAt = text(row, "created_at");
      const timedOut = Number.isFinite(Date.parse(createdAt)) && nowMs - Date.parse(createdAt) > SEGMENT_POLL_TIMEOUT_MS;
      if (timedOut || pollBudgetExhausted(pollsMade)) {
        await deps.providers.stt.discard({
          workspaceId: deps.workspaceId,
          traceId: mintTraceId(),
          transcriptionId,
          fileId,
          index,
          startMs: num(segment, "start_ms"),
          endMs: num(segment, "end_ms"),
          cleanup: ledger,
        });
        await settleAudioOnce(deps, recordingId, index, text(row, "quota_day"), num(row, "reserved_ms"), null);
        if (transcriptionTransition(sql, recordingId, "alarm") !== "allow" || num(segmentRow(sql, recordingId, index) ?? {}, "state") === SegmentState.SKIPPED) {
          deps.transaction(() => sql.exec("DELETE FROM async_transcription_job WHERE recording_id = ? AND idx = ?", recordingId, index));
          continue;
        }
        deps.transaction(() => {
          sql.exec("DELETE FROM async_transcription_job WHERE recording_id = ? AND idx = ?", recordingId, index);
          sql.exec(
            "UPDATE segment SET state = ?, failure = ?, attempts = attempts + 1 WHERE recording_id = ? AND idx = ?",
            SegmentState.FAILED,
            TranscriptionFailure.UPSTREAM_UNAVAILABLE,
            recordingId,
            index,
          );
        });
      } else {
        deps.transaction(() => {
          sql.exec(
            "UPDATE async_transcription_job SET polls = ?, next_poll_at = ?, updated_at = ? WHERE recording_id = ? AND idx = ?",
            pollsMade,
            nowMs + pollRetryDelayMs(pollsMade),
            nowIso,
            recordingId,
            index,
          );
        });
      }
      continue;
    }
    if (polled.kind === "failed" && polled.retryable && !pollBudgetExhausted(pollsMade)) {
      deps.transaction(() => {
        sql.exec(
          "UPDATE async_transcription_job SET polls = ?, poll_attempts = poll_attempts + 1, next_poll_at = ?, updated_at = ? WHERE recording_id = ? AND idx = ?",
          pollsMade,
          nowMs + pollRetryDelayMs(pollsMade),
          nowIso,
          recordingId,
          index,
        );
      });
      continue;
    }
    if (polled.kind === "completed") {
      const body = polled.text.use((value) => value);
      const rawParts = polled.segments.use((value) => value);
      const parts = rawParts.length > 0 || body.length === 0
        ? rawParts
        : [{ speakerLabel: "講者 1", startMs: num(segment, "start_ms"), endMs: num(segment, "end_ms"), text: body }];
      // 量測用：輪詢等待結束才取時間；到期與重試仍用同一次 alarm 的 nowMs／nowIso。
      const transcribedAtIso = new Date().toISOString();
      const expiresAt = new Date(nowMs + TRANSCRIPT_TTL_MS).toISOString();
      deps.transaction(() => {
        sql.exec(
          `INSERT INTO pending_transcript (recording_id, idx, text, segments_json, created_at, expires_at)
           VALUES (?, ?, ?, ?, ?, ?)
           ON CONFLICT (recording_id, idx) DO UPDATE SET
             text = excluded.text, segments_json = excluded.segments_json, created_at = excluded.created_at, expires_at = excluded.expires_at`,
          recordingId,
          index,
          body,
          JSON.stringify(parts),
          nowIso,
          expiresAt,
        );
        sql.exec(
          "UPDATE segment SET state = ?, failure = NULL, transcribed_at = ? WHERE recording_id = ? AND idx = ?",
          SegmentState.TRANSCRIBED,
          transcribedAtIso,
          recordingId,
          index,
        );
        sql.exec(
          "UPDATE transcription_job SET updated_at = ?, expires_at = COALESCE(expires_at, ?) WHERE recording_id = ?",
          nowIso,
          expiresAt,
          recordingId,
        );
      });
      await settleAudioOnce(deps, recordingId, index, text(row, "quota_day"), num(row, "reserved_ms"), polled.audioMs);
      deps.transaction(() => sql.exec("DELETE FROM async_transcription_job WHERE recording_id = ? AND idx = ?", recordingId, index));
      continue;
    }
    // 非暫時失敗或重試次數用完：清理上游並標成失敗，不再無限退避。
    const cleanupReport =
      polled.kind === "failed" && !polled.retryable
        ? polled.cleanup
        : await deps.providers.stt.discard({
            workspaceId: deps.workspaceId,
            traceId: mintTraceId(),
            transcriptionId,
            fileId,
            index,
            startMs: num(segment, "start_ms"),
            endMs: num(segment, "end_ms"),
            cleanup: ledger,
          });
    const failure = polled.kind === "failed" ? polled.failure : TranscriptionFailure.UPSTREAM_UNAVAILABLE;
    const audioMs = polled.kind === "failed" ? polled.audioMs : null;
    await settleAudioOnce(deps, recordingId, index, text(row, "quota_day"), num(row, "reserved_ms"), audioMs);
    if (transcriptionTransition(sql, recordingId, "alarm") !== "allow" || num(segmentRow(sql, recordingId, index) ?? {}, "state") === SegmentState.SKIPPED) {
      deps.transaction(() => sql.exec("DELETE FROM async_transcription_job WHERE recording_id = ? AND idx = ?", recordingId, index));
      continue;
    }
    deps.transaction(() => {
      sql.exec("DELETE FROM async_transcription_job WHERE recording_id = ? AND idx = ?", recordingId, index);
      sql.exec(
        "UPDATE segment SET state = ?, failure = ?, attempts = attempts + 1, transcribed_at = NULL WHERE recording_id = ? AND idx = ?",
        SegmentState.FAILED,
        failure,
        recordingId,
        index,
      );
      sql.exec("UPDATE transcription_job SET updated_at = ? WHERE recording_id = ?", nowIso, recordingId);
    });
  }

  // 3. 全部段落完成後自動在雲端產生草稿（有上限重試）。
  const candidates = (only === null
    ? sql.exec(
        `SELECT * FROM transcription_job
          WHERE (draft_id IS NULL OR draft_id = '') AND expired = 0 AND job_failure = 0 AND next_draft_at <= ?
            AND draft_context_json IS NOT NULL
            AND NOT EXISTS (SELECT 1 FROM private_deletion pd WHERE pd.recording_id = transcription_job.recording_id AND pd.deleted_at IS NOT NULL AND pd.revoked_at IS NULL)
            AND EXISTS (SELECT 1 FROM segment s WHERE s.recording_id = transcription_job.recording_id)`,
        nowMs,
      )
    : sql.exec(
        `SELECT * FROM transcription_job
          WHERE (draft_id IS NULL OR draft_id = '') AND expired = 0 AND job_failure = 0 AND next_draft_at <= ?
            AND draft_context_json IS NOT NULL AND recording_id = ?
            AND NOT EXISTS (SELECT 1 FROM private_deletion pd WHERE pd.recording_id = transcription_job.recording_id AND pd.deleted_at IS NOT NULL AND pd.revoked_at IS NULL)
            AND EXISTS (SELECT 1 FROM segment s WHERE s.recording_id = transcription_job.recording_id)`,
        nowMs,
        only,
      )
  ).toArray() as Row[];
  for (const job of candidates) {
    const recordingId = text(job, "recording_id") as RecordingId;
    if (expireTranscriptIfDue(sql, recordingId, new Date().toISOString())) continue;
    if (transcriptionTransition(sql, recordingId, "alarm") !== "allow") continue;
    const segments = sql.exec("SELECT * FROM segment WHERE recording_id = ? ORDER BY idx", recordingId).toArray() as Row[];
    const expectedCount = num(job, "expected_segment_count");
    if (expectedCount > 0) {
      const present = new Set(segments.map((segment) => num(segment, "idx")));
      let complete = segments.length >= expectedCount;
      for (let index = 0; index < expectedCount && complete; index += 1) {
        if (!present.has(index)) complete = false;
      }
      if (!complete) continue;
    }
    if (segments.some((segment) => num(segment, "state") === SegmentState.UPLOADED || num(segment, "state") === SegmentState.FAILED)) continue;
    if (!segments.every((segment) => num(segment, "state") === SegmentState.TRANSCRIBED || num(segment, "state") === SegmentState.SKIPPED)) continue;
    const transcriptRows = sql
      .exec("SELECT * FROM pending_transcript WHERE recording_id = ? ORDER BY idx", recordingId)
      .toArray() as Row[];
    const transcriptParts: { speakerLabel: string; startMs: number; endMs: number; text: string }[] = [];
    for (const row of transcriptRows) {
      for (const part of parseSegments(text(row, "segments_json"))) {
        if (part.text.trim().length > 0) transcriptParts.push(part);
      }
    }
    if (transcriptParts.length === 0) {
      deps.transaction(() => {
        sql.exec(
          "UPDATE transcription_job SET job_failure = ?, draft_context_json = ?, updated_at = ? WHERE recording_id = ?",
          TranscriptionFailure.EMPTY_TRANSCRIPT,
          stripLineNameFromContext(maybeText(job, "draft_context_json")),
          nowIso,
          recordingId,
        );
      });
      continue;
    }
    const claimToken = acquireDraftClaim(sql, recordingId, nowMs);
    if (claimToken === null) {
      deps.transaction(() => {
        sql.exec("UPDATE transcription_job SET next_draft_at = ?, updated_at = ? WHERE recording_id = ?", nowMs + DRAFT_CLAIM_RETRY_MS, nowIso, recordingId);
      });
      continue;
    }
    try {
    const context = parseDraftContext(maybeText(job, "draft_context_json")) ?? {
      brandId: brandIdFor(recordingId),
      dealId: "",
      startedAt: new Date(nowMs).toISOString(),
      timezone: "Asia/Taipei",
      durationMs: Math.max(0, ...segments.map((segment) => num(segment, "end_ms"))),
      segmentCount: segments.length,
      source: "unspecified" as DraftSourceKind,
    };
    const lines = compileDraftLines(transcriptParts);
    const startedAt = new Date(context.startedAt);
    const brandIdParsed = BrandId.parse(context.brandId);
    const brandId = brandIdParsed ?? brandIdFor(recordingId);
    const dealIdParsed = context.dealId.length === 0 ? null : DealId.parse(context.dealId);
    const deviceId = maybeText(job, "device_id") ?? "device_unknown";
    const ctx = deps.makeContext(deviceId);
    let brands: PlanBrand[] = [];
    let deals: PlanDeal[] = [];
    let contacts: PlanContact[] = [];
    try {
      brands = await deps.brandCandidates(ctx);
      deals = await deps.dealCandidates(ctx, brandIdParsed === null ? null : context.brandId);
      contacts = await deps.contactCandidates(ctx, brandIdParsed === null ? null : context.brandId);
    } catch {
      brands = [];
      deals = [];
      contacts = [];
    }
    if (transcriptionTransition(sql, recordingId, "alarm") !== "allow") continue;
    const counterpartLineName = context.source === "line_call" ? context.counterpartLineName : undefined;
    const profile = readProfile(sql);
    const companyInfo = companyInfoForDraft(searchCompanyInfo(sql, { limit: MAX_COMPANY_INFO_TOTAL_ACTIVE }), lines.map((line) => line.text).join("\n"));
    const reservedTokens = estimateDraftTokens(
      lines,
      { startedAt, timezone: context.timezone },
      deals,
      brands,
      context.source,
      [],
      contacts,
      profile,
      counterpartLineName,
      companyInfo,
    );
    const directory = deps.env.DIRECTORY.get(deps.env.DIRECTORY.idFromName(DIRECTORY_OBJECT_NAME));
    const spent = await directory.spend({
      audioMs: 0,
      tokens: reservedTokens,
      audioLimitMs: 240 * 60_000,
      tokenLimit: positiveInt(deps.env.LLM_TOKENS_PER_DAY, DEFAULT_LLM_TOKENS_PER_DAY),
      nowMs,
    });
    if (!spent.ok) {
      if (transcriptionTransition(sql, recordingId, "alarm") === "allow") {
        deps.transaction(() => {
          sql.exec(
            "UPDATE transcription_job SET job_failure = ?, draft_context_json = ?, updated_at = ? WHERE recording_id = ?",
            TranscriptionFailure.DRAFT_UNAVAILABLE,
            stripLineNameFromContext(maybeText(job, "draft_context_json")),
            nowIso,
            recordingId,
          );
        });
      } else {
        expireTranscriptIfDue(sql, recordingId, new Date().toISOString());
      }
      continue;
    }
    // 等待配額 RPC 期間可能已跨過期限或進入終態：已預留但未送模型的額度恰好釋放一次，清暫存且不再送出。
    if (expireTranscriptIfDue(sql, recordingId, new Date().toISOString())) {
      await settleTokens(deps, spent.day, reservedTokens, 0);
      continue;
    }
    if (transcriptionTransition(sql, recordingId, "alarm") !== "allow") {
      await settleTokens(deps, spent.day, reservedTokens, 0);
      continue;
    }
    const pipelineTraceId = mintTraceId();
    const draftAttempt = num(job, "draft_attempts") + 1;
    const transcribedTimes = segments.flatMap((segment) => {
      const at = maybeText(segment, "transcribed_at");
      if (at === null) return [];
      const ms = Date.parse(at);
      return Number.isFinite(ms) ? [ms] : [];
    });
    const transcribedAtMs = transcribedTimes.length === 0 ? null : Math.max(...transcribedTimes);
    const draftStartMs = Date.now();
    let drafted;
    try {
      drafted = await deps.providers.llm.draft({
        workspaceId: deps.workspaceId,
        traceId: pipelineTraceId,
        brandId,
        source: context.source,
        transcript: Ephemeral.seal(lines),
        startedAt,
        timezone: context.timezone,
        brands,
        deals,
        contacts,
        profile,
        companyInfo,
        ...(counterpartLineName === undefined ? {} : { counterpartLineName }),
      });
    } catch {
      drafted = { ok: false as const, failure: SummarizeFailure.UPSTREAM_UNAVAILABLE };
    }
    const draftModelEndMs = Date.now();
    const actualTokens = drafted.ok ? drafted.usage?.totalTokens ?? null : drafted.usage?.totalTokens ?? null;
    await settleTokens(deps, spent.day, reservedTokens, actualTokens);
    if (expireTranscriptIfDue(sql, recordingId, new Date().toISOString())) continue;
    if (transcriptionTransition(sql, recordingId, "alarm") !== "allow") continue;
    if (!drafted.ok) {
      const attempts = num(job, "draft_attempts") + 1;
      deps.transaction(() => {
        if (draftAttemptsExhausted(attempts)) {
          sql.exec(
            "UPDATE transcription_job SET draft_attempts = ?, job_failure = ?, draft_context_json = ?, updated_at = ? WHERE recording_id = ?",
            attempts,
            TranscriptionFailure.DRAFT_UNAVAILABLE,
            stripLineNameFromContext(maybeText(job, "draft_context_json")),
            nowIso,
            recordingId,
          );
        } else {
          sql.exec(
            "UPDATE transcription_job SET draft_attempts = ?, next_draft_at = ?, updated_at = ? WHERE recording_id = ?",
            attempts,
            nowMs + draftRetryDelayMs(attempts),
            nowIso,
            recordingId,
          );
        }
      });
      continue;
    }
    const missingRanges = segments
      .filter((segment) => num(segment, "state") === SegmentState.SKIPPED || !transcriptRows.some((row) => num(row, "idx") === num(segment, "idx")))
      .map((segment) => ({ startMs: num(segment, "start_ms"), endMs: num(segment, "end_ms") }));
    const durationMs = context.durationMs > 0 ? context.durationMs : Math.max(0, ...segments.map((segment) => num(segment, "end_ms")));
    const segmentCount = context.segmentCount > 0 ? context.segmentCount : segments.length;
    if (transcriptionTransition(sql, recordingId, "alarm") !== "allow") continue;
    try {
      const draftWriteStartMs = Date.now();
      const result = await deps.createDraft(ctx, {
        recordingId,
        requestedBrandId: brandIdParsed,
        requestedDealId: dealIdParsed,
        fallbackBrandId: brandIdFor(recordingId),
        deviceId,
        plan: drafted.value,
        startedAt: context.startedAt,
        durationMs,
        segmentCount,
        missingRanges,
        completedAt: nowIso,
      });
      const draftReadyMs = Date.now();
      const audioUploadedAtMs = num(job, "audio_uploaded_at_ms");
      logMeetingTiming({
        evt: "meeting_timing",
        traceId: pipelineTraceId,
        workspaceId: deps.workspaceId,
        outcome: "ok",
        draftAttempt,
        audioUploadedToTranscribedMs:
          audioUploadedAtMs > 0 && transcribedAtMs !== null ? Math.max(0, transcribedAtMs - audioUploadedAtMs) : null,
        transcribedToDraftStartMs: transcribedAtMs === null ? null : Math.max(0, draftStartMs - transcribedAtMs),
        draftModelMs: Math.max(0, draftModelEndMs - draftStartMs),
        draftWriteMs: Math.max(0, draftReadyMs - draftWriteStartMs),
        audioUploadedToDraftReadyMs: audioUploadedAtMs > 0 ? Math.max(0, draftReadyMs - audioUploadedAtMs) : null,
      });
      const draftId = (JSON.parse(result.draftJson) as { draftId?: unknown }).draftId;
      if (expireTranscriptIfDue(sql, recordingId, new Date().toISOString())) continue;
      if (transcriptionTransition(sql, recordingId, "alarm") !== "allow") continue;
      // 票 #543：判斷要在工作掛上 draft_id 之前跑完，手機一看到草稿就拿得到那件待辦。
      if (typeof draftId === "string" && draftId !== "") {
        const askQuota = {
          spend: async (tokens: number, atMs: number) => {
            const s = await directory.spend({ audioMs: 0, tokens, audioLimitMs: 240 * 60_000, tokenLimit: positiveInt(deps.env.LLM_TOKENS_PER_DAY, DEFAULT_LLM_TOKENS_PER_DAY), nowMs: atMs });
            return s.ok ? s.day : null;
          },
          settle: (day: string, reserved: number, actual: number | null) => settleTokens(deps, day, reserved, actual),
        };
        await tryAutoEvaluateDraftInDo({ sql, workspaceId: deps.workspaceId, draftId, llm: deps.providers.llm, nowMs: Date.now(), transaction: deps.transaction, quota: askQuota });
      }
      if (transcriptionTransition(sql, recordingId, "alarm") !== "allow") continue;
      deps.transaction(() => {
        sql.exec(
          "UPDATE transcription_job SET draft_id = ?, draft_context_json = NULL, next_draft_at = 0, updated_at = ? WHERE recording_id = ?",
          typeof draftId === "string" ? draftId : "",
          nowIso,
          recordingId,
        );
      });
      const pushDue = deps.transaction(() => {
        const row = sql.exec("SELECT push_sent_at FROM transcription_job WHERE recording_id = ?", recordingId).toArray()[0] as Row | undefined;
        if (row === undefined || maybeText(row, "push_sent_at") !== null) return false;
        sql.exec("UPDATE transcription_job SET push_sent_at = ? WHERE recording_id = ?", nowIso, recordingId);
        return true;
      });
      if (pushDue) {
        await sendDraftDoorbell({
          sql,
          workspaceId: deps.workspaceId,
          traceId: mintTraceId(),
          recordingId,
          ...(deps.push === undefined ? {} : { push: deps.push }),
          ...(deps.ownedPushTokens === undefined ? {} : { ownedTokens: deps.ownedPushTokens }),
          ...(deps.releaseOwnedPushTokens === undefined ? {} : { releaseOwnedTokens: deps.releaseOwnedPushTokens }),
        });
      }
    } catch {
      // 私人刪除或寫入衝突：不再重試，留下明確失敗狀態；已是終態則不再改狀態。
      if (transcriptionTransition(sql, recordingId, "alarm") === "allow") {
        deps.transaction(() => {
          sql.exec(
            "UPDATE transcription_job SET job_failure = ?, draft_context_json = ?, updated_at = ? WHERE recording_id = ?",
            TranscriptionFailure.DRAFT_UNAVAILABLE,
            stripLineNameFromContext(maybeText(job, "draft_context_json")),
            nowIso,
            recordingId,
          );
        });
      }
    }
    } finally {
      releaseDraftClaim(sql, recordingId, claimToken);
    }
  }

  // 4. 未拉回的暫存逐字稿到期清除正文，任務標成 EXPIRED（用清理當下時間，不用工作開始時間）。
  const cleanupIso = new Date().toISOString();
  const expired = (only === null
    ? sql.exec("SELECT DISTINCT recording_id FROM pending_transcript WHERE expires_at <= ?", cleanupIso)
    : sql.exec("SELECT DISTINCT recording_id FROM pending_transcript WHERE expires_at <= ? AND recording_id = ?", cleanupIso, only)
  ).toArray() as Row[];
  for (const row of expired) {
    const recordingId = text(row, "recording_id");
    deps.transaction(() => {
      expireTranscriptIfDue(sql, recordingId, cleanupIso);
    });
  }
}

/** 下一次非同步工作需要 alarm 的時間（epoch ms）；沒有就 null。 */
export function nextAsyncAlarmMs(sql: SqlExecutor, nowMs: number): number | null {
  let earliest: number | null = null;
  const consider = (value: number | null): void => {
    if (value === null || !Number.isFinite(value)) return;
    earliest = earliest === null ? value : Math.min(earliest, value);
  };
  const active = sql.exec("SELECT MIN(next_poll_at) AS next FROM async_transcription_job WHERE state = 'active'").one() as Row;
  const nextPoll = maybeNum(active, "next");
  if (nextPoll !== null) consider(Math.max(nowMs, nextPoll));
  const stale = sql
    .exec("SELECT MIN(created_at) AS created FROM async_transcription_job WHERE state = 'submitting'")
    .one() as Row;
  const staleAt = maybeText(stale, "created");
  if (staleAt !== null) {
    const ms = Date.parse(staleAt);
    if (Number.isFinite(ms)) consider(Math.max(nowMs, ms + SUBMITTING_STALE_MS));
  }
  const drafts = sql
    .exec(
      `SELECT MIN(next_draft_at) AS next FROM transcription_job
        WHERE (draft_id IS NULL OR draft_id = '') AND expired = 0 AND job_failure = 0
          AND draft_context_json IS NOT NULL
          AND NOT EXISTS (SELECT 1 FROM private_deletion pd WHERE pd.recording_id = transcription_job.recording_id AND pd.deleted_at IS NOT NULL AND pd.revoked_at IS NULL)
          AND EXISTS (SELECT 1 FROM segment s WHERE s.recording_id = transcription_job.recording_id)
          AND NOT EXISTS (SELECT 1 FROM segment s WHERE s.recording_id = transcription_job.recording_id AND s.state IN (?, ?))
          AND NOT EXISTS (SELECT 1 FROM async_transcription_job a WHERE a.recording_id = transcription_job.recording_id)
          AND (transcription_job.expected_segment_count = 0 OR
               (SELECT COUNT(*) FROM segment s2 WHERE s2.recording_id = transcription_job.recording_id
                  AND s2.idx >= 0 AND s2.idx < transcription_job.expected_segment_count) = transcription_job.expected_segment_count)`,
      SegmentState.UPLOADED,
      SegmentState.FAILED,
    )
    .one() as Row;
  const nextDraft = maybeNum(drafts, "next");
  if (nextDraft !== null) consider(Math.max(nowMs, nextDraft));
  const expiring = sql.exec("SELECT MIN(expires_at) AS expires FROM pending_transcript").one() as Row;
  const expires = maybeText(expiring, "expires");
  if (expires !== null) {
    const ms = Date.parse(expires);
    if (Number.isFinite(ms)) consider(Math.max(nowMs, ms));
  }
  return earliest;
}

export function hasPendingAsyncWork(sql: SqlExecutor): boolean {
  const active = sql.exec("SELECT COUNT(*) AS count FROM async_transcription_job").one() as Row;
  const pending = sql.exec("SELECT COUNT(*) AS count FROM pending_transcript").one() as Row;
  return num(active, "count") > 0 || num(pending, "count") > 0;
}
