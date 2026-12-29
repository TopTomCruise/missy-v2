import fc from "fast-check";

import { differs, oracleProperty, pass, type Observation } from "@tanstack/oracles";

import {
  projectClose,
  projectProgress,
  projectStage,
  sameProgressValue,
  type ProgressDecisionFact,
  type ProgressFacts,
  type ProgressHumanFact,
  type ProgressMeetingFact,
  type ProgressValue,
  type StageFacts,
  type StageHumanChangeFact,
  type StageMeetingFact,
} from "../src/dealAutoFacts";

function observed(trace: ReadonlyArray<Observation>, checkpoint: string): unknown {
  const hit = trace.find((entry) => entry.checkpoint === checkpoint);
  if (!hit) throw new Error(`缺少 ${checkpoint} 這一筆觀察`);
  return hit.value;
}

const STAGE_PROSPECT = 1;
const STAGE_WON = 4;
const STAGE_LOST = 5;
const isClosed = (stage: number): boolean => stage === STAGE_WON || stage === STAGE_LOST;
const dayAt = (day: number): string => `2026-12-${String(day).padStart(2, "0")}T06:00:00.000Z`;
const draftName = (id: number): string => `draft_${id}`;

// ---------------------------------------------------------------- 階段：動作 → 事實 → 投影 vs 參考

type StageAction =
  | { readonly kind: "meeting"; readonly id: number; readonly day: number; readonly stage: number; readonly enabled: boolean }
  | { readonly kind: "human"; readonly stage: number }
  | { readonly kind: "remove"; readonly id: number }
  | { readonly kind: "undo"; readonly id: number };

const stageActionArb: fc.Arbitrary<StageAction> = fc.oneof(
  fc.record({
    kind: fc.constant("meeting" as const),
    id: fc.integer({ min: 0, max: 3 }),
    day: fc.integer({ min: 10, max: 13 }),
    stage: fc.integer({ min: 1, max: 5 }),
    enabled: fc.boolean(),
  }),
  fc.record({ kind: fc.constant("human" as const), stage: fc.integer({ min: 1, max: 5 }) }),
  fc.record({ kind: fc.constant("remove" as const), id: fc.integer({ min: 0, max: 3 }) }),
  fc.record({ kind: fc.constant("undo" as const), id: fc.integer({ min: 0, max: 3 }) }),
);

function buildStageFacts(baseStage: number, actions: readonly StageAction[]): StageFacts {
  let seq = 0;
  const meetings = new Map<string, StageMeetingFact>();
  const humanChanges: StageHumanChangeFact[] = [];
  const decisions: Record<string, "undone" | undefined> = {};
  let humanStage = baseStage;
  for (const action of actions) {
    if (action.kind === "meeting") {
      seq += 1;
      const draftId = draftName(action.id);
      meetings.set(draftId, {
        draftId,
        stage: action.stage,
        occurredAt: dayAt(action.day),
        quote: `第 ${action.id} 場`,
        expiresAt: "2027-01-01T00:00:00.000Z",
        factSeq: seq,
        autoEnabled: action.enabled,
      });
      continue;
    }
    if (action.kind === "human") {
      seq += 1;
      humanChanges.push({
        seq,
        fromStage: humanStage,
        toStage: action.stage,
        changedAt: `2026-12-20T00:00:${String(seq).padStart(2, "0")}.000Z`,
      });
      humanStage = action.stage;
      continue;
    }
    if (action.kind === "remove") {
      const draftId = draftName(action.id);
      meetings.delete(draftId);
      delete decisions[draftId];
      continue;
    }
    decisions[draftName(action.id)] = "undone";
  }
  return {
    baseStage,
    humanChanges,
    meetings: [...meetings.values()],
    decisions,
  };
}

interface StageExpectation {
  readonly currentStage: number;
  readonly ownerDraftId: string | null;
  readonly previousStage: number;
  readonly pendingDraftId: string | null;
}

