import fc from "fast-check";
import { describe, expect, it } from "vitest";

import { SummarizeFailure } from "../../contract/gen/ts/missy/v2/summarization_pb.js";
import { createOpenkodoLlmClient } from "../src/providers/openkodo";
import { echoed, TEST_CODE } from "./fake-upstream";
import { createFakeProviders } from "../src/providers/index";
import { whitelistedSpecs, ZdrEndpoint, type ZdrSpec } from "../src/providers/zdr";
import {
  call,
  createDraft,
  makeApp,
  quotaDays,
  resetGlobalUsage,
  tokenFor,
  uniqueWorkspace,
  type TodoJson,
} from "./support";

/**
 * 退修（PR #174 第一輪）：模型**已經回報用量**、內容卻不合格時，那份用量一定要記在帳上。
 *
 * 這一條守的是每日額度帳本：一次請模型讀懂期限、串流裡回了 `usage.total_tokens`，
 * 但內容解析不出期限（重試一次也一樣），請求回 502。如果這時把整筆預扣全退，
 * 「已經花掉的錢」就從帳本上消失——同一天再送一次就能再借一輪額度，實際成本翻倍。
 *
 * 期望：已回報的用量留在帳本（首筆之後帳本 > 0），第二筆因此被 429 擋下、不再叫模型；
 * 完全沒有回報用量的失敗仍可退回並重試（`mutation-claim.test.ts` 的 502 案例）。
 */

