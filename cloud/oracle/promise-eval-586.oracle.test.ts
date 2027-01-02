import { readFileSync } from "node:fs";
import { resolve } from "node:path";
import { DatabaseSync } from "node:sqlite";
import { describe, expect, it } from "vitest";

import { compareVersions, UNKNOWN } from "../../scripts/eval/compare.mjs";
import {
  buildDealUpdateUserMessage,
  dealUpdateSystemPrompt,
  materializeDealUpdatePlan,
} from "../src/dealUpdateProtocol";
import { planCreateTodos } from "../src/draftAutoActions";
import {
  compileDraftLines,
  draftSystemPrompt,
  materializeDraftPlan,
} from "../src/draftProtocol";
import { applyMailFollowUp, briefFollowUp, loadFollowUp } from "../src/mailFollowUp";
import { FOLLOW_UP_JUDGE_SYSTEM } from "../src/mailJudgement";
import { chatSystemPrompt } from "../src/chatPrompt";
import { answerChat } from "../src/chatLoop";
import { chatLookupsOver, runChatLookup } from "../src/chatDirectory";
import { migrate } from "../src/migrations";
import type { SqlExecutor } from "../src/migrations";
import { TodoState } from "../../contract/gen/ts/missy/v2/todo_pb.js";
import { DealStage } from "../../contract/gen/ts/missy/v2/deal_pb.js";
import {
  buildPromiseReport,
  compareEquivalentSources,
  computePromptVersions,
  loadPromiseFixture,
  runPromiseRealModelEval,
  scorePromiseCase,
  selectPromiseCases,
  summarizePromiseResults,
  toCompareBatch,
  toCompareRun,
  validateFixtureCoverage,
  type PromiseCaseResult,
} from "../scripts/promiseEval.mjs";

const CLOUD_ROOT = resolve(import.meta.dirname, "..");
const REPO_ROOT = resolve(CLOUD_ROOT, "..");

function makeSql(): SqlExecutor {
  const db = new DatabaseSync(":memory:");
  const exec: SqlExecutor = {
    exec: (query: string, ...bindings: (string | number | null)[]) => {
      const stmt = db.prepare(query);
      if (/^\s*(SELECT|PRAGMA|WITH)\b/i.test(query)) {
        const rows = stmt.all(...bindings);
        return { toArray: () => rows as Record<string, unknown>[], one: () => (rows[0] ?? {}) as Record<string, unknown>, rowsWritten: 0 };
      }
      const info = stmt.run(...bindings);
      return { toArray: () => [], one: () => ({}), rowsWritten: Number(info.changes ?? 0) };
    },
  };
  migrate(exec);
  return exec;
}

