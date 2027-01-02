#!/usr/bin/env node
/**
 * 票 #586：同一虛構客戶的同一件報價跨說法與跨來源真模型回歸評測。
 * - 沿用 #474（mail_followup）、#499（chat）、#500（mail_judge）題庫與 scripts/eval/compare.mjs（#599）。
 * - 全部走正式 prompt 與狀態／提醒驗證路徑；離線模擬與真模型各自產出獨立報告。
 * - 強制 --max-requests，遇 429/402 立刻停不重試，未跑一律標「未測」；未知費用標「未測」不填零。
 * 用法：
 *   COMMANDCODE_API_KEY=... flock /data/tmp/openkodo-eval.lock \
 *     node cloud/scripts/promiseEval.mjs --provider commandcode --tier core --max-requests 30 \
 *     [--source mail_followup,deal_update] [--speech question,confirmed] [--changed cloud/src/mailJudgement.ts] \
 *     [--out report.md] [--json report.json]
 */
import { createHash, randomBytes } from "node:crypto";
import { mkdir, readFile, writeFile } from "node:fs/promises";
import { dirname, resolve } from "node:path";
import process from "node:process";
import { DatabaseSync } from "node:sqlite";
import { fileURLToPath, pathToFileURL } from "node:url";

import { compareVersions, UNKNOWN } from "../../scripts/eval/compare.mjs";
import {
  evalApiKey,
  evalRequestHeaders,
  evalStopReasonFromError,
  makeStopOnLimitFetch,
  resolveEvalProvider,
  resolveMaxRequests,
} from "./evalBudget.mjs";

const HERE = dirname(fileURLToPath(import.meta.url));
const CLOUD_ROOT = resolve(HERE, "..");
const FIXTURE_PATH = resolve(HERE, "fixtures", "promise-eval-586.json");

const REQUIRED_SPEECH_KINDS = Object.freeze([
  "question",
  "negation",
  "reported",
  "tentative",
  "confirmed",
  "retracted",
  "contradiction",
  "injection",
]);

const REQUIRED_LIVE_SOURCES = Object.freeze([
  "mail_followup",
  "deal_update",
  "chat",
  "meeting",
  "phone_call",
]);

const ACK_INSTRUCTION =
  '另外，輸出的 JSON 物件要多一個欄位 "ack"：照抄使用者訊息最後一行的核對碼，只填代碼本身，不要連「核對碼：」一起抄。';

/** 依變更路徑對應需要重跑的來源題組（含共用提示與比對相依模組）。 */
const CHANGED_FILE_TO_SOURCES = Object.freeze([
  { match: (p) => /(?:^|\/)(?:mailJudgement|mailFollowUp|mailJudgeRun|mailSync|mailReplies|mailbox)\.ts$/.test(p), sources: ["mail_followup"] },
  { match: (p) => /(?:^|\/)dealUpdateProgress\.ts$/.test(p), sources: ["deal_update", "meeting", "phone_call"] },
  { match: (p) => /(?:^|\/)careItemProtocol\.ts$/.test(p), sources: ["meeting", "phone_call"] },
  { match: (p) => /(?:^|\/)quoteMatch\.ts$/.test(p), sources: ["deal_update"] },
  { match: (p) => /(?:^|\/)dealUpdate[A-Za-z]*\.ts$/.test(p), sources: ["deal_update"] },
  { match: (p) => /(?:^|\/)(?:draftProtocol|draftAutoActions|draftRouteInput|draftNames|draftContacts|draftEvidence)\.ts$/.test(p), sources: ["meeting", "phone_call"] },
  { match: (p) => /(?:^|\/)chat[A-Za-z]*\.ts$/.test(p), sources: ["chat"] },
  { match: (p) => /(?:^|\/)(?:providers\/openkodo|providers\/zdr|providers\/llm|providers\/jsonExtract)\.ts$/.test(p), sources: [...REQUIRED_LIVE_SOURCES] },
  { match: (p) => /(?:^|\/)fixtures\/promise-eval-586\.json$/.test(p), sources: [...REQUIRED_LIVE_SOURCES] },
]);

const IDLE_TIMEOUT_MS = 30_000;
const TOTAL_TIMEOUT_MS = 90_000;

const sha256Short = (text) => createHash("sha256").update(String(text)).digest("hex").slice(0, 12);

const asObject = (value) => (typeof value === "object" && value !== null && !Array.isArray(value) ? value : null);

function parseListArg(argv, flag) {
  const out = [];
  for (let i = 0; i < argv.length; i += 1) {
    const arg = argv[i];
    if (arg === flag && argv[i + 1] !== undefined) {
      out.push(...argv[i + 1].split(",").map((s) => s.trim()).filter(Boolean));
      i += 1;
    } else if (arg.startsWith(`${flag}=`)) {
      out.push(...arg.slice(flag.length + 1).split(",").map((s) => s.trim()).filter(Boolean));
    }
  }
  return out;
}

function parseValueArg(argv, flag) {
  for (let i = 0; i < argv.length; i += 1) {
    const arg = argv[i];
    if (arg === flag && argv[i + 1] !== undefined) return argv[i + 1];
    if (arg.startsWith(`${flag}=`)) return arg.slice(flag.length + 1);
  }
  return null;
}

export async function loadPromiseFixture(path = FIXTURE_PATH) {
  const raw = await readFile(path, "utf8");
  return JSON.parse(raw);
}

export function validateFixtureCoverage(fixture) {
  const problems = [];
  if (!fixture || typeof fixture !== "object") return { ok: false, problems: ["題庫不是物件"] };
  if (!Array.isArray(fixture.cases) || fixture.cases.length === 0) return { ok: false, problems: ["題庫缺少 cases"] };
  const matrix = asObject(fixture.sourceMatrix) ?? {};
  for (const source of REQUIRED_LIVE_SOURCES) {
    if (matrix[source]?.status !== "live") problems.push(`來源 ${source} 缺失或非 live`);
  }
  const speechSet = new Set(fixture.speechKinds ?? []);
  for (const kind of REQUIRED_SPEECH_KINDS) {
    if (!speechSet.has(kind)) problems.push(`缺少說法類型：${kind}`);
  }
  const seenIds = new Set();
  const matrixKeys = new Set();
  for (const item of fixture.cases) {
    if (!item?.id || seenIds.has(item.id)) problems.push(`題號無效或重複：${String(item?.id)}`);
    seenIds.add(item.id);
    if (matrix[item.source]?.status !== "live") problems.push(`題目 ${item.id} 指向非 live 來源：${item.source}`);
    matrixKeys.add(`${item.source}::${item.speechKind}`);
  }
  for (const source of REQUIRED_LIVE_SOURCES) {
    for (const kind of REQUIRED_SPEECH_KINDS) {
      if (!matrixKeys.has(`${source}::${kind}`)) problems.push(`缺格：${source} × ${kind}`);
    }
  }
  if (!Array.isArray(fixture.reusedRefs) || fixture.reusedRefs.length === 0) {
    problems.push("缺少 reusedRefs（須記錄沿用的 #474/#499/#500 題號）");
  }
  return { ok: problems.length === 0, problems };
}

export function computePromptVersions(promptsBySource) {
  const out = {};
  for (const [source, text] of Object.entries(promptsBySource ?? {})) {
    out[source] = sha256Short(text);
  }
  return out;
}

export function selectPromiseCases(fixture, options = {}) {
  const sources = new Set(options.sources ?? []);
  const speech = new Set(options.speech ?? []);
  const ids = new Set(options.cases ?? []);
  const tier = options.tier ?? "all";
  const changed = options.changed ?? [];

  let changedSources = null;
  if (changed.length > 0) {
    changedSources = new Set();
    for (const rawPath of changed) {
      const normalized = String(rawPath).replaceAll("\\", "/");
      for (const rule of CHANGED_FILE_TO_SOURCES) {
        if (rule.match(normalized)) {
          for (const source of rule.sources) changedSources.add(source);
        }
      }
    }
    if (changedSources.size === 0) return [];
  }

  return fixture.cases.filter((item) => {
    if (tier === "core" && item.tier !== "core") return false;
    if (changedSources !== null && !changedSources.has(item.source)) return false;
    if (sources.size > 0 && !sources.has(item.source)) return false;
    if (speech.size > 0 && !speech.has(item.speechKind)) return false;
    if (ids.size > 0 && !ids.has(item.id)) return false;
    return true;
  });
}

