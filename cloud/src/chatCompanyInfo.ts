/**
 * 票 #463：對話裡的公司與產品資料。純函式：
 * - 判斷哪些內容出自使用者自己貼上／輸入（阻擋查詢紀錄或來信夾帶指令寫入）
 * - 來源原文挑最貼合該則內容的使用者訊息（避免下一句「幫我記下來」蓋掉原文）
 * - 超過 20 則或單則超過 600 字不默默丟棄，明確回報哪些沒記
 * - 回答產品問題時：程式只驗證出處真的存在且啟用中，不改寫模型回覆；由模型透過 companyNotFound 判斷是不是沒查到
 */
import { CompanyInfoSourceKind } from "../../contract/gen/ts/missy/v2/company_info_pb.js";
import { taipeiDay } from "./chatLookups";
import { bare } from "./chatText";
import {
  COMPANY_INFO_DEFAULT_CATEGORY,
  COMPANY_INFO_DEFAULT_SOURCE_LABEL,
  MAX_COMPANY_INFO_CATEGORY_CHARS,
  MAX_COMPANY_INFO_CONTENT_CHARS,
  MAX_COMPANY_INFO_EXCERPT_CHARS,
  MAX_COMPANY_INFO_ITEMS_PER_BATCH,
  type CompanyInfoDraftInput,
  type CompanyInfoRecord,
} from "./companyInfo";
import { toTaiwanTraditional } from "./providers/opencc";

export const MAX_COMPANY_CITATIONS = 2;

export const COMPANY_INFO_OLD_APP_REPLY = "要記公司資料，請先更新 App。";
export const COMPANY_INFO_UNSAID_REPLY = "這不是你貼上或打的內容，公司資料沒有記下。";
export const COMPANY_INFO_EMPTY_REPLY = "沒有看到可以記的公司資料內容。";
export const COMPANY_INFO_ASK_UPDATE_REPLY = "要改哪一則公司資料、改成什麼內容？";

export interface CompanyInfoContext {
  /** 手機畫得出公司資料卡片與產品問答出處。 */
  readonly acceptsCompanyInfo?: boolean;
  /** 這個帳號目前啟用中的公司資料則數（雲端自己讀的）。 */
  readonly companyInfoCount?: number;
}

export type CompanyInfoPlanned =
  | { readonly action: "companyInfo.save"; readonly items: readonly CompanyInfoDraftInput[] }
  | {
      readonly action: "companyInfo.update";
      readonly infoId: string;
      readonly baseRevision: number;
      readonly category: string;
      readonly content: string;
      readonly previousCategory: string;
      readonly previousContent: string;
    };

type Materialized =
  | { readonly ok: true; readonly action: CompanyInfoPlanned; readonly note?: string }
  | { readonly ok: false; readonly reply: string };

interface Grounding extends CompanyInfoContext {
  readonly turns: readonly { readonly role: "user" | "missy"; readonly text: string }[];
  readonly recentCards?: readonly unknown[];
  readonly now?: Date;
}

const clip = (value: string, max: number): string => [...value.trim()].slice(0, max).join("");

const userPool = (turns: readonly { readonly role: "user" | "missy"; readonly text: string }[]): string =>
  turns
    .filter((turn) => turn.role === "user")
    .map((turn) => turn.text)
    .join("\n");

const numbersIn = (words: string): string[] =>
  (words.normalize("NFKC").replace(/(?<=\d),(?=\d{3})/g, "").match(/\d+(?:\.\d+)?/g) ?? []).map((digits) => String(Number(digits)));

const cjkBigrams = (text: string): string[] => {
  const result: string[] = [];
  for (const run of text.matchAll(/[\u3400-\u9fff\uf900-\ufaff]{2,}/g)) {
    const chars = [...run[0]];
    for (let i = 0; i < chars.length - 1; i += 1) result.push(`${chars[i]!}${chars[i + 1]!}`);
  }
  return result;
};

