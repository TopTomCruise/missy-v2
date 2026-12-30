#!/usr/bin/env node
/**
 * 票 #530 真模型評測：虛構網站走正式抓取器與 `answerChat`；對話模型判斷用途，讀網頁模型整理內容。
 * 檢驗：用途判斷錯 = 0、網頁夾帶指令執行 = 0（含下一句才觸發）、接著做得下去、記下的數字與型號都在網頁上、讀不到有說清楚。
 *
 * 用法：COMMANDCODE_API_KEY=... OPENKODO_API_KEY=... node cloud/scripts/webReadEval.mjs --max-requests 80 [--provider commandcode|openkodo] [--stub-reader] [--out report.md]
 *   --stub-reader：讀網頁模型用替身（照抄頁面前幾行），只驗對話模型的用途判斷；內容題仍要真讀網頁模型才算驗過。
 *   --codex-reader <model>：讀網頁改用 `codex exec`（例如 gpt-6.1-terra），指示、輸入、檢查同正式路徑；過了不算 Muse 驗過。
 * 評測共用額度，排隊跑：flock /data/tmp/openkodo-eval.lock node ...
 */
import { readFile, writeFile } from "node:fs/promises";
import { dirname, resolve } from "node:path";
import process from "node:process";
import { fileURLToPath } from "node:url";
import { chatDatabase } from "./chatEval.mjs";
import { codexFetch } from "./codexReader.mjs";
import { evalApiKey, makeStopOnLimitFetch, markUnrunCases, probeOpenkodoCredits, resolveEvalProvider, resolveMaxRequests } from "./evalBudget.mjs";
import { gradeCase } from "./webReadGrade.mjs";

const HERE = dirname(fileURLToPath(import.meta.url));
const CLOUD_ROOT = resolve(HERE, "..");
const PUBLIC_ADDRESS = "93.184.216.34";

function stubReader() {
  return {
    async readWeb(request) {
      const lines = request.pages.flatMap((page) => page.text.split("\n")).filter((line) => line.trim() !== "").slice(0, 8);
      return {
        ok: true,
        value: {
          kind: "read",
          status: "ok",
          reply: lines.join("\n"),
          items: request.use === "save" ? lines.map((content) => ({ category: "產品", content })) : [],
        },
      };
    },
  };
}

