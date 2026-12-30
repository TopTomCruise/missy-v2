/**
 * 票 #539：客戶在意的事（brand_fact + brand_fact_contribution）的 SQL 讀寫、合併、復原與刪除協作。
 * 獨立成檔讓 workspace-do.ts 留在行數預算內。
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
  type CareItemBase,
  type CareItemChangeKind,
  type CareItemContribution,
  type CareItemProjection,
  type CareItemSource,
} from "./careItems";
import type { PlanCustomerHope } from "./draftProtocol";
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
         UNION ALL SELECT COALESCE(MAX(human_edited_seq), 0) AS n FROM brand_fact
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

function sourceToCareItemSource(source: BrandFactSource | null, fallbackOccurredAt: string): CareItemSource | null {
  if (source === null) return null;
  const occurredAt =
    source.occurredAt !== undefined
      ? new Date(Number(source.occurredAt.seconds) * 1_000 + Math.floor(source.occurredAt.nanos / 1_000_000)).toISOString()
      : fallbackOccurredAt;
  return {
    kind: source.kind === BrandFactSourceKind.BUSINESS_SUPPLEMENT ? "business_supplement" : "meeting",
    draftId: source.draftId,
    quote: source.quote,
    startMs: Number(source.startMs),
    endMs: Number(source.endMs),
    occurredAt,
  };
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

function rowToContribution(row: Row): CareItemContribution {
  const rawKind = text(row, "change_kind");
  const changeKind: CareItemChangeKind =
    rawKind === "same" ? "same" : rawKind === "updated" ? "updated" : "new";
  return {
    contributionId: text(row, "contribution_id"),
    draftId: text(row, "draft_id"),
    text: text(row, "text"),
    changeKind,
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

function loadCareItemBase(row: unknown, contributions: readonly CareItemContribution[]): CareItemBase {
  const createdAt = text(row, "created_at");
  const baseText = maybeText(row, "base_text");
  const baseOccurredAt = maybeText(row, "base_occurred_at");
  const currentSourceProto = parseBrandFactSourceJson(maybeText(row, "source_json"));
  const baseSourceProto = parseBrandFactSourceJson(maybeText(row, "base_source_json"));
  const humanEditedSeqRaw = (row as Record<string, unknown>)["human_edited_seq"];
  const humanActionSeqRaw = (row as Record<string, unknown>)["human_action_seq"];
  const humanEditedSeq = typeof humanEditedSeqRaw === "number" ? humanEditedSeqRaw : null;
  const humanActionSeq = typeof humanActionSeqRaw === "number" ? humanActionSeqRaw : null;
  const humanEdited =
    humanEditedSeq !== null ||
    currentSourceProto?.kind === BrandFactSourceKind.BUSINESS_SUPPLEMENT;
  const isLegacy = baseText !== null || contributions.length === 0;
  const sourceProto = humanEdited
    ? currentSourceProto
    : baseText !== null
      ? baseSourceProto
      : currentSourceProto;
  const occurredAt = humanEdited
    ? (maybeText(row, "human_edited_at") ?? maybeText(row, "updated_at") ?? createdAt)
    : (baseOccurredAt ?? (sourceProto?.occurredAt ? new Date(Number(sourceProto.occurredAt.seconds) * 1_000).toISOString() : createdAt));
  return {
    text: humanEdited ? text(row, "text") : (baseText ?? text(row, "text")),
    occurredAt,
    source: sourceToCareItemSource(sourceProto, occurredAt),
    isLegacy,
    humanEdited,
    humanEditedSeq,
    humanActionSeq,
  };
}

export function reprojectBrandFactRow(
  sql: SqlExecutor,
  brandFactId: string,
  nowIso: string,
  bumpRevision: boolean,
): CareItemProjection | null {
  const row = rows(sql, "SELECT * FROM brand_fact WHERE brand_fact_id = ?", brandFactId)[0];
  if (row === undefined) return null;
  const contributions = loadCareItemContributions(sql, brandFactId);
  const base = loadCareItemBase(row, contributions);
  const projected = projectCareItem(base, contributions);
  const nextSourceJson = projected.primarySource === null ? null : careItemSourceToJson(projected.primarySource);
  const nextRevision = bumpRevision ? Math.max(1, num(row, "revision")) + 1 : Math.max(1, num(row, "revision"));
  const nextUpdatedAt = bumpRevision ? nowIso : maybeText(row, "updated_at");
  // 不清 later_until、不降級 state；使用者自己改過字時只更新出處，不動文字。
  sql.exec(
    `UPDATE brand_fact
        SET text = ?, source_json = ?, revision = ?, updated_at = ?
      WHERE brand_fact_id = ?`,
    base.humanEdited ? text(row, "text") : projected.text,
    nextSourceJson,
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
  const contributions = loadCareItemContributions(sql, factId);
  const base = loadCareItemBase(row, contributions);
  const projected = projectCareItem(base, contributions);
  const primaryProto = projected.primarySource === null ? null : careItemSourceToProto(projected.primarySource);
  const sourceProtos = projected.sources.map(careItemSourceToProto);
  return create(BrandFactSchema, {
    workspaceId,
    brandFactId: factId,
    brandId: text(row, "brand_id"),
    text: text(row, "text"),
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

export interface ApplyCustomerHopesInput {
  readonly draftId: string;
  readonly brandId: string;
  readonly dealId: string | null;
  readonly startedAt: string;
  readonly createdAt: string;
  readonly hopes: readonly PlanCustomerHope[];
  readonly newFactIdFor: (draftId: string, index: number) => string;
}

/**
 * 寫入會後草稿的客戶希望（票 #539）：
 * - 模型回 matchFactId 且 change 為 same／updated，且目標確實屬於這個 deal → 合併出處、不新建卡片。
 * - 目標不存在、不屬於這個 deal（含跨租戶／幻覺 id）、沒把握或重複配對 → 當新卡片建立。
 * - 舊卡片首次被合併時才把原貌存進 base_*；絕不自動改舊卡片。
 * - 同一個 draftId 重送（contribution_id 已存在）完全冪等。
 */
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
      const existingContribs = loadCareItemContributions(sql, targetId);
      // 舊卡（從來沒有 contribution 列）第一次被合併時，快照原貌供復原與比較會議時間。
      if (existingContribs.length === 0 && maybeText(targetRow, "base_text") === null) {
        const oldSourceJson = maybeText(targetRow, "source_json");
        const oldSource = parseBrandFactSourceJson(oldSourceJson);
        const oldOccurredAt =
          oldSource?.occurredAt !== undefined
            ? new Date(Number(oldSource.occurredAt.seconds) * 1_000 + Math.floor(oldSource.occurredAt.nanos / 1_000_000)).toISOString()
            : text(targetRow, "created_at");
        sql.exec(
          `UPDATE brand_fact
              SET base_text = ?, base_source_json = ?, base_occurred_at = ?
            WHERE brand_fact_id = ?`,
          text(targetRow, "text"),
          oldSourceJson,
          oldOccurredAt,
          targetId,
        );
      }
      const seq = nextCareItemSeq(sql);
      sql.exec(
        `INSERT INTO brand_fact_contribution
           (contribution_id, brand_fact_id, draft_id, deal_id, text, change_kind, quote, start_ms, end_ms,
            occurred_at, fact_seq, auto_state, undone_at, created_at)
         VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, NULL, ?)`,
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
    const source = create(BrandFactSourceSchema, {
      kind: BrandFactSourceKind.MEETING,
      draftId: input.draftId,
      quote,
      startMs: BigInt(startMs),
      endMs: BigInt(endMs),
      occurredAt: timestampFromDate(new Date(input.startedAt)),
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
      JSON.stringify(toJson(BrandFactSourceSchema, source)),
    );
    const seq = nextCareItemSeq(sql);
    sql.exec(
      `INSERT INTO brand_fact_contribution
         (contribution_id, brand_fact_id, draft_id, deal_id, text, change_kind, quote, start_ms, end_ms,
          occurred_at, fact_seq, auto_state, undone_at, created_at)
       VALUES (?, ?, ?, ?, ?, 'new', ?, ?, ?, ?, ?, ?, NULL, ?)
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
      WHERE draft_id = ? AND change_kind IN ('same', 'updated')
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
      const base = loadCareItemBase(factRow, contribs);
      if (canUndoCareItemContribution(base, contrib) === "conflict_human_modified") {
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
            WHERE draft_id = ? AND brand_fact_id = ? AND change_kind IN ('same', 'updated')`,
          draftId,
          itemId,
        )
      : rows(
          sql,
          `SELECT * FROM brand_fact_contribution
            WHERE draft_id = ? AND change_kind IN ('same', 'updated')`,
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
    const factRow = rows(sql, "SELECT * FROM brand_fact WHERE brand_fact_id = ?", factId)[0];
    if (factRow === undefined) continue;
    const allContribs = loadCareItemContributions(sql, factId);
    const base = loadCareItemBase(factRow, allContribs);
    const decision = canUndoCareItemContribution(base, contrib);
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
      const rawState = (factRow as Record<string, unknown>)["state"];
      const state = rawState === null || rawState === undefined ? BrandFactState.CONFIRMED : Number(rawState);
      if (state === BrandFactState.CONFIRMED || base.humanEdited) {
        sql.exec("UPDATE brand_fact SET draft_id = '', source_json = NULL WHERE brand_fact_id = ?", factId);
      } else {
        // 原場已刪、唯一撐著這張卡的更新也被復原：不留幽靈卡與失效出處。
        sql.exec("DELETE FROM brand_fact WHERE brand_fact_id = ?", factId);
      }
    }
    changed = true;
  }
  return { changed, kept, conflict, factIds };
}

