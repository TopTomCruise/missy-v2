import { describe, expect, it } from "vitest";

import { call, createDeal, createDraft, listDeals, makeApp, tokenFor, uniqueWorkspace, type BrandJson } from "./support";

/**
 * 票 #375：對話在商機上加一件待辦；附的「復原」只收回沒人動過的那一件，
 * 順手開的商機也沒人動過才一起收。
 */

type App = ReturnType<typeof makeApp>;

interface TodoJson {
  todoId: string;
  dealId?: string;
  draftId?: string;
  text: string;
  state: string;
  revision: string;
  due?: { dueDate?: string; state?: string; source?: string };
}

interface ResultJson {
  receipt?: { status: string };
  todo?: TodoJson;
  removedDealId?: string;
  error?: { code: string };
}

async function setup(dealName = "未命名商機") {
  const app = makeApp();
  const workspace = uniqueWorkspace();
  const token = await tokenFor(workspace);
  const brand = await call<BrandJson>(app, "POST", "/v1/brands", { token, json: { request_id: "req_todo_brand", display_name: "山霧美業" } });
  const brandId = brand.body.brandId;
  const deal = await createDeal(app, token, workspace, "cm_todo_deal", dealName, brandId);
  return { app, workspace, token, brandId, dealId: deal.dealId };
}

type Context = Awaited<ReturnType<typeof setup>>;

const mutation = (workspace: string, entityId: string, id: string, baseRevision = "0") => ({
  workspace_id: workspace,
  client_mutation_id: id,
  entity_id: entityId,
  base_revision: baseRevision,
});

const add = (context: Context, id = "cm_todo_1", text = "給他報價", dueDate = "2026-12-30") =>
  call<ResultJson>(context.app, "POST", `/v1/deals/${context.dealId}/todos`, {
    token: context.token,
    json: { mutation: mutation(context.workspace, context.dealId, id), text, due_date: dueDate },
  });

const undo = (app: App, token: string, todoId: string, removeDeal = true) =>
  call<ResultJson>(app, "POST", `/v1/todos/${todoId}/undo-create`, { token, json: { remove_deal: removeDeal } });

const snapshotTodos = async ({ app, token, dealId }: Context) =>
  (await call<{ todos?: TodoJson[] }>(app, "GET", `/v1/deals/${dealId}`, { token })).body.todos ?? [];

const dealIds = async ({ app, token, brandId }: Context) =>
  ((await listDeals(app, token, brandId)).deals ?? []).map((deal) => deal.dealId);

describe("POST /v1/deals/:dealId/todos", () => {
  it("建好的待辦掛在那一案、已加入、帶期限，商機快照讀得到", async () => {
    const context = await setup();

    const result = await add(context);

    expect(result.status).toBe(200);
    expect(result.body.todo).toMatchObject({
      dealId: context.dealId,
      text: "給他報價",
      state: "TODO_STATE_ADDED",
      revision: "1",
      due: { dueDate: "2026-12-30", state: "TODO_DUE_STATE_FIXED", source: "TODO_DUE_SOURCE_AGENT" },
    });
    expect(result.body.todo?.draftId ?? "").toBe("");
    expect((await snapshotTodos(context)).map((todo) => todo.todoId)).toEqual([result.body.todo?.todoId]);
  });

  it("沒有期限：期限待確認", async () => {
    const context = await setup();

    const result = await add(context, "cm_todo_no_due", "給他報價", "");

    expect(result.body.todo?.due).toMatchObject({ state: "TODO_DUE_STATE_PENDING" });
  });

  it("同一個編號重送：回同一件，不多一件", async () => {
    const context = await setup();

    const first = await add(context);
    const replay = await add(context);

    expect(replay.status).toBe(200);
    expect(replay.body).toEqual(first.body);
    expect(await snapshotTodos(context)).toHaveLength(1);
  });

  it.each([
    ["空的內容", "", "2026-12-30"],
    ["太長", "報".repeat(122), "2026-12-30"],
    ["日期格式不對", "給報價", "12/30"],
    ["不存在的日期", "給報價", "2026-02-30"],
  ])("%s：400，什麼都不寫", async (_case, text, dueDate) => {
    const context = await setup();

    const result = await add(context, "cm_todo_bad", text, dueDate);

    expect(result.status).toBe(400);
    expect(await snapshotTodos(context)).toEqual([]);
  });

  it("別的帳號回 404，原本那一案沒有待辦", async () => {
    const context = await setup();
    const otherWorkspace = uniqueWorkspace();
    const other = await tokenFor(otherWorkspace);

    const result = await add({ ...context, token: other, workspace: otherWorkspace });

    expect(result.status).toBe(404);
    expect(await snapshotTodos(context)).toEqual([]);
  });
});

