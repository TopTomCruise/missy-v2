import { create, fromJson, type JsonValue } from "@bufbuild/protobuf";
import { timestampFromDate } from "@bufbuild/protobuf/wkt";

import { TodoCardSchema, TodoCloseSourceSchema, type TodoCard, TodoDueSource, TodoDueState, TodoState } from "../../contract/gen/ts/missy/v2/todo_pb.js";
import { sourceRefFrom } from "./draftEvidence";
import { todoAutoStateMessage } from "./draftAutoActions";
import { todoAskMessage } from "./todoAskCard";
import type { SqlExecutor } from "./migrations";
import { maybeText, num, text } from "./rows";

const JSON_READ = { ignoreUnknownFields: true } as const;

export interface InsertTodoInput {
  readonly todoId: string;
  readonly draftId: string;
  readonly text: string;
  readonly dueDate: string | undefined;
  readonly dueAt: string | undefined;
  readonly dueSource: TodoDueSource;
  readonly state: TodoState;
  readonly autoState?: number;
  readonly acceptsInput: boolean;
  readonly quickReplies: readonly string[];
  readonly sourceRefJson: string | null;
  readonly reminderTitle: string;
  readonly dealId: string | null;
  readonly dealFollowsDraft?: boolean;
  readonly imported?: boolean;
}

/** 會後草稿與更新狀況新增待辦共用同一個寫入程式，欄位語意只留在這裡。 */
export function insertTodoRow(sql: SqlExecutor, input: InsertTodoInput): void {
  sql.exec(
    `INSERT INTO todo (todo_id, draft_id, text, due_state, due_at, due_date, due_source, state, snoozed_until,
                       accepts_input, quick_replies_json, source_ref_json, removal_reason, revision, reminder_title, deal_id, auto_state, deal_follows_draft)
     VALUES (?, ?, ?, ?, ?, ?, ?, ?, NULL, ?, ?, ?, NULL, ?, ?, ?, ?, ?)`,
    input.todoId,
    input.draftId,
    input.text,
    input.dueDate !== undefined || input.dueAt !== undefined ? TodoDueState.FIXED : TodoDueState.PENDING,
    input.dueAt ?? null,
    input.dueDate ?? null,
    input.dueSource,
    input.state,
    input.acceptsInput ? 1 : 0,
    JSON.stringify(input.quickReplies),
    input.sourceRefJson,
    1,
    input.reminderTitle,
    input.dealId,
    input.autoState ?? 0,
    input.dealFollowsDraft === false ? 0 : 1,
  );
  if (input.imported) sql.exec("INSERT INTO imported_todo (todo_id) VALUES (?)", input.todoId);
}

export function todoCardMessage(workspaceId: string, sql: SqlExecutor, row: unknown, draftId: string, nowMs?: number): TodoCard {
  const dueAt = maybeText(row, "due_at");
  const sourceRef = sourceRefFrom(maybeText(row, "source_ref_json"));
  const snoozedUntil = maybeText(row, "snoozed_until");
  const dueState = num(row, "due_state") as TodoDueState;
  const reminderTitle = maybeText(row, "reminder_title");
  const dealId = maybeText(row, "deal_id");
  const dealShortName =
    dealId === null
      ? ""
      : (maybeText(sql.exec("SELECT short_name FROM deal WHERE deal_id = ?", dealId).toArray()[0] ?? {}, "short_name") ?? "");
  const closeSourceJson = maybeText(row, "close_source_json");
  const ask = todoAskMessage(sql, row, nowMs);
  return create(TodoCardSchema, {
    workspaceId,
    todoId: text(row, "todo_id"),
    draftId,
    text: text(row, "text"),
    due: {
      state: dueState,
      source: num(row, "due_source") as TodoDueSource,
      ...(dueAt === null ? {} : { dueAt: timestampFromDate(new Date(dueAt)) }),
      ...(maybeText(row, "due_date") === null ? {} : { dueDate: maybeText(row, "due_date") ?? "" }),
    },
    state: num(row, "state") as TodoState,
    ...(snoozedUntil === null ? {} : { snoozedUntil: timestampFromDate(new Date(snoozedUntil)) }),
    acceptsInput: num(row, "accepts_input") === 1,
    quickReplies: JSON.parse(text(row, "quick_replies_json")) as string[],
    ...(sourceRef ? { sourceRef } : {}),
    ...(reminderTitle === null || reminderTitle.length === 0 ? {} : { reminderTitle }),
    revision: BigInt(num(row, "revision")),
    autoState: todoAutoStateMessage(row),
    ...(ask === undefined ? {} : { ask }),
    ...(dealId === null ? {} : { dealId }),
    ...(dealShortName.length === 0 ? {} : { dealShortName }),
    ...(closeSourceJson === null
      ? {}
      : { closeSource: fromJson(TodoCloseSourceSchema, JSON.parse(closeSourceJson) as JsonValue, JSON_READ) }),
  });
}
