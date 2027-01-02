import { describe, expect, it } from "vitest";
import { create, toJson } from "@bufbuild/protobuf";
import { CreateBrandRequestSchema } from "../../contract/gen/ts/missy/v2/brand_pb.js";
import { CreateDealNoteSchema, CreateDealSchema } from "../../contract/gen/ts/missy/v2/deal_pb.js";
import { CreateDraftRequestSchema } from "../../contract/gen/ts/missy/v2/draft_request_pb.js";
import { SummarizeFailure } from "../../contract/gen/ts/missy/v2/summarization_pb.js";
import { createFakeProviders } from "../src/providers/index";
import { call, makeApp, tokenFor, uniqueWorkspace, type BrandJson, type DealJson, type DraftJson } from "./support";

interface MeetingPrepJson {
  occurrenceKey?: string;
  dealId?: string;
  brandId?: string;
  brandName?: string;
  dealName?: string;
  suggestedDeals?: { dealId: string; brandId: string; brandName: string; dealName: string; reason: string }[];
  lastTalked?: { text: string; estimated?: boolean; date?: string; draftId?: string };
  questions?: { id: string; kind: string; category?: string; text: string; reason?: string; sourceLabel?: string; draftId?: string }[];
  hasHistory?: boolean;
}

async function seedBrandAndDeal(app: ReturnType<typeof makeApp>, ws: string, token: string, brandName: string, dealName: string, idx: string) {
  const bRes = await call<BrandJson>(app, "POST", "/v1/brands", {
    token,
    json: toJson(CreateBrandRequestSchema, create(CreateBrandRequestSchema, { requestId: `b_${idx}`, displayName: brandName })),
  });
  expect(bRes.status).toBe(201);
  const brandId = bRes.body.brandId;
  const dRes = await call<{ deal: DealJson }>(app, "POST", `/v1/brands/${brandId}/deals`, {
    token,
    json: toJson(
      CreateDealSchema,
      create(CreateDealSchema, {
        mutation: { workspaceId: ws, clientMutationId: `d_${idx}`, entityId: brandId, baseRevision: 0n },
        brandId,
        shortName: dealName,
      }),
    ),
  });
  expect(dRes.status).toBe(201);
  return { brandId, dealId: dRes.body.deal.dealId };
}