describe("POST /v1/todos/:todoId/undo-create", () => {
  async function added(dealName?: string) {
    const context = await setup(dealName);
    const todo = (await add(context)).body.todo as TodoJson;
    return { ...context, todo };
  }

  it("沒人動過：待辦收掉，順手開的商機一起不見，品牌接著可以復原", async () => {
    const context = await added();

    const result = await undo(context.app, context.token, context.todo.todoId);

    expect(result.status).toBe(200);
    expect(result.body.todo).toMatchObject({ state: "TODO_STATE_DISMISSED", revision: "2" });
    expect(result.body.removedDealId).toBe(context.dealId);
    expect(await dealIds(context)).toEqual([]);
    expect((await call(context.app, "POST", `/v1/brands/${context.brandId}/undo-create`, { token: context.token })).status).toBe(200);
  });

  it("商機是本來就有的（remove_deal 沒開）：只收待辦", async () => {
    const context = await added("週年慶");

    const result = await undo(context.app, context.token, context.todo.todoId, false);

    expect(result.body.removedDealId ?? "").toBe("");
    expect(await dealIds(context)).toEqual([context.dealId]);
    expect((await snapshotTodos(context))[0]?.state).toBe("TODO_STATE_DISMISSED");
  });

  it("收掉待辦之後，原本那一案的復原不會被收掉的那一件擋住", async () => {
    const context = await added("週年慶");
    await undo(context.app, context.token, context.todo.todoId, false);

    const result = await call(context.app, "POST", `/v1/deals/${context.dealId}/undo-create`, { token: context.token });

    expect(result.status).toBe(200);
  });

  it("回應遺失後重送：回同一份結果", async () => {
    const context = await added();

    const first = await undo(context.app, context.token, context.todo.todoId);
    const replay = await undo(context.app, context.token, context.todo.todoId);

    expect(replay.status).toBe(200);
    expect(replay.body).toEqual(first.body);
  });

  it("復原之後，晚到的建立重送不會把待辦長回來", async () => {
    const context = await added("週年慶");
    await undo(context.app, context.token, context.todo.todoId, false);

    await add(context);

    expect((await snapshotTodos(context)).map((todo) => todo.state)).toEqual(["TODO_STATE_DISMISSED"]);
  });

  const touched: ReadonlyArray<readonly [string, string]> = [
    ["改過內容", "TODO_ACTION_KIND_UPDATE_TEXT"],
    ["完成了", "TODO_ACTION_KIND_COMPLETE"],
  ];

  it.each(touched)("那一件%s：409，原樣留著", async (_case, kind) => {
    const context = await added();
    await call(context.app, "POST", `/v1/todos/${context.todo.todoId}/actions`, {
      token: context.token,
      json: { mutation: mutation(context.workspace, context.todo.todoId, "cm_todo_touch", "1"), kind, text: "給他新版報價" },
    });

    const result = await undo(context.app, context.token, context.todo.todoId);

    expect(result.status).toBe(409);
    expect((await snapshotTodos(context))[0]?.state).not.toBe("TODO_STATE_DISMISSED");
    expect(await dealIds(context)).toEqual([context.dealId]);
  });

  const kept: ReadonlyArray<readonly [string, (context: Context) => Promise<{ status: number }>]> = [
    [
      "商機改過名",
      (context) =>
        call(context.app, "POST", `/v1/deals/${context.dealId}/renames`, {
          token: context.token,
          json: { mutation: mutation(context.workspace, context.dealId, "cm_keep_rename", "1"), short_name: "週年慶" },
        }),
    ],
    [
      "商機改過階段",
      (context) =>
        call(context.app, "POST", `/v1/deals/${context.dealId}/stage`, {
          token: context.token,
          json: { mutation: mutation(context.workspace, context.dealId, "cm_keep_stage", "1"), stage: "DEAL_STAGE_PROPOSAL" },
        }),
    ],
    ["掛了別的待辦", (context) => add(context, "cm_keep_second", "寄樣品", "")],
    [
      "寫過往來紀錄",
      (context) =>
        call(context.app, "POST", `/v1/deals/${context.dealId}/notes`, {
          token: context.token,
          json: {
            mutation: mutation(context.workspace, context.dealId, "cm_keep_note"),
            text: "通過電話",
            occurred_on: "2026-12-24",
          },
        }),
    ],
    [
      "歸了一場會議",
      async (context) => {
        const draft = await createDraft(context.app, context.token, "rec_keep_meeting", context.brandId);
        return call(context.app, "POST", `/v1/drafts/${draft.draftId}/assignments`, {
          token: context.token,
          json: {
            mutation: mutation(context.workspace, draft.draftId, "cm_keep_meeting", "1"),
            target: "DRAFT_ASSIGNMENT_TARGET_EXISTING_DEAL",
            deal_id: context.dealId,
          },
        });
      },
    ],
  ];

  it.each(kept)("順手開的商機%s：只收待辦，商機留著", async (_case, use) => {
    const context = await added();
    const used = await use(context);
    expect(used.status).toBeLessThan(300);

    const result = await undo(context.app, context.token, context.todo.todoId);

    expect(result.status).toBe(200);
    expect(result.body.removedDealId ?? "").toBe("");
    expect(await dealIds(context)).toContain(context.dealId);
  });

  it("別的帳號回 404，待辦還在", async () => {
    const context = await added();
    const other = await tokenFor(uniqueWorkspace());

    const result = await undo(context.app, other, context.todo.todoId);

    expect(result.status).toBe(404);
    expect((await snapshotTodos(context))[0]?.state).toBe("TODO_STATE_ADDED");
  });
});

