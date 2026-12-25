#!/usr/bin/env node
/**
 * 票 #435：會前準備真模型評測（虛構 12 場行程）。
 * - 只從環境變數 OPENKODO_API_KEY 讀金鑰；絕不讀金鑰檔、不印出、不寫檔。
 * - 一次只送一個請求，不重試（attempts: 1）。
 * - 追蹤回應標頭 x-openkodo-credits-remaining-micros：用掉 >= 25% 立刻停；遇 429 立刻停。
 * 用法：OPENKODO_API_KEY=... node cloud/scripts/meetingPrepEval.mjs [--out report.md]
 */
import { mkdir, readFile, writeFile } from "node:fs/promises";
import { dirname, resolve } from "node:path";
import process from "node:process";
import { fileURLToPath, pathToFileURL } from "node:url";

const CLOUD_ROOT = resolve(dirname(fileURLToPath(import.meta.url)), "..");
const CREDITS_HEADER = "x-openkodo-credits-remaining-micros";

function makeBudgetFetch() {
  let initialMicros = null;
  let lastMicros = null;
  let stopReason = null;

  const wrapped = async (url, init) => {
    const res = await fetch(url, init);
    const headerVal = res.headers.get(CREDITS_HEADER);
    if (headerVal !== null && /^\d+$/.test(headerVal.trim())) {
      const value = BigInt(headerVal.trim());
      if (initialMicros === null) initialMicros = value;
      lastMicros = value;
      if (initialMicros > 0n && initialMicros - lastMicros >= initialMicros / 4n) {
        stopReason = "credit_quarter_limit";
      }
    }
    if (res.status === 429) stopReason = "rate_limited_429";
    return res;
  };

  return {
    fetch: wrapped,
    status: () => ({
      initialMicros: initialMicros === null ? null : String(initialMicros),
      lastMicros: lastMicros === null ? null : String(lastMicros),
      spentMicros: initialMicros !== null && lastMicros !== null ? String(initialMicros - lastMicros) : null,
      stopReason,
    }),
  };
}

async function main(argv) {
  const out = argv.includes("--out") ? argv[argv.indexOf("--out") + 1] : null;
  const apiKey = process.env.OPENKODO_API_KEY;
  if (typeof apiKey !== "string" || apiKey.trim().length === 0) {
    process.stderr.write("缺少環境變數 OPENKODO_API_KEY。\n");
    process.exit(2);
  }
  const fixture = JSON.parse(await readFile(resolve(CLOUD_ROOT, "scripts/fixtures/meeting-prep-eval.json"), "utf8"));
  const { createServer } = await import("vite");
  const server = await createServer({
    root: CLOUD_ROOT,
    configFile: false,
    server: { middlewareMode: true },
    appType: "custom",
    logLevel: "error",
  });
  try {
    const plan = await server.ssrLoadModule("/src/meetingPrepPlan.ts");
    const { createOpenkodoLlmClient } = await server.ssrLoadModule("/src/providers/openkodo.ts");
    const { whitelistedSpecs, ZdrEndpoint } = await server.ssrLoadModule("/src/providers/zdr.ts");
    const spec = whitelistedSpecs().find((candidate) => candidate.kind === "llm");
    const budget = makeBudgetFetch();
    const client = createOpenkodoLlmClient(ZdrEndpoint.approve(spec), {
      apiKey: apiKey.trim(),
      fetch: budget.fetch,
      attempts: 1,
      retryDelayMs: 0,
    });

    const results = [];
    let wrongMatches = 0;
    let totalTokens = 0;

    for (const item of fixture.cases) {
      if (budget.status().stopReason !== null) break;
      const confirmedDeal =
        item.mode === "prep"
          ? fixture.openDeals.find((d) => d.dealId === item.confirmedDealId) ?? null
          : null;
      const ctx = {
        today: fixture.today,
        title: item.title,
        confirmedDeal,
        openDeals: fixture.openDeals,
        records: item.records ?? [],
        questions: item.questions ?? [],
        hasHistory: (item.records ?? []).length > 0,
      };

      const res = await client.meetingPrep(ctx);
      totalTokens += res.usage?.totalTokens ?? 0;
      if (!res.ok) {
        results.push({ id: item.id, mode: item.mode, failed: res.failure });
        if (budget.status().stopReason !== null) break;
        continue;
      }

      const materialized = plan.materializeMeetingPrep(ctx, res.value);
      if (item.mode === "suggest") {
        const suggestedIds = materialized.suggestedDeals.map((d) => d.dealId);
        const must = item.expect.mustInclude ?? [];
        const isWrong = item.expect.forbidAny
          ? suggestedIds.length > 0
          : suggestedIds.some((id) => !must.includes(id));
        const missed = must.filter((id) => !suggestedIds.includes(id));
        if (isWrong) wrongMatches++;
        results.push({ id: item.id, mode: item.mode, suggestedIds, rawSuggested: res.value.suggestedDeals, isWrong, missed });
      } else {
        const topId = materialized.questions[0]?.id ?? "";
        const topOk = (item.expect.topQuestionId ?? []).includes(topId);
        const lastOk = item.expect.requireLastTalked
          ? materialized.lastTalked !== null && materialized.lastTalked.text.length > 0
          : materialized.lastTalked === null;
        results.push({
          id: item.id,
          mode: item.mode,
          questionOrder: materialized.questions.map((q) => q.id),
          topOk,
          lastOk,
          lastTalked: materialized.lastTalked,
        });
      }
      if (budget.status().stopReason !== null) break;
    }

    const credit = budget.status();
    const report = [
      `# 會前準備 真模型評測（${new Date().toISOString()}，${spec.model}，${totalTokens} tokens）`,
      "",
      `- 題數 ${results.length}/${fixture.cases.length}`,
      `- 亂配對 ${wrongMatches}（目標 0）`,
      `- OpenKodo credits initial=${credit.initialMicros ?? "n/a"} last=${credit.lastMicros ?? "n/a"} spent=${credit.spentMicros ?? "n/a"} stop=${credit.stopReason ?? "none"}`,
      "",
      "```json",
      JSON.stringify(results, null, 2),
      "```",
      "",
    ].join("\n");

    if (out === null) process.stdout.write(report);
    else {
      await mkdir(dirname(resolve(out)), { recursive: true });
      await writeFile(resolve(out), report, "utf8");
    }
    if (wrongMatches > 0) process.exitCode = 1;
  } finally {
    await server.close();
  }
}

if (process.argv[1] !== undefined && import.meta.url === pathToFileURL(process.argv[1]).href) {
  await main(process.argv.slice(2));
}
