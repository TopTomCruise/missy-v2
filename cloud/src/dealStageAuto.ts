// 票 #509：會後草稿明確講到的階段直接記到商機；成交／未成交與你改過的階段先問。
// 候選列一場一份，原句 30 天到期；階段紀錄上的原句也一起清。
import { DraftAutoState } from "../../contract/gen/ts/missy/v2/auto_state_pb.js";
import { DealStage } from "../../contract/gen/ts/missy/v2/deal_pb.js";
import { planStageAutoApply } from "./dealAutoRules";
import type { SqlExecutor } from "./migrations";
import { maybeText, num } from "./rows";

const MAX_QUOTE_CHARS = 60;
const QUOTE_TTL_MS = 30 * 24 * 60 * 60 * 1000;

export interface StageCandidateRow {
  readonly draftId: string;
  readonly stage: DealStage;
  readonly quote: string;
  readonly occurredAt: string;
  readonly expiresAt: string;
  readonly autoState: DraftAutoState;
  readonly previousStage: DealStage;
  readonly autoRevision: number;
}

export interface PlannedStage {
  readonly stage: DealStage;
  readonly sourceRef: { readonly excerpt: string };
}

export interface DraftStageInput {
  readonly startedAt: string;
  readonly completedAt: string;
  readonly plan: { readonly stage?: PlannedStage };
}

const rowOf = (row: unknown): StageCandidateRow => ({
  draftId: maybeText(row, "draft_id") ?? "",
  stage: num(row, "stage") as DealStage,
  quote: maybeText(row, "quote") ?? "",
  occurredAt: maybeText(row, "occurred_at") ?? "",
  expiresAt: maybeText(row, "expires_at") ?? "",
  autoState: num(row, "auto_state") as DraftAutoState,
  previousStage: num(row, "previous_stage") as DealStage,
  autoRevision: num(row, "auto_revision"),
});

export function stageCandidateOfDraft(sql: SqlExecutor, draftId: string): StageCandidateRow | null {
  const row = sql.exec("SELECT * FROM draft_stage_candidate WHERE draft_id = ?", draftId).toArray()[0];
  return row === undefined ? null : rowOf(row);
}

export function stageCandidatesOfDeal(sql: SqlExecutor, dealId: string): StageCandidateRow[] {
  return sql
    .exec(
      `SELECT c.* FROM draft_stage_candidate c JOIN draft d ON d.draft_id = c.draft_id
        WHERE d.deal_id = ? ORDER BY c.occurred_at, c.rowid`,
      dealId,
    )
    .toArray()
    .map(rowOf);
}

const isClosedStage = (stage: DealStage): boolean => stage === DealStage.WON || stage === DealStage.LOST;

interface DealStageRow {
  readonly stage: DealStage;
  readonly stageHuman: boolean;
  readonly stageRevision: number;
}

function loadDealStage(sql: SqlExecutor, dealId: string): DealStageRow | null {
  const row = sql.exec("SELECT stage, stage_human, stage_revision FROM deal WHERE deal_id = ?", dealId).toArray()[0];
  if (row === undefined) return null;
  return {
    stage: num(row, "stage") as DealStage,
    stageHuman: num(row, "stage_human") === 1,
    stageRevision: num(row, "stage_revision"),
  };
}

function setDealStage(sql: SqlExecutor, dealId: string, stage: DealStage, stageHuman: boolean, stageRevision: number, now: string): void {
  sql.exec(
    "UPDATE deal SET stage = ?, stage_human = ?, stage_revision = ?, revision = revision + 1, updated_at = ? WHERE deal_id = ?",
    stage,
    stageHuman ? 1 : 0,
    stageRevision,
    now,
    dealId,
  );
}

