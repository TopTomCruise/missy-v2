/**
 * 更新狀況建議套用的狀態機（票 #223）：所有逐項判斷都在這支純函式，
 * Durable Object 只負責把資料庫映射進來、把回傳的變更寫回去；`cloud/oracle/` 直接跑同一份。
 */
import { sameBrandDisplayName } from "./brands";
import { parseDueText } from "./draftProtocol";
import { DEAL_UPDATE_TIMEZONE, type DealUpdatePlanItem } from "./dealUpdateProtocol";

export type DealUpdateApplySkipReason =
  | "target_changed"
  | "target_not_in_deal"
  | "pending_already_answered"
  | "letter_unavailable"
  | "brand_name_taken"
  | "not_chosen";

/** 建議在資料庫裡的狀態（contract DealUpdateStatus）。 */
export type SuggestionApplyStatus = "pending" | "applied" | "no_suggestion" | "expired" | "dismissed";

export interface ApplyFactSnapshot {
  readonly factId: string;
  readonly dealId: string | null;
  readonly brandId: string;
  readonly draftId: string;
  readonly pendingId: string | null;
  readonly text: string;
  readonly state: "confirmed" | "customer_hope";
  readonly revision: number;
  readonly createdAt: string;
  readonly updatedAt: string | null;
  readonly confirmedAt: string | null;
  readonly laterUntil: string | null;
  readonly sourceJson: string | null;
  /** 這份內容來自哪幾場；刪掉其中一場時整份快照要拿掉。票 #539 前存的沒有這欄，只看 draftId。 */
  readonly fromDraftIds?: readonly string[];
}

export interface ApplyTodoSnapshot {
  readonly todoId: string;
  readonly dealId: string | null;
  readonly revision: number;
  /** DONE 或 DISMISSED：已結束的待辦不再被建議改寫。 */
  readonly finished: boolean;
}

export interface ApplyPendingSnapshot {
  readonly pendingId: string;
  /** open 以外都代表這題已經有答案或已被處理，舊建議不可再回答一次。 */
  readonly status: "open" | "answered" | "not_discussed" | "never_ask_again";
}

export interface ApplyLetterOwnershipSnapshot {
  readonly field: "subject" | "body";
  readonly revision: number;
}

export interface ApplyLetterSnapshot {
  readonly letterId: string;
  readonly dealId: string | null;
  readonly revision: number;
  readonly subject: string;
  readonly body: string;
  readonly ownership: readonly ApplyLetterOwnershipSnapshot[];
}

export interface ApplyBrandSnapshot {
  readonly brandId: string;
  readonly displayName: string;
  readonly revision: number;
}

export interface ApplyItemOutcome {
  readonly index: number;
  readonly applied: boolean;
  readonly reason: DealUpdateApplySkipReason | null;
  /** 套用 replace_fact 前的舊案情；其他情況為 null。 */
  readonly previousFact: ApplyFactSnapshot | null;
}

export type ApplyChange =
  | {
      readonly kind: "add_fact";
      readonly factId: string;
      readonly dealId: string;
      readonly brandId: string;
      readonly text: string;
      readonly quote: string;
      readonly occurredAt: string;
    }
  | {
      readonly kind: "replace_fact";
      readonly factId: string;
      readonly text: string;
      readonly quote: string;
      readonly occurredAt: string;
    }
  | {
      readonly kind: "close_todo";
      readonly todoId: string;
      readonly suggestionId: string;
      readonly quote: string;
      readonly closedAt: string;
    }
  | {
      readonly kind: "add_todo";
      readonly todoId: string;
      readonly dealId: string;
      readonly text: string;
      readonly quote: string;
      readonly dueDate: string | null;
      readonly dueAt: string | null;
      readonly occurredAt: string;
    }
  | {
      readonly kind: "answer_pending";
      readonly pendingId: string;
      readonly answer: string;
      readonly quote: string;
      readonly occurredAt: string;
    }
  | {
      readonly kind: "update_todo";
      readonly index: number;
      readonly todoId: string;
      readonly text: string | null;
      readonly dueDate: string | null;
      readonly dueAt: string | null;
      readonly revision: number;
      readonly occurredAt: string;
    }
  | {
      readonly kind: "revise_letter";
      readonly letterId: string;
      readonly dealId: string;
      readonly subject?: string;
      readonly body?: string;
      readonly reason: string;
      readonly quote: string;
      readonly revisedAt: string;
    }
  | {
      readonly kind: "rename_brand";
      readonly brandId: string;
      readonly displayName: string;
      readonly quote: string;
      readonly renamedAt: string;
    }
  | { readonly kind: "set_expected_close"; readonly date: string; readonly quote: string; readonly occurredAt: string }
  | { readonly kind: "set_progress"; readonly itemId: string; readonly valueJson: string | null };

