import { describe, expect, it } from "vitest";

import { createFakeProviders } from "../src/providers/index";
import { FIXED_DRAFT_PLAN, type DraftPlan, type DraftRequest } from "../src/providers/llm";
import {
  BRAND_QINGHE,
  call,
  createDeal,
  createDraft,
  draftRequestJson,
  makeApp,
  tokenFor,
  uniqueWorkspace,
  type BrandFactJson,
  type BrandFactMutationResultJson,
  type DealJson,
  type DealSnapshotJson,
  type DraftJson,
  type PendingJson,
  type ReceiptJson,
} from "./support";

/**
 * 票 #59：第二場會議接續同一案。
 * 草稿要把「同一案最新的事實」交給模型（已確認與客戶希望分得開、最新在前），
 * 而且只寫回那一案：同品牌另一案與別的帳戶的事實不混入、也不被改寫。
 */

type App = ReturnType<typeof makeApp>;

const THREE_STORES = "三店同月上線";
const FIVE_STORES = "五店";
const PAUSED = "暫緩";
const HOPE_SOURCE = { startMs: 258_000, endMs: 266_000, excerpt: THREE_STORES };

function appWithPlan(plan: DraftPlan, seen: DraftRequest[] = []): App {
  return makeApp({
    providers: createFakeProviders({
      llm: {
        draft: (request) => {
          seen.push(request);
          return plan;
        },
      },
    }),
  });
}

async function draftOf(app: App, token: string, draftId: string): Promise<DraftJson> {
  const result = await call<DraftJson>(app, "GET", `/v1/drafts/${draftId}`, { token });
  expect(result.status).toBe(200);
  return result.body;
}

async function snapshotOf(app: App, token: string, dealId: string): Promise<DealSnapshotJson> {
  const result = await call<DealSnapshotJson>(app, "GET", `/v1/deals/${dealId}`, { token });
  expect(result.status).toBe(200);
  return result.body;
}

function pendingOf(draft: DraftJson, questionKey: string): PendingJson {
  const pending = draft.pending.find((item) => item.questionKey === questionKey);
  if (pending === undefined) throw new Error(`草稿沒有待查 ${questionKey}`);
  return pending;
}

function answerBody(workspace: string, pending: PendingJson, clientMutationId: string, text: string, baseRevision: string) {
  return {
    mutation: {
      workspace_id: workspace,
      client_mutation_id: clientMutationId,
      entity_id: pending.pendingId,
      base_revision: baseRevision,
    },
    pending_id: pending.pendingId,
    kind: "PENDING_ANSWER_KIND_TEXT",
    text,
  };
}

/** 待查補答（既有介面）：TEXT 會存成已確認的品牌事實，掛在這一場的案子上。 */
async function answerPending(
  app: App,
  token: string,
  workspace: string,
  draft: DraftJson,
  questionKey: string,
  text: string,
  clientMutationId: string,
  baseRevision?: string,
): Promise<{ status: number; body: ReceiptJson }> {
  const pending = pendingOf(draft, questionKey);
  return call<ReceiptJson>(app, "POST", `/v1/pending/${pending.pendingId}/answers`, {
    token,
    json: answerBody(workspace, pending, clientMutationId, text, baseRevision ?? pending.revision),
  });
}

/**
 * 第一場會議：A 案「五店擴點」由模型猜中，客戶希望「三店同月上線」；
 * 業務會後補了「五店」「暫緩」兩筆已確認事實。同品牌的 B 案「品牌官網改版」完全沒動。
 */
