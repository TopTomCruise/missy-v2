/**
 * 票 #539：客戶希望（客戶在意的事）的模型規則與解析輔助。
 * 獨立成小檔以保留 draftProtocol.ts 的行數預算，並與評測腳本共用同一份規則。
 */

export const MAX_CARE_ITEM_QUOTE_CHARS = 1_000;
export const MAX_CARE_ITEM_TEXT_CHARS = 120;
export const MAX_CARE_ITEM_FACT_ID_CHARS = 200;

export type CareItemHopeChange = "new" | "same" | "updated";

/** 放入 DRAFT_SYSTEM（不含「會議」二字，讓 draft-source 向量對各來源一致）。 */
export const CARE_ITEM_PROMPT_RULE =
  `客戶希望（客戶在意的事）：客戶明確表達希望、要求或期待的內容（例：「五店同月上線」）。只寫客戶那邊的期望，不要寫成確定發生的事實，也不要寫業務自己要做的事。一件一張；text 用一句短話講完重點，目標 20 字內，不改原意、不漏掉關鍵數字／對象／時間條件；lines 填最直接講出這件事的那一行（整句原話由雲端查表保留）。比對你挑中那一案列出的 id（只看那一案，沒有 id 或不確定就當新的）：同一件事換說法、意思沒變 → matchFactId 填那個 id、change 填 "same"；同一件事但改變心意、條件／數字／範圍變了或講得更具體 → matchFactId 填那個 id、change 填 "updated"、text 寫最新短話；看起來像其實不同件（對象、門市、專案、系統、時間或條件不同）、或沒把握是不是同一件 → matchFactId 留空字串、change 填 "new"。寧可多一張，絕不合錯。`;

export interface ParsedCareItemMatch {
  readonly matchFactId?: string;
  readonly change: CareItemHopeChange;
}

/** 保守解析：只有 matchFactId 非空且 change 明確是 same 或 updated 才合併，其餘一律當新的一件。 */
export function parseCareItemMatch(entry: Record<string, unknown> | null): ParsedCareItemMatch {
  if (entry === null) return { change: "new" };
  const rawId = typeof entry["matchFactId"] === "string" ? entry["matchFactId"].trim() : "";
  const rawChange = typeof entry["change"] === "string" ? entry["change"].trim() : "";
  if (rawId.length === 0 || (rawChange !== "same" && rawChange !== "updated")) {
    return { change: "new" };
  }
  const clippedId = [...rawId].slice(0, MAX_CARE_ITEM_FACT_ID_CHARS).join("");
  return { matchFactId: clippedId, change: rawChange };
}

/** 客戶希望原話不套 60 字截斷；依模型排最前的合法行號取整句。 */
export function fullCareItemRef(
  value: unknown,
  lines: readonly { readonly startMs: number; readonly endMs: number; readonly text: string }[],
): { readonly startMs: number; readonly endMs: number; readonly excerpt: string } | undefined {
  if (!Array.isArray(value)) return undefined;
  for (const item of value) {
    if (typeof item !== "number" || !Number.isInteger(item)) continue;
    if (item < 1 || item > lines.length) continue;
    const line = lines[item - 1];
    if (line === undefined) continue;
    const excerpt = [...line.text.trim()].slice(0, MAX_CARE_ITEM_QUOTE_CHARS).join("");
    if (excerpt.length === 0) continue;
    return { startMs: line.startMs, endMs: Math.max(line.startMs, line.endMs), excerpt };
  }
  return undefined;
}
