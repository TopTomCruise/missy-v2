import fc from "fast-check";
import { describe, expect, it } from "vitest";

import { createFakeProviders } from "../src/providers/index";
import {
  call,
  createDraft,
  makeApp,
  quotaDays,
  resetGlobalUsage,
  tokenFor,
  uniqueWorkspace,
  type CallResult,
  type DraftJson,
  type ReceiptJson,
  type TodoJson,
} from "./support";

const RECORDING = "rec_qinghe_20261211";
const REPLY_TEXT = "這週五前";
const DUE_DATE = "2026-12-14";
/** 隨機序列固定種子：同一個種子跑出同一批延遲與重放順序，失敗案例回報才有意義。 */
const PROBE_SEED = 151_151;
const PROBE_RUNS = 12;

const sleep = (ms: number): Promise<void> => new Promise((resolve) => setTimeout(resolve, ms));

/** 全域每日額度（DirectoryDO）目前累計的 Token；跨日桶加總，跑到一半跨午夜也不會少算。 */
async function spentTokens(): Promise<number> {
  const days = await quotaDays();
  return days.reduce((total, day) => total + day.tokens, 0);
}

async function getDraft(app: ReturnType<typeof makeApp>, token: string, draftId: string): Promise<DraftJson> {
  const result = await call<DraftJson>(app, "GET", `/v1/drafts/${draftId}`, { token });
  expect(result.status).toBe(200);
  return result.body;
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
    reply_text: REPLY_TEXT,
    replied_at: "2026-12-11T10:00:00Z",
    timezone: "Asia/Taipei",
  };
}

interface PausableReply {
  readonly providers: ReturnType<typeof createFakeProviders>;
  /** 目前被叫過幾次模型——這就是「模型被叫幾次」的實測值。 */
  readonly calls: number[];
  /** 第 `pauseOn` 次模型呼叫已經進來，正停在原地等 `open()`。 */
  readonly reached: Promise<void>;
  readonly open: () => void;
}

/**
 * 可暫停的假模型：第 `pauseOn` 次呼叫停在原地，其他次照常回同一個期限。
 * 這樣「誰先寫入」只由測試排的順序決定，不靠真實延遲賭時序；`pauseOn = 0` 就是一般假模型。
 */
function pausableReply(pauseOn = 1): PausableReply {
  const calls: number[] = [];
  let open: () => void = () => undefined;
  const opened = new Promise<void>((resolve) => {
    open = resolve;
  });
  let arrived: () => void = () => undefined;
  const reached = new Promise<void>((resolve) => {
    arrived = resolve;
  });
  const providers = createFakeProviders({
    llm: {
      async todoReply() {
        calls.push(calls.length + 1);
        if (pauseOn > 0 && calls.length === pauseOn) {
          arrived();
          await opened;
        }
        return { dueDate: DUE_DATE };
      },
    },
  });
  return { providers, calls, reached, open };
}

let singleCharge: number | null = null;

/**
 * 參考值：同一份草稿夾具、同一句回覆，走正常路徑只送一次會扣多少 Token。
 * 期望值取自另一條路徑量到的數字，不是照著 app.ts 的算式再算一次（那會變成同義反覆）。
 */
async function singleMutationCharge(): Promise<number> {
  if (singleCharge !== null) return singleCharge;
  const workspace = uniqueWorkspace("ws_probe_ref");
  const token = await tokenFor(workspace);
  const app = makeApp({ providers: pausableReply(0).providers });
  const draft = await createDraft(app, token, RECORDING);
  const todo = draft.todos[0];
  if (todo === undefined) throw new Error("草稿沒有待辦");

  await resetGlobalUsage();
  const receipt = await call<ReceiptJson>(app, "POST", `/v1/todos/${todo.todoId}/actions`, {
    token,
    json: replyBody(workspace, todo, "cm_probe_reference"),
  });
  expect(receipt.body.status).toBe("RECEIPT_STATUS_APPLIED");
  const spent = await spentTokens();
  await resetGlobalUsage();
  singleCharge = spent;
  return spent;
}

