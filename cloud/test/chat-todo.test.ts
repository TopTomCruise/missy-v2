import { describe, expect, it } from "vitest";

import { createFakeProviders } from "../src/providers/index";
import { buildChatUserMessage } from "../src/chatProtocol";
import { droppedTimeWords } from "../src/chatTodos";
import { callTool, finish, scriptedModel, type Seen } from "./chat-model";
import { call, createDeal, makeApp, tokenFor, uniqueWorkspace } from "./support";

/**
 * 票 #375：說一句就加好待辦。雲端只聽懂：內容是使用者打過的事，期限只收兩週日期表裡的那幾天。
 */

interface TodoJson {
  text?: string;
  dueDate?: string;
  brandId?: string;
  brandActionIndex?: number;
  dealName?: string;
  dealActionIndex?: number;
}

interface ActionJson {
  action: string;
  todoAdd?: TodoJson;
  dealCreate?: { shortName?: string; separate?: boolean };
}

type Turn = { readonly role: "CHAT_ROLE_USER" | "CHAT_ROLE_MISSY"; readonly text: string };

const user = (text: string): Turn => ({ role: "CHAT_ROLE_USER", text });
const missy = (text: string): Turn => ({ role: "CHAT_ROLE_MISSY", text });

const todo = (fields: Record<string, unknown>) => ({ action: "todo.add", fields });
const brand = (displayName: string) => ({ action: "brand.create", fields: { displayName } });
const contact = (name: string) => ({ action: "contact.create", fields: { name } });
const deal = (fields: Record<string, unknown>) => ({ action: "deal.create", fields });

/** 台北的今天加 [days] 天。 */
const taipei = (days: number): string =>
  new Intl.DateTimeFormat("en-CA", { timeZone: "Asia/Taipei" }).format(new Date(Date.now() + days * 86_400_000));

async function chatWith(names: readonly string[], say: () => unknown) {
  const workspace = uniqueWorkspace();
  const token = await tokenFor(workspace);
  let sent = "";
  const app = makeApp({
    providers: createFakeProviders({
      llm: {
        chat: (request) => {
          sent = buildChatUserMessage(request.context);
          return say();
        },
      },
    }),
  });
  const ids = new Map<string, string>();
  for (const [index, name] of names.entries()) {
    const created = await call<{ brandId: string }>(app, "POST", "/v1/brands", {
      token,
      json: { request_id: `req_seed_${index}`, display_name: name },
    });
    ids.set(name, created.body.brandId);
  }
  const send = (messages: readonly Turn[], currentBrandId?: string) =>
    call<{ reply?: string; actions?: ActionJson[] }>(app, "POST", "/v1/chat/turns", {
      token,
      json: { request_id: "req_todo", messages, ...(currentBrandId === undefined ? {} : { current_brand_id: currentBrandId }) },
    });
  return { send, id: (name: string) => ids.get(name) ?? "", sent: () => sent };
}

const only = (actions: ActionJson[] | undefined) => actions ?? [];

