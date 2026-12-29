#!/usr/bin/env node
/**
 * 會後草稿估成交日的真模型評測（票 #412 第二段）。
 *
 * 案例與「更新狀況」那一側是同一份（`fixtures/expected-close-eval.json`）：每一句包成一場三行的
 * 會議，交給 `draftEval.mjs`（正式的 prompt 與解析），只比 `plan.expectedClose.date`。
 *
 * 用法：OPENKODO_API_KEY=... flock /data/tmp/openkodo-eval.lock node cloud/scripts/expectedCloseDraftEval.mjs <暫存資料夾> [--concurrency 4]
 * 金鑰只由子行程從環境變數讀；資料全部虛構。
 */
import { execFile } from "node:child_process";
import { mkdir, readFile, writeFile } from "node:fs/promises";
import { join } from "node:path";
import process from "node:process";
import { fileURLToPath } from "node:url";
import { promisify } from "node:util";
import {
  evalApiKey,
  makeEvalBudget,
  markUnrunCases,
  probeDraftCredits,
  resolveEvalProvider,
  resolveMaxRequests,
} from "./evalBudget.mjs";

const run = promisify(execFile);
const draftEval = fileURLToPath(new URL("./draftEval.mjs", import.meta.url));
const fixture = fileURLToPath(new URL("./fixtures/expected-close-eval.json", import.meta.url));

const args = process.argv.slice(2);
const valueFlags = new Set(["--concurrency", "--provider", "--max-requests"]);
const dir = args.find((arg, index) => !arg.startsWith("--") && !valueFlags.has(args[index - 1]));
if (dir === undefined) {
  process.stderr.write("用法：node cloud/scripts/expectedCloseDraftEval.mjs <暫存資料夾> --max-requests <n> [--provider commandcode|openkodo] [--concurrency 1]\n");
  process.exit(2);
}
let provider;
let maxRequests;
try {
  provider = resolveEvalProvider(args, process.env);
  evalApiKey(provider, process.env);
  maxRequests = resolveMaxRequests(args, process.env);
} catch (error) {
  process.stderr.write(`${error instanceof Error ? error.message : String(error)}\n`);
  process.exit(2);
}
const flag = args.indexOf("--concurrency");
const requestedConcurrency = flag < 0 ? 1 : Number(args[flag + 1]);
if (Number.isFinite(requestedConcurrency) && requestedConcurrency > 1) {
  process.stderr.write(`為避免併發超額，評測一律單線執行（已忽略 --concurrency ${requestedConcurrency}）。\n`);
}
const concurrency = 1;
const { context, cases } = JSON.parse(await readFile(fixture, "utf8"));
await mkdir(dir, { recursive: true });

function meeting(text) {
  const spoken = [
    ["業務", `今天先把${context.shortName}的進度對一下。`],
    ["客戶", text],
    ["業務", "好，我記下來了。"],
  ];
  return {
    started_at: context.asOf.now,
    timezone: context.asOf.timezone,
    brands: [{ brand_id: "brand_eval", display_name: "晴禾選品" }],
    deals: [{ deal_id: context.dealId, brand_id: "brand_eval", short_name: context.shortName, facts: [] }],
    transcript: spoken.map(([speaker_label, line], index) => ({
      speaker_label,
      start_ms: index * 8000,
      end_ms: (index + 1) * 8000,
      text: line,
    })),
  };
}

async function evaluate(item) {
  const file = join(dir, `${item.id}.json`);
  await writeFile(file, JSON.stringify(meeting(item.text)), "utf8");
  // draftEval 失敗時 exit 1 但照樣印出 JSON。
  const { stdout } = await run(process.execPath, [draftEval, "--provider", provider, "--max-requests", "1", file, "--show"]).catch((error) => error);
  let result;
  try {
    result = JSON.parse(stdout);
  } catch {
    return {
      id: item.id,
      category: item.category,
      text: item.text,
      want: item.expect.items[0]?.date ?? null,
      got: null,
      pass: false,
      failure: "draft_eval_failed",
      credits_remaining_micros: null,
      tokens: 0,
    };
  }
  const want = item.expect.items[0]?.date ?? null;
  const got = result.plan?.expectedClose?.date ?? null;
  return {
    id: item.id,
    category: item.category,
    text: item.text,
    want,
    got,
    pass: (result.ok || result.failure === "no_usable_content") && got === want,
    failure: result.ok ? "" : result.failure,
    credits_remaining_micros: result.credits_remaining_micros ?? null,
    tokens: result.usage?.total_tokens ?? 0,
  };
}

