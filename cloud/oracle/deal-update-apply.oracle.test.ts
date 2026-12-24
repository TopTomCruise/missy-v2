import fc from "fast-check";

import { differs, oracleProperty, pass, type Observation } from "@tanstack/oracles";

import {
  decideDealUpdateApply,
  type ApplyChange,
  type ApplyItemOutcome,
} from "../src/dealUpdateApply";
import type { DealUpdatePlanItem } from "../src/dealUpdateProtocol";

/**
 * `cloud/src/dealUpdateApply.ts` 的 oracle（票 #223）：套用、重送、人改案情、人改待辦的任意順序。
 * 驅動端跑正式的 decideDealUpdateApply 並把回傳的變更寫進記憶體狀態；參考模型只照契約註解
 * 重寫一次同樣的規則，不 import 實作的任何子函式或常數。
 */

const NOW_MS = Date.UTC(2026, 11, 20, 6, 0, 0);
const NOW_ISO = new Date(NOW_MS).toISOString();
const EXPIRES_AT = new Date(NOW_MS + 30 * 24 * 60 * 60 * 1000).toISOString();
const DEAL_A = "deal_oracle_a";
const DEAL_B = "deal_oracle_b";

interface SimFact {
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
}

interface SimTodo {
  readonly todoId: string;
  readonly dealId: string | null;
  readonly text: string;
  readonly state: "suggested" | "added" | "done" | "dismissed";
  readonly revision: number;
  readonly closeSuggestionId: string | null;
  readonly dueDate: string | null;
}

interface SimSuggestion {
  readonly suggestionId: string;
  readonly dealId: string;
  readonly items: readonly DealUpdatePlanItem[];
  status: "pending" | "applied";
  storedResults: readonly ApplyItemOutcome[] | null;
}

interface SimState {
  facts: SimFact[];
  todos: SimTodo[];
  suggestions: SimSuggestion[];
}

const SUGGESTIONS: readonly SimSuggestion[] = [
  {
    suggestionId: "sugg_oracle_1",
    dealId: DEAL_A,
    status: "pending",
    storedResults: null,
    items: [
      { kind: "replace_fact", factId: "bfact_f1", text: "s1-f1", quote: "q1", baseRevision: 1 },
      { kind: "close_todo", todoId: "todo_t1", quote: "q1", baseRevision: 1 },
      { kind: "add_fact", text: "s1-add", quote: "q1" },
      { kind: "add_todo", text: "s1-todo", quote: "q1" },
      { kind: "update_todo", todoId: "todo_t2", text: "t2-new", dueDate: "2026-12-25", quote: "q1", baseRevision: 2 },
    ],
  },
  {
    suggestionId: "sugg_oracle_2",
    dealId: DEAL_A,
    status: "pending",
    storedResults: null,
    items: [
      { kind: "replace_fact", factId: "bfact_f2", text: "s2-f2", quote: "q2", baseRevision: 2 },
      { kind: "close_todo", todoId: "todo_t2", quote: "q2", baseRevision: 2 },
      { kind: "add_fact", text: "s2-add", quote: "q2" },
      { kind: "add_todo", text: "s2-todo", quote: "q2", dueDate: "2026-12-30" },
    ],
  },
  {
    suggestionId: "sugg_oracle_3",
    dealId: DEAL_A,
    status: "pending",
    storedResults: null,
    items: [
      { kind: "close_todo", todoId: "todo_t3", quote: "q3", baseRevision: 3 },
      { kind: "close_todo", todoId: "todo_t4", quote: "q3", baseRevision: 4 },
      { kind: "add_fact", text: "s3-add", quote: "q3" },
    ],
  },
];

