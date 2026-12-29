import { describe, expect, it } from "vitest";
import { TranscriptionFailure } from "../../contract/gen/ts/missy/v2/transcription_pb.js";

import { Ephemeral } from "../src/ephemeral";
import { createFakeProviders } from "../src/providers/index";
import { createFakeCallJudgementClient } from "../src/providers/callJudgement";
import { createFakeLlmClient, FIXED_DRAFT_PLAN } from "../src/providers/llm";
import { compileDraftLines, materializeDraftPlan } from "../src/draftProtocol";
import { createFakeSttClient } from "../src/providers/stt";
import { whitelistedSpecs, ZdrEndpoint } from "../src/providers/zdr";
import { TraceId, WorkspaceId } from "../src/ids";

const STT_SPEC = whitelistedSpecs().find((spec) => spec.kind === "stt");
const LLM_SPEC = whitelistedSpecs().find((spec) => spec.kind === "llm");
const JUDGEMENT_SPEC = whitelistedSpecs().find((spec) => spec.kind === "call_judgement");

function sttEndpoint(): ZdrEndpoint {
  if (!STT_SPEC) throw new Error("白名單缺少 STT");
  return ZdrEndpoint.approve(STT_SPEC);
}

function llmEndpoint(): ZdrEndpoint {
  if (!LLM_SPEC) throw new Error("白名單缺少 LLM");
  return ZdrEndpoint.approve(LLM_SPEC);
}

function judgementEndpoint(): ZdrEndpoint {
  if (!JUDGEMENT_SPEC) throw new Error("白名單缺少通話判斷");
  return ZdrEndpoint.approve(JUDGEMENT_SPEC);
}

