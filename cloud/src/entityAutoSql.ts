/**
 * 票 #510：自動新建品牌與商機的 SQL 事實讀寫與交易內套用。
 * 所有決策都交給 `entityAutoFacts.ts` 的純函式；這裡只負責在單一交易內查事實與落帳。
 */
import { create } from "@bufbuild/protobuf";
import { timestampFromDate } from "@bufbuild/protobuf/wkt";

import {
  DraftAutoActionKind,
  DraftAutoActionSchema,
  type DraftAutoAction,
} from "../../contract/gen/ts/missy/v2/auto_action_pb.js";
import { DraftAutoState } from "../../contract/gen/ts/missy/v2/auto_state_pb.js";
import { DraftSimilarCandidateSchema, type DraftSimilarCandidate } from "../../contract/gen/ts/missy/v2/draft_pb.js";
import {
  DraftAssignmentSource,
  DraftAssignmentStatus,
  type DealStage,
} from "../../contract/gen/ts/missy/v2/deal_pb.js";
import { BrandFactState } from "../../contract/gen/ts/missy/v2/pending_pb.js";
import { ContactState } from "../../contract/gen/ts/missy/v2/contact_pb.js";
import { ExpectedCloseOrigin } from "../../contract/gen/ts/missy/v2/expected_close_pb.js";
import { TodoState } from "../../contract/gen/ts/missy/v2/todo_pb.js";
import { UNNAMED_BRAND_DISPLAY_NAME } from "./brands";
import { humanActedOnProgress, humanActedOnStage } from "./dealAutoFacts";
import { loadStored } from "./dealCloseView";
import { PROGRESS_DECISION_CONFIRM, PROGRESS_DECISION_KEEP, loadProgressItems } from "./dealProgressCandidates";
import { stageFactsOfDeal } from "./dealStageAuto";
import {
  planAutoEntityCreation,
  projectEntityAuto,
  visibleSimilarIds,
  type BrandAutoFact,
  type DealAutoFact,
  type EntityAutoState,
  type ExistingBrandInfo,
  type ExistingDealInfo,
  type ModelEntityProposal,
} from "./entityAutoFacts";
import { BrandId, DealId, RecordingId, brandIdFor } from "./ids";
import type { SqlExecutor } from "./migrations";
import { maybeText, num } from "./rows";

const entityProtoState = (state: EntityAutoState): DraftAutoState => {
  switch (state) {
    case "applied":
      return DraftAutoState.APPLIED;
    case "undone":
      return DraftAutoState.UNDONE;
    case "kept":
      return DraftAutoState.KEPT;
    case "superseded":
      return DraftAutoState.SUPERSEDED;
    case "unspecified":
      return DraftAutoState.UNSPECIFIED;
  }
};

export interface DraftEntityResolutionInput {
  readonly sql: SqlExecutor;
  readonly isBusiness: boolean;
  readonly requestedBrandId: BrandId | null;
  readonly requestedDealId: DealId | null;
  readonly fallbackBrandId: BrandId;
  readonly model: ModelEntityProposal;
  readonly visibleBrands: () => readonly ExistingBrandInfo[];
  readonly hasBrand?: (brandId: BrandId) => boolean;
  readonly insertBrand: (displayName: string, listed: boolean) => { readonly brandId: BrandId };
  readonly insertDeal: (brandId: BrandId, shortName: string, stage?: DealStage, imported?: boolean) => { readonly dealId: DealId };
  readonly ensureBrand: (brandId: BrandId) => void;
}

export interface DraftEntityResolution {
  readonly brandId: BrandId;
  readonly brandStatus: DraftAssignmentStatus;
  readonly brandSource: DraftAssignmentSource;
  readonly suggestedBrandName: string | null;
  readonly dealId: string | null;
  readonly confirmedDeal: boolean;
  readonly modelDealId: string | null;
  readonly dealStatus: DraftAssignmentStatus;
  readonly dealSource: DraftAssignmentSource;
  readonly suggestedDealShortName: string | null;
  readonly autoAssignmentState: number;
  readonly validDeals: readonly { readonly dealId: string; readonly brandId: string }[];
  readonly autoCreatedBrand: { readonly brandId: BrandId; readonly initialName: string; readonly fallbackBrandId: BrandId } | null;
  readonly autoCreatedDeal: { readonly dealId: DealId; readonly brandId: BrandId; readonly initialName: string } | null;
  readonly similarBrandIds: readonly string[];
  readonly similarDealIds: readonly string[];
  readonly heardBrandName: string;
  readonly heardDealName: string;
}

function loadExistingDeals(sql: SqlExecutor, brandId: string): ExistingDealInfo[] {
  return sql
    .exec("SELECT deal_id, brand_id, short_name FROM deal WHERE brand_id = ?", brandId)
    .toArray()
    .map((row) => ({
      dealId: maybeText(row, "deal_id") ?? "",
      brandId: maybeText(row, "brand_id") ?? "",
      shortName: maybeText(row, "short_name") ?? "",
    }));
}

