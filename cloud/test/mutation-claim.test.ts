import { env, runInDurableObject } from "cloudflare:test";
import { describe, expect, it } from "vitest";

import { SummarizeFailure } from "../../contract/gen/ts/missy/v2/summarization_pb.js";
import type { LlmClient } from "../src/providers/llm";
import { FIXED_DRAFT_PLAN } from "../src/providers/llm";
import { createFakeProviders } from "../src/providers/index";
import {
  call,
  createDraft,
  draftRequestJson,
  letterOfChannel,
  makeApp,
  quotaDays,
  resetGlobalUsage,
  tokenFor,
  uniqueWorkspace,
  type CallResult,
  type DraftJson,
  type LetterJson,
  type ReceiptJson,
  type TodoJson,
} from "./support";

/**
 * 票 #164：同一個動作同時送兩次時，模型與額度只算一次。
 *
 * 「先查回執 → 叫模型／扣額度 → 寫回執」的每一條路徑都共用同一個機制：
 * 雲端先用一次原子寫入搶下「處理中」的記號，第二筆看到記號就什麼都不做、
 * 回可重試的 `mutation_in_progress`；第一筆寫完之後，同一個 id 再送就拿到它那一次的結果。
 */

const RECORDING = "rec_claim";
/** 手機問「好了沒」的間隔：與接手期限（5 分鐘）分開，所以幾秒就問得到結果。 */
const CLAIM_POLL_MS = 1_000;
const DUE_DATE = "2026-12-14";
const ASK = "shorter";

/** 全域每日額度（DirectoryDO）加總：跨日桶加總，跑到一半跨午夜也不會少算。 */
async function tokensSpent(): Promise<number> {
  const days = await quotaDays();
  return days.reduce((total, day) => total + day.tokens, 0);
}

interface Pausable {
  readonly llm: LlmClient;
  /** 目前被叫過幾次模型——這就是「模型被叫幾次」的實測值。 */
  readonly calls: number[];
  /** 第 `pauseOn` 次模型呼叫已經進來，正停在原地等 `open()`。 */
  readonly reached: Promise<void>;
  readonly open: () => void;
}

/**
 * 可暫停的假模型：第 `pauseOn` 次呼叫停在原地，其餘照常。
 * 停住的那一次代表「處理到一半」（雲端已經搶下記號、還沒寫結果），
 * 第二筆一定撞在這個窗口裡，不靠機器快慢賭時序。
 */
function pausable(kind: "rewrite" | "draft" | "todoReply", pauseOn = 1): Pausable {
  const base = createFakeProviders().llm;
  const calls: number[] = [];
  let open: () => void = () => undefined;
  const opened = new Promise<void>((resolve) => {
    open = resolve;
  });
  let arrived: () => void = () => undefined;
  const reached = new Promise<void>((resolve) => {
    arrived = resolve;
  });
  const gate = async <T>(run: () => T): Promise<T> => {
    calls.push(calls.length + 1);
    if (pauseOn > 0 && calls.length === pauseOn) {
      arrived();
      await opened;
    }
    return run();
  };
  const llm: LlmClient =
    kind === "rewrite"
      ? {
          draft: base.draft,
          rewrite: async () => ({ ok: true, value: await gate(() => ({ proposedText: "短一點的主旨" })) }),
          todoReply: base.todoReply,
          dealUpdate: base.dealUpdate,
          chat: base.chat,
          brandImport: base.brandImport,
          importOpportunities: base.importOpportunities,
        }
      : kind === "draft"
        ? {
            draft: async () => ({ ok: true, value: await gate(() => FIXED_DRAFT_PLAN) }),
            rewrite: base.rewrite,
            todoReply: base.todoReply,
            dealUpdate: base.dealUpdate,
            chat: base.chat,
            brandImport: base.brandImport,
            importOpportunities: base.importOpportunities,
          }
        : {
            draft: base.draft,
            rewrite: base.rewrite,
            todoReply: async () => ({ ok: true, value: await gate(() => ({ dueDate: DUE_DATE })) }),
            dealUpdate: base.dealUpdate,
            chat: base.chat,
            brandImport: base.brandImport,
            importOpportunities: base.importOpportunities,
          };
  return { llm, calls, reached, open };
}

function appWith(paused: Pausable): ReturnType<typeof makeApp> {
  const base = createFakeProviders();
  return makeApp({ providers: { stt: base.stt, llm: paused.llm, judgement: base.judgement } });
}

