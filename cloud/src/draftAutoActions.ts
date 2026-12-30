/**
 * 票 #508：會後草稿自動歸案與加入待辦、以及持久化的復原。
 * 這裡只管自動狀態的決定與 SQL 寫入；草稿本身與回執在 WorkspaceDO。
 * 舊草稿的 auto_actions_enabled 是 0，任何自動補做都不會碰到它們。
 */
import { create, fromJson, toJson, type JsonValue } from "@bufbuild/protobuf";

import {
  AssignDraftTodoDealResultSchema,
  DraftAutoUndoScope,
  UndoDraftAutoActionsResultSchema,
  UndoDraftAutoActionsSchema,
  type AssignDraftTodoDeal,
  type UndoDraftAutoActions,
} from "../../contract/gen/ts/missy/v2/draft_auto_pb.js";
export { UndoDraftAutoActionsSchema, AssignDraftTodoDealSchema } from "../../contract/gen/ts/missy/v2/draft_auto_pb.js";
import { DraftAutoAssignmentState, DraftSchema, type Draft } from "../../contract/gen/ts/missy/v2/draft_pb.js";
import type { Receipt } from "../../contract/gen/ts/missy/v2/mutation_pb.js";
import type { MutationRef } from "../../contract/gen/ts/missy/v2/mutation_pb.js";
import { TodoAutoState, TodoState } from "../../contract/gen/ts/missy/v2/todo_pb.js";
import type { Deal } from "../../contract/gen/ts/missy/v2/deal_pb.js";
import type { DealProgress } from "../../contract/gen/ts/missy/v2/deal_progress_pb.js";
import type { ExpectedClose } from "../../contract/gen/ts/missy/v2/expected_close_pb.js";
import type { DraftAutoAction } from "../../contract/gen/ts/missy/v2/auto_action_pb.js";
import { moveDraftProgress, undoDraftProgressAuto } from "./dealProgress";
import { moveDraftEstimate, undoDraftCloseAuto } from "./dealExpectedClose";
import { moveDraftStage, undoDraftStageAuto } from "./dealStageAuto";
import { retireDraftProgressAsksForMove } from "./progressAsk";
import { NEW_DEAL_REF } from "./entityAutoFacts";
import { applyEntityAutoUndo, hasActiveAutoEntity } from "./entityAutoSql";
import { buildBrandFactMessage, undoDraftCareItems } from "./careItemSql";
import type { BrandFact } from "../../contract/gen/ts/missy/v2/pending_pb.js";
import { dismissedTodosByDeal } from "./dismissedTodos";
import { ApiError } from "./errors";
import type { SqlExecutor } from "./migrations";
import { maybeText, num } from "./rows";

/** 資料庫裡存的待辦自動狀態：0 不是、1 自動加入、2 已復原或依規則不加、3 復原時留下、4 使用者回答後加入。 */
export type StoredTodoAutoState = 0 | 1 | 2 | 3 | 4;
export type StoredAssignmentAutoState = 0 | 1 | 2 | 3;

export interface AutoTodoSnapshot {
  readonly todoId: string;
  readonly text: string;
  readonly state: TodoState;
  readonly revision: number;
  readonly snoozedUntil: string | null;
  readonly autoState: StoredTodoAutoState;
  readonly dealId?: string | null;
  readonly dealFollowsDraft?: boolean;
  /** 這件待辦最後一次由系統或使用者回答加入時的版次；用來區分之後的人工編輯。 */
  readonly autoBaseRevision?: number;
}

export interface AutoUndoInput {
  readonly assignment: StoredAssignmentAutoState;
  readonly todos: readonly AutoTodoSnapshot[];
  readonly scope: DraftAutoUndoScope;
  readonly todoId: string;
}

export interface AutoUndoPlan {
  readonly applied: boolean;
  readonly problem: "none" | "not_found" | "conflict";
  readonly assignment: StoredAssignmentAutoState;
  readonly todos: readonly AutoTodoSnapshot[];
  readonly keptTodoCount: number;
  readonly changed: boolean;
}

