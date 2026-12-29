// 票 #543：推進提問的真 DO SQLite 遷移、舊資料保留與舊版讀取相容、三種回答、標成交先問、上限、復原、權限隔離。
import { env, runInDurableObject } from "cloudflare:test";
import { create, toJson } from "@bufbuild/protobuf";
import { describe, expect, it } from "vitest";

import { DealStage } from "../../contract/gen/ts/missy/v2/deal_pb.js";
import {
  AnswerProgressAskRequestSchema,
  ProgressAskIntent,
  ProgressAskStatus,
  UndoProgressAskRequestSchema,
} from "../../contract/gen/ts/missy/v2/progress_ask_pb.js";
import { dealProgress } from "../src/dealProgress";
import { migrate, SCHEMA_VERSION, type SqlExecutor } from "../src/migrations";
import {
  forgetDraftProgressAsks,
  purgeExpiredProgressAskQuotes,
  saveProgressAsk,
} from "../src/progressAsk";
import { createFakeProviders } from "../src/providers";
import { call, makeApp, tokenFor, uniqueWorkspace } from "./support";

function seedBrandAndDeal(sql: SqlExecutor, brandId: string, dealId: string, stage: DealStage, name = "五店擴點"): void {
  const now = "2026-12-29T01:00:00.000Z";
  sql.exec(
    "INSERT OR IGNORE INTO brand (brand_id, display_name, note, revision, created_at, updated_at) VALUES (?, ?, '', 1, ?, ?)",
    brandId,
    "晴禾選品",
    now,
    now,
  );
  sql.exec(
    `INSERT OR IGNORE INTO deal (deal_id, brand_id, short_name, stage, stage_human, stage_revision, revision, created_at, updated_at)
     VALUES (?, ?, ?, ?, 0, 0, 1, ?, ?)`,
    dealId,
    brandId,
    name,
    stage,
    now,
    now,
  );
}

