import { describe, expect, it } from "vitest";

import { createFakeProviders } from "../src/providers/index";
import { FIXED_DRAFT_PLAN, type DraftPlan } from "../src/providers/llm";
import {
  BRAND_QINGHE,
  call,
  createDeal,
  createDraft,
  makeApp,
  tokenFor,
  uniqueWorkspace,
  type DealJson,
  type BrandFactMutationResultJson,
  type DealSnapshotJson,
  type DraftJson,
} from "./support";

/**
 * 票 #58：案情事實分「已確認」與「客戶希望」。
 * 模型只寫得出客戶希望（帶哪場會議、原句、時間點）；改成已確認只能由人送動作。
 */

const HOPE_TEXT = "希望五店同月上線";

function appWithHopes(dealId: string, hopes: DraftPlan["customerHopes"]): ReturnType<typeof makeApp> {
  const plan: DraftPlan = { ...FIXED_DRAFT_PLAN, dealId, customerHopes: hopes };
  return makeApp({ providers: createFakeProviders({ llm: { plan } }) });
}

async function setup(): Promise<{
  workspace: string;
  token: string;
  deal: DealJson;
  draft: DraftJson;
  factId: string;
  app: ReturnType<typeof makeApp>;
}> {
  const workspace = uniqueWorkspace();
  const token = await tokenFor(workspace);
  // 先用同一個 app 建案子：模型注入不影響案件端點。
  const app = appWithHopes("", []);
  const deal = await createDeal(app, token, workspace, "cm_fact_deal", "五店擴點");
  const withPlan = appWithHopes(deal.dealId, [
    {
      text: HOPE_TEXT,
      sourceRef: { startMs: 258_000, endMs: 266_000, excerpt: "希望五店同月上線" },
    },
  ]);
  const draft = await createDraft(withPlan, token, "rec_fact_qinghe");
  const factId = draft.brandFacts?.[0]?.brandFactId ?? "";
  return { workspace, token, deal, draft, factId, app: withPlan };
}

function actionBody(
  workspace: string,
  factId: string,
  clientMutationId: string,
  kind: string,
  baseRevision: string,
  laterUntil?: string,
): Record<string, unknown> {
  return {
    mutation: { workspaceId: workspace, clientMutationId, entityId: factId, baseRevision },
    kind,
    ...(laterUntil === undefined ? {} : { laterUntil }),
  };
}

const PROMOTE = "BRAND_FACT_ACTION_KIND_PROMOTE_TO_CONFIRMED";
const SNOOZE = "BRAND_FACT_ACTION_KIND_SNOOZE";