const stateOf = (raw: number): TodoState => raw as TodoState;

/** 使用者還沒動過的自動待辦：加入後版次沒再被人工改過、ADDED、沒有稍後時間。 */
export function untouchedAutoTodo(todo: AutoTodoSnapshot): boolean {
  return (
    (todo.autoState === 1 || todo.autoState === 4) &&
    todo.state === TodoState.ADDED &&
    todo.revision === (todo.autoBaseRevision ?? 1) &&
    todo.snoozedUntil === null
  );
}

/** 使用者說過「以後別推這類」的文字比對：去掉空白與標點、NFKC、忽略大小寫；互相包含算同一類。 */
export function matchesDismissedTodo(text: string, dismissed: readonly string[]): boolean {
  const squeeze = (value: string): string =>
    value
      .normalize("NFKC")
      .toLowerCase()
      .replace(/[\s\p{P}\p{S}]/gu, "");
  const wanted = squeeze(text);
  if (wanted.length === 0) return false;
  return dismissed.some((item) => {
    const other = squeeze(item);
    return other.length > 0 && (wanted === other || wanted.includes(other) || other.includes(wanted));
  });
}

/** 新草稿的歸案狀態：使用者先選好（confirmed）或猜不到就沒有 Missy 自動歸案；猜到既有商機才 APPLIED。 */
export function planCreateAssignmentState(confirmedDeal: boolean, guess: string | null): StoredAssignmentAutoState {
  return !confirmedDeal && guess !== null ? DraftAutoAssignmentState.APPLIED : DraftAutoAssignmentState.UNSPECIFIED;
}

/** 草稿建立時每一張待辦的自動狀態：有目標商機且不是已說過別推的同類，就直接加入。 */
export interface PlanTodoInput {
  readonly text: string;
  /** undefined＝模型沒給（沿用整場猜的）；空字串＝分不出；其他＝指定商機 id。 */
  readonly dealId?: string;
}

export interface PlannedTodo {
  readonly state: TodoState;
  readonly autoState: StoredTodoAutoState;
  readonly dealId: string | null;
  readonly dealFollowsDraft: boolean;
}

export function planCreateTodos(
  draftDealId: string | null,
  validDeals: readonly { readonly dealId: string }[],
  dismissedByDeal: (dealId: string) => readonly string[],
  todos: readonly PlanTodoInput[],
  /** 模型整場猜的商機（可能被使用者指定的 draftDealId 覆蓋）；跟它一致的待辦算跟隨整場。 */
  modelDealId: string | null = draftDealId,
  /** 有給＝[draftDealId] 是這場剛新建的商機。 */
  newDeal?: { readonly multipleDeals: boolean },
): readonly PlannedTodo[] {
  const validIds = new Set(validDeals.map((deal) => deal.dealId));
  // 整場只談這一件新商機時，留空的待辦也是它的；有待辦指到別案、或模型說不只一件，留空的才是真的分不出。
  const onlyNewDeal =
    newDeal !== undefined &&
    !newDeal.multipleDeals &&
    !todos.some((todo) => todo.dealId !== undefined && todo.dealId !== draftDealId && validIds.has(todo.dealId));
  return todos.map((todo) => {
    // 剛新建商機時，整個漏掉欄位跟留空一樣：模型沒說是哪一件。
    const ref = newDeal === undefined ? todo.dealId : (todo.dealId ?? "");
    const meansNewDeal = newDeal !== undefined && (ref === NEW_DEAL_REF || (ref === "" && onlyNewDeal));
    const explicit = meansNewDeal ? undefined : ref;
    let target: string | null;
    let follows: boolean;
    if (explicit === undefined) {
      target = draftDealId;
      follows = true;
    } else if (explicit.length === 0 || !validIds.has(explicit)) {
      target = null;
      follows = true;
    } else {
      // 先看這件是不是跟著模型整場猜的商機：是的話套用使用者後來的整場選擇，其餘才是真正跨商機。
      target = modelDealId !== null && explicit === modelDealId ? draftDealId : explicit;
      follows = draftDealId === null ? false : target === draftDealId;
    }
    if (target === null) return { state: TodoState.SUGGESTED, autoState: 0, dealId: null, dealFollowsDraft: false };
    if (matchesDismissedTodo(todo.text, dismissedByDeal(target))) {
      return { state: TodoState.SUGGESTED, autoState: 2, dealId: target, dealFollowsDraft: follows };
    }
    return { state: TodoState.ADDED, autoState: 1, dealId: target, dealFollowsDraft: follows };
  });
}