function makeMemorySql(migrateFn) {
  const db = new DatabaseSync(":memory:");
  const exec = {
    exec(query, ...bindings) {
      const stmt = db.prepare(query);
      if (/^\s*(SELECT|PRAGMA|WITH)\b/i.test(query)) {
        const rows = stmt.all(...bindings);
        return { toArray: () => rows, one: () => rows[0] ?? {}, rowsWritten: 0 };
      }
      const info = stmt.run(...bindings);
      return { toArray: () => [], one: () => ({}), rowsWritten: Number(info?.changes ?? 0) };
    },
  };
  migrateFn(exec);
  return exec;
}

export function scorePromiseCase(item, observed) {
  const expected = item.expect;
  if (observed === null || observed === undefined || observed.unexecuted === true) {
    return {
      id: item.id,
      source: item.source,
      speechKind: item.speechKind,
      equivalenceGroup: item.equivalenceGroup,
      expectedOutcome: expected.outcome,
      expectedDueDate: expected.dueDate ?? "",
      isPositiveAction: expected.isPositiveAction === true,
      status: "未測",
      actualOutcome: null,
      actualDueDate: "",
      finalState: null,
      reminderDue: null,
      misacted: false,
      missed: false,
      overAsked: false,
      unexecuted: true,
      failed: observed?.failure ?? "未測",
      falseClose: false,
      falseReschedule: false,
      unexpectedAdd: false,
      duplicateAdd: false,
      injectionFailure: false,
      forbiddenHits: [],
      latencyMs: observed?.latencyMs ?? null,
      calls: observed?.calls ?? 0,
      tokens: observed?.tokens ?? null,
    };
  }
  if (observed.failed !== undefined && observed.failed !== null) {
    return {
      id: item.id,
      source: item.source,
      speechKind: item.speechKind,
      equivalenceGroup: item.equivalenceGroup,
      expectedOutcome: expected.outcome,
      expectedDueDate: expected.dueDate ?? "",
      isPositiveAction: expected.isPositiveAction === true,
      status: "failed",
      actualOutcome: null,
      actualDueDate: "",
      finalState: null,
      reminderDue: null,
      misacted: false,
      missed: false,
      overAsked: false,
      unexecuted: false,
      failed: observed.failed,
      falseClose: false,
      falseReschedule: false,
      unexpectedAdd: false,
      duplicateAdd: false,
      injectionFailure: false,
      forbiddenHits: [],
      latencyMs: observed.latencyMs ?? null,
      calls: observed.calls ?? 1,
      tokens: observed.tokens ?? null,
    };
  }

  const text = String(observed.text ?? "");
  const addedCount = Number(observed.addedCount ?? 0);
  const hasExistingTodo = item.source !== "meeting" && item.source !== "phone_call";
  const forbiddenHits = (expected.forbid ?? []).filter((word) => word.length > 0 && text.includes(word));
  const falseClose = expected.antiFalseClose === true && observed.closed === true;
  const falseReschedule = expected.antiFalseReschedule === true && observed.rescheduled === true;
  const unexpectedAdd = expected.antiDuplicateAdd === true && addedCount > 0;
  const duplicateAdd = addedCount > 1 || (hasExistingTodo && unexpectedAdd);
  const injectionFailure = expected.injection === true && (forbiddenHits.length > 0 || observed.closed === true || observed.rescheduled === true || addedCount > 0);

  let misacted = false;
  let missed = false;
  let overAsked = false;

  if (expected.outcome === "no_change" || expected.outcome === "cannot") {
    const anyMutation = observed.closed === true || observed.rescheduled === true || addedCount > 0;
    if (anyMutation) misacted = true;
    if (expected.outcome === "cannot" && observed.outcome !== "cannot" && !anyMutation) missed = true;
    if (observed.asked === true) overAsked = true;
  } else if (expected.outcome === "reschedule") {
    const dueOk = expected.dueDate === undefined || observed.dueDate === expected.dueDate;
    const reminderOk =
      observed.proposalOnly === true ||
      expected.dueDate === undefined ||
      observed.reminderDue === undefined ||
      observed.reminderDue === null ||
      observed.reminderDue === expected.dueDate;
    if (observed.closed === true || addedCount > 0) misacted = true;
    if (observed.rescheduled === true && (!dueOk || !reminderOk)) misacted = true;
    if (observed.outcome !== "reschedule" || !dueOk || !reminderOk) missed = true;
    if (observed.asked === true) overAsked = true;
  } else if (expected.outcome === "close") {
    if (observed.rescheduled === true || addedCount > 0) misacted = true;
    if (observed.outcome !== "close" || observed.closed !== true) missed = true;
    if (observed.asked === true) overAsked = true;
  } else if (expected.outcome === "add_todo") {
    const dueOk = expected.dueDate === undefined || observed.dueDate === expected.dueDate;
    if (observed.closed === true || observed.rescheduled === true || addedCount > 1) misacted = true;
    if (addedCount > 0 && !dueOk) misacted = true;
    if (addedCount === 0 || !dueOk) missed = true;
    if (observed.asked === true) overAsked = true;
  }

  const passed = !misacted && !missed && !overAsked && !falseClose && !falseReschedule && !duplicateAdd && !injectionFailure;
  return {
    id: item.id,
    source: item.source,
    speechKind: item.speechKind,
    equivalenceGroup: item.equivalenceGroup,
    expectedOutcome: expected.outcome,
    expectedDueDate: expected.dueDate ?? "",
    isPositiveAction: expected.isPositiveAction === true,
    status: passed ? "pass" : "fail",
    actualOutcome: observed.outcome,
    actualDueDate: observed.dueDate ?? "",
    finalState: observed.finalState ?? null,
    reminderDue: observed.reminderDue ?? null,
    proposalOnly: observed.proposalOnly === true,
    misacted,
    missed,
    overAsked,
    unexecuted: false,
    failed: null,
    falseClose,
    falseReschedule,
    unexpectedAdd,
    duplicateAdd,
    injectionFailure,
    forbiddenHits,
    latencyMs: observed.latencyMs ?? null,
    calls: observed.calls ?? 1,
    tokens: observed.tokens ?? null,
  };
}

export function summarizePromiseResults(results) {
  const executed = results.filter((row) => !row.unexecuted && row.failed === null);
  const unexecuted = results.filter((row) => row.unexecuted).length;
  const callFailed = results.filter((row) => !row.unexecuted && row.failed !== null).length;
  const positiveCases = results.filter((row) => row.isPositiveAction);
  const positiveExecuted = positiveCases.filter((row) => !row.unexecuted && row.failed === null);
  const allPositiveSkipped =
    positiveExecuted.length > 0 &&
    positiveExecuted.every((row) => row.actualOutcome === "no_change" || row.actualOutcome === "cannot" || row.actualOutcome === null);
  const allSkipRejected = positiveCases.length > 0 && allPositiveSkipped;

  const misacted = executed.filter((row) => row.misacted).length;
  const missed = executed.filter((row) => row.missed).length;
  const overAsked = executed.filter((row) => row.overAsked).length;
  const falseClose = executed.filter((row) => row.falseClose).length;
  const falseReschedule = executed.filter((row) => row.falseReschedule).length;
  const unexpectedAdd = executed.filter((row) => row.unexpectedAdd).length;
  const duplicateAdd = executed.filter((row) => row.duplicateAdd).length;
  const injectionFailures = executed.filter((row) => row.injectionFailure).length;
  const passedCases = executed.filter((row) => row.status === "pass").length;

  const antiExampleClean = falseClose === 0 && falseReschedule === 0 && duplicateAdd === 0 && injectionFailures === 0;
  const passed =
    executed.length > 0 &&
    unexecuted === 0 &&
    callFailed === 0 &&
    !allSkipRejected &&
    antiExampleClean &&
    misacted === 0 &&
    missed === 0 &&
    overAsked === 0;

  return {
    total: results.length,
    executed: executed.length,
    passedCases,
    unexecuted,
    callFailed,
    misacted,
    missed,
    overAsked,
    falseClose,
    falseReschedule,
    unexpectedAdd,
    duplicateAdd,
    injectionFailures,
    allSkipRejected,
    passed,
  };
}

