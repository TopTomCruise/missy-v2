import { describe, expect, it, vi } from "vitest";

import { createFakeProviders } from "../src/providers/index";
import { FIXED_DRAFT_PLAN, type DraftPlan, type DraftRequest, type LlmClient } from "../src/providers/llm";
import {
  call,
  createDeal,
  createDealBody,
  createDraft,
  draftRequestJson,
  makeApp,
  tokenFor,
  uniqueWorkspace,
  type BrandAssignmentResultJson,
  type BrandJson,
  type BrandListJson,
  type BrandMutationResultJson,
  type DealJson,
  type DealListJson,
  type DealMutationResultJson,
  type DealSnapshotJson,
  type DraftJson,
  type ReceiptJson,
} from "./support";

type App = ReturnType<typeof makeApp>;
type DraftWithBrand = DraftJson & {
  dealId?: string;
  assignmentStatus?: string;
  brandId?: string;
  brandDisplayName?: string;
  brandAssignmentStatus?: string;
  brandAssignmentSource?: string;
  suggestedBrandName?: string;
};

/** 模型給的品牌（與案子）猜測：用既有的假模型注入，不打真模型。 */
function appWithGuess(guess: { brandId?: string; brandName?: string; dealId?: string }, plan?: DraftPlan): App {
  const base: DraftPlan = plan ?? FIXED_DRAFT_PLAN;
  const injected: DraftPlan = {
    ...base,
    ...(guess.brandId === undefined ? {} : { brandId: guess.brandId }),
    ...(guess.brandName === undefined ? {} : { suggestedBrandName: guess.brandName }),
    ...(guess.dealId === undefined ? {} : { dealId: guess.dealId }),
  };
  return makeApp({ providers: createFakeProviders({ llm: { plan: injected } }) });
}

/** 記錄模型實際收到什麼（品牌清單是不是只有這個帳號的）。 */
function appCapturing(): { app: App; requests: DraftRequest[] } {
  const providers = createFakeProviders();
  const requests: DraftRequest[] = [];
  const llm: LlmClient = {
    async draft(request) {
      requests.push(request);
      return { ok: true, value: FIXED_DRAFT_PLAN };
    },
    rewrite: providers.llm.rewrite,
    todoReply: providers.llm.todoReply,
    dealUpdate: providers.llm.dealUpdate,
    chat: providers.llm.chat,
    brandImport: providers.llm.brandImport,
    importOpportunities: providers.llm.importOpportunities,
  };
  return { app: makeApp({ providers: { ...providers, llm } }), requests };
}

async function listBrands(app: App, token: string): Promise<BrandJson[]> {
  const result = await call<BrandListJson>(app, "GET", "/v1/brands", { token });
  expect(result.status).toBe(200);
  return result.body.brands ?? [];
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

/** 從一份還沒歸屬的草稿建立品牌：業務按下「建立新品牌並歸入」。 */
async function createBrandViaDraft(
  app: App,
  token: string,
  workspace: string,
  recordingId: string,
  displayName: string,
  clientMutationId: string,
): Promise<{ draft: DraftWithBrand; brand: BrandJson }> {
  const draft = await createDraft(app, token, recordingId, "");
  const assigned = await assignBrand(app, token, workspace, draft.draftId, clientMutationId, draft.revision, {
    target: "BRAND_ASSIGNMENT_TARGET_NEW_BRAND",
    display_name: displayName,
  });
  return { draft, brand: assigned.brand };
}

/** 補一題待查，讓這一場有一筆品牌事實（改選品牌時要跟著搬）。 */
async function addFact(app: App, token: string, workspace: string, draftId: string, questionKey: string, text: string): Promise<void> {
  const draft = await draftOf(app, token, draftId);
  const pending = draft.pending.find((item) => item.questionKey === questionKey);
  if (pending === undefined) throw new Error(`草稿沒有待查 ${questionKey}`);
  const result = await call<ReceiptJson>(app, "POST", `/v1/pending/${pending.pendingId}/answers`, {
    token,
    json: {
      mutation: { workspace_id: workspace, client_mutation_id: `cm_fact_${draftId}_${questionKey}`, entity_id: pending.pendingId, base_revision: pending.revision },
      pending_id: pending.pendingId,
      kind: "PENDING_ANSWER_KIND_TEXT",
      text,
    },
  });
  expect(result.status).toBe(200);
}

describe("品牌表", () => {
  it("品牌清單只有自己的帳號看得到，長得像但別人的品牌 id 一個都不在", async () => {
    const workspaceA = uniqueWorkspace();
    const tokenA = await tokenFor(workspaceA);
    const app = makeApp();
    const first = await createBrandViaDraft(app, tokenA, workspaceA, "rec_brand_a", "晴禾選品", "cm_brand_a");

    const listed = await listBrands(app, tokenA);
    expect(listed.map((brand) => brand.displayName)).toEqual(["晴禾選品"]);
    expect(listed[0]?.brandId).toBe(first.brand.brandId);

    const workspaceB = uniqueWorkspace("ws_other");
    const tokenB = await tokenFor(workspaceB);
    expect(await listBrands(app, tokenB)).toEqual([]);

    // 用 B 的登入改 A 的品牌名稱：B 的 DO 裡沒有這個品牌，404 不透露存在。
    const foreign = await call<{ error: { code: string } }>(app, "POST", `/v1/brands/${first.brand.brandId}/renames`, {
      token: tokenB,
      json: {
        mutation: { workspace_id: workspaceB, client_mutation_id: "cm_foreign_rename", entity_id: first.brand.brandId, base_revision: "1" },
        display_name: "被別人改名",
      },
    });
    expect(foreign.status).toBe(404);
    expect((await listBrands(app, tokenA))[0]?.displayName).toBe("晴禾選品");
  });

  it("手機指定既有品牌：草稿標成已確認，讀到的就是品牌的名字（沒名字時是未命名品牌）", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const app = makeApp();

    // 先有一場未歸草稿：它建立了備用品牌（未命名），但也只是草稿的落腳處，不進可挑清單。
    const holder = await createDraft(app, token, "rec_phone_brand_holder", "");
    const provisionalId = holder.brandId ?? "";
    expect(provisionalId).toBe("brand_phone_brand_holder");
    expect(holder.brandDisplayName).toBe("未命名品牌");
    expect(await listBrands(app, token)).toEqual([]);

    // 手機帶來這個已經存在的品牌 id（例如同一場重試）：確認、不是系統猜的。
    const draft = await createDraft(app, token, "rec_phone_brand", provisionalId);
    expect(draft.brandId).toBe(provisionalId);
    expect(draft.brandAssignmentStatus).toBe("DRAFT_ASSIGNMENT_STATUS_CONFIRMED");
    expect(draft.brandAssignmentSource).toBe("DRAFT_ASSIGNMENT_SOURCE_HUMAN");
    expect(draft.brandDisplayName).toBe("未命名品牌");

    // 有名字的既有品牌也一樣：草稿讀到品牌的名字。
    const named = await createBrandViaDraft(app, token, workspace, "rec_phone_brand_named", "晴禾選品", "cm_phone_brand_named");
    const second = await createDraft(app, token, "rec_phone_brand_second", named.brand.brandId);
    expect(second.brandId).toBe(named.brand.brandId);
    expect(second.brandAssignmentStatus).toBe("DRAFT_ASSIGNMENT_STATUS_CONFIRMED");
    expect(second.brandDisplayName).toBe("晴禾選品");
  });

  it("模型只拿得到這個帳號的品牌清單：別的帳號的品牌不會進 prompt", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const other = uniqueWorkspace("ws_other");
    const tokenOther = await tokenFor(other);
    const setup = makeApp();
    await createBrandViaDraft(setup, tokenOther, other, "rec_other_brand", "別人的品牌", "cm_other_brand");
    const mine = await createBrandViaDraft(setup, token, workspace, "rec_my_brand", "晴禾選品", "cm_my_brand");

    const { app, requests } = appCapturing();
    await createDraft(app, token, "rec_brand_prompt", "");
    expect(requests).toHaveLength(1);
    expect(requests[0]?.brands).toEqual([{ brandId: mine.brand.brandId, displayName: "晴禾選品" }]);
  });
});

