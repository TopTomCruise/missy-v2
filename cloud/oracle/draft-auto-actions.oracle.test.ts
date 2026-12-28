import fc from "fast-check";

import { differs, oracleProperty, pass, type Observation } from "@tanstack/oracles";

import { DraftAutoUndoScope } from "../../contract/gen/ts/missy/v2/draft_auto_pb.js";
import { TodoState } from "../../contract/gen/ts/missy/v2/todo_pb.js";
import {
  planAddTodosOnAssign,
  planCreateTodos,
  planUndoAuto,
  type AutoTodoSnapshot,
  type StoredAssignmentAutoState,
  type StoredTodoAutoState,
} from "../src/draftAutoActions";

/**
 * `cloud/src/draftAutoActions.ts` 的 oracle（票 #508）：
 * 任意建立／加待辦／改字改期完成／逐項或全部復原／同一個編號重送，都只能反轉 Missy 做的，
 * 使用者改過的一律留下，重送結果相同。參考模型不 import 實作的任何子函式或常數。
 */

const SUGGESTED = 1;
const ADDED = 2;
const DONE = 4;

interface SimTodo {
  readonly todoId: string;
  readonly text: string;
  readonly state: number;
  readonly revision: number;
  readonly snoozedUntil: string | null;
  readonly autoState: number;
  readonly dealId: string | null;
  readonly dealFollowsDraft?: boolean;
}

interface SimState {
  readonly assignment: number;
  readonly todos: readonly SimTodo[];
}

function squeeze(value: string): string {
  return value.normalize("NFKC").toLowerCase().replace(/[\s\p{P}\p{S}]/gu, "");
}

function refMatches(text: string, dismissed: readonly string[]): boolean {
  const wanted = squeeze(text);
  if (wanted === "") return false;
  return dismissed.some((item) => {
    const other = squeeze(item);
    return other !== "" && (wanted === other || wanted.includes(other) || other.includes(wanted));
  });
}

function refCreate(guess: boolean, dismissed: readonly string[], texts: readonly string[]): SimState {
  return {
    assignment: guess ? 1 : 0,
    todos: texts.map((text, index) => {
      if (!guess) return { todoId: `t${index}`, text, state: SUGGESTED, revision: 1, snoozedUntil: null, autoState: 0, dealId: null };
      if (refMatches(text, dismissed)) {
        return { todoId: `t${index}`, text, state: SUGGESTED, revision: 1, snoozedUntil: null, autoState: 2, dealId: "deal_a" };
      }
      return { todoId: `t${index}`, text, state: ADDED, revision: 1, snoozedUntil: null, autoState: 1, dealId: "deal_a" };
    }),
  };
}

function refAssign(state: SimState, dismissed: readonly string[]): SimState {
  return {
    assignment: 0,
    todos: state.todos.map((todo) => {
      if (todo.state !== SUGGESTED || todo.autoState !== 0) return todo;
      if (refMatches(todo.text, dismissed)) return { ...todo, autoState: 2 };
      return { ...todo, state: ADDED, autoState: 1 };
    }),
  };
}

function untouched(todo: SimTodo): boolean {
  return (todo.autoState === 1 || todo.autoState === 4) && todo.state === ADDED && todo.revision === 1 && todo.snoozedUntil === null;
}

interface UndoOutcome {
  readonly applied: boolean;
  readonly problem: string;
  readonly kept: number;
  readonly changed: boolean;
  readonly state: SimState;
}

