import fc from "fast-check";

import { differs, oracleProperty, pass, type Observation } from "@tanstack/oracles";

import { normalizeDealShortName, resolveAssignment, resolveModelGuess, type DealRef } from "../src/deals";

/**
 * `cloud/src/deals.ts` 的 oracle：歸案是核心業務轉移，一條錯就會把別人的案子或別的品牌的事實搬走。
 *
 * 這裡重新寫一份語意（短名稱規則、猜案只能從候選裡挑、歸案只能歸到同品牌的案子），
 * 刻意不 import 實作裡的常數或子函式：一旦有人放寬規則，參考模型就會和實作對不上。
 */

const MAX_SHORT_NAME = 24;
const CONTROL = /[\u0000-\u001f\u007f]/;

function observed(trace: ReadonlyArray<Observation>, checkpoint: string): unknown {
  const hit = trace.find((entry) => entry.checkpoint === checkpoint);
  if (!hit) throw new Error(`缺少 ${checkpoint} 這一筆觀察`);
  return hit.value;
}

type ShortNameExpectation =
  | { readonly ok: true; readonly value: string }
  | { readonly ok: false; readonly problem: "empty" | "too_long" | "control_chars" };

function referenceShortName(raw: string): ShortNameExpectation {
  const trimmed = raw.trim();
  if (trimmed.length === 0) return { ok: false, problem: "empty" };
  if (Array.from(trimmed).length > MAX_SHORT_NAME) return { ok: false, problem: "too_long" };
  if (CONTROL.test(trimmed)) return { ok: false, problem: "control_chars" };
  return { ok: true, value: trimmed };
}

const messyName = fc.oneof(
  fc.string(),
  fc.stringMatching(/^[^\p{Cc}]{1,40}$/u),
  fc.stringMatching(/^[\p{Script=Han}A-Za-z0-9（）()· ]{1,40}$/u),
  fc.stringMatching(/^[\p{Script=Han}]{20,30}$/u),
  fc.tuple(fc.string({ maxLength: 30 }), fc.constantFrom("\n", "\t", "\u0000", "\u007f")).map(([body, control]) => `${body}${control}`),
);

const SHORT_NAME_STATEMENT =
  "For every 輸入，normalizeDealShortName 只在「去頭尾空白後 1–24 個字元且不含控制字元」時回 ok，value 恰是去頭尾空白後的原文；其餘回空字串、過長或控制字元三種原因之一。";
const SHORT_NAME_AUTHORITY =
  "contract/proto/missy/v2/deal.proto `Deal.short_name`（業務認得的那個名字，建立時自取或採建議）與 cloud/AGENTS.md §1 邊界驗證：不合法的輸入整筆拒絕，不自己編、不截短。";
const SHORT_NAME_LIMITS =
  "只檢查字元層規則與三段原因分類；不檢查 UI 長度、寬度或不同語言的斷字，也不檢查重名。";

oracleProperty<string, ShortNameExpectation>({
  id: "deals.short-name-normalization",
  law: {
    statement: SHORT_NAME_STATEMENT,
    authority: SHORT_NAME_AUTHORITY,
    limits: SHORT_NAME_LIMITS,
  },
  histories: {
    arbitrary: messyName,
    runs: 80,
    fixedSeeds: [1, 7],
  },
  model(plan) {
    return referenceShortName(plan);
  },
  driver(plan, observe) {
    observe("result", normalizeDealShortName(plan));
  },
  check(_plan, trace, expected) {
    return differs("result", SHORT_NAME_STATEMENT, observed(trace, "result"), expected, "短名稱規則與契約不一致") ?? pass;
  },
});

interface GuessHistory {
  readonly deals: readonly DealRef[];
  readonly guess: string | null;
}

const dealIdArb = fc.stringMatching(/^deal_[A-Za-z0-9_-]{1,20}$/);
const brandArb = fc.constantFrom("brand_qinghe", "brand_other", "brand_山霧");

const guessHistory: fc.Arbitrary<GuessHistory> = fc.record({
  deals: fc.array(fc.record({ dealId: dealIdArb, brandId: brandArb }), { maxLength: 5 }),
  guess: fc.oneof(fc.constant(null), fc.constant(""), dealIdArb, fc.string()),
});

const GUESS_STATEMENT =
  "For every 品牌現有案子清單與模型給的字串，resolveModelGuess 只在該字串剛好是清單裡某一個 deal_id 時回傳它，其餘一律 null；猜錯不會回一個清單外的 id。";
const GUESS_AUTHORITY =
  "cloud/AGENTS.md §2（模型輸出是資料、不可信）與 deal.proto 的 `DraftAssignmentStatus`：猜不出來就停在未歸案，不硬猜。";
const GUESS_LIMITS =
  "只檢查「只能挑清單裡的 id」這條邊界；不檢查模型挑得對不對（那是模型評測的事），也不檢查清單本身是不是這個品牌的（呼叫端只會傳這個品牌的）。";