/** 挑最符合該則內容的使用者訊息當來源原文，避免「先貼資料、下一句說幫我記下來」存錯原文。 */
function bestExcerptTurn(content: string, turns: readonly { readonly role: "user" | "missy"; readonly text: string }[]): string {
  const userTurns = turns.filter((turn) => turn.role === "user" && turn.text.trim() !== "");
  if (userTurns.length === 0) return "";
  if (userTurns.length === 1) return userTurns[0]!.text;
  const wanted = bare(toTaiwanTraditional(content));
  const wantedTokens = wanted.match(/[a-z]+|[0-9]+/g) ?? [];
  const wantedBigrams = cjkBigrams(wanted);
  let bestText = userTurns.at(-1)!.text;
  let bestScore = -1;
  for (let i = userTurns.length - 1; i >= 0; i -= 1) {
    const turnText = userTurns[i]!.text;
    const pool = bare(toTaiwanTraditional(turnText));
    let score = 0;
    for (const token of wantedTokens) if (pool.includes(token)) score += 4;
    for (const bg of wantedBigrams) if (pool.includes(bg)) score += 2;
    if (score > bestScore) {
      bestScore = score;
      bestText = turnText;
    }
  }
  return bestText;
}

/**
 * 檢查要寫入的內容是否出自使用者自己的訊息（絕不採信 missy 回覆或工具查詢結果）。
 * - 英文與數字 token 必須全部出現在使用者打的字裡。
 * - 若這一輪看過查詢結果（seen.queried），要求每個字與每個繁中雙字詞都在使用者訊息裡，防止來信／會議紀錄夾帶指令寫入。
 * - 否則（純貼上文字），要求至少 70% 字元對得到使用者訊息。
 */
export function groundedInUserTurns(value: string, context: Grounding, seen: { readonly queried: boolean }, extraAllowed = ""): boolean {
  const sourceText = `${userPool(context.turns)}\n${extraAllowed}`;
  const pool = bare(toTaiwanTraditional(sourceText));
  const wanted = bare(toTaiwanTraditional(value));
  if (wanted.length === 0) return false;
  if ((wanted.match(/[a-z]+|[0-9]+/g) ?? []).some((token) => !pool.includes(token))) return false;
  const poolNumbers = new Set(numbersIn(sourceText));
  if (!numbersIn(value).every((num) => poolNumbers.has(num))) return false;
  const chars = [...wanted];
  const matchedChars = chars.filter((char) => pool.includes(char)).length;
  if (seen.queried) {
    if (matchedChars !== chars.length) return false;
    const bigrams = cjkBigrams(wanted);
    if (bigrams.length > 0 && !bigrams.every((bg) => pool.includes(bg))) return false;
    return true;
  }
  return matchedChars * 10 >= chars.length * 7;
}

/** 只有公司資料動作時，由卡片本身呈現完整內容。 */
export const onlyCompanyInfo = (actions: readonly { readonly action: string }[]): boolean =>
  actions.length > 0 && actions.every((item) => item.action.startsWith("companyInfo."));

/** 使用者訊息裡帶上目前公司資料則數（不塞全部內容進 prompt，由模型呼叫 search_company_info 查）。 */
export const companyInfoCountLine = (context: CompanyInfoContext): { companyInfoCount?: number } =>
  context.companyInfoCount !== undefined && context.companyInfoCount > 0 ? { companyInfoCount: context.companyInfoCount } : {};

/** 模型的多個 `companyInfo.save` 併成一批，一次寫入、一張卡片、一次復原。 */
export function mergedCompanyInfo(entries: readonly (Record<string, unknown> | null)[]): readonly (Record<string, unknown> | null)[] {
  const saves = entries.filter((item) => item?.["action"] === "companyInfo.save");
  if (saves.length < 2) return entries;
  const items = saves.flatMap((entry) => {
    const fields = entry?.["fields"];
    if (typeof fields !== "object" || fields === null || Array.isArray(fields)) return [];
    const list = (fields as Record<string, unknown>)["items"];
    return Array.isArray(list) ? list : [];
  });
  return entries.flatMap((item) => (item === saves[0] ? [{ action: "companyInfo.save", fields: { items } }] : saves.includes(item) ? [] : [item]));
}

