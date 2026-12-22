import { describe, expect, it } from "vitest";

import {
  classifyUpdateStatusCase,
  describeDealUpdateItem,
  runUpdateStatusEval,
  type UpdateStatusEvalFixture,
} from "../scripts/updateStatusEval.mjs";
import fixtureRaw from "./fixtures/update-status-eval.json?raw";

const fixture = JSON.parse(fixtureRaw) as UpdateStatusEvalFixture & {
  context: { asOf?: { now: string; timezone: string }; letters?: readonly { letterId: string }[] };
};

describe("更新狀況真模型評測集（票 #224／#275／#287）", () => {
  it("至少 3 案調整未寄出的信稿，含客戶暫緩與只是閒聊不該改信", () => {
    expect(fixture.cases.length).toBeGreaterThanOrEqual(17);
    const reviseCases = fixture.cases.filter((item) => item.expect.items.some((expected) => expected.kind === "revise_letter"));
    expect(reviseCases.length).toBeGreaterThanOrEqual(2);
    expect(reviseCases.some((item) => item.id === "revise-letter-postpone-01")).toBe(true);
    expect(fixture.cases.find((item) => item.id === "revise-letter-smalltalk-01")?.expect.items).toEqual([]);
    expect(fixture.context.letters?.length).toBe(2);
  });

  it("至少 4 案新增待辦，含同時收掉舊待辦、明確日期、相對日期與沒有期限", () => {
    expect(fixture.cases.length).toBeGreaterThanOrEqual(14);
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
            : expected.kind === "close_todo"
              ? { todoId: expected.targetId }
              : expected.kind === "revise_letter"
                ? { letterId: expected.targetId }
                : { factId: expected.targetId }),
          ...(expected.kind === "close_todo" || expected.kind === "revise_letter"
            ? {}
            : { text: expected.textIncludes?.[0] ?? "待辦" }),
          ...(expected.kind === "revise_letter"
            ? {
                reason: expected.reasonIncludes?.[0] ?? "這次要調整信稿",
                ...(expected.subjectIncludes === undefined ? {} : { subject: expected.subjectIncludes[0] }),
                ...(expected.bodyIncludes ?? expected.subjectOrBodyIncludes
                  ? { body: (expected.bodyIncludes ?? expected.subjectOrBodyIncludes)?.[0] ?? "改過的內文" }
                  : {}),
              }
            : {}),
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
