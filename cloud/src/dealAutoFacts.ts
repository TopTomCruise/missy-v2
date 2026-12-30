// 票 #509：階段與推進的自動記錄，只由事實投影出目前值、擁有者、上一個值與待確認。
// 這個檔案不碰 SQL／protobuf；所有寫入端點只加刪事實，再交給同一個純函式重算。
// 事實：原始值、使用者親手改的、每場會議講了什麼、使用者對那場的決定。

export type AutoState = "unspecified" | "applied" | "undone" | "kept" | "superseded" | "pending";

const STAGE_PROSPECT = 1;
const STAGE_WON = 4;
const STAGE_LOST = 5;
const isClosedStage = (stage: number): boolean => stage === STAGE_WON || stage === STAGE_LOST;

// ---------------------------------------------------------------- 階段

export type StageDecision = "undone";

export interface StageMeetingFact {
  readonly draftId: string;
  readonly stage: number;
  readonly occurredAt: string;
  readonly quote: string;
  readonly expiresAt: string;
  /** 事實寫入順序；只用來分辨「使用者改之前就在」的會議，不用來決定沒有改過時的勝負。 */
  readonly factSeq: number;
  readonly autoEnabled: boolean;
}

export interface StageHumanChangeFact {
  readonly seq: number;
  readonly fromStage: number;
  readonly toStage: number;
  readonly changedAt: string;
}

export interface StageFacts {
  readonly baseStage: number;
  readonly humanChanges: readonly StageHumanChangeFact[];
  readonly meetings: readonly StageMeetingFact[];
  readonly decisions: Readonly<Record<string, StageDecision | undefined>>;
}

export interface StageMeetingProjection {
  readonly draftId: string;
  readonly state: AutoState;
}

export interface StageTransition {
  readonly fromStage: number;
  readonly toStage: number;
  readonly changedAt: string;
  readonly actor: "human" | "auto";
  readonly draftId?: string;
  readonly quote?: string;
  readonly expiresAt?: string;
}

export interface StageProjection {
  readonly currentStage: number;
  readonly humanLocked: boolean;
  readonly ownerDraftId: string | null;
  readonly previousStage: number;
  readonly pendingDraftId: string | null;
  readonly meetings: readonly StageMeetingProjection[];
  readonly transitions: readonly StageTransition[];
}

const compareMeetings = (
  left: { readonly occurredAt: string; readonly draftId: string },
  right: { readonly occurredAt: string; readonly draftId: string },
): number => left.occurredAt.localeCompare(right.occurredAt) || left.draftId.localeCompare(right.draftId);

interface StageScan {
  readonly currentStage: number;
  readonly ownerDraftId: string | null;
  readonly transitions: readonly StageTransition[];
  readonly states: ReadonlyMap<string, AutoState>;
}

function scanStage(
  baseStage: number,
  meetings: readonly StageMeetingFact[],
  decisions: Readonly<Record<string, StageDecision | undefined>>,
  forceUndone: string | null,
): StageScan {
  const sorted = meetings.filter((meeting) => meeting.autoEnabled).slice().sort(compareMeetings);
  const isUndone = (draftId: string): boolean => draftId === forceUndone || decisions[draftId] === "undone";
  const states = new Map<string, AutoState>();
  const transitions: StageTransition[] = [];
  let currentStage = baseStage;
  let ownerDraftId: string | null = null;
  for (const meeting of sorted) {
    if (isUndone(meeting.draftId)) {
      states.set(meeting.draftId, "undone");
      continue;
    }
    if (isClosedStage(meeting.stage)) continue;
    if (meeting.stage > currentStage) {
      if (ownerDraftId !== null) states.set(ownerDraftId, "superseded");
      transitions.push({
        fromStage: currentStage,
        toStage: meeting.stage,
        changedAt: meeting.occurredAt,
        actor: "auto",
        draftId: meeting.draftId,
        quote: meeting.quote,
        expiresAt: meeting.expiresAt,
      });
      currentStage = meeting.stage;
      ownerDraftId = meeting.draftId;
      states.set(meeting.draftId, "applied");
    } else if (meeting.stage === currentStage) {
      if (ownerDraftId !== null) {
        states.set(ownerDraftId, "superseded");
        ownerDraftId = meeting.draftId;
        states.set(meeting.draftId, "applied");
      } else {
        states.set(meeting.draftId, "superseded");
      }
    } else {
      states.set(meeting.draftId, "superseded");
    }
  }
  const latest = sorted.at(-1);
  for (const meeting of sorted) {
    if (states.has(meeting.draftId)) continue;
    states.set(meeting.draftId, latest?.draftId === meeting.draftId ? "pending" : "superseded");
  }
  if (latest !== undefined && isUndone(latest.draftId)) states.set(latest.draftId, "undone");
  return { currentStage, ownerDraftId, transitions, states };
}

