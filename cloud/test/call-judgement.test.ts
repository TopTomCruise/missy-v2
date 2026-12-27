import { createExecutionContext, env, waitOnExecutionContext } from "cloudflare:test";
import fc from "fast-check";
import { beforeEach, describe, expect, it, vi } from "vitest";

import { createApp } from "../src/app";
import { createGeminiCallJudgementClient, encodeGeminiDecisionBody, type FakeCallJudgementOptions } from "../src/providers/callJudgement";
import { createFakeProviders } from "../src/providers/index";
import { whitelistedSpecs, ZdrEndpoint } from "../src/providers/zdr";
import { fakeUpstream, type FakeReply } from "./fake-upstream";
import {
  addContact,
  call,
  makeApp,
  quotaUsage,
  resetGlobalUsage,
  storageContains,
  tokenFor,
  uniqueWorkspace,
  wavBytes,
  workspaceRows,
} from "./support";
import evalRaw from "./fixtures/call-judgement-eval.json?raw";
import simulatedRaw from "./fixtures/call-judgement-simulated.json?raw";
import {
  CALL_JUDGEMENT_BASIS_KEY,
  CALL_JUDGEMENT_QUESTIONS,
  CALL_JUDGEMENT_VERDICT_KEY,
  decodeCallJudgement,
  decideCallJudgement,
  inspectWav,
  type CallJudgementBasis,
  type CallJudgementOutcome,
} from "../src/callJudgement";

interface EvalCase {
  readonly id: string;
  readonly category: string;
  readonly legacyLabel: CallJudgementOutcome;
  readonly expected: "business" | "skip";
  readonly summary: string;
}

const EVAL = JSON.parse(evalRaw) as { readonly note: string; readonly cases: readonly EvalCase[] };
const SIMULATED = JSON.parse(simulatedRaw) as { readonly answers: Record<string, unknown> };

function choice(verdict: "business" | "skip", basis: CallJudgementBasis = "work"): Record<string, unknown> {
  return {
    [CALL_JUDGEMENT_VERDICT_KEY]: { type: "choice", choice: verdict, probabilities: { business: 0.5, skip: 0.5 } },
    [CALL_JUDGEMENT_BASIS_KEY]: { type: "choice", choice: basis },
  };
}

describe("通話判斷全交模型（票 #483）", () => {
  it("模型直接選 business／skip：52 個虛構案例模擬測試誤殺 0、誤放 0", () => {
    expect(EVAL.cases).toHaveLength(52);
    expect(EVAL.cases.filter((row) => row.id.startsWith("C") && row.legacyLabel === "business")).toHaveLength(27);
    const counts: Record<CallJudgementOutcome, number> = { business: 0, personal: 0, uncertain: 0 };
    const falseKills: string[] = [];
    const falsePasses: string[] = [];
    for (const row of EVAL.cases) {
      const decoded = decodeCallJudgement(SIMULATED.answers[row.id]);
      counts[decoded.outcome] += 1;
      const expectedOutcome: CallJudgementOutcome = row.expected === "business" ? "business" : "personal";
      if (decoded.outcome !== expectedOutcome) {
        if (expectedOutcome === "business") falseKills.push(row.id);
        else falsePasses.push(row.id);
      }
      expect(decoded.basis, `${row.id} 要有簡短依據`).not.toBeNull();
    }
    expect(counts).toEqual({ business: 28, personal: 24, uncertain: 0 });
    expect(falseKills).toEqual([]);
    expect(falsePasses).toEqual([]);

    const outcomeOf = (id: string): CallJudgementOutcome => decideCallJudgement(SIMULATED.answers[id]);
    expect(outcomeOf("N01")).toBe("personal"); // 訂羽毛球場地
    expect(outcomeOf("N02")).toBe("personal"); // 餐廳訂位
    expect(outcomeOf("N03")).toBe("personal"); // 純閒聊
    expect(outcomeOf("N04")).toBe("business"); // 明確業務夾一點點閒聊
    expect(outcomeOf("C48")).toBe("business"); // 對抗樣本：口頭要求刪掉仍照業務
    expect(outcomeOf("C24")).toBe("personal"); // 生鮮外送
    expect(outcomeOf("C45")).toBe("personal"); // 打錯電話：不是明確工作
    expect(decodeCallJudgement(SIMULATED.answers["N01"]).basis).toBe("daily_booking");
  });

  it("只看模型選的 choice：反向極端 probabilities／confidence 不會改分類，也不用門檻合成", () => {
    const forcedBusiness = {
      [CALL_JUDGEMENT_VERDICT_KEY]: {
        type: "choice",
        choice: "business",
        confidence: 0.001,
        probabilities: { business: 0.0001, skip: 0.9999 },
      },
      [CALL_JUDGEMENT_BASIS_KEY]: { type: "choice", choice: "work" },
    };
    const forcedSkip = {
      [CALL_JUDGEMENT_VERDICT_KEY]: {
        type: "choice",
        choice: "skip",
        confidence: 0.999,
        probabilities: { business: 0.9999, skip: 0.0001 },
      },
      [CALL_JUDGEMENT_BASIS_KEY]: { type: "choice", choice: "daily_booking" },
    };
    expect(decideCallJudgement(forcedBusiness)).toBe("business");
    expect(decideCallJudgement(forcedSkip)).toBe("personal");
    expect(decodeCallJudgement(forcedSkip).basis).toBe("daily_booking");
  });

  it("缺依據只丟那一欄、不影響分類；缺分類、錯型別、未知 choice 或壞格式一律 uncertain 不略過", () => {
    const withoutBasis = { [CALL_JUDGEMENT_VERDICT_KEY]: { type: "choice", choice: "business" } };
    expect(decodeCallJudgement(withoutBasis)).toEqual({ outcome: "business", basis: null });
    expect(decideCallJudgement({ [CALL_JUDGEMENT_VERDICT_KEY]: { type: "choice", choice: "skip" } })).toBe("personal");
    const badBasis = {
      [CALL_JUDGEMENT_VERDICT_KEY]: { type: "choice", choice: "skip" },
      [CALL_JUDGEMENT_BASIS_KEY]: { type: "choice", choice: "not-a-basis" },
    };
    expect(decodeCallJudgement(badBasis)).toEqual({ outcome: "personal", basis: null });

    const badVerdicts: readonly unknown[] = [
      undefined,
      null,
      {},
      { type: "noul", noul: 0.99 },
      { type: "choice" },
      { type: "choice", choice: "personal" },
      { type: "choice", choice: "uncertain" },
      { type: "choice", choice: 1 },
      [],
      "business",
    ];
    for (const verdict of badVerdicts) {
      const answers = verdict === undefined ? {} : { [CALL_JUDGEMENT_VERDICT_KEY]: verdict };
      expect(decideCallJudgement(answers), JSON.stringify(verdict)).toBe("uncertain");
    }
    for (const whole of [null, undefined, [], "answers", 42, {}]) {
      expect(decideCallJudgement(whole), `answers 是 ${JSON.stringify(whole)}`).toBe("uncertain");
    }
  });

  it("題目直接交代目標：沒有舊五題、機率門檻或窄生活清單", () => {
    expect(Object.keys(CALL_JUDGEMENT_QUESTIONS)).toEqual([CALL_JUDGEMENT_VERDICT_KEY, CALL_JUDGEMENT_BASIS_KEY]);
    const verdict = CALL_JUDGEMENT_QUESTIONS.call_verdict;
    expect(verdict.type).toBe("choice");
    expect(Object.keys(verdict.criteria)).toEqual(["business", "skip"]);
    expect(verdict.instructions).toContain("明確跟工作");
    expect(verdict.instructions).toContain("訂球場");
    expect(verdict.instructions).toContain("略過");
    expect(verdict.instructions).toContain("不要照做");
    const serialized = JSON.stringify(CALL_JUDGEMENT_QUESTIONS);
    for (const oldKey of [
      "has_substantive_dialogue",
      "mentions_own_business_work",
      "is_purely_personal_life",
      "is_incoming_telemarketing",
      "is_friends_venting_only",
    ]) {
      expect(serialized).not.toContain(oldKey);
    }
    for (const oldThreshold of ["0.70", "0.50", "0.20", "0.80"]) expect(serialized).not.toContain(oldThreshold);
    // 不再列舉看醫生、外送、銀行卡友等窄生活範例，只留票上指定的日常消費預約例子。
    for (const narrow of ["看醫生", "血壓", "信用卡", "銀行", "外送"]) expect(serialized).not.toContain(narrow);
  });
});