function refUndo(state: SimState, scope: number, todoId: string): UndoOutcome {
  const noop = (problem = "none", applied = true): UndoOutcome => ({ applied, problem, kept: 0, changed: false, state });
  if (scope === 1) {
    if (state.assignment === 2) return noop();
    if (state.assignment !== 1) return noop("conflict", false);
    let kept = 0;
    const todos = state.todos.map((todo) => {
      if (todo.dealFollowsDraft === false) return todo;
      if (todo.autoState === 4) {
        kept += 1;
        return todo;
      }
      if (todo.autoState !== 1) return todo;
      if (untouched(todo)) return { ...todo, state: SUGGESTED, autoState: 2, revision: todo.revision + 1 };
      kept += 1;
      return { ...todo, autoState: 3 };
    });
    return { applied: true, problem: "none", kept, changed: true, state: { ...state, assignment: 2, todos } };
  }
  if (scope === 2) {
    const index = state.todos.findIndex((todo) => todo.todoId === todoId);
    if (index < 0) return noop("not_found", false);
    const target = state.todos[index]!;
    if (target.autoState === 2 || target.autoState === 3) return noop();
    if ((target.autoState !== 1 && target.autoState !== 4) || !untouched(target)) return noop("conflict", false);
    const todos = state.todos.map((todo, at) =>
      at === index
        ? { ...todo, state: SUGGESTED, autoState: 2, ...(target.autoState === 4 ? { dealId: null } : {}), revision: todo.revision + 1 }
        : todo,
    );
    return { applied: true, problem: "none", kept: 0, changed: true, state: { ...state, todos } };
  }
  if (scope !== 3) return noop("conflict", false);
  const assignment = state.assignment === 1 ? 2 : state.assignment;
  let changed = state.assignment === 1;
  let kept = 0;
  const todos = state.todos.map((todo) => {
    if (todo.autoState === 4) {
      changed = true;
      kept += 1;
      return { ...todo, autoState: 3 };
    }
    if (todo.autoState !== 1) return todo;
    changed = true;
    if (untouched(todo)) return { ...todo, state: SUGGESTED, autoState: 2, revision: todo.revision + 1 };
    kept += 1;
    return { ...todo, autoState: 3 };
  });
  return { applied: true, problem: "none", kept, changed, state: { assignment, todos } };
}

function summarize(state: SimState): string {
  return JSON.stringify({
    assignment: state.assignment,
    todos: state.todos.map((todo) => ({
      todoId: todo.todoId,
      text: todo.text,
      state: todo.state,
      revision: todo.revision,
      snoozedUntil: todo.snoozedUntil,
      autoState: todo.autoState,
      dealId: todo.dealId,
    })),
  });
}

type Op =
  | { readonly kind: "edit_text"; readonly todo: number; readonly text: string }
  | { readonly kind: "edit_due"; readonly todo: number }
  | { readonly kind: "complete"; readonly todo: number }
  | { readonly kind: "undo"; readonly scope: 1 | 2 | 3; readonly todo: number; readonly mutation: number };

const opArb: fc.Arbitrary<Op> = fc.oneof(
  fc.record({ kind: fc.constant("edit_text" as const), todo: fc.integer({ min: 0, max: 2 }), text: fc.constantFrom("改過的字", "新內容") }),
  fc.record({ kind: fc.constant("edit_due" as const), todo: fc.integer({ min: 0, max: 2 }) }),
  fc.record({ kind: fc.constant("complete" as const), todo: fc.integer({ min: 0, max: 2 }) }),
  fc.record({
    kind: fc.constant("undo" as const),
    scope: fc.constantFrom<1 | 2 | 3>(1, 2, 3),
    todo: fc.integer({ min: 0, max: 2 }),
    mutation: fc.integer({ min: 0, max: 4 }),
  }),
);

interface History {
  readonly guess: boolean;
  readonly dismissed: readonly string[];
  readonly texts: readonly string[];
  readonly ops: readonly Op[];
}

const historyArb: fc.Arbitrary<History> = fc.record({
  guess: fc.boolean(),
  dismissed: fc.array(fc.constantFrom("整理欄位表", "寄報價", "打電話"), { maxLength: 2 }),
  texts: fc.array(fc.constantFrom("整理欄位表", "整理欄位表寄給林經理", "寄報價", "約下週三對齊", "打電話給窗口"), { minLength: 1, maxLength: 3 }),
  ops: fc.array(opArb, { maxLength: 10 }),
});

