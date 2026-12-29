/**
 * 票 #463：對話裡的公司與產品資料。純函式：
 * - 判斷哪些內容出自使用者自己貼上／輸入（阻擋查詢紀錄或來信夾帶指令寫入）
 * - 驗證回答產品問題時的出處（最多 2 則）與數字／產品代碼（查不到不編、出處對得上）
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
export const COMPANY_INFO_NOT_FOUND_REPLY = "目前公司資料裡沒查到這項資訊。";
export const COMPANY_INFO_ASK_UPDATE_REPLY = "要改哪一則公司資料、改成什麼內容？";
export const COMPANY_INFO_NOT_FOUND_PATTERN = /沒有|沒查到|查不到|還沒有|找不到|未提供|沒記|未記|未載|無相關|沒有這項|沒有這筆|無法確認/;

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

type Materialized = { readonly ok: true; readonly action: CompanyInfoPlanned } | { readonly ok: false; readonly reply: string };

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

const codesIn = (words: string): string[] =>
  (words.normalize("NFKC").toLowerCase().match(/[a-z]+[-_/]?\d+|\d+[-_/]?[a-z]+/g) ?? []).map((code) => code.replace(/[-_/]/g, ""));

const cjkBigrams = (text: string): string[] => {
  const result: string[] = [];
  for (const run of text.matchAll(/[\u3400-\u9fff\uf900-\ufaff]{2,}/g)) {
    const chars = [...run[0]];
    for (let i = 0; i < chars.length - 1; i += 1) result.push(`${chars[i]!}${chars[i + 1]!}`);
  }
  return result;
};

/**
 * 檢查要寫入的內容是否出自使用者自己的訊息（絕不採信 missy 回覆或工具查詢結果）。
 * - 英文與數字 token 必須全部出現在使用者打的字裡。
 * - 若這一輪看過查詢結果（seen.queried）或有外部卡片脈絡，要求每個字與每個繁中雙字詞都在使用者訊息裡，防止來信／會議紀錄夾帶指令寫入。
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
  const latestUser = [...context.turns].reverse().find((turn) => turn.role === "user")?.text ?? "";
  const date = taipeiDay.format(context.now ?? new Date());
  const items: CompanyInfoDraftInput[] = [];
  for (const rawItem of rawItems.slice(0, MAX_COMPANY_INFO_ITEMS_PER_BATCH)) {
    if (typeof rawItem !== "object" || rawItem === null || Array.isArray(rawItem)) continue;
    const obj = rawItem as Record<string, unknown>;
    const rawContent = typeof obj["content"] === "string" ? obj["content"] : "";
    const content = clip(toTaiwanTraditional(rawContent), MAX_COMPANY_INFO_CONTENT_CHARS);
    if (content === "") continue;
    if (!groundedInUserTurns(content, context, seen)) return { ok: false, reply: COMPANY_INFO_UNSAID_REPLY };
    const rawCategory = typeof obj["category"] === "string" ? obj["category"] : "";
    const category = clip(toTaiwanTraditional(rawCategory), MAX_COMPANY_INFO_CATEGORY_CHARS) || COMPANY_INFO_DEFAULT_CATEGORY;
    const excerpt = clip(latestUser, MAX_COMPANY_INFO_EXCERPT_CHARS);
    items.push({
      category,
      content,
      source: {
        kind: CompanyInfoSourceKind.PASTE,
        label: COMPANY_INFO_DEFAULT_SOURCE_LABEL,
        ref: "",
        date,
        excerpt,
      },
    });
  }
  if (items.length === 0) return { ok: false, reply: COMPANY_INFO_EMPTY_REPLY };
  return { ok: true, action: { action: "companyInfo.save", items } };
}

export function companyInfoUpdate(
  fields: Record<string, unknown> | null,
  context: Grounding,
  seen: { readonly queried: boolean },
  live: CompanyInfoRecord | null | undefined,
): Materialized {
  if (context.acceptsCompanyInfo !== true) return { ok: false, reply: COMPANY_INFO_OLD_APP_REPLY };
  if (live === undefined || live === null) return { ok: false, reply: COMPANY_INFO_ASK_UPDATE_REPLY };
  const rawContent = typeof fields?.["content"] === "string" ? fields["content"] : "";
  const content = clip(toTaiwanTraditional(rawContent), MAX_COMPANY_INFO_CONTENT_CHARS);
  if (content === "") return { ok: false, reply: COMPANY_INFO_ASK_UPDATE_REPLY };
  if (!groundedInUserTurns(content, context, seen, live.content)) return { ok: false, reply: COMPANY_INFO_UNSAID_REPLY };
  const rawCategory = typeof fields?.["category"] === "string" ? fields["category"] : "";
  const category = clip(toTaiwanTraditional(rawCategory), MAX_COMPANY_INFO_CATEGORY_CHARS) || live.category;
  return {
    ok: true,
    action: {
      action: "companyInfo.update",
      infoId: live.infoId,
      baseRevision: live.revision,
      category,
      content,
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

const FACT_UNIT_CLAIM = /\d+\s*(?:元|折|天|年|個月|月|週|%|盞|盒|件|箱|組|公斤|kg|mm|cm|W|V)/i;

/**
 * 檢查產品問答是否忠於出處：
 * - 有附出處時，回答裡的每個數字與產品代碼都要出自引用的資料（或使用者自己的問題）。
 * - 查過公司資料但沒附出處時，若回答包含數字＋單位且不像「沒查到」，改成誠實回覆。
 */
