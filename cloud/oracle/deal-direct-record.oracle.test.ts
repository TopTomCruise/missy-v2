import fc from "fast-check";

import { differs, oracleProperty, pass, type Observation } from "@tanstack/oracles";

import {
  planCloseAutoApply,
  planProgressAutoApply,
  planStageAutoApply,
} from "../src/dealAutoRules";

/**
 * 票 #509 會後直接記推進、階段、預期成交日的 oracle：
 * 參考模型不 import 實作的任何子函式或常數，只依票的語意重寫決策。
 * 驗證：使用者填過的不蓋掉；兩場會議先後到以較新的為準；復原後不再做回去；
 * 成交／流失先問；預期成交日已成交或已被手動定過就不自動記。
 */

function observed(trace: ReadonlyArray<Observation>, checkpoint: string): unknown {
  const hit = trace.find((entry) => entry.checkpoint === checkpoint);
  if (!hit) throw new Error(`缺少 ${checkpoint} 這一筆觀察`);
  return hit.value;
}

// ---------------------------------------------------------------- 推進項目

type ProgressEvent =
  | { readonly kind: "meeting"; readonly id: number; readonly at: string; readonly value: string; readonly enabled: boolean }
  | { readonly kind: "manual"; readonly value: string }
  | { readonly kind: "undo" };

const progressEventArb: fc.Arbitrary<ProgressEvent> = fc.oneof(
  fc.record({
    kind: fc.constant("meeting" as const),
    id: fc.integer({ min: 0, max: 4 }),
    at: fc.constantFrom("2026-12-10", "2026-12-11", "2026-12-12", "2026-12-13"),
    value: fc.constantFrom("甲", "乙", "丙"),
    enabled: fc.boolean(),
  }),
  fc.record({ kind: fc.constant("manual" as const), value: fc.constantFrom("甲", "乙", "丙") }),
  fc.record({ kind: fc.constant("undo" as const) }),
);

interface ProgressSim {
  readonly value: string | null;
  readonly owner: { readonly id: number; readonly at: string } | null;
  readonly human: boolean;
  readonly undone: readonly number[];
}

function progressReference(events: readonly ProgressEvent[]): string {
  let state: ProgressSim = { value: null, owner: null, human: false, undone: [] };
  const decisions: string[] = [];
  for (const event of events) {
    if (event.kind === "manual") {
      state = { ...state, value: event.value, owner: null, human: true };
      decisions.push("manual");
      continue;
    }
    if (event.kind === "undo") {
      if (state.owner !== null && !state.human) {
        state = { ...state, value: null, owner: null, undone: [...state.undone, state.owner.id] };
        decisions.push("undo");
      } else {
        decisions.push("noop");
      }
      continue;
    }
    if (!event.enabled || state.undone.includes(event.id)) {
      decisions.push("skip");
      continue;
    }
    if (state.value === event.value) {
      decisions.push("same");
      continue;
    }
    if (state.value === null) {
      state = { ...state, value: event.value, owner: { id: event.id, at: event.at }, human: false };
      decisions.push("apply");
      continue;
    }
    if (!state.human && state.owner !== null && event.at > state.owner.at) {
      state = { ...state, value: event.value, owner: { id: event.id, at: event.at } };
      decisions.push("apply");
      continue;
    }
    decisions.push("keep");
  }
  return JSON.stringify({ decisions, state });
}

function progressProduction(events: readonly ProgressEvent[]): string {
  let state: ProgressSim = { value: null, owner: null, human: false, undone: [] };
  const decisions: string[] = [];
  for (const event of events) {
    if (event.kind === "manual") {
      state = { ...state, value: event.value, owner: null, human: true };
      decisions.push("manual");
      continue;
    }
    if (event.kind === "undo") {
      if (state.owner !== null && !state.human) {
        state = { ...state, value: null, owner: null, undone: [...state.undone, state.owner.id] };
        decisions.push("undo");
      } else {
        decisions.push("noop");
      }
      continue;
    }
    if (state.undone.includes(event.id)) {
      decisions.push("skip");
      continue;
    }
    const decision = planProgressAutoApply({
      autoEnabled: event.enabled,
      alreadySame: state.value === event.value,
      existingCompleted: state.value !== null,
      ownerAuto: state.owner !== null && !state.human,
      ownerOccurredAt: state.owner?.at ?? null,
      candidateOccurredAt: event.at,
    });
    if (decision === "apply") {
      state = { ...state, value: event.value, owner: { id: event.id, at: event.at }, human: false };
      decisions.push("apply");
    } else if (decision === "skip_same") decisions.push("same");
    else if (decision === "skip_older") decisions.push("keep");
    else decisions.push(event.enabled ? "keep" : "skip");
  }
  return JSON.stringify({ decisions, state });
}

