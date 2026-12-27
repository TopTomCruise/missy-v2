import fc from "fast-check";
import { describe, expect, it } from "vitest";

import { createFakeProviders } from "../src/providers/index";
import type { TodoReplyRequest } from "../src/providers/llm";
import {
  call,
  createDraft,
  letterOfChannel,
  makeApp,
  pendingByKey,
  quotaUsage,
  resetGlobalUsage,
  tokenFor,
  uniqueWorkspace,
  type DraftJson,
  type ReceiptJson,
} from "./support";

const RECORDING = "rec_qinghe_20261211";

/**
 * 純記憶體參考模型：只根據 `contract/` 的語義重寫一次狀態機，
 * 不 import `src/` 任何一行。隨機操作序列同時打在模型與雲端上，
 * 每一步比對「契約看得見的狀態」，雲端若偷改語義就會在這裡紅。
 */
type ReceiptStatus = "RECEIPT_STATUS_APPLIED" | "RECEIPT_STATUS_CONFLICT";

interface ModelSuggestion {
  base: number;
  proposed: string;
  state: "PENDING" | "ACCEPTED" | "KEPT_ORIGINAL";
}

class ReferenceModel {
  letterRevision = 1;
  subject: string;
  subjectOwner: "FIELD_OWNER_AGENT" | "FIELD_OWNER_HUMAN" = "FIELD_OWNER_AGENT";
  pendingRevision = 1;
  pendingStatus = "PENDING_STATUS_OPEN";
  todoRevision = 1;
  todoState = "TODO_STATE_SUGGESTED";
  suggestion: ModelSuggestion | null = null;
  private operations = 0;

  constructor(subject: string) {
    this.subject = subject;
  }

  nextMutationId(kind: string): string {
    this.operations += 1;
    return `cm_oracle_${kind}_${this.operations}`;
  }

  /** 版本鎖：只有 base 等於現行版本才套用。 */
  editSubject(base: number, text: string): { status: ReceiptStatus; revision: number } {
    if (base !== this.letterRevision) return { status: "RECEIPT_STATUS_CONFLICT", revision: this.letterRevision };
    this.letterRevision += 1;
    this.subject = text;
    this.subjectOwner = "FIELD_OWNER_HUMAN";
    return { status: "RECEIPT_STATUS_APPLIED", revision: this.letterRevision };
  }

  answerPending(base: number, kind: "text" | "not_discussed" | "never_ask_again"): { status: ReceiptStatus; revision: number } {
    if (base !== this.pendingRevision) return { status: "RECEIPT_STATUS_CONFLICT", revision: this.pendingRevision };
    this.pendingRevision += 1;
    this.pendingStatus =
      kind === "text"
        ? "PENDING_STATUS_ANSWERED"
        : kind === "not_discussed"
          ? "PENDING_STATUS_NOT_DISCUSSED"
          : "PENDING_STATUS_NEVER_ASK_AGAIN";
    return { status: "RECEIPT_STATUS_APPLIED", revision: this.pendingRevision };
  }

  todoAction(base: number, action: "add" | "snooze" | "remove"): { status: ReceiptStatus; revision: number } {
    if (base !== this.todoRevision) return { status: "RECEIPT_STATUS_CONFLICT", revision: this.todoRevision };
    this.todoRevision += 1;
    this.todoState =
      action === "add"
        ? "TODO_STATE_ADDED"
        : action === "remove"
          ? "TODO_STATE_DISMISSED"
          : this.todoState === "TODO_STATE_ADDED"
            ? "TODO_STATE_ADDED"
            : "TODO_STATE_SNOOZED";
    return { status: "RECEIPT_STATUS_APPLIED", revision: this.todoRevision };
  }

  /** AI 只能在當前版本上產生建議，永遠不動信稿。 */
  rewrite(proposed: string): void {
    this.suggestion = { base: this.letterRevision, proposed, state: "PENDING" };
  }

