import { describe, expect, it } from "vitest";

import { createFakeProviders } from "../src/providers/index";
import { buildChatUserMessage } from "../src/chatProtocol";
import { call, makeApp, tokenFor, uniqueWorkspace } from "./support";

/**
 * 票 #380：對話裡改品牌名稱。雲端只聽懂：模型給代號、舊名與新名稱，
 * 哪幾家算數、新名稱算不算數由雲端照使用者打的字判定。
 */

interface ActionJson {
  action: string;
  brandRename?: { brandIds?: string[]; displayName?: string; allowDuplicate?: boolean };
}

type Turn = { readonly role: "CHAT_ROLE_USER" | "CHAT_ROLE_MISSY"; readonly text: string };

const user = (text: string): Turn => ({ role: "CHAT_ROLE_USER", text });
const missy = (text: string): Turn => ({ role: "CHAT_ROLE_MISSY", text });

const rename = (brandCodes: readonly string[], oldName: string, displayName: string, allowDuplicate = false) => ({
  action: "brand.rename",
  fields: { brandCodes, oldName, displayName, allowDuplicate },
});

/** 建好這幾家，假模型照 `say` 回話；`say` 拿得到每一家的代號（和真的送給模型的一樣）。 */
async function chatWith(names: readonly string[], say: (code: (name: string) => string) => unknown) {
  const workspace = uniqueWorkspace();
  const token = await tokenFor(workspace);
  const app = makeApp({
    providers: createFakeProviders({
      llm: {
        chat: (request) => {
          const sent = JSON.parse(buildChatUserMessage(request.context)) as { brands: { code: string; name: string }[] };
          return say((name) => sent.brands.find((brand) => brand.name === name)?.code ?? "沒有這個代號");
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
  const send = (messages: readonly Turn[]) =>
    call<{ reply?: string; actions?: ActionJson[] }>(app, "POST", "/v1/chat/turns", {
      token,
      json: { request_id: "req_rename", messages },
    });
  return { send, id: (name: string) => ids.get(name) ?? "" };
}

describe("對話改品牌名稱", () => {
  it("說「把山霧美業改名成山霧髮藝」：回改名動作，帶那一家和新名稱", async () => {
    const { send, id } = await chatWith(["山霧美業", "晴禾選品"], (code) => ({
      reply: "",
      actions: [rename([code("山霧美業")], "山霧美業", "山霧髮藝")],
    }));

    const result = await send([user("把山霧美業改名成山霧髮藝")]);

    expect(result.body.actions).toEqual([
      { action: "brand.rename", brandRename: { brandIds: [id("山霧美業")], displayName: "山霧髮藝" } },
    ]);
  });

  it("舊名對到兩家：兩家都回給手機讓使用者點，模型只挑一家也一樣", async () => {
    const { send, id } = await chatWith(["山霧美業", "山霧美學", "晴禾選品"], (code) => ({
      reply: "",
      actions: [rename([code("山霧美業")], "山霧", "霧光髮藝")],
    }));

    const result = await send([user("把山霧改名成霧光髮藝")]);

    expect(result.body.actions?.[0]?.brandRename?.brandIds?.sort()).toEqual([id("山霧美業"), id("山霧美學")].sort());
  });

  it("打的是完整名稱：只改那一家，名字比它長的不算", async () => {
    const { send, id } = await chatWith(["山霧美業", "山霧美業行"], (code) => ({
      reply: "",
      actions: [rename([code("山霧美業行")], "山霧美業", "山霧髮藝")],
    }));

    const result = await send([user("把山霧美業改名成山霧髮藝")]);

    expect(result.body.actions?.[0]?.brandRename?.brandIds).toEqual([id("山霧美業")]);
  });

  it("用「那一家」指：照模型給的代號", async () => {
    const { send, id } = await chatWith(["山霧美業", "晴禾選品"], (code) => ({
      reply: "",
      actions: [rename([code("晴禾選品")], "剛剛那一家", "晴禾生活")],
    }));

    const result = await send([user("剛剛那一家改叫晴禾生活")]);

    expect(result.body.actions?.[0]?.brandRename?.brandIds).toEqual([id("晴禾選品")]);
  });

  it("代號不在這個帳號的清單：不改，問要改哪一個", async () => {
    const { send } = await chatWith(["晴禾選品"], () => ({ reply: "", actions: [rename(["b99"], "那一家", "山霧髮藝")] }));

    const result = await send([user("那一家改叫山霧髮藝")]);

    expect(result.body.actions).toBeUndefined();
    expect(result.body.reply).toBe("你要改哪一個品牌的名字？");
  });

  it.each([
    ["模型自己編的新名稱", "雲端生技"],
    ["把舊名當新名稱", "山霧美業"],
    ["沒給新名稱", ""],
  ])("%s：不改，問要改成什麼", async (_label, name) => {
    const { send } = await chatWith(["山霧美業"], (code) => ({
      reply: "",
      actions: [rename([code("山霧美業")], "山霧美業", name)],
    }));

    const result = await send([user("幫山霧美業改名")]);

    expect(result.body.actions).toBeUndefined();
    expect(result.body.reply).toBe("要改成什麼名字？");
  });

  it("一句話改兩家：兩個動作各自帶自己的那一家", async () => {
    const { send, id } = await chatWith(["山霧美業", "晴禾選品"], (code) => ({
      reply: "",
      actions: [rename([code("山霧美業")], "山霧美業", "山霧髮藝"), rename([code("晴禾選品")], "晴禾選品", "晴禾生活")],
    }));

    const result = await send([user("山霧美業改成山霧髮藝，晴禾選品改成晴禾生活")]);

    expect(result.body.actions?.map((action) => action.brandRename)).toEqual([
      { brandIds: [id("山霧美業")], displayName: "山霧髮藝" },
      { brandIds: [id("晴禾選品")], displayName: "晴禾生活" },
    ]);
  });

  it.each([
    ["Missy 問過同名", [user("山霧美業改成晴禾選品"), missy("已經有「晴禾選品」了。還是要用這個名稱嗎？"), user("還是要")], true],
    ["沒問過就不收", [user("山霧美業改成晴禾選品，還是要")], undefined],
  ])("同名也要用（%s）", async (_label, messages, allowed) => {
    const { send } = await chatWith(["山霧美業", "晴禾選品"], (code) => ({
      reply: "",
      actions: [rename([code("山霧美業")], "山霧美業", "晴禾選品", true)],
    }));

    const result = await send(messages);

    expect(result.body.actions?.[0]?.brandRename?.allowDuplicate).toBe(allowed);
  });
});
