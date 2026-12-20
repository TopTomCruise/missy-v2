import fc from "fast-check";

import { differs, oracleProperty, pass, type Observation } from "@tanstack/oracles";

import {
  planInboundEmails,
  type EmailDealInfo,
  type ParsedEmail,
  type SenderKey,
  type SenderRule,
} from "../src/email";

/**
 * `cloud/src/email.ts` 讀信決策的 oracle（票 #220）：獨立參考模型重算候選與去重，
 * 不 import 實作裡的常數或子函式。兩條隨機順序規律：未確認前案子不變、重送與重讀不增加筆數。
 * 拿掉 planInboundEmails 的候選判斷或去重，下面兩條都會紅（紅燈紀錄見 PR）。
 */

function observed(trace: ReadonlyArray<Observation>, checkpoint: string): unknown {
  const hit = trace.find((entry) => entry.checkpoint === checkpoint);
  if (!hit) throw new Error(`缺少 ${checkpoint} 這一筆觀察`);
  return hit.value;
}

const PUBLIC_DOMAINS = new Set(["gmail.com", "yahoo.com", "hinet.net"]);

function referenceSender(email: string): { readonly kind: "domain" | "mailbox"; readonly key: string } {
  const domain = email.slice(email.indexOf("@") + 1);
  return PUBLIC_DOMAINS.has(domain) ? { kind: "mailbox", key: email } : { kind: "domain", key: domain };
}

const SENDER_POOL = [
  "alice@qinghe.example",
  "bob@qinghe.example",
  "carol@acme.example",
  "dave@hinet.net",
  "erin@gmail.com",
  "frank@yahoo.com",
] as const;

const senderOfEmail = (email: string) => ({
  email,
  ...referenceSender(email),
  domain: email.slice(email.indexOf("@") + 1),
});

const ruleArb: fc.Arbitrary<SenderRule> = fc
  .tuple(fc.constantFrom("brand_a", "brand_b"), fc.constantFrom(...SENDER_POOL.map(senderOfEmail)))
  .map(([brandId, sender]) => ({ brandId, kind: sender.kind, key: sender.key }));

const dealArb: fc.Arbitrary<DealState> = fc
  .tuple(fc.constantFrom("brand_a", "brand_b"), fc.integer({ min: 1, max: 2 }), fc.constantFrom("北區", "南區"))
  .map(([brandId, index, region]) => ({
    dealId: `deal_${brandId}_${index}`,
    brandId,
    shortName: `${region}${index}`,
    brandDisplayName: brandId,
    facts: [`${brandId} 舊事實`],
    todos: [`${brandId} 舊待辦`],
  }));

interface DealState extends EmailDealInfo {
  readonly facts: readonly string[];
  readonly todos: readonly string[];
}

interface ReadPlan {
  readonly rules: readonly SenderRule[];
  readonly deals: readonly DealState[];
  readonly batches: readonly (readonly ParsedEmail[])[];
}

const parsedEmailArb = fc
  .tuple(fc.integer({ min: 1, max: 20 }), fc.constantFrom("第一封", "第二封", "第三封"))
  .map(([index, body]): ParsedEmail => {
    const id = `m${index}`;
    // 同一個 Gmail 識別碼永遠代表同一封信（同一個寄件人），才不會出現真實 Gmail 不會有的換寄件人。
    const sender = senderOfEmail(SENDER_POOL[index % SENDER_POOL.length] ?? SENDER_POOL[0]);
    return {
      gmailMessageId: id,
      threadId: id,
      fromEmail: sender.email,
      fromName: "",
      subject: "主旨",
      receivedAtMs: 1796968800000,
      excerpt: body,
      sender: { ...sender } satisfies SenderKey,
    };
  });

const batchArb = fc.array(parsedEmailArb, { minLength: 0, maxLength: 4 });
const readPlanArb: fc.Arbitrary<ReadPlan> = fc.record({
  rules: fc.uniqueArray(ruleArb, { maxLength: 5, selector: (rule) => `${rule.brandId}:${rule.kind}:${rule.key}` }),
  deals: fc.uniqueArray(dealArb, { maxLength: 4, selector: (deal) => deal.dealId }),
  batches: fc.array(batchArb, { minLength: 1, maxLength: 4 }),
});

