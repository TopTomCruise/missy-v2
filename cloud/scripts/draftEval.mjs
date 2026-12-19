#!/usr/bin/env node
/**
 * 會後草稿評測：吃一份「逐字稿行＋會議時間」JSON，跑一次真的 opendesign，
 * 印出耗時、用量、各區塊數量與被丟掉的原因。
 *
 * 這個檔案刻意直接 import 正式路徑的 `draftProtocol.ts`：prompt、行號查表、
 * 逐項解析與 production 是同一份程式，不在評測腳本裡另外複製。
 *
 * 用法：
 *   OPENDESIGN_API_KEY=... node cloud/scripts/draftEval.mjs meeting.json [--show] [--source phone_call]
 *
 * 金鑰只從環境變數讀，不寫入任何輸出。worker 不應執行這支腳本，也不應讀取金鑰。
 */
import { readFile } from "node:fs/promises";
import process from "node:process";

import {
  buildDraftUserMessage,
  draftSystemPrompt,
  compileDraftLines,
  estimateDraftTokens,
  materializeDraftPlanWithDiagnostics,
} from "../src/draftProtocol.ts";
import { whitelistedSpecs } from "../src/providers/zdr.ts";

const IDLE_TIMEOUT_MS = 30_000;
const TOTAL_TIMEOUT_MS = 240_000;
const ATTEMPTS = 2;

const SOURCE_KINDS = ["unspecified", "meeting", "phone_call", "line_call", "imported_audio"];

function usage() {
  process.stderr.write("用法：node cloud/scripts/draftEval.mjs <meeting.json> [--show] [--source <kind>]\n");
}

function asObject(value) {
  return typeof value === "object" && value !== null && !Array.isArray(value) ? value : null;
}

function asNumber(value) {
  const number = typeof value === "string" ? Number(value) : value;
  return typeof number === "number" && Number.isFinite(number) ? number : null;
}

function readTranscript(document) {
  const root = asObject(document);
  if (root === null) throw new Error("輸入必須是 JSON 物件");
  const rawLines = root["transcript"];
  if (!Array.isArray(rawLines)) throw new Error("缺少 transcript 陣列");
  const lines = rawLines.map((raw, index) => {
    const line = asObject(raw);
    if (line === null) throw new Error(`transcript[${index}] 不是物件`);
    const startMs = asNumber(line["start_ms"] ?? line["startMs"]);
    const endMs = asNumber(line["end_ms"] ?? line["endMs"]);
    const text = typeof line["text"] === "string" ? line["text"] : "";
    if (startMs === null || endMs === null) throw new Error(`transcript[${index}] 缺少時間碼`);
    return {
      speakerLabel: typeof line["speaker_label"] === "string" ? line["speaker_label"] : (line["speakerLabel"] ?? ""),
      startMs,
      endMs,
      text,
    };
  });
  const startedAtRaw = root["started_at"] ?? root["startedAt"];
  const startedAt = typeof startedAtRaw === "string" ? new Date(startedAtRaw) : null;
  if (startedAt === null || !Number.isFinite(startedAt.getTime())) throw new Error("缺少合法的 started_at");
  const timezone = typeof root["timezone"] === "string" && root["timezone"].length > 0 ? root["timezone"] : "Asia/Taipei";
  return { lines: compileDraftLines(lines), startedAt, timezone };
}

function usageOf(value) {
  const usage = asObject(value);
  if (usage === null) return null;
  const prompt = asNumber(usage["prompt_tokens"]) ?? 0;
  const completion = asNumber(usage["completion_tokens"]) ?? 0;
  const total = asNumber(usage["total_tokens"]) ?? prompt + completion;
  return { prompt_tokens: prompt, completion_tokens: completion, total_tokens: total };
}

