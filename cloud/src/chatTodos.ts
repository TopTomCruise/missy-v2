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

/**
 * 一個時刻的完整寫法；抓字與換算都只用這一條（票 #521）。
 * 「週二三點」的二是星期、「三點五家」的五是數量、「3點 12/31」的 12 是日期，都不算進時刻；
 * 「早一點」「一點點」是程度、「第二點」是清單第幾項，都不是鐘點。
 */
const TIME = new RegExp(
  [
    "(?:(上午|早上|清晨|凌晨|中午|下午|傍晚|晚上|夜間|半夜)\\s*)?",
    "(?<!週|周|星期|禮拜)(?<!第[\\s零一二兩三四五六七八九十\\d]*)(?!(?<=[早晚快慢有多少好大小高低近遠差這那])一點|一點點)((?<!\\d)(?:2[0-3]|[01]?\\d)|二十[一二三]?|十[一二三四五六七八九]?|[零一二兩三四五六七八九])\\s*",
    "(?::\\s*([0-5]\\d)(?!\\d)",
    "|[點時](?:\\s*(?:(半)|([一三])刻|([0-5]?\\d|[二三四五]?十[一二三四五六七八九]?|零?[一二三四五六七八九])\\s*分",
    "|([0-5]\\d|[二三四五]?十[一二三四五六七八九]?|零[一二三四五六七八九])(?![\\d一二三四五六七八九十/月日號])))?)",
  ].join(""),
  "g",
);
const PERIOD = /上午|早上|清晨|凌晨|中午|下午|傍晚|晚上|夜間|半夜/g;
const CN_DIGITS = "零一二三四五六七八九";
const halfWidth = (text: string): string => text.normalize("NFKC");

function numberOf(raw: string): number {
  if (/^\d+$/.test(raw)) return Number(raw);
  const digits = raw.replace("兩", "二");
  if (!digits.includes("十")) return CN_DIGITS.indexOf(digits.slice(-1));
  const [tens = "", ones = ""] = digits.split("十");
  return (tens === "" ? 1 : CN_DIGITS.indexOf(tens)) * 10 + (ones === "" ? 0 : CN_DIGITS.indexOf(ones));
}

/** 這個時刻可能是一天的第幾分鐘：沒講上下午的「三點」有兩個；不是時刻就是空的。 */
function timeMinutes(word: string): readonly number[] {
  const match = [...halfWidth(word).matchAll(TIME)][0];
  if (match === undefined) return [];
  const [, period = "", rawHour = "", clock, half, quarter, minuted, bare] = match;
  const hour = numberOf(rawHour);
  const minute = half !== undefined ? 30 : quarter !== undefined ? numberOf(quarter) * 15 : numberOf(clock ?? minuted ?? bare ?? "0");
  const at = (h: number): number => h * 60 + minute;
  if (period === "") return hour >= 1 && hour <= 12 ? [at(hour % 12), at((hour % 12) + 12)] : [at(hour)];
  if (/下午|傍晚/.test(period)) return [at(hour < 12 ? hour + 12 : hour)];
  if (/晚上|夜間/.test(period)) return [at(hour === 12 ? 0 : hour < 12 ? hour + 12 : hour)];
  if (period === "中午") return [at(hour < 11 ? hour + 12 : hour)];
  return [at(hour === 12 ? 0 : hour)];
}

/** 句子裡的時刻，照出現順序；只講時段（「下午」）的也算。 */
function scanTimeWords(text: string): string[] {
  const said = halfWidth(text);
  const found = [...said.matchAll(TIME)].map((match) => ({ word: match[0], start: match.index }));
  const inTime = (start: number): boolean => found.some((entry) => start >= entry.start && start < entry.start + entry.word.length);
  const periods = [...said.matchAll(PERIOD)].map((match) => ({ word: match[0], start: match.index })).filter((entry) => !inTime(entry.start));
  return [...found, ...periods].sort((a, b) => a.start - b.start).map((entry) => entry.word);
}

/**
 * 票 #521：這一則有新增或改期待辦時，收集整句的時刻＋模型 dueTimeWords（使用者打過的），
 * 去重、扣掉已寫進待辦內容與「幫我盯著」真的用掉的，都用同一時刻比；時段字維持字串比。
 */
export function droppedTimeWords(
  said: string,
  modelTimes: readonly string[],
  todoContents: readonly string[],
  watchTimes: readonly string[],
): string[] {
  const scanned = scanTimeWords(said);
  // 模型只抄到半截（「下午三點半」抄成「三點」）時，以句子裡完整的那個為準。
  const extra = modelTimes.filter((word) => !scanned.some((full) => fold(full).includes(fold(word))));
  const contents = todoContents.map(fold);
  // 提醒存的是 24 小時制 HH:MM，沒有上下午的疑問。
  const used = new Set(watchTimes.map((time) => Number(time.slice(0, 2)) * 60 + Number(time.slice(3, 5))));
  for (const minutes of todoContents.flatMap(scanTimeWords).flatMap(timeMinutes)) used.add(minutes);
  const seen = new Set<string>();
  return [...scanned, ...extra].filter((word) => {
    const key = fold(word);
    const minutes = timeMinutes(word);
    if (key === "" || seen.has(key) || minutes.some((minute) => used.has(minute))) return false;
    seen.add(key);
    for (const minute of minutes) used.add(minute);
    return minutes.length > 0 || !contents.some((content) => content.includes(key));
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