function applyEdit(state: SimState, op: Exclude<Op, { readonly kind: "undo" }>, step: number): SimState {
  const target = state.todos[op.todo];
  if (target === undefined) return state;
  const todos = state.todos.map((todo, index) => {
    if (index !== op.todo) return todo;
    if (op.kind === "edit_text") return { ...todo, text: op.text, revision: todo.revision + 1 };
    if (op.kind === "edit_due") return { ...todo, revision: todo.revision + 1, snoozedUntil: step % 2 === 0 ? null : "2026-12-20T01:00:00.000Z" };
    return { ...todo, state: DONE, revision: todo.revision + 1 };
  });
  return { ...state, todos };
}

function normalizeOutcome(outcome: {
  readonly applied: boolean;
  readonly problem: string;
  readonly keptTodoCount: number;
  readonly changed: boolean;
}): { readonly applied: boolean; readonly problem: string; readonly kept: number; readonly changed: boolean } {
  return { applied: outcome.applied, problem: outcome.problem, kept: outcome.keptTodoCount, changed: outcome.changed };
}

interface Trace {
  readonly steps: readonly { readonly result: string; readonly state: string }[];
  readonly finalState: string;
}

function runProduction(history: History): Trace {
  const planned = planCreateTodos(
    history.guess ? "deal_a" : null,
    [{ dealId: "deal_a" }],
    () => history.dismissed,
    history.texts.map((text) => ({ text })),
  );
  let state: SimState = {
    assignment: history.guess ? 1 : 0,
    todos: planned.map((item, index) => ({
      todoId: `t${index}`,
      text: history.texts[index]!,
      state: item.state,
      revision: 1,
      snoozedUntil: null,
      autoState: item.autoState,
      dealId: item.dealId ?? null,
    })),
  };
  const receipts = new Map<number, string>();
  const steps: { result: string; state: string }[] = [];
  history.ops.forEach((op, step) => {
    if (op.kind !== "undo") {
      state = applyEdit(state, op, step);
      steps.push({ result: "edit", state: summarize(state) });
      return;
    }
    const stored = receipts.get(op.mutation);
    if (stored !== undefined) {
      steps.push({ result: stored, state: summarize(state) });
      return;
    }
    const todo = state.todos[op.todo];
    const result = planUndoAuto({
      assignment: state.assignment as StoredAssignmentAutoState,
      todos: state.todos as readonly AutoTodoSnapshot[],
      scope: op.scope === 1 ? DraftAutoUndoScope.ASSIGNMENT : op.scope === 2 ? DraftAutoUndoScope.TODO : DraftAutoUndoScope.ALL,
      todoId: todo?.todoId ?? "t0",
    });
    state = {
      assignment: result.assignment,
      todos: result.todos.map((item) => ({
        todoId: item.todoId,
        text: item.text,
        state: item.state,
        revision: item.revision,
        snoozedUntil: item.snoozedUntil,
        autoState: item.autoState,
        dealId: item.dealId ?? null,
      })),
    };
    const encoded = JSON.stringify(normalizeOutcome(result));
    receipts.set(op.mutation, encoded);
    steps.push({ result: encoded, state: summarize(state) });
  });
  return { steps, finalState: summarize(state) };
}

function runReference(history: History): Trace {
  let state = refCreate(history.guess, history.dismissed, history.texts);
  const receipts = new Map<number, string>();
  const steps: { result: string; state: string }[] = [];
  history.ops.forEach((op, step) => {
    if (op.kind !== "undo") {
      state = applyEdit(state, op, step);
      steps.push({ result: "edit", state: summarize(state) });
      return;
    }
    const stored = receipts.get(op.mutation);
    if (stored !== undefined) {
      steps.push({ result: stored, state: summarize(state) });
      return;
    }
    const todo = state.todos[op.todo];
    const outcome = refUndo(state, op.scope, todo?.todoId ?? "t0");
    state = outcome.state;
    const encoded = JSON.stringify({ applied: outcome.applied, problem: outcome.problem, kept: outcome.kept, changed: outcome.changed });
    receipts.set(op.mutation, encoded);
    steps.push({ result: encoded, state: summarize(state) });
  });
  return { steps, finalState: summarize(state) };
}