/**
 * 必須在 `transactionSync` 內呼叫：重讀最新品牌與商機清單再決策，
 * 兩場談同一個新客戶的草稿同時到達時，第二場會看到第一場剛建好的品牌，不會建出重複的。
 */
export function resolveAndCreateDraftEntities(input: DraftEntityResolutionInput): DraftEntityResolution {
  const existingBrands = input.visibleBrands();
  // 先用所有可能用到的品牌（指定或模型挑的）把既有商機撈出來，供純函式決策。
  const candidateBrandIds = new Set<string>();
  if (input.requestedBrandId !== null) candidateBrandIds.add(input.requestedBrandId);
  if (typeof input.model.brandId === "string" && input.model.brandId.length > 0) candidateBrandIds.add(input.model.brandId);
  const existingDeals: ExistingDealInfo[] = [];
  for (const id of candidateBrandIds) existingDeals.push(...loadExistingDeals(input.sql, id));

  const plan = planAutoEntityCreation({
    isBusiness: input.isBusiness,
    requestedBrandId: input.requestedBrandId,
    requestedBrandExists: input.requestedBrandId !== null && input.hasBrand ? input.hasBrand(input.requestedBrandId) : undefined,
    requestedDealId: input.requestedDealId,
    existingBrands,
    existingDeals,
    model: input.model,
  });

  const heardBrandName = typeof input.model.suggestedBrandName === "string" ? input.model.suggestedBrandName.trim() : "";
  const heardDealName = typeof input.model.suggestedDealShortName === "string" ? input.model.suggestedDealShortName.trim() : "";

  let brandId: BrandId;
  let brandStatus: DraftAssignmentStatus;
  let brandSource: DraftAssignmentSource;
  let suggestedBrandName: string | null = null;
  let autoCreatedBrand: DraftEntityResolution["autoCreatedBrand"] = null;

  switch (plan.brand.kind) {
    case "existing":
      brandId = BrandId.trust(plan.brand.brandId);
      brandStatus = plan.brand.source === "human" ? DraftAssignmentStatus.CONFIRMED : DraftAssignmentStatus.SUGGESTED;
      brandSource = plan.brand.source === "human" ? DraftAssignmentSource.HUMAN : DraftAssignmentSource.MODEL;
      break;
    case "create": {
      const created = input.insertBrand(plan.brand.displayName, true);
      brandId = created.brandId;
      brandStatus = DraftAssignmentStatus.SUGGESTED;
      brandSource = DraftAssignmentSource.MODEL;
      autoCreatedBrand = { brandId, initialName: plan.brand.displayName, fallbackBrandId: input.fallbackBrandId };
      break;
    }
    case "similar":
    case "none":
      brandId = input.fallbackBrandId;
      brandStatus = DraftAssignmentStatus.UNASSIGNED;
      brandSource = DraftAssignmentSource.UNSPECIFIED;
      suggestedBrandName = plan.brand.kind === "similar" && heardBrandName.length > 0 ? heardBrandName : null;
      input.ensureBrand(input.fallbackBrandId);
      break;
  }

  let dealId: string | null = null;
  let confirmedDeal = false;
  let modelDealId: string | null = null;
  let dealStatus: DraftAssignmentStatus = DraftAssignmentStatus.UNASSIGNED;
  let dealSource: DraftAssignmentSource = DraftAssignmentSource.UNSPECIFIED;
  let suggestedDealShortName: string | null = null;
  let autoAssignmentState = 0;
  let autoCreatedDeal: DraftEntityResolution["autoCreatedDeal"] = null;

  switch (plan.deal.kind) {
    case "existing": {
      dealId = plan.deal.dealId;
      confirmedDeal = plan.deal.source === "human";
      const brandIdForDeals = plan.brand.kind === "existing" ? plan.brand.brandId : null;
      const brandDealIdSet = new Set(
        (brandIdForDeals === null ? [] : existingDeals.filter((d) => d.brandId === brandIdForDeals)).map((d) => d.dealId),
      );
      modelDealId =
        typeof input.model.dealId === "string" && brandDealIdSet.has(input.model.dealId)
          ? input.model.dealId
          : plan.deal.source === "model"
            ? plan.deal.dealId
            : null;
      dealStatus = confirmedDeal ? DraftAssignmentStatus.CONFIRMED : DraftAssignmentStatus.SUGGESTED;
      dealSource = confirmedDeal ? DraftAssignmentSource.HUMAN : DraftAssignmentSource.MODEL;
      autoAssignmentState = confirmedDeal ? 0 : 1;
      break;
    }
    case "create": {
      const created = input.insertDeal(brandId, plan.deal.shortName);
      dealId = created.dealId;
      dealStatus = DraftAssignmentStatus.SUGGESTED;
      dealSource = DraftAssignmentSource.MODEL;
      autoAssignmentState = 1;
      autoCreatedDeal = { dealId: created.dealId, brandId, initialName: plan.deal.shortName };
      break;
    }
    case "similar":
    case "none":
      suggestedDealShortName = plan.deal.kind === "similar" && heardDealName.length > 0 ? heardDealName : null;
      break;
  }

  const validDeals =
    plan.brand.kind === "none" || plan.brand.kind === "similar"
      ? []
      : loadExistingDeals(input.sql, brandId).map((deal) => ({ dealId: deal.dealId, brandId: deal.brandId }));

  return {
    brandId,
    brandStatus,
    brandSource,
    suggestedBrandName,
    dealId,
    confirmedDeal,
    modelDealId,
    dealStatus,
    dealSource,
    suggestedDealShortName,
    autoAssignmentState,
    validDeals,
    autoCreatedBrand,
    autoCreatedDeal,
    similarBrandIds: plan.similarBrandIds,
    similarDealIds: plan.similarDealIds,
    heardBrandName,
    heardDealName,
  };
}

