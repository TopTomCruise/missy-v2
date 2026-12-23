import { env, runInDurableObject } from "cloudflare:test";
import { describe, expect, it } from "vitest";

import { createFakeProviders } from "../src/providers/index";
import { FIXED_DRAFT_PLAN, type DraftPlan } from "../src/providers/llm";
import {
  BRAND_QINGHE,
  call,
  createDeal,
  createDraft,
  listAllDeals,
  makeApp,
  tokenFor,
  uniqueWorkspace,
  type BrandAssignmentResultJson,
  type BrandJson,
  type BrandMutationResultJson,
  type DealJson,
  type DealSnapshotJson,
  type DraftJson,
  type ReceiptJson,
} from "./support";

type App = ReturnType<typeof makeApp>;

type DraftWithBrand = DraftJson & {
  brandId?: string;
  brandDisplayName?: string;
  dealId?: string;
  dealShortName?: string;
  assignmentStatus?: string;
};

const FACT_TEXT = "預算由營運長核准";

/** 模型把這一場猜在指定那一案：用既有的假模型注入，不打真模型。 */
function appWithGuess(dealId: string): App {
  const plan: DraftPlan = { ...FIXED_DRAFT_PLAN, dealId };
  return makeApp({ providers: createFakeProviders({ llm: { plan } }) });
}

function brandAssignBody(
  workspace: string,
  draftId: string,
  clientMutationId: string,
  baseRevision: string,
  extra: Record<string, unknown>,
) {
  return {
    mutation: { workspace_id: workspace, client_mutation_id: clientMutationId, entity_id: draftId, base_revision: baseRevision },
    ...extra,
  };
}

async function assignBrand(
  app: App,
  token: string,
  workspace: string,
  draftId: string,
  clientMutationId: string,
  baseRevision: string,
  extra: Record<string, unknown>,
): Promise<BrandAssignmentResultJson> {
  const result = await call<BrandAssignmentResultJson>(app, "POST", `/v1/drafts/${draftId}/brand-assignments`, {
    token,
    json: brandAssignBody(workspace, draftId, clientMutationId, baseRevision, extra),
  });
  expect(result.status).toBe(200);
  return result.body;
}

async function renameBrand(app: App, token: string, workspace: string, brandId: string, displayName: string): Promise<BrandJson> {
  const result = await call<BrandMutationResultJson>(app, "POST", `/v1/brands/${brandId}/renames`, {
    token,
    json: {
      mutation: { workspace_id: workspace, client_mutation_id: `cm_cross_rename_${brandId}`, entity_id: brandId, base_revision: "1" },
      display_name: displayName,
    },
  });
  expect(result.status).toBe(200);
  return result.body.brand;
}

async function draftOf(app: App, token: string, draftId: string): Promise<DraftWithBrand> {
  const result = await call<DraftWithBrand>(app, "GET", `/v1/drafts/${draftId}`, { token });
  expect(result.status).toBe(200);
  return result.body;
}

async function snapshotOf(app: App, token: string, dealId: string): Promise<DealSnapshotJson> {
  const result = await call<DealSnapshotJson>(app, "GET", `/v1/deals/${dealId}`, { token });
  expect(result.status).toBe(200);
  return result.body;
}

/** 補一題待查，讓這一場有一筆品牌事實（跨品牌搬移時要跟著搬）。 */
async function addFact(app: App, token: string, workspace: string, draftId: string, questionKey: string, text: string): Promise<void> {
  const draft = await draftOf(app, token, draftId);
  const pending = draft.pending.find((item) => item.questionKey === questionKey);
  if (pending === undefined) throw new Error(`草稿沒有待查 ${questionKey}`);
  const result = await call<ReceiptJson>(app, "POST", `/v1/pending/${pending.pendingId}/answers`, {
    token,
    json: {
      mutation: {
        workspace_id: workspace,
        client_mutation_id: `cm_cross_fact_${draftId}_${questionKey}`,
        entity_id: pending.pendingId,
        base_revision: pending.revision,
      },
      pending_id: pending.pendingId,
      kind: "PENDING_ANSWER_KIND_TEXT",
      text,
    },
  });
  expect(result.status).toBe(200);
}

