/**
 * 品牌的純決策：名稱怎麼收、模型猜的品牌算不算數、改選到哪個品牌。
 *
 * 這裡刻意不碰資料庫、交易或 DO：呼叫端（`WorkspaceDO`）先把這個帳號的品牌撈出來再問，
 * 所以「別人的品牌」在型別上就進不來。雲端不判斷語意（哪個品牌才對），只檢查
 * 選到的品牌確實屬於這個帳號；同名不自動合併（那是業務的決定，不是字串比對）。
 * `cloud/oracle/brands.oracle.test.ts` 用獨立的參考模型守這裡的規則。
 */

/** 品牌顯示名稱的字數上限（以字元算，中文也算一個）。 */
export const MAX_BRAND_DISPLAY_NAME_CHARS = 40;

/**
 * 升級時既有品牌沒有名字可填（雲端從來沒存過品牌名，只有 `brand_<錄音>` 這個儲存鍵），
 * 一律叫這個名字，等業務改名；不從摘要或信稿主旨猜一個名字。
 */
export const UNNAMED_BRAND_DISPLAY_NAME = "未命名品牌";

export interface BrandRef {
  readonly brandId: string;
  readonly displayName: string;
}

export type BrandNameProblem = "empty" | "too_long" | "control_chars";

export type BrandNameResult =
  | { readonly ok: true; readonly value: string }
  | { readonly ok: false; readonly problem: BrandNameProblem };

/**
 * 顯示名稱就是業務認得的名字：去掉頭尾空白，但不自己編、不截短
 * （被拒比默默改掉好，否則兩台手機看到的名字會跟送出去的不一樣）。
 */
export function normalizeBrandDisplayName(raw: string): BrandNameResult {
  const trimmed = raw.trim();
  if (trimmed.length === 0) return { ok: false, problem: "empty" };
  if ([...trimmed].length > MAX_BRAND_DISPLAY_NAME_CHARS) return { ok: false, problem: "too_long" };
  // 換行與其他控制字元會讓清單與通知顯示壞掉。
  if (/[\u0000-\u001f\u007f]/.test(trimmed)) return { ok: false, problem: "control_chars" };
  return { ok: true, value: trimmed };
}

/** 同名比對：去頭尾空白後英文不分大小寫完全相同（沿用選品牌面板「同名先列出來」的規則）。 */
export function sameBrandDisplayName(left: string, right: string): boolean {
  return left.trim().toLowerCase() === right.trim().toLowerCase();
}

export type BrandSelection =
  | { readonly target: "existing"; readonly brandId: string }
  | { readonly target: "new"; readonly displayName: string };

export type BrandAssignmentProblem = "unknown_brand" | BrandNameProblem;

export type BrandAssignmentResolution =
  | { readonly ok: true; readonly brandId: string | null; readonly displayName: string }
  | { readonly ok: false; readonly problem: BrandAssignmentProblem };

/**
 * 改選品牌的決策。`targetBrand` 是呼叫端用 id 撈到的品牌（這個帳號找不到就是 null）：
 * - 改選或確認：品牌必須存在，而且就是請求點名的那一個；
 * - 新品牌：顯示名稱必須合法（空白的名字不自己編）。
 * 這裡不回「新品牌要配什麼 id」：id 由伺服器在交易裡發。
 */
export function resolveBrandAssignment(targetBrand: BrandRef | null, selection: BrandSelection): BrandAssignmentResolution {
  switch (selection.target) {
    case "existing": {
      if (targetBrand === null) return { ok: false, problem: "unknown_brand" };
      if (targetBrand.brandId !== selection.brandId) return { ok: false, problem: "unknown_brand" };
      return { ok: true, brandId: targetBrand.brandId, displayName: targetBrand.displayName };
    }
    case "new": {
      const name = normalizeBrandDisplayName(selection.displayName);
      if (!name.ok) return { ok: false, problem: name.problem };
      return { ok: true, brandId: null, displayName: name.value };
    }
  }
}

export type ModelBrandStatus = "suggested" | "unassigned";
export type ModelBrandSource = "model" | "none";

export interface ModelBrandGuess {
  /** 草稿要寫進去的品牌鍵：猜到的既有品牌，或這場錄音的穩定鍵。 */
  readonly brandId: string;
  readonly status: ModelBrandStatus;
  readonly source: ModelBrandSource;
  /** 模型說「這是新品牌」時的名字建議；沒說或是既有品牌時是 null。 */
  readonly suggestedName: string | null;
}

/**
 * 模型猜的品牌。模型輸出是不可信資料：
 * - 選到了這個帳號的品牌清單裡的某一個 → 系統猜的；
 * - 選了不存在或別人的 id → 當成未歸，那個 id 一個字都不寫入（連同它一起給的名字）；
 * - 說「這是新品牌」並給名字 → 系統猜的新品牌，草稿先掛在這場錄音的穩定鍵上，
 *   品牌還不建立、名字只留成建議，等業務確認；
 * - 只給名字而名字不合法（空白、過長、控制字元）→ 當作沒給。
 * 這裡不拿名字去比對既有品牌：同名不自動合併，由業務決定。
 */
export function resolveModelBrandGuess(input: {
  readonly brands: readonly BrandRef[];
  readonly brandId: string | null | undefined;
  readonly suggestedName: string | null | undefined;
  readonly fallbackBrandId: string;
}): ModelBrandGuess {
  const picked = input.brandId;
  if (typeof picked === "string" && picked.length > 0) {
    if (input.brands.some((brand) => brand.brandId === picked)) {
      return { brandId: picked, status: "suggested", source: "model", suggestedName: null };
    }
    return { brandId: input.fallbackBrandId, status: "unassigned", source: "none", suggestedName: null };
  }
  if (typeof input.suggestedName === "string" && input.suggestedName.length > 0) {
    const name = normalizeBrandDisplayName(input.suggestedName);
    if (name.ok) {
      return { brandId: input.fallbackBrandId, status: "suggested", source: "model", suggestedName: name.value };
    }
  }
  return { brandId: input.fallbackBrandId, status: "unassigned", source: "none", suggestedName: null };
}