export type DealUpdateApplyDecision =
  | { readonly kind: "expired" }
  | { readonly kind: "no_suggestion" }
  | {
      readonly kind: "apply";
      readonly results: readonly ApplyItemOutcome[];
      readonly changes: readonly ApplyChange[];
    }
  | { readonly kind: "already_applied"; readonly results: readonly ApplyItemOutcome[] };

export interface DecideDealUpdateApplyInput {
  readonly suggestionId: string;
  readonly dealId: string;
  readonly brandId: string;
  readonly status: SuggestionApplyStatus;
  readonly expiresAt: string;
  readonly items: readonly DealUpdatePlanItem[];
  readonly facts: readonly ApplyFactSnapshot[];
  readonly todos: readonly ApplyTodoSnapshot[];
  readonly pendings: readonly ApplyPendingSnapshot[];
  readonly letters?: readonly ApplyLetterSnapshot[];
  readonly brands?: readonly ApplyBrandSnapshot[];
  readonly expectedClose?: { readonly revision: number; readonly closed: boolean };
  /** 推進清單每一項目前的版本，和手機點名要套用的建議項次。 */
  readonly progress?: { readonly revisions: ReadonlyMap<string, number>; readonly chosen: ReadonlySet<number> };
  readonly storedResults: readonly ApplyItemOutcome[] | null;
  readonly nowMs: number;
  readonly timezone?: string;
  readonly nextFactId: (index: number) => string;
  readonly nextTodoId: (index: number) => string;
}

function isExpired(expiresAt: string, nowMs: number): boolean {
  const ms = Date.parse(expiresAt);
  return Number.isFinite(ms) && ms <= nowMs;
}

function skipped(index: number, reason: DealUpdateApplySkipReason): ApplyItemOutcome {
  return { index, applied: false, reason, previousFact: null };
}

