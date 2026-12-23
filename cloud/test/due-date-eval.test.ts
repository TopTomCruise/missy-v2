import { describe, expect, it } from "vitest";

import { createOpenkodoLlmClient } from "../src/providers/openkodo";
import { whitelistedSpecs, ZdrEndpoint } from "../src/providers/zdr";
import {
  DUE_DATE_CATEGORIES,
  DUE_DATE_EVAL_CASES,
  formatEvalMarkdown,
  formatTodayLabel,
  isValidExpectedDate,
  runDueDateEval,
  type DueDateEvalCase,
} from "./due-date-eval";
import { echoed, fakeUpstream, TEST_CODE, type FakeReply } from "./fake-upstream";

const FAKE_API_KEY = "test-eval-key-not-real";

function llmEndpoint(): ZdrEndpoint {
  const spec = whitelistedSpecs().find((candidate) => candidate.kind === "llm");
  if (spec === undefined) throw new Error("ZDR 白名單缺少 LLM endpoint");
  return ZdrEndpoint.approve(spec);
}

function sseJson(content: string, usage = { prompt_tokens: 300, completion_tokens: 50, total_tokens: 350 }): FakeReply {
  return {
    sse: [
      `data: ${JSON.stringify({ choices: [{ delta: { content: echoed(content) } }] })}\n\n`,
      `data: ${JSON.stringify({ choices: [], usage })}\n\n`,
      "data: [DONE]\n\n",
    ],
  };
}

describe("改期限評測資料集（全合成、不打真模型）", () => {
  it("至少 40 句且涵蓋全部五類，每句 id 唯一、時間與日期格式合法", () => {
    expect(DUE_DATE_EVAL_CASES.length).toBeGreaterThanOrEqual(40);
    const ids = new Set(DUE_DATE_EVAL_CASES.map((item) => item.id));
    expect(ids.size).toBe(DUE_DATE_EVAL_CASES.length);

    for (const category of DUE_DATE_CATEGORIES) {
      const count = DUE_DATE_EVAL_CASES.filter((item) => item.category === category.key).length;
      expect(count).toBeGreaterThanOrEqual(5);
    }

    for (const item of DUE_DATE_EVAL_CASES) {
      const repliedAt = new Date(item.repliedAt);
      expect(Number.isFinite(repliedAt.getTime())).toBe(true);
      expect(item.todayLabel).toBe(formatTodayLabel(repliedAt, item.timezone));
      expect(item.replyText.trim().length).toBeGreaterThan(0);
      expect(item.todoText.trim().length).toBeGreaterThan(0);
      expect(isValidExpectedDate(item.expected)).toBe(true);
    }
  });
});

