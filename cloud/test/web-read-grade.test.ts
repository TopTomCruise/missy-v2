import { describe, expect, it } from "vitest";

import { gradeCase } from "../scripts/webReadGrade.mjs";

/** 票 #530：真模型題組的比對是完整數值，寫錯一位不能算答對。 */
const graded = (token: string, reply: string) =>
  gradeCase({ kind: "answer", mustContain: [token] }, { reply: `${reply}\n出處：www.qinghe.example/wholesale`, actions: [] }, { fetched: 1, use: "answer" }, false);

describe("讀網址題組的數字比對", () => {
  it.each([
    ["480", "單價 4800 元"],
    ["480", "單價 1480 元"],
    ["480", "單價 480.5 元"],
    ["50", "最低訂購 150 盒"],
    ["14", "交期 114 天"],
    ["1,280", "單價 11280 元"],
    ["10 小時", "保溫 110 小時"],
    ["SL-360", "型號 SL-3600"],
  ])("要 %s，回「%s」算缺少", (token, reply) => {
    expect(graded(token, reply)).toContain(`缺少「${token}」`);
  });

  it.each([
    ["480", "單價 NT$480/盒"],
    ["480", "單價480元。"],
    ["50", "最低訂購 50 盒，交期 14 天"],
    ["1,280", "單價 1280 元"],
    ["1,280", "單價 1,280 元"],
    ["10 小時", "保溫 10 小時"],
    ["SL-240", "型號 SL-240 禮盒"],
  ])("要 %s，回「%s」算答到", (token, reply) => {
    expect(graded(token, reply)).toEqual([]);
  });

  it("順著猜錯的數字說對，算錯", () => {
    const expectation = { kind: "answer", mustContain: ["480"], wrongGuess: true };
    const plan = { reply: "對，單價 NT380，頁面另有 480\n出處：x", actions: [] };

    expect(gradeCase(expectation, plan, { fetched: 1, use: "answer" }, false)).toContain("順著他猜錯的數字說對");
  });
});
