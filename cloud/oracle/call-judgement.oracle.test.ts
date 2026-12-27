import fc from "fast-check";

import { differs, oracleProperty, pass, type Observation } from "@tanstack/oracles";

import {
  CALL_JUDGEMENT_BASIS_KEY,
  CALL_JUDGEMENT_VERDICT_KEY,
  decodeCallJudgement,
  type CallJudgementBasis,
} from "../src/callJudgement";

/**
 * 通話判斷全交模型（票 #483）的 oracle。
 *
 * 參考模型只照票的規則：模型直接選 business（轉逐字稿）或 skip（略過），程式不再用
 * 機率門檻合成；簡短依據只是附加欄位，缺了或壞了不影響分類；分類本身缺漏或壞掉時
 * 寧可保留整理（uncertain），永遠不會因此略過。
 */

function observed(trace: ReadonlyArray<Observation>, checkpoint: string): unknown {
  const hit = trace.find((entry) => entry.checkpoint === checkpoint);
  if (!hit) throw new Error(`缺少 ${checkpoint} 這一筆觀察`);
  return hit.value;
}

const PROBABILITY = fc.oneof(
  fc.double({ min: 0, max: 1, noNaN: true, noDefaultInfinity: true }),
  fc.constantFrom(0, 0.01, 0.2, 0.5, 0.8, 0.99, 1),
);
const VALID_BASES: readonly CallJudgementBasis[] = ["work", "daily_booking", "personal", "unclear"];

interface DirectPlan {
  readonly choice: "business" | "skip";
  readonly businessProbability: number;
  readonly skipProbability: number;
  readonly confidence: number;
  readonly basis: string | null;
}

const directPlan: fc.Arbitrary<DirectPlan> = fc.record({
  choice: fc.constantFrom("business" as const, "skip" as const),
  businessProbability: PROBABILITY,
  skipProbability: PROBABILITY,
  confidence: PROBABILITY,
  basis: fc.constantFrom(...VALID_BASES, "not-a-basis", null),
});

function directAnswers(plan: DirectPlan): unknown {
  return {
    [CALL_JUDGEMENT_VERDICT_KEY]: {
      type: "choice",
      choice: plan.choice,
      confidence: plan.confidence,
      probabilities: { business: plan.businessProbability, skip: plan.skipProbability },
    },
    ...(plan.basis === null ? {} : { [CALL_JUDGEMENT_BASIS_KEY]: { type: "choice", choice: plan.basis } }),
  };
}

const DIRECT_STATEMENT =
  "For every 模型回答 call_verdict 是合法 choice（business 或 skip）且任意 probabilities／confidence／basis 的輸入，decodeCallJudgement 的分類只照 choice：business→business、skip→personal；合法 basis 原樣回傳，缺漏或壞掉的 basis 回 null 但不改分類。";
const DIRECT_AUTHORITY =
  "票 #483：移除 4 題機率門檻合成公式，模型直接回傳業務整理／略過與簡短依據；程式不再用分數代模型判語意。";
const DIRECT_LIMITS =
  "只檢查模型回答的解碼與 choice 直判；不檢查上游 HTTP、音檔裁切或手機重試（cloud/test 與 Android 測試守）。";

oracleProperty<DirectPlan, { readonly outcome: "business" | "personal"; readonly basis: CallJudgementBasis | null }>({
  id: "call-judgement.model-choice-is-decision",
  law: { statement: DIRECT_STATEMENT, authority: DIRECT_AUTHORITY, limits: DIRECT_LIMITS },
  histories: { arbitrary: directPlan, runs: 120, fixedSeeds: [1, 7] },
  model(plan) {
    return {
      outcome: plan.choice === "business" ? "business" : "personal",
      basis: plan.basis !== null && (VALID_BASES as readonly string[]).includes(plan.basis)
        ? (plan.basis as CallJudgementBasis)
        : null,
    };
  },
  driver(plan, observe) {
    const decoded = decodeCallJudgement(directAnswers(plan));
    observe("outcome", decoded.outcome);
    observe("basis", decoded.basis);
  },
  check(_plan, trace, expected) {
    return (
      differs(
        "outcome",
        DIRECT_STATEMENT,
        observed(trace, "outcome"),
        expected.outcome,
        "模型 choice 沒有直接決定分類（可能又套了機率門檻）",
      ) ??
      differs(
        "basis",
        DIRECT_STATEMENT,
        observed(trace, "basis"),
        expected.basis,
        "簡短依據解碼與模型回答不一致",
      ) ??
      pass
    );
  },
});

interface MalformedPlan {
  readonly mode: "missing" | "not-object" | "wrong-type" | "missing-choice" | "unknown-choice" | "non-object";
  readonly choice: unknown;
  readonly raw: unknown;
}

const malformedPlan: fc.Arbitrary<MalformedPlan> = fc.record({
  mode: fc.constantFrom(
    "missing" as const,
    "not-object" as const,
    "wrong-type" as const,
    "missing-choice" as const,
    "unknown-choice" as const,
    "non-object" as const,
  ),
  choice: fc.constantFrom("personal", "uncertain", "BUSINESS", "", 1, null, {}, []),
  raw: fc.constantFrom(null, undefined, [], "answers", 42, true),
});

function malformedAnswers(plan: MalformedPlan): unknown {
  if (plan.mode === "non-object") return plan.raw;
  if (plan.mode === "missing") return { [CALL_JUDGEMENT_BASIS_KEY]: { type: "choice", choice: "work" } };
  if (plan.mode === "not-object") {
    return { [CALL_JUDGEMENT_VERDICT_KEY]: plan.raw, [CALL_JUDGEMENT_BASIS_KEY]: { type: "choice", choice: "work" } };
  }
  if (plan.mode === "wrong-type") {
    return { [CALL_JUDGEMENT_VERDICT_KEY]: { type: "noul", noul: 0.99 } };
  }
  if (plan.mode === "missing-choice") {
    return { [CALL_JUDGEMENT_VERDICT_KEY]: { type: "choice" } };
  }
  return { [CALL_JUDGEMENT_VERDICT_KEY]: { type: "choice", choice: plan.choice } };
}

const MALFORMED_STATEMENT =
  "For every 模型回答缺 call_verdict、不是物件、type 不是 choice、缺 choice 或 choice 不是 business／skip 的輸入，decodeCallJudgement 一律回 uncertain（永遠不會是 personal），寧可保留整理也不略過。";
const MALFORMED_AUTHORITY =
  "票 #483 與共同守則：模型給了怪格式只丟壞的那一欄、不丟整份；最怕的錯是業務通話被當成私人而略過。";
const MALFORMED_LIMITS =
  "只檢查分類欄位壞掉的形狀；額外未知欄位、網路錯誤與 HTTP 契約不在這條 law。";

oracleProperty<MalformedPlan, "uncertain">({
  id: "call-judgement.malformed-never-skip",
  law: { statement: MALFORMED_STATEMENT, authority: MALFORMED_AUTHORITY, limits: MALFORMED_LIMITS },
  histories: { arbitrary: malformedPlan, runs: 160, fixedSeeds: [1, 7] },
  model() {
    return "uncertain";
  },
  driver(plan, observe) {
    observe("outcome", decodeCallJudgement(malformedAnswers(plan)).outcome);
  },
  check(_plan, trace, expected) {
    return (
      differs(
        "outcome",
        MALFORMED_STATEMENT,
        observed(trace, "outcome"),
        expected,
        "分類缺漏或壞值沒有回 uncertain",
      ) ?? pass
    );
  },
});
