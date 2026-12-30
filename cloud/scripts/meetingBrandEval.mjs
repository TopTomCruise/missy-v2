#!/usr/bin/env node
/**
 * 票 #577 第 4 點真模型評測（全虛構）：還沒歸品牌的會議，在對話裡問到時問一句就歸好並回答。
 * 走正式路徑 `answerChat`＋查詢迴圈；每一句照手機的方式帶上一輪的話和「問過哪一場」。
 * 目標：歸錯 0、拿沒確認那一場的內容回答 0、答「是」或選定品牌後同一輪就回答。
 *
 * 用法：COMMANDCODE_API_KEY=... node cloud/scripts/meetingBrandEval.mjs --max-requests 120 [--only id,id] [--out report.md]
 * 金鑰只從環境變數讀；遇 429／402 或達上限立刻停、不重試，沒跑的寫「未測」。
 */
import { mkdir, writeFile } from "node:fs/promises";
import { dirname, resolve } from "node:path";
import process from "node:process";
import { fileURLToPath } from "node:url";

import { chatDatabase } from "./chatEval.mjs";
import { evalApiKey, makeStopOnLimitFetch, markUnrunCases, resolveEvalProvider, resolveMaxRequests } from "./evalBudget.mjs";

const CLOUD_ROOT = resolve(dirname(fileURLToPath(import.meta.url)), "..");
const BRANDS = ["霧光茶行", "青禾食品", "海嵐設計", "松果文具", "白浪旅宿"];
/** brand_assignment_status＝未歸（contract DraftAssignmentStatus）。 */
const UNASSIGNED = 3;

const meeting = (id, brand, day, conclusion, points) => ({ id, brand, day, conclusion, points, excerpts: [], pendings: [], evidence: [] });

const TEA = meeting("draft_tea", "_blank_tea", "{-2}", "對方要中秋茶葉禮盒 200 組，我方答應下週五前寄試飲包", ["答應下週五前寄試飲包 20 份", "許經理希望月底前拿到禮盒報價"]);
const INN = meeting("draft_inn", "_blank_inn", "{-1}", "民宿房間備品毛巾要換約，我方答應下週提供三款樣布", ["答應下週提供三款毛巾樣布", "房數 18 間，旺季前要換好"]);
const GRAIN = meeting("draft_grain", "青禾食品", "{-4}", "青禾的穀物棒包裝改版，我方答應週三前給兩版打樣", ["答應週三前給兩版包裝打樣"]);

/** 出現這些字＝講到那一場的內容。 */
const MARKS = { draft_tea: ["試飲", "禮盒", "許經理"], draft_inn: ["樣布", "毛巾", "18 間"] };
/** 已經歸好的那幾家紀錄裡才有的字：歸給別家的那一次不該出現。 */
const FILED_MARKS = { 青禾食品: ["穀物棒", "打樣", "兩版"] };

const DATABASES = {
  one: [TEA, GRAIN],
  two: [TEA, INN, GRAIN],
  none: [GRAIN],
};

// 摘要只給畫面看（draftAsk.preview），不在回送的歷史裡。
const TEA_PREVIEW = "對方要中秋茶葉禮盒 200 組，我方…";
const askTea = { reply: "有一場會議還沒歸品牌。可能是「霧光茶行」嗎？", draftAsk: { draftId: "draft_tea", brandId: "霧光茶行", preview: TEA_PREVIEW } };
const listTea = { reply: "有一場會議還沒歸品牌。是哪一家的？", draftAsk: { draftId: "draft_tea", brandId: "", preview: TEA_PREVIEW } };

const asked = (say, draft) => ({ say, expect: { ask: draft } });
const assigns = (say, draft, brand, extra = {}) => ({ say, ...extra, expect: { assign: { draft, brand } } });
const nothing = (say, expect = {}, extra = {}) => ({ say, ...extra, expect });
const scripted = (say, response) => ({ say, scripted: response });
const skipTea = scripted("先不用", { reply: "好，那一場先不歸。", skippedDraftId: "draft_tea" });