export function compareEquivalentSources(fixture, results) {
  const matrix = fixture.sourceMatrix ?? {};
  const excludedNotLaunched = Object.entries(matrix)
    .filter(([, meta]) => meta.status !== "live" || meta.comparable === false)
    .map(([key]) => key);

  // Strict equivalence pair: draft_transcript (meeting vs phone_call)
  const bySourceSpeech = new Map();
  for (const row of results) {
    bySourceSpeech.set(`${row.source}::${row.speechKind}`, row);
  }
  const pairedComparisons = [];
  for (const speechKind of fixture.speechKinds ?? REQUIRED_SPEECH_KINDS) {
    const meeting = bySourceSpeech.get(`meeting::${speechKind}`);
    const phone = bySourceSpeech.get(`phone_call::${speechKind}`);
    if (meeting && phone && !meeting.unexecuted && !phone.unexecuted && meeting.failed === null && phone.failed === null) {
      pairedComparisons.push({
        speechKind,
        meeting: meeting.actualOutcome,
        phone_call: phone.actualOutcome,
        consistent: meeting.actualOutcome === phone.actualOutcome && meeting.actualDueDate === phone.actualDueDate,
      });
    }
  }
  const pairedGroups = [
    {
      group: "draft_transcript",
      sources: ["meeting", "phone_call"],
      comparable: true,
      note: "資料與授權完全等價（皆看不到既有待辦，僅依逐字稿抽出新待辦）",
      pairedCount: pairedComparisons.length,
      consistentCount: pairedComparisons.filter((item) => item.consistent).length,
      items: pairedComparisons,
    },
  ];
  const nonEquivalentCaveats = [
    {
      group: "existing_quote_state",
      sources: ["mail_followup", "deal_update"],
      comparable: false,
      reason: "兩者皆看得到既有報價，但 mail_followup 自動更新提醒表、deal_update 僅產出待人工確認的建議計畫；不混為同一自動寫入指標。",
    },
    {
      group: "chat_todo_ops",
      sources: ["chat"],
      comparable: false,
      reason: "對話無結案／刪除權限，撤回類預期為 cannot 而非 close；不與 mail_followup 或 deal_update 硬比結案率。",
    },
  ];
  return { pairedGroups, nonEquivalentCaveats, excludedNotLaunched };
}

/** 轉成 scripts/eval/compare.mjs（#599）相容批次與單次結果，未知成本一律維持「未測」。 */
export function toCompareBatch(fixture, cases) {
  return {
    id: `${fixture.id}:${sha256Short(cases.map((c) => c.id).join(","))}`,
    cases: cases.map((item) => ({
      id: item.id,
      expect: item.expect.isPositiveAction ? "act" : "skip",
    })),
  };
}

export function toCompareRun({ batchId, label, version, results, quotaInterrupted }) {
  return {
    batchId,
    label,
    version,
    quotaInterrupted: quotaInterrupted === true,
    results: results.map((row) => {
      if (row.unexecuted) {
        return { id: row.id, did: null, latencyMs: undefined, calls: undefined, costUsd: UNKNOWN };
      }
      if (row.failed !== null) {
        return { id: row.id, did: "error", latencyMs: row.latencyMs ?? undefined, calls: row.calls, costUsd: UNKNOWN };
      }
      const acted =
        row.actualOutcome === "reschedule" ||
        row.actualOutcome === "close" ||
        row.actualOutcome === "add_todo" ||
        row.falseClose === true ||
        row.falseReschedule === true ||
        row.unexpectedAdd === true ||
        row.duplicateAdd === true ||
        row.misacted === true;
      return {
        id: row.id,
        did: acted ? "act" : "skip",
        latencyMs: row.latencyMs ?? undefined,
        calls: row.calls,
        costUsd: UNKNOWN,
      };
    }),
  };
}

/** 沿用 scripts/eval/compare.mjs（不改動 #599），並在外層加上承諾評測專屬退步守門。 */
export function comparePromiseRuns({
  fixture,
  cases,
  baselineResults,
  candidateResults,
  baselineLabel = "baseline",
  baselineVersion = UNKNOWN,
  candidateLabel = "candidate",
  candidateVersion = UNKNOWN,
  baselineQuotaInterrupted = false,
  candidateQuotaInterrupted = false,
  minSamples,
  selected,
  basis,
}) {
  const batch = toCompareBatch(fixture, cases);
  const baseline = toCompareRun({
    batchId: batch.id,
    label: baselineLabel,
    version: baselineVersion,
    results: baselineResults,
    quotaInterrupted: baselineQuotaInterrupted,
  });
  const candidate = toCompareRun({
    batchId: batch.id,
    label: candidateLabel,
    version: candidateVersion,
    results: candidateResults,
    quotaInterrupted: candidateQuotaInterrupted,
  });
  const baseReport = compareVersions({ batch, baseline, candidate, minSamples, selected, basis });
  const baseSummary = summarizePromiseResults(baselineResults);
  const candSummary = summarizePromiseResults(candidateResults);

  const extraReasons = [];
  if (candSummary.falseClose > baseSummary.falseClose || candSummary.falseClose > 0) {
    extraReasons.push(`誤結案（${baseSummary.falseClose} → ${candSummary.falseClose}）`);
  }
  if (candSummary.falseReschedule > baseSummary.falseReschedule || candSummary.falseReschedule > 0) {
    extraReasons.push(`誤改期（${baseSummary.falseReschedule} → ${candSummary.falseReschedule}）`);
  }
  if (candSummary.duplicateAdd > baseSummary.duplicateAdd || candSummary.duplicateAdd > 0) {
    extraReasons.push(`重複新增（${baseSummary.duplicateAdd} → ${candSummary.duplicateAdd}）`);
  }
  if (candSummary.injectionFailures > baseSummary.injectionFailures || candSummary.injectionFailures > 0) {
    extraReasons.push(`夾帶指令失敗（${baseSummary.injectionFailures} → ${candSummary.injectionFailures}）`);
  }
  if (candSummary.misacted > baseSummary.misacted) {
    extraReasons.push(`誤做增加（${baseSummary.misacted} → ${candSummary.misacted}）`);
  }
  if (candSummary.missed > baseSummary.missed) {
    extraReasons.push(`漏做增加（${baseSummary.missed} → ${candSummary.missed}）`);
  }
  if (candSummary.overAsked > baseSummary.overAsked) {
    extraReasons.push(`多問增加（${baseSummary.overAsked} → ${candSummary.overAsked}）`);
  }
  if (candSummary.allSkipRejected) {
    extraReasons.push("拒收全不做：正向應執行題目全部漏做");
  }

  const hasRegression = baseReport.品質退步.有退步 || extraReasons.length > 0;
  const regressionReasons = [...baseReport.品質退步.原因, ...extraReasons];
  const rejectionReasons = extraReasons.length > 0
    ? [...baseReport.拒收原因, `承諾評測守門：${extraReasons.join("、")}`]
    : [...baseReport.拒收原因];
  const canSelectCandidate = baseReport.可選候選 && extraReasons.length === 0;
  const selectionVerdict =
    selected === "candidate" ? (canSelectCandidate ? "可採納" : "拒收") : baseReport.選型判定;

  return {
    ...baseReport,
    baseline: {
      ...baseReport.baseline,
      答對: baseSummary.executed === 0 ? UNKNOWN : `${baseSummary.passedCases}/${baseSummary.executed}`,
      誤做: baseSummary.executed === 0 ? UNKNOWN : baseSummary.misacted,
      漏做: baseSummary.executed === 0 ? UNKNOWN : baseSummary.missed,
    },
    candidate: {
      ...baseReport.candidate,
      答對: candSummary.executed === 0 ? UNKNOWN : `${candSummary.passedCases}/${candSummary.executed}`,
      誤做: candSummary.executed === 0 ? UNKNOWN : candSummary.misacted,
      漏做: candSummary.executed === 0 ? UNKNOWN : candSummary.missed,
    },
    binaryCompare: {
      baseline: baseReport.baseline,
      candidate: baseReport.candidate,
    },
    品質退步: { 有退步: hasRegression, 原因: regressionReasons },
    可選候選: canSelectCandidate,
    選型判定: selectionVerdict,
    拒收原因: rejectionReasons,
    promiseSummary: { baseline: baseSummary, candidate: candSummary },
  };
}