/** 寫入這場草稿新建品牌／商機的事實紀錄與相近候選（必須在 `draft` 已寫入後、同一交易內呼叫）。 */
export function recordDraftAutoEntityFacts(sql: SqlExecutor, draftId: string, resolution: DraftEntityResolution): void {
  if (resolution.autoCreatedBrand !== null) {
    sql.exec(
      `INSERT OR IGNORE INTO draft_auto_brand (draft_id, brand_id, initial_name, fallback_brand_id, initial_revision, undone_at)
       VALUES (?, ?, ?, ?, 1, NULL)`,
      draftId,
      resolution.autoCreatedBrand.brandId,
      resolution.autoCreatedBrand.initialName,
      resolution.autoCreatedBrand.fallbackBrandId,
    );
  }
  if (resolution.autoCreatedDeal !== null) {
    sql.exec(
      `INSERT OR IGNORE INTO draft_auto_deal (draft_id, deal_id, brand_id, initial_name, initial_revision, undone_at)
       VALUES (?, ?, ?, ?, 1, NULL)`,
      draftId,
      resolution.autoCreatedDeal.dealId,
      resolution.autoCreatedDeal.brandId,
      resolution.autoCreatedDeal.initialName,
    );
  }
  for (const entityId of resolution.similarBrandIds) {
    sql.exec(
      `INSERT OR IGNORE INTO draft_similar_candidate (draft_id, kind, entity_id, heard_name) VALUES (?, 'brand', ?, ?)`,
      draftId,
      entityId,
      resolution.heardBrandName,
    );
  }
  for (const entityId of resolution.similarDealIds) {
    sql.exec(
      `INSERT OR IGNORE INTO draft_similar_candidate (draft_id, kind, entity_id, heard_name) VALUES (?, 'deal', ?, ?)`,
      draftId,
      entityId,
      resolution.heardDealName,
    );
  }
}

/** 讀取草稿還沒解決的相近品牌與商機候選（只回仍存在的實體，避免顯示已刪除的空選項）。 */
export function loadSimilarCandidates(
  sql: SqlExecutor,
  draftId: string,
): { readonly similarBrands: DraftSimilarCandidate[]; readonly similarDeals: DraftSimilarCandidate[] } {
  const rows = sql
    .exec("SELECT kind, entity_id FROM draft_similar_candidate WHERE draft_id = ? ORDER BY rowid", draftId)
    .toArray();
  const similarBrands: DraftSimilarCandidate[] = [];
  const similarDeals: DraftSimilarCandidate[] = [];
  for (const row of rows) {
    const kind = maybeText(row, "kind");
    const entityId = maybeText(row, "entity_id") ?? "";
    if (kind === "brand") {
      const brand = sql.exec("SELECT brand_id, display_name FROM brand WHERE brand_id = ?", entityId).toArray()[0];
      if (brand === undefined) continue;
      similarBrands.push(
        create(DraftSimilarCandidateSchema, {
          entityId,
          displayName: maybeText(brand, "display_name") ?? "",
        }),
      );
    } else if (kind === "deal") {
      const deal = sql
        .exec(
          `SELECT d.deal_id, d.short_name, d.brand_id, b.display_name AS brand_name
             FROM deal d JOIN brand b ON b.brand_id = d.brand_id
            WHERE d.deal_id = ?`,
          entityId,
        )
        .toArray()[0];
      if (deal === undefined) continue;
      similarDeals.push(
        create(DraftSimilarCandidateSchema, {
          entityId,
          displayName: maybeText(deal, "short_name") ?? "",
          brandId: maybeText(deal, "brand_id") ?? "",
          brandDisplayName: maybeText(deal, "brand_name") ?? "",
        }),
      );
    }
  }
  const draft = sql
    .exec("SELECT brand_id, brand_assignment_status, deal_id, assignment_status FROM draft WHERE draft_id = ?", draftId)
    .toArray()[0];
  if (draft === undefined) return { similarBrands: [], similarDeals: [] };
  const visible = visibleSimilarIds({
    brandUnresolved: num(draft, "brand_assignment_status") === DraftAssignmentStatus.UNASSIGNED,
    dealUnresolved: maybeText(draft, "deal_id") === null && num(draft, "assignment_status") === DraftAssignmentStatus.UNASSIGNED,
    brandId: maybeText(draft, "brand_id") ?? "",
    brandCandidateIds: similarBrands.map((candidate) => candidate.entityId),
    dealCandidates: similarDeals.map((candidate) => ({ dealId: candidate.entityId, brandId: candidate.brandId })),
  });
  return {
    similarBrands: similarBrands.filter((candidate) => visible.brandIds.includes(candidate.entityId)),
    similarDeals: similarDeals.filter((candidate) => visible.dealIds.includes(candidate.entityId)),
  };
}

