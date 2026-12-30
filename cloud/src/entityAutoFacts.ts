/**
 * 票 #510：自動新建品牌與商機的純決策與事實投影。
 * 這個檔案不碰 SQL／protobuf；所有寫入與復原都只記事實，再由這裡的純函式算結果。
 */

import { MAX_BRAND_DISPLAY_NAME_CHARS, normalizeBrandDisplayName } from "./brands";
import { MAX_DEAL_SHORT_NAME_CHARS, normalizeDealShortName } from "./deals";

export type EntityAutoState = "unspecified" | "applied" | "undone" | "kept" | "superseded";

export interface ExistingBrandInfo {
  readonly brandId: string;
  readonly displayName: string;
}

export interface ExistingDealInfo {
  readonly dealId: string;
  readonly brandId: string;
  readonly shortName: string;
}

export interface ModelEntityProposal {
  readonly brandId?: string | null | undefined;
  readonly suggestedBrandName?: string | null | undefined;
  readonly similarBrandIds?: readonly string[] | undefined;
  readonly dealId?: string | null | undefined;
  readonly suggestedDealShortName?: string | null | undefined;
  readonly similarDealIds?: readonly string[] | undefined;
}

export type BrandPlanDecision =
  | { readonly kind: "existing"; readonly brandId: string; readonly source: "human" | "model" }
  | { readonly kind: "create"; readonly displayName: string }
  | { readonly kind: "similar"; readonly candidateIds: readonly string[] }
  | { readonly kind: "none" };

export type DealPlanDecision =
  | { readonly kind: "existing"; readonly dealId: string; readonly source: "human" | "model" }
  | { readonly kind: "create"; readonly shortName: string }
  | { readonly kind: "similar"; readonly candidateIds: readonly string[] }
  | { readonly kind: "none" };

export interface AutoEntityPlan {
  readonly brand: BrandPlanDecision;
  readonly deal: DealPlanDecision;
  readonly similarBrandIds: readonly string[];
  readonly similarDealIds: readonly string[];
}

/** 模型用它指「這場的新商機」，它還沒有 id 可以填（待辦的 dealId；真模型也會填到整場的 dealId）。 */
export const NEW_DEAL_REF = "new";

const GENERIC_SHARED = new Set([
  "未命名",
  "未知",
  "不詳",
  "無",
  "暫無",
  "待確認",
  "待定",
  "待補",
  "其他",
  "一般",
  "預設",
  "他們",
  "我們",
  "對方",
  "這邊",
  "那邊",
  "這家",
  "那家",
  "unnamed",
  "unknown",
  "untitled",
  "tbd",
  "n/a",
  "na",
  "none",
  "null",
  "other",
  "default",
]);

const GENERIC_BRAND_NAMES = new Set([
  ...GENERIC_SHARED,
  "客戶",
  "新客戶",
  "某客戶",
  "這家客戶",
  "那家客戶",
  "客戶端",
  "客戶窗口",
  "窗口",
  "品牌",
  "新品牌",
  "某品牌",
  "未命名品牌",
  "未知品牌",
  "公司",
  "新公司",
  "某公司",
  "貴公司",
  "本公司",
  "對方公司",
  "廠商",
  "新廠商",
  "某廠商",
  "店家",
  "新店家",
  "某店家",
  "業主",
  "甲方",
  "乙方",
  "client",
  "newclient",
  "customer",
  "newcustomer",
  "brand",
  "newbrand",
  "company",
  "newcompany",
  "vendor",
  "window",
]);

const GENERIC_DEAL_NAMES = new Set([
  ...GENERIC_SHARED,
  "商機",
  "新商機",
  "未命名商機",
  "未知商機",
  "專案",
  "新專案",
  "某專案",
  "合作",
  "新合作",
  "合作案",
  "新合作案",
  "客戶合作",
  "新客戶專案",
  "業務案",
  "採購案",
  "報價案",
  "deal",
  "newdeal",
  "project",
  "newproject",
  "opportunity",
  "newopportunity",
]);

