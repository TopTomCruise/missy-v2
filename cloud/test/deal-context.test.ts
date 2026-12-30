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
const FOUR_STORES = "四店";
const FIVE_STORES = "五店";
const PAUSED = "暫緩";
const HOPE_SOURCE = { startMs: 258_000, endMs: 266_000, excerpt: THREE_STORES };
const ORIGINAL_KEY = "quant_target";
const FOUR_KEY = "budget_owner";
const PAUSE_KEY = "decision_process";
const DETAILS = Array.from({ length: 9 }, (_, index) => `細節${index + 1}`);
const DETAIL_KEYS = DETAILS.map((_, index) => `detail_${index + 1}`);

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
  return { ...FIXED_DRAFT_PLAN, brandId: BRAND_QINGHE, dealId, customerHopes: [] };
}

function contextPlan(dealId: string): DraftPlan {
  return {
    ...FIXED_DRAFT_PLAN,
    brandId: BRAND_QINGHE,
    dealId,
    customerHopes: [],
    pending: [ORIGINAL_KEY, FOUR_KEY, PAUSE_KEY, ...DETAIL_KEYS].map((questionKey) => ({
      questionKey,
      reason: "合成案情資料",
      confirmable: true,
    })),
  };
}

async function postDraft(
  app: App,
  token: string,
  recordingId: string,
  brandId: string | undefined,
  transcript: string,
): Promise<DraftJson> {
  const body = draftRequestJson(transcript, brandId);
  expect(body).not.toHaveProperty("deal_id");
  const result = await call<DraftJson>(app, "POST", `/v1/recordings/${recordingId}/draft`, { token, json: body });
  expect(result.status).toBe(201);
  return result.body;
}

interface ContextFixture {
  readonly workspace: string;
  readonly token: string;
  readonly app: App;
  readonly deal: DealJson;
  readonly firstDraft: DraftJson;
}

async function firstMeeting(brandId: string | undefined, recordingId: string): Promise<ContextFixture> {
  const workspace = uniqueWorkspace();
  const token = await tokenFor(workspace);
  const setup = makeApp();
  const deal = await createDeal(setup, token, workspace, "cm_ctx_regression_deal", "五店擴點", BRAND_QINGHE);
  const app = appWithPlan(contextPlan(deal.dealId));
  const firstDraft = await postDraft(app, token, recordingId, brandId, "第一場會議逐字稿。");
  return { workspace, token, app, deal, firstDraft };
}

