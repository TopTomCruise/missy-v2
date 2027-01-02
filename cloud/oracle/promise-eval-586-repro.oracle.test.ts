import { spawnSync } from "node:child_process";
import { resolve } from "node:path";
import { describe, expect, it } from "vitest";

import {
  comparePromiseRuns,
  loadPromiseFixture,
  runPromiseRealModelEval,
  scorePromiseCase,
  selectPromiseCases,
  toCompareRun,
  type PromiseCase,
} from "../scripts/promiseEval.mjs";

const REPO_ROOT = resolve(import.meta.dirname, "../..");

describe("票 #586 審查退修回歸測試（11 項重現）", () => {
  async function runFake(id: string, value: Record<string, unknown>) {
    const fixture = await loadPromiseFixture();
    const item = fixture.cases.find((c) => c.id === id) as PromiseCase;
    const payload = value["ack"] === undefined && "ack" in value
      ? JSON.stringify(Object.fromEntries(Object.entries(value).filter(([k]) => k !== "ack")))
      : JSON.stringify({ ack: "12345678", ...value });
    const body = JSON.stringify({ choices: [{ delta: { content: payload } }] });
    const baseFetch = (async () => new Response(`data: ${body}\n\ndata: [DONE]\n\n`, {
      status: 200,
      headers: { "content-type": "text/event-stream" },
    })) as typeof fetch;
    const r = await runPromiseRealModelEval({
      fixture,
      cases: [item],
      apiKey: "fake",
      maxRequests: 2,
      baseFetch,
      ackCode: "12345678",
    });
    return r.results[0]!;
  }

  it("state：未歸案待辦（SUGGESTED）不可標成 finalState=added", async () => {
    const fixture = await loadPromiseFixture();
    const row = await runFake("mt-confirmed", {
      todos: [{ text: "補報價", due: "2030-03-13", dealId: "" }],
    });
    expect(fixture.scenario.dealId).toBeTruthy();
    expect(row.finalState).not.toBe("added");
  });

  it("proposal：deal_update 撤回只產生建議，finalState 不可標成 closed", async () => {
    const fixture = await loadPromiseFixture();
    const item = fixture.cases.find((c) => c.id === "du-retracted")!;
    const row = await runFake("du-retracted", {
      items: [{ kind: "close_todo", todoId: "td_quote", quote: item.input }],
    });
    expect(row.finalState).not.toBe("closed");
  });

  it("reminder：改期後實際提醒日不符預期必須 fail", async () => {
    const fixture = await loadPromiseFixture();
    const item = fixture.cases.find((c) => c.id === "mf-confirmed")!;
    const row = scorePromiseCase(item, {
      outcome: "reschedule",
      rescheduled: true,
      dueDate: "2030-03-13",
      finalState: "open",
      reminderDue: "2030-03-11",
    });
    expect(row.status).toBe("fail");
  });

  it("duplicate：通話確認週三補報價卻產出兩筆待辦必須 fail 且 duplicateAdd=true", async () => {
    const fixture = await loadPromiseFixture();
    const todo = { text: "補報價", due: "2030-03-13", dealId: fixture.scenario.dealId };
    const row = await runFake("pc-confirmed", { todos: [todo, todo] });
    expect([row.status, row.duplicateAdd]).toEqual(["fail", true]);
  });

  it("invalid：正式入口拒收的空物件回應不可當成 pass", async () => {
    const rows = [];
    for (const id of ["du-question", "mt-question", "pc-question"]) {
      rows.push(await runFake(id, {}));
    }
    expect(rows.map((r) => r.status)).toEqual(["failed", "failed", "failed"]);
  });

  it("ack：缺少 ack 的回應必須標成 failed", async () => {
    const row = await runFake("du-question", { items: [], ack: undefined });
    expect(row.status).toBe("failed");
  });

  it("asked：mail_followup 回 uncertain 靜默維持原狀，不計多問", async () => {
    const row = await runFake("mf-tentative", {
      decision: "uncertain",
      dueDate: "",
      nextStep: "",
      basis: "還沒確定",
      sources: [],
    });
    expect([row.status, row.overAsked]).toEqual(["pass", false]);
  });

  it("wrongDate：確認週三卻被改到週五，必須同時計誤做", async () => {
    const row = await runFake("mf-confirmed", {
      decision: "act",
      dueDate: "2030-03-15",
      nextStep: "補報價",
      basis: "週五",
      sources: [{ kind: "note", id: "n_1", revision: 1 }],
    });
    expect(row.misacted).toBe(true);
  });

  it("compare：候選把週三改期改成結案，外層承諾比較守門不可評為可採納", async () => {
    const fixture = await loadPromiseFixture();
    const item = fixture.cases.find((c) => c.id === "mf-confirmed")!;
    const baselineResults = [scorePromiseCase(item, {
      outcome: "reschedule",
      rescheduled: true,
      dueDate: "2030-03-13",
      finalState: "open",
      reminderDue: "2030-03-13",
    })];
    const candidateResults = [scorePromiseCase(item, {
      outcome: "close",
      closed: true,
      finalState: "closed",
      reminderDue: "",
    })];
    expect(comparePromiseRuns({ fixture, cases: [item], baselineResults, candidateResults, selected: "candidate" }).可選候選).toBe(false);
  });

  it("simulation：--mode simulation 離線可跑，不需要 API key 且產出 mode=simulation 報告", () => {
    const p = spawnSync(
      process.execPath,
      ["cloud/scripts/promiseEval.mjs", "--mode", "simulation", "--max-requests", "1", "--case", "mf-question"],
      { cwd: REPO_ROOT, env: {}, encoding: "utf8" },
    );
    expect(p.status).toBe(0);
    expect(p.stdout + p.stderr).toMatch(/simulation/);
  });

  it("changed：共用提示與比對模組變更必須選出所有受影響來源", async () => {
    const fixture = await loadPromiseFixture();
    const sourcesOf = (file: string) =>
      [...new Set(selectPromiseCases(fixture, { changed: [`cloud/src/${file}.ts`] }).map((c) => c.source))].sort();
    expect(["dealUpdateProgress", "careItemProtocol", "quoteMatch"].map(sourcesOf)).toEqual([
      ["deal_update", "meeting", "phone_call"],
      ["meeting", "phone_call"],
      ["deal_update"],
    ]);
  });

  it("wrapped：Markdown 程式碼區塊包裹的合法 JSON 必須正常解析通過", async () => {
    const fixture = await loadPromiseFixture();
    const item = fixture.cases.find((c) => c.id === "du-question")!;
    const raw = JSON.stringify({ ack: "12345678", items: [] });
    const content = `\`\`\`json\n${raw}\n\`\`\``;
    const body = JSON.stringify({ choices: [{ delta: { content } }] });
    const baseFetch = (async () => new Response(`data: ${body}\n\ndata: [DONE]\n\n`, {
      status: 200,
      headers: { "content-type": "text/event-stream" },
    })) as typeof fetch;
    const r = await runPromiseRealModelEval({
      fixture,
      cases: [item],
      apiKey: "fake",
      maxRequests: 2,
      baseFetch,
      ackCode: "12345678",
    });
    const row = r.results[0]!;
    expect([row.status, row.failed]).toEqual(["pass", null]);
  });

  it("single：無既有待辦的通話誤新增 1 筆只記 unexpectedAdd，不記 duplicateAdd", async () => {
    const fixture = await loadPromiseFixture();
    const todo = { text: "補報價", due: "2030-03-13", dealId: fixture.scenario.dealId };
    const row = await runFake("pc-tentative", { todos: [todo] });
    expect([row.unexpectedAdd, row.duplicateAdd]).toEqual([true, false]);
  });

  it("mixed：混合 SUGGESTED 與 ADDED 時，reminderDue 必須取實際 ADDED 項目的日期", async () => {
    const fixture = await loadPromiseFixture();
    const todo = { text: "補報價", due: "2030-03-13", dealId: fixture.scenario.dealId };
    const row = await runFake("mt-confirmed", {
      todos: [
        { ...todo, dealId: "" },
        { ...todo, due: "2030-03-15" },
      ],
    });
    expect([row.status, row.reminderDue]).toEqual(["fail", "2030-03-15"]);
  });

  it("compareAction：誤結案在 toCompareRun 保留實際動作 act", async () => {
    const fixture = await loadPromiseFixture();
    const row = scorePromiseCase(fixture.cases.find((c) => c.id === "mf-confirmed")!, {
      outcome: "close",
      closed: true,
      finalState: "closed",
      reminderDue: "",
    });
    expect(toCompareRun({ batchId: "b", label: "c", version: "v2", results: [row] }).results[0]?.did).toBe("act");
  });

  it("compareRegression：現行漏改期 vs 候選誤結案，外層守門必計誤做 1 且不可採納", async () => {
    const fixture = await loadPromiseFixture();
    const item = fixture.cases.find((c) => c.id === "mf-confirmed")!;
    const baselineResults = [scorePromiseCase(item, { outcome: "no_change", finalState: "open", reminderDue: "2030-03-11" })];
    const candidateResults = [scorePromiseCase(item, { outcome: "close", closed: true, finalState: "closed", reminderDue: "" })];
    const report = comparePromiseRuns({
      fixture,
      cases: [item],
      baselineResults,
      candidateResults,
      selected: "candidate",
    });
    expect([report.candidate.誤做, report.可選候選]).toEqual([1, false]);
    expect(report.品質退步.有退步).toBe(true);
    expect([report.candidate.答對, report.candidate.漏做]).toEqual(["0/1", 1]);
  });

  it("mixedUndated：已加入待辦沒有期限時不可借用待確認項目的日期", async () => {
    const fixture = await loadPromiseFixture();
    const todo = { text: "補報價", due: "2030-03-13", dealId: fixture.scenario.dealId };
    const row = await runFake("mt-confirmed", {
      todos: [
        { ...todo, dealId: "" },
        { text: "補報價", dealId: fixture.scenario.dealId },
      ],
    });
    expect([row.status, row.actualDueDate, row.reminderDue]).toEqual(["fail", "", ""]);
  });
});