interface ConcurrentObservation {
  /** 先送出的那一筆。 */
  readonly first: CallResult<ReceiptJson>;
  /** 模型還沒回來時重送的同一個 client_mutation_id。 */
  readonly second: CallResult<ReceiptJson>;
  /** 第二筆晚一點用同一個 client_mutation_id 再送一次：這才是手機看到「處理中」之後做的事。 */
  readonly retried: CallResult<ReceiptJson>;
  readonly modelCalls: number;
  /** 這兩筆都收工之後，全域額度多了多少 Token。 */
  readonly tokens: number;
  readonly revision: string;
  readonly due: { state: string; source?: string; dueDate?: string } | undefined;
}

/**
 * 序列（票 #151 探針，票 #164 修好後的行為）：
 * 送第一筆 → 它停在模型呼叫中 → 送同一個 client_mutation_id 的第二筆（回「處理中」，不做事）
 * → 放行第一筆 → 手機拿同一個 id 再送一次（拿到第一筆那張回執）。
 * 全程只走既有的 HTTP 端點，不動產品程式。
 */
async function concurrentReply(): Promise<ConcurrentObservation> {
  const probe = pausableReply();
  const workspace = uniqueWorkspace("ws_probe");
  const token = await tokenFor(workspace);
  const app = makeApp({ providers: probe.providers });
  const draft = await createDraft(app, token, RECORDING);
  const todo = draft.todos[0];
  if (todo === undefined) throw new Error("草稿沒有待辦");
  const body = replyBody(workspace, todo, "cm_probe_concurrent");
  const url = `/v1/todos/${todo.todoId}/actions`;

  await resetGlobalUsage();
  const pending = call<ReceiptJson>(app, "POST", url, { token, json: body });
  await probe.reached;
  const second = await call<ReceiptJson>(app, "POST", url, { token, json: body });
  probe.open();
  const first = await pending;
  // 手機收到「處理中」不會把字丟掉，也不會換一個 id：等到第一筆寫完就用同一個 id 再送。
  const retried = await call<ReceiptJson>(app, "POST", url, { token, json: body });
  const tokens = await spentTokens();

  const after = (await getDraft(app, token, draft.draftId)).todos.find((item) => item.todoId === todo.todoId);
  return {
    first,
    second,
    retried,
    modelCalls: probe.calls.length,
    tokens,
    revision: after?.revision ?? "",
    due: after?.due,
  };
}