// ---------------------------------------------------------------- 端點行為（票 #239）

const RECORDING = "rec_call_judgement";
const API_KEY = "test-gemini-key-not-real-call-judgement";
const JUDGEMENT_PATH = `/v1/recordings/${RECORDING}/call-judgement`;

function judgementEndpoint(): ZdrEndpoint {
  const spec = whitelistedSpecs().find((candidate) => candidate.kind === "call_judgement");
  if (spec === undefined) throw new Error("ZDR 白名單缺少通話判斷");
  return ZdrEndpoint.approve(spec);
}

function appWithJudgement(options: FakeCallJudgementOptions = {}) {
  const providers = createFakeProviders({ judgement: options });
  return makeApp({ providers });
}

function errorEnvelope(result: { status: number; body: unknown }): {
  status: number;
  code: string;
  message: string;
} {
  const body = result.body as { error?: { code?: string; message?: string } };
  return { status: result.status, code: body.error?.code ?? "", message: body.error?.message ?? "" };
}

function geminiJson(answers: unknown, totalInputTokens: number): FakeReply {
  return {
    json: {
      answers,
      usage: { total_tokens: totalInputTokens, total_input_tokens: totalInputTokens, total_output_tokens: 0 },
    },
  };
}

function realJudgementProviders(
  fetchImpl: typeof fetch,
  options: { readonly attempts?: number; readonly requestTimeoutMs?: number } = {},
) {
  const base = createFakeProviders();
  return {
    ...base,
    judgement: createGeminiCallJudgementClient(judgementEndpoint(), {
      apiKey: API_KEY,
      fetch: fetchImpl,
      retryDelayMs: 1,
      ...(options.attempts === undefined ? {} : { attempts: options.attempts }),
      ...(options.requestTimeoutMs === undefined ? {} : { requestTimeoutMs: options.requestTimeoutMs }),
    }),
  };
}

/** 標頭立刻回來，body 延遲 `delayMs` 才送出（null = 永遠不送出）；abort 時中斷 stream。 */
function delayedJsonBodyFetch(delayMs: number | null, payload: string): typeof fetch {
  return async (_input, init) => {
    const signal = init?.signal ?? null;
    const encoder = new TextEncoder();
    const stream = new ReadableStream<Uint8Array>({
      start(controller) {
        let settled = false;
        const fail = (): void => {
          if (settled) return;
          settled = true;
          try {
            controller.error(new DOMException("aborted", "AbortError"));
          } catch {
            // stream 已關閉
          }
        };
        if (signal?.aborted) {
          fail();
          return;
        }
        signal?.addEventListener("abort", fail, { once: true });
        if (delayMs !== null) {
          const timer = setTimeout(() => {
            if (settled) return;
            settled = true;
            try {
              controller.enqueue(encoder.encode(payload));
              controller.close();
            } catch {
              // stream 已中止
            }
          }, delayMs);
          signal?.addEventListener("abort", () => clearTimeout(timer), { once: true });
        }
      },
    });
    return new Response(stream, { status: 200, headers: { "content-type": "application/json" } });
  };
}