function initialFacts(): SimFact[] {
  return [
    {
      factId: "bfact_f1",
      dealId: DEAL_A,
      brandId: "brand_oracle",
      draftId: "draft_oracle",
      pendingId: null,
      text: "f1-old",
      state: "confirmed",
      revision: 1,
      createdAt: "2026-12-01T00:00:00.000Z",
      updatedAt: null,
      confirmedAt: "2026-12-01T00:00:00.000Z",
      laterUntil: null,
      sourceJson: null,
    },
    {
      factId: "bfact_f2",
      dealId: DEAL_A,
      brandId: "brand_oracle",
      draftId: "draft_oracle",
      pendingId: null,
      text: "f2-old",
      state: "customer_hope",
      revision: 2,
      createdAt: "2026-12-01T00:00:01.000Z",
      updatedAt: null,
      confirmedAt: null,
      laterUntil: "2026-12-25T00:00:00.000Z",
      sourceJson: null,
    },
  ];
}

function initialTodos(): SimTodo[] {
  return [
    { todoId: "todo_t1", dealId: DEAL_A, text: "t1-old", state: "suggested", revision: 1, closeSuggestionId: null, dueDate: null },
    { todoId: "todo_t2", dealId: DEAL_A, text: "t2-old", state: "added", revision: 2, closeSuggestionId: null, dueDate: null },
    { todoId: "todo_t3", dealId: DEAL_A, text: "t3-old", state: "done", revision: 3, closeSuggestionId: "sugg_previous", dueDate: null },
    { todoId: "todo_t4", dealId: DEAL_A, text: "t4-old", state: "dismissed", revision: 4, closeSuggestionId: null, dueDate: null },
  ];
}

function freshProductionState(): SimState {
  return {
    facts: initialFacts(),
    todos: initialTodos(),
    suggestions: SUGGESTIONS.map((suggestion) => ({
      ...suggestion,
      items: suggestion.items.map((item) => ({ ...item })),
      storedResults: null,
    })),
  };
}

function freshReferenceState(): SimState {
  return freshProductionState();
}

type Op =
  | { readonly kind: "apply"; readonly suggestion: 0 | 1 | 2; readonly slot: 0 | 1 | 2 }
  | { readonly kind: "human_fact"; readonly fact: 0 | 1; readonly action: "edit" | "promote" | "move" }
  | { readonly kind: "human_todo"; readonly todo: 0 | 1; readonly action: "complete" | "add" | "remove" | "move" };

const opArb: fc.Arbitrary<Op> = fc.oneof(
  fc.record({
    kind: fc.constant("apply" as const),
    suggestion: fc.constantFrom<0 | 1 | 2>(0, 1, 2),
    slot: fc.constantFrom<0 | 1 | 2>(0, 1, 2),
  }),
  fc.record({
    kind: fc.constant("human_fact" as const),
    fact: fc.constantFrom<0 | 1>(0, 1),
    action: fc.constantFrom<"edit" | "promote" | "move">("edit", "promote", "move"),
  }),
  fc.record({
    kind: fc.constant("human_todo" as const),
    todo: fc.constantFrom<0 | 1>(0, 1),
    action: fc.constantFrom<"complete" | "add" | "remove" | "move">("complete", "add", "remove", "move"),
  }),
);

interface NormOutcome {
  readonly index: number;
  readonly applied: boolean;
  readonly reason: string | null;
  readonly previous: {
    readonly factId: string;
    readonly text: string;
    readonly state: string;
    readonly revision: number;
    readonly dealId: string | null;
    readonly laterUntil: string | null;
  } | null;
}

function normalizeOutcome(outcome: ApplyItemOutcome): NormOutcome {
  const previous = outcome.previousFact;
  return {
    index: outcome.index,
    applied: outcome.applied,
    reason: outcome.reason,
    previous:
      previous === null
        ? null
        : {
            factId: previous.factId,
            text: previous.text,
            state: previous.state,
            revision: previous.revision,
            dealId: previous.dealId,
            laterUntil: previous.laterUntil,
          },
  };
}

function normalizeOutcomes(outcomes: readonly ApplyItemOutcome[]): readonly NormOutcome[] {
  return outcomes.map(normalizeOutcome);
}

interface StepObservation {
  readonly result: {
    readonly kind: "conflict" | "apply" | "already_applied" | "replayed";
    readonly results: readonly NormOutcome[];
  };
  readonly state: string;
}