describe("POST /v1/meeting-prep (票 #435)", () => {
  it("拒絕地點、參加者、備註等未允許欄位（strict: true）", async () => {
    const ws = uniqueWorkspace();
    const token = await tokenFor(ws);
    const app = makeApp();
    for (const badField of ["location", "attendees", "description", "notes"]) {
      const res = await call(app, "POST", "/v1/meeting-prep", {
        token,
        json: { occurrenceKey: "cal|ev1|0", title: "晴禾週會", [badField]: "不該離開手機" },
      });
      expect(res.status).toBe(400);
    }
  });

  it("未確認商機時只給建議，絕不寫入任何資料，且丟棄未知或跨租戶 dealId", async () => {
    const wsA = uniqueWorkspace();
    const wsB = uniqueWorkspace();
    const tokenA = await tokenFor(wsA);
    const tokenB = await tokenFor(wsB);
    const setupApp = makeApp();
    const dealA = await seedBrandAndDeal(setupApp, wsA, tokenA, "晴禾選品", "POS 導入", "a1");
    const dealB = await seedBrandAndDeal(setupApp, wsB, tokenB, "秘密公司", "秘密案", "b1");

    const app = makeApp({
      providers: createFakeProviders({
        llm: {
          meetingPrep: () => ({
            suggestedDeals: [
              { dealId: dealA.dealId, reason: "標題提到晴禾", counterpartNoReply: false },
              { dealId: dealB.dealId, reason: "跨租戶偷渡", counterpartNoReply: false },
              { dealId: "deal_nonexistent", reason: "假商機", counterpartNoReply: false },
            ],
            lastTalked: "不應該回",
            questionOrder: [],
          }),
        },
      }),
    });

    const res = await call<MeetingPrepJson>(app, "POST", "/v1/meeting-prep", {
      token: tokenA,
      json: { occurrenceKey: "cal|ev1|0", title: "晴禾選品・對欄位" },
    });
    expect(res.status).toBe(200);
    expect(res.body.dealId ?? "").toBe("");
    expect(res.body.suggestedDeals).toHaveLength(1);
    expect(res.body.suggestedDeals?.[0]?.dealId).toBe(dealA.dealId);
    expect(res.body.suggestedDeals?.[0]?.brandName).toBe("晴禾選品");
    expect(res.body.suggestedDeals?.[0]?.reason).toBe("標題提到晴禾");
    expect(res.body.lastTalked).toBeUndefined();
    expect(res.body.hasHistory).toBeFalsy();
  });

  it("已確認商機但沒有紀錄（第一次見面）：不回 lastTalked、hasHistory=false", async () => {
    const ws = uniqueWorkspace();
    const token = await tokenFor(ws);
    const app = makeApp({
      providers: createFakeProviders({
        llm: {
          meetingPrep: () => ({
            suggestedDeals: [],
            lastTalked: "不應該憑空寫上次談到哪",
            questionOrder: [],
          }),
        },
      }),
    });
    const deal = await seedBrandAndDeal(app, ws, token, "新朋友商行", "首談", "first1");
    const res = await call<MeetingPrepJson>(app, "POST", "/v1/meeting-prep", {
      token,
      json: { occurrenceKey: "cal|first|0", title: "新朋友商行初訪", confirmedDealId: deal.dealId },
    });
    expect(res.status).toBe(200);
    expect(res.body.dealId).toBe(deal.dealId);
    expect(res.body.hasHistory).toBeFalsy();
    expect(res.body.lastTalked).toBeUndefined();
    expect(res.body.suggestedDeals ?? []).toHaveLength(0);
  });

  it("已確認商機有紀錄時：模型摘要標 estimated=true，編造數字時退回真實紀錄（estimated=false）", async () => {
    const ws = uniqueWorkspace();
    const token = await tokenFor(ws);
    const setupApp = makeApp();
    const deal = await seedBrandAndDeal(setupApp, ws, token, "山嵐咖啡", "豆機合約", "s1");
    const noteRes = await call(setupApp, "POST", `/v1/deals/${deal.dealId}/notes`, {
      token,
      json: toJson(
        CreateDealNoteSchema,
        create(CreateDealNoteSchema, {
          mutation: { workspaceId: ws, clientMutationId: "note_1", entityId: deal.dealId, baseRevision: 0n },
          text: "確認先試 2 家門市，等總監看報價",
          occurredOn: "2026-12-20",
        }),
      ),
    });
    expect(noteRes.status).toBe(200);

    // 1) 有依據的摘要 -> estimated=true（「Missy 估」）
    const goodApp = makeApp({
      providers: createFakeProviders({
        llm: {
          meetingPrep: () => ({
            suggestedDeals: [],
            lastTalked: "上次確認先試 2 家門市，等總監看報價。",
            lastTalkedCounterpartNoReply: false,
            questionOrder: ["meddic:E", "meddic:M"],
          }),
        },
      }),
    });
    const good = await call<MeetingPrepJson>(goodApp, "POST", "/v1/meeting-prep", {
      token,
      json: { occurrenceKey: "cal|s1|0", title: "山嵐報價會議", confirmedDealId: deal.dealId, today: "2026-12-25" },
    });
    expect(good.status).toBe(200);
    expect(good.body.hasHistory).toBe(true);
    expect(good.body.lastTalked?.estimated).toBe(true);
    expect(good.body.lastTalked?.text).toContain("2 家門市");
    expect(good.body.questions?.[0]?.id).toBe("meddic:E");
    expect(good.body.questions?.[1]?.id).toBe("meddic:M");

    // 2) 編造不存在的數字 -> 丟棄並退回真實紀錄 estimated=false
    const hallucApp = makeApp({
      providers: createFakeProviders({
        llm: {
          meetingPrep: () => ({
            suggestedDeals: [],
            lastTalked: "客戶同意簽 999 萬三年約。",
            questionOrder: ["fake_q_id"],
          }),
        },
      }),
    });
    const fallback = await call<MeetingPrepJson>(hallucApp, "POST", "/v1/meeting-prep", {
      token,
      json: { occurrenceKey: "cal|s1|0", title: "山嵐報價會議", confirmedDealId: deal.dealId, today: "2026-12-25" },
    });
    expect(fallback.status).toBe(200);
    expect(fallback.body.lastTalked?.estimated).toBeFalsy();
    expect(fallback.body.lastTalked?.text).toContain("2 家門市");
    expect(fallback.body.questions?.some((q) => q.id === "fake_q_id")).toBe(false);
  });

  it("上游模型失敗時仍退回確定性事實，不亂配對", async () => {
    const ws = uniqueWorkspace();
    const token = await tokenFor(ws);
    const setupApp = makeApp();
    const deal = await seedBrandAndDeal(setupApp, ws, token, "霧光設計", "官網改版", "w1");
    await call(setupApp, "POST", `/v1/deals/${deal.dealId}/notes`, {
      token,
      json: toJson(
        CreateDealNoteSchema,
        create(CreateDealNoteSchema, {
          mutation: { workspaceId: ws, clientMutationId: "note_w1", entityId: deal.dealId, baseRevision: 0n },
          text: "先給版型提案，下週二再看",
          occurredOn: "2026-12-22",
        }),
      ),
    });

    const failingApp = makeApp({
      providers: createFakeProviders({ llm: { failure: SummarizeFailure.UPSTREAM_UNAVAILABLE } }),
    });
    const res = await call<MeetingPrepJson>(failingApp, "POST", "/v1/meeting-prep", {
      token,
      json: { occurrenceKey: "cal|w1|0", title: "霧光設計提案", confirmedDealId: deal.dealId },
    });
    expect(res.status).toBe(200);
    expect(res.body.lastTalked?.estimated).toBeFalsy();
    expect(res.body.lastTalked?.text).toContain("先給版型提案");
    expect(res.body.suggestedDeals ?? []).toHaveLength(0);
  });

  it("CreateDraftRequest 帶入已確認的 deal_id（同品牌）時，草稿直接 CONFIRMED / HUMAN", async () => {
    const ws = uniqueWorkspace();
    const token = await tokenFor(ws);
    const app = makeApp();
    const deal = await seedBrandAndDeal(app, ws, token, "晴禾選品", "二期導入", "dr1");
    const other = await seedBrandAndDeal(app, ws, token, "他牌", "別案", "dr2");

    // 同品牌 + 同帳號 -> CONFIRMED / HUMAN
    const okRes = await call<DraftJson>(app, "POST", "/v1/recordings/rec_prep_ok/draft", {
      token,
      json: toJson(
        CreateDraftRequestSchema,
        create(CreateDraftRequestSchema, {
          brandId: deal.brandId,
          dealId: deal.dealId,
          transcript: [{ speakerLabel: "S1", startMs: 0n, endMs: 1000n, text: "今天討論二期導入時程" }],
          startedAt: { seconds: 1766200000n, nanos: 0 },
          timezone: "Asia/Taipei",
          durationMs: 1000n,
          segmentCount: 1,
        }),
      ),
    });
    expect(okRes.status).toBe(201);
    expect(okRes.body.dealId).toBe(deal.dealId);
    expect(okRes.body.assignmentStatus).toBe("DRAFT_ASSIGNMENT_STATUS_CONFIRMED");
    expect(okRes.body.assignmentSource).toBe("DRAFT_ASSIGNMENT_SOURCE_HUMAN");

    // 跨品牌 dealId -> 不採用，不可亂掛
    const badRes = await call<DraftJson>(app, "POST", "/v1/recordings/rec_prep_bad/draft", {
      token,
      json: toJson(
        CreateDraftRequestSchema,
        create(CreateDraftRequestSchema, {
          brandId: deal.brandId,
          dealId: other.dealId,
          transcript: [{ speakerLabel: "S1", startMs: 0n, endMs: 1000n, text: "測試不同品牌商機" }],
          startedAt: { seconds: 1766200000n, nanos: 0 },
          timezone: "Asia/Taipei",
          durationMs: 1000n,
          segmentCount: 1,
        }),
      ),
    });
    expect(badRes.status).toBe(201);
    expect(badRes.body.dealId).not.toBe(other.dealId);
    expect(badRes.body.assignmentStatus).not.toBe("DRAFT_ASSIGNMENT_STATUS_CONFIRMED");
  });
});