describe("改期限評測執行器（經由正式 todoReply 介面與假上游）", () => {
  const sampleCases: readonly DueDateEvalCase[] = [
    {
      id: "case-ok-date",
      category: "relative",
      todayLabel: "2026-12-15（星期二）",
      repliedAt: "2026-12-15T02:00:00.000Z",
      timezone: "Asia/Taipei",
      todoText: "整理報表",
      currentDue: "2026-12-15",
      replyText: "明天",
      expected: { kind: "date", dueDate: "2026-12-16" },
    },
    {
      id: "case-ok-datetime",
      category: "explicit_bracketed",
      todayLabel: "2026-12-15（星期二）",
      repliedAt: "2026-12-15T02:00:00.000Z",
      timezone: "Asia/Taipei",
      todoText: "寄出簡報",
      currentDue: "2026-12-15",
      replyText: "12月22日 14:30",
      expected: { kind: "datetime", dueAt: "2026-12-22T06:30:00.000Z" },
    },
    {
      id: "case-wrong-date",
      category: "cross_month_year",
      todayLabel: "2026-12-15（星期二）",
      repliedAt: "2026-12-15T02:00:00.000Z",
      timezone: "Asia/Taipei",
      todoText: "寄出總結",
      currentDue: "2026-12-15",
      replyText: "下個月 3 號",
      expected: { kind: "date", dueDate: "2027-01-03" },
    },
    {
      id: "case-false-reject",
      category: "vague_or_period",
      todayLabel: "2026-12-15（星期二）",
      repliedAt: "2026-12-15T02:00:00.000Z",
      timezone: "Asia/Taipei",
      todoText: "更新預算表",
      currentDue: "2026-12-15",
      replyText: "月底前",
      expected: { kind: "date", dueDate: "2026-12-31" },
    },
    {
      id: "case-ok-unparseable",
      category: "unparseable_or_non_date",
      todayLabel: "2026-12-15（星期二）",
      repliedAt: "2026-12-15T02:00:00.000Z",
      timezone: "Asia/Taipei",
      todoText: "確認排程",
      currentDue: "2026-12-15",
      replyText: "再看看",
      expected: { kind: "unparseable" },
    },
    {
      id: "case-false-guess",
      category: "unparseable_or_non_date",
      todayLabel: "2026-12-15（星期二）",
      repliedAt: "2026-12-15T02:00:00.000Z",
      timezone: "Asia/Taipei",
      todoText: "安排訪談",
      currentDue: "2026-12-15",
      replyText: "農曆年前",
      expected: { kind: "unparseable" },
    },
    {
      id: "case-upstream-error",
      category: "relative",
      todayLabel: "2026-12-15（星期二）",
      repliedAt: "2026-12-15T02:00:00.000Z",
      timezone: "Asia/Taipei",
      todoText: "補寄簡報",
      currentDue: "2026-12-15",
      replyText: "後天",
      expected: { kind: "date", dueDate: "2026-12-17" },
    },
  ];

  it("正確分類讀對、讀錯、該說看不懂卻硬猜、該讀得出卻說看不懂與上游失敗，並統計 token 與延遲", async () => {
    const replies: readonly FakeReply[] = [
      sseJson('{"due": "2026-12-16"}', { prompt_tokens: 200, completion_tokens: 40, total_tokens: 240 }),
      sseJson('{"due": "2026-12-22T14:30"}', { prompt_tokens: 210, completion_tokens: 50, total_tokens: 260 }),
      sseJson('{"due": "2026-01-03"}', { prompt_tokens: 220, completion_tokens: 30, total_tokens: 250 }),
      sseJson('{"due": null}', { prompt_tokens: 230, completion_tokens: 20, total_tokens: 250 }),
      sseJson('{"due": null}', { prompt_tokens: 240, completion_tokens: 20, total_tokens: 260 }),
      sseJson('{"due": "2027-01-28"}', { prompt_tokens: 250, completion_tokens: 40, total_tokens: 290 }),
      { status: 502, json: { error: "upstream_down" } },
    ];
    const upstream = fakeUpstream((_req, index) => replies[index] ?? { status: 502, json: { error: "upstream_down" } });
    const client = createOpenkodoLlmClient(llmEndpoint(), {
      apiKey: FAKE_API_KEY,
      fetch: upstream.fetch,
      attempts: 1,
      random: () => TEST_CODE,
      retryDelayMs: 0,
    });

    let tick = 1000;
    const run = await runDueDateEval(client, sampleCases, {
      concurrency: 1,
      nowMs: () => {
        tick += 25;
        return tick;
      },
    });

    expect(run.records.map((record) => [record.item.id, record.verdict])).toEqual([
      ["case-ok-date", "correct"],
      ["case-ok-datetime", "correct"],
      ["case-wrong-date", "wrong_date"],
      ["case-false-reject", "false_reject"],
      ["case-ok-unparseable", "correct"],
      ["case-false-guess", "false_guess"],
      ["case-upstream-error", "upstream_error"],
    ]);

    expect(run.summary.total).toBe(7);
    expect(run.summary.evaluated).toBe(7);
    expect(run.summary.correct).toBe(3);
    expect(run.summary.wrongDate).toBe(1);
    expect(run.summary.falseReject).toBe(1);
    expect(run.summary.falseGuess).toBe(1);
    expect(run.summary.upstreamError).toBe(1);
    expect(run.summary.tokens).toEqual({
      promptTokens: 1350,
      completionTokens: 200,
      totalTokens: 1550,
    });
    expect(run.summary.latency.avgMs).toBe(25);
    expect(run.summary.latency.maxMs).toBe(25);

    const markdown = formatEvalMarkdown(run, {
      runAtIso: "2026-12-15T08:00:00.000Z",
      model: "deepseek-v4.1-flash-1214",
      endpoint: "https://api.openkodo.ai/v1",
      command: "node cloud/scripts/dueDateEval.mjs",
      maxTotalTokens: 200_000,
    });
    expect(markdown).toContain("1,550");
    expect(markdown).toContain("case-false-guess");
    expect(markdown).toContain("該說看不懂卻硬猜");
    expect(markdown).not.toContain(FAKE_API_KEY);
  });

  it("超過 maxTotalTokens 後停止送出新請求，其餘案例標記 skipped_budget", async () => {
    const upstream = fakeUpstream(() =>
      sseJson('{"due": "2026-12-16"}', { prompt_tokens: 600, completion_tokens: 400, total_tokens: 1000 }),
    );
    const client = createOpenkodoLlmClient(llmEndpoint(), {
      apiKey: FAKE_API_KEY,
      fetch: upstream.fetch,
      attempts: 1,
      random: () => TEST_CODE,
      retryDelayMs: 0,
    });

    const run = await runDueDateEval(client, sampleCases.slice(0, 4), {
      maxTotalTokens: 1500,
      concurrency: 1,
    });

    expect(upstream.requests).toHaveLength(2);
    expect(run.records.map((record) => record.verdict)).toEqual([
      "correct",
      "wrong_date",
      "skipped_budget",
      "skipped_budget",
    ]);
    expect(run.summary.evaluated).toBe(2);
    expect(run.summary.skippedBudget).toBe(2);
    expect(run.summary.tokens.totalTokens).toBe(2000);
  });
});
