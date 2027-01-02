import { env, runDurableObjectAlarm, runInDurableObject } from "cloudflare:test";
import { vi } from "vitest";

import { DIRECTORY_OBJECT_NAME } from "../src/directory-do";
import { FIXED_DRAFT_PLAN } from "../src/providers/llm";
import { createFakeProviders } from "../src/providers/index";
import { call, createDeal, createDraft, makeApp, tokenFor, uniqueWorkspace, type BrandJson } from "./support";

/** 今天是 2030-03-10（台北）。遠在未來：miniflare 不會自己響鬧鐘，只有測試觸發。 */
export const at = (taipei: string): number => Date.parse(`${taipei}+08:00`);
export const TODAY = "2030-03-10";

export interface BriefItemJson {
  itemId: string;
  dealId: string;
  brandId: string;
  brandName: string;
  dealName: string;
  reason: string;
  nextStep: string;
  todo?: { todoId: string; text: string; state: string };
}

export interface BriefJson {
  day: string;
  items?: BriefItemJson[];
  snoozedTodoIds?: string[];
}

export interface Pick {
  readonly dealId: string;
  readonly reason: string;
  readonly nextStep: string;
  readonly todoId?: string;
  readonly counterpartNoReply?: boolean;
  readonly nextStepCounterpartNoReply?: boolean;
}

/** 假上游的模型：`reply` 回挑哪幾張；`null`＝上游 500。每次呼叫的使用者訊息都記下來。 */
export function stubModel(reply: (user: string) => readonly Pick[] | null | Promise<readonly Pick[] | null>) {
  const prompts: string[] = [];
  vi.stubGlobal("fetch", async (_input: RequestInfo | URL, init?: RequestInit) => {
    const { messages } = JSON.parse(String(init?.body)) as { messages: { content: string }[] };
    const user = messages[1]?.content ?? "";
    prompts.push(user);
    const items = await reply(user);
    if (items === null) return new Response("boom", { status: 500 });
    const ack = (user.split("\n").at(-1) ?? "").replace("核對碼：", "");
    const content = JSON.stringify({ items, ack });
    const events = [
      { choices: [{ delta: { content } }] },
      { choices: [], usage: { prompt_tokens: 100, completion_tokens: 20, total_tokens: 120 } },
    ];
    const body = `${events.map((event) => `data: ${JSON.stringify(event)}\n\n`).join("")}data: [DONE]\n\n`;
    return new Response(body, { status: 200, headers: { "content-type": "text/event-stream" } });
  });
  return { prompts };
}

