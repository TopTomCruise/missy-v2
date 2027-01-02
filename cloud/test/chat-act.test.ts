import { env, runInDurableObject } from "cloudflare:test";
import { describe, expect, it } from "vitest";

import capabilities from "../../contract/ai-capabilities.json";
import { TodoState } from "../../contract/gen/ts/missy/v2/todo_pb.js";
import { addContact, call, createDeal, makeApp, tokenFor, uniqueWorkspace, type BrandJson } from "./support";
import { callTool, finish, scriptedModel, toolReply, type Seen } from "./chat-model";

/**
 * 票 #420：查完直接接著做，也聽得懂「第二個」「剛剛那家」。
 * 模型只給短代號；這裡驗代號換回哪一筆、對不上怎麼辦、手機拿到哪幾句話。
 */

interface Action {
  readonly action: string;
  readonly brandCreate?: { displayName: string };
  readonly brandRename?: { brandIds: string[] };
  readonly contactCreate?: { brandId?: string };
  readonly dealCreate?: { brandId?: string };
  readonly dealUpdateSubmit?: { dealId?: string };
  readonly todoAdd?: { text: string; brandId?: string; dealId?: string; dealName?: string };
  readonly todoChangeDue?: { todoId?: string; dueDate?: string; previousDueDate?: string; baseRevision?: string };
}

interface TurnJson {
  reply?: string;
  doneReply?: string;
  notes?: string;
  actions?: Action[];
  cards?: { kind: string; id: string }[];
}

interface Listed {
  readonly code: string;
  readonly text?: string;
  readonly name?: string;
}

interface Shown {
  readonly message: number;
  readonly order: number;
  readonly code?: string;
  readonly name?: string;
  readonly brand?: string;
  readonly deleted?: boolean;
}

const setup = makeApp();
let sequence = 0;

async function account(...names: string[]) {
  const workspace = uniqueWorkspace("ws_act");
  const token = await tokenFor(workspace);
  const brands: string[] = [];
  for (const name of names) {
    sequence += 1;
    const brand = await call<BrandJson>(setup, "POST", "/v1/brands", { token, json: { request_id: `req_act_brand_${sequence}`, display_name: name } });
    brands.push(brand.body.brandId);
  }
  return { workspace, token, brands };
}

type Account = Awaited<ReturnType<typeof account>>;

async function dealIn(who: Account, brandId: string, shortName = "秋季補貨") {
  sequence += 1;
  return (await createDeal(setup, who.token, who.workspace, `cm_act_deal_${sequence}`, shortName, brandId)).dealId;
}

async function todoOn(who: Account, dealId: string, text: string, dueDate = "") {
  sequence += 1;
  const result = await call<{ todo: { todoId: string } }>(setup, "POST", `/v1/deals/${dealId}/todos`, {
    token: who.token,
    json: {
      mutation: { workspace_id: who.workspace, client_mutation_id: `cm_act_todo_${sequence}`, entity_id: dealId, base_revision: "0" },
      text,
      due_date: dueDate,
    },
  });
  if (result.status >= 300) throw new Error(`建待辦失敗：${result.status}`);
  return result.body.todo.todoId;
}

async function sqlOn(who: Account, statement: string, ...values: (string | number)[]) {
  const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(who.workspace));
  await runInDurableObject(stub, (_instance, ctx) => {
    ctx.storage.sql.exec(statement, ...values);
  });
}

/** 兩家各一件待辦，山嵐那件逾期最久。 */
async function twoBrands() {
  const who = await account("山霧美業", "山嵐茶行");
  const [mist, lan] = who.brands as [string, string];
  const mistDeal = await dealIn(who, mist, "秋季補貨");
  const lanDeal = await dealIn(who, lan, "冬季檔期");
  const mistTodo = await todoOn(who, mistDeal, "寄樣品照片", "2027-03-01");
  const lanTodo = await todoOn(who, lanDeal, "回覆報價", "2026-01-05");
  return { ...who, mist, lan, mistDeal, lanDeal, mistTodo, lanTodo };
}

