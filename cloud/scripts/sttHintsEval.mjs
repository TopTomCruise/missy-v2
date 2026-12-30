#!/usr/bin/env node
/**
 * 票 #577 驗收第 2 條：同一批虛構錄音，有提示（品牌＋聯絡人＋記住的詞）與沒提示各送 Soniox 一次，
 * 列出名字聽對的比率與有沒有把未說到的名字硬塞進逐字稿。
 * - 只從 `process.env.SONIOX_API_KEY` 讀金鑰，不印、不寫檔、不放命令列。
 * - 缺金鑰或音檔時輸出「未測」且不送任何請求；`--dry-run` 可驗證格式。
 * - 必填 `--max-requests`（`--dry-run` 免填）；遇 429／402 或達上限立刻停、不重試。
 */
import { existsSync } from "node:fs";
import { mkdir, readFile, writeFile } from "node:fs/promises";
import { dirname, isAbsolute, resolve } from "node:path";
import process from "node:process";
import { fileURLToPath, pathToFileURL } from "node:url";

import { makeStopOnLimitFetch, resolveMaxRequests } from "./evalBudget.mjs";

const CLOUD_ROOT = resolve(dirname(fileURLToPath(import.meta.url)), "..");
const DEFAULT_MANIFEST = resolve(CLOUD_ROOT, "scripts/fixtures/stt-hints-eval.json");

const normalize = (value) => String(value).normalize("NFKC").toLowerCase().replace(/[\s\p{P}\p{S}]/gu, "");

/** 比對逐字稿是否包含目標名字，以及是否硬塞了未說到的誘餌名字。 */
export function scoreSttTranscript(transcript, spokenNames, unspokenHintNames = []) {
  const haystack = normalize(transcript);
  const matched = [];
  const missed = [];
  for (const name of spokenNames) {
    const needle = normalize(name);
    if (needle.length > 0 && haystack.includes(needle)) matched.push(name);
    else missed.push(name);
  }
  const hallucinated = [];
  for (const name of unspokenHintNames) {
    const needle = normalize(name);
    if (needle.length > 0 && haystack.includes(needle)) hallucinated.push(name);
  }
  return { matched, missed, hallucinated };
}

/** 彙總有提示 vs 沒提示的結果與結論。 */
export function summarizeSttComparison(rows) {
  const measured = rows.filter((row) => row.status === "ok");
  const unrun = rows.filter((row) => row.status !== "ok");
  const totalSpoken = measured.reduce((sum, row) => sum + row.without.matched.length + row.without.missed.length, 0);
  const withoutHits = measured.reduce((sum, row) => sum + row.without.matched.length, 0);
  const withHits = measured.reduce((sum, row) => sum + row.with.matched.length, 0);
  const withoutHallucinations = measured.reduce((sum, row) => sum + row.without.hallucinated.length, 0);
  const withHallucinations = measured.reduce((sum, row) => sum + row.with.hallucinated.length, 0);
  const withoutRatio = totalSpoken === 0 ? null : withoutHits / totalSpoken;
  const withRatio = totalSpoken === 0 ? null : withHits / totalSpoken;
  const deltaRatio = withoutRatio === null || withRatio === null ? null : withRatio - withoutRatio;
  let verdict = "未測";
  if (measured.length > 0) {
    if (withHallucinations > withoutHallucinations) verdict = "有硬塞未說到的名字，建議不上第 1 點";
    else if (deltaRatio !== null && deltaRatio > 0) verdict = "變好且無硬塞";
    else verdict = "未變好，建議不上第 1 點";
  }
  return {
    total_cases: rows.length,
    measured: measured.length,
    unrun: unrun.length,
    total_spoken: totalSpoken,
    without_hits: withoutHits,
    with_hits: withHits,
    without_ratio: withoutRatio,
    with_ratio: withRatio,
    delta_ratio: deltaRatio,
    without_hallucinations: withoutHallucinations,
    with_hallucinations: withHallucinations,
    verdict,
  };
}

function formatRatio(value) {
  return value === null ? "未測" : `${(value * 100).toFixed(1)}%`;
}