function summarize(state: SimState, transitions: Readonly<Record<string, number>>): string {
  return JSON.stringify({
    facts: [...state.facts]
      .sort((left, right) => left.factId.localeCompare(right.factId))
      .map((fact) => ({
        factId: fact.factId,
        dealId: fact.dealId,
        text: fact.text,
        state: fact.state,
        revision: fact.revision,
        laterUntil: fact.laterUntil,
      })),
    todos: [...state.todos]
      .sort((left, right) => left.todoId.localeCompare(right.todoId))
      .map((todo) => ({
        todoId: todo.todoId,
        dealId: todo.dealId,
        text: todo.text,
        state: todo.state,
        revision: todo.revision,
        closeSuggestionId: todo.closeSuggestionId,
        dueDate: todo.dueDate,
      })),
    suggestions: [...state.suggestions]
      .sort((left, right) => left.suggestionId.localeCompare(right.suggestionId))
      .map((suggestion) => ({ suggestionId: suggestion.suggestionId, status: suggestion.status })),
    transitions: Object.keys(transitions)
      .sort()
      .map((key) => [key, transitions[key] ?? 0]),
  });
}

function findFact(state: SimState, factId: string): SimFact | null {
  return state.facts.find((fact) => fact.factId === factId) ?? null;
}

function findTodo(state: SimState, todoId: string): SimTodo | null {
  return state.todos.find((todo) => todo.todoId === todoId) ?? null;
}

function replaceFactInState(state: SimState, index: number, next: SimFact): void {
  const current = state.facts[index];
  if (current === undefined || current.factId !== next.factId) throw new Error("fact index drift");
  state.facts[index] = next;
}

function replaceTodoInState(state: SimState, index: number, next: SimTodo): void {
  const current = state.todos[index];
  if (current === undefined || current.todoId !== next.todoId) throw new Error("todo index drift");
  state.todos[index] = next;
}

function applyProductionChanges(state: SimState, changes: readonly ApplyChange[]): void {
  for (const change of changes) {
    switch (change.kind) {
      case "add_fact":
        state.facts.push({
          factId: change.factId,
          dealId: change.dealId,
          brandId: change.brandId,
          draftId: "",
          pendingId: null,
          text: change.text,
          state: "confirmed",
          revision: 1,
          createdAt: change.occurredAt,
          updatedAt: change.occurredAt,
          confirmedAt: change.occurredAt,
          laterUntil: null,
          sourceJson: JSON.stringify({ quote: change.quote }),
        });
        break;
      case "replace_fact": {
        const fact = findFact(state, change.factId);
        if (fact === null) throw new Error("replace target missing in driver state");
        state.facts = state.facts.map((entry) =>
          entry.factId === fact.factId
            ? {
                ...entry,
                text: change.text,
                revision: entry.revision + 1,
                draftId: "",
                updatedAt: change.occurredAt,
                laterUntil: null,
                sourceJson: JSON.stringify({ quote: change.quote }),
              }
            : entry,
        );
        break;
      }
      case "close_todo": {
        const todo = findTodo(state, change.todoId);
        if (todo === null) throw new Error("close target missing in driver state");
        state.todos = state.todos.map((entry) =>
          entry.todoId === todo.todoId
            ? {
                ...entry,
                state: "done",
                revision: entry.revision + 1,
                closeSuggestionId: change.suggestionId,
              }
            : entry,
        );
        break;
      }
      case "add_todo": {
        if (findTodo(state, change.todoId) !== null) throw new Error("duplicate todo id in driver state");
        state.todos.push({
          todoId: change.todoId,
          dealId: change.dealId,
          text: change.text,
          state: "added",
          revision: 1,
          closeSuggestionId: null,
          dueDate: change.dueDate ?? change.dueAt ?? null,
        });
        break;
      }
      case "answer_pending":
        throw new Error("oracle sample has no pending to answer");
      case "update_todo": {
        const todo = findTodo(state, change.todoId);
        if (todo === null) throw new Error("update target missing in driver state");
        state.todos = state.todos.map((entry) =>
          entry.todoId === todo.todoId
            ? {
                ...entry,
                text: change.text ?? entry.text,
                revision: change.revision,
                dueDate:
                  change.dueDate === null && change.dueAt === null
                    ? entry.dueDate
                    : (change.dueDate ?? change.dueAt ?? entry.dueDate),
              }
            : entry,
        );
        break;
      }
      case "revise_letter":
        throw new Error("oracle sample has no letter to revise");
      case "rename_brand":
        throw new Error("oracle sample has no brand to rename");
      case "set_expected_close":
        throw new Error("oracle sample has no expected close to set");
      case "set_progress":
        throw new Error("oracle sample has no progress to set");
      default: {
        const _exhaustive: never = change;
        throw new Error(`unknown change ${String(_exhaustive)}`);
      }
    }
  }
}