describe("開商機時接手「未命名商機」（reuse_unnamed）", () => {
  const open = (context: Context, name: string, id: string, reuse = true) =>
    call<{ deal?: { dealId: string; shortName: string; revision: string } }>(context.app, "POST", `/v1/brands/${context.brandId}/deals`, {
      token: context.token,
      json: {
        mutation: mutation(context.workspace, context.brandId, id),
        brand_id: context.brandId,
        short_name: name,
        reuse_unnamed: reuse,
      },
    });

  const names = async ({ app, token, brandId }: Context) =>
    ((await listDeals(app, token, brandId)).deals ?? []).map((deal) => deal.shortName);

  it("沒人取過名的那一個改成新名字，待辦留在上面", async () => {
    const context = await setup();
    await add(context);

    const result = await open(context, "週年慶", "cm_take");

    expect(result.body.deal).toMatchObject({ dealId: context.dealId, shortName: "週年慶", revision: "2" });
    expect(await names(context)).toEqual(["週年慶"]);
    expect(await snapshotTodos(context)).toHaveLength(1);
  });

  it("回應遺失後重送：回同一份，不會再多開一個", async () => {
    const context = await setup();

    const first = await open(context, "週年慶", "cm_take");
    const replay = await open(context, "週年慶", "cm_take");

    expect(replay.body).toEqual(first.body);
    expect(await names(context)).toEqual(["週年慶"]);
  });

  it("只改過階段、名字沒人動過：一樣接手", async () => {
    const context = await setup();
    await call(context.app, "POST", `/v1/deals/${context.dealId}/stage`, {
      token: context.token,
      json: { mutation: mutation(context.workspace, context.dealId, "cm_stage", "1"), stage: "DEAL_STAGE_PROPOSAL" },
    });

    const result = await open(context, "週年慶", "cm_take");

    expect(result.body.deal?.dealId).toBe(context.dealId);
  });

  it("名字改過（就算改回「未命名商機」）：另開一個", async () => {
    const context = await setup();
    for (const [revision, name] of [["1", "先叫這個"], ["2", "未命名商機"]] as const) {
      await call(context.app, "POST", `/v1/deals/${context.dealId}/renames`, {
        token: context.token,
        json: { mutation: mutation(context.workspace, context.dealId, `cm_back_${revision}`, revision), short_name: name },
      });
    }

    await open(context, "週年慶", "cm_take");

    expect(await names(context)).toHaveLength(2);
  });

  it("沒開 reuse_unnamed（他說另外開一個、或畫面上按新增）：另開一個", async () => {
    const context = await setup();

    await open(context, "週年慶", "cm_take", false);

    expect(await names(context)).toHaveLength(2);
  });
});