/** 全域每日額度（DirectoryDO）加總：跨日桶加總，跑到一半跨午夜也不會少算。 */
async function tokensSpent(): Promise<number> {
  const days = await quotaDays();
  return days.reduce((total, day) => total + day.tokens, 0);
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

/** 正式 OpenKodo adapter ＋ 本機假串流：內容解析不出來，但每一輪都回報 total_tokens 350。 */
function chargedMalformedModel(usagePerCall = 350) {
  const calls: number[] = [];
  const llm = createOpenkodoLlmClient(
    ZdrEndpoint.approve(whitelistedSpecs().find((spec) => spec.kind === "llm") as ZdrSpec),
    {
      apiKey: "fake",
      retryDelayMs: 0,
      fetch: async () => {
        calls.push(calls.length + 1);
        return new Response(
          [
            'data: {"choices":[{"delta":{"content":"{}"}}]}',
            "",
            `data: {"choices":[],"usage":{"total_tokens":${usagePerCall}}}`,
            "",
            "data: [DONE]",
            "",
            "",
          ].join("\n"),
        );
      },
    },
  );
  return { llm, calls };
}

describe("已回報的模型用量一定記帳（PR #174 退修）", () => {
  it("內容不合格的 502 不會把已花掉的用量退回，同一天再送一次被 429 擋下", async () => {
    const model = chargedMalformedModel();
    // 草稿先用正常的假供應商鋪好（草稿本身也會花額度），這條只量待辦回覆那一次。
    const setupApp = makeApp();
    const app = makeApp({ providers: { ...createFakeProviders(), llm: model.llm } });
    const workspace = uniqueWorkspace("ws_charge");
    const token = await tokenFor(workspace);
    const draft = await createDraft(setupApp, token, "rec_charge_bad");
    const todo = draft.todos[0];
    if (todo === undefined) throw new Error("草稿沒有待辦");
    const body = replyBody(workspace, todo, "cm_charge_bad");

    await resetGlobalUsage();
    // 日限剛好夠送一次（兩個名額都不夠第二次）。
    const bindings = { LLM_TOKENS_PER_DAY: "20019" };
    const failed = await call<{ error: { code: string } }>(app, "POST", `/v1/todos/${todo.todoId}/actions`, {
      token,
      bindings,
      json: body,
    });
    expect(failed.status).toBe(502);
    expect(failed.body.error.code).toBe("upstream_unavailable");
    // 三輪串流都回報了用量（adapter 的嘗試次數），三輪都要記帳。
    expect(model.calls).toHaveLength(3);
    const charged = await tokensSpent();
    expect(charged).toBe(1_050);

    // 同一個 id 再送：帳本已經有這一筆，額度不夠就不再叫模型。
    const again = await call<{ error: { code: string } }>(app, "POST", `/v1/todos/${todo.todoId}/actions`, {
      token,
      bindings,
      json: body,
    });
    expect({ status: again.status, calls: model.calls.length }).toEqual({ status: 429, calls: 3 });
  });

  it("完全沒有回報用量的 502 仍整筆退回，重送可以重做", async () => {
    let calls = 0;
    const providers = createFakeProviders({
      llm: {
        todoReply: () => {
          calls += 1;
          // 沒有回報用量的上游失敗：這種才整筆退回。
          return SummarizeFailure.UPSTREAM_UNAVAILABLE;
        },
      },
    });
    const app = makeApp({ providers });
    const workspace = uniqueWorkspace("ws_charge_refund");
    const token = await tokenFor(workspace);
    const draft = await createDraft(app, token, "rec_charge_plain");
    const todo = draft.todos[0];
    if (todo === undefined) throw new Error("草稿沒有待辦");
    const body = replyBody(workspace, todo, "cm_charge_plain");

    await resetGlobalUsage();
    const failed = await call(app, "POST", `/v1/todos/${todo.todoId}/actions`, { token, json: body });
    expect(failed.status).toBe(502);
    expect(await tokensSpent()).toBe(0);

    const retried = await call(app, "POST", `/v1/todos/${todo.todoId}/actions`, { token, json: body });
    expect(retried.status).toBe(502);
    expect(calls).toBe(2);
    expect(await tokensSpent()).toBe(0);
  });
});

/**
 * 同一根因第二次退修（PR #174 第二輪）：用量要在**一次模型呼叫的所有出口**都留得住。
 *
 * 上一輪只修好「正常收完 DONE、內容不合格」；串流先把 usage 送來、再用 error 事件或
 * 壞掉的 JSON 中斷時，那一筆已經花掉的用量還是被當成沒發生；`complete()` 成功時也只回
 * 最後一輪的 usage（第一輪 350 + 第二輪 350 只記 350）。這裡把「一次呼叫實際回報過的
 * 用量」當成一條規則：所有出口都帶跨輪累加值，`app.ts` 只認這個值。
 */

/** 一輪串流腳本：先寫下要送的事件，再由 [sseBody] 變成真的 SSE 位元組。 */
interface RoundScript {
  /** 這一輪的內容看不看得出期限（看得出＝這一輪會成功）。 */
  readonly usableContent: boolean;
  /** 完全不送內容（只有用量或錯誤）。 */
  readonly emptyContent: boolean;
  /** 這一輪回報的 total_tokens；0 ＝ 沒有 usage 事件。 */
  readonly usage: number;
  /** 送一個算不出 total 的 usage（格式不合）＝看得懂但算不出來。 */
  readonly malformedUsage: boolean;
  /** usage 先送還是內容先送。 */
  readonly usageFirst: boolean;
  /** usage 跟誰在同一個事件：自己一個、跟內容同一個、或跟 error 同一個（ending 不是 error 時視同自己一個）。 */
  readonly usagePlacement: "own" | "with_content" | "with_error";
  /** 串流怎麼結束：正常 DONE、上游 error 事件、壞掉的 JSON、或直接斷線（沒有 DONE）。 */
  readonly ending: "done" | "error" | "bad_json" | "eof";
}

const USABLE_CONTENT = echoed('{"due":"2026-12-14"}');
const UNUSABLE_CONTENT = "{}";

function sseBody(round: RoundScript): string {
  const usageField =
    round.usage > 0 ? { usage: { total_tokens: round.usage } } : round.malformedUsage ? { usage: { total_tokens: "不知道" } } : null;
  const placement = round.usagePlacement === "with_error" && round.ending !== "error" ? "own" : round.usagePlacement;
  const contentEvent = `data: ${JSON.stringify({
    choices: [{ delta: { content: round.emptyContent ? "" : round.usableContent ? USABLE_CONTENT : UNUSABLE_CONTENT } }],
    ...(placement === "with_content" && usageField !== null ? usageField : {}),
  })}`;
  const usageEvent = placement === "own" && usageField !== null ? `data: ${JSON.stringify({ choices: [], ...usageField })}` : null;
  const endingEvent =
    round.ending === "done"
      ? "data: [DONE]"
      : round.ending === "error"
        ? `data: ${JSON.stringify({ error: "stream interrupted", ...(placement === "with_error" && usageField !== null ? usageField : {}) })}`
        : round.ending === "bad_json"
          ? "data: 這不是 JSON"
          : null;
  const events = (round.usageFirst ? [usageEvent, contentEvent, endingEvent] : [contentEvent, usageEvent, endingEvent]).filter(
    (event): event is string => event !== null,
  );
  return `${events.join("\n\n")}\n\n`;
}

/** 依序把 [rounds] 當成每一輪的上游；用完就一直回一個沒有用量的 DONE。 */
function scriptedModel(rounds: readonly RoundScript[], attempts = Math.max(1, rounds.length)) {
  const calls: number[] = [];
  const llm = createOpenkodoLlmClient(
    ZdrEndpoint.approve(whitelistedSpecs().find((spec) => spec.kind === "llm") as ZdrSpec),
    {
      apiKey: "fake",
      retryDelayMs: 0,
      attempts,
      random: () => TEST_CODE,
      fetch: async () => {
        const round = rounds[calls.length];
        calls.push(calls.length + 1);
        if (round === undefined) return new Response("data: [DONE]\n\n");
        return new Response(sseBody(round));
      },
    },
  );
  return { llm, calls };
}

function round(overrides: Partial<RoundScript>): RoundScript {
  return {
    usableContent: false,
    emptyContent: false,
    usage: 0,
    malformedUsage: false,
    usageFirst: false,
    usagePlacement: "own",
    ending: "done",
    ...overrides,
  };
}

describe("串流錯誤或中斷時，已回報的用量一定記帳（PR #174 第二輪退修）", () => {
  it("串流先回報用量、再送 error：已收到的用量不能全退，同一個 id 重送仍被擋下", async () => {
    // 審查探針 SSE error after usage cannot reopen same-id retry：每輪內容、usage 350、error。
    const model = scriptedModel([round({ usage: 350, ending: "error" }), round({ usage: 350, ending: "error" })], 2);
    const app = makeApp({ providers: { ...createFakeProviders(), llm: model.llm } });
    const workspace = uniqueWorkspace("ws_sse_error");
    const token = await tokenFor(workspace);
    const draft = await createDraft(makeApp(), token, "rec_sse_error");
    const todo = draft.todos[0];
    if (todo === undefined) throw new Error("草稿沒有待辦");
    const body = replyBody(workspace, todo, "cm_sse_error");

    await resetGlobalUsage();
    const bindings = { LLM_TOKENS_PER_DAY: "20019" };
    const failed = await call(app, "POST", `/v1/todos/${todo.todoId}/actions`, { token, bindings, json: body });
    expect(failed.status).toBe(502);
    expect(model.calls).toHaveLength(2);
    // 兩輪都在 error 之前回報了 350：是已經花掉的錢，不能整筆退回。
    expect(await tokensSpent()).toBe(700);

    const again = await call(app, "POST", `/v1/todos/${todo.todoId}/actions`, { token, bindings, json: body });
    expect({ status: again.status, calls: model.calls.length }).toEqual({ status: 429, calls: 2 });
  });

  it("同一個事件同時帶 error 與 usage：用量照記，同一個 id 重送仍被擋下", async () => {
    // 審查探針 sameEvent（PR #174 第三輪）：data: {"error":"upstream","usage":{"total_tokens":350}}。
    const model = scriptedModel([round({ emptyContent: true, usage: 350, usagePlacement: "with_error", ending: "error" })], 1);
    const app = makeApp({ providers: { ...createFakeProviders(), llm: model.llm } });
    const workspace = uniqueWorkspace("ws_same_event");
    const token = await tokenFor(workspace);
    const draft = await createDraft(makeApp(), token, "rec_same_event");
    const todo = draft.todos[0];
    if (todo === undefined) throw new Error("草稿沒有待辦");
    const body = replyBody(workspace, todo, "cm_same_event");

    await resetGlobalUsage();
    const bindings = { LLM_TOKENS_PER_DAY: "20019" };
    const failed = await call(app, "POST", `/v1/todos/${todo.todoId}/actions`, { token, bindings, json: body });
    expect(failed.status).toBe(502);
    expect(await tokensSpent()).toBe(350);

    const again = await call(app, "POST", `/v1/todos/${todo.todoId}/actions`, { token, bindings, json: body });
    expect({ status: again.status, calls: model.calls.length }).toEqual({ status: 429, calls: 1 });
  });

  it("第一輪內容不合格、第二輪成功：兩輪回報的用量都要記到 700，不是只記最後一輪", async () => {
    // 審查探針 reported usage retry success：0.5 輪 350、第二輪 350，成功收尾。
    const model = scriptedModel([round({ usage: 350 }), round({ usableContent: true, usage: 350 })]);
    const app = makeApp({ providers: { ...createFakeProviders(), llm: model.llm } });
    const workspace = uniqueWorkspace("ws_reported_retry");
    const token = await tokenFor(workspace);
    const draft = await createDraft(makeApp(), token, "rec_reported_retry");
    const todo = draft.todos[0];
    if (todo === undefined) throw new Error("草稿沒有待辦");
    const body = replyBody(workspace, todo, "cm_reported_retry");

    await resetGlobalUsage();
    const bindings = { LLM_TOKENS_PER_DAY: "1000000" };
    const done = await call(app, "POST", `/v1/todos/${todo.todoId}/actions`, { token, bindings, json: body });
    expect(done.status).toBe(200);
    expect(model.calls).toHaveLength(2);
    expect(await tokensSpent()).toBe(700);
  });

  /**
   * 同一條規則的屬性測試：隨機產生每一輪的事件（內容、usage、格式不合、error、DONE、斷線）
   * 與輪數，斷言帳本 = 這次呼叫實際回報過的 usage 總和；全程沒有 usage 時 = 0（預扣全退）。
   * 種子固定：換回舊寫法（catch 不帶用量、成功只回最後一輪）一定紅。
   */
  it("每一輪回報過的用量都會進帳（屬性測試，固定種子）", async () => {
    const roundArb: fc.Arbitrary<RoundScript> = fc.record({
      usableContent: fc.boolean(),
      emptyContent: fc.boolean(),
      usage: fc.oneof(fc.constant(0), fc.integer({ min: 1, max: 900 })),
      malformedUsage: fc.boolean(),
      usageFirst: fc.boolean(),
      usagePlacement: fc.constantFrom<RoundScript["usagePlacement"]>("own", "with_content", "with_error"),
      ending: fc.constantFrom<RoundScript["ending"]>("done", "error", "bad_json", "eof"),
    });

    await fc.assert(
      fc.asyncProperty(fc.array(roundArb, { minLength: 1, maxLength: 3 }), async (generated) => {
        // 成功但整次沒回報用量是既有的保守行為（保留預估、不退款），不在這條 law 的守備範圍；
        // 這裡讓「會成功的那一輪」一定有用量，這樣「全程無用量」只會發生在失敗，才能斷言全退到 0。
        const rounds = generated.map((current) => {
          const conclusive =
            current.emptyContent === false && current.usableContent && (current.ending === "done" || current.ending === "eof");
          return conclusive && current.usage === 0 ? { ...current, usage: 1 } : current;
        });
        // 帳本應該是多少：每一輪真的被叫到，就把那一輪回報的用量記進去；
        // 這一輪正常收完又給得出期限就停在那裡（後面幾輪不會發生）。
        let expected = 0;
        let attemptsUsed = 0;
        let succeeds = false;
        for (const current of rounds) {
          attemptsUsed += 1;
          expected += current.usage;
          const answered = current.emptyContent === false && current.usableContent && (current.ending === "done" || current.ending === "eof");
          if (answered) {
            succeeds = true;
            break;
          }
        }

        const model = scriptedModel(rounds, rounds.length);
        const app = makeApp({ providers: { ...createFakeProviders(), llm: model.llm } });
        const workspace = uniqueWorkspace("ws_usage_rule");
        const token = await tokenFor(workspace);
        const draft = await createDraft(makeApp(), token, `rec_usage_${attemptsUsed}_${expected}`);
        const todo = draft.todos[0];
        if (todo === undefined) throw new Error("草稿沒有待辦");
        const body = replyBody(workspace, todo, `cm_usage_${attemptsUsed}_${expected}`);

        await resetGlobalUsage();
        const bindings = { LLM_TOKENS_PER_DAY: "1000000" };
        const response = await call(app, "POST", `/v1/todos/${todo.todoId}/actions`, { token, bindings, json: body });
        const charged = await tokensSpent();
        expect({ status: response.status, calls: model.calls.length, charged }).toEqual({
          status: succeeds ? 200 : 502,
          calls: attemptsUsed,
          charged: expected,
        });
        // 全程一次用量都沒回報：整筆退回，帳本不動。
        if (expected === 0) expect(charged).toBe(0);
      }),
      { seed: 174164, numRuns: 60 },
    );
  });
});
