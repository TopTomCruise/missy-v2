#!/usr/bin/env node
/**
 * 票 #511 基準：用全虛構資料跑真 OpenKodo 模型，量每次模型呼叫的第一個字、總時間與用量，
 * 以及聊天（answerChat）的牆上時間、會後草稿（client.draft）的牆上時間。
 * 限制：直接呼叫 answerChat，不含路由授權、額度結算與手機渲染；會議只量模型呼叫，不含真 STT／佇列／DB 寫入。
 * 金鑰只從環境變數 OPENKODO_API_KEY 讀，不印出、不寫檔。
 * 每次回應檢查 x-openkodo-credits-remaining-micros；用掉超過四分之一或遇到 429 就停，不重試。
 */
import { DatabaseSync } from "node:sqlite";
import { dirname, resolve } from "node:path";
import process from "node:process";
import { fileURLToPath } from "node:url";
import { createServer } from "vite";

const CLOUD_ROOT = resolve(dirname(fileURLToPath(import.meta.url)), "..");
const MEETING_COUNTS = { short: 8, medium: 42, long: 130 };
const MEETING_REPEATS = 3;
const CHAT_PROMPTS = [
  "你好，先跟我說你今天可以幫我做什麼。",
  "幫我新增一個品牌叫「星嵐文具」。",
  "我剛剛說的那個品牌叫什麼名字？",
  "幫我記一件待辦：下週三寄出報價單。",
  "今天有什麼待辦？",
  "幫我把「星嵐文具」的商機名稱改成「秋季補貨」。",
  "用一句話說明你剛剛做了什麼。",
  "幫我開始錄音。",
  "我現在有哪些品牌？",
  "謝謝，先這樣。",
];
const MEETING_SENTENCES = [
  "王業務：陳經理您好，今天想先確認星嵐文具門市會員系統的導入範圍。",
  "陳經理：我們目前有六家門市，第一階段先從三家和總部一起試用。",
  "王業務：了解，那會員點數和既有紙本集點卡要同時並行嗎？",
  "陳經理：前兩個月先並行，等門市同仁熟悉之後再停用紙本。",
  "王業務：匯入會員資料需要總部提供欄位對照表，預計下週三可以拿到嗎？",
  "陳經理：可以，我請資訊同仁下週三前寄給你，不過電話欄位可能不完整。",
  "王業務：沒問題，欄位不完整我們先標記，不會直接覆蓋既有資料。",
  "陳經理：另外總部希望先看到試用三店的每週使用報表。",
  "王業務：報表我們可以固定在每週一早上寄給您，內容包含新增會員數與點數兌換次數。",
  "陳經理：預算方面要等營運會議通過，目前只能先做概念驗證。",
  "王業務：了解，那我們先把概念驗證的範圍寫成一份兩頁說明，方便您帶去會議。",
  "陳經理：好，麻煩你下週五前給我，我們再約時間對一次。",
];

function meetingLines(kind) {
  const count = MEETING_COUNTS[kind];
  return Array.from({ length: count }, (_, index) => ({
    lineNo: index + 1,
    startMs: index * 20_000,
    endMs: (index + 1) * 20_000,
    speaker: index % 2 === 0 ? "王業務" : "陳經理",
    text: MEETING_SENTENCES[index % MEETING_SENTENCES.length],
  }));
}

function median(values) {
  const numbers = values.filter((value) => typeof value === "number" && Number.isFinite(value)).sort((a, b) => a - b);
  if (numbers.length === 0) return null;
  const mid = Math.floor(numbers.length / 2);
  return numbers.length % 2 === 0 ? (numbers[mid - 1] + numbers[mid]) / 2 : numbers[mid];
}

function maxOf(values) {
  const numbers = values.filter((value) => typeof value === "number" && Number.isFinite(value));
  return numbers.length === 0 ? null : Math.max(...numbers);
}