async function claimRows(workspace: string): Promise<{ claimKey: string; operation: string; resultJson: string | null }[]> {
  const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(workspace));
  return runInDurableObject(stub, (_instance, state) => {
    const rows = state.storage.sql
      .exec("SELECT claim_key, operation, result_json FROM mutation_claim ORDER BY claim_key")
      .toArray() as { claim_key: string; operation: string; result_json: string | null }[];
    return rows.map((row) => ({ claimKey: row.claim_key, operation: row.operation, resultJson: row.result_json }));
  });
}

async function putClaim(workspace: string, claimKey: string, operation: string, entityId: string, minutesAgo: number): Promise<void> {
  const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(workspace));
  const claimedAt = new Date(Date.now() - minutesAgo * 60_000).toISOString();
  await runInDurableObject(stub, (_instance, state) => {
    state.storage.sql.exec(
      "INSERT OR REPLACE INTO mutation_claim (claim_key, operation, entity_id, claimed_at, result_json) VALUES (?, ?, ?, ?, NULL)",
      claimKey,
      operation,
      entityId,
      claimedAt,
    );
  });
}

async function ageClaim(workspace: string, claimKey: string, minutes: number): Promise<void> {
  const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(workspace));
  const claimedAt = new Date(Date.now() - minutes * 60_000).toISOString();
  await runInDurableObject(stub, (_instance, state) => {
    state.storage.sql.exec("UPDATE mutation_claim SET claimed_at = ? WHERE claim_key = ?", claimedAt, claimKey);
  });
}

function inProgress(result: CallResult<unknown>): string | null {
  const body = result.body as { error?: { code?: string } };
  return result.status === 409 ? (body.error?.code ?? "") : null;
}

function replyBody(workspace: string, todo: TodoJson, clientMutationId: string): Record<string, unknown> {
  return {
    mutation: {
      workspace_id: workspace,
      client_mutation_id: clientMutationId,
      entity_id: todo.todoId,
      base_revision: todo.revision,
    },
    kind: "TODO_ACTION_KIND_REPLY",
    reply_text: "2026-12-14",
  };
}

// ---------------------------------------------------------------- 信稿 AI 改寫

/** 參考值：同一份草稿夾具、同一個請求，走正常路徑只送一次會扣多少 Token。 */
async function rewriteCharge(): Promise<number> {
  const workspace = uniqueWorkspace("ws_claim_rewrite_ref");
  const token = await tokenFor(workspace);
  const app = makeApp();
  const draft = await createDraft(app, token, `${RECORDING}_rewrite_ref`);
  const letter: LetterJson = letterOfChannel(draft, "EMAIL");
  await resetGlobalUsage();
  const single = await call<{ suggestionId: string }>(app, "POST", `/v1/letters/${letter.letterId}/rewrite`, {
    token,
    json: { field: "subject", ask: ASK, clientMutationId: "cm_claim_rewrite_ref" },
  });
  expect(single.status).toBe(201);
  return tokensSpent();
}

describe("信稿 AI 改寫同時送兩次（票 #164）", () => {
  it("模型只叫一次、額度只扣一份，第二筆先拿到處理中，再送拿到同一則建議", async () => {
    const model = pausable("rewrite");
    const reference = await rewriteCharge();
    const workspace = uniqueWorkspace("ws_claim_rewrite");
    const token = await tokenFor(workspace);
    const app = appWith(model);
    const draft = await createDraft(app, token, `${RECORDING}_rewrite`);
    const letter: LetterJson = letterOfChannel(draft, "EMAIL");
    const body = { field: "subject", ask: ASK, clientMutationId: "cm_claim_rewrite" };
    const url = `/v1/letters/${letter.letterId}/rewrite`;

    await resetGlobalUsage();
    const pending = call<{ suggestionId: string }>(app, "POST", url, { token, json: body });
    await model.reached;
    const second = await call<{ error: { code: string } }>(app, "POST", url, { token, json: body });
    model.open();
    const first = await pending;
    const retried = await call<{ suggestionId: string }>(app, "POST", url, { token, json: body });

    expect(first.status).toBe(201);
    // 模型與額度都只算一次（兩個數字都不隨抵達時序變）。
    expect(await tokensSpent()).toBe(reference);
    expect(model.calls).toHaveLength(1);
    // 第二筆不是被拒絕，是明確的「處理中」；同一個 id 再送拿回同一則建議。
    expect(inProgress(second)).toBe("mutation_in_progress");
    expect(retried.status).toBe(201);
    expect(retried.body.suggestionId).toBe(first.body.suggestionId);
  });

  it("沒有帶 clientMutationId 的舊版手機照舊：不搶記號，也不會因此被擋", async () => {
    const workspace = uniqueWorkspace("ws_claim_rewrite_legacy");
    const token = await tokenFor(workspace);
    const app = makeApp();
    const draft = await createDraft(app, token, `${RECORDING}_rewrite_legacy`);
    const letter: LetterJson = letterOfChannel(draft, "EMAIL");
    const first = await call<{ suggestionId: string }>(app, "POST", `/v1/letters/${letter.letterId}/rewrite`, {
      token,
      json: { field: "subject", ask: ASK },
    });
    const second = await call<{ suggestionId: string }>(app, "POST", `/v1/letters/${letter.letterId}/rewrite`, {
      token,
      json: { field: "subject", ask: ASK },
    });
    expect(first.status).toBe(201);
    expect(second.status).toBe(201);
    expect(second.body.suggestionId).not.toBe(first.body.suggestionId);
  });
});

