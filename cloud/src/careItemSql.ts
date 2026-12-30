/**
 * 票 #539：客戶在意的事（brand_fact + brand_fact_contribution）的 SQL 讀寫、補種、合併、改歸、復原與刪除。
 * 單一真相規則：
 * - 升級時不動舊資料；舊卡第一次被寫入前，先於同一交易補成一列出處，之後只認 brand_fact_contribution。
 * - brand_fact.text 與 brand_fact.source_json 只是快取，只寫不讀回當輸入。
 */
import { create, fromJson, toJson, type JsonValue } from "@bufbuild/protobuf";
import { timestampFromDate } from "@bufbuild/protobuf/wkt";

import {
  DraftAutoActionKind,
  DraftAutoActionSchema,
  type DraftAutoAction,
} from "../../contract/gen/ts/missy/v2/auto_action_pb.js";
import { DraftAutoState } from "../../contract/gen/ts/missy/v2/auto_state_pb.js";
import {
  BrandFactSchema,
  BrandFactSourceKind,
  BrandFactSourceSchema,
  BrandFactState,
  type BrandFact,
  type BrandFactSource,
} from "../../contract/gen/ts/missy/v2/pending_pb.js";
import {
  canUndoCareItemContribution,
  projectCareItem,
  type CareItemChangeKind,
  type CareItemContribution,
  type CareItemProjection,
  type CareItemSource,
  type CareItemSourceKind,
} from "./careItems";
import type { PlanCustomerHope } from "./draftProtocol";
import type { BrandId, DealId, DraftId } from "./ids";
import type { SqlExecutor } from "./migrations";
import { maybeText, num, text } from "./rows";

type Row = Record<string, string | number | null>;

function rows(sql: SqlExecutor, query: string, ...bindings: (string | number | null)[]): Row[] {
  return sql.exec(query, ...bindings).toArray() as Row[];
}

export function nextCareItemSeq(sql: SqlExecutor): number {
  const row = sql
    .exec(
      `SELECT MAX(n) AS n FROM (
         SELECT COALESCE(MAX(fact_seq), 0) AS n FROM brand_fact_contribution
         UNION ALL SELECT COALESCE(MAX(human_action_seq), 0) AS n FROM brand_fact
       )`,
    )
    .one();
  return num(row, "n") + 1;
}

export function parseBrandFactSourceJson(raw: string | null): BrandFactSource | null {
  if (raw === null || raw.length === 0) return null;
  try {
    return fromJson(BrandFactSourceSchema, JSON.parse(raw) as JsonValue, { ignoreUnknownFields: true });
  } catch {
    return null;
  }
}

export function careItemSourceToProto(source: CareItemSource): BrandFactSource {
  const kind =
    source.kind === "business_supplement"
      ? BrandFactSourceKind.BUSINESS_SUPPLEMENT
      : BrandFactSourceKind.MEETING;
  const occurredMs = Date.parse(source.occurredAt);
  return create(BrandFactSourceSchema, {
    kind,
    draftId: source.draftId,
    quote: source.quote,
    startMs: BigInt(Math.max(0, Math.trunc(source.startMs))),
    endMs: BigInt(Math.max(0, Math.trunc(source.endMs))),
    ...(Number.isFinite(occurredMs) ? { occurredAt: timestampFromDate(new Date(occurredMs)) } : {}),
  });
}

export function careItemSourceToJson(source: CareItemSource): string {
  return JSON.stringify(toJson(BrandFactSourceSchema, careItemSourceToProto(source)));
}

function humanActionSeqOf(row: unknown): number | null {
  const raw = (row as Record<string, unknown>)["human_action_seq"];
  return typeof raw === "number" ? raw : null;
}