function sumOrNull(values) {
  if (values.length === 0 || values.some((value) => typeof value !== "number")) return null;
  return values.reduce((sum, value) => sum + value, 0);
}

async function main() {
  const apiKey = process.env.OPENKODO_API_KEY;
  if (typeof apiKey !== "string" || apiKey.trim().length === 0) {
    process.stderr.write("缺少環境變數 OPENKODO_API_KEY（只從環境變數讀）\n");
    process.exit(2);
  }
  const realFetch = globalThis.fetch;
  let baselineCredits = null;
  let lastCredits = null;
  let stopReason = null;
  const creditHistory = [];
  const noteCredits = (value) => {
    if (!Number.isFinite(value)) return;
    lastCredits = value;
    creditHistory.push(value);
    if (baselineCredits === null) baselineCredits = value;
    else if (baselineCredits - value >= baselineCredits / 4) stopReason = "credits used 25% of baseline";
  };
  const fetchWrapper = async (input, init) => {
    if (stopReason !== null) return new Response(null, { status: 401 });
    const response = await realFetch(input, init);
    const header = response.headers.get("x-openkodo-credits-remaining-micros");
    if (header !== null) noteCredits(Number(header));
    if (response.status === 429) {
      stopReason = "429 received";
      await response.body?.cancel().catch(() => undefined);
      return new Response(null, { status: 401 });
    }
    return response;
  };

  const server = await createServer({
    root: CLOUD_ROOT,
    configFile: false,
    server: { middlewareMode: true, ws: false, watch: null },
    appType: "custom",
    logLevel: "error",
  });
  const events = [];
  const originalLog = console.log;
  console.log = (...args) => {
    for (const arg of args) {
      if (typeof arg !== "string") continue;
      try {
        events.push(JSON.parse(arg));
      } catch {
        // 不是結構化日誌就略過。
      }
    }
  };
  try {
    const { createOpenkodoLlmClient } = await server.ssrLoadModule("/src/providers/openkodo.ts");
    const { whitelistedSpecs, ZdrEndpoint } = await server.ssrLoadModule("/src/providers/zdr.ts");
    const { answerChat } = await server.ssrLoadModule("/src/chatLoop.ts");
    const { chatLookupsOver, runChatLookup } = await server.ssrLoadModule("/src/chatDirectory.ts");
    const { migrate } = await server.ssrLoadModule("/src/migrations.ts");
    const { Ephemeral } = await server.ssrLoadModule("/src/ephemeral.ts");
    const endpoint = ZdrEndpoint.approve(whitelistedSpecs().find((candidate) => candidate.kind === "llm"));
    const probeCredits = async () => {
      if (stopReason !== null) return;
      const response = await realFetch(`${endpoint.endpoint.replace(/\/$/, "")}/chat/completions`, {
        method: "POST",
        headers: { authorization: `Bearer ${apiKey}`, "content-type": "application/json" },
        redirect: "manual",
        body: JSON.stringify({
          model: endpoint.model,
          messages: [{ role: "user", content: "只回 OK" }],
          max_tokens: 1,
          temperature: 0,
          reasoning_effort: "low",
          stream: false,
        }),
      });
      if (response.status === 429) stopReason = "429 received";
      const header = response.headers.get("x-openkodo-credits-remaining-micros");
      if (header !== null) noteCredits(Number(header));
      await response.body?.cancel().catch(() => undefined);
    };
    await probeCredits();
    const client = createOpenkodoLlmClient(endpoint, { apiKey, fetch: fetchWrapper });
    const db = new DatabaseSync(":memory:");
    const sql = {
      exec(query, ...params) {
        const statement = db.prepare(query);
        if (/^\s*(SELECT|PRAGMA|WITH)\b/i.test(query)) {
          const rows = statement.all(...params);
          return { rowsWritten: 0, toArray: () => rows, one: () => rows[0] };
        }
        const info = statement.run(...params);
        return { rowsWritten: Number(info.changes ?? 0), toArray: () => [], one: () => undefined };
      },
    };
    migrate(sql);
    const lookups = chatLookupsOver(async (request) => runChatLookup(sql, [], request), () => Date.now());
    const workspaceId = "ws_bench_synthetic";
    const brands = [{ brandId: "brand_bench", displayName: "星嵐文具" }];
    const deals = [{ dealId: "deal_bench", brandId: "brand_bench", shortName: "門市會員系統", facts: [] }];
    const meetings = {};
    for (const kind of ["short", "medium", "long"]) {
      meetings[kind] = [];
      for (let run = 0; run < MEETING_REPEATS; run += 1) {
        if (stopReason !== null) break;
        await probeCredits();
        if (stopReason !== null) break;
        const started = performance.now();
        const before = events.length;
        const result = await client.draft({
          workspaceId,
          brandId: "brand_bench",
          source: "meeting",
          transcript: Ephemeral.seal(meetingLines(kind)),
          startedAt: new Date("2026-12-28T02:00:00.000Z"),
          timezone: "Asia/Taipei",
          brands,
          deals,
          contacts: [],
        });
        const wallMs = performance.now() - started;
        const calls = events.slice(before).filter((event) => event.evt === "model_call" && event.purpose === "draft");
        const winner = calls.find((call) => call.endReason === "ok") ?? calls[0] ?? null;
        meetings[kind].push({
          run: run + 1,
          ok: result.ok,
          wallMs,
          attempts: calls.length,
          endReasons: calls.map((call) => call.endReason),
          firstTokenMs: winner?.firstTokenMs ?? null,
          durationMs: winner?.durationMs ?? null,
          afterFirstTokenMs:
            winner?.firstTokenMs !== null && winner?.firstTokenMs !== undefined && winner?.durationMs !== null && winner?.durationMs !== undefined
              ? Math.max(0, winner.durationMs - winner.firstTokenMs)
              : null,
          inputTokens: winner?.inputTokens ?? null,
          outputTokens: winner?.outputTokens ?? null,
          totalTokens: winner?.totalTokens ?? null,
          reusedTokens: winner?.reusedTokens ?? null,
          thinkingTokens: winner?.thinkingTokens ?? null,
          finishReason: winner?.finishReason ?? null,
        });
        await probeCredits();
        process.stderr.write(
          `[meeting ${kind} ${run + 1}/${MEETING_REPEATS}] ok=${result.ok} wall=${Math.round(wallMs)}ms first=${winner?.firstTokenMs ?? "?"}ms credits=${lastCredits ?? "?"}\n`,
        );
      }
    }
    const chats = [];
    for (let index = 0; index < CHAT_PROMPTS.length; index += 1) {
      if (stopReason !== null) break;
      await probeCredits();
      if (stopReason !== null) break;
      const prompt = CHAT_PROMPTS[index];
      const started = performance.now();
      const before = events.length;
      const result = await answerChat({
        llm: client,
        workspaceId,
        context: { turns: [{ role: "user", text: prompt }], brands: [] },
        lookups,
      });
      const wallMs = performance.now() - started;
      const newEvents = events.slice(before);
      const calls = newEvents.filter((event) => event.evt === "model_call" && event.purpose === "chat");
      const firstCall = calls.find((call) => typeof call.firstTokenMs === "number") ?? calls[0] ?? null;
      chats.push({
        run: index + 1,
        ok: result.ok,
        // 腳本直接呼叫 answerChat：這個時間不含路由的授權、額度結算與手機渲染。
        userSendToFirstVisibleMs: wallMs,
        totalMs: wallMs,
        wallMs,
        modelCalls: calls.length,
        endReasons: calls.map((call) => call.endReason),
        firstTokenMs: firstCall?.firstTokenMs ?? null,
        modelDurationMs: calls.reduce((sum, call) => sum + (call.durationMs ?? 0), 0),
        inputTokens: sumOrNull(calls.map((call) => call.inputTokens)),
        outputTokens: sumOrNull(calls.map((call) => call.outputTokens)),
        totalTokens: sumOrNull(calls.map((call) => call.totalTokens)),
        reusedTokens: sumOrNull(calls.map((call) => call.reusedTokens)),
        thinkingTokens: sumOrNull(calls.map((call) => call.thinkingTokens)),
      });
      await probeCredits();
      process.stderr.write(
        `[chat ${index + 1}/${CHAT_PROMPTS.length}] ok=${result.ok} visible=${Math.round(wallMs)}ms first=${firstCall?.firstTokenMs ?? "?"}ms calls=${calls.length} credits=${lastCredits ?? "?"}\n`,
      );
    }
    const summary = {
      model: endpoint.model,
      limitations: [
        "基準直接呼叫 answerChat，聊天可見時間不含路由授權、額度結算與手機渲染；正式環境由 chat_timing 記到回覆可送出（含結算）。",
        "會議只量 OpenKodo 模型呼叫；沒有真 Soniox 音檔轉寫與雲端佇列／DB 寫入，這兩段由正式環境 meeting_timing 記錄。",
      ],
      credits: { first: baselineCredits, last: lastCredits, stopReason, samples: creditHistory.length },
      meetings: Object.fromEntries(
        Object.entries(meetings).map(([kind, runs]) => [
          kind,
          {
            runs: runs.length,
            ok: runs.filter((run) => run.ok).length,
            wallMedianMs: median(runs.map((run) => run.wallMs)),
            wallMaxMs: maxOf(runs.map((run) => run.wallMs)),
            firstTokenMedianMs: median(runs.map((run) => run.firstTokenMs)),
            firstTokenMaxMs: maxOf(runs.map((run) => run.firstTokenMs)),
            afterFirstTokenMedianMs: median(runs.map((run) => run.afterFirstTokenMs)),
            afterFirstTokenMaxMs: maxOf(runs.map((run) => run.afterFirstTokenMs)),
            modelDurationMedianMs: median(runs.map((run) => run.durationMs)),
            modelDurationMaxMs: maxOf(runs.map((run) => run.durationMs)),
            inputTokensMedian: median(runs.map((run) => run.inputTokens)),
            outputTokensMedian: median(runs.map((run) => run.outputTokens)),
            thinkingTokensMedian: median(runs.map((run) => run.thinkingTokens)),
            reusedTokensMedian: median(runs.map((run) => run.reusedTokens)),
          },
        ]),
      ),
      chat: {
        runs: chats.length,
        ok: chats.filter((run) => run.ok).length,
        visibleMedianMs: median(chats.map((run) => run.userSendToFirstVisibleMs)),
        visibleMaxMs: maxOf(chats.map((run) => run.userSendToFirstVisibleMs)),
        totalMedianMs: median(chats.map((run) => run.totalMs)),
        totalMaxMs: maxOf(chats.map((run) => run.totalMs)),
        firstTokenMedianMs: median(chats.map((run) => run.firstTokenMs)),
        firstTokenMaxMs: maxOf(chats.map((run) => run.firstTokenMs)),
        modelDurationMedianMs: median(chats.map((run) => run.modelDurationMs)),
        modelDurationMaxMs: maxOf(chats.map((run) => run.modelDurationMs)),
        inputTokensMedian: median(chats.map((run) => run.inputTokens)),
        outputTokensMedian: median(chats.map((run) => run.outputTokens)),
        thinkingTokensMedian: median(chats.map((run) => run.thinkingTokens)),
        reusedTokensMedian: median(chats.map((run) => run.reusedTokens)),
        modelCallsMedian: median(chats.map((run) => run.modelCalls)),
      },
      detail: { meetings, chats },
    };
    process.stdout.write(`${JSON.stringify(summary, null, 2)}\n`);
  } finally {
    console.log = originalLog;
    await server.close();
  }
}

main().catch((error) => {
  process.stderr.write(`${error instanceof Error ? error.message : String(error)}\n`);
  process.exitCode = 1;
});