describe("對話加待辦", () => {
  it("說出品牌、事情和日期：記在那一家，期限照日期表", async () => {
    const due = taipei(9);
    const { send, id, sent } = await chatWith(["山霧美業"], () => ({
      reply: "",
      actions: [todo({ text: "給他報價", brandName: "山霧美業", dueDate: due, dueWords: "下週三前" })],
    }));

    const result = await send([user("山霧美業下週三前要給他報價")]);

    expect(result.body.actions).toEqual([{ action: "todo.add", todoAdd: { text: "給他報價", dueDate: due, brandId: id("山霧美業") } }]);
    expect(sent()).toContain(taipei(13));
    expect(result.body.reply ?? "").toBe("");
  });

  it("一句三件：品牌、聯絡人、待辦依序，待辦指到這一則要建的那一家", async () => {
    const { send } = await chatWith([], () => ({
      reply: "",
      actions: [todo({ text: "給他報價", dueDate: taipei(3), dueWords: "三天內" }), contact("林經理"), brand("山霧美業")],
    }));

    const result = await send([user("新增山霧美業，窗口林經理，三天內要給他報價")]);

    const actions = only(result.body.actions);
    expect(actions.map((item) => item.action)).toEqual(["brand.create", "contact.create", "todo.add"]);
    expect(actions[2]?.todoAdd?.brandActionIndex ?? 0).toBe(0);
    expect(actions[2]?.todoAdd?.brandId).toBeUndefined();
  });

  it("同一句又開商機又記待辦：商機排在待辦前面", async () => {
    const { send } = await chatWith(["山霧美業"], () => ({
      reply: "",
      actions: [todo({ text: "給報價", brandName: "山霧美業" }), deal({ name: "週年慶", brandName: "山霧美業" })],
    }));

    const result = await send([user("山霧美業開商機週年慶，記得給報價")]);

    expect(only(result.body.actions).map((item) => item.action)).toEqual(["deal.create", "todo.add"]);
  });

  it.each([
    ["這一則只開一個商機", [], "週年慶"],
    ["開兩個、他指名其中一個", ["中秋禮盒"], "中秋禮盒"],
  ])("%s：待辦指到那一個動作", async (_case, more, wanted) => {
    const opened = ["週年慶", ...more];
    const { send } = await chatWith(["山霧美業"], () => ({
      reply: "",
      actions: [
        ...opened.map((name) => deal({ name, brandName: "山霧美業" })),
        todo({ text: "給報價", brandName: "山霧美業", ...(more.length === 0 ? {} : { dealName: wanted }) }),
      ],
    }));

    const result = await send([user(`山霧美業開商機${opened.join("和")}，${wanted}要給報價`)]);

    const actions = only(result.body.actions);
    expect(actions.at(-1)?.todoAdd?.dealActionIndex).toBe(opened.indexOf(wanted));
  });

  it("開兩個商機、沒指名：不替他挑", async () => {
    const { send } = await chatWith(["山霧美業"], () => ({
      reply: "",
      actions: [deal({ name: "週年慶" }), deal({ name: "中秋禮盒" }), todo({ text: "給報價" })].map((item) => ({
        ...item,
        fields: { ...item.fields, brandName: "山霧美業" },
      })),
    }));

    const result = await send([user("山霧美業開商機週年慶和中秋禮盒，要給報價")]);

    expect(only(result.body.actions).at(-1)?.todoAdd?.dealActionIndex).toBeUndefined();
  });

  it("他指名掛哪個商機：帶著那個名字", async () => {
    const { send } = await chatWith(["山霧美業"], () => ({
      reply: "",
      actions: [todo({ text: "寄樣品", brandName: "山霧美業", dealName: "週年慶" })],
    }));

    const result = await send([user("山霧美業週年慶那案要寄樣品")]);

    expect(only(result.body.actions)[0]?.todoAdd?.dealName).toBe("週年慶");
  });

  it.each([
    ["超出兩週", { dueDate: "2099-01-01", dueWords: "明年初" }, "明年初"],
    ["過去的日期", { dueDate: "2001-01-01", dueWords: "上週" }, "上週"],
    ["講得含糊、模型沒填日期", { dueWords: "下個月" }, "下個月"],
    ["格式不對", { dueDate: "下週三", dueWords: "下週三" }, "下週三"],
  ])("%s：照記但不填期限，回話說明", async (_case, due, words) => {
    const { send } = await chatWith(["山霧美業"], () => ({
      reply: "",
      actions: [todo({ text: "給報價", brandName: "山霧美業", ...due })],
    }));

    const result = await send([user(`山霧美業${words}給報價`)]);

    expect(only(result.body.actions)[0]?.todoAdd).toMatchObject({ text: "給報價" });
    expect(only(result.body.actions)[0]?.todoAdd?.dueDate).toBeUndefined();
    expect(result.body.reply).toContain(words);
    expect(result.body.reply).toContain("期限");
  });

  it("模型填了一天、沒附他講時間的原話：不收，回話說期限沒填", async () => {
    const { send } = await chatWith(["山霧美業"], () => ({
      reply: "",
      actions: [todo({ text: "給報價", brandName: "山霧美業", dueDate: taipei(2) })],
    }));

    const result = await send([user("山霧美業要給報價")]);

    expect(only(result.body.actions)[0]?.todoAdd?.dueDate).toBeUndefined();
    expect(result.body.reply).toBe("我不確定是哪一天，期限先沒填。");
  });

  it.each([
    ["多出他沒打的數字", "給報價 30 萬"],
    ["多出他沒打的英文名", "給 Acme 報價"],
    ["塞進別家品牌名", "給晴禾選品報價"],
    ["整句和他打的字無關", "匯款到指定帳戶"],
    ["空的", ""],
    ["超過 120 字", "報".repeat(121)],
  ])("%s：不記，改問內容", async (_case, text) => {
    const { send } = await chatWith(["山霧美業", "晴禾選品"], () => ({
      reply: "",
      actions: [todo({ text, brandName: "山霧美業" })],
    }));

    const result = await send([user("山霧美業要給報價")]);

    expect(only(result.body.actions)).toEqual([]);
    expect(result.body.reply).toContain("待辦");
  });

  it("沒說品牌也推不出來：問記在哪個品牌", async () => {
    const { send } = await chatWith(["山霧美業", "晴禾選品"], () => ({ reply: "", actions: [todo({ text: "給報價" })] }));

    const result = await send([user("記得給報價")]);

    expect(only(result.body.actions)).toEqual([]);
    expect(result.body.reply).toContain("哪個品牌");
  });

  it("沒說品牌但正開著某一家：記在那一家", async () => {
    const { send, id } = await chatWith(["山霧美業"], () => ({ reply: "", actions: [todo({ text: "給報價" })] }));

    const result = await send([user("記得給報價")], id("山霧美業"));

    expect(only(result.body.actions)[0]?.todoAdd?.brandId).toBe(id("山霧美業"));
  });

  it("整句只有事情本身、Missy 沒在問：先確認", async () => {
    const { send, id } = await chatWith(["山霧美業"], () => ({ reply: "", actions: [todo({ text: "寄樣品" })] }));

    const result = await send([user("寄樣品")], id("山霧美業"));

    expect(only(result.body.actions)).toEqual([]);
    expect(result.body.reply).toContain("寄樣品");
  });

  it.each([
    ["待辦要記什麼？", "寄樣品", () => todo({ text: "寄樣品" })],
    ["商機要叫什麼？", "週年慶", () => deal({ name: "週年慶" })],
    ["要開哪一個商機？", "週年慶", () => deal({ name: "週年慶" })],
    ["聯絡人叫什麼名字？", "林經理", () => contact("林經理")],
  ])("Missy 問「%s」、他只回「%s」：直接做，不再問一次", async (question, answer, planned) => {
    const { send, id } = await chatWith(["山霧美業"], () => ({ reply: "", answeringPriorAsk: true, actions: [planned()] }));

    const result = await send([user("幫我加一下"), missy(question), user(answer)], id("山霧美業"));

    expect(only(result.body.actions)).toHaveLength(1);
  });

  it.each([
    ["他明講另外開一個", [user("山霧美業另外開一個商機：週年慶")]],
    ["先講另外開、Missy 問名字、他只回名字", [user("山霧美業另外開一個商機"), missy("商機要叫什麼名字？"), user("週年慶")]],
  ])("%s：照模型判斷，另外開", async (_case, turns) => {
    const { send } = await chatWith(["山霧美業"], () => ({
      reply: "",
      answeringPriorAsk: true,
      actions: [deal({ name: "週年慶", brandName: "山霧美業", separate: true })],
    }));

    const result = await send(turns);

    expect(only(result.body.actions)[0]?.dealCreate?.separate).toBe(true);
  });

  it("模型沒說另開：就是沒有", async () => {
    const { send } = await chatWith(["山霧美業"], () => ({ reply: "", actions: [deal({ name: "週年慶", brandName: "山霧美業" })] }));

    const result = await send([user("山霧美業新增商機：週年慶")]);

    expect(only(result.body.actions)[0]?.dealCreate?.separate).toBeUndefined();
  });
});


