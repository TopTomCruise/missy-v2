import { describe, expect, it } from "vitest";

import { createFakeProviders } from "../src/providers/index";
import { buildChatUserMessage } from "../src/chatProtocol";
import { call, makeApp, tokenFor, uniqueWorkspace } from "./support";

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
    const { send, id } = await chatWith(["山霧美業"], () => ({ reply: "", actions: [planned()] }));

    const result = await send([user("幫我加一下"), missy(question), user(answer)], id("山霧美業"));

    expect(only(result.body.actions)).toHaveLength(1);
  });

  it.each([
    ["他明講另外開一個", [user("山霧美業另外開一個商機：週年慶")]],
    ["先講另外開、Missy 問名字、他只回名字", [user("山霧美業另外開一個商機"), missy("商機要叫什麼名字？"), user("週年慶")]],
  ])("%s：照模型判斷，另外開", async (_case, turns) => {
    const { send } = await chatWith(["山霧美業"], () => ({
      reply: "",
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
