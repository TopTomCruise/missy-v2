// 票 #509：預期成交日自動記錄的純決策；階段與推進改由 dealAutoFacts 的事實投影。

export type CloseAutoDecision = "apply" | "skip";

export function planCloseAutoApply(input: {
  readonly autoEnabled: boolean;
  readonly estimateUndone: boolean;
  readonly dealClosed: boolean;
  readonly humanDateSet: boolean;
  readonly currentMatchesEstimate: boolean;
  readonly alreadyApplied: boolean;
}): CloseAutoDecision {
  if (!input.autoEnabled) return "skip";
  if (input.estimateUndone) return "skip";
  if (input.dealClosed || input.humanDateSet) return "skip";
  if (!input.currentMatchesEstimate) return "skip";
  if (input.alreadyApplied) return "skip";
  return "apply";
}