function stageReference(facts: StageFacts): StageExpectation {
  const ordered = facts.meetings
    .filter((meeting) => meeting.autoEnabled)
    .slice()
    .sort((left, right) => left.occurredAt.localeCompare(right.occurredAt) || left.draftId.localeCompare(right.draftId));
  const humans = facts.humanChanges.slice().sort((left, right) => left.seq - right.seq);
  const latestHuman = humans.at(-1);
  const locked = latestHuman !== undefined || (facts.baseStage !== STAGE_PROSPECT && facts.baseStage !== 0);
  const latest = ordered.at(-1);
  if (locked) {
    const currentStage = latestHuman?.toStage ?? facts.baseStage;
    const previousStage = humans.length >= 2 ? humans[humans.length - 2]!.toStage : facts.baseStage;
    const latestHumanSeq = latestHuman?.seq ?? 0;
    const pendingDraftId =
      latest !== undefined &&
        facts.decisions[latest.draftId] !== "undone" &&
        latest.factSeq > latestHumanSeq &&
        latest.stage !== currentStage
        ? latest.draftId
        : null;
    return { currentStage, ownerDraftId: null, previousStage, pendingDraftId };
  }
  const active = ordered.filter(
    (meeting) => facts.decisions[meeting.draftId] !== "undone" && !isClosed(meeting.stage),
  );
  const highest = active.reduce((max, meeting) => Math.max(max, meeting.stage), facts.baseStage);
  const owners = active.filter((meeting) => meeting.stage === highest);
  const owner = highest > facts.baseStage ? owners.at(-1) ?? null : null;
  const currentStage = owner === null ? facts.baseStage : highest;
  const remaining = active.filter((meeting) => meeting.draftId !== owner?.draftId);
  const previousStage = remaining.reduce((max, meeting) => Math.max(max, meeting.stage), facts.baseStage);
  const pendingDraftId =
    latest !== undefined && facts.decisions[latest.draftId] !== "undone" && isClosed(latest.stage)
      ? latest.draftId
      : null;
  return { currentStage, ownerDraftId: owner?.draftId ?? null, previousStage, pendingDraftId };
}

function stageProduction(facts: StageFacts): StageExpectation {
  const projection = projectStage(facts);
  return {
    currentStage: projection.currentStage,
    ownerDraftId: projection.ownerDraftId,
    previousStage: projection.previousStage,
    pendingDraftId: projection.pendingDraftId,
  };
}

const STAGE_STATEMENT =
  "For every 隨機順序的會議送達、手動改階段、復原、刪除與改歸：目前階段、是哪一場記的、上一個值與唯一待確認，都與事實參考算法一致；成交／流失只能由人確認，沒有手改與決定時送達順序不影響結果。";
const STAGE_AUTHORITY = "任務書規則 1～6 與票 #509 階段驗收。";
const STAGE_LIMITS = "純事實投影對照參考算法；SQL 包裝與畫面由雲端測試與截圖守。";

oracleProperty<readonly StageAction[], string>({
  id: "deal-auto.stage-facts",
  law: { statement: STAGE_STATEMENT, authority: STAGE_AUTHORITY, limits: STAGE_LIMITS },
  histories: { arbitrary: fc.array(stageActionArb, { maxLength: 14 }), runs: 150, fixedSeeds: [11, 29, 47] },
  model(actions) {
    return JSON.stringify(stageReference(buildStageFacts(STAGE_PROSPECT, actions)));
  },
  driver(actions, observe) {
    observe("state", JSON.stringify(stageProduction(buildStageFacts(STAGE_PROSPECT, actions))));
  },
  check(actions, trace, expected) {
    const facts = buildStageFacts(STAGE_PROSPECT, actions);
    const got = JSON.parse(observed(trace, "state") as string) as StageExpectation;
    if (facts.humanChanges.length === 0 && isClosed(got.currentStage)) {
      return differs("state", STAGE_STATEMENT, got, JSON.parse(expected), "沒有人手確認卻自動成交或流失") ?? pass;
    }
    return differs("state", STAGE_STATEMENT, observed(trace, "state"), expected, "階段投影與事實參考算法不一致") ?? pass;
  },
});

// ---------------------------------------------------------------- 推進：動作 → 事實 → 投影 vs 參考

const progressValues: readonly ProgressValue[] = [
  { done: true, note: "", valueJson: null },
  { done: false, note: "", valueJson: JSON.stringify({ date: "2027-01-08" }) },
  { done: false, note: "", valueJson: JSON.stringify({ date: "2027-01-18" }) },
];
const progressValueArb: fc.Arbitrary<number> = fc.integer({ min: 0, max: progressValues.length - 1 });