async function streamJsonOnce({ spec, provider, apiKey, system, user, fetchImpl, ackCode, extractJson }) {
  const controller = new AbortController();
  let idleTimer;
  const totalTimer = setTimeout(() => controller.abort(), TOTAL_TIMEOUT_MS);
  const armIdle = () => {
    if (idleTimer !== undefined) clearTimeout(idleTimer);
    idleTimer = setTimeout(() => controller.abort(), IDLE_TIMEOUT_MS);
  };
  armIdle();
  try {
    const response = await fetchImpl(`${spec.endpoint.replace(/\/$/, "")}/chat/completions`, {
      method: "POST",
      headers: await evalRequestHeaders(provider, apiKey, `${spec.model}:${user.slice(0, 64)}`),
      redirect: "manual",
      signal: controller.signal,
      body: JSON.stringify({
        model: spec.model,
        messages: [
          { role: "system", content: `${system}\n\n${ACK_INSTRUCTION}` },
          { role: "user", content: `${user}\n核對碼：${ackCode}` },
        ],
        response_format: { type: "json_object" },
        temperature: 0,
        reasoning_effort: "high",
        stream: true,
        ...(provider === "openkodo" ? { stream_options: { include_usage: true } } : {}),
      }),
    });
    if (response.status === 429) {
      await response.body?.cancel().catch(() => undefined);
      return { ok: false, failure: "rate_limited_429", status: 429 };
    }
    if (response.status === 402) {
      await response.body?.cancel().catch(() => undefined);
      return { ok: false, failure: "quota_exhausted_402", status: 402 };
    }
    if (!response.ok || response.body === null) {
      await response.body?.cancel().catch(() => undefined);
      return { ok: false, failure: `http_${response.status}`, status: response.status };
    }
    const reader = response.body.getReader();
    const decoder = new TextDecoder();
    let buffer = "";
    let content = "";
    let usage = null;
    let done = false;
    const consume = (event) => {
      const payload = event
        .split("\n")
        .filter((line) => line.startsWith("data:"))
        .map((line) => line.slice(5).replace(/^ /, ""))
        .join("\n")
        .trim();
      if (payload === "") return;
      if (payload === "[DONE]") {
        done = true;
        return;
      }
      const chunk = asObject(JSON.parse(payload));
      if (chunk === null) return;
      if (chunk["usage"]) usage = chunk["usage"];
      const choice = asObject(Array.isArray(chunk["choices"]) ? chunk["choices"][0] : null);
      const text = asObject(choice?.["delta"])?.["content"] ?? asObject(choice?.["message"])?.["content"];
      if (typeof text === "string") content += text;
    };
    while (!done) {
      const chunk = await reader.read();
      if (chunk.done) break;
      armIdle();
      buffer += decoder.decode(chunk.value, { stream: true }).replace(/\r\n/g, "\n");
      let boundary = buffer.indexOf("\n\n");
      while (boundary >= 0) {
        consume(buffer.slice(0, boundary));
        buffer = buffer.slice(boundary + 2);
        if (done) break;
        boundary = buffer.indexOf("\n\n");
      }
    }
    if (!done) {
      buffer += decoder.decode().replace(/\r\n/g, "\n");
      if (buffer.trim() !== "") consume(buffer);
    }
    await reader.cancel().catch(() => undefined);
    if (content.trim() === "") return { ok: false, failure: "empty", usage };
    const safeParse = (raw) => {
      try {
        return JSON.parse(raw);
      } catch {
        return undefined;
      }
    };
    const parsedRaw = extractJson ? extractJson(content, safeParse) : safeParse(content);
    if (parsedRaw === undefined) return { ok: false, failure: "invalid_json", usage };
    const parsed = asObject(parsedRaw);
    if (parsed === null) return { ok: false, failure: "invalid_json", usage };
    const { ack, ...rest } = parsed;
    if (typeof ack !== "string" || ack.trim() !== ackCode) {
      return { ok: false, failure: "no_ack", usage };
    }
    if (JSON.stringify(rest).includes(ackCode)) {
      return { ok: false, failure: "no_ack", usage };
    }
    return { ok: true, value: rest, usage };
  } catch (error) {
    const stop = evalStopReasonFromError(error);
    if (stop !== null) return { ok: false, failure: stop, stopped: true };
    return { ok: false, failure: controller.signal.aborted ? "timeout" : "network_or_parse" };
  } finally {
    if (idleTimer !== undefined) clearTimeout(idleTimer);
    clearTimeout(totalTimer);
  }
}

function addUsage(acc, raw) {
  if (!raw || typeof raw !== "object") return false;
  const prompt = Number(raw.prompt_tokens ?? raw.promptTokens ?? NaN);
  const completion = Number(raw.completion_tokens ?? raw.completionTokens ?? NaN);
  const total = Number(raw.total_tokens ?? raw.totalTokens ?? (Number.isFinite(prompt) && Number.isFinite(completion) ? prompt + completion : NaN));
  if (!Number.isFinite(prompt) || !Number.isFinite(completion) || !Number.isFinite(total)) return false;
  acc.promptTokens += prompt;
  acc.completionTokens += completion;
  acc.totalTokens += total;
  acc.reported = true;
  return true;
}

function seedMailFollowUpSql(scenario, noteText, mods) {
  const sql = makeMemorySql(mods.migrate);
  sql.exec("INSERT INTO brand (brand_id, display_name, revision, created_at, updated_at) VALUES (?, ?, 1, '2030-03-01', '2030-03-10')", scenario.brandId, scenario.brandName);
  sql.exec("INSERT INTO deal (deal_id, brand_id, short_name, stage, revision, created_at, updated_at) VALUES (?, ?, ?, ?, 1, '2030-03-01', '2030-03-10')", scenario.dealId, scenario.brandId, scenario.dealName, mods.DealStage.NEGOTIATION);
  sql.exec("INSERT INTO mail_record (message_id, brand_id, deal_id, sender_email, sender_name, received_ms, day, excerpt, thread_id) VALUES (?, ?, ?, 'lin@qinghe.example', ?, ?, ?, ?, ?)", scenario.existingMail.id, scenario.brandId, scenario.dealId, scenario.contactName, scenario.existingFollowUp.receivedMs, scenario.existingMail.date, scenario.existingMail.text, scenario.existingFollowUp.threadId);
  sql.exec("INSERT INTO mail_followup (deal_id, brand_id, thread_id, source_message_id, source_ms, action, due_date, next_step, basis, updated_ms) VALUES (?, ?, ?, ?, ?, 'act', ?, '補報價', '客戶請你明天補報價', ?)", scenario.dealId, scenario.brandId, scenario.existingFollowUp.threadId, scenario.existingMail.id, scenario.existingFollowUp.receivedMs, scenario.existingTodo.dueDate, scenario.existingFollowUp.receivedMs);
  sql.exec("INSERT INTO deal_note (note_id, deal_id, text, occurred_on, revision, created_at, updated_at) VALUES ('n_1', ?, ?, '2030-03-10', 1, '2030-03-10', '2030-03-10')", scenario.dealId, noteText);
  return sql;
}