const PLACEHOLDER_PATTERNS: readonly RegExp[] = [
  /^(?:新)?客戶[a-z0-9甲乙丙丁戊己庚辛一二三四五六七八九十]+$/iu,
  /^[a-z0-9甲乙丙丁]客戶$/iu,
  /^(?:新)?品牌[a-z0-9甲乙丙丁戊己庚辛一二三四五六七八九十]+$/iu,
  /^(?:新)?公司[a-z0-9甲乙丙丁戊己庚辛一二三四五六七八九十]+$/iu,
  /^(?:新)?商機[a-z0-9甲乙丙丁戊己庚辛一二三四五六七八九十]+$/iu,
  // 使用者口中的「案子」「新案」「這個案子」「案子2」；用字元組寫，因為「商機」以外的叫法不能出現在字串裡（票 #368）。
  /^(?:新|這個?)?案[子件]?[a-z0-9甲乙丙丁戊己庚辛一二三四五六七八九十]*$/iu,
  /^(?:新)?專案[a-z0-9甲乙丙丁戊己庚辛一二三四五六七八九十]+$/iu,
  /^未命名/,
  /^未知/,
  /^待確認/,
  /^待補/,
  /^unnamed/i,
  /^unknown/i,
  /^untitled/i,
];

const CORPORATE_SUFFIXES: readonly string[] = [
  "股份有限公司",
  "企業有限公司",
  "科技有限公司",
  "實業有限公司",
  "貿易有限公司",
  "有限公司",
  "企業社",
  "工作室",
  "商行",
  "集團",
  "corporation",
  "limited",
  "co.,ltd.",
  "co.,ltd",
  "co.ltd.",
  "co.ltd",
  "inc.",
  "inc",
  "corp.",
  "corp",
  "llc",
  "ltd.",
  "ltd",
];

const stripPunct = (value: string): string =>
  value.normalize("NFKC").toLowerCase().replace(/[\s\p{P}\p{S}]/gu, "");

const hasRealLetter = (value: string): boolean => /[\p{L}\u4e00-\u9fff]/u.test(value);

const isAsciiOnly = (value: string): boolean => /^[\x00-\x7f]+$/.test(value);

/** 去除頭尾空白、大小寫統一、去掉常見公司尾綴與標點，只供相似度比對用，不當成顯示名稱。 */
export function normalizeEntityCompareName(raw: string): string {
  let value = raw.normalize("NFKC").toLowerCase().trim();
  let changed = true;
  while (changed && value.length > 0) {
    changed = false;
    const trimmed = value.replace(/[\s.,，。()（）]+$/gu, "");
    if (trimmed !== value) {
      value = trimmed;
      changed = true;
    }
    for (const suffix of CORPORATE_SUFFIXES) {
      if (value.length > suffix.length && value.endsWith(suffix)) {
        value = value.slice(0, value.length - suffix.length);
        changed = true;
        break;
      }
    }
  }
  return stripPunct(value);
}

/** 判斷是不是「聽不出名字時硬填的泛稱／佔位名稱」。 */
export function isGenericEntityName(raw: string, kind: "brand" | "deal"): boolean {
  const checked = kind === "brand" ? normalizeBrandDisplayName(raw) : normalizeDealShortName(raw);
  if (!checked.ok) return true;
  const max = kind === "brand" ? MAX_BRAND_DISPLAY_NAME_CHARS : MAX_DEAL_SHORT_NAME_CHARS;
  if ([...checked.value].length > max) return true;
  const compact = stripPunct(checked.value);
  if (compact.length === 0 || !hasRealLetter(compact)) return true;
  const table = kind === "brand" ? GENERIC_BRAND_NAMES : GENERIC_DEAL_NAMES;
  if (table.has(compact)) return true;
  if (PLACEHOLDER_PATTERNS.some((pattern) => pattern.test(compact))) return true;
  return false;
}

function editDistance(left: string, right: string): number {
  const a = [...left];
  const b = [...right];
  const prev = Array.from({ length: b.length + 1 }, (_, i) => i);
  const curr = new Array<number>(b.length + 1).fill(0);
  for (let i = 1; i <= a.length; i += 1) {
    curr[0] = i;
    for (let j = 1; j <= b.length; j += 1) {
      const cost = a[i - 1] === b[j - 1] ? 0 : 1;
      curr[j] = Math.min(curr[j - 1]! + 1, prev[j]! + 1, prev[j - 1]! + cost);
    }
    for (let j = 0; j <= b.length; j += 1) prev[j] = curr[j]!;
  }
  return prev[b.length]!;
}