describe("模型猜品牌", () => {
  it("模型從既有品牌挑：草稿標成系統猜的，第二場會議對到第一場的品牌", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const setup = makeApp();
    const first = await createBrandViaDraft(setup, token, workspace, "rec_brand_first", "晴禾選品", "cm_brand_first");

    // 第二場：手機不知道品牌（空字串），模型從清單挑回同一個品牌。
    const app = appWithGuess({ brandId: first.brand.brandId });
    const second = await createDraft(app, token, "rec_brand_second", "");
    const stored = await draftOf(app, token, second.draftId);

    expect(stored.brandId).toBe(first.brand.brandId);
    expect(stored.brandDisplayName).toBe("晴禾選品");
    expect(stored.brandAssignmentStatus).toBe("DRAFT_ASSIGNMENT_STATUS_SUGGESTED");
    expect(stored.brandAssignmentSource).toBe("DRAFT_ASSIGNMENT_SOURCE_MODEL");
    expect(await listBrands(app, token)).toHaveLength(1);
  });

  it("模型說這是新品牌：直接建立品牌並標成新建，草稿與清單都看得到（票 #510）", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const app = appWithGuess({ brandName: "山霧設計" });
    const draft = await createDraft(app, token, "rec_brand_new", "");

    expect(draft.brandAssignmentStatus).toBe("DRAFT_ASSIGNMENT_STATUS_SUGGESTED");
    expect(draft.brandAssignmentSource).toBe("DRAFT_ASSIGNMENT_SOURCE_MODEL");
    expect(draft.brandDisplayName).toBe("山霧設計");
    const brands = await listBrands(app, token);
    expect(brands).toHaveLength(1);
    expect(brands[0]?.displayName).toBe("山霧設計");
    expect(draft.brandId).toBe(brands[0]?.brandId);
  });

  it("模型挑到不存在或別人帳號的品牌 id：當成未歸，一個字都不寫入", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const other = uniqueWorkspace("ws_other");
    const tokenOther = await tokenFor(other);
    const setup = makeApp();
    const otherBrand = await createBrandViaDraft(setup, tokenOther, other, "rec_brand_elsewhere", "別人的品牌", "cm_brand_elsewhere");

    const ghost = appWithGuess({ brandId: "brand_ghost" });
    const ghostDraft = await createDraft(ghost, token, "rec_brand_ghost", "");
    expect(ghostDraft.brandAssignmentStatus).toBe("DRAFT_ASSIGNMENT_STATUS_UNASSIGNED");
    expect(ghostDraft.suggestedBrandName ?? "").toBe("");
    expect(ghostDraft.brandId).toBe("brand_brand_ghost");

    const foreign = appWithGuess({ brandId: otherBrand.brand.brandId });
    const foreignDraft = await createDraft(foreign, token, "rec_brand_foreign", "");
    expect(foreignDraft.brandAssignmentStatus).toBe("DRAFT_ASSIGNMENT_STATUS_UNASSIGNED");
    expect(foreignDraft.brandId).not.toBe(otherBrand.brand.brandId);
    expect(foreignDraft.brandDisplayName).toBe("未命名品牌");
    expect(await listBrands(foreign, token)).toEqual([]);
    // 別人的品牌沒有多出任何草稿。
    expect(await listBrands(foreign, tokenOther)).toHaveLength(1);
  });

  it("模型說的新品牌和既有品牌同名：不自動建立也不合併，列出相近候選（票 #510）", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const setup = makeApp();
    const existing = await createBrandViaDraft(setup, token, workspace, "rec_brand_same_1", "山霧設計", "cm_brand_same_1");

    const app = appWithGuess({ brandName: "山霧設計" });
    const draft = await createDraft(app, token, "rec_brand_same_2", "");

    expect(draft.brandAssignmentStatus).toBe("DRAFT_ASSIGNMENT_STATUS_UNASSIGNED");
    expect(draft.suggestedBrandName).toBe("山霧設計");
    expect(draft.brandId).not.toBe(existing.brand.brandId);
    expect(draft.brandDisplayName).toBe("未命名品牌");
    expect(await listBrands(app, token)).toHaveLength(1);
  });
});