/**
 * 刪掉某一場草稿時（票 #539）：
 * 移除那一場的出處；如果這張卡片還有別場的非復原出處撐著，卡片留下並重算出處與文字。
 * 回傳必須留下、不能被 DRAFT_ID_TABLES 整張刪掉的 brand_fact_id 集合。
 */
export function detachDraftFromCareItems(sql: SqlExecutor, draftId: string): Set<string> {
  const affected = new Set<string>();
  for (const row of rows(sql, "SELECT brand_fact_id FROM brand_fact_contribution WHERE draft_id = ?", draftId)) {
    affected.add(text(row, "brand_fact_id"));
  }
  for (const row of rows(sql, "SELECT brand_fact_id FROM brand_fact WHERE draft_id = ?", draftId)) {
    affected.add(text(row, "brand_fact_id"));
  }
  sql.exec("DELETE FROM brand_fact_contribution WHERE draft_id = ?", draftId);
  const kept = new Set<string>();
  const nowIso = new Date().toISOString();
  for (const factId of affected) {
    const factRow = rows(sql, "SELECT * FROM brand_fact WHERE brand_fact_id = ?", factId)[0];
    if (factRow === undefined) continue;
    const baseSource = parseBrandFactSourceJson(maybeText(factRow, "base_source_json"));
    if (baseSource?.draftId === draftId) {
      sql.exec("UPDATE brand_fact SET base_source_json = NULL WHERE brand_fact_id = ?", factId);
    }
    const remaining = loadCareItemContributions(sql, factId).filter((c) => !c.undone);
    const isLegacyBaseAlive =
      maybeText(factRow, "base_text") !== null &&
      text(factRow, "draft_id") !== draftId;
    if (remaining.length > 0 || isLegacyBaseAlive) {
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
  readonly draftId: string;
  readonly brandId: string;
  readonly dealId: string | null;
}

/**
 * 改歸某一份草稿（換商機或換品牌）時（票 #539）：
 * - 只有這一場撐著的卡片：整張跟著搬，保留 id、狀態與版本。
 * - 與其他場次共用的卡片：拆出這一場的出處搬到目標，原卡留在原案並重算標題與出處。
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
    const factRow = rows(sql, "SELECT * FROM brand_fact WHERE brand_fact_id = ?", factId)[0];
    if (factRow === undefined) continue;
    const allContribs = rows(sql, "SELECT * FROM brand_fact_contribution WHERE brand_fact_id = ?", factId);
    const mine = allContribs.filter((row) => text(row, "draft_id") === input.draftId);
    const others = allContribs.filter((row) => text(row, "draft_id") !== input.draftId && maybeText(row, "undone_at") === null);
    const baseSource = parseBrandFactSourceJson(maybeText(factRow, "base_source_json"));
    const otherBaseAlive =
      maybeText(factRow, "base_text") !== null &&
      text(factRow, "draft_id") !== input.draftId &&
      baseSource?.draftId !== input.draftId;
    const isShared = others.length > 0 || otherBaseAlive;

    if (!isShared) {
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

    // 共用卡片：只拆出這一場的出處到目標商機／品牌，原卡留在原案。
    mine.forEach((row, index) => {
      const contribId = text(row, "contribution_id");
      const undone = maybeText(row, "undone_at") !== null;
      if (undone) {
        sql.exec("DELETE FROM brand_fact_contribution WHERE contribution_id = ?", contribId);
        return;
      }
      const newFactId = `bfact_split_${input.draftId}_${index}_${contribId.replace(/[^A-Za-z0-9_]/g, "_")}`;
      const quote = text(row, "quote");
      const startMs = num(row, "start_ms");
      const endMs = num(row, "end_ms");
      const occurredAt = text(row, "occurred_at");
      const source = create(BrandFactSourceSchema, {
        kind: BrandFactSourceKind.MEETING,
        draftId: input.draftId,
        quote,
        startMs: BigInt(Math.max(0, startMs)),
        endMs: BigInt(Math.max(0, endMs)),
        occurredAt: timestampFromDate(new Date(occurredAt)),
      });
      sql.exec(
        `INSERT INTO brand_fact (brand_fact_id, draft_id, brand_id, text, pending_id, created_at, deal_id,
                                 state, source_json, confirmed_at, later_until, revision)
         VALUES (?, ?, ?, ?, NULL, ?, ?, ?, ?, NULL, NULL, 1)
         ON CONFLICT (brand_fact_id) DO UPDATE SET brand_id = excluded.brand_id, deal_id = excluded.deal_id`,
        newFactId,
        input.draftId,
        input.brandId,
        text(row, "text"),
        text(row, "created_at"),
        input.dealId,
        BrandFactState.CUSTOMER_HOPE,
        JSON.stringify(toJson(BrandFactSourceSchema, source)),
      );
      sql.exec(
        `UPDATE brand_fact_contribution
            SET brand_fact_id = ?, deal_id = ?, change_kind = 'new'
          WHERE contribution_id = ?`,
        newFactId,
        input.dealId,
        contribId,
      );
    });

    if (baseSource?.draftId === input.draftId) {
      sql.exec("UPDATE brand_fact SET base_source_json = NULL WHERE brand_fact_id = ?", factId);
    }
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