function rowToContribution(row: Row): CareItemContribution {
  const rawChange = text(row, "change_kind");
  const changeKind: CareItemChangeKind =
    rawChange === "same" ? "same" : rawChange === "updated" ? "updated" : rawChange === "human_edit" ? "human_edit" : "new";
  const rawSource = text(row, "source_kind");
  const sourceKind: CareItemSourceKind =
    rawSource === "business_supplement" ? "business_supplement" : rawSource === "pending_answer" ? "pending_answer" : "meeting";
  return {
    contributionId: text(row, "contribution_id"),
    draftId: text(row, "draft_id"),
    text: text(row, "text"),
    changeKind,
    sourceKind,
    quote: text(row, "quote"),
    startMs: num(row, "start_ms"),
    endMs: num(row, "end_ms"),
    occurredAt: text(row, "occurred_at"),
    factSeq: num(row, "fact_seq"),
    undone: maybeText(row, "undone_at") !== null,
  };
}

export function loadCareItemContributions(sql: SqlExecutor, brandFactId: string): CareItemContribution[] {
  return rows(
    sql,
    "SELECT * FROM brand_fact_contribution WHERE brand_fact_id = ? ORDER BY occurred_at ASC, draft_id ASC, contribution_id ASC",
    brandFactId,
  ).map(rowToContribution);
}

/**
 * 唯讀／補種共用：從尚未有出處列的舊版 brand_fact 推出唯一一列原始出處。
 * 規則 3：舊的待查答案或無來源已確認卡片分不出是不是手填時，一律當手填（pending_answer），寧可不更新。
 */
function legacySeedContribution(row: unknown): CareItemContribution {
  const factId = text(row, "brand_fact_id");
  const createdAt = text(row, "created_at");
  const sourceProto = parseBrandFactSourceJson(maybeText(row, "source_json"));
  const rawState = (row as Record<string, unknown>)["state"];
  const state = rawState === null || rawState === undefined ? BrandFactState.CONFIRMED : Number(rawState);
  const pendingId = maybeText(row, "pending_id") ?? "";
  const sourceOccurredAt =
    sourceProto?.occurredAt !== undefined
      ? new Date(Number(sourceProto.occurredAt.seconds) * 1_000 + Math.floor(sourceProto.occurredAt.nanos / 1_000_000)).toISOString()
      : null;

  if (sourceProto?.kind === BrandFactSourceKind.BUSINESS_SUPPLEMENT) {
    return {
      contributionId: `seed:${factId}`,
      draftId: "",
      text: text(row, "text"),
      changeKind: "human_edit",
      sourceKind: "business_supplement",
      quote: sourceProto.quote,
      startMs: 0,
      endMs: 0,
      occurredAt: sourceOccurredAt ?? maybeText(row, "updated_at") ?? createdAt,
      factSeq: 0,
      undone: false,
    };
  }
  if (pendingId !== "" || (sourceProto === null && state === BrandFactState.CONFIRMED)) {
    return {
      contributionId: `seed:${factId}`,
      draftId: "",
      text: text(row, "text"),
      changeKind: "human_edit",
      sourceKind: "pending_answer",
      quote: "",
      startMs: 0,
      endMs: 0,
      occurredAt: maybeText(row, "updated_at") ?? maybeText(row, "confirmed_at") ?? createdAt,
      factSeq: 0,
      undone: false,
    };
  }
  return {
    contributionId: `seed:${factId}`,
    draftId: sourceProto?.draftId || text(row, "draft_id"),
    text: text(row, "text"),
    changeKind: "new",
    sourceKind: "meeting",
    quote: sourceProto?.quote ?? "",
    startMs: Number(sourceProto?.startMs ?? 0n),
    endMs: Number(sourceProto?.endMs ?? 0n),
    occurredAt: sourceOccurredAt ?? createdAt,
    factSeq: 0,
    undone: false,
  };
}

