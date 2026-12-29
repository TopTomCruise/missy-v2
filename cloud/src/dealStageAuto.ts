// 票 #509：會後草稿明確講到的階段，只記事實；目前值、擁有者、上一個值與待確認由 projectStage 算。
import { DraftAutoState } from "../../contract/gen/ts/missy/v2/auto_state_pb.js";
import { DealStage } from "../../contract/gen/ts/missy/v2/deal_pb.js";
import { nextFactSeq } from "./dealFactSeq";
import {
  projectStage,
  type StageDecision,
  type StageFacts,
  type StageMeetingFact,
  type StageProjection,
} from "./dealAutoFacts";
import type { SqlExecutor } from "./migrations";
import { scrubReceiptQuotesForDrafts } from "./receiptQuotes";
import { maybeText, num } from "./rows";

const MAX_QUOTE_CHARS = 60;
const QUOTE_TTL_MS = 30 * 24 * 60 * 60 * 1000;
const DECISION_UNDONE = 1;

export interface PlannedStage {
  readonly stage: DealStage;
  readonly sourceRef: { readonly excerpt: string };
}

export interface DraftStageInput {
  readonly startedAt: string;
  readonly completedAt: string;
  readonly plan: { readonly stage?: PlannedStage };
}

export interface StageAutoUndoOutcome {
  readonly changed: boolean;
  readonly kept: number;
  readonly conflict: boolean;
}

export interface StageFactRow {
  readonly draftId: string;
  readonly stage: DealStage;
  readonly quote: string;
  readonly occurredAt: string;
  readonly expiresAt: string;
  readonly factSeq: number;
  readonly autoEnabled: boolean;
}

export function stageFactsOfDeal(sql: SqlExecutor, dealId: string): StageFacts {
  const baseRow = sql.exec("SELECT stage FROM deal_stage_base WHERE deal_id = ?", dealId).toArray()[0];
  const dealRow = baseRow === undefined ? sql.exec("SELECT stage FROM deal WHERE deal_id = ?", dealId).toArray()[0] : undefined;
  const baseStage = baseRow === undefined ? (dealRow === undefined ? DealStage.PROSPECT : num(dealRow, "stage")) : num(baseRow, "stage");
  const humanChanges = sql
    .exec(
      "SELECT seq, from_stage, to_stage, changed_at FROM deal_stage_human_change WHERE deal_id = ? ORDER BY seq",
      dealId,
    )
    .toArray()
    .map((row) => ({
      seq: num(row, "seq"),
      fromStage: num(row, "from_stage"),
      toStage: num(row, "to_stage"),
      changedAt: maybeText(row, "changed_at") ?? "",
    }));
  const meetings: StageMeetingFact[] = sql
    .exec(
      `SELECT c.draft_id, c.stage, c.quote, c.occurred_at, c.expires_at, c.fact_seq, d.auto_actions_enabled
         FROM draft_stage_candidate c JOIN draft d ON d.draft_id = c.draft_id
        WHERE d.deal_id = ? ORDER BY c.fact_seq, c.draft_id`,
      dealId,
    )
    .toArray()
    .map((row) => ({
      draftId: maybeText(row, "draft_id") ?? "",
      stage: num(row, "stage") as DealStage,
      quote: maybeText(row, "quote") ?? "",
      occurredAt: maybeText(row, "occurred_at") ?? "",
      expiresAt: maybeText(row, "expires_at") ?? "",
      factSeq: num(row, "fact_seq"),
      autoEnabled: num(row, "auto_actions_enabled") === 1,
    }));
  const decisions: Record<string, StageDecision> = {};
  for (const row of sql
    .exec(
      `SELECT c.draft_id, c.decision FROM draft_stage_decision c JOIN draft d ON d.draft_id = c.draft_id
        WHERE d.deal_id = ?`,
      dealId,
    )
    .toArray()) {
    if (num(row, "decision") === DECISION_UNDONE) decisions[maybeText(row, "draft_id") ?? ""] = "undone";
  }
  return { baseStage, humanChanges, meetings, decisions };
}

export function stageProjectionOfDeal(sql: SqlExecutor, dealId: string): StageProjection {
  return projectStage(stageFactsOfDeal(sql, dealId));
}

