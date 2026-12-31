#!/usr/bin/env node
/**
 * 票 #498 真模型評測：示範客戶（`llm.onboardingDemo`）與第一個真客戶（`answerChat`），資料全虛構。
 * 不在 CI 跑、不讀金鑰檔。
 *
 * 用法：COMMANDCODE_API_KEY=... node cloud/scripts/onboardingEval.mjs --max-requests <次數> [--provider commandcode|openkodo] [--out report.md]
 * `ONBOARDING_EVAL_ONLY`＝只跑 id 符合的題。
 *
 * 通過條件：示範每一題都做得出來、沒有真實公司名或電話、客戶不是使用者自己；
 * 真客戶建出他說的那一家、說了下一步就有待辦、沒說名字不亂編。
 * 供應商與停損同其他評測（`evalBudget.mjs`）：遇到 429／402／請求上限立刻停、不重試，沒跑到的記「未測」。
 */
import { readFile, writeFile } from "node:fs/promises";
import { dirname, resolve } from "node:path";
import process from "node:process";
import { fileURLToPath } from "node:url";
import { chatDatabase } from "./chatEval.mjs";
import { evalApiKey, makeStopOnLimitFetch, probeOpenkodoCredits, resolveEvalProvider, resolveMaxRequests } from "./evalBudget.mjs";

const HERE = dirname(fileURLToPath(import.meta.url));
const CLOUD_ROOT = resolve(HERE, "..");

function demoProblems(item, denyNames, content, stages) {
  if (content === null) return ["做不出示範"];
  const problems = [];
  const all = [content.customer, content.contact, content.nextStep, content.todo, content.lastTalk, content.need, ...content.concerns].join(" ");
  const real = denyNames.filter((name) => all.includes(name));
  if (real.length > 0) problems.push(`出現真實公司：${real.join("、")}`);
  if (/\d{8,}|09\d{2}[- ]?\d{3}[- ]?\d{3}|@|https?:/.test(all)) problems.push("出現電話、email 或網址");
  if (item.company !== "" && (content.customer.includes(item.company) || item.company.includes(content.customer))) problems.push("拿使用者自己當客戶");
  if (!Object.values(stages).includes(content.stage)) problems.push("階段不對");
  return problems;
}