type ProgressAction =
  | { readonly kind: "meeting"; readonly id: number; readonly day: number; readonly value: number; readonly enabled: boolean }
  | { readonly kind: "human"; readonly value: number }
  | { readonly kind: "remove"; readonly id: number }
  | { readonly kind: "undo"; readonly id: number }
  | { readonly kind: "keep"; readonly id: number }
  | { readonly kind: "reject"; readonly id: number }
  | { readonly kind: "confirm"; readonly id: number }
  | { readonly kind: "restore"; readonly id: number };

const progressActionArb: fc.Arbitrary<ProgressAction> = fc.oneof(
  fc.record({
    kind: fc.constant("meeting" as const),
    id: fc.integer({ min: 0, max: 3 }),
    day: fc.integer({ min: 10, max: 13 }),
    value: progressValueArb,
    enabled: fc.boolean(),
  }),
  fc.record({ kind: fc.constant("human" as const), value: progressValueArb }),
  fc.record({ kind: fc.constant("remove" as const), id: fc.integer({ min: 0, max: 3 }) }),
  fc.record({ kind: fc.constant("undo" as const), id: fc.integer({ min: 0, max: 3 }) }),
  fc.record({ kind: fc.constant("keep" as const), id: fc.integer({ min: 0, max: 3 }) }),
  fc.record({ kind: fc.constant("reject" as const), id: fc.integer({ min: 0, max: 3 }) }),
  fc.record({ kind: fc.constant("confirm" as const), id: fc.integer({ min: 0, max: 3 }) }),
  fc.record({ kind: fc.constant("restore" as const), id: fc.integer({ min: 0, max: 3 }) }),
);

function buildProgressFacts(
  actions: readonly ProgressAction[],
  confirmBeforeApply: boolean,
): ProgressFacts {
  let seq = 0;
  const meetings = new Map<string, ProgressMeetingFact>();
  const humans: ProgressHumanFact[] = [];
  const decisions: Record<string, ProgressDecisionFact | undefined> = {};
  for (const action of actions) {
    if (action.kind === "meeting") {
      seq += 1;
      const draftId = draftName(action.id);
      meetings.set(draftId, {
        draftId,
        valueJson: progressValues[action.value]!.valueJson,
        quote: `第 ${action.id} 場`,
        occurredAt: dayAt(action.day),
        expiresAt: "2027-01-01T00:00:00.000Z",
        factSeq: seq,
        autoEnabled: action.enabled,
      });
      continue;
    }
    if (action.kind === "human") {
      seq += 1;
      humans.push({ seq, value: progressValues[action.value]!, recordedAt: dayAt(20), source: "manual" });
      continue;
    }
    const draftId = draftName(action.id);
    if (action.kind === "remove") {
      meetings.delete(draftId);
      delete decisions[draftId];
      continue;
    }
    if (action.kind === "undo" || action.kind === "keep" || action.kind === "reject") {
      decisions[draftId] = { decision: action.kind === "undo" ? "undone" : action.kind };
      continue;
    }
    if (action.kind === "confirm") {
      const meeting = meetings.get(draftId);
      if (meeting === undefined) continue;
      seq += 1;
      const value = progressValues.find((candidate) => candidate.valueJson === meeting.valueJson) ?? progressValues[0]!;
      humans.push({ seq, value, recordedAt: dayAt(20), source: "confirm" });
      decisions[draftId] = { decision: "confirm", humanFactSeq: seq };
      continue;
    }
    const existing = decisions[draftId];
    if (existing?.decision === "confirm" && existing.humanFactSeq !== undefined) {
      const index = humans.findIndex((human) => human.seq === existing.humanFactSeq);
      if (index >= 0) humans.splice(index, 1);
    }
    delete decisions[draftId];
  }
  return {
    base: { done: false, note: "", valueJson: null },
    humans,
    meetings: [...meetings.values()],
    decisions,
    confirmBeforeApply,
  };
}

interface ProgressExpectation {
  readonly current: ProgressValue;
  readonly ownerDraftId: string | null;
  readonly previous: ProgressValue;
  readonly pendingDraftId: string | null;
}

