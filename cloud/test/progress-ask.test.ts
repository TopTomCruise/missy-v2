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
import { applyPrivateDeletion } from "../src/privateDeletion";
import { migrate, SCHEMA_VERSION, type SqlExecutor } from "../src/migrations";
import {
  forgetDraftProgressAsks,
  purgeExpiredProgressAskQuotes,
  saveProgressAsk,
} from "../src/progressAsk";
import { buildProgressAskDecisionUser, PROGRESS_ASK_DECISION_SYSTEM } from "../src/progressAskPrompt";
import { evaluateDraftProgressAsk, tryAutoEvaluateDraftInDo, type ProgressAskRouteDeps } from "../src/progressAskRoute";
import { loadProgressAskEvalContext } from "../src/progressAskSql";
import { estimateTextTokens } from "../src/draftProtocol";
import { AssignDraftSchema, DraftAssignmentTarget } from "../../contract/gen/ts/missy/v2/deal_pb.js";
import { createFakeProviders } from "../src/providers";
import { call, makeApp, tokenFor, uniqueWorkspace } from "./support";
import { SummarizeFailure } from "../../contract/gen/ts/missy/v2/summarization_pb.js";
import { WorkspaceId, mintTraceId } from "../src/ids";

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
    expect(SCHEMA_VERSION).toBe(44);
    expect(check.at40).toBe(40);
    expect(check.atLatest).toBe(44);
    expect(check.rerun).toBe(44);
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
      for (const [draftId, dealId] of [["draft_1", "deal_1"], ["draft_1c", "deal_1"], ["draft_2", "deal_2"], ["draft_3", "deal_3"]] as const) {
        sql.exec(`INSERT INTO draft (draft_id,recording_id,brand_id,deal_id,state,framework_json,transcript_meta_json,revision,created_at)
          VALUES (?,?,'brand_1',?,1,'{}','{}',1,'2026-12-29T03:00:00.000Z')`, draftId, "rec_" + draftId, dealId);
      }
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
      sql.exec("INSERT INTO draft (draft_id,recording_id,brand_id,deal_id,state,framework_json,transcript_meta_json,revision,created_at) VALUES ('draft_q','rec_q','brand_a','deal_quote',1,'{}','{}',1,'2026-12-29T03:00:00.000Z')");
      sql.exec("INSERT INTO draft (draft_id,recording_id,brand_id,deal_id,state,framework_json,transcript_meta_json,revision,created_at) VALUES ('draft_w','rec_w','brand_a','deal_won',1,'{}','{}',1,'2026-12-29T04:00:00.000Z')");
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

  it("auto-triggers progress_ask on draft_create and draft_assign without calling evaluate-draft, tolerates LLM failure, and stays idempotent", async () => {
    const ws = uniqueWorkspace();
    const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(ws));
    const token = await tokenFor(ws);
    let judgeCalls = 0;
    let shouldFailJudge = false;

    const app = makeApp({
      providers: createFakeProviders({
        llm: {
          judgeProgressAsk: () => {
            judgeCalls += 1;
            if (shouldFailJudge) throw new Error("upstream boom");
            return {
              ask: true,
              trigger: "post_meeting",
              itemId: "proposal_and_quote_sent",
              topicKey: "proposal_and_quote_sent",
              question: "晴禾的報價送出去了嗎？",
              reason: "下週一預算送審，報價還沒確認送出。",
              options: { done: "送了", notYet: "還沒", skip: "不用送" },
              targetStage: DealStage.NEGOTIATION,
              sourceExcerpt: "下週一預算要送審",
              todoText: "寄五店報價給林經理",
              todoDueDate: "2027-01-04",
            };
          },
        },
      }),
    });

    await runInDurableObject(stub, (_instance, state) => {
      const sql = state.storage.sql as unknown as SqlExecutor;
      migrate(sql);
      seedBrandAndDeal(sql, "brand_auto", "deal_auto", DealStage.PROPOSAL, "五店擴點");
    });

    // 1. Upload draft directly assigned to deal_auto -> question created automatically!
    const created = await call<{ draftId: string }>(app, "POST", "/v1/recordings/rec_auto_1/draft", {
      token,
      json: {
        brandId: "brand_auto",
        dealId: "deal_auto",
        startedAt: "2026-12-29T03:00:00.000Z",
        durationMs: 120000,
        segmentCount: 1,
        timezone: "Asia/Taipei",
        transcript: [{ speakerLabel: "林經理", startMs: 0, endMs: 8000, text: "預算下週一送審，報價要一起附進去。" }],
      },
    });
    expect(created.status).toBe(201);
    const list1 = (await call<{ questions?: { questionId: string; draftId: string }[] }>(app, "GET", "/v1/progress-asks", { token })).body;
    expect(judgeCalls).toBe(1);
    expect(list1.questions ?? []).toHaveLength(1);
    expect(list1.questions?.[0]?.draftId).toBe(created.body.draftId);

    // 2. Unassigned draft assigned later via draft_assign -> question created automatically (and failure never breaks draft_assign)!
    await runInDurableObject(stub, (_instance, state) => {
      const sql = state.storage.sql as unknown as SqlExecutor;
      const now = "2026-12-30T03:00:00.000Z";
      seedBrandAndDeal(sql, "brand_auto", "deal_later", DealStage.PROPOSAL, "官網改版");
      sql.exec(
        `INSERT INTO draft (draft_id, recording_id, brand_id, deal_id, state, assignment_status, assignment_source,
                            brand_assignment_status, brand_assignment_source, framework_json, transcript_meta_json,
                            revision, created_at, auto_actions_enabled)
         VALUES ('draft_later', 'rec_later', 'brand_auto', NULL, 1, 1, 1, 2, 1, '{}', '{}', 1, ?, 1)`,
        now,
      );
      sql.exec("INSERT INTO summary (draft_id, conclusion) VALUES ('draft_later', '討論官網改版用印')");
    });

    // Failure path: judge throws, draft_assign STILL succeeds (200)
    shouldFailJudge = true;
    const assignFail = await call(app, "POST", "/v1/drafts/draft_later/assignments", {
      token,
      json: toJson(AssignDraftSchema, create(AssignDraftSchema, {
        mutation: { workspaceId: ws, clientMutationId: "m_assign_1", entityId: "draft_later", baseRevision: 1n },
        target: DraftAssignmentTarget.EXISTING_DEAL,
        dealId: "deal_later",
      })),
    });
    expect(assignFail.status).toBe(200);
    const listAfterFail = (await call<{ questions?: unknown[] }>(app, "GET", "/v1/progress-asks", { token })).body;
    expect(listAfterFail.questions ?? []).toHaveLength(1);

    // Recovery path: re-evaluating succeeds; calling twice is idempotent
    shouldFailJudge = false;
    const evalRes1 = await call(app, "POST", "/v1/progress-asks/evaluate-draft", {
      token,
      json: { draftId: "draft_later", today: "2026-12-30" },
    });
    expect(evalRes1.status).toBe(200);
    const evalRes2 = await call(app, "POST", "/v1/progress-asks/evaluate-draft", {
      token,
      json: { draftId: "draft_later", today: "2026-12-30" },
    });
    expect(evalRes2.status).toBe(200);
    const listAfterRecover = (await call<{ questions?: { draftId: string }[] }>(app, "GET", "/v1/progress-asks", { token })).body;
    expect((listAfterRecover.questions ?? []).filter((q) => q.draftId === "draft_later")).toHaveLength(1);
  });

  it("loads prior meetings, mails, chat answers, notes, and facts strictly scoped to the same deal", async () => {
    const ws = uniqueWorkspace();
    const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(ws));
    const ctx = await runInDurableObject(stub, (_instance, state) => {
      const sql = state.storage.sql as unknown as SqlExecutor;
      migrate(sql);
      seedBrandAndDeal(sql, "brand_ctx", "deal_target", DealStage.PROPOSAL, "五店擴點");
      seedBrandAndDeal(sql, "brand_ctx", "deal_other", DealStage.PROPOSAL, "別的案子");
      // Current & prior meetings
      sql.exec(
        `INSERT INTO draft (draft_id, recording_id, brand_id, deal_id, state, framework_json, transcript_meta_json, revision, created_at)
         VALUES ('d_prev', 'r_prev', 'brand_ctx', 'deal_target', 1, '{}', '{}', 1, '2026-12-22T03:00:00.000Z'),
                ('d_curr', 'r_curr', 'brand_ctx', 'deal_target', 1, '{}', '{}', 1, '2026-12-29T03:00:00.000Z'),
                ('d_other', 'r_other', 'brand_ctx', 'deal_other', 1, '{}', '{}', 1, '2026-12-25T03:00:00.000Z')`,
      );
      sql.exec("INSERT INTO summary (draft_id, conclusion) VALUES ('d_prev', '前一場已交報價單'), ('d_curr', '今天談訓練'), ('d_other', '別案秘密')");
      // Mail records
      sql.exec(
        `INSERT INTO mail_record (message_id, brand_id, deal_id, sender_email, sender_name, received_ms, day, excerpt)
         VALUES ('m1', 'brand_ctx', 'deal_target', 'a@b.test', '林經理', 1000, '2026-12-26', '報價單已收到'),
                ('m2', 'brand_ctx', 'deal_other', 'x@y.test', '陳總', 1001, '2026-12-27', '別案信件')`,
      );
      // Note, fact, and prior chat answer
      sql.exec(
        `INSERT INTO deal_note (note_id, deal_id, text, occurred_on, revision, created_at, updated_at)
         VALUES ('n1', 'deal_target', '對話補記：已給財務報價', '2026-12-27', 1, '2026-12-27T00:00:00.000Z', '2026-12-27T00:00:00.000Z'),
                ('n2', 'deal_other', '別案筆記', '2026-12-27', 1, '2026-12-27T00:00:00.000Z', '2026-12-27T00:00:00.000Z')`,
      );
      sql.exec(
        `INSERT INTO brand_fact (brand_fact_id, draft_id, brand_id, deal_id, text, created_at)
         VALUES ('f1', 'd_prev', 'brand_ctx', 'deal_target', '報價確認送達', '2026-12-22T03:00:00.000Z'),
                ('f2', 'd_other', 'brand_ctx', 'deal_other', '別案案情', '2026-12-25T03:00:00.000Z')`,
      );
      saveProgressAsk(sql, {
        questionId: "ask_prev",
        dealId: "deal_target",
        brandId: "brand_ctx",
        draftId: "d_prev",
        itemId: "executive_value_restatement",
        topicKey: "executive_value_restatement",
        trigger: "post_meeting",
        question: "高層簡報講了嗎？",
        reason: "要進議價",
        options: { done: "講了", notYet: "還沒", skip: "不用" },
        sourceQuote: "高層",
        sourceOccurredAt: "2026-12-22T03:00:00.000Z",
        targetStage: 0,
        suggestedTodoText: "",
        suggestedTodoDue: "",
        askedDate: "2026-12-22",
        askedAt: "2026-12-22T03:05:00.000Z",
      });
      sql.exec("UPDATE progress_ask SET status = 2, answer_text = '講了', result_summary = '已記下完成。', answered_at = '2026-12-22T04:00:00.000Z' WHERE question_id = 'ask_prev'");
      return loadProgressAskEvalContext(sql, "d_curr");
    });
    expect(ctx).not.toBeNull();
    expect(ctx?.priorMeetings?.map((m) => m.summary)).toEqual(["前一場已交報價單"]);
    expect(ctx?.priorMails?.map((m) => m.excerpt)).toEqual(["報價單已收到"]);
    expect(ctx?.priorChatAndNotes?.some((x) => x.source === "chat" && x.text.includes("高層簡報"))).toBe(true);
    expect(ctx?.priorChatAndNotes?.some((x) => x.source === "note" && x.text.includes("已給財務報價"))).toBe(true);
    expect(ctx?.priorChatAndNotes?.some((x) => x.source === "fact" && x.text.includes("報價確認送達"))).toBe(true);
    expect(JSON.stringify(ctx)).not.toContain("別案");
  });

  it("accounts quota accurately: pre-charge includes system prompt + full JSON, no double-refund after settle, refunds on pre-settle failure", async () => {
    const wsId = WorkspaceId.parse("ws_quota_test")!;
    const evalCtx = {
      dealId: "d1",
      brandId: "b1",
      brandName: "晴禾選品",
      dealName: "五店擴點",
      stage: DealStage.PROPOSAL,
      stageLabel: "提案／報價",
      nextStage: DealStage.NEGOTIATION,
      nextStageLabel: "議價",
      draftId: "draft_q1",
      occurredAt: "2026-12-29T03:00:00.000Z",
      summary: "討論五店導入",
      highlights: ["預算下週送審"],
      transcriptLines: [],
      completedItems: [],
      openTodos: [],
      openWatches: [],
      suppressedTopics: [],
      priorMeetings: [],
      priorMails: [],
      priorChatAndNotes: [],
    };
    const now = new Date("2026-12-29T03:05:00.000Z");
    const expectedMinTokens = estimateTextTokens(
      PROGRESS_ASK_DECISION_SYSTEM +
        buildProgressAskDecisionUser({
          now,
          deal: { brandName: evalCtx.brandName, dealName: evalCtx.dealName, stage: evalCtx.stage, stageLabel: evalCtx.stageLabel, nextStage: evalCtx.nextStage, nextStageLabel: evalCtx.nextStageLabel },
          meeting: { summary: evalCtx.summary, highlights: evalCtx.highlights, transcriptLines: [] },
          completedItems: [],
          openTodos: [],
          openWatches: [],
          suppressedTopics: [],
          priorMeetings: [],
          priorMails: [],
          priorChatAndNotes: [],
        }),
    );

    // Case A: saveProgressAsk throws AFTER settleTokenQuota -> settle=1, refund=0!
    let reservedA = 0;
    let settledA = 0;
    let refundedA = 0;
    const depsA: ProgressAskRouteDeps = {
      workspace: () => ({ workspaceId: wsId }),
      traceId: () => mintTraceId(),
      durableObject: () => ({
        listProgressAsks: async () => "{}",
        getProgressAsk: async () => null,
        answerProgressAsk: async () => "{}",
        undoProgressAsk: async () => "{}",
        progressAskEvalContext: async () => evalCtx,
        saveProgressAsk: async () => { throw new Error("db write failed after settle"); },
        progressAskReceipt: async () => null,
        hasProgressAskForDraft: async () => false,
      }),
      llm: () => createFakeProviders({
        llm: {
          usage: { promptTokens: 100, completionTokens: 50, totalTokens: 150 },
          judgeProgressAsk: () => ({
            ask: true,
            trigger: "post_meeting",
            itemId: "proposal_and_quote_sent",
            topicKey: "quote",
            question: "送了嗎？",
            reason: "下週送審",
            options: { done: "送了", notYet: "還沒", skip: "不用" },
            targetStage: DealStage.NEGOTIATION,
            sourceExcerpt: "下週送審",
            todoText: "寄報價",
            todoDueDate: "",
          }),
        },
      }).llm,
      now: () => now.getTime(),
      checkedBody: async () => { throw new Error("unused"); },
      spendQuota: async (_c, cost) => { reservedA = cost.tokens; return "2026-12-29"; },
      settleTokenQuota: async () => { settledA += 1; },
      refundTokenQuota: async () => { refundedA += 1; },
      jsonResponse: (p, s) => new Response(JSON.stringify(p), { status: s }),
    };
    await expect(evaluateDraftProgressAsk({} as never, "draft_q1", "2026-12-29", depsA)).rejects.toThrow("db write failed after settle");
    expect(reservedA).toBeGreaterThanOrEqual(expectedMinTokens);
    expect(settledA).toBe(1);
    expect(refundedA).toBe(0);

    // Case B: judgeProgressAsk fails BEFORE settling -> settle=0, refund=1!
    let settledB = 0;
    let refundedB = 0;
    const depsB: ProgressAskRouteDeps = {
      ...depsA,
      llm: () => createFakeProviders({ llm: { judgeProgressAsk: () => SummarizeFailure.UPSTREAM_UNAVAILABLE } }).llm,
      settleTokenQuota: async () => { settledB += 1; },
      refundTokenQuota: async () => { refundedB += 1; },
    };
    const resB = await evaluateDraftProgressAsk({} as never, "draft_q1", "2026-12-29", depsB);
    expect(resB).toEqual({ saved: false, reason: "judge_failed" });
    expect(settledB).toBe(0);
    expect(refundedB).toBe(1);
  });

  async function reviewSetup(targetStage = DealStage.NEGOTIATION, fromMail = false) {
    const ws = uniqueWorkspace();
    const token = await tokenFor(ws);
    const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(ws));
    let judges = 0, interpretations = 0;
    const app = makeApp({
      providers: createFakeProviders({
        llm: {
          judgeProgressAsk: () => {
            judges++;
            return {
              ask: true, trigger: "post_meeting", itemId: "proposal_and_quote_sent",
              topicKey: "quote", question: "報價送了嗎？", reason: "送審",
              options: { done: "送了", notYet: "還沒", skip: "不用" },
              targetStage, sourceExcerpt: fromMail ? "報價要附在信裡" : "下週送審",
              todoText: "寄報價", todoDueDate: "2027-01-04",
            };
          },
          interpretProgressAsk: () => {
            interpretations++;
            return { intent: "done", note: "已寄", todoDueDate: "", reply: "" };
          },
        },
      }),
    });
    await runInDurableObject(stub, (_, state) => {
      const sql = state.storage.sql as unknown as SqlExecutor;
      migrate(sql);
      for (const id of ["deal_a", "deal_b"]) seedBrandAndDeal(sql, "brand_a", id, DealStage.PROPOSAL, id);
      sql.exec(`INSERT INTO draft (draft_id,recording_id,brand_id,deal_id,state,framework_json,transcript_meta_json,revision,created_at)
        VALUES ('draft_a','rec_a','brand_a',NULL,1,'{}','{}',1,'2026-12-29T03:00:00.000Z')`);
      sql.exec("INSERT INTO summary (draft_id, conclusion) VALUES ('draft_a','下週送審')");
      if (fromMail) {
        sql.exec("INSERT INTO mail_record (message_id,brand_id,deal_id,sender_email,sender_name,received_ms,day,excerpt) VALUES ('m1','brand_a','deal_a','a@example.test','A',1,'2026-12-27','報價要附在信裡')");
      }
    });
    const assign = (dealId: string, rev: bigint) => call<{ receipt: { status: string } }>(
      app, "POST", "/v1/drafts/draft_a/assignments",
      {
        token,
        json: toJson(AssignDraftSchema, create(AssignDraftSchema, {
          mutation: { workspaceId: ws, entityId: "draft_a", baseRevision: rev, clientMutationId: "assign_" + rev },
          target: DraftAssignmentTarget.EXISTING_DEAL, dealId,
        })),
      },
    );
    const list = async () => (await call<{ questions?: { questionId: string; dealId: string; needsWonConfirm?: boolean; source?: { draftId?: string; quote?: string } }[] }>(
      app, "GET", "/v1/progress-asks", { token },
    )).body.questions ?? [];
    expect((await assign("deal_a", 1n)).body.receipt.status).toBe("RECEIPT_STATUS_APPLIED");
    const [q] = await list();
    expect(q?.dealId).toBe("deal_a");
    const answer = () => call(app, "POST", "/v1/progress-asks/" + q!.questionId + "/answer", {
      token,
      json: toJson(AnswerProgressAskRequestSchema, create(AnswerProgressAskRequestSchema, {
        mutation: { workspaceId: ws, entityId: q!.questionId, baseRevision: 1n, clientMutationId: "answer_a" },
        answerText: "昨天已經寄了",
      })),
    });
    return { app, token, ws, stub, assign, list, answer, judges: () => judges, interpretations: () => interpretations };
  }

  it("review reassignment retires pending question on old deal", async () => {
    const r = await reviewSetup();
    expect((await r.assign("deal_b", 2n)).body.receipt.status).toBe("RECEIPT_STATUS_APPLIED");
    expect((await r.list()).map((q) => q.dealId)).not.toContain("deal_a");
  });

  it("review assignment receipt replay consumes one judgement", async () => {
    const r = await reviewSetup();
    expect((await r.assign("deal_a", 1n)).body.receipt.status).toBe("RECEIPT_STATUS_APPLIED");
    expect(r.judges()).toBe(1);
  });

  it("review answer receipt replay consumes one interpretation", async () => {
    const r = await reviewSetup();
    const first = await r.answer();
    expect(first.status).toBe(200);
    expect((await r.answer()).body).toEqual(first.body);
    expect(r.interpretations()).toBe(1);
  });

  it("review reopened chat stops asking after confirmed win", async () => {
    const r = await reviewSetup(DealStage.WON);
    expect((await r.answer()).status).toBe(200);
    expect((await r.list())[0]?.needsWonConfirm).toBe(true);
    const changed = await call<{ deal: { stage: string } }>(r.app, "POST", "/v1/deals/deal_a/stage", {
      token: r.token,
      json: { mutation: { workspaceId: r.ws, entityId: "deal_a", clientMutationId: "confirm_win", baseRevision: "1" }, stage: "DEAL_STAGE_WON" },
    });
    expect(changed.body.deal.stage).toBe("DEAL_STAGE_WON");
    expect((await r.list())[0]?.needsWonConfirm ?? false).toBe(false);
  });

  it("review expired quote absent from answer receipt replay", async () => {
    const r = await reviewSetup();
    expect(JSON.stringify((await r.answer()).body)).toContain("下週送審");
    await runInDurableObject(r.stub, (_, state) => {
      purgeExpiredProgressAskQuotes(state.storage.sql as unknown as SqlExecutor, "2099-01-01T00:00:00.000Z");
    });
    expect(JSON.stringify(await r.list())).not.toContain("下週送審");
    expect(JSON.stringify((await r.answer()).body)).not.toContain("下週送審");
  });

  it("review mail excerpt is not a meeting quote", async () => {
    const r = await reviewSetup(DealStage.NEGOTIATION, true);
    const [q] = await r.list();
    expect(q?.source).not.toMatchObject({ draftId: "draft_a", quote: "報價要附在信裡" });
  });

  it("review v42 retains profile and progress", async () => {
    const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(uniqueWorkspace()));
    const data = await runInDurableObject(stub, (_, state) => {
      const sql = state.storage.sql as unknown as SqlExecutor;
      for (const row of sql.exec("SELECT name FROM sqlite_master WHERE type='table'").toArray() as { name: string }[]) {
        sql.exec(`DROP TABLE "${row.name}"`);
      }
      const before = migrate(sql, 42);
      seedBrandAndDeal(sql, "brand_a", "deal_a", DealStage.PROPOSAL);
      sql.exec("INSERT INTO user_profile(id,company,updated_at) VALUES (1,'example','2026-12-28')");
      sql.exec("INSERT INTO deal_progress(deal_id,item_id,done,note,revision,recorded_at) VALUES ('deal_a','proposal_and_quote_sent',1,'舊筆記',2,'2026-12-28T00:00:00.000Z')");
      const after = migrate(sql);
      return [before, after, sql.exec("SELECT company FROM user_profile").one(), dealProgress(sql, "deal_a").entries[0]?.note];
    });
    expect(data).toEqual([42, 44, { company: "example" }, "舊筆記"]);
  });

  it("review async quota settles and denial prevents model usage", async () => {
    const r = await reviewSetup();
    const events = await runInDurableObject(r.stub, async (_, state) => {
      const sql = state.storage.sql as unknown as SqlExecutor;
      const log: string[] = [];
      sql.exec("INSERT INTO draft (draft_id,recording_id,brand_id,deal_id,state,framework_json,transcript_meta_json,revision,created_at) VALUES ('draft_b','rec_b','brand_a','deal_b',1,'{}','{}',1,'2026-12-29T03:00:00.000Z')");
      for (const ok of [false, true]) {
        await tryAutoEvaluateDraftInDo({
          sql, workspaceId: WorkspaceId.parse(r.ws)!, draftId: "draft_b", nowMs: Date.now(),
          transaction: (f) => state.storage.transactionSync(f),
          llm: createFakeProviders({
            llm: {
              usage: { promptTokens: 100, completionTokens: 50, totalTokens: 150 },
              judgeProgressAsk: () => { log.push("judge"); return { ask: false, reasonCode: "already_covered" }; },
            },
          }).llm,
          quota: {
            spend: async (tokens) => { log.push(tokens > 0 ? "spend" : "zero"); return ok ? "2026-12-30" : null; },
            settle: async (_, __, actual) => { log.push("settle:" + actual); },
          },
        });
      }
      return log;
    });
    expect(events).toEqual(["spend", "spend", "judge", "settle:150"]);
  });

  it("old answer cannot mutate the replacement deal", async () => {
    const r = await reviewSetup();
    expect((await r.assign("deal_b", 2n)).body.receipt.status).toBe("RECEIPT_STATUS_APPLIED");
    const reply = await r.answer();
    const deal = await call<{ deal: { stage: string } }>(r.app, "GET", "/v1/deals/deal_b", { token: r.token });
    expect(deal.body.deal.stage).toBe("DEAL_STAGE_PROPOSAL");
    expect(reply.body).not.toMatchObject({ receipt: { status: "RECEIPT_STATUS_APPLIED" } });
  });

  it("confirmed deal result no longer asks to mark won", async () => {
    const r = await reviewSetup(DealStage.WON);
    expect((await r.answer()).status).toBe(200);
    const changed = await call<{ deal: { stage: string } }>(r.app, "POST", "/v1/deals/deal_a/stage", {
      token: r.token,
      json: { mutation: { workspaceId: r.ws, entityId: "deal_a", clientMutationId: "confirm_win", baseRevision: "1" }, stage: "DEAL_STAGE_WON" },
    });
    expect(changed.body.deal.stage).toBe("DEAL_STAGE_WON");
    const [q] = await r.list();
    expect(q?.needsWonConfirm ?? false).toBe(false);
    expect(JSON.stringify(q)).not.toContain("要標成成交嗎");
  });

  it("assignment receipt cannot acknowledge an answer", async () => {
    const r = await reviewSetup();
    const [q] = await r.list();
    const res = await call(r.app, "POST", "/v1/progress-asks/" + q!.questionId + "/answer", {
      token: r.token,
      json: {
        mutation: { workspaceId: r.ws, clientMutationId: "assign_1", entityId: q!.questionId, baseRevision: "1" },
        chosenIntent: "PROGRESS_ASK_INTENT_DONE",
      },
    });
    expect(res.status).toBe(409);
  });

  it("undo after moving draft cannot resurrect an unanswerable old question", async () => {
    const r = await reviewSetup();
    const [q] = await r.list();
    expect((await r.answer()).status).toBe(200);
    expect((await r.assign("deal_b", 2n)).body.receipt.status).toBe("RECEIPT_STATUS_APPLIED");
    await call(r.app, "POST", "/v1/progress-asks/" + q!.questionId + "/undo", {
      token: r.token,
      json: { mutation: { workspaceId: r.ws, clientMutationId: "undo_old", entityId: q!.questionId, baseRevision: "2" } },
    });
    expect(await r.list()).not.toContainEqual(expect.objectContaining({
      dealId: "deal_a",
      status: "PROGRESS_ASK_STATUS_ASKED",
    }));
  });

  it("answered history on the old deal does not suppress a newly judged question on the new deal", async () => {
    const r = await reviewSetup();
    const [old] = await r.list();
    expect((await r.answer()).body).toMatchObject({ receipt: { status: "RECEIPT_STATUS_APPLIED" } });
    expect((await r.assign("deal_b", 2n)).body.receipt.status).toBe("RECEIPT_STATUS_APPLIED");
    expect(r.judges()).toBe(2);
    const questions = await r.list();
    expect(questions).toContainEqual(expect.objectContaining({
      dealId: "deal_a", questionId: old!.questionId, status: "PROGRESS_ASK_STATUS_ANSWERED",
    }));
    expect(questions).toContainEqual(expect.objectContaining({
      dealId: "deal_b", status: "PROGRESS_ASK_STATUS_ASKED",
    }));
    expect(new Set(questions.map((q) => q.questionId)).size).toBe(2);
  });

  it("a judgement finishing after the draft moved away saves no question on the old deal", async () => {
    const r = await reviewSetup();
    await runInDurableObject(r.stub, async (_, state) => {
      const sql = state.storage.sql as unknown as SqlExecutor;
      sql.exec("INSERT INTO draft (draft_id,recording_id,brand_id,deal_id,state,framework_json,transcript_meta_json,revision,created_at) VALUES ('draft_b','rec_b','brand_a','deal_b',1,'{}','{}',1,'2026-12-29T03:00:00.000Z')");
      await tryAutoEvaluateDraftInDo({
        sql, workspaceId: WorkspaceId.parse(r.ws)!, draftId: "draft_b", nowMs: Date.parse("2026-12-30T03:00:00.000Z"),
        transaction: (f) => state.storage.transactionSync(f),
        llm: createFakeProviders({
          llm: {
            judgeProgressAsk: () => {
              sql.exec("UPDATE draft SET deal_id = 'deal_a' WHERE draft_id = 'draft_b'");
              return {
                ask: true, trigger: "post_meeting", itemId: "seal_process_timeline", topicKey: "seal",
                question: "用印了嗎？", reason: "要簽約", options: { done: "用了", notYet: "還沒", skip: "不用" },
                targetStage: DealStage.NEGOTIATION, sourceExcerpt: "", todoText: "用印", todoDueDate: "",
              };
            },
          },
        }).llm,
      });
    });
    expect((await r.list()).map((q) => q.dealId)).not.toContain("deal_b");
  });

  it("a judgement finishing after the draft was deleted saves no question", async () => {
    const r = await reviewSetup();
    await runInDurableObject(r.stub, async (_, state) => {
      const sql = state.storage.sql as unknown as SqlExecutor;
      sql.exec("INSERT INTO draft (draft_id,recording_id,brand_id,deal_id,state,framework_json,transcript_meta_json,revision,created_at) VALUES ('draft_b','rec_b','brand_a','deal_b',1,'{}','{}',1,'2026-12-29T03:00:00.000Z')");
      await tryAutoEvaluateDraftInDo({
        sql, workspaceId: WorkspaceId.parse(r.ws)!, draftId: "draft_b", nowMs: Date.parse("2026-12-30T03:00:00.000Z"),
        transaction: (f) => state.storage.transactionSync(f),
        llm: createFakeProviders({
          llm: {
            judgeProgressAsk: () => {
              applyPrivateDeletion(sql, "rec_b", { entityId: "rec_b", clientMutationId: "del_b" }, "draft_only");
              return {
                ask: true, trigger: "post_meeting", itemId: "seal_process_timeline", topicKey: "seal",
                question: "用印了嗎？", reason: "要簽約", options: { done: "用了", notYet: "還沒", skip: "不用" },
                targetStage: DealStage.NEGOTIATION, sourceExcerpt: "", todoText: "用印", todoDueDate: "",
              };
            },
          },
        }).llm,
      });
    });
    expect((await r.list()).map((q) => q.dealId)).not.toContain("deal_b");
  });
});