/** 草稿第一次選好商機（原本未歸案）時，把還停在待決的待辦一起加入；已復原／不加的不再補。 */
export function planAddTodosOnAssign(
  dismissed: readonly string[],
  todos: readonly AutoTodoSnapshot[],
  targetDealId: string,
): readonly AutoTodoSnapshot[] {
  return todos.map((todo) => {
    if (todo.state !== TodoState.SUGGESTED || todo.autoState !== 0) return todo;
    if (matchesDismissedTodo(todo.text, dismissed)) {
      return { ...todo, autoState: 2, dealId: targetDealId, dealFollowsDraft: true };
    }
    return { ...todo, state: TodoState.ADDED, autoState: 1, dealId: targetDealId, dealFollowsDraft: true };
  });
}

/** 復原的純狀態機；SQL 包裝與 oracle 都跑這一份。 */
export function planUndoAuto(input: AutoUndoInput): AutoUndoPlan {
  const same = (next: readonly AutoTodoSnapshot[], kept = 0, changed = false, applied = true, problem: AutoUndoPlan["problem"] = "none"): AutoUndoPlan => ({
    applied,
    problem,
    assignment: input.assignment,
    todos: next,
    keptTodoCount: kept,
    changed,
  });
  switch (input.scope) {
    case DraftAutoUndoScope.ASSIGNMENT: {
      if (input.assignment === DraftAutoAssignmentState.UNDONE) return same(input.todos);
      if (input.assignment !== DraftAutoAssignmentState.APPLIED) return same(input.todos, 0, false, false, "conflict");
      let keptTodoCount = 0;
      const todos = input.todos.map((todo) => {
        if (todo.dealFollowsDraft === false) return todo;
        if (todo.autoState === 4) {
          keptTodoCount += 1;
          return todo;
        }
        if (todo.autoState !== 1) return todo;
        if (untouchedAutoTodo(todo)) {
          return {
            ...todo,
            state: TodoState.SUGGESTED,
            autoState: 2 as StoredTodoAutoState,
            revision: todo.revision + 1,
          };
        }
        keptTodoCount += 1;
        return { ...todo, autoState: 3 as StoredTodoAutoState };
      });
      return { ...same(todos, keptTodoCount, true), assignment: DraftAutoAssignmentState.UNDONE };
    }
    case DraftAutoUndoScope.TODO: {
      const index = input.todos.findIndex((todo) => todo.todoId === input.todoId);
      if (index < 0) return same(input.todos, 0, false, false, "not_found");
      const target = input.todos[index]!;
      if (target.autoState === 2 || target.autoState === 3) return same(input.todos);
      if (target.autoState !== 1 && target.autoState !== 4) return same(input.todos, 0, false, false, "conflict");
      if (!untouchedAutoTodo(target)) return same(input.todos, 0, false, false, "conflict");
      const next = [...input.todos];
      next[index] = {
        ...target,
        state: TodoState.SUGGESTED,
        autoState: 2 as StoredTodoAutoState,
        ...(target.autoState === 4 ? { dealId: null } : {}),
        revision: target.revision + 1,
      };
      return same(next, 0, true);
    }
    case DraftAutoUndoScope.ALL: {
      let assignment = input.assignment;
      let changed = false;
      if (assignment === DraftAutoAssignmentState.APPLIED) {
        assignment = DraftAutoAssignmentState.UNDONE;
        changed = true;
      }
      let keptTodoCount = 0;
      const todos = input.todos.map((todo) => {
        if (todo.autoState === 4) {
          changed = true;
          keptTodoCount += 1;
          return { ...todo, autoState: 3 as StoredTodoAutoState };
        }
        if (todo.autoState !== 1) return todo;
        changed = true;
        if (untouchedAutoTodo(todo)) {
          return {
            ...todo,
            state: TodoState.SUGGESTED,
            autoState: 2 as StoredTodoAutoState,
            revision: todo.revision + 1,
          };
        }
        keptTodoCount += 1;
        return { ...todo, autoState: 3 as StoredTodoAutoState };
      });
      return { ...same(todos, keptTodoCount, changed), assignment };
    }
    default:
      return same(input.todos, 0, false, false, "conflict");
  }
}