const PROGRESS_STATEMENT =
  "For every 一場會議或一連串會議、手動改值與復原：會議講到的推進項目只在商機還沒填過、或目前的值是較早一場自動記的且這場會議較新時直接記；使用者手動填過的不蓋；復原後同一場不再做回去；結果與參考模型一致。";
const PROGRESS_AUTHORITY = "票 #509 第 1、2 點與驗收「復原後不再做回去」「兩場會議先後到以較新的為準」。";
const PROGRESS_LIMITS = "只驗純決策 planProgressAutoApply 與狀態轉移；不驗 SQL、版本鎖與畫面。";

oracleProperty<readonly ProgressEvent[], string>({
  id: "deal-direct.progress-auto-apply",
  law: { statement: PROGRESS_STATEMENT, authority: PROGRESS_AUTHORITY, limits: PROGRESS_LIMITS },
  histories: { arbitrary: fc.array(progressEventArb, { maxLength: 12 }), runs: 80, fixedSeeds: [3, 19] },
  model(events) {
    return progressReference(events);
  },
  driver(events, observe) {
    observe("state", progressProduction(events));
  },
  check(_events, trace, expected) {
    return differs("state", PROGRESS_STATEMENT, observed(trace, "state"), expected, "推進項目自動記錄與參考模型不一致") ?? pass;
  },
});

// ---------------------------------------------------------------- 階段

type StageEvent =
  | { readonly kind: "meeting"; readonly id: number; readonly at: string; readonly stage: number; readonly enabled: boolean }
  | { readonly kind: "manual"; readonly stage: number }
  | { readonly kind: "undo" };

const stageEventArb: fc.Arbitrary<StageEvent> = fc.oneof(
  fc.record({
    kind: fc.constant("meeting" as const),
    id: fc.integer({ min: 0, max: 4 }),
    at: fc.constantFrom("2026-12-10", "2026-12-11", "2026-12-12", "2026-12-13"),
    stage: fc.constantFrom(1, 2, 3, 4, 5),
    enabled: fc.boolean(),
  }),
  fc.record({ kind: fc.constant("manual" as const), stage: fc.constantFrom(1, 2, 3, 4, 5) }),
  fc.record({ kind: fc.constant("undo" as const) }),
);

interface StageSim {
  readonly stage: number;
  readonly human: boolean;
  readonly owner: { readonly id: number; readonly at: string; readonly stage: number } | null;
  readonly undone: readonly number[];
}

const isClosed = (stage: number): boolean => stage === 4 || stage === 5;

function stageReference(events: readonly StageEvent[]): string {
  let state: StageSim = { stage: 1, human: false, owner: null, undone: [] };
  const decisions: string[] = [];
  for (const event of events) {
    if (event.kind === "manual") {
      state = { ...state, stage: event.stage, human: true, owner: null };
      decisions.push("manual");
      continue;
    }
    if (event.kind === "undo") {
      if (state.owner !== null && !state.human) {
        state = { ...state, stage: 1, owner: null, undone: [...state.undone, state.owner.id] };
        decisions.push("undo");
      } else {
        decisions.push("noop");
      }
      continue;
    }
    if (!event.enabled || state.undone.includes(event.id)) {
      decisions.push("skip");
      continue;
    }
    if (state.stage === event.stage) {
      decisions.push("superseded");
      continue;
    }
    if (state.owner !== null && state.owner.at > event.at) {
      decisions.push("superseded");
      continue;
    }
    if (isClosed(event.stage)) {
      decisions.push("pending");
      continue;
    }
    if (isClosed(state.stage) || state.human) {
      decisions.push("pending");
      continue;
    }
    if (event.stage <= state.stage) {
      decisions.push("superseded");
      continue;
    }
    state = { ...state, stage: event.stage, owner: { id: event.id, at: event.at, stage: event.stage } };
    decisions.push("apply");
  }
  return JSON.stringify({ decisions, state });
}