/** 判斷兩個正規化後的名稱是否高度相近（完全相同、去尾綴相同、包含、或極短編輯距離）。 */
export function areEntityNamesSimilar(candidateRaw: string, existingRaw: string): boolean {
  const candidate = normalizeEntityCompareName(candidateRaw);
  const existing = normalizeEntityCompareName(existingRaw);
  if (candidate.length === 0 || existing.length === 0) return false;
  if (candidate === existing) return true;
  const shorter = candidate.length <= existing.length ? candidate : existing;
  const longer = candidate.length <= existing.length ? existing : candidate;
  const minContainLen = isAsciiOnly(shorter) ? 3 : 2;
  if ([...shorter].length >= minContainLen && longer.includes(shorter)) return true;
  const maxLen = Math.max([...candidate].length, [...existing].length);
  const minLen = Math.min([...candidate].length, [...existing].length);
  if (minLen >= 3) {
    const dist = editDistance(candidate, existing);
    const limit = maxLen >= 6 ? 2 : 1;
    if (dist <= limit && dist / maxLen <= 0.34) return true;
  }
  return false;
}

/** 在現有清單中找出與建議名稱相近的 id（依原順序去重）。 */
export function findSimilarEntityIds<T>(
  candidateName: string,
  items: readonly T[],
  idOf: (item: T) => string,
  nameOf: (item: T) => string,
): string[] {
  const ids: string[] = [];
  const seen = new Set<string>();
  for (const item of items) {
    const id = idOf(item);
    if (seen.has(id)) continue;
    if (areEntityNamesSimilar(candidateName, nameOf(item))) {
      seen.add(id);
      ids.push(id);
    }
  }
  return ids;
}

function uniqueValidIds(rawIds: readonly string[] | undefined, validIds: ReadonlySet<string>): string[] {
  if (!rawIds || rawIds.length === 0) return [];
  const out: string[] = [];
  const seen = new Set<string>();
  for (const raw of rawIds) {
    const id = raw.trim();
    if (id.length === 0 || !validIds.has(id) || seen.has(id)) continue;
    seen.add(id);
    out.push(id);
  }
  return out;
}

/** 單一純函式決定這場草稿要配對既有、新建、列出相近選項，或不建。 */
export function planAutoEntityCreation(input: {
  readonly isBusiness: boolean;
  readonly requestedBrandId: string | null;
  /** 本帳號品牌表裡確實存在該品牌（含尚未進清單的備用品牌列）。 */
  readonly requestedBrandExists?: boolean | undefined;
  readonly requestedDealId: string | null;
  readonly existingBrands: readonly ExistingBrandInfo[];
  readonly existingDeals: readonly ExistingDealInfo[];
  readonly model: ModelEntityProposal;
}): AutoEntityPlan {
  if (!input.isBusiness) {
    return {
      brand: { kind: "none" },
      deal: { kind: "none" },
      similarBrandIds: [],
      similarDealIds: [],
    };
  }
  const brandIds = new Set(input.existingBrands.map((brand) => brand.brandId));
  let brand: BrandPlanDecision;
  let similarBrandIds: string[] = [];
  if (input.requestedBrandId !== null && (input.requestedBrandExists ?? brandIds.has(input.requestedBrandId))) {
    brand = { kind: "existing", brandId: input.requestedBrandId, source: "human" };
  } else if (typeof input.model.brandId === "string" && input.model.brandId.length > 0) {
    if (!brandIds.has(input.model.brandId)) {
      // 模型填了不存在或別帳號的 brandId → 不信任這組欄位，連同 suggestedBrandName 一起丟掉。
      brand = { kind: "none" };
    } else {
      const otherSimilar = uniqueValidIds(input.model.similarBrandIds, brandIds).filter((id) => id !== input.model.brandId);
      if (otherSimilar.length > 0) {
        // 模型同時指出還有別的可能既有品牌 → 不硬歸，照舊列選項。
        similarBrandIds = [input.model.brandId, ...otherSimilar];
        brand = { kind: "similar", candidateIds: similarBrandIds };
      } else {
        brand = { kind: "existing", brandId: input.model.brandId, source: "model" };
      }
    }
  } else {
    const modelSimilar = uniqueValidIds(input.model.similarBrandIds, brandIds);
    if (modelSimilar.length > 0) {
      similarBrandIds = modelSimilar;
      brand = { kind: "similar", candidateIds: modelSimilar };
    } else {
      const rawBrandName = typeof input.model.suggestedBrandName === "string" ? input.model.suggestedBrandName.trim() : "";
      if (rawBrandName.length === 0 || isGenericEntityName(rawBrandName, "brand")) {
        brand = { kind: "none" };
      } else {
        const fuzzy = findSimilarEntityIds(
          rawBrandName,
          input.existingBrands,
          (item) => item.brandId,
          (item) => item.displayName,
        );
        if (fuzzy.length > 0) {
          similarBrandIds = fuzzy;
          brand = { kind: "similar", candidateIds: fuzzy };
        } else {
          brand = { kind: "create", displayName: rawBrandName };
        }
      }
    }
  }

  if (brand.kind === "none" || brand.kind === "similar") {
    return { brand, deal: { kind: "none" }, similarBrandIds, similarDealIds: [] };
  }

  const brandDeals = brand.kind === "existing" ? input.existingDeals.filter((deal) => deal.brandId === brand.brandId) : [];
  const dealIds = new Set(brandDeals.map((deal) => deal.dealId));
  let deal: DealPlanDecision;
  let similarDealIds: string[] = [];

  if (brand.kind === "existing" && brand.source === "human" && input.requestedDealId !== null && dealIds.has(input.requestedDealId)) {
    deal = { kind: "existing", dealId: input.requestedDealId, source: "human" };
  } else if (typeof input.model.dealId === "string" && input.model.dealId.length > 0 && input.model.dealId !== NEW_DEAL_REF) {
    if (brand.kind === "existing" && dealIds.has(input.model.dealId)) {
      deal = { kind: "existing", dealId: input.model.dealId, source: "model" };
    } else {
      // 模型填了不存在或別品牌的 dealId → 不自動建新商機，退回未歸。
      deal = { kind: "none" };
    }
  } else {
    const modelSimilarDeals = uniqueValidIds(input.model.similarDealIds, dealIds);
    if (brand.kind === "existing" && modelSimilarDeals.length > 0) {
      similarDealIds = modelSimilarDeals;
      deal = { kind: "similar", candidateIds: modelSimilarDeals };
    } else {
      const rawShortName = typeof input.model.suggestedDealShortName === "string" ? input.model.suggestedDealShortName.trim() : "";
      if (rawShortName.length === 0 || isGenericEntityName(rawShortName, "deal")) {
        deal = { kind: "none" };
      } else {
        const fuzzyDeals =
          brand.kind === "existing"
            ? findSimilarEntityIds(
                rawShortName,
                brandDeals,
                (item) => item.dealId,
                (item) => item.shortName,
              )
            : [];
        if (fuzzyDeals.length > 0) {
          similarDealIds = fuzzyDeals;
          deal = { kind: "similar", candidateIds: fuzzyDeals };
        } else {
          deal = { kind: "create", shortName: rawShortName };
        }
      }
    }
  }

  return { brand, deal, similarBrandIds, similarDealIds };
}