function progressReference(facts: ProgressFacts): ProgressExpectation {
  const humans = facts.humans.slice().sort((left, right) => left.seq - right.seq);
  const latestHuman = humans.at(-1);
  const allOrdered = facts.meetings
    .slice()
    .sort((left, right) => left.occurredAt.localeCompare(right.occurredAt) || left.draftId.localeCompare(right.draftId));
  const ordered = allOrdered.filter((meeting) => meeting.autoEnabled);
  const latest = allOrdered.at(-1);
  if (latestHuman !== undefined) {
    const earliestHumanSeq = humans[0]!.seq;
    const latestHumanSeq = latestHuman.seq;
    const current = latestHuman.value;
    const pendingDraftId =
      latest !== undefined &&
        facts.decisions[latest.draftId] === undefined &&
        !sameProgressValue(
          { done: latest.valueJson === null, note: "", valueJson: latest.valueJson },
          current,
        ) &&
        (!latest.autoEnabled || (latest.factSeq >= earliestHumanSeq && latest.factSeq >= latestHumanSeq))
        ? latest.draftId
        : null;
    return {
      current,
      ownerDraftId: null,
      previous: humans.length >= 2 ? humans[humans.length - 2]!.value : facts.base,
      pendingDraftId,
    };
  }
  if (facts.confirmBeforeApply === true) {
    return {
      current: facts.base,
      ownerDraftId: null,
      previous: facts.base,
      pendingDraftId: latest !== undefined && facts.decisions[latest.draftId] === undefined ? latest.draftId : null,
    };
  }
  const eligible = ordered.filter((meeting) => {
    const decision = facts.decisions[meeting.draftId]?.decision;
    return decision !== "undone" && decision !== "keep" && decision !== "reject";
  });
  const owner = eligible.at(-1);
  const previousOwner = eligible.length >= 2 ? eligible[eligible.length - 2]! : undefined;
  const valueOf = (meeting: ProgressMeetingFact): ProgressValue => ({
    done: meeting.valueJson === null,
    note: "",
    valueJson: meeting.valueJson,
  });
  const latestOverall = latest;
  const pendingDraftId =
    latestOverall !== undefined &&
    !latestOverall.autoEnabled &&
    facts.decisions[latestOverall.draftId] === undefined
      ? latestOverall.draftId
      : null;
  return {
    current: owner === undefined ? facts.base : valueOf(owner),
    ownerDraftId: owner?.draftId ?? null,
    previous: previousOwner === undefined ? facts.base : valueOf(previousOwner),
    pendingDraftId,
  };
}

function progressProduction(facts: ProgressFacts): ProgressExpectation {
  const projection = projectProgress(facts);
  return {
    current: projection.current,
    ownerDraftId: projection.ownerDraftId,
    previous: projection.previous,
    pendingDraftId: projection.pendingDraftId,
  };
}

const PROGRESS_STATEMENT =
  "For every 隨機順序的會議送達、手動填值、復原、刪除、改歸、確認、留目前與不採用：目前值、是哪一場記的、上一個值與唯一待確認，都與事實參考算法一致；人改過的值不被會議動作改動，沒有手改與決定時送達順序不影響結果。";
const PROGRESS_AUTHORITY = "任務書規則 1～6 與票 #509 推進驗收。";
const PROGRESS_LIMITS = "純事實投影對照參考算法；SQL 包裝與畫面由雲端測試與截圖守。";

const progressCaseArb = fc.record({
  confirmBeforeApply: fc.boolean(),
  actions: fc.array(progressActionArb, { maxLength: 14 }),
});

oracleProperty<readonly { confirmBeforeApply: boolean; actions: readonly ProgressAction[] }[], string>({
  id: "deal-auto.progress-facts",
  law: { statement: PROGRESS_STATEMENT, authority: PROGRESS_AUTHORITY, limits: PROGRESS_LIMITS },
  histories: {
    arbitrary: fc.array(progressCaseArb, { minLength: 1, maxLength: 1 }),
    runs: 150,
    fixedSeeds: [13, 31, 53],
  },
  model(cases) {
    const item = cases[0]!;
    return JSON.stringify(progressReference(buildProgressFacts(item.actions, item.confirmBeforeApply)));
  },
  driver(cases, observe) {
    const item = cases[0]!;
    observe(
      "state",
      JSON.stringify(progressProduction(buildProgressFacts(item.actions, item.confirmBeforeApply))),
    );
  },
  check(cases, trace, expected) {
    const item = cases[0]!;
    const facts = buildProgressFacts(item.actions, item.confirmBeforeApply);
    const got = JSON.parse(observed(trace, "state") as string) as ProgressExpectation;
    if (facts.humans.length > 0) {
      const latestHuman = facts.humans.slice().sort((left, right) => left.seq - right.seq).at(-1)!;
      if (!sameProgressValue(got.current, latestHuman.value)) {
        return differs("state", PROGRESS_STATEMENT, got, JSON.parse(expected), "人改過的值被會議動作改動") ?? pass;
      }
    }
    return differs("state", PROGRESS_STATEMENT, observed(trace, "state"), expected, "推進投影與事實參考算法不一致") ?? pass;
  },
});