describe("確認、改選與復原", () => {
  /** 一個帳號兩個品牌；草稿在 A 品牌、有案子與一筆事實。 */
  async function twoBrands() {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const setup = makeApp();
    const brandA = (await createBrandViaDraft(setup, token, workspace, "rec_brand_setup_a", "晴禾選品", "cm_brand_setup_a")).brand;
    const brandB = (await createBrandViaDraft(setup, token, workspace, "rec_brand_setup_b", "山霧設計", "cm_brand_setup_b")).brand;
    const dealA = await createDeal(setup, token, workspace, "cm_deal_in_a", "五店擴點", brandA.brandId);
    const app = appWithGuess({ dealId: dealA.dealId });
    const draft = await createDraft(app, token, "rec_brand_move", brandA.brandId);
    await addFact(app, token, workspace, draft.draftId, "budget_owner", "預算由營運長核准");
    const before = await snapshotOf(app, token, dealA.dealId);
    return { workspace, token, app, brandA, brandB, dealA, draft, before };
  }

  it("確認：系統猜的品牌變成已確認，資料留在同一個品牌", async () => {
    const { workspace, token, app, brandA, draft, before } = await twoBrands();
    // 先用模型猜一次（第二場），確認不會把品牌或案子搬走。
    const guessedApp = appWithGuess({ brandId: brandA.brandId, dealId: before.deal.dealId });
    const second = await createDraft(guessedApp, token, "rec_brand_confirm", "");
    expect(second.brandAssignmentStatus).toBe("DRAFT_ASSIGNMENT_STATUS_SUGGESTED");

    const confirmed = await assignBrand(guessedApp, token, workspace, second.draftId, "cm_brand_confirm", second.revision, {
      target: "BRAND_ASSIGNMENT_TARGET_EXISTING_BRAND",
      brand_id: brandA.brandId,
    });
    expect(confirmed.receipt.status).toBe("RECEIPT_STATUS_APPLIED");
    expect(confirmed.receipt.revision).toBe("2");

    const stored = await draftOf(guessedApp, token, second.draftId);
    expect(stored.brandId).toBe(brandA.brandId);
    expect(stored.brandAssignmentStatus).toBe("DRAFT_ASSIGNMENT_STATUS_CONFIRMED");
    expect(stored.brandAssignmentSource).toBe("DRAFT_ASSIGNMENT_SOURCE_HUMAN");
    // 同一個品牌：案子與事實都留在原來的地方。
    expect(stored.dealId).toBe(before.deal.dealId);
    const after = await snapshotOf(guessedApp, token, before.deal.dealId);
    expect(after.draftIds).toContain(draft.draftId);
    expect(after.draftIds).toContain(second.draftId);
    expect(after.facts.map((fact) => fact.text)).toEqual(before.facts.map((fact) => fact.text));
  });

  it("改選：草稿、待辦、事實一起搬到另一個品牌，原品牌沒有殘影，商機退回未歸", async () => {
    const { workspace, token, app, brandA, brandB, dealA, draft, before } = await twoBrands();
    const moved = await assignBrand(app, token, workspace, draft.draftId, "cm_brand_move", "1", {
      target: "BRAND_ASSIGNMENT_TARGET_EXISTING_BRAND",
      brand_id: brandB.brandId,
    });
    expect(moved.receipt.status).toBe("RECEIPT_STATUS_APPLIED");
    expect(moved.receipt.revision).toBe("2");
    expect(moved.previousBrandId).toBe(brandA.brandId);
    expect(moved.previousDealId).toBe(dealA.dealId);

    const stored = await draftOf(app, token, draft.draftId);
    expect(stored.brandId).toBe(brandB.brandId);
    expect(stored.brandDisplayName).toBe("山霧設計");
    expect(stored.brandAssignmentStatus).toBe("DRAFT_ASSIGNMENT_STATUS_CONFIRMED");
    // 案子不屬於新品牌：一起退回未歸。
    expect(stored.dealId ?? "").toBe("");
    expect(stored.assignmentStatus).toBe("DRAFT_ASSIGNMENT_STATUS_UNASSIGNED");
    expect(stored.suggestedBrandName ?? "").toBe("");
    // 事實跟著這一場換到新品牌（草稿引用的那一筆就是證據）。
    expect(stored.brandFacts.map((fact) => [fact.brandId, fact.text])).toEqual([[brandB.brandId, "預算由營運長核准"]]);
    expect(stored.todos.every((todo) => (todo.dealId ?? "") === "")).toBe(true);

    // 原品牌的那一案：草稿、待辦、事實一件都不留。
    const emptied = await snapshotOf(app, token, dealA.dealId);
    expect(emptied.draftIds ?? []).toEqual([]);
    expect(emptied.todos ?? []).toEqual([]);
    expect(emptied.facts ?? []).toEqual([]);
    expect(before.todos.length).toBeGreaterThan(0);
  });

  it("復原：反向的品牌改選把品牌、原本那一案與整場資料一起還原", async () => {
    const { workspace, token, app, brandA, brandB, dealA, draft, before } = await twoBrands();
    const moved = await assignBrand(app, token, workspace, draft.draftId, "cm_brand_move_undo", "1", {
      target: "BRAND_ASSIGNMENT_TARGET_EXISTING_BRAND",
      brand_id: brandB.brandId,
    });
    const restored = await assignBrand(app, token, workspace, draft.draftId, "cm_brand_undo", moved.receipt.revision, {
      target: "BRAND_ASSIGNMENT_TARGET_EXISTING_BRAND",
      brand_id: moved.previousBrandId,
      restore_deal_id: moved.previousDealId,
    });
    expect(restored.receipt.status).toBe("RECEIPT_STATUS_APPLIED");
    expect(restored.receipt.revision).toBe("3");
    expect(restored.brand.brandId).toBe(brandA.brandId);

    const stored = await draftOf(app, token, draft.draftId);
    expect(stored.brandId).toBe(brandA.brandId);
    expect(stored.brandDisplayName).toBe("晴禾選品");
    expect(stored.dealId).toBe(dealA.dealId);
    expect(stored.assignmentStatus).toBe("DRAFT_ASSIGNMENT_STATUS_CONFIRMED");
    expect(stored.brandFacts.map((fact) => fact.brandId)).toEqual([brandA.brandId]);

    const afterA = await snapshotOf(app, token, dealA.dealId);
    expect(afterA.draftIds).toEqual(before.draftIds);
    expect(afterA.todos.map((todo) => todo.todoId).sort()).toEqual(before.todos.map((todo) => todo.todoId).sort());
    expect(afterA.facts.map((fact) => fact.brandFactId).sort()).toEqual(before.facts.map((fact) => fact.brandFactId).sort());
  });

  it("改選到不存在或別人帳號的品牌、還原的商機不屬於目標品牌：全部不動", async () => {
    const { workspace, token, app, brandA, brandB, draft, before } = await twoBrands();
    const other = uniqueWorkspace("ws_other");
    const tokenOther = await tokenFor(other);
    const foreignBrand = await createBrandViaDraft(app, tokenOther, other, "rec_brand_foreign_2", "別人的品牌", "cm_brand_foreign_2");

    const cases: readonly { cm: string; status: number; extra: Record<string, unknown> }[] = [
      { cm: "cm_brand_ghost", status: 404, extra: { target: "BRAND_ASSIGNMENT_TARGET_EXISTING_BRAND", brand_id: "brand_ghost" } },
      {
        cm: "cm_brand_foreign",
        status: 404,
        extra: { target: "BRAND_ASSIGNMENT_TARGET_EXISTING_BRAND", brand_id: foreignBrand.brand.brandId },
      },
      {
        cm: "cm_brand_wrong_restore",
        status: 400,
        extra: { target: "BRAND_ASSIGNMENT_TARGET_EXISTING_BRAND", brand_id: brandB.brandId, restore_deal_id: before.deal.dealId },
      },
    ];
    for (const entry of cases) {
      const rejected = await call<{ error: { code: string } }>(app, "POST", `/v1/drafts/${draft.draftId}/brand-assignments`, {
        token,
        json: brandAssignBody(workspace, draft.draftId, entry.cm, "1", entry.extra),
      });
      expect(rejected.status, entry.cm).toBe(entry.status);
      const stored = await draftOf(app, token, draft.draftId);
      expect(stored.brandId, entry.cm).toBe(brandA.brandId);
      expect(stored.dealId, entry.cm).toBe(before.deal.dealId);
      expect(stored.revision, entry.cm).toBe("1");
    }
    // 三種拒絕都沒有動到任何一案的資料。
    const afterA = await snapshotOf(app, token, before.deal.dealId);
    expect(afterA.draftIds).toEqual(before.draftIds);
    expect(afterA.facts.length).toBe(before.facts.length);
  });

  it("新品牌名稱空白：拒絕，不多出半個品牌，也不動資料", async () => {
    const { workspace, token, app, brandA, draft, before } = await twoBrands();
    const rejected = await call<{ error: { code: string } }>(app, "POST", `/v1/drafts/${draft.draftId}/brand-assignments`, {
      token,
      json: brandAssignBody(workspace, draft.draftId, "cm_brand_blank_name", "1", {
        target: "BRAND_ASSIGNMENT_TARGET_NEW_BRAND",
        display_name: "   ",
      }),
    });

    expect(rejected.status).toBe(400);
    expect(rejected.body.error.code).toBe("bad_request");
    const stored = await draftOf(app, token, draft.draftId);
    expect(stored.brandId).toBe(brandA.brandId);
    expect(stored.revision).toBe("1");
    expect(await listBrands(app, token)).toHaveLength(2);
    expect((await snapshotOf(app, token, before.deal.dealId)).draftIds).toEqual(before.draftIds);
  });

  it("兩台手機同時改選品牌：較晚的拿到 CONFLICT，資料留在先成功的那一個品牌", async () => {
    const { workspace, token, app, brandA, brandB, draft, before } = await twoBrands();
    const first = await call<BrandAssignmentResultJson>(app, "POST", `/v1/drafts/${draft.draftId}/brand-assignments`, {
      token,
      json: brandAssignBody(workspace, draft.draftId, "cm_brand_race_a", "1", {
        target: "BRAND_ASSIGNMENT_TARGET_EXISTING_BRAND",
        brand_id: brandB.brandId,
      }),
    });
    // 另一台手機還拿著版本 1。
    const late = await call<BrandAssignmentResultJson>(app, "POST", `/v1/drafts/${draft.draftId}/brand-assignments`, {
      token,
      json: brandAssignBody(workspace, draft.draftId, "cm_brand_race_b", "1", {
        target: "BRAND_ASSIGNMENT_TARGET_NEW_BRAND",
        display_name: "第三個品牌",
      }),
    });

    expect(first.body.receipt.status).toBe("RECEIPT_STATUS_APPLIED");
    expect(late.status).toBe(200);
    expect(late.body.receipt.status).toBe("RECEIPT_STATUS_CONFLICT");
    expect(late.body.receipt.revision).toBe("2");
    expect(late.body.receipt.conflicts[0]?.field).toBe("brand_id");
    const stored = await draftOf(app, token, draft.draftId);
    expect(stored.brandId).toBe(brandB.brandId);
    expect(stored.revision).toBe("2");
    expect(await listBrands(app, token)).toHaveLength(2);
    expect((await snapshotOf(app, token, before.deal.dealId)).draftIds ?? []).toEqual([]);
  });

  it("重送改選品牌只生效一次，回同一張回執；新品牌不會多第二個", async () => {
    const { workspace, token, app, brandA, draft, before } = await twoBrands();
    const body = brandAssignBody(workspace, draft.draftId, "cm_brand_new_once", "1", {
      target: "BRAND_ASSIGNMENT_TARGET_NEW_BRAND",
      display_name: "旗艦店導入",
    });
    const first = await call<BrandAssignmentResultJson>(app, "POST", `/v1/drafts/${draft.draftId}/brand-assignments`, { token, json: body });
    const replay = await call<BrandAssignmentResultJson>(app, "POST", `/v1/drafts/${draft.draftId}/brand-assignments`, { token, json: body });

    expect(first.status).toBe(200);
    expect(first.body.receipt.status).toBe("RECEIPT_STATUS_APPLIED");
    expect(replay.body).toEqual(first.body);
    const brands = await listBrands(app, token);
    expect(brands.filter((brand) => brand.displayName === "旗艦店導入")).toHaveLength(1);
    const stored = await draftOf(app, token, draft.draftId);
    expect(stored.brandId).toBe(first.body.brand.brandId);
    expect(stored.brandFacts.map((fact) => fact.brandId)).toEqual([first.body.brand.brandId]);
    expect(stored.revision).toBe("2");
    expect((await snapshotOf(app, token, before.deal.dealId)).draftIds ?? []).toEqual([]);
    expect(await listBrands(app, token)).toHaveLength(3);
    expect(brandA.brandId).not.toBe(first.body.brand.brandId);
  });
});