  decide(base: number, kind: "accept" | "keep"): { status: ReceiptStatus; revision: number } {
    const suggestion = this.suggestion;
    if (!suggestion || suggestion.state !== "PENDING" || base !== suggestion.base) {
      return { status: "RECEIPT_STATUS_CONFLICT", revision: this.letterRevision };
    }
    if (kind === "keep") {
      suggestion.state = "KEPT_ORIGINAL";
      return { status: "RECEIPT_STATUS_APPLIED", revision: this.letterRevision };
    }
    if (this.letterRevision !== suggestion.base) {
      return { status: "RECEIPT_STATUS_CONFLICT", revision: this.letterRevision };
    }
    suggestion.state = "ACCEPTED";
    this.letterRevision += 1;
    this.subject = suggestion.proposed;
    this.subjectOwner = "FIELD_OWNER_HUMAN";
    return { status: "RECEIPT_STATUS_APPLIED", revision: this.letterRevision };
  }

  projection(): string {
    return JSON.stringify({
      letterRevision: this.letterRevision,
      subject: this.subject,
      subjectOwner: this.subjectOwner,
      pendingRevision: this.pendingRevision,
      pendingStatus: this.pendingStatus,
      todoRevision: this.todoRevision,
      todoState: this.todoState,
    });
  }
}

interface Op {
  readonly kind: "edit" | "answer_text" | "answer_not_discussed" | "answer_never" | "todo_add" | "todo_snooze" | "todo_remove" | "rewrite" | "accept" | "keep";
  readonly offset: -1 | 0 | 0 | 0 | 1;
}

const opArb: fc.Arbitrary<Op> = fc.record({
  kind: fc.constantFrom<Op["kind"]>(
    "edit",
    "answer_text",
    "answer_not_discussed",
    "answer_never",
    "todo_add",
    "todo_snooze",
    "todo_remove",
    "rewrite",
    "accept",
    "keep",
  ),
  offset: fc.constantFrom(-1, 0, 0, 0, 1),
});

interface CloudProjection {
  letterRevision: number;
  subject: string;
  subjectOwner: string;
  pendingRevision: number;
  pendingStatus: string;
  todoRevision: number;
  todoState: string;
}

async function cloudProjection(
  app: ReturnType<typeof makeApp>,
  token: string,
  draftId: string,
  letterId: string,
  pendingId: string,
): Promise<CloudProjection> {
  const result = await call<DraftJson>(app, "GET", `/v1/drafts/${draftId}`, { token });
  expect(result.status).toBe(200);
  const letter = letterOfChannel(result.body, "EMAIL");
  expect(letter.letterId).toBe(letterId);
  const pending = pendingByKey(result.body, "budget_owner");
  expect(pending.pendingId).toBe(pendingId);
  const todo = result.body.todos[0];
  if (!todo) throw new Error("草稿沒有待辦");
  return {
    letterRevision: Number(letter.revision),
    subject: letter.subject,
    subjectOwner: (letter.ownership ?? []).find((entry) => entry.field === "LETTER_FIELD_SUBJECT")?.owner ?? "FIELD_OWNER_AGENT",
    pendingRevision: Number(pending.revision),
    pendingStatus: pending.status,
    todoRevision: Number(todo.revision),
    todoState: todo.state,
  };
}