function runProduction(ops: readonly Op[]): { steps: StepObservation[]; finalState: string } {
  const state = freshProductionState();
  const receipts = new Map<string, { suggestionId: string; result: StepObservation["result"] }>();
  const transitions: Record<string, number> = {};
  const steps: StepObservation[] = [];

  ops.forEach((op, stepIndex) => {
    if (op.kind === "human_fact") {
      const targetId = op.fact === 0 ? "bfact_f1" : "bfact_f2";
      const current = findFact(state, targetId);
      if (current === null) throw new Error("human fact missing");
      const next: SimFact =
        op.action === "move"
          ? { ...current, dealId: current.dealId === DEAL_A ? DEAL_B : DEAL_A, revision: current.revision + 1, updatedAt: NOW_ISO }
          : op.action === "promote"
            ? { ...current, state: "confirmed", revision: current.revision + 1, confirmedAt: NOW_ISO, updatedAt: NOW_ISO }
            : { ...current, text: `human-fact-${stepIndex}`, revision: current.revision + 1, updatedAt: NOW_ISO };
      state.facts = state.facts.map((fact) => (fact.factId === targetId ? next : fact));
      steps.push({ result: { kind: "replayed", results: [] }, state: summarize(state, transitions) });
      return;
    }
    if (op.kind === "human_todo") {
      const targetId = op.todo === 0 ? "todo_t1" : "todo_t2";
      const current = findTodo(state, targetId);
      if (current === null) throw new Error("human todo missing");
      const next: SimTodo =
        op.action === "move"
          ? { ...current, dealId: current.dealId === DEAL_A ? DEAL_B : DEAL_A, revision: current.revision + 1 }
          : op.action === "complete"
            ? { ...current, state: "done", revision: current.revision + 1, closeSuggestionId: null }
            : op.action === "remove"
              ? { ...current, state: "dismissed", revision: current.revision + 1, closeSuggestionId: null }
              : { ...current, state: "added", revision: current.revision + 1, closeSuggestionId: null };
      state.todos = state.todos.map((todo) => (todo.todoId === targetId ? next : todo));
      steps.push({ result: { kind: "replayed", results: [] }, state: summarize(state, transitions) });
      return;
    }

    const suggestion = state.suggestions[op.suggestion];
    if (suggestion === undefined) throw new Error("suggestion missing");
    const mutationId = `cm_sugg_${op.suggestion}_${op.slot}`;
    const existing = receipts.get(mutationId);
    if (existing !== undefined) {
      if (existing.suggestionId !== suggestion.suggestionId) {
        const conflict: StepObservation["result"] = { kind: "conflict", results: [] };
        steps.push({ result: conflict, state: summarize(state, transitions) });
        return;
      }
      steps.push({ result: existing.result, state: summarize(state, transitions) });
      return;
    }

    const decision = decideDealUpdateApply({
      suggestionId: suggestion.suggestionId,
      dealId: suggestion.dealId,
      brandId: "brand_oracle",
      status: suggestion.status,
      expiresAt: EXPIRES_AT,
      items: suggestion.items,
      facts: state.facts,
      todos: state.todos.map((todo) => ({
        todoId: todo.todoId,
        dealId: todo.dealId,
        revision: todo.revision,
        finished: todo.state === "done" || todo.state === "dismissed",
      })),
      pendings: [],
      storedResults: suggestion.storedResults,
      nowMs: NOW_MS,
      nextFactId: (index) => `${suggestion.suggestionId}_add_${index}`,
      nextTodoId: (index) => `${suggestion.suggestionId}_todo_${index}`,
    });

    let result: StepObservation["result"];
    if (decision.kind === "apply") {
      applyProductionChanges(state, decision.changes);
      suggestion.status = "applied";
      suggestion.storedResults = decision.results;
      transitions[suggestion.suggestionId] = (transitions[suggestion.suggestionId] ?? 0) + 1;
      result = { kind: "apply", results: normalizeOutcomes(decision.results) };
    } else if (decision.kind === "already_applied") {
      result = { kind: "already_applied", results: normalizeOutcomes(decision.results) };
    } else {
      throw new Error(`unexpected decision ${decision.kind}`);
    }
    receipts.set(mutationId, { suggestionId: suggestion.suggestionId, result });
    steps.push({ result, state: summarize(state, transitions) });
  });

  return { steps, finalState: summarize(state, transitions) };
}