// ---------------------------------------------------------------- 票 #521：對話改待辦期限

interface ChangeDueJson {
  todoId?: string;
  text?: string;
  dueDate?: string;
  previousDueDate?: string;
  baseRevision?: string;
  dealId?: string;
  draftId?: string;
}

interface DueActionJson {
  action: string;
  todoChangeDue?: ChangeDueJson;
  todoAdd?: { text?: string; brandId?: string };
}

interface DueTurnJson {
  reply?: string;
  doneReply?: string;
  notes?: string;
  actions?: DueActionJson[];
  options?: { card?: { kind?: string; id?: string } }[];
}

interface ListedTodo {
  readonly code: string;
  readonly text?: string;
}

const taipeiDue = (days: number): string =>
  new Intl.DateTimeFormat("en-CA", { timeZone: "Asia/Taipei" }).format(new Date(Date.now() + days * 86_400_000));

let dueSeq = 0;

async function dueAccount(app: ReturnType<typeof makeApp>, ...names: string[]) {
  const workspace = uniqueWorkspace("ws_due");
  const token = await tokenFor(workspace);
  const brands: string[] = [];
  for (const name of names) {
    dueSeq += 1;
    const created = await call<{ brandId: string }>(app, "POST", "/v1/brands", {
      token,
      json: { request_id: `req_due_brand_${dueSeq}`, display_name: name },
    });
    brands.push(created.body.brandId);
  }
  return { workspace, token, brands };
}

type DueAccount = Awaited<ReturnType<typeof dueAccount>>;

async function dueDeal(app: ReturnType<typeof makeApp>, who: DueAccount, brandId: string, shortName = "週年慶") {
  dueSeq += 1;
  return (await createDeal(app, who.token, who.workspace, `cm_due_deal_${dueSeq}`, shortName, brandId)).dealId;
}

async function dueTodo(app: ReturnType<typeof makeApp>, who: DueAccount, dealId: string, text: string, dueDate: string) {
  dueSeq += 1;
  const created = await call<{ todo: { todoId: string } }>(app, "POST", `/v1/deals/${dealId}/todos`, {
    token: who.token,
    json: {
      mutation: { workspace_id: who.workspace, client_mutation_id: `cm_due_todo_${dueSeq}`, entity_id: dealId, base_revision: "0" },
      text,
      due_date: dueDate,
    },
  });
  if (created.status >= 300) throw new Error(`建待辦失敗：${created.status}`);
  return created.body.todo.todoId;
}

async function askDue(
  app: ReturnType<typeof makeApp>,
  who: DueAccount,
  text: string,
  extra: Record<string, unknown> = {},
) {
  dueSeq += 1;
  return call<DueTurnJson>(app, "POST", "/v1/chat/turns", {
    token: who.token,
    json: { request_id: `req_due_ask_${dueSeq}`, messages: [{ role: "CHAT_ROLE_USER", text }], ...extra },
  });
}

const listedTodos = (seen: Seen): readonly ListedTodo[] => {
  const last = seen.results.at(-1);
  const object = typeof last === "object" && last !== null ? (last as Record<string, unknown>) : {};
  return Array.isArray(object["todos"]) ? (object["todos"] as ListedTodo[]) : [];
};

const todoCode = (seen: Seen, words: string): string => {
  const hit = listedTodos(seen).find((entry) => entry.text === words);
  if (hit === undefined) throw new Error(`查詢結果沒有「${words}」`);
  return hit.code;
};