/** 一次串流；和 production 相同的事件格式與雙逾時，但評測只需要內容與用量。 */
async function streamOnce(endpoint, apiKey, system, user) {
  const controller = new AbortController();
  let idleTimer;
  let totalTimer;
  const armIdle = () => {
    if (idleTimer !== undefined) clearTimeout(idleTimer);
    idleTimer = setTimeout(() => controller.abort(), IDLE_TIMEOUT_MS);
  };
  armIdle();
  totalTimer = setTimeout(() => controller.abort(), TOTAL_TIMEOUT_MS);
  try {
    const response = await fetch(`${endpoint.replace(/\/$/, "")}/chat/completions`, {
      method: "POST",
      headers: { authorization: `Bearer ${apiKey}`, "content-type": "application/json" },
      body: JSON.stringify({
        model: "deepseek-v4.1-flash",
        messages: [
          { role: "system", content: system },
          { role: "user", content: user },
        ],
        response_format: { type: "json_object" },
        temperature: 0,
        reasoning_effort: "high",
        stream: true,
        stream_options: { include_usage: true },
      }),
      redirect: "manual",
      signal: controller.signal,
    });
    if (response.status === 400 || response.status === 422) {
      await response.body?.cancel();
      return { ok: false, failure: "input_rejected", status: response.status };
    }
    if (!response.ok || response.body === null) {
      await response.body?.cancel();
      return { ok: false, failure: "upstream", status: response.status };
    }
    const reader = response.body.getReader();
    const decoder = new TextDecoder();
    let buffer = "";
    let content = "";
    let usage = null;
    let done = false;
    const consume = (event) => {
      const payload = event
        .split("\n")
        .filter((line) => line.startsWith("data:"))
        .map((line) => line.slice(5).replace(/^ /, ""))
        .join("\n")
        .trim();
      if (payload.length === 0) return;
      if (payload === "[DONE]") {
        done = true;
        return;
      }
      const chunk = asObject(JSON.parse(payload));
      if (chunk === null) throw new Error("串流事件不是物件");
      usage = usageOf(chunk["usage"]) ?? usage;
      const choices = Array.isArray(chunk["choices"]) ? chunk["choices"] : [];
      const first = asObject(choices[0]);
      const delta = first === null ? null : asObject(first["delta"]);
      const message = first === null ? null : asObject(first["message"]);
      const text = delta?.["content"] ?? message?.["content"];
      if (typeof text === "string") content += text;
    };
    const feed = (text) => {
      buffer += text.replace(/\r\n/g, "\n");
      let boundary = buffer.indexOf("\n\n");
      while (boundary >= 0) {
        const event = buffer.slice(0, boundary);
        buffer = buffer.slice(boundary + 2);
        consume(event);
        if (done) return;
        boundary = buffer.indexOf("\n\n");
      }
    };
    while (!done) {
      const chunk = await reader.read();
      if (chunk.done) break;
      armIdle();
      feed(decoder.decode(chunk.value, { stream: true }));
    }
    if (!done) {
      feed(decoder.decode());
      if (buffer.trim().length > 0) consume(buffer);
    }
    await reader.cancel();
    return content.trim().length === 0 ? { ok: false, failure: "empty" } : { ok: true, content, usage };
  } catch (error) {
    return { ok: false, failure: controller.signal.aborted ? "timeout" : "network", detail: String(error) };
  } finally {
    if (idleTimer !== undefined) clearTimeout(idleTimer);
    if (totalTimer !== undefined) clearTimeout(totalTimer);
  }
}

async function main() {
  const args = process.argv.slice(2);
  const file = args.find((arg, index) => !arg.startsWith("--") && args[index - 1] !== "--source");
  const show = args.includes("--show");
  const sourceIndex = args.indexOf("--source");
  const source = sourceIndex < 0 ? "unspecified" : args[sourceIndex + 1];
  if (file === undefined || !SOURCE_KINDS.includes(source)) {
    usage();
    process.exit(2);
  }
  const apiKey = process.env.OPENDESIGN_API_KEY;
  if (typeof apiKey !== "string" || apiKey.length === 0) {
    process.stderr.write("缺少 OPENDESIGN_API_KEY（只從環境變數讀）\n");
    process.exit(2);
  }
  const spec = whitelistedSpecs().find((candidate) => candidate.kind === "llm");
  if (spec === undefined) throw new Error("白名單缺少 LLM endpoint");

  const document = JSON.parse(await readFile(file, "utf8"));
  const { lines, startedAt, timezone } = readTranscript(document);
  const meeting = { startedAt, timezone };
  const user = buildDraftUserMessage(lines, meeting, [], [], source);
  const started = performance.now();
  let last = null;
  for (let attempt = 1; attempt <= ATTEMPTS; attempt++) {
    last = await streamOnce(spec.endpoint, apiKey, draftSystemPrompt(source), user);
    if (!last.ok && last.failure === "input_rejected") break;
    if (last.ok) break;
  }
  const elapsedMs = Math.round(performance.now() - started);
  if (last === null || !last.ok) {
    process.stdout.write(
      `${JSON.stringify({
        ok: false,
        elapsed_ms: elapsedMs,
        failure: last === null ? "unknown" : last.failure,
        source,
        prompt_chars: user.length,
        reserved_tokens: estimateDraftTokens(lines, meeting, [], [], source),
      })}\n`,
    );
    process.exitCode = 1;
    return;
  }
  let parsed;
  try {
    parsed = JSON.parse(last.content);
  } catch {
    process.stdout.write(`${JSON.stringify({ ok: false, elapsed_ms: elapsedMs, failure: "invalid_json" })}\n`);
    process.exitCode = 1;
    return;
  }
  const result = materializeDraftPlanWithDiagnostics(parsed, lines, timezone);
  if (result.plan === null) {
    process.stdout.write(
      `${JSON.stringify({
        ok: false,
        elapsed_ms: elapsedMs,
        failure: "no_usable_content",
        dropped: result.dropped,
        usage: last.usage,
      })}\n`,
    );
    process.exitCode = 1;
    return;
  }
  const plan = result.plan;
  const output = {
    ok: true,
    elapsed_ms: elapsedMs,
    usage: last.usage,
    source,
    prompt_chars: user.length,
    reserved_tokens: estimateDraftTokens(lines, meeting, [], [], source),
    counts: {
      points: plan.summary.points.length,
      todos: plan.todos.length,
      letters: plan.letters.length,
      pending: plan.pending.length,
      evidence: plan.evidence.length,
    },
    dropped: result.dropped,
    ...(show ? { plan } : {}),
  };
  process.stdout.write(`${JSON.stringify(output, null, 2)}\n`);
}

main().catch((error) => {
  process.stderr.write(`${error instanceof Error ? error.message : String(error)}\n`);
  process.exitCode = 1;
});
