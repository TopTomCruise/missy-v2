import { describe, expect, it } from "vitest";
import {
  buildDraftUserMessage,
  compileDraftLines,
  DRAFT_SYSTEM,
  draftSystemPrompt,
  materializeDraftPlanWithDiagnostics,
} from "../src/draftProtocol";
import { cleanCounterpartLineName, lineNameFromHeader } from "../src/transcriptionRequest";
import { stripLineNameFromContext } from "../src/asyncTranscriptionStore";

const LINES = compileDraftLines([
  { speakerLabel: "講者 1", startMs: 0, endMs: 4000, text: "喂，你好，我是晴禾選品的陳怡君。" },
  { speakerLabel: "講者 2", startMs: 4000, endMs: 8000, text: "陳小姐你好，下週三寄報價給您。" },
]);
const MEETING = { startedAt: new Date("2026-12-29T06:00:00.000Z"), timezone: "Asia/Taipei" };

const baseDraft = (extra: Record<string, unknown> = {}) => ({
  conclusion: "確認下週三寄出報價。",
  points: [{ text: "對方是晴禾選品窗口", lines: [1] }],
  pending: [],
  todos: [{ text: "下週三寄報價", due: "2027-01-06", lines: [2], dealId: "" }],
  letters: [],
  meddic: [],
  customerHopes: [],
  ...extra,
});

function toBase64Url(value: string): string {
  const bytes = new TextEncoder().encode(value);
  let binary = "";
  for (const byte of bytes) binary += String.fromCharCode(byte);
  return btoa(binary).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/g, "");
}