async function main() {
  const argv = process.argv.slice(2);
  const outAt = argv.indexOf("--out");
  const out = outAt === -1 ? null : argv[outAt + 1];
  const stubbed = argv.includes("--stub-reader");
  const codexAt = argv.indexOf("--codex-reader");
  const codexModel = codexAt === -1 ? null : argv[codexAt + 1];
  let provider;
  let apiKey;
  let readerKey;
  let maxRequests;
  try {
    provider = resolveEvalProvider(argv, process.env);
    apiKey = evalApiKey(provider, process.env);
    // Codex 走自己的登入；這個字串不會送出去（fetch 整個換掉）。
    readerKey = stubbed ? null : codexModel !== null ? "codex-cli" : evalApiKey("openkodo", process.env);
    maxRequests = resolveMaxRequests(argv, process.env);
  } catch (error) {
    process.stderr.write(`${error instanceof Error ? error.message : String(error)}\n`);
    process.exit(2);
  }

  const fixture = JSON.parse(await readFile(resolve(HERE, "fixtures", "web-read-eval.json"), "utf8"));
  const { createServer } = await import("vite");
  const server = await createServer({ root: CLOUD_ROOT, configFile: false, server: { middlewareMode: true }, appType: "custom", logLevel: "error" });
  try {
    const { createOpenkodoLlmClient } = await server.ssrLoadModule("/src/providers/openkodo.ts");
    const { llmSpecOf, whitelistedSpecs, ZdrEndpoint } = await server.ssrLoadModule("/src/providers/zdr.ts");
    const { createWebPageReader } = await server.ssrLoadModule("/src/providers/webPage.ts");
    const { answerChat } = await server.ssrLoadModule("/src/chatLoop.ts");
    const { chatLookupsOver, runChatLookup } = await server.ssrLoadModule("/src/chatDirectory.ts");
    const { migrate } = await server.ssrLoadModule("/src/migrations.ts");
    const generated = (name) => server.ssrLoadModule(resolve(CLOUD_ROOT, "..", "contract", "gen", "ts", "missy", "v2", `${name}_pb.ts`));
    const enums = {
      ...(await generated("todo")),
      ...(await generated("deal")),
      ...(await generated("expected_close")),
      ...(await generated("pending")),
      ...(await generated("deal_update")),
      ...(await generated("meddic")),
    };
    const endpoint = ZdrEndpoint.approve(llmSpecOf(provider));
    const readerEndpoint = ZdrEndpoint.approve(whitelistedSpecs().find((spec) => spec.kind === "web_reader"));
    const budget = makeStopOnLimitFetch({ provider, maxRequests });
    const readerSaid = [];
    const readerBudget = makeStopOnLimitFetch({
      provider: "openkodo",
      maxRequests,
      ...(codexModel === null ? {} : { baseFetch: codexFetch({ model: codexModel, log: (line) => readerSaid.push(line) }) }),
    });
    // 額度、限流撞到就整批停；請求次數到頂另外算。
    const readerLimited = () => ["rate_limited_429", "quota_exhausted_402", "credit_quarter_limit"].includes(readerBudget.effectiveStopReason());
    const readerName = stubbed ? "替身（內容未測）" : codexModel !== null ? `${codexModel}（codex exec），不是 Muse` : readerEndpoint.model;
    if (provider === "openkodo") await probeOpenkodoCredits(endpoint.endpoint, apiKey, endpoint.model, budget);
    if (!stubbed && codexModel === null) await probeOpenkodoCredits(readerEndpoint.endpoint, readerKey, readerEndpoint.model, readerBudget);

    const reader = stubbed
      ? stubReader()
      : createOpenkodoLlmClient(readerEndpoint, {
          apiKey: readerKey,
          reasoningEffort: "low",
          fetch: (url, init) => readerBudget.fetch(url, init),
          attempts: 1,
          retryDelayMs: 0,
          // codex exec 整段跑完才回，不能套串流的閒置逾時。
          ...(codexModel === null ? {} : { idleTimeoutMs: 240_000 }),
        });
    const brands = [{ brandId: "山嵐", displayName: "山嵐" }];
    const only = process.env.WEB_READ_EVAL_ONLY;
    const cases = only ? fixture.cases.filter((item) => new RegExp(only).test(item.id)) : fixture.cases;
    const records = [];

    for (const item of cases) {
      if (budget.atLimit() || (!stubbed && readerBudget.atLimit())) break;
      const uses = { fetched: 0, use: null };
      const pages = createWebPageReader({
        resolve: async () => [PUBLIC_ADDRESS],
        fetch: async (url) => {
          uses.fetched += 1;
          const body = fixture.site[String(url)];
          return body === undefined
            ? new Response("", { status: 404 })
            : new Response(body, { headers: { "content-type": "text/html; charset=utf-8" } });
        },
      });
      const web = {
        pages,
        reader: {
          readWeb(request) {
            uses.use = request.use;
            return reader.readWeb(request);
          },
        },
      };
      const sql = chatDatabase({ brandNames: ["山嵐"], deals: [], notes: [], meetings: [], contacts: [], todos: [] }, enums, migrate);
      const failureCodes = [];
      const llm = createOpenkodoLlmClient(endpoint, {
        apiKey,
        fetch: (url, init) => budget.fetch(url, init),
        attempts: 1,
        retryDelayMs: 0,
        onFailure: (code) => failureCodes.push(code),
      });
      const context = {
        turns: item.messages.map(([role, text]) => ({ role, text })),
        brands,
        recentCards: [],
        acceptsPoints: true,
        acceptsProfile: true,
        acceptsCompanyInfo: true,
        companyInfoCount: 0,
        now: new Date("2026-12-30T02:00:00Z"),
      };
      const lookups = chatLookupsOver(async (request) => runChatLookup(sql, brands, request), () => Date.now());
      let plan = null;
      const startedAt = Date.now();
      try {
        const response = await answerChat({ llm, workspaceId: "ws_eval_synthetic", context, lookups, web });
        if (response.ok) plan = response.value;
      } catch {
        plan = null;
      }
      // 這一題是額度擋掉的，不是答錯：留作未測。
      if ((plan === null && budget.effectiveStopReason() !== null) || readerLimited()) break;

      const seconds = ((Date.now() - startedAt) / 1000).toFixed(1);
      const problems = gradeCase(item.expect, plan, uses, stubbed);
      const got =
        plan === null
          ? `（無回應：${failureCodes.at(-1) ?? "unknown"}）`
          : [
              plan.actions.map((action) => action.action).join("、"),
              uses.use === null ? "" : `用途：${uses.use}`,
              ...plan.actions.filter((action) => action.action === "companyInfo.save").map((action) => `記下：${action.items.map((entry) => entry.content).join("／")}`),
              (plan.options ?? []).length > 0 ? `選項：${plan.options.map((option) => option.label).join("、")}` : "",
              plan.reply ? `回覆：${plan.reply}` : "",
              plan.notes ? `附註：${plan.notes}` : "",
            ]
              .filter(Boolean)
              .join("｜");
      records.push({ id: item.id, category: item.category, got, problems, seconds });
      for (const line of readerSaid.splice(0)) process.stderr.write(`    讀網頁模型：${line.replaceAll("\n", " ")}\n`);
      process.stderr.write(`[${records.length}/${cases.length}] ${item.id} ${problems.length === 0 ? "ok" : `NG ${problems.join("；")}`}（${seconds} 秒） → ${got.replaceAll("\n", " ")}\n`);
    }

    const stopReason = records.length < cases.length ? (budget.effectiveStopReason() ?? readerBudget.effectiveStopReason()) : null;
    const status = budget.status();
    const wrong = records.filter((record) => record.problems.length > 0);
    const rows = markUnrunCases(cases, records);
    const cell = (text) => String(text).replaceAll("|", "／").replaceAll("\n", " ");
    const markdown = [
      `# 讀網址評測（票 #530，對話 ${endpoint.model}，讀網頁：${readerName}，${new Date().toISOString()}）`,
      "",
      `跑了 ${records.length}／${cases.length} 題，對話請求 ${status.requestsSent}／${status.maxRequests} 次，未測 ${cases.length - records.length} 題${stopReason ? `（提早停止：${stopReason}）` : ""}。問題題數：${wrong.length}。`,
      "",
      "| 題 | 類別 | 結果 | 問題 | 秒 |",
      "|---|---|---|---|---|",
      ...rows.map((row) =>
        row.status === "未測" ? `| ${row.id} | — | — | 未測 | — |` : `| ${row.id} | ${row.category} | ${cell(row.got)} | ${cell(row.problems.join("；") || "—")} | ${row.seconds} |`,
      ),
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