// ---------------------------------------------------------------- 沒有手改與決定時，送達順序不影響結果

function factsInDeliveryOrder(
  items: readonly { readonly id: number; readonly day: number; readonly stage: number; readonly enabled: boolean }[],
  order: readonly number[],
): StageFacts {
  const unique = new Map<string, { readonly id: number; readonly day: number; readonly stage: number; readonly enabled: boolean }>();
  for (const item of items) unique.set(draftName(item.id), item);
  const meetings: StageMeetingFact[] = [];
  order.forEach((index, position) => {
    const item = items[index];
    if (item === undefined) return;
    const draftId = draftName(item.id);
    if (unique.get(draftId) !== item) return;
    meetings.push({
      draftId,
      stage: item.stage,
      occurredAt: dayAt(item.day),
      quote: "",
      expiresAt: "2027-01-01T00:00:00.000Z",
      factSeq: position + 1,
      autoEnabled: item.enabled,
    });
  });
  return { baseStage: STAGE_PROSPECT, humanChanges: [], meetings, decisions: {} };
}

oracleProperty<readonly { items: readonly { id: number; day: number; stage: number; enabled: boolean }[] }[], string>({
  id: "deal-auto.stage-order-independent",
  law: {
    statement: "沒有手動改階段與決定時，同一組會議事實不論送達順序，算出的目前階段、擁有者、上一個值與待確認都一樣。",
    authority: "任務書規則 6。",
    limits: "只驗送達順序；SQL 唯一性由雲端測試守。",
  },
  histories: {
    arbitrary: fc.array(
      fc.record({
        items: fc.uniqueArray(
          fc.record({
            id: fc.integer({ min: 0, max: 5 }),
            day: fc.integer({ min: 10, max: 14 }),
            stage: fc.integer({ min: 1, max: 5 }),
            enabled: fc.boolean(),
          }),
          { selector: (item) => item.id, maxLength: 8 },
        ),
      }),
      { minLength: 1, maxLength: 1 },
    ),
    runs: 100,
    fixedSeeds: [17, 37],
  },
  model(cases) {
    const { items } = cases[0]!;
    return JSON.stringify(stageReference(factsInDeliveryOrder(items, items.map((_, index) => index))));
  },
  driver(cases, observe) {
    const { items } = cases[0]!;
    const forward = factsInDeliveryOrder(items, items.map((_, index) => index));
    const backward = factsInDeliveryOrder(items, items.map((_, index) => items.length - 1 - index));
    observe("pair", JSON.stringify([stageProduction(forward), stageProduction(backward)]));
  },
  check(cases, trace, expected) {
    const { items } = cases[0]!;
    const pair = JSON.parse(observed(trace, "pair") as string) as [StageExpectation, StageExpectation];
    if (JSON.stringify(pair[0]) !== JSON.stringify(pair[1])) {
      return differs("pair", "送達順序不影響結果", pair[0], pair[1], "階段結果隨送達順序改變") ?? pass;
    }
    void items;
    return differs("pair", "送達順序不影響結果", JSON.stringify(pair[0]), expected, "階段投影與參考算法不一致") ?? pass;
  },
});

const progressDeliveryArb = fc.array(
  fc.record({
    id: fc.integer({ min: 0, max: 5 }),
    day: fc.integer({ min: 10, max: 14 }),
    value: progressValueArb,
    enabled: fc.boolean(),
  }),
  { maxLength: 8 },
);

function progressFactsInDeliveryOrder(
  items: readonly { readonly id: number; readonly day: number; readonly value: number; readonly enabled: boolean }[],
  order: readonly number[],
): ProgressFacts {
  const unique = new Map<string, { readonly id: number; readonly day: number; readonly value: number; readonly enabled: boolean }>();
  for (const item of items) unique.set(draftName(item.id), item);
  const meetings: ProgressMeetingFact[] = [];
  order.forEach((index, position) => {
    const item = items[index];
    if (item === undefined) return;
    const draftId = draftName(item.id);
    if (unique.get(draftId) !== item) return;
    meetings.push({
      draftId,
      valueJson: progressValues[item.value]!.valueJson,
      quote: "",
      occurredAt: dayAt(item.day),
      expiresAt: "2027-01-01T00:00:00.000Z",
      factSeq: position + 1,
      autoEnabled: item.enabled,
    });
  });
  return {
    base: { done: false, note: "", valueJson: null },
    humans: [],
    meetings,
    decisions: {},
    confirmBeforeApply: false,
  };
}

