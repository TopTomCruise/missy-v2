import fc from "fast-check";

import { differs, oracleProperty, pass, type Observation } from "@tanstack/oracles";

import {
  materializeDealUpdatePlan,
  validateDealUpdateText,
  type DealUpdateDealContext,
  type DealUpdatePlan,
} from "../src/dealUpdateProtocol";

/**
 * `cloud/src/dealUpdateProtocol.ts` 的 oracle：模型的輸出是不可信資料。
 * 參考模型只照契約註解重寫一次「原句要在輸入裡、目標要在這一案、不能自標確認層級」，
 * 不 import 實作的檢查順序或常數。拿掉任何一道檢查，這裡就會和實作對不上。
 */

function observed(trace: ReadonlyArray<Observation>, checkpoint: string): unknown {
  const hit = trace.find((entry) => entry.checkpoint === checkpoint);
  if (!hit) throw new Error(`缺少 ${checkpoint} 這一筆觀察`);
  return hit.value;
}

const REF_MAX_INPUT = 4000;
const REF_MAX_QUOTE = 60;
const REF_MAX_TEXT = 120;

function normalizeQuote(text: string): string {
  return Array.from(text)
    .map((character) => {
      if (/\s/u.test(character)) return " ";
      const normalized = character.normalize("NFKC");
      if (normalized === "。") return ".";
      if (normalized === "、") return ",";
      return normalized;
    })
    .join("")
    .replace(/ +/g, " ")
    .trim();
}

function clipText(text: string): string {
  const characters = Array.from(text);
  return characters.length > REF_MAX_TEXT ? `${characters.slice(0, REF_MAX_TEXT).join("")}…` : text;
}

type BoundaryExpectation =
  | { readonly ok: true; readonly text: string }
  | { readonly ok: false; readonly reason: "blank" | "too_long" };

function referenceValidate(raw: string): BoundaryExpectation {
  if (raw.trim().length === 0) return { ok: false, reason: "blank" };
  if (Array.from(raw).length > REF_MAX_INPUT) return { ok: false, reason: "too_long" };
  return { ok: true, text: raw };
}

