import fc from "fast-check";
import { describe, expect, it } from "vitest";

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
      action === "add" ? "TODO_STATE_ADDED" : action === "snooze" ? "TODO_STATE_SNOOZED" : "TODO_STATE_DISMISSED";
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
  it("模型與雲端在冪等、版本衝突、人改優先上完全一致", async () => {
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
            const receipt = await call<ReceiptJson>(app, "POST", `/v1/todos/${todo.todoId}/actions`, { token, json: body });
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
 * 第二份參考模型：只看契約語義（全域每日音訊分鐘 + workspace 詞彙表）。
 * 不 import 任何 `src/`；詞彙順序不在契約裡，所以投影前自己排序。
 */
class QuotaAndTermsModel {
  audioMs = 0;
  private readonly audioLimitMs = 3 * 60_000;
  private readonly terms = new Map<string, string>();

  spend(minutes: number): boolean {
    const spend = minutes * 60_000;
    if (this.audioMs + spend > this.audioLimitMs) return false;
    this.audioMs += spend;
    return true;
  }

  remember(original: string, replacement: string): void {
    this.terms.set(original, replacement);
  }

  forget(original: string): void {
    this.terms.delete(original);
  }

  /** 契約 JSON 會省略空的 repeated 欄位，模型也照樣省略。 */
  projection(): string {
    return JSON.stringify({
      audioMs: this.audioMs,
      terms: [...this.terms.entries()].sort(([left], [right]) => (left < right ? -1 : 1)),
    });
  }
}

const TERM_ORIGINALS = ["九一APP", "歐卡", "肚肚"] as const;
const TERM_REPLACEMENTS = ["91APP", "Ocard", "肚肚"] as const;

interface UsageOp {
  readonly kind: "audio" | "remember" | "forget";
  readonly minutes: 1 | 2;
  readonly index: 0 | 1 | 2;
  readonly variant: 0 | 1;
}

const usageOpArb: fc.Arbitrary<UsageOp> = fc.record({
  kind: fc.constantFrom<UsageOp["kind"]>("audio", "remember", "forget"),
  minutes: fc.constantFrom<UsageOp["minutes"]>(1, 2),
  index: fc.constantFrom<UsageOp["index"]>(0, 1, 2),
  variant: fc.constantFrom<UsageOp["variant"]>(0, 1),
});

describe("Property oracle：全域上限與記住的詞", () => {
  it("模型與雲端在跨 workspace 上限、詞彙覆蓋與忘掉上完全一致", async () => {
    await fc.assert(
      fc.asyncProperty(fc.array(usageOpArb, { minLength: 2, maxLength: 6 }), async (ops) => {
        const app = makeApp();
        const token = await tokenFor(uniqueWorkspace("ws_oracle_usage"));
        const bindings = { AUDIO_MINUTES_PER_DAY: "3" };
        await resetGlobalUsage();
        const model = new QuotaAndTermsModel();

        for (const [step, op] of ops.entries()) {
          if (op.kind === "audio") {
            const result = await call<{ error?: { code: string } }>(
              app,
              "PUT",
              `/v1/recordings/rec_oracle_usage_${step}/segments/0`,
              {
                token,
                bindings,
                raw: new Uint8Array([step + 1]),
                headers: {
                  "x-local-digest": `sha256_oracle_${step}`,
                  "x-segment-start-ms": "0",
                  "x-segment-end-ms": String(op.minutes * 60_000),
                },
              },
            );
            const expected = model.spend(op.minutes);
            expect(result.status, JSON.stringify({ step, op })).toBe(expected ? 200 : 429);
            if (!expected) expect(result.body.error?.code).toBe("quota_exceeded");
          } else {
            const original = TERM_ORIGINALS[op.index];
            if (original === undefined) throw new Error("模型缺少詞");
            if (op.kind === "remember") {
              const replacement = `${TERM_REPLACEMENTS[op.index]}${op.variant === 0 ? "" : "-v2"}`;
              const response = await call(app, "POST", "/v1/terms", {
                token,
                json: { terms: [{ original, replacement }] },
              });
              expect(response.status).toBe(200);
              model.remember(original, replacement);
            } else {
              const response = await call(app, "POST", "/v1/terms/forget", { token, json: { original } });
              expect(response.status).toBe(200);
              model.forget(original);
            }
          }

          const terms = await call<{ terms?: { original: string; replacement: string }[] }>(app, "GET", "/v1/terms", {
            token,
          });
          const usage = await quotaUsage();
          const projection = JSON.stringify({
            audioMs: usage.audioMs,
            terms: (terms.body.terms ?? [])
              .map((term) => [term.original, term.replacement])
              .sort(([left], [right]) => (String(left) < String(right) ? -1 : 1)),
          });
          expect(projection, `第 ${step} 步後不一致（${op.kind}）`).toBe(model.projection());
        }
      }),
      { numRuns: 8 },
    );
  });
});