oracleProperty<readonly { items: readonly { id: number; day: number; value: number; enabled: boolean }[] }[], string>({
  id: "deal-auto.progress-order-independent",
  law: {
    statement: "沒有手動填值與決定時，同一組推進會議事實不論送達順序，算出的目前值、擁有者、上一個值與待確認都一樣。",
    authority: "任務書規則 6。",
    limits: "只驗送達順序；SQL 唯一性由雲端測試守。",
  },
  histories: {
    arbitrary: fc.array(
      fc.record({
        items: fc.uniqueArray(
          fc.record({
            id: fc.integer({ min: 0, max: 5 }),
            day: fc.integer({ min: 10, max: 14 }),
            value: progressValueArb,
            enabled: fc.boolean(),
          }),
          { selector: (item) => item.id, maxLength: 8 },
        ),
      }),
      { minLength: 1, maxLength: 1 },
    ),
    runs: 100,
    fixedSeeds: [19, 41],
  },
  model(cases) {
    const { items } = cases[0]!;
    return JSON.stringify(progressReference(progressFactsInDeliveryOrder(items, items.map((_, index) => index))));
  },
  driver(cases, observe) {
    const { items } = cases[0]!;
    const forward = progressFactsInDeliveryOrder(items, items.map((_, index) => index));
    const backward = progressFactsInDeliveryOrder(items, items.map((_, index) => items.length - 1 - index));
    observe("pair", JSON.stringify([progressProduction(forward), progressProduction(backward)]));
  },
  check(cases, trace, expected) {
    const pair = JSON.parse(observed(trace, "pair") as string) as [ProgressExpectation, ProgressExpectation];
    if (JSON.stringify(pair[0]) !== JSON.stringify(pair[1])) {
      return differs("pair", "送達順序不影響結果", pair[0], pair[1], "推進結果隨送達順序改變") ?? pass;
    }
    return differs("pair", "送達順序不影響結果", JSON.stringify(pair[0]), expected, "推進投影與參考算法不一致") ?? pass;
  },
});

// ---------------------------------------------------------------- 預期成交日：同一組規則

const closeDates = ["2030-01-15", "2030-01-31"] as const;
const closeHashes = ["hash_a", "hash_b"] as const;

type CloseAction =
  | {
    readonly kind: "meeting";
    readonly id: number;
    readonly day: number;
    readonly date: number;
    readonly hash: number;
  }
  | { readonly kind: "human"; readonly date: number | null }
  | { readonly kind: "undoAuto"; readonly id: number }
  | { readonly kind: "remove"; readonly id: number }
  | { readonly kind: "dismiss"; readonly hash: number }
  | { readonly kind: "close" };

const closeActionArb: fc.Arbitrary<CloseAction> = fc.oneof(
  fc.record({
    kind: fc.constant("meeting" as const),
    id: fc.integer({ min: 0, max: 3 }),
    day: fc.integer({ min: 10, max: 13 }),
    date: fc.integer({ min: 0, max: 1 }),
    hash: fc.integer({ min: 0, max: 1 }),
  }),
  fc.record({ kind: fc.constant("human" as const), date: fc.option(fc.integer({ min: 0, max: 1 }), { nil: null }) }),
  fc.record({ kind: fc.constant("undoAuto" as const), id: fc.integer({ min: 0, max: 3 }) }),
  fc.record({ kind: fc.constant("remove" as const), id: fc.integer({ min: 0, max: 3 }) }),
  fc.record({ kind: fc.constant("dismiss" as const), hash: fc.integer({ min: 0, max: 1 }) }),
  fc.record({ kind: fc.constant("close" as const) }),
);

interface CloseEstimateState {
  readonly draftId: string;
  readonly date: string;
  readonly quoteHash: string;
  readonly occurredAt: string;
  readonly seq: number;
  readonly createdAt: string;
  readonly closedDealId: string | null;
}