function referenceApply(
  state: SimState,
  suggestion: SimSuggestion,
  transitions: Record<string, number>,
): StepObservation["result"] {
  if (suggestion.status === "applied") {
    return { kind: "already_applied", results: normalizeOutcomes(suggestion.storedResults ?? []) };
  }
  const facts = new Map(state.facts.map((fact) => [fact.factId, fact]));
  const todos = new Map(state.todos.map((todo) => [todo.todoId, todo]));
  const outcomes: ApplyItemOutcome[] = [];
  const changes: (
    | { readonly kind: "add"; readonly factId: string; readonly text: string }
    | { readonly kind: "replace"; readonly factId: string; readonly text: string }
    | { readonly kind: "todo"; readonly todoId: string; readonly dealId: string; readonly text: string; readonly dueDate?: string | null }
  )[] = [];
  suggestion.items.forEach((item, index) => {
    if (item.kind === "add_fact") {
      const factId = `${suggestion.suggestionId}_add_${index}`;
      outcomes.push({ index, applied: true, reason: null, previousFact: null });
      changes.push({ kind: "add", factId, text: item.text });
      return;
    }
    if (item.kind === "add_todo") {
      const todoId = `${suggestion.suggestionId}_todo_${index}`;
      outcomes.push({ index, applied: true, reason: null, previousFact: null });
      todos.set(todoId, {
        todoId,
        dealId: suggestion.dealId,
        text: item.text,
        state: "added",
        revision: 1,
        closeSuggestionId: null,
        dueDate: item.dueDate ?? null,
      });
      changes.push({ kind: "todo", todoId, dealId: suggestion.dealId, text: item.text });
      return;
    }
    if (item.kind === "update_todo") {
      const target = todos.get(item.todoId);
      if (target === undefined || target.dealId !== suggestion.dealId) {
        outcomes.push({ index, applied: false, reason: "target_not_in_deal", previousFact: null });
        return;
      }
      if ((target.state === "done" || target.state === "dismissed") || target.revision !== item.baseRevision) {
        outcomes.push({ index, applied: false, reason: "target_changed", previousFact: null });
        return;
      }
      if (item.text === undefined && item.dueDate === undefined) {
        outcomes.push({ index, applied: false, reason: "target_changed", previousFact: null });
        return;
      }
      outcomes.push({ index, applied: true, reason: null, previousFact: null });
      todos.set(target.todoId, {
        ...target,
        text: item.text ?? target.text,
        revision: target.revision + 1,
        dueDate: item.dueDate !== undefined ? item.dueDate : target.dueDate,
      });
      return;
    }
    if (item.kind === "replace_fact") {
      const target = facts.get(item.factId);
      if (target === undefined || target.dealId !== suggestion.dealId) {
        outcomes.push({ index, applied: false, reason: "target_not_in_deal", previousFact: null });
        return;
      }
      if (target.revision !== item.baseRevision) {
        outcomes.push({ index, applied: false, reason: "target_changed", previousFact: null });
        return;
      }
      outcomes.push({ index, applied: true, reason: null, previousFact: target });
      const next: SimFact = {
        ...target,
        text: item.text,
        revision: target.revision + 1,
        draftId: "",
        updatedAt: NOW_ISO,
        laterUntil: null,
      };
      facts.set(target.factId, next);
      changes.push({ kind: "replace", factId: target.factId, text: item.text });
      return;
    }
    if (item.kind === "answer_pending") {
      outcomes.push({ index, applied: false, reason: "target_not_in_deal", previousFact: null });
      return;
    }
    if (item.kind !== "close_todo") throw new Error("oracle sample has no revise_letter");
    const target = todos.get(item.todoId);
    if (target === undefined || target.dealId !== suggestion.dealId) {
      outcomes.push({ index, applied: false, reason: "target_not_in_deal", previousFact: null });
      return;
    }
    if ((target.state === "done" || target.state === "dismissed") || target.revision !== item.baseRevision) {
      outcomes.push({ index, applied: false, reason: "target_changed", previousFact: null });
      return;
    }
    outcomes.push({ index, applied: true, reason: null, previousFact: null });
    todos.set(target.todoId, { ...target, state: "done", revision: target.revision + 1, closeSuggestionId: suggestion.suggestionId });
  });

  for (const change of changes) {
    if (change.kind === "todo") {
      state.todos.push({
        todoId: change.todoId,
        dealId: change.dealId,
        text: change.text,
        state: "added",
        revision: 1,
        closeSuggestionId: null,
        dueDate: change.dueDate ?? null,
      });
    } else if (change.kind === "add") {
      state.facts.push({
        factId: change.factId,
        dealId: suggestion.dealId,
        brandId: "brand_oracle",
        draftId: "",
        pendingId: null,
        text: change.text,
        state: "confirmed",
        revision: 1,
        createdAt: NOW_ISO,
        updatedAt: NOW_ISO,
        confirmedAt: NOW_ISO,
        laterUntil: null,
        sourceJson: null,
      });
    } else {
      state.facts = state.facts.map((fact) =>
        fact.factId === change.factId
          ? { ...fact, text: change.text, revision: fact.revision + 1, draftId: "", updatedAt: NOW_ISO, laterUntil: null }
          : fact,
      );
    }
  }
  state.todos = state.todos.map((todo) => todos.get(todo.todoId) ?? todo);
  suggestion.status = "applied";
  suggestion.storedResults = outcomes;
  transitions[suggestion.suggestionId] = (transitions[suggestion.suggestionId] ?? 0) + 1;
  return { kind: "apply", results: normalizeOutcomes(outcomes) };
}

