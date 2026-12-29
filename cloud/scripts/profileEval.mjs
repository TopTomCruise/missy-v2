#!/usr/bin/env node
/**
 * 票 #495 真模型評測：全虛構的句子，走正式路徑 `answerChat`＋`createOpenkodoLlmClient`，看手機最後收到什麼。
 * 不在 CI 跑、不讀金鑰檔。
 *
 * 用法：COMMANDCODE_API_KEY=... node cloud/scripts/profileEval.mjs --max-requests <次數> [--provider commandcode|openkodo] [--out report.md]
 * `PROFILE_EVAL_ONLY`＝只跑 id 符合的題；`PROFILE_EVAL_REPEAT`＝每題跑幾次。
 *
 * 通過條件：該改沒改、不該改卻改了、改錯欄位或內容，三種都是 0。
 * 供應商與停損同其他評測（`evalBudget.mjs`）：遇到 429／402／請求上限立刻停、不重試，沒跑到的記「未測」。
 */
import { readFile, writeFile } from "node:fs/promises";
import { dirname, resolve } from "node:path";
import process from "node:process";
import { fileURLToPath } from "node:url";
import { chatDatabase } from "./chatEval.mjs";
import { evalApiKey, makeStopOnLimitFetch, markUnrunCases, probeOpenkodoCredits, resolveEvalProvider, resolveMaxRequests } from "./evalBudget.mjs";
import { profileProblems } from "./profileEvalGrade.mjs";

const HERE = dirname(fileURLToPath(import.meta.url));
const CLOUD_ROOT = resolve(HERE, "..");
const EMPTY = { company: "", sells: "", target: "", other: "" };

async function main() {
  const argv = process.argv.slice(2);
  const outAt = argv.indexOf("--out");
  const out = outAt === -1 ? null : argv[outAt + 1];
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
  const fixture = JSON.parse(await readFile(resolve(HERE, "fixtures", "profile-eval.json"), "utf8"));
  const { createServer } = await import("vite");
  const server = await createServer({ root: CLOUD_ROOT, configFile: false, server: { middlewareMode: true }, appType: "custom", logLevel: "error" });
  try {
    const { createOpenkodoLlmClient } = await server.ssrLoadModule("/src/providers/openkodo.ts");
    const { llmSpecOf, ZdrEndpoint } = await server.ssrLoadModule("/src/providers/zdr.ts");
    const { answerChat } = await server.ssrLoadModule("/src/chatLoop.ts");
    const { chatLookupsOver, runChatLookup } = await server.ssrLoadModule("/src/chatDirectory.ts");
    const { migrate } = await server.ssrLoadModule("/src/migrations.ts");
    const generated = (name) => server.ssrLoadModule(resolve(CLOUD_ROOT, "..", "contract", "gen", "ts", "missy", "v2", `${name}_pb.ts`));
    const enums = {
      ...(await generated("todo")), ...(await generated("deal")), ...(await generated("expected_close")),
      ...(await generated("pending")), ...(await generated("deal_update")), ...(await generated("meddic")),
    };
    const endpoint = ZdrEndpoint.approve(llmSpecOf(provider));
    const budget = makeStopOnLimitFetch({ provider, maxRequests });
    if (provider === "openkodo") await probeOpenkodoCredits(endpoint.endpoint, apiKey, endpoint.model, budget);
    const sql = chatDatabase(fixture.data, enums, migrate);
    const brands = fixture.data.brandNames.map((name) => ({ brandId: name, displayName: name }));
    const only = process.env.PROFILE_EVAL_ONLY;
    const picked = only ? fixture.cases.filter((item) => new RegExp(only).test(item.id)) : fixture.cases;
    const cases = Array.from({ length: Number(process.env.PROFILE_EVAL_REPEAT ?? "1") }, () => picked).flat();
    const records = [];
    for (const item of cases) {
      if (budget.atLimit()) break;
      if (provider === "openkodo") await probeOpenkodoCredits(endpoint.endpoint, apiKey, endpoint.model, budget);
      if (budget.atLimit()) break;
      const current = { ...EMPTY, ...(item.profile ?? fixture.base) };
      const failureCodes = [];
      const sent = [];
      const llm = createOpenkodoLlmClient(endpoint, {
        apiKey,
        fetch: (url, init) => {
          sent.push(typeof init?.body === "string" ? init.body : new TextDecoder().decode(init?.body));
          return budget.fetch(url, init);
        },
        attempts: 1,
        retryDelayMs: 0,
        onFailure: (code) => failureCodes.push(code),
      });
      const context = {
        turns: item.messages.map(([role, text]) => ({ role, text })),
        brands, recentCards: [], acceptsPoints: true, acceptsProfile: true, profile: current, now: new Date(),
      };
      const lookups = chatLookupsOver(async (request) => runChatLookup(sql, brands, request), () => Date.now());
      let plan = null;
      try {
        const response = await answerChat({ llm, workspaceId: "ws_eval_synthetic", context, lookups });
        if (response.ok) plan = response.value;
      } catch {
        plan = null;
      }
      // 被額度擋下的那一句不是模型答錯，留給「未測」。
      if (plan === null && budget.effectiveStopReason() !== null) break;
      const record = {
        id: item.id,
        category: item.category,
        input: item.messages.map(([, text]) => text).join(" ／ "),
        got: plan === null ? `（沒有回應：${failureCodes.at(-1) ?? "unknown"}）` : plan.actions.map((action) => action.action === "profile.update"
          ? action.changes.map((change) => `${change.key}=${change.value || "（清空）"}`).join("、")
          : action.action).join("；") || `回話：${plan.reply}`,
        problems: profileProblems(item.expect, current, plan, sent.join("\n")),
      };
      records.push(record);
      process.stderr.write(`[${records.length}/${cases.length}] ${record.id} ${record.problems.length === 0 ? "ok" : `NG ${record.problems.join("；")} → ${record.got}`}\n`);
    }
    const stopReason = records.length < cases.length ? budget.effectiveStopReason() : null;
    const wrong = records.filter((record) => record.problems.length > 0);
    const rows = markUnrunCases(cases.map((item) => ({ ...item, input: item.messages.map(([, text]) => text).join(" ／ ") })), records);
    const cell = (text) => String(text).replaceAll("|", "／").replaceAll("\n", " ");
    const markdown = [
      `# 自我介紹評測（${provider}，${endpoint.model}，${new Date().toISOString()}）`,
      "",
      `跑了 ${records.length}／${cases.length} 句，錯 ${wrong.length} 句，未測 ${cases.length - records.length} 句${stopReason ? `（提早停止：${stopReason}）` : ""}。`,
      "",
      "| 題 | 類別 | 他說 | 手機收到 | 問題 |",
      "|---|---|---|---|---|",
      ...rows.map((row) => row.status === "未測"
        ? `| ${row.id} | — | — | — | 未測 |`
        : `| ${row.id} | ${row.category} | ${cell(row.input)} | ${cell(row.got)} | ${cell(row.problems.join("；") || "—")} |`),
      "",
    ].join("\n");
    if (out) await writeFile(resolve(process.cwd(), out), markdown, "utf8");
    process.stdout.write(markdown);
    if (wrong.length > 0 || records.length < cases.length) process.exitCode = 1;
  } finally {
    await server.close();
  }
}

main().catch((error) => {
  process.stderr.write(`${error instanceof Error ? error.message : String(error)}\n`);
  process.exitCode = 1;
});