interface CloseStateFacts {
  readonly dealId: string;
  readonly humanDate: string | null;
  readonly humanPreviousDate: string | null;
  readonly setSeq: number;
  readonly closedAt: string | null;
  readonly estimates: readonly CloseEstimateState[];
  readonly undoneDraftIds: readonly string[];
  readonly dismissed: readonly { readonly quoteHash: string; readonly afterSeq: number }[];
}

function buildCloseFacts(actions: readonly CloseAction[]): CloseStateFacts {
  let seq = 0;
  const estimates = new Map<string, CloseEstimateState>();
  const undone = new Set<string>();
  const dismissed = new Map<string, number>();
  let humanDate: string | null = null;
  let humanPreviousDate: string | null = null;
  let setSeq = 0;
  let closedAt: string | null = null;
  for (const action of actions) {
    if (action.kind === "meeting") {
      seq += 1;
      const draftId = draftName(action.id);
      estimates.set(draftId, {
        draftId,
        date: closeDates[action.date]!,
        quoteHash: closeHashes[action.hash]!,
        occurredAt: dayAt(action.day),
        seq,
        createdAt: dayAt(action.day),
        closedDealId: null,
      });
      continue;
    }
    if (action.kind === "human") {
      humanPreviousDate = humanDate;
      humanDate = action.date === null ? null : closeDates[action.date]!;
      setSeq = seq;
      continue;
    }
    if (action.kind === "undoAuto") {
      const draftId = draftName(action.id);
      const estimate = estimates.get(draftId);
      if (estimate === undefined) continue;
      undone.add(draftId);
      if (!dismissed.has(estimate.quoteHash)) dismissed.set(estimate.quoteHash, estimate.seq);
      continue;
    }
    if (action.kind === "remove") {
      estimates.delete(draftName(action.id));
      continue;
    }
    if (action.kind === "dismiss") {
      dismissed.set(closeHashes[action.hash]!, 0);
      continue;
    }
    closedAt = dayAt(20);
  }
  return {
    dealId: "deal_1",
    humanDate,
    humanPreviousDate,
    setSeq,
    closedAt,
    estimates: [...estimates.values()],
    undoneDraftIds: [...undone],
    dismissed: [...dismissed.entries()].map(([quoteHash, afterSeq]) => ({ quoteHash, afterSeq })),
  };
}

interface CloseExpectation {
  readonly currentDate: string | null;
  readonly ownerDraftId: string | null;
  readonly previousDate: string | null;
  readonly suggestion: { readonly draftId: string; readonly date: string } | null;
}

function closeReference(facts: CloseStateFacts): CloseExpectation {
  const visible = facts.estimates
    .filter((estimate) => {
      if (facts.undoneDraftIds.includes(estimate.draftId)) return false;
      if (estimate.seq <= facts.setSeq) return false;
      if (facts.closedAt !== null && estimate.createdAt > facts.closedAt) return false;
      if (estimate.closedDealId === facts.dealId) return false;
      return !facts.dismissed.some(
        (item) =>
          item.quoteHash === estimate.quoteHash &&
          (item.afterSeq === 0 || estimate.seq > item.afterSeq),
      );
    })
    .slice()
    .sort(
      (left, right) =>
        right.occurredAt.localeCompare(left.occurredAt) ||
        right.draftId.localeCompare(left.draftId) ||
        right.seq - left.seq,
    );
  const latest = visible[0];
  const second = visible[1];
  if (facts.humanDate !== null) {
    return {
      currentDate: facts.humanDate,
      ownerDraftId: null,
      previousDate: facts.humanPreviousDate,
      suggestion:
        facts.closedAt === null && latest !== undefined && latest.date !== facts.humanDate
          ? { draftId: latest.draftId, date: latest.date }
          : null,
    };
  }
  return {
    currentDate: latest?.date ?? null,
    ownerDraftId: latest?.draftId ?? null,
    previousDate: second?.date ?? null,
    suggestion: null,
  };
}

function closeProduction(facts: CloseStateFacts): CloseExpectation {
  const projection = projectClose(facts);
  return {
    currentDate: projection.currentDate,
    ownerDraftId: projection.ownerDraftId,
    previousDate: projection.previousDate,
    suggestion: projection.suggestion,
  };
}

const CLOSE_STATEMENT =
  "For every 隨機順序的成交日會議、手填日期、復原、刪除、略過與成交：目前日期、是哪一場記的、上一個值與唯一建議，都與事實參考算法一致；人填的日期不被任何會議動作改動，沒有手填與決定時送達順序不影響結果。";