export function decideDealUpdateApply(input: DecideDealUpdateApplyInput): DealUpdateApplyDecision {
  if (input.status === "expired") return { kind: "expired" };
  if (input.status === "applied") {
    return { kind: "already_applied", results: input.storedResults ?? [] };
  }
  if (isExpired(input.expiresAt, input.nowMs)) return { kind: "expired" };
  if (input.status === "no_suggestion" || input.status === "dismissed") return { kind: "no_suggestion" };

  const nowIso = new Date(input.nowMs).toISOString();
  const facts = new Map<string, ApplyFactSnapshot>();
  for (const fact of input.facts) facts.set(fact.factId, fact);
  const todos = new Map<string, ApplyTodoSnapshot>();
  for (const todo of input.todos) todos.set(todo.todoId, todo);
  const pendings = new Map<string, ApplyPendingSnapshot>();
  for (const pending of input.pendings) pendings.set(pending.pendingId, pending);
  const letters = new Map<string, ApplyLetterSnapshot>();
  for (const letter of input.letters ?? []) letters.set(letter.letterId, letter);
  const brands = new Map<string, ApplyBrandSnapshot>();
  for (const brand of input.brands ?? []) brands.set(brand.brandId, brand);
  const results: ApplyItemOutcome[] = [];
  const changes: ApplyChange[] = [];

  input.items.forEach((item, index) => {
    switch (item.kind) {
      case "add_fact": {
        results.push({ index, applied: true, reason: null, previousFact: null });
        changes.push({
          kind: "add_fact",
          factId: input.nextFactId(index),
          dealId: input.dealId,
          brandId: input.brandId,
          text: item.text,
          quote: item.quote,
          occurredAt: nowIso,
        });
        break;
      }
      case "replace_fact": {
        const target = facts.get(item.factId);
        if (target === undefined || target.dealId !== input.dealId) {
          results.push(skipped(index, "target_not_in_deal"));
          break;
        }
        if (target.revision !== item.baseRevision) {
          results.push(skipped(index, "target_changed"));
          break;
        }
        facts.set(target.factId, {
          ...target,
          text: item.text,
          revision: target.revision + 1,
          updatedAt: nowIso,
          laterUntil: null,
        });
        results.push({ index, applied: true, reason: null, previousFact: target });
        changes.push({
          kind: "replace_fact",
          factId: target.factId,
          text: item.text,
          quote: item.quote,
          occurredAt: nowIso,
        });
        break;
      }
      case "close_todo": {
        const target = todos.get(item.todoId);
        if (target === undefined || target.dealId !== input.dealId) {
          results.push(skipped(index, "target_not_in_deal"));
          break;
        }
        if (target.finished || target.revision !== item.baseRevision) {
          results.push(skipped(index, "target_changed"));
          break;
        }
        todos.set(target.todoId, { ...target, revision: target.revision + 1, finished: true });
        results.push({ index, applied: true, reason: null, previousFact: null });
        changes.push({
          kind: "close_todo",
          todoId: target.todoId,
          suggestionId: input.suggestionId,
          quote: item.quote,
          closedAt: nowIso,
        });
        break;
      }
      case "answer_pending": {
        const target = pendings.get(item.pendingId);
        if (target === undefined) {
          results.push(skipped(index, "target_not_in_deal"));
          break;
        }
        if (target.status !== "open") {
          results.push(skipped(index, "pending_already_answered"));
          break;
        }
        pendings.set(target.pendingId, { ...target, status: "answered" });
        results.push({ index, applied: true, reason: null, previousFact: null });
        changes.push({
          kind: "answer_pending",
          pendingId: target.pendingId,
          answer: item.answer,
          quote: item.quote,
          occurredAt: nowIso,
        });
        break;
      }
      case "add_todo": {
        results.push({ index, applied: true, reason: null, previousFact: null });
        const due = item.dueDate === undefined ? null : parseDueText(item.dueDate, input.timezone ?? DEAL_UPDATE_TIMEZONE);
        changes.push({
          kind: "add_todo",
          todoId: input.nextTodoId(index),
          dealId: input.dealId,
          text: item.text,
          quote: item.quote,
          dueDate: due?.dueDate ?? null,
          dueAt: due?.dueAt ?? null,
          occurredAt: nowIso,
        });
        break;
      }
      case "revise_letter": {
        const target = letters.get(item.letterId);
        if (target === undefined || target.dealId !== input.dealId) {
          results.push(skipped(index, "letter_unavailable"));
          break;
        }
        if (
          (item.subject !== undefined &&
            target.ownership.some((entry) => entry.field === "subject" && entry.revision > item.baseRevision)) ||
          (item.body !== undefined &&
            target.ownership.some((entry) => entry.field === "body" && entry.revision > item.baseRevision))
        ) {
          results.push(skipped(index, "target_changed"));
          break;
        }
        const nextRevision = target.revision + 1;
        const ownership = [...target.ownership];
        const mark = (field: "subject" | "body"): void => {
          const indexOf = ownership.findIndex((entry) => entry.field === field);
          if (indexOf >= 0) ownership[indexOf] = { field, revision: nextRevision };
          else ownership.push({ field, revision: nextRevision });
        };
        if (item.subject !== undefined) mark("subject");
        if (item.body !== undefined) mark("body");
        letters.set(target.letterId, {
          ...target,
          revision: nextRevision,
          ...(item.subject === undefined ? {} : { subject: item.subject }),
          ...(item.body === undefined ? {} : { body: item.body }),
          ownership,
        });
        results.push({ index, applied: true, reason: null, previousFact: null });
        changes.push({
          kind: "revise_letter",
          letterId: target.letterId,
          dealId: input.dealId,
          ...(item.subject === undefined ? {} : { subject: item.subject }),
          ...(item.body === undefined ? {} : { body: item.body }),
          reason: item.reason,
          quote: item.quote,
          revisedAt: nowIso,
        });
        break;
      }
      case "rename_brand": {
        const target = brands.get(item.brandId);
        if (target === undefined || item.brandId !== input.brandId) {
          results.push(skipped(index, "target_not_in_deal"));
          break;
        }
        if (target.revision !== item.baseRevision) {
          results.push(skipped(index, "target_changed"));
          break;
        }
        if (
          [...brands.values()].some(
            (brand) => brand.brandId !== target.brandId && sameBrandDisplayName(brand.displayName, item.newName),
          )
        ) {
          results.push(skipped(index, "brand_name_taken"));
          break;
        }
        brands.set(target.brandId, { ...target, displayName: item.newName, revision: target.revision + 1 });
        results.push({ index, applied: true, reason: null, previousFact: null });
        changes.push({
          kind: "rename_brand",
          brandId: target.brandId,
          displayName: item.newName,
          quote: item.quote,
          renamedAt: nowIso,
        });
        break;
      }
      case "set_progress": {
        if (input.progress?.chosen.has(index) !== true) {
          results.push(skipped(index, "not_chosen"));
          break;
        }
        if ((input.progress.revisions.get(item.itemId) ?? 0) !== item.baseRevision) {
          results.push(skipped(index, "target_changed"));
          break;
        }
        results.push({ index, applied: true, reason: null, previousFact: null });
        changes.push({ kind: "set_progress", itemId: item.itemId, valueJson: item.valueJson });
        break;
      }
      case "set_expected_close": {
        const current = input.expectedClose;
        if (current === undefined || current.closed || current.revision !== item.baseRevision) {
          results.push(skipped(index, "target_changed"));
          break;
        }
        results.push({ index, applied: true, reason: null, previousFact: null });
        changes.push({ kind: "set_expected_close", date: item.date, quote: item.quote, occurredAt: nowIso });
        break;
      }
      case "update_todo": {
        const target = todos.get(item.todoId);
        if (target === undefined || target.dealId !== input.dealId) {
          results.push(skipped(index, "target_not_in_deal"));
          break;
        }
        if (target.finished || target.revision !== item.baseRevision) {
          results.push(skipped(index, "target_changed"));
          break;
        }
        let dueDate: string | null = null;
        let dueAt: string | null = null;
        if (item.dueDate !== undefined) {
          const due = parseDueText(item.dueDate, input.timezone ?? DEAL_UPDATE_TIMEZONE);
          if (due === null) {
            results.push(skipped(index, "target_changed"));
            break;
          }
          dueDate = due.dueDate ?? null;
          dueAt = due.dueAt ?? null;
        }
        if (item.text === undefined && dueDate === null && dueAt === null) {
          results.push(skipped(index, "target_changed"));
          break;
        }
        todos.set(target.todoId, { ...target, revision: target.revision + 1 });
        results.push({ index, applied: true, reason: null, previousFact: null });
        changes.push({
          kind: "update_todo",
          index,
          todoId: target.todoId,
          text: item.text ?? null,
          dueDate,
          dueAt,
          revision: target.revision + 1,
          occurredAt: nowIso,
        });
        break;
      }
      default: {
        const _exhaustive: never = item;
        throw new Error(`未知的更新建議種類：${String(_exhaustive)}`);
      }
    }
  });

  return { kind: "apply", results, changes };
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null && !Array.isArray(value);
}