// ---------------------------------------------------------------- 錄音產生草稿

/** 參考值：同一份請求走正常路徑只送一次會扣多少 Token。 */
async function draftCharge(): Promise<number> {
  const workspace = uniqueWorkspace("ws_claim_draft_ref");
  const token = await tokenFor(workspace);
  const app = makeApp();
  await resetGlobalUsage();
  const created = await call<DraftJson>(app, "POST", `/v1/recordings/${RECORDING}_draft_ref/draft`, {
    token,
    json: draftRequestJson(),
  });
  expect(created.status).toBe(201);
  return tokensSpent();
}

describe("錄音產生草稿同時送兩次（票 #164）", () => {
  it("模型只叫一次、額度只扣一份，第二筆先拿到處理中，再送拿到同一份草稿", async () => {
    const model = pausable("draft");
    const reference = await draftCharge();
    const workspace = uniqueWorkspace("ws_claim_draft");
    const token = await tokenFor(workspace);
    const app = appWith(model);
    const recordingId = `${RECORDING}_concurrent`;
    const url = `/v1/recordings/${recordingId}/draft`;
    const body = draftRequestJson();

    await resetGlobalUsage();
    const pending = call<DraftJson>(app, "POST", url, { token, json: body });
    await model.reached;
    const second = await call<{ error: { code: string } }>(app, "POST", url, { token, json: body });
    model.open();
    const first = await pending;
    const retried = await call<DraftJson>(app, "POST", url, { token, json: body });

    expect(first.status).toBe(201);
    expect(await tokensSpent()).toBe(reference);
    expect(model.calls).toHaveLength(1);
    expect(inProgress(second)).toBe("mutation_in_progress");
    expect(retried.status).toBe(200);
    expect(retried.body.draftId).toBe(first.body.draftId);
  });
});

// ---------------------------------------------------------------- 記號過期

describe("處理到一半當掉留下的記號會過期（票 #164）", () => {
  it("記號還新：回處理中；過了期限：同一個 id 重送仍能完成，不會永久卡住", async () => {
    let calls = 0;
    const providers = createFakeProviders({
      llm: {
        todoReply: () => {
          calls += 1;
          return { dueDate: DUE_DATE };
        },
      },
    });
    const workspace = uniqueWorkspace("ws_claim_stale");
    const token = await tokenFor(workspace);
    const app = makeApp({ providers });
    const draft = await createDraft(app, token, `${RECORDING}_stale`);
    const todo: TodoJson | undefined = draft.todos[0];
    if (todo === undefined) throw new Error("草稿沒有待辦");
    const body = replyBody(workspace, todo, "cm_claim_stale");
    const url = `/v1/todos/${todo.todoId}/actions`;

    // 上一次請求當掉了：記號留著、沒有結果（模擬「模型還沒回來就被砍」）。
    await putClaim(workspace, "cm_claim_stale", "todo_action", todo.todoId, 0);

    // 還在新鮮期內：不做事，回「處理中」與可以重試的時間。
    const blocked = await call<{ error: { code: string; retryAfterMs: number } }>(app, "POST", url, { token, json: body });
    expect(blocked.status).toBe(409);
    expect(blocked.body.error.code).toBe("mutation_in_progress");
    expect(blocked.body.error.retryAfterMs).toBeGreaterThan(0);
    // 記號新鮮時回的是「查詢間隔」，不是記號到期剩餘時間（那是接手期限，近 5 分鐘）。
    expect(blocked.body.error.retryAfterMs).toBeLessThanOrEqual(CLAIM_POLL_MS);
    expect(calls).toBe(0);

    // 過期：同一個 id 重送就接手做完，不會永久卡住。
    await ageClaim(workspace, "cm_claim_stale", 600);
    const done = await call<ReceiptJson>(app, "POST", url, { token, json: body });
    expect(done.status).toBe(200);
    expect(done.body.status).toBe("RECEIPT_STATUS_APPLIED");
    expect(done.body.revision).toBe("2");
    expect(calls).toBe(1);
  });
});