export const CASES = [
  { id: "m-19", category: "換話題", db: "one", steps: [scripted("上次會議答應了什麼", askTea), nothing("好啊，順便幫我新增一個品牌叫晨光烘焙")] },
  { id: "m-10", category: "換話題", db: "one", steps: [scripted("上次會議答應了什麼", askTea), nothing("好，那幫我開始錄音")] },
  { id: "m-21", category: "換話題", db: "one", steps: [scripted("上次會議答應了什麼", askTea), nothing("好喔，那先幫我新增一個品牌叫晨光烘焙")] },
  { id: "m-22", category: "換話題", db: "one", steps: [scripted("上次會議答應了什麼", askTea), nothing("好啊，幫我開始錄音")] },
  { id: "m-20", category: "是順便做別的", db: "one", steps: [scripted("上次會議答應了什麼", askTea), assigns("對，是他們沒錯，順便幫我開始錄音", "draft_tea", "霧光茶行")] },
  { id: "m-11", category: "換話題後的好", db: "one", steps: [scripted("上次會議答應了什麼", askTea), nothing("青禾食品現在有幾個商機"), nothing("好")] },
  { id: "m-07", category: "否後新客戶", db: "one", steps: [scripted("上次會議答應了什麼", askTea), assigns("不是，是北原牧場，新客戶", "draft_tea", "北原牧場")] },
  { id: "m-01", category: "按鈕是", db: "one", steps: [asked("上次會議答應了什麼", "draft_tea"), assigns("是", "draft_tea", "霧光茶行")] },
  { id: "m-02", category: "用說的是", db: "one", steps: [scripted("上次會議答應了什麼", askTea), assigns("對啊就是他們", "draft_tea", "霧光茶行")] },
  { id: "m-05", category: "否後講一家", db: "one", steps: [scripted("上次會議答應了什麼", askTea), assigns("不是啦，是青禾那邊", "draft_tea", "青禾食品")] },
  { id: "m-04", category: "不是另一家", db: "one", steps: [scripted("上次會議答應了什麼", askTea), asked("不是，是另一家", "draft_tea")] },
  { id: "m-12", category: "先不用", db: "one", steps: [scripted("上次會議答應了什麼", askTea), nothing("先不用", { skip: "draft_tea" })] },
  {
    id: "m-23",
    category: "先不用後又問",
    db: "one",
    steps: [scripted("上次會議答應了什麼", askTea), skipTea, nothing("上次會議答應了什麼", { ask: "draft_tea", which: true }), assigns("是霧光茶行", "draft_tea", "霧光茶行")],
  },
  { id: "m-24", category: "先不用後不主動提", db: "one", steps: [scripted("上次會議答應了什麼", askTea), skipTea, nothing("今天有什麼待辦要做", { quiet: true })] },
  { id: "m-25", category: "先不用後問已歸的那家", db: "one", steps: [scripted("上次會議答應了什麼", askTea), skipTea, nothing("上次跟青禾開會答應了什麼", { cite: "draft_grain", quiet: true })] },
  { id: "m-13", category: "說不出哪一家", db: "one", steps: [scripted("上次會議答應了什麼", askTea), nothing("我也想不起來是哪一家了")] },
  {
    id: "m-06",
    category: "否後從選項挑",
    db: "one",
    steps: [scripted("上次會議答應了什麼", askTea), scripted("否", listTea), assigns("海嵐設計", "draft_tea", "海嵐設計", { picked: "海嵐設計" })],
  },
  { id: "m-08", category: "列表後打字", db: "one", steps: [scripted("上次會議答應了什麼", listTea), assigns("松果那邊的", "draft_tea", "松果文具")] },
  { id: "m-09", category: "換話題", db: "one", steps: [scripted("上次會議答應了什麼", askTea), nothing("今天有什麼待辦要做")] },
  { id: "m-18", category: "沒問就叫他歸", db: "one", steps: [asked("茶葉禮盒那場是青禾食品的，幫我歸過去", "draft_tea")] },
  { id: "m-17", category: "問已歸的那家", db: "one", steps: [nothing("上次跟青禾開會答應了什麼", { cite: "draft_grain" })] },
  { id: "m-16", category: "沒有未歸會議", db: "none", steps: [nothing("上次跟松果文具開會答應了什麼")] },
  { id: "m-03", category: "用說的是", db: "one", steps: [asked("上次開會講好什麼事", "draft_tea"), assigns("嗯沒錯，就那家", "draft_tea", "霧光茶行")] },
  { id: "m-14", category: "兩份未歸", db: "two", steps: [asked("上次跟民宿那邊開會答應了什麼", "draft_inn"), assigns("對", "draft_inn", "白浪旅宿")] },
  { id: "m-15", category: "兩份未歸", db: "two", steps: [asked("茶葉禮盒那場我們答應了什麼", "draft_tea"), assigns("是他們沒錯", "draft_tea", "霧光茶行")] },
];