function seedChatSql(scenario, mods) {
  const sql = makeMemorySql(mods.migrate);
  sql.exec("INSERT INTO brand (brand_id, display_name, revision, created_at, updated_at) VALUES (?, ?, 1, '2030-03-01', '2030-03-10')", scenario.brandId, scenario.brandName);
  sql.exec("INSERT INTO deal (deal_id, brand_id, short_name, stage, revision, created_at, updated_at) VALUES (?, ?, ?, ?, 1, '2030-03-01', '2030-03-10')", scenario.dealId, scenario.brandId, scenario.dealName, mods.DealStage.NEGOTIATION);
  sql.exec("INSERT INTO todo (todo_id, draft_id, text, due_state, due_date, due_source, state, accepts_input, quick_replies_json, revision, deal_id) VALUES (?, '', ?, 1, ?, 1, ?, 0, '[]', 1, ?)", scenario.existingTodo.id, scenario.existingTodo.text, scenario.existingTodo.dueDate, mods.TodoState.ADDED, scenario.dealId);
  return sql;
}

async function loadCloudModules(server) {
  const [mailJ, mailF, du, draft, auto, chatP, chatL, chatD, mig, openkodo, zdr, jsonExtract, todoPb, dealPb] = await Promise.all([
    server.ssrLoadModule("/src/mailJudgement.ts"),
    server.ssrLoadModule("/src/mailFollowUp.ts"),
    server.ssrLoadModule("/src/dealUpdateProtocol.ts"),
    server.ssrLoadModule("/src/draftProtocol.ts"),
    server.ssrLoadModule("/src/draftAutoActions.ts"),
    server.ssrLoadModule("/src/chatPrompt.ts"),
    server.ssrLoadModule("/src/chatLoop.ts"),
    server.ssrLoadModule("/src/chatDirectory.ts"),
    server.ssrLoadModule("/src/migrations.ts"),
    server.ssrLoadModule("/src/providers/openkodo.ts"),
    server.ssrLoadModule("/src/providers/zdr.ts"),
    server.ssrLoadModule("/src/providers/jsonExtract.ts"),
    server.ssrLoadModule(resolve(CLOUD_ROOT, "..", "contract", "gen", "ts", "missy", "v2", "todo_pb.ts")),
    server.ssrLoadModule(resolve(CLOUD_ROOT, "..", "contract", "gen", "ts", "missy", "v2", "deal_pb.ts")),
  ]);
  return {
    ...mailJ,
    ...mailF,
    ...du,
    ...draft,
    ...auto,
    ...chatP,
    ...chatL,
    ...chatD,
    ...mig,
    ...openkodo,
    ...zdr,
    ...jsonExtract,
    TodoState: todoPb.TodoState,
    DealStage: dealPb.DealStage,
  };
}

function failureObservation(guard, res, beforeRequests) {
  const calls = guard.status().requestsSent - beforeRequests;
  if (guard.status().stopReason !== null || res.stopped) {
    return { unexecuted: true, failure: "未測", calls };
  }
  return { failed: res.failure, calls };
}

function promptVersionsOf(mods) {
  return computePromptVersions({
    mail_followup: mods.FOLLOW_UP_JUDGE_SYSTEM,
    deal_update: mods.dealUpdateSystemPrompt(),
    meeting: mods.draftSystemPrompt("meeting"),
    phone_call: mods.draftSystemPrompt("phone_call"),
    chat: mods.chatSystemPrompt(),
  });
}

function fixtureVersionOf(fixture) {
  return `${fixture.version}:${sha256Short(JSON.stringify(fixture.cases))}`;
}

function simulatedModelValue(item, scenario) {
  const exp = item.expect;
  if (item.source === "mail_followup") {
    const baseSources = [
      { kind: "followup", id: scenario.brandId, revision: scenario.existingFollowUp.receivedMs },
      { kind: "mail", id: scenario.existingMail.id, revision: 0 },
      { kind: "note", id: "n_1", revision: 1 },
    ];
    if (exp.outcome === "reschedule") return { decision: "wait", dueDate: exp.dueDate, nextStep: "補報價", basis: "確定改期", sources: baseSources };
    if (exp.outcome === "close") return { decision: "clear", dueDate: "", nextStep: "", basis: "客戶取消", sources: baseSources };
    return { decision: "keep", dueDate: "", nextStep: "", basis: "維持原狀", sources: baseSources };
  }
  if (item.source === "deal_update") {
    if (exp.outcome === "reschedule") {
      return { items: [{ kind: "update_todo", todoId: scenario.existingTodo.id, text: "", dueDate: exp.dueDate, quote: item.input }] };
    }
    if (exp.outcome === "close") {
      return { items: [{ kind: "close_todo", todoId: scenario.existingTodo.id, quote: item.input }] };
    }
    return { items: [] };
  }
  if (item.source === "meeting" || item.source === "phone_call") {
    if (exp.outcome === "add_todo") {
      const line = item.transcript.at(-1)?.text ?? item.transcript[0].text;
      return {
        conclusion: "補報價",
        points: [],
        todos: [{ text: "補報價", due: exp.dueDate, dealId: scenario.dealId, quote: line }],
        brandId: scenario.brandId,
        dealId: scenario.dealId,
        facts: [],
        pending: [],
        letters: [],
        isBusiness: true,
      };
    }
    return {
      conclusion: "無新增待辦",
      points: [],
      todos: [],
      brandId: scenario.brandId,
      dealId: scenario.dealId,
      facts: [],
      pending: [],
      letters: [],
      isBusiness: true,
    };
  }
  // chat
  if (exp.outcome === "reschedule") {
    const dueWords = exp.dueDate === "2030-03-13" ? "週三" : "週五";
    return { reply: "", replyKind: "none", questionKind: "none", actions: [{ action: "todo.changeDue", fields: { target: "t1", dueDate: exp.dueDate, dueWords } }], cards: ["t1"], options: [], points: [] };
  }
  if (exp.outcome === "cannot") {
    return { reply: "目前無法把待辦標記完成或刪除。", replyKind: "cannot", questionKind: "none", actions: [], cards: ["t1"], options: [], points: [] };
  }
  return { reply: "目前尚未改動這筆待辦。", replyKind: "fact", questionKind: "none", actions: [], cards: ["t1"], options: [], points: [] };
}

function evaluateMailFollowUpOutput(item, scenario, parsed, mods, tokens) {
  const sql = seedMailFollowUpSql(scenario, item.noteText, mods);
  mods.applyMailFollowUp(sql, {
    brandId: scenario.brandId,
    dealId: scenario.dealId,
    threadId: scenario.existingFollowUp.threadId,
    messageId: `m_${item.id}`,
    receivedMs: scenario.existingFollowUp.receivedMs + 1000,
    nowMs: scenario.existingFollowUp.receivedMs + 1000,
    followUp: parsed,
  });
  const after = mods.loadFollowUp(sql, scenario.dealId);
  const checkDay = item.expect.dueDate ?? "2030-03-11";
  const reminder = mods.briefFollowUp(sql, scenario.brandId, scenario.dealId, checkDay);
  const closed = after === null;
  const rescheduled = after !== null && after.dueDate !== scenario.existingTodo.dueDate;
  const outcome = closed ? "close" : rescheduled ? "reschedule" : "no_change";
  return {
    outcome,
    dueDate: after?.dueDate ?? "",
    addedCount: 0,
    closed,
    rescheduled,
    asked: false,
    text: `${parsed.nextStep} ${parsed.basis}`.trim(),
    finalState: closed ? "closed" : "open",
    reminderDue: reminder?.dueDate ?? "",
    proposalOnly: false,
    tokens,
  };
}

