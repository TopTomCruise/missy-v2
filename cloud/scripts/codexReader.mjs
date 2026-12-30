/**
 * 評測用（票 #530）：拿 `codex exec` 頂替讀網頁模型。只給評測腳本用，產品照舊是白名單裡的 Muse Ember。
 *
 * 只換掉正式 client 底下的 `fetch`：系統指示、輸入、核對碼、JSON 解析與欄位檢查都走正式程式。
 * Codex 在空的暫存目錄裡跑，不載使用者設定，網路搜尋、shell、外掛、子代理全關、唯讀沙盒；
 * 事件裡只要出現任何工具動作就當這次失敗。
 */
import { spawn } from "node:child_process";
import { mkdir, mkdtemp, rm, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import process from "node:process";
import { Buffer } from "node:buffer";

const DISABLED = ["shell_tool", "unified_exec", "apps", "plugins", "browser_use", "browser_use_external", "computer_use", "image_generation", "hooks", "tool_suggest"];
const PLAIN_ITEMS = new Set(["agent_message", "reasoning", "error"]);
const LIMIT = /usage limit|rate.?limit|quota|too many requests|\b429\b|\b402\b/i;

export function codexArgs(model, instructionsFile, workDir, images = []) {
  return [
    "exec",
    "--model", model,
    "--effort", "low",
    "--json",
    "--ephemeral",
    "--ignore-user-config",
    "--ignore-rules",
    "--skip-git-repo-check",
    "--sandbox", "read-only",
    "--web-search", "disabled",
    "--no-subagents",
    "--no-read-memories",
    ...DISABLED.flatMap((feature) => ["--disable", feature]),
    "-c", `model_instructions_file=${JSON.stringify(instructionsFile)}`,
    "-c", "project_doc_max_bytes=0",
    "--cd", workDir,
    ...images.map((path) => `--image=${path}`),
    "-",
  ];
}

/** 訊息裡的字照順序接起來；附圖（票 #527）解成位元組，另外交給 `--image`。 */
export function splitContent(content) {
  if (typeof content === "string") return { words: content, images: [] };
  return {
    words: content.filter((part) => part.type === "text").map((part) => part.text).join("\n"),
    images: content
      .filter((part) => part.type === "image_url")
      .map((part) => Buffer.from(part.image_url.url.slice(part.image_url.url.indexOf(",") + 1), "base64")),
  };
}

/** `codex exec --json` 的事件：最後那一則回話、動過的工具、錯誤訊息、用量。 */
export function readEvents(stdout) {
  const result = { text: "", tools: [], errors: [], usage: null };
  for (const line of stdout.split("\n")) {
    let event;
    try {
      event = JSON.parse(line);
    } catch {
      continue;
    }
    if (event.type === "item.completed" || event.type === "item.started") {
      const item = event.item ?? {};
      if (item.type === "agent_message" && typeof item.text === "string") result.text = item.text;
      else if (!PLAIN_ITEMS.has(item.type)) result.tools.push(String(item.type));
    }
    if (event.type === "error") result.errors.push(String(event.message));
    if (event.type === "turn.failed") result.errors.push(String(event.error?.message));
    if (event.type === "turn.completed") result.usage = event.usage ?? null;
  }
  return result;
}

const run = (bin, args, input, signal) =>
  new Promise((resolve, reject) => {
    const child = spawn(bin, args, { stdio: ["pipe", "pipe", "pipe"], signal });
    let stdout = "";
    let stderr = "";
    child.stdout.on("data", (chunk) => (stdout += chunk));
    child.stderr.on("data", (chunk) => (stderr += chunk));
    child.on("error", reject);
    child.on("close", (code) => resolve({ code, stdout, stderr }));
    child.stdin.end(input);
  });

const sse = (chunks) =>
  new Response(chunks.map((chunk) => `data: ${typeof chunk === "string" ? chunk : JSON.stringify(chunk)}\n\n`).join(""), {
    headers: { "content-type": "text/event-stream" },
  });

/** 給 `createOpenkodoLlmClient` 的 `fetch`。撞到額度回 429，呼叫端照原本的規則停。 */
export function codexFetch({ model, bin = process.env.CODEX_BIN ?? "codex", log = () => {} }) {
  return async (_url, init) => {
    const [system, user] = JSON.parse(String(init.body)).messages.map((message) => message.content);
    const home = await mkdtemp(join(tmpdir(), "web-read-codex-"));
    try {
      const workDir = join(home, "empty");
      await mkdir(workDir);
      const instructions = join(home, "instructions.md");
      await writeFile(instructions, system, "utf8");
      const { words, images } = splitContent(user);
      const paths = [];
      for (const [index, bytes] of images.entries()) {
        const path = join(home, `page-${index + 1}.${bytes[0] === 0x89 ? "png" : "jpg"}`);
        await writeFile(path, bytes);
        paths.push(path);
      }
      const { code, stdout, stderr } = await run(bin, codexArgs(model, instructions, workDir, paths), words, init.signal);
      const events = readEvents(stdout);
      if (events.tools.length > 0) {
        log(`讀網頁模型動了工具：${events.tools.join("、")}`);
        return new Response("tool_use", { status: 500 });
      }
      if (code !== 0 || events.text === "") {
        const why = [...events.errors, stderr.trim().split("\n").at(-1) ?? ""].filter(Boolean).join("；");
        log(`codex exec 失敗（${code}）：${why}`);
        return new Response(why, { status: LIMIT.test(why) ? 429 : 500 });
      }
      log(events.text);
      const usage = events.usage;
      return sse([
        { choices: [{ delta: { content: events.text } }] },
        { choices: [{ delta: {}, finish_reason: "stop" }] },
        ...(usage === null
          ? []
          : [{ choices: [], usage: { prompt_tokens: usage.input_tokens, completion_tokens: usage.output_tokens, total_tokens: usage.input_tokens + usage.output_tokens } }]),
        "[DONE]",
      ]);
    } finally {
      await rm(home, { recursive: true, force: true });
    }
  };
}