export async function setup() {
  const app = makeApp();
  const workspace = uniqueWorkspace("ws_brief");
  const token = await tokenFor(workspace, undefined, 30 * 24 * 60 * 60);
  let sequence = 0;
  const next = () => `cm_brief_${(sequence += 1)}`;
  const mutation = (entityId: string, clientMutationId = next(), baseRevision = "0") => ({
    workspace_id: workspace,
    client_mutation_id: clientMutationId,
    entity_id: entityId,
    base_revision: baseRevision,
  });
  const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(workspace));
  return {
    app,
    workspace,
    token,
    stub,
    mutation,
    /** 一家品牌＋一個商機。 */
    async deal(brandName: string, dealName: string) {
      const brand = await call<BrandJson>(app, "POST", "/v1/brands", { token, json: { request_id: `req_${next()}`, display_name: brandName } });
      const deal = await createDeal(app, token, workspace, next(), dealName, brand.body.brandId);
      return { dealId: deal.dealId, brandId: brand.body.brandId, brandName, dealName };
    },
    /** 同一個品牌再開一個商機。 */
    async addDeal(brandId: string, dealName: string) {
      return (await createDeal(app, token, workspace, next(), dealName, brandId)).dealId;
    },
    async stage(dealId: string, stage: string) {
      const snapshot = await call<{ deal: { revision: string } }>(app, "GET", `/v1/deals/${dealId}`, { token });
      const result = await call(app, "POST", `/v1/deals/${dealId}/stage`, {
        token,
        json: { mutation: mutation(dealId, next(), snapshot.body.deal.revision), stage },
      });
      if (result.status !== 200) throw new Error(`改階段失敗 ${result.status} ${JSON.stringify(result.body)}`);
    },
    async expectedClose(dealId: string, date: string) {
      const result = await call(app, "POST", `/v1/deals/${dealId}/expected-close`, { token, json: { mutation: mutation(dealId), date } });
      if (result.status !== 200) throw new Error(`定成交日失敗 ${result.status} ${JSON.stringify(result.body)}`);
    },
    nextAlarm: () => runInDurableObject(stub, (_instance, state) => state.storage.getAlarm()),
    setAlarm: (ms: number) => runInDurableObject(stub, (_instance, state) => state.storage.setAlarm(ms)),
    /** 一場整理好的通話，逐字稿整理出的結論帶著 `secret`。 */
    async privateCall(deal: { dealId: string; brandId: string }, recordingId: string, secret: string) {
      const plan = { ...FIXED_DRAFT_PLAN, dealId: deal.dealId, summary: { conclusion: `${secret}結論`, points: [] }, pending: [], todos: [], letters: [], evidence: [] };
      await createDraft(makeApp({ providers: createFakeProviders({ llm: { plan } }) }), token, recordingId, deal.brandId);
    },
    async deletePrivate(recordingId: string, deletionId: string) {
      const result = await call(app, "POST", `/v1/recordings/${recordingId}/private-deletion`, {
        token,
        json: { mutation: mutation(recordingId, deletionId) },
      });
      if (result.status !== 200) throw new Error(`刪私人通話失敗 ${result.status} ${JSON.stringify(result.body)}`);
    },
    async useUpQuota(nowMs: number) {
      const directory = env.DIRECTORY.get(env.DIRECTORY.idFromName(DIRECTORY_OBJECT_NAME));
      const limit = Number(env.LLM_TOKENS_PER_DAY);
      await directory.spend({ audioMs: 0, tokens: limit, audioLimitMs: 0, tokenLimit: limit, nowMs });
    },
    async note(dealId: string, text: string, occurredOn: string) {
      const result = await call(app, "POST", `/v1/deals/${dealId}/notes`, { token, json: { mutation: mutation(dealId), text, occurred_on: occurredOn } });
      if (result.status !== 200 && result.status !== 201) throw new Error(`寫紀錄失敗 ${result.status}`);
    },
    async todo(dealId: string, text: string, dueDate: string, clientMutationId?: string) {
      const result = await call<{ todo: { todoId: string } }>(app, "POST", `/v1/deals/${dealId}/todos`, {
        token,
        json: { mutation: mutation(dealId, clientMutationId), text, due_date: dueDate },
      });
      if (result.status !== 200) throw new Error(`建待辦失敗 ${result.status} ${JSON.stringify(result.body)}`);
      return result.body.todo.todoId;
    },
    todoAction(todoId: string, kind: string, extra: Record<string, unknown> = {}) {
      return call(app, "POST", `/v1/todos/${todoId}/actions`, { token, json: { mutation: mutation(todoId, next(), "1"), kind, ...extra } });
    },
    async brief() {
      const result = await call<BriefJson>(app, "GET", "/v1/brief", { token });
      if (result.status !== 200) throw new Error(`讀今天先追失敗 ${result.status} ${JSON.stringify(result.body)}`);
      return result.body;
    },
    act(itemId: string, kind: "SNOOZE" | "REMOVE", extra: Record<string, unknown> = {}, clientMutationId = next()) {
      return call<{ status?: string; error?: { code: string } }>(app, "POST", `/v1/brief/items/${itemId}/actions`, {
        token,
        json: { mutation: mutation(itemId, clientMutationId), kind: `MORNING_BRIEF_ACTION_KIND_${kind}`, ...extra },
      });
    },
    alarm: () => runDurableObjectAlarm(stub),
  };
}

export type Context = Awaited<ReturnType<typeof setup>>;

/** 前一晚打開過首頁（排好隔天 06:30 那次）→ 06:30 整理 → 早上 8 點。 */
export async function overnight(context: Context, day = TODAY): Promise<void> {
  const previous = new Date(Date.parse(`${day}T00:00:00Z`) - 86_400_000).toISOString().slice(0, 10);
  vi.setSystemTime(at(`${previous}T22:00:00`));
  await context.brief();
  vi.setSystemTime(at(`${day}T06:30:05`));
  await context.alarm();
  vi.setSystemTime(at(`${day}T08:00:00`));
}