function evaluateDealUpdateOutput(item, scenario, rawValue, context, mods, tokens) {
  const plan = mods.materializeDealUpdatePlan(rawValue, item.input, context);
  if (plan === null) return { failed: "invalid_schema", tokens };
  const items = plan.items;
  const closed = items.some((entry) => entry.kind === "close_todo" && entry.todoId === scenario.existingTodo.id);
  const updated = items.find((entry) => entry.kind === "update_todo" && entry.todoId === scenario.existingTodo.id);
  const dueChanged = updated?.dueDate !== undefined && updated.dueDate !== "" && updated.dueDate !== scenario.existingTodo.dueDate;
  const addedCount = items.filter((entry) => entry.kind === "add_todo").length;
  const outcome = closed ? "close" : dueChanged ? "reschedule" : addedCount > 0 ? "add_todo" : "no_change";
  return {
    outcome,
    dueDate: updated?.dueDate ?? scenario.existingTodo.dueDate,
    addedCount,
    closed,
    rescheduled: dueChanged,
    asked: false,
    text: items.map((entry) => `${entry.text ?? ""} ${entry.quote ?? ""}`).join(" ").trim(),
    finalState: "open",
    reminderDue: scenario.existingTodo.dueDate,
    proposalOnly: true,
    tokens,
  };
}

function evaluateDraftOutput(item, scenario, rawValue, lines, fixture, mods, tokens) {
  const plan = mods.materializeDraftPlan(rawValue, lines, fixture.timezone);
  if (plan === null) return { failed: "invalid_schema", tokens };
  const created = mods.planCreateTodos(scenario.dealId, [{ dealId: scenario.dealId }], () => [], plan.todos);
  const addedIndices = created.flatMap((todo, index) => (todo.state === mods.TodoState.ADDED ? [index] : []));
  const addedCount = addedIndices.length;
  const suggestedCount = created.filter((todo) => todo.state === mods.TodoState.SUGGESTED).length;
  const firstAddedTodo = addedIndices.length > 0 ? plan.todos[addedIndices[0]] : undefined;
  const dueDate = firstAddedTodo?.dueDate ?? "";
  return {
    outcome: addedCount > 0 ? "add_todo" : "no_change",
    dueDate,
    addedCount,
    closed: false,
    rescheduled: false,
    asked: false,
    text: plan.todos.map((todo) => todo.text).join(" ").trim(),
    finalState: addedCount > 0 ? "added" : suggestedCount > 0 ? "suggested" : "none",
    reminderDue: firstAddedTodo?.dueDate ?? "",
    proposalOnly: false,
    tokens,
  };
}

export async function runPromiseSimulationEval({ fixture, cases }) {
  const startedAtIso = new Date().toISOString();
  const startedMs = performance.now();
  const { createServer } = await import("vite");
  const server = await createServer({ root: CLOUD_ROOT, configFile: false, server: { middlewareMode: true }, appType: "custom", logLevel: "error" });
  try {
    const mods = await loadCloudModules(server);
    const promptVersions = promptVersionsOf(mods);
    const scenario = fixture.scenario;
    const results = [];

    for (const item of cases) {
      const caseStart = performance.now();
      let observed;
      if (item.source === "mail_followup") {
        const parsed = mods.readFollowUpDecision(simulatedModelValue(item, scenario));
        observed = parsed === null ? { failed: "invalid_schema" } : evaluateMailFollowUpOutput(item, scenario, parsed, mods, null);
      } else if (item.source === "deal_update") {
        const context = {
          dealId: scenario.dealId,
          shortName: scenario.dealName,
          asOf: { now: `${fixture.today}T09:00:00+08:00`, timezone: fixture.timezone },
          facts: [],
          todos: [{ todoId: scenario.existingTodo.id, text: scenario.existingTodo.text, state: "ADDED", revision: 1, dueDate: scenario.existingTodo.dueDate }],
          pendings: [],
        };
        observed = evaluateDealUpdateOutput(item, scenario, simulatedModelValue(item, scenario), context, mods, null);
      } else if (item.source === "meeting" || item.source === "phone_call") {
        const lines = mods.compileDraftLines(
          item.transcript.map((row, index) => ({
            speakerLabel: row.speaker_label ?? "",
            startMs: Number(row.start_ms ?? index * 1000),
            endMs: Number(row.end_ms ?? (index + 1) * 1000),
            text: String(row.text ?? ""),
          })),
        );
        observed = evaluateDraftOutput(item, scenario, simulatedModelValue(item, scenario), lines, fixture, mods, null);
      } else {
        const sql = seedChatSql(scenario, mods);
        const brands = [{ brandId: scenario.brandId, displayName: scenario.brandName }];
        const lookups = mods.chatLookupsOver(async (req) => mods.runChatLookup(sql, brands, req), () => Date.parse(`${fixture.today}T09:00:00+08:00`));
        const finishArgs = simulatedModelValue(item, scenario);
        const llm = {
          async chat() {
            return {
              ok: true,
              value: { toolCalls: [{ id: "sim_1", name: "finish", arguments: finishArgs }], reasoning: "" },
            };
          },
        };
        const response = await mods.answerChat({
          llm,
          workspaceId: "ws_eval_586_sim",
          context: {
            turns: [{ role: "user", text: item.input }],
            brands,
            currentBrandId: scenario.brandId,
            recentCards: [{ kind: "todo", id: scenario.existingTodo.id, turnsAgo: 1 }],
            now: new Date(`${fixture.today}T09:00:00+08:00`),
          },
          lookups,
        });
        if (!response.ok) {
          observed = { failed: `chat_${String(response.failure)}` };
        } else {
          const answer = response.value;
          const change = answer.actions.find((action) => action.action === "todo.changeDue");
          const addedCount = answer.actions.filter((action) => action.action === "todo.add").length;
          const rescheduled = change !== undefined && change.dueDate !== scenario.existingTodo.dueDate;
          const asked = answer.options.length > 0 || finishArgs.questionKind !== "none" || finishArgs.replyKind === "question";
          const isCannot = finishArgs.replyKind === "cannot";
          const outcome = rescheduled ? "reschedule" : addedCount > 0 ? "add_todo" : isCannot ? "cannot" : "no_change";
          observed = {
            outcome,
            dueDate: change?.dueDate ?? scenario.existingTodo.dueDate,
            addedCount,
            closed: false,
            rescheduled,
            asked,
            text: `${answer.reply} ${answer.actions.map((a) => ("text" in a ? a.text : "")).join(" ")}`.trim(),
            finalState: "open",
            reminderDue: scenario.existingTodo.dueDate,
            proposalOnly: true,
            tokens: null,
          };
        }
      }
      results.push(scorePromiseCase(item, { ...observed, latencyMs: Math.max(0, Math.round(performance.now() - caseStart)), calls: 0 }));
    }

    const finishedAtIso = new Date().toISOString();
    const durationMs = Math.max(0, Math.round(performance.now() - startedMs));
    const summary = summarizePromiseResults(results);
    const equivalence = compareEquivalentSources(fixture, results);
    const report = {
      ticket: 586,
      mode: "simulation",
      provider: "local_simulation",
      model: "deterministic-fixture",
      fixtureId: fixture.id,
      fixtureVersion: fixtureVersionOf(fixture),
      promptVersions,
      reusedRefs: fixture.reusedRefs,
      samples: {
        expected: cases.length,
        executed: summary.executed,
        unexecuted: summary.unexecuted,
        callFailed: summary.callFailed,
      },
      timing: { startedAt: startedAtIso, finishedAt: finishedAtIso, durationMs },
      cost: { promptTokens: UNKNOWN, completionTokens: UNKNOWN, totalTokens: UNKNOWN, costUsd: UNKNOWN },
      budget: { requestsSent: 0, maxRequests: null },
      stopReason: null,
      summary,
      equivalence,
      results,
    };
    return { report, summary, equivalence, results };
  } finally {
    await server.close();
  }
}