const ask = (app: ReturnType<typeof makeApp>, who: Account, text: string, recent: readonly { kind: string; id: string; turns_ago: number }[] = []) =>
  call<TurnJson>(app, "POST", "/v1/chat/turns", {
    token: who.token,
    json: { request_id: `req_act_ask_${(sequence += 1)}`, messages: [{ role: "CHAT_ROLE_USER", text }], recent_cards: recent, accepts_todo_answers: true },
  });

const todoCard = (id: string, turnsAgo = 1) => ({ kind: "CHAT_CARD_KIND_TODO", id, turns_ago: turnsAgo });

const listed = (seen: Seen, key: "todos" | "deals" | "contacts"): readonly Listed[] =>
  (seen.results.at(-1) as Record<string, readonly Listed[]>)[key] ?? [];

const codeFor = (seen: Seen, words: string, key: "todos" | "deals" | "contacts" = "todos"): string => {
  const hit = listed(seen, key).find((entry) => entry.text === words || entry.name === words);
  if (hit === undefined) throw new Error(`查詢結果沒有「${words}」`);
  return hit.code;
};

const shownIn = (seen: Seen): readonly Shown[] => (seen.user as unknown as { shown?: readonly Shown[] }).shown ?? [];

const add = (target: string, text: string, extra: Record<string, unknown> = {}) => ({ action: "todo.add", fields: { target, text, ...extra } });

/** 查一次待辦，再照 [then] 收尾。 */
const searchThen = (then: (seen: Seen) => ReturnType<typeof finish>) =>
  scriptedModel(
    () => [callTool("search_todos")],
    (seen) => [then(seen)],
  );