// ---------------------------------------------------------------- 相近選項還要不要問

/**
 * 相近選項只在「那一層還沒解決」時留著：品牌還沒定才問品牌；商機還沒定、
 * 而且候選屬於目前品牌才問商機。選好或改選之後自然收掉。
 */
export function visibleSimilarIds(input: {
  readonly brandUnresolved: boolean;
  readonly dealUnresolved: boolean;
  readonly brandId: string;
  readonly brandCandidateIds: readonly string[];
  readonly dealCandidates: readonly { readonly dealId: string; readonly brandId: string }[];
}): { readonly brandIds: readonly string[]; readonly dealIds: readonly string[] } {
  return {
    brandIds: input.brandUnresolved ? input.brandCandidateIds : [],
    dealIds: input.dealUnresolved
      ? input.dealCandidates.filter((deal) => deal.brandId === input.brandId).map((deal) => deal.dealId)
      : [],
  };
}

// ---------------------------------------------------------------- 自動新建品牌／商機的事實投影與復原

export interface BrandAutoFact {
  readonly draftId: string;
  readonly brandId: string;
  readonly initialName: string;
  readonly fallbackBrandId: string;
  readonly initialRevision: number;
  readonly currentExists: boolean;
  readonly currentName: string;
  readonly currentRevision: number;
  readonly currentNote: string;
  /** 使用者已改選到別的品牌，或手動確認了品牌。 */
  readonly draftSuperseded: boolean;
  readonly undone: boolean;
  /** 扣掉這份草稿與這次一併要刪除的自動商機後，是否仍有其他資料掛在這個品牌上。 */
  readonly hasOtherUsage: boolean;
  /** 這份草稿自己是否有使用者確認／改過的事實掛在這個品牌上。 */
  readonly hasUserTouchedDraftFact: boolean;
}

