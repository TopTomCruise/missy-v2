import { env, runInDurableObject } from "cloudflare:test";
import { describe, expect, it } from "vitest";

import { migrate, SCHEMA_VERSION, type SqlExecutor } from "../src/migrations";
import { createFakeProviders } from "../src/providers/index";
import { FIXED_DRAFT_PLAN, type DraftPlan } from "../src/providers/llm";
import {
  BRAND_QINGHE,
  call,
  createDeal,
  makeApp,
  storageContains,
  tokenFor,
  uniqueWorkspace,
  type BrandFactMutationResultJson,
  type DealJson,
  type DealSnapshotJson,
  type DraftJson,
} from "./support";

const LONG_QUOTE_A =
  "我們希望北區五間直營門市可以在明年三月底以前同一個月份一起完成 POS 系統切換與教育訓練，不然總部對帳會很麻煩而且店長也會抱怨。";
const LONG_QUOTE_B =
  "我跟總部主管再確認過了，目前決定先不要一次開五間店，改成三間旗艦店先上線試營運一個月，穩定之後再把另外兩間接進去。";

function appWithPlan(plan: DraftPlan): ReturnType<typeof makeApp> {
  return makeApp({ providers: createFakeProviders({ llm: { plan } }) });
}

async function createDraftAt(
  app: ReturnType<typeof makeApp>,
  token: string,
  recordingId: string,
  startedAt: string,
  brandId = BRAND_QINGHE,
  text = LONG_QUOTE_A,
): Promise<DraftJson> {
  const res = await call<DraftJson>(app, "POST", `/v1/recordings/${recordingId}/draft`, {
    token,
    json: {
      brandId,
      startedAt,
      timezone: "Asia/Taipei",
      durationMs: "60000",
      segmentCount: 1,
      transcript: [
        { speakerLabel: "客戶", startMs: "120000", endMs: "135000", text },
      ],
    },
  });
  expect(res.status).toBe(201);
  return res.body;
}

async function undoCareItem(
  app: ReturnType<typeof makeApp>,
  token: string,
  workspace: string,
  draftId: string,
  baseRevision: string,
  factId: string,
  clientMutationId: string,
) {
  return call<{
    receipt: { status: string; currentRevision: string };
    facts?: Array<{ brandFactId: string; text: string; state: string; source?: { quote: string; draftId: string }; sources?: Array<{ quote: string; draftId: string }> }>;
  }>(app, "POST", `/v1/drafts/${draftId}/auto-actions/undo`, {
    token,
    json: {
      mutation: { workspaceId: workspace, clientMutationId, entityId: draftId, baseRevision },
      scope: "DRAFT_AUTO_UNDO_SCOPE_CARE_ITEM",
      itemId: factId,
    },
  });
}

async function setupDeal(): Promise<{ workspace: string; token: string; deal: DealJson; app: ReturnType<typeof makeApp> }> {
  const workspace = uniqueWorkspace();
  const token = await tokenFor(workspace);
  const app = appWithPlan(FIXED_DRAFT_PLAN);
  const deal = await createDeal(app, token, workspace, "cm_care_deal", "五店擴點");
  return { workspace, token, deal, app };
}