export function groundedCompanyReply(reply: string, citations: readonly CompanyInfoRecord[], userText: string): { readonly reply: string; readonly citations: readonly CompanyInfoRecord[] } {
  const trimmed = reply.trim();
  if (citations.length > 0) {
    const sourceText = `${citations.map((item) => `${item.category} ${item.content}`).join("\n")}\n${userText}`;
    const allowedNumbers = new Set(numbersIn(sourceText));
    const allowedCodes = new Set(codesIn(sourceText));
    const numbersOk = numbersIn(trimmed).every((num) => allowedNumbers.has(num));
    const codesOk = codesIn(trimmed).every((code) => allowedCodes.has(code));
    if (!numbersOk || !codesOk) return { reply: COMPANY_INFO_NOT_FOUND_REPLY, citations: [] };
    return { reply: trimmed === "" ? `${citations[0]!.content}` : trimmed, citations };
  }
  if (COMPANY_INFO_NOT_FOUND_PATTERN.test(trimmed)) return { reply: trimmed, citations: [] };
  const userNumbers = new Set(numbersIn(userText));
  const unbackedNumber = FACT_UNIT_CLAIM.test(trimmed) && numbersIn(trimmed).some((num) => !userNumbers.has(num));
  if (unbackedNumber || trimmed === "") return { reply: COMPANY_INFO_NOT_FOUND_REPLY, citations: [] };
  return { reply: trimmed, citations: [] };
}

/** 舊手機畫不出出處晶片：把來源標籤直接附在回覆末尾。 */
export function companyCitationFooter(citations: readonly CompanyInfoRecord[]): string {
  if (citations.length === 0) return "";
  const labels = citations.map((item) => `${item.category}（${item.source.label}${item.source.date === "" ? "" : ` ${item.source.date}`}）`);
  return `\n出處：${labels.join("、")}`;
}

/** 收尾前擋一次：查了公司資料且有命中，回答卻沒附出處也沒有說查不到。 */
export function companyInfoObjection(args: unknown, hits: number): string | null {
  if (hits === 0 || typeof args !== "object" || args === null) return null;
  const obj = args as Record<string, unknown>;
  const actions = Array.isArray(obj["actions"]) ? obj["actions"] : [];
  if (actions.length > 0) return null;
  const sources = Array.isArray(obj["companySources"]) ? obj["companySources"].filter((item) => typeof item === "string" && item.trim() !== "") : [];
  if (sources.length > 0) return null;
  const reply = typeof obj["reply"] === "string" ? obj["reply"] : "";
  if (COMPANY_INFO_NOT_FOUND_PATTERN.test(reply)) return null;
  return "回答公司或產品問題要附出處：companySources 放這段答案出自哪 1～2 則（c1、c2…）；如果查到的資料裡沒有答案，就照實說目前公司資料裡沒查到，不要編。";
}