/** 規則 2：舊卡第一次被寫入操作碰到前，先在同一交易把原本內容補成一列出處；已有出處列則完全不動。 */
export function ensureSeededContribution(sql: SqlExecutor, brandFactId: string): void {
  if (rows(sql, "SELECT 1 FROM brand_fact_contribution WHERE brand_fact_id = ? LIMIT 1", brandFactId).length > 0) {
    return;
  }
  const row = rows(sql, "SELECT * FROM brand_fact WHERE brand_fact_id = ?", brandFactId)[0];
  if (row === undefined) return;
  const seed = legacySeedContribution(row);
  sql.exec(
    `INSERT INTO brand_fact_contribution
       (contribution_id, brand_fact_id, draft_id, deal_id, text, change_kind, source_kind, quote, start_ms, end_ms,
        occurred_at, fact_seq, auto_state, undone_at, created_at)
     VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, NULL, ?)
     ON CONFLICT (contribution_id) DO NOTHING`,
    seed.contributionId,
    brandFactId,
    seed.draftId,
    maybeText(row, "deal_id"),
    seed.text,
    seed.changeKind,
    seed.sourceKind,
    seed.quote,
    seed.startMs,
    seed.endMs,
    seed.occurredAt,
    seed.factSeq,
    DraftAutoState.APPLIED,
    text(row, "created_at"),
  );
}

/** 規則 1：只從出處列重算並寫回快取欄位 brand_fact.text 與 brand_fact.source_json。 */
export function reprojectBrandFactRow(
  sql: SqlExecutor,
  brandFactId: string,
  nowIso: string,
  bumpRevision: boolean,
): CareItemProjection | null {
  const row = rows(sql, "SELECT * FROM brand_fact WHERE brand_fact_id = ?", brandFactId)[0];
  if (row === undefined) return null;
  const contributions = loadCareItemContributions(sql, brandFactId);
  const projected = projectCareItem(contributions, humanActionSeqOf(row));
  const nextSourceJson = projected.primarySource === null ? null : careItemSourceToJson(projected.primarySource);
  const nextRevision = bumpRevision ? Math.max(1, num(row, "revision")) + 1 : Math.max(1, num(row, "revision"));
  const nextUpdatedAt = bumpRevision ? nowIso : maybeText(row, "updated_at");
  sql.exec(
    `UPDATE brand_fact
        SET text = ?, source_json = ?, revision = ?, updated_at = ?
      WHERE brand_fact_id = ?`,
    projected.alive ? projected.text : "",
    projected.alive ? nextSourceJson : null,
    nextRevision,
    nextUpdatedAt,
    brandFactId,
  );
  return projected;
}

export function buildBrandFactMessage(
  sql: SqlExecutor,
  workspaceId: string,
  row: unknown,
): BrandFact {
  const factId = text(row, "brand_fact_id");
  const dealId = maybeText(row, "deal_id");
  const confirmedAt = maybeText(row, "confirmed_at");
  const laterUntil = maybeText(row, "later_until");
  const rawState = (row as Record<string, unknown>)["state"];
  const state =
    rawState === null || rawState === undefined ? BrandFactState.CONFIRMED : (Number(rawState) as BrandFactState);
  const stored = loadCareItemContributions(sql, factId);
  const contributions = stored.length > 0 ? stored : [legacySeedContribution(row)];
  const projected = projectCareItem(contributions, humanActionSeqOf(row));
  const primaryProto = projected.primarySource === null ? null : careItemSourceToProto(projected.primarySource);
  const sourceProtos = projected.sources.map(careItemSourceToProto);
  return create(BrandFactSchema, {
    workspaceId,
    brandFactId: factId,
    brandId: text(row, "brand_id"),
    text: projected.text,
    pendingId: maybeText(row, "pending_id") ?? "",
    createdAt: timestampFromDate(new Date(text(row, "created_at"))),
    ...(dealId === null ? {} : { dealId }),
    state,
    ...(primaryProto === null ? {} : { source: primaryProto }),
    ...(confirmedAt === null ? {} : { confirmedAt: timestampFromDate(new Date(confirmedAt)) }),
    ...(laterUntil === null ? {} : { laterUntil: timestampFromDate(new Date(laterUntil)) }),
    revision: BigInt(Math.max(1, num(row, "revision"))),
    sources: sourceProtos,
  });
}

export interface RecordPendingAnswerInput {
  readonly factId: string;
  readonly draftId: DraftId;
  readonly brandId: BrandId;
  readonly dealId: DealId | null;
  readonly pendingId: string;
  readonly text: string;
  readonly createdAt: string;
}

