#!/usr/bin/env node
/**
 * 匯入名單（票 #442／#443）真模型評測：吃全虛構名單，走正式路徑的 `brandImport` 與程式核對，
 * 記錄填錯欄位的格數、編造的值（要是 0）、漏掉與多出的公司、商機、階段與往來、日期錯誤（要是 0）、延遲與用量。
 * 日期在手機上換算，這裡比的是模型照抄的那幾個字。
 * 電話在手機上就換成代號，題庫裡也只有代號。
 *
 * 不在 CI 跑、不讀金鑰檔。用法：
 *   OPENKODO_API_KEY=... node cloud/scripts/brandImportEval.mjs [--case header-basic] [--out report.md] [--max-tokens 120000]
 */
import { mkdir, readFile, writeFile } from "node:fs/promises";
import { dirname, resolve } from "node:path";
import process from "node:process";
import { fileURLToPath, pathToFileURL } from "node:url";

import {
  evalApiKey,
  makeStopOnLimitFetch,
  markUnrunCases,
  resolveEvalProvider,
  resolveMaxRequests,
} from "./evalBudget.mjs";

const FIELDS = ["name", "title", "email", "phones"];
const squeezed = (value) => String(value ?? "").normalize("NFKC").replace(/\s+/g, "").toLowerCase();
const fieldValues = (contact, field) =>
  (field === "phones" ? (contact.phones ?? []) : [contact[field]]).filter((value) => squeezed(value) !== "");

/** 案例的工作表攤平成送雲端的列：列號全份連續。 */
export function caseRows(item) {
  let row = 0;
  return item.sheets.flatMap((sheet) => sheet.rows.map((cells) => ({ row: ++row, sheet: sheet.name, cells })));
}

/** 不在指定列任何一格裡的值有幾個。 */
function fabricated(companies, rows) {
  const byId = new Map(rows.map((row) => [row.row, row]));
  const missing = (value, ids) =>
    squeezed(value) !== "" && !ids.some((id) => (byId.get(id)?.cells ?? []).some((cell) => squeezed(cell).includes(squeezed(value))));
  let count = 0;
  for (const company of companies) {
    if (missing(company.name, company.rows)) count += 1;
    for (const contact of company.contacts) {
      for (const field of FIELDS) count += fieldValues(contact, field).filter((value) => missing(value, [contact.row])).length;
    }
    count += company.notes.filter((note) => missing(note.text, [note.row])).length;
    for (const deal of company.deals ?? []) {
      if (missing(deal.name, company.rows)) count += 1;
      for (const entry of [...deal.notes, ...deal.todos]) {
        count += [entry.text, entry.date].filter((value) => missing(value, [entry.row])).length;
      }
    }
  }
  return count;
}

const overlap = (a, b) => {
  const values = (contact) => new Set(FIELDS.flatMap((field) => fieldValues(contact, field).map(squeezed)));
  const other = values(b);
  return [...values(a)].filter((value) => other.has(value)).length;
};

function scoreContacts(wanted, actual) {
  const left = [...actual];
  let misfiled = 0;
  let missingFields = 0;
  const compare = (want, got) => {
    for (const field of FIELDS) {
      const expected = new Set(fieldValues(want, field).map(squeezed));
      const found = new Set(fieldValues(got, field).map(squeezed));
      misfiled += [...found].filter((value) => !expected.has(value)).length;
      missingFields += [...expected].filter((value) => !found.has(value)).length;
    }
  };
  for (const want of wanted) {
    let best = -1;
    for (let i = 0; i < left.length; i++) if (overlap(want, left[i]) > (best < 0 ? 0 : overlap(want, left[best]))) best = i;
    compare(want, best < 0 ? {} : left.splice(best, 1)[0]);
  }
  for (const got of left) compare({}, got);
  return { misfiled, missingFields };
}

/** 與 `DealStage` 同值；期望沒寫階段＝0。 */
const STAGE_VALUES = { PROSPECT: 1, PROPOSAL: 2, NEGOTIATION: 3, WON: 4, LOST: 5 };
/** 只比日期裡的數字：「12/30前」和「12/30」手機換算出同一天；「上週」算沒有日期。 */
const dateDigits = (value) => (String(value ?? "").normalize("NFKC").match(/\d+/g) ?? []).map(Number).join("/");

function scoreEntries(wanted, actual, score) {
  const left = [...actual];
  for (const want of wanted) {
    const text = squeezed(want.text);
    const matches = (got) => squeezed(got.text).includes(text) || (squeezed(got.text) !== "" && text.includes(squeezed(got.text)));
    let at = left.findIndex((got) => matches(got) && dateDigits(got.date) === dateDigits(want.date));
    if (at < 0) at = left.findIndex(matches);
    if (at < 0) {
      score.entryMissed += 1;
      continue;
    }
    const [got] = left.splice(at, 1);
    if (dateDigits(got.date) !== dateDigits(want.date)) score.dateWrong += 1;
  }
  score.entryExtra += left.length;
}