/** 整理出草稿時記下這一場講到的階段；新草稿直接記到商機，成交／未成交或衝突留著問。 */
export function recordDraftStage(
  sql: SqlExecutor,
  draftId: string,
  dealId: string | null,
  input: DraftStageInput,
  autoEnabled = true,
): void {
  const planned = input.plan.stage;
  if (planned === undefined || !(planned.stage in DealStage) || planned.stage === DealStage.UNSPECIFIED) return;
  const expiresAt = new Date(Date.parse(input.completedAt) + QUOTE_TTL_MS).toISOString();
  sql.exec(
    `INSERT OR REPLACE INTO draft_stage_candidate
       (draft_id, stage, quote, occurred_at, expires_at, auto_state, previous_stage, auto_revision)
     VALUES (?, ?, ?, ?, ?, ?, 0, 0)`,
    draftId,
    planned.stage,
    [...planned.sourceRef.excerpt.trim()].slice(0, MAX_QUOTE_CHARS).join(""),
    input.startedAt,
    expiresAt,
    DraftAutoState.UNSPECIFIED,
  );
  if (autoEnabled && dealId !== null) autoApplyDraftStage(sql, draftId, dealId);
}

/** 把這一場講到的階段直接記到商機；已成交／未成交或你改過的階段留成待確認。 */
export function autoApplyDraftStage(sql: SqlExecutor, draftId: string, dealId: string): boolean {
  const draft = sql.exec("SELECT auto_actions_enabled FROM draft WHERE draft_id = ?", draftId).toArray()[0];
  const autoEnabled = draft !== undefined && num(draft, "auto_actions_enabled") === 1;
  const candidate = stageCandidateOfDraft(sql, draftId);
  if (candidate === null || candidate.autoState !== DraftAutoState.UNSPECIFIED) return false;
  const deal = loadDealStage(sql, dealId);
  if (deal === null) return false;
  const setState = (state: DraftAutoState): void => {
    sql.exec("UPDATE draft_stage_candidate SET auto_state = ? WHERE draft_id = ?", state, draftId);
  };
  // 兩場會議先後到、順序相反時，以會議時間較新的那一場為準；較晚送到的舊會議不蓋掉新結果。
  const newer = sql
    .exec(
      `SELECT 1 FROM draft_stage_candidate c JOIN draft d ON d.draft_id = c.draft_id
        WHERE d.deal_id = ? AND c.draft_id <> ? AND c.auto_state = ? AND c.occurred_at > ?
        LIMIT 1`,
      dealId,
      draftId,
      DraftAutoState.APPLIED,
      candidate.occurredAt,
    )
    .toArray();
  const decision = planStageAutoApply({
    autoEnabled,
    currentStage: deal.stage,
    targetStage: candidate.stage,
    stageHuman: deal.stageHuman,
    closedCurrent: isClosedStage(deal.stage),
    closedTarget: isClosedStage(candidate.stage),
    newerApplied: newer.length > 0,
  });
  if (decision === "skip") return false;
  if (decision === "superseded") {
    setState(DraftAutoState.SUPERSEDED);
    return false;
  }
  if (decision === "pending") {
    setState(DraftAutoState.PENDING);
    return false;
  }
  const now = new Date().toISOString();
  const nextRevision = deal.stageRevision + 1;
  setDealStage(sql, dealId, candidate.stage, false, nextRevision, now);
  sql.exec(
    `INSERT INTO deal_stage_change (deal_id, from_stage, to_stage, changed_at, actor, draft_id, quote, expires_at)
     VALUES (?, ?, ?, ?, ?, ?, ?, ?)`,
    dealId,
    deal.stage,
    candidate.stage,
    now,
    0,
    draftId,
    candidate.quote,
    candidate.expiresAt,
  );
  sql.exec(
    "UPDATE draft_stage_candidate SET auto_state = ?, previous_stage = ?, auto_revision = ? WHERE draft_id = ?",
    DraftAutoState.APPLIED,
    deal.stage,
    nextRevision,
    draftId,
  );
  sql.exec(
    `UPDATE draft_stage_candidate SET auto_state = ?, auto_revision = 0
      WHERE auto_state = ? AND draft_id <> ? AND draft_id IN (SELECT draft_id FROM draft WHERE deal_id = ?)`,
    DraftAutoState.SUPERSEDED,
    DraftAutoState.APPLIED,
    draftId,
    dealId,
  );
  return true;
}