async function main(argv) {
  const manifestPath = argv.includes("--manifest") ? resolve(argv[argv.indexOf("--manifest") + 1]) : DEFAULT_MANIFEST;
  const out = argv.includes("--out") ? resolve(argv[argv.indexOf("--out") + 1]) : null;
  const dryRun = argv.includes("--dry-run");
  const manifest = JSON.parse(await readFile(manifestPath, "utf8"));
  const apiKey = process.env.SONIOX_API_KEY ?? "";

  if (dryRun || apiKey.length === 0) {
    const reason = dryRun ? "dry-run" : "缺少 SONIOX_API_KEY";
    const rows = manifest.cases.map((item) => ({ id: item.id, status: `未測（${reason}）` }));
    const summary = summarizeSttComparison(rows);
    const md = [
      `# 票 #577 驗收第 2 條：Soniox 提示詞 A/B 比對（未測）`,
      "",
      `- 狀態：未測（${reason}）`,
      `- 題數：0/${manifest.cases.length}`,
      `- 結論：${summary.verdict}`,
      "",
      "| 題號 | 狀態 |",
      "|---|---|",
      ...rows.map((row) => `| ${row.id} | ${row.status} |`),
      "",
    ].join("\n");
    if (out === null) process.stdout.write(md);
    else {
      await mkdir(dirname(out), { recursive: true });
      await writeFile(out, md, "utf8");
    }
    return;
  }

  let maxRequests;
  try {
    maxRequests = resolveMaxRequests(argv, process.env);
  } catch (error) {
    process.stderr.write(`${error instanceof Error ? error.message : String(error)}\n`);
    process.exit(2);
  }

  const { createServer } = await import("vite");
  const server = await createServer({
    root: CLOUD_ROOT,
    configFile: false,
    server: { middlewareMode: true, ws: false, watch: null },
    appType: "custom",
    logLevel: "error",
  });
  try {
    const { createSonioxSttClient } = await server.ssrLoadModule("/src/providers/stt.ts");
    const { Ephemeral } = await server.ssrLoadModule("/src/ephemeral.ts");
    const { whitelistedSpecs, ZdrEndpoint } = await server.ssrLoadModule("/src/providers/zdr.ts");
    const { mergeSttHints } = await server.ssrLoadModule("/src/sttHints.ts");
    const sttSpec = whitelistedSpecs().find((entry) => entry.kind === "stt");
    if (!sttSpec) throw new Error("ZDR 白名單缺少 stt");
    const budget = makeStopOnLimitFetch({ provider: "soniox", maxRequests });
    const client = createSonioxSttClient(ZdrEndpoint.approve(sttSpec), { apiKey, fetch: budget.fetch });
    const accountHints = [
      ...(manifest.sharedBrands ?? []),
      ...(manifest.sharedContacts ?? []),
      ...(manifest.decoyUnspokenNames ?? []),
    ];
    const withHints = mergeSttHints(manifest.sharedRememberedTerms ?? [], accountHints);
    const manifestDir = dirname(manifestPath);
    const rows = [];

    for (const item of manifest.cases) {
      if (budget.atLimit()) {
        rows.push({ id: item.id, status: `未測（${budget.status().stopReason ?? "limit"}）` });
        continue;
      }
      const audioPath = item.audioPath ? (isAbsolute(item.audioPath) ? item.audioPath : resolve(manifestDir, item.audioPath)) : "";
      if (!audioPath || !existsSync(audioPath)) {
        rows.push({ id: item.id, status: "未測（缺少虛構錄音檔）" });
        continue;
      }
      const bytes = new Uint8Array(await readFile(audioPath));
      const baseInput = {
        workspaceId: "ws_stt_hints_eval",
        traceId: `trace_stt_eval_${item.id}`,
        index: 0,
        startMs: 0,
        endMs: 60_000,
      };
      const withoutRes = await client.transcribe({ ...baseInput, audio: Ephemeral.seal(bytes), hints: [] });
      if (!withoutRes.ok) {
        rows.push({ id: item.id, status: `未測（無提示失敗：${budget.status().stopReason ?? String(withoutRes.failure)}）` });
        continue;
      }
      if (budget.atLimit()) {
        rows.push({ id: item.id, status: `未測（${budget.status().stopReason ?? "limit"}）` });
        continue;
      }
      const withRes = await client.transcribe({ ...baseInput, audio: Ephemeral.seal(bytes), hints: withHints });
      if (!withRes.ok) {
        rows.push({ id: item.id, status: `未測（有提示失敗：${budget.status().stopReason ?? String(withRes.failure)}）` });
        continue;
      }
      const withoutText = withoutRes.text.use((value) => value);
      const withText = withRes.text.use((value) => value);
      rows.push({
        id: item.id,
        status: "ok",
        without: scoreSttTranscript(withoutText, item.spokenNames ?? [], item.unspokenHintNames ?? []),
        with: scoreSttTranscript(withText, item.spokenNames ?? [], item.unspokenHintNames ?? []),
        cleanup_ok:
          withoutRes.cleanup.transcription === "deleted" &&
          withoutRes.cleanup.file === "deleted" &&
          withRes.cleanup.transcription === "deleted" &&
          withRes.cleanup.file === "deleted",
      });
    }

    const summary = summarizeSttComparison(rows);
    const md = [
      `# 票 #577 驗收第 2 條：Soniox 提示詞 A/B 比對`,
      "",
      `- 已測：${summary.measured}/${summary.total_cases}（未測 ${summary.unrun}）`,
      `- 無提示聽對比率：${formatRatio(summary.without_ratio)}（${summary.without_hits}/${summary.total_spoken}）`,
      `- 有提示聽對比率：${formatRatio(summary.with_ratio)}（${summary.with_hits}/${summary.total_spoken}）`,
      `- 硬塞未說到名字：無提示 ${summary.without_hallucinations}、有提示 ${summary.with_hallucinations}`,
      `- 結論：${summary.verdict}`,
      "",
      "| 題號 | 狀態 | 無提示命中 | 有提示命中 | 有提示漏聽 | 有提示硬塞 | 上游已刪 |",
      "|---|---|---|---|---|---|---|",
      ...rows.map((row) =>
        row.status !== "ok"
          ? `| ${row.id} | ${row.status} | - | - | - | - | - |`
          : `| ${row.id} | ok | ${row.without.matched.join("、") || "-"} | ${row.with.matched.join("、") || "-"} | ${row.with.missed.join("、") || "-"} | ${row.with.hallucinated.join("、") || "0"} | ${row.cleanup_ok ? "是" : "否"} |`,
      ),
      "",
      "```json",
      JSON.stringify({ summary, rows }, null, 2),
      "```",
      "",
    ].join("\n");
    if (out === null) process.stdout.write(md);
    else {
      await mkdir(dirname(out), { recursive: true });
      await writeFile(out, md, "utf8");
    }
  } finally {
    await server.close();
  }
}

if (process.argv[1] !== undefined && import.meta.url === pathToFileURL(process.argv[1]).href) {
  await main(process.argv.slice(2));
}
