import { execFile } from "node:child_process";
import { mkdtemp, readFile, rm, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { dirname, join, resolve } from "node:path";
import { fileURLToPath, pathToFileURL } from "node:url";
import { promisify } from "node:util";
import { afterAll, beforeAll, describe, expect, it } from "vitest";

const execFileAsync = promisify(execFile);
const CLOUD_ROOT = resolve(dirname(fileURLToPath(import.meta.url)), "..");
const SCRIPTS_DIR = join(CLOUD_ROOT, "scripts");

interface RequestLogEntry {
  readonly seq: number;
  readonly url: string;
  readonly model: string | null;
  readonly authHeader: string | null;
  readonly hasCmdZdr: boolean;
  readonly hasSessionId: boolean;
  readonly status: number;
}

interface ScriptSpec {
  readonly name: string;
  readonly file: string;
  readonly kind: "llm" | "gemini";
  readonly extraArgs: (ctx: TestContext) => string[];
  /** 若腳本有子程序或需要檢查額外輸出檔，可在這裏回傳要讀的檔案路徑。 */
  readonly resultsFile?: (ctx: TestContext) => string;
  /** 驗證「未測」字樣是否有出現在 stdout 或 resultsFile。 */
  readonly expectUntested?: boolean;
  /** 達到請求上限且 mode=ok 時，若單次請求即跑完整份題目（如 eventJudgementEval），就不會有「未測」。 */
  readonly expectUntestedOnLimit?: boolean;
  /** 若腳本正常執行時在 ok 模式下單題也會打 1 次請求就停止。 */
  readonly limitMode?: "ok" | "invalid_json";
  /** 若該腳本在 402/429 時不會重試、但只有 1 題 (如單場 draftEval) 就不強求 stdout 有未測。 */
  readonly singleItem?: boolean;
}

interface TestContext {
  readonly dir: string;
  readonly meetingFile: string;
  readonly audioDir: string;
  readonly preloadUrl: string;
}

const PRELOAD_SOURCE = `
import { appendFileSync } from "node:fs";

const mode = process.env.FAKE_EVAL_MODE ?? "429";
const logPath = process.env.FAKE_EVAL_LOG;
let seq = 0;

function extractAck(bodyText) {
  const match = /核對碼：([^\\s\\\\"]+)/.exec(bodyText ?? "");
  return match ? match[1] : undefined;
}

function makeSseResponse(jsonText) {
  const payload = JSON.stringify({
    choices: [{ delta: { content: jsonText }, finish_reason: "stop" }],
    usage: { prompt_tokens: 1, completion_tokens: 1, total_tokens: 2 },
  });
  const body = "data: " + payload + "\\n\\ndata: [DONE]\\n\\n";
  return new Response(body, {
    status: 200,
    headers: { "content-type": "text/event-stream" },
  });
}

globalThis.fetch = async (input, init = {}) => {
  seq += 1;
  const url = typeof input === "string" ? input : input instanceof URL ? input.href : input.url;
  const headers = new Headers(init.headers ?? (input instanceof Request ? input.headers : undefined));
  const rawBody = typeof init.body === "string" ? init.body : "";
  let parsedBody = null;
  try {
    parsedBody = rawBody ? JSON.parse(rawBody) : null;
  } catch {
    parsedBody = null;
  }
  const isGemini = url.startsWith("https://generativelanguage.googleapis.com/");
  const isOpenKodo = url.startsWith("https://api.openkodo.ai/");
  const isCommandCode = url.startsWith("https://api.commandcode.ai/");
  if (!isGemini && !isOpenKodo && !isCommandCode) {
    throw new Error("fake_upstream_blocked_unexpected_url:" + url);
  }
  const status = mode === "402" ? 402 : mode === "429" ? 429 : 200;
  if (logPath) {
    appendFileSync(
      logPath,
      JSON.stringify({
        seq,
        url,
        model: parsedBody?.model ?? null,
        authHeader: headers.get("authorization") ?? headers.get("x-goog-api-key"),
        hasCmdZdr: headers.get("x-cmd-zdr") === "1",
        hasSessionId: Boolean(headers.get("CommandCode-Session-Id")),
        status,
      }) + "\\n",
    );
  }
  if (status === 402 || status === 429) {
    return new Response(JSON.stringify({ error: { message: "fake limit " + status } }), {
      status,
      headers: {
        "content-type": "application/json",
        ...(isOpenKodo ? { "x-openkodo-credits-remaining-micros": "1000000" } : {}),
      },
    });
  }
  if (mode === "invalid_json") {
    if (parsedBody?.stream === true) return makeSseResponse("not-json");
    return new Response(JSON.stringify({ choices: [{ message: { content: "not-json" } }], usage: { prompt_tokens: 1, completion_tokens: 1, total_tokens: 2 } }), {
      status: 200,
      headers: { "content-type": "application/json" },
    });
  }
  if (isGemini) {
    const questions = Array.isArray(parsedBody?.questions) ? parsedBody.questions : [];
    const answers = questions.map((q) => ({ id: q.id, answer: q.choices?.[0]?.value ?? "business" }));
    return new Response(JSON.stringify({ answers, usage: { total_input_tokens: 1, total_output_tokens: 1, total_tokens: 2 } }), {
      status: 200,
      headers: { "content-type": "application/json" },
    });
  }
  const ack = extractAck(rawBody);
  const contentObj = {
    summary: { points: [] },
    todos: [],
    letters: [],
    pending: [],
    evidence: [],
    terminologySuggestions: [],
    items: [],
    picks: [],
    companies: [],
    headerRows: [],
    unclearRows: [],
    opportunities: [],
    suggestedDeals: [],
    questions: [],
    lastTalked: null,
    changes: [],
    groups: [],
    letter: "您好，收到。",
    reply: "好的",
    actions: [],
    cards: [],
    options: [],
    due: null,
    isCustomer: true,
    waitingForReply: false,
    brandId: "",
    decision: "keep",
    dueDate: "",
    nextStep: "",
    basis: "",
    sources: [],
    ...(ack === undefined ? {} : { ack }),
  };
  const content = JSON.stringify(contentObj);
  if (parsedBody?.stream === true) return makeSseResponse(content);
  return new Response(
    JSON.stringify({
      choices: [{ message: { content }, finish_reason: "stop" }],
      usage: { prompt_tokens: 1, completion_tokens: 1, total_tokens: 2 },
    }),
    {
      status: 200,
      headers: {
        "content-type": "application/json",
        ...(isOpenKodo ? { "x-openkodo-credits-remaining-micros": "1000000" } : {}),
      },
    },
  );
};
`;

const SCRIPTS: readonly ScriptSpec[] = [
  { name: "brandImportEval", file: "brandImportEval.mjs", kind: "llm", extraArgs: () => [], expectUntested: true },
  { name: "chatEval", file: "chatEval.mjs", kind: "llm", extraArgs: () => [], expectUntested: true },
  { name: "dealDirectEval", file: "dealDirectEval.mjs", kind: "llm", extraArgs: () => [], expectUntested: true },
  { name: "dealUpdateEval", file: "dealUpdateEval.mjs", kind: "llm", extraArgs: () => [], expectUntested: true },
  { name: "draftAutoEval", file: "draftAutoEval.mjs", kind: "llm", extraArgs: () => [], expectUntested: true },
  {
    name: "draftEval",
    file: "draftEval.mjs",
    kind: "llm",
    extraArgs: (ctx) => [ctx.meetingFile, "--show"],
    expectUntested: false,
    limitMode: "invalid_json",
    singleItem: true,
  },
  { name: "dueDateEval", file: "dueDateEval.mjs", kind: "llm", extraArgs: () => [], expectUntested: true },
  {
    name: "expectedCloseDraftEval",
    file: "expectedCloseDraftEval.mjs",
    kind: "llm",
    extraArgs: (ctx) => [join(ctx.dir, `exp-close-${Math.random().toString(36).slice(2, 8)}`)],
    expectUntested: true,
  },
  { name: "importOpportunitiesEval", file: "importOpportunitiesEval.mjs", kind: "llm", extraArgs: () => [], expectUntested: true },
  { name: "learnHabitEval", file: "learnHabitEval.mjs", kind: "llm", extraArgs: () => ["--split", "dev", "--repeats", "1"], expectUntested: true },
  { name: "mailJudgeEval", file: "mailJudgeEval.mjs", kind: "llm", extraArgs: () => [], expectUntested: true },
  { name: "meetingPrepEval", file: "meetingPrepEval.mjs", kind: "llm", extraArgs: () => [], expectUntested: true },
  { name: "morningBriefEval", file: "morningBriefEval.mjs", kind: "llm", extraArgs: () => [], expectUntested: true },
  {
    name: "progressDraftEval",
    file: "progressDraftEval.mjs",
    kind: "llm",
    extraArgs: (ctx) => [join(ctx.dir, `progress-${Math.random().toString(36).slice(2, 8)}`)],
    expectUntested: true,
  },
  { name: "updateStatusEval", file: "updateStatusEval.mjs", kind: "llm", extraArgs: () => [], expectUntested: true },
  { name: "watchEval", file: "watchEval.mjs", kind: "llm", extraArgs: () => [], expectUntested: true },
  {
    name: "callJudgementEval",
    file: "callJudgementEval.mjs",
    kind: "gemini",
    extraArgs: (ctx) => ["--real", "--audio-dir", ctx.audioDir],
    expectUntested: true,
  },
  {
    name: "eventJudgementEval",
    file: "eventJudgementEval.mjs",
    kind: "gemini",
    extraArgs: () => [],
    expectUntested: true,
    expectUntestedOnLimit: false,
  },
];

let ctx: TestContext;

async function readLog(logPath: string): Promise<RequestLogEntry[]> {
  try {
    const raw = await readFile(logPath, "utf8");
    return raw
      .split("\n")
      .filter((line) => line.trim().length > 0)
      .map((line) => JSON.parse(line) as RequestLogEntry);
  } catch {
    return [];
  }
}

async function runScript(
  spec: ScriptSpec,
  options: {
    mode: "402" | "429" | "ok" | "invalid_json";
    provider?: "commandcode" | "openkodo" | undefined;
    maxRequests?: number | undefined;
    args?: string[] | undefined;
    extraEnv?: Readonly<Record<string, string>> | undefined;
  },
): Promise<{ exitCode: number; stdout: string; stderr: string; requests: RequestLogEntry[]; extraArgs: string[] }> {
  const logPath = join(ctx.dir, `log-${spec.name}-${Math.random().toString(36).slice(2, 8)}.jsonl`);
  const extraArgs = options.args ?? spec.extraArgs(ctx);
  const cliArgs = [
    join(SCRIPTS_DIR, spec.file),
    ...extraArgs,
    ...(spec.kind === "llm" && options.provider ? ["--provider", options.provider] : []),
    ...(options.maxRequests === undefined ? [] : ["--max-requests", String(options.maxRequests)]),
  ];
  const env: NodeJS.ProcessEnv = {
    PATH: process.env.PATH,
    HOME: process.env.HOME,
    NODE_OPTIONS: `${process.env.NODE_OPTIONS ? `${process.env.NODE_OPTIONS} ` : ""}--import ${ctx.preloadUrl}`,
    FAKE_EVAL_MODE: options.mode,
    FAKE_EVAL_LOG: logPath,
    ...options.extraEnv,
  };
  if (spec.kind === "gemini") {
    env["GEMINI_API_KEY"] = "fake-gemini-key";
  } else if (options.provider === "openkodo") {
    env["OPENKODO_API_KEY"] = "fake-ok-key";
  } else {
    env["COMMANDCODE_API_KEY"] = "fake-cc-key";
  }
  try {
    const { stdout, stderr } = await execFileAsync(process.execPath, cliArgs, {
      cwd: CLOUD_ROOT,
      env,
      timeout: 30_000,
    });
    return { exitCode: 0, stdout, stderr, requests: await readLog(logPath), extraArgs };
  } catch (error) {
    const e = error as { code?: number; stdout?: string; stderr?: string };
    return {
      exitCode: typeof e.code === "number" ? e.code : 1,
      stdout: String(e.stdout ?? ""),
      stderr: String(e.stderr ?? ""),
      requests: await readLog(logPath),
      extraArgs,
    };
  }
}

beforeAll(async () => {
  const dir = await mkdtemp(join(tmpdir(), "missy-eval-stop-"));
  const preloadPath = join(dir, "fake-fetch.mjs");
  await writeFile(preloadPath, PRELOAD_SOURCE, "utf8");
  const meetingFile = join(dir, "meeting.json");
  await writeFile(
    meetingFile,
    JSON.stringify({
      started_at: "2026-12-20T02:00:00.000Z",
      timezone: "Asia/Taipei",
      brands: [{ brand_id: "b_eval", display_name: "晴禾選品" }],
      deals: [{ deal_id: "d_eval", brand_id: "b_eval", short_name: "秋季案", facts: [] }],
      transcript: [
        { speaker_label: "業務", start_ms: 0, end_ms: 5000, text: "今天先對一下進度。" },
        { speaker_label: "客戶", start_ms: 5000, end_ms: 10000, text: "預計下週五回覆。" },
      ],
    }),
    "utf8",
  );
  const audioDir = join(dir, "audio");
  const { mkdir } = await import("node:fs/promises");
  await mkdir(audioDir, { recursive: true });
  const callFixture = JSON.parse(await readFile(join(CLOUD_ROOT, "test/fixtures/call-judgement-eval.json"), "utf8")) as {
    cases: readonly { id: string }[];
  };
  const dummyWav = Buffer.alloc(44, 0);
  for (const item of callFixture.cases.slice(0, 3)) {
    await writeFile(join(audioDir, `${item.id}.wav`), dummyWav);
  }
  ctx = {
    dir,
    meetingFile,
    audioDir,
    preloadUrl: pathToFileURL(preloadPath).href,
  };
});

afterAll(async () => {
  if (ctx?.dir) await rm(ctx.dir, { recursive: true, force: true });
});

describe("所有評測腳本遇 402／429／到上限立刻停（假上游）", () => {
  it.each(SCRIPTS)("$name：沒給 --max-requests 拒絕開跑（0 請求）", async (spec) => {
    const result = await runScript(spec, {
      mode: "ok",
      provider: spec.kind === "llm" ? "commandcode" : undefined,
    });
    expect(result.exitCode).toBe(2);
    expect(result.stderr).toContain("--max-requests");
    expect(result.requests).toHaveLength(0);
  });

  it.each(SCRIPTS)("$name：收到 402 立刻停，之後請求數為 0", async (spec) => {
    const result = await runScript(spec, {
      mode: "402",
      provider: spec.kind === "llm" ? "commandcode" : undefined,
      maxRequests: 5,
    });
    expect(result.exitCode).not.toBe(0);
    expect(result.requests).toHaveLength(1);
    expect(result.requests[0]?.status).toBe(402);
    if (spec.expectUntested) {
      expect(result.stdout).toContain("未測");
    }
    if (spec.name === "expectedCloseDraftEval" || spec.name === "progressDraftEval") {
      const saved = JSON.parse(await readFile(join(result.extraArgs[0]!, "results.json"), "utf8")) as {
        stopReason: string;
        results: { status?: string }[];
      };
      expect(saved.stopReason).toBe("quota_exhausted_402");
      expect(saved.results.some((r) => r.status === "未測")).toBe(true);
    }
  });

  it.each(SCRIPTS)("$name：收到 429 立刻停，之後請求數為 0", async (spec) => {
    const result = await runScript(spec, {
      mode: "429",
      provider: spec.kind === "llm" ? "commandcode" : undefined,
      maxRequests: 5,
    });
    expect(result.exitCode).not.toBe(0);
    expect(result.requests).toHaveLength(1);
    expect(result.requests[0]?.status).toBe(429);
    if (spec.expectUntested) {
      expect(result.stdout).toContain("未測");
    }
    if (spec.name === "expectedCloseDraftEval" || spec.name === "progressDraftEval") {
      const saved = JSON.parse(await readFile(join(result.extraArgs[0]!, "results.json"), "utf8")) as {
        stopReason: string;
        results: { status?: string }[];
      };
      expect(saved.stopReason).toBe("rate_limited_429");
      expect(saved.results.some((r) => r.status === "未測")).toBe(true);
    }
  });

  it.each(SCRIPTS)("$name：達到請求次數上限立刻停，之後請求數為 0", async (spec) => {
    const result = await runScript(spec, {
      mode: spec.limitMode ?? "ok",
      provider: spec.kind === "llm" ? "commandcode" : undefined,
      maxRequests: 1,
    });
    expect(result.requests).toHaveLength(1);
    if (spec.expectUntestedOnLimit ?? spec.expectUntested) {
      expect(result.stdout).toContain("未測");
    }
    if (spec.name === "expectedCloseDraftEval" || spec.name === "progressDraftEval") {
      const saved = JSON.parse(await readFile(join(result.extraArgs[0]!, "results.json"), "utf8")) as {
        stopReason: string;
        results: { status?: string }[];
      };
      expect(saved.stopReason).toBe("request_limit_reached");
      expect(saved.results.some((r) => r.status === "未測")).toBe(true);
    }
  });

  it.each(SCRIPTS.filter((s) => s.kind === "llm"))(
    "$name：支援 --provider commandcode 與 openkodo 切換（只用對應金鑰與端點）",
    async (spec) => {
      const cc = await runScript(spec, { mode: "402", provider: "commandcode", maxRequests: 2 });
      expect(cc.requests).toHaveLength(1);
      expect(cc.requests[0]?.url).toContain("https://api.commandcode.ai/provider/v1");
      expect(cc.requests[0]?.authHeader).toBe("Bearer fake-cc-key");
      expect(cc.requests[0]?.hasCmdZdr).toBe(true);
      expect(cc.requests[0]?.hasSessionId).toBe(true);

      const ok = await runScript(spec, { mode: "402", provider: "openkodo", maxRequests: 2 });
      expect(ok.requests).toHaveLength(1);
      expect(ok.requests[0]?.url).toContain("https://api.openkodo.ai/v1");
      expect(ok.requests[0]?.authHeader).toBe("Bearer fake-ok-key");
      expect(ok.requests[0]?.hasCmdZdr).toBe(false);
    },
  );

  it.each(["expectedCloseDraftEval", "progressDraftEval"] as const)(
    "%s：帶 --concurrency 4 遇 402／429 仍只送 1 次且其餘寫成「未測」",
    async (name) => {
      const spec = SCRIPTS.find((s) => s.name === name)!;
      for (const mode of ["402", "429"] as const) {
        const outDir = join(ctx.dir, `${name}-c4-${mode}-${Math.random().toString(36).slice(2, 8)}`);
        const result = await runScript(spec, {
          mode,
          provider: "commandcode",
          maxRequests: 8,
          args: [outDir, "--concurrency", "4"],
        });
        expect(result.exitCode).not.toBe(0);
        expect(result.requests).toHaveLength(1);
        const saved = JSON.parse(await readFile(join(outDir, "results.json"), "utf8")) as {
          stopReason: string;
          results: { status?: string }[];
        };
        expect(saved.stopReason).toBe(mode === "402" ? "quota_exhausted_402" : "rate_limited_429");
        expect(saved.results.filter((r) => r.status === "未測").length).toBe(saved.results.length - 1);
      }
    },
  );

  it.each([
    { name: "dueDateEval", total: 52, args: ["--concurrency", "4"], extraEnv: undefined },
    { name: "dealUpdateEval", total: 10, args: ["--concurrency", "4"], extraEnv: undefined },
    { name: "updateStatusEval", total: 29, args: ["--concurrency", "4"], extraEnv: undefined },
    { name: "learnHabitEval", total: 53, args: ["--concurrency", "4", "--split", "dev", "--repeats", "1"], extraEnv: undefined },
    { name: "chatEval", total: 254, args: [], extraEnv: { CHAT_EVAL_CONCURRENCY: "4" } },
  ])(
    "$name：帶併發 4 遇 429 只送 1 次，且其餘 $total 題全部寫成「未測」",
    async ({ name, total, args, extraEnv }) => {
      const spec = SCRIPTS.find((s) => s.name === name)!;
      const result = await runScript(spec, {
        mode: "429",
        provider: "commandcode",
        maxRequests: 8,
        args,
        extraEnv,
      });
      expect(result.exitCode).not.toBe(0);
      expect(result.requests).toHaveLength(1);
      const untestedCount =
        name === "chatEval"
          ? (result.stdout.match(/：未測$/gm)?.length ?? 0)
          : Number(result.stdout.match(/未測[： ](\d+)/)?.[1] ?? -1);
      expect(untestedCount).toBe(total - 1);
    },
  );
});

/**
 * 票 #510：新客戶／新商機評測走正式草稿 client，一題本來就同時送兩份，
 * 所以 402／429 時最多是已經在路上的兩個請求；之後一個都不能再送。
 */
describe("brandDealAutoEval：走正式草稿路徑的停機守門（假上游）", () => {
  const spec: ScriptSpec = { name: "brandDealAutoEval", file: "brandDealAutoEval.mjs", kind: "llm", extraArgs: () => [] };

  it("沒給 --max-requests 拒絕開跑（0 請求）", async () => {
    const result = await runScript(spec, { mode: "ok", provider: "commandcode" });
    expect(result.exitCode).toBe(2);
    expect(result.stderr).toContain("--max-requests");
    expect(result.requests).toHaveLength(0);
  });

  it.each(["402", "429"] as const)("收到 %s：只有已在路上的兩份，其餘題目寫「未測」", async (mode) => {
    const result = await runScript(spec, { mode, provider: "commandcode", maxRequests: 20 });
    expect(result.exitCode).not.toBe(0);
    expect(result.requests.length).toBeGreaterThanOrEqual(1);
    expect(result.requests.length).toBeLessThanOrEqual(2);
    expect(result.stdout.match(/\| 未測 \|$/gm)?.length).toBe(25);
  });

  it("達到請求次數上限就不再送出", async () => {
    const result = await runScript(spec, { mode: "invalid_json", provider: "commandcode", maxRequests: 3 });
    expect(result.requests).toHaveLength(3);
    expect(result.stdout).toContain("未測");
    expect(result.stdout).toContain("request_limit_reached");
  });
});
