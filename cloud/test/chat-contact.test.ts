import { describe, expect, it } from "vitest";

import { createFakeProviders } from "../src/providers/index";
import { buildChatUserMessage } from "../src/chatProtocol";
import { call, makeApp, tokenFor, uniqueWorkspace } from "./support";

/**
 * 票 #375：說一句就加好聯絡人。雲端只聽懂：姓名、信箱、職稱要是使用者打過的字，電話只認代號，
 * 放哪一家由他打的品牌名、同一則要建的品牌、對話、打開時所在的品牌依序決定，推不出就問。
 */

interface ContactJson {
  name?: string;
  email?: string;
  phones?: string[];
  title?: string;
  lineName?: string;
  company?: string;
  brandId?: string;
  brandActionIndex?: number;
  allowDuplicate?: boolean;
}

interface ActionJson {
  action: string;
  brandCreate?: { displayName?: string };
  contactCreate?: ContactJson;
}

type Turn = { readonly role: "CHAT_ROLE_USER" | "CHAT_ROLE_MISSY"; readonly text: string };

const user = (text: string): Turn => ({ role: "CHAT_ROLE_USER", text });
const missy = (text: string): Turn => ({ role: "CHAT_ROLE_MISSY", text });

const contact = (fields: Record<string, unknown>) => ({ action: "contact.create", fields });
const brand = (displayName: string) => ({ action: "brand.create", fields: { displayName } });

type Sent = { brands: { code: string; name: string }[]; currentBrand?: string };