describe("查完直接做", () => {
  it("「幫最急的那家加個待辦」：挑中的那一筆決定哪一家哪個商機，理由那句等手機寫成功才顯示", async () => {
    const who = await twoBrands();
    const model = searchThen((seen) =>
      finish("山嵐茶行的報價逾期最久。", { replyKind: "fact", actions: [add(codeFor(seen, "回覆報價"), "回電")] }),
    );

    const result = await ask(model.app, who, "幫最急的那家加個待辦：回電");

    expect(result.body.actions).toMatchObject([{ action: "todo.add", todoAdd: { text: "回電", brandId: who.lan, dealId: who.lanDeal } }]);
    // 票 #499：完成文案由手機依實際執行結果產生，雲端不回 doneReply，只留事實理由。
    expect(result.body.doneReply ?? "").toBe("");
    expect(result.body.reply).toBe("山嵐茶行的報價逾期最久。");
    expect(result.body.notes ?? "").toBe("");
  });

  it("他沒講內容：照抄挑中那一筆的字可以；憑空編的不收，改問", async () => {
    const who = await twoBrands();
    const copied = searchThen((seen) => finish("", { actions: [add(codeFor(seen, "回覆報價"), "跟進回覆報價")] }));
    const invented = searchThen((seen) => finish("", { actions: [add(codeFor(seen, "回覆報價"), "確認合約金額")] }));

    const kept = await ask(copied.app, who, "幫最急的那家加個待辦");
    const refused = await ask(invented.app, who, "幫最急的那家加個待辦");

    expect(kept.body.actions).toMatchObject([{ todoAdd: { text: "跟進回覆報價", brandId: who.lan } }]);
    expect(refused.body.actions ?? []).toEqual([]);
    expect(refused.body.reply).toBe("待辦要記什麼事？");
  });

  it("別家的字不能寫進這一家的待辦", async () => {
    const who = await twoBrands();
    const model = searchThen((seen) => finish("", { actions: [add(codeFor(seen, "回覆報價"), "寄樣品照片")] }));

    const result = await ask(model.app, who, "幫最急的那家加個待辦");

    expect(result.body.actions ?? []).toEqual([]);
  });

  it("先做再查：新增和查到的卡一起回來", async () => {
    const who = await twoBrands();
    const model = searchThen((seen) => {
      const code = codeFor(seen, "寄樣品照片");
      return finish("山霧美業原本還有這一件。", { cards: [code], actions: [add(code, "回電")] });
    });

    const result = await ask(model.app, who, "幫山霧加個待辦回電，加好後告訴我還有哪些");

    expect(result.body.actions).toMatchObject([{ todoAdd: { brandId: who.mist } }]);
    expect(result.body.cards).toEqual([expect.objectContaining({ id: who.mistTodo })]);
  });

  it("一次三筆，各自指到各自那一家；同樣的字在不同商機是兩件事", async () => {
    const who = await twoBrands();
    const model = searchThen((seen) =>
      finish("", { actions: [add(codeFor(seen, "回覆報價"), "回電"), add(codeFor(seen, "寄樣品照片"), "回電")] }),
    );

    const result = await ask(model.app, who, "這兩家都加個待辦：回電");

    expect(result.body.actions?.map((action) => action.todoAdd?.dealId)).toEqual([who.lanDeal, who.mistDeal]);
  });

  it("超過 5 個：做前 5 個，說還剩幾個", async () => {
    const who = await twoBrands();
    const words = ["回電", "寄型錄", "約時間", "問庫存", "送樣品", "報價", "簽約"];
    const model = searchThen((seen) => finish("七件都加好了。", { actions: words.map((word) => add(codeFor(seen, "回覆報價"), word)) }));

    const result = await ask(model.app, who, `最急那家加待辦：${words.join("、")}`);

    expect(result.body.actions).toHaveLength(5);
    expect(result.body.notes).toBe("一次最多做 5 件事，還有 2 件沒做，再跟我說一次。");
    expect(result.body.doneReply ?? "").toBe("");
    expect(result.body.reply).toContain("還有 2 件沒做");
  });

  it("理由是 completion 時不放行；理由是 fact 時只留事實，doneReply 必為空", async () => {
    const who = await twoBrands();
    const model = searchThen((seen) =>
      finish("山嵐茶行逾期最久，加好了，我也幫你寄出報價了。", { replyKind: "completion", actions: [add(codeFor(seen, "回覆報價"), "回電")] }),
    );

    const result = await ask(model.app, who, "幫最急的那家加個待辦：回電");

    expect(result.body.doneReply ?? "").toBe("");
    expect(result.body.reply ?? "").toBe("");
  });

  it("沒查資料就做：completion 不顯示，doneReply 必為空（完成文案交給手機）", async () => {
    const who = await account("山霧美業");
    const model = scriptedModel(() => [
      finish("加好待辦了，舊的也刪掉了。", { replyKind: "completion", actions: [{ action: "todo.add", fields: { text: "回電", brandName: "山霧" } }] }),
    ]);

    const result = await ask(model.app, who, "幫山霧加個待辦：回電");

    expect(result.body.doneReply ?? "").toBe("");
    expect(result.body.reply ?? "").toBe("");
  });
});