function dismissedTexts(sql: SqlExecutor, dealId: string): readonly string[] {
  return (dismissedTodosByDeal(sql, null).get(dealId) ?? []).map((item) => item.text);
}

export function createTodoAutoPlan(
  sql: SqlExecutor,
  draftDealId: string | null,
  validDeals: readonly { readonly dealId: string }[],
  todos: readonly PlanTodoInput[],
  modelDealId: string | null = draftDealId,
  newDeal?: { readonly multipleDeals: boolean },
): readonly PlannedTodo[] {
  const dismissed = dismissedTodosByDeal(sql, null);
  const byDeal = new Map<string, readonly string[]>();
  for (const [dealId, list] of dismissed) byDeal.set(dealId, list.map((item) => item.text));
  return planCreateTodos(draftDealId, validDeals, (dealId) => byDeal.get(dealId) ?? [], todos, modelDealId, newDeal);
}

function loadAutoTodos(sql: SqlExecutor, draftId: string): AutoTodoSnapshot[] {
  return sql
    .exec(
      "SELECT todo_id, text, state, revision, snoozed_until, auto_state, deal_id, deal_follows_draft, auto_base_revision FROM todo WHERE draft_id = ? ORDER BY rowid",
      draftId,
    )
    .toArray()
    .map((row) => ({
      todoId: maybeText(row, "todo_id") ?? "",
      text: maybeText(row, "text") ?? "",
      state: stateOf(num(row, "state")),
      revision: num(row, "revision"),
      snoozedUntil: maybeText(row, "snoozed_until"),
      autoState: num(row, "auto_state") as StoredTodoAutoState,
      dealId: maybeText(row, "deal_id"),
      dealFollowsDraft: num(row, "deal_follows_draft") !== 0,
      autoBaseRevision: num(row, "auto_base_revision"),
    }));
}

/** 草稿第一次歸到商機時，把還停在待決的待辦一起加入；呼叫端包在交易裡。 */
export function autoAddTodosOnAssign(sql: SqlExecutor, draftId: string, targetDealId: string): void {
  const current = loadAutoTodos(sql, draftId);
  const next = planAddTodosOnAssign(dismissedTexts(sql, targetDealId), current, targetDealId);
  for (let index = 0; index < current.length; index += 1) {
    const before = current[index]!;
    const after = next[index]!;
    if (before.state === after.state && before.autoState === after.autoState && (before.dealId ?? null) === (after.dealId ?? null)) continue;
    sql.exec(
      "UPDATE todo SET state = ?, auto_state = ?, deal_id = ?, deal_follows_draft = ? WHERE todo_id = ?",
      after.state,
      after.autoState,
      after.dealId ?? null,
      after.dealFollowsDraft === false ? 0 : 1,
      after.todoId,
    );
  }
}

export interface UndoAutoSqlOutcome {
  readonly applied: boolean;
  readonly changed: boolean;
  readonly keptTodoCount: number;
  readonly keptCount: number;
  readonly removedBrandId: string;
  readonly removedDealId: string;
  readonly revertedToBrandId: string;
  readonly revertedFromDealId: string;
  readonly affectedFactIds?: readonly string[];
}