describe("Property oracle：隨機操作序列", () => {
  // 這條隨機序列自己就要 20 秒上下；整套測試一起跑時會跟其他檔案搶 CPU，
  // 原本 60 秒的預設上限在慢機器上會誤紅。放寬上限，不減序列（少跑就不算守到）。
  it("模型與雲端在冪等、版本衝突、人改優先上完全一致", { timeout: 180_000 }, async () => {
    await fc.assert(
      fc.asyncProperty(fc.array(opArb, { minLength: 2, maxLength: 7 }), async (ops) => {
        const workspace = uniqueWorkspace("ws_oracle");
        const otherWorkspace = uniqueWorkspace("ws_other");
        const token = await tokenFor(workspace);
        const app = makeApp();
        const draft = await createDraft(app, token, RECORDING);
        const letter = letterOfChannel(draft, "EMAIL");
        const pending = pendingByKey(draft, "budget_owner");
        const todo = draft.todos[0];
        if (!todo) throw new Error("草稿沒有待辦");

        const model = new ReferenceModel(letter.subject);
        const replayBodies: { path: string; body: Record<string, unknown>; receipt: ReceiptJson }[] = [];
        let lastSuggestionId: string | null = null;

        for (const [index, op] of ops.entries()) {
          const text = `主旨-${index}-${op.kind}`;
          if (op.kind === "edit") {
            const base = Math.max(0, model.letterRevision + op.offset);
            const body = {
              mutation: { workspace_id: workspace, client_mutation_id: model.nextMutationId("edit"), entity_id: letter.letterId, base_revision: String(base) },
              field: "LETTER_FIELD_SUBJECT",
              text,
            };
            const receipt = await call<ReceiptJson>(app, "POST", `/v1/letters/${letter.letterId}/edits`, { token, json: body });
            const expected = model.editSubject(base, text);
            expect(receipt.body.status, JSON.stringify({ op, body })).toBe(expected.status);
            expect(Number(receipt.body.revision)).toBe(expected.revision);
            replayBodies.push({ path: `/v1/letters/${letter.letterId}/edits`, body, receipt: receipt.body });
          } else if (op.kind.startsWith("answer")) {
            const base = Math.max(0, model.pendingRevision + op.offset);
            const kind =
              op.kind === "answer_text"
                ? "PENDING_ANSWER_KIND_TEXT"
                : op.kind === "answer_not_discussed"
                  ? "PENDING_ANSWER_KIND_NOT_DISCUSSED"
                  : "PENDING_ANSWER_KIND_NEVER_ASK_AGAIN";
            const body = {
              mutation: { workspace_id: workspace, client_mutation_id: model.nextMutationId("answer"), entity_id: pending.pendingId, base_revision: String(base) },
              pending_id: pending.pendingId,
              kind,
              ...(op.kind === "answer_text" ? { text: `補的答案 ${index}` } : {}),
            };
            const receipt = await call<ReceiptJson>(app, "POST", `/v1/pending/${pending.pendingId}/answers`, { token, json: body });
            const expected = model.answerPending(
              base,
              op.kind === "answer_text" ? "text" : op.kind === "answer_not_discussed" ? "not_discussed" : "never_ask_again",
            );
            expect(receipt.body.status, JSON.stringify({ op, body })).toBe(expected.status);
            expect(Number(receipt.body.revision)).toBe(expected.revision);
            replayBodies.push({ path: `/v1/pending/${pending.pendingId}/answers`, body, receipt: receipt.body });
          } else if (op.kind.startsWith("todo")) {
            const action = op.kind === "todo_add" ? "add" : op.kind === "todo_snooze" ? "snooze" : "remove";
            const base = Math.max(0, model.todoRevision + op.offset);
            const body = {
              mutation: { workspace_id: workspace, client_mutation_id: model.nextMutationId("todo"), entity_id: todo.todoId, base_revision: String(base) },
              kind: action === "add" ? "TODO_ACTION_KIND_ADD" : action === "snooze" ? "TODO_ACTION_KIND_SNOOZE" : "TODO_ACTION_KIND_REMOVE",
              ...(action === "snooze" ? { snooze_until: "2026-12-15T01:00:00Z" } : {}),
              ...(action === "remove" ? { removal_reason: "SUPPRESSION_REASON_TOO_EARLY" } : {}),
            };
            const receipt = await call<ReceiptJson & { error?: { code: string } }>(
            app,
            "POST",
            `/v1/todos/${todo.todoId}/actions`,
            { token, json: body },
          );
            const expected = model.todoAction(base, action);
            expect(receipt.body.status, JSON.stringify({ op, body })).toBe(expected.status);
            expect(Number(receipt.body.revision)).toBe(expected.revision);
            replayBodies.push({ path: `/v1/todos/${todo.todoId}/actions`, body, receipt: receipt.body });
          } else if (op.kind === "rewrite") {
            const suggestion = await call<{ suggestionId: string; baseRevision: string; proposedText: string; state: string }>(
              app,
              "POST",
              `/v1/letters/${letter.letterId}/rewrite`,
              { token, json: { field: "subject", ask: "shorter" } },
            );
            expect(suggestion.status).toBe(201);
            model.rewrite(suggestion.body.proposedText);
            lastSuggestionId = suggestion.body.suggestionId;
            expect(suggestion.body.state).toBe("SUGGESTION_STATE_PENDING");
          } else {
            // accept / keep 需要一筆待決建議；沒有就先請 Missy 改一次，讓序列自己長出前置條件。
            if (!model.suggestion || model.suggestion.state !== "PENDING") {
              const suggestion = await call<{ suggestionId: string; baseRevision: string; proposedText: string }>(
                app,
                "POST",
                `/v1/letters/${letter.letterId}/rewrite`,
                { token, json: { field: "subject", ask: "shorter" } },
              );
              model.rewrite(suggestion.body.proposedText);
              lastSuggestionId = suggestion.body.suggestionId;
            }
            const suggestion = model.suggestion;
            if (!suggestion || !lastSuggestionId) throw new Error("模型缺少建議");
            const base = Math.max(0, suggestion.base + op.offset);
            // 建議 id 由 rewrite 回應提供（伺服器生成），模型只記版本語義。
            const suggestionIds = lastSuggestionId;
            const body = {
              mutation: {
                workspace_id: workspace,
                client_mutation_id: model.nextMutationId(op.kind),
                entity_id: suggestionIds,
                base_revision: String(base),
              },
              suggestion_id: suggestionIds,
              kind: op.kind === "accept" ? "SUGGESTION_DECISION_KIND_ACCEPT" : "SUGGESTION_DECISION_KIND_KEEP_ORIGINAL",
            };
            const receipt = await call<ReceiptJson>(app, "POST", `/v1/suggestions/${suggestionIds}/decisions`, { token, json: body });
            const expected = model.decide(base, op.kind === "accept" ? "accept" : "keep");
            expect(receipt.body.status, JSON.stringify({ op, body })).toBe(expected.status);
            expect(Number(receipt.body.revision)).toBe(expected.revision);
            replayBodies.push({ path: `/v1/suggestions/${suggestionIds}/decisions`, body, receipt: receipt.body });
          }

          const projection = await cloudProjection(app, token, draft.draftId, letter.letterId, pending.pendingId);
          expect(JSON.stringify(projection), `第 ${index} 步後不一致（${op.kind}）`).toBe(model.projection());
        }

        // 冪等：每一筆成功送出的變更重放都要回原封不動的回執。
        for (const replay of replayBodies) {
          const again = await call<ReceiptJson>(app, "POST", replay.path, { token, json: replay.body });
          expect(again.body).toEqual(replay.receipt);
        }

        // 跨租戶：B 的 token 動不到 A 的任何資料。
        const otherToken = await tokenFor(otherWorkspace);
        const foreign = await call<ReceiptJson>(app, "POST", `/v1/letters/${letter.letterId}/edits`, {
          token: otherToken,
          json: {
            mutation: {
              workspace_id: otherWorkspace,
              client_mutation_id: "cm_oracle_foreign",
              entity_id: letter.letterId,
              base_revision: "1",
            },
            field: "LETTER_FIELD_SUBJECT",
            text: "B 想改 A 的稿",
          },
        });
        expect(foreign.status).toBe(404);
        const untouched = await cloudProjection(app, token, draft.draftId, letter.letterId, pending.pendingId);
        expect(JSON.stringify(untouched)).toBe(model.projection());
      }),
      { numRuns: 12 },
    );
  });
});


