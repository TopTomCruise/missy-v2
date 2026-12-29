#!/usr/bin/env node
/**
 * 會後草稿建議勾推進清單的真模型評測（票 #413 第二段）。
 *
 * 案例與「更新狀況」那一側是同一份（`fixtures/progress-eval.json`）：每一句包成一場三行的會議
 * （業務向同事交代進度），交給 `draftEval.mjs`（正式的 prompt 與解析），比 `plan.progress`。
 * 草稿不知道清單現在勾了什麼（已經是那樣的由雲端在讀取時濾掉），所以案例可另寫 `draftExpect`。
 * 長行案例另寫 `quoteHas`：附的那句話要看得到重點。
 *
 * 用法：OPENKODO_API_KEY=... flock /data/tmp/openkodo-eval.lock node cloud/scripts/progressDraftEval.mjs <暫存資料夾> [--concurrency 4]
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
const fixture = fileURLToPath(new URL("./fixtures/progress-eval.json", import.meta.url));
const catalogPath = fileURLToPath(new URL("../../contract/deal-progress-catalog.json", import.meta.url));

const args = process.argv.slice(2);
const valueFlags = new Set(["--concurrency", "--provider", "--max-requests"]);
const dir = args.find((arg, index) => !arg.startsWith("--") && !valueFlags.has(args[index - 1]));
if (dir === undefined) {
  process.stderr.write("用法：node cloud/scripts/progressDraftEval.mjs <暫存資料夾> --max-requests <n> [--provider commandcode|openkodo] [--concurrency 1]\n");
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
const catalog = JSON.parse(await readFile(catalogPath, "utf8"));
const confirmBeforeApply = new Set(
  catalog.items.filter((item) => item.confirmBeforeApply === true).map((item) => item.id),
);
await mkdir(dir, { recursive: true });

function meeting(text) {
  const spoken = [
    ["同事", `${context.shortName}現在進度到哪了？`],
    ["業務", text],
    ["同事", "好，我知道了。"],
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

/** 鍵排序後的字串，才能直接比。 */
const stable = (value) =>
  JSON.stringify(value, (_key, field) =>
    field !== null && typeof field === "object" && !Array.isArray(field)
      ? Object.fromEntries(Object.entries(field).sort(([a], [b]) => a.localeCompare(b)))
      : field,
  );
const describe = (items) =>
  items.length === 0 ? "不建議" : items.map((item) => `${item.id}${item.value === null ? "" : ` ${stable(item.value)}`}`).join("；");

const quoted = (item, result) =>
  item.quoteHas === undefined || (result.plan?.progress ?? []).every((one) => one.sourceRef.excerpt.includes(item.quoteHas));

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
      want: describe((item.draftExpect ?? item.expect).items.map((one) => ({ id: one.targetId, value: one.value ?? null }))),
      got: "失敗",
      extra: false,
      missing: true,
      askFirst: [],
      pass: false,
      failure: "draft_eval_failed",
      credits_remaining_micros: null,
      tokens: 0,
    };
  }
  const want = (item.draftExpect ?? item.expect).items.map((one) => ({ id: one.targetId, value: one.value ?? null }));
  const got = (result.plan?.progress ?? []).map((one) => ({
    id: one.itemId,
    value: one.valueJson === null ? null : JSON.parse(one.valueJson),
  }));
  const wanted = new Set(want.map(stable));
  const direct = got.filter((one) => !confirmBeforeApply.has(one.id));
  const extra = direct.filter((one) => !wanted.has(stable(one)));
  const missing = want.filter((one) => !got.some((found) => stable(found) === stable(one)));
  const reached = result.ok || result.failure === "no_usable_content";
  return {
    id: item.id,
    category: item.category,
    text: item.text,
    want: describe(want),
    got: describe(got),
    extra: extra.length > 0,
    missing: missing.length > 0,
    askFirst: got.filter((one) => confirmBeforeApply.has(one.id)).map((one) => one.id),
    pass: reached && extra.length === 0 && missing.length === 0 && quoted(item, result),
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
  const verdict = row.pass ? "對" : row.extra ? "誤勾" : "漏";
  process.stdout.write(`| ${row.id} | ${row.text} | ${row.want} | ${row.got}${row.failure ? `（${row.failure}）` : ""} | ${verdict} |\n`);
}
const passed = doneRows.filter((row) => row.pass).length;
const wrong = doneRows.filter((row) => row.extra).length;
const untested = allRows.filter((row) => row.status === "未測").length;
const tokens = doneRows.reduce((sum, row) => sum + row.tokens, 0);
const credits = budget.status();
const stopReason = budget.effectiveStopReason();
process.stdout.write(`\n通過 ${passed}/${cases.length}，誤勾 ${wrong}，未測 ${untested}，用量 ${tokens} tokens，已送 ${credits.requestsSent}/${credits.maxRequests} 請求\n`);
process.stdout.write(`provider=${provider} credits initial=${credits.initialMicros ?? "n/a"} last=${credits.lastMicros ?? "n/a"} spent=${credits.spentMicros ?? "n/a"} stop=${stopReason ?? "none"}\n`);
if (stopReason !== null) process.stdout.write(`停止原因：${stopReason}\n`);
process.exitCode = stopReason === null && wrong === 0 && passed * 10 >= cases.length * 9 ? 0 : 1;