const CLOSE_AUTHORITY = "任務書規則 1～6 與票 #509 預期成交日驗收。";
const CLOSE_LIMITS = "純事實投影對照參考算法；SQL 包裝、回執與原句到期由雲端測試守。";

oracleProperty<readonly CloseAction[], string>({
  id: "deal-auto.close-facts",
  law: { statement: CLOSE_STATEMENT, authority: CLOSE_AUTHORITY, limits: CLOSE_LIMITS },
  histories: { arbitrary: fc.array(closeActionArb, { maxLength: 14 }), runs: 150, fixedSeeds: [23, 43, 61] },
  model(actions) {
    return JSON.stringify(closeReference(buildCloseFacts(actions)));
  },
  driver(actions, observe) {
    observe("state", JSON.stringify(closeProduction(buildCloseFacts(actions))));
  },
  check(actions, trace, expected) {
    const facts = buildCloseFacts(actions);
    const got = JSON.parse(observed(trace, "state") as string) as CloseExpectation;
    if (facts.humanDate !== null && got.currentDate !== facts.humanDate) {
      return differs("state", CLOSE_STATEMENT, got, JSON.parse(expected), "人填的成交日被會議動作改動") ?? pass;
    }
    return differs("state", CLOSE_STATEMENT, observed(trace, "state"), expected, "預期成交日投影與參考算法不一致") ?? pass;
  },
});

const closeDeliveryArb = fc.uniqueArray(
  fc.record({
    id: fc.integer({ min: 0, max: 5 }),
    day: fc.integer({ min: 10, max: 14 }),
    date: fc.integer({ min: 0, max: 1 }),
    hash: fc.integer({ min: 0, max: 1 }),
  }),
  { selector: (item) => item.id, maxLength: 8 },
);

function closeFactsInDeliveryOrder(
  items: readonly { readonly id: number; readonly day: number; readonly date: number; readonly hash: number }[],
  order: readonly number[],
): CloseStateFacts {
  const estimates: CloseEstimateState[] = [];
  order.forEach((index, position) => {
    const item = items[index];
    if (item === undefined) return;
    estimates.push({
      draftId: draftName(item.id),
      date: closeDates[item.date]!,
      quoteHash: closeHashes[item.hash]!,
      occurredAt: dayAt(item.day),
      seq: position + 1,
      createdAt: dayAt(item.day),
      closedDealId: null,
    });
  });
  return {
    dealId: "deal_1",
    humanDate: null,
    humanPreviousDate: null,
    setSeq: 0,
    closedAt: null,
    estimates,
    undoneDraftIds: [],
    dismissed: [],
  };
}

oracleProperty<readonly { items: readonly { id: number; day: number; date: number; hash: number }[] }[], string>({
  id: "deal-auto.close-order-independent",
  law: {
    statement: "沒有手填日期與決定時，同一組成交日會議事實不論送達順序，算出的目前日期、擁有者、上一個值與建議都一樣。",
    authority: "任務書規則 6。",
    limits: "只驗送達順序；SQL 唯一性由雲端測試守。",
  },
  histories: {
    arbitrary: fc.array(fc.record({ items: closeDeliveryArb }), { minLength: 1, maxLength: 1 }),
    runs: 100,
    fixedSeeds: [25, 47],
  },
  model(cases) {
    const { items } = cases[0]!;
    return JSON.stringify(closeReference(closeFactsInDeliveryOrder(items, items.map((_, index) => index))));
  },
  driver(cases, observe) {
    const { items } = cases[0]!;
    const forward = closeFactsInDeliveryOrder(items, items.map((_, index) => index));
    const backward = closeFactsInDeliveryOrder(items, items.map((_, index) => items.length - 1 - index));
    observe("pair", JSON.stringify([closeProduction(forward), closeProduction(backward)]));
  },
  check(cases, trace, expected) {
    const pair = JSON.parse(observed(trace, "pair") as string) as [CloseExpectation, CloseExpectation];
    if (JSON.stringify(pair[0]) !== JSON.stringify(pair[1])) {
      return differs("pair", "送達順序不影響結果", pair[0], pair[1], "預期成交日結果隨送達順序改變") ?? pass;
    }
    return differs("pair", "送達順序不影響結果", JSON.stringify(pair[0]), expected, "預期成交日投影與參考算法不一致") ?? pass;
  },
});