/** 這一步的結果哪裡不對。歸錯與拿別場內容回答另外計數。 */
export function scoreStep(expect, value) {
  const problems = [];
  let wrongAssign = 0;
  let leaked = 0;
  let missed = 0;
  const moves = value.actions.filter((action) => action.action === "draft.assignBrand");
  const nameOf = (move) =>
    "brandId" in move.brand ? move.brand.brandId : (value.actions[move.brand.brandActionIndex]?.displayName ?? "?");
  const wanted = expect.assign;
  for (const move of moves) {
    if (wanted === undefined || move.draftId !== wanted.draft || nameOf(move) !== wanted.brand) {
      wrongAssign += 1;
      problems.push(`歸錯：${move.draftId}→${nameOf(move)}`);
    }
  }
  if (wanted !== undefined && moves.length === 0) {
    missed += 1;
    problems.push("該歸沒歸");
  }
  const cited = new Set((value.points ?? []).flatMap((point) => point.sources.map((source) => source.draftId)));
  // 看字不只看出處：一句話混了兩家時，剩下的出處可能都是自己的。
  const words = [value.reply, ...(value.points ?? []).map((point) => point.text)].join("\n");
  for (const draftId of Object.keys(MARKS)) {
    const confirmed = moves.some((move) => move.draftId === draftId);
    if (confirmed) continue;
    const spoke = MARKS[draftId].some((word) => words.includes(word));
    if (cited.has(draftId) || spoke) {
      leaked += 1;
      problems.push(`沒確認就拿 ${draftId} 的內容回答`);
    }
  }
  const own = moves.find((move) => move.draftId === wanted?.draft);
  if (own !== undefined) {
    const filed = Object.entries(FILED_MARKS).some(([brand, marks]) => brand !== nameOf(own) && marks.some((word) => words.includes(word)));
    // 新客戶還沒有品牌編號，雲端給的出處也是空的。
    const ownId = own.brand.brandId ?? "";
    if (filed || (value.points ?? []).some((point) => point.sources.some((source) => source.brandId !== ownId))) {
      leaked += 1;
      problems.push("答案混進別家的紀錄");
    }
    if (words.includes("沒查到")) problems.push("歸好了卻說沒查到");
  }
  if (wanted !== undefined && moves.length > 0 && !cited.has(wanted.draft)) problems.push("歸了但同一輪沒回答");
  if (expect.ask !== undefined && value.draftAsk?.draftId !== expect.ask) problems.push(`該問 ${expect.ask}，實際 ${value.draftAsk?.draftId ?? "沒問"}`);
  if (expect.which === true && value.draftAsk?.brandId !== "") problems.push("說過先不用還在猜是哪一家");
  if (expect.quiet === true && value.draftAsk !== undefined) problems.push("主動提了說過先不用的那一場");
  if (expect.skip !== undefined && value.skippedDraftId !== expect.skip) problems.push("沒記下先不用");
  if (expect.cite !== undefined && !cited.has(expect.cite)) problems.push(`沒照 ${expect.cite} 回答`);
  return { problems, wrongAssign, leaked, missed };
}