function stagePending(scan: StageScan, meetings: readonly StageMeetingFact[]): string | null {
  const latest = meetings.filter((meeting) => meeting.autoEnabled).slice().sort(compareMeetings).at(-1);
  return latest !== undefined && scan.states.get(latest.draftId) === "pending" ? latest.draftId : null;
}

export function projectStage(facts: StageFacts): StageProjection {
  const sortedHuman = facts.humanChanges.slice().sort((left, right) => left.seq - right.seq);
  const latestHuman = sortedHuman.at(-1);
  const importedLocked = latestHuman === undefined && facts.baseStage !== STAGE_PROSPECT && facts.baseStage !== 0;
  const humanStage = latestHuman?.toStage ?? (importedLocked ? facts.baseStage : null);
  const allMeetings = facts.meetings.slice().sort(compareMeetings);
  if (humanStage === null) {
    const scan = scanStage(facts.baseStage, facts.meetings, facts.decisions, null);
    const pendingDraftId = stagePending(scan, facts.meetings);
    const previousStage =
      scan.ownerDraftId === null
        ? facts.baseStage
        : scanStage(facts.baseStage, facts.meetings, facts.decisions, scan.ownerDraftId).currentStage;
    return {
      currentStage: scan.currentStage,
      humanLocked: false,
      ownerDraftId: scan.ownerDraftId,
      previousStage,
      pendingDraftId,
      meetings: facts.meetings.map((meeting) => ({
        draftId: meeting.draftId,
        state: meeting.autoEnabled ? (scan.states.get(meeting.draftId) ?? "superseded") : "unspecified",
      })),
      transitions: scan.transitions,
    };
  }
  const sorted = allMeetings.filter((meeting) => meeting.autoEnabled);
  const latestOverall = sorted.at(-1);
  const firstHumanSeq = latestHuman === undefined ? 0 : sortedHuman[0]!.seq;
  const latestHumanSeq = latestHuman?.seq ?? 0;
  const preMeetings = sorted.filter((meeting) => meeting.factSeq < firstHumanSeq);
  const preScan = scanStage(facts.baseStage, preMeetings, facts.decisions, null);
  const states = new Map<string, AutoState>();
  for (const meeting of facts.meetings) {
    if (!meeting.autoEnabled) {
      states.set(meeting.draftId, "unspecified");
      continue;
    }
    if (facts.decisions[meeting.draftId] === "undone") {
      states.set(meeting.draftId, "undone");
      continue;
    }
    if (meeting.factSeq < firstHumanSeq) {
      if (preScan.states.get(meeting.draftId) === "applied" && meeting.stage !== humanStage) {
        states.set(meeting.draftId, "kept");
      } else {
        states.set(meeting.draftId, "superseded");
      }
      continue;
    }
    if (latestOverall?.draftId === meeting.draftId && meeting.factSeq > latestHumanSeq && meeting.stage !== humanStage) {
      states.set(meeting.draftId, "pending");
    } else {
      states.set(meeting.draftId, "superseded");
    }
  }
  const pendingDraftId =
    latestOverall !== undefined && states.get(latestOverall.draftId) === "pending" ? latestOverall.draftId : null;
  const transitions: StageTransition[] = [
    ...preScan.transitions,
    ...sortedHuman.map((change) => ({
      fromStage: change.fromStage,
      toStage: change.toStage,
      changedAt: change.changedAt,
      actor: "human" as const,
    })),
  ];
  const previousStage = sortedHuman.length >= 2 ? sortedHuman[sortedHuman.length - 2]!.toStage : facts.baseStage;
  return {
    currentStage: humanStage,
    humanLocked: true,
    ownerDraftId: null,
    previousStage,
    pendingDraftId,
    meetings: facts.meetings.map((meeting) => ({
      draftId: meeting.draftId,
      state: states.get(meeting.draftId) ?? "unspecified",
    })),
    transitions,
  };
}

/**
 * 票 #577：使用者有沒有親手動過「當下正由這一場生效，或正在問這一場」的階段。
 * 每次手改都回到改之前重放一次；沒變、被後一場取代的不算。
 */