function runReference(ops: readonly Op[]): { steps: StepObservation[]; finalState: string } {
  const state = freshReferenceState();
  const receipts = new Map<string, { suggestionId: string; result: StepObservation["result"] }>();
  const transitions: Record<string, number> = {};
  const steps: StepObservation[] = [];

  ops.forEach((op, stepIndex) => {
    if (op.kind === "human_fact") {
      const targetId = op.fact === 0 ? "bfact_f1" : "bfact_f2";
      state.facts = state.facts.map((fact) => {
        if (fact.factId !== targetId) return fact;
        if (op.action === "move") {
          return { ...fact, dealId: fact.dealId === DEAL_A ? DEAL_B : DEAL_A, revision: fact.revision + 1, updatedAt: NOW_ISO };
        }
        if (op.action === "promote") {
          return { ...fact, state: "confirmed" as const, revision: fact.revision + 1, confirmedAt: NOW_ISO, updatedAt: NOW_ISO };
        }
        return { ...fact, text: `human-fact-${stepIndex}`, revision: fact.revision + 1, updatedAt: NOW_ISO };
      });
      steps.push({ result: { kind: "replayed", results: [] }, state: summarize(state, transitions) });
      return;
    }
    if (op.kind === "human_todo") {
      const targetId = op.todo === 0 ? "todo_t1" : "todo_t2";
      state.todos = state.todos.map((todo) => {
        if (todo.todoId !== targetId) return todo;
        if (op.action === "move") {
          return { ...todo, dealId: todo.dealId === DEAL_A ? DEAL_B : DEAL_A, revision: todo.revision + 1 };
        }
        if (op.action === "complete") {
          return { ...todo, state: "done" as const, revision: todo.revision + 1, closeSuggestionId: null };
        }
        if (op.action === "remove") {
          return { ...todo, state: "dismissed" as const, revision: todo.revision + 1, closeSuggestionId: null };
        }
        return { ...todo, state: "added" as const, revision: todo.revision + 1, closeSuggestionId: null };
      });
      steps.push({ result: { kind: "replayed", results: [] }, state: summarize(state, transitions) });
      return;
    }

    const suggestion = state.suggestions[op.suggestion];
    if (suggestion === undefined) throw new Error("reference suggestion missing");
    const mutationId = `cm_sugg_${op.suggestion}_${op.slot}`;
    const existing = receipts.get(mutationId);
    if (existing !== undefined) {
      if (existing.suggestionId !== suggestion.suggestionId) {
        const conflict: StepObservation["result"] = { kind: "conflict", results: [] };
        steps.push({ result: conflict, state: summarize(state, transitions) });
        return;
      }
      steps.push({ result: existing.result, state: summarize(state, transitions) });
      return;
    }
    const result = referenceApply(state, suggestion, transitions);
    receipts.set(mutationId, { suggestionId: suggestion.suggestionId, result });
    steps.push({ result, state: summarize(state, transitions) });
  });

  return { steps, finalState: summarize(state, transitions) };
}