const NO_UNDO_IDS = { removedBrandId: "", removedDealId: "", revertedToBrandId: "", revertedFromDealId: "" } as const;

interface FieldUndoOutcome {
  readonly changed: boolean;
  readonly kept: number;
  readonly conflict: boolean;
}

/** 寫入復原結果；呼叫端負責交易與版本前進。 */
export function undoDraftAutoActions(
  sql: SqlExecutor,
  draftId: string,
  scope: DraftAutoUndoScope,
  todoId: string,
  itemId = "",
): UndoAutoSqlOutcome {
  const row = sql.exec("SELECT auto_assignment_state, deal_id FROM draft WHERE draft_id = ?", draftId).toArray()[0];
  if (row === undefined) throw ApiError.notFound("找不到這份草稿");
  const dealId = maybeText(row, "deal_id");
  const assignment = num(row, "auto_assignment_state") as StoredAssignmentAutoState;
  const current = loadAutoTodos(sql, draftId);
  const fieldScope =
    scope === DraftAutoUndoScope.PROGRESS ||
    scope === DraftAutoUndoScope.STAGE ||
    scope === DraftAutoUndoScope.EXPECTED_CLOSE ||
    scope === DraftAutoUndoScope.CARE_ITEM;
  const hasAutoEntity = hasActiveAutoEntity(sql, draftId);
  const skipAssignmentConflict =
    scope === DraftAutoUndoScope.ASSIGNMENT && hasAutoEntity && assignment !== DraftAutoAssignmentState.APPLIED;
  const plan =
    fieldScope || skipAssignmentConflict
      ? { applied: true, problem: "none" as const, assignment, todos: current, keptTodoCount: 0, changed: false }
      : planUndoAuto({ assignment, todos: current, scope, todoId });
  if (plan.problem === "not_found") throw ApiError.notFound("找不到這張待辦");
  if (!plan.applied) return { applied: false, changed: false, keptTodoCount: 0, keptCount: 0, ...NO_UNDO_IDS };
  if (plan.assignment !== assignment) {
    sql.exec("UPDATE draft SET auto_assignment_state = ? WHERE draft_id = ?", plan.assignment, draftId);
  }
  for (let index = 0; index < current.length; index += 1) {
    const before = current[index]!;
    const after = plan.todos[index]!;
    if (
      before.state === after.state &&
      before.autoState === after.autoState &&
      before.revision === after.revision &&
      (before.dealId ?? null) === (after.dealId ?? null)
    ) {
      continue;
    }
    sql.exec(
      "UPDATE todo SET state = ?, auto_state = ?, deal_id = ?, revision = ? WHERE todo_id = ?",
      after.state,
      after.autoState,
      after.dealId ?? null,
      after.revision,
      after.todoId,
    );
  }
  let field: FieldUndoOutcome = { changed: false, kept: 0, conflict: false };
  const progressUndo = (): FieldUndoOutcome =>
    scope === DraftAutoUndoScope.PROGRESS
      ? undoDraftProgressAuto(sql, draftId, dealId, itemId === "" ? undefined : itemId)
      : { changed: false, kept: 0, conflict: false };
  const stageUndo = (): FieldUndoOutcome =>
    scope === DraftAutoUndoScope.STAGE
      ? undoDraftStageAuto(sql, draftId, true)
      : { changed: false, kept: 0, conflict: false };
  const closeUndo = (): FieldUndoOutcome =>
    scope === DraftAutoUndoScope.EXPECTED_CLOSE
      ? undoDraftCloseAuto(sql, draftId)
      : { changed: false, kept: 0, conflict: false };
  let affectedFactIds: readonly string[] = [];
  // 客戶在意的事有沒有人動過，由解除歸屬那一步看出處判斷，不併進其他欄位的保留數。
  let careKept = 0;
  if (scope === DraftAutoUndoScope.PROGRESS) field = progressUndo();
  else if (scope === DraftAutoUndoScope.STAGE) field = stageUndo();
  else if (scope === DraftAutoUndoScope.EXPECTED_CLOSE) field = closeUndo();
  else if (scope === DraftAutoUndoScope.CARE_ITEM) {
    const care = undoDraftCareItems(sql, draftId, itemId);
    field = { changed: care.changed, kept: care.kept, conflict: care.conflict };
    affectedFactIds = care.factIds;
  } else if (scope === DraftAutoUndoScope.ASSIGNMENT && assignment === DraftAutoAssignmentState.APPLIED) {
    const progress = undoDraftProgressAuto(sql, draftId, dealId);
    const stage = undoDraftStageAuto(sql, draftId, false);
    const close = undoDraftCloseAuto(sql, draftId);
    const care = undoDraftCareItems(sql, draftId, "");
    affectedFactIds = care.factIds;
    careKept = care.kept;
    field = { changed: progress.changed || stage.changed || close.changed || care.changed, kept: progress.kept + stage.kept + close.kept + care.kept, conflict: false };
  } else if (scope === DraftAutoUndoScope.ALL) {
    const progress = undoDraftProgressAuto(sql, draftId, dealId);
    const stage = undoDraftStageAuto(sql, draftId, false);
    const close = undoDraftCloseAuto(sql, draftId);
    const care = undoDraftCareItems(sql, draftId, "");
    affectedFactIds = care.factIds;
    careKept = care.kept;
    field = { changed: progress.changed || stage.changed || close.changed || care.changed, kept: progress.kept + stage.kept + close.kept + care.kept, conflict: false };
  }
  if (field.conflict) {
    return { applied: false, changed: false, keptTodoCount: 0, keptCount: field.kept, ...NO_UNDO_IDS, affectedFactIds };
  }
  const entityUndo =
    scope === DraftAutoUndoScope.ALL || scope === DraftAutoUndoScope.ASSIGNMENT
      ? applyEntityAutoUndo(sql, draftId, new Date().toISOString(), field.kept > careKept)
      : { changed: false, keptCount: 0, ...NO_UNDO_IDS, remainingFactIds: [] };
  // 解除歸屬的那一場不再算進原商機：照剩下的會議與手改重算，歷程不留它那一筆。
  const detachedFrom = entityUndo.revertedFromDealId;
  if (detachedFrom !== "") {
    moveDraftEstimate(sql, draftId, detachedFrom, null);
    moveDraftProgress(sql, draftId, detachedFrom, null);
    moveDraftStage(sql, draftId, detachedFrom, null);
    retireDraftProgressAsksForMove(sql, draftId, "");
  }
  return {
    applied: true,
    changed: plan.changed || field.changed || entityUndo.changed,
    keptTodoCount: plan.keptTodoCount,
    keptCount: plan.keptTodoCount + field.kept + entityUndo.keptCount,
    removedBrandId: entityUndo.removedBrandId,
    removedDealId: entityUndo.removedDealId,
    revertedToBrandId: entityUndo.revertedToBrandId,
    revertedFromDealId: entityUndo.revertedFromDealId,
    affectedFactIds: [...new Set([...affectedFactIds, ...entityUndo.remainingFactIds])],
  };
}

