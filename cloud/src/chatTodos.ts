// 對話加待辦與收回（票 #375）的規則。交易、回執與帳號檢查在 WorkspaceDO。
import { TodoState } from "../../contract/gen/ts/missy/v2/todo_pb.js";
import { formatDateTable } from "./draftProtocol";
import { ApiError } from "./errors";
import type { SqlExecutor } from "./migrations";
import { dealInUse } from "./undoCreate";

export const MAX_TODO_TEXT_CHARS = 120;

/** 模型給的日期要在給它看的那張兩週表裡；不在就當沒給。 */
export function dueWithinTable(value: unknown, now: Date): string {
  return typeof value === "string" && /^\d{4}-\d{2}-\d{2}$/.test(value) && formatDateTable(now).includes(`- ${value}（`) ? value : "";
}

function isDate(value: string): boolean {
  if (!/^\d{4}-\d{2}-\d{2}$/.test(value)) return false;
  const parsed = new Date(`${value}T00:00:00Z`);
  return !Number.isNaN(parsed.getTime()) && parsed.toISOString().startsWith(value);
}

/** 要寫進待辦的字與期限；上限跟手動改內容同一個（120 字加「…」）。 */
export function todoWords(rawText: string, dueDate: string): { readonly text: string; readonly dueDate: string | undefined } {
  const text = rawText.trim();
  if (text.length === 0 || [...text].length > MAX_TODO_TEXT_CHARS + 1) throw ApiError.badRequest("待辦內容需 1–120 字");
  if (dueDate !== "" && !isDate(dueDate)) throw ApiError.badRequest("期限的日期格式不正確");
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
