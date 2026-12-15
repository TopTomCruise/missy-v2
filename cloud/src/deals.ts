/**
 * 案子的純決策：短名稱怎麼收，以及「這份草稿能不能歸到那一案」。
 *
 * 這裡刻意不碰資料庫、交易或 DO：呼叫端（`WorkspaceDO`）先把這個帳號的案子撈出來再問，
 * 所以「跨租戶」在型別上就進不來（只看得到自己 DO 裡的案子）。雲端不判斷語意
 * （哪一案才對），只檢查模型或人選的案子確實屬於這個品牌。
 * `cloud/oracle/deal-assignment.oracle.test.ts` 用獨立的參考模型守這裡的規則。
 */

/** 案子短名稱的字數上限（以字元算，中文也算一個）。 */
export const MAX_DEAL_SHORT_NAME_CHARS = 24;

export interface DealRef {
  readonly dealId: string;
  readonly brandId: string;
}

export type ShortNameProblem = "empty" | "too_long" | "control_chars";

export type ShortNameResult =
  | { readonly ok: true; readonly value: string }
  | { readonly ok: false; readonly problem: ShortNameProblem };

/**
 * 短名稱是業務認得的那個名字：去掉頭尾空白，但不自己編、不截短
 * （被拒比默默改掉好，否則兩台手機看到的名字會跟送出去的不一樣）。
 */
export function normalizeDealShortName(raw: string): ShortNameResult {
  const trimmed = raw.trim();
  if (trimmed.length === 0) return { ok: false, problem: "empty" };
  if ([...trimmed].length > MAX_DEAL_SHORT_NAME_CHARS) return { ok: false, problem: "too_long" };
  // 換行與其他控制字元會讓清單與通知顯示壞掉。
  if (/[\u0000-\u001f\u007f]/.test(trimmed)) return { ok: false, problem: "control_chars" };
  return { ok: true, value: trimmed };
}

export type AssignmentRequest =
  | { readonly target: "existing"; readonly dealId: string }
  | { readonly target: "new"; readonly brandId: string; readonly shortName: string };

export type AssignmentProblem = "unknown_deal" | "other_brand" | "new_deal_brand_mismatch" | ShortNameProblem;

export type AssignmentResolution =
  | { readonly ok: true; readonly dealId: string | null; readonly shortName: string }
  | { readonly ok: false; readonly problem: AssignmentProblem };

/**
 * 歸案的決策。`targetDeal` 是呼叫端用 id 撈到的案子（這個帳號找不到就是 null）：
 * - 改選或確認：案子必須存在，且屬於草稿的同一個品牌；
 * - 開新案：品牌必須等於草稿的品牌，短名稱必須合法（空白的名字不自己編）。
 * 這裡不回「新案要配什麼 id」：id 由伺服器在交易裡發。
 */
export function resolveAssignment(
  draftBrandId: string,
  targetDeal: DealRef | null,
  request: AssignmentRequest,
): AssignmentResolution {
  switch (request.target) {
    case "existing": {
      // `targetDeal` 是呼叫端用 id 撈回來的：找不到、品牌不符、或 id 對不上都不放行。
      if (targetDeal === null) return { ok: false, problem: "unknown_deal" };
      if (targetDeal.brandId !== draftBrandId) return { ok: false, problem: "other_brand" };
      if (targetDeal.dealId !== request.dealId) return { ok: false, problem: "unknown_deal" };
      return { ok: true, dealId: targetDeal.dealId, shortName: "" };
    }
    case "new": {
      if (request.brandId !== draftBrandId) return { ok: false, problem: "new_deal_brand_mismatch" };
      const name = normalizeDealShortName(request.shortName);
      if (!name.ok) return { ok: false, problem: name.problem };
      return { ok: true, dealId: null, shortName: name.value };
    }
  }
}

/**
 * 模型猜的案子：只接受「這個品牌現有案子裡的那一個」，其他一律當成猜不出來。
 * 模型輸出是不可信資料，猜錯不能讓整份草稿失敗，也不能把資料掛到別的案子上。
 */
export function resolveModelGuess(deals: readonly DealRef[], guess: string | null | undefined): string | null {
  if (typeof guess !== "string" || guess.length === 0) return null;
  return deals.some((deal) => deal.dealId === guess) ? guess : null;
}

/** 模型給的新案短名稱：不合法就當作沒給（只丟這一欄，不丟整份草稿）。 */
export function suggestedShortName(raw: string | null | undefined): string | null {
  if (typeof raw !== "string") return null;
  const name = normalizeDealShortName(raw);
  return name.ok ? name.value : null;
}