describe("案情的客戶希望（票 #58）", () => {
  it("草稿的客戶希望帶著來源進案情，與已確認分得開", async () => {
    const { token, deal, draft, app } = await setup();

    const snapshot = await call<DealSnapshotJson>(app, "GET", `/v1/deals/${deal.dealId}`, { token });
    expect(snapshot.status).toBe(200);
    const facts = snapshot.body.facts ?? [];
    expect(facts).toHaveLength(1);
    const fact = facts[0];
    expect(fact?.text).toBe(HOPE_TEXT);
    expect(fact?.state).toBe("BRAND_FACT_STATE_CUSTOMER_HOPE");
    expect(fact?.source?.kind).toBe("BRAND_FACT_SOURCE_KIND_MEETING");
    expect(fact?.source?.draftId).toBe(draft.draftId);
    expect(fact?.source?.quote).toBe("希望五店同月上線");
    expect(fact?.source?.startMs).toBe("258000");
    expect(fact?.source?.occurredAt).toBeDefined();
    expect(fact?.confirmedAt).toBeUndefined();
    expect(fact?.revision).toBe("1");

    // 同一筆在草稿的 brand_facts 也要看得到（換手機讀得到）。
    const reread = await call<DraftJson>(app, "GET", `/v1/drafts/${draft.draftId}`, { token });
    expect(reread.body.brandFacts).toHaveLength(1);
    expect(reread.body.brandFacts[0]?.state).toBe("BRAND_FACT_STATE_CUSTOMER_HOPE");
    expect(reread.body.brandFacts[0]?.brandFactId).toBe(fact?.brandFactId);
  });

  it("改成已確認：退回成功並附上確認時間；同一個 id 重送只生效一次", async () => {
    const { workspace, token, deal, factId, app } = await setup();
    const body = actionBody(workspace, factId, "cm_fact_promote", PROMOTE, "1");

    const first = await call<BrandFactMutationResultJson>(app, "POST", `/v1/facts/${factId}/actions`, { token, json: body });
    expect(first.status).toBe(200);
    expect(first.body.receipt.status).toBe("RECEIPT_STATUS_APPLIED");
    expect(first.body.fact.state).toBe("BRAND_FACT_STATE_CONFIRMED");
    expect(first.body.fact.confirmedAt).toBeDefined();
    expect(first.body.fact.revision).toBe("2");

    const replay = await call<BrandFactMutationResultJson>(app, "POST", `/v1/facts/${factId}/actions`, { token, json: body });
    expect(replay.body).toEqual(first.body);

    const snapshot = await call<DealSnapshotJson>(app, "GET", `/v1/deals/${deal.dealId}`, { token });
    expect(snapshot.body.facts?.[0]?.state).toBe("BRAND_FACT_STATE_CONFIRMED");
    expect(snapshot.body.facts?.[0]?.revision).toBe("2");
  });

  it("promote-idempotent-by-state：重複按或別台先按都回成功，版號與確認時間不動", async () => {
    const { workspace, token, factId, app } = await setup();
    const first = await call<BrandFactMutationResultJson>(app, "POST", `/v1/facts/${factId}/actions`, {
      token,
      json: actionBody(workspace, factId, "cm_fact_once", PROMOTE, "1"),
    });
    expect(first.body.fact.revision).toBe("2");
    const confirmedAt = first.body.fact.confirmedAt;

    // 另一台拿舊版（base 1）再按一次：最後要的狀態已經達到了，不是衝突。
    const again = await call<BrandFactMutationResultJson>(app, "POST", `/v1/facts/${factId}/actions`, {
      token,
      json: actionBody(workspace, factId, "cm_fact_again", PROMOTE, "1"),
    });
    expect(again.status).toBe(200);
    expect(again.body.receipt.status).toBe("RECEIPT_STATUS_APPLIED");
    expect(again.body.fact.state).toBe("BRAND_FACT_STATE_CONFIRMED");
    expect(again.body.fact.revision).toBe("2");
    expect(again.body.fact.confirmedAt).toBe(confirmedAt);

    // 已確認之後按「稍後」：沒有「要不要確認」可問，回成功但什麼都不改。
    const snoozed = await call<BrandFactMutationResultJson>(app, "POST", `/v1/facts/${factId}/actions`, {
      token,
      json: actionBody(workspace, factId, "cm_fact_snooze_confirmed", SNOOZE, "1", "2026-12-18T01:00:00Z"),
    });
    expect(snoozed.status).toBe(200);
    expect(snoozed.body.receipt.status).toBe("RECEIPT_STATUS_APPLIED");
    expect(snoozed.body.fact.revision).toBe("2");
    expect(snoozed.body.fact.laterUntil).toBeUndefined();
  });

  it("稍後只延後提問：事實一直列在案情，狀態不變、版號前進", async () => {
    const { workspace, token, deal, factId, app } = await setup();
    const laterUntil = "2026-12-18T01:00:00Z";
    const result = await call<BrandFactMutationResultJson>(app, "POST", `/v1/facts/${factId}/actions`, {
      token,
      json: actionBody(workspace, factId, "cm_fact_snooze", SNOOZE, "1", laterUntil),
    });
    expect(result.status).toBe(200);
    expect(result.body.receipt.status).toBe("RECEIPT_STATUS_APPLIED");
    expect(result.body.fact.state).toBe("BRAND_FACT_STATE_CUSTOMER_HOPE");
    expect(result.body.fact.laterUntil).toBe(laterUntil);
    expect(result.body.fact.revision).toBe("2");

    const snapshot = await call<DealSnapshotJson>(app, "GET", `/v1/deals/${deal.dealId}`, { token });
    expect(snapshot.body.facts).toHaveLength(1);
    expect(snapshot.body.facts?.[0]?.state).toBe("BRAND_FACT_STATE_CUSTOMER_HOPE");
    expect(snapshot.body.facts?.[0]?.laterUntil).toBe(laterUntil);
  });

  it("同一個稍後時間再送一次：目標已滿足就回成功，不衝突也不加版號", async () => {
    const { workspace, token, factId, app } = await setup();
    const laterUntil = "2026-12-18T01:00:00Z";
    const first = await call<BrandFactMutationResultJson>(app, "POST", `/v1/facts/${factId}/actions`, {
      token,
      json: actionBody(workspace, factId, "cm_fact_snooze_same_a", SNOOZE, "1", laterUntil),
    });
    expect(first.body.fact.revision).toBe("2");

    // 另一台也選了同一個隔日 09:00、還拿著 base 1：目標已經到了，不是衝突。
    const second = await call<BrandFactMutationResultJson>(app, "POST", `/v1/facts/${factId}/actions`, {
      token,
      json: actionBody(workspace, factId, "cm_fact_snooze_same_b", SNOOZE, "1", laterUntil),
    });
    expect(second.status).toBe(200);
    expect(second.body.receipt.status).toBe("RECEIPT_STATUS_APPLIED");
    expect(second.body.fact.state).toBe("BRAND_FACT_STATE_CUSTOMER_HOPE");
    expect(second.body.fact.laterUntil).toBe(laterUntil);
    expect(second.body.fact.revision).toBe("2");
    expect(second.body.receipt.conflicts).toBeUndefined();
  });

  it("在改到東西的前提下拿到舊版才衝突：舊手機的 promote 蓋不回來", async () => {
    const { workspace, token, factId, app } = await setup();
    const snoozed = await call<BrandFactMutationResultJson>(app, "POST", `/v1/facts/${factId}/actions`, {
      token,
      json: actionBody(workspace, factId, "cm_fact_snooze_first", SNOOZE, "1", "2026-12-18T01:00:00Z"),
    });
    expect(snoozed.body.fact.revision).toBe("2");

    const stale = await call<BrandFactMutationResultJson>(app, "POST", `/v1/facts/${factId}/actions`, {
      token,
      json: actionBody(workspace, factId, "cm_fact_stale_promote", PROMOTE, "1"),
    });
    expect(stale.status).toBe(200);
    expect(stale.body.receipt.status).toBe("RECEIPT_STATUS_CONFLICT");
    expect(stale.body.receipt.conflicts[0]?.serverRevision).toBe("2");
    expect(stale.body.fact.state).toBe("BRAND_FACT_STATE_CUSTOMER_HOPE");
    expect(stale.body.fact.revision).toBe("2");
  });

  it("稍後到期後再按改成已確認：確認時間留下，稍後時間清掉", async () => {
    const { workspace, token, factId, app } = await setup();
    await call<BrandFactMutationResultJson>(app, "POST", `/v1/facts/${factId}/actions`, {
      token,
      json: actionBody(workspace, factId, "cm_fact_snooze_then", SNOOZE, "1", "2026-12-18T01:00:00Z"),
    });
    const promoted = await call<BrandFactMutationResultJson>(app, "POST", `/v1/facts/${factId}/actions`, {
      token,
      json: actionBody(workspace, factId, "cm_fact_promote_after", PROMOTE, "2"),
    });
    expect(promoted.body.receipt.status).toBe("RECEIPT_STATUS_APPLIED");
    expect(promoted.body.fact.state).toBe("BRAND_FACT_STATE_CONFIRMED");
    expect(promoted.body.fact.confirmedAt).toBeDefined();
    expect(promoted.body.fact.laterUntil).toBeUndefined();
    expect(promoted.body.fact.source?.quote).toBe("希望五店同月上線");
    expect(promoted.body.fact.revision).toBe("3");
  });
});
