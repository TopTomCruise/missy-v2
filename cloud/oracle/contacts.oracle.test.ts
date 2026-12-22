import fc from "fast-check";

import { differs, oracleProperty, pass, type Observation } from "@tanstack/oracles";

import {
  decideContactCreate,
  decideContactDelete,
  decideContactUpdate,
  normalizeContactInput,
  type ContactIdentity,
  type ContactWriteInput,
} from "../src/contacts";

/**
 * `cloud/src/contacts.ts` 的獨立參考模型：欄位白名單、正規化與活躍 Email 唯一。
 * 這裡刻意不 import 實作裡的常數或子函式：規則被放寬時，參考模型會和實作對不上。
 */

const MAX_NAME = 80;
const MAX_TITLE = 40;
const MAX_BRANDS = 50;
const CONTROL = /[\u0000-\u001f\u007f]/;
const EMAIL = /^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}$/;

function observed(trace: ReadonlyArray<Observation>, checkpoint: string): unknown {
  const hit = trace.find((entry) => entry.checkpoint === checkpoint);
  if (!hit) throw new Error(`缺少 ${checkpoint} 這一筆觀察`);
  return hit.value;
}

type NormalizeExpectation =
  | { readonly ok: true; readonly value: ContactWriteInput }
  | { readonly ok: false; readonly problem: string };

function referenceEmailValid(email: string): boolean {
  if (!EMAIL.test(email)) return false;
  const domain = email.slice(email.indexOf("@") + 1);
  return domain.length > 0 && !domain.startsWith(".") && !domain.endsWith(".") && !domain.includes("..");
}

function referenceNormalize(input: ContactWriteInput): NormalizeExpectation {
  const name = input.name.trim();
  if (Array.from(name).length > MAX_NAME) return { ok: false, problem: "name_too_long" };
  if (CONTROL.test(name)) return { ok: false, problem: "name_control_chars" };
  const title = input.title.trim();
  if (Array.from(title).length > MAX_TITLE) return { ok: false, problem: "title_too_long" };
  if (CONTROL.test(title)) return { ok: false, problem: "title_control_chars" };
  const email = input.email.trim().toLowerCase();
  if (email.length > 0 && !referenceEmailValid(email)) return { ok: false, problem: "email_invalid" };
  if (name.length === 0 && email.length === 0) return { ok: false, problem: "name_or_email_required" };
  if (input.brandIds.length > MAX_BRANDS) return { ok: false, problem: "brand_count" };
  const brandIds = Array.from(new Set(input.brandIds.map((id) => id.trim()).filter((id) => id.length > 0))).sort();
  if (brandIds.length === 0 || brandIds.length > MAX_BRANDS) return { ok: false, problem: "brand_count" };
  return { ok: true, value: { brandIds, name, email, title } };
}

const messyText = fc.oneof(
  fc.string(),
  fc.stringMatching(/^[^\p{Cc}]{1,90}$/u),
  fc.stringMatching(/^[\p{Script=Han}A-Za-z0-9（）()·  ]{1,90}$/u),
  fc.stringMatching(/^[\p{Script=Han}]{35,85}$/u),
  fc.tuple(fc.string({ maxLength: 30 }), fc.constantFrom("\n", "\t", "\u0000", "\u007f")).map(([body, control]) => `${body}${control}`),
);

const messyEmail = fc.oneof(
  fc.constantFrom("", "  ", "YuFen@Example.com", "a@b.co", "bad@", "a@b", "a@example..com", "a@.example.com", "a@example.com."),
  fc.tuple(fc.stringMatching(/^[A-Za-z0-9._%+-]{1,12}$/), fc.stringMatching(/^[A-Za-z0-9-]{1,10}\.[A-Za-z]{2,6}$/)).map(
    ([local, domain]) => `${local}@${domain}`,
  ),
);

const brandIdsArb = fc.array(fc.oneof(fc.string({ maxLength: 12 }), fc.constantFrom("brand_a", " brand_b ", "", "  ", "brand_a")), {
  maxLength: 55,
});

const inputArb: fc.Arbitrary<ContactWriteInput> = fc.record({
  brandIds: brandIdsArb,
  name: messyText,
  email: messyEmail,
  title: messyText,
});

const NORMALIZE_STATEMENT =
  "For every 輸入，normalizeContactInput 只在 name 去頭尾空白後 ≤80 字且無控制字元、title 去頭尾空白後 ≤40 字且無控制字元、email 去頭尾空白小寫後合法或為空、name 或 email 至少一欄非空、brand_ids 去空白去重排序後 1–50 個時回 ok；value 恰為正規化後四欄，其餘回對應問題。" +
  " 上雲門檻仍是 name 或 email 非空，title 單獨有值不算。";
