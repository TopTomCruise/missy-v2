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
import { makeEvalBudget, probeDraftCredits } from "./evalBudget.mjs";

const run = promisify(execFile);
const draftEval = fileURLToPath(new URL("./draftEval.mjs", import.meta.url));
const fixture = fileURLToPath(new URL("./fixtures/expected-close-eval.json", import.meta.url));

const [dir] = process.argv.slice(2);
if (dir === undefined || dir.startsWith("--")) {
  process.stderr.write("用法：node cloud/scripts/expectedCloseDraftEval.mjs <暫存資料夾> [--concurrency 4]\n");
  process.exit(2);
}
const flag = process.argv.indexOf("--concurrency");
const concurrency = flag < 0 ? 4 : Number(process.argv[flag + 1]);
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
  const { stdout } = await run(process.execPath, [draftEval, file, "--show"]).catch((error) => error);
  const result = JSON.parse(stdout);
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
const completed = new Map();
try {
  const saved = JSON.parse(await readFile(resultsPath, "utf8"));
  for (const row of saved.results ?? []) {
    const index = cases.findIndex((item) => item.id === row.id);
    if (index >= 0) {
      rows[index] = row;
      completed.set(row.id, row);
    }
  }
} catch {
  // 第一次跑沒有進度檔。
}
const probe = await probeDraftCredits(draftEval);
const budget = makeEvalBudget(probe.creditsRemaining);
if (!probe.ok) budget.observe({ failure: probe.failure, credits_remaining_micros: probe.creditsRemaining });
let saveChain = Promise.resolve();
function saveProgress() {
  const snapshot = {
    results: rows.filter((row) => row !== undefined),
    credits: budget.status(),
    stopReason: budget.status().stopReason,
  };
  saveChain = saveChain.then(() => writeFile(resultsPath, JSON.stringify(snapshot, null, 2), "utf8"));
  return saveChain;
}
await saveProgress();
let next = 0;
await Promise.all(
  Array.from({ length: concurrency }, async () => {
    while (next < cases.length) {
      if (budget.status().stopReason !== null) return;
      const before = await probeDraftCredits(draftEval);
      budget.observe({ failure: before.failure, credits_remaining_micros: before.creditsRemaining });
      if (budget.status().stopReason !== null) return;
      const index = next++;
      if (index >= cases.length) return;
      if (rows[index] !== undefined) continue;
      const row = await evaluate(cases[index]);
      rows[index] = row;
      budget.observe(row);
      await saveProgress();
    }
  }),
);

process.stdout.write("| 案例 | 輸入 | 應得 | 實得 | 結果 |\n|---|---|---|---|---|\n");
for (const row of rows.filter((one) => one !== undefined)) {
  process.stdout.write(
    `| ${row.id} | ${row.text} | ${row.want ?? "不填"} | ${row.got ?? "不填"}${row.failure ? `（${row.failure}）` : ""} | ${row.pass ? "對" : "錯"} |\n`,
  );
}
const doneRows = rows.filter((row) => row !== undefined);
const passed = doneRows.filter((row) => row.pass).length;
const tokens = doneRows.reduce((sum, row) => sum + row.tokens, 0);
const credits = budget.status();
process.stdout.write(`\n通過 ${passed}/${rows.length}，用量 ${tokens} tokens\n`);
process.stdout.write(`OpenKodo credits initial=${credits.initialMicros ?? "n/a"} last=${credits.lastMicros ?? "n/a"} spent=${credits.spentMicros ?? "n/a"} stop=${credits.stopReason ?? "none"}\n`);
if (credits.stopReason !== null) process.stdout.write(`停止原因：${credits.stopReason}\n`);
process.exitCode = credits.stopReason === null && passed === rows.length ? 0 : 1;