describe("供應商介面與 ZDR 白名單", () => {
  it("模型輸出的 USER／CONFIRMED 證據在 parser 就被丟掉，不整份拒收", () => {
    const lines = compileDraftLines([{ speakerLabel: "講者", startMs: 0, endMs: 1_000, text: "測試" }]);
    const plan = materializeDraftPlan(
      {
        conclusion: "測試",
        points: [],
        pending: [],
        todos: [],
        letters: [],
        meddic: [
          { facet: "E", status: "evidence", point: "有原話" },
          { facet: "M", status: "pending", point: "待查" },
          { facet: "D1", status: "user", point: "人補的" },
          { facet: "C", status: "confirmed", point: "已確認" },
        ],
      },
      lines,
      "Asia/Taipei",
    );

    expect(plan).not.toBeNull();
    expect(plan?.evidence.map((item) => item.point)).toEqual(["有原話", "待查"]);
  });

  it("只有白名單內的 endpoint／model／region 能建出 client", () => {
    expect(sttEndpoint().kind).toBe("stt");
    // STT 走刪除保證；OpenKodo 官方文件列 DeepSeek V4.1 Flash 1214 為 0 天（ZDR）。
    expect(sttEndpoint().trust).toBe("zdr");
    expect(llmEndpoint().trust).toBe("zdr");
    expect(llmEndpoint().endpoint).toBe("https://api.openkodo.ai/v1");
    expect(llmEndpoint().model).toBe("deepseek-v4.1-flash-1214");
    expect(whitelistedSpecs().filter((spec) => spec.kind === "llm")).toHaveLength(2);
    expect(() =>
      ZdrEndpoint.approve({
        kind: "llm",
        endpoint: "https://api.commandcode.ai/provider/v1",
        model: "deepseek/deepseek-v4.1-flash",
        region: "global",
        trust: "zdr",
      }),
    ).not.toThrow();
    expect(() =>
      ZdrEndpoint.approve({
        kind: "llm",
        endpoint: "https://api.openai.com/v1",
        model: "deepseek-v4.1-flash-1214",
        region: "us",
        trust: "zdr",
      }),
    ).toThrow(/ZDR/);
    expect(() =>
      ZdrEndpoint.approve({ kind: "stt", endpoint: "https://api.openai.com/v1/audio", model: "whisper-1", region: "us", trust: "zdr" }),
    ).toThrow(/ZDR/);
    expect(() =>
      ZdrEndpoint.approve({ kind: "stt", endpoint: "https://api.soniox.com", model: "gpt-4o", region: "us", trust: "zdr" }),
    ).toThrow(/ZDR/);
    expect(() =>
      ZdrEndpoint.approve({ kind: "stt", endpoint: "https://api.soniox.com", model: "stt-async-v6", region: "eu", trust: "zdr" }),
    ).toThrow(/ZDR/);
    // kind 不符不能拿來建另一種 client。
    expect(() => createFakeSttClient(llmEndpoint())).toThrow(/kind=stt/);
    expect(() => createFakeLlmClient(sttEndpoint())).toThrow(/kind=llm/);
  });

  it("假的 STT 固定輸出、可注入失敗與延遲，正文在 Ephemeral 裡", async () => {
    const client = createFakeSttClient(sttEndpoint(), { delayMs: 30, transcript: "固定輸出" });
    const startedAt = Date.now();
    const result = await client.transcribe({
      workspaceId: WorkspaceId.parse("ws_qinghe") as NonNullable<ReturnType<typeof WorkspaceId.parse>>,
      traceId: TraceId.trust("trace_provider_test"),
      audio: Ephemeral.seal(new Uint8Array([1, 2, 3])),
      index: 0,
      startMs: 0,
      endMs: 600_000,
      hints: ["91APP"],
    });

    expect(Date.now() - startedAt).toBeGreaterThanOrEqual(25);
    expect(result.ok).toBe(true);
    if (result.ok) expect(result.text.use((value) => value)).toBe("固定輸出");

    const failing = createFakeSttClient(sttEndpoint(), { failure: TranscriptionFailure.AUDIO_UNREADABLE });
    const failed = await failing.transcribe({
      workspaceId: WorkspaceId.parse("ws_qinghe") as NonNullable<ReturnType<typeof WorkspaceId.parse>>,
      traceId: TraceId.trust("trace_provider_test"),
      audio: Ephemeral.seal(new Uint8Array([1])),
      index: 0,
      startMs: 0,
      endMs: 1,
      hints: [],
    });
    expect(failed.ok).toBe(false);
    if (!failed.ok) expect(failed.failure).toBe(TranscriptionFailure.AUDIO_UNREADABLE);
  });

  it("假的 LLM 只吐內容（沒有 id／revision／寄送欄位），也接受注入的延遲", async () => {
    const client = createFakeLlmClient(llmEndpoint(), { delayMs: 10 });
    const startedAt = Date.now();
    const result = await client.draft({
      workspaceId: WorkspaceId.parse("ws_qinghe") as NonNullable<ReturnType<typeof WorkspaceId.parse>>,
      brandId: "brand_qinghe" as NonNullable<ReturnType<typeof import("../src/ids").BrandId.parse>>,
      transcript: Ephemeral.seal([{ lineNo: 1, startMs: 0, endMs: 1_000, speaker: "講者", text: "逐字稿" }]),
      startedAt: new Date("2026-12-11T06:00:00.000Z"),
      timezone: "Asia/Taipei",
    });
    expect(Date.now() - startedAt).toBeGreaterThanOrEqual(5);
    expect(result.ok).toBe(true);
    if (!result.ok) return;
    const serialized = JSON.stringify(result.value);
    for (const forbidden of ["workspaceId", "revision", "pendingId", "letterId", "send", "state"]) {
      expect(serialized).not.toContain(forbidden);
    }
    expect(result.value.pending.map((item) => item.questionKey)).toEqual(
      FIXED_DRAFT_PLAN.pending.map((item) => item.questionKey),
    );
  });

  it("Gemini Decision 2 已列入白名單：owner-accepted-risk、只准付費層金鑰", () => {
    const endpoint = judgementEndpoint();
    expect(endpoint.kind).toBe("call_judgement");
    expect(endpoint.trust).toBe("owner-accepted-risk");
    expect(endpoint.model).toBe("gemini-decision-2");
    expect(endpoint.endpoint).toBe("https://generativelanguage.googleapis.com");
    expect(() =>
      ZdrEndpoint.approve({
        kind: "call_judgement",
        endpoint: "https://evil.example",
        model: "gemini-decision-2",
        region: "global",
        trust: "owner-accepted-risk",
      }),
    ).toThrow(/ZDR/);
    expect(() =>
      ZdrEndpoint.approve({
        kind: "call_judgement",
        endpoint: endpoint.endpoint,
        model: "gemini-free",
        region: endpoint.region,
        trust: "owner-accepted-risk",
      }),
    ).toThrow(/ZDR/);
    expect(() =>
      ZdrEndpoint.approve({
        kind: "call_judgement",
        endpoint: endpoint.endpoint,
        model: endpoint.model,
        region: "us",
        trust: "owner-accepted-risk",
      }),
    ).toThrow(/ZDR/);
    expect(() => createFakeCallJudgementClient(llmEndpoint())).toThrow(/kind=call_judgement/);
  });

  it("假的通話判斷固定輸出、可注入結果／失敗與延遲，回傳只有結果與用量", async () => {
    const client = createFakeCallJudgementClient(judgementEndpoint(), {
      result: "personal",
      delayMs: 15,
      usage: { promptTokens: 100, completionTokens: 0, totalTokens: 100 },
    });
    expect(client.configured).toBe(true);
    const startedAt = Date.now();
    const result = await client.judge({
      workspaceId: WorkspaceId.parse("ws_qinghe") as NonNullable<ReturnType<typeof WorkspaceId.parse>>,
      traceId: TraceId.trust("trace_provider_test"),
      audio: Ephemeral.seal(new Uint8Array([1, 2, 3])),
    });
    expect(Date.now() - startedAt).toBeGreaterThanOrEqual(10);
    expect(result.ok).toBe(true);
    if (result.ok) {
      expect(result.value).toBe("personal");
      expect(result.usage?.totalTokens).toBe(100);
    }
    expect(JSON.stringify(result)).not.toContain("probabilities");
    const failed = await createFakeCallJudgementClient(judgementEndpoint(), {
      result: "upstream_unavailable",
    }).judge({
      workspaceId: WorkspaceId.parse("ws_qinghe") as NonNullable<ReturnType<typeof WorkspaceId.parse>>,
      traceId: TraceId.trust("trace_provider_test"),
      audio: Ephemeral.seal(new Uint8Array([1])),
    });
    expect(failed.ok).toBe(false);
    if (!failed.ok) expect(failed.failure).toBe("upstream_unavailable");
  });

  it("createFakeProviders 一次給齊三個假 client，不會碰到網路", () => {
    const providers = createFakeProviders();
    expect(typeof providers.stt.transcribe).toBe("function");
    expect(typeof providers.llm.draft).toBe("function");
    expect(typeof providers.llm.rewrite).toBe("function");
    expect(typeof providers.judgement.judge).toBe("function");
  });
});