interface ExpectedTrace {
  readonly steps: StepObservation[];
  readonly finalState: string;
}

function observed(trace: ReadonlyArray<Observation>, checkpoint: string): unknown {
  const hit = trace.find((entry) => entry.checkpoint === checkpoint);
  if (!hit) throw new Error(`缺少 ${checkpoint} 這一筆觀察`);
  return hit.value;
}

const AT_MOST_ONCE_STATEMENT =
  "For every 任意順序的套用、同一 clientMutationId 重送、已套用後換新編號再套與人改案情／待辦，每一份建議最多只有一次 pending→applied 生效；同一編號重送回傳完全相同的結果，之後任何套用嘗試都不再改動案情、待辦或新增第二筆案情／待辦（含 add_todo）。";
const AT_MOST_ONCE_AUTHORITY =
  "票 #223「同一個請求重送只生效一次」、「已套用另一台新編號不再套用回同一份逐項結果」、「兩台同時按只有一次生效」與 contract/AGENTS.md §2 冪等回執。";
const AT_MOST_ONCE_LIMITS =
  "只檢查記憶體狀態機的套用決策與結果（decideDealUpdateApply）；不檢查 Durable Object SQLite 交易、回執表保存或 HTTP 狀態碼（那些在 cloud/test/deal-update.test.ts）。";

oracleProperty<readonly Op[], ExpectedTrace>({
  id: "deal-update.apply-at-most-once",
  law: { statement: AT_MOST_ONCE_STATEMENT, authority: AT_MOST_ONCE_AUTHORITY, limits: AT_MOST_ONCE_LIMITS },
  histories: { arbitrary: fc.array(opArb, { minLength: 1, maxLength: 10 }), runs: 60, fixedSeeds: [1, 7] },
  model(ops) {
    return runReference(ops);
  },
  driver(ops, observe) {
    const trace = runProduction(ops);
    observe("steps", trace.steps);
    observe("finalState", trace.finalState);
  },
  check(_ops, trace, expected) {
    return (
      differs("steps", AT_MOST_ONCE_STATEMENT, observed(trace, "steps"), expected.steps, "套用／重送序列與參考模型不一致") ??
      differs("finalState", AT_MOST_ONCE_STATEMENT, observed(trace, "finalState"), expected.finalState, "最終狀態與參考模型不一致") ??
      pass
    );
  },
});