/** 待查填答與再次補答：一律記為一列 pending_answer 出處並鎖住文字，不碰會議出處。 */
export function recordHumanPendingAnswer(sql: SqlExecutor, input: RecordPendingAnswerInput): void {
  const existing = rows(sql, "SELECT 1 FROM brand_fact WHERE brand_fact_id = ?", input.factId).length > 0;
  if (existing) {
    ensureSeededContribution(sql, input.factId);
  } else {
    sql.exec(
      `INSERT INTO brand_fact (brand_fact_id, draft_id, brand_id, text, pending_id, created_at, deal_id,
                               state, source_json, confirmed_at, later_until, revision, updated_at)
       VALUES (?, ?, ?, ?, ?, ?, ?, ?, NULL, ?, NULL, 1, ?)`,
      input.factId,
      input.draftId,
      input.brandId,
      input.text,
      input.pendingId,
      input.createdAt,
      input.dealId,
      BrandFactState.CONFIRMED,
      input.createdAt,
      input.createdAt,
    );
  }
  const seq = nextCareItemSeq(sql);
  sql.exec(
    `INSERT INTO brand_fact_contribution
       (contribution_id, brand_fact_id, draft_id, deal_id, text, change_kind, source_kind, quote, start_ms, end_ms,
        occurred_at, fact_seq, auto_state, undone_at, created_at)
     VALUES (?, ?, '', ?, ?, 'human_edit', 'pending_answer', '', 0, 0, ?, ?, ?, NULL, ?)`,
    `ans:${input.factId}:${seq}`,
    input.factId,
    input.dealId,
    input.text,
    input.createdAt,
    seq,
    DraftAutoState.APPLIED,
    input.createdAt,
  );
  sql.exec(
    `UPDATE brand_fact
        SET state = ?, confirmed_at = ?, later_until = NULL, human_action_seq = ?
      WHERE brand_fact_id = ?`,
    BrandFactState.CONFIRMED,
    input.createdAt,
    seq,
    input.factId,
  );
  reprojectBrandFactRow(sql, input.factId, input.createdAt, existing);
}

export interface RecordSupplementEditInput {
  readonly factId: string;
  readonly dealId: DealId;
  readonly text: string;
  readonly quote: string;
  readonly occurredAt: string;
}

/** 更新狀況 replace_fact：補一列 business_supplement 出處並鎖住文字。 */
export function recordHumanSupplementEdit(sql: SqlExecutor, input: RecordSupplementEditInput): boolean {
  const row = rows(sql, "SELECT 1 FROM brand_fact WHERE brand_fact_id = ? AND deal_id = ?", input.factId, input.dealId)[0];
  if (row === undefined) return false;
  ensureSeededContribution(sql, input.factId);
  const seq = nextCareItemSeq(sql);
  sql.exec(
    `INSERT INTO brand_fact_contribution
       (contribution_id, brand_fact_id, draft_id, deal_id, text, change_kind, source_kind, quote, start_ms, end_ms,
        occurred_at, fact_seq, auto_state, undone_at, created_at)
     VALUES (?, ?, '', ?, ?, 'human_edit', 'business_supplement', ?, 0, 0, ?, ?, ?, NULL, ?)`,
    `supp:${input.factId}:${seq}`,
    input.factId,
    input.dealId,
    input.text,
    input.quote,
    input.occurredAt,
    seq,
    DraftAutoState.APPLIED,
    input.occurredAt,
  );
  sql.exec(
    "UPDATE brand_fact SET later_until = NULL, human_action_seq = ? WHERE brand_fact_id = ?",
    seq,
    input.factId,
  );
  reprojectBrandFactRow(sql, input.factId, input.occurredAt, true);
  return true;
}

export interface RecordSupplementAddInput {
  readonly factId: string;
  readonly brandId: BrandId;
  readonly dealId: DealId;
  readonly text: string;
  readonly quote: string;
  readonly occurredAt: string;
}

