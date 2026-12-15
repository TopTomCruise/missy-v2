import fc from "fast-check";

import { differs, oracleProperty, pass, type Observation } from "@tanstack/oracles";

import {
  normalizeBrandDisplayName,
  resolveBrandAssignment,
  resolveModelBrandGuess,
  type BrandRef,
} from "../src/brands";

/**
 * `cloud/src/brands.ts` 的 oracle：品牌是跨會議認得同一個人的身分，一條錯就會把
 * 別的品牌的事實或草稿搬過來、或把兩個品牌合成一個。
 *
 * 這裡重寫一份語意（名稱規則、猜品牌只能挑清單裡的、新品牌不合併、改選只能選點名的那一個），
 * 刻意不 import 實作裡的常數或子函式：一旦有人放寬規則，參考模型就會和實作對不上。
 */

const MAX_DISPLAY_NAME = 40;
const CONTROL = /[\u0000-\u001f\u007f]/;

function observed(trace: ReadonlyArray<Observation>, checkpoint: string): unknown {
  const hit = trace.find((entry) => entry.checkpoint === checkpoint);
  if (!hit) throw new Error(`缺少 ${checkpoint} 這一筆觀察`);
  return hit.value;
}

type NameExpectation =
  | { readonly ok: true; readonly value: string }
  | { readonly ok: false; readonly problem: "empty" | "too_long" | "control_chars" };

function referenceName(raw: string): NameExpectation {
  const trimmed = raw.trim();
  if (trimmed.length === 0) return { ok: false, problem: "empty" };
  if (Array.from(trimmed).length > MAX_DISPLAY_NAME) return { ok: false, problem: "too_long" };
  if (CONTROL.test(trimmed)) return { ok: false, problem: "control_chars" };
  return { ok: true, value: trimmed };
}

const messyName = fc.oneof(
  fc.string(),
  fc.stringMatching(/^[^\p{Cc}]{1,60}$/u),
  fc.stringMatching(/^[\p{Script=Han}A-Za-z0-9（）()· ]{1,60}$/u),
  fc.stringMatching(/^[\p{Script=Han}]{35,45}$/u),
  fc.tuple(fc.string({ maxLength: 30 }), fc.constantFrom("\n", "\t", "\u0000", "\u007f")).map(([body, control]) => `${body}${control}`),
);

const NAME_STATEMENT =
  "For every 輸入，normalizeBrandDisplayName 只在「去頭尾空白後 1–40 個字元且不含控制字元」時回 ok，value 恰是去頭尾空白後的原文；其餘回空白、過長或控制字元三種原因之一。";
const NAME_AUTHORITY = "contract/proto/missy/v2/brand.proto `Brand.display_name` 與 cloud/AGENTS.md §1 邊界驗證：不合法的輸入整筆拒絕，不自己編、不截短。";
const NAME_LIMITS = "只檢查字元層規則與三段原因分類；不檢查不同語言的斷字，也不檢查重名（同名不自動合併）。";

oracleProperty<string, NameExpectation>({
  id: "brands.display-name-normalization",
  law: { statement: NAME_STATEMENT, authority: NAME_AUTHORITY, limits: NAME_LIMITS },
  histories: { arbitrary: messyName, runs: 80, fixedSeeds: [1, 7] },
  model(plan) {
    return referenceName(plan);
  },
  driver(plan, observe) {
    observe("result", normalizeBrandDisplayName(plan));
  },
  check(_plan, trace, expected) {
    return differs("result", NAME_STATEMENT, observed(trace, "result"), expected, "品牌名稱規則與契約不一致") ?? pass;
  },
});

interface GuessHistory {
  readonly brands: readonly BrandRef[];
  readonly brandId: string | null;
  readonly suggestedName: string | null;
  readonly fallback: string;
}