export function todoAutoStateMessage(row: unknown): TodoAutoState {
  const stored = num(row, "auto_state") as StoredTodoAutoState;
  if (stored === 2) return TodoAutoState.UNDONE;
  if (stored === 3) return TodoAutoState.KEPT;
  if (stored !== 1 && stored !== 4) return TodoAutoState.UNSPECIFIED;
  const snapshot: AutoTodoSnapshot = {
    todoId: maybeText(row, "todo_id") ?? "",
    text: maybeText(row, "text") ?? "",
    state: stateOf(num(row, "state")),
    revision: num(row, "revision"),
    snoozedUntil: maybeText(row, "snoozed_until"),
    autoState: stored,
    autoBaseRevision: num(row, "auto_base_revision"),
  };
  if (stored === 4) return untouchedAutoTodo(snapshot) ? TodoAutoState.ANSWERED : TodoAutoState.MODIFIED;
  return untouchedAutoTodo(snapshot) ? TodoAutoState.APPLIED : TodoAutoState.MODIFIED;
}

export function draftAutoAssignmentStateMessage(row: unknown): DraftAutoAssignmentState {
  const stored = num(row, "auto_assignment_state");
  return stored in DraftAutoAssignmentState ? (stored as DraftAutoAssignmentState) : DraftAutoAssignmentState.UNSPECIFIED;
}

