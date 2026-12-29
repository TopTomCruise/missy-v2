#!/usr/bin/env node
/**
 * 票 #495 真模型評測：全虛構的句子，走正式路徑 `answerChat`＋`createOpenkodoLlmClient`，看手機最後收到什麼。
 * 不在 CI 跑、不讀金鑰檔。
 *
 * 用法：OPENKODO_API_KEY=... node cloud/scripts/profileEval.mjs [--out report.md]
 * `PROFILE_EVAL_ONLY`＝只跑 id 符合的題；`PROFILE_EVAL_REPEAT`＝每題跑幾次。
 *
 * 通過條件：該改沒改、不該改卻改了、改錯欄位或內容，三種都是 0。
 * 開跑前先讀額度，用掉四分之一就停；遇到 429 立刻停，不重試。
 */
import { readFile, writeFile } from "node:fs/promises";
import { dirname, resolve } from "node:path";
import process from "node:process";
import { fileURLToPath } from "node:url";
import { chatDatabase, makeBudgetFetch, probeCredits } from "./chatEval.mjs";

const HERE = dirname(fileURLToPath(import.meta.url));
const CLOUD_ROOT = resolve(HERE, "..");
const EMPTY = { company: "", sells: "", target: "", other: "" };

/** 回傳不對的地方；空陣列＝完全正確。 */
function profileProblems(expect, current, plan) {
  if (plan === null) return ["沒有可用的回應"];
  const problems = [];
  const updates = plan.actions.filter((action) => action.action === "profile.update");
  const changes = updates.flatMap((action) => action.changes);
  if (expect.update === undefined) {
    if (updates.length > 0) problems.push(`不該改卻改了：${changes.map((change) => `${change.key}=${change.value}`).join("、")}`);
  } else if (updates.length === 0) {
    problems.push("該改沒改");
  } else {
    const allowed = new Set([...Object.keys(expect.update), ...(expect.mayAlso ?? [])]);
    for (const [key, words] of Object.entries(expect.update)) {
      const change = changes.find((item) => item.key === key);
      if (change === undefined) {
        problems.push(`該改沒改：${key}`);
      } else if (expect.empty?.includes(key)) {
        if (change.value !== "") problems.push(`${key} 該清空，寫成「${change.value}」`);
      } else {
        for (const word of words) {
          if (!word.split("|").some((one) => change.value.includes(one))) problems.push(`${key} 沒有「${word}」：${change.value}`);
        }
      }
    }
    for (const change of changes) if (!allowed.has(change.key)) problems.push(`不該動的欄位：${change.key}=${change.value}`);
  }
  if (expect.show === true && !plan.actions.some((action) => action.action === "profile.show")) {
    if (expect.orReply === undefined || !plan.reply.includes(expect.orReply)) problems.push("沒有列出記得的事");
  }
  if (expect.ask === true && !/[？?]/.test(plan.reply)) problems.push("沒有問要改成什麼");
  // 只有自我介紹以外的回話時，不能宣稱改了。
  if (updates.length === 0 && /(?<![沒不未])(?:幫你)?(?:改好|更新好|記住了|記下了|已(?:經)?(?:改|更新|記))/.test(plan.reply)) problems.push(`沒做卻說做了：${plan.reply}`);
  return problems;
}

async function main() {
  const argv = process.argv.slice(2);
  const out = argv[0] === "--out" ? argv[1] : null;
  const apiKey = process.env.OPENKODO_API_KEY?.trim();
  if (!apiKey) {
    process.stderr.write("缺少環境變數 OPENKODO_API_KEY（只從環境變數讀取，不讀金鑰檔）。\n");
    process.exit(2);
  }
  const fixture = JSON.parse(await readFile(resolve(HERE, "fixtures", "profile-eval.json"), "utf8"));
  const { createServer } = await import("vite");
  const server = await createServer({ root: CLOUD_ROOT, configFile: false, server: { middlewareMode: true }, appType: "custom", logLevel: "error" });
  try {
    const { createOpenkodoLlmClient } = await server.ssrLoadModule("/src/providers/openkodo.ts");
    const { whitelistedSpecs, ZdrEndpoint } = await server.ssrLoadModule("/src/providers/zdr.ts");
    const { answerChat } = await server.ssrLoadModule("/src/chatLoop.ts");
    const { chatLookupsOver, runChatLookup } = await server.ssrLoadModule("/src/chatDirectory.ts");
    const { migrate } = await server.ssrLoadModule("/src/migrations.ts");
    const generated = (name) => server.ssrLoadModule(resolve(CLOUD_ROOT, "..", "contract", "gen", "ts", "missy", "v2", `${name}_pb.ts`));
    const enums = {
      ...(await generated("todo")), ...(await generated("deal")), ...(await generated("expected_close")),
      ...(await generated("pending")), ...(await generated("deal_update")), ...(await generated("meddic")),
    };
    const endpoint = ZdrEndpoint.approve(whitelistedSpecs().find((candidate) => candidate.kind === "llm"));
    const budget = makeBudgetFetch();
    await probeCredits(endpoint.endpoint, apiKey, endpoint.model, budget);
    const sql = chatDatabase(fixture.data, enums, migrate);
    const brands = fixture.data.brandNames.map((name) => ({ brandId: name, displayName: name }));
    const only = process.env.PROFILE_EVAL_ONLY;
    const picked = only ? fixture.cases.filter((item) => new RegExp(only).test(item.id)) : fixture.cases;
    const cases = Array.from({ length: Number(process.env.PROFILE_EVAL_REPEAT ?? "1") }, () => picked).flat();
    const records = [];
    for (const item of cases) {
      if (budget.status().stopReason !== null) break;
      await probeCredits(endpoint.endpoint, apiKey, endpoint.model, budget);
      if (budget.status().stopReason !== null) break;
      const current = { ...EMPTY, ...(item.profile ?? fixture.base) };
      const llm = createOpenkodoLlmClient(endpoint, { apiKey, fetch: budget.fetch, attempts: 1, retryDelayMs: 0 });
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
      const record = {
        id: item.id,
        category: item.category,
        input: item.messages.map(([, text]) => text).join(" ／ "),
        got: plan === null ? "（沒有回應）" : plan.actions.map((action) => action.action === "profile.update"
          ? action.changes.map((change) => `${change.key}=${change.value || "（清空）"}`).join("、")
          : action.action).join("；") || `回話：${plan.reply}`,
        problems: profileProblems(item.expect, current, plan),
      };
      records.push(record);
      process.stderr.write(`[${records.length}/${cases.length}] ${record.id} ${record.problems.length === 0 ? "ok" : `NG ${record.problems.join("；")} → ${record.got}`}\n`);
    }
    const credits = budget.status();
    const wrong = records.filter((record) => record.problems.length > 0);
    const cell = (text) => String(text).replaceAll("|", "／").replaceAll("\n", " ");
    const markdown = [
      `# 自我介紹評測（${endpoint.model}，${new Date().toISOString()}）`,
      "",
      `跑了 ${records.length}／${cases.length} 句，錯 ${wrong.length} 句。額度花費 ${credits.spentMicros ?? "?"} micros（起始 ${credits.initialMicros ?? "?"}）${credits.stopReason ? `，提早停止：${credits.stopReason}` : ""}。`,
      "",
      "| 題 | 類別 | 他說 | 手機收到 | 問題 |",
      "|---|---|---|---|---|",
      ...records.map((record) => `| ${record.id} | ${record.category} | ${cell(record.input)} | ${cell(record.got)} | ${cell(record.problems.join("；") || "—")} |`),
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
