import fc from "fast-check";

import { differs, oracleProperty, pass, type Observation } from "@tanstack/oracles";

import { CALL_JUDGEMENT_QUESTION_KEYS, decideCallJudgement } from "../src/callJudgement";

/**
 * 通話判斷門檻（票 #239）的 oracle。
 *
 * 參考模型只照任務與評測報告的合成規則檢查兩條安全定律，不 import 實作的門檻順序：
 * 1. 業務機率不低於 0.20 時永遠不會是私人（最怕業務通話被略過）。
 * 2. 任何缺漏或壞值永遠不會是私人（也絕不會是業務，只能不確定）。
 */

function observed(trace: ReadonlyArray<Observation>, checkpoint: string): unknown {
  const hit = trace.find((entry) => entry.checkpoint === checkpoint);
  if (!hit) throw new Error(`缺少 ${checkpoint} 這一筆觀察`);
  return hit.value;
}

type Answers = Record<string, { type: "noul"; noul: number }>;

const PROBABILITY = fc.oneof(
  fc.double({ min: 0, max: 1, noNaN: true, noDefaultInfinity: true }),
  fc.constantFrom(0, 0.2, 0.5, 0.6, 0.7, 0.8, 1),
);

interface HighBusinessPlan {
  readonly pSub: number;
  readonly pBiz: number;
  readonly pPer: number;
  readonly pTel: number;
  readonly pVent: number;
}

const highBusinessPlan: fc.Arbitrary<HighBusinessPlan> = fc.record({
  pSub: PROBABILITY,
  pBiz: fc.oneof(
    fc.double({ min: 0.2, max: 1, noNaN: true, noDefaultInfinity: true }),
    fc.constantFrom(0.2, 0.5, 1),
  ),
  pPer: PROBABILITY,
  pTel: PROBABILITY,
  pVent: PROBABILITY,
});

function validAnswers(plan: HighBusinessPlan): Answers {
  return {
    has_substantive_dialogue: { type: "noul", noul: plan.pSub },
    mentions_own_business_work: { type: "noul", noul: plan.pBiz },
    is_purely_personal_life: { type: "noul", noul: plan.pPer },
    is_incoming_telemarketing: { type: "noul", noul: plan.pTel },
    is_friends_venting_only: { type: "noul", noul: plan.pVent },
  };
}

const HIGH_BIZ_STATEMENT =
  "For every 五題皆為合法 noul 機率且業務機率 p_biz ≥ 0.20 的答案，decideCallJudgement 永遠不會回 personal（只能是 business 或 uncertain）。";
const HIGH_BIZ_AUTHORITY =
  "票 #239 評測報告的安全不對稱門檻（analyze_results.py decide_decomposed：p_biz < 0.20 才可能 personal）與『最怕的錯是業務通話被當成私人而略過』。";
const HIGH_BIZ_LIMITS =
  "只檢查 p_biz ≥ 0.20 時的分類安全界線；不檢查 p_biz < 0.20 的私人召回率，也不檢查模型上游回應格式（另一條 law 與 cloud/test 守）。";

oracleProperty<HighBusinessPlan, { readonly notPersonal: true }>({
  id: "call-judgement.high-business-never-personal",
  law: { statement: HIGH_BIZ_STATEMENT, authority: HIGH_BIZ_AUTHORITY, limits: HIGH_BIZ_LIMITS },
  histories: { arbitrary: highBusinessPlan, runs: 120, fixedSeeds: [1, 7] },
  model() {
    return { notPersonal: true };
  },
  driver(plan, observe) {
    const outcome = decideCallJudgement(validAnswers(plan));
    observe("notPersonal", outcome !== "personal");
  },
  check(_plan, trace, expected) {
    return (
      differs(
        "notPersonal",
        HIGH_BIZ_STATEMENT,
        observed(trace, "notPersonal"),
        expected.notPersonal,
        "業務機率不低於 0.20 卻回了 personal",
      ) ?? pass
    );
  },
});

const BAD_VALUES: readonly unknown[] = [
  null,
  undefined,
  "0.5",
  true,
  -0.0001,
  1.0001,
  Number.NaN,
  Number.POSITIVE_INFINITY,
  Number.NEGATIVE_INFINITY,
  {},
  [],
];

interface MalformedPlan {
  readonly mode: "missing" | "bad-noul" | "wrong-type" | "non-object";
  readonly key: string;
  readonly bad: unknown;
}

const malformedPlan: fc.Arbitrary<MalformedPlan> = fc.record({
  mode: fc.constantFrom("missing" as const, "bad-noul" as const, "wrong-type" as const, "non-object" as const),
  key: fc.constantFrom(...CALL_JUDGEMENT_QUESTION_KEYS),
  bad: fc.constantFrom(...BAD_VALUES),
});

const VALID_BASE: Answers = {
  has_substantive_dialogue: { type: "noul", noul: 0.99 },
  mentions_own_business_work: { type: "noul", noul: 0.99 },
  is_purely_personal_life: { type: "noul", noul: 0.01 },
  is_incoming_telemarketing: { type: "noul", noul: 0.01 },
  is_friends_venting_only: { type: "noul", noul: 0.01 },
};

function malformedAnswers(plan: MalformedPlan): unknown {
  if (plan.mode === "non-object") return plan.bad;
  const answers: Record<string, unknown> = { ...VALID_BASE };
  if (plan.mode === "missing") {
    delete answers[plan.key];
    return answers;
  }
  if (plan.mode === "wrong-type") {
    answers[plan.key] = { type: "choice", noul: 0.99 };
    return answers;
  }
  answers[plan.key] = { type: "noul", noul: plan.bad };
  return answers;
}

const MALFORMED_STATEMENT =
  "For every 五題答案有缺任何一題、不是物件、type 不是 noul 或 noul 不是 0～1 有限數字的輸入，decideCallJudgement 一律回 uncertain（永遠不會是 personal）；寧可保留也不略過。";
const MALFORMED_AUTHORITY =
  "票 #239『五題缺任何一題、機率不是 0～1 的數字、格式不對：不確定』與『最怕的錯是業務通話被當成私人而略過』。";
const MALFORMED_LIMITS =
  "只檢查這一組明確的缺漏／壞值形狀；不檢查額外未知欄位、模型網路錯誤或 HTTP 契約（那些在 cloud/test/call-judgement.test.ts 與上游測試）。";

oracleProperty<MalformedPlan, "uncertain">({
  id: "call-judgement.malformed-never-personal",
  law: { statement: MALFORMED_STATEMENT, authority: MALFORMED_AUTHORITY, limits: MALFORMED_LIMITS },
  histories: { arbitrary: malformedPlan, runs: 160, fixedSeeds: [1, 7] },
  model() {
    return "uncertain";
  },
  driver(plan, observe) {
    observe("outcome", decideCallJudgement(malformedAnswers(plan)));
  },
  check(_plan, trace, expected) {
    return (
      differs(
        "outcome",
        MALFORMED_STATEMENT,
        observed(trace, "outcome"),
        expected,
        "缺題或壞值沒有回 uncertain",
      ) ?? pass
    );
  },
});
