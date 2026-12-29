/**
 * 票 #421：回答裡的重點。模型只給句子和代號（不可信資料）；出處是哪一筆、這句能不能顯示，都由這裡決定。
 */
import { withoutDoneTalk, withoutNoTool } from "./chatClaims";
import type { ChatHistoryEntry, ChatHistoryKind } from "./chatHistory";
import type { ChatContext, ChatPlannedAction } from "./chatProtocol";
import { fold } from "./chatLookups";
import { MASKED_PHONE } from "./phoneMask";
import { toTaiwanTraditional } from "./providers/opencc";

export const MAX_CHAT_POINTS = 6;
/** 問進度（票 #540）：三句內答完。 */
export const MAX_PROGRESS_POINTS = 3;
const MAX_POINT_SOURCES = 4;
const MAX_POINT_CHARS = 200;

export interface ChatAnswerPoint {
  readonly text: string;
  readonly sources: readonly [ChatHistoryEntry, ...ChatHistoryEntry[]];
}

export interface RawPoint {
  readonly text: string;
  readonly codes: readonly string[];
}

export const HISTORY_KIND_LABELS: Readonly<Record<ChatHistoryKind, string>> = {
  meeting: "會議",
  note: "往來紀錄",
  update: "更新狀況",
  fact: "案情",
  pending: "待查",
  meddic: "MEDDIC",
  todo: "待辦",
  deal: "商機",
};

export function rawPoints(value: unknown): RawPoint[] {
  return (Array.isArray(value) ? value : []).flatMap((item): RawPoint[] => {
    if (typeof item !== "object" || item === null) return [];
    const { text, from } = item as Record<string, unknown>;
    if (typeof text !== "string" || text.trim() === "") return [];
    const codes = (Array.isArray(from) ? from : []).filter((code): code is string => typeof code === "string");
    return [{ text: text.trim(), codes: [...new Set(codes)] }];
  });
}

/** 一段字裡的數字（全半形、千分位、前面的零不算差別）。 */
const numbersIn = (words: string): string[] =>
  (words.normalize("NFKC").replace(/(?<=\d),(?=\d{3})/g, "").match(/\d+(?:\.\d+)?/g) ?? []).map((digits) => String(Number(digits)));

/** 金額、日期、數量照原文：句子裡的每個數字都要在它指的那幾筆裡。 */
function backedNumbers(text: string, sources: readonly ChatHistoryEntry[]): boolean {
  const known = new Set(sources.flatMap((source) => numbersIn(`${source.text}\n${source.date}\n${source.dealName}`)));
  return numbersIn(text).every((digits) => known.has(digits));
}

/** 講到別家的名字、出處裡卻沒有那個名字：掛錯家。 */
function namesOtherBrand(text: string, sources: readonly ChatHistoryEntry[], context: ChatContext): boolean {
  const said = fold(text);
  const known = fold(sources.map((source) => source.text).join("\n"));
  const own = fold(context.brands.find((brand) => brand.brandId === sources[0]?.brandId)?.displayName ?? "");
  return context.brands.some((brand) => {
    const name = fold(brand.displayName);
    if (brand.brandId === sources[0]?.brandId || name.length < 2 || own.includes(name)) return false;
    return said.replaceAll(own, "〇").includes(name) && !known.includes(name);
  });
}

/**
 * 只留指得到真的那幾筆、同一家、數字對得上的重點。[live]＝收尾前重讀後還在的代號。
 */
export function sourcedPoints(
  raw: readonly RawPoint[],
  live: ReadonlyMap<string, ChatHistoryEntry>,
  context: ChatContext,
  actions: readonly ChatPlannedAction[],
  maxPoints = MAX_CHAT_POINTS,
): ChatAnswerPoint[] {
  const names = context.brands.map((brand) => brand.displayName);
  const seen = new Set<string>();
  return raw
    .flatMap((point): ChatAnswerPoint[] => {
      const [first, ...rest] = point.codes.flatMap((code) => live.get(code) ?? []).slice(0, MAX_POINT_SOURCES);
      if (first === undefined) return [];
      const sources: [ChatHistoryEntry, ...ChatHistoryEntry[]] = [first, ...rest];
      if (rest.some((source) => source.brandId !== first.brandId)) return [];
      const known = [...names, ...sources.map((source) => source.text)];
      // 「王經理要求寄樣品」是資料；Missy 說自己做完的拿掉。
      const spoken = withoutNoTool(withoutDoneTalk(toTaiwanTraditional(point.text), known, actions), known, actions, true);
      const text = [...spoken.replaceAll(MASKED_PHONE, "電話")].slice(0, MAX_POINT_CHARS).join("").trim();
      if (text === "" || seen.has(text)) return [];
      if (!backedNumbers(text, sources) || namesOtherBrand(text, sources, context)) return [];
      seen.add(text);
      return [{ text, sources }];
    })
    .slice(0, maxPoints);
}

/** 舊手機：出處寫成「12月18日 往來紀錄」；MEDDIC 優先用欄位名稱。 */
export function sourceLabel(source: ChatHistoryEntry): string {
  const [, month, day] = source.date.split("-").map(Number);
  const date = month === undefined || day === undefined ? "" : `${month}月${day}日 `;
  const kind = source.kind === "meddic" && source.facetLabel ? source.facetLabel : HISTORY_KIND_LABELS[source.kind];
  return `${date}${kind}`;
}