/** 草稿改歸別的商機（或退回未歸）：未動過的自動階段從原商機撤掉，跟著草稿到新商機再判斷。 */
export function moveDraftStage(sql: SqlExecutor, draftId: string, from: string | null, to: string | null): void {
  if (from === to) return;
  const candidate = stageCandidateOfDraft(sql, draftId);
  if (candidate === null) return;
  let needsApply = candidate.autoState === DraftAutoState.UNSPECIFIED;
  if (candidate.autoState === DraftAutoState.PENDING) {
    sql.exec("UPDATE draft_stage_candidate SET auto_state = ? WHERE draft_id = ?", DraftAutoState.UNSPECIFIED, draftId);
    needsApply = true;
  } else if (candidate.autoState === DraftAutoState.APPLIED) {
    const deal = from === null ? null : loadDealStage(sql, from);
    const untouched =
      from !== null && deal !== null && deal.stage === candidate.stage && deal.stageRevision === candidate.autoRevision;
    if (untouched) {
      const now = new Date().toISOString();
      setDealStage(sql, from, candidate.previousStage, false, deal.stageRevision + 1, now);
      sql.exec(
        "DELETE FROM deal_stage_change WHERE deal_id = ? AND draft_id = ? AND from_stage = ? AND to_stage = ?",
        from,
        draftId,
        candidate.previousStage,
        candidate.stage,
      );
      sql.exec(
        "UPDATE draft_stage_candidate SET auto_state = ?, previous_stage = 0, auto_revision = 0 WHERE draft_id = ?",
        DraftAutoState.UNSPECIFIED,
        draftId,
      );
      needsApply = true;
    } else {
      sql.exec("UPDATE draft_stage_candidate SET auto_state = ?, auto_revision = 0 WHERE draft_id = ?", DraftAutoState.KEPT, draftId);
    }
  }
  if (to !== null && needsApply) autoApplyDraftStage(sql, draftId, to);
}

export interface StageAutoUndoOutcome {
  readonly changed: boolean;
  readonly kept: number;
  readonly conflict: boolean;
}

/** 復原直接記的階段（或把待確認的「留目前」收掉）。使用者後來改過的不蓋掉。 */
export function undoDraftStageAuto(sql: SqlExecutor, draftId: string, includePending: boolean): StageAutoUndoOutcome {
  const candidate = stageCandidateOfDraft(sql, draftId);
  if (candidate === null) return { changed: false, kept: 0, conflict: true };
  if (candidate.autoState === DraftAutoState.UNDONE) return { changed: false, kept: 0, conflict: false };
  if (candidate.autoState === DraftAutoState.SUPERSEDED) return { changed: false, kept: 0, conflict: true };
  if (candidate.autoState === DraftAutoState.KEPT) return { changed: false, kept: 1, conflict: true };
  if (candidate.autoState === DraftAutoState.PENDING) {
    if (!includePending) return { changed: false, kept: 0, conflict: false };
    sql.exec("UPDATE draft_stage_candidate SET auto_state = ? WHERE draft_id = ?", DraftAutoState.UNDONE, draftId);
    return { changed: true, kept: 0, conflict: false };
  }
  if (candidate.autoState !== DraftAutoState.APPLIED) return { changed: false, kept: 0, conflict: true };
  const draft = sql.exec("SELECT deal_id FROM draft WHERE draft_id = ?", draftId).toArray()[0];
  const dealId = draft === undefined ? null : maybeText(draft, "deal_id");
  if (dealId === null) {
    sql.exec("UPDATE draft_stage_candidate SET auto_state = ?, auto_revision = 0 WHERE draft_id = ?", DraftAutoState.UNDONE, draftId);
    return { changed: true, kept: 0, conflict: false };
  }
  const deal = loadDealStage(sql, dealId);
  const untouched =
    deal !== null && deal.stage === candidate.stage && deal.stageRevision === candidate.autoRevision;
  if (!untouched) {
    sql.exec("UPDATE draft_stage_candidate SET auto_state = ?, auto_revision = 0 WHERE draft_id = ?", DraftAutoState.KEPT, draftId);
    return { changed: false, kept: 1, conflict: true };
  }
  const now = new Date().toISOString();
  setDealStage(sql, dealId, candidate.previousStage, false, deal.stageRevision + 1, now);
  sql.exec(
    "DELETE FROM deal_stage_change WHERE deal_id = ? AND draft_id = ? AND from_stage = ? AND to_stage = ?",
    dealId,
    draftId,
    candidate.previousStage,
    candidate.stage,
  );
  sql.exec(
    "UPDATE draft_stage_candidate SET auto_state = ?, previous_stage = 0, auto_revision = 0 WHERE draft_id = ?",
    DraftAutoState.UNDONE,
    draftId,
  );
  return { changed: true, kept: 0, conflict: false };
}