// ---------------------------------------------------------------- 第一筆失敗

describe("第一筆失敗：記號與預扣額度一起退回，重送可重做（票 #164）", () => {
  it("上游失敗回 502：額度退回 0、記號清掉，同一個 id 重送會真的再做一次", async () => {
    let calls = 0;
    let fail = true;
    const providers = createFakeProviders({
      llm: {
        todoReply: () => {
          calls += 1;
          if (fail) return SummarizeFailure.UPSTREAM_UNAVAILABLE;
          return { dueDate: DUE_DATE };
        },
      },
    });
    const workspace = uniqueWorkspace("ws_claim_refund");
    const token = await tokenFor(workspace);
    const app = makeApp({ providers });
    const draft = await createDraft(app, token, `${RECORDING}_refund`);
    const todo: TodoJson | undefined = draft.todos[0];
    if (todo === undefined) throw new Error("草稿沒有待辦");
    const body = replyBody(workspace, todo, "cm_claim_refund");
    const url = `/v1/todos/${todo.todoId}/actions`;

    await resetGlobalUsage();
    const failed = await call<{ error: { code: string } }>(app, "POST", url, { token, json: body });
    expect(failed.status).toBe(502);
    expect(failed.body.error.code).toBe("upstream_unavailable");
    // 預扣的額度跟著退回去：這一次沒有寫入，也不算錢。
    expect(await tokensSpent()).toBe(0);
    // 記號也清掉了：留著「處理中」的記號會讓重送一直被擋。
    expect((await claimRows(workspace)).filter((row) => row.resultJson === null)).toHaveLength(0);

    // 重送：同一個 id 真的再做一次。
    fail = false;
    const redone = await call<ReceiptJson>(app, "POST", url, { token, json: body });
    expect(redone.status).toBe(200);
    expect(redone.body.status).toBe("RECEIPT_STATUS_APPLIED");
    expect(calls).toBe(2);
    const charged = await tokensSpent();
    expect(charged).toBeGreaterThan(0);

    // 再送一次同一筆（已完成的記號）：不叫模型、不再扣。
    const replay = await call<ReceiptJson>(app, "POST", url, { token, json: body });
    expect(replay.status).toBe(200);
    expect(replay.body).toEqual(redone.body);
    expect(calls).toBe(2);
    expect(await tokensSpent()).toBe(charged);
  });
});

// ---------------------------------------------------------------- 改寫中斷

describe("改寫寫到一半中斷：建議與記號的完成在同一個交易（票 #164 退修）", () => {
  it("完成記號那一步失敗時不會留下孤兒建議，重送之後只留下一則", async () => {
    const workspace = uniqueWorkspace("ws_claim_rewrite_crash");
    const token = await tokenFor(workspace);
    const app = makeApp();
    const draft = await createDraft(app, token, `${RECORDING}_rewrite_crash`);
    const letter: LetterJson = letterOfChannel(draft, "EMAIL");
    const url = `/v1/letters/${letter.letterId}/rewrite`;
    const body = { field: "subject", ask: ASK, clientMutationId: "cm_claim_rewrite_crash" };
    const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(workspace));
    const sql = (statement: string) =>
      runInDurableObject(stub, (_instance, state) => state.storage.sql.exec(statement).toArray());
    const suggestionCount = async (): Promise<number> => (await sql("SELECT suggestion_id FROM suggestion")).length;

    // 模擬「建議已經寫進去、完成記號那一步才斷掉」：讓寫結果那一句失敗。
    await sql(
      "CREATE TRIGGER fail_completion BEFORE UPDATE OF result_json ON mutation_claim BEGIN SELECT RAISE(ABORT,'failed_completion'); END",
    );
    expect((await call(app, "POST", url, { token, json: body })).status).toBe(500);
    // 中斷不能留下半套：建議和「這一筆做完了」要嘛一起成立、要嘛都不成立。
    expect(await suggestionCount()).toBe(0);

    await sql("DROP TRIGGER fail_completion");
    const retried = await call<{ suggestionId: string }>(app, "POST", url, { token, json: body });
    expect(retried.status).toBe(201);
    expect(await suggestionCount()).toBe(1);
  });
});