/** 更新狀況 add_fact：建立卡片並同時寫下 business_supplement 出處列。 */
export function recordHumanAddedFact(sql: SqlExecutor, input: RecordSupplementAddInput): void {
  const sourceJson = careItemSourceToJson({
    kind: "business_supplement",
    draftId: "",
    quote: input.quote,
    startMs: 0,
    endMs: 0,
    occurredAt: input.occurredAt,
  });
  const seq = nextCareItemSeq(sql);
  sql.exec(
    `INSERT INTO brand_fact (brand_fact_id, draft_id, brand_id, text, pending_id, created_at, deal_id,
                             state, source_json, confirmed_at, later_until, revision, updated_at, human_action_seq)
     VALUES (?, '', ?, ?, NULL, ?, ?, ?, ?, ?, NULL, 1, ?, ?)`,
    input.factId,
    input.brandId,
    input.text,
    input.occurredAt,
    input.dealId,
    BrandFactState.CONFIRMED,
    sourceJson,
    input.occurredAt,
    input.occurredAt,
    seq,
  );
  sql.exec(
    `INSERT INTO brand_fact_contribution
       (contribution_id, brand_fact_id, draft_id, deal_id, text, change_kind, source_kind, quote, start_ms, end_ms,
        occurred_at, fact_seq, auto_state, undone_at, created_at)
     VALUES (?, ?, '', ?, ?, 'human_edit', 'business_supplement', ?, 0, 0, ?, ?, ?, NULL, ?)`,
    `supp:${input.factId}:${seq}`,
    input.factId,
    input.dealId,
    input.text,
    input.quote,
    input.occurredAt,
    seq,
    DraftAutoState.APPLIED,
    input.occurredAt,
  );
}

export interface ApplyCustomerHopesInput {
  readonly draftId: DraftId;
  readonly brandId: BrandId;
  readonly dealId: DealId | null;
  readonly startedAt: string;
  readonly createdAt: string;
  readonly hopes: readonly PlanCustomerHope[];
  readonly newFactIdFor: (draftId: DraftId, index: number) => string;
}

/** 寫入會後草稿的客戶希望：合併前先替舊卡補種，之後一律只操作 brand_fact_contribution。 */
export function applyCustomerHopes(sql: SqlExecutor, input: ApplyCustomerHopesInput): void {
  const usedFactIds = new Set<string>();
  input.hopes.forEach((hope, index) => {
    const contributionId = `${input.draftId}:hope:${index}`;
    if (rows(sql, "SELECT 1 FROM brand_fact_contribution WHERE contribution_id = ?", contributionId).length > 0) {
      return;
    }
    const quote = hope.sourceRef?.excerpt ?? "";
    const startMs = Math.max(0, Math.trunc(hope.sourceRef?.startMs ?? 0));
    const endMs = Math.max(startMs, Math.trunc(hope.sourceRef?.endMs ?? startMs));
    const matchId = hope.matchFactId?.trim() ?? "";
    const canMerge =
      input.dealId !== null &&
      matchId.length > 0 &&
      (hope.change === "same" || hope.change === "updated") &&
      !usedFactIds.has(matchId);
    const targetRow = canMerge
      ? rows(sql, "SELECT * FROM brand_fact WHERE brand_fact_id = ? AND deal_id = ?", matchId, input.dealId)[0]
      : undefined;

    if (targetRow !== undefined) {
      const targetId = text(targetRow, "brand_fact_id");
      usedFactIds.add(targetId);
      ensureSeededContribution(sql, targetId);
      const seq = nextCareItemSeq(sql);
      sql.exec(
        `INSERT INTO brand_fact_contribution
           (contribution_id, brand_fact_id, draft_id, deal_id, text, change_kind, source_kind, quote, start_ms, end_ms,
            occurred_at, fact_seq, auto_state, undone_at, created_at)
         VALUES (?, ?, ?, ?, ?, ?, 'meeting', ?, ?, ?, ?, ?, ?, NULL, ?)`,
        contributionId,
        targetId,
        input.draftId,
        input.dealId,
        hope.text,
        hope.change!,
        quote,
        startMs,
        endMs,
        input.startedAt,
        seq,
        DraftAutoState.APPLIED,
        input.createdAt,
      );
      reprojectBrandFactRow(sql, targetId, input.createdAt, true);
      return;
    }

    const factId = input.newFactIdFor(input.draftId, index);
    const sourceJson = careItemSourceToJson({
      kind: "meeting",
      draftId: input.draftId,
      quote,
      startMs,
      endMs,
      occurredAt: input.startedAt,
    });
    sql.exec(
      `INSERT INTO brand_fact (brand_fact_id, draft_id, brand_id, text, pending_id, created_at, deal_id,
                               state, source_json, confirmed_at, later_until, revision)
       VALUES (?, ?, ?, ?, NULL, ?, ?, ?, ?, NULL, NULL, 1)
       ON CONFLICT (brand_fact_id) DO NOTHING`,
      factId,
      input.draftId,
      input.brandId,
      hope.text,
      input.createdAt,
      input.dealId,
      BrandFactState.CUSTOMER_HOPE,
      sourceJson,
    );
    const seq = nextCareItemSeq(sql);
    sql.exec(
      `INSERT INTO brand_fact_contribution
         (contribution_id, brand_fact_id, draft_id, deal_id, text, change_kind, source_kind, quote, start_ms, end_ms,
          occurred_at, fact_seq, auto_state, undone_at, created_at)
       VALUES (?, ?, ?, ?, ?, 'new', 'meeting', ?, ?, ?, ?, ?, ?, NULL, ?)
       ON CONFLICT (contribution_id) DO NOTHING`,
      contributionId,
      factId,
      input.draftId,
      input.dealId,
      hope.text,
      quote,
      startMs,
      endMs,
      input.startedAt,
      seq,
      DraftAutoState.APPLIED,
      input.createdAt,
    );
  });
}