// ---------------------------------------------------------------- 全域上限與記住的詞

/**
 * 第二份參考模型：只看契約語義（全域每日音訊分鐘）。不 import 任何 `src/`。
 */
class QuotaModel {
  audioMs = 0;
  private readonly audioLimitMs = 3 * 60_000;

  spend(minutes: number): boolean {
    const spend = minutes * 60_000;
    if (this.audioMs + spend > this.audioLimitMs) return false;
    this.audioMs += spend;
    return true;
  }

  projection(): string {
    return JSON.stringify({ audioMs: this.audioMs });
  }
}

interface UsageOp {
  readonly minutes: 1 | 2;
}

const usageOpArb: fc.Arbitrary<UsageOp> = fc.record({
  minutes: fc.constantFrom<UsageOp["minutes"]>(1, 2),
});

describe("Property oracle：全域每日上限", () => {
  it("模型與雲端在跨 workspace 共用上限上完全一致", async () => {
    await fc.assert(
      fc.asyncProperty(fc.array(usageOpArb, { minLength: 2, maxLength: 6 }), async (ops) => {
        const app = makeApp();
        const token = await tokenFor(uniqueWorkspace("ws_oracle_usage"));
        const bindings = { AUDIO_MINUTES_PER_DAY: "3" };
        await resetGlobalUsage();
        const model = new QuotaModel();

        for (const [step, op] of ops.entries()) {
          const result = await call<{ error?: { code: string } }>(
            app,
            "PUT",
            `/v1/recordings/rec_oracle_usage_${step}/segments/0`,
            {
              token,
              bindings,
              // 4 kbps 下 1 分鐘約 30 KB；用真實量級的位元組數，預留上界才會等於宣告長度。
              raw: new Uint8Array(op.minutes * 30_000),
              headers: {
                "x-recording-started-at": "1797000000000",
                "x-local-digest": `sha256_oracle_${step}`,
                "x-segment-start-ms": "0",
                "x-segment-end-ms": String(op.minutes * 60_000),
              },
            },
          );
          const expected = model.spend(op.minutes);
          expect(result.status, JSON.stringify({ step, op })).toBe(expected ? 202 : 429);
          if (!expected) expect(result.body.error?.code).toBe("quota_exceeded");
        }

        const usage = await quotaUsage();
        expect(JSON.stringify({ audioMs: usage.audioMs })).toBe(model.projection());
      }),
      { numRuns: 8 },
    );
  });
});