export interface UndoAutoResultHost {
  readonly sql: SqlExecutor;
  readonly workspaceId?: string;
  readonly draftId: string;
  readonly mutation: MutationRef;
  readonly request: UndoDraftAutoActions;
  readonly appliedReceipt: (revision: number) => Receipt;
  readonly staleReceipt: (revision: number) => Receipt;
  readonly draftJson: () => string;
  readonly saveReceipt: (json: string) => string;
  readonly extras?: (keptCount: number, detachedDealId?: string) => UndoResultExtras;
  readonly onBrandReverted?: (brandId: string) => void;
}

export interface UndoResultExtras {
  readonly deal?: Deal;
  readonly progress?: DealProgress;
  readonly expectedClose?: ExpectedClose;
  readonly autoActions?: readonly DraftAutoAction[];
  readonly keptCount?: number;
  readonly removedBrandId?: string;
  readonly removedDealId?: string;
  readonly facts?: readonly BrandFact[];
}

function undoResultJson(receipt: Receipt, draftJson: string, keptTodoCount: number, extras: UndoResultExtras = {}): string {
  const result = create(UndoDraftAutoActionsResultSchema, {
    receipt,
    draft: fromJson(DraftSchema, JSON.parse(draftJson) as JsonValue),
    keptTodoCount,
    ...(extras.deal === undefined ? {} : { deal: extras.deal }),
    ...(extras.progress === undefined ? {} : { progress: extras.progress }),
    ...(extras.expectedClose === undefined ? {} : { expectedClose: extras.expectedClose }),
    ...(extras.autoActions === undefined ? {} : { autoActions: [...extras.autoActions] }),
    keptCount: extras.keptCount ?? keptTodoCount,
    ...(extras.removedBrandId ? { removedBrandId: extras.removedBrandId } : {}),
    ...(extras.removedDealId ? { removedDealId: extras.removedDealId } : {}),
    ...(extras.facts === undefined || extras.facts.length === 0 ? {} : { facts: [...extras.facts] }),
  });
  return JSON.stringify(toJson(UndoDraftAutoActionsResultSchema, result));
}

export interface AssignTodoDealHost {
  readonly sql: SqlExecutor;
  readonly draftId: string;
  readonly mutation: MutationRef;
  readonly request: AssignDraftTodoDeal;
  readonly appliedReceipt: (revision: number) => Receipt;
  readonly staleReceipt: (revision: number) => Receipt;
  readonly draft: () => Draft;
  readonly saveReceipt: (json: string) => string;
}

function assignResultJson(receipt: Receipt, draft: Draft): string {
  const result = create(AssignDraftTodoDealResultSchema, { receipt, draft });
  return JSON.stringify(toJson(AssignDraftTodoDealResultSchema, result));
}