describe("第二場會議接續同一案（票 #59）", () => {
  it("第二場草稿把同案事實交給模型：五店、暫緩已確認，三店只是客戶希望", async () => {
    const { workspace, token, dealA, dealB, beforeB } = await secondMeetingSetup();
    const seen: DraftRequest[] = [];
    const app = appWithPlan(secondMeetingPlan(dealA.dealId), seen);

    const second = await createDraft(app, token, "rec_ctx_meeting2", BRAND_QINGHE);

    expect(seen).toHaveLength(1);
    const contextA = seen[0]?.deals?.find((deal) => deal.dealId === dealA.dealId);
    // 最新在前；已確認與客戶希望分得開（三店是希望，不是確認），且附 factId 供 #539 判斷同件。
    expect(contextA?.facts?.every((item) => typeof item.factId === "string" && item.factId.length > 0)).toBe(true);
    expect(contextA?.facts?.map(({ text, state }) => ({ text, state }))).toEqual([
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

  it("同一場草稿請求重送：回同一份草稿，只叫一次模型，商機事實不增加", async () => {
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
    expect(contextA?.facts?.map(({ text, state }) => ({ text, state }))).toEqual(
      expect.arrayContaining([{ text: "五店同月", state: "confirmed" }]),
    );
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
    // 希望轉確認後以確認時間排到最新，不再停在原本建立的舊位置。
    expect(contextA?.facts?.map(({ text, state }) => ({ text, state }))).toEqual([
      { text: THREE_STORES, state: "confirmed" },
      { text: PAUSED, state: "confirmed" },
      { text: FIVE_STORES, state: "confirmed" },
    ]);
  });

  it("猜不到商機就停在未歸案：不把事實掛到別案", async () => {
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

  it("手機沒帶品牌：全部商機連同各自事實都在，仍只寫這一案", async () => {
    const { token, dealA, dealB } = await secondMeetingSetup();
    const seen: DraftRequest[] = [];
    const app = appWithPlan({ ...FIXED_DRAFT_PLAN, brandId: BRAND_QINGHE, dealId: dealA.dealId, customerHopes: [] }, seen);

    const draft = await createDraft(app, token, "rec_ctx_no_brand", "");

    expect(seen[0]?.deals?.map((deal) => deal.dealId)).toEqual([dealA.dealId, dealB.dealId]);
    expect(seen[0]?.deals?.find((deal) => deal.dealId === dealA.dealId)?.facts?.map(({ text, state }) => ({ text, state }))).toEqual([
      { text: PAUSED, state: "confirmed" },
      { text: FIVE_STORES, state: "confirmed" },
      { text: THREE_STORES, state: "customer_hope" },
    ]);
    expect(seen[0]?.deals?.find((deal) => deal.dealId === dealB.dealId)?.facts).toEqual([]);
    expect(draft.dealId).toBe(dealA.dealId);
  });
});

describe("答案更新與排序（票 #59 回歸）", () => {
  const brandPaths = [
    { label: "指定品牌", brandId: BRAND_QINGHE },
    { label: "省略品牌", brandId: undefined },
  ] as const;

  for (const { label, brandId } of brandPaths) {
    it(`${label}：原題改答保留在最新十筆內，重送與晚到不覆蓋也不重複`, async () => {
      const fixture = await firstMeeting(brandId, "rec_ctx_latest_first");
      const { workspace, token, app, deal, firstDraft } = fixture;

      const original = await answerPending(app, token, workspace, firstDraft, ORIGINAL_KEY, THREE_STORES, "cm_ctx_latest_three");
      expect(original.body.status).toBe("RECEIPT_STATUS_APPLIED");
      for (const [index, detail] of DETAILS.entries()) {
        const answered = await answerPending(
          app,
          token,
          workspace,
          firstDraft,
          `detail_${index + 1}`,
          detail,
          `cm_ctx_latest_detail_${index + 1}`,
        );
        expect(answered.body.status).toBe("RECEIPT_STATUS_APPLIED");
      }

      const updated = await answerPending(app, token, workspace, firstDraft, ORIGINAL_KEY, FIVE_STORES, "cm_ctx_latest_five", "2");
      expect(updated.body.status).toBe("RECEIPT_STATUS_APPLIED");
      expect(updated.body.revision).toBe("3");
      const paused = await answerPending(app, token, workspace, firstDraft, PAUSE_KEY, PAUSED, "cm_ctx_latest_pause");
      expect(paused.body.status).toBe("RECEIPT_STATUS_APPLIED");

      const beforeRetries = JSON.stringify(await snapshotOf(app, token, deal.dealId));
      const replayed = await answerPending(app, token, workspace, firstDraft, ORIGINAL_KEY, FIVE_STORES, "cm_ctx_latest_five", "2");
      expect(replayed.body.status).toBe("RECEIPT_STATUS_APPLIED");
      expect(replayed.body.revision).toBe(updated.body.revision);
      const late = await answerPending(app, token, workspace, firstDraft, ORIGINAL_KEY, THREE_STORES, "cm_ctx_latest_late", "2");
      expect(late.body.status).toBe("RECEIPT_STATUS_CONFLICT");
      expect(late.body.conflicts[0]?.serverRevision).toBe("3");
      expect(JSON.stringify(await snapshotOf(app, token, deal.dealId))).toBe(beforeRetries);

      const facts = (await snapshotOf(app, token, deal.dealId)).facts ?? [];
      expect(facts).toHaveLength(1 + DETAILS.length + 1);
      expect(facts.filter((fact) => fact.text === FIVE_STORES)).toHaveLength(1);
      expect(facts.some((fact) => fact.text === THREE_STORES)).toBe(false);
      expect(facts.filter((fact) => fact.text === PAUSED)).toHaveLength(1);

      const seen: DraftRequest[] = [];
      const next = appWithPlan(secondMeetingPlan(deal.dealId), seen);
      const second = await postDraft(next, token, "rec_ctx_latest_next", brandId, "請依上次結論整理。");
      expect(second.dealId).toBe(deal.dealId);
      expect(seen).toHaveLength(1);
      const context = seen[0]?.deals?.find((candidate) => candidate.dealId === deal.dealId);
      expect(context?.facts?.map(({ text, state }) => ({ text, state }))).toEqual(
        [PAUSED, FIVE_STORES, ...DETAILS.slice(1).reverse()].map((text) => ({ text, state: "confirmed" })),
      );
    });

    it(`${label}：中間插入四店後改原題，最新順序是暫緩、五店、四店`, async () => {
      const fixture = await firstMeeting(brandId, "rec_ctx_order_first");
      const { workspace, token, app, deal, firstDraft } = fixture;

      const original = await answerPending(app, token, workspace, firstDraft, ORIGINAL_KEY, THREE_STORES, "cm_ctx_order_three");
      expect(original.body.status).toBe("RECEIPT_STATUS_APPLIED");
      const four = await answerPending(app, token, workspace, firstDraft, FOUR_KEY, FOUR_STORES, "cm_ctx_order_four");
      expect(four.body.status).toBe("RECEIPT_STATUS_APPLIED");
      const updated = await answerPending(app, token, workspace, firstDraft, ORIGINAL_KEY, FIVE_STORES, "cm_ctx_order_five", "2");
      expect(updated.body.status).toBe("RECEIPT_STATUS_APPLIED");
      const paused = await answerPending(app, token, workspace, firstDraft, PAUSE_KEY, PAUSED, "cm_ctx_order_pause");
      expect(paused.body.status).toBe("RECEIPT_STATUS_APPLIED");

      const beforeRetries = JSON.stringify(await snapshotOf(app, token, deal.dealId));
      const replayed = await answerPending(app, token, workspace, firstDraft, ORIGINAL_KEY, FIVE_STORES, "cm_ctx_order_five", "2");
      expect(replayed.body.status).toBe("RECEIPT_STATUS_APPLIED");
      expect(replayed.body.revision).toBe(updated.body.revision);
      const late = await answerPending(app, token, workspace, firstDraft, ORIGINAL_KEY, THREE_STORES, "cm_ctx_order_late", "2");
      expect(late.body.status).toBe("RECEIPT_STATUS_CONFLICT");
      expect(JSON.stringify(await snapshotOf(app, token, deal.dealId))).toBe(beforeRetries);

      const facts = (await snapshotOf(app, token, deal.dealId)).facts ?? [];
      expect(facts).toHaveLength(3);
      expect(facts.map((fact) => fact.text).sort()).toEqual([PAUSED, FIVE_STORES, FOUR_STORES].sort());

      const seen: DraftRequest[] = [];
      const next = appWithPlan(secondMeetingPlan(deal.dealId), seen);
      const second = await postDraft(next, token, "rec_ctx_order_next", brandId, "請依上次結論整理。");
      expect(second.dealId).toBe(deal.dealId);
      expect(seen).toHaveLength(1);
      const context = seen[0]?.deals?.find((candidate) => candidate.dealId === deal.dealId);
      expect(context?.facts?.map(({ text, state }) => ({ text, state }))).toEqual([
        { text: PAUSED, state: "confirmed" },
        { text: FIVE_STORES, state: "confirmed" },
        { text: FOUR_STORES, state: "confirmed" },
      ]);
    });
  }
});


describe("更新狀況套用後的下一場草稿（票 #223）", () => {
  async function createSuggestion(
    app: App,
    token: string,
    dealId: string,
    text: string,
    clientMutationId: string,
  ): Promise<{ suggestionId: string }> {
    const result = await call<{ suggestionId: string; status: string }>(
      app,
      "POST",
      `/v1/deals/${dealId}/update-suggestions`,
      { token, json: { text, clientMutationId } },
    );
    expect(result.status).toBe(201);
    return result.body;
  }

  async function applySuggestion(
    app: App,
    token: string,
    workspace: string,
    dealId: string,
    suggestionId: string,
    clientMutationId: string,
  ): Promise<void> {
    const result = await call<{ receipt: { status: string } }>(
      app,
      "POST",
      `/v1/deals/${dealId}/update-suggestions/${suggestionId}/apply`,
      {
        token,
        json: {
          mutation: { workspaceId: workspace, clientMutationId, entityId: suggestionId, baseRevision: "0" },
        },
      },
    );
    expect(result.status).toBe(200);
    expect(result.body.receipt.status).toBe("RECEIPT_STATUS_APPLIED");
  }

  it("票上例子走一次：下一場草稿模型輸入讀得到暫緩，看不到錯案的內容", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const setup = makeApp();
    const dealA = await createDeal(setup, token, workspace, "cm_ctx_apply_deal_a", "五店擴點");
    const dealB = await createDeal(setup, token, workspace, "cm_ctx_apply_deal_b", "品牌官網改版");
    const seedA = appWithPlan({
      ...FIXED_DRAFT_PLAN,
      brandId: BRAND_QINGHE,
      dealId: dealA.dealId,
      customerHopes: [{ text: "目前三店", sourceRef: { startMs: 0, endMs: 500, excerpt: "目前三店" } }],
    });
    await createDraft(seedA, token, "rec_ctx_apply_a", BRAND_QINGHE);
    const seedB = appWithPlan({
      ...FIXED_DRAFT_PLAN,
      brandId: BRAND_QINGHE,
      dealId: dealB.dealId,
      customerHopes: [{ text: "錯案機密內容", sourceRef: { startMs: 0, endMs: 500, excerpt: "錯案機密內容" } }],
    });
    await createDraft(seedB, token, "rec_ctx_apply_b", BRAND_QINGHE);

    const quote = "林經理剛來電，說本季先暫緩";
    const updateApp = makeApp({
      providers: createFakeProviders({
        llm: { dealUpdate: () => ({ items: [{ kind: "add_fact", text: "本季先暫緩", quote }] }) },
      }),
    });
    const created = await createSuggestion(updateApp, token, dealA.dealId, quote, "cm_ctx_apply_create");
    await applySuggestion(updateApp, token, workspace, dealA.dealId, created.suggestionId, "cm_ctx_apply_apply");

    const seen: DraftRequest[] = [];
    const next = appWithPlan(secondMeetingPlan(dealA.dealId), seen);
    await createDraft(next, token, "rec_ctx_apply_next", BRAND_QINGHE);
    const contextA = seen[0]?.deals?.find((deal) => deal.dealId === dealA.dealId);
    const contextB = seen[0]?.deals?.find((deal) => deal.dealId === dealB.dealId);
    expect(contextA?.facts?.map(({ text, state }) => ({ text, state }))).toContainEqual({ text: "本季先暫緩", state: "confirmed" });
    expect(contextA?.facts?.some((fact) => fact.text === "錯案機密內容")).toBe(false);
    expect(contextB?.facts?.some((fact) => fact.text === "本季先暫緩")).toBe(false);
    expect(contextB?.facts?.some((fact) => fact.text === "錯案機密內容")).toBe(true);
  });

  it("取代很久以前的案情：在下一場草稿最新清單算最新，不會被擠出上限", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const setup = makeApp();
    const deal = await createDeal(setup, token, workspace, "cm_ctx_apply_old_deal", "五店擴點");
    const hopes = Array.from({ length: 11 }, (_, index) => ({
      text: `舊事實${index}`,
      sourceRef: { startMs: index * 1000, endMs: index * 1000 + 500, excerpt: `舊事實${index}` },
    }));
    const seedApp = appWithPlan({ ...FIXED_DRAFT_PLAN, brandId: BRAND_QINGHE, dealId: deal.dealId, customerHopes: hopes });
    const seeded = await createDraft(seedApp, token, "rec_ctx_apply_old_seed", BRAND_QINGHE);
    const oldFact = seeded.brandFacts.find((fact) => fact.text === "舊事實0");
    expect(oldFact).toBeDefined();
    expect(seeded.brandFacts).toHaveLength(11);

    const quote = "三店改五店";
    const updateApp = makeApp({
      providers: createFakeProviders({
        llm: {
          dealUpdate: () => ({
            items: [
              {
                kind: "replace_fact",
                factId: oldFact?.brandFactId,
                text: "最新取代內容",
                quote,
              },
            ],
          }),
        },
      }),
    });
    const created = await createSuggestion(updateApp, token, deal.dealId, quote, "cm_ctx_apply_old_create");
    await applySuggestion(updateApp, token, workspace, deal.dealId, created.suggestionId, "cm_ctx_apply_old_apply");

    const seen: DraftRequest[] = [];
    const next = appWithPlan(secondMeetingPlan(deal.dealId), seen);
    await createDraft(next, token, "rec_ctx_apply_old_next", BRAND_QINGHE);
    const context = seen[0]?.deals?.find((candidate) => candidate.dealId === deal.dealId);
    expect(context?.facts).toHaveLength(10);
    expect(context?.facts?.[0]).toMatchObject({ text: "最新取代內容", state: "customer_hope" });
    expect(context?.facts?.some((fact) => fact.text === "舊事實0")).toBe(false);
  });

  it("取代後再補答：內容以補答為準、業務補充來源清掉，且排到最新", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const setup = makeApp();
    const deal = await createDeal(setup, token, workspace, "cm_ctx_replace_answer_deal", "五店擴點");
    const seedApp = appWithPlan({
      ...FIXED_DRAFT_PLAN,
      brandId: BRAND_QINGHE,
      dealId: deal.dealId,
      customerHopes: [],
    });
    const draft = await createDraft(seedApp, token, "rec_ctx_replace_answer", BRAND_QINGHE);
    const first = await answerPending(setup, token, workspace, draft, "budget_owner", "第一次答案", "cm_ctx_reanswer_first");
    expect(first.body.status).toBe("RECEIPT_STATUS_APPLIED");
    const firstSnapshot = await snapshotOf(setup, token, deal.dealId);
    const fact = firstSnapshot.facts.find((item) => item.text === "第一次答案");
    if (fact === undefined) throw new Error("missing first fact");
    const quote = "改成取代";
    const updateApp = makeApp({
      providers: createFakeProviders({
        llm: {
          dealUpdate: () => ({
            items: [{ kind: "replace_fact", factId: fact.brandFactId, text: "取代後的內容", quote }],
          }),
        },
      }),
    });
    const created = await createSuggestion(updateApp, token, deal.dealId, quote, "cm_ctx_reanswer_replace");
    await applySuggestion(updateApp, token, workspace, deal.dealId, created.suggestionId, "cm_ctx_reanswer_apply");
    await new Promise((resolve) => setTimeout(resolve, 5));
    const second = await answerPending(setup, token, workspace, draft, "quant_target", "後來的新事實", "cm_ctx_reanswer_second");
    expect(second.body.status).toBe("RECEIPT_STATUS_APPLIED");
    await new Promise((resolve) => setTimeout(resolve, 5));
    const again = await answerPending(
      setup,
      token,
      workspace,
      draft,
      "budget_owner",
      "補答後的最新內容",
      "cm_ctx_reanswer_again",
      "2",
    );
    expect(again.body.status).toBe("RECEIPT_STATUS_APPLIED");
    const after = await snapshotOf(setup, token, deal.dealId);
    const updated = after.facts.find((item) => item.brandFactId === fact.brandFactId);
    expect(updated?.text).toBe("補答後的最新內容");
    expect(updated?.state).toBe("BRAND_FACT_STATE_CONFIRMED");
    expect(updated?.source).toBeUndefined();
    expect(updated?.laterUntil).toBeUndefined();
    expect(updated?.revision).toBe("3");

    const seen: DraftRequest[] = [];
    const next = appWithPlan(secondMeetingPlan(deal.dealId), seen);
    await createDraft(next, token, "rec_ctx_reanswer_next", BRAND_QINGHE);
    const context = seen[0]?.deals?.find((candidate) => candidate.dealId === deal.dealId);
    expect(context?.facts?.map(({ text, state }) => ({ text, state }))).toEqual([
      { text: "補答後的最新內容", state: "confirmed" },
      { text: "後來的新事實", state: "confirmed" },
    ]);
  });
});

describe("下一場草稿帶上這一案「以後別推這類」的已刪待辦（票 #280）", () => {
  it("只帶這一案、只有這個原因：內容＋原因、最新在前、最多 10 筆；別案與其他原因都不混入", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const setup = makeApp();
    const dealA = await createDeal(setup, token, workspace, "cm_ctx_reason_deal_a", "五店擴點", BRAND_QINGHE);
    const dealB = await createDeal(setup, token, workspace, "cm_ctx_reason_deal_b", "品牌官網改版", BRAND_QINGHE);

    const dontSuggestTexts = Array.from({ length: 12 }, (_, index) => `D${index}`);
    const alreadyText = "A_ALREADY";
    const earlyText = "A_EARLY";
    const otherDealText = "B_DONT";
    const planA: DraftPlan = {
      ...FIXED_DRAFT_PLAN,
      brandId: BRAND_QINGHE,
      dealId: dealA.dealId,
      customerHopes: [],
      todos: [...dontSuggestTexts, alreadyText, earlyText].map((text) => ({ text })),
    };
    const planB: DraftPlan = {
      ...FIXED_DRAFT_PLAN,
      brandId: BRAND_QINGHE,
      dealId: dealB.dealId,
      customerHopes: [],
      todos: [{ text: otherDealText }],
    };
    const draftA = await createDraft(appWithPlan(planA), token, "rec_ctx_reason_a", BRAND_QINGHE);
    const draftB = await createDraft(appWithPlan(planB), token, "rec_ctx_reason_b", BRAND_QINGHE);
    const todoA = new Map(draftA.todos.map((todo) => [todo.text, todo]));
    const todoB = new Map(draftB.todos.map((todo) => [todo.text, todo]));

    let now = Date.now();
    const removeApp = makeApp({ now: () => now });
    const remove = async (todo: (typeof draftA.todos)[number], clientMutationId: string, reason: string) => {
      now += 1_000;
      const result = await call<ReceiptJson>(removeApp, "POST", `/v1/todos/${todo.todoId}/actions`, {
        token,
        json: {
          mutation: {
            workspace_id: workspace,
            client_mutation_id: clientMutationId,
            entity_id: todo.todoId,
            base_revision: todo.revision,
          },
          kind: "TODO_ACTION_KIND_REMOVE",
          removal_reason: reason,
        },
      });
      expect(result.status).toBe(200);
      expect(result.body.status).toBe("RECEIPT_STATUS_APPLIED");
    };

    // 建立順序是 D0…D11，但先刪 D11、最後才刪 D0：最新的是 D0，不能用 rowid 順序冒充。
    for (let index = 11; index >= 0; index -= 1) {
      const todo = todoA.get(`D${index}`);
      if (!todo) throw new Error(`缺少待辦 D${index}`);
      await remove(todo, `cm_ctx_reason_d${index}`, "SUPPRESSION_REASON_DONT_SUGGEST_THIS_KIND");
    }
    // 其他兩種原因更晚才刪，但只存不進模型的不要再建議。
    await remove(todoA.get(alreadyText)!, "cm_ctx_reason_already", "SUPPRESSION_REASON_ALREADY_HANDLED");
    await remove(todoA.get(earlyText)!, "cm_ctx_reason_early", "SUPPRESSION_REASON_TOO_EARLY");
    await remove(todoB.get(otherDealText)!, "cm_ctx_reason_b", "SUPPRESSION_REASON_DONT_SUGGEST_THIS_KIND");

    const seen: DraftRequest[] = [];
    await createDraft(appWithPlan(secondMeetingPlan(dealA.dealId), seen), token, "rec_ctx_reason_next", BRAND_QINGHE);
    expect(seen).toHaveLength(1);
    const contextA = seen[0]?.deals?.find((deal) => deal.dealId === dealA.dealId);
    const contextB = seen[0]?.deals?.find((deal) => deal.dealId === dealB.dealId);

    expect(contextA?.dismissedTodos).toEqual(
      dontSuggestTexts.slice(0, 10).map((text) => ({ text, reason: "dont_suggest_this_kind" })),
    );
    expect(contextB?.dismissedTodos).toEqual([{ text: otherDealText, reason: "dont_suggest_this_kind" }]);
    const aJson = JSON.stringify(contextA?.dismissedTodos);
    expect(aJson).not.toContain(otherDealText);
    expect(aJson).not.toContain(alreadyText);
    expect(aJson).not.toContain(earlyText);
    expect(aJson).not.toContain("D10");
    expect(aJson).not.toContain("D11");
  });
});