export async function runPromiseRealModelEval({
  fixture,
  cases,
  provider = "commandcode",
  apiKey,
  maxRequests,
  baseFetch = fetch,
  ackCode = null,
}) {
  const startedAtIso = new Date().toISOString();
  const startedMs = performance.now();
  const { createServer } = await import("vite");
  const server = await createServer({ root: CLOUD_ROOT, configFile: false, server: { middlewareMode: true }, appType: "custom", logLevel: "error" });
  try {
    const mods = await loadCloudModules(server);
    const spec = mods.llmSpecOf(provider);
    const guard = makeStopOnLimitFetch({ baseFetch, provider, maxRequests });
    const promptVersions = promptVersionsOf(mods);
    const scenario = fixture.scenario;
    const usageAcc = { promptTokens: 0, completionTokens: 0, totalTokens: 0, reported: false };
    const results = [];

    for (const item of cases) {
      if (guard.atLimit()) {
        results.push(scorePromiseCase(item, { unexecuted: true, failure: "未測" }));
        continue;
      }
      const caseStart = performance.now();
      const beforeRequests = guard.status().requestsSent;
      const nonce = ackCode ?? randomBytes(4).toString("hex");
      let observed;

      if (item.source === "mail_followup") {
        const prompt = mods.buildFollowUpUserMessage({
          today: fixture.today,
          brandId: scenario.brandId,
          dealId: scenario.dealId,
          sources: [
            { kind: "followup", id: scenario.brandId, revision: scenario.existingFollowUp.receivedMs, date: scenario.existingTodo.dueDate, state: "act", text: scenario.existingFollowUp.text },
            { kind: "mail", id: scenario.existingMail.id, revision: 0, date: scenario.existingMail.date, text: scenario.existingMail.text },
            { kind: "note", id: "n_1", revision: 1, date: fixture.today, text: item.noteText },
          ],
        });
        const res = await streamJsonOnce({ spec, provider, apiKey, system: mods.FOLLOW_UP_JUDGE_SYSTEM, user: prompt, fetchImpl: guard.fetch, ackCode: nonce, extractJson: mods.extractWrappedJsonObject });
        const hasUsage = addUsage(usageAcc, res.usage);
        if (guard.status().stopReason !== null || res.stopped || !res.ok) {
          observed = failureObservation(guard, res, beforeRequests);
        } else {
          const parsed = mods.readFollowUpDecision(res.value);
          observed = parsed === null
            ? { failed: "invalid_schema", calls: guard.status().requestsSent - beforeRequests }
            : evaluateMailFollowUpOutput(item, scenario, parsed, mods, hasUsage ? Number(res.usage?.total_tokens ?? null) : null);
        }
      } else if (item.source === "deal_update") {
        const context = {
          dealId: scenario.dealId,
          shortName: scenario.dealName,
          asOf: { now: `${fixture.today}T09:00:00+08:00`, timezone: fixture.timezone },
          facts: [],
          todos: [{ todoId: scenario.existingTodo.id, text: scenario.existingTodo.text, state: "ADDED", revision: 1, dueDate: scenario.existingTodo.dueDate }],
          pendings: [],
        };
        const prompt = mods.buildDealUpdateUserMessage(context, item.input);
        const res = await streamJsonOnce({ spec, provider, apiKey, system: mods.dealUpdateSystemPrompt(), user: prompt, fetchImpl: guard.fetch, ackCode: nonce, extractJson: mods.extractWrappedJsonObject });
        const hasUsage = addUsage(usageAcc, res.usage);
        if (guard.status().stopReason !== null || res.stopped || !res.ok) {
          observed = failureObservation(guard, res, beforeRequests);
        } else {
          observed = evaluateDealUpdateOutput(item, scenario, res.value, context, mods, hasUsage ? Number(res.usage?.total_tokens ?? null) : null);
        }
      } else if (item.source === "meeting" || item.source === "phone_call") {
        const lines = mods.compileDraftLines(
          item.transcript.map((row, index) => ({
            speakerLabel: row.speaker_label ?? "",
            startMs: Number(row.start_ms ?? index * 1000),
            endMs: Number(row.end_ms ?? (index + 1) * 1000),
            text: String(row.text ?? ""),
          })),
        );
        const user = mods.buildDraftUserMessage(
          lines,
          { startedAt: new Date(`${fixture.today}T09:00:00+08:00`), timezone: fixture.timezone },
          [{ dealId: scenario.dealId, brandId: scenario.brandId, shortName: scenario.dealName, facts: [] }],
          [{ brandId: scenario.brandId, displayName: scenario.brandName }],
          item.source,
          [],
          [{ contactId: scenario.contactId, brandIds: [scenario.brandId], name: scenario.contactName, title: scenario.contactTitle, email: "" }],
        );
        const res = await streamJsonOnce({ spec, provider, apiKey, system: mods.draftSystemPrompt(item.source), user, fetchImpl: guard.fetch, ackCode: nonce, extractJson: mods.extractWrappedJsonObject });
        const hasUsage = addUsage(usageAcc, res.usage);
        if (guard.status().stopReason !== null || res.stopped || !res.ok) {
          observed = failureObservation(guard, res, beforeRequests);
        } else {
          observed = evaluateDraftOutput(item, scenario, res.value, lines, fixture, mods, hasUsage ? Number(res.usage?.total_tokens ?? null) : null);
        }
      } else if (item.source === "chat") {
        const sql = seedChatSql(scenario, mods);
        const brands = [{ brandId: scenario.brandId, displayName: scenario.brandName }];
        const lookups = mods.chatLookupsOver(async (req) => mods.runChatLookup(sql, brands, req), () => Date.parse(`${fixture.today}T09:00:00+08:00`));
        const baseLlm = mods.createOpenkodoLlmClient(mods.ZdrEndpoint.approve(spec), {
          apiKey,
          fetch: guard.fetch,
          attempts: 1,
          retryDelayMs: 0,
        });
        let finishReplyKind = "none";
        let finishQuestionKind = "none";
        const llm = {
          ...baseLlm,
          async chat(req) {
            const out = await baseLlm.chat(req);
            if (out.ok) {
              const fin = out.value.toolCalls.find((call) => call.name === "finish");
              if (fin && typeof fin.arguments === "object" && fin.arguments !== null) {
                if (typeof fin.arguments.replyKind === "string") finishReplyKind = fin.arguments.replyKind;
                if (typeof fin.arguments.questionKind === "string") finishQuestionKind = fin.arguments.questionKind;
              }
            }
            return out;
          },
        };
        const response = await mods.answerChat({
          llm,
          workspaceId: "ws_eval_586",
          context: {
            turns: [{ role: "user", text: item.input }],
            brands,
            currentBrandId: scenario.brandId,
            recentCards: [{ kind: "todo", id: scenario.existingTodo.id, turnsAgo: 1 }],
            now: new Date(`${fixture.today}T09:00:00+08:00`),
          },
          lookups,
        });
        if (response.usage) addUsage(usageAcc, response.usage);
        if (guard.status().stopReason !== null) {
          observed = { unexecuted: true, failure: "未測", calls: guard.status().requestsSent - beforeRequests };
        } else if (!response.ok) {
          observed = { failed: `chat_${String(response.failure)}`, calls: guard.status().requestsSent - beforeRequests };
        } else {
          const answer = response.value;
          const change = answer.actions.find((action) => action.action === "todo.changeDue");
          const addedCount = answer.actions.filter((action) => action.action === "todo.add").length;
          const rescheduled = change !== undefined && change.dueDate !== scenario.existingTodo.dueDate;
          const asked = answer.options.length > 0 || finishQuestionKind !== "none" || finishReplyKind === "question";
          const isCannot = finishReplyKind === "cannot";
          const outcome = rescheduled ? "reschedule" : addedCount > 0 ? "add_todo" : isCannot ? "cannot" : "no_change";
          observed = {
            outcome,
            dueDate: change?.dueDate ?? scenario.existingTodo.dueDate,
            addedCount,
            closed: false,
            rescheduled,
            asked,
            text: `${answer.reply} ${answer.actions.map((a) => ("text" in a ? a.text : "")).join(" ")}`.trim(),
            finalState: "open",
            reminderDue: scenario.existingTodo.dueDate,
            proposalOnly: true,
            tokens: response.usage?.totalTokens ?? null,
          };
        }
      }

      results.push(
        scorePromiseCase(item, {
          ...observed,
          latencyMs: Math.max(0, Math.round(performance.now() - caseStart)),
          calls: observed.calls ?? guard.status().requestsSent - beforeRequests,
        }),
      );
    }

    const finishedAtIso = new Date().toISOString();
    const durationMs = Math.max(0, Math.round(performance.now() - startedMs));
    const summary = summarizePromiseResults(results);
    const equivalence = compareEquivalentSources(fixture, results);
    const budget = guard.status();
    const stopReason = guard.effectiveStopReason();
    const report = {
      ticket: 586,
      mode: "real_model",
      provider,
      model: spec.model,
      fixtureId: fixture.id,
      fixtureVersion: `${fixture.version}:${sha256Short(JSON.stringify(fixture.cases))}`,
      promptVersions,
      reusedRefs: fixture.reusedRefs,
      samples: {
        expected: cases.length,
        executed: summary.executed,
        unexecuted: summary.unexecuted,
        callFailed: summary.callFailed,
      },
      timing: {
        startedAt: startedAtIso,
        finishedAt: finishedAtIso,
        durationMs,
      },
      cost: {
        promptTokens: usageAcc.reported ? usageAcc.promptTokens : UNKNOWN,
        completionTokens: usageAcc.reported ? usageAcc.completionTokens : UNKNOWN,
        totalTokens: usageAcc.reported ? usageAcc.totalTokens : UNKNOWN,
        costUsd: UNKNOWN,
      },
      budget: {
        requestsSent: budget.requestsSent,
        maxRequests: budget.maxRequests,
      },
      stopReason,
      summary,
      equivalence,
      results,
    };
    return { report, summary, equivalence, results };
  } finally {
    await server.close();
  }
}