oracleProperty<GuessHistory, string | null>({
  id: "deals.model-guess-membership",
  law: {
    statement: GUESS_STATEMENT,
    authority: GUESS_AUTHORITY,
    limits: GUESS_LIMITS,
  },
  histories: {
    arbitrary: guessHistory,
    runs: 80,
    fixedSeeds: [1, 7],
  },
  model(plan) {
    return plan.guess !== null && plan.deals.some((deal) => deal.dealId === plan.guess) ? plan.guess : null;
  },
  driver(plan, observe) {
    observe("guess", resolveModelGuess(plan.deals, plan.guess));
  },
  check(_plan, trace, expected) {
    return differs("guess", GUESS_STATEMENT, observed(trace, "guess"), expected, "猜到的案子不在候選清單裡") ?? pass;
  },
});

interface AssignmentHistory {
  readonly draftBrand: string;
  readonly targetDeal: DealRef | null;
  readonly request:
    | { readonly target: "existing"; readonly dealId: string }
    | { readonly target: "new"; readonly brandId: string; readonly shortName: string };
}

const assignmentHistory: fc.Arbitrary<AssignmentHistory> = fc.record({
  draftBrand: brandArb,
  targetDeal: fc.oneof(fc.constant(null), fc.record({ dealId: dealIdArb, brandId: brandArb })),
  request: fc.oneof(
    fc.record({ target: fc.constant("existing" as const), dealId: dealIdArb }),
    fc.record({ target: fc.constant("new" as const), brandId: brandArb, shortName: messyName }),
  ),
});

type AssignmentExpectation =
  | { readonly ok: true; readonly dealId: string | null; readonly shortName: string }
  | { readonly ok: false; readonly problem: string };

function referenceAssignment(plan: AssignmentHistory): AssignmentExpectation {
  if (plan.request.target === "existing") {
    if (plan.targetDeal === null) return { ok: false, problem: "unknown_deal" };
    if (plan.targetDeal.brandId !== plan.draftBrand) return { ok: false, problem: "other_brand" };
    if (plan.targetDeal.dealId !== plan.request.dealId) return { ok: false, problem: "unknown_deal" };
    return { ok: true, dealId: plan.targetDeal.dealId, shortName: "" };
  }
  if (plan.request.brandId !== plan.draftBrand) return { ok: false, problem: "new_deal_brand_mismatch" };
  const name = referenceShortName(plan.request.shortName);
  if (!name.ok) return { ok: false, problem: name.problem };
  return { ok: true, dealId: null, shortName: name.value };
}

const ASSIGNMENT_STATEMENT =
  "For every 草稿品牌、用 id 撈到的目標案子（可能找不到）與歸案請求，resolveAssignment 成功時只可能是：改選到「brand 等於草稿品牌且 id 等於請求 id」的那一案，或開新案並回合法短名稱；其餘一律回四種拒絕原因之一，永不回一個品牌不符的案子。";
const ASSIGNMENT_AUTHORITY =
  "deal.proto `AssignDraft`（雲端不判斷語意，只驗這個案子屬於這個帳號與這個品牌）與 contract/AGENTS.md §1 跨租戶邊界。";
const ASSIGNMENT_LIMITS =
  "只檢查決策與理由分類；不檢查交易原子性、版本鎖（那些走 HTTP 測試）與資料庫寫入失敗。";

oracleProperty<AssignmentHistory, AssignmentExpectation>({
  id: "deals.assignment-safety",
  law: {
    statement: ASSIGNMENT_STATEMENT,
    authority: ASSIGNMENT_AUTHORITY,
    limits: ASSIGNMENT_LIMITS,
  },
  histories: {
    arbitrary: assignmentHistory,
    runs: 80,
    fixedSeeds: [1, 7],
  },
  model(plan) {
    return referenceAssignment(plan);
  },
  driver(plan, observe) {
    const resolved = resolveAssignment(plan.draftBrand, plan.targetDeal, plan.request);
    observe("result", resolved);
    // 不論成功或拒絕，成功回傳的案子都必須是「同品牌、而且就是被點名的那一案」。
    observe(
      "brandGuard",
      resolved.ok
        ? resolved.dealId === null
          ? true
          : plan.targetDeal !== null && plan.targetDeal.dealId === resolved.dealId && plan.targetDeal.brandId === plan.draftBrand
        : true,
    );
  },
  check(_plan, trace, expected) {
    return (
      differs("result", ASSIGNMENT_STATEMENT, observed(trace, "result"), expected, "歸案決策與參考模型不一致") ??
      differs("brandGuard", ASSIGNMENT_STATEMENT, observed(trace, "brandGuard"), true, "歸案回了一個不屬於這個品牌的案子") ??
      pass
    );
  },
});
