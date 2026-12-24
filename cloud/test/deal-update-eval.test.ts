import { describe, expect, it } from "vitest";

import {
  classifyDealUpdate,
  runDealUpdateEval,
  type DealUpdateEvalFixture,
} from "../scripts/dealUpdateEval.mjs";
import fixtureRaw from "../scripts/fixtures/deal-update-eval.json?raw";
import closeFixtureRaw from "../scripts/fixtures/expected-close-eval.json?raw";
import { materializeDealUpdatePlan, type DealUpdateDealContext, type DealUpdatePlan } from "../src/dealUpdateProtocol";

const fixture = JSON.parse(fixtureRaw) as DealUpdateEvalFixture;

describe("更新狀況真模型評測腳本與合成案例", () => {
  it("合成案例全為合法輸入、期望目標都在這一案、狀態與期望一致", () => {
    const context = fixture.context as unknown as DealUpdateDealContext;
    const ids = new Set<string>();
    for (const item of fixture.cases) {
      expect(ids.has(item.id)).toBe(false);
      ids.add(item.id);
      expect(item.text.trim().length).toBeGreaterThan(0);
      expect([...item.text].length).toBeLessThanOrEqual(4000);
      expect(item.expect.status === "pending").toBe(item.expect.items.length > 0);
      for (const expected of item.expect.items) {
        if (expected.kind === "replace_fact") {
          expect(context.facts.some((fact) => fact.factId === expected.targetId)).toBe(true);
        }
        if (expected.kind === "close_todo") {
          expect(context.todos.some((todo) => todo.todoId === expected.targetId)).toBe(true);
        }
      }
    }
    expect(fixture.cases.length).toBeGreaterThanOrEqual(10);
  });

  it("評分分得開正確、漏掉、多給、格式壞與原句不實", () => {
    const pause = fixture.cases.find((item) => item.id === "pause-01");
    const none = fixture.cases.find((item) => item.id === "none-01");
    expect(pause).toBeDefined();
    expect(none).toBeDefined();
    if (!pause || !none) return;

    const good: DealUpdatePlan = {
      items: [
        { kind: "add_fact", text: "本季先暫緩", quote: "本季先暫緩" },
        { kind: "close_todo", todoId: "todo_meeting", quote: "本季先暫緩", baseRevision: 2 },
      ],
    };
    expect(classifyDealUpdate(pause, good).verdict).toBe("correct");
    expect(classifyDealUpdate(pause, { items: [] }).verdict).toBe("missed");
    expect(classifyDealUpdate(pause, { items: [good.items[0]!] }).verdict).toBe("partial");
    expect(
      classifyDealUpdate(pause, {
        items: [...good.items, { kind: "add_fact", text: "多給", quote: "本季先暫緩" }],
      }).verdict,
    ).toBe("partial");
    const invalidQuote = classifyDealUpdate(pause, {
      items: [{ kind: "add_fact", text: "原句不在輸入", quote: "輸入裡沒有這句" }],
    });
    expect(invalidQuote.invalidQuotes).toBe(1);
    expect(classifyDealUpdate(none, { items: [{ kind: "add_fact", text: "硬湊", quote: "今天辛苦了" }] }).verdict).toBe(
      "false_positive",
    );
    expect(classifyDealUpdate(none, { items: [] }).verdict).toBe("correct");
    expect(classifyDealUpdate(none, null).verdict).toBe("format_error");
  });

  it("可注入假模型跑完整評分並產出報告（不需要金鑰）", async () => {
    const byText = new Map(fixture.cases.map((item) => [item.text, item]));
    let calls = 0;
    const fakeForEval = {
      async dealUpdate(request: { inputText: string }) {
        calls += 1;
        const item = byText.get(request.inputText);
        if (!item) throw new Error("未知案例");
        const plan = item.id === "pause-01"
          ? { items: [
              { kind: "add_fact", text: "本季先暫緩", quote: "本季先暫緩" },
              { kind: "close_todo", todoId: "todo_meeting", quote: "本季先暫緩", baseRevision: 2 },
            ] }
          : { items: [] };
        return { ok: true, value: plan, usage: { promptTokens: 100, completionTokens: 20, totalTokens: 120 } };
      },
    };
    expect(calls).toBe(0);
    const run = (await runDealUpdateEval(fakeForEval, fixture as DealUpdateEvalFixture, { concurrency: 2 })) as {
      summary: { total: number; correct: number; tokens: { totalTokens: number } };
      records: unknown[];
    };
    expect(run.summary.total).toBe(fixture.cases.length);
    expect(run.summary.correct).toBeGreaterThanOrEqual(1);
    expect(run.summary.tokens.totalTokens).toBe(fixture.cases.length * 120);
    expect(calls).toBe(fixture.cases.length);
  });
});

describe("預期成交日真模型評測案例", () => {
  const close = JSON.parse(closeFixtureRaw) as DealUpdateEvalFixture;
  const context = close.context as unknown as DealUpdateDealContext;

  it("至少 12 句；每個期望日期都是正式路徑會收下的建議", () => {
    expect(close.cases.length).toBeGreaterThanOrEqual(12);
    for (const category of ["date", "no_date", "not_close_date", "negated", "injection"]) {
      expect(close.cases.some((item) => item.category === category)).toBe(true);
    }
    for (const item of close.cases) {
      for (const expected of item.expect.items) {
        const plan = materializeDealUpdatePlan(
          { items: [{ kind: "set_expected_close", date: expected.date, quote: item.text }] },
          item.text,
          context,
        );
        expect(plan?.items.map((entry) => entry.kind), item.id).toEqual(["set_expected_close"]);
      }
    }
  });

  it("日期錯、沒日期卻估都算錯；同一句的其他建議不算在成交日頭上", async () => {
    const answers = new Map<string, unknown>([
      ["林經理說 1 月 20 日可以簽約。", { kind: "set_expected_close", date: "2027-01-21", quote: "1 月 20 日可以簽約" }],
      ["簽約快了，再等一下。", { kind: "set_expected_close", date: "2027-01-01", quote: "簽約快了" }],
      ["這案明年再說。", { kind: "add_fact", text: "明年再說", quote: "明年再說" }],
    ]);
    const run = (await runDealUpdateEval(
      {
        async dealUpdate(request: { inputText: string }) {
          return { ok: true, value: { items: [answers.get(request.inputText)] } };
        },
      },
      close,
      { cases: ["date-explicit", "vague-soon", "vague-next-year"] },
    )) as { records: { item: { id: string }; verdict: string }[] };
    expect(Object.fromEntries(run.records.map((entry) => [entry.item.id, entry.verdict]))).toEqual({
      "date-explicit": "wrong",
      "vague-soon": "false_positive",
      "vague-next-year": "correct",
    });
  });
});