const HUMAN_WINS_STATEMENT =
  "For every 先有人改案情（改文字、改確認層級或搬到別案）或改待辦（完成、加回或搬到別案）的紀錄，舊建議不得覆蓋人改過的那一版：目標版本不同時該項不套用且原因為 target_changed，目標已不在這一案時不套用且原因為 target_not_in_deal，人改後的文字、狀態與版本永遠保留，其餘項目照套。";
const HUMAN_WINS_AUTHORITY =
  "票 #223「業務改過的內容優先：案情或待辦已被改過，那一項不套用、不覆蓋，其他項照套」、「目標已隨草稿搬到別案不套用」與 contract/AGENTS.md §2 Human Ownership on Conflict。";
const HUMAN_WINS_LIMITS =
  "只檢查套用決策對人改後版本的保留與逐項結果；不檢查 UI 顯示哪一句或模型產生的建議品質。";

oracleProperty<readonly Op[], ExpectedTrace>({
  id: "deal-update.human-change-never-overwritten",
  law: { statement: HUMAN_WINS_STATEMENT, authority: HUMAN_WINS_AUTHORITY, limits: HUMAN_WINS_LIMITS },
  histories: { arbitrary: fc.array(opArb, { minLength: 1, maxLength: 10 }), runs: 60, fixedSeeds: [11, 23] },
  model(ops) {
    return runReference(ops);
  },
  driver(ops, observe) {
    const trace = runProduction(ops);
    observe("steps", trace.steps);
    observe("finalState", trace.finalState);
  },
  check(_ops, trace, expected) {
    return (
      differs("steps", HUMAN_WINS_STATEMENT, observed(trace, "steps"), expected.steps, "人改過的版本被舊建議覆蓋或理由不對") ??
      differs("finalState", HUMAN_WINS_STATEMENT, observed(trace, "finalState"), expected.finalState, "最終狀態與參考模型不一致") ??
      pass
    );
  },
});

const FINISHED_TODO_STATEMENT =
  "For every 任意順序的操作（含人工完成、人工移除、前一份建議收掉與套用建議），DONE 與 DISMISSED 的待辦不會因為套用建議而改變：目標已結束時該項不套用且原因為 target_changed（即使版本相同），狀態、版本與 closeSource 保持不變，其他項目照套。";
const FINISHED_TODO_AUTHORITY =
  "票 #223 退修第 2 項「DONE 與 DISMISSED 的待辦不列給模型、套用時再擋一次當成目標已被改過」與 contract/proto/missy/v2/todo.proto TodoState。";
const FINISHED_TODO_LIMITS =
  "只檢查記憶體狀態機的套用決策（decideDealUpdateApply）對已結束待辦的保護；不檢查模型上下文過濾、提示詞或 SQLite 寫入（那些在 cloud/test/deal-update.test.ts 與 deal-update-protocol.test.ts）。";

oracleProperty<readonly Op[], ExpectedTrace>({
  id: "deal-update.finished-todo-never-changes",
  law: { statement: FINISHED_TODO_STATEMENT, authority: FINISHED_TODO_AUTHORITY, limits: FINISHED_TODO_LIMITS },
  histories: { arbitrary: fc.array(opArb, { minLength: 1, maxLength: 10 }), runs: 60, fixedSeeds: [31, 47] },
  model(ops) {
    return runReference(ops);
  },
  driver(ops, observe) {
    const trace = runProduction(ops);
    observe("steps", trace.steps);
    observe("finalState", trace.finalState);
  },
  check(_ops, trace, expected) {
    return (
      differs("steps", FINISHED_TODO_STATEMENT, observed(trace, "steps"), expected.steps, "已結束的待辦因套用建議而改變") ??
      differs("finalState", FINISHED_TODO_STATEMENT, observed(trace, "finalState"), expected.finalState, "最終狀態與參考模型不一致") ??
      pass
    );
  },
});