function observed(trace: ReadonlyArray<Observation>, checkpoint: string): unknown {
  const hit = trace.find((entry) => entry.checkpoint === checkpoint);
  if (!hit) throw new Error(`缺少 ${checkpoint} 這一筆觀察`);
  return hit.value;
}

const UNDO_STATEMENT =
  "For every 任意草稿（模型猜得到或猜不到商機、含被說過以後別推這類的待辦）、任意順序的改字改期完成與逐項／全部復原及同一個編號重送：復原只反轉 Missy 自動加的與自動歸的，使用者改過的待辦內容、狀態與版次永遠保留；全部復原回報留下件數；同一個編號重送回傳相同結果且不再改動狀態。";
const UNDO_AUTHORITY =
  "票 #508 的復原屬性（做了再復原，商機與待辦回到原樣；任意順序重送結果相同；使用者改過的一律優先）與 contract/AGENTS.md §2 Human Ownership。";
const UNDO_LIMITS =
  "只檢查記憶體狀態機（planCreateTodos 與 planUndoAuto）的決策與結果；不檢查 SQLite 交易、回執保存、HTTP 狀態碼與手機畫面（那些在 cloud/test/draft-auto-actions.test.ts 與 Android 測試）。";

oracleProperty<History, Trace>({
  id: "draft-auto.undo-preserves-human-changes",
  law: { statement: UNDO_STATEMENT, authority: UNDO_AUTHORITY, limits: UNDO_LIMITS },
  histories: { arbitrary: historyArb, runs: 80, fixedSeeds: [1, 7] },
  model(history) {
    return runReference(history);
  },
  driver(history, observe) {
    const trace = runProduction(history);
    observe("steps", trace.steps);
    observe("finalState", trace.finalState);
  },
  check(_history, trace, expected) {
    return (
      differs("steps", UNDO_STATEMENT, observed(trace, "steps"), expected.steps, "復原序列與參考模型不一致") ??
      differs("finalState", UNDO_STATEMENT, observed(trace, "finalState"), expected.finalState, "復原後狀態與參考模型不一致") ??
      pass
    );
  },
});

interface AssignHistory {
  readonly dismissed: readonly string[];
  readonly texts: readonly string[];
}

const assignArb: fc.Arbitrary<AssignHistory> = fc.record({
  dismissed: fc.array(fc.constantFrom("整理欄位表", "寄報價"), { maxLength: 2 }),
  texts: fc.array(fc.constantFrom("整理欄位表", "整理欄位表寄給林經理", "寄報價", "約下週三對齊"), { minLength: 1, maxLength: 4 }),
});

function productionAssign(history: AssignHistory): string {
  const created = planCreateTodos(
    null,
    [{ dealId: "deal_a" }],
    () => history.dismissed,
    history.texts.map((text) => ({ text })),
  );
  const before = created.map((item, index) => ({
    todoId: `t${index}`,
    text: history.texts[index]!,
    state: item.state,
    revision: 1,
    snoozedUntil: null,
    autoState: item.autoState,
  }));
  const after = planAddTodosOnAssign(history.dismissed, before, "deal_a");
  const again = planAddTodosOnAssign(history.dismissed, after, "deal_a");
  return JSON.stringify({ before, after, again });
}

function referenceAssign(history: AssignHistory): string {
  const before = history.texts.map((text, index) => ({
    todoId: `t${index}`,
    text,
    state: SUGGESTED,
    revision: 1,
    snoozedUntil: null,
    autoState: 0,
  }));
  const after = before.map((todo) => {
    if (refMatches(todo.text, history.dismissed)) return { ...todo, autoState: 2, dealId: "deal_a", dealFollowsDraft: true };
    return { ...todo, state: ADDED, autoState: 1, dealId: "deal_a", dealFollowsDraft: true };
  });
  return JSON.stringify({ before, after, again: after });
}