describe("progress_ask (ticket #543)", () => {
  it("v40 → latest keeps existing deal_progress intact and readable for old App", async () => {
    const workspace = uniqueWorkspace();
    const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(workspace));
    const check = await runInDurableObject(stub, (_instance, state) => {
      const sql = state.storage.sql as unknown as SqlExecutor;
      const tables = sql.exec("SELECT name FROM sqlite_master WHERE type = 'table'").toArray() as { name: string }[];
      for (const table of tables) sql.exec(`DROP TABLE "${table.name}"`);
      const at40 = migrate(sql, 40);
      seedBrandAndDeal(sql, "brand_old", "deal_old", DealStage.PROPOSAL);
      sql.exec(
        "INSERT INTO deal_progress (deal_id, item_id, done, note, value_json, revision, recorded_at) VALUES (?, ?, 1, ?, NULL, 2, ?)",
        "deal_old",
        "executive_value_restatement",
        "舊版勾選紀錄",
        "2026-12-22T00:40:00.000Z",
      );
      sql.exec(
        "INSERT INTO deal_progress_human (seq, deal_id, item_id, done, note, value_json, recorded_at, source) VALUES (1, ?, ?, 1, ?, NULL, ?, 'manual')",
        "deal_old",
        "executive_value_restatement",
        "舊版勾選紀錄",
        "2026-12-22T00:40:00.000Z",
      );
      sql.exec("INSERT INTO deal_progress_state (deal_id, revision, dismissed_json) VALUES (?, 3, '[]')", "deal_old");
      const atLatest = migrate(sql);
      const rerun = migrate(sql);
      const oldProgress = dealProgress(sql, "deal_old");
      return {
        at40,
        atLatest,
        rerun,
        entryCount: oldProgress.entries.length,
        note: oldProgress.entries[0]?.note ?? "",
        done: oldProgress.entries[0]?.done ?? false,
        revision: Number(oldProgress.revision),
      };
    });
    expect(check.at40).toBe(40);
    expect(check.atLatest).toBe(SCHEMA_VERSION);
    expect(check.rerun).toBe(SCHEMA_VERSION);
    expect(check.entryCount).toBe(1);
    expect(check.done).toBe(true);
    expect(check.note).toBe("舊版勾選紀錄");
    expect(check.revision).toBe(3);
  });

  it("enforces daily cap, per-deal cap, idempotency, quote expiry, and private deletion", async () => {
    const workspace = uniqueWorkspace();
    const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(workspace));
    const check = await runInDurableObject(stub, (_instance, state) => {
      const sql = state.storage.sql as unknown as SqlExecutor;
      migrate(sql);
      seedBrandAndDeal(sql, "brand_1", "deal_1", DealStage.PROPOSAL, "五店擴點");
      seedBrandAndDeal(sql, "brand_1", "deal_2", DealStage.PROPOSAL, "官網改版");
      seedBrandAndDeal(sql, "brand_1", "deal_3", DealStage.PROPOSAL, "會員系統");
      const common = {
        brandId: "brand_1",
        trigger: "post_meeting" as const,
        options: { done: "送了", notYet: "還沒", skip: "不用送" },
        sourceQuote: "下週一預算要送審",
        sourceOccurredAt: "2026-12-29T03:00:00.000Z",
        targetStage: DealStage.NEGOTIATION,
        suggestedTodoText: "寄報價給林經理",
        suggestedTodoDue: "2027-01-04",
        askedDate: "2026-12-29",
        askedAt: "2026-12-29T03:05:00.000Z",
      };
      const first = saveProgressAsk(sql, { ...common, questionId: "ask_1", dealId: "deal_1", draftId: "draft_1", itemId: "proposal_and_quote_sent", topicKey: "quote", question: "晴禾的報價送出去了嗎？", reason: "下週一送審" });
      const dup = saveProgressAsk(sql, { ...common, questionId: "ask_1b", dealId: "deal_1", draftId: "draft_1", itemId: "proposal_and_quote_sent", topicKey: "quote", question: "重複", reason: "重複" });
      const sameDeal = saveProgressAsk(sql, { ...common, questionId: "ask_same_deal", dealId: "deal_1", draftId: "draft_1c", itemId: "seal_process_timeline", topicKey: "seal", question: "用印了嗎？", reason: "要簽約" });
      const second = saveProgressAsk(sql, { ...common, questionId: "ask_2", dealId: "deal_2", draftId: "draft_2", itemId: "seal_process_timeline", topicKey: "seal", question: "合約用印了嗎？", reason: "下週簽約" });
      const third = saveProgressAsk(sql, { ...common, questionId: "ask_3", dealId: "deal_3", draftId: "draft_3", itemId: "proposal_and_quote_sent", topicKey: "quote", question: "會員系統提案送了嗎？", reason: "週五送審" });

      purgeExpiredProgressAskQuotes(sql, "2027-02-01T00:00:00.000Z");
      const quoteAfterExpiry = (sql.exec("SELECT source_quote FROM progress_ask WHERE question_id = 'ask_1'").one() as { source_quote: string }).source_quote;

      forgetDraftProgressAsks(sql, "draft_2");
      const afterDeleteCount = sql.exec("SELECT question_id FROM progress_ask WHERE question_id = 'ask_2'").toArray().length;

      return { first: first.saved, dup, sameDeal, second: second.saved, third, quoteAfterExpiry, afterDeleteCount };
    });
    expect(check.first).toBe(true);
    expect(check.dup).toEqual({ saved: false, reason: "duplicate_draft" });
    expect(check.sameDeal).toEqual({ saved: false, reason: "deal_daily_limit" });
    expect(check.second).toBe(true);
    expect(check.third).toEqual({ saved: false, reason: "daily_limit" });
    expect(check.quoteAfterExpiry).toBe("");
    expect(check.afterDeleteCount).toBe(0);
  });

  it("handles DONE (advancing stage & WON gate), NOT_YET (todo), SKIP (suppression), undo, and tenant isolation over HTTP", async () => {
    const wsA = uniqueWorkspace();
    const wsB = uniqueWorkspace();
    const stubA = env.WORKSPACE.get(env.WORKSPACE.idFromName(wsA));
    const app = makeApp({
      providers: createFakeProviders({
        llm: {
          interpretProgressAsk: () => ({ intent: "done", note: "昨天下午已經寄給林經理", todoDueDate: "", reply: "" }),
        },
      }),
    });
    const tokenA = await tokenFor(wsA);
    const tokenB = await tokenFor(wsB);

    await runInDurableObject(stubA, (_instance, state) => {
      const sql = state.storage.sql as unknown as SqlExecutor;
      migrate(sql);
      seedBrandAndDeal(sql, "brand_a", "deal_quote", DealStage.PROPOSAL, "五店擴點");
      seedBrandAndDeal(sql, "brand_a", "deal_won", DealStage.NEGOTIATION, "合約簽回案");
      saveProgressAsk(sql, {
        questionId: "ask_quote",
        dealId: "deal_quote",
        brandId: "brand_a",
        draftId: "draft_q",
        itemId: "proposal_and_quote_sent",
        topicKey: "proposal_and_quote_sent",
        trigger: "post_meeting",
        question: "晴禾的報價送出去了嗎？",
        reason: "下週一預算送審",
        options: { done: "送了", notYet: "還沒", skip: "不用送" },
        sourceQuote: "下週一送審",
        sourceOccurredAt: "2026-12-29T03:00:00.000Z",
        targetStage: DealStage.NEGOTIATION,
        suggestedTodoText: "寄五店導入報價給林經理",
        suggestedTodoDue: "2027-01-04",
        askedDate: "2026-12-29",
        askedAt: "2026-12-29T03:05:00.000Z",
      });
      saveProgressAsk(sql, {
        questionId: "ask_won",
        dealId: "deal_won",
        brandId: "brand_a",
        draftId: "draft_w",
        itemId: "contract_signed_back",
        topicKey: "contract_signed_back",
        trigger: "stage_gate",
        question: "合約簽回了嗎？",
        reason: "簽回就可談成交",
        options: { done: "簽回了", notYet: "還沒", skip: "不用" },
        sourceQuote: "合約簽回",
        sourceOccurredAt: "2026-12-29T04:00:00.000Z",
        targetStage: DealStage.WON,
        suggestedTodoText: "追合約簽回",
        suggestedTodoDue: "2027-01-05",
        askedDate: "2026-12-30",
        askedAt: "2026-12-30T04:05:00.000Z",
      });
    });

    // Cross-tenant isolation: wsB cannot see or answer wsA's questions
    const listB = (await call<{ questions?: unknown[] }>(app, "GET", "/v1/progress-asks", { token: tokenB })).body;
    expect(listB.questions ?? []).toHaveLength(0);
    const crossAnswer = await call(app, "POST", "/v1/progress-asks/ask_quote/answer", {
      token: tokenB,
      json: toJson(AnswerProgressAskRequestSchema, create(AnswerProgressAskRequestSchema, {
        mutation: { workspaceId: wsB, clientMutationId: "m_cross", entityId: "ask_quote", baseRevision: 1n },
        answerText: "送了",
        chosenIntent: ProgressAskIntent.DONE,
      })),
    });
    expect(crossAnswer.status).toBe(404);

    // 1. Free-text answer interpreted by model -> DONE, advances PROPOSAL -> NEGOTIATION
    const answerDoneBody = toJson(AnswerProgressAskRequestSchema, create(AnswerProgressAskRequestSchema, {
      mutation: { workspaceId: wsA, clientMutationId: "m_done_1", entityId: "ask_quote", baseRevision: 1n },
      answerText: "有啊，昨天下午就給他了",
    }));
    const doneRes = (await call<{
      receipt: { status: string };
      question: { status: string; revision: string; appliedStage: number };
      progress: { entries: { itemId: string; done: boolean; note: string }[] };
    }>(app, "POST", "/v1/progress-asks/ask_quote/answer", { token: tokenA, json: answerDoneBody })).body;
    expect(doneRes.receipt.status).toBe("RECEIPT_STATUS_APPLIED");
    expect(doneRes.question.status).toBe("PROGRESS_ASK_STATUS_ANSWERED");
    expect(doneRes.question.appliedStage).toBe(DealStage.NEGOTIATION);
    expect(doneRes.progress.entries.some((e) => e.itemId === "proposal_and_quote_sent" && e.done)).toBe(true);

    // Idempotent replay
    const doneReplay = (await call<{
      receipt: { status: string };
      question: { revision: string };
    }>(app, "POST", "/v1/progress-asks/ask_quote/answer", { token: tokenA, json: answerDoneBody })).body;
    expect(doneReplay.question.revision).toBe(doneRes.question.revision);

    // 2. Undo DONE -> stage back to PROPOSAL, progress reverted, question back to ASKED
    const undoDoneBody = toJson(UndoProgressAskRequestSchema, create(UndoProgressAskRequestSchema, {
      mutation: { workspaceId: wsA, clientMutationId: "m_undo_1", entityId: "ask_quote", baseRevision: BigInt(doneRes.question.revision) },
    }));
    const undoDoneRes = (await call<{
      receipt: { status: string };
      question: { status: string; revision: string };
      progress: { entries?: { itemId: string; done: boolean }[] };
    }>(app, "POST", "/v1/progress-asks/ask_quote/undo", { token: tokenA, json: undoDoneBody })).body;
    expect(undoDoneRes.receipt.status).toBe("RECEIPT_STATUS_APPLIED");
    expect(undoDoneRes.question.status).toBe("PROGRESS_ASK_STATUS_ASKED");
    expect((undoDoneRes.progress.entries ?? []).some((e) => e.itemId === "proposal_and_quote_sent" && e.done)).toBe(false);

    // 3. Re-answer NOT_YET -> creates todo; undo removes todo
    const notYetRes = (await call<{ question: { status: string; todoId: string; revision: string } }>(app, "POST", "/v1/progress-asks/ask_quote/answer", {
      token: tokenA,
      json: toJson(AnswerProgressAskRequestSchema, create(AnswerProgressAskRequestSchema, {
        mutation: { workspaceId: wsA, clientMutationId: "m_notyet_1", entityId: "ask_quote", baseRevision: BigInt(undoDoneRes.question.revision) },
        answerText: "還沒",
        chosenIntent: ProgressAskIntent.NOT_YET,
      })),
    })).body;
    expect(notYetRes.question.status).toBe("PROGRESS_ASK_STATUS_TODO_CREATED");
    expect(notYetRes.question.todoId).toBe("todo_ask_ask_quote");

    const undoNotYetRes = (await call<{ question: { status: string; revision: string } }>(app, "POST", "/v1/progress-asks/ask_quote/undo", {
      token: tokenA,
      json: toJson(UndoProgressAskRequestSchema, create(UndoProgressAskRequestSchema, {
        mutation: { workspaceId: wsA, clientMutationId: "m_undo_2", entityId: "ask_quote", baseRevision: BigInt(notYetRes.question.revision) },
      })),
    })).body;
    expect(undoNotYetRes.question.status).toBe("PROGRESS_ASK_STATUS_ASKED");

    // 4. Re-answer SKIP -> suppresses; undo lifts suppression
    const skipRes = (await call<{ question: { status: string; revision: string } }>(app, "POST", "/v1/progress-asks/ask_quote/answer", {
      token: tokenA,
      json: toJson(AnswerProgressAskRequestSchema, create(AnswerProgressAskRequestSchema, {
        mutation: { workspaceId: wsA, clientMutationId: "m_skip_1", entityId: "ask_quote", baseRevision: BigInt(undoNotYetRes.question.revision) },
        answerText: "不用送",
        chosenIntent: ProgressAskIntent.SKIP,
      })),
    })).body;
    expect(skipRes.question.status).toBe("PROGRESS_ASK_STATUS_SUPPRESSED");

    const undoSkipRes = (await call<{ question: { status: string } }>(app, "POST", "/v1/progress-asks/ask_quote/undo", {
      token: tokenA,
      json: toJson(UndoProgressAskRequestSchema, create(UndoProgressAskRequestSchema, {
        mutation: { workspaceId: wsA, clientMutationId: "m_undo_3", entityId: "ask_quote", baseRevision: BigInt(skipRes.question.revision) },
      })),
    })).body;
    expect(undoSkipRes.question.status).toBe("PROGRESS_ASK_STATUS_ASKED");

    // 5. WON gate: answering DONE on WON-targeted question does NOT auto-mark WON
    const wonRes = (await call<{ needsWonConfirm: boolean; question: { appliedStage?: number } }>(app, "POST", "/v1/progress-asks/ask_won/answer", {
      token: tokenA,
      json: toJson(AnswerProgressAskRequestSchema, create(AnswerProgressAskRequestSchema, {
        mutation: { workspaceId: wsA, clientMutationId: "m_won_1", entityId: "ask_won", baseRevision: 1n },
        answerText: "簽回了",
        chosenIntent: ProgressAskIntent.DONE,
      })),
    })).body;
    expect(wonRes.needsWonConfirm).toBe(true);
    expect(wonRes.question.appliedStage ?? 0).toBe(0);
    const stageInDb = await runInDurableObject(stubA, (_instance, state) => {
      const sql = state.storage.sql as unknown as SqlExecutor;
      const deal = sql.exec("SELECT stage FROM deal WHERE deal_id = 'deal_won'").one() as { stage: number };
      const quoteDeal = sql.exec("SELECT stage FROM deal WHERE deal_id = 'deal_quote'").one() as { stage: number };
      const todos = sql.exec("SELECT todo_id FROM todo WHERE todo_id = 'todo_ask_ask_quote'").toArray();
      const sup = sql.exec("SELECT question_id FROM progress_ask_suppression WHERE deal_id = 'deal_quote'").toArray();
      return { wonStage: deal.stage, quoteStage: quoteDeal.stage, todos: todos.length, sup: sup.length };
    });
    expect(stageInDb.wonStage).toBe(DealStage.NEGOTIATION);
    expect(stageInDb.quoteStage).toBe(DealStage.PROPOSAL);
    expect(stageInDb.todos).toBe(0);
    expect(stageInDb.sup).toBe(0);
    expect(ProgressAskStatus.ASKED).toBe(1);
  });
});