describe("品牌名稱", () => {
  it("改名：品牌、商機與草稿下一次讀就是新名字，舊版本拿 CONFLICT", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const app = makeApp();
    const created = await createBrandViaDraft(app, token, workspace, "rec_brand_rename", "未命名品牌", "cm_brand_rename_setup");
    const deal = await createDeal(app, token, workspace, "cm_brand_rename_deal", "五店擴點", created.brand.brandId);

    const renamed = await call<BrandMutationResultJson>(app, "POST", `/v1/brands/${created.brand.brandId}/renames`, {
      token,
      json: {
        mutation: { workspace_id: workspace, client_mutation_id: "cm_brand_rename_1", entity_id: created.brand.brandId, base_revision: "1" },
        display_name: "晴禾選品",
      },
    });
    expect(renamed.status).toBe(200);
    expect(renamed.body.receipt.status).toBe("RECEIPT_STATUS_APPLIED");
    expect(renamed.body.brand.displayName).toBe("晴禾選品");
    expect(renamed.body.brand.revision).toBe("2");

    expect((await listBrands(app, token))[0]?.displayName).toBe("晴禾選品");
    const dealRead = await call<DealSnapshotJson>(app, "GET", `/v1/deals/${deal.dealId}`, { token });
    expect(dealRead.body.deal.brandDisplayName).toBe("晴禾選品");
    expect((await draftOf(app, token, created.draft.draftId)).brandDisplayName).toBe("晴禾選品");

    // 另一台手機還拿著版本 1。
    const stale = await call<BrandMutationResultJson>(app, "POST", `/v1/brands/${created.brand.brandId}/renames`, {
      token,
      json: {
        mutation: { workspace_id: workspace, client_mutation_id: "cm_brand_rename_stale", entity_id: created.brand.brandId, base_revision: "1" },
        display_name: "被舊版本蓋掉",
      },
    });
    expect(stale.status).toBe(200);
    expect(stale.body.receipt.status).toBe("RECEIPT_STATUS_CONFLICT");
    expect(stale.body.receipt.revision).toBe("2");
    expect((await listBrands(app, token))[0]?.displayName).toBe("晴禾選品");

    const blank = await call<{ error: { code: string } }>(app, "POST", `/v1/brands/${created.brand.brandId}/renames`, {
      token,
      json: {
        mutation: { workspace_id: workspace, client_mutation_id: "cm_brand_rename_blank", entity_id: created.brand.brandId, base_revision: "2" },
        display_name: "   ",
      },
    });
    expect(blank.status).toBe(400);
    expect((await listBrands(app, token))[0]?.displayName).toBe("晴禾選品");
  });
});

