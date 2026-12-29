// 對話加待辦與收回（票 #375）的規則。交易、回執與帳號檢查在 WorkspaceDO。
import { toJson } from "@bufbuild/protobuf";
import { TimestampSchema } from "@bufbuild/protobuf/wkt";
import { TodoDueState, TodoState, type TodoAction } from "../../contract/gen/ts/missy/v2/todo_pb.js";
import { formatDateTable } from "./draftProtocol";
import { ApiError } from "./errors";
import { fold } from "./chatLookups";
import type { SqlExecutor } from "./migrations";
import { dealInUse } from "./undoCreate";

export const MAX_TODO_TEXT_CHARS = 120;

/** 模型給的日期要在給它看的那張兩週表裡；不在就當沒給。 */
export function dueWithinTable(value: unknown, now: Date): string {
  return typeof value === "string" && /^\d{4}-\d{2}-\d{2}$/.test(value) && formatDateTable(now).includes(`- ${value}（`) ? value : "";
}

export function isValidDueDate(value: string): boolean {
  if (!/^\d{4}-\d{2}-\d{2}$/.test(value)) return false;
  const parsed = new Date(`${value}T00:00:00Z`);
  return !Number.isNaN(parsed.getTime()) && parsed.toISOString().startsWith(value);
}

/** 票 #521：對話已讀懂的 REPLY 期限（due_date／due_at／clear_due）；不是已解析的期限就擋下。 */
export function resolvedTodoDue(action: TodoAction): {
  readonly due: { readonly dueDate?: string; readonly dueAt?: string };
  readonly dueState: TodoDueState;
} {
  const hasDate = action.dueDate !== "";
  const hasAt = action.dueAt !== undefined;
  if (action.clearDue) {
    if (hasDate || hasAt) throw ApiError.badRequest("清除期限時不能同時給日期或時刻");
    return { due: {}, dueState: TodoDueState.PENDING };
  }
  if (!hasDate && !hasAt) throw ApiError.badRequest("待辦回覆要先解析期限");
  if (hasDate && hasAt) throw ApiError.badRequest("期限只能給日期或時刻其中一種");
  if (hasDate) {
    if (!isValidDueDate(action.dueDate)) throw ApiError.badRequest("期限的日期格式不正確");
    return { due: { dueDate: action.dueDate }, dueState: TodoDueState.FIXED };
  }
  if (action.dueAt === undefined) throw ApiError.badRequest("待辦回覆要先解析期限");
  return { due: { dueAt: toJson(TimestampSchema, action.dueAt) }, dueState: TodoDueState.FIXED };
}

const TIME_WORD = /(?:上午|早上|清晨|凌晨|中午|下午|傍晚|晚上|夜間|半夜)?\s*(?:\d{1,2}|[一二兩三四五六七八九十]{1,3})\s*(?:點|時|:|：)(?:\s*\d{1,2}\s*分?)?/;
const TIME_PERIOD = /(?:上午|早上|清晨|凌晨|中午|下午|傍晚|晚上|夜間|半夜)/;
const ALL_TIME_WORD = new RegExp(TIME_WORD.source, "g");
const ALL_TIME_PERIOD = new RegExp(TIME_PERIOD.source, "g");
const CN_DIGITS: Readonly<Record<string, number>> = { 一: 1, 二: 2, 兩: 2, 三: 3, 四: 4, 五: 5, 六: 6, 七: 7, 八: 8, 九: 9 };

function hourOf(raw: string): number {
  if (/^\d+$/.test(raw)) return Number(raw);
  if (raw === "十") return 10;
  if (raw.includes("十")) {
    const [tens = "", ones = ""] = raw.split("十");
    return (tens === "" ? 1 : (CN_DIGITS[tens] ?? 0)) * 10 + (ones === "" ? 0 : (CN_DIGITS[ones] ?? 0));
  }
  return CN_DIGITS[raw] ?? Number.NaN;
}

function timeMinutes(word: string): number | null {
  const clock = /^(\d{1,2}):(\d{2})$/.exec(word.trim());
  if (clock !== null) return Number(clock[1]) * 60 + Number(clock[2]);
  const match = /(上午|早上|清晨|凌晨|中午|下午|傍晚|晚上|夜間|半夜)?\s*(\d{1,2}|[一二兩三四五六七八九十]{1,3})\s*(?:點|時|:|：)(?:\s*(\d{1,2})\s*分?)?/.exec(word);
  if (match === null) return null;
  let hour = hourOf(match[2] ?? "");
  if (!Number.isFinite(hour)) return null;
  const period = match[1] ?? "";
  if (/下午|傍晚|晚上|夜間/.test(period) && hour < 12) hour += 12;
  if (period === "中午" && hour < 11) hour += 12;
  if ((period === "半夜" || period === "凌晨") && hour === 12) hour = 0;
  if (hour > 23) return null;
  const minute = Number(match[3] ?? 0);
  return Number.isFinite(minute) && minute < 60 ? hour * 60 + minute : null;
}