/** 建好這幾家，假模型照 `say` 回話；`say` 拿得到送給模型的內容。 */
async function chatWith(names: readonly string[], say: (code: (name: string) => string, sent: Sent) => unknown) {
  const workspace = uniqueWorkspace();
  const token = await tokenFor(workspace);
  const app = makeApp({
    providers: createFakeProviders({
      llm: {
        chat: (request) => {
          const sent = JSON.parse(buildChatUserMessage(request.context)) as Sent;
          return say((name) => sent.brands.find((item) => item.name === name)?.code ?? "沒有這個代號", sent);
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
      json: { request_id: "req_contact", messages, ...(currentBrandId === undefined ? {} : { current_brand_id: currentBrandId }) },
    });
  return { send, id: (name: string) => ids.get(name) ?? "" };
}

const only = (actions: ActionJson[] | undefined) => actions ?? [];

describe("對話加聯絡人", () => {
  it("說出品牌、窗口、電話代號和信箱：帶著這些字加到那一家", async () => {
    const { send, id } = await chatWith(["山霧美業", "晴禾選品"], () => ({
      reply: "",
      actions: [contact({ name: "林經理", brandName: "山霧美業", phones: ["〔電話1〕"], email: "lin@shanwu.example" })],
    }));

    const result = await send([user("山霧美業的窗口是林經理，〔電話1〕，信箱 lin@shanwu.example")]);

    expect(result.body.actions).toEqual([
      {
        action: "contact.create",
        contactCreate: { name: "林經理", brandId: id("山霧美業"), phones: ["〔電話1〕"], email: "lin@shanwu.example" },
      },
    ]);
  });

  it("同一句先建品牌：聯絡人指到那一個動作，而且排在它後面", async () => {
    const { send } = await chatWith([], () => ({
      reply: "",
      actions: [contact({ name: "林經理" }), brand("山霧美業")],
    }));

    const result = await send([user("新增山霧美業，窗口林經理")]);

    expect(only(result.body.actions).map((item) => item.action)).toEqual(["brand.create", "contact.create"]);
    expect(result.body.actions?.[1]?.contactCreate).toEqual({ name: "林經理", brandActionIndex: 0 });
  });

  it("模型補出來的信箱網域、沒出現過的電話代號、沒打過的職稱：都不收", async () => {
    const { send, id } = await chatWith(["山霧美業"], () => ({
      reply: "",
      actions: [
        contact({ name: "林經理", brandName: "山霧美業", email: "lin@shanwu.com", phones: ["〔電話9〕", "0912345678"], title: "總監" }),
      ],
    }));

    const result = await send([user("山霧美業的窗口是林經理，信箱 lin@shanwu")]);

    expect(result.body.actions?.[0]?.contactCreate).toEqual({ name: "林經理", brandId: id("山霧美業") });
  });

  it("信箱打到一半的完整字串照抄，不裁掉後面也不補", async () => {
    const { send } = await chatWith(["山霧美業"], () => ({
      reply: "",
      actions: [contact({ name: "林經理", brandName: "山霧美業", email: "lin@shanwu.example" })],
    }));

    const result = await send([user("山霧美業的窗口是林經理，信箱 lin@shanwu.example.tw。")]);

    expect(result.body.actions?.[0]?.contactCreate?.email).toBeUndefined();
  });

  it("模型給的姓名他沒打過：不加，問叫什麼名字", async () => {
    const { send } = await chatWith(["山霧美業"], () => ({
      reply: "",
      actions: [contact({ name: "王小姐", brandName: "山霧美業" })],
    }));

    const result = await send([user("幫山霧美業加個窗口")]);

    expect(result.body.actions).toBeUndefined();
    expect(result.body.reply).toBe("聯絡人叫什麼名字？");
  });

  it("沒說品牌：用打開對話時所在的那一家，模型也看得到是哪一家", async () => {
    let seen: string | undefined;
    const { send, id } = await chatWith(["山霧美業", "晴禾選品"], (code, sent) => {
      seen = sent.currentBrand;
      return { reply: "", actions: [contact({ name: "林經理" })] };
    });

    const result = await send([user("新增窗口林經理")], id("晴禾選品"));

    expect(result.body.actions?.[0]?.contactCreate?.brandId).toBe(id("晴禾選品"));
    expect(seen).toBe("b2");
  });

  it("沒說品牌，對話看得出是哪一家：照模型給的代號，比所在的那一家優先", async () => {
    const { send, id } = await chatWith(["山霧美業", "晴禾選品"], (code) => ({
      reply: "",
      actions: [contact({ name: "林經理", brandCode: code("山霧美業") })],
    }));

    const result = await send([user("山霧美業最近怎樣"), missy("你想記什麼？"), user("他們窗口是林經理")], id("晴禾選品"));

    expect(result.body.actions?.[0]?.contactCreate?.brandId).toBe(id("山霧美業"));
  });

  it("推不出品牌：不加，問放哪一個", async () => {
    const { send } = await chatWith(["山霧美業", "晴禾選品"], () => ({ reply: "", actions: [contact({ name: "林經理" })] }));

    const result = await send([user("新增窗口林經理")]);

    expect(result.body.actions).toBeUndefined();
    expect(result.body.reply).toBe("「林經理」要放在哪個品牌？");
  });

  it("他打的品牌還沒有、這句也沒要新增：不加，問要不要先新增", async () => {
    const { send, id } = await chatWith(["晴禾選品"], (code) => ({
      reply: "",
      actions: [contact({ name: "林經理", brandName: "山霧美業", brandCode: code("晴禾選品") })],
    }));

    const result = await send([user("山霧美業的窗口是林經理")], id("晴禾選品"));

    expect(result.body.actions).toBeUndefined();
    expect(result.body.reply).toBe("還沒有「山霧美業」這個品牌，要先新增嗎？");
  });

  it("他打的字對到兩家：不替他挑，問哪一個", async () => {
    const { send } = await chatWith(["山霧美業", "山霧美學"], () => ({
      reply: "",
      actions: [contact({ name: "林經理", brandName: "山霧" })],
    }));

    const result = await send([user("山霧的窗口是林經理")]);

    expect(result.body.actions).toBeUndefined();
    expect(result.body.reply).toBe("「林經理」要放在山霧美業還是山霧美學？");
  });

  it("同名照樣加的旗標：只有 Missy 剛問過這個名字才收", async () => {
    const { send } = await chatWith(["山霧美業"], () => ({
      reply: "",
      actions: [contact({ name: "林經理", brandName: "山霧美業", allowDuplicate: true })],
    }));

    const first = await send([user("山霧美業的窗口是林經理，還是要加")]);
    const answered = await send([
      user("山霧美業的窗口是林經理"),
      missy("已經有「林經理」了。要另外加一位嗎？"),
      user("要"),
    ]);

    expect(first.body.actions?.[0]?.contactCreate?.allowDuplicate).toBeUndefined();
    expect(answered.body.actions?.[0]?.contactCreate?.allowDuplicate).toBe(true);
  });

  it("一次講兩位：兩個動作照講的順序", async () => {
    const { send } = await chatWith(["山霧美業"], () => ({
      reply: "",
      actions: [contact({ name: "林經理", brandName: "山霧美業" }), contact({ name: "陳店長", brandName: "山霧美業" })],
    }));

    const result = await send([user("山霧美業的窗口是林經理和陳店長")]);

    expect(only(result.body.actions).map((item) => item.contactCreate?.name)).toEqual(["林經理", "陳店長"]);
  });
});