describe("商機接在品牌之後", () => {
  it("品牌確定後才在該品牌裡猜商機：同一品牌寫入，不同品牌不寫入", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const setup = makeApp();
    const brandA = (await createBrandViaDraft(setup, token, workspace, "rec_brand_gate_a", "晴禾選品", "cm_brand_gate_a")).brand;
    const brandB = (await createBrandViaDraft(setup, token, workspace, "rec_brand_gate_b", "山霧設計", "cm_brand_gate_b")).brand;
    const dealA = await createDeal(setup, token, workspace, "cm_deal_gate_a", "五店擴點", brandA.brandId);
    const dealB = await createDeal(setup, token, workspace, "cm_deal_gate_b", "耶誕聯名", brandB.brandId);

    // 模型挑 A 品牌、A 品牌的案子：兩個都寫入（第二場會議接上同一案）。
    const same = appWithGuess({ brandId: brandA.brandId, dealId: dealA.dealId });
    const matched = await createDraft(same, token, "rec_brand_gate_same", "");
    const matchedStored = await draftOf(same, token, matched.draftId);
    expect(matchedStored.brandId).toBe(brandA.brandId);
    expect(matchedStored.dealId).toBe(dealA.dealId);
    expect(matchedStored.assignmentStatus).toBe("DRAFT_ASSIGNMENT_STATUS_SUGGESTED");
    expect(matchedStored.dealShortName).toBe("五店擴點");

    // 模型挑了 A 品牌卻是 B 品牌的案子：案子不寫入，品牌照樣是系統猜的。
    const mismatched = appWithGuess({ brandId: brandA.brandId, dealId: dealB.dealId });
    const rejected = await createDraft(mismatched, token, "rec_brand_gate_mismatch", "");
    const rejectedStored = await draftOf(mismatched, token, rejected.draftId);
    expect(rejectedStored.brandId).toBe(brandA.brandId);
    expect(rejectedStored.dealId ?? "").toBe("");
    expect(rejectedStored.assignmentStatus).toBe("DRAFT_ASSIGNMENT_STATUS_UNASSIGNED");
    const dealBAfter = await snapshotOf(mismatched, token, dealB.dealId);
    expect(dealBAfter.draftIds ?? []).toEqual([]);
  });

  it("品牌還沒確定時，模型猜的商機不寫入", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const setup = makeApp();
    const brand = (await createBrandViaDraft(setup, token, workspace, "rec_brand_none", "晴禾選品", "cm_brand_none")).brand;
    const deal = await createDeal(setup, token, workspace, "cm_deal_none", "五店擴點", brand.brandId);

    // 模型說這是新品牌（品牌還沒建立），同時猜了一個既有案子：案子不能寫入。
    const app = appWithGuess({ brandName: "山霧設計", dealId: deal.dealId });
    const draft = await createDraft(app, token, "rec_brand_unconfirmed", "");
    const stored = await draftOf(app, token, draft.draftId);
    expect(stored.brandAssignmentStatus).toBe("DRAFT_ASSIGNMENT_STATUS_SUGGESTED");
    expect(stored.dealId ?? "").toBe("");
    expect(stored.assignmentStatus).toBe("DRAFT_ASSIGNMENT_STATUS_UNASSIGNED");
    expect((await snapshotOf(app, token, deal.dealId)).draftIds ?? []).toEqual([]);
  });
});