export interface DealAutoFact {
  readonly draftId: string;
  readonly dealId: string;
  readonly brandId: string;
  readonly initialName: string;
  readonly initialRevision: number;
  readonly currentExists: boolean;
  readonly currentName: string;
  readonly currentRevision: number;
  /** 使用者已改選到別的商機，或手動確認了商機。 */
  readonly draftSuperseded: boolean;
  readonly undone: boolean;
  /** 這份草稿以外的使用者內容（其他草稿、紀錄、待辦、事實、手動階段／推進／預期成交日、更新建議、來信）。 */
  readonly hasOtherUsage: boolean;
  /** 這份草稿自己被使用者留下或改過的內容（待辦、事實、推進、階段、預期成交日）。 */
  readonly hasKeptDraftContent: boolean;
}

export interface EntityAutoProjection {
  readonly brandState: EntityAutoState;
  readonly dealState: EntityAutoState;
  readonly deleteDeal: boolean;
  readonly keepDeal: boolean;
  readonly deleteBrand: boolean;
  readonly keepBrand: boolean;
  readonly markDealUndone: boolean;
  readonly markBrandUndone: boolean;
  readonly keptCount: number;
  readonly changed: boolean;
}

const displayState = (
  fact: { readonly currentExists: boolean; readonly undone: boolean; readonly draftSuperseded: boolean } | null,
): EntityAutoState => {
  if (fact === null) return "unspecified";
  if (fact.undone) return fact.currentExists ? "kept" : "undone";
  if (fact.draftSuperseded) return "superseded";
  return fact.currentExists ? "applied" : "undone";
};

/**
 * 單一純函式計算新建品牌／商機的目前狀態與復原結果。
 * 不變量：
 * 1. 使用者改過或加過東西的品牌／商機，復原時一定留下（絕不刪客戶資料）。
 * 2. 只要商機留下，它所屬的新建品牌也一定留下（不留下孤兒商機）。
 * 3. 已經復原過的再按復原，不會再刪任何東西（冪等）。
 */
export function projectEntityAuto(input: {
  readonly brand: BrandAutoFact | null;
  readonly deal: DealAutoFact | null;
  readonly undoRequested: boolean;
}): EntityAutoProjection {
  const { brand, deal, undoRequested } = input;
  if (!undoRequested) {
    return {
      brandState: displayState(brand),
      dealState: displayState(deal),
      deleteDeal: false,
      keepDeal: false,
      deleteBrand: false,
      keepBrand: false,
      markDealUndone: false,
      markBrandUndone: false,
      keptCount: 0,
      changed: false,
    };
  }

  let deleteDeal = false;
  let keepDeal = false;
  let markDealUndone = false;
  let dealState = displayState(deal);

  if (deal !== null && !deal.undone && !deal.draftSuperseded) {
    markDealUndone = true;
    const touched =
      deal.currentRevision !== deal.initialRevision ||
      deal.hasOtherUsage ||
      deal.hasKeptDraftContent;
    if (deal.currentExists && !touched) {
      deleteDeal = true;
      dealState = "undone";
    } else if (deal.currentExists) {
      keepDeal = true;
      dealState = "kept";
    } else {
      dealState = "undone";
    }
  }

  const dealStillUnderBrand =
    brand !== null &&
    deal !== null &&
    deal.brandId === brand.brandId &&
    deal.currentExists &&
    !deleteDeal;

  let deleteBrand = false;
  let keepBrand = false;
  let markBrandUndone = false;
  let brandState = displayState(brand);

  if (brand !== null && !brand.undone && !brand.draftSuperseded) {
    markBrandUndone = true;
    const touched =
      brand.currentRevision !== brand.initialRevision ||
      brand.currentNote.trim().length > 0 ||
      brand.hasOtherUsage ||
      brand.hasUserTouchedDraftFact ||
      dealStillUnderBrand;
    if (brand.currentExists && !touched) {
      deleteBrand = true;
      brandState = "undone";
    } else if (brand.currentExists) {
      keepBrand = true;
      brandState = "kept";
    } else {
      brandState = "undone";
    }
  }

  const keptCount = (keepDeal ? 1 : 0) + (keepBrand ? 1 : 0);
  const changed = markDealUndone || markBrandUndone || deleteDeal || deleteBrand;
  return {
    brandState,
    dealState,
    deleteDeal,
    keepDeal,
    deleteBrand,
    keepBrand,
    markDealUndone,
    markBrandUndone,
    keptCount,
    changed,
  };
}