// ---------------------------------------------------------------- 待查事實：一題一筆、不空白

/**
 * 第三份參考模型：只看待查回答的契約語義（版本鎖、一題一筆事實、空白不可成事實）。
 * 不 import 任何 `src/`；每一步都把模型與雲端草稿投影比對。
 */
class FactModel {
  revision = 1;
  /** pending_id → 事實文字；一題最多一筆，重複回答只覆蓋。 */
  readonly facts = new Map<string, string>();
  private operations = 0;

  nextMutationId(): string {
    this.operations += 1;
    return `cm_oracle_fact_${this.operations}`;
  }

  answer(
    pendingId: string,
    base: number,
    kind: "confirm" | "text" | "not_discussed" | "never_ask_again",
    text: string,
  ): { refused: true } | { refused: false; status: ReceiptStatus; revision: number } {
    if (base !== this.revision) return { refused: false, status: "RECEIPT_STATUS_CONFLICT", revision: this.revision };
    if ((kind === "confirm" || kind === "text") && text.trim().length === 0) return { refused: true };
    if (kind === "confirm" || kind === "text") this.facts.set(pendingId, text);
    this.revision += 1;
    return { refused: false, status: "RECEIPT_STATUS_APPLIED", revision: this.revision };
  }
}

interface FactOp {
  readonly kind: "confirm" | "text" | "not_discussed" | "never_ask_again";
  readonly offset: -1 | 0 | 0 | 0 | 1;
  readonly blank: boolean;
}

const factOpArb: fc.Arbitrary<FactOp> = fc.record({
  kind: fc.constantFrom<FactOp["kind"]>("confirm", "text", "not_discussed", "never_ask_again"),
  offset: fc.constantFrom(-1, 0, 0, 0, 1),
  blank: fc.boolean(),
});