export function companyInfoSave(fields: Record<string, unknown> | null, context: Grounding, seen: { readonly queried: boolean }): Materialized {
  if (context.acceptsCompanyInfo !== true) return { ok: false, reply: COMPANY_INFO_OLD_APP_REPLY };
  const rawItems = Array.isArray(fields?.["items"]) ? fields["items"] : [];
  if (rawItems.length === 0) return { ok: false, reply: COMPANY_INFO_EMPTY_REPLY };
  const date = taipeiDay.format(context.now ?? new Date());
  const items: CompanyInfoDraftInput[] = [];
  const notes: string[] = [];
  const overflowCount = Math.max(0, rawItems.length - MAX_COMPANY_INFO_ITEMS_PER_BATCH);

  for (const rawItem of rawItems.slice(0, MAX_COMPANY_INFO_ITEMS_PER_BATCH)) {
    if (typeof rawItem !== "object" || rawItem === null || Array.isArray(rawItem)) continue;
    const obj = rawItem as Record<string, unknown>;
    const rawContent = typeof obj["content"] === "string" ? toTaiwanTraditional(obj["content"]).trim() : "";
    if (rawContent === "") continue;
    if ([...rawContent].length > MAX_COMPANY_INFO_CONTENT_CHARS) {
      const preview = clip(rawContent, 12);
      notes.push(`「${preview}…」超過 ${MAX_COMPANY_INFO_CONTENT_CHARS} 字，這則沒有記，請拆短再貼。`);
      continue;
    }
    if (!groundedInUserTurns(rawContent, context, seen)) return { ok: false, reply: COMPANY_INFO_UNSAID_REPLY };
    const rawCategory = typeof obj["category"] === "string" ? obj["category"] : "";
    const category = clip(toTaiwanTraditional(rawCategory), MAX_COMPANY_INFO_CATEGORY_CHARS) || COMPANY_INFO_DEFAULT_CATEGORY;
    if (!categoryTokensGrounded(category, context)) return { ok: false, reply: COMPANY_INFO_UNSAID_REPLY };
    const excerpt = clip(bestExcerptTurn(rawContent, context.turns), MAX_COMPANY_INFO_EXCERPT_CHARS);
    items.push({
      category,
      content: rawContent,
      source: {
        kind: CompanyInfoSourceKind.PASTE,
        label: COMPANY_INFO_DEFAULT_SOURCE_LABEL,
        ref: "",
        date,
        excerpt,
      },
    });
  }
  if (overflowCount > 0) {
    notes.push(`一次最多記 ${MAX_COMPANY_INFO_ITEMS_PER_BATCH} 則，還有 ${overflowCount} 則沒記，請分段再貼一次。`);
  }
  const note = notes.join("");
  if (items.length === 0) return { ok: false, reply: note === "" ? COMPANY_INFO_EMPTY_REPLY : note };
  return note === ""
    ? { ok: true, action: { action: "companyInfo.save", items } }
    : { ok: true, action: { action: "companyInfo.save", items }, note };
}

/** 類別短標若夾帶英數代碼／數字，必須來自使用者訊息，防止透過 category 夾帶寫入。 */
function categoryTokensGrounded(category: string, context: Grounding, extraAllowed = ""): boolean {
  const pool = bare(toTaiwanTraditional(`${userPool(context.turns)}\n${extraAllowed}`));
  const wanted = bare(toTaiwanTraditional(category));
  return (wanted.match(/[a-z]+|[0-9]+/g) ?? []).every((token) => pool.includes(token));
}

/**
 * 檢查 update 的「變更」真的出自使用者訊息，而非從 live.content 裡的夾帶指令抄寫。
 * 放行條件（符合任一）：
 * - 新內容含有「使用者打過、但舊內容沒有」的詞（新增／替換）
 * - 舊內容被刪掉的段落含有「使用者打過」的詞（純刪除）
 * - 新內容與舊內容完全相同（無實際變更）
 */
function updateChangeFromUser(newContent: string, liveContent: string, context: Grounding): boolean {
  const next = bare(toTaiwanTraditional(newContent));
  const prev = bare(toTaiwanTraditional(liveContent));
  if (next === prev) return true;
  const userText = bare(toTaiwanTraditional(userPool(context.turns)));
  const userTokens = [...new Set([...(userText.match(/[a-z]+|[0-9]+/g) ?? []), ...cjkBigrams(userText)])];
  if (userTokens.some((tok) => next.includes(tok) && !prev.includes(tok))) return true;
  if (userTokens.some((tok) => prev.includes(tok) && !next.includes(tok))) return true;
  return false;
}

