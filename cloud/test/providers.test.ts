import { describe, expect, it } from "vitest";
import { TranscriptionFailure } from "../../contract/gen/ts/missy/v2/transcription_pb.js";

import { Ephemeral } from "../src/ephemeral";
import { createFakeProviders } from "../src/providers/index";
import { createFakeLlmClient, FIXED_DRAFT_PLAN } from "../src/providers/llm";
import { createFakeSttClient } from "../src/providers/stt";
import { whitelistedSpecs, ZdrEndpoint } from "../src/providers/zdr";
import { WorkspaceId } from "../src/ids";

const STT_SPEC = whitelistedSpecs().find((spec) => spec.kind === "stt");
const LLM_SPEC = whitelistedSpecs().find((spec) => spec.kind === "llm");

function sttEndpoint(): ZdrEndpoint {
  if (!STT_SPEC) throw new Error("白名單缺少 STT");
  return ZdrEndpoint.approve(STT_SPEC);
}

function llmEndpoint(): ZdrEndpoint {
  if (!LLM_SPEC) throw new Error("白名單缺少 LLM");
  return ZdrEndpoint.approve(LLM_SPEC);
}

describe("供應商介面與 ZDR 白名單", () => {
  it("只有白名單內的 endpoint／model／region 能建出 client", () => {
    expect(sttEndpoint().kind).toBe("stt");
    expect(() =>
      ZdrEndpoint.approve({ kind: "stt", endpoint: "https://api.openai.com/v1/audio", model: "whisper-1", region: "us" }),
    ).toThrow(/ZDR/);
    expect(() =>
      ZdrEndpoint.approve({ kind: "stt", endpoint: "https://zdr.invalid/fake-stt", model: "gpt-4o", region: "local" }),
    ).toThrow(/ZDR/);
    expect(() =>
      ZdrEndpoint.approve({ kind: "stt", endpoint: "https://zdr.invalid/fake-stt", model: "fake-stt-1", region: "eu" }),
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
      audio: Ephemeral.seal(new Uint8Array([1, 2, 3])),
      index: 0,
      startMs: 0,
      endMs: 600_000,
    });

    expect(Date.now() - startedAt).toBeGreaterThanOrEqual(25);
    expect(result.ok).toBe(true);
    if (result.ok) expect(result.text.use((value) => value)).toBe("固定輸出");

    const failing = createFakeSttClient(sttEndpoint(), { failure: TranscriptionFailure.AUDIO_UNREADABLE });
    const failed = await failing.transcribe({
      workspaceId: WorkspaceId.parse("ws_qinghe") as NonNullable<ReturnType<typeof WorkspaceId.parse>>,
      audio: Ephemeral.seal(new Uint8Array([1])),
      index: 0,
      startMs: 0,
      endMs: 1,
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
      transcript: Ephemeral.seal("逐字稿"),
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

  it("createFakeProviders 一次給齊兩個假 client，不會碰到網路", () => {
    const providers = createFakeProviders();
    expect(typeof providers.stt.transcribe).toBe("function");
    expect(typeof providers.llm.draft).toBe("function");
    expect(typeof providers.llm.rewrite).toBe("function");
  });
});