function hasAny(sql: SqlExecutor, query: string, ...bindings: (string | number | null)[]): boolean {
  return sql.exec(query, ...bindings).toArray().length > 0;
}

function anyCheck(checks: readonly (() => boolean)[]): boolean {
  return checks.some((check) => check());
}

function loadDealAutoFact(sql: SqlExecutor, draftId: string): DealAutoFact | null {
  const row = sql.exec("SELECT * FROM draft_auto_deal WHERE draft_id = ?", draftId).toArray()[0];
  if (row === undefined) return null;
  const dealId = maybeText(row, "deal_id") ?? "";
  const brandId = maybeText(row, "brand_id") ?? "";
  const draft = sql.exec("SELECT deal_id, assignment_status FROM draft WHERE draft_id = ?", draftId).toArray()[0];
  const draftDealId = draft === undefined ? null : maybeText(draft, "deal_id");
  const draftStatus = draft === undefined ? 0 : num(draft, "assignment_status");
  const undone = maybeText(row, "undone_at") !== null;
  const deal = sql.exec("SELECT short_name, revision, stage_revision, notes_revision FROM deal WHERE deal_id = ?", dealId).toArray()[0];
  const currentExists = deal !== undefined;
  const draftSuperseded =
    !undone && (draftDealId !== dealId || draftStatus === DraftAssignmentStatus.CONFIRMED);

  let hasOtherUsage = false;
  let hasKeptDraftContent = false;
  if (currentExists) {
    hasOtherUsage =
      num(deal, "notes_revision") > 0 ||
      anyCheck([
        () => hasAny(sql, "SELECT 1 FROM draft WHERE deal_id = ? AND draft_id <> ? LIMIT 1", dealId, draftId),
        () => hasAny(sql, "SELECT 1 FROM brand_fact WHERE deal_id = ? AND draft_id <> ? LIMIT 1", dealId, draftId),
        () => hasAny(sql, "SELECT 1 FROM todo WHERE deal_id = ? AND draft_id <> ? LIMIT 1", dealId, draftId),
        () => hasAny(sql, "SELECT 1 FROM deal_update_suggestion WHERE deal_id = ? LIMIT 1", dealId),
        () => hasAny(sql, "SELECT 1 FROM deal_stage_human_change WHERE deal_id = ? LIMIT 1", dealId),
        () => hasAny(sql, "SELECT 1 FROM deal_progress_human WHERE deal_id = ? LIMIT 1", dealId),
        () => hasAny(sql, "SELECT 1 FROM deal_expected_close WHERE deal_id = ? AND (date IS NOT NULL OR previous_json IS NOT NULL OR set_seq > 0) LIMIT 1", dealId),
        () => hasAny(sql, "SELECT 1 FROM mail_record WHERE deal_id = ? LIMIT 1", dealId),
        () => hasAny(sql, "SELECT 1 FROM watch_rule WHERE deal_id = ? LIMIT 1", dealId),
        () => hasAny(sql, "SELECT 1 FROM imported_deal WHERE deal_id = ? LIMIT 1", dealId),
        () => hasAny(sql, "SELECT 1 FROM import_opportunity WHERE deal_id = ? LIMIT 1", dealId),
      ]);
    hasKeptDraftContent = anyCheck([
      () => hasAny(sql, "SELECT 1 FROM todo WHERE draft_id = ? AND deal_id = ? AND (auto_state IN (1, 3, 4) OR state <> ?) LIMIT 1", draftId, dealId, TodoState.SUGGESTED),
      () => hasAny(sql, "SELECT 1 FROM brand_fact WHERE draft_id = ? AND deal_id = ? AND (state = ? OR revision > 1) LIMIT 1", draftId, dealId, BrandFactState.CONFIRMED),
      () => hasAny(sql, "SELECT 1 FROM draft_progress_decision pd JOIN draft_progress_candidate pc ON pc.draft_id = pd.draft_id AND pc.item_id = pd.item_id WHERE pd.draft_id = ? AND pd.decision IN (1, 2) LIMIT 1", draftId),
      () => hasAny(sql, "SELECT 1 FROM draft_close_estimate WHERE draft_id = ? AND auto_state IN (1, 3) LIMIT 1", draftId),
      () => hasAny(sql, "SELECT 1 FROM deal_stage_change WHERE draft_id = ? AND deal_id = ? AND actor = 1 LIMIT 1", draftId, dealId),
    ]);
  }

  return {
    draftId,
    dealId,
    brandId,
    initialName: maybeText(row, "initial_name") ?? "",
    initialRevision: num(row, "initial_revision"),
    currentExists,
    currentName: deal === undefined ? "" : (maybeText(deal, "short_name") ?? ""),
    // 改階段時版號與階段版號一起加一（Missy 自己改也是），扣掉後只剩改名；人改階段另看 deal_stage_human_change。
    currentRevision: deal === undefined ? 0 : num(deal, "revision") - num(deal, "stage_revision"),
    draftSuperseded,
    undone,
    hasOtherUsage,
    hasKeptDraftContent,
  };
}

