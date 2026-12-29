// 票 #509：會後直接記推進、階段、預期成交日的純決策；SQL 包裝與 oracle 共用同一份。
// 使用者親手填過的不覆蓋；成交／流失先問；兩場會議先後到以較新的為準；復原過的不再做回去。

export type ProgressAutoDecision = "apply" | "skip_same" | "skip_conflict" | "skip_older";

export function planProgressAutoApply(input: {
  readonly autoEnabled: boolean;
  readonly alreadySame: boolean;
  readonly existingCompleted: boolean;
  readonly ownerAuto: boolean;
  readonly ownerOccurredAt: string | null;
  readonly candidateOccurredAt: string;
}): ProgressAutoDecision {
  if (!input.autoEnabled) return "skip_conflict";
  if (input.alreadySame) return "skip_same";
  if (!input.existingCompleted) return "apply";
  if (!input.ownerAuto) return "skip_conflict";
  if (input.candidateOccurredAt <= (input.ownerOccurredAt ?? "")) return "skip_older";
  return "apply";
}

export type StageAutoDecision = "apply" | "pending" | "superseded" | "skip";

export function planStageAutoApply(input: {
  readonly autoEnabled: boolean;
  readonly currentStage: number;
  readonly targetStage: number;
  readonly stageHuman: boolean;
  readonly closedCurrent: boolean;
  readonly closedTarget: boolean;
  readonly newerApplied: boolean;
}): StageAutoDecision {
  if (!input.autoEnabled) return "skip";
  if (input.currentStage === input.targetStage) return "superseded";
  if (input.newerApplied) return "superseded";
  if (input.closedTarget) return "pending";
  if (input.closedCurrent || input.stageHuman) return "pending";
  if (input.targetStage <= input.currentStage) return "superseded";
  return "apply";
}

export type CloseAutoDecision = "apply" | "skip";

export function planCloseAutoApply(input: {
  readonly autoEnabled: boolean;
  readonly estimateUndone: boolean;
  readonly dealClosed: boolean;
  readonly humanDateSet: boolean;
  readonly currentMatchesEstimate: boolean;
  readonly alreadyAppliedAtRevision: boolean;
}): CloseAutoDecision {
  if (!input.autoEnabled) return "skip";
  if (input.estimateUndone) return "skip";
  if (input.dealClosed || input.humanDateSet) return "skip";
  if (!input.currentMatchesEstimate) return "skip";
  if (input.alreadyAppliedAtRevision) return "skip";
  return "apply";
}