async function secondMeetingSetup(): Promise<{
  workspace: string;
  token: string;
  app: App;
  dealA: DealJson;
  dealB: DealJson;
  firstDraft: DraftJson;
  beforeB: string;
}> {
  const workspace = uniqueWorkspace();
  const token = await tokenFor(workspace);
  const app = makeApp();
  const dealA = await createDeal(app, token, workspace, "cm_ctx_deal_a", "五店擴點", BRAND_QINGHE);
  const dealB = await createDeal(app, token, workspace, "cm_ctx_deal_b", "品牌官網改版", BRAND_QINGHE);

  const firstMeeting = appWithPlan({
    ...FIXED_DRAFT_PLAN,
    dealId: dealA.dealId,
    customerHopes: [{ text: THREE_STORES, sourceRef: HOPE_SOURCE }],
  });
  const firstDraft = await createDraft(firstMeeting, token, "rec_ctx_meeting1", BRAND_QINGHE);
  expect((await answerPending(firstMeeting, token, workspace, firstDraft, "quant_target", FIVE_STORES, "cm_ctx_five")).body.status).toBe(
    "RECEIPT_STATUS_APPLIED",
  );
  expect(
    (await answerPending(firstMeeting, token, workspace, firstDraft, "decision_process", PAUSED, "cm_ctx_paused")).body.status,
  ).toBe("RECEIPT_STATUS_APPLIED");

  const beforeB = JSON.stringify(await snapshotOf(app, token, dealB.dealId));
  return { workspace, token, app, dealA, dealB, firstDraft, beforeB };
}

function secondMeetingPlan(dealId: string): DraftPlan {
  return { ...FIXED_DRAFT_PLAN, dealId, customerHopes: [] };
}