function loadBrandAutoFact(sql: SqlExecutor, draftId: string, exceptDealId: string | null): BrandAutoFact | null {
  const row = sql.exec("SELECT * FROM draft_auto_brand WHERE draft_id = ?", draftId).toArray()[0];
  if (row === undefined) return null;
  const brandId = maybeText(row, "brand_id") ?? "";
  const draft = sql.exec("SELECT brand_id, brand_assignment_status FROM draft WHERE draft_id = ?", draftId).toArray()[0];
  const draftBrandId = draft === undefined ? null : maybeText(draft, "brand_id");
  const draftStatus = draft === undefined ? 0 : num(draft, "brand_assignment_status");
  const undone = maybeText(row, "undone_at") !== null;
  const brand = sql.exec("SELECT display_name, revision, note FROM brand WHERE brand_id = ?", brandId).toArray()[0];
  const currentExists = brand !== undefined;
  const draftSuperseded =
    !undone && (draftBrandId !== brandId || draftStatus === DraftAssignmentStatus.CONFIRMED);

  let hasOtherUsage = false;
  let hasUserTouchedDraftFact = false;
  if (currentExists) {
    hasOtherUsage = anyCheck([
      () => hasAny(sql, "SELECT 1 FROM deal WHERE brand_id = ? AND deal_id <> ? LIMIT 1", brandId, exceptDealId ?? ""),
      () => hasAny(sql, "SELECT 1 FROM draft WHERE brand_id = ? AND draft_id <> ? LIMIT 1", brandId, draftId),
      () => hasAny(sql, "SELECT 1 FROM brand_fact WHERE brand_id = ? AND draft_id <> ? LIMIT 1", brandId, draftId),
      () => hasAny(sql, "SELECT 1 FROM contact_brand cb JOIN contact c ON c.contact_id = cb.contact_id WHERE cb.brand_id = ? AND c.state = ? LIMIT 1", brandId, ContactState.ACTIVE),
      () => hasAny(sql, "SELECT 1 FROM watch_rule WHERE brand_id = ? LIMIT 1", brandId),
      () => hasAny(sql, "SELECT 1 FROM mail_record WHERE brand_id = ? LIMIT 1", brandId),
      () => hasAny(sql, "SELECT 1 FROM mail_sender_choice WHERE brand_id = ? LIMIT 1", brandId),
      // 「以後別再問」是使用者在這個品牌上的設定；移除單張待辦寫的 projection: 列不算。
      () => hasAny(sql, "SELECT 1 FROM suppression WHERE brand_id = ? AND question_key NOT LIKE 'projection:%' LIMIT 1", brandId),
    ]);
    hasUserTouchedDraftFact = hasAny(
      sql,
      "SELECT 1 FROM brand_fact WHERE draft_id = ? AND brand_id = ? AND (state = ? OR revision > 1) LIMIT 1",
      draftId,
      brandId,
      BrandFactState.CONFIRMED,
    );
  }

  return {
    draftId,
    brandId,
    initialName: maybeText(row, "initial_name") ?? "",
    fallbackBrandId: maybeText(row, "fallback_brand_id") ?? "",
    initialRevision: num(row, "initial_revision"),
    currentExists,
    currentName: brand === undefined ? "" : (maybeText(brand, "display_name") ?? ""),
    currentRevision: brand === undefined ? 0 : num(brand, "revision"),
    currentNote: brand === undefined ? "" : (maybeText(brand, "note") ?? ""),
    draftSuperseded,
    undone,
    hasOtherUsage,
    hasUserTouchedDraftFact,
  };
}