/**
 * 一個帳號兩個品牌、各一個案子：
 * 「晴禾選品・五店擴點」是這一場系統先猜的，「山霧設計・品牌合作」是清單裡別的品牌的案子。
 * 案子都從正式路徑建立（改選新建品牌、在品牌底下開案），不是直接寫資料庫。
 */
async function twoBrandsWithDeals() {
  const workspace = uniqueWorkspace();
  const token = await tokenFor(workspace);
  const setup = makeApp();
  await createDraft(setup, token, "rec_cross_a", BRAND_QINGHE);
  await renameBrand(setup, token, workspace, BRAND_QINGHE, "晴禾選品");
  const dealA = await createDeal(setup, token, workspace, "cm_cross_deal_a", "五店擴點", BRAND_QINGHE);

  const second = await createDraft(setup, token, "rec_cross_b", "");
  const brandB = (
    await assignBrand(setup, token, workspace, second.draftId, "cm_cross_brand_b", second.revision, {
      target: "BRAND_ASSIGNMENT_TARGET_NEW_BRAND",
      display_name: "山霧設計",
    })
  ).brand;
  const dealB = await createDeal(setup, token, workspace, "cm_cross_deal_b", "品牌合作", brandB.brandId);

  const app = appWithGuess(dealA.dealId);
  const draft = await createDraft(app, token, "rec_cross_move", BRAND_QINGHE);
  await addFact(app, token, workspace, draft.draftId, "budget_owner", FACT_TEXT);
  const before = await snapshotOf(app, token, dealA.dealId);
  return { workspace, token, app, brandB, dealA, dealB, draft, before };
}

describe("歸案清單：所有品牌的商機", () => {
  it("列出這個帳號所有品牌的商機，依品牌建立順序、同一品牌內依商機建立順序", async () => {
    const { token, app, brandB, dealA, dealB } = await twoBrandsWithDeals();

    const listed = await listAllDeals(app, token);

    expect(listed.deals.map((deal) => deal.dealId)).toEqual([dealA.dealId, dealB.dealId]);
    expect(listed.deals.map((deal) => [deal.brandId, deal.shortName])).toEqual([
      [BRAND_QINGHE, "五店擴點"],
      [brandB.brandId, "品牌合作"],
    ]);
    // 分組要用的品牌名稱直接讀品牌表：改名後下一次讀就是新名字。
    expect(listed.deals.map((deal) => deal.brandDisplayName)).toEqual(["晴禾選品", "山霧設計"]);
  });

  it("別的帳號的商機不會出現在我的清單上", async () => {
    const { token, app, dealA, dealB } = await twoBrandsWithDeals();
    const otherWorkspace = uniqueWorkspace("ws_other");
    const otherToken = await tokenFor(otherWorkspace);
    const foreignDeal = await createDeal(makeApp(), otherToken, otherWorkspace, "cm_cross_deal_other", "別人的案", "brand_other");

    const mine = await listAllDeals(app, token);
    expect(mine.deals.map((deal) => deal.dealId)).toEqual([dealA.dealId, dealB.dealId]);
    expect(mine.deals.map((deal) => deal.dealId)).not.toContain(foreignDeal.dealId);

    const theirs = await listAllDeals(makeApp(), otherToken);
    expect(theirs.deals.map((deal) => deal.dealId)).toEqual([foreignDeal.dealId]);
  });
});