const brandIdArb = fc.stringMatching(/^brand_[A-Za-z0-9_-]{1,20}$/);
/** 未歸時的穩定鍵：不會和清單裡的品牌相同，否則「新品牌有沒有被併進去」就分不出來。 */
const FALLBACK = "brand_recording_stable_key";
/** 同名不合併是真的要求，所以「模型給的名字剛好等於既有品牌」一定要有案例。 */
const NAME_POOL = ["晴禾選品", "山霧設計", "五店擴點", "晴禾選品 "] as const;

const brandHistory = fc.record({
  brandId: brandIdArb,
  displayName: fc.oneof(messyName, fc.constantFrom(...NAME_POOL)),
});

/** 模型說新品牌、名字剛好和清單裡某一個一模一樣：不能回那個品牌的 id。 */
const sameNameHistory: fc.Arbitrary<GuessHistory> = fc
  .record({ name: fc.constantFrom(...NAME_POOL), brandId: brandIdArb, others: fc.array(brandHistory, { maxLength: 3 }) })
  .map(({ name, brandId, others }) => ({
    brands: [{ brandId, displayName: name }, ...others.filter((brand) => brand.brandId !== brandId)],
    brandId: null,
    suggestedName: name,
    fallback: FALLBACK,
  }));

const guessHistory: fc.Arbitrary<GuessHistory> = fc.oneof(
  sameNameHistory,
  fc.record({
    brands: fc
      .array(brandHistory, { maxLength: 4 })
      .map((brands) => brands.filter((brand) => brand.brandId !== FALLBACK)),
    brandId: fc.oneof(fc.constant(null), fc.constant(""), brandIdArb, fc.string()),
    suggestedName: fc.oneof(fc.constant(null), fc.constant(""), messyName, fc.constantFrom(...NAME_POOL)),
    fallback: fc.constant(FALLBACK),
  }),
);

type GuessExpectation = {
  readonly brandId: string;
  readonly status: "suggested" | "unassigned";
  readonly source: "model" | "none";
  readonly suggestedName: string | null;
};

function referenceGuess(plan: GuessHistory): GuessExpectation {
  if (plan.brandId !== null && plan.brandId.length > 0) {
    if (plan.brands.some((brand) => brand.brandId === plan.brandId)) {
      return { brandId: plan.brandId, status: "suggested", source: "model", suggestedName: null };
    }
    return { brandId: plan.fallback, status: "unassigned", source: "none", suggestedName: null };
  }
  if (plan.suggestedName !== null && plan.suggestedName.length > 0) {
    const name = referenceName(plan.suggestedName);
    if (name.ok) return { brandId: plan.fallback, status: "suggested", source: "model", suggestedName: name.value };
  }
  return { brandId: plan.fallback, status: "unassigned", source: "none", suggestedName: null };
}

const GUESS_STATEMENT =
  "For every 這個帳號的品牌清單、模型給的品牌 id 與名字建議，resolveModelBrandGuess 只會在 id 剛好是清單裡某個品牌時回傳它；id 不在清單時一律回未歸且用穩定鍵；只給名字時一律回「系統猜的新品牌」加穩定鍵與合法名字，永不回清單裡任何一個品牌 id（同名不合併）。";
const GUESS_AUTHORITY =
  "cloud/AGENTS.md §2（模型輸出是資料、不可信）與 brand.proto：別人的或不存在的 id 當成未歸、不寫入；同名不自動合併。";
const GUESS_LIMITS = "只檢查「只能挑清單裡的 id」與「新品牌不併進既有品牌」；不檢查模型挑得對不對（那是模型評測的事）。";