export function careItemAutoActions(sql: SqlExecutor, draftId: string): DraftAutoAction[] {
  const list = rows(
    sql,
    `SELECT * FROM brand_fact_contribution
      WHERE draft_id = ? AND source_kind = 'meeting' AND change_kind IN ('same', 'updated')
      ORDER BY occurred_at ASC, contribution_id ASC`,
    draftId,
  );
  return list.map((row) => {
    const factId = text(row, "brand_fact_id");
    const factRow = rows(sql, "SELECT * FROM brand_fact WHERE brand_fact_id = ?", factId)[0];
    let state = num(row, "auto_state") as DraftAutoState;
    if (factRow !== undefined && maybeText(row, "undone_at") === null) {
      const contrib = rowToContribution(row);
      const contribs = loadCareItemContributions(sql, factId);
      if (canUndoCareItemContribution(humanActionSeqOf(factRow), contribs, contrib) === "conflict_human_modified") {
        state = DraftAutoState.KEPT;
      }
    }
    return create(DraftAutoActionSchema, {
      kind: DraftAutoActionKind.CARE_ITEM,
      draftId,
      itemId: factId,
      quote: text(row, "quote"),
      occurredAt: timestampFromDate(new Date(text(row, "occurred_at"))),
      state,
      dealId: maybeText(row, "deal_id") ?? "",
      value: { case: "text", value: text(row, "text") },
    });
  });
}

export interface CareItemUndoOutcome {
  readonly changed: boolean;
  readonly kept: number;
  readonly conflict: boolean;
  readonly factIds: readonly string[];
}

