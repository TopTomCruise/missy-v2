import { describe, expect, it } from "vitest";
import { create, toJson } from "@bufbuild/protobuf";
import { CreateBrandRequestSchema } from "../../contract/gen/ts/missy/v2/brand_pb.js";
import { CreateDealNoteSchema, CreateDealSchema } from "../../contract/gen/ts/missy/v2/deal_pb.js";
import { createFakeProviders } from "../src/providers/index";
import { call, makeApp, tokenFor, uniqueWorkspace, type BrandJson, type DealJson } from "./support";

interface PrepJson {
  lastTalked?: { text: string; estimated?: boolean };
  questions?: { id: string; kind: string; text: string }[];
  hasHistory?: boolean;
}

async function seedDeal(app: ReturnType<typeof makeApp>, ws: string, token: string) {
  const brand = await call<BrandJson>(app, "POST", "/v1/brands", {
    token,
    json: toJson(CreateBrandRequestSchema, create(CreateBrandRequestSchema, { requestId: "b_1", displayName: "海風物流" })),
  });
  const brandId = brand.body.brandId;
  const deal = await call<{ deal: DealJson }>(app, "POST", `/v1/brands/${brandId}/deals`, {
    token,
    json: toJson(
      CreateDealSchema,
      create(CreateDealSchema, {
        mutation: { workspaceId: ws, clientMutationId: "d_1", entityId: brandId, baseRevision: 0n },
        brandId,
        shortName: "倉儲系統",
      }),
    ),
  });
  return deal.body.deal.dealId;
}

describe("會前準備審查重現（票 #435）", () => {
  it("第一次見面、沒有紀錄：仍要回「這次要問」", async () => {
    const ws = uniqueWorkspace();
    const token = await tokenFor(ws);
    const app = makeApp();
    const dealId = await seedDeal(app, ws, token);
    const res = await call<PrepJson>(app, "POST", "/v1/meeting-prep", {
      token,
      json: { occurrenceKey: "cal|first|0", title: "海風物流初訪", confirmedDealId: dealId, today: "2026-12-26" },
    });
    expect(res.status).toBe(200);
    expect(res.body.hasHistory).toBeFalsy();
    expect((res.body.questions ?? []).length).toBeGreaterThan(0);
  });

  it("「上次談到哪」同一句第 40 字以後的編造數字也要退回真實紀錄", async () => {
    const ws = uniqueWorkspace();
    const token = await tokenFor(ws);
    const setup = makeApp();
    const dealId = await seedDeal(setup, ws, token);
    const note = "客戶確認先從北區倉庫開始試用，現場人員要先上課，等總監看過報價再決定要不要擴大";
    await call(setup, "POST", `/v1/deals/${dealId}/notes`, {
      token,
      json: toJson(
        CreateDealNoteSchema,
        create(CreateDealNoteSchema, {
          mutation: { workspaceId: ws, clientMutationId: "n_1", entityId: dealId, baseRevision: 0n },
          text: note,
          occurredOn: "2026-12-20",
        }),
      ),
    });
    const app = makeApp({
      providers: createFakeProviders({
        llm: {
          meetingPrep: () => ({
            suggestedDeals: [],
            lastTalked: "客戶確認先從北區倉庫開始試用，現場人員要先上課，等總監看過報價再決定要不要擴大，預算 999 萬。",
            questionOrder: [],
          }),
        },
      }),
    });
    const res = await call<PrepJson>(app, "POST", "/v1/meeting-prep", {
      token,
      json: { occurrenceKey: "cal|s|0", title: "海風物流報價", confirmedDealId: dealId, today: "2026-12-26" },
    });
    expect(res.status).toBe(200);
    expect(res.body.lastTalked?.text).not.toContain("999");
    expect(res.body.lastTalked?.estimated).toBeFalsy();
  });
});