describe("第二場會議接續同一案（票 #59）", () => {
  it("第二場草稿把同案事實交給模型：五店、暫緩已確認，三店只是客戶希望", async () => {
    const { workspace, token, dealA, dealB, beforeB } = await secondMeetingSetup();
    const seen: DraftRequest[] = [];
    const app = appWithPlan(secondMeetingPlan(dealA.dealId), seen);

    const second = await createDraft(app, token, "rec_ctx_meeting2", BRAND_QINGHE);

    expect(seen).toHaveLength(1);
    const contextA = seen[0]?.deals?.find((deal) => deal.dealId === dealA.dealId);
    // 最新在前；已確認與客戶希望分得開（三店是希望，不是確認）。
    expect(contextA?.facts).toEqual([
      { text: PAUSED, state: "confirmed" },
      { text: FIVE_STORES, state: "confirmed" },
      { text: THREE_STORES, state: "customer_hope" },
    ]);
    // 同品牌另一案：照樣列出來，但沒有把 A 的事實混進去。
    expect(seen[0]?.deals?.find((deal) => deal.dealId === dealB.dealId)?.facts).toEqual([]);

    // 這一場只寫回 A 案；客戶希望沒有被升成已確認，B 案逐列不變。
    expect(second.dealId).toBe(dealA.dealId);
    expect(second.brandFacts ?? []).toEqual([]);
    const afterA = await snapshotOf(app, token, dealA.dealId);
    expect(afterA.draftIds).toEqual(expect.arrayContaining([second.draftId]));
    expect(afterA.facts?.find((fact) => fact.text === THREE_STORES)?.state).toBe("BRAND_FACT_STATE_CUSTOMER_HOPE");
    expect(JSON.stringify(await snapshotOf(app, token, dealB.dealId))).toBe(beforeB);
  });

  it("同一場草稿請求重送：回同一份草稿，只叫一次模型，案子事實不增加", async () => {
    const { workspace, token, dealA } = await secondMeetingSetup();
    const seen: DraftRequest[] = [];
    const app = appWithPlan(secondMeetingPlan(dealA.dealId), seen);
    const first = await createDraft(app, token, "rec_ctx_resend", BRAND_QINGHE);

    const resent = await call<DraftJson>(app, "POST", "/v1/recordings/rec_ctx_resend/draft", {
      token,
      json: draftRequestJson("林經理：五店一樣五店，先這樣。", BRAND_QINGHE),
    });

    expect(resent.status).toBe(200);
    expect(resent.body.draftId).toBe(first.draftId);
    expect(seen).toHaveLength(1);
    const facts = (await snapshotOf(app, token, dealA.dealId)).facts ?? [];
    expect(facts.map((fact) => fact.text).sort()).toEqual([PAUSED, FIVE_STORES, THREE_STORES].sort());
  });

  it("晚到的舊修改被擋下：下一場讀到的仍是較新的那一句", async () => {
    const { workspace, token, app, dealA, firstDraft } = await secondMeetingSetup();
    const fresh = await answerPending(app, token, workspace, firstDraft, "budget_owner", "五店同月", "cm_ctx_budget_new");
    expect(fresh.body.status).toBe("RECEIPT_STATUS_APPLIED");

    // 另一台拿舊版（revision 1）晚到：擋下，不覆寫已成立的那一句。
    const stale = await answerPending(app, token, workspace, firstDraft, "budget_owner", "三店同月", "cm_ctx_budget_late", "1");
    expect(stale.body.status).toBe("RECEIPT_STATUS_CONFLICT");
    expect(stale.body.conflicts[0]?.serverRevision).toBe("2");

    const snapshot = await snapshotOf(app, token, dealA.dealId);
    const fact = snapshot.facts?.find((item) => item.text === "五店同月");
    expect(fact?.text).toBe("五店同月");
    expect(snapshot.facts?.some((item) => item.text === "三店同月")).toBe(false);

    const seen: DraftRequest[] = [];
    const nextMeeting = appWithPlan(secondMeetingPlan(dealA.dealId), seen);
    await createDraft(nextMeeting, token, "rec_ctx_after_stale", BRAND_QINGHE);
    const contextA = seen[0]?.deals?.find((deal) => deal.dealId === dealA.dealId);
    expect(contextA?.facts).toEqual(expect.arrayContaining([{ text: "五店同月", state: "confirmed" }]));
    expect(contextA?.facts?.some((item) => item.text === "三店同月")).toBe(false);
  });

  it("已確認的事實不會被晚到的稍後改回：下一場讀到的是已確認", async () => {
    const { workspace, token, app, dealA, firstDraft } = await secondMeetingSetup();
    const hope = firstDraft.brandFacts.find((fact: BrandFactJson) => fact.text === THREE_STORES);
    expect(hope?.state).toBe("BRAND_FACT_STATE_CUSTOMER_HOPE");

    const promoted = await call<BrandFactMutationResultJson>(app, "POST", `/v1/facts/${hope?.brandFactId}/actions`, {
      token,
      json: {
        mutation: {
          workspace_id: workspace,
          client_mutation_id: "cm_ctx_promote_hope",
          entity_id: hope?.brandFactId,
          base_revision: "1",
        },
        kind: "BRAND_FACT_ACTION_KIND_PROMOTE_TO_CONFIRMED",
      },
    });
    expect(promoted.body.fact.state).toBe("BRAND_FACT_STATE_CONFIRMED");
    expect(promoted.body.fact.revision).toBe("2");

    // 另一台拿確認前的版本（revision 1）晚到按「稍後」：已確認沒有可問的，維持不動。
    const late = await call<BrandFactMutationResultJson>(app, "POST", `/v1/facts/${hope?.brandFactId}/actions`, {
      token,
      json: {
        mutation: {
          workspace_id: workspace,
          client_mutation_id: "cm_ctx_late_snooze",
          entity_id: hope?.brandFactId,
          base_revision: "1",
        },
        kind: "BRAND_FACT_ACTION_KIND_SNOOZE",
        later_until: "2027-01-05T01:00:00.000Z",
      },
    });
    expect(late.body.fact.state).toBe("BRAND_FACT_STATE_CONFIRMED");
    expect(late.body.fact.revision).toBe("2");
    expect(late.body.fact.laterUntil).toBeUndefined();

    // 重開重讀：還是已確認，確認時間沒被蓋掉。
    const reread = await snapshotOf(app, token, dealA.dealId);
    const confirmed = reread.facts?.find((item) => item.brandFactId === hope?.brandFactId);
    expect(confirmed?.state).toBe("BRAND_FACT_STATE_CONFIRMED");
    expect(confirmed?.confirmedAt).toBe(promoted.body.fact.confirmedAt);

    const seen: DraftRequest[] = [];
    const nextMeeting = appWithPlan(secondMeetingPlan(dealA.dealId), seen);
    await createDraft(nextMeeting, token, "rec_ctx_after_promote", BRAND_QINGHE);
    const contextA = seen[0]?.deals?.find((deal) => deal.dealId === dealA.dealId);
    expect(contextA?.facts).toEqual(expect.arrayContaining([{ text: THREE_STORES, state: "confirmed" }]));
  });

  it("猜不到案子就停在未歸案：不把事實掛到別案", async () => {
    const { token, app, dealA, dealB, beforeB } = await secondMeetingSetup();
    const beforeA = JSON.stringify(await snapshotOf(app, token, dealA.dealId));
    const lost = appWithPlan({
      ...FIXED_DRAFT_PLAN,
      dealId: "deal_not_in_this_brand",
      customerHopes: [{ text: "六店", sourceRef: { startMs: 100_000, endMs: 104_000, excerpt: "六店" } }],
    });

    const draft = await createDraft(lost, token, "rec_ctx_missing_deal", BRAND_QINGHE);

    expect(draft.dealId ?? "").toBe("");
    expect(draft.assignmentStatus).toBe("DRAFT_ASSIGNMENT_STATUS_UNASSIGNED");
    expect(JSON.stringify(await snapshotOf(app, token, dealA.dealId))).toBe(beforeA);
    expect(JSON.stringify(await snapshotOf(app, token, dealB.dealId))).toBe(beforeB);
  });

  it("別的帳戶的案情不進這一場的模型輸入，也不會被這一場改寫", async () => {
    const { token, dealA } = await secondMeetingSetup();
    const otherWorkspace = uniqueWorkspace("ws_other");
    const otherToken = await tokenFor(otherWorkspace);
    const otherSetup = makeApp();
    const foreignDeal = await createDeal(otherSetup, otherToken, otherWorkspace, "cm_ctx_foreign_deal", "別人的案", BRAND_QINGHE);
    const foreignDraft = await createDraft(
      appWithPlan({
        ...FIXED_DRAFT_PLAN,
        dealId: foreignDeal.dealId,
        customerHopes: [{ text: "別人的機密事實", sourceRef: { startMs: 0, endMs: 4_000, excerpt: "別人的機密事實" } }],
      }),
      otherToken,
      "rec_ctx_foreign",
      BRAND_QINGHE,
    );
    expect(foreignDraft.dealId).toBe(foreignDeal.dealId);
    const foreignBefore = JSON.stringify(await snapshotOf(otherSetup, otherToken, foreignDeal.dealId));

    const seen: DraftRequest[] = [];
    const mine = appWithPlan(secondMeetingPlan(dealA.dealId), seen);
    await createDraft(mine, token, "rec_ctx_mine", BRAND_QINGHE);

    const listed = JSON.stringify(seen[0]?.deals ?? []);
    expect(listed).not.toContain(foreignDeal.dealId);
    expect(listed).not.toContain("別人的機密事實");
    expect(JSON.stringify(await snapshotOf(mine, otherToken, foreignDeal.dealId))).toBe(foreignBefore);
  });

  it("手機沒帶品牌：全部案子連同各自事實都在，仍只寫這一案", async () => {
    const { token, dealA, dealB } = await secondMeetingSetup();
    const seen: DraftRequest[] = [];
    const app = appWithPlan({ ...FIXED_DRAFT_PLAN, brandId: BRAND_QINGHE, dealId: dealA.dealId, customerHopes: [] }, seen);

    const draft = await createDraft(app, token, "rec_ctx_no_brand", "");

    expect(seen[0]?.deals?.map((deal) => deal.dealId)).toEqual([dealA.dealId, dealB.dealId]);
    expect(seen[0]?.deals?.find((deal) => deal.dealId === dealA.dealId)?.facts).toEqual([
      { text: PAUSED, state: "confirmed" },
      { text: FIVE_STORES, state: "confirmed" },
      { text: THREE_STORES, state: "customer_hope" },
    ]);
    expect(seen[0]?.deals?.find((deal) => deal.dealId === dealB.dealId)?.facts).toEqual([]);
    expect(draft.dealId).toBe(dealA.dealId);
  });
});
