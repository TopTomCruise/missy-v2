import { describe, expect, it } from "vitest";

import {
  classifyUpdateStatusCase,
  describeDealUpdateItem,
  runUpdateStatusEval,
  type UpdateStatusEvalFixture,
} from "../scripts/updateStatusEval.mjs";
import fixtureRaw from "./fixtures/update-status-eval.json?raw";

const fixture = JSON.parse(fixtureRaw) as UpdateStatusEvalFixture & {
  context: {
    asOf?: { now: string; timezone: string };
    todos?: readonly { todoId: string; text?: string; dueDate?: string }[];
  };
};

describe("更新狀況真模型評測集（票 #224／#275／#285）", () => {
  it("至少 4 案新增待辦，含同時收掉舊待辦、明確日期、相對日期與沒有期限", () => {
    expect(fixture.cases.length).toBeGreaterThanOrEqual(19);
    const addTodoCases = fixture.cases.filter((item) =>
      item.expect.items.some((expected) => expected.kind === "add_todo"),
    );
    expect(addTodoCases.length).toBeGreaterThanOrEqual(4);
    expect(
      addTodoCases.some(
        (item) =>
          item.expect.items.some((expected) => expected.kind === "close_todo") &&
          item.expect.items.some((expected) => expected.kind === "add_todo"),
      ),
    ).toBe(true);
    expect(
      addTodoCases.some((item) =>
        item.expect.items.some((expected) => expected.kind === "add_todo" && expected.dueDate === "2026-12-30"),
      ),
    ).toBe(true);
    expect(fixture.context.asOf).toEqual({ now: "2026-12-22T07:58:00.000Z", timezone: "Asia/Taipei" });
  });

  it("至少 4 案改既有待辦：含相對日期「下週五」、改內容、客戶只確認原期限不該建議，另有整件取代用 close＋add", () => {
    const updateCases = fixture.cases.filter((item) =>
      item.expect.items.some((expected) => expected.kind === "update_todo"),
    );
    expect(updateCases.length).toBeGreaterThanOrEqual(3);
    expect(fixture.cases.filter((item) => item.id.startsWith("update-todo-")).length).toBeGreaterThanOrEqual(4);
    const relative = fixture.cases.find((item) => item.id === "update-todo-relative-01");
    expect(relative?.text).toContain("下週五");
    expect(relative?.expect.items).toEqual(
      expect.arrayContaining([
        expect.objectContaining({ kind: "update_todo", targetId: "todo_quote", dueDate: "2027-01-01" }),
      ]),
    );
    const textChange = fixture.cases.find((item) => item.id === "update-todo-text-01");
    expect(textChange?.expect.items).toEqual(
      expect.arrayContaining([
        expect.objectContaining({
          kind: "update_todo",
          targetId: "todo_quote",
          textIncludes: expect.arrayContaining(["倉管主管"]),
        }),
      ]),
    );
    const unchanged = fixture.cases.find((item) => item.id === "update-todo-unchanged-01");
    expect(unchanged?.expect.status).toBe("no_suggestion");
    expect(unchanged?.expect.items).toEqual([]);
    const wholeReplace = fixture.cases.find((item) => item.id === "whole-replace-close-add-01");
    expect(wholeReplace?.expect.items.some((expected) => expected.kind === "close_todo")).toBe(true);
    expect(wholeReplace?.expect.items.some((expected) => expected.kind === "add_todo")).toBe(true);
    expect(wholeReplace?.expect.items.some((expected) => expected.kind === "update_todo")).toBe(false);
    expect(fixture.context.todos?.find((todo) => todo.todoId === "todo_quote")?.dueDate).toBe("2026-12-25");
    expect(fixture.context.todos?.find((todo) => todo.todoId === "todo_quote")?.text).toBe("寄出第一階段正式報價單");
  });

  it("評分把 dueDate 納入比對：改期限的錯期限或漏期限不算對", () => {
    const dueCase = fixture.cases.find((entry) => entry.id === "update-todo-explicit-01");
    expect(dueCase).toBeDefined();
    if (dueCase === undefined) return;
    const goodDue = {
      items: [
        {
          kind: "update_todo",
          todoId: "todo_contract",
          dueDate: "2026-12-31",
          quote: "追蹤合約用印進度改到 12 月 31 日",
        },
      ],
    };
    expect(classifyUpdateStatusCase(dueCase, goodDue, dueCase.text).verdict).toBe("correct");
    const wrongDue = {
      items: [{ ...goodDue.items[0], dueDate: "2027-01-01" }],
    };
    expect(classifyUpdateStatusCase(dueCase, wrongDue, dueCase.text).verdict).not.toBe("correct");
    const missingDue = {
      items: [{ kind: "update_todo", todoId: "todo_contract", quote: "追蹤合約用印進度改到 12 月 31 日" }],
    };
    expect(classifyUpdateStatusCase(dueCase, missingDue, dueCase.text).verdict).not.toBe("correct");
    expect(describeDealUpdateItem(goodDue.items[0])).toContain("dueDate「2026-12-31」");
    expect(describeDealUpdateItem(goodDue.items[0])).toContain("todo_contract");
    const textOnly = { kind: "update_todo", todoId: "todo_quote", text: "寄給倉管主管", quote: "寄給倉管主管" };
    expect(describeDealUpdateItem(textOnly)).toContain("text「寄給倉管主管」");
    expect(describeDealUpdateItem(textOnly)).not.toContain("dueDate");
  });

  it("評分把 dueDate 納入比對：錯期限或漏期限不算對", () => {
    const item = fixture.cases.find((entry) => entry.id === "add-todo-date-01");
    expect(item).toBeDefined();
    if (item === undefined) return;
    const good = {
      items: [
        {
          kind: "add_todo",
          text: "寄出第二階段報價單",
          dueDate: "2026-12-30",
          quote: "12 月 30 日前要寄出第二階段報價單",
        },
      ],
    };
    expect(classifyUpdateStatusCase(item, good, item.text).verdict).toBe("correct");
    const wrongDue = { items: [{ ...good.items[0], dueDate: "2026-12-31" }] };
    expect(classifyUpdateStatusCase(item, wrongDue, item.text).verdict).not.toBe("correct");
    const missingDue = { items: [{ kind: "add_todo", text: "寄出第二階段報價單", quote: "12 月 30 日前要寄出第二階段報價單" }] };
    expect(classifyUpdateStatusCase(item, missingDue, item.text).verdict).not.toBe("correct");
    expect(describeDealUpdateItem(good.items[0])).toContain("dueDate「2026-12-30」");
  });

  it("無金鑰時可用假模型跑完整評分", async () => {
    const byText = new Map(fixture.cases.map((entry) => [entry.text, entry]));
    const fake = {
      async dealUpdate(request: { inputText: string }) {
        const entry = byText.get(request.inputText);
        if (entry === undefined) throw new Error("unknown case");
        const items = entry.expect.items.map((expected) => ({
          kind: expected.kind,
          ...(expected.targetId === undefined
            ? {}
            : expected.kind === "close_todo" || expected.kind === "update_todo"
              ? { todoId: expected.targetId }
              : { factId: expected.targetId }),
          ...(expected.kind === "close_todo" || (expected.kind === "update_todo" && expected.textIncludes === undefined)
            ? {}
            : { text: expected.textIncludes?.[0] ?? "待辦" }),
          quote: expected.quoteIncludes?.[0] ?? "",
          ...(expected.dueDate === undefined || expected.dueDate === null || expected.dueDate === ""
            ? {}
            : { dueDate: expected.dueDate }),
        }));
        return { ok: true, value: { items }, usage: { promptTokens: 10, completionTokens: 2, totalTokens: 12 } };
      },
    };
    const run = (await runUpdateStatusEval(fake, fixture, { concurrency: 4 })) as {
      summary: { total: number; correct: number; tokens: { totalTokens: number } };
    };
    expect(run.summary.total).toBe(fixture.cases.length);
    expect(run.summary.correct).toBe(fixture.cases.length);
    expect(run.summary.tokens.totalTokens).toBe(fixture.cases.length * 12);
  });
});