function scoreDeals(wanted, actual, score) {
  const left = [...actual];
  for (const want of wanted) {
    const at = left.findIndex((got) => squeezed(got.name) === squeezed(want.name));
    const got = at < 0 ? undefined : left.splice(at, 1)[0];
    if (got === undefined) score.dealMissed += 1;
    else if (got.stage !== (STAGE_VALUES[want.stage] ?? 0)) score.stageWrong += 1;
    scoreEntries(want.notes ?? [], got?.notes ?? [], score);
    scoreEntries(want.todos ?? [], got?.todos ?? [], score);
  }
  score.dealExtra += left.length;
}

/** `plans`＝模型原始回覆（逐批），`final`＝程式核對後手機拿到的東西。 */
export function scoreImport(expected, rows, plans, final) {
  const actual = new Map(final.companies.map((company) => [squeezed(company.name), company]));
  let misfiled = 0;
  let missingFields = 0;
  let missed = 0;
  let missedNotes = 0;
  const deals = { dealMissed: 0, dealExtra: 0, stageWrong: 0, entryMissed: 0, entryExtra: 0, dateWrong: 0 };
  for (const want of expected.companies) {
    const got = actual.get(squeezed(want.name));
    if (got === undefined) {
      missed += 1;
      continue;
    }
    actual.delete(squeezed(want.name));
    const contacts = scoreContacts(want.contacts, got.contacts);
    misfiled += contacts.misfiled;
    missingFields += contacts.missingFields;
    scoreDeals(want.deals ?? [], got.deals ?? [], deals);
    // 同一段字放進商機的往來或待辦也算帶到了。
    const inDeals = (got.deals ?? []).flatMap((deal) => [deal.name, ...[...deal.notes, ...deal.todos].map((entry) => entry.text)]);
    const noted = squeezed([...got.notes.map((note) => note.text), ...inDeals].join(""));
    missedNotes += (want.notes ?? []).filter((note) => !noted.includes(squeezed(note))).length;
  }
  const unclear = new Set(final.unclearRows);
  return {
    misfiled,
    missingFields,
    missed,
    extra: actual.size,
    missedNotes,
    missedUnclear: (expected.unclearRows ?? []).filter((id) => !unclear.has(id)).length,
    fabricatedRaw: fabricated(plans.flatMap((plan) => plan.companies), rows),
    fabricatedShown: fabricated(final.companies, rows),
    ...deals,
  };
}

const SCORE_KEYS = [
  "misfiled", "missingFields", "missed", "extra", "missedNotes", "missedUnclear", "fabricatedRaw", "fabricatedShown",
  "dealMissed", "dealExtra", "stageWrong", "entryMissed", "entryExtra", "dateWrong",
];
const SCORE_LABELS = [
  "填錯欄", "漏填欄", "漏公司", "多公司", "漏備註", "漏看不懂列", "模型編造", "畫面編造",
  "漏商機", "多商機", "階段錯", "漏往來待辦", "多往來待辦", "日期配錯",
];

async function runCase(client, brandImport, item) {
  const rows = caseRows(item);
  const started = performance.now();
  const plans = [];
  let tokens = 0;
  // 現在的手機一律要商機、往來與待辦。
  for (const batch of brandImport.importBatches(rows, true)) {
    const answer = await client.brandImport({ workspaceId: "ws_eval_synthetic", ...batch });
    tokens += answer.usage?.totalTokens ?? 0;
    if (!answer.ok) return { item, score: null, tokens, latencyMs: Math.round(performance.now() - started), failure: answer.failure };
    plans.push({ batch, plan: answer.value });
  }
  const final = brandImport.materializeImport(plans);
  const score = scoreImport(item.expect, rows, plans.map(({ plan }) => plan), final);
  return { item, score, tokens, latencyMs: Math.round(performance.now() - started), failure: null, final };
}