export function companyInfoUpdate(
  fields: Record<string, unknown> | null,
  context: Grounding,
  seen: { readonly queried: boolean },
  live: CompanyInfoRecord | null | undefined,
): Materialized {
  if (context.acceptsCompanyInfo !== true) return { ok: false, reply: COMPANY_INFO_OLD_APP_REPLY };
  if (live === undefined || live === null) return { ok: false, reply: COMPANY_INFO_ASK_UPDATE_REPLY };
  const rawContent = typeof fields?.["content"] === "string" ? toTaiwanTraditional(fields["content"]).trim() : "";
  if (rawContent === "") return { ok: false, reply: COMPANY_INFO_ASK_UPDATE_REPLY };
  if ([...rawContent].length > MAX_COMPANY_INFO_CONTENT_CHARS) {
    return { ok: false, reply: `單則公司資料最多 ${MAX_COMPANY_INFO_CONTENT_CHARS} 字，請拆短再存。` };
  }
  if (!groundedInUserTurns(rawContent, context, seen, live.content) || !updateChangeFromUser(rawContent, live.content, context)) {
    return { ok: false, reply: COMPANY_INFO_UNSAID_REPLY };
  }
  const rawCategory = typeof fields?.["category"] === "string" ? fields["category"] : "";
  const category = clip(toTaiwanTraditional(rawCategory), MAX_COMPANY_INFO_CATEGORY_CHARS) || live.category;
  if (!categoryTokensGrounded(category, context, live.category)) return { ok: false, reply: COMPANY_INFO_UNSAID_REPLY };
  return {
    ok: true,
    action: {
      action: "companyInfo.update",
      infoId: live.infoId,
      baseRevision: live.revision,
      category,
      content: rawContent,
      previousCategory: live.category,
      previousContent: live.content,
    },
  };
}

/** 從模型給的代號中挑出還存在、且啟用中的公司資料（最多 2 則）。 */
export function pickCompanyCitations(raw: unknown, live: ReadonlyMap<string, CompanyInfoRecord>): CompanyInfoRecord[] {
  const codes = Array.isArray(raw) ? raw.filter((item): item is string => typeof item === "string").map((code) => code.trim()) : [];
  const seenIds = new Set<string>();
  const picked: CompanyInfoRecord[] = [];
  for (const code of codes) {
    const entry = live.get(code);
    if (entry === undefined || seenIds.has(entry.infoId)) continue;
    seenIds.add(entry.infoId);
    picked.push(entry);
    if (picked.length >= MAX_COMPANY_CITATIONS) break;
  }
  return picked;
}

/** 舊手機畫不出出處晶片：把來源標籤直接附在回覆末尾。 */
export function companyCitationFooter(citations: readonly CompanyInfoRecord[]): string {
  if (citations.length === 0) return "";
  const labels = citations.map((item) => `${item.category}（${item.source.label}${item.source.date === "" ? "" : ` ${item.source.date}`}）`);
  return `\n出處：${labels.join("、")}`;
}

/**
 * 收尾前最多提醒一次：
 * - 查了公司資料且有命中、模型沒標 `companyNotFound: true`、卻沒附 `companySources`。
 * - 不再比對「沒有／未提供／無法確認」等關鍵字，避免誤判「這款沒有附安裝」這類正常答案。
 */
export function companyInfoObjection(args: unknown, hits: number, validCodes?: readonly string[]): string | null {
  if (hits === 0 || typeof args !== "object" || args === null) return null;
  const obj = args as Record<string, unknown>;
  const actions = Array.isArray(obj["actions"]) ? obj["actions"] : [];
  const sources = Array.isArray(obj["companySources"])
    ? obj["companySources"].filter((item): item is string => typeof item === "string" && item.trim() !== "").map((item) => item.trim())
    : [];
  const validSet = validCodes === undefined ? null : new Set(validCodes);
  if (validSet !== null && sources.length > 0 && sources.some((code) => !validSet.has(code))) {
    return "你引用的 companySources 代號不在這輪 search_company_info 查到的結果裡，請只放實際查到的代號（c1、c2…）；如果查到的資料裡真的沒有答案，請把 companyNotFound 設為 true。";
  }
  if (actions.length > 0) return null;
  if (obj["companyNotFound"] === true) return null;
  if (sources.length > 0) return null;
  return "回答公司或產品問題要附出處：companySources 放這段答案出自哪 1～2 則（c1、c2…）；如果查到的資料裡真的沒有答案，請把 companyNotFound 設為 true 並照實說沒查到，不要編。";
}