export function humanActedOnStage(facts: StageFacts, draftId: string): boolean {
  const meeting = facts.meetings.find((item) => item.draftId === draftId);
  if (meeting === undefined) return false;
  return facts.humanChanges.some((change) => {
    if (change.seq < meeting.factSeq) return false;
    const before = projectStage({
      ...facts,
      humanChanges: facts.humanChanges.filter((item) => item.seq < change.seq),
      meetings: facts.meetings.filter((item) => item.factSeq < change.seq),
    });
    return before.ownerDraftId === draftId || (before.pendingDraftId === draftId && change.toStage === meeting.stage);
  });
}

// ---------------------------------------------------------------- 推進

export type ProgressDecision = "confirm" | "keep" | "reject" | "undone";
export type ProgressCandidateState = "pending" | "confirmed" | "rejected" | "kept";

export interface ProgressValue {
  readonly done: boolean;
  readonly note: string;
  readonly valueJson: string | null;
}

export interface ProgressHumanFact {
  readonly seq: number;
  readonly value: ProgressValue;
  readonly recordedAt: string | null;
  readonly source: "manual" | "confirm";
}

export interface ProgressMeetingFact {
  readonly draftId: string;
  readonly valueJson: string | null;
  readonly quote: string;
  readonly occurredAt: string;
  readonly expiresAt: string;
  readonly factSeq: number;
  readonly autoEnabled: boolean;
  /** 上線前（V38 以前）的舊候選：只保留待決或已決狀態，不自動補做。 */
  readonly legacy?: boolean;
}

export interface ProgressDecisionFact {
  readonly decision: ProgressDecision;
  readonly humanFactSeq?: number;
}

export interface ProgressFacts {
  readonly base: ProgressValue;
  readonly humans: readonly ProgressHumanFact[];
  readonly meetings: readonly ProgressMeetingFact[];
  readonly decisions: Readonly<Record<string, ProgressDecisionFact | undefined>>;
  /** 清單正本標明「一律先問」的項目：會議講到也不直接記，只留最新那場待確認。 */
  readonly confirmBeforeApply?: boolean;
}

export interface ProgressMeetingProjection {
  readonly draftId: string;
  readonly state: ProgressCandidateState;
  readonly autoState: AutoState;
}

export interface ProgressProjection {
  readonly current: ProgressValue;
  readonly ownerDraftId: string | null;
  readonly previous: ProgressValue;
  readonly pendingDraftId: string | null;
  readonly meetings: readonly ProgressMeetingProjection[];
}

export const emptyProgressValue: ProgressValue = { done: false, note: "", valueJson: null };

const progressValueOfMeeting = (meeting: ProgressMeetingFact): ProgressValue => ({
  done: meeting.valueJson === null,
  note: "",
  valueJson: meeting.valueJson,
});

const normalizedJson = (value: string): string => value.replace(/\s+/g, "");

export const sameProgressValue = (left: ProgressValue, right: ProgressValue): boolean => {
  if (left.done !== right.done || left.note !== right.note) return false;
  if (left.valueJson === right.valueJson) return true;
  if (left.valueJson === null || right.valueJson === null) return false;
  return normalizedJson(left.valueJson) === normalizedJson(right.valueJson);
};

const sameMeetingValue = (meeting: ProgressMeetingFact, value: ProgressValue): boolean =>
  sameProgressValue(progressValueOfMeeting(meeting), value);

const compareProgressMeetings = (
  left: { readonly occurredAt: string; readonly draftId: string },
  right: { readonly occurredAt: string; readonly draftId: string },
): number => left.occurredAt.localeCompare(right.occurredAt) || left.draftId.localeCompare(right.draftId);