/** 是否有尚未復原的自動新建品牌／商機，或由模型自動歸入的既有品牌（讓復原端點能直接處理）。 */
export function hasActiveAutoEntity(sql: SqlExecutor, draftId: string): boolean {
  return hasAny(
    sql,
    `SELECT 1 FROM draft_auto_brand WHERE draft_id = ?1 AND undone_at IS NULL
     UNION ALL SELECT 1 FROM draft_auto_deal WHERE draft_id = ?1 AND undone_at IS NULL
     UNION ALL SELECT 1 FROM draft WHERE draft_id = ?1 AND brand_assignment_status = ?2 AND brand_assignment_source = ?3
     LIMIT 1`,
    draftId,
    DraftAssignmentStatus.SUGGESTED,
    DraftAssignmentSource.MODEL,
  );
}

/** 產生草稿上的 `CREATE_BRAND` 與 `CREATE_DEAL` 自動項目。 */
export function autoEntityActions(sql: SqlExecutor, draftId: string): DraftAutoAction[] {
  const deal = loadDealAutoFact(sql, draftId);
  const brand = loadBrandAutoFact(sql, draftId, deal?.dealId ?? null);
  if (brand === null && deal === null) return [];
  const draft = sql.exec("SELECT started_at, created_at FROM draft WHERE draft_id = ?", draftId).toArray()[0];
  const atIso = draft === undefined ? new Date(0).toISOString() : (maybeText(draft, "started_at") ?? maybeText(draft, "created_at") ?? new Date(0).toISOString());
  const occurredAt = timestampFromDate(new Date(atIso));
  const projected = projectEntityAuto({ brand, deal, undoRequested: false });
  const actions: DraftAutoAction[] = [];
  if (brand !== null && projected.brandState !== "unspecified") {
    actions.push(
      create(DraftAutoActionSchema, {
        kind: DraftAutoActionKind.CREATE_BRAND,
        draftId,
        itemId: brand.brandId,
        quote: "",
        occurredAt,
        state: entityProtoState(projected.brandState),
        dealId: "",
        value: { case: "text", value: brand.currentExists ? brand.currentName : brand.initialName },
      }),
    );
  }
  if (deal !== null && projected.dealState !== "unspecified") {
    actions.push(
      create(DraftAutoActionSchema, {
        kind: DraftAutoActionKind.CREATE_DEAL,
        draftId,
        itemId: deal.brandId,
        quote: "",
        occurredAt,
        state: entityProtoState(projected.dealState),
        dealId: deal.dealId,
        value: { case: "text", value: deal.currentExists ? deal.currentName : deal.initialName },
      }),
    );
  }
  return actions;
}

export interface EntityAutoUndoOutcome {
  readonly changed: boolean;
  readonly keptCount: number;
  readonly removedBrandId: string;
  readonly removedDealId: string;
  /** 票 #577：既有品牌退回未歸時的新品牌 id（供呼叫端清掉信稿自動收件人 Email）。 */
  readonly revertedToBrandId: string;
  /** 票 #577：既有品牌連同解綁的原商機 id（供呼叫端回傳最新商機快照以清掉手機快取殘影）。 */
  readonly revertedFromDealId: string;
}

const NO_REVERT = { reverted: false, revertedToBrandId: "", revertedFromDealId: "" } as const;

/**
 * 票 #577：這一場的階段、推進或成交日有沒有被人確認過、改過。
 * Missy 自己填的、沒變的、被後一場取代的都不算；那些不能擋住解除歸屬。
 */
function hasHumanKeptDealFields(sql: SqlExecutor, draftId: string, dealId: string | null): boolean {
  if (
    anyCheck([
      () =>
        hasAny(
          sql,
          "SELECT 1 FROM draft_progress_decision WHERE draft_id = ? AND decision IN (?, ?) LIMIT 1",
          draftId,
          PROGRESS_DECISION_CONFIRM,
          PROGRESS_DECISION_KEEP,
        ),
      () =>
        hasAny(sql, "SELECT 1 FROM draft_close_estimate WHERE draft_id = ? AND auto_state = ? LIMIT 1", draftId, DraftAutoState.KEPT),
    ])
  ) {
    return true;
  }
  if (dealId === null) return false;
  if (humanActedOnStage(stageFactsOfDeal(sql, dealId), draftId)) return true;
  if ([...loadProgressItems(sql, dealId).values()].some((data) => humanActedOnProgress(data.facts, draftId))) return true;
  // 成交日：按過「改用」或「就用這天」，依據會掛著這一場；之後再改一次時它在上一版。
  const stored = loadStored(sql, dealId);
  return [stored, stored.previous].some(
    (value) => value?.origin === ExpectedCloseOrigin.HUMAN && value.basis?.draftId === draftId,
  );
}

