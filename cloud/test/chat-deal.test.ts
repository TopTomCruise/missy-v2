import { describe, expect, it } from "vitest";

import { createFakeProviders } from "../src/providers/index";
import { buildChatUserMessage } from "../src/chatProtocol";
import { call, makeApp, tokenFor, uniqueWorkspace } from "./support";

/**
 * 票 #375：說一句就開好商機。雲端只聽懂：名稱要是使用者打過的字，開在哪一家跟聯絡人同一套規則。
 */

interface DealJson {
  shortName?: string;
  brandId?: string;
  brandActionIndex?: number;
  allowDuplicate?: boolean;
}

interface ActionJson {
  action: string;
  brandCreate?: { displayName?: string };
  dealCreate?: DealJson;
  contactCreate?: { name?: string };
}

type Turn = { readonly role: "CHAT_ROLE_USER" | "CHAT_ROLE_MISSY"; readonly text: string };

const user = (text: string): Turn => ({ role: "CHAT_ROLE_USER", text });
const missy = (text: string): Turn => ({ role: "CHAT_ROLE_MISSY", text });

const deal = (fields: Record<string, unknown>) => ({ action: "deal.create", fields });
const brand = (displayName: string) => ({ action: "brand.create", fields: { displayName } });

async function chatWith(names: readonly string[], say: (code: (name: string) => string) => unknown) {
  const workspace = uniqueWorkspace();
  const token = await tokenFor(workspace);
  const app = makeApp({
    providers: createFakeProviders({
      llm: {
        chat: (request) => {
          const sent = JSON.parse(buildChatUserMessage(request.context)) as { brands: { code: string; name: string }[] };
          return say((name) => sent.brands.find((item) => item.name === name)?.code ?? "沒有這個代號");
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
      json: { request_id: "req_deal", messages, ...(currentBrandId === undefined ? {} : { current_brand_id: currentBrandId }) },
    });
  return { send, id: (name: string) => ids.get(name) ?? "" };
}

const only = (actions: ActionJson[] | undefined) => actions ?? [];

describe("對話開商機", () => {
  it("說出品牌和商機名稱：開在那一家", async () => {
    const { send, id } = await chatWith(["山霧美業", "晴禾選品"], () => ({
      reply: "",
      actions: [deal({ name: "週年慶", brandName: "山霧美業" })],
    }));

    const result = await send([user("山霧美業新增一個商機：週年慶")]);

    expect(result.body.actions).toEqual([{ action: "deal.create", dealCreate: { shortName: "週年慶", brandId: id("山霧美業") } }]);
  });

  it("同一句先建品牌：商機指到那一個動作，品牌排最前面", async () => {
    const { send } = await chatWith([], () => ({
      reply: "",
      actions: [deal({ name: "週年慶" }), brand("山霧美業")],
    }));

    const result = await send([user("新增山霧美業，開一個週年慶的商機")]);

    expect(only(result.body.actions).map((action) => action.action)).toEqual(["brand.create", "deal.create"]);
    expect(only(result.body.actions)[1]?.dealCreate).toEqual({ shortName: "週年慶", brandActionIndex: 0 });
  });

  it("沒說品牌：用打開時所在的那一家", async () => {
    const { send, id } = await chatWith(["山霧美業", "晴禾選品"], () => ({ reply: "", actions: [deal({ name: "週年慶" })] }));

    const result = await send([user("新增商機週年慶")], id("晴禾選品"));

    expect(only(result.body.actions)[0]?.dealCreate?.brandId).toBe(id("晴禾選品"));
  });

  it("沒說品牌也推不出來：問放哪一家，不開", async () => {
    const { send } = await chatWith(["山霧美業", "晴禾選品"], () => ({ reply: "", actions: [deal({ name: "週年慶" })] }));

    const result = await send([user("新增商機週年慶")]);

    expect(only(result.body.actions)).toEqual([]);
    expect(result.body.reply).toBe("「週年慶」要開在哪個品牌？");
  });

  it("打了還沒有的品牌：問要不要先新增，不開到別家", async () => {
    const { send, id } = await chatWith(["山霧美業"], () => ({
      reply: "",
      actions: [deal({ name: "週年慶", brandName: "晴禾選品" })],
    }));

    const result = await send([user("晴禾選品開一個週年慶商機")], id("山霧美業"));

    expect(only(result.body.actions)).toEqual([]);
    expect(result.body.reply).toContain("還沒有「晴禾選品」");
  });

  it("名稱不是他打的字：不開，問名稱", async () => {
    const { send } = await chatWith(["山霧美業"], () => ({
      reply: "",
      actions: [deal({ name: "2027 年度框架合約", brandName: "山霧美業" })],
    }));

    const result = await send([user("山霧美業新增一個商機")]);

    expect(only(result.body.actions)).toEqual([]);
    expect(result.body.reply).toBe("商機要叫什麼名字？");
  });

  it("名稱超過 24 字：請他換短一點", async () => {
    const long = "週年慶".repeat(9);
    const { send } = await chatWith(["山霧美業"], () => ({ reply: "", actions: [deal({ name: long, brandName: "山霧美業" })] }));

    const result = await send([user(`山霧美業新增一個商機：${long}`)]);

    expect(only(result.body.actions)).toEqual([]);
    expect(result.body.reply).toContain("24 字");
  });

  it("整句只有名稱：他沒說要做什麼，先問", async () => {
    const { send, id } = await chatWith(["山霧美業"], () => ({ reply: "", actions: [deal({ name: "週年慶" })] }));

    const result = await send([user("週年慶")], id("山霧美業"));

    expect(only(result.body.actions)).toEqual([]);
    expect(result.body.reply).toBe("你是要在這個品牌開商機「週年慶」嗎？");
  });

  it("Missy 問過同名、他說還是要：才帶 allowDuplicate", async () => {
    const { send } = await chatWith(["山霧美業"], () => ({
      reply: "",
      actions: [deal({ name: "週年慶", brandName: "山霧美業", allowDuplicate: true })],
    }));

    const first = await send([user("山霧美業新增一個商機：週年慶")]);
    const again = await send([
      user("山霧美業新增一個商機：週年慶"),
      missy("山霧美業已經有「週年慶」這個商機。要另外開一個嗎？"),
      user("還是要，山霧美業的週年慶"),
    ]);

    expect(only(first.body.actions)[0]?.dealCreate?.allowDuplicate).toBeUndefined();
    expect(only(again.body.actions)[0]?.dealCreate?.allowDuplicate).toBe(true);
  });

  it("品牌、聯絡人、商機一句講完：品牌排最前面，其他照他講的順序", async () => {
    const { send } = await chatWith([], () => ({
      reply: "",
      actions: [
        { action: "contact.create", fields: { name: "林經理" } },
        deal({ name: "週年慶" }),
        brand("山霧美業"),
      ],
    }));

    const result = await send([user("新增山霧美業，窗口林經理，開一個週年慶商機")]);

    expect(only(result.body.actions).map((action) => action.action)).toEqual(["brand.create", "contact.create", "deal.create"]);
    expect(only(result.body.actions)[2]?.dealCreate?.brandActionIndex).toBe(0);
  });
});
