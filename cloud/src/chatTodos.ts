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

/** 使用者講的時刻字眼：先認模型照抄的那幾個字（要真的打過），再從期限原話裡找。 */
export function timeWordsOf(typedTime: string, words: string): string {
  if (typedTime !== "") return typedTime;
  return TIME_WORD.exec(words)?.[0]?.trim() ?? (TIME_PERIOD.test(words) ? words.trim() : "");
}

/**
 * 模型只摘出日期（dueWords 沒帶時刻）時，看使用者當句期限原話附近有沒有講時刻。
 * 只在 dueWords 出現的那個小句裡找，避免把另一件事的時刻算到這一件。
 */
export function timeWordsInUserText(typedTime: string, words: string, userText: string): string {
  const direct = timeWordsOf(typedTime, words);
  if (direct !== "" || words === "") return direct;
  const breaks = /[，,。；;！!？?\n]/;
  let from = 0;
  while (true) {
    const at = userText.indexOf(words, from);
    if (at < 0) return "";
    let start = at;
    while (start > 0 && !breaks.test(userText[start - 1] ?? "")) start -= 1;
    let end = at + words.length;
    while (end < userText.length && !breaks.test(userText[end] ?? "")) end += 1;
    const clause = userText.slice(start, end);
    const found = TIME_WORD.exec(clause)?.[0]?.trim() ?? TIME_PERIOD.exec(clause)?.[0] ?? "";
    if (found !== "") return found;
    from = at + words.length;
  }
}

export const timeDroppedReply = (words: string): string => `待辦只記日期，「${words}」的時刻沒有記到。`;

export interface FailedDueInfo {
  /** 指到的那一件還在不在（不在或不是待辦時分不清是不是替代，整批新增都先擋下並明說）。 */
  readonly known: boolean;
  readonly brandIds: readonly string[];
  readonly text: string;
}

/** 同一件事的模型改寫（例如「寄合約」寫成「寄送合約」）也算同一件。 */
function similarWords(left: string, right: string): boolean {
  const a = [...fold(left).replace(/[^\p{L}\p{N}]/gu, "")];
  const b = [...fold(right).replace(/[^\p{L}\p{N}]/gu, "")];
  if (a.length === 0 || b.length === 0) return false;
  const counts = new Map<string, number>();
  for (const char of a) counts.set(char, (counts.get(char) ?? 0) + 1);
  let common = 0;
  for (const char of b) {
    const left = counts.get(char) ?? 0;
    if (left > 0) {
      common += 1;
      counts.set(char, left - 1);
    }
  }
  return common * 5 >= Math.min(a.length, b.length) * 3;
}

/**
 * 票 #521：改期失敗時，只擋「同一品牌、同一件事的新增代替」；不同品牌或不同事情的照留。
 * 被擋下的新增要回報是哪一件，不能默默少一件。
 */
export function splitSubstituteAdds<
  T extends { readonly action: string; readonly brand?: { readonly brandId?: string; readonly newName?: string }; readonly text?: string },
>(actions: readonly T[], failedDues: readonly FailedDueInfo[]): { readonly kept: T[]; readonly dropped: string[] } {
  const kept: T[] = [];
  const dropped: string[] = [];
  for (const action of actions) {
    if (action.action !== "todo.add" || typeof action.text !== "string") {
      kept.push(action);
      continue;
    }
    const text = action.text;
    const addBrand = action.brand?.brandId ?? "";
    const substitute = failedDues.some((failed) => {
      if (!failed.known) return true;
      return addBrand !== "" && failed.brandIds.includes(addBrand) && similarWords(failed.text, text);
    });
    if (substitute) dropped.push(text);
    else kept.push(action);
  }
  return { kept, dropped };
}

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