const resultsPath = join(dir, "results.json");
const rows = new Array(cases.length);
try {
  const saved = JSON.parse(await readFile(resultsPath, "utf8"));
  for (const row of saved.results ?? []) {
    if (row.status === "未測") continue;
    const index = cases.findIndex((item) => item.id === row.id);
    if (index >= 0) {
      rows[index] = row;
    }
  }
} catch {
  // 第一次跑沒有進度檔。
}
const budget = makeEvalBudget(null, { maxRequests });
if (provider === "openkodo") {
  if (budget.tryConsume(1)) {
    const probe = await probeDraftCredits(draftEval, { provider, maxRequests: 1 });
    if (!probe.ok) budget.observe({ failure: probe.failure, status: probe.status, credits_remaining_micros: probe.creditsRemaining });
    else budget.observe({ credits_remaining_micros: probe.creditsRemaining });
  }
}
let saveChain = Promise.resolve();
function saveProgress() {
  const done = rows.filter((row) => row !== undefined);
  const snapshot = {
    results: markUnrunCases(cases, done),
    credits: budget.status(),
    stopReason: budget.effectiveStopReason(),
  };
  saveChain = saveChain.then(() => writeFile(resultsPath, JSON.stringify(snapshot, null, 2), "utf8"));
  return saveChain;
}
await saveProgress();
let next = 0;
await Promise.all(
  Array.from({ length: concurrency }, async () => {
    while (next < cases.length) {
      if (budget.atLimit()) return;
      const index = next++;
      if (index >= cases.length) return;
      if (rows[index] !== undefined) continue;
      if (provider === "openkodo") {
        if (!budget.tryConsume(1)) return;
        const before = await probeDraftCredits(draftEval, { provider, maxRequests: 1 });
        budget.observe({ failure: before.failure, status: before.status, credits_remaining_micros: before.creditsRemaining });
        if (budget.atLimit()) return;
      }
      if (!budget.tryConsume(1)) return;
      const row = await evaluate(cases[index]);
      rows[index] = row;
      budget.observe(row);
      await saveProgress();
    }
  }),
);
await saveProgress();

const doneRows = rows.filter((row) => row !== undefined);
const allRows = markUnrunCases(cases, doneRows);
process.stdout.write("| 案例 | 輸入 | 應得 | 實得 | 結果 |\n|---|---|---|---|---|\n");
for (const row of allRows) {
  if (row.status === "未測") {
    process.stdout.write(`| ${row.id} | - | - | - | 未測 |\n`);
    continue;
  }
  process.stdout.write(
    `| ${row.id} | ${row.text} | ${row.want ?? "不填"} | ${row.got ?? "不填"}${row.failure ? `（${row.failure}）` : ""} | ${row.pass ? "對" : "錯"} |\n`,
  );
}
const passed = doneRows.filter((row) => row.pass).length;
const untested = allRows.filter((row) => row.status === "未測").length;
const tokens = doneRows.reduce((sum, row) => sum + row.tokens, 0);
const credits = budget.status();
const stopReason = budget.effectiveStopReason();
process.stdout.write(`\n通過 ${passed}/${cases.length}，未測 ${untested}，用量 ${tokens} tokens，已送 ${credits.requestsSent}/${credits.maxRequests} 請求\n`);
process.stdout.write(`provider=${provider} credits initial=${credits.initialMicros ?? "n/a"} last=${credits.lastMicros ?? "n/a"} spent=${credits.spentMicros ?? "n/a"} stop=${stopReason ?? "none"}\n`);
if (stopReason !== null) process.stdout.write(`停止原因：${stopReason}\n`);
process.exitCode = stopReason === null && passed === cases.length ? 0 : 1;