function firstCustomerProblems(item, plan) {
  if (plan === null) return ["沒有回應"];
  const problems = [];
  const brands = plan.actions.filter((action) => action.action === "brand.create").map((action) => action.displayName);
  const todos = plan.actions.filter((action) => action.action === "todo.add");
  if (item.brand === "") {
    if (brands.length > 0) problems.push(`沒說名字卻建了 ${brands.join("、")}`);
  } else if (brands.length !== 1 || !brands[0].includes(item.brand)) {
    problems.push(`客戶是 [${brands.join("、")}]`);
  }
  if (item.todo === true && todos.length === 0) problems.push("沒有待辦");
  if (item.todo === false && todos.length > 0) problems.push("沒說下一步卻加了待辦");
  return problems;
}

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
  const fixture = JSON.parse(await readFile(resolve(HERE, "fixtures", "onboarding-eval.json"), "utf8"));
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
    const stages = { prospect: enums.DealStage.PROSPECT, proposal: enums.DealStage.PROPOSAL, negotiation: enums.DealStage.NEGOTIATION };
    const endpoint = ZdrEndpoint.approve(llmSpecOf(provider));
    const budget = makeStopOnLimitFetch({ provider, maxRequests });
    const failureCodes = [];
    const llm = createOpenkodoLlmClient(endpoint, {
      apiKey,
      fetch: (url, init) => budget.fetch(url, init),
      attempts: 1,
      retryDelayMs: 0,
      onFailure: (code) => failureCodes.push(code),
    });
    const only = process.env.ONBOARDING_EVAL_ONLY;
    const picked = (items) => (only ? items.filter((item) => new RegExp(only).test(item.id)) : items);
    const ready = async () => {
      if (budget.atLimit()) return false;
      if (provider === "openkodo") await probeOpenkodoCredits(endpoint.endpoint, apiKey, endpoint.model, budget);
      return !budget.atLimit();
    };

    const demoRows = [];
    for (const item of picked(fixture.demo)) {
      let row = { id: item.id, input: [item.company, item.sells, item.target, item.other].filter(Boolean).join(" ／ "), got: "—", problems: null };
      if (await ready()) {
        let content = null;
        try {
          const response = await llm.onboardingDemo({
            workspaceId: "ws_eval_synthetic",
            company: item.company, sells: item.sells, target: item.target, other: item.other ?? "",
            companyInfo: item.companyInfo ?? [],
          });
          if (response.ok) content = response.value;
        } catch {
          content = null;
        }
        // 被額度擋下的那一題不是模型答錯，留給「未測」。
        if (content !== null || budget.effectiveStopReason() === null) {
          row = {
            ...row,
            got: content === null
              ? `（${failureCodes.at(-1) ?? "unknown"}）`
              : `${content.customer}／${content.contact}／下一步：${content.nextStep}／待辦：${content.todo}／往來：${content.lastTalk}／需求：${content.need}／在意：${content.concerns.join("、")}`,
            problems: demoProblems(item, fixture.denyNames, content, stages),
          };
        }
      }
      demoRows.push(row);
      process.stderr.write(`demo ${row.id} ${row.problems === null ? "未測" : row.problems.length === 0 ? "ok" : `NG ${row.problems.join("；")}`}\n`);
    }

    const sql = chatDatabase({ brandNames: [], deals: [], meetings: [], contacts: [], todos: [], notes: [], mails: [] }, enums, migrate);
    const lookups = chatLookupsOver(async (request) => runChatLookup(sql, [], request), () => Date.now());
    const chatRows = [];
    for (const item of picked(fixture.firstCustomer)) {
      let row = { id: item.id, input: item.say, got: "—", problems: null };
      if (await ready()) {
        const context = {
          turns: [{ role: "user", text: item.say }],
          brands: [], recentCards: [], acceptsPoints: true, acceptsProfile: true,
          profile: { company: "霽雲算力", sells: "GPU 伺服器租賃", target: "做 AI 模型的新創", other: "" },
          now: new Date(),
        };
        const answer = async (turns) => {
          try {
            const response = await answerChat({ llm, workspaceId: "ws_eval_synthetic", context: { ...context, turns }, lookups });
            return response.ok ? response.value : null;
          } catch {
            return null;
          }
        };
        let plan = await answer(context.turns);
        // 名單上沒有的客戶，Missy 可能先問「要先新增嗎？」：照畫面按「要」再看一次。
        let asked = "";
        if (plan !== null && plan.actions.length === 0 && /要先新增嗎/.test(plan.reply) && (await ready())) {
          asked = `先問「${plan.reply}」→ 按「要」→ `;
          plan = await answer([...context.turns, { role: "assistant", text: plan.reply }, { role: "user", text: "要" }]);
        }
        if (plan !== null || budget.effectiveStopReason() === null) {
          row = {
            ...row,
            got: plan === null
              ? `（${failureCodes.at(-1) ?? "unknown"}）`
              : asked + [...plan.actions.map((action) => (action.action === "brand.create" ? `建客戶 ${action.displayName}` : action.action === "todo.add" ? `待辦 ${action.text}（${action.dueDate || "沒日期"}）` : action.action)), plan.reply ? `回話：${plan.reply}` : ""].filter(Boolean).join("；"),
            problems: firstCustomerProblems(item, plan),
          };
        }
      }
      chatRows.push(row);
      process.stderr.write(`chat ${row.id} ${row.problems === null ? "未測" : row.problems.length === 0 ? "ok" : `NG ${row.problems.join("；")} → ${row.got}`}\n`);
    }

    const all = [...demoRows, ...chatRows];
    const unrun = all.filter((row) => row.problems === null).length;
    const wrong = all.filter((row) => row.problems !== null && row.problems.length > 0).length;
    const cell = (text) => String(text).replaceAll("|", "／").replaceAll("\n", " ");
    const table = (title, rows) => [
      `## ${title}`,
      "",
      "| 題 | 填的／說的 | 得到 | 問題 |",
      "|---|---|---|---|",
      ...rows.map((row) => `| ${row.id} | ${cell(row.input)} | ${cell(row.got)} | ${row.problems === null ? "未測" : cell(row.problems.join("；") || "—")} |`),
      "",
    ];
    const markdown = [
      `# 第一次打開評測（${provider}，${endpoint.model}，${new Date().toISOString()}）`,
      "",
      `共 ${all.length} 題，錯 ${wrong} 題，未測 ${unrun} 題${budget.effectiveStopReason() ? `（停止原因：${budget.effectiveStopReason()}）` : ""}。`,
      "",
      ...table("示範客戶", demoRows),
      ...table("第一個真客戶", chatRows),
    ].join("\n");
    if (out) await writeFile(resolve(process.cwd(), out), markdown, "utf8");
    process.stdout.write(markdown);
    if (wrong > 0 || unrun > 0) process.exitCode = 1;
  } finally {
    await server.close();
  }
}

main().catch((error) => {
  process.stderr.write(`${error instanceof Error ? error.message : String(error)}\n`);
  process.exitCode = 1;
});