function applyStageProjection(sql: SqlExecutor, dealId: string, projection: StageProjection, now: string): void {
  const row = sql
    .exec("SELECT stage, stage_human, stage_revision, revision, updated_at FROM deal WHERE deal_id = ?", dealId)
    .toArray()[0];
  if (row === undefined) return;
  const oldStage = num(row, "stage") as DealStage;
  const oldHuman = num(row, "stage_human") === 1;
  const oldStageRevision = num(row, "stage_revision");
  const oldRevision = num(row, "revision");
  const stageChanged = projection.currentStage !== oldStage;
  const humanFlag = projection.humanLocked;
  if (stageChanged || humanFlag !== oldHuman) {
    sql.exec(
      "UPDATE deal SET stage = ?, stage_human = ?, stage_revision = ?, revision = ?, updated_at = ? WHERE deal_id = ?",
      projection.currentStage,
      humanFlag ? 1 : 0,
      stageChanged ? oldStageRevision + 1 : oldStageRevision,
      stageChanged ? oldRevision + 1 : oldRevision,
      stageChanged ? now : (maybeText(row, "updated_at") ?? now),
      dealId,
    );
  }
  sql.exec("DELETE FROM deal_stage_change WHERE deal_id = ?", dealId);
  for (const transition of projection.transitions) {
    sql.exec(
      `INSERT INTO deal_stage_change (deal_id, from_stage, to_stage, changed_at, actor, draft_id, quote, expires_at)
       VALUES (?, ?, ?, ?, ?, ?, ?, ?)`,
      dealId,
      transition.fromStage,
      transition.toStage,
      transition.changedAt,
      transition.actor === "human" ? 1 : 0,
      transition.draftId ?? null,
      transition.quote ?? null,
      transition.expiresAt ?? null,
    );
  }
}

export function recomputeStage(sql: SqlExecutor, dealId: string, now = new Date().toISOString()): StageProjection {
  const projection = stageProjectionOfDeal(sql, dealId);
  applyStageProjection(sql, dealId, projection, now);
  return projection;
}

/** 整理出草稿時記下這一場講到的階段；只寫入一筆會議事實，再重算。 */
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
  const seq = nextFactSeq(sql);
  sql.exec(
    `INSERT OR REPLACE INTO draft_stage_candidate (draft_id, stage, quote, occurred_at, expires_at, fact_seq)
     VALUES (?, ?, ?, ?, ?, ?)`,
    draftId,
    planned.stage,
    [...planned.sourceRef.excerpt.trim()].slice(0, MAX_QUOTE_CHARS).join(""),
    input.startedAt,
    expiresAt,
    seq,
  );
  if (autoEnabled && dealId !== null) recomputeStage(sql, dealId);
}

/** 相容舊呼叫：重算這一案；回這一份草稿現在是不是擁有者。 */
export function autoApplyDraftStage(sql: SqlExecutor, draftId: string, dealId: string): boolean {
  const projection = recomputeStage(sql, dealId);
  return projection.ownerDraftId === draftId;
}

/** 草稿改歸別的商機（或退回未歸）：事實跟著草稿的 deal_id 走，兩邊各自重算。 */
export function moveDraftStage(sql: SqlExecutor, draftId: string, from: string | null, to: string | null): void {
  void draftId;
  if (from === to) return;
  if (from !== null) recomputeStage(sql, from);
  if (to !== null) recomputeStage(sql, to);
}

/** 使用者親手改階段：只加一筆人的階段事實，再重算。 */
export function recordHumanStageChange(
  sql: SqlExecutor,
  dealId: string,
  fromStage: DealStage,
  toStage: DealStage,
  changedAt: string,
): StageProjection {
  const seq = nextFactSeq(sql);
  sql.exec(
    "INSERT INTO deal_stage_human_change (seq, deal_id, from_stage, to_stage, changed_at) VALUES (?, ?, ?, ?, ?)",
    seq,
    dealId,
    fromStage,
    toStage,
    changedAt,
  );
  return recomputeStage(sql, dealId, changedAt);
}

function setStageDecisionUndone(sql: SqlExecutor, draftId: string, now: string): void {
  sql.exec(
    `INSERT INTO draft_stage_decision (draft_id, decision, decided_at) VALUES (?, ?, ?)
     ON CONFLICT(draft_id) DO UPDATE SET decision = excluded.decision, decided_at = excluded.decided_at`,
    draftId,
    DECISION_UNDONE,
    now,
  );
}