/**
 * 票 #577：當草稿是模型自動歸入「既有品牌」（沒有 `draft_auto_brand` 列）且這次復原後
 * 沒有留下任何待辦、事實或已確認內容時，把草稿退回未歸（不刪既有品牌／商機），避免殘影。
 */
function revertModelAssignedExistingBrand(
  sql: SqlExecutor,
  draftId: string,
  nowIso: string,
  keptDealContent: boolean,
): { readonly reverted: boolean; readonly revertedToBrandId: string; readonly revertedFromDealId: string } {
  if (keptDealContent) return NO_REVERT;
  const draft = sql
    .exec(
      `SELECT recording_id, brand_id, brand_assignment_status, brand_assignment_source, deal_id, assignment_status
         FROM draft WHERE draft_id = ?`,
      draftId,
    )
    .toArray()[0];
  if (draft === undefined) return NO_REVERT;
  if (
    num(draft, "brand_assignment_status") !== DraftAssignmentStatus.SUGGESTED ||
    num(draft, "brand_assignment_source") !== DraftAssignmentSource.MODEL
  ) {
    return NO_REVERT;
  }
  if (num(draft, "assignment_status") === DraftAssignmentStatus.CONFIRMED) return NO_REVERT;
  const recordingId = RecordingId.parse(maybeText(draft, "recording_id") ?? "");
  if (recordingId === null) return NO_REVERT;
  const fallback = brandIdFor(recordingId);
  const oldBrandId = maybeText(draft, "brand_id") ?? "";
  const oldDealId = maybeText(draft, "deal_id");
  const hasKeptTodo = hasAny(
    sql,
    "SELECT 1 FROM todo WHERE draft_id = ? AND (state <> ? OR auto_state IN (3, 4)) LIMIT 1",
    draftId,
    TodoState.SUGGESTED,
  );
  const hasKeptFact = hasAny(
    sql,
    "SELECT 1 FROM brand_fact WHERE draft_id = ? AND (state = ? OR revision > 1) LIMIT 1",
    draftId,
    BrandFactState.CONFIRMED,
  );
  if (hasKeptTodo || hasKeptFact || hasHumanKeptDealFields(sql, draftId, oldDealId)) return NO_REVERT;

  sql.exec(
    `INSERT OR IGNORE INTO brand (brand_id, display_name, revision, created_at, updated_at, listed)
     VALUES (?, ?, 1, ?, ?, 0)`,
    fallback,
    UNNAMED_BRAND_DISPLAY_NAME,
    nowIso,
    nowIso,
  );
  if (oldDealId !== null) {
    sql.exec(
      `UPDATE draft SET brand_id = ?, brand_assignment_status = ?, brand_assignment_source = ?,
                        deal_id = NULL, assignment_status = ?, assignment_source = ?, auto_assignment_state = 2
        WHERE draft_id = ?`,
      fallback,
      DraftAssignmentStatus.UNASSIGNED,
      DraftAssignmentSource.UNSPECIFIED,
      DraftAssignmentStatus.UNASSIGNED,
      DraftAssignmentSource.UNSPECIFIED,
      draftId,
    );
  } else {
    sql.exec(
      `UPDATE draft SET brand_id = ?, brand_assignment_status = ?, brand_assignment_source = ?
        WHERE draft_id = ?`,
      fallback,
      DraftAssignmentStatus.UNASSIGNED,
      DraftAssignmentSource.UNSPECIFIED,
      draftId,
    );
  }
  sql.exec(
    "UPDATE todo SET deal_id = NULL WHERE draft_id = ? AND state = ? AND auto_state = 2 AND deal_id IS NOT NULL",
    draftId,
    TodoState.SUGGESTED,
  );
  sql.exec(
    "UPDATE brand_fact SET brand_id = ?, deal_id = NULL WHERE draft_id = ? AND brand_id = ? AND state <> ? AND revision = 1",
    fallback,
    draftId,
    oldBrandId,
    BrandFactState.CONFIRMED,
  );
  return { reverted: true, revertedToBrandId: fallback, revertedFromDealId: oldDealId ?? "" };
}

/**
 * 在待辦／推進／階段／預期成交日復原之後呼叫：
 * 依當下真實使用狀況決定刪除空商機／空品牌，或留下使用者改過／加過內容的實體。
 */