export function projectProgress(facts: ProgressFacts): ProgressProjection {
  const humans = facts.humans.slice().sort((left, right) => left.seq - right.seq);
  const latestHuman = humans.at(-1);
  const allSorted = facts.meetings.slice().sort(compareProgressMeetings);
  const latestOverall = allSorted.at(-1);
  const states = new Map<string, ProgressMeetingProjection>();
  const decisionState = (draftId: string): ProgressMeetingProjection | null => {
    const decision = facts.decisions[draftId]?.decision;
    if (decision === "undone") return { draftId, state: "pending", autoState: "undone" };
    if (decision === "keep") return { draftId, state: "kept", autoState: "unspecified" };
    if (decision === "reject") return { draftId, state: "rejected", autoState: "unspecified" };
    if (decision === "confirm") return { draftId, state: "confirmed", autoState: "unspecified" };
    return null;
  };
  const pendingOf = (): string | null => {
    if (latestOverall === undefined) return null;
    const state = states.get(latestOverall.draftId);
    return state?.state === "pending" && state.autoState === "unspecified" ? latestOverall.draftId : null;
  };
  if (latestHuman !== undefined) {
    const current = latestHuman.value;
    const earliestHumanSeq = humans[0]!.seq;
    const latestHumanSeq = latestHuman.seq;
    const preMeetings = allSorted.filter(
      (meeting) => meeting.autoEnabled && meeting.legacy !== true && meeting.factSeq < earliestHumanSeq,
    );
    const preLatest = preMeetings.at(-1);
    for (const meeting of allSorted) {
      const decided = decisionState(meeting.draftId);
      if (decided !== null) {
        states.set(meeting.draftId, decided);
        continue;
      }
      if (!meeting.autoEnabled || meeting.legacy === true) {
        const pending =
          latestOverall?.draftId === meeting.draftId && !sameMeetingValue(meeting, current);
        states.set(meeting.draftId, {
          draftId: meeting.draftId,
          state: pending ? "pending" : "confirmed",
          autoState: pending ? "unspecified" : "superseded",
        });
        continue;
      }
      if (sameMeetingValue(meeting, current)) {
        states.set(meeting.draftId, { draftId: meeting.draftId, state: "pending", autoState: "unspecified" });
        continue;
      }
      if (meeting.factSeq < earliestHumanSeq) {
        const kept = facts.confirmBeforeApply !== true && preLatest?.draftId === meeting.draftId;
        states.set(meeting.draftId, {
          draftId: meeting.draftId,
          state: "confirmed",
          autoState: kept ? "kept" : "superseded",
        });
        continue;
      }
      if (latestOverall?.draftId === meeting.draftId && meeting.factSeq > latestHumanSeq) {
        states.set(meeting.draftId, { draftId: meeting.draftId, state: "pending", autoState: "unspecified" });
        continue;
      }
      states.set(meeting.draftId, { draftId: meeting.draftId, state: "confirmed", autoState: "superseded" });
    }
    const pendingDraftId =
      latestOverall !== undefined &&
      states.get(latestOverall.draftId)?.state === "pending" &&
      states.get(latestOverall.draftId)?.autoState === "unspecified" &&
      !sameMeetingValue(latestOverall, current)
        ? latestOverall.draftId
        : null;
    return {
      current,
      ownerDraftId: null,
      previous: humans.length >= 2 ? humans[humans.length - 2]!.value : facts.base,
      pendingDraftId,
      meetings: facts.meetings.map(
        (meeting) =>
          states.get(meeting.draftId) ?? {
            draftId: meeting.draftId,
            state: "confirmed" as const,
            autoState: "superseded" as const,
          },
      ),
    };
  }
  if (facts.confirmBeforeApply === true) {
    for (const meeting of allSorted) {
      const decided = decisionState(meeting.draftId);
      if (decided !== null) {
        states.set(meeting.draftId, decided);
        continue;
      }
      const isLatest = latestOverall?.draftId === meeting.draftId;
      states.set(meeting.draftId, {
        draftId: meeting.draftId,
        state: isLatest ? "pending" : "confirmed",
        autoState: isLatest ? "unspecified" : "superseded",
      });
    }
    return {
      current: facts.base,
      ownerDraftId: null,
      previous: facts.base,
      pendingDraftId: pendingOf(),
      meetings: facts.meetings.map(
        (meeting) =>
          states.get(meeting.draftId) ?? {
            draftId: meeting.draftId,
            state: "confirmed" as const,
            autoState: "superseded" as const,
          },
      ),
    };
  }
  const eligible = allSorted.filter(
    (meeting) =>
      meeting.autoEnabled &&
      meeting.legacy !== true &&
      facts.decisions[meeting.draftId] === undefined,
  );
  const owner = eligible.at(-1);
  const previousOwner = eligible.length >= 2 ? eligible[eligible.length - 2]! : undefined;
  const current = owner === undefined ? facts.base : progressValueOfMeeting(owner);
  const previous = previousOwner === undefined ? facts.base : progressValueOfMeeting(previousOwner);
  for (const meeting of allSorted) {
    const decided = decisionState(meeting.draftId);
    if (decided !== null) {
      states.set(meeting.draftId, decided);
      continue;
    }
    if (!meeting.autoEnabled || meeting.legacy === true) {
      const isLatest = latestOverall?.draftId === meeting.draftId;
      states.set(meeting.draftId, {
        draftId: meeting.draftId,
        state: isLatest ? "pending" : "confirmed",
        autoState: isLatest ? "unspecified" : "superseded",
      });
      continue;
    }
    if (owner?.draftId === meeting.draftId) {
      states.set(meeting.draftId, { draftId: meeting.draftId, state: "confirmed", autoState: "applied" });
    } else {
      states.set(meeting.draftId, { draftId: meeting.draftId, state: "confirmed", autoState: "superseded" });
    }
  }
  return {
    current,
    ownerDraftId: owner?.draftId ?? null,
    previous,
    pendingDraftId: pendingOf(),
    meetings: facts.meetings.map(
      (meeting) =>
        states.get(meeting.draftId) ?? {
          draftId: meeting.draftId,
          state: "confirmed" as const,
          autoState: "superseded" as const,
        },
    ),
  };
}

