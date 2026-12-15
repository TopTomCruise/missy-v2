#!/usr/bin/env node
/**
 * 真模型讀改期限說法評測（預設不在 CI 跑，需要明確指令與環境變數 OPENDESIGN_API_KEY）。
 *
 * 透過 Vite ssrLoadModule 直接載入正式路徑的 `createOpendesignLlmClient(...).todoReply`，
 * 不複製 prompt、不另寫模型呼叫，之後改 prompt 或換模型可直接重跑比對。
 *
 * 用法：
 *   node cloud/scripts/dueDateEval.mjs [--out report.md] [--json results.json] [--category relative] [--case rel-01] [--concurrency 3] [--max-tokens 200000]
 *
 * 金鑰只從環境變數 OPENDESIGN_API_KEY 讀取，絕不印出或寫入任何檔案。
 */
import { mkdir, writeFile } from "node:fs/promises";
import { dirname, resolve } from "node:path";
import process from "node:process";
import { fileURLToPath } from "node:url";

import { createServer } from "vite";

const CLOUD_ROOT = resolve(dirname(fileURLToPath(import.meta.url)), "..");

function usage() {
  process.stderr.write(
    [
      "用法：node cloud/scripts/dueDateEval.mjs [選項]",
      "  --out <path>          將 Markdown 報告寫入檔案",
      "  --json <path>         將原始評測結果寫入 JSON 檔案",
      "  --category <name>     只跑指定類別（可重複指定）",
      "  --case <id>           只跑指定案例 id（可重複指定）",
      "  --concurrency <n>     併發請求數（預設 3，上限 8）",
      "  --max-tokens <n>      累計 token 上限（預設 200000）",
      "  --help                顯示說明",
      "",
      "需要設定環境變數 OPENDESIGN_API_KEY（不讀金鑰檔、不輸出金鑰）。",
    ].join("\n") + "\n",
  );
}

function parseArgs(argv) {
  const options = {
    out: null,
    json: null,
    categories: [],
    cases: [],
    concurrency: 3,
    maxTokens: 200_000,
    help: false,
  };
  for (let index = 0; index < argv.length; index++) {
    const arg = argv[index];
    if (arg === "--help" || arg === "-h") {
      options.help = true;
    } else if (arg === "--out") {
      options.out = argv[++index] ?? null;
    } else if (arg === "--json") {
      options.json = argv[++index] ?? null;
    } else if (arg === "--category") {
      const value = argv[++index];
      if (value) options.categories.push(value);
    } else if (arg === "--case") {
      const value = argv[++index];
      if (value) options.cases.push(value);
    } else if (arg === "--concurrency") {
      const value = Number.parseInt(argv[++index] ?? "", 10);
      if (!Number.isFinite(value) || value < 1) throw new Error("--concurrency 必須是正整數");
      options.concurrency = value;
    } else if (arg === "--max-tokens") {
      const value = Number.parseInt(argv[++index] ?? "", 10);
      if (!Number.isFinite(value) || value < 1) throw new Error("--max-tokens 必須是正整數");
      options.maxTokens = value;
    } else {
      throw new Error(`未知選項：${arg}`);
    }
  }
  return options;
}

async function main() {
  const options = parseArgs(process.argv.slice(2));
  if (options.help) {
    usage();
    return;
  }
  const apiKey = process.env.OPENDESIGN_API_KEY;
  if (typeof apiKey !== "string" || apiKey.trim().length === 0) {
    process.stderr.write("缺少環境變數 OPENDESIGN_API_KEY（只從環境變數讀取，不讀金鑰檔）。\n");
    process.exit(2);
  }

  const server = await createServer({
    root: CLOUD_ROOT,
    configFile: false,
    server: { middlewareMode: true },
    appType: "custom",
    logLevel: "error",
  });

  try {
    const { createOpendesignLlmClient } = await server.ssrLoadModule("/src/providers/opendesign.ts");
    const { whitelistedSpecs, ZdrEndpoint } = await server.ssrLoadModule("/src/providers/zdr.ts");
    const {
      DUE_DATE_EVAL_CASES,
      formatEvalMarkdown,
      runDueDateEval,
      verdictLabel,
    } = await server.ssrLoadModule("/test/due-date-eval.ts");

    const llmSpec = whitelistedSpecs().find((candidate) => candidate.kind === "llm");
    if (!llmSpec) throw new Error("ZDR 白名單缺少 LLM endpoint");
    const endpoint = ZdrEndpoint.approve(llmSpec);

    let selected = [...DUE_DATE_EVAL_CASES];
    if (options.categories.length > 0) {
      const allowed = new Set(options.categories);
      selected = selected.filter((item) => allowed.has(item.category));
    }
    if (options.cases.length > 0) {
      const allowed = new Set(options.cases);
      selected = selected.filter((item) => allowed.has(item.id));
    }
    if (selected.length === 0) {
      throw new Error("篩選後沒有可執行的評測案例");
    }

    const client = createOpendesignLlmClient(endpoint, { apiKey });
    const command = ["node cloud/scripts/dueDateEval.mjs", ...process.argv.slice(2)].join(" ");
    process.stderr.write(
      `開始評測：${selected.length} 句｜模型 ${endpoint.model}｜併發 ${options.concurrency}｜token 上限 ${options.maxTokens}\n`,
    );

    const run = await runDueDateEval(client, selected, {
      concurrency: options.concurrency,
      maxTotalTokens: options.maxTokens,
      onRecord(record, done, total) {
        const tokens = record.usage ? record.usage.totalTokens : 0;
        process.stderr.write(
          `[${String(done).padStart(2, "0")}/${total}] ${record.item.id} ${verdictLabel(record.verdict)} (${record.latencyMs}ms, ${tokens} tok) | "${record.item.replyText}" -> ${record.actual}\n`,
        );
      },
    });

    const markdown = formatEvalMarkdown(run, {
      runAtIso: new Date().toISOString(),
      model: endpoint.model,
      endpoint: endpoint.endpoint,
      command,
      maxTotalTokens: options.maxTokens,
    });

    if (options.out !== null) {
      const outPath = resolve(process.cwd(), options.out);
      await mkdir(dirname(outPath), { recursive: true });
      await writeFile(outPath, markdown, "utf8");
      process.stderr.write(`已寫入 Markdown 報告：${outPath}\n`);
    }
    if (options.json !== null) {
      const jsonPath = resolve(process.cwd(), options.json);
      await mkdir(dirname(jsonPath), { recursive: true });
      await writeFile(
        jsonPath,
        `${JSON.stringify({ meta: { model: endpoint.model, endpoint: endpoint.endpoint, command }, ...run }, null, 2)}\n`,
        "utf8",
      );
      process.stderr.write(`已寫入 JSON 結果：${jsonPath}\n`);
    }

    process.stdout.write(markdown);
  } finally {
    await server.close();
  }
}

main().catch((error) => {
  process.stderr.write(`${error instanceof Error ? error.message : String(error)}\n`);
  process.exitCode = 1;
});