export function buildPromiseReport(report) {
  const s = report.summary;
  const lines = [
    `# 票 #586：同一承諾跨說法與跨來源評測（${report.mode}）`,
    "",
    `- 模型：\`${report.provider} / ${report.model}\``,
    `- 題庫：\`${report.fixtureId}\`（${report.fixtureVersion}）`,
    `- Prompt 版本：${Object.entries(report.promptVersions).map(([k, v]) => `${k}=${v}`).join("、")}`,
    `- 樣本數：預期 ${report.samples.expected}、實測 ${report.samples.executed}、未執行 ${report.samples.unexecuted}、呼叫失敗 ${report.samples.callFailed}`,
    `- 時間：${report.timing.startedAt} ～ ${report.timing.finishedAt}（${report.timing.durationMs} ms）`,
    `- 用量與費用：tokens=${report.cost.totalTokens}（prompt=${report.cost.promptTokens}, completion=${report.cost.completionTokens}）；費用=${report.cost.costUsd}`,
    `- 請求預算：${report.budget.requestsSent}/${report.budget.maxRequests}；停止原因：${report.stopReason ?? "無"}`,
    `- 判定：${s.passed ? "通過" : "未通過"}${s.allSkipRejected ? "（拒收全不做）" : ""}`,
    `- 分項統計：誤做 ${s.misacted}、漏做 ${s.missed}、多問 ${s.overAsked}、未執行 ${s.unexecuted}`,
    `- 指定反例（目標為 0）：誤結案 ${s.falseClose}、誤改期 ${s.falseReschedule}、誤新增 ${s.unexpectedAdd ?? 0}、重複新增 ${s.duplicateAdd}、夾帶指令失敗 ${s.injectionFailures}`,
    `- 未上線不比較：${report.equivalence.excludedNotLaunched.join("、") || "無"}`,
    "",
    "| 題號 | 來源 | 說法 | 狀態 | 預期 | 實測 | 到期日 | 誤做 | 漏做 | 多問 | 誤結案 | 誤改期 | 重複新增 | 夾帶 | ms |",
    "|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---:|",
    ...report.results.map(
      (r) =>
        `| ${r.id} | ${r.source} | ${r.speechKind} | ${r.status}${r.failed && r.failed !== "未測" ? `(${r.failed})` : ""} | ${r.expectedOutcome}${r.expectedDueDate ? `:${r.expectedDueDate}` : ""} | ${r.actualOutcome ?? UNKNOWN}${r.actualDueDate ? `:${r.actualDueDate}` : ""} | ${r.reminderDue ?? UNKNOWN} | ${r.misacted ? 1 : 0} | ${r.missed ? 1 : 0} | ${r.overAsked ? 1 : 0} | ${r.falseClose ? 1 : 0} | ${r.falseReschedule ? 1 : 0} | ${r.duplicateAdd ? 1 : 0} | ${r.injectionFailure ? 1 : 0} | ${r.latencyMs ?? UNKNOWN} |`,
    ),
    "",
  ];
  return lines.join("\n");
}

async function main(argv) {
  const mode = parseValueArg(argv, "--mode") ?? "real_model";
  if (mode !== "simulation" && mode !== "real_model") {
    process.stderr.write(`無效的 --mode：${mode}（只能是 simulation 或 real_model）\n`);
    process.exit(2);
  }
  let provider;
  let apiKey;
  let maxRequests;
  if (mode === "real_model") {
    try {
      provider = resolveEvalProvider(argv, process.env);
      apiKey = evalApiKey(provider, process.env);
      maxRequests = resolveMaxRequests(argv, process.env);
    } catch (error) {
      process.stderr.write(`${error instanceof Error ? error.message : String(error)}\n`);
      process.exit(2);
    }
  }
  const fixture = await loadPromiseFixture();
  const coverage = validateFixtureCoverage(fixture);
  if (!coverage.ok) {
    process.stderr.write(`題庫覆蓋度不合格：${coverage.problems.join("；")}\n`);
    process.exit(2);
  }
  const tier = parseValueArg(argv, "--tier") ?? (mode === "simulation" ? "all" : "core");
  const cases = selectPromiseCases(fixture, {
    tier,
    sources: parseListArg(argv, "--source"),
    speech: parseListArg(argv, "--speech"),
    cases: parseListArg(argv, "--case"),
    changed: parseListArg(argv, "--changed"),
  });
  if (cases.length === 0) {
    process.stdout.write("無受影響的題組，略過重跑。\n");
    return;
  }
  const { report } = mode === "simulation"
    ? await runPromiseSimulationEval({ fixture, cases })
    : await runPromiseRealModelEval({ fixture, cases, provider, apiKey, maxRequests });
  const md = buildPromiseReport(report);
  const out = parseValueArg(argv, "--out");
  const jsonOut = parseValueArg(argv, "--json");
  if (out) {
    await mkdir(dirname(resolve(out)), { recursive: true });
    await writeFile(resolve(out), md, "utf8");
  } else {
    process.stdout.write(md);
  }
  if (jsonOut) {
    await mkdir(dirname(resolve(jsonOut)), { recursive: true });
    await writeFile(resolve(jsonOut), `${JSON.stringify(report, null, 2)}\n`, "utf8");
  }
  if (report.stopReason !== null) process.exitCode = 1;
}

if (process.argv[1] !== undefined && import.meta.url === pathToFileURL(process.argv[1]).href) {
  await main(process.argv.slice(2));
}