describe("Property oracle：待查事實的唯一性", () => {
  it("一題最多一筆事實、沒有空白事實、被拒絕的請求不改任何狀態", async () => {
    await fc.assert(
      fc.asyncProperty(fc.array(factOpArb, { minLength: 1, maxLength: 6 }), async (ops) => {
        const workspace = uniqueWorkspace("ws_oracle_fact");
        const token = await tokenFor(workspace);
        const app = makeApp();
        const draft = await createDraft(app, token, "rec_oracle_fact");
        const pending = pendingByKey(draft, "budget_owner");
        const model = new FactModel();

        for (const [index, op] of ops.entries()) {
          const base = Math.max(0, model.revision + op.offset);
          const text = op.blank ? "   " : `補的答案 ${index}`;
          const body = {
            mutation: {
              workspace_id: workspace,
              client_mutation_id: model.nextMutationId(),
              entity_id: pending.pendingId,
              base_revision: String(base),
            },
            pending_id: pending.pendingId,
            kind:
              op.kind === "confirm"
                ? "PENDING_ANSWER_KIND_CONFIRM"
                : op.kind === "text"
                  ? "PENDING_ANSWER_KIND_TEXT"
                  : op.kind === "not_discussed"
                    ? "PENDING_ANSWER_KIND_NOT_DISCUSSED"
                    : "PENDING_ANSWER_KIND_NEVER_ASK_AGAIN",
            text,
          };
          const receipt = await call<ReceiptJson>(app, "POST", `/v1/pending/${pending.pendingId}/answers`, {
            token,
            json: body,
          });
          const expected = model.answer(pending.pendingId, base, op.kind, text);
          if (expected.refused) {
            expect(receipt.status, JSON.stringify({ op, body })).toBe(400);
          } else {
            expect(receipt.body.status, JSON.stringify({ op, body })).toBe(expected.status);
            expect(Number(receipt.body.revision)).toBe(expected.revision);
          }

          // 一題一筆、不空白：雲端事實只能有模型知道的那一筆。
          const projection = await call<DraftJson>(app, "GET", `/v1/drafts/${draft.draftId}`, { token });
          expect(projection.status).toBe(200);
          // 空清單在 proto JSON 會被省略，讀不到就當沒有事實。
          const facts = (projection.body.brandFacts ?? []).filter((fact) => fact.pendingId === pending.pendingId);
          expect(facts.length, JSON.stringify({ op, facts })).toBeLessThanOrEqual(1);
          for (const fact of facts) expect(fact.text.trim(), JSON.stringify({ op, fact })).not.toBe("");
          const expectedText = model.facts.get(pending.pendingId);
          expect(facts.map((fact) => fact.text), JSON.stringify({ op })).toEqual(
            expectedText === undefined ? [] : [expectedText],
          );
        }
      }),
      { numRuns: 8 },
    );
  });
});

// ---------------------------------------------------------------- 待辦：回覆改期限、稍後、放棄

/**
 * 第四份參考模型：只看待辦動作的契約語義（版本鎖、回覆只改期限與來源、看不出期限不改狀態）。
 * 回覆的「讀懂」由假模型負責（固定回日期或看不出），模型本身的行為不在這裡驗。
 */
class TodoModel {
  revision = 1;
  dueDate = "2026-12-14";
  dueSource = "TODO_DUE_SOURCE_AGENT";
  state = "TODO_STATE_SUGGESTED";
  readonly receipts = new Map<string, { status: string; revision: string }>();
  modelCalls = 0;
  private operations = 0;

  nextMutationId(): string {
    this.operations += 1;
    return `cm_oracle_todo_${this.operations}`;
  }

  apply(clientMutationId: string, base: number, kind: "reply" | "snooze" | "add" | "remove", dueDate: string | null) {
    const replayed = this.receipts.get(clientMutationId);
    if (replayed !== undefined) return { status: replayed.status, revision: Number(replayed.revision) };
    if (base !== this.revision) {
      const conflict = { status: "RECEIPT_STATUS_CONFLICT", revision: this.revision };
      this.receipts.set(clientMutationId, { status: conflict.status, revision: String(conflict.revision) });
      return conflict;
    }
    if (kind === "reply") {
      this.modelCalls += 1;
      if (dueDate === null) return { status: "REFUSED", revision: this.revision };
      this.dueDate = dueDate;
      this.dueSource = "TODO_DUE_SOURCE_AGENT_FROM_USER_REPLY";
    } else if (kind === "snooze") {
      // 已加入的稍後維持已加入（票 #329）。
      if (this.state !== "TODO_STATE_ADDED") this.state = "TODO_STATE_SNOOZED";
    } else if (kind === "add") {
      this.state = "TODO_STATE_ADDED";
    } else {
      this.state = "TODO_STATE_DISMISSED";
    }
    this.revision += 1;
    const applied = { status: "RECEIPT_STATUS_APPLIED", revision: this.revision };
    this.receipts.set(clientMutationId, { status: applied.status, revision: String(applied.revision) });
    return applied;
  }
}

interface TodoOp {
  readonly kind: "reply" | "snooze" | "add" | "remove";
  readonly offset: -1 | 0 | 0 | 0 | 1;
  readonly dueDate: string | null;
  readonly replay: boolean;
}

const todoOpArb: fc.Arbitrary<TodoOp> = fc.record({
  kind: fc.constantFrom<TodoOp["kind"]>("reply", "reply", "snooze", "add", "remove"),
  offset: fc.constantFrom(-1, 0, 0, 0, 1),
  dueDate: fc.constantFrom<string | null>(null, "2026-12-15", "2026-12-31"),
  replay: fc.boolean(),
});