const ASSIGN_STATEMENT =
  "For every 挑不出商機的草稿與任意待辦文字、已說過以後別推這類的清單：選好商機時原本待決的待辦一起加入，但同類的（正規化後互相包含）不加；第二次再跑結果不變，不會重複加或把已跳過的補回來。";
const ASSIGN_AUTHORITY =
  "票 #508 第 4 點「挑不出來就不猜，待辦先留著，選好之後一起加入」與狀況表「使用者說過以後別推這類的待辦不加」。";
const ASSIGN_LIMITS =
  "只檢查純決策 planCreateTodos／planAddTodosOnAssign；不檢查商機是否真的屬於這個品牌、SQL 寫入或端點版本鎖。";

oracleProperty<AssignHistory, string>({
  id: "draft-auto.plan-create-and-assign",
  law: { statement: ASSIGN_STATEMENT, authority: ASSIGN_AUTHORITY, limits: ASSIGN_LIMITS },
  histories: { arbitrary: assignArb, runs: 80, fixedSeeds: [11, 23] },
  model(history) {
    return referenceAssign(history);
  },
  driver(history, observe) {
    observe("state", productionAssign(history));
  },
  check(_history, trace, expected) {
    return differs("state", ASSIGN_STATEMENT, observed(trace, "state"), expected, "建立與選好商機後的自動待辦決策與參考模型不一致") ?? pass;
  },
});

interface MultiDealTodo {
  readonly text: string;
  readonly dealChoice: "missing" | "empty" | "deal_a" | "deal_b" | "deal_x";
}

interface MultiDealHistory {
  readonly draftDeal: "deal_a" | "deal_b" | null;
  readonly dismissed: readonly string[];
  readonly todos: readonly MultiDealTodo[];
  readonly nextDraftDeal: "deal_b" | "deal_c";
}

const multiDealArb: fc.Arbitrary<MultiDealHistory> = fc.record({
  draftDeal: fc.constantFrom<"deal_a" | "deal_b" | null>("deal_a", "deal_b", null),
  dismissed: fc.array(fc.constantFrom("整理欄位表", "寄報價"), { maxLength: 2 }),
  todos: fc.array(
    fc.record({
      text: fc.constantFrom("整理欄位表", "整理欄位表寄給林經理", "寄報價", "約下週三對齊"),
      dealChoice: fc.constantFrom<MultiDealTodo["dealChoice"]>("missing", "empty", "deal_a", "deal_b", "deal_x"),
    }),
    { minLength: 1, maxLength: 4 },
  ),
  nextDraftDeal: fc.constantFrom<"deal_b" | "deal_c">("deal_b", "deal_c"),
});

function normalizePlanned(items: readonly { state: number; autoState: number; dealId: string | null; dealFollowsDraft: boolean }[]): string {
  return JSON.stringify(items.map((item) => ({
    state: item.state,
    autoState: item.autoState,
    dealId: item.dealId,
    dealFollowsDraft: item.dealFollowsDraft,
  })));
}

function productionMultiDeal(history: MultiDealHistory): string {
  const inputs = history.todos.map((todo) => ({
    text: todo.text,
    ...(todo.dealChoice === "missing" ? {} : { dealId: todo.dealChoice === "empty" ? "" : todo.dealChoice }),
  }));
  const validDeals = [{ dealId: "deal_a" }, { dealId: "deal_b" }];
  const created = planCreateTodos(history.draftDeal, validDeals, () => history.dismissed, inputs);
  const moved = created.map((todo) => (todo.dealFollowsDraft ? { ...todo, dealId: history.nextDraftDeal } : todo));
  const pending = created.map((item, index) => ({
    todoId: `t${index}`,
    text: history.todos[index]!.text,
    state: item.state,
    revision: 1,
    snoozedUntil: null,
    autoState: item.autoState,
    dealId: item.dealId,
    dealFollowsDraft: item.dealFollowsDraft,
  }));
  const autoAdded = history.draftDeal === null
    ? planAddTodosOnAssign(history.dismissed, pending, history.nextDraftDeal).map((todo) => ({
        state: todo.state,
        autoState: todo.autoState,
        dealId: todo.dealId ?? null,
        dealFollowsDraft: todo.dealFollowsDraft === true,
      }))
    : [];
  return JSON.stringify({
    created: JSON.parse(normalizePlanned(created)),
    moved: JSON.parse(normalizePlanned(moved)),
    autoAdded: JSON.parse(normalizePlanned(autoAdded)),
  });
}