/** 復原直接記的階段（或把待確認的「留目前」收掉）：只加一筆使用者決定，再重算。 */
export function undoDraftStageAuto(sql: SqlExecutor, draftId: string, includePending: boolean): StageAutoUndoOutcome {
  const row = sql
    .exec(
      `SELECT d.deal_id, d.auto_actions_enabled FROM draft d
         JOIN draft_stage_candidate c ON c.draft_id = d.draft_id
        WHERE d.draft_id = ?`,
      draftId,
    )
    .toArray()[0];
  if (row === undefined) return { changed: false, kept: 0, conflict: true };
  const dealId = maybeText(row, "deal_id");
  if (num(row, "auto_actions_enabled") !== 1 || dealId === null) {
    const existing = sql.exec("SELECT decision FROM draft_stage_decision WHERE draft_id = ?", draftId).toArray()[0];
    if (existing !== undefined && num(existing, "decision") === DECISION_UNDONE) return { changed: false, kept: 0, conflict: false };
    return { changed: false, kept: 0, conflict: true };
  }
  const projection = stageProjectionOfDeal(sql, dealId);
  const state = projection.meetings.find((meeting) => meeting.draftId === draftId)?.state ?? "unspecified";
  if (state === "undone") return { changed: false, kept: 0, conflict: false };
  if (state === "pending") {
    if (!includePending) return { changed: false, kept: 0, conflict: false };
    setStageDecisionUndone(sql, draftId, new Date().toISOString());
    recomputeStage(sql, dealId);
    return { changed: true, kept: 0, conflict: false };
  }
  if (state === "applied") {
    setStageDecisionUndone(sql, draftId, new Date().toISOString());
    recomputeStage(sql, dealId);
    return { changed: true, kept: 0, conflict: false };
  }
  if (state === "kept") return { changed: false, kept: 1, conflict: true };
  if (state === "superseded") return { changed: false, kept: 0, conflict: true };
  return { changed: false, kept: 0, conflict: true };
}

/** 這場標成私人：刪掉這一場的階段事實與決定，再重算；階段紀錄上的原句清掉。 */
export function forgetDraftStage(sql: SqlExecutor, draftId: string, dealId: string | null): void {
  sql.exec("DELETE FROM draft_stage_candidate WHERE draft_id = ?", draftId);
  sql.exec("DELETE FROM draft_stage_decision WHERE draft_id = ?", draftId);
  if (dealId !== null) recomputeStage(sql, dealId);
  sql.exec("UPDATE deal_stage_change SET quote = '', draft_id = NULL WHERE draft_id = ?", draftId);
}

/** 逐字稿到期：階段事實與階段紀錄上的原句清掉，值與決定照留；回執也清。 */
export function purgeExpiredStageQuotes(sql: SqlExecutor, nowIso: string): void {
  const expired = new Set(
    [
      ...sql
        .exec("SELECT draft_id FROM draft_stage_candidate WHERE quote <> '' AND expires_at <= ?", nowIso)
        .toArray(),
      ...sql
        .exec("SELECT draft_id FROM deal_stage_change WHERE draft_id IS NOT NULL AND quote IS NOT NULL AND quote <> '' AND expires_at <= ?", nowIso)
        .toArray(),
    ].map((row) => maybeText(row, "draft_id") ?? ""),
  );
  sql.exec("UPDATE draft_stage_candidate SET quote = '' WHERE quote <> '' AND expires_at <= ?", nowIso);
  sql.exec("UPDATE deal_stage_change SET quote = '' WHERE quote IS NOT NULL AND quote <> '' AND expires_at <= ?", nowIso);
  scrubReceiptQuotesForDrafts(sql, expired);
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

/** 給 draft autoActions 用：一份草稿的階段事實與它在商機投影裡的狀態。 */
export function draftStageActionState(
  sql: SqlExecutor,
  draftId: string,
  dealId: string | null,
): { readonly state: DraftAutoState; readonly row: StageFactRow } | null {
  const fact = sql
    .exec(
      `SELECT c.draft_id, c.stage, c.quote, c.occurred_at, c.expires_at, c.fact_seq, d.auto_actions_enabled
         FROM draft_stage_candidate c JOIN draft d ON d.draft_id = c.draft_id
        WHERE c.draft_id = ?`,
      draftId,
    )
    .toArray()[0];
  if (fact === undefined) return null;
  const row: StageFactRow = {
    draftId,
    stage: num(fact, "stage") as DealStage,
    quote: maybeText(fact, "quote") ?? "",
    occurredAt: maybeText(fact, "occurred_at") ?? "",
    expiresAt: maybeText(fact, "expires_at") ?? "",
    factSeq: num(fact, "fact_seq"),
    autoEnabled: num(fact, "auto_actions_enabled") === 1,
  };
  const projection = dealId === null ? null : stageProjectionOfDeal(sql, dealId);
  const stateName = projection?.meetings.find((meeting) => meeting.draftId === draftId)?.state ?? "unspecified";
  const state =
    stateName === "applied"
      ? DraftAutoState.APPLIED
      : stateName === "pending"
        ? DraftAutoState.PENDING
        : stateName === "undone"
          ? DraftAutoState.UNDONE
          : stateName === "kept"
            ? DraftAutoState.KEPT
            : stateName === "superseded"
              ? DraftAutoState.SUPERSEDED
              : DraftAutoState.UNSPECIFIED;
  return { state, row };
}