const textArb = fc.oneof(
  fc.string({ maxLength: 20 }),
  fc.stringMatching(/^[\u4e00-\u9fffA-Za-z0-9，。 #]{1,30}$/),
  fc.constant("字".repeat(REF_MAX_INPUT + 1)),
  fc.constant("字".repeat(REF_MAX_INPUT)),
  fc.constant("   \n\t"),
);

const BOUNDARY_STATEMENT =
  "For every 輸入字串，validateDealUpdateText 只在去頭尾空白後非空且字元數不超過 4000 時回 ok，並原樣回傳輸入（不截斷）；空白回 blank、超過 4000 回 too_long。";
const BOUNDARY_AUTHORITY =
  "票 #222「輸入空白或超過 4,000 字：拒絕並說清楚，不截斷」與 contract/proto/missy/v2/deal_update.proto CreateDealUpdateRequest.text。";
const BOUNDARY_LIMITS =
  "只檢查空白與字元數邊界（以 Unicode code point 計）；不檢查控制字元、語言或內容是否和案情有關。";

oracleProperty<string, BoundaryExpectation>({
  id: "deal-update.input-boundary",
  law: { statement: BOUNDARY_STATEMENT, authority: BOUNDARY_AUTHORITY, limits: BOUNDARY_LIMITS },
  histories: { arbitrary: textArb, runs: 40, fixedSeeds: [1, 7] },
  model(raw) {
    return referenceValidate(raw);
  },
  driver(raw, observe) {
    observe("result", validateDealUpdateText(raw));
  },
  check(_plan, trace, expected) {
    return differs("result", BOUNDARY_STATEMENT, observed(trace, "result"), expected, "輸入邊界與參考模型不一致") ?? pass;
  },
});

const CONTEXT: DealUpdateDealContext = {
  dealId: "deal_oracle",
  shortName: "測試案",
  facts: [
    { factId: "bfact_a", text: "目前三店", state: "customer_hope", revision: 2 },
    { factId: "bfact_b", text: "預算已核", state: "confirmed", revision: 5 },
  ],
  todos: [{ todoId: "todo_a", text: "約下週三", state: "1", revision: 3 }],
  pendings: [{ pendingId: "pending_a", question: "誰負責簽核？" }],
};

const INPUT = "三店改五店，本季先暫緩。";

interface ItemPlan {
  readonly kind: string;
  readonly text: string;
  readonly quote: string;
  readonly targetId: string;
  readonly dueDate: string;
  readonly humanState: boolean;
}

const itemPlanArb: fc.Arbitrary<ItemPlan> = fc.record({
  kind: fc.constantFrom("add_fact", "replace_fact", "close_todo", "add_todo", "answer_pending", "update_todo", "delete_all"),
  text: fc.constantFrom("五店擴點", "本季先暫緩", "", "長".repeat(61), "長".repeat(130)),

  quote: fc.constantFrom("三店改五店", "本季先暫緩", "客戶說打八折", ""),
  targetId: fc.constantFrom("bfact_a", "bfact_b", "bfact_other", "todo_a", "todo_other", "pending_a", "pending_other", ""),
  dueDate: fc.constantFrom("2026-12-30", "一月初", ""),
  humanState: fc.boolean(),
});

interface ModelExpectation {
  readonly plan: DealUpdatePlan | null;
  readonly count: number;
}

const SAFETY_STATEMENT =
  "For every 輸入、案子快照與模型 items，materializeDealUpdatePlan 回傳的每一項都只有六種合法 kind：quote 去掉頭尾空白後非空且正規化（連續空白與換行壓成一格、全形／半形標點相同）後真的出現在輸入裡（最多留 60 字），add_fact／replace_fact／add_todo／update_todo 的 text 與 answer_pending 的 answer 非空、超過 120 字截成 120 字加「…」（不丟整項），update_todo 的 text 與 dueDate 至少一個跟原本不同且各自合法（同一欄位壞只丟該欄，兩欄都沒改才丟整項），replace_fact／close_todo／update_todo 的目標必須在這一案快照裡且 baseRevision 等於快照版本，answer_pending 的 pendingId 必須在這一案未回答待查清單裡，帶任何已確認／state／confirmed 欄位的項目一律丟掉；items 不是陣列才回 null。";
const SAFETY_AUTHORITY =
  "票 #222「原句不在輸入裡、目標不屬於這一案、格式壞：只丟那一項」「模型不能把案情寫成已確認」、票 #275 add_todo、票 #279 原句寬容比對與文字上限 120 字、票 #285 update_todo、票 #286 answer_pending，與 cloud/AGENTS.md §2 不可信輸入隔離。";
const SAFETY_LIMITS =
  "只檢查解析出的建議與丟棄規則；不檢查模型建議內容好不好、不檢查資料庫或 HTTP 寫入（那些在 cloud/test/deal-update.test.ts）。";

oracleProperty<readonly ItemPlan[], ModelExpectation>({
  id: "deal-update.model-item-safety",
  law: { statement: SAFETY_STATEMENT, authority: SAFETY_AUTHORITY, limits: SAFETY_LIMITS },
  histories: { arbitrary: fc.array(itemPlanArb, { maxLength: 6 }), runs: 60, fixedSeeds: [1, 7] },
  model(items) {
    const expected: DealUpdatePlan["items"][number][] = [];
    const normalizedInput = normalizeQuote(INPUT);
    for (const item of items) {
      if (item.humanState) continue;
      const quote = item.quote.trim();
      const normalized = normalizeQuote(quote);
      if (normalized.length === 0 || !normalizedInput.includes(normalized)) continue;
      const shortQuote = Array.from(quote).slice(0, REF_MAX_QUOTE).join("");
      if (item.kind === "add_fact") {
        const text = item.text.trim();
        if (text.length > 0) expected.push({ kind: "add_fact", text: clipText(text), quote: shortQuote });
      } else if (item.kind === "add_todo") {
        const text = item.text.trim();
        if (text.length > 0) expected.push({ kind: "add_todo", text: clipText(text), quote: shortQuote });
      } else if (item.kind === "replace_fact") {
        const text = item.text.trim();
        const fact = CONTEXT.facts.find((entry) => entry.factId === item.targetId);
        if (text.length > 0 && fact !== undefined) {
          expected.push({
            kind: "replace_fact",
            factId: fact.factId,
            text: clipText(text),
            quote: shortQuote,
            baseRevision: fact.revision,
          });
        }
      } else if (item.kind === "close_todo") {
        const todo = CONTEXT.todos.find((entry) => entry.todoId === item.targetId);
        if (todo !== undefined) expected.push({ kind: "close_todo", todoId: todo.todoId, quote: shortQuote, baseRevision: todo.revision });
      } else if (item.kind === "update_todo") {
        const todo = CONTEXT.todos.find((entry) => entry.todoId === item.targetId);
        if (todo === undefined || todo.state === "DONE" || todo.state === "DISMISSED") continue;
        const textValue = item.text.trim();
        const clipped = clipText(textValue);
        const nextText = clipped.length > 0 && clipped !== todo.text ? clipped : undefined;
        const nextDue = item.dueDate === "2026-12-30" ? "2026-12-30" : undefined;
        if (nextText === undefined && nextDue === undefined) continue;
        expected.push({
          kind: "update_todo",
          todoId: todo.todoId,
          ...(nextText === undefined ? {} : { text: nextText }),
          ...(nextDue === undefined ? {} : { dueDate: nextDue }),
          quote: shortQuote,
          baseRevision: todo.revision,
        });
      } else if (item.kind === "answer_pending") {
        const answer = item.text.trim();
        const pending = CONTEXT.pendings.find((entry) => entry.pendingId === item.targetId);
        if (answer.length > 0 && pending !== undefined) {
          expected.push({ kind: "answer_pending", pendingId: pending.pendingId, answer: clipText(answer), quote: shortQuote });
        }
      }
    }
    return { plan: { items: expected }, count: expected.length };
  },
  driver(items, observe) {
    const raw = {
      items: items.map((item) => ({
        kind: item.kind,
        ...(item.kind === "answer_pending" ? { answer: item.text } : { text: item.text }),
        quote: item.quote,
        ...(item.kind === "close_todo"
          ? { todoId: item.targetId }
          : item.kind === "update_todo"
            ? { todoId: item.targetId, dueDate: item.dueDate }
            : item.kind === "answer_pending"
              ? { pendingId: item.targetId }
              : { factId: item.targetId }),
        ...(item.humanState ? { state: "confirmed" } : {}),
      })),
    };
    const plan = materializeDealUpdatePlan(raw, INPUT, CONTEXT);
    observe("plan", plan);
    observe("count", plan?.items.length ?? -1);
  },
  check(_plan, trace, expected) {
    return (
      differs("plan", SAFETY_STATEMENT, observed(trace, "plan"), expected.plan, "解析結果和參考模型不一致") ?? pass
    );
  },
});