describe("票 #541：通話對方姓名與 LINE 名稱協定", () => {
  it("通話與 LINE 通話 prompt 帶對方姓名判斷規則，其他來源維持原字不變", () => {
    expect(draftSystemPrompt("unspecified")).toBe(DRAFT_SYSTEM);
    expect(draftSystemPrompt("meeting")).toBe(DRAFT_SYSTEM);
    expect(draftSystemPrompt("phone_call")).toContain('"counterpart"');
    expect(draftSystemPrompt("line_call")).toContain('"counterpart"');
    expect(draftSystemPrompt("line_call")).toContain("LINE");
    expect(draftSystemPrompt("phone_call").split("會議")).toHaveLength(2);
    expect(draftSystemPrompt("line_call").split("會議")).toHaveLength(2);
  });

  it("buildDraftUserMessage 只在 line_call 且有值時帶對方 LINE 顯示名稱", () => {
    const secret = "晴禾-陳怡君";
    const lineMsg = buildDraftUserMessage(LINES, MEETING, [], [], "line_call", [], [], undefined, secret);
    expect(lineMsg).toContain(secret);
    expect(lineMsg).toContain("對方 LINE 顯示名稱");

    const phoneMsg = buildDraftUserMessage(LINES, MEETING, [], [], "phone_call", [], [], undefined, secret);
    expect(phoneMsg).not.toContain(secret);
    expect(phoneMsg).not.toContain("對方 LINE 顯示名稱");

    const meetingMsg = buildDraftUserMessage(LINES, MEETING, [], [], "meeting", [], [], undefined, secret);
    expect(meetingMsg).not.toContain(secret);

    const legacyMsg = buildDraftUserMessage(LINES, MEETING, [], [], "unspecified", [], [], undefined, secret);
    expect(legacyMsg).not.toContain(secret);
  });

  it("解析高把握姓名與稱呼，並擋掉泛稱、電話號碼與私人通話", () => {
    const high = materializeDraftPlanWithDiagnostics(
      baseDraft({ counterpart: { name: "陳怡君", confidence: "high", options: [] } }),
      LINES,
      "Asia/Taipei",
    );
    expect(high.plan?.suggestedCounterpart).toEqual({ name: "陳怡君", confidence: "high" });

    const titleOnly = materializeDraftPlanWithDiagnostics(
      baseDraft({ counterpart: { name: "林經理", confidence: "high" } }),
      LINES,
      "Asia/Taipei",
    );
    expect(titleOnly.plan?.suggestedCounterpart).toEqual({ name: "林經理", confidence: "high" });

    const privateCall = materializeDraftPlanWithDiagnostics(
      baseDraft({ isBusiness: false, counterpart: { name: "媽媽", confidence: "high" } }),
      LINES,
      "Asia/Taipei",
    );
    expect(privateCall.plan?.isBusiness).toBe(false);
    expect(privateCall.plan?.suggestedCounterpart).toBeUndefined();

    const phoneLike = materializeDraftPlanWithDiagnostics(
      baseDraft({ counterpart: { name: "0912-345-678", confidence: "high" } }),
      LINES,
      "Asia/Taipei",
    );
    expect(phoneLike.plan?.suggestedCounterpart).toBeUndefined();

    const placeholder = materializeDraftPlanWithDiagnostics(
      baseDraft({ counterpart: { name: "客戶窗口", confidence: "high" } }),
      LINES,
      "Asia/Taipei",
    );
    expect(placeholder.plan?.suggestedCounterpart).toBeUndefined();
  });

  it("有矛盾選項時一律降成低把握並清空 name，最多留 4 個不重複選項", () => {
    const conflict = materializeDraftPlanWithDiagnostics(
      baseDraft({
        counterpart: {
          name: "王大明",
          confidence: "high",
          options: ["陳怡君", "王大明", "陳怡君", "林小姐", "周副理", "張總"],
        },
      }),
      LINES,
      "Asia/Taipei",
    );
    expect(conflict.plan?.suggestedCounterpart).toEqual({
      name: "",
      confidence: "low",
      options: ["陳怡君", "王大明", "林小姐", "周副理"],
    });
  });

  it("counterpart 格式壞掉只丟這一欄，不丟整份草稿", () => {
    const broken = materializeDraftPlanWithDiagnostics(
      baseDraft({ counterpart: "奇怪的格式" }),
      LINES,
      "Asia/Taipei",
    );
    expect(broken.plan).not.toBeNull();
    expect(broken.plan?.suggestedCounterpart).toBeUndefined();
    expect(broken.plan?.summary.conclusion).toBe("確認下週三寄出報價。");
  });

  it("x-line-name 標頭只在 line_call 解碼，錯誤訊息不回顯原值", () => {
    expect(cleanCounterpartLineName("  晴禾 \n 小周\u0000 ")).toBe("晴禾 小周");
    expect(lineNameFromHeader(toBase64Url("小周-晴禾"), "line_call")).toBe("小周-晴禾");
    expect(lineNameFromHeader(toBase64Url("小周-晴禾"), "phone_call")).toBeUndefined();
    expect(lineNameFromHeader(toBase64Url("小周-晴禾"), "meeting")).toBeUndefined();

    const bad = "NOT_VALID!@#$%";
    expect(() => lineNameFromHeader(bad, "line_call")).toThrowError(
      expect.objectContaining({ message: expect.not.stringContaining(bad) }),
    );
    const oversized = "a".repeat(260);
    expect(() => lineNameFromHeader(oversized, "line_call")).toThrowError(
      expect.objectContaining({ message: expect.not.stringContaining(oversized) }),
    );
  });

  it("stripLineNameFromContext 只移除暫存的 counterpartLineName，保留其餘整理資訊", () => {
    const raw = JSON.stringify({
      brandId: "brand_1",
      dealId: "",
      startedAt: "2026-12-29T06:00:00.000Z",
      timezone: "Asia/Taipei",
      durationMs: 60000,
      segmentCount: 1,
      source: "line_call",
      counterpartLineName: "小周私賴",
    });
    const stripped = stripLineNameFromContext(raw);
    expect(stripped).not.toBeNull();
    expect(stripped).not.toContain("小周私賴");
    expect(JSON.parse(stripped!)).toEqual({
      brandId: "brand_1",
      dealId: "",
      startedAt: "2026-12-29T06:00:00.000Z",
      timezone: "Asia/Taipei",
      durationMs: 60000,
      segmentCount: 1,
      source: "line_call",
    });
  });
});