describe("點別的品牌的商機：這一場跟著搬過去", () => {
  it("品牌、商機、這一場的待辦與事實一起搬過去，回執帶舊品牌與舊案", async () => {
    const { workspace, token, app, brandB, dealA, dealB, draft, before } = await twoBrandsWithDeals();

    const moved = await assignBrand(app, token, workspace, draft.draftId, "cm_cross_move_1", draft.revision, {
      target: "BRAND_ASSIGNMENT_TARGET_EXISTING_BRAND",
      brand_id: brandB.brandId,
      restore_deal_id: dealB.dealId,
    });

    expect(moved.receipt.status).toBe("RECEIPT_STATUS_APPLIED");
    expect(moved.receipt.revision).toBe("2");
    expect(moved.brand.brandId).toBe(brandB.brandId);
    expect(moved.previousBrandId).toBe(BRAND_QINGHE);
    expect(moved.previousDealId).toBe(dealA.dealId);

    const stored = await draftOf(app, token, draft.draftId);
    expect(stored.brandId).toBe(brandB.brandId);
    expect(stored.brandDisplayName).toBe("山霧設計");
    expect(stored.dealId).toBe(dealB.dealId);
    expect(stored.dealShortName).toBe("品牌合作");
    expect(stored.assignmentStatus).toBe("DRAFT_ASSIGNMENT_STATUS_CONFIRMED");
    // 事實跟著這一場換到新品牌（草稿引用的那一筆就是證據）。
    expect(stored.brandFacts.map((fact) => [fact.brandId, fact.text])).toEqual([[brandB.brandId, FACT_TEXT]]);

    const afterB = await snapshotOf(app, token, dealB.dealId);
    expect(afterB.draftIds).toEqual([draft.draftId]);
    expect(afterB.todos.map((todo) => todo.todoId).sort()).toEqual(before.todos.map((todo) => todo.todoId).sort());
    expect(afterB.facts.map((fact) => fact.text)).toEqual([FACT_TEXT]);
    expect(afterB.todos.every((todo) => todo.dealId === dealB.dealId)).toBe(true);
    // 原品牌的那一案：草稿、待辦、事實一件都不留。
    const afterA = await snapshotOf(app, token, dealA.dealId);
    expect(afterA.draftIds ?? []).toEqual([]);
    expect(afterA.todos ?? []).toEqual([]);
    expect(afterA.facts ?? []).toEqual([]);
  });

  it("復原：用回執的舊品牌與舊案送同一筆指令，回到原品牌原案", async () => {
    const { workspace, token, app, brandB, dealA, dealB, draft, before } = await twoBrandsWithDeals();
    const moved = await assignBrand(app, token, workspace, draft.draftId, "cm_cross_move_undo", draft.revision, {
      target: "BRAND_ASSIGNMENT_TARGET_EXISTING_BRAND",
      brand_id: brandB.brandId,
      restore_deal_id: dealB.dealId,
    });

    const restored = await assignBrand(app, token, workspace, draft.draftId, "cm_cross_undo", moved.receipt.revision, {
      target: "BRAND_ASSIGNMENT_TARGET_EXISTING_BRAND",
      brand_id: moved.previousBrandId,
      restore_deal_id: moved.previousDealId,
    });

    expect(restored.receipt.status).toBe("RECEIPT_STATUS_APPLIED");
    expect(restored.receipt.revision).toBe("3");
    expect(restored.brand.brandId).toBe(BRAND_QINGHE);

    const stored = await draftOf(app, token, draft.draftId);
    expect(stored.brandId).toBe(BRAND_QINGHE);
    expect(stored.brandDisplayName).toBe("晴禾選品");
    expect(stored.dealId).toBe(dealA.dealId);
    expect(stored.assignmentStatus).toBe("DRAFT_ASSIGNMENT_STATUS_CONFIRMED");
    expect(stored.brandFacts.map((fact) => fact.brandId)).toEqual([BRAND_QINGHE]);

    const afterA = await snapshotOf(app, token, dealA.dealId);
    expect(afterA.draftIds).toEqual(before.draftIds);
    expect(afterA.todos.map((todo) => todo.todoId).sort()).toEqual(before.todos.map((todo) => todo.todoId).sort());
    expect(afterA.facts.map((fact) => fact.text)).toEqual([FACT_TEXT]);
    const afterB = await snapshotOf(app, token, dealB.dealId);
    expect(afterB.draftIds ?? []).toEqual([]);
    expect(afterB.todos ?? []).toEqual([]);
    expect(afterB.facts ?? []).toEqual([]);
  });

  it("重送同一個 client_mutation_id 只生效一次，回同一張回執", async () => {
    const { workspace, token, app, brandB, dealB, draft } = await twoBrandsWithDeals();
    const body = brandAssignBody(workspace, draft.draftId, "cm_cross_move_once", draft.revision, {
      target: "BRAND_ASSIGNMENT_TARGET_EXISTING_BRAND",
      brand_id: brandB.brandId,
      restore_deal_id: dealB.dealId,
    });

    const first = await call<BrandAssignmentResultJson>(app, "POST", `/v1/drafts/${draft.draftId}/brand-assignments`, { token, json: body });
    const replay = await call<BrandAssignmentResultJson>(app, "POST", `/v1/drafts/${draft.draftId}/brand-assignments`, { token, json: body });

    expect(first.status).toBe(200);
    expect(first.body.receipt.status).toBe("RECEIPT_STATUS_APPLIED");
    expect(replay.body).toEqual(first.body);
    const stored = await draftOf(app, token, draft.draftId);
    expect(stored.revision).toBe("2");
    expect(stored.dealId).toBe(dealB.dealId);
    expect((await snapshotOf(app, token, dealB.dealId)).draftIds).toEqual([draft.draftId]);
  });

  it("兩台手機同時改選：較晚的拿 CONFLICT，資料留在先成功的那一個品牌與商機", async () => {
    const { workspace, token, app, brandB, dealA, dealB, draft } = await twoBrandsWithDeals();

    const first = await assignBrand(app, token, workspace, draft.draftId, "cm_cross_race_a", draft.revision, {
      target: "BRAND_ASSIGNMENT_TARGET_EXISTING_BRAND",
      brand_id: brandB.brandId,
      restore_deal_id: dealB.dealId,
    });
    // 另一台手機還拿著版本 1，選的是原品牌的那一案。
    const late = await call<BrandAssignmentResultJson>(app, "POST", `/v1/drafts/${draft.draftId}/brand-assignments`, {
      token,
      json: brandAssignBody(workspace, draft.draftId, "cm_cross_race_b", draft.revision, {
        target: "BRAND_ASSIGNMENT_TARGET_EXISTING_BRAND",
        brand_id: BRAND_QINGHE,
        restore_deal_id: dealA.dealId,
      }),
    });

    expect(first.receipt.status).toBe("RECEIPT_STATUS_APPLIED");
    expect(late.status).toBe(200);
    expect(late.body.receipt.status).toBe("RECEIPT_STATUS_CONFLICT");
    expect(late.body.receipt.revision).toBe("2");
    expect(late.body.receipt.conflicts[0]?.field).toBe("brand_id");
    // 晚到的那台也拿得到雲端現況的舊值，手機可以直接以雲端為準重畫。
    expect(late.body.brand.brandId).toBe(brandB.brandId);
    expect(late.body.previousBrandId).toBe(brandB.brandId);
    expect(late.body.previousDealId).toBe(dealB.dealId);
    const stored = await draftOf(app, token, draft.draftId);
    expect(stored.brandId).toBe(brandB.brandId);
    expect(stored.dealId).toBe(dealB.dealId);
    expect(stored.revision).toBe("2");
  });

  it("別的帳號的品牌或商機搬不過去，資料一件都不動", async () => {
    const { workspace, token, app, dealA, dealB, draft, before } = await twoBrandsWithDeals();
    const otherWorkspace = uniqueWorkspace("ws_other");
    const otherToken = await tokenFor(otherWorkspace);
    const foreignBrand = (
      await assignBrand(makeApp(), otherToken, otherWorkspace, (await createDraft(makeApp(), otherToken, "rec_cross_foreign", "")).draftId, "cm_cross_foreign", "1", {
        target: "BRAND_ASSIGNMENT_TARGET_NEW_BRAND",
        display_name: "別人的品牌",
      })
    ).brand;
    const foreignDeal = await createDeal(makeApp(), otherToken, otherWorkspace, "cm_cross_foreign_deal", "別人的案", foreignBrand.brandId);

    const cases: readonly { cm: string; status: number; extra: Record<string, unknown> }[] = [
      {
        cm: "cm_cross_foreign_brand",
        status: 404,
        extra: { target: "BRAND_ASSIGNMENT_TARGET_EXISTING_BRAND", brand_id: foreignBrand.brandId },
      },
      {
        cm: "cm_cross_foreign_deal",
        status: 404,
        extra: { target: "BRAND_ASSIGNMENT_TARGET_EXISTING_BRAND", brand_id: foreignBrand.brandId, restore_deal_id: foreignDeal.dealId },
      },
      {
        // 用自己的品牌配別的品牌的案子：案子不屬於選定的品牌，整個請求拒絕。
        cm: "cm_cross_foreign_restore",
        status: 404,
        extra: { target: "BRAND_ASSIGNMENT_TARGET_EXISTING_BRAND", brand_id: dealB.brandId, restore_deal_id: foreignDeal.dealId },
      },
      {
        // 選自己的品牌、還原的案子卻是原品牌的那一案：不屬於選定的品牌。
        cm: "cm_cross_wrong_restore",
        status: 400,
        extra: { target: "BRAND_ASSIGNMENT_TARGET_EXISTING_BRAND", brand_id: dealB.brandId, restore_deal_id: dealA.dealId },
      },
    ];
    for (const entry of cases) {
      const rejected = await call<{ error: { code: string } }>(app, "POST", `/v1/drafts/${draft.draftId}/brand-assignments`, {
        token,
        json: brandAssignBody(workspace, draft.draftId, entry.cm, draft.revision, entry.extra),
      });
      expect(rejected.status, entry.cm).toBe(entry.status);
      const stored = await draftOf(app, token, draft.draftId);
      expect(stored.brandId, entry.cm).toBe(BRAND_QINGHE);
      expect(stored.dealId, entry.cm).toBe(dealA.dealId);
      expect(stored.revision, entry.cm).toBe(draft.revision);
    }
    const afterA = await snapshotOf(app, token, dealA.dealId);
    expect(afterA.draftIds).toEqual(before.draftIds);
    expect(afterA.todos.length).toBe(before.todos.length);
    expect(afterA.facts.map((fact) => fact.text)).toEqual([FACT_TEXT]);
    expect((await snapshotOf(app, token, dealB.dealId)).draftIds ?? []).toEqual([]);
  });

  it("交易中途失敗：草稿、待辦、事實都不動", async () => {
    const { workspace, token, app, brandB, dealA, dealB, draft, before } = await twoBrandsWithDeals();
    // 注入回執寫入失敗：改選的每一步都已經寫過，回執沒落帳就整筆回滾（deal.test.ts 同一招）。
    const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(workspace));
    await runInDurableObject(stub, (_instance, state) => {
      state.storage.sql.exec(`
        CREATE TRIGGER fail_cross_brand_receipt BEFORE INSERT ON receipt
        BEGIN
          SELECT RAISE(ABORT, 'injected_receipt_failure');
        END
      `);
    });

    const failed = await call(app, "POST", `/v1/drafts/${draft.draftId}/brand-assignments`, {
      token,
      json: brandAssignBody(workspace, draft.draftId, "cm_cross_tx", draft.revision, {
        target: "BRAND_ASSIGNMENT_TARGET_EXISTING_BRAND",
        brand_id: brandB.brandId,
        restore_deal_id: dealB.dealId,
      }),
    });
    expect(failed.status).toBe(500);

    await runInDurableObject(stub, (_instance, state) => {
      state.storage.sql.exec("DROP TRIGGER fail_cross_brand_receipt");
    });

    const stored = await draftOf(app, token, draft.draftId);
    expect(stored.brandId).toBe(BRAND_QINGHE);
    expect(stored.dealId).toBe(dealA.dealId);
    expect(stored.revision).toBe(draft.revision);
    const afterA = await snapshotOf(app, token, dealA.dealId);
    expect(afterA.draftIds).toEqual(before.draftIds);
    expect(afterA.todos.map((todo) => todo.todoId).sort()).toEqual(before.todos.map((todo) => todo.todoId).sort());
    expect(afterA.facts.map((fact) => fact.text)).toEqual([FACT_TEXT]);
    const afterB = await snapshotOf(app, token, dealB.dealId);
    expect(afterB.draftIds ?? []).toEqual([]);
    expect(afterB.todos ?? []).toEqual([]);
    expect(afterB.facts ?? []).toEqual([]);
  });
});