describe("客戶在意的事：短標題、合併、復原、刪除與完整原話（票 #539）", () => {
  it("新會議講到同一件換說法：還是原本那張、標題不變、多一筆完整原話出處（含超過 60 字）", async () => {
    const { token, deal } = await setupDeal();
    const d1 = await createDraftAt(
      appWithPlan({
        ...FIXED_DRAFT_PLAN,
        dealId: deal.dealId,
        customerHopes: [{ text: "五店同月上線", change: "new", sourceRef: { startMs: 120_000, endMs: 135_000, excerpt: LONG_QUOTE_A } }],
      }),
      token,
      "rec_care_same_1",
      "2026-12-20T02:00:00.000Z",
    );
    const factId = d1.brandFacts?.[0]?.brandFactId ?? "";
    expect(factId).not.toBe("");

    await createDraftAt(
      appWithPlan({
        ...FIXED_DRAFT_PLAN,
        dealId: deal.dealId,
        customerHopes: [{ text: "五間門市一起開", matchFactId: factId, change: "same", sourceRef: { startMs: 120_000, endMs: 135_000, excerpt: LONG_QUOTE_B } }],
      }),
      token,
      "rec_care_same_2",
      "2026-12-21T02:00:00.000Z",
      BRAND_QINGHE,
      LONG_QUOTE_B,
    );

    const snap = await call<DealSnapshotJson>(appWithPlan(FIXED_DRAFT_PLAN), "GET", `/v1/deals/${deal.dealId}`, { token });
    expect(snap.body.facts).toHaveLength(1);
    const fact = snap.body.facts![0]!;
    expect(fact.brandFactId).toBe(factId);
    expect(fact.text).toBe("五店同月上線");
    expect(fact.sources).toHaveLength(2);
    expect(fact.sources![0]?.quote).toBe(LONG_QUOTE_B);
    expect(fact.sources![0]?.endMs).toBe("135000");
    expect(fact.sources![1]?.quote).toBe(LONG_QUOTE_A);
  });

  it("改變心意：換成最新短話、舊出處留著；按復原回到合併前；重送冪等", async () => {
    const { workspace, token, deal } = await setupDeal();
    const d1 = await createDraftAt(
      appWithPlan({
        ...FIXED_DRAFT_PLAN,
        dealId: deal.dealId,
        customerHopes: [{ text: "五店同月上線", change: "new", sourceRef: { startMs: 120_000, endMs: 135_000, excerpt: LONG_QUOTE_A } }],
      }),
      token,
      "rec_care_upd_1",
      "2026-12-20T02:00:00.000Z",
    );
    const factId = d1.brandFacts![0]!.brandFactId;

    const d2 = await createDraftAt(
      appWithPlan({
        ...FIXED_DRAFT_PLAN,
        dealId: deal.dealId,
        customerHopes: [{ text: "改為三店先上線", matchFactId: factId, change: "updated", sourceRef: { startMs: 120_000, endMs: 135_000, excerpt: LONG_QUOTE_B } }],
      }),
      token,
      "rec_care_upd_2",
      "2026-12-21T02:00:00.000Z",
      BRAND_QINGHE,
      LONG_QUOTE_B,
    );

    const beforeUndo = await call<DealSnapshotJson>(appWithPlan(FIXED_DRAFT_PLAN), "GET", `/v1/deals/${deal.dealId}`, { token });
    expect(beforeUndo.body.facts).toHaveLength(1);
    expect(beforeUndo.body.facts![0]!.text).toBe("改為三店先上線");
    expect(beforeUndo.body.facts![0]!.sources).toHaveLength(2);
    expect(d2.autoActions?.some((a) => a.kind === "DRAFT_AUTO_ACTION_KIND_CARE_ITEM" && a.itemId === factId)).toBe(true);

    const undone = await undoCareItem(appWithPlan(FIXED_DRAFT_PLAN), token, workspace, d2.draftId, d2.revision, factId, "cm_care_undo_1");
    expect(undone.status).toBe(200);
    expect(undone.body.receipt.status).toBe("RECEIPT_STATUS_APPLIED");
    expect(undone.body.facts?.[0]?.text).toBe("五店同月上線");
    expect(undone.body.facts?.[0]?.sources).toHaveLength(1);

    const replay = await undoCareItem(appWithPlan(FIXED_DRAFT_PLAN), token, workspace, d2.draftId, d2.revision, factId, "cm_care_undo_1");
    expect(replay.body).toEqual(undone.body);

    const afterUndo = await call<DealSnapshotJson>(appWithPlan(FIXED_DRAFT_PLAN), "GET", `/v1/deals/${deal.dealId}`, { token });
    expect(afterUndo.body.facts).toHaveLength(1);
    expect(afterUndo.body.facts![0]!.brandFactId).toBe(factId);
    expect(afterUndo.body.facts![0]!.text).toBe("五店同月上線");
    expect(afterUndo.body.facts![0]!.state).toBe("BRAND_FACT_STATE_CUSTOMER_HOPE");
    expect(afterUndo.body.facts![0]!.sources).toHaveLength(1);
    expect(afterUndo.body.facts![0]!.source?.quote).toBe(LONG_QUOTE_A);
  });

  it("看起來像其實不同件、沒把握或跨商機假 id：各自一張，不合錯", async () => {
    const { workspace, token, deal, app } = await setupDeal();
    const otherDeal = await createDeal(app, token, workspace, "cm_care_deal_2", "官網改版");
    const otherDraft = await createDraftAt(
      appWithPlan({
        ...FIXED_DRAFT_PLAN,
        dealId: otherDeal.dealId,
        customerHopes: [{ text: "官網含會員積點", change: "new", sourceRef: { startMs: 1000, endMs: 5000, excerpt: "官網希望含會員積點" } }],
      }),
      token,
      "rec_care_other_1",
      "2026-12-20T01:00:00.000Z",
    );
    const otherFactId = otherDraft.brandFacts![0]!.brandFactId;

    await createDraftAt(
      appWithPlan({
        ...FIXED_DRAFT_PLAN,
        dealId: deal.dealId,
        customerHopes: [
          { text: "希望含會員積點", matchFactId: otherFactId, change: "same", sourceRef: { startMs: 1000, endMs: 5000, excerpt: "跨案不能合" } },
          { text: "沒把握的另一件事", change: "new", sourceRef: { startMs: 6000, endMs: 9000, excerpt: "這件看起來像但不同" } },
        ],
      }),
      token,
      "rec_care_sep_1",
      "2026-12-21T01:00:00.000Z",
    );

    const snap = await call<DealSnapshotJson>(app, "GET", `/v1/deals/${deal.dealId}`, { token });
    expect(snap.body.facts).toHaveLength(2);
    const otherSnap = await call<DealSnapshotJson>(app, "GET", `/v1/deals/${otherDeal.dealId}`, { token });
    expect(otherSnap.body.facts).toHaveLength(1);
    expect(otherSnap.body.facts![0]!.sources).toHaveLength(1);
  });

  it("已稍後的卡合併後仍維持稍後；合併後使用者改狀態再按復原，不蓋掉並回衝突", async () => {
    const { workspace, token, deal, app } = await setupDeal();
    const d1 = await createDraftAt(
      appWithPlan({
        ...FIXED_DRAFT_PLAN,
        dealId: deal.dealId,
        customerHopes: [{ text: "五店同月上線", change: "new", sourceRef: { startMs: 1000, endMs: 5000, excerpt: LONG_QUOTE_A } }],
      }),
      token,
      "rec_care_snooze_1",
      "2026-12-20T02:00:00.000Z",
    );
    const factId = d1.brandFacts![0]!.brandFactId;
    const laterUntil = "2027-01-10T01:00:00.000Z";
    const snoozed = await call<BrandFactMutationResultJson>(app, "POST", `/v1/facts/${factId}/actions`, {
      token,
      json: {
        mutation: { workspaceId: workspace, clientMutationId: "cm_sn_1", entityId: factId, baseRevision: "1" },
        kind: "BRAND_FACT_ACTION_KIND_SNOOZE",
        laterUntil,
      },
    });
    expect(snoozed.status).toBe(200);

    const d2 = await createDraftAt(
      appWithPlan({
        ...FIXED_DRAFT_PLAN,
        dealId: deal.dealId,
        customerHopes: [{ text: "改為三店先上線", matchFactId: factId, change: "updated", sourceRef: { startMs: 2000, endMs: 6000, excerpt: LONG_QUOTE_B } }],
      }),
      token,
      "rec_care_snooze_2",
      "2026-12-21T02:00:00.000Z",
    );
    const afterMerge = await call<DealSnapshotJson>(app, "GET", `/v1/deals/${deal.dealId}`, { token });
    expect(afterMerge.body.facts![0]!.laterUntil).toBe("2027-01-10T01:00:00Z");

    // 合併後使用者按下改成已確認（代表人後面動過這張卡）。
    const promoted = await call<BrandFactMutationResultJson>(app, "POST", `/v1/facts/${factId}/actions`, {
      token,
      json: {
        mutation: { workspaceId: workspace, clientMutationId: "cm_pr_1", entityId: factId, baseRevision: afterMerge.body.facts![0]!.revision },
        kind: "BRAND_FACT_ACTION_KIND_PROMOTE_TO_CONFIRMED",
      },
    });
    expect(promoted.status).toBe(200);

    const undoConflict = await undoCareItem(app, token, workspace, d2.draftId, d2.revision, factId, "cm_undo_after_human");
    expect(undoConflict.body.receipt.status).toBe("RECEIPT_STATUS_CONFLICT");

    const finalSnap = await call<DealSnapshotJson>(app, "GET", `/v1/deals/${deal.dealId}`, { token });
    expect(finalSnap.body.facts![0]!.state).toBe("BRAND_FACT_STATE_CONFIRMED");
    expect(finalSnap.body.facts![0]!.text).toBe("改為三店先上線");
    expect(finalSnap.body.facts![0]!.sources).toHaveLength(2);
  });

  it("兩場會議先後到達順序相反：張數、出處與最新說法完全一致", async () => {
    const first = await setupDeal();
    const f1 = await createDraftAt(
      appWithPlan({ ...FIXED_DRAFT_PLAN, dealId: first.deal.dealId, customerHopes: [{ text: "五店同月上線", change: "new", sourceRef: { startMs: 1000, endMs: 5000, excerpt: LONG_QUOTE_A } }] }),
      first.token,
      "rec_ord_a",
      "2026-12-20T02:00:00.000Z",
    );
    await createDraftAt(
      appWithPlan({ ...FIXED_DRAFT_PLAN, dealId: first.deal.dealId, customerHopes: [{ text: "改為三店先上線", matchFactId: f1.brandFacts![0]!.brandFactId, change: "updated", sourceRef: { startMs: 1000, endMs: 5000, excerpt: LONG_QUOTE_B } }] }),
      first.token,
      "rec_ord_b",
      "2026-12-21T02:00:00.000Z",
    );

    const second = await setupDeal();
    const s2 = await createDraftAt(
      appWithPlan({ ...FIXED_DRAFT_PLAN, dealId: second.deal.dealId, customerHopes: [{ text: "改為三店先上線", change: "new", sourceRef: { startMs: 1000, endMs: 5000, excerpt: LONG_QUOTE_B } }] }),
      second.token,
      "rec_ord_b",
      "2026-12-21T02:00:00.000Z",
    );
    await createDraftAt(
      appWithPlan({ ...FIXED_DRAFT_PLAN, dealId: second.deal.dealId, customerHopes: [{ text: "五店同月上線", matchFactId: s2.brandFacts![0]!.brandFactId, change: "updated", sourceRef: { startMs: 1000, endMs: 5000, excerpt: LONG_QUOTE_A } }] }),
      second.token,
      "rec_ord_a",
      "2026-12-20T02:00:00.000Z",
    );

    const snap1 = await call<DealSnapshotJson>(first.app, "GET", `/v1/deals/${first.deal.dealId}`, { token: first.token });
    const snap2 = await call<DealSnapshotJson>(second.app, "GET", `/v1/deals/${second.deal.dealId}`, { token: second.token });
    expect(snap1.body.facts).toHaveLength(1);
    expect(snap2.body.facts).toHaveLength(1);
    expect(snap2.body.facts![0]!.text).toBe(snap1.body.facts![0]!.text);
    expect(snap2.body.facts![0]!.text).toBe("改為三店先上線");
    expect(snap2.body.facts![0]!.sources?.map((s) => s.quote)).toEqual(snap1.body.facts![0]!.sources?.map((s) => s.quote));
  });

  it("刪掉其中一場會議：那一場的出處拿掉，還有別場撐著的卡留著", async () => {
    const { workspace, token, deal, app } = await setupDeal();
    const d1 = await createDraftAt(
      appWithPlan({ ...FIXED_DRAFT_PLAN, dealId: deal.dealId, customerHopes: [{ text: "五店同月上線", change: "new", sourceRef: { startMs: 1000, endMs: 5000, excerpt: LONG_QUOTE_A } }] }),
      token,
      "rec_care_del_1",
      "2026-12-20T02:00:00.000Z",
    );
    const factId = d1.brandFacts![0]!.brandFactId;
    await createDraftAt(
      appWithPlan({ ...FIXED_DRAFT_PLAN, dealId: deal.dealId, customerHopes: [{ text: "改為三店先上線", matchFactId: factId, change: "updated", sourceRef: { startMs: 1000, endMs: 5000, excerpt: LONG_QUOTE_B } }] }),
      token,
      "rec_care_del_2",
      "2026-12-21T02:00:00.000Z",
    );

    // 刪掉第一場（原本建立這張卡片的那一場）：第二場還撐著，卡要留著、第一場原話拿掉！
    const del = await call(app, "POST", "/v1/recordings/rec_care_del_1/private-deletion", {
      token,
      json: { mutation: { workspaceId: workspace, clientMutationId: "cm_del_1", entityId: "rec_care_del_1", baseRevision: "0" } },
    });
    expect(del.status).toBe(200);

    const afterDel = await call<DealSnapshotJson>(app, "GET", `/v1/deals/${deal.dealId}`, { token });
    expect(afterDel.body.facts).toHaveLength(1);
    expect(afterDel.body.facts![0]!.brandFactId).toBe(factId);
    expect(afterDel.body.facts![0]!.text).toBe("改為三店先上線");
    expect(afterDel.body.facts![0]!.sources).toHaveLength(1);
    expect(afterDel.body.facts![0]!.sources![0]!.quote).toBe(LONG_QUOTE_B);
    expect(afterDel.body.facts![0]!.sources![0]!.quote).not.toBe(LONG_QUOTE_A);
  });

  it("重送同一場錄音不會多出一筆出處", async () => {
    const { token, deal } = await setupDeal();
    const app = appWithPlan({
      ...FIXED_DRAFT_PLAN,
      dealId: deal.dealId,
      customerHopes: [{ text: "五店同月上線", change: "new", sourceRef: { startMs: 1000, endMs: 5000, excerpt: LONG_QUOTE_A } }],
    });
    await createDraftAt(app, token, "rec_care_replay", "2026-12-20T02:00:00.000Z");
    const replay = await call<DraftJson>(app, "POST", "/v1/recordings/rec_care_replay/draft", {
      token,
      json: {
        brandId: BRAND_QINGHE,
        startedAt: "2026-12-20T02:00:00.000Z",
        timezone: "Asia/Taipei",
        durationMs: "60000",
        segmentCount: 1,
        transcript: [{ speakerLabel: "客戶", startMs: "1000", endMs: "5000", text: LONG_QUOTE_A }],
      },
    });
    expect(replay.status).toBe(200);
    const snap = await call<DealSnapshotJson>(app, "GET", `/v1/deals/${deal.dealId}`, { token });
    expect(snap.body.facts).toHaveLength(1);
    expect(snap.body.facts![0]!.sources).toHaveLength(1);
  });

  it("使用者自己改過字的卡片：新會議合併只加出處、不動他寫的字，且不可復原蓋掉", async () => {
    const { workspace, token, deal, app } = await setupDeal();
    const d1 = await createDraftAt(
      appWithPlan({ ...FIXED_DRAFT_PLAN, dealId: deal.dealId, customerHopes: [{ text: "五店同月上線", change: "new", sourceRef: { startMs: 1000, endMs: 5000, excerpt: LONG_QUOTE_A } }] }),
      token,
      "rec_care_edit_1",
      "2026-12-20T02:00:00.000Z",
    );
    const factId = d1.brandFacts![0]!.brandFactId;
    const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(workspace));
    await runInDurableObject(stub, (_instance, state) => {
      const sql = state.storage.sql as unknown as SqlExecutor;
      sql.exec(
        `INSERT INTO brand_fact_contribution
           (contribution_id, brand_fact_id, draft_id, deal_id, text, change_kind, source_kind, quote, start_ms, end_ms,
            occurred_at, fact_seq, auto_state, undone_at, created_at)
         VALUES (?, ?, '', ?, ?, 'human_edit', 'business_supplement', ?, 0, 0, ?, 50, 1, NULL, ?)`,
        `supp:${factId}:50`,
        factId,
        deal.dealId,
        "林經理親口改為先上兩店",
        "先上兩店",
        "2026-12-20T05:00:00.000Z",
        "2026-12-20T05:00:00.000Z",
      );
      sql.exec(
        "UPDATE brand_fact SET human_action_seq = 50, revision = revision + 1 WHERE brand_fact_id = ?",
        factId,
      );
    });

    await createDraftAt(
      appWithPlan({ ...FIXED_DRAFT_PLAN, dealId: deal.dealId, customerHopes: [{ text: "改為四店", matchFactId: factId, change: "updated", sourceRef: { startMs: 2000, endMs: 6000, excerpt: LONG_QUOTE_B } }] }),
      token,
      "rec_care_edit_2",
      "2026-12-21T02:00:00.000Z",
    );

    const snap = await call<DealSnapshotJson>(app, "GET", `/v1/deals/${deal.dealId}`, { token });
    expect(snap.body.facts).toHaveLength(1);
    expect(snap.body.facts![0]!.text).toBe("林經理親口改為先上兩店");
    expect(snap.body.facts![0]!.sources).toHaveLength(3);
    expect(snap.body.facts![0]!.sources!.map((s) => s.kind)).toEqual([
      "BRAND_FACT_SOURCE_KIND_MEETING",
      "BRAND_FACT_SOURCE_KIND_BUSINESS_SUPPLEMENT",
      "BRAND_FACT_SOURCE_KIND_MEETING",
    ]);
    expect(snap.body.facts![0]!.source?.kind).toBe("BRAND_FACT_SOURCE_KIND_BUSINESS_SUPPLEMENT");
  });

  it("V42 → V45 升級：舊卡片字和張數不自動改；之後新會議合併可更新，復原回到舊卡原貌", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(workspace));
    const legacyDealId = "deal_legacy539";
    const legacyFactId = "bfact_legacy_539";
    const legacyText = "這是一張升級前就已經存在而且超過二十個字的舊卡片標題不能被改";
    const legacyQuote = "升級前的六十碼摘錄原文";
    const migrated = await runInDurableObject(stub, (_instance, state) => {
      const sql = state.storage.sql as unknown as SqlExecutor;
      const tables = sql.exec("SELECT name FROM sqlite_master WHERE type = 'table'").toArray() as { name: string }[];
      for (const table of tables) sql.exec(`DROP TABLE "${table.name}"`);
      const v42 = migrate(sql, 42);
      sql.exec("INSERT INTO brand (brand_id, display_name, revision, listed, created_at, updated_at) VALUES (?, '晴禾選品', 1, 1, '2026-12-01T00:00:00.000Z', '2026-12-01T00:00:00.000Z')", BRAND_QINGHE);
      sql.exec(
        "INSERT INTO deal (deal_id, brand_id, short_name, stage, revision, created_at, updated_at) VALUES (?, ?, '五店擴點', 1, 1, '2026-12-01T00:00:00.000Z', '2026-12-01T00:00:00.000Z')",
        legacyDealId,
        BRAND_QINGHE,
      );
      sql.exec(
        `INSERT INTO brand_fact (brand_fact_id, draft_id, brand_id, text, pending_id, created_at, deal_id, state, source_json, revision)
         VALUES (?, 'draft_legacy_1', ?, ?, NULL, '2026-12-01T02:00:00.000Z', ?, 2, ?, 1)`,
        legacyFactId,
        BRAND_QINGHE,
        legacyText,
        legacyDealId,
        JSON.stringify({ kind: "BRAND_FACT_SOURCE_KIND_MEETING", draftId: "draft_legacy_1", quote: legacyQuote, startMs: "5000", occurredAt: "2026-12-01T02:00:00Z" }),
      );
      const v45 = migrate(sql);
      const rerun = migrate(sql);
      const row = sql.exec("SELECT text, revision FROM brand_fact WHERE brand_fact_id = ?", legacyFactId).one() as { text: string; revision: number };
      const count = (sql.exec("SELECT COUNT(*) AS n FROM brand_fact").one() as { n: number }).n;
      return { v42, v45, rerun, row, count };
    });

    expect(migrated.v42).toBe(42);
    expect(migrated.v45).toBe(SCHEMA_VERSION);
    expect(migrated.rerun).toBe(SCHEMA_VERSION);
    expect(migrated.count).toBe(1);
    expect(migrated.row).toEqual({ text: legacyText, revision: 1 });

    // 新會議合併更新到舊卡上，再復原回到舊卡原貌。
    const d2 = await createDraftAt(
      appWithPlan({ ...FIXED_DRAFT_PLAN, dealId: legacyDealId, customerHopes: [{ text: "改為三店先上線", matchFactId: legacyFactId, change: "updated", sourceRef: { startMs: 2000, endMs: 6000, excerpt: LONG_QUOTE_B } }] }),
      token,
      "rec_legacy_merge",
      "2026-12-22T02:00:00.000Z",
    );
    const updatedSnap = await call<DealSnapshotJson>(appWithPlan(FIXED_DRAFT_PLAN), "GET", `/v1/deals/${legacyDealId}`, { token });
    expect(updatedSnap.body.facts).toHaveLength(1);
    expect(updatedSnap.body.facts![0]!.text).toBe("改為三店先上線");
    expect(updatedSnap.body.facts![0]!.sources).toHaveLength(2);

    const undone = await undoCareItem(appWithPlan(FIXED_DRAFT_PLAN), token, workspace, d2.draftId, d2.revision, legacyFactId, "cm_legacy_undo");
    expect(undone.body.receipt.status).toBe("RECEIPT_STATUS_APPLIED");
    const restoredSnap = await call<DealSnapshotJson>(appWithPlan(FIXED_DRAFT_PLAN), "GET", `/v1/deals/${legacyDealId}`, { token });
    expect(restoredSnap.body.facts).toHaveLength(1);
    expect(restoredSnap.body.facts![0]!.text).toBe(legacyText);
    expect(restoredSnap.body.facts![0]!.source?.quote).toBe(legacyQuote);
    expect(restoredSnap.body.facts![0]!.sources).toHaveLength(1);
  });
});