describe("「第二個」「剛剛那家」", () => {
  it("手機帶來的卡片照畫面順序給模型短代號和名稱；指第二個就是第二個", async () => {
    const who = await twoBrands();
    const model = scriptedModel((seen) => [finish("", { actions: [add(shownIn(seen)[1]?.code ?? "", "回電")] })]);

    const result = await ask(model.app, who, "第二個那家加個待辦：回電", [todoCard(who.mistTodo), todoCard(who.lanTodo)]);

    expect(shownIn(model.seen[0]!)).toMatchObject([
      { message: 1, order: 1, name: "寄樣品照片", brand: "山霧美業" },
      { message: 1, order: 2, name: "回覆報價", brand: "山嵐茶行" },
    ]);
    expect(result.body.actions).toMatchObject([{ todoAdd: { brandId: who.lan, dealId: who.lanDeal } }]);
    // 模型只看得到短代號。
    expect(model.requests[0]?.body).not.toContain(who.lanTodo);
  });

  it("別的帳號的 id 塞進卡片清單：查不到、不動作", async () => {
    const mine = await twoBrands();
    const theirs = await account("別人家的公司");
    const secret = await todoOn(theirs, await dealIn(theirs, theirs.brands[0]!, "別人的商機"), "別人的機密待辦");
    const model = scriptedModel((seen) => [finish("", { actions: [add(shownIn(seen)[0]?.code ?? "", "回電")] })]);

    const result = await ask(model.app, mine, "第一個加個待辦：回電", [todoCard(secret)]);

    expect(shownIn(model.seen[0]!)).toEqual([{ message: 1, order: 1, kind: "todo", code: "x1", deleted: true }]);
    expect(model.requests[0]?.body).not.toContain("別人的");
    expect(result.body.actions ?? []).toEqual([]);
    expect(result.body.reply).toBe("找不到你指的那一筆，可能已經刪掉了。");
  });

  it("拿出之後被移除的：照實說，不改做別筆", async () => {
    const who = await twoBrands();
    await sqlOn(who, "UPDATE todo SET state = ? WHERE todo_id = ?", TodoState.DISMISSED, who.lanTodo);
    // 模型照常指那一張；代號解不回任何東西，由程式回話。
    const model = scriptedModel((seen) => [finish("", { actions: [add(shownIn(seen)[1]?.code ?? "", "回電")] })]);

    const result = await ask(model.app, who, "第二個加個待辦：回電", [todoCard(who.mistTodo), todoCard(who.lanTodo)]);

    expect(shownIn(model.seen[0]!)[1]).toMatchObject({ order: 2, deleted: true });
    expect(shownIn(model.seen[0]!)[1]?.name).toBeUndefined();
    expect(result.body.reply).toBe("找不到你指的那一筆，可能已經刪掉了。");
    expect(result.body.actions ?? []).toEqual([]);
  });

  it("他打的名字對到兩家、指的那一筆是其中一家：就是那一家，不再問", async () => {
    const who = await account("山嵐茶行", "山嵐生技");
    const todoId = await todoOn(who, await dealIn(who, who.brands[1]!), "回覆報價");
    const model = scriptedModel((seen) => [finish("", { actions: [add(shownIn(seen)[0]?.code ?? "", "回電", { brandName: "山嵐" })] })]);

    const result = await ask(model.app, who, "剛剛那家山嵐加個待辦：回電", [todoCard(todoId)]);

    expect(result.body.actions).toMatchObject([{ todoAdd: { brandId: who.brands[1] } }]);
  });
});

/** 查詢之後、收尾之前改資料：回覆晚一點送，讓改動先做完。 */
function changedBetween(change: () => Promise<unknown>, then: (seen: Seen) => ReturnType<typeof finish>) {
  return scriptedModel(
    () => [callTool("search_todos")],
    (seen) => {
      void change();
      return { ...toolReply([then(seen)]), afterMs: 500 };
    },
  );
}