/**
 * 票 #521：這一則有新增或改期待辦時，收集整句的時刻＋模型 dueTimeWords（使用者打過的），
 * 去重後扣掉已寫進待辦內容與「幫我盯著」真的用掉的，剩下整則只提醒一次。
 */
export function droppedTimeWords(
  said: string,
  modelTimes: readonly string[],
  todoContents: readonly string[],
  watchTimes: readonly string[],
): string[] {
  const found: { word: string; start: number; end: number }[] = [];
  for (const match of said.matchAll(ALL_TIME_WORD)) {
    const word = match[0].trim();
    const start = match.index ?? 0;
    if (word !== "") found.push({ word, start, end: start + match[0].length });
  }
  for (const match of said.matchAll(ALL_TIME_PERIOD)) {
    const start = match.index ?? 0;
    const end = start + match[0].length;
    if (found.some((entry) => start < entry.end && end > entry.start)) continue;
    found.push({ word: match[0].trim(), start, end });
  }
  found.sort((a, b) => a.start - b.start);
  const words = [...found.map((entry) => entry.word), ...modelTimes.map((word) => word.trim()).filter((word) => word !== "")];
  const contents = todoContents.map((content) => fold(content));
  const watch = new Set(watchTimes.map(timeMinutes).filter((minutes): minutes is number => minutes !== null));
  const seen = new Set<string>();
  return words.filter((word) => {
    const key = fold(word);
    if (key === "" || seen.has(key)) return false;
    seen.add(key);
    if (contents.some((content) => content.includes(key))) return false;
    const minutes = timeMinutes(word);
    return minutes === null || !watch.has(minutes);
  });
}

export const timeDroppedReply = (words: readonly string[]): string =>
  `待辦只記日期，${words.map((word) => `「${word}」`).join("")}的時刻沒有記到。`;

/** 要寫進待辦的字與期限；上限跟手動改內容同一個（120 字加「…」）。 */
export function todoWords(rawText: string, dueDate: string): { readonly text: string; readonly dueDate: string | undefined } {
  const text = rawText.trim();
  if (text.length === 0 || [...text].length > MAX_TODO_TEXT_CHARS + 1) throw ApiError.badRequest("待辦內容需 1–120 字");
  if (dueDate !== "" && !isValidDueDate(dueDate)) throw ApiError.badRequest("期限的日期格式不正確");
  return { text, dueDate: dueDate === "" ? undefined : dueDate };
}

/** 對話替「還沒有商機的品牌」順手開的那一個叫這個（跟舊資料的預設商機同名，不替使用者取名）。 */
export const UNNAMED_DEAL = "未命名商機";

/**
 * 開商機時接手沒人取過名的那一個：名字還是 [UNNAMED_DEAL]，版本除了改階段沒動過。
 * 改成新名字並回傳它的編號；沒有就是 null。
 */
export function takeUnnamedDeal(sql: SqlExecutor, brandId: string, shortName: string): string | null {
  const row = sql
    .exec(
      `SELECT deal_id FROM deal
        WHERE brand_id = ?1 AND short_name = ?2
          AND revision = 1 + (SELECT COUNT(*) FROM deal_stage_change c WHERE c.deal_id = deal.deal_id)
        ORDER BY rowid LIMIT 1`,
      brandId,
      UNNAMED_DEAL,
    )
    .toArray()[0] as Record<string, unknown> | undefined;
  if (row === undefined) return null;
  const dealId = String(row["deal_id"]);
  sql.exec("UPDATE deal SET short_name = ?, revision = revision + 1, updated_at = ? WHERE deal_id = ?", shortName, new Date().toISOString(), dealId);
  return dealId;
}

/**
 * 收掉剛建、沒人動過的那一件（跟「移除」同一個結果）；[removeDeal] 時，
 * 順手開的商機版本還是 1（沒改名、沒改階段）且底下沒有別的東西才一起刪。回傳刪掉的商機（沒刪是空字串）。
 */
export function undoTodo(sql: SqlExecutor, todoId: string, removeDeal: boolean): string {
  const row = sql.exec("SELECT state, revision, deal_id FROM todo WHERE todo_id = ?", todoId).toArray()[0] as
    | Record<string, unknown>
    | undefined;
  if (row === undefined) throw ApiError.notFound("找不到這張待辦");
  if (Number(row["revision"]) !== 1 || Number(row["state"]) !== TodoState.ADDED) throw ApiError.conflict("這件待辦已經動過，不能復原");
  sql.exec(
    "UPDATE todo SET state = ?, revision = 2, removed_at = ? WHERE todo_id = ?",
    TodoState.DISMISSED,
    new Date().toISOString(),
    todoId,
  );
  const dealId = typeof row["deal_id"] === "string" ? row["deal_id"] : "";
  if (!removeDeal || dealId === "") return "";
  const deal = sql.exec("SELECT revision FROM deal WHERE deal_id = ?", dealId).toArray()[0] as Record<string, unknown> | undefined;
  if (deal === undefined || Number(deal["revision"]) !== 1 || dealInUse(sql, dealId, todoId)) return "";
  sql.exec("DELETE FROM deal WHERE deal_id = ?", dealId);
  return dealId;
}
