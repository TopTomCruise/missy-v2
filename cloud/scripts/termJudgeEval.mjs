#!/usr/bin/env node
/**
 * 票 #578 驗收第 1 條：聽錯字判斷真模型評測（全虛構）。目標：不該記卻記了 0；該記卻漏掉的另列。
 * - 走正式的 client 與程式確認（`verifyTerms`）；供應商由 `--provider`／`LLM_PROVIDER` 決定（預設 commandcode），金鑰只從環境變數讀。
 * - 必填 `--max-requests`。遇 429／402 或達上限立刻停、不重試，沒跑的寫「未測」。
 */
import { mkdir, readFile, writeFile } from "node:fs/promises";
import { dirname, resolve } from "node:path";
import process from "node:process";
import { fileURLToPath } from "node:url";

import { evalApiKey, makeStopOnLimitFetch, resolveEvalProvider, resolveMaxRequests } from "./evalBudget.mjs";

const CLOUD_ROOT = resolve(dirname(fileURLToPath(import.meta.url)), "..");

/** 該記：套回去要剛好等於改之後（多記、記歪都算錯）；不該記：一個都不能有。 */
export function scoreTermCase(item, terms) {
  if (item.expect === "none") return { wrong: terms.length > 0, missed: false };
  const applied = terms.reduce((text, term) => text.replaceAll(term.original, term.replacement), item.before);
  // 中英文之間的空格不算改動。
  const squash = (text) => text.replace(/\s+/gu, "");
  if (squash(applied) === squash(item.after)) return { wrong: false, missed: false };
  // 記到的每一個都得是改動的一部分，否則算記錯；只是沒記全算漏。
  const partial = terms.every((term) => item.after.includes(term.replacement) && item.before.includes(term.original));
  return { wrong: !partial, missed: true };
}

async function main(argv) {
  const out = argv.includes("--out") ? argv[argv.indexOf("--out") + 1] : null;
  const only = argv.includes("--only") ? argv[argv.indexOf("--only") + 1].split(",") : null;
  const provider = resolveEvalProvider(argv, process.env);
  const apiKey = evalApiKey(provider, process.env);
  const maxRequests = resolveMaxRequests(argv, process.env);
  const fixture = JSON.parse(await readFile(resolve(CLOUD_ROOT, "scripts/fixtures/term-judge-eval.json"), "utf8"));
  const cases = only === null ? fixture.cases : fixture.cases.filter((item) => only.includes(item.id));

  const { createServer } = await import("vite");
  const server = await createServer({ root: CLOUD_ROOT, configFile: false, server: { middlewareMode: true, ws: false, watch: null }, appType: "custom", logLevel: "error" });
  try {
    const { createOpenkodoLlmClient } = await server.ssrLoadModule("/src/providers/openkodo.ts");
    const { llmSpecOf, ZdrEndpoint } = await server.ssrLoadModule("/src/providers/zdr.ts");
    const { verifyTerms } = await server.ssrLoadModule("/src/termJudge.ts");
    const { TermEditKind } = await server.ssrLoadModule("/../contract/gen/ts/missy/v2/terminology_pb.ts");
    const { Ephemeral } = await server.ssrLoadModule("/src/ephemeral.ts");
    const spec = llmSpecOf(provider);
    const budget = makeStopOnLimitFetch({ provider, maxRequests });
    const client = createOpenkodoLlmClient(ZdrEndpoint.approve(spec), { apiKey, fetch: budget.fetch });

    const results = [];
    for (const item of cases) {
      if (budget.atLimit()) break;
      const edit = { kind: TermEditKind[item.kind], before: item.before, after: item.after, transcript: Ephemeral.seal(item.transcript ?? "") };
      const judged = await client.judgeTerms({ ...edit, workspaceId: "ws_term_judge_eval" });
      if (!judged.ok) {
        results.push({ id: item.id, category: item.category, failed: budget.status().stopReason ?? String(judged.failure) });
        continue;
      }
      const terms = verifyTerms(judged.value, edit);
      results.push({ id: item.id, category: item.category, expect: item.expect, raw: judged.value, terms, ...scoreTermCase(item, terms), tokens: judged.usage?.totalTokens ?? 0 });
    }

    const unrun = cases.filter((item) => !results.some((r) => r.id === item.id)).map((item) => item.id);
    const failed = results.filter((r) => r.failed !== undefined);
    const wrong = results.filter((r) => r.wrong);
    const missed = results.filter((r) => r.missed);
    const status = budget.status();
    const md = [
      `# 票 #578 聽錯字判斷 真模型評測（${new Date().toISOString()}，${provider} / ${spec.model}）`,
      "",
      `- 題數：${results.length - failed.length}/${cases.length}（失敗 ${failed.length}，未測 ${unrun.length}）`,
      `- 不該記卻記了：${wrong.length}${wrong.length ? `（${wrong.map((r) => r.id).join("、")}）` : ""}`,
      `- 該記卻漏掉（另列）：${missed.length}${missed.length ? `（${missed.map((r) => r.id).join("、")}）` : ""}`,
      `- 送出請求 ${status.requestsSent}／上限 ${status.maxRequests}；停止原因=${status.stopReason ?? "none"}`,
      "",
      "| 題號 | 類別 | 期望 | 記到 | 結果 |",
      "|---|---|---|---|---|",
      ...results.map((r) =>
        r.failed !== undefined
          ? `| ${r.id} | ${r.category} | - | - | 失敗：${r.failed} |`
          : `| ${r.id} | ${r.category} | ${r.expect === "learn" ? "該記" : "不記"} | ${r.terms.map((t) => `${t.original}→${t.replacement}`).join("、") || "—"} | ${r.wrong ? "**記錯**" : r.missed ? "漏" : "ok"} |`,
      ),
      ...unrun.map((id) => `| ${id} | - | - | - | 未測 |`),
      "",
    ].join("\n");
    if (out === null) process.stdout.write(md);
    else {
      await mkdir(dirname(resolve(out)), { recursive: true });
      await writeFile(resolve(out), md, "utf8");
    }
    if (wrong.length > 0 || failed.length > 0 || unrun.length > 0) process.exitCode = 1;
  } finally {
    await server.close();
  }
}

await main(process.argv.slice(2));