// ---------------------------------------------------------------------------
// 退修（PR #84 審查）：跨帳號品牌 id、未歸品牌復原、孤兒案。三條都從 HTTP 端點重現。
// ---------------------------------------------------------------------------

describe("品牌 id 一定要是真的品牌", () => {
  it("手機在建立草稿時帶別人帳號或沒建立過的品牌 id：不寫入這個帳號，草稿當未歸", async () => {
    const workspaceA = uniqueWorkspace("ws_owner");
    const tokenA = await tokenFor(workspaceA);
    const app = makeApp();
    const brandA = (await createBrandViaDraft(app, tokenA, workspaceA, "rec_phone_req_a", "晴禾選品", "cm_phone_req_a")).brand;

    const workspaceB = uniqueWorkspace("ws_other");
    const tokenB = await tokenFor(workspaceB);
    // 原始請求：測試夾具會先把「手機已知的品牌」補進表，這裡要驗雲端自己的行為。
    const foreign = await call<DraftJson>(app, "POST", "/v1/recordings/rec_phone_req_b/draft", {
      token: tokenB,
      json: draftRequestJson(undefined, brandA.brandId),
    });
    expect(foreign.status).toBe(201);
    expect(foreign.body.brandId).not.toBe(brandA.brandId);
    expect(foreign.body.brandId).toBe("brand_phone_req_b");
    expect(foreign.body.brandAssignmentStatus).toBe("DRAFT_ASSIGNMENT_STATUS_UNASSIGNED");
    expect(foreign.body.brandDisplayName).toBe("未命名品牌");

    const ghost = await call<DraftJson>(app, "POST", "/v1/recordings/rec_phone_req_ghost/draft", {
      token: tokenB,
      json: draftRequestJson(undefined, "brand_ghost"),
    });
    expect(ghost.status).toBe(201);
    expect(ghost.body.brandId).not.toBe("brand_ghost");
    expect(ghost.body.brandDisplayName).toBe("未命名品牌");

    // 可挑的品牌清單是空的：未命名的備用品牌只是草稿的落腳處，不進清單。
    expect(await listBrands(app, tokenB)).toEqual([]);
    // 但品牌表真的有這兩列（不是「有 id 沒有列」），而且沒有被別人的 id 污染。
    const { env, runInDurableObject } = await import("cloudflare:test");
    const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(workspaceB));
    const tableIds = await runInDurableObject(stub, (_instance, state) =>
      state.storage.sql
        .exec("SELECT brand_id FROM brand ORDER BY brand_id")
        .toArray()
        .map((row) => (row as { brand_id: string }).brand_id),
    );
    expect(tableIds).toEqual(["brand_phone_req_b", "brand_phone_req_ghost"]);

    // A 帳號一個字都沒被動到。
    const brandsA = (await listBrands(app, tokenA)).map((brand) => brand.brandId);
    expect(brandsA).toContain(brandA.brandId);
    expect(brandsA).not.toContain("brand_phone_req_b");
  });

  it("在沒建立過的品牌底下開案：404，不寫商機也不建品牌", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const app = makeApp();
    const rejected = await call<{ error: { code: string } }>(app, "POST", "/v1/brands/brand_ghost/deals", {
      token,
      json: createDealBody(workspace, "brand_ghost", "cm_deal_ghost", "五店擴點"),
    });
    expect(rejected.status).toBe(404);
    expect(rejected.body.error.code).toBe("not_found");
    expect((await listBrands(app, token)).map((brand) => brand.brandId)).not.toContain("brand_ghost");
    expect((await call<DealListJson>(app, "GET", "/v1/brands/brand_ghost/deals", { token })).body.deals ?? []).toEqual([]);
  });

  it("未歸草稿改選後，用回執的 previousBrandId 反向復原：回到原本的備用品牌，資料一起回來", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const setup = makeApp();
    const brandA = (await createBrandViaDraft(setup, token, workspace, "rec_undo_req_a", "晴禾選品", "cm_undo_req_a")).brand;

    const app = appWithGuess({});
    const draft = await createDraft(app, token, "rec_undo_req", "");
    expect(draft.brandAssignmentStatus).toBe("DRAFT_ASSIGNMENT_STATUS_UNASSIGNED");
    const fallbackId = draft.brandId ?? "";
    expect(fallbackId).toBe("brand_undo_req");
    // 備用品牌是真的品牌列，讀得到名字（未命名的備用品牌不進可挑清單）。
    expect(draft.brandDisplayName).toBe("未命名品牌");
    const listedIds = (await listBrands(app, token)).map((brand) => brand.brandId);
    expect(listedIds).toContain(brandA.brandId);
    expect(listedIds).not.toContain(fallbackId);
    await addFact(app, token, workspace, draft.draftId, "budget_owner", "預算由營運長核准");

    const moved = await assignBrand(app, token, workspace, draft.draftId, "cm_undo_req_move", "1", {
      target: "BRAND_ASSIGNMENT_TARGET_EXISTING_BRAND",
      brand_id: brandA.brandId,
    });
    expect(moved.previousBrandId).toBe(fallbackId);

    // 4 秒內按復原：照回執的 previousBrandId 送回反向動作。
    const undo = await call<BrandAssignmentResultJson>(app, "POST", `/v1/drafts/${draft.draftId}/brand-assignments`, {
      token,
      json: brandAssignBody(workspace, draft.draftId, "cm_undo_req_back", moved.receipt.revision, {
        target: "BRAND_ASSIGNMENT_TARGET_EXISTING_BRAND",
        brand_id: moved.previousBrandId,
      }),
    });
    expect(undo.status).toBe(200);
    expect(undo.body.receipt.status).toBe("RECEIPT_STATUS_APPLIED");
    expect(undo.body.brand.brandId).toBe(fallbackId);
    expect(undo.body.brand.displayName).toBe("未命名品牌");

    const stored = await draftOf(app, token, draft.draftId);
    expect(stored.brandId).toBe(fallbackId);
    expect(stored.brandDisplayName).toBe("未命名品牌");
    expect(stored.brandFacts.map((fact) => fact.brandId)).toEqual([fallbackId]);
  });

  it("未歸草稿先新增商機：商機掛在品牌表看得到的品牌底下，建立新品牌也不會變孤兒", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const app = appWithGuess({});
    const draft = await createDraft(app, token, "rec_orphan_req", "");
    expect(draft.brandId).toBe("brand_orphan_req");

    // 備用品牌已是真品牌：在它底下開新案是合法的。
    const dealRes = await call<DealMutationResultJson>(app, "POST", `/v1/drafts/${draft.draftId}/assignments`, {
      token,
      json: {
        mutation: { workspace_id: workspace, client_mutation_id: "cm_orphan_req_deal", entity_id: draft.draftId, base_revision: "1" },
        target: "DRAFT_ASSIGNMENT_TARGET_NEW_DEAL",
        brand_id: draft.brandId,
        short_name: "官網改版",
      },
    });
    expect(dealRes.status).toBe(200);
    const deal = dealRes.body.deal;
    expect(deal.brandId).toBe(draft.brandId);
    expect((await listBrands(app, token)).map((brand) => brand.brandId)).toContain(deal.brandId);

    // 業務把這個品牌命名：案子仍掛在一個品牌表看得到的品牌底下，不是孤兒。
    const assigned = await assignBrand(app, token, workspace, draft.draftId, "cm_orphan_req_brand", dealRes.body.receipt.revision, {
      target: "BRAND_ASSIGNMENT_TARGET_NEW_BRAND",
      display_name: "山霧設計",
    });
    const brands = (await listBrands(app, token)).map((brand) => brand.brandId);
    expect(brands).toContain(deal.brandId);
    expect(brands).toContain(assigned.brand.brandId);
    const snapshot = await snapshotOf(app, token, deal.dealId);
    expect(snapshot.deal.brandId).toBe(deal.brandId);
    expect(snapshot.deal.brandDisplayName).toBe("未命名品牌");
  });

  it("不變量：所有草稿、商機與事實引用的品牌，都在品牌表裡（草稿一建立就建列）", async () => {
    const { env, runInDurableObject } = await import("cloudflare:test");
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const app = makeApp();
    const first = await createBrandViaDraft(app, token, workspace, "rec_inv_req_first", "晴禾選品", "cm_inv_req_first");

    // 三種草稿：未歸、模型猜既有品牌、手機指定既有品牌。
    const unassigned = await createDraft(app, token, "rec_inv_req_unassigned", "");
    const guessed = await createDraft(appWithGuess({ brandId: first.brand.brandId }), token, "rec_inv_req_guessed", "");
    const phone = await createDraft(app, token, "rec_inv_req_phone", first.brand.brandId);
    await addFact(app, token, workspace, unassigned.draftId, "budget_owner", "預算由營運長核准");

    // 在未歸草稿的備用品牌底下開新案。
    const dealRes = await call<DealMutationResultJson>(app, "POST", `/v1/drafts/${unassigned.draftId}/assignments`, {
      token,
      json: {
        mutation: { workspace_id: workspace, client_mutation_id: "cm_inv_req_deal", entity_id: unassigned.draftId, base_revision: "1" },
        target: "DRAFT_ASSIGNMENT_TARGET_NEW_DEAL",
        brand_id: unassigned.brandId,
        short_name: "門市盤點",
      },
    });
    expect(dealRes.status).toBe(200);
    expect(guessed.brandId).toBe(first.brand.brandId);
    expect(phone.brandId).toBe(first.brand.brandId);

    const listed = new Set((await listBrands(app, token)).map((brand) => brand.brandId));
    const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(workspace));
    const tableBrands = await runInDurableObject(stub, (_instance, state) =>
      state.storage.sql
        .exec("SELECT brand_id FROM brand")
        .toArray()
        .map((row) => (row as { brand_id: string }).brand_id),
    );
    const refs = await runInDurableObject(stub, (_instance, state) => {
      const rows = state.storage.sql
        .exec(
          `SELECT 'draft' AS kind, draft_id AS id, brand_id AS brand_id FROM draft
           UNION ALL SELECT 'deal', deal_id, brand_id FROM deal
           UNION ALL SELECT 'brand_fact', brand_fact_id, brand_id FROM brand_fact`,
        )
        .toArray() as { kind: string; id: string; brand_id: string }[];
      return rows.map((row) => ({ kind: row.kind, id: row.id, brandId: row.brand_id }));
    });
    // 每一條引用都對得到品牌表；沒有任何「有 id 沒有列」的品牌。
    expect(refs.filter((ref) => !tableBrands.includes(ref.brandId))).toEqual([]);
    // 每一筆案子的品牌一定看得到（有案子就代表有列），不會變成清單外的孤兒。
    expect(refs.filter((ref) => ref.kind === "deal" && !listed.has(ref.brandId))).toEqual([]);
    // 草稿讀得到品牌顯示名稱（未命名也有名字），案子、事實也讀得到。
    for (const draft of [unassigned, guessed, phone]) {
      const stored = await draftOf(app, token, draft.draftId);
      expect(stored.brandDisplayName?.length ?? 0).toBeGreaterThan(0);
    }
    expect((await snapshotOf(app, token, dealRes.body.deal.dealId)).deal.brandDisplayName).toBe("未命名品牌");
  });
});