oracleProperty<GuessHistory, GuessExpectation>({
  id: "brands.model-guess-membership",
  law: { statement: GUESS_STATEMENT, authority: GUESS_AUTHORITY, limits: GUESS_LIMITS },
  histories: { arbitrary: guessHistory, runs: 80, fixedSeeds: [1, 7] },
  model(plan) {
    return referenceGuess(plan);
  },
  driver(plan, observe) {
    const guess = resolveModelBrandGuess({
      brands: plan.brands,
      brandId: plan.brandId,
      suggestedName: plan.suggestedName,
      fallbackBrandId: plan.fallback,
    });
    observe("guess", guess);
    // 新品牌永遠掛在穩定鍵上：不會因為名字剛好一樣就被併進既有品牌。
    observe("noMerge", guess.suggestedName === null ? true : guess.brandId === plan.fallback);
  },
  check(_plan, trace, expected) {
    return (
      differs("guess", GUESS_STATEMENT, observed(trace, "guess"), expected, "猜到的品牌不在候選清單裡或狀態不對") ??
      differs("noMerge", GUESS_STATEMENT, observed(trace, "noMerge"), true, "新品牌被併進既有品牌") ??
      pass
    );
  },
});

interface AssignmentHistory {
  readonly targetBrand: BrandRef | null;
  readonly selection:
    | { readonly target: "existing"; readonly brandId: string }
    | { readonly target: "new"; readonly displayName: string };
}

const assignmentHistory: fc.Arbitrary<AssignmentHistory> = fc.record({
  targetBrand: fc.oneof(fc.constant(null), fc.record({ brandId: brandIdArb, displayName: messyName })),
  selection: fc.oneof(
    fc.record({ target: fc.constant("existing" as const), brandId: brandIdArb }),
    fc.record({ target: fc.constant("new" as const), displayName: messyName }),
  ),
});

type AssignmentExpectation =
  | { readonly ok: true; readonly brandId: string | null; readonly displayName: string }
  | { readonly ok: false; readonly problem: string };

function referenceAssignment(plan: AssignmentHistory): AssignmentExpectation {
  if (plan.selection.target === "existing") {
    if (plan.targetBrand === null) return { ok: false, problem: "unknown_brand" };
    if (plan.targetBrand.brandId !== plan.selection.brandId) return { ok: false, problem: "unknown_brand" };
    return { ok: true, brandId: plan.targetBrand.brandId, displayName: plan.targetBrand.displayName };
  }
  const name = referenceName(plan.selection.displayName);
  if (!name.ok) return { ok: false, problem: name.problem };
  return { ok: true, brandId: null, displayName: name.value };
}

const ASSIGNMENT_STATEMENT =
  "For every 用 id 撈到的品牌（可能找不到）與改選請求，resolveBrandAssignment 成功時只可能是：改選到「id 等於請求 id」的那一個品牌，或新建品牌並回合法名稱；其餘一律回 unknown_brand 或三種名稱原因之一，永不回一個請求沒點名的品牌。";
const ASSIGNMENT_AUTHORITY = "brand.proto `AssignDraftBrand`（必須是這個帳號的品牌）與 contract/AGENTS.md §1 跨租戶邊界。";
const ASSIGNMENT_LIMITS = "只檢查決策與理由分類；不檢查交易原子性與版本鎖（那些走 HTTP 測試）。";

oracleProperty<AssignmentHistory, AssignmentExpectation>({
  id: "brands.assignment-safety",
  law: { statement: ASSIGNMENT_STATEMENT, authority: ASSIGNMENT_AUTHORITY, limits: ASSIGNMENT_LIMITS },
  histories: { arbitrary: assignmentHistory, runs: 80, fixedSeeds: [1, 7] },
  model(plan) {
    return referenceAssignment(plan);
  },
  driver(plan, observe) {
    const resolved = resolveBrandAssignment(plan.targetBrand, plan.selection);
    observe("result", resolved);
    observe(
      "brandGuard",
      resolved.ok ? resolved.brandId === null || resolved.brandId === plan.targetBrand?.brandId : true,
    );
  },
  check(_plan, trace, expected) {
    return (
      differs("result", ASSIGNMENT_STATEMENT, observed(trace, "result"), expected, "品牌改選決策與參考模型不一致") ??
      differs("brandGuard", ASSIGNMENT_STATEMENT, observed(trace, "brandGuard"), true, "改選回了一個沒有點名的品牌") ??
      pass
    );
  },
});
