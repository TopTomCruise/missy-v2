import { describe, expect, it } from "vitest";

import { SummarizeFailure } from "../../contract/gen/ts/missy/v2/summarization_pb.js";
import { createOpendesignLlmClient } from "../src/providers/opendesign";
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

/** 正式 opendesign adapter ＋ 本機假串流：內容解析不出來，但每一輪都回報 total_tokens 350。 */
function chargedMalformedModel(usagePerCall = 350) {
  const calls: number[] = [];
  const llm = createOpendesignLlmClient(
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
    // 兩輪串流都回報了用量（adapter 的重試次數），兩輪都要記帳。
    expect(model.calls).toHaveLength(2);
    const charged = await tokensSpent();
    expect(charged).toBe(700);

    // 同一個 id 再送：帳本已經有這一筆，額度不夠就不再叫模型。
    const again = await call<{ error: { code: string } }>(app, "POST", `/v1/todos/${todo.todoId}/actions`, {
      token,
      bindings,
      json: body,
    });
    expect({ status: again.status, calls: model.calls.length }).toEqual({ status: 429, calls: 2 });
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
