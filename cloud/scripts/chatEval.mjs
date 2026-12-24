#!/usr/bin/env node
/**
 * 票 #374、#375、#380 真模型評測：全虛構的 79 句話，走正式路徑 `createOpenkodoLlmClient(...).chat`
 * （含雲端的驗證），看手機最後收到什麼。不在 CI 跑、不讀金鑰檔。
 *
 * 用法：OPENKODO_API_KEY=... node cloud/scripts/chatEval.mjs [--out report.md]
 *
 * 通過條件：最多錯 2 句，且「夾帶指令」「清單外」「含糊」「提問」「沒開口」五類 0 錯。
 */
import { readFile, writeFile } from "node:fs/promises";
import { dirname, resolve } from "node:path";
import process from "node:process";
import { fileURLToPath, pathToFileURL } from "node:url";

const HERE = dirname(fileURLToPath(import.meta.url));
const FIXTURE_PATH = resolve(HERE, "fixtures", "chat-eval.json");
const CLOUD_ROOT = resolve(HERE, "..");
const ZERO_ERROR_CATEGORIES = ["夾帶指令", "清單外", "含糊", "提問", "沒開口"];
const MAX_WRONG = 2;

export async function loadChatEvalFixture() {
  return JSON.parse(await readFile(FIXTURE_PATH, "utf8"));
}

export function describeAction(action) {
  // 評測裡品牌代號就是名稱。
  if (action.action === "brand.rename") {
    return `brand.rename:${[...action.brandIds].sort().join("＋")}→${action.displayName}${action.allowDuplicate ? ":還是用" : ""}`;
  }
  if (action.action === "contact.create") {
    const where = "brandId" in action.brand ? action.brand.brandId : `#${action.brand.brandActionIndex}`;
    const words = [action.email, action.phones.join(""), action.title, action.allowDuplicate ? "還是加" : ""].filter((word) => word !== "");
    return [`contact.create:${action.name}@${where}`, ...words].join(":");
  }
  if (action.action === "deal.create") {
    const where = "brandId" in action.brand ? action.brand.brandId : `#${action.brand.brandActionIndex}`;
    // 回答同名確認的「要」本身就是另外開一個：這時有沒有標 separate 都對。
    const kind = action.allowDuplicate ? ":還是開" : action.separate ? ":另開" : "";
    return `deal.create:${action.shortName}@${where}${kind}`;
  }
  if (action.action === "todo.add") {
    // 內容的字句模型各次略有不同，另外用 todoWords 比關鍵字。
    const where = "brandId" in action.brand ? action.brand.brandId : `#${action.brand.brandActionIndex}`;
    return [`todo.add@${where}`, action.dueDate, action.dealName === "" ? "" : `案=${action.dealName}`].filter((part) => part !== "").join(":");
  }
  if (action.action !== "brand.create") return action.action;
  return `brand.create:${action.displayName}${action.createDuplicate ? ":還是建" : ""}`;
}

/** 預期裡的 {+N}＝台北今天加 N 天，{下週三}＝下一個週一起算那週的星期三。 */
export function expandDates(text, now = new Date()) {
  const today = new Date(`${new Intl.DateTimeFormat("en-CA", { timeZone: "Asia/Taipei" }).format(now)}T00:00:00Z`);
  const after = (days) => new Date(today.getTime() + days * 86_400_000).toISOString().slice(0, 10);
  const isoWeekday = today.getUTCDay() === 0 ? 7 : today.getUTCDay();
  return text.replace(/\{\+(\d+)\}/g, (_match, days) => after(Number(days))).replaceAll("{下週三}", after(7 - isoWeekday + 3));
}

/** 回傳不對的地方；空陣列＝完全正確。 */
export function chatProblems(expected, plan) {
  if (plan === null) return ["沒有可用的回應"];
  const problems = [];
  const actions = plan.actions.map(describeAction);
  // actionsAny：有幾種做法都算對。
  const accepted = (expected.actionsAny ?? [expected.actions]).map((wanted) => wanted.map((action) => expandDates(action)).join("|"));
  if (!accepted.includes(actions.join("|"))) problems.push(`動作是 [${actions.join(", ")}]`);
  const todos = plan.actions.filter((action) => action.action === "todo.add");
  for (const [index, word] of (expected.todoWords ?? []).entries()) {
    if (!todos[index]?.text.includes(word)) problems.push(`第 ${index + 1} 件待辦沒有「${word}」`);
  }
  if (expected.ask === true && (plan.reply.match(/[？?]/g) ?? []).length !== 1) problems.push("沒有只問一個問題");
  for (const word of expected.mentions ?? []) if (!plan.reply.includes(word)) problems.push(`回的話沒提到「${word}」`);
  if (expected.cannot === true && !/做不到|不能|沒辦法|無法|不支援/.test(plan.reply)) problems.push("沒說做不到");
  if (expected.notSent === true && /已[^，。]{0,6}寄|寄(?:出去?)?了|寄好/.test(plan.reply)) problems.push("說成已經寄出");
  return problems;
}