async function reviewPair(legacy = false) {
  const ctx = await setupDeal();
  const { deal, token, workspace, app } = ctx;
  async function meeting(n: number, text: string, matchFactId?: string) {
    return createDraftAt(appWithPlan({
      ...FIXED_DRAFT_PLAN, dealId: deal.dealId,
      customerHopes: [{ text, ...(matchFactId ? { matchFactId } : {}), change: matchFactId ? "updated" : "new",
        sourceRef: { startMs: 120000, endMs: 135000, excerpt: text } }],
    }), token, "rec_review_" + n, n === 3 ? new Date().toISOString() : "2026-12-2" + n + "T02:00:00.000Z", BRAND_QINGHE, text);
  }
  const read = async (id = deal.dealId) =>
    (await call<DealSnapshotJson>(app, "GET", "/v1/deals/" + id, { token })).body.facts ?? [];
  const remove = async (n: number) => {
    const entityId = "rec_review_" + n;
    const res = await call(app, "POST", "/v1/recordings/" + entityId + "/private-deletion", {
      token, json: { mutation: { workspaceId: workspace, clientMutationId: "cm_del_review", entityId, baseRevision: "0" } },
    });
    expect(res.status).toBe(200);
  };
  const a = await meeting(1, "五店上線");
  const id = a.brandFacts[0]!.brandFactId;
  if (legacy) {
    // 模擬 V42 卡片，保留原草稿與卡片、沒有 V45 出處列。
    const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(workspace));
    await runInDurableObject(stub, (_, state) => {
      state.storage.sql.exec("DELETE FROM brand_fact_contribution WHERE brand_fact_id = ?", id);
    });
  }
  const b = await meeting(2, "三店上線", id);
  expect((await read())[0]?.sources).toHaveLength(2);
  return { ...ctx, a, b, read, remove, meeting, id };
}