/** 票 #577：推進版的 `humanActedOnStage`；備註不影響「是不是同一個答案」。 */
export function humanActedOnProgress(facts: ProgressFacts, draftId: string): boolean {
  const meeting = facts.meetings.find((item) => item.draftId === draftId);
  if (meeting === undefined) return false;
  return facts.humans.some((human) => {
    if (human.seq < meeting.factSeq) return false;
    const before = projectProgress({
      ...facts,
      humans: facts.humans.filter((item) => item.seq < human.seq),
      meetings: facts.meetings.filter((item) => item.factSeq < human.seq),
    });
    return (
      before.ownerDraftId === draftId ||
      (before.pendingDraftId === draftId && sameMeetingValue(meeting, { ...human.value, note: "" }))
    );
  });
}

// ---------------------------------------------------------------- 預期成交日

export interface CloseEstimateFact {
  readonly draftId: string;
  readonly date: string;
  readonly quoteHash: string;
  readonly occurredAt: string;
  readonly seq: number;
  readonly createdAt: string;
  readonly closedDealId: string | null;
}

export interface CloseDismissFact {
  readonly quoteHash: string;
  /** 0＝從此不再提這句話；>0＝只壓掉序號比它晚的會議（復原舊會議後，上一場相同句子仍要回來）。 */
  readonly afterSeq: number;
}

export interface CloseFacts {
  readonly dealId: string;
  readonly humanDate: string | null;
  readonly humanPreviousDate: string | null;
  readonly setSeq: number;
  readonly closedAt: string | null;
  readonly estimates: readonly CloseEstimateFact[];
  readonly undoneDraftIds: readonly string[];
  readonly dismissed: readonly CloseDismissFact[];
}

export interface CloseSuggestionProjection {
  readonly draftId: string;
  readonly date: string;
}

export interface CloseProjection {
  readonly currentDate: string | null;
  readonly ownerDraftId: string | null;
  readonly previousDate: string | null;
  readonly suggestion: CloseSuggestionProjection | null;
  readonly visibleDraftId: string | null;
}

export function projectClose(facts: CloseFacts): CloseProjection {
  const undone = new Set(facts.undoneDraftIds);
  const visible = facts.estimates
    .filter((estimate) => {
      if (undone.has(estimate.draftId)) return false;
      if (estimate.seq <= facts.setSeq) return false;
      if (facts.closedAt !== null && estimate.createdAt > facts.closedAt) return false;
      if (estimate.closedDealId === facts.dealId) return false;
      const dismissed = facts.dismissed.some(
        (item) =>
          item.quoteHash === estimate.quoteHash &&
          (item.afterSeq === 0 || estimate.seq > item.afterSeq),
      );
      return !dismissed;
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
    const suggestion =
      facts.closedAt === null && latest !== undefined && latest.date !== facts.humanDate
        ? { draftId: latest.draftId, date: latest.date }
        : null;
    return {
      currentDate: facts.humanDate,
      ownerDraftId: null,
      previousDate: facts.humanPreviousDate,
      suggestion,
      visibleDraftId: latest?.draftId ?? null,
    };
  }
  return {
    currentDate: latest?.date ?? null,
    ownerDraftId: latest?.draftId ?? null,
    previousDate: second?.date ?? null,
    suggestion: null,
    visibleDraftId: latest?.draftId ?? null,
  };
}