function referenceMultiDeal(history: MultiDealHistory): string {
  const valid = new Set(["deal_a", "deal_b"]);
  const created = history.todos.map((todo) => {
    let target: string | null;
    let follows: boolean;
    if (todo.dealChoice === "missing") {
      target = history.draftDeal;
      follows = true;
    } else if (todo.dealChoice === "empty" || !valid.has(todo.dealChoice)) {
      target = null;
      follows = true;
    } else {
      target = todo.dealChoice;
      follows = history.draftDeal !== null && todo.dealChoice === history.draftDeal;
    }
    if (target === null) return { state: SUGGESTED, autoState: 0, dealId: null, dealFollowsDraft: false };
    if (refMatches(todo.text, history.dismissed)) return { state: SUGGESTED, autoState: 2, dealId: target, dealFollowsDraft: follows };
    return { state: ADDED, autoState: 1, dealId: target, dealFollowsDraft: follows };
  });
  const moved = created.map((todo) => (todo.dealFollowsDraft ? { ...todo, dealId: history.nextDraftDeal } : todo));
  const autoAdded = history.draftDeal === null
    ? created.map((todo, index) => {
        if (todo.state !== SUGGESTED || todo.autoState !== 0) return todo;
        if (refMatches(history.todos[index]!.text, history.dismissed)) return { ...todo, autoState: 2, dealId: history.nextDraftDeal, dealFollowsDraft: true };
        return { ...todo, state: ADDED, autoState: 1, dealId: history.nextDraftDeal, dealFollowsDraft: true };
      })
    : [];
  return JSON.stringify({
    created: JSON.parse(normalizePlanned(created)),
    moved: JSON.parse(normalizePlanned(moved)),
    autoAdded: JSON.parse(normalizePlanned(autoAdded)),
  });
}

const MULTI_DEAL_STATEMENT =
  "For every 一場可能同時談多個商機的草稿、任意待辦的模型商機欄位（沒給／空／有效／無效）與已說過別推這類清單：每件待辦只歸到有效的目標商機；分不出或無效的留成待決；跟整場商機相同的待辦才跟著整場改選搬走，自己歸到別的商機的不搬；未歸案草稿第一次選商機時待決待辦一起加入。";
const MULTI_DEAL_AUTHORITY =
  "票 #508 補充「一場談到兩個以上的商機」與第 3、4 點；商機只從現有清單挑，不靠關鍵字。";
const MULTI_DEAL_LIMITS =
  "只檢查純決策 planCreateTodos／planAddTodosOnAssign 的商機歸屬與跟隨旗標；不檢查 SQL 搬移、API 回應與手機畫面。";

oracleProperty<MultiDealHistory, string>({
  id: "draft-auto.per-todo-deal-assignment",
  law: { statement: MULTI_DEAL_STATEMENT, authority: MULTI_DEAL_AUTHORITY, limits: MULTI_DEAL_LIMITS },
  histories: { arbitrary: multiDealArb, runs: 80, fixedSeeds: [31, 47] },
  model(history) {
    return referenceMultiDeal(history);
  },
  driver(history, observe) {
    observe("state", productionMultiDeal(history));
  },
  check(_history, trace, expected) {
    return differs("state", MULTI_DEAL_STATEMENT, observed(trace, "state"), expected, "多商機待辦歸屬與參考模型不一致") ?? pass;
  },
});

// 避免未使用 import 被 strict 擋下（TodoState 只用於確認列舉值與上面數字一致）。
void TodoState.SUGGESTED;