export function applyEntityAutoUndo(
  sql: SqlExecutor,
  draftId: string,
  nowIso = new Date().toISOString(),
  keptDealContent = false,
): EntityAutoUndoOutcome {
  const deal = loadDealAutoFact(sql, draftId);
  const brand = loadBrandAutoFact(sql, draftId, deal?.dealId ?? null);
  if (brand === null && deal === null) {
    const reverted = revertModelAssignedExistingBrand(sql, draftId, nowIso, keptDealContent);
    return {
      changed: reverted.reverted,
      keptCount: 0,
      removedBrandId: "",
      removedDealId: "",
      revertedToBrandId: reverted.revertedToBrandId,
      revertedFromDealId: reverted.revertedFromDealId,
    };
  }
  const decision = projectEntityAuto({ brand, deal, undoRequested: true });
  let removedDealId = "";
  let removedBrandId = "";

  if (deal !== null && decision.deleteDeal) {
    sql.exec(
      `UPDATE draft SET deal_id = NULL, assignment_status = ?, assignment_source = ?,
                        auto_assignment_state = 2, suggested_short_name = ?
        WHERE draft_id = ? AND deal_id = ?`,
      DraftAssignmentStatus.UNASSIGNED,
      DraftAssignmentSource.UNSPECIFIED,
      deal.initialName,
      draftId,
      deal.dealId,
    );
    sql.exec("UPDATE todo SET deal_id = NULL WHERE draft_id = ? AND deal_id = ?", draftId, deal.dealId);
    sql.exec("UPDATE brand_fact SET deal_id = NULL WHERE draft_id = ? AND deal_id = ?", draftId, deal.dealId);
    sql.exec("DELETE FROM deal_stage_base WHERE deal_id = ?", deal.dealId);
    sql.exec("DELETE FROM deal_stage_change WHERE deal_id = ? AND actor <> 1", deal.dealId);
    sql.exec("DELETE FROM deal_progress_base WHERE deal_id = ?", deal.dealId);
    sql.exec("DELETE FROM deal_progress WHERE deal_id = ?", deal.dealId);
    sql.exec("DELETE FROM deal_progress_state WHERE deal_id = ?", deal.dealId);
    sql.exec("DELETE FROM deal_expected_close WHERE deal_id = ?", deal.dealId);
    sql.exec("DELETE FROM deal_close_dismissed WHERE deal_id = ?", deal.dealId);
    sql.exec("DELETE FROM deal WHERE deal_id = ?", deal.dealId);
    removedDealId = deal.dealId;
  } else if (deal !== null && decision.keepDeal) {
    // 使用者動過或加了東西：保留商機與資料，只標草稿已復原（state 投影為 KEPT）。
    sql.exec("UPDATE draft SET auto_assignment_state = 2 WHERE draft_id = ? AND deal_id = ?", draftId, deal.dealId);
  }
  if (deal !== null && decision.markDealUndone) {
    sql.exec("UPDATE draft_auto_deal SET undone_at = ? WHERE draft_id = ? AND undone_at IS NULL", nowIso, draftId);
  }

  if (brand !== null && decision.deleteBrand) {
    const fallback = brand.fallbackBrandId;
    sql.exec(
      `INSERT OR IGNORE INTO brand (brand_id, display_name, revision, created_at, updated_at, listed)
       VALUES (?, ?, 1, ?, ?, 0)`,
      fallback,
      UNNAMED_BRAND_DISPLAY_NAME,
      nowIso,
      nowIso,
    );
    sql.exec(
      `UPDATE draft SET brand_id = ?, brand_assignment_status = ?, brand_assignment_source = ?,
                        suggested_brand_name = ?
        WHERE draft_id = ? AND brand_id = ?`,
      fallback,
      DraftAssignmentStatus.UNASSIGNED,
      DraftAssignmentSource.UNSPECIFIED,
      brand.initialName,
      draftId,
      brand.brandId,
    );
    sql.exec("UPDATE brand_fact SET brand_id = ? WHERE draft_id = ? AND brand_id = ?", fallback, draftId, brand.brandId);
    sql.exec("DELETE FROM brand WHERE brand_id = ?", brand.brandId);
    removedBrandId = brand.brandId;
  }
  if (brand !== null && decision.markBrandUndone) {
    sql.exec("UPDATE draft_auto_brand SET undone_at = ? WHERE draft_id = ? AND undone_at IS NULL", nowIso, draftId);
  }

  // 新建的商機因為別場也在用而留下時，這一場照樣解除歸屬；改過名才算使用者認了它。
  const renamedDealKept =
    deal !== null && deal.currentExists && !decision.deleteDeal && deal.currentRevision !== deal.initialRevision;
  const revertedExistingBrand =
    brand === null && !renamedDealKept
      ? revertModelAssignedExistingBrand(sql, draftId, nowIso, keptDealContent)
      : NO_REVERT;

  return {
    changed: decision.changed || revertedExistingBrand.reverted,
    keptCount: decision.keptCount,
    removedBrandId,
    removedDealId,
    revertedToBrandId: revertedExistingBrand.revertedToBrandId,
    revertedFromDealId: revertedExistingBrand.revertedFromDealId,
  };
}