describe("同一個 client_mutation_id 同時抵達的改期限回覆（票 #151 探針 → 票 #164）", () => {
  // 探針重現的是「查回執 → 叫模型／扣額度 → 寫回執」之間的空窗。修好之後：
  // 第二筆看到處理中的記號就不做事，回可重試的「處理中」；同一個 id 再送就拿到第一筆那張回執。
  it("同時抵達時模型只該叫一次、額度只該扣一次，第二筆拿到跟第一筆相同的結果（票 #164）", async () => {
    const reference = await singleMutationCharge();
    const observed = await concurrentReply();

    // 第一筆照常做完。
    expect(observed.first.status).toBe(200);
    expect(observed.first.body.status).toBe("RECEIPT_STATUS_APPLIED");
    // 量一：全域額度變化。修好之前是 40030（單次 20015 的兩倍），期望等於單次。
    expect(observed.tokens).toBe(reference);
    // 量二：模型呼叫次數。修好之前是 2 次。
    expect(observed.modelCalls).toBe(1);
    // 第二筆不是被拒絕：明確的「處理中」，手機據此自動重試同一個 id。
    expect(observed.second.status).toBe(409);
    expect((observed.second.body as unknown as { error: { code: string } }).error.code).toBe("mutation_in_progress");
    // 重試拿到第一筆那張回執：同一個 appliedAt、同一個 revision。
    expect(observed.retried.status).toBe(200);
    expect(observed.retried.body).toEqual(observed.first.body);
  });

  it("同一序列下資料與回執仍只寫一次：版本只前進一次、期限只寫一次", async () => {
    const observed = await concurrentReply();

    expect(observed.first.body.status).toBe("RECEIPT_STATUS_APPLIED");
    // 量三：版本只前進一次（1 → 2），不是兩次。
    expect(observed.revision).toBe("2");
    // 量四：重送拿回同一張回執（同一個 appliedAt、同一個 revision）。
    expect(observed.first.body).toEqual(observed.retried.body);
    // 期限只寫一次，來源是這次回覆。
    expect(observed.due).toMatchObject({
      state: "TODO_DUE_STATE_FIXED",
      source: "TODO_DUE_SOURCE_AGENT_FROM_USER_REPLY",
      dueDate: DUE_DATE,
    });
  });

  it(`改變延遲與重放順序跑一批序列仍然只算一次（${PROBE_RUNS} 條，seed ${PROBE_SEED}）`, async () => {
    const reference = await singleMutationCharge();
    await fc.assert(
      fc.asyncProperty(
        fc.integer({ min: 0, max: 20 }),
        fc.integer({ min: 0, max: 20 }),
        // 重放抵達的時機：模型呼叫中，或第一筆完全收工之後。
        fc.boolean(),
        async (firstDelayMs, secondDelayMs, replayDuringModel) => {
          const calls: number[] = [];
          let open: () => void = () => undefined;
          const opened = new Promise<void>((resolve) => {
            open = resolve;
          });
          let arrived: () => void = () => undefined;
          const reached = new Promise<void>((resolve) => {
            arrived = resolve;
          });
          const providers = createFakeProviders({
            llm: {
              async todoReply() {
                const index = calls.length;
                calls.push(index + 1);
                // 只有「模型呼叫中重放」的那一條會把第一筆停住：重放一定撞在模型裡面，
                // 不靠機器快慢賭時序。兩次呼叫的延遲仍然不同，誰先寫入由它決定。
                if (replayDuringModel && index === 0) {
                  arrived();
                  await opened;
                }
                await sleep(index === 0 ? firstDelayMs : secondDelayMs);
                return { dueDate: DUE_DATE };
              },
            },
          });
          const workspace = uniqueWorkspace("ws_probe_fc");
          const token = await tokenFor(workspace);
          const app = makeApp({ providers });
          const draft = await createDraft(app, token, RECORDING);
          const todo = draft.todos[0];
          if (todo === undefined) throw new Error("草稿沒有待辦");
          const body = replyBody(workspace, todo, "cm_probe_sequence");
          const url = `/v1/todos/${todo.todoId}/actions`;

          await resetGlobalUsage();
          const pending = call<ReceiptJson>(app, "POST", url, { token, json: body });
          let first: Awaited<typeof pending>;
          let second: Awaited<typeof pending>;
          let blockedStatus = 0;
          if (replayDuringModel) {
            await reached;
            // 重放一定撞在模型裡：先拿到「處理中」才放行第一筆，不跟真實排程賭誰先跑。
            blockedStatus = (await call<ReceiptJson>(app, "POST", url, { token, json: body })).status;
            open();
            first = await pending;
            // 手機收到「處理中」不換 id：第一筆寫完之後再送一次，拿回同一張回執。
            second = await call<ReceiptJson>(app, "POST", url, { token, json: body });
          } else {
            first = await pending;
            second = await call<ReceiptJson>(app, "POST", url, { token, json: body });
          }
          const tokens = await spentTokens();

          // 模型與額度只算一次，不隨抵達時序重複（修好之前每一條重放都是 2 次）。
          expect(calls.length).toBe(1);
          expect(tokens).toBe(reference);
          expect(first.status).toBe(200);
          expect(first.body.status).toBe("RECEIPT_STATUS_APPLIED");
          expect(second.status).toBe(200);
          expect(second.body.status).toBe("RECEIPT_STATUS_APPLIED");
          // 資料與回執在每一條序列上仍只寫一次、拿到同一張。
          expect(first.body).toEqual(second.body);
          // 撞在模型裡的那一筆是「處理中」，不是又做一次。
          if (replayDuringModel) expect(blockedStatus).toBe(409);
        },
      ),
      { numRuns: PROBE_RUNS, seed: PROBE_SEED },
    );
  });
});
