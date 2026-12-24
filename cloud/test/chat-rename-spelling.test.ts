import { describe, expect, it } from "vitest";

import { materializeChatPlan, type ChatTurn } from "../src/chatProtocol";

const user = (text: string): ChatTurn => ({ role: "user", text });
const missy = (text: string): ChatTurn => ({ role: "missy", text });

/** 模型照提示詞回：代號對、舊名與新名稱都照使用者打的字。 */
const plan = (brand: string, oldName: string, displayName: string, turns: readonly ChatTurn[]) =>
  materializeChatPlan(
    { reply: "", actions: [{ action: "brand.rename", fields: { brandCodes: ["b1"], oldName, displayName, allowDuplicate: false } }] },
    { turns, brands: [{ brandId: "brand_a", displayName: brand }] },
  );

describe("新名稱和舊名只差大小寫、空格、台／臺：照他打的新名稱改", () => {
  it.each([
    ["大小寫", "acme", "acme", "ACME", [user("把 acme 改名成 ACME")]],
    ["台／臺", "台灣茶行", "台灣茶行", "臺灣茶行", [user("把台灣茶行改名成臺灣茶行")]],
    ["空格", "LineBank", "LineBank", "Line Bank", [user("把 LineBank 改名成 Line Bank")]],
    ["新名稱是舊名的一段", "abc設計", "abc設計", "ABC", [user("把abc設計改名成ABC")]],
    ["Missy 問完再回新名稱", "acme", "acme", "ACME", [user("acme 要改名"), missy("要改成什麼名字？"), user("ACME")]],
  ])("%s", (_label, brand, oldName, displayName, turns) => {
    expect(plan(brand, oldName, displayName, turns)).toEqual({
      reply: "",
      doneReply: "",
      notes: "",
      actions: [{ action: "brand.rename", brandIds: ["brand_a"], displayName, allowDuplicate: false }],
    });
  });
});