/** 使用者回答某件分不出商機的待辦：歸到選定的商機並直接加入；可用單項復原反轉。 */
export function assignDraftTodoDealResult(host: AssignTodoDealHost): string {
  const draftRow = host.sql.exec("SELECT revision, brand_id FROM draft WHERE draft_id = ?", host.draftId).toArray()[0];
  if (draftRow === undefined) throw ApiError.notFound("找不到這份草稿");
  const revision = num(draftRow, "revision");
  if (host.mutation.baseRevision !== BigInt(revision)) {
    return host.saveReceipt(assignResultJson(host.staleReceipt(revision), host.draft()));
  }
  const todoRow = host.sql
    .exec("SELECT todo_id, state, revision FROM todo WHERE todo_id = ? AND draft_id = ?", host.request.todoId, host.draftId)
    .toArray()[0];
  if (todoRow === undefined) throw ApiError.notFound("找不到這張待辦");
  const dealRow = host.sql.exec("SELECT deal_id, brand_id FROM deal WHERE deal_id = ?", host.request.dealId).toArray()[0];
  if (dealRow === undefined) throw ApiError.notFound("找不到這個商機");
  if (maybeText(dealRow, "brand_id") !== maybeText(draftRow, "brand_id")) {
    throw ApiError.badRequest("這個商機不屬於這份草稿的品牌");
  }
  if (num(todoRow, "state") !== TodoState.SUGGESTED) {
    return host.saveReceipt(assignResultJson(host.staleReceipt(revision), host.draft()));
  }
  const nextRevision = revision + 1;
  host.sql.exec("UPDATE draft SET revision = ? WHERE draft_id = ?", nextRevision, host.draftId);
  host.sql.exec(
    "UPDATE todo SET state = ?, auto_state = ?, deal_id = ?, deal_follows_draft = 0, auto_base_revision = ? WHERE todo_id = ?",
    TodoState.ADDED,
    4,
    host.request.dealId,
    num(todoRow, "revision"),
    host.request.todoId,
  );
  return host.saveReceipt(assignResultJson(host.appliedReceipt(nextRevision), host.draft()));
}

/** WorkspaceDO 的復原端點主體：版本鎖、交易內寫入與回執都在這裡收斂成同一份。 */
export function undoDraftAutoActionsResult(host: UndoAutoResultHost): string {
  const row = host.sql.exec("SELECT revision FROM draft WHERE draft_id = ?", host.draftId).toArray()[0];
  if (row === undefined) throw ApiError.notFound("找不到這份草稿");
  const revision = num(row, "revision");
  if (host.request.scope === DraftAutoUndoScope.UNSPECIFIED) throw ApiError.badRequest("要指定復原哪一項");
  if (host.mutation.baseRevision !== BigInt(revision)) {
    return host.saveReceipt(undoResultJson(host.staleReceipt(revision), host.draftJson(), 0, host.extras?.(0)));
  }
  const factsOf = (ids: readonly string[] | undefined): BrandFact[] => {
    if (ids === undefined || ids.length === 0) return [];
    const ws = host.workspaceId ?? "";
    return ids.flatMap((id) => {
      const factRow = host.sql.exec("SELECT * FROM brand_fact WHERE brand_fact_id = ?", id).toArray()[0];
      return factRow === undefined ? [] : [buildBrandFactMessage(host.sql, ws, factRow)];
    });
  };
  const outcome = undoDraftAutoActions(host.sql, host.draftId, host.request.scope, host.request.todoId, host.request.itemId);
  if (!outcome.applied) {
    return host.saveReceipt(undoResultJson(host.staleReceipt(revision), host.draftJson(), 0, {
      ...(host.extras?.(outcome.keptCount) ?? {}),
      facts: factsOf(outcome.affectedFactIds),
    }));
  }
  const nextRevision = outcome.changed ? revision + 1 : revision;
  if (outcome.changed) host.sql.exec("UPDATE draft SET revision = ? WHERE draft_id = ?", nextRevision, host.draftId);
  if (outcome.revertedToBrandId.length > 0) host.onBrandReverted?.(outcome.revertedToBrandId);
  return host.saveReceipt(
    undoResultJson(host.appliedReceipt(nextRevision), host.draftJson(), outcome.keptTodoCount, {
      ...(host.extras?.(outcome.keptCount, outcome.revertedFromDealId) ?? {}),
      removedBrandId: outcome.removedBrandId,
      removedDealId: outcome.removedDealId,
      facts: factsOf(outcome.affectedFactIds),
    }),
  );
}