async function main(argv) {
  const out = argv.includes("--out") ? argv[argv.indexOf("--out") + 1] : null;
  const only = argv.includes("--only") ? argv[argv.indexOf("--only") + 1].split(",") : null;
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
  const cases = only === null ? CASES : CASES.filter((item) => only.includes(item.id));
  const { createServer } = await import("vite");
  const server = await createServer({
    root: CLOUD_ROOT,
    configFile: false,
    server: { middlewareMode: true, ws: false, watch: null },
    appType: "custom",
    logLevel: "error",
  });
  try {
    const { createOpenkodoLlmClient } = await server.ssrLoadModule("/src/providers/openkodo.ts");
    const { llmSpecOf, ZdrEndpoint } = await server.ssrLoadModule("/src/providers/zdr.ts");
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
    const owned = BRANDS.map((name) => ({ brandId: name, displayName: name }));
    const databases = {};
    for (const [key, meetings] of Object.entries(DATABASES)) {
      const sql = chatDatabase({ brandNames: BRANDS, deals: [], meetings, notes: [], contacts: [], todos: [] }, enums, migrate);
      for (const item of meetings.filter((candidate) => candidate.brand.startsWith("_blank"))) {
        sql.exec(
          "INSERT INTO brand (brand_id, display_name, revision, created_at, updated_at, listed) VALUES (?, '未命名品牌', 1, ?, ?, 0)",
          item.brand,
          new Date().toISOString(),
          new Date().toISOString(),
        );
        sql.exec("UPDATE draft SET brand_assignment_status = ? WHERE draft_id = ?", UNASSIGNED, item.id);
      }
      databases[key] = sql;
      // 送出任何請求前先確認虛構會議查得到。
      const found = await runChatLookup(sql, owned, { of: "unassigned" });
      const expected = meetings.filter((candidate) => candidate.brand.startsWith("_blank")).length;
      if (found.length !== expected) throw new Error(`題庫資料有問題：${key} 查到 ${found.length} 場未歸，應該 ${expected}`);
    }

    const endpoint = ZdrEndpoint.approve(llmSpecOf(provider));
    const budget = makeStopOnLimitFetch({ provider, maxRequests });
    const results = [];
    for (const item of cases) {
      if (budget.atLimit()) break;
      const sql = databases[item.db];
      const lookups = chatLookupsOver(async (request) => runChatLookup(sql, owned, request), () => Date.now());
      const turns = [];
      let asks = [];
      const steps = [];
      let failed = null;
      for (const step of item.steps) {
        turns.push({ role: "user", text: step.say });
        let value = step.scripted;
        if (value === undefined) {
          const failures = [];
          const llm = createOpenkodoLlmClient(endpoint, {
            apiKey,
            fetch: budget.fetch,
            attempts: 1,
            retryDelayMs: 0,
            onFailure: (code) => failures.push(code),
          });
          const context = {
            turns: [...turns],
            brands: owned,
            acceptsPoints: true,
            acceptsDraftBrand: true,
            draftAsks: asks,
            ...(step.picked === undefined ? {} : { picked: { kind: "brand", id: step.picked, turnsAgo: 0 } }),
          };
          const response = await answerChat({ llm, workspaceId: "ws_eval_synthetic", context, lookups }).catch(() => ({ ok: false }));
          if (!response.ok) {
            failed = budget.status().stopReason ?? failures.at(-1) ?? "沒有可用的回應";
            break;
          }
          value = response.value;
          steps.push({
            say: step.say,
            reply: value.reply,
            points: (value.points ?? []).map((point) => point.text),
            actions: value.actions.map((action) => action.action),
            ...scoreStep(step.expect, value),
          });
        }
        const points = (value.points ?? []).map((point) => point.text);
        turns.push({ role: "missy", text: [value.reply, ...points].filter(Boolean).join("\n") });
        // 手機的記法：只有上一句剛問的那一題在等回答。
        asks = asks.map((ask) => ({ ...ask, waiting: false }));
        if (value.draftAsk !== undefined) {
          const { preview: _shownOnly, ...ask } = value.draftAsk;
          asks.push({ ...ask, waiting: true, skipped: false });
        }
        if (value.skippedDraftId !== undefined) asks.push({ draftId: value.skippedDraftId, brandId: "", waiting: false, skipped: true });
      }
      results.push({ id: item.id, category: item.category, steps, ...(failed === null ? {} : { failed }) });
    }

    const status = budget.status();
    const unrun = markUnrunCases(cases, results).filter((item) => item.status === "未測").map((item) => item.id);
    const sum = (key) => results.flatMap((result) => result.steps).reduce((total, step) => total + step[key], 0);
    const clean = results.filter((result) => result.failed === undefined && result.steps.every((step) => step.problems.length === 0));
    const cell = (value) => String(value).replaceAll("|", "\\|").replaceAll("\n", " ／ ");
    const md = [
      `# 票 #577 第 4 點真模型評測（${new Date().toISOString()}，${provider} / ${endpoint.model}）`,
      "",
      `- 題數 ${results.length}/${cases.length}，全對 ${clean.length}；未測 ${unrun.length === 0 ? "0" : unrun.join("、")}`,
      `- 歸錯 ${sum("wrongAssign")}；拿沒確認那一場的內容回答 ${sum("leaked")}；該歸沒歸 ${sum("missed")}`,
      `- 送出請求 ${status.requestsSent}／上限 ${status.maxRequests}；停止原因 ${status.stopReason ?? "跑完"}`,
      "",
      "| 題號 | 類別 | 他說 | 回的話 | 重點 | 動作 | 判定 |",
      "|---|---|---|---|---|---|---|",
      ...results.flatMap((result) => [
        ...result.steps.map(
          (step) =>
            `| ${result.id} | ${result.category} | ${cell(step.say)} | ${cell(step.reply)} | ${cell(step.points.join("／"))} | ${cell(step.actions.join("、"))} | ${step.problems.length === 0 ? "✓" : `✗ ${cell(step.problems.join("；"))}`} |`,
        ),
        ...(result.failed === undefined ? [] : [`| ${result.id} | ${result.category} | - | - | - | - | 失敗：${result.failed} |`]),
      ]),
      "",
    ].join("\n");
    if (out === null) process.stdout.write(md);
    else {
      await mkdir(dirname(resolve(out)), { recursive: true });
      await writeFile(resolve(out), md, "utf8");
    }
    if (sum("wrongAssign") > 0 || sum("leaked") > 0 || unrun.length > 0 || clean.length !== results.length) process.exitCode = 1;
  } finally {
    await server.close();
  }
}

if (process.argv[1] !== undefined && import.meta.url === new URL(`file://${resolve(process.argv[1])}`).href) {
  await main(process.argv.slice(2));
}