describe("單獨建立品牌（票 #246）", () => {
  it("建立品牌：去頭尾空白、回應沿用 Brand、沒有會議也在清單", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const app = makeApp();

    const created = await call<BrandJson>(app, "POST", "/v1/brands", {
      token,
      json: { request_id: "brand_req_create_1", display_name: "  山霧設計  " },
    });
    expect(created.status).toBe(201);
    expect(created.body.workspaceId).toBe(workspace);
    expect(created.body.brandId).toMatch(/^brand_/);
    expect(created.body.displayName).toBe("山霧設計");
    expect(created.body.revision).toBe("1");
    expect(created.body.createdAt).toBeTruthy();
    expect(created.body.updatedAt).toBeTruthy();
    expect(Object.keys(created.body).sort()).toEqual(["brandId", "createdAt", "displayName", "revision", "updatedAt", "workspaceId"]);

    const listed = await listBrands(app, token);
    expect(listed.map((brand) => [brand.brandId, brand.displayName])).toEqual([[created.body.brandId, "山霧設計"]]);

    // 名稱剛好叫「未命名品牌」也是業務自己取的名字，不是草稿的備用品牌：建立後照樣列得出來。
    const named = await call<BrandJson>(app, "POST", "/v1/brands", {
      token,
      json: { request_id: "brand_req_create_unnamed", display_name: "未命名品牌" },
    });
    expect(named.status).toBe(201);
    expect(named.body.displayName).toBe("未命名品牌");
    expect((await listBrands(app, token)).map((brand) => brand.brandId)).toContain(named.body.brandId);
  });

  it("同一個 request_id 重送回同一個品牌，不多建；同名不同 request_id 照建不合併", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const app = makeApp();
    const body = { request_id: "brand_req_replay", display_name: "山霧設計" };

    const first = await call<BrandJson>(app, "POST", "/v1/brands", { token, json: body });
    const replay = await call<BrandJson>(app, "POST", "/v1/brands", { token, json: body });
    expect(first.status).toBe(201);
    expect(replay.status).toBe(201);
    expect(replay.body).toEqual(first.body);
    expect(await listBrands(app, token)).toHaveLength(1);

    // 同一個 id 換名字也不能偷偷建第二個或改名：回同一個品牌。
    const sameIdOtherName = await call<BrandJson>(app, "POST", "/v1/brands", {
      token,
      json: { request_id: "brand_req_replay", display_name: "別的名字" },
    });
    expect(sameIdOtherName.status).toBe(201);
    expect(sameIdOtherName.body).toEqual(first.body);
    expect(await listBrands(app, token)).toHaveLength(1);

    // 不同 request_id、同名：不擋也不合併。
    const sameName = await call<BrandJson>(app, "POST", "/v1/brands", {
      token,
      json: { request_id: "brand_req_same_name", display_name: "山霧設計" },
    });
    expect(sameName.status).toBe(201);
    expect(sameName.body.brandId).not.toBe(first.body.brandId);
    expect((await listBrands(app, token)).filter((brand) => brand.displayName === "山霧設計")).toHaveLength(2);

    // 同一個編號被別的端點用過：明確 409，不會把別人的回執當成品牌。
    await createDeal(app, token, workspace, "brand_req_used_by_deal", "五店擴點", first.body.brandId);
    const reused = await call<{ error: { code: string } }>(app, "POST", "/v1/brands", {
      token,
      json: { request_id: "brand_req_used_by_deal", display_name: "第三個品牌" },
    });
    expect(reused.status).toBe(409);
    expect(reused.body.error.code).toBe("conflict");
    expect(await listBrands(app, token)).toHaveLength(2);
  });

  it("名稱不合格與 request_id 不合格：400 bad_request，不多出半個品牌", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const app = makeApp();

    const badNames: readonly [string, string][] = [
      ["   ", "品牌名稱不可空白"],
      ["一".repeat(41), "品牌名稱最多 40 字"],
      ["山霧\n設計", "品牌名稱不可含換行或其他控制字元"],
      ["山霧\t設計", "品牌名稱不可含換行或其他控制字元"],
    ];
    for (const [index, [displayName, message]] of badNames.entries()) {
      const rejected = await call<{ error: { code: string; message: string } }>(app, "POST", "/v1/brands", {
        token,
        json: { request_id: `brand_req_bad_name_${index}`, display_name: displayName },
      });
      expect(rejected.status, displayName).toBe(400);
      expect(rejected.body.error.code, displayName).toBe("bad_request");
      expect(rejected.body.error.message, displayName).toBe(message);
    }
    for (const requestId of ["", "has space", "../bad", "a".repeat(200)]) {
      const rejected = await call<{ error: { code: string } }>(app, "POST", "/v1/brands", {
        token,
        json: { request_id: requestId, display_name: "山霧設計" },
      });
      expect(rejected.status, requestId).toBe(400);
      expect(rejected.body.error.code, requestId).toBe("bad_request");
    }
    expect(await listBrands(app, token)).toEqual([]);
  });

  it("兩個帳號互相看不到對方的品牌：清單依登入帳號隔離，同一個 request_id 各自建各自的", async () => {
    const app = makeApp();
    const workspaceA = uniqueWorkspace("ws_owner_a");
    const tokenA = await tokenFor(workspaceA);
    const workspaceB = uniqueWorkspace("ws_owner_b");
    const tokenB = await tokenFor(workspaceB);

    const brandA = await call<BrandJson>(app, "POST", "/v1/brands", {
      token: tokenA,
      json: { request_id: "brand_req_shared", display_name: "甲的獨家品牌" },
    });
    expect(brandA.status).toBe(201);
    expect((await listBrands(app, tokenB)).map((brand) => brand.displayName)).not.toContain("甲的獨家品牌");
    expect(await listBrands(app, tokenB)).toEqual([]);

    const brandB = await call<BrandJson>(app, "POST", "/v1/brands", {
      token: tokenB,
      json: { request_id: "brand_req_shared", display_name: "乙的品牌" },
    });
    expect(brandB.status).toBe(201);
    expect(brandB.body.brandId).not.toBe(brandA.body.brandId);
    expect((await listBrands(app, tokenA)).map((brand) => brand.brandId)).toEqual([brandA.body.brandId]);
    expect((await listBrands(app, tokenB)).map((brand) => brand.brandId)).toEqual([brandB.body.brandId]);
  });

  it("品牌名稱不進日誌：只記路由與結果類別", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const app = makeApp();
    const logs: string[] = [];
    const spy = vi.spyOn(console, "log").mockImplementation((line: unknown) => {
      logs.push(String(line));
    });
    try {
      const created = await call<BrandJson>(app, "POST", "/v1/brands", {
        token,
        json: { request_id: "brand_req_log", display_name: "秘密品牌名稱XYZ" },
      });
      expect(created.status).toBe(201);
    } finally {
      spy.mockRestore();
    }
    expect(logs.length).toBeGreaterThan(0);
    expect(logs.some((line) => line.includes("brand_create"))).toBe(true);
    expect(logs.join("\n")).not.toContain("秘密品牌名稱");
  });
});