function stageProduction(events: readonly StageEvent[]): string {
  let state: StageSim = { stage: 1, human: false, owner: null, undone: [] };
  const decisions: string[] = [];
  for (const event of events) {
    if (event.kind === "manual") {
      state = { ...state, stage: event.stage, human: true, owner: null };
      decisions.push("manual");
      continue;
    }
    if (event.kind === "undo") {
      if (state.owner !== null && !state.human) {
        state = { ...state, stage: 1, owner: null, undone: [...state.undone, state.owner.id] };
        decisions.push("undo");
      } else {
        decisions.push("noop");
      }
      continue;
    }
    if (state.undone.includes(event.id)) {
      decisions.push("skip");
      continue;
    }
    const decision = planStageAutoApply({
      autoEnabled: event.enabled,
      currentStage: state.stage,
      targetStage: event.stage,
      stageHuman: state.human,
      closedCurrent: isClosed(state.stage),
      closedTarget: isClosed(event.stage),
      newerApplied: state.owner !== null && state.owner.at > event.at,
    });
    if (decision === "apply") {
      state = { ...state, stage: event.stage, owner: { id: event.id, at: event.at, stage: event.stage } };
      decisions.push("apply");
    } else decisions.push(decision);
  }
  return JSON.stringify({ decisions, state });
}

const STAGE_STATEMENT =
  "For every 一連串會議、手動改階段與復原：只有明確講到、不是成交／流失、商機未成交／未流失且使用者沒手動改過、且會議較新的階段才直接記；成交／流失或你改過不同的留成待確認；較晚送到的舊會議不蓋掉新結果；復原後不再做回去。";
const STAGE_AUTHORITY = "票 #509 第 1、2、3 點與驗收「兩場會議先後到以較新的為準」。";
const STAGE_LIMITS = "只驗純決策 planStageAutoApply 與狀態轉移；不驗 SQL、階段紀錄刪除與畫面。";

oracleProperty<readonly StageEvent[], string>({
  id: "deal-direct.stage-auto-apply",
  law: { statement: STAGE_STATEMENT, authority: STAGE_AUTHORITY, limits: STAGE_LIMITS },
  histories: { arbitrary: fc.array(stageEventArb, { maxLength: 12 }), runs: 80, fixedSeeds: [5, 29] },
  model(events) {
    return stageReference(events);
  },
  driver(events, observe) {
    observe("state", stageProduction(events));
  },
  check(_events, trace, expected) {
    return differs("state", STAGE_STATEMENT, observed(trace, "state"), expected, "階段自動記錄與參考模型不一致") ?? pass;
  },
});

// ---------------------------------------------------------------- 預期成交日

const closeArb = fc.record({
  autoEnabled: fc.boolean(),
  estimateUndone: fc.boolean(),
  dealClosed: fc.boolean(),
  humanDateSet: fc.boolean(),
  currentMatchesEstimate: fc.boolean(),
  alreadyAppliedAtRevision: fc.boolean(),
});

type CloseInput = {
  readonly autoEnabled: boolean;
  readonly estimateUndone: boolean;
  readonly dealClosed: boolean;
  readonly humanDateSet: boolean;
  readonly currentMatchesEstimate: boolean;
  readonly alreadyAppliedAtRevision: boolean;
};

function closeReference(input: CloseInput): string {
  const apply =
    input.autoEnabled &&
    !input.estimateUndone &&
    !input.dealClosed &&
    !input.humanDateSet &&
    input.currentMatchesEstimate &&
    !input.alreadyAppliedAtRevision;
  return apply ? "apply" : "skip";
}

const CLOSE_STATEMENT =
  "For every 會議明確講到的預期成交日：商機未成交／未流失、使用者沒親手定過日期、目前顯示的正是這一場的估計、且這一場還沒自動記過時才直接記；其餘一律不自動記，留給現有建議流程。";
const CLOSE_AUTHORITY = "票 #509 第 1、2、3 點與驗收「使用者填過的值不會被蓋掉」。";
const CLOSE_LIMITS = "只驗純決策 planCloseAutoApply；不驗 SQL、原句到期與回執清理。";

oracleProperty<CloseInput, string>({
  id: "deal-direct.close-auto-apply",
  law: { statement: CLOSE_STATEMENT, authority: CLOSE_AUTHORITY, limits: CLOSE_LIMITS },
  histories: { arbitrary: closeArb, runs: 80, fixedSeeds: [7, 41] },
  model(input) {
    return closeReference(input);
  },
  driver(input, observe) {
    observe("decision", planCloseAutoApply(input));
  },
  check(_input, trace, expected) {
    return differs("decision", CLOSE_STATEMENT, observed(trace, "decision"), expected, "預期成交日自動記錄決策與參考模型不一致") ?? pass;
  },
});