describe("Property oracle：待辦回覆只改期限，重放不花額度", () => {
  it("隨機動作序列：版本鎖、回覆只改期限與來源、看不出期限不改狀態、重放不再呼叫模型", async () => {
    // 這個 property 每次 run 都建一份草稿；全套測試的 token 用量會逼近每日上限，先歸零才不會被別的測試擠爆。
    await resetGlobalUsage();
    await fc.assert(
      fc.asyncProperty(fc.array(todoOpArb, { minLength: 1, maxLength: 8 }), async (ops) => {
        let calls = 0;
        const app = makeApp({
          providers: createFakeProviders({
            llm: {
              todoReply: (request: TodoReplyRequest) => {
                calls += 1;
                const marker = "due:";
                if (!request.replyText.startsWith(marker)) return {};
                return { dueDate: request.replyText.slice(marker.length) };
              },
            },
          }),
        });
        const workspace = uniqueWorkspace("ws_oracle_todo");
        const token = await tokenFor(workspace);
        const draft = await createDraft(app, token, "rec_oracle_todo");
        const todo = draft.todos[0];
        if (!todo) throw new Error("草稿沒有待辦");
        const model = new TodoModel();
        const clientMutationIds: string[] = [];

        for (const [index, op] of ops.entries()) {
          const context = JSON.stringify({ op, index });
          const clientMutationId = op.replay && clientMutationIds.length > 0
            ? (clientMutationIds[clientMutationIds.length - 1] as string)
            : model.nextMutationId();
          if (!op.replay || clientMutationIds.length === 0) clientMutationIds.push(clientMutationId);
          const base = Math.max(0, model.revision + op.offset);
          const replyText = op.kind !== "reply" ? "" : op.dueDate === null ? "再看看" : `due:${op.dueDate}`;
          const body: Record<string, unknown> = {
            mutation: {
              workspace_id: workspace,
              client_mutation_id: clientMutationId,
              entity_id: todo.todoId,
              base_revision: String(base),
            },
            kind:
              op.kind === "reply"
                ? "TODO_ACTION_KIND_REPLY"
                : op.kind === "snooze"
                  ? "TODO_ACTION_KIND_SNOOZE"
                  : op.kind === "add"
                    ? "TODO_ACTION_KIND_ADD"
                    : "TODO_ACTION_KIND_REMOVE",
            reply_text: replyText,
            ...(op.kind === "snooze" ? { snooze_until: "2026-12-20T01:00:00Z" } : {}),
            ...(op.kind === "remove" ? { removal_reason: "SUPPRESSION_REASON_TOO_EARLY" } : {}),
            ...(op.kind === "reply" ? { replied_at: "2026-12-11T10:00:00Z", timezone: "Asia/Taipei" } : {}),
          };

          const receipt = await call<ReceiptJson & { error?: { code: string } }>(
            app,
            "POST",
            `/v1/todos/${todo.todoId}/actions`,
            { token, json: body },
          );
          const expected = model.apply(clientMutationId, base, op.kind, op.kind === "reply" ? op.dueDate : null);

          if (expected.status === "REFUSED") {
            expect(receipt.status, context).toBe(400);
            expect(receipt.body.error?.code, context).toBe("bad_request");
          } else {
            expect(receipt.body.status, context).toBe(expected.status);
            expect(Number(receipt.body.revision), context).toBe(expected.revision);
          }

          // 重放不得再呼叫模型（先查回執才花額度）。
          expect(model.modelCalls, context).toBe(calls);

          const projection = await call<DraftJson>(app, "GET", `/v1/drafts/${draft.draftId}`, { token });
          const projected = projection.body.todos[0];
          expect(projected?.revision, context).toBe(String(model.revision));
          expect(projected?.state, context).toBe(model.state);
          expect(projected?.due?.source, context).toBe(model.dueSource);
          expect(projected?.due?.dueDate ?? "2026-12-14", context).toBe(model.dueDate);
          // 待辦文字不會被任何動作改掉。
          expect(projected?.text, context).toBe(todo.text);
        }
      }),
      { numRuns: 8 },
    );
  });
});