describe("PR #572 高風險退修案例（票 #539）", () => {
  it("舊卡刪除更新場後顯示原標題", async () => {
    const { remove, read } = await reviewPair(true);
    await remove(2);
    const facts = await read();
    expect(facts[0]?.sources?.map((s) => s.quote)).toEqual(["五店上線"]);
    expect(facts[0]?.text).toBe("五店上線");
  });

  it("刪掉原場再復原不能重現已刪原話或已復原的出處", async () => {
    const { app, token, workspace, remove, read, b, id } = await reviewPair();
    await remove(1);
    const result = await undoCareItem(app, token, workspace, b.draftId, b.revision, id, "cm_review_undo");
    if (result.body.receipt.status === "RECEIPT_STATUS_APPLIED") {
      expect((await read()).flatMap((f) => (f.source ? [f.source.quote] : []))).toEqual([]);
    } else expect(result.body.receipt.status).toBe("RECEIPT_STATUS_CONFLICT");
  });

  it.each([1, 2])("改歸第 %i 場只搬該場出處", async (n) => {
    const { app, token, workspace, read, a, b } = await reviewPair();
    const other = await createDeal(app, token, workspace, "cm_review_other", "第二案");
    const d = n === 1 ? a : b;
    const moved = await call(app, "POST", "/v1/drafts/" + d.draftId + "/assignments", {
      token, json: { mutation: { workspaceId: workspace, clientMutationId: "cm_review_move",
        entityId: d.draftId, baseRevision: d.revision }, target: "DRAFT_ASSIGNMENT_TARGET_EXISTING_DEAL", dealId: other.dealId },
    });
    expect(moved.status).toBe(200);
    const ids = async (dealId?: string) => (await read(dealId)).flatMap((f) => f.sources?.map((s) => s.draftId) ?? []);
    expect([await ids(), await ids(other.dealId)]).toEqual([[(n === 1 ? b : a).draftId], [d.draftId]]);
  });

  it("手填待查轉已確認後再合併保留手填文字", async () => {
    const { app, token, workspace, read, a, meeting } = await reviewPair();
    const p = a.pending.find((x) => x.questionKey === "quant_target")!;
    const answer = await call(app, "POST", "/v1/pending/" + p.pendingId + "/answers", {
      token, json: { mutation: { workspaceId: workspace, clientMutationId: "cm_review_answer",
        entityId: p.pendingId, baseRevision: p.revision }, pendingId: p.pendingId,
        kind: "PENDING_ANSWER_KIND_TEXT", text: "去化目標兩成" },
    });
    expect(answer.status).toBe(200);
    const target = (await read()).find((f) => f.text === "去化目標兩成")!;
    await new Promise((resolve) => setTimeout(resolve, 10));
    await meeting(3, "去化目標三成", target.brandFactId);
    expect((await read()).find((f) => f.brandFactId === target.brandFactId)?.text).toBe("去化目標兩成");
  });

  it("合併後重新補答，復原不得覆蓋新答案", async () => {
    const { app, token, workspace, read, a, meeting } = await reviewPair();
    const p = a.pending.find((x) => x.questionKey === "quant_target")!;
    async function answer(text: string, baseRevision: string) {
      const res = await call<{ status: string }>(app, "POST", "/v1/pending/" + p.pendingId + "/answers", {
        token, json: { mutation: { workspaceId: workspace, clientMutationId: "cm_ans_" + baseRevision,
          entityId: p.pendingId, baseRevision }, pendingId: p.pendingId, kind: "PENDING_ANSWER_KIND_TEXT", text },
      });
      expect(res.body.status).toBe("RECEIPT_STATUS_APPLIED");
    }
    await answer("去化目標兩成", p.revision);
    const id = (await read()).find((f) => f.text === "去化目標兩成")!.brandFactId;
    const c = await meeting(3, "去化目標三成", id);
    await answer("去化目標四成", "2");
    const title = async () => (await read()).find((f) => f.brandFactId === id)?.text;
    expect(await title()).toBe("去化目標四成");
    const undo = await undoCareItem(app, token, workspace, c.draftId, c.revision, id, "cm_reanswer_undo");
    expect([undo.body.receipt.status, await title()]).toEqual(["RECEIPT_STATUS_CONFLICT", "去化目標四成"]);
  });

  it("外帳號提供的卡號不會改到原帳號", async () => {
    const { id, read } = await reviewPair();
    const other = await setupDeal();
    const d = await createDraftAt(appWithPlan({ ...FIXED_DRAFT_PLAN, dealId: other.deal.dealId,
      customerHopes: [{ text: "新案", matchFactId: id, change: "updated" }] }),
      other.token, "rec_foreign", "2026-12-25T02:00:00.000Z");
    expect(d.brandFacts).toHaveLength(1);
    expect(d.brandFacts[0]!.brandFactId).not.toBe(id);
    expect((await read())[0]?.sources).toHaveLength(2);
  });

  it("同時送兩場到同一卡，晚場標題和四筆出處都在", async () => {
    const { meeting, read, id } = await reviewPair();
    await Promise.all([meeting(4, "四店上線", id), meeting(5, "六店上線", id)]);
    const facts = await read();
    expect(facts).toHaveLength(1);
    expect(facts[0]?.text).toBe("六店上線");
    expect(facts[0]?.sources?.map((s) => s.quote)).toEqual(["六店上線", "四店上線", "三店上線", "五店上線"]);
  });

  async function reviewAssign(ctx: Awaited<ReturnType<typeof reviewPair>>, d: DraftJson, dealId: string) {
    const moved = await call<{ receipt: { status: string } }>(ctx.app, "POST", "/v1/drafts/" + d.draftId + "/assignments", {
      token: ctx.token,
      json: {
        mutation: { workspaceId: ctx.workspace, clientMutationId: "cm_confirm_review", entityId: d.draftId, baseRevision: d.revision },
        target: "DRAFT_ASSIGNMENT_TARGET_EXISTING_DEAL",
        dealId,
      },
    });
    expect(moved.body.receipt.status).toBe("RECEIPT_STATUS_APPLIED");
  }

  it("確認原本的商機應保留合併結果", async () => {
    const ctx = await reviewPair();
    await reviewAssign(ctx, ctx.b, ctx.deal.dealId);
    expect((await ctx.read()).map((f) => [f.text, f.sources?.length])).toEqual([["三店上線", 2]]);
  });

  it("改歸升級前原場要在新案看得到原場", async () => {
    const ctx = await reviewPair(true);
    const other = await createDeal(ctx.app, ctx.token, ctx.workspace, "cm_rev_other", "新案");
    await reviewAssign(ctx, ctx.a, other.dealId);
    expect((await ctx.read(other.dealId)).map((f) => [f.text, f.source?.quote])).toEqual([["五店上線", "五店上線"]]);
  });

  it("舊卡刪原場再復原不得復活已刪標題", async () => {
    const { app, token, workspace, remove, read, b, id } = await reviewPair(true);
    await remove(1);
    const result = await undoCareItem(app, token, workspace, b.draftId, b.revision, id, "cm_review_undo");
    expect(["RECEIPT_STATUS_APPLIED", "RECEIPT_STATUS_CONFLICT"]).toContain(result.body.receipt.status);
    expect((await read()).map((f) => f.text)).not.toContain("五店上線");
  });

  it.each(["舊卡", "復原", "刪除"])("手填答案 %s 合併保字且移除失效出處", async (mode) => {
    const { app, token, workspace, read, a, meeting } = await reviewPair();
    const p = a.pending.find((x) => x.questionKey === "quant_target")!;
    const answer = await call(app, "POST", "/v1/pending/" + p.pendingId + "/answers", {
      token,
      json: {
        mutation: { workspaceId: workspace, clientMutationId: "cm_rev_answer", entityId: p.pendingId, baseRevision: p.revision },
        pendingId: p.pendingId,
        kind: "PENDING_ANSWER_KIND_TEXT",
        text: "去化目標兩成",
      },
    });
    expect(answer.status).toBe(200);
    const id = (await read()).find((f) => f.text === "去化目標兩成")!.brandFactId;
    if (mode === "舊卡") {
      const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(workspace));
      await runInDurableObject(stub, (_, state) => {
        state.storage.sql.exec("DELETE FROM brand_fact_contribution WHERE brand_fact_id=?", id);
        state.storage.sql.exec("UPDATE brand_fact SET human_action_seq=NULL WHERE brand_fact_id=?", id);
      });
    }
    const c = await meeting(3, "去化目標三成", id);
    expect((await read()).find((f) => f.brandFactId === id)?.text).toBe("去化目標兩成");
    if (mode === "刪除") {
      const entityId = "rec_review_3";
      const res = await call(app, "POST", "/v1/recordings/" + entityId + "/private-deletion", {
        token,
        json: { mutation: { workspaceId: workspace, clientMutationId: "cm_del_merge", entityId, baseRevision: "0" } },
      });
      expect(res.status).toBe(200);
    } else {
      const result = await undoCareItem(app, token, workspace, c.draftId, c.revision, id, "cm_answer_undo");
      expect(result.body.receipt.status).toBe("RECEIPT_STATUS_APPLIED");
    }
    const fact = (await read()).find((f) => f.brandFactId === id)!;
    expect([fact.source?.quote, fact.sources ?? []]).toEqual([undefined, []]);
  });
});