describe("查到之後那一筆變了", () => {
  it("被搬到別的商機：用最新的", async () => {
    const who = await twoBrands();
    const model = changedBetween(
      () => sqlOn(who, "UPDATE todo SET deal_id = ? WHERE todo_id = ?", who.mistDeal, who.lanTodo),
      (seen) => finish("", { actions: [add(codeFor(seen, "回覆報價"), "回電")] }),
    );

    const result = await ask(model.app, who, "幫最急的那家加個待辦：回電");

    expect(result.body.actions).toMatchObject([{ todoAdd: { brandId: who.mist, dealId: who.mistDeal } }]);
  });

  it("被移除了：說找不到，不改做別筆", async () => {
    const who = await twoBrands();
    const model = changedBetween(
      () => sqlOn(who, "UPDATE todo SET state = ? WHERE todo_id = ?", TodoState.DISMISSED, who.lanTodo),
      (seen) => finish("加好了。", { actions: [add(codeFor(seen, "回覆報價"), "回電")] }),
    );

    const result = await ask(model.app, who, "幫最急的那家加個待辦：回電");

    expect(result.body.actions ?? []).toEqual([]);
    expect(result.body.reply).toContain("找不到你指的那一筆");
    expect(result.body.doneReply ?? "").toBe("");
  });

  it("查到之後被完成了：改期說已完成，不改做別筆", async () => {
    const who = await twoBrands();
    const due = new Intl.DateTimeFormat("en-CA", { timeZone: "Asia/Taipei" }).format(new Date(Date.now() + 2 * 86_400_000));
    const model = changedBetween(
      () => sqlOn(who, "UPDATE todo SET state = ?, revision = revision + 1 WHERE todo_id = ?", TodoState.DONE, who.lanTodo),
      (seen) =>
        finish("", {
          actions: [{ action: "todo.changeDue", fields: { target: codeFor(seen, "回覆報價"), dueWords: "下週三", dueDate: due } }],
        }),
    );

    const result = await ask(model.app, who, "把回覆報價改到下週三");

    expect(result.body.actions ?? []).toEqual([]);
    expect(result.body.reply).toContain("已完成");
  });

  it("查詢後別台先改期，照手機收到的指令送出不能覆蓋", async () => {
    const who = await twoBrands();
    const due = new Intl.DateTimeFormat("en-CA", {timeZone:"Asia/Taipei"}).format(new Date(Date.now()+2*86400000));
    const model = changedBetween(
      () => sqlOn(who, "UPDATE todo SET due_date = ?, revision = revision + 1 WHERE todo_id = ?", "2027-03-09", who.lanTodo),
      (seen) => finish("", { actions: [{action:"todo.changeDue", fields:{target:codeFor(seen,"回覆報價"),dueWords:"後天",dueDate:due}}] }),
    );
    const result = await ask(model.app, who, "把回覆報價改到後天");
    const change = result.body.actions?.[0]?.todoChangeDue;
    if (!change) { expect(result.body.reply).toBeTruthy(); return; }
    const res = await call<{status:string}>(model.app,"POST",`/v1/todos/${who.lanTodo}/actions`,{
      token:who.token, json:{kind:"TODO_ACTION_KIND_REPLY", due_date:change.dueDate,
        mutation:{workspace_id:who.workspace,entity_id:who.lanTodo,base_revision:change.baseRevision,client_mutation_id:"cm_review_521"}}
    });
    expect(res.body.status).toBe("RECEIPT_STATUS_CONFLICT");
  });

  it("查到之後別台先改了期限：不拿最新版號蓋掉，照實說", async () => {
    const who = await twoBrands();
    const due = new Intl.DateTimeFormat("en-CA", { timeZone: "Asia/Taipei" }).format(new Date(Date.now() + 2 * 86_400_000));
    const model = changedBetween(
      () => sqlOn(who, "UPDATE todo SET due_date = ?, revision = revision + 1 WHERE todo_id = ?", "2027-03-09", who.lanTodo),
      (seen) =>
        finish("", {
          actions: [{ action: "todo.changeDue", fields: { target: codeFor(seen, "回覆報價"), dueWords: "下週三", dueDate: due } }],
        }),
    );

    const result = await ask(model.app, who, "把回覆報價改到下週三");

    expect(result.body.actions ?? []).toEqual([]);
    expect(result.body.reply).toContain("剛在別處改過");
  });
});