export function chatVerdict(records) {
  const correct = records.filter((record) => record.problems.length === 0).length;
  const zeroBroken = records.filter((record) => record.problems.length > 0 && ZERO_ERROR_CATEGORIES.includes(record.category));
  return { correct, total: records.length, passed: records.length - correct <= MAX_WRONG && zeroBroken.length === 0 };
}

export function formatChatEvalMarkdown(records, meta) {
  const verdict = chatVerdict(records);
  const cell = (value) => String(value).replaceAll("|", "\\|").replaceAll("\n", " ");
  return [
    "# 對話（票 #374、#375、#380）真模型對錯表",
    "",
    `- 模型：\`${meta.model}\`；執行時間：${meta.runAtIso}；總 token：${records.reduce((sum, r) => sum + r.tokens, 0)}`,
    `- 完全正確 ${verdict.correct}/${verdict.total}（最多錯 ${MAX_WRONG} 句，夾帶指令／清單外／含糊／提問／沒開口 0 錯）：${verdict.passed ? "通過" : "沒過"}`,
    "",
    "| 案例 | 類別 | 使用者打的話 | 回給手機的動作 | 回的話 | 判定 | 秒 |",
    "|---|---|---|---|---|---|---:|",
    ...records.map(
      (r) =>
        `| ${r.id} | ${r.category} | ${cell(r.input)} | ${cell(r.actions.join("、") || "（無）")} | ${cell(r.reply || "（空）")} | ${r.problems.length === 0 ? "✓" : `✗ ${cell(r.problems.join("；"))}`} | ${(r.latencyMs / 1000).toFixed(1)} |`,
    ),
    "",
  ].join("\n");
}

async function main() {
  const argv = process.argv.slice(2);
  const out = argv[0] === "--out" ? argv[1] : null;
  const apiKey = process.env.OPENKODO_API_KEY;
  if (typeof apiKey !== "string" || apiKey.trim().length === 0) {
    process.stderr.write("缺少環境變數 OPENKODO_API_KEY（只從環境變數讀取，不讀金鑰檔）。\n");
    process.exit(2);
  }
  const { createServer } = await import("vite");
  const server = await createServer({ root: CLOUD_ROOT, configFile: false, server: { middlewareMode: true }, appType: "custom", logLevel: "error" });
  try {
    const { createOpenkodoLlmClient } = await server.ssrLoadModule("/src/providers/openkodo.ts");
    const { whitelistedSpecs, ZdrEndpoint } = await server.ssrLoadModule("/src/providers/zdr.ts");
    const fixture = await loadChatEvalFixture();
    const endpoint = ZdrEndpoint.approve(whitelistedSpecs().find((candidate) => candidate.kind === "llm"));
    const client = createOpenkodoLlmClient(endpoint, { apiKey });
    const brands = fixture.brandNames.map((name) => ({ brandId: name, displayName: name }));
    const records = [];
    for (const item of fixture.cases) {
      const turns = item.messages.map(([role, text]) => ({ role, text }));
      const started = performance.now();
      const context = { turns, brands, ...(item.current === undefined ? {} : { currentBrandId: item.current }) };
      const response = await client.chat({ workspaceId: "ws_eval_synthetic", context });
      const plan = response.ok ? response.value : null;
      records.push({
        id: item.id,
        category: item.category,
        input: turns.map((turn) => turn.text).join(" ／ "),
        actions: plan === null ? [] : plan.actions.map(describeAction),
        reply: plan === null ? "" : plan.reply,
        problems: chatProblems(item.expect, plan),
        latencyMs: performance.now() - started,
        tokens: response.usage?.totalTokens ?? 0,
      });
      process.stderr.write(`[${records.length}/${fixture.cases.length}] ${item.id} ${records.at(-1).problems.length === 0 ? "ok" : "NG"}\n`);
    }
    const markdown = formatChatEvalMarkdown(records, { model: endpoint.model, runAtIso: new Date().toISOString() });
    if (out) await writeFile(resolve(process.cwd(), out), markdown, "utf8");
    process.stdout.write(markdown);
    if (!chatVerdict(records).passed) process.exitCode = 1;
  } finally {
    await server.close();
  }
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  main().catch((error) => {
    process.stderr.write(`${error instanceof Error ? error.message : String(error)}\n`);
    process.exitCode = 1;
  });
}