interface PlannedRow {
  readonly messageId: string;
  readonly status: "assigned" | "pending";
  readonly dealId: string | null;
  readonly candidateIds: readonly string[];
}

function expectedPlans(plan: ReadPlan): PlannedRow[][] {
  const seen = new Set<string>();
  return plan.batches.map((batch) => {
    const rows: PlannedRow[] = [];
    for (const email of batch) {
      if (seen.has(email.gmailMessageId)) continue;
      seen.add(email.gmailMessageId);
      const sender = referenceSender(email.fromEmail);
      const brands = new Set(
        plan.rules.filter((rule) => rule.kind === sender.kind && rule.key === sender.key).map((rule) => rule.brandId),
      );
      const candidates = plan.deals.filter((deal) => brands.has(deal.brandId));
      const first = candidates[0];
      if (first === undefined) continue;
      if (candidates.length === 1) {
        rows.push({ messageId: email.gmailMessageId, status: "assigned", dealId: first.dealId, candidateIds: [] });
      } else {
        rows.push({
          messageId: email.gmailMessageId,
          status: "pending",
          dealId: null,
          candidateIds: candidates.map((deal) => deal.dealId),
        });
      }
    }
    return rows;
  });
}

function shapeOf(plans: ReturnType<typeof planInboundEmails>): PlannedRow[] {
  return plans.map((plan) => ({
    messageId: plan.email.gmailMessageId,
    status: plan.target.status,
    dealId: plan.target.status === "assigned" ? plan.target.dealId : null,
    candidateIds: plan.target.status === "pending" ? plan.target.candidates.map((deal) => deal.dealId) : [],
  }));
}

const READ_STATEMENT =
  "For every 品牌權限規則、案子與隨機順序讀到的信，未確認前任何案子的事實與待辦逐位元不變；同一寄件人只對到一個案子時才直接歸入，對到多個品牌或案子只產生待歸案候選，陌生寄件人不保存。";
const READ_AUTHORITY =
  "票 #220：同網域對到多個品牌或案子只回候選，確認前不動任何案子；同品牌只有一個案子時可直接歸入；陌生人信不保存。";
const READ_LIMITS =
  "只驗讀信決策與輸入案子不被改動；HTTP 交易的資料庫不變量由 cloud/test/email.test.ts 守（#220-4）。";

oracleProperty<ReadPlan, { readonly batches: PlannedRow[][]; readonly dealsUnchanged: true }>({
  id: "email.unconfirmed-read-never-changes-deals",
  law: { statement: READ_STATEMENT, authority: READ_AUTHORITY, limits: READ_LIMITS },
  histories: { arbitrary: readPlanArb, runs: 60, fixedSeeds: [1, 7] },
  model(plan) {
    return { batches: expectedPlans(plan), dealsUnchanged: true };
  },
  driver(plan, observe) {
    const initialDeals = JSON.stringify(plan.deals);
    let existingMessageIds: string[] = [];
    const batches: PlannedRow[][] = [];
    for (const batch of plan.batches) {
      const before = JSON.stringify(plan.deals);
      const planned = planInboundEmails({
        rules: plan.rules,
        deals: plan.deals,
        existingMessageIds,
        parsed: batch,
      });
      observe("sameDealsInput", JSON.stringify(plan.deals) === before);
      existingMessageIds = [...existingMessageIds, ...planned.map((item) => item.email.gmailMessageId)];
      batches.push(shapeOf(planned));
    }
    observe("batches", batches);
    observe("dealsUnchanged", JSON.stringify(plan.deals) === initialDeals);
  },
  check(_plan, trace, expected) {
    return (
      differs("batches", READ_STATEMENT, observed(trace, "batches"), expected.batches, "候選或直接歸入決策與參考模型不一致") ??
      differs("sameDealsInput", READ_STATEMENT, observed(trace, "sameDealsInput"), true, "讀信決策改動了輸入的案子") ??
      differs("dealsUnchanged", READ_STATEMENT, observed(trace, "dealsUnchanged"), expected.dealsUnchanged, "未確認前案子內容被改動") ??
      pass
    );
  },
});