const NORMALIZE_AUTHORITY = "contact.proto `Contact`／`CreateContact` 與 2026-12-22 Tom 核准決定（職稱上雲、其餘本機欄位不上雲）。";
const NORMALIZE_LIMITS = "只檢查欄位正規化與問題分類；不檢查品牌是否存在（那要走 WorkspaceDO 的帳號邊界）。";

oracleProperty<ContactWriteInput, NormalizeExpectation>({
  id: "contacts.input-normalization",
  law: { statement: NORMALIZE_STATEMENT, authority: NORMALIZE_AUTHORITY, limits: NORMALIZE_LIMITS },
  histories: { arbitrary: inputArb, runs: 120, fixedSeeds: [1, 7] },
  model(plan) {
    return referenceNormalize(plan);
  },
  driver(plan, observe) {
    observe("result", normalizeContactInput(plan));
  },
  check(_plan, trace, expected) {
    return differs("result", NORMALIZE_STATEMENT, observed(trace, "result"), expected, "聯絡人欄位正規化與契約不一致") ?? pass;
  },
});

interface CreateDecisionPlan {
  readonly normalized: ContactWriteInput;
  readonly owner: ContactIdentity | null;
}

const createPlanArb: fc.Arbitrary<CreateDecisionPlan> = fc.record({
  normalized: fc.record({
    brandIds: fc.array(fc.string({ maxLength: 12 }), { minLength: 1, maxLength: 50 }),
    name: fc.oneof(fc.constant(""), fc.stringMatching(/^[\p{Script=Han}A-Za-z ]{1,20}$/u)),
    email: fc.oneof(fc.constant(""), fc.constantFrom("a@example.com", "B@Example.com", "b@example.com")),
    title: fc.oneof(fc.constant(""), fc.stringMatching(/^[\p{Script=Han}A-Za-z ]{1,20}$/u)),
  }),
  owner: fc.oneof(
    fc.constant(null),
    fc.record({
      contactId: fc.stringMatching(/^contact_[A-Za-z0-9_-]{1,20}$/),
      revision: fc.integer({ min: 1, max: 99 }),
    }),
  ),
});

type CreateDecisionExpectation =
  | { readonly kind: "create" }
  | { readonly kind: "duplicate_email"; readonly existing: ContactIdentity };

function referenceDecision(plan: CreateDecisionPlan): CreateDecisionExpectation {
  if (plan.normalized.email.length === 0 || plan.owner === null) return { kind: "create" };
  return { kind: "duplicate_email", existing: plan.owner };
}

const DECISION_STATEMENT =
  "For every 正規化後輸入與同帳號活躍 Email 主人，decideContactCreate 只在 email 非空且已有活躍主人時回 duplicate_email（主人 identity 原樣不變），否則回 create；沒有 Email 的聯絡人永不因 Email 撞到別人。";
const DECISION_AUTHORITY = "Andrj 2026-12-22 核准：Email 維持同帳號活躍唯一；同名或皆無 Email 不自動合併。";
const DECISION_LIMITS = "只檢查建立決策；交易原子性、唯一索引與 HTTP 狀態由 contact.test.ts 驗。";

oracleProperty<CreateDecisionPlan, CreateDecisionExpectation>({
  id: "contacts.create-unique-email",
  law: { statement: DECISION_STATEMENT, authority: DECISION_AUTHORITY, limits: DECISION_LIMITS },
  histories: { arbitrary: createPlanArb, runs: 120, fixedSeeds: [1, 7] },
  model(plan) {
    return referenceDecision(plan);
  },
  driver(plan, observe) {
    const decision = decideContactCreate({ normalized: plan.normalized, activeEmailOwner: plan.owner });
    observe("decision", decision);
    observe(
      "ownerPreserved",
      decision.kind === "duplicate_email" && plan.owner !== null
        ? decision.existing.contactId === plan.owner.contactId && decision.existing.revision === plan.owner.revision
        : true,
    );
  },
  check(_plan, trace, expected) {
    return (
      differs("decision", DECISION_STATEMENT, observed(trace, "decision"), expected, "建立決策與參考模型不一致") ??
      differs("ownerPreserved", DECISION_STATEMENT, observed(trace, "ownerPreserved"), true, "衝突回報的既有聯絡人身分被改寫") ??
      pass
    );
  },
});