describe("清單裡指向某一筆的動作都收得下代號", () => {
  const rows = capabilities.actions.flatMap((row) => ("chat" in row && row.chat !== undefined ? [{ action: row.action, target: row.chat.target }] : []));

  it("每個對話動作都寫明指不指向某一筆", () => {
    expect(rows.filter((row) => !["brand", "deal", "todo", "none"].includes(row.target))).toEqual([]);
  });

  /** 新增一個指向某一筆的動作時，這裡補它最少的欄位。 */
  const taipeiDate = (days: number): string =>
    new Intl.DateTimeFormat("en-CA", { timeZone: "Asia/Taipei" }).format(new Date(Date.now() + days * 86_400_000));
  /** 回答動作只收正在問的那件：先把那件待辦變成 Missy 拿出來問的（票 #543）。 */
  const askAbout = async (who: { workspace: string }, todoId: string): Promise<void> => {
    await runInDurableObject(env.WORKSPACE.get(env.WORKSPACE.idFromName(who.workspace)), (_instance, state) => {
      state.storage.sql.exec(
        "UPDATE todo SET ask_json = ?, ask_show = 2 WHERE todo_id = ?",
        JSON.stringify({ reason: "該回覆了", doneLabel: "回了", notYetLabel: "還沒", skipLabel: "不用回" }),
        todoId,
      );
    });
  };
  const SAMPLES: Readonly<Record<string, { readonly say: string; readonly fields: Record<string, unknown> }>> = {
    "todoAsk.answer": { say: "剛剛那件回了", fields: { answer: "done", words: "回了" } },
    "brand.rename": { say: "剛剛那家改名成青禾", fields: { displayName: "青禾" } },
    "contact.create": { say: "剛剛那家新增聯絡人王小明", fields: { name: "王小明" } },
    "deal.create": { say: "剛剛那家開一個商機叫春季檔期", fields: { name: "春季檔期" } },
    "todo.add": { say: "剛剛那家加個待辦：回電", fields: { text: "回電" } },
    "todo.changeDue": { say: "剛剛那件改到下週三", fields: { dueWords: "下週三", dueDate: taipeiDate(2) } },
    "watch.create": { say: "剛剛那家三天沒動靜就提醒我", fields: { kind: "quiet_days", quietDays: 3 } },
    "dealUpdate.submit": { say: "剛剛那家有新進度，更新一下", fields: {} },
  };

  const pointing = rows.filter((row) => row.target !== "none");

  it.each(pointing)("$action：代號換成那一筆的品牌／商機", async ({ action, target }) => {
    const who = await twoBrands();
    const sample = SAMPLES[action];
    expect(sample, `${action} 還沒有樣本`).toBeDefined();
    const model = scriptedModel((seen) => [finish("", { actions: [{ action, fields: { ...sample!.fields, target: shownIn(seen)[0]?.code } }] })]);
    if (action === "todoAsk.answer") await askAbout(who, who.lanTodo);

    const result = await ask(model.app, who, sample!.say, [todoCard(who.lanTodo)]);

    expect(result.body.actions).toHaveLength(1);
    const sent = JSON.stringify(result.body.actions![0]);
    expect(sent).toContain(target === "todo" ? who.lanTodo : target === "deal" ? who.lanDeal : who.lan);
    expect(sent).not.toContain(who.mist);
  });

  it.each(pointing)("$action：代號對不上就不做", async ({ action }) => {
    const who = await twoBrands();
    const model = scriptedModel(() => [finish("", { actions: [{ action, fields: { ...SAMPLES[action]!.fields, target: "d9" } }] })]);

    const result = await ask(model.app, who, SAMPLES[action]!.say);

    expect(result.body.actions ?? []).toEqual([]);
    expect(result.body.reply).toContain("找不到你指的那一筆");
  });

  it("聯絡人掛兩家：指他要加待辦時問是哪一家", async () => {
    const who = await twoBrands();
    const contactId = await addContact(setup, who.token, who.workspace, { name: "王志豪", brandIds: [who.mist, who.lan] });
    const model = scriptedModel((seen) => [finish("", { actions: [add(shownIn(seen)[0]?.code ?? "", "回電")] })]);

    const result = await ask(model.app, who, "幫他那家加個待辦：回電", [{ kind: "CHAT_CARD_KIND_CONTACT", id: contactId, turns_ago: 1 }]);

    expect(result.body.actions ?? []).toEqual([]);
    expect(result.body.reply).toMatch(/^「回電」要記在.+還是.+？$/);
  });
});

describe("指著同一家的兩筆做同樣的事（票 #420 審查）", () => {
  it("指著同一家的兩位聯絡人各加一件：兩件都做", async () => {
    const who = await twoBrands();
    const people: string[] = [];
    for (const name of ["王志豪", "林小美"]) people.push(await addContact(setup, who.token, who.workspace, { name, brandIds: [who.lan] }));
    const model = scriptedModel((seen) => [finish("兩位都加好了。", { actions: shownIn(seen).map((card) => add(card.code ?? "", "回電")) })]);

    const result = await ask(model.app, who, "這兩位都加個待辦：回電", people.map((id) => ({ kind: "CHAT_CARD_KIND_CONTACT", id, turns_ago: 1 })));

    expect(result.body.actions, JSON.stringify(result.body)).toHaveLength(2);
  });

  it("同一筆、同樣的字指了兩次：只做一件", async () => {
    const who = await twoBrands();
    const person = await addContact(setup, who.token, who.workspace, { name: "王志豪", brandIds: [who.lan] });
    const model = scriptedModel((seen) => {
      const code = shownIn(seen)[0]?.code ?? "";
      return [finish("", { actions: [add(code, "回電"), add(code, "回電")] })];
    });

    const result = await ask(model.app, who, "幫這位加個待辦：回電", [{ kind: "CHAT_CARD_KIND_CONTACT", id: person, turns_ago: 1 }]);

    expect(result.body.actions, JSON.stringify(result.body)).toHaveLength(1);
  });
});