export function undoDraftCareItems(
  sql: SqlExecutor,
  draftId: string,
  itemId: string,
  nowIso = new Date().toISOString(),
): CareItemUndoOutcome {
  const targets =
    itemId !== ""
      ? rows(
          sql,
          `SELECT * FROM brand_fact_contribution
            WHERE draft_id = ? AND brand_fact_id = ? AND source_kind = 'meeting' AND change_kind IN ('same', 'updated')`,
          draftId,
          itemId,
        )
      : rows(
          sql,
          `SELECT * FROM brand_fact_contribution
            WHERE draft_id = ? AND source_kind = 'meeting' AND change_kind IN ('same', 'updated')`,
          draftId,
        );
  if (targets.length === 0) {
    return { changed: false, kept: 0, conflict: false, factIds: [] };
  }
  let changed = false;
  let kept = 0;
  let conflict = false;
  const factIds: string[] = [];
  for (const row of targets) {
    const contrib = rowToContribution(row);
    const factId = text(row, "brand_fact_id");
    factIds.push(factId);
    ensureSeededContribution(sql, factId);
    const factRow = rows(sql, "SELECT * FROM brand_fact WHERE brand_fact_id = ?", factId)[0];
    if (factRow === undefined) continue;
    const allContribs = loadCareItemContributions(sql, factId);
    const decision = canUndoCareItemContribution(humanActionSeqOf(factRow), allContribs, contrib);
    if (decision === "already_undone") continue;
    if (decision === "conflict_human_modified") {
      kept += 1;
      if (itemId !== "") conflict = true;
      continue;
    }
    sql.exec(
      "UPDATE brand_fact_contribution SET undone_at = ?, auto_state = ? WHERE contribution_id = ?",
      nowIso,
      DraftAutoState.UNDONE,
      contrib.contributionId,
    );
    const projected = reprojectBrandFactRow(sql, factId, nowIso, true);
    if (projected !== null && !projected.alive) {
      sql.exec("DELETE FROM brand_fact WHERE brand_fact_id = ?", factId);
    }
    changed = true;
  }
  return { changed, kept, conflict, factIds };
}

/** 規則 4：刪掉某一場草稿時，先補種舊卡再刪那一場的列；沒剩下任何有效列就不留在卡片清單。 */
export function detachDraftFromCareItems(sql: SqlExecutor, draftId: string): Set<string> {
  const affected = new Set<string>();
  for (const row of rows(sql, "SELECT brand_fact_id FROM brand_fact_contribution WHERE draft_id = ?", draftId)) {
    affected.add(text(row, "brand_fact_id"));
  }
  for (const row of rows(sql, "SELECT brand_fact_id FROM brand_fact WHERE draft_id = ?", draftId)) {
    affected.add(text(row, "brand_fact_id"));
  }
  for (const factId of affected) ensureSeededContribution(sql, factId);
  sql.exec("DELETE FROM brand_fact_contribution WHERE draft_id = ?", draftId);
  const kept = new Set<string>();
  const nowIso = new Date().toISOString();
  for (const factId of affected) {
    const factRow = rows(sql, "SELECT * FROM brand_fact WHERE brand_fact_id = ?", factId)[0];
    if (factRow === undefined) continue;
    const remaining = loadCareItemContributions(sql, factId).filter((c) => !c.undone);
    const remainingMeetings = remaining.filter((c) => c.sourceKind === "meeting");
    const remainingHuman = remaining.filter((c) => c.sourceKind !== "meeting");
    const shouldKeep =
      remainingMeetings.length > 0 ||
      (remainingHuman.length > 0 && text(factRow, "draft_id") !== draftId);
    if (shouldKeep) {
      kept.add(factId);
      const projected = reprojectBrandFactRow(sql, factId, nowIso, true);
      if (text(factRow, "draft_id") === draftId) {
        sql.exec(
          "UPDATE brand_fact SET draft_id = ?, pending_id = NULL WHERE brand_fact_id = ?",
          projected?.ownerDraftId ?? "",
          factId,
        );
      }
    }
  }
  return kept;
}

export interface ReassignDraftCareItemsInput {
  readonly draftId: DraftId;
  readonly brandId: BrandId;
  readonly dealId: DealId | null;
}

/**
 * 規則 2／4／5：改歸某一份草稿（換商機或換品牌）：
 * - 目的品牌與商機都沒變 → 什麼都不動、絕不拆卡。
 * - 舊卡先補種出處列再統一處理。
 * - 只有這一場撐著的卡 → 整張跟著搬。
 * - 共用卡片 → 拆出這一場的出處列到目標商機／品牌，原卡留在原案並重算快取。
 */