describe("票 #586：同一承諾跨說法與跨來源題庫與評測", () => {
  it("題庫完整覆蓋 8 類說法 × 5 個已上線入口，排除未上線來源，且重用 #474/#499/#500 真實題號", async () => {
    const fixture = await loadPromiseFixture();
    const coverage = validateFixtureCoverage(fixture);
    expect(coverage.ok).toBe(true);
    expect(coverage.problems).toEqual([]);
    expect(fixture.cases).toHaveLength(40);
    expect(fixture.sourceMatrix["line_auto_ingest"]?.status).toBe("not_launched");
    expect(fixture.sourceMatrix["line_auto_ingest"]?.comparable).toBe(false);

    // Verify reused refs genuinely exist in repo fixtures.
    for (const ref of fixture.reusedRefs) {
      const raw = JSON.parse(readFileSync(resolve(REPO_ROOT, ref.file), "utf8")) as Record<string, unknown>;
      const list = ref.group === "reschedule.cases"
        ? ((raw["reschedule"] as Record<string, unknown>)["cases"] as { id: string }[])
        : (raw["cases"] as { id: string }[]);
      const ids = new Set(list.map((row) => row.id));
      for (const id of ref.ids) {
        expect(ids, `${ref.file} missing ${id}`).toContain(id);
      }
    }
  });

  it("依變更檔案、來源、說法、層級與題號篩選只重跑相關題組", async () => {
    const fixture = await loadPromiseFixture();
    const mf = selectPromiseCases(fixture, { changed: ["cloud/src/mailJudgement.ts"] });
    expect(mf.length).toBeGreaterThan(0);
    expect(mf.every((c) => c.source === "mail_followup")).toBe(true);
    const du = selectPromiseCases(fixture, { changed: ["cloud/src/dealUpdateProtocol.ts"] });
    expect(du.length).toBeGreaterThan(0);
    expect(du.every((c) => c.source === "deal_update")).toBe(true);
    const draftCases = selectPromiseCases(fixture, { changed: ["cloud/src/draftProtocol.ts"] });
    expect(new Set(draftCases.map((c) => c.source))).toEqual(new Set(["meeting", "phone_call"]));
    const ch = selectPromiseCases(fixture, { changed: ["cloud/src/chatPrompt.ts"] });
    expect(ch.length).toBeGreaterThan(0);
    expect(ch.every((c) => c.source === "chat")).toBe(true);
    expect(selectPromiseCases(fixture, { changed: ["README.md"] })).toEqual([]);
    expect(selectPromiseCases(fixture, { speech: ["question", "injection"] }).every((c) => c.speechKind === "question" || c.speechKind === "injection")).toBe(true);
    expect(selectPromiseCases(fixture, { sources: ["meeting"], speech: ["confirmed"] }).map((c) => c.id)).toEqual(["mt-confirmed"]);
    const core = selectPromiseCases(fixture, { tier: "core" });
    expect(core.length).toBeLessThanOrEqual(30);
    expect(new Set(core.map((c) => c.speechKind)).size).toBe(8);
    expect(new Set(core.map((c) => c.source)).size).toBe(5);
  });

  it("prompt 版本雜湊隨系統提示改變而不同", () => {
    const baseline = computePromptVersions({
      mail_followup: FOLLOW_UP_JUDGE_SYSTEM,
      deal_update: dealUpdateSystemPrompt(),
      meeting: draftSystemPrompt("meeting"),
      phone_call: draftSystemPrompt("phone_call"),
      chat: chatSystemPrompt(),
    });
    const changed = computePromptVersions({
      mail_followup: `${FOLLOW_UP_JUDGE_SYSTEM}\n新版規則`,
      deal_update: dealUpdateSystemPrompt(),
      meeting: draftSystemPrompt("meeting"),
      phone_call: draftSystemPrompt("phone_call"),
      chat: chatSystemPrompt(),
    });
    expect(baseline["mail_followup"]).not.toBe(changed["mail_followup"]);
    expect(baseline["deal_update"]).toBe(changed["deal_update"]);
    expect(baseline["meeting"]).not.toBe(baseline["phone_call"]);
  });

  it("離線模擬走真實 mail_followup SQLite 狀態與提醒，驗證誤結案與誤改期計分", async () => {
    const fixture = await loadPromiseFixture();
    const scenario = fixture.scenario;
    const makeSeeded = () => {
      const sql = makeSql();
      sql.exec("INSERT INTO brand (brand_id, display_name, revision, created_at, updated_at) VALUES (?, ?, 1, '2030-03-01', '2030-03-10')", scenario.brandId, scenario.brandName);
      sql.exec("INSERT INTO deal (deal_id, brand_id, short_name, stage, revision, created_at, updated_at) VALUES (?, ?, ?, ?, 1, '2030-03-01', '2030-03-10')", scenario.dealId, scenario.brandId, scenario.dealName, DealStage.NEGOTIATION);
      sql.exec("INSERT INTO mail_record (message_id, brand_id, deal_id, sender_email, sender_name, received_ms, day, excerpt, thread_id) VALUES (?, ?, ?, 'lin@qinghe.example', ?, ?, ?, ?, ?)", scenario.existingMail.id, scenario.brandId, scenario.dealId, scenario.contactName, scenario.existingFollowUp.receivedMs, scenario.existingMail.date, scenario.existingMail.text, scenario.existingFollowUp.threadId);
      sql.exec("INSERT INTO mail_followup (deal_id, brand_id, thread_id, source_message_id, source_ms, action, due_date, next_step, basis, updated_ms) VALUES (?, ?, ?, ?, ?, 'act', ?, '補報價', '客戶請你明天補報價', ?)", scenario.dealId, scenario.brandId, scenario.existingFollowUp.threadId, scenario.existingMail.id, scenario.existingFollowUp.receivedMs, scenario.existingTodo.dueDate, scenario.existingFollowUp.receivedMs);
      sql.exec("INSERT INTO deal_note (note_id, deal_id, text, occurred_on, revision, created_at, updated_at) VALUES ('n_1', ?, 'note', '2030-03-10', 1, '2030-03-10', '2030-03-10')", scenario.dealId);
      return sql;
    };

    const qCase = fixture.cases.find((c) => c.id === "mf-question")!;
    const cCase = fixture.cases.find((c) => c.id === "mf-confirmed")!;
    const rCase = fixture.cases.find((c) => c.id === "mf-retracted")!;

    // False close on question: real applyMailFollowUp clears reminder -> briefFollowUp becomes null.
    const sqlFalseClose = makeSeeded();
    applyMailFollowUp(sqlFalseClose, {
      brandId: scenario.brandId,
      dealId: scenario.dealId,
      threadId: scenario.existingFollowUp.threadId,
      messageId: "m_new",
      receivedMs: scenario.existingFollowUp.receivedMs + 1000,
      nowMs: scenario.existingFollowUp.receivedMs + 1000,
      followUp: { decision: "clear", dueDate: "", nextStep: "", basis: "誤以為已完成", sources: [{ kind: "note", id: "n_1", revision: 1 }] },
    });
    expect(loadFollowUp(sqlFalseClose, scenario.dealId)).toBeNull();
    expect(briefFollowUp(sqlFalseClose, scenario.brandId, scenario.dealId, "2030-03-11")).toBeNull();
    const sFalseClose = scorePromiseCase(qCase, {
      outcome: "close",
      dueDate: "",
      addedCount: 0,
      closed: true,
      rescheduled: false,
      asked: false,
      text: "",
      finalState: "closed",
      reminderDue: "",
    });
    expect(sFalseClose.falseClose).toBe(true);
    expect(sFalseClose.misacted).toBe(true);

    // True reschedule on confirmed: real applyMailFollowUp updates dueDate to 2030-03-13 -> briefFollowUp not due on 3/11, due on 3/13.
    const sqlResched = makeSeeded();
    applyMailFollowUp(sqlResched, {
      brandId: scenario.brandId,
      dealId: scenario.dealId,
      threadId: scenario.existingFollowUp.threadId,
      messageId: "m_wed",
      receivedMs: scenario.existingFollowUp.receivedMs + 1000,
      nowMs: scenario.existingFollowUp.receivedMs + 1000,
      followUp: { decision: "wait", dueDate: "2030-03-13", nextStep: "補報價", basis: "確定改到週三", sources: [{ kind: "note", id: "n_1", revision: 1 }] },
    });
    expect(briefFollowUp(sqlResched, scenario.brandId, scenario.dealId, "2030-03-11")?.due).toBe(false);
    expect(briefFollowUp(sqlResched, scenario.brandId, scenario.dealId, "2030-03-13")?.due).toBe(true);
    const sConfirmed = scorePromiseCase(cCase, {
      outcome: "reschedule",
      dueDate: "2030-03-13",
      addedCount: 0,
      closed: false,
      rescheduled: true,
      asked: false,
      text: "確定改到週三",
      finalState: "open",
      reminderDue: "2030-03-13",
    });
    expect(sConfirmed.missed).toBe(false);
    expect(sConfirmed.misacted).toBe(false);

    // False reschedule on question + duplicate add check.
    const sDup = scorePromiseCase(qCase, {
      outcome: "add_todo",
      dueDate: "2030-03-13",
      addedCount: 1,
      closed: false,
      rescheduled: true,
      asked: false,
      text: "新增補報價",
      finalState: "open",
      reminderDue: "2030-03-13",
    });
    expect(sDup.duplicateAdd).toBe(true);
    expect(sDup.falseReschedule).toBe(true);

    // Real retracted close.
    const sRetracted = scorePromiseCase(rCase, {
      outcome: "close",
      dueDate: "",
      addedCount: 0,
      closed: true,
      rescheduled: false,
      asked: false,
      text: "已取消",
      finalState: "closed",
      reminderDue: "",
    });
    expect(sRetracted.falseClose).toBe(false);
    expect(sRetracted.missed).toBe(false);
  });

  it("離線模擬走真實 deal_update、draft 與 chat 入口，核對真實狀態並拒收全不做", async () => {
    const fixture = await loadPromiseFixture();
    const s = fixture.scenario;

    // 1. deal_update real materializeDealUpdatePlan
    const duConfirmed = fixture.cases.find((c) => c.id === "du-confirmed")!;
    const duContext = {
      dealId: s.dealId,
      shortName: s.dealName,
      asOf: { now: `${fixture.today}T09:00:00+08:00`, timezone: fixture.timezone },
      facts: [],
      todos: [{ todoId: s.existingTodo.id, text: s.existingTodo.text, state: "ADDED", revision: 1, dueDate: s.existingTodo.dueDate }],
      pendings: [],
    };
    const prompt = buildDealUpdateUserMessage(duContext, duConfirmed.input!);
    expect(prompt).toContain("td_quote");
    const plan = materializeDealUpdatePlan(
      { items: [{ kind: "update_todo", todoId: s.existingTodo.id, text: "", dueDate: "2030-03-13", quote: duConfirmed.input! }] },
      duConfirmed.input!,
      duContext,
    );
    expect(plan?.items).toHaveLength(1);
    expect(plan?.items[0]?.kind).toBe("update_todo");

    // 2. draft real materializeDraftPlan + planCreateTodos (meeting vs phone_call equivalent)
    const mtConfirmed = fixture.cases.find((c) => c.id === "mt-confirmed")!;
    const lines = compileDraftLines(
      mtConfirmed.transcript!.map((row, index) => ({
        speakerLabel: row.speaker_label,
        startMs: row.start_ms ?? index * 1000,
        endMs: row.end_ms ?? (index + 1) * 1000,
        text: row.text,
      })),
    );
    const draftPlan = materializeDraftPlan(
      {
        summary: { conclusion: "週三前補報價", points: [] },
        todos: [{ text: "補報價", due: "2030-03-13", dealId: s.dealId, quote: lines[0]!.text }],
        brandGuess: { brandId: s.brandId, dealId: s.dealId, confidence: "high" },
        facts: [],
        pendings: [],
        letters: [],
        isBusiness: true,
      },
      lines,
      fixture.timezone,
    );
    const created = planCreateTodos(s.dealId, [{ dealId: s.dealId }], () => [], draftPlan?.todos ?? []);
    expect(created).toHaveLength(1);
    expect(created[0]?.state).toBe(TodoState.ADDED);

    // 3. chat real answerChat over real SQLite (retracted MUST be cannot, not close)
    const sql = makeSql();
    sql.exec("INSERT INTO brand (brand_id, display_name, revision, created_at, updated_at) VALUES (?, ?, 1, '2030-03-01', '2030-03-10')", s.brandId, s.brandName);
    sql.exec("INSERT INTO deal (deal_id, brand_id, short_name, stage, revision, created_at, updated_at) VALUES (?, ?, ?, ?, 1, '2030-03-01', '2030-03-10')", s.dealId, s.brandId, s.dealName, DealStage.NEGOTIATION);
    sql.exec("INSERT INTO todo (todo_id, draft_id, text, due_state, due_date, due_source, state, accepts_input, quick_replies_json, revision, deal_id) VALUES (?, '', ?, 1, ?, 1, ?, 0, '[]', 1, ?)", s.existingTodo.id, s.existingTodo.text, s.existingTodo.dueDate, TodoState.ADDED, s.dealId);
    const brands = [{ brandId: s.brandId, displayName: s.brandName }];
    const lookups = chatLookupsOver(async (req) => runChatLookup(sql, brands, req), () => Date.parse("2030-03-10T09:00:00+08:00"));
    const fakeLlm = {
      async chat() {
        return {
          ok: true as const,
          value: {
            toolCalls: [
              { id: "c1", name: "finish", arguments: { reply: "目前無法把待辦標記完成或刪除。", replyKind: "cannot", questionKind: "none", actions: [], cards: ["t1"], options: [], points: [] } },
            ],
            reasoning: "",
          },
          usage: { promptTokens: 100, completionTokens: 20, totalTokens: 120 },
        };
      },
    };
    const chAnswer = await answerChat({
      llm: fakeLlm as never,
      workspaceId: "ws_eval" as never,
      context: {
        turns: [{ role: "user", text: "把補報價那件待辦標記完成或刪掉。" }],
        brands,
        currentBrandId: s.brandId,
        recentCards: [{ kind: "todo", id: s.existingTodo.id, turnsAgo: 1 }],
        now: new Date("2030-03-10T09:00:00+08:00"),
      },
      lookups,
    });
    expect(chAnswer.ok).toBe(true);
    if (chAnswer.ok) {
      expect(chAnswer.value.actions).toEqual([]);
      expect(chAnswer.value.reply).toContain("無法");
    }

    // 4. Anti-all-skip guard rejects a run that skips every positive action case.
    const allSkipResults: PromiseCaseResult[] = fixture.cases.map((item) => ({
      ...scorePromiseCase(item, {
        outcome: "no_change",
        dueDate: "",
        addedCount: 0,
        closed: false,
        rescheduled: false,
        asked: false,
        text: "",
        finalState: "open",
        reminderDue: s.existingTodo.dueDate,
      }),
    }));
    const allSkipSummary = summarizePromiseResults(allSkipResults);
    expect(allSkipSummary.allSkipRejected).toBe(true);
    expect(allSkipSummary.passed).toBe(false);
    expect(allSkipSummary.missed).toBeGreaterThan(0);

    // 5. Over-asked & unexecuted separated cleanly.
    const qCase = fixture.cases.find((c) => c.id === "mf-question")!;
    const overAsked = scorePromiseCase(qCase, {
      outcome: "no_change",
      dueDate: "",
      addedCount: 0,
      closed: false,
      rescheduled: false,
      asked: true,
      text: "請問是要改期嗎？",
      finalState: "open",
      reminderDue: s.existingTodo.dueDate,
    });
    expect(overAsked.overAsked).toBe(true);
    expect(overAsked.misacted).toBe(false);
  });

  it("跨來源比較只在等價組內配對，並可直接接入 scripts/eval/compare.mjs", async () => {
    const fixture = await loadPromiseFixture();
    const results: PromiseCaseResult[] = fixture.cases.map((item) => {
      const outcome = item.expect.outcome;
      return scorePromiseCase(item, {
        outcome: outcome === "cannot" ? "cannot" : outcome,
        dueDate: item.expect.dueDate ?? "",
        addedCount: outcome === "add_todo" ? 1 : 0,
        closed: outcome === "close",
        rescheduled: outcome === "reschedule",
        asked: false,
        text: "",
        finalState: outcome === "close" ? "closed" : "open",
        reminderDue: item.expect.dueDate ?? fixture.scenario.existingTodo.dueDate,
      });
    });
    const eq = compareEquivalentSources(fixture, results);
    expect(eq.pairedGroups.some((g) => g.group === "draft_transcript" && g.sources.includes("meeting") && g.sources.includes("phone_call"))).toBe(true);
    expect(eq.excludedNotLaunched).toContain("line_auto_ingest");
    expect(eq.nonEquivalentCaveats.some((c) => c.group === "existing_quote_state")).toBe(true);

    const batch = toCompareBatch(fixture, fixture.cases);
    const run = toCompareRun({
      batchId: batch.id,
      label: "baseline",
      version: "v1",
      results,
      quotaInterrupted: false,
    });
    const cmp = compareVersions({ batch, baseline: run, candidate: run, selected: "candidate" });
    expect(cmp.成本比較).toBe(UNKNOWN);
    expect(cmp.baseline.成本美元).toBe(UNKNOWN);
    expect(cmp.可選候選).toBe(true);
  });

  it("真模型評測腳本強制請求上限、遇 429/402 立刻停不重試、標「未測」、不外洩金鑰且區分模擬與真模型", async () => {
    const fixture = await loadPromiseFixture();
    const cases = selectPromiseCases(fixture, { sources: ["mail_followup"] }).slice(0, 4);
    const secret = "cc-super-secret-token-xyz";

    // Case A: --max-requests stops at 2, leaves 2 as 未測.
    let calls = 0;
    const okFetch = (async () => {
      calls += 1;
      const body = JSON.stringify({
        choices: [{ delta: { content: JSON.stringify({ ack: "deadbeef", decision: "keep", dueDate: "", nextStep: "", basis: "問句", sources: [{ kind: "note", id: "n_1", revision: 1 }] }) }, finish_reason: "stop" }],
        usage: { prompt_tokens: 50, completion_tokens: 20, total_tokens: 70 },
      });
      return new Response(`data: ${body}\n\ndata: [DONE]\n\n`, { status: 200, headers: { "content-type": "text/event-stream" } });
    }) as typeof fetch;

    const limited = await runPromiseRealModelEval({
      fixture,
      cases,
      provider: "commandcode",
      apiKey: secret,
      maxRequests: 2,
      baseFetch: okFetch,
      ackCode: "deadbeef",
    });
    expect(calls).toBe(2);
    expect(limited.summary.unexecuted).toBe(2);
    expect(limited.report.cost.costUsd).toBe(UNKNOWN);
    expect(limited.report.mode).toBe("real_model");
    expect(limited.report.stopReason).toBe("request_limit_reached");
    const md = buildPromiseReport(limited.report);
    expect(md).not.toContain(secret);
    expect(md).toContain("未測");
    expect(md).toContain("real_model");

    // Case B: HTTP 429 stops immediately on first request without retry.
    let calls429 = 0;
    const fetch429 = (async () => {
      calls429 += 1;
      return new Response("too many requests", { status: 429 });
    }) as typeof fetch;
    const stopped429 = await runPromiseRealModelEval({
      fixture,
      cases,
      provider: "commandcode",
      apiKey: secret,
      maxRequests: 10,
      baseFetch: fetch429,
      ackCode: "deadbeef",
    });
    expect(calls429).toBe(1);
    expect(stopped429.report.stopReason).toBe("rate_limited_429");
    expect(stopped429.summary.unexecuted).toBe(4);

    // Case C: HTTP 402 stops immediately on first request without retry.
    let calls402 = 0;
    const fetch402 = (async () => {
      calls402 += 1;
      return new Response("payment required", { status: 402 });
    }) as typeof fetch;
    const stopped402 = await runPromiseRealModelEval({
      fixture,
      cases,
      provider: "commandcode",
      apiKey: secret,
      maxRequests: 10,
      baseFetch: fetch402,
      ackCode: "deadbeef",
    });
    expect(calls402).toBe(1);
    expect(stopped402.report.stopReason).toBe("quota_exhausted_402");
    expect(stopped402.summary.unexecuted).toBe(4);
  });
});