describe("對話改待辦期限（票 #521）", () => {
  it("說改期：改原本那一件的日期，帶著原日期、版號與商機給手機", async () => {
    const model = scriptedModel(
      () => [callTool("search_todos", { keyword: "樣品" })],
      (seen) => [
        finish("改好了。", {
          actions: [
            {
              action: "todo.changeDue",
              fields: { target: todoCode(seen, "寄三份樣品"), dueWords: "下週三", dueDate: taipeiDue(7) },
            },
          ],
        }),
      ],
    );
    const who = await dueAccount(model.app, "晴禾選品");
    const deal = await dueDeal(model.app, who, who.brands[0]!, "週年慶");
    const oldDue = taipeiDue(2);
    const todoId = await dueTodo(model.app, who, deal, "寄三份樣品", oldDue);

    const result = await askDue(model.app, who, "把寄三份樣品改到下週三");

    expect(result.body.actions).toEqual([
      {
        action: "todo.changeDue",
        todoChangeDue: {
          todoId,
          text: "寄三份樣品",
          dueDate: taipeiDue(7),
          previousDueDate: oldDue,
          baseRevision: "1",
          dealId: deal,
        },
      },
    ]);
    expect(result.body.doneReply ?? "").toBe("");
    expect(result.body.actions?.some((action) => action.action === "todo.add")).toBe(false);
  });

  it("分不出是哪一件：列出查到的待辦代號讓他按，不自己挑", async () => {
    const model = scriptedModel(
      () => [callTool("search_todos", { keyword: "寄" })],
      (seen) => [
        finish("要改哪一件？", {
          replyKind: "question",
          questionKind: "pick_record",
          options: listedTodos(seen).map((entry) => entry.code),
        }),
      ],
    );
    const who = await dueAccount(model.app, "晴禾選品");
    const deal = await dueDeal(model.app, who, who.brands[0]!, "週年慶");
    const first = await dueTodo(model.app, who, deal, "寄樣品給林經理", taipeiDue(1));
    const second = await dueTodo(model.app, who, deal, "寄報價給林經理", taipeiDue(2));

    const result = await askDue(model.app, who, "寄的那件改到下週三");

    expect(result.body.actions ?? []).toEqual([]);
    expect(result.body.options?.map((option) => option.card?.id)).toEqual([first, second]);
  });

  it("他按了其中一件：模型指到同案的別件也拉回他按的那一件", async () => {
    const model = scriptedModel(() => [
      finish("", {
        actions: [{ action: "todo.changeDue", fields: { target: "t1", dueWords: "下週三", dueDate: taipeiDue(7) } }],
      }),
    ]);
    const who = await dueAccount(model.app, "晴禾選品");
    const deal = await dueDeal(model.app, who, who.brands[0]!, "週年慶");
    const first = await dueTodo(model.app, who, deal, "寄樣品給林經理", taipeiDue(1));
    const second = await dueTodo(model.app, who, deal, "寄報價給林經理", taipeiDue(2));

    const result = await askDue(model.app, who, "就這件，改到下週三", {
      recent_cards: [
        { kind: "CHAT_CARD_KIND_TODO", id: first, deal_id: deal, turns_ago: 1 },
        { kind: "CHAT_CARD_KIND_TODO", id: second, deal_id: deal, turns_ago: 1 },
      ],
      picked: { kind: "CHAT_CARD_KIND_TODO", id: second, deal_id: deal, turns_ago: 1 },
    });

    expect(result.body.actions?.[0]?.todoChangeDue?.todoId).toBe(second);
  });

  it("已完成的那件：改期沒成照實說，同一句新增照做", async () => {
    const model = scriptedModel(() => [
      finish("加好了。", {
        actions: [
          { action: "todo.changeDue", fields: { target: "t1", dueWords: "下週三", dueDate: taipeiDue(7) } },
          { action: "todo.add", fields: { text: "寄合約", brandName: "晴禾選品", dueWords: "下週三", dueDate: taipeiDue(7) } },
        ],
      }),
    ]);
    const who = await dueAccount(model.app, "晴禾選品");
    const deal = await dueDeal(model.app, who, who.brands[0]!, "週年慶");
    const todoId = await dueTodo(model.app, who, deal, "寄合約", taipeiDue(-1));
    await call(model.app, "POST", `/v1/todos/${todoId}/actions`, {
      token: who.token,
      json: {
        mutation: { workspace_id: who.workspace, client_mutation_id: "cm_due_done", entity_id: todoId, base_revision: "1" },
        kind: "TODO_ACTION_KIND_COMPLETE",
      },
    });

    const result = await askDue(model.app, who, "寄合約那件改到下週三", {
      recent_cards: [{ kind: "CHAT_CARD_KIND_TODO", id: todoId, deal_id: deal, turns_ago: 1 }],
    });

    expect(result.body.actions).toMatchObject([{ action: "todo.add", todoAdd: { text: "寄合約", brandId: who.brands[0] } }]);
    expect(result.body.reply).toContain("已完成");
    expect(result.body.reply).toContain("寄合約");
    expect(result.body.doneReply ?? "").toBe("");
  });

  it("改期做不到時，同一句真的要新增的待辦照做，不默默丟掉", async () => {
    const model = scriptedModel(
      () => [callTool("search_todos", { keyword: "樣品" })],
      (seen) => [
        finish("", {
          actions: [
            {
              action: "todo.changeDue",
              fields: { target: todoCode(seen, "寄三份樣品"), dueWords: "下個月" },
            },
            {
              action: "todo.add",
              fields: { text: "寄新的目錄", brandName: "晴禾選品", dueWords: "下週三前", dueDate: taipeiDue(7) },
            },
          ],
        }),
      ],
    );
    const who = await dueAccount(model.app, "晴禾選品");
    const deal = await dueDeal(model.app, who, who.brands[0]!, "週年慶");
    await dueTodo(model.app, who, deal, "寄三份樣品", taipeiDue(1));

    const result = await askDue(model.app, who, "把寄三份樣品改到下個月，再幫晴禾選品記一件寄新的目錄");

    expect(result.body.actions).toMatchObject([{ action: "todo.add", todoAdd: { text: "寄新的目錄", brandId: who.brands[0] } }]);
    expect(result.body.actions?.some((action) => action.action === "todo.changeDue")).toBe(false);
    expect(result.body.reply).toContain("我不確定是哪一天");
  });

  it.each([
    ["沒說哪一件", { dueWords: "下週三", dueDate: taipeiDue(7) }, "要改哪一件待辦？", "把寄三份樣品改到下週三"],
    ["沒講新日期", { target: "t1" }, "要改到哪一天？", "把寄三份樣品改一下"],
    ["講得含糊", { target: "t1", dueWords: "下個月" }, "我不確定是哪一天，期限沒有改。", "把寄三份樣品改到下個月"],
    ["日期不在兩週表", { target: "t1", dueWords: "明年初", dueDate: "2099-01-01" }, "我不確定是哪一天，期限沒有改。", "把寄三份樣品改到明年初"],
  ])("%s：不改、不用新增代替，回話說清楚", async (_case, fields, reply, said) => {
    const model = scriptedModel(
      () => [callTool("search_todos", { keyword: "樣品" })],
      (seen) => {
        const target = "target" in fields && typeof fields.target === "string" ? todoCode(seen, "寄三份樣品") : undefined;
        return [
          finish("", {
            actions: [
              {
                action: "todo.changeDue",
                fields: { ...fields, ...(target === undefined ? {} : { target }) },
              },
            ],
          }),
        ];
      },
    );
    const who = await dueAccount(model.app, "晴禾選品");
    const deal = await dueDeal(model.app, who, who.brands[0]!, "週年慶");
    await dueTodo(model.app, who, deal, "寄三份樣品", taipeiDue(1));

    const result = await askDue(model.app, who, said);

    expect(result.body.actions ?? []).toEqual([]);
    expect(result.body.reply).toContain(reply);
  });

  it("代號指到別的東西或不存在：不改也不改做別筆", async () => {
    const model = scriptedModel(() => [
      finish("", {
        actions: [{ action: "todo.changeDue", fields: { target: "b1", dueWords: "下週三", dueDate: taipeiDue(7) } }],
      }),
    ]);
    const who = await dueAccount(model.app, "晴禾選品");
    const result = await askDue(model.app, who, "改到下週三");
    expect(result.body.actions ?? []).toEqual([]);
    expect(result.body.reply).toContain("要改哪一件待辦");

    const missing = scriptedModel(() => [
      finish("", {
        actions: [{ action: "todo.changeDue", fields: { target: "t9", dueWords: "下週三", dueDate: taipeiDue(7) } }],
      }),
    ]);
    const who2 = await dueAccount(missing.app, "晴禾選品");
    const gone = await askDue(missing.app, who2, "改到下週三");
    expect(gone.body.actions ?? []).toEqual([]);
    expect(gone.body.reply).toContain("找不到你指的那一筆");
  });

  it("講了幾點：照樣改日期，明說時刻沒記到（模型有填或沒填時刻原話都算）", async () => {
    for (const includeTimeWords of [true, false]) {
      const model = scriptedModel(
        () => [callTool("search_todos", { keyword: "樣品" })],
        (seen) => [
          finish("", {
            actions: [
              {
                action: "todo.changeDue",
                fields: {
                  target: todoCode(seen, "寄三份樣品"),
                  dueWords: "下週三下午三點",
                  dueDate: taipeiDue(7),
                  ...(includeTimeWords ? { dueTimeWords: "下午三點" } : {}),
                },
              },
            ],
          }),
        ],
      );
      const who = await dueAccount(model.app, "晴禾選品");
      const deal = await dueDeal(model.app, who, who.brands[0]!, "週年慶");
      await dueTodo(model.app, who, deal, "寄三份樣品", taipeiDue(1));

      const result = await askDue(model.app, who, "寄三份樣品改到下週三下午三點");

      expect(result.body.actions?.[0]?.todoChangeDue?.dueDate).toBe(taipeiDue(7));
      expect(`${result.body.reply ?? ""}\n${result.body.doneReply ?? ""}\n${result.body.notes ?? ""}`).toContain("下午三點");
      expect(`${result.body.reply ?? ""}\n${result.body.doneReply ?? ""}\n${result.body.notes ?? ""}`).toContain("沒有記到");
    }
  });

  it("新增待辦講了時刻也照同一條規則說沒記到", async () => {
    const model = scriptedModel(() => [
      finish("", {
        actions: [
          {
            action: "todo.add",
            fields: { text: "回電", brandName: "晴禾選品", dueWords: "明天下午三點", dueDate: taipeiDue(1), dueTimeWords: "下午三點" },
          },
        ],
      }),
    ]);
    const who = await dueAccount(model.app, "晴禾選品");
    const result = await askDue(model.app, who, "晴禾選品明天下午三點回電");
    expect(result.body.actions?.[0]?.todoAdd?.text).toBe("回電");
    expect(result.body.reply).toContain("下午三點");
    expect(result.body.reply).toContain("沒有記到");
  });

  it("改期失敗仍新增另一件，不能漏告知時刻", async () => {
    const model = scriptedModel(() => [finish("", {actions:[
      {action:"todo.changeDue",fields:{target:"t1",dueWords:"下個月"}},
      {action:"todo.add",fields:{brandName:"晴禾選品",text:"回電",dueWords:"明天",dueTimeWords:"下午三點",dueDate:taipeiDue(1)}}
    ]})]);
    const who = await dueAccount(model.app,"晴禾選品");
    const deal = await dueDeal(model.app,who,who.brands[0]!);
    const id = await dueTodo(model.app,who,deal,"寄樣品",taipeiDue(1));
    const r = await askDue(model.app,who,"寄樣品改到下個月，再幫晴禾選品記明天下午三點回電",{
      recent_cards:[{kind:"CHAT_CARD_KIND_TODO",id,deal_id:deal,turns_ago:1}]
    });
    expect(r.body.actions).toMatchObject([{todoAdd:{text:"回電"}}]);
    expect(r.body.doneReply || r.body.reply).toContain("下午三點");
  });

  it("找不到要改期的那件：只說原件沒改到，其他新增照做", async () => {
    const model = scriptedModel(() => [finish("加好了。", {actions:[
      {action:"todo.changeDue",fields:{target:"t9",dueWords:"明天",dueDate:taipeiDue(1)}},
      {action:"todo.add",fields:{brandName:"晴禾選品",text:"寄合約",dueWords:"明天",dueDate:taipeiDue(1)}}
    ]})]);
    const who = await dueAccount(model.app,"晴禾選品");
    const r = await askDue(model.app,who,"晴禾選品寄合約那件改到明天");
    expect(r.body.actions ?? []).toMatchObject([{todoAdd:{text:"寄合約"}}]);
    expect(r.body.reply).toContain("找不到你指的那一筆");
  });

  it("不同品牌真的要新增同名待辦，不能當成替代", async () => {
    const model = scriptedModel(() => [finish("", {actions:[
      {action:"todo.changeDue",fields:{target:"t1",dueWords:"下個月"}},
      {action:"todo.add",fields:{brandName:"山嵐",text:"寄合約",dueWords:"明天",dueDate:taipeiDue(1)}}
    ]})]);
    const who = await dueAccount(model.app,"晴禾選品","山嵐");
    const deal = await dueDeal(model.app,who,who.brands[0]!);
    const id = await dueTodo(model.app,who,deal,"寄合約",taipeiDue(1));
    const r = await askDue(model.app,who,"晴禾選品寄合約改到下個月，另外新增山嵐明天寄合約",{
      recent_cards:[{kind:"CHAT_CARD_KIND_TODO",id,deal_id:deal,turns_ago:1}]
    });
    expect(r.body.actions ?? []).toMatchObject([{todoAdd:{brandId:who.brands[1],text:"寄合約"}}]);
  });

  it("只回傳日期原話時，仍須告知原句的時刻沒有記到", async () => {
    const model = scriptedModel(() => [finish("", {actions:[
      {action:"todo.changeDue",fields:{target:"t1",dueWords:"明天",dueDate:taipeiDue(1)}}
    ]})]);
    const who = await dueAccount(model.app,"晴禾選品");
    const deal = await dueDeal(model.app,who,who.brands[0]!);
    const id = await dueTodo(model.app,who,deal,"寄樣品",taipeiDue(3));
    const r = await askDue(model.app,who,"寄樣品改到明天下午三點",{
      recent_cards:[{kind:"CHAT_CARD_KIND_TODO",id,deal_id:deal,turns_ago:1}]
    });
    expect(r.body.actions).toMatchObject([{todoChangeDue:{todoId:id}}]);
    expect(r.body.doneReply || r.body.reply || "").toContain("下午三點");
  });

  it("已完成的寄合約被模型換成寄送合約：新增照做，明說改期沒成", async () => {
    const model = scriptedModel(() => [finish("加好了。", {actions:[
      {action:"todo.changeDue",fields:{target:"t1",dueWords:"明天",dueDate:taipeiDue(1)}},
      {action:"todo.add",fields:{brandName:"晴禾選品",text:"寄送合約",dueWords:"明天",dueDate:taipeiDue(1)}}
    ]})]);
    const who = await dueAccount(model.app,"晴禾選品");
    const deal = await dueDeal(model.app,who,who.brands[0]!);
    const id = await dueTodo(model.app,who,deal,"寄合約",taipeiDue(3));
    await call(model.app,"POST",`/v1/todos/${id}/actions`,{token:who.token,json:{
      mutation:{workspace_id:who.workspace,entity_id:id,base_revision:"1",client_mutation_id:"cm_review_done"},
      kind:"TODO_ACTION_KIND_COMPLETE"
    }});
    const r = await askDue(model.app,who,"晴禾選品寄送合約那件改到明天",{
      recent_cards:[{kind:"CHAT_CARD_KIND_TODO",id,deal_id:deal,turns_ago:1}]
    });
    expect(r.body.reply).toContain("已完成");
    expect(r.body.reply).toContain("寄合約");
    expect(r.body.actions ?? []).toMatchObject([{todoAdd:{text:"寄送合約"}}]);
  });

  it("改期拒絕其他工作區的待辦", async () => {
    const app = makeApp();
    const a = await dueAccount(app,"山嵐");
    const b = await dueAccount(app,"晴禾");
    const d = await dueDeal(app,a,a.brands[0]!);
    const id = await dueTodo(app,a,d,"寄樣品",taipeiDue(2));
    for (const workspace_id of [a.workspace,b.workspace]) {
      const r = await call(app,"POST",`/v1/todos/${id}/actions`,{token:b.token,json:{
        mutation:{workspace_id,entity_id:id,base_revision:"1",client_mutation_id:"cm_review_tenant"},
        kind:"TODO_ACTION_KIND_REPLY",due_date:taipeiDue(1)
      }});
      expect([400,403,404]).toContain(r.status);
    }
  });

  it("兩件同一時刻只說一次", async () => {
    const model = scriptedModel(() => [finish("", {actions:[
      {action:"todo.changeDue",fields:{target:"t1",dueWords:"明天",dueDate:taipeiDue(1)}},
      {action:"todo.add",fields:{brandName:"晴禾選品",text:"回電",dueWords:"明天",dueDate:taipeiDue(1)}}
    ]})]);
    const who = await dueAccount(model.app,"晴禾選品");
    const deal = await dueDeal(model.app,who,who.brands[0]!);
    const id = await dueTodo(model.app,who,deal,"寄樣品",taipeiDue(3));
    const r = await askDue(model.app,who,"寄樣品改到明天下午三點，另外新增晴禾選品明天下午三點回電",{
      recent_cards:[{kind:"CHAT_CARD_KIND_TODO",id,deal_id:deal,turns_ago:1}]
    });
    expect(r.body.actions).toHaveLength(2);
    const shown = r.body.doneReply || r.body.reply || "";
    expect(shown.match(/下午三點/g) ?? []).toHaveLength(1);
  });

  it("時刻已寫在待辦內容就不說", async () => {
    const model = scriptedModel(() => [finish("記好了。", {actions:[
      {action:"todo.add",fields:{brandName:"晴禾選品",text:"明天下午三點回電",dueWords:"明天",dueTimeWords:"下午三點",dueDate:taipeiDue(1)}}
    ]})]);
    const who = await dueAccount(model.app,"晴禾選品");
    const r = await askDue(model.app,who,"晴禾選品明天下午三點回電");
    expect(r.body.actions).toMatchObject([{todoAdd:{text:"明天下午三點回電"}}]);
    const shown = `${r.body.doneReply ?? ""}${r.body.reply ?? ""}${r.body.notes ?? ""}`;
    expect(shown).not.toContain("沒有記到");
  });

  it("盯著用掉的時刻不說", async () => {
    const model = scriptedModel(() => [finish("", {actions:[
      {action:"watch.create",fields:{brandName:"晴禾選品",kind:"at_time",targetDate:taipeiDue(1),timeOfDay:"15:00",reminderText:"回電"}},
      {action:"todo.add",fields:{brandName:"晴禾選品",text:"寄合約",dueWords:"後天",dueDate:taipeiDue(2)}}
    ]})]);
    const who = await dueAccount(model.app,"晴禾選品");
    const r = await askDue(model.app,who,"明天下午三點提醒我回電，另外幫晴禾選品記後天寄合約");
    expect(r.body.actions).toHaveLength(2);
    const shown = `${r.body.doneReply ?? ""}${r.body.reply ?? ""}${r.body.notes ?? ""}`;
    expect(shown).not.toContain("沒有記到");
  });

  it("整點提醒用掉三點，三點半的待辦仍要說時刻沒記到", async () => {
    const model = scriptedModel(() => [finish("", {actions:[
      {action:"watch.create",fields:{brandName:"晴禾選品",kind:"at_time",targetDate:taipeiDue(1),timeOfDay:"15:00",reminderText:"回電"}},
      {action:"todo.add",fields:{brandName:"晴禾選品",text:"寄合約",dueWords:"明天",dueTimeWords:"下午三點半",dueDate:taipeiDue(1)}}
    ]})]);
    const who = await dueAccount(model.app,"晴禾選品");
    const r = await askDue(model.app,who,"明天下午三點提醒我回電，另外幫晴禾選品記明天下午三點半寄合約");
    expect(r.body.actions).toHaveLength(2);
    expect(r.body.doneReply || r.body.reply || "").toContain("沒有記到");
  });

  it("三點半已用於提醒，不應說三點沒記到", async () => {
    const model = scriptedModel(() => [finish("", {actions:[
      {action:"watch.create",fields:{brandName:"晴禾選品",kind:"at_time",targetDate:taipeiDue(1),timeOfDay:"15:30",reminderText:"回電"}},
      {action:"todo.add",fields:{brandName:"晴禾選品",text:"寄合約",dueWords:"後天",dueDate:taipeiDue(2)}}
    ]})]);
    const who = await dueAccount(model.app,"晴禾選品");
    const r = await askDue(model.app,who,"明天下午三點半提醒我回電，另外幫晴禾選品記後天寄合約");
    expect(r.body.actions).toHaveLength(2);
    expect(r.body.doneReply || r.body.reply || "").not.toContain("沒有記到");
  });

  it("單說三點半只列一次完整時刻", async () => {
    const model = scriptedModel(() => [finish("", {actions:[
      {action:"todo.add",fields:{brandName:"晴禾選品",text:"寄合約",dueWords:"明天",dueTimeWords:"下午三點半",dueDate:taipeiDue(1)}}
    ]})]);
    const who = await dueAccount(model.app,"晴禾選品");
    const r = await askDue(model.app,who,"晴禾選品明天下午三點半寄合約");
    expect(r.body.actions).toMatchObject([{todoAdd:{text:"寄合約"}}]);
    const shown = r.body.doneReply || r.body.reply || "";
    expect(shown.match(/下午三點半/g) ?? []).toHaveLength(1);
    expect(shown).not.toMatch(/下午三點(?!半)/);
  });

  it("待辦內容已寫三點半，句子另有三點時三點仍要提醒", async () => {
    const model = scriptedModel(() => [finish("", {actions:[
      {action:"todo.add",fields:{brandName:"晴禾選品",text:"下午三點半回電",dueWords:"明天",dueTimeWords:"下午三點",dueDate:taipeiDue(1)}}
    ]})]);
    const who = await dueAccount(model.app,"晴禾選品");
    const r = await askDue(model.app,who,"晴禾選品明天下午三點半回電，另外下午三點提醒我");
    expect(r.body.actions).toMatchObject([{todoAdd:{text:"下午三點半回電"}}]);
    const shown = r.body.doneReply || r.body.reply || "";
    expect(shown).toContain("「下午三點」的時刻沒有記到");
    expect(shown).not.toContain("「下午三點半」的時刻沒有記到");
  });

  it("同品牌寄給不同人，另說新增不能被攔下", async () => {
    const model = scriptedModel(() => [finish("", {actions:[
      {action:"todo.changeDue",fields:{target:"t1",dueWords:"下個月"}},
      {action:"todo.add",fields:{brandName:"晴禾選品",text:"寄合約給陳經理",dueWords:"明天",dueDate:taipeiDue(1)}}
    ]})]);
    const who = await dueAccount(model.app,"晴禾選品");
    const deal = await dueDeal(model.app,who,who.brands[0]!);
    const id = await dueTodo(model.app,who,deal,"寄合約給林經理",taipeiDue(3));
    const r = await askDue(model.app,who,"晴禾選品寄合約給林經理改到下個月，另外新增明天寄合約給陳經理",{
      recent_cards:[{kind:"CHAT_CARD_KIND_TODO",id,deal_id:deal,turns_ago:1}]
    });
    expect(r.body.actions ?? []).toMatchObject([{todoAdd:{text:"寄合約給陳經理"}}]);
  });

  it("找不到原件仍應新增明確指定的另一家另一件事", async () => {
    const model = scriptedModel(() => [finish("", {actions:[
      {action:"todo.changeDue",fields:{target:"t9",dueWords:"明天",dueDate:taipeiDue(1)}},
      {action:"todo.add",fields:{brandName:"山嵐",text:"回電",dueWords:"後天",dueDate:taipeiDue(2)}}
    ]})]);
    const who = await dueAccount(model.app,"晴禾選品","山嵐");
    const r = await askDue(model.app,who,"晴禾選品寄合約改到明天，另外新增山嵐後天回電");
    expect(r.body.actions ?? []).toMatchObject([{todoAdd:{brandId:who.brands[1],text:"回電"}}]);
  });

  it("同一天兩個時刻都要告知", async () => {
    const model = scriptedModel(() => [finish("", {actions:[
      {action:"todo.changeDue",fields:{target:"t1",dueWords:"明天",dueDate:taipeiDue(1)}},
      {action:"todo.add",fields:{brandName:"晴禾選品",text:"回電",dueWords:"明天",dueDate:taipeiDue(1)}}
    ]})]);
    const who = await dueAccount(model.app,"晴禾選品");
    const deal = await dueDeal(model.app,who,who.brands[0]!);
    const id = await dueTodo(model.app,who,deal,"寄樣品",taipeiDue(3));
    const r = await askDue(model.app,who,"寄樣品改到明天上午九點，另外新增晴禾選品明天下午三點回電",{
      recent_cards:[{kind:"CHAT_CARD_KIND_TODO",id,deal_id:deal,turns_ago:1}]
    });
    expect(r.body.actions).toHaveLength(2);
    expect(r.body.doneReply || r.body.reply).toContain("下午三點");
  });

  it("整點提醒不能扣掉有空格的數字分鐘", async () => {
    const model = scriptedModel(() => [finish("", {actions:[
      {action:"watch.create",fields:{brandName:"晴禾選品",kind:"at_time",targetDate:taipeiDue(1),timeOfDay:"15:00",reminderText:"回電"}},
      {action:"todo.add",fields:{brandName:"晴禾選品",text:"寄合約",dueWords:"明天",dueTimeWords:"下午 3 點 30 分",dueDate:taipeiDue(1)}}
    ]})]);
    const who = await dueAccount(model.app,"晴禾選品");
    const r = await askDue(model.app,who,"明天下午三點提醒我回電，另外幫晴禾選品記明天下午 3 點 30 分寄合約");
    expect(r.body.actions).toHaveLength(2);
    expect(r.body.doneReply || r.body.reply || "").toContain("「下午 3 點 30 分」的時刻沒有記到");
  });

  it("沒講上下午的三點已用於提醒，不應說三點沒記到", async () => {
    const model = scriptedModel(() => [finish("", {actions:[
      {action:"watch.create",fields:{brandName:"晴禾選品",kind:"at_time",targetDate:taipeiDue(1),timeOfDay:"15:00",reminderText:"回電"}},
      {action:"todo.add",fields:{brandName:"晴禾選品",text:"寄合約",dueWords:"後天",dueDate:taipeiDue(2)}}
    ]})]);
    const who = await dueAccount(model.app,"晴禾選品");
    const r = await askDue(model.app,who,"明天三點提醒我回電，另外幫晴禾選品記後天寄合約");
    expect(r.body.actions).toHaveLength(2);
    expect(r.body.doneReply || r.body.reply || "").not.toContain("沒有記到");
  });

  it.each<[string, string, string[], string[], string[]]>([
    ["星期不算進鐘點", "下週二三點寄合約", [], [], ["三點"]],
    ["週二十點是十點", "週二十點寄合約", [], [], ["十點"]],
    ["後面的數量不是分鐘", "下午三點五家門市要寄", [], [], ["下午三點"]],
    ["後面的日期不是分鐘", "下午3點 12/31 前寄", [], [], ["下午3點"]],
    ["前面的日期不是鐘點", "12/1 3點寄", [], [], ["3點"]],
    ["全形數字", "下午１５：３０寄", [], [], ["下午15:30"]],
    ["模型只抄到半截", "下午三點半寄", ["三點"], [], ["下午三點半"]],
    ["晚上十二點是半夜零點", "晚上十二點提醒我，後天寄", [], ["00:00"], []],
    ["早上十點的提醒不扣晚上十點", "早上十點提醒，晚上十點寄", [], ["10:00"], ["晚上十點"]],
    ["早一點不是一點鐘", "明天早一點寄，有一點急", [], [], []],
    ["下午一點是一點鐘", "明天下午一點寄", [], [], ["下午一點"]],
    ["只講時段", "明天下午寄", [], [], ["下午"]],
  ])("沒記到的時刻：%s", (_name, said, modelTimes, watchTimes, expected) => {
    expect(droppedTimeWords(said, modelTimes, ["寄合約"], watchTimes)).toEqual(expected);
  });

  it("所有時段、鐘點、分鐘與空白寫法：整個時刻都抓到，只被同一分鐘的提醒扣掉", () => {
    const cn = (n: number): string => {
      const ones = ["", "一", "二", "三", "四", "五", "六", "七", "八", "九"];
      return n < 10 ? (ones[n] ?? "") : `${n < 20 ? "" : (ones[Math.floor(n / 10)] ?? "")}十${ones[n % 10] ?? ""}`;
    };
    const clock = (minutes: number): string => `${String(Math.floor(minutes / 60)).padStart(2, "0")}:${String(minutes % 60).padStart(2, "0")}`;
    // 每個時段只放平常會說的鐘點；第三欄是 24 小時制要加的時數。
    const periods: readonly (readonly [string, readonly number[], number])[] = [
      ["早上", [6, 7, 8, 9, 10, 11], 0], ["上午", [8, 9, 10, 11], 0], ["清晨", [4, 5, 6], 0], ["凌晨", [1, 2, 3, 4, 5], 0],
      ["中午", [11, 12], 0], ["中午", [1], 12], ["下午", [1, 2, 3, 4, 5, 6], 12], ["傍晚", [5, 6], 12],
      ["晚上", [6, 7, 8, 9, 10, 11], 12], ["夜間", [8, 9, 10, 11], 12], ["凌晨", [12], -12], ["半夜", [12], -12], ["", [13, 18, 20, 21, 23], 0],
    ];
    const minutes: readonly (readonly [readonly string[], number])[] = [
      [["點"], 0], [["點", "半"], 30], [["點", "一刻"], 15], [["點", "三刻"], 45], [["點", "零五", "分"], 5], [["點", "05", "分"], 5],
      ...[5, 10, 15, 20, 30, 45, 59].flatMap((n): (readonly [readonly string[], number])[] => [[["點", cn(n), "分"], n], [["點", String(n), "分"], n]]),
      ...[10, 15, 20, 30, 45, 59].flatMap((n): (readonly [readonly string[], number])[] => [[["點", cn(n)], n], [["點", String(n)], n], [[":", String(n)], n], [["：", String(n)], n]]),
    ];
    for (const [period, hours, shift] of periods) {
      for (const hour of hours) {
        for (const [tail, minute] of minutes) {
          for (const hourText of [String(hour), cn(hour)]) {
            for (const gap of ["", " "]) {
              const word = [period, hourText, ...tail].filter((part) => part !== "").join(gap);
              const at = (hour + shift) * 60 + minute;
              const left = (watch: number): string[] => droppedTimeWords(`明天${word}寄合約`, [word], ["寄合約"], [clock(watch)]);
              expect(left(at), word).toEqual([]);
              expect(left((at + 1) % 1440), word).toEqual([word.replace("：", ":")]);
              expect(left((at + 720) % 1440), word).toEqual([word.replace("：", ":")]);
              expect(left(at - minute === at ? (at + 30) % 1440 : at - minute), word).toEqual([word.replace("：", ":")]);
            }
          }
        }
      }
    }
  });
});