/**
 * 版本衝突與冪等（票 #292）：兩支手機拿各自看過的版本，對同一位聯絡人亂序修改、刪除、重送。
 * 參考模型只記「版本、是否刪除、最後寫入者」，不引用實作的任何常數。
 */
type ContactCommand =
  | { readonly op: "edit"; readonly name: string; readonly seen: number; readonly emailTaken: boolean }
  | { readonly op: "delete"; readonly seen: number }
  | { readonly op: "resend" };

interface ContactWorld {
  readonly revision: number;
  readonly deleted: boolean;
  readonly name: string;
}

const commandArb: fc.Arbitrary<ContactCommand> = fc.oneof(
  { weight: 4, arbitrary: fc.record({ op: fc.constant("edit" as const), name: fc.constantFrom("甲", "乙", "丙"), seen: fc.integer({ min: 1, max: 5 }), emailTaken: fc.boolean() }) },
  { weight: 2, arbitrary: fc.record({ op: fc.constant("delete" as const), seen: fc.integer({ min: 1, max: 5 }) }) },
  { weight: 2, arbitrary: fc.record({ op: fc.constant("resend" as const) }) },
);

function referenceWorld(commands: readonly ContactCommand[]): ContactWorld[] {
  let world: ContactWorld = { revision: 1, deleted: false, name: "原名" };
  let last: ContactCommand | null = null;
  return commands.map((command) => {
    // 重送＝同一個指令、同一個看過的版本再來一次（回應遺失、回執遺失時的最壞情況）。
    const effective = command.op === "resend" ? last : command;
    if (effective !== null && effective.op !== "resend") {
      last = effective;
      const fresh = !world.deleted && effective.seen === world.revision;
      if (fresh && effective.op === "delete") world = { ...world, deleted: true, revision: world.revision + 1 };
      if (fresh && effective.op === "edit" && !effective.emailTaken) {
        world = { ...world, name: effective.name, revision: world.revision + 1 };
      }
    }
    return world;
  });
}

const LOCK_STATEMENT =
  "For every 修改／刪除／重送序列：只有看過版本等於目前版本的指令會讓版本加一；同一指令重送不會生效第二次；刪除之後任何修改都不讓它復活；Email 被別人用著的修改整筆不套用。";
const LOCK_AUTHORITY = "票 #292 與 #284 設計第 3 節：樂觀 revision 鎖、軟刪除不復活、重送只生效一次。";
const LOCK_LIMITS = "只驗決策函式串起來的狀態；同一 client_mutation_id 原樣重放回執與交易原子性由 contact.test.ts 驗。";

oracleProperty<readonly ContactCommand[], ContactWorld[]>({
  id: "contacts.version-lock-and-tombstone",
  law: { statement: LOCK_STATEMENT, authority: LOCK_AUTHORITY, limits: LOCK_LIMITS },
  histories: { arbitrary: fc.array(commandArb, { minLength: 1, maxLength: 12 }), runs: 200, fixedSeeds: [1, 7] },
  model(plan) {
    return referenceWorld(plan);
  },
  driver(plan, observe) {
    const contactId = "contact_self";
    let world: ContactWorld = { revision: 1, deleted: false, name: "原名" };
    let last: ContactCommand | null = null;
    const worlds = plan.map((command) => {
      const effective = command.op === "resend" ? last : command;
      if (effective === null || effective.op === "resend") return world;
      last = effective;
      const current = { contactId, revision: world.revision, state: world.deleted ? (2 as const) : (1 as const) };
      if (effective.op === "delete") {
        const decision = decideContactDelete({ current, baseRevision: BigInt(effective.seen) });
        if (decision.kind === "delete") world = { ...world, deleted: true, revision: decision.revision };
        return world;
      }
      const decision = decideContactUpdate({
        current,
        baseRevision: BigInt(effective.seen),
        normalized: { brandIds: ["brand_a"], name: effective.name, email: "x@example.com", title: "" },
        activeEmailOwner: effective.emailTaken ? { contactId: "contact_other", revision: 9 } : { contactId, revision: world.revision },
      });
      if (decision.kind === "update") world = { ...world, name: effective.name, revision: decision.revision };
      return world;
    });
    observe("worlds", worlds);
  },
  check(_plan, trace, expected) {
    return differs("worlds", LOCK_STATEMENT, observed(trace, "worlds"), expected, "版本鎖或軟刪除與參考模型不一致") ?? pass;
  },
});