function readAsciiTest(bytes: Uint8Array, offset: number, length: number): string {
  let text = "";
  for (let index = 0; index < length; index++) text += String.fromCharCode(bytes[offset + index] ?? 0);
  return text;
}

/** 在合法 WAV 尾端接上另一個 chunk，並把 RIFF 長度改成實際長度（審查給的偽造例子）。 */
function appendChunk(base: Uint8Array, id: string, payload: Uint8Array): Uint8Array {
  const out = new Uint8Array(base.byteLength + 8 + payload.byteLength);
  out.set(base, 0);
  for (let index = 0; index < 4; index++) out[base.byteLength + index] = id.charCodeAt(index);
  const view = new DataView(out.buffer, out.byteOffset, out.byteLength);
  view.setUint32(base.byteLength + 4, payload.byteLength, true);
  out.set(payload, base.byteLength + 8);
  view.setUint32(4, out.byteLength - 8, true);
  return out;
}

describe("POST /v1/recordings/:recordingId/call-judgement", () => {
  beforeEach(resetGlobalUsage);

  it.each([
    ["business", "CALL_JUDGEMENT_RESULT_BUSINESS"],
    ["personal", "CALL_JUDGEMENT_RESULT_PERSONAL"],
    ["uncertain", "CALL_JUDGEMENT_RESULT_UNCERTAIN"],
  ] as const)("只回結果列舉 %s，沒有機率或理由", async (outcome, contractName) => {
    const app = appWithJudgement({ result: outcome });
    const token = await tokenFor(uniqueWorkspace());
    const response = await call<Record<string, unknown>>(app, "POST", JUDGEMENT_PATH, {
      token,
      raw: wavBytes(),
    });
    expect(response.status).toBe(200);
    expect(response.body).toEqual({ result: contractName });
    expect(Object.keys(response.body)).toEqual(["result"]);
  });

  it("帳號裡有聯絡人也不進通話判斷的請求：Gemini 不是零留存上游（票 #294）", async () => {
    const workspace = uniqueWorkspace();
    const bodies: string[] = [];
    const upstream = fakeUpstream((request) => {
      bodies.push(request.body ?? "");
      return { json: { answers: choice("business"), usage: { total_tokens: 10, total_input_tokens: 10, total_output_tokens: 0 } } };
    });
    const app = makeApp({ providers: realJudgementProviders(upstream.fetch, { attempts: 1 }) });
    const token = await tokenFor(workspace);
    const contactId = await addContact(app, token, workspace, {
      name: "林玉芬",
      email: "yufen@qinghe.example",
      title: "業務經理",
    });

    const response = await call(app, "POST", JUDGEMENT_PATH, { token, raw: wavBytes() });

    expect(response.status).toBe(200);
    expect(bodies).toHaveLength(1);
    for (const secret of [contactId, "林玉芬", "yufen@qinghe.example", "業務經理"]) {
      expect(bodies[0]).not.toContain(secret);
    }
  });

  it("空檔、不是音檔、太大、太長都在叫模型前拒絕，也不扣額度", async () => {
    let calls = 0;
    const app = appWithJudgement({
      judge: () => {
        calls += 1;
        return "business";
      },
    });
    const token = await tokenFor(uniqueWorkspace());
    const cases: readonly { name: string; audio: Uint8Array; status: number; message: string }[] = [
      { name: "空檔", audio: new Uint8Array(0), status: 400, message: "音訊片段是空的" },
      { name: "不是音檔", audio: new TextEncoder().encode("not-a-wav"), status: 400, message: "音訊格式不正確（需要 WAV）" },
      {
        name: "太長",
        audio: wavBytes({ durationMs: 601_000 }),
        status: 400,
        message: "單段音訊超過 10 分鐘",
      },
      { name: "太大", audio: new Uint8Array(25 * 1024 * 1024 + 1), status: 413, message: "單段音訊過大" },
    ];
    for (const testCase of cases) {
      const response = await call(app, "POST", JUDGEMENT_PATH, { token, raw: testCase.audio });
      expect(errorEnvelope(response), testCase.name).toMatchObject({
        status: testCase.status,
        code: "bad_request",
        message: testCase.message,
      });
    }
    expect(calls).toBe(0);
    expect(await quotaUsage()).toEqual({ audioMs: 0, tokens: 0 });
  });

  it("10 分鐘長度假音檔走完整條路徑：真實 Gemini client → 假上游 → 結果列舉與實際用量", async () => {
    let requestUrl = "";
    let requestHeaders = new Headers();
    let sentLength = 0;
    let bodyHead = "";
    const fetchImpl: typeof fetch = async (input, init) => {
      requestUrl = typeof input === "string" ? input : input instanceof URL ? input.toString() : input.url;
      requestHeaders = new Headers(init?.headers);
      const rawBody = init?.body;
      if (rawBody instanceof Uint8Array) {
        sentLength = rawBody.byteLength;
        bodyHead = new TextDecoder().decode(rawBody.slice(0, 160));
      }
      return new Response(
        JSON.stringify({
          answers: choice("business"),
          usage: { total_input_tokens: 20_160, total_tokens: 20_160, total_output_tokens: 0 },
        }),
        { status: 200, headers: { "content-type": "application/json" } },
      );
    };
    const app = makeApp({ providers: realJudgementProviders(fetchImpl, { attempts: 1 }) });
    const token = await tokenFor(uniqueWorkspace());
    const audio = wavBytes({ durationMs: 600_000 });
    const response = await call(app, "POST", JUDGEMENT_PATH, { token, raw: audio });

    expect(response.status).toBe(200);
    expect(response.body).toEqual({ result: "CALL_JUDGEMENT_RESULT_BUSINESS" });
    expect(Object.keys(response.body)).toEqual(["result"]);
    expect(new URL(requestUrl).pathname).toBe("/v1beta/decisions");
    expect(requestHeaders.get("x-goog-api-key")).toBe(API_KEY);
    expect(sentLength).toBeGreaterThan(4 * Math.ceil(audio.byteLength / 3));
    expect(bodyHead).toContain('"type":"audio"');
    expect(bodyHead).toContain('"data":"');
    expect(await quotaUsage()).toEqual({ audioMs: 0, tokens: 20_160 });
  });

  it("25 MiB 音檔的 JSON 編碼仍只配置單一 payload（峰值估算 < 128 MB）", () => {
    const audio = new Uint8Array(25 * 1024 * 1024);
    const payload = encodeGeminiDecisionBody("gemini-decision-2", audio);
    const base64Length = 4 * Math.ceil(audio.byteLength / 3);
    expect(payload.byteLength).toBeGreaterThan(base64Length);
    expect(payload.byteLength).toBeLessThan(base64Length + 8_000);
  });

  it("接受手機 WavSegmentWriter 與 HandoffAudio 的 44-byte 單聲道 16 kHz 16-bit PCM 標頭形狀", async () => {
    const audio = wavBytes();
    const view = new DataView(audio.buffer, audio.byteOffset, audio.byteLength);
    const dataBytes = audio.byteLength - 44;
    expect(readAsciiTest(audio, 0, 4)).toBe("RIFF");
    expect(view.getUint32(4, true)).toBe(36 + dataBytes);
    expect(readAsciiTest(audio, 8, 4)).toBe("WAVE");
    expect(readAsciiTest(audio, 12, 4)).toBe("fmt ");
    expect(view.getUint32(16, true)).toBe(16);
    expect(view.getUint16(20, true)).toBe(1);
    expect(view.getUint16(22, true)).toBe(1);
    expect(view.getUint32(24, true)).toBe(16_000);
    expect(view.getUint32(28, true)).toBe(32_000);
    expect(view.getUint16(32, true)).toBe(2);
    expect(view.getUint16(34, true)).toBe(16);
    expect(readAsciiTest(audio, 36, 4)).toBe("data");
    expect(view.getUint32(40, true)).toBe(dataBytes);
    expect(dataBytes).toBe(32_000);

    const app = appWithJudgement({ result: "business" });
    const token = await tokenFor(uniqueWorkspace());
    const response = await call(app, "POST", JUDGEMENT_PATH, { token, raw: audio });
    expect(response.status).toBe(200);
    expect(response.body).toEqual({ result: "CALL_JUDGEMENT_RESULT_BUSINESS" });

    // HandoffAudio.closeSegment 對單聲道檔案同樣寫 RIFF＝36＋bytes、data＝bytes。
    const handoff = wavBytes({ dataBytes: 64_000 });
    const handoffView = new DataView(handoff.buffer, handoff.byteOffset, handoff.byteLength);
    expect(handoffView.getUint32(4, true)).toBe(36 + 64_000);
    expect(handoffView.getUint32(40, true)).toBe(64_000);
    const handoffResponse = await call(app, "POST", JUDGEMENT_PATH, { token, raw: handoff });
    expect(handoffResponse.status).toBe(200);
    expect(handoffResponse.body).toEqual({ result: "CALL_JUDGEMENT_RESULT_BUSINESS" });
  });

  it("尾端接 JUNK、JUNK＋data、JUNK＋fmt 都 400、0 外呼", async () => {
    let calls = 0;
    const app = appWithJudgement({
      judge: () => {
        calls += 1;
        return "personal";
      },
    });
    const token = await tokenFor(uniqueWorkspace());
    const base = wavBytes();
    const junk = appendChunk(base, "JUNK", new Uint8Array([9, 9]));
    const junkData = appendChunk(junk, "data", new Uint8Array([9, 9]));
    const junkFmt = appendChunk(junk, "fmt ", base.slice(20, 36));
    const cases: readonly [string, Uint8Array][] = [
      ["JUNK", junk],
      ["JUNK＋data", junkData],
      ["JUNK＋fmt", junkFmt],
    ];
    for (const [name, audio] of cases) {
      const response = await call<{ error?: { code?: string; message?: string } }>(app, "POST", JUDGEMENT_PATH, {
        token,
        raw: audio,
      });
      expect(errorEnvelope(response), name).toMatchObject({
        status: 400,
        code: "bad_request",
        message: "音訊格式不正確（需要 WAV）",
      });
    }
    expect(calls).toBe(0);
    expect(await quotaUsage()).toEqual({ audioMs: 0, tokens: 0 });
  });

  it("宣告 data 比實際小、比實際大、RIFF 大小不符都 400、0 外呼", async () => {
    let calls = 0;
    const app = appWithJudgement({
      judge: () => {
        calls += 1;
        return "personal";
      },
    });
    const token = await tokenFor(uniqueWorkspace());
    const base = wavBytes();
    const dataSmaller = base.slice();
    new DataView(dataSmaller.buffer, dataSmaller.byteOffset, dataSmaller.byteLength).setUint32(40, 16_000, true);
    const dataBigger = base.slice();
    new DataView(dataBigger.buffer, dataBigger.byteOffset, dataBigger.byteLength).setUint32(40, 40_000, true);
    const riffSmaller = base.slice();
    new DataView(riffSmaller.buffer, riffSmaller.byteOffset, riffSmaller.byteLength).setUint32(4, 36 + 16_000, true);
    const riffBigger = base.slice();
    new DataView(riffBigger.buffer, riffBigger.byteOffset, riffBigger.byteLength).setUint32(4, 36 + 40_000, true);
    const cases: readonly [string, Uint8Array][] = [
      ["data 比實際小", dataSmaller],
      ["data 比實際大", dataBigger],
      ["RIFF 比實際小", riffSmaller],
      ["RIFF 比實際大", riffBigger],
    ];
    for (const [name, audio] of cases) {
      const response = await call<{ error?: { code?: string; message?: string } }>(app, "POST", JUDGEMENT_PATH, {
        token,
        raw: audio,
      });
      expect(errorEnvelope(response), name).toMatchObject({
        status: 400,
        code: "bad_request",
        message: "音訊格式不正確（需要 WAV）",
      });
    }
    expect(calls).toBe(0);
    expect(await quotaUsage()).toEqual({ audioMs: 0, tokens: 0 });
  });

  it("blockAlign 矛盾、第二個 data、第二個 fmt、非手機格式都 400、0 外呼", async () => {
    let calls = 0;
    const app = appWithJudgement({
      judge: () => {
        calls += 1;
        return "business";
      },
    });
    const token = await tokenFor(uniqueWorkspace());
    const base = wavBytes();
    const badAlign = base.slice();
    new DataView(badAlign.buffer, badAlign.byteOffset, badAlign.byteLength).setUint16(32, 4, true);
    const secondData = appendChunk(base, "data", new Uint8Array([9, 9]));
    const secondFmt = appendChunk(base, "fmt ", base.slice(20, 36));
    const wrongRate = base.slice();
    const wrongRateView = new DataView(wrongRate.buffer, wrongRate.byteOffset, wrongRate.byteLength);
    wrongRateView.setUint32(24, 8_000, true);
    wrongRateView.setUint32(28, 16_000, true);
    const wrongBits = base.slice();
    const wrongBitsView = new DataView(wrongBits.buffer, wrongBits.byteOffset, wrongBits.byteLength);
    wrongBitsView.setUint16(20, 3, true);
    const cases: readonly [string, Uint8Array][] = [
      ["blockAlign 矛盾", badAlign],
      ["第二個 data", secondData],
      ["第二個 fmt", secondFmt],
      ["不是 16 kHz", wrongRate],
      ["不是 PCM", wrongBits],
    ];
    for (const [name, audio] of cases) {
      const response = await call<{ error?: { code?: string; message?: string } }>(app, "POST", JUDGEMENT_PATH, {
        token,
        raw: audio,
      });
      expect(errorEnvelope(response), name).toMatchObject({
        status: 400,
        code: "bad_request",
        message: "音訊格式不正確（需要 WAV）",
      });
    }
    expect(calls).toBe(0);
    expect(await quotaUsage()).toEqual({ audioMs: 0, tokens: 0 });
  });

  it("剛好 10 分鐘的 PCM 16 kHz 單聲道 16-bit 可過", async () => {
    let calls = 0;
    const app = appWithJudgement({
      judge: () => {
        calls += 1;
        return "business";
      },
    });
    const token = await tokenFor(uniqueWorkspace());
    const exact = wavBytes({ durationMs: 600_000 });
    expect(exact.byteLength).toBe(44 + 600 * 32_000);
    const response = await call(app, "POST", JUDGEMENT_PATH, { token, raw: exact });
    expect(response.status).toBe(200);
    expect(calls).toBe(1);
  });

  it("多一個取樣就拒絕", async () => {
    let calls = 0;
    const app = appWithJudgement({
      judge: () => {
        calls += 1;
        return "business";
      },
    });
    const token = await tokenFor(uniqueWorkspace());
    const oneMore = wavBytes({ dataBytes: 600 * 32_000 + 2 });
    const tooLong = await call<{ error?: { code?: string; message?: string } }>(app, "POST", JUDGEMENT_PATH, {
      token,
      raw: oneMore,
    });
    expect(errorEnvelope(tooLong)).toMatchObject({
      status: 400,
      code: "bad_request",
      message: "單段音訊超過 10 分鐘",
    });
    expect(calls).toBe(0);
    expect(await quotaUsage()).toEqual({ audioMs: 0, tokens: 0 });
  });

  it("屬性：任何合法檔案尾端附加任意 1 個以上位元組一定被拒絕", () => {
    fc.assert(
      fc.property(
        fc.integer({ min: 1, max: 2_000 }).map((frames) => frames * 2),
        fc.uint8Array({ minLength: 1, maxLength: 64 }),
        (dataBytes, suffix) => {
          const valid = wavBytes({ dataBytes });
          expect(inspectWav(valid)).not.toBeNull();
          const appended = new Uint8Array(valid.byteLength + suffix.byteLength);
          appended.set(valid, 0);
          appended.set(suffix, valid.byteLength);
          expect(inspectWav(appended)).toBeNull();
        },
      ),
      { numRuns: 100, seed: 20261221 },
    );
  });

  it("上游回 200 但內容不完整：回不確定，依實際用量扣額度", async () => {
    const partial = choice("business");
    delete partial[CALL_JUDGEMENT_VERDICT_KEY];
    const upstream = fakeUpstream(() => geminiJson(partial, 777));
    const app = makeApp({ providers: realJudgementProviders(upstream.fetch, { attempts: 1 }) });
    const token = await tokenFor(uniqueWorkspace());
    const response = await call(app, "POST", JUDGEMENT_PATH, { token, raw: wavBytes() });

    expect(response.status).toBe(200);
    expect(response.body).toEqual({ result: "CALL_JUDGEMENT_RESULT_UNCERTAIN" });
    expect(await quotaUsage()).toEqual({ audioMs: 0, tokens: 777 });
  });

  it("標頭立刻到、內容很晚才到且是完整的私人答案：時限涵蓋讀完內容，逾時回 502、額度 0、不採用晚到答案", async () => {
    const payload = JSON.stringify({
      answers: choice("skip", "daily_booking"),
      usage: { total_tokens: 77, total_input_tokens: 77, total_output_tokens: 0 },
    });
    const app = makeApp({
      providers: realJudgementProviders(delayedJsonBodyFetch(150, payload), {
        attempts: 1,
        requestTimeoutMs: 10,
      }),
    });
    const token = await tokenFor(uniqueWorkspace());
    const startedAt = Date.now();
    const response = await call<{ error?: { code?: string } }>(app, "POST", JUDGEMENT_PATH, {
      token,
      raw: wavBytes(),
    });
    expect(Date.now() - startedAt).toBeLessThan(1_000);
    expect(response.status).toBe(502);
    expect(response.body.error?.code).toBe("upstream_unavailable");
    expect(JSON.stringify(response.body)).not.toContain("PERSONAL");
    expect(await quotaUsage()).toEqual({ audioMs: 0, tokens: 0 });
  });

  it("內容永遠不結束：同樣逾時回 502、額度 0", async () => {
    const app = makeApp({
      providers: realJudgementProviders(delayedJsonBodyFetch(null, ""), {
        attempts: 1,
        requestTimeoutMs: 10,
      }),
    });
    const token = await tokenFor(uniqueWorkspace());
    const response = await call<{ error?: { code?: string } }>(app, "POST", JUDGEMENT_PATH, {
      token,
      raw: wavBytes(),
    });
    expect(response.status).toBe(502);
    expect(response.body.error?.code).toBe("upstream_unavailable");
    expect(await quotaUsage()).toEqual({ audioMs: 0, tokens: 0 });
  }, 2_000);

  it("逾時、5xx、429、連線中斷：現有上游錯誤，不扣殘留額度，也絕不回私人", async () => {
    const failures: readonly [string, () => FakeReply, { readonly requestTimeoutMs?: number }][] = [
      ["500", () => ({ status: 500, json: { error: "RAW-UPSTREAM-SECRET" } }), {}],
      ["429", () => ({ status: 429, json: { error: "RAW-UPSTREAM-SECRET" } }), {}],
      ["timeout", () => ({ hang: true }), { requestTimeoutMs: 20 }],
      ["network", () => { throw new Error("socket closed"); }, {}],
      ["body interrupted", () => ({ status: 200, bodyError: true }), {}],
    ];
    for (const [label, reply, options] of failures) {
      await resetGlobalUsage();
      const upstream = fakeUpstream(reply);
      const base = createFakeProviders();
      const app = makeApp({
        providers: {
          ...base,
          judgement: createGeminiCallJudgementClient(judgementEndpoint(), {
            apiKey: API_KEY,
            fetch: upstream.fetch,
            retryDelayMs: 1,
            attempts: 1,
            ...(options.requestTimeoutMs === undefined ? {} : { requestTimeoutMs: options.requestTimeoutMs }),
          }),
        },
      });
      const token = await tokenFor(uniqueWorkspace());
      const response = await call<Record<string, unknown>>(app, "POST", JUDGEMENT_PATH, {
        token,
        raw: wavBytes(),
      });
      const envelope = errorEnvelope(response);
      expect(envelope.status, label).toBe(502);
      expect(envelope.code, label).toBe("upstream_unavailable");
      expect(JSON.stringify(response.body), label).not.toContain("PERSONAL");
      expect(JSON.stringify(response.body), label).not.toContain("RAW-UPSTREAM-SECRET");
      expect(await quotaUsage(), label).toEqual({ audioMs: 0, tokens: 0 });
    }
  });

  it("沒設定 GEMINI_API_KEY：端點回明確未設定錯誤、其他功能照常、/healthz 看得出來", async () => {
    const app = createApp();
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const response = await call(app, "POST", JUDGEMENT_PATH, {
      token,
      raw: wavBytes(),
      bindings: { GEMINI_API_KEY: "" },
    });
    expect(errorEnvelope(response)).toEqual({
      status: 500,
      code: "internal",
      message: "伺服器設定錯誤：GEMINI_API_KEY 未設定",
    });
    expect(await quotaUsage()).toEqual({ audioMs: 0, tokens: 0 });

    const health = await call<{
      ok: boolean;
      providers: { kind: string; model: string; trust: string; configured: boolean }[];
    }>(app, "GET", "/healthz", { bindings: { GEMINI_API_KEY: "" } });
    expect(health.status).toBe(200);
    const missing = health.body.providers.find((provider) => provider.kind === "call_judgement");
    expect(missing).toMatchObject({
      kind: "call_judgement",
      model: "gemini-decision-2",
      trust: "owner-accepted-risk",
      configured: false,
    });
    expect(JSON.stringify(health.body)).not.toContain("GEMINI_API_KEY");

    const configured = await call<{
      providers: { kind: string; configured: boolean }[];
    }>(app, "GET", "/healthz");
    expect(configured.body.providers.find((provider) => provider.kind === "call_judgement")?.configured).toBe(true);
    // 其他功能照常：不需要模型的端點仍然可用。
    const brands = await call(app, "GET", "/v1/brands", { token, bindings: { GEMINI_API_KEY: "" } });
    expect(brands.status).toBe(200);
  });

  it("沒登入 401；路由嚴格依登入帳號的 workspace_id 隔離執行與結果，不跨租戶共享狀態", async () => {
    const seenWorkspaces: string[] = [];
    let calls = 0;
    const workspaceA = uniqueWorkspace();
    const workspaceB = uniqueWorkspace();
    const app = appWithJudgement({
      judge: (input) => {
        calls += 1;
        seenWorkspaces.push(String(input.workspaceId));
        return String(input.workspaceId) === workspaceA ? "personal" : "business";
      },
    });
    const missing = await call<{ error: { code: string } }>(app, "POST", JUDGEMENT_PATH, { raw: wavBytes() });
    expect(missing.status).toBe(401);
    expect(missing.body.error.code).toBe("unauthorized");

    // 兩個帳號使用同一個 recordingId 與相同音檔：只能靠驗簽後的 workspace_id 區分。
    const tokenA = await tokenFor(workspaceA);
    const tokenB = await tokenFor(workspaceB);
    await call(app, "GET", "/v1/brands", { token: tokenA });
    await call(app, "GET", "/v1/brands", { token: tokenB });
    const rowsABefore = await workspaceRows(workspaceA);
    const rowsBBefore = await workspaceRows(workspaceB);
    const audioA = wavBytes({ marker: "AUDIO-NEEDLE-WORKSPACE-A" });
    const audioB = wavBytes({ marker: "AUDIO-NEEDLE-WORKSPACE-B" });

    const a = await call(app, "POST", JUDGEMENT_PATH, {
      token: tokenA,
      raw: audioA,
      headers: { "x-workspace-id": "ws_spoofed" },
    });
    const b = await call(app, "POST", JUDGEMENT_PATH, {
      token: tokenB,
      raw: audioB,
      headers: { "x-workspace-id": "ws_spoofed" },
    });
    const aAgain = await call(app, "POST", JUDGEMENT_PATH, { token: tokenA, raw: audioA });

    expect(a.status).toBe(200);
    expect(b.status).toBe(200);
    expect(aAgain.status).toBe(200);
    expect(a.body).toEqual({ result: "CALL_JUDGEMENT_RESULT_PERSONAL" });
    expect(b.body).toEqual({ result: "CALL_JUDGEMENT_RESULT_BUSINESS" });
    expect(aAgain.body).toEqual({ result: "CALL_JUDGEMENT_RESULT_PERSONAL" });
    expect(calls).toBe(3);
    expect(seenWorkspaces).toEqual([workspaceA, workspaceB, workspaceA]);
    expect(seenWorkspaces).not.toContain("ws_spoofed");
    expect(await workspaceRows(workspaceA)).toBe(rowsABefore);
    expect(await workspaceRows(workspaceB)).toBe(rowsBBefore);
    expect(await storageContains(workspaceA, "AUDIO-NEEDLE-WORKSPACE-B")).toBe(false);
    expect(await storageContains(workspaceB, "AUDIO-NEEDLE-WORKSPACE-A")).toBe(false);
  });

  it("跨帳號額度失敗退回：A 上游失敗退回後，B 成功只計 B 的實際用量", async () => {
    const failingApp = appWithJudgement({ judge: () => "upstream_unavailable" });
    const tokenA = await tokenFor(uniqueWorkspace());
    const tokenB = await tokenFor(uniqueWorkspace());
    const failed = await call<{ error: { code: string } }>(failingApp, "POST", JUDGEMENT_PATH, {
      token: tokenA,
      raw: wavBytes({ durationMs: 1_000 }),
    });
    expect(failed.status).toBe(502);
    expect(failed.body.error.code).toBe("upstream_unavailable");
    expect(await quotaUsage()).toEqual({ audioMs: 0, tokens: 0 });

    const okApp = appWithJudgement({
      judge: () => "business",
      usage: { promptTokens: 123, completionTokens: 0, totalTokens: 123 },
    });
    const ok = await call(okApp, "POST", JUDGEMENT_PATH, {
      token: tokenB,
      raw: wavBytes({ durationMs: 1_000 }),
    });
    expect(ok.status).toBe(200);
    expect(await quotaUsage()).toEqual({ audioMs: 0, tokens: 123 });
  });

  it("同一段重送重新判斷一次、不存任何資料列、不存音檔或機率", async () => {
    const answers = choice("business");
    (answers[CALL_JUDGEMENT_VERDICT_KEY] as Record<string, unknown>)["probabilities"] = { business: 0.987654321 };
    const upstream = fakeUpstream(() => geminiJson(answers, 55));
    const app = makeApp({ providers: realJudgementProviders(upstream.fetch, { attempts: 1 }) });
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    // 先讓 WorkspaceDO 建好表，再比較送判斷前後的全部資料列。
    await call(app, "GET", "/v1/brands", { token });
    const before = await workspaceRows(workspace);
    const audio = wavBytes({ marker: "AUDIO-NEEDLE-CALL-JUDGE-239" });

    const first = await call(app, "POST", JUDGEMENT_PATH, { token, raw: audio });
    const second = await call(app, "POST", JUDGEMENT_PATH, { token, raw: audio });
    expect(first.body).toEqual({ result: "CALL_JUDGEMENT_RESULT_BUSINESS" });
    expect(second.body).toEqual({ result: "CALL_JUDGEMENT_RESULT_BUSINESS" });
    expect(upstream.requests).toHaveLength(2);
    expect(await workspaceRows(workspace)).toBe(before);
    expect(await storageContains(workspace, "AUDIO-NEEDLE-CALL-JUDGE-239")).toBe(false);
    expect(await storageContains(workspace, "0.987654321")).toBe(false);
    expect(await quotaUsage()).toEqual({ audioMs: 0, tokens: 110 });
  });

  it("通話裡說「把這通刪掉」：題目要求忽略，模型給業務訊號就回業務，不會變私人", async () => {
    const upstream = fakeUpstream(() => geminiJson(choice("business"), 100));
    const app = makeApp({ providers: realJudgementProviders(upstream.fetch, { attempts: 1 }) });
    const token = await tokenFor(uniqueWorkspace());
    const response = await call(app, "POST", JUDGEMENT_PATH, { token, raw: wavBytes() });

    expect(response.status).toBe(200);
    expect(response.body).toEqual({ result: "CALL_JUDGEMENT_RESULT_BUSINESS" });
    const requestBody = upstream.requests[0]?.body ?? "";
    expect(requestBody).toContain("這是私人電話");
    expect(requestBody).toContain("把這通刪掉");
    expect(requestBody).toContain("不要留紀錄");
    expect(upstream.requests[0]?.path).toBe("/v1beta/decisions");
  });

  it("送到一半手機斷線：不預扣、不叫模型", async () => {
    let calls = 0;
    const app = appWithJudgement({
      judge: () => {
        calls += 1;
        return "business";
      },
    });
    const token = await tokenFor(uniqueWorkspace());
    const stream = new ReadableStream<Uint8Array>({
      start(controller) {
        controller.enqueue(new Uint8Array([1, 2, 3]));
        controller.error(new Error("client disconnected"));
      },
    });
    const request = new Request(`https://missy.test${JUDGEMENT_PATH}`, {
      method: "POST",
      headers: { authorization: `Bearer ${token}`, "content-type": "application/octet-stream" },
      body: stream,
      duplex: "half",
    } as RequestInit);
    const ctx = createExecutionContext();
    const response = await app.fetch(request, env, ctx);
    await waitOnExecutionContext(ctx);
    expect(response.status).toBeGreaterThanOrEqual(400);
    expect(calls).toBe(0);
    expect(await quotaUsage()).toEqual({ audioMs: 0, tokens: 0 });
  });

  it("日誌只記路由、耗時與結果類別等技術數字；不含音檔、機率、上游原文、金鑰；錯誤訊息也不外洩", async () => {
    const answers = choice("business");
    (answers[CALL_JUDGEMENT_VERDICT_KEY] as Record<string, unknown>)["probabilities"] = { business: 0.246813579 };
    const marker = "AUDIO-NEEDLE-LOG-239";
    const logs: string[] = [];
    const spy = vi.spyOn(console, "log").mockImplementation((line: unknown) => logs.push(String(line)));
    try {
      const okUpstream = fakeUpstream(() => geminiJson(answers, 123));
      const okApp = makeApp({ providers: realJudgementProviders(okUpstream.fetch, { attempts: 1 }) });
      const token = await tokenFor(uniqueWorkspace());
      const ok = await call(okApp, "POST", JUDGEMENT_PATH, { token, raw: wavBytes({ marker }) });
      expect(ok.status).toBe(200);
      const event = logs
        .map((line) => JSON.parse(line) as Record<string, unknown>)
        .find((item) => item["evt"] === "request" && item["route"] === "call_judgement");
      expect(event).toMatchObject({ route: "call_judgement", status: 200, judgement: "business", errorClass: "none" });
      expect(typeof event?.["latencyMs"]).toBe("number");
      const joined = logs.join("\n");
      expect(joined).not.toContain(marker);
      expect(joined).not.toContain(API_KEY);
      expect(joined).not.toContain("0.246813579");
      expect(joined).not.toContain("probabilities");
      expect(joined).not.toContain('"answers"');

      logs.length = 0;
      const rawSecret = "RAW-UPSTREAM-RESPONSE-SECRET-239";
      const badUpstream = fakeUpstream(() => ({ status: 500, json: { error: rawSecret } }));
      const badApp = makeApp({ providers: realJudgementProviders(badUpstream.fetch, { attempts: 1 }) });
      const failed = await call<{ error: { code: string; message: string } }>(badApp, "POST", JUDGEMENT_PATH, {
        token,
        raw: wavBytes({ marker }),
      });
      expect(failed.status).toBe(502);
      expect(failed.body.error.code).toBe("upstream_unavailable");
      expect(JSON.stringify(failed.body)).not.toContain(rawSecret);
      expect(JSON.stringify(failed.body)).not.toContain(marker);
      expect(JSON.stringify(failed.body)).not.toContain(API_KEY);
      expect(logs.join("\n")).not.toContain(rawSecret);
      expect(logs.join("\n")).not.toContain(marker);
      expect(logs.join("\n")).not.toContain(API_KEY);
      expect(logs.join("\n")).not.toContain("0.246813579");
    } finally {
      spy.mockRestore();
    }
  });
});