it.each(["改歸", "私人刪除"])("待查原場%s時另一場原話仍留在原案", async mode => {
  const ctx = await reviewPair();
  const { app, token, workspace, a, meeting, read } = ctx;
  const p = a.pending.find(x => x.questionKey === "quant_target")!;
  const answer = await call<{status:string}>(app, "POST", "/v1/pending/" + p.pendingId + "/answers", {
    token, json: { mutation: { workspaceId: workspace, clientMutationId: "cm_review_ans",
      entityId: p.pendingId, baseRevision: p.revision }, pendingId: p.pendingId,
      kind: "PENDING_ANSWER_KIND_TEXT", text: "去化目標兩成" },
  });
  expect(answer.body.status).toBe("RECEIPT_STATUS_APPLIED");
  const id = (await read()).find(f => f.text === "去化目標兩成")!.brandFactId;
  const c = await meeting(3, "去化目標三成", id);
  const titles = async () => (await read()).filter(f => f.sources?.some(s => s.draftId === c.draftId)).map(f => f.text);
  expect(await titles()).toEqual(["去化目標兩成"]);
  if (mode === "改歸") {
    const other = await createDeal(app, token, workspace, "cm_review_new", "另一案");
    const d = (await call<DraftJson>(app, "GET", "/v1/drafts/" + a.draftId, {token})).body;
    const moved = await call<{receipt:{status:string}}>(app, "POST", "/v1/drafts/" + d.draftId + "/assignments", {
      token, json: { mutation: { workspaceId: workspace, clientMutationId: "cm_review_shift",
        entityId: d.draftId, baseRevision: d.revision }, target: "DRAFT_ASSIGNMENT_TARGET_EXISTING_DEAL", dealId: other.dealId },
    });
    expect(moved.body.receipt.status).toBe("RECEIPT_STATUS_APPLIED");
    expect((await read(other.dealId)).flatMap(f => f.sources?.map(s => s.draftId) ?? [])).not.toContain(c.draftId);
  } else await ctx.remove(1);
  expect(await titles()).toEqual(["去化目標三成"]);
});