/** 人手動改階段後：直接記的算被使用者接手，待確認的算已由使用者決定。 */
export function markStageCandidatesAfterHumanChange(sql: SqlExecutor, dealId: string, newStage: DealStage): void {
  const rows = sql
    .exec(
      `SELECT c.draft_id, c.stage, c.auto_state FROM draft_stage_candidate c JOIN draft d ON d.draft_id = c.draft_id
        WHERE d.deal_id = ? AND c.auto_state IN (?, ?)`,
      dealId,
      DraftAutoState.APPLIED,
      DraftAutoState.PENDING,
    )
    .toArray();
  for (const row of rows) {
    const state = num(row, "auto_state") as DraftAutoState;
    const target = num(row, "stage") as DealStage;
    const next =
      state === DraftAutoState.APPLIED
        ? newStage === target
          ? DraftAutoState.SUPERSEDED
          : DraftAutoState.KEPT
        : DraftAutoState.SUPERSEDED;
    sql.exec("UPDATE draft_stage_candidate SET auto_state = ?, auto_revision = 0 WHERE draft_id = ?", next, maybeText(row, "draft_id"));
  }
}

/** 這一場標成私人：撤掉未動過的自動階段，階段紀錄上的原句清掉（列由 DRAFT_ID_TABLES 刪）。 */
export function forgetDraftStage(sql: SqlExecutor, draftId: string, dealId: string | null): void {
  moveDraftStage(sql, draftId, dealId, null);
  sql.exec("UPDATE deal_stage_change SET quote = '', draft_id = NULL WHERE draft_id = ?", draftId);
}

/** 逐字稿到期：階段候選與階段紀錄上的原句清掉，狀態照留。 */
export function purgeExpiredStageQuotes(sql: SqlExecutor, nowIso: string): void {
  const expired = new Set(
    sql
      .exec("SELECT draft_id FROM draft_stage_candidate WHERE quote <> '' AND expires_at <= ?", nowIso)
      .toArray()
      .map((row) => maybeText(row, "draft_id") ?? ""),
  );
  sql.exec("UPDATE draft_stage_candidate SET quote = '' WHERE quote <> '' AND expires_at <= ?", nowIso);
  sql.exec("UPDATE deal_stage_change SET quote = '' WHERE quote IS NOT NULL AND quote <> '' AND expires_at <= ?", nowIso);
  if (expired.size === 0) return;
  const rows = sql
    .exec(
      `SELECT client_mutation_id, receipt_json FROM receipt
        WHERE operation = 'draft_auto_undo' AND instr(receipt_json, '"autoActions"') > 0`,
    )
    .toArray();
  for (const row of rows) {
    const result = JSON.parse(maybeText(row, "receipt_json") ?? "{}") as {
      draft?: { autoActions?: { draftId?: string; quote?: string }[] };
      autoActions?: { draftId?: string; quote?: string }[];
    };
    let changed = false;
    for (const list of [result.draft?.autoActions, result.autoActions]) {
      for (const item of list ?? []) {
        if (item.quote === undefined || !expired.has(item.draftId ?? "")) continue;
        delete item.quote;
        changed = true;
      }
    }
    if (!changed) continue;
    sql.exec("UPDATE receipt SET receipt_json = ? WHERE client_mutation_id = ?", JSON.stringify(result), maybeText(row, "client_mutation_id"));
  }
}

export function nextStageQuoteExpiryMs(sql: SqlExecutor): number | null {
  const row = sql
    .exec(
      `SELECT MIN(at) AS at FROM
        (SELECT expires_at AS at FROM draft_stage_candidate WHERE quote <> ''
         UNION ALL SELECT expires_at FROM deal_stage_change WHERE quote IS NOT NULL AND quote <> '')`,
    )
    .one();
  const at = maybeText(row, "at");
  return at === null ? null : Date.parse(at);
}