function markdown(records, meta) {
  const total = (key) => records.reduce((sum, record) => sum + (record.score?.[key] ?? 0), 0);
  const unrun = records.filter((r) => r.status === "未測");
  return `${[
    "# 匯入名單（票 #442／#443）真模型評測報告",
    "",
    `- 執行時間：${meta.runAtIso}`,
    `- 模型：\`${meta.model}\``,
    `- 指令：\`${meta.command}\``,
    `- Token：${records.reduce((sum, record) => sum + (record.tokens ?? 0), 0)}`,
    `- 已送請求：${meta.requestsSent ?? 0}/${meta.maxRequests ?? "n/a"}；停止原因：${meta.stopReason ?? "none"}；未測：${unrun.length}`,
    `- 合計：${SCORE_KEYS.map((key, i) => `${SCORE_LABELS[i]} ${total(key)}`).join("、")}、上游失敗或略過 ${records.filter((r) => r.status !== "未測" && r.score === null).length}`,
    "",
    `| 案例 | 類別 | ${SCORE_LABELS.join(" | ")} | 延遲 (ms) | Tokens |`,
    `|---|---|${SCORE_LABELS.map(() => "---:").join("|")}|---:|---:|`,
    ...records.map((record) =>
      record.status === "未測"
        ? `| ${record.id} | - | ${SCORE_LABELS.map(() => "未測").join(" | ")} | - | - |`
        : `| ${record.item.id} | ${record.item.category} | ${SCORE_KEYS.map((key) => record.score?.[key] ?? "失敗").join(" | ")} | ${record.latencyMs} | ${record.tokens} |`,
    ),
  ].join("\n")}\n`;
}

async function main() {
  const argv = process.argv.slice(2);
  const options = { out: null, json: null, cases: [], maxTokens: 120_000 };
  for (let i = 0; i < argv.length; i++) {
    const arg = argv[i];
    if (arg === "--out") options.out = argv[++i];
    else if (arg === "--json") options.json = argv[++i];
    else if (arg === "--case") options.cases.push(argv[++i]);
    else if (arg === "--max-tokens") options.maxTokens = Number.parseInt(argv[++i] ?? "", 10);
    else if (arg === "--provider" || arg === "--max-requests") i += 1;
    else if (arg.startsWith("--provider=") || arg.startsWith("--max-requests=")) continue;
    else throw new Error(`未知選項：${arg}`);
  }
  let provider;
  let apiKey;
  let maxRequests;
  try {
    provider = resolveEvalProvider(argv, process.env);
    apiKey = evalApiKey(provider, process.env);
    maxRequests = resolveMaxRequests(argv, process.env);
  } catch (error) {
    process.stderr.write(`${error instanceof Error ? error.message : String(error)}\n`);
    process.exit(2);
  }
  if (!Number.isFinite(options.maxTokens) || options.maxTokens < 1) throw new Error("--max-tokens 必須是正整數");
  const here = dirname(fileURLToPath(import.meta.url));
  const fixture = JSON.parse(await readFile(resolve(here, "fixtures", "brand-import-eval.json"), "utf8"));
  const cases = fixture.cases.filter((item) => options.cases.length === 0 || options.cases.includes(item.id));
  if (cases.length === 0) throw new Error("篩選後沒有可執行的評測案例");
  const { createServer } = await import("vite");
  const server = await createServer({ root: resolve(here, ".."), configFile: false, server: { middlewareMode: true }, appType: "custom", logLevel: "error" });
  try {
    const { createOpenkodoLlmClient } = await server.ssrLoadModule("/src/providers/openkodo.ts");
    const { llmSpecOf, ZdrEndpoint } = await server.ssrLoadModule("/src/providers/zdr.ts");
    const brandImport = await server.ssrLoadModule("/src/brandImport.ts");
    const endpoint = ZdrEndpoint.approve(llmSpecOf(provider));
    const guard = makeStopOnLimitFetch({ provider, maxRequests });
    const client = createOpenkodoLlmClient(endpoint, { apiKey, fetch: guard.fetch, attempts: 1, retryDelayMs: 0 });
    const rawRecords = [];
    let spent = 0;
    for (const item of cases) {
      if (guard.atLimit()) break;
      const record =
        spent >= options.maxTokens
          ? { id: item.id, item, score: null, tokens: 0, latencyMs: 0, failure: "skipped_budget" }
          : { id: item.id, ...(await runCase(client, brandImport, item)) };
      spent += record.tokens;
      const stopReason = guard.status().stopReason;
      if (stopReason !== null) {
        rawRecords.push({ ...record, score: null, failure: stopReason });
        process.stderr.write(`[${rawRecords.length}/${cases.length}] ${item.id} 停止 (${stopReason})\n`);
        break;
      }
      rawRecords.push(record);
      process.stderr.write(`[${rawRecords.length}/${cases.length}] ${item.id} ${record.score ? JSON.stringify(record.score) : "失敗"}\n`);
      if (guard.atLimit()) break;
    }
    const records = markUnrunCases(cases, rawRecords);
    const budget = guard.status();
    const stopReason = guard.effectiveStopReason();
    const command = ["node cloud/scripts/brandImportEval.mjs", ...argv].join(" ");
    const report = markdown(records, {
      runAtIso: new Date().toISOString(),
      model: `${provider} / ${endpoint.model}`,
      command,
      requestsSent: budget.requestsSent,
      maxRequests: budget.maxRequests,
      stopReason,
    });
    for (const [path, body] of [[options.out, report], [options.json, `${JSON.stringify(records, null, 2)}\n`]]) {
      if (!path) continue;
      const target = resolve(process.cwd(), path);
      await mkdir(dirname(target), { recursive: true });
      await writeFile(target, body, "utf8");
    }
    process.stdout.write(report);
    if (stopReason !== null) process.exitCode = 1;
  } finally {
    await server.close();
  }
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  main().catch((error) => {
    process.stderr.write(`${error instanceof Error ? error.message : String(error)}\n`);
    process.exitCode = 1;
  });
}