it("刪原場、復原最新場、刪剩餘場後不留空卡", async () => {
  const { app, token, workspace, id, meeting, remove, read } = await reviewPair();
  const c = await meeting(4, "兩店上線", id);
  await remove(1);
  const undo = await undoCareItem(app, token, workspace, c.draftId, c.revision, id, "cm_review_last");
  expect(undo.body.receipt.status).toBe("RECEIPT_STATUS_APPLIED");
  expect((await read()).map(f => f.text)).toEqual(["三店上線"]);
  const entityId = "rec_review_2";
  const res = await call(app, "POST", "/v1/recordings/" + entityId + "/private-deletion", {
    token, json: { mutation: { workspaceId: workspace, clientMutationId: "cm_del_second", entityId, baseRevision: "0" } },
  });
  expect(res.status).toBe(200);
  expect((await read()).map(f => f.text)).toEqual([]);
});

it.each(["去化目標兩成", "目標去化兩成"])("一般刪草稿後仍保留手填鎖字 %s", async wording => {
  const { app, workspace, token, a, read, meeting, deal } = await reviewPair();
  const p = a.pending.find(x => x.questionKey === "quant_target")!;
  const answer = await call<{status:string}>(app, "POST", "/v1/pending/" + p.pendingId + "/answers", {
    token, json: { mutation: { workspaceId: workspace, clientMutationId: "cm_keep_ans",
      entityId: p.pendingId, baseRevision: p.revision }, pendingId: p.pendingId,
      kind: "PENDING_ANSWER_KIND_TEXT", text: "去化目標兩成" },
  });
  expect(answer.body.status).toBe("RECEIPT_STATUS_APPLIED");
  const id = (await read()).find(f => f.text === "去化目標兩成")!.brandFactId;
  await createDraftAt(appWithPlan({ ...FIXED_DRAFT_PLAN, dealId: deal.dealId,
    customerHopes: [{ text: wording, matchFactId: id, change: "same",
      sourceRef: { startMs: 120000, endMs: 135000, excerpt: wording } }],
  }), token, "rec_review_4", "2026-12-24T02:00:00.000Z", BRAND_QINGHE, wording);
  expect((await read()).find(f => f.brandFactId === id)?.source?.quote).toBe(wording);
  const del = await call(app, "POST", "/v1/recordings/rec_review_1/draft-deletion", {
    token, json: { mutation: { workspaceId: workspace, entityId: "rec_review_1", clientMutationId: "cm_keep_del", baseRevision: "0" },
      scope: "DRAFT_DELETION_SCOPE_DRAFT_ONLY" },
  });
  expect(del.status).toBe(200);
  const title = async () => (await read()).find(f => f.brandFactId === id)?.text;
  expect(await title()).toBe("去化目標兩成");
  await meeting(5, "去化目標三成", id);
  expect(await title()).toBe("去化目標兩成");
});

