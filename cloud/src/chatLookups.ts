/**
 * 票 #419：對話查詢的資料讀取。只讀；帳號檢查在 WorkspaceDO。
 * 條件、日期範圍、排序由這裡算；要不要列跟手機商機頁同一套（Android `TodoSnooze.visible`）。
 */
import { TodoState } from "../../contract/gen/ts/missy/v2/todo_pb.js";
import type { SqlExecutor } from "./migrations";

export interface TodoQuery {
  readonly brandId?: string;
  readonly keyword?: string;
  /** YYYY-MM-DD，含當天；有給任一個，沒期限的就不算。 */
  readonly dueFrom?: string;
  readonly dueTo?: string;
  /** open＝還沒完成（移除的、稍後中的不算）。 */
  readonly status: "open" | "done";
  readonly order: "asc" | "desc";
}

export interface TodoHit {
  readonly todoId: string;
  readonly dealId: string;
  readonly draftId: string;
  readonly text: string;
  /** YYYY-MM-DD；沒期限是空字串。 */
  readonly dueDate: string;
  /** 有明確時刻才有的 ISO 時間；沒有是空字串。 */
  readonly dueAt: string;
  readonly revision: number;
  readonly brandId: string;
  readonly brandName: string;
  readonly dealName: string;
  /** 還沒按「加入待辦」的建議。 */
  readonly suggested: boolean;
}

export type Row = Record<string, string | number | null>;

export const textOf = (row: Row, column: string): string => {
  const value = row[column];
  return typeof value === "string" ? value : "";
};

export const taipeiDay = new Intl.DateTimeFormat("en-CA", { timeZone: "Asia/Taipei" });

function dueDateOf(row: Row): string {
  const date = textOf(row, "due_date");
  if (date !== "") return date;
  const at = textOf(row, "due_at");
  return at === "" ? "" : taipeiDay.format(new Date(at));
}

/** 比對關鍵字：全半形、大小寫、台／臺與空白不算差別。 */
export const fold = (value: string): string => value.normalize("NFKC").toLowerCase().replaceAll("臺", "台").replace(/\s/g, "");

function listed(row: Row, status: TodoQuery["status"], nowMs: number): boolean {
  const state = Number(row["state"]);
  if (state === TodoState.DISMISSED) return false;
  if (status === "done") return state === TodoState.DONE;
  if (state === TodoState.DONE) return false;
  const snoozed = textOf(row, "snoozed_until");
  const waits = state === TodoState.ADDED || state === TodoState.SNOOZED;
  return !(waits && snoozed !== "" && Date.parse(snoozed) > nowMs);
}

const TODO_ROWS = `SELECT t.todo_id, t.draft_id, t.text, t.due_at, t.due_date, t.state, t.snoozed_until, t.deal_id, t.revision,
       deal.short_name AS deal_name, brand.brand_id AS brand_id, brand.display_name AS brand_name
  FROM todo t
  LEFT JOIN draft ON draft.draft_id = t.draft_id
  LEFT JOIN deal ON deal.deal_id = t.deal_id
  LEFT JOIN brand ON brand.brand_id = COALESCE(deal.brand_id, draft.brand_id)`;

const todoHit = (row: Row): TodoHit => ({
  todoId: textOf(row, "todo_id"),
  dealId: textOf(row, "deal_id"),
  draftId: textOf(row, "draft_id"),
  text: textOf(row, "text"),
  dueDate: dueDateOf(row),
  dueAt: textOf(row, "due_at"),
  revision: Number(row["revision"] ?? 0),
  brandId: textOf(row, "brand_id"),
  brandName: textOf(row, "brand_name"),
  dealName: textOf(row, "deal_name"),
  suggested: Number(row["state"]) === TodoState.SUGGESTED,
});

/** 指名那一件（票 #420）：完成的、稍後中的都還在；移除的當沒有。 */
export function todoById(sql: SqlExecutor, todoId: string): (TodoHit & { readonly done: boolean }) | null {
  const row = (sql.exec(`${TODO_ROWS} WHERE t.todo_id = ?`, todoId).toArray() as Row[])[0];
  if (row === undefined || Number(row["state"]) === TodoState.DISMISSED) return null;
  return { ...todoHit(row), done: Number(row["state"]) === TodoState.DONE };
}

export function queryTodos(sql: SqlExecutor, query: TodoQuery, nowMs: number): TodoHit[] {
  const rows = sql.exec(`${TODO_ROWS} ORDER BY t.rowid`).toArray() as Row[];
  const keyword = fold(query.keyword ?? "");
  const hits = rows
    .filter((row) => listed(row, query.status, nowMs))
    .filter((row) => query.brandId === undefined || textOf(row, "brand_id") === query.brandId)
    .map(todoHit)
    .filter((hit) => keyword === "" || fold(`${hit.text}\n${hit.dealName}`).includes(keyword))
    .filter((hit) => query.dueFrom === undefined || (hit.dueDate !== "" && hit.dueDate >= query.dueFrom))
    .filter((hit) => query.dueTo === undefined || (hit.dueDate !== "" && hit.dueDate <= query.dueTo));
  const sign = query.order === "asc" ? 1 : -1;
  // 沒期限的不管哪個方向都排最後；同一天照建立順序。
  return hits.sort((a, b) => {
    if (a.dueDate === b.dueDate) return 0;
    if (a.dueDate === "" || b.dueDate === "") return a.dueDate === "" ? 1 : -1;
    return a.dueDate < b.dueDate ? -sign : sign;
  });
}