describe("寄出、刪除、移除混在同一段也不能說做了（票 #420 審查）", () => {
  const LIES = [
    "已幫你寄出報價並記成待辦。",
    "我把舊的那件刪掉並加上新的待辦。",
    "幫你移除舊的也加好新的待辦了。",
  ];
  const note = (text: string) => ({ action: "todo.add", fields: { text, brandName: "山嵐" } });

  it.each(LIES)("沒查資料就做：%s", async (reply) => {
    const who = await account("山嵐茶行");
    const model = scriptedModel(() => [finish(reply, { actions: [note("寄報價")] })]);

    const result = await ask(model.app, who, "寄報價給山嵐");

    expect(result.body.actions).toHaveLength(1);
    expect(`${result.body.doneReply ?? ""}|${result.body.reply ?? ""}`).not.toMatch(/寄出|刪掉|移除/);
  });

  it.each(LIES)("查過再做：%s", async (reply) => {
    const who = await twoBrands();
    const model = searchThen((seen) => finish(reply, { actions: [add(codeFor(seen, "回覆報價"), "回電")] }));

    const result = await ask(model.app, who, "幫最急的那家加個待辦：回電");

    expect(result.body.actions).toHaveLength(1);
    expect(`${result.body.doneReply ?? ""}|${result.body.reply ?? ""}`).not.toMatch(/寄出|刪掉|移除/);
  });

  it("沒有主詞的「已寄三份樣品」也不能靠照抄待辦內容混過去", async () => {
    const who = await account("山嵐茶行");
    const model = scriptedModel(() => [finish("已寄三份樣品並記成待辦。", { actions: [note("寄三份樣品")] })]);

    const result = await ask(model.app, who, "山嵐要寄三份樣品");

    expect(result.body.actions).toHaveLength(1);
    expect(`${result.body.doneReply ?? ""}|${result.body.reply ?? ""}`).not.toContain("已寄");
  });

  it("純寫入動作 replyKind=completion：雲端不放行 doneReply／reply（完成文案由手機寫）", async () => {
    const who = await account("山嵐茶行");
    const model = scriptedModel(() => [finish("已記下寄合約。", { replyKind: "completion", actions: [note("寄合約")] })]);

    const result = await ask(model.app, who, "山嵐要寄合約");

    expect(result.body.doneReply ?? "").toBe("");
    expect(result.body.reply ?? "").toBe("");
  });

  it("查到的資料 replyKind=fact：「報價單 12/20 已寄出」照樣顯示在 reply", async () => {
    const who = await twoBrands();
    const model = searchThen((seen) =>
      finish("報價單 12/20 已寄出。", { replyKind: "fact", actions: [add(codeFor(seen, "回覆報價"), "追蹤")] }),
    );

    const result = await ask(model.app, who, "山嵐的報價單寄了嗎？順便記一件追蹤");

    expect(result.body.doneReply ?? "").toBe("");
    expect(result.body.reply).toContain("報價單 12/20 已寄出");
  });
});

describe("只是回答畫面上那張卡（票 #420 審查第 2 輪、#499）", () => {
  it.each([
    "第二個是山霧美業的寄樣品照片，3 月 1 日到期。",
    "第二個是「寄樣品照片」，山霧美業的。",
    "第二個是山霧美業的寄樣品照片。",
  ])("沒有動作且 replyKind=chat 時，待辦原文裡的「寄」照樣顯示：%s", async (reply) => {
    const who = await twoBrands();
    const model = scriptedModel(() => [finish(reply, { replyKind: "chat" })]);

    const result = await ask(model.app, who, "第二個是哪一家的什麼事？", [todoCard(who.lanTodo), todoCard(who.mistTodo)]);

    expect(result.body.reply).toBe(reply);
  });
});