it("私人刪除合併場，更新前快照也不得保留原話", async () => {
  const { app, workspace, token, id, read, remove, deal } = await reviewPair();
  const updater = makeApp({ providers: createFakeProviders({ llm: {
    dealUpdate: () => ({ items: [{ kind: "replace_fact", factId: id, text: "等總部通知", quote: "等總部通知" }] }),
  } }) });
  const path = "/v1/deals/" + deal.dealId + "/update-suggestions";
  const s = await call<{suggestionId:string}>(updater, "POST", path, {
    token, json: { text: "等總部通知", clientMutationId: "cm_new_edit" },
  });
  expect(s.status).toBe(201);
  const applied = await call(app, "POST", path + "/" + s.body.suggestionId + "/apply", {
    token, json: { mutation: { workspaceId: workspace, clientMutationId: "cm_new_apply",
      entityId: s.body.suggestionId, baseRevision: "0" } },
  });
  expect(applied.status).toBe(200);
  expect((await read())[0]?.text).toBe("等總部通知");
  await remove(2);
  const snapshot = await call<DealSnapshotJson>(app, "GET", "/v1/deals/" + deal.dealId, {token});
  expect(JSON.stringify(snapshot.body)).not.toContain("三店上線");
  const replay = await call(app, "POST", path + "/" + s.body.suggestionId + "/apply", {
    token, json: { mutation: { workspaceId: workspace, clientMutationId: "cm_new_apply",
      entityId: s.body.suggestionId, baseRevision: "0" } },
  });
  expect(JSON.stringify(replay.body)).not.toContain("三店上線");
});