function isSkipReason(value: unknown): value is DealUpdateApplySkipReason | null {
  return (
    value === null ||
    value === "target_changed" ||
    value === "target_not_in_deal" ||
    value === "pending_already_answered" ||
    value === "letter_unavailable" ||
    value === "brand_name_taken"
  );
}

function isFactSnapshot(value: unknown): value is ApplyFactSnapshot {
  if (!isRecord(value)) return false;
  return (
    typeof value["factId"] === "string" &&
    (value["dealId"] === null || typeof value["dealId"] === "string") &&
    typeof value["brandId"] === "string" &&
    typeof value["draftId"] === "string" &&
    (value["pendingId"] === null || typeof value["pendingId"] === "string") &&
    typeof value["text"] === "string" &&
    (value["state"] === "confirmed" || value["state"] === "customer_hope") &&
    typeof value["revision"] === "number" &&
    typeof value["createdAt"] === "string" &&
    (value["updatedAt"] === null || typeof value["updatedAt"] === "string") &&
    (value["confirmedAt"] === null || typeof value["confirmedAt"] === "string") &&
    (value["laterUntil"] === null || typeof value["laterUntil"] === "string") &&
    (value["sourceJson"] === null || typeof value["sourceJson"] === "string") &&
    (value["fromDraftIds"] === undefined || Array.isArray(value["fromDraftIds"]))
  );
}

function isItemOutcome(value: unknown): value is ApplyItemOutcome {
  if (!isRecord(value)) return false;
  return (
    typeof value["index"] === "number" &&
    typeof value["applied"] === "boolean" &&
    isSkipReason(value["reason"]) &&
    (value["previousFact"] === null || isFactSnapshot(value["previousFact"]))
  );
}

/** 讀回存在建議表裡的逐項結果；格式壞了回 null，讓呼叫端明確報錯而不是默默重套。 */
export function parseStoredApplyOutcomes(raw: string | null): readonly ApplyItemOutcome[] | null {
  if (raw === null) return null;
  const parsed: unknown = JSON.parse(raw);
  if (!Array.isArray(parsed) || !parsed.every(isItemOutcome)) return null;
  return parsed;
}