const REPEAT_STATEMENT =
  "For every 隨機讀信批次順序，同一封 Gmail 識別碼只會被計畫一次；同一批重讀、整段歷史重送或兩台手機同時送同一批，新增筆數都是 0，總筆數恰等於不重複且對得到案子的信件數。";
const REPEAT_AUTHORITY =
  "票 #220：同一封信讀兩次、兩台手機同時讀只有一筆；確認重送回同一張回執；重送與重讀不增加筆數。";
const REPEAT_LIMITS =
  "只驗 planInboundEmails 的去重與筆數；確認回執重放由 cloud/test/email.test.ts #220-5 走 HTTP／DO 驗。";

interface RepeatExpectation {
  readonly firstPass: number;
  readonly secondPass: number;
  readonly sameBatchTwice: number;
  readonly expectedTotal: number;
}

function expectedTotalRows(plan: ReadPlan): number {
  const seen = new Set<string>();
  let total = 0;
  for (const batch of plan.batches) {
    for (const email of batch) {
      if (seen.has(email.gmailMessageId)) continue;
      seen.add(email.gmailMessageId);
      const sender = referenceSender(email.fromEmail);
      const brands = new Set(
        plan.rules.filter((rule) => rule.kind === sender.kind && rule.key === sender.key).map((rule) => rule.brandId),
      );
      if (plan.deals.some((deal) => brands.has(deal.brandId))) total += 1;
    }
  }
  return total;
}

oracleProperty<ReadPlan, RepeatExpectation>({
  id: "email.reread-and-resubmit-does-not-add-rows",
  law: { statement: REPEAT_STATEMENT, authority: REPEAT_AUTHORITY, limits: REPEAT_LIMITS },
  histories: { arbitrary: readPlanArb, runs: 60, fixedSeeds: [1, 7] },
  model(plan) {
    return { firstPass: expectedTotalRows(plan), secondPass: 0, sameBatchTwice: 0, expectedTotal: expectedTotalRows(plan) };
  },
  driver(plan, observe) {
    let existingMessageIds: string[] = [];
    let firstPass = 0;
    for (const batch of plan.batches) {
      const first = planInboundEmails({ rules: plan.rules, deals: plan.deals, existingMessageIds, parsed: batch });
      firstPass += first.length;
      existingMessageIds = [...existingMessageIds, ...first.map((item) => item.email.gmailMessageId)];
    }
    let secondPass = 0;
    for (const batch of plan.batches) {
      const again = planInboundEmails({ rules: plan.rules, deals: plan.deals, existingMessageIds, parsed: batch });
      secondPass += again.length;
    }
    const sameBatchTwice = plan.batches.reduce((sum, batch) => {
      const once = planInboundEmails({ rules: plan.rules, deals: plan.deals, existingMessageIds, parsed: batch });
      const ids = [...existingMessageIds, ...once.map((item) => item.email.gmailMessageId)];
      const twice = planInboundEmails({ rules: plan.rules, deals: plan.deals, existingMessageIds: ids, parsed: batch });
      return sum + twice.length;
    }, 0);
    observe("firstPass", firstPass);
    observe("secondPass", secondPass);
    observe("sameBatchTwice", sameBatchTwice);
    observe("totalRows", existingMessageIds.length);
  },
  check(_plan, trace, expected) {
    return (
      differs("firstPass", REPEAT_STATEMENT, observed(trace, "firstPass"), expected.firstPass, "首次讀取筆數與不重複信件數不一致") ??
      differs("secondPass", REPEAT_STATEMENT, observed(trace, "secondPass"), expected.secondPass, "重讀整段歷史又新增了筆數") ??
      differs("sameBatchTwice", REPEAT_STATEMENT, observed(trace, "sameBatchTwice"), expected.sameBatchTwice, "同一批連續送兩次多增加了筆數") ??
      differs("totalRows", REPEAT_STATEMENT, observed(trace, "totalRows"), expected.expectedTotal, "總筆數超過不重複的信件數") ??
      pass
    );
  },
});
