import fc from "fast-check";

import { differs, oracleProperty, pass, type Observation } from "@tanstack/oracles";

import { planCloseAutoApply } from "../src/dealAutoRules";

/** 票 #509 預期成交日自動記錄的純決策 law（階段與推進由 deal-auto-facts.oracle.test.ts 的事實投影守）。 */

function observed(trace: ReadonlyArray<Observation>, checkpoint: string): unknown {
  const hit = trace.find((entry) => entry.checkpoint === checkpoint);
  if (!hit) throw new Error(`缺少 ${checkpoint} 這一筆觀察`);
  return hit.value;
}

// ---------------------------------------------------------------- 預期成交日

const closeArb = fc.record({
  autoEnabled: fc.boolean(),
  estimateUndone: fc.boolean(),
  dealClosed: fc.boolean(),
  humanDateSet: fc.boolean(),
  currentMatchesEstimate: fc.boolean(),
  alreadyApplied: fc.boolean(),
});

type CloseInput = {
  readonly autoEnabled: boolean;
  readonly estimateUndone: boolean;
  readonly dealClosed: boolean;
  readonly humanDateSet: boolean;
  readonly currentMatchesEstimate: boolean;
  readonly alreadyApplied: boolean;
};

function closeReference(input: CloseInput): string {
  const apply =
    input.autoEnabled &&
    !input.estimateUndone &&
    !input.dealClosed &&
    !input.humanDateSet &&
    input.currentMatchesEstimate &&
    !input.alreadyApplied;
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