export function reassignDraftCareItems(sql: SqlExecutor, input: ReassignDraftCareItemsInput): void {
  const affected = new Set<string>();
  for (const row of rows(sql, "SELECT brand_fact_id FROM brand_fact_contribution WHERE draft_id = ?", input.draftId)) {
    affected.add(text(row, "brand_fact_id"));
  }
  for (const row of rows(sql, "SELECT brand_fact_id FROM brand_fact WHERE draft_id = ?", input.draftId)) {
    affected.add(text(row, "brand_fact_id"));
  }
  const nowIso = new Date().toISOString();
  for (const factId of affected) {
    ensureSeededContribution(sql, factId);
    const factRow = rows(sql, "SELECT * FROM brand_fact WHERE brand_fact_id = ?", factId)[0];
    if (factRow === undefined) continue;
    const currentBrand = text(factRow, "brand_id");
    const currentDeal = maybeText(factRow, "deal_id");
    // 規則 5：目的品牌與商機都沒變，直接保留原卡不拆卡。
    if (currentBrand === input.brandId && currentDeal === input.dealId) continue;

    const allContribs = loadCareItemContributions(sql, factId);
    const mine = allContribs.filter((c) => c.sourceKind === "meeting" && c.draftId === input.draftId);
    if (mine.length === 0) {
      // 沒有這一場的會議出處（例如純手填待查卡片跟著原本草稿走）。
      if (text(factRow, "draft_id") === input.draftId) {
        sql.exec(
          "UPDATE brand_fact SET brand_id = ?, deal_id = ? WHERE brand_fact_id = ?",
          input.brandId,
          input.dealId,
          factId,
        );
      }
      continue;
    }
    const others = allContribs.filter((c) => !c.undone && !(c.sourceKind === "meeting" && c.draftId === input.draftId));

    if (others.length === 0) {
      sql.exec(
        "UPDATE brand_fact SET brand_id = ?, deal_id = ? WHERE brand_fact_id = ?",
        input.brandId,
        input.dealId,
        factId,
      );
      sql.exec(
        "UPDATE brand_fact_contribution SET deal_id = ? WHERE brand_fact_id = ? AND draft_id = ?",
        input.dealId,
        factId,
        input.draftId,
      );
      continue;
    }

    mine.forEach((contrib, index) => {
      if (contrib.undone) {
        sql.exec("DELETE FROM brand_fact_contribution WHERE contribution_id = ?", contrib.contributionId);
        return;
      }
      const newFactId = `bfact_split_${input.draftId}_${index}_${contrib.contributionId.replace(/[^A-Za-z0-9_]/g, "_")}`;
      const sourceJson = careItemSourceToJson({
        kind: "meeting",
        draftId: input.draftId,
        quote: contrib.quote,
        startMs: contrib.startMs,
        endMs: contrib.endMs,
        occurredAt: contrib.occurredAt,
      });
      sql.exec(
        `INSERT INTO brand_fact (brand_fact_id, draft_id, brand_id, text, pending_id, created_at, deal_id,
                                 state, source_json, confirmed_at, later_until, revision)
         VALUES (?, ?, ?, ?, NULL, ?, ?, ?, ?, NULL, NULL, 1)
         ON CONFLICT (brand_fact_id) DO UPDATE SET brand_id = excluded.brand_id, deal_id = excluded.deal_id`,
        newFactId,
        input.draftId,
        input.brandId,
        contrib.text,
        nowIso,
        input.dealId,
        BrandFactState.CUSTOMER_HOPE,
        sourceJson,
      );
      sql.exec(
        `UPDATE brand_fact_contribution
            SET brand_fact_id = ?, deal_id = ?, change_kind = 'new'
          WHERE contribution_id = ?`,
        newFactId,
        input.dealId,
        contrib.contributionId,
      );
    });

    const projected = reprojectBrandFactRow(sql, factId, nowIso, true);
    if (text(factRow, "draft_id") === input.draftId) {
      sql.exec(
        "UPDATE brand_fact SET draft_id = ?, pending_id = NULL WHERE brand_fact_id = ?",
        projected?.ownerDraftId ?? "",
        factId,
      );
    }
  }
}