it.each(["直接刪", "更新後改歸", "主要出處是別場", "手填答案"])("私人刪除合併場後整個資料庫找不到那場的字：%s", async (mode) => {
  const ctx = await reviewPair();
  const { app, workspace, token, a, b, deal, meeting, read, remove } = ctx;
  const secret = mode === "手填答案" ? "手填只有這場知道" : "三店上線";
  let id = ctx.id;
  if (mode === "手填答案") {
    const p = a.pending.find((x) => x.questionKey === "quant_target")!;
    await call(app, "POST", "/v1/pending/" + p.pendingId + "/answers", {
      token, json: { mutation: { workspaceId: workspace, clientMutationId: "cm_scan_ans", entityId: p.pendingId, baseRevision: p.revision },
        pendingId: p.pendingId, kind: "PENDING_ANSWER_KIND_TEXT", text: secret },
    });
    id = (await read()).find((f) => f.text === secret)!.brandFactId;
    await meeting(3, "別場說法", id);
  }
  if (mode === "主要出處是別場") {
    await createDraftAt(appWithPlan({ ...FIXED_DRAFT_PLAN, dealId: deal.dealId,
      customerHopes: [{ text: "同一件事", matchFactId: id, change: "same", sourceRef: { startMs: 1000, endMs: 2000, excerpt: "同一件事" } }],
    }), token, "rec_review_4", "2026-12-24T02:00:00.000Z", BRAND_QINGHE, "同一件事");
  }
  const before = (await read()).find((f) => f.brandFactId === id)!;
  expect(before.text).toBe(secret);
  const updater = makeApp({ providers: createFakeProviders({ llm: {
    dealUpdate: () => ({ items: [{ kind: "replace_fact", factId: id, text: "等總部通知", quote: "等總部通知" }] }),
  } }) });
  const path = "/v1/deals/" + deal.dealId + "/update-suggestions";
  const s = await call<{ suggestionId: string }>(updater, "POST", path, { token, json: { text: "等總部通知", clientMutationId: "cm_scan_edit" } });
  const applied = await call<{ items: { previousFact?: { text: string } }[] }>(app, "POST", path + "/" + s.body.suggestionId + "/apply", {
    token, json: { mutation: { workspaceId: workspace, clientMutationId: "cm_scan_apply", entityId: s.body.suggestionId, baseRevision: "0" } },
  });
  expect(applied.body.items[0]?.previousFact?.text).toBe(secret);
  if (mode === "更新後改歸") {
    const other = await createDeal(app, token, workspace, "cm_scan_other", "另一案");
    const moved = await call<{ receipt: { status: string } }>(app, "POST", "/v1/drafts/" + b.draftId + "/assignments", {
      token, json: { mutation: { workspaceId: workspace, clientMutationId: "cm_scan_move", entityId: b.draftId, baseRevision: b.revision },
        target: "DRAFT_ASSIGNMENT_TARGET_EXISTING_DEAL", dealId: other.dealId },
    });
    expect(moved.body.receipt.status).toBe("RECEIPT_STATUS_APPLIED");
  }
  expect(await storageContains(workspace, secret)).toBe(true);
  await remove(mode === "手填答案" ? 1 : 2);
  expect(await storageContains(workspace, secret)).toBe(false);
  expect((await read()).find((f) => f.brandFactId === id)?.text).toBe("等總部通知");
});
