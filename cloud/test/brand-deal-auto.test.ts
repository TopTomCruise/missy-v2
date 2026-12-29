import { describe, expect, it } from "vitest";
import { env, runInDurableObject } from "cloudflare:test";

import { migrate, SCHEMA_VERSION, type SqlExecutor } from "../src/migrations";
import { isGenericEntityName, planAutoEntityCreation, projectEntityAuto, type BrandAutoFact, type DealAutoFact } from "../src/entityAutoFacts";
import vector from "../../contract/vectors/brand-deal-auto.json";
import { call, createDraft, makeApp, tokenFor, uniqueWorkspace } from "./support";
import { createFakeProviders } from "../src/providers/index";
import { FIXED_DRAFT_PLAN, type DraftPlan } from "../src/providers/llm";

type App = ReturnType<typeof makeApp>;

interface AutoActionJson {
  kind: string;
  draftId: string;
  itemId?: string;
  dealId?: string;
  state: string;
  text?: string;
}

interface SimilarCandidateJson {
  entityId: string;
  displayName: string;
  brandId?: string;
  brandDisplayName?: string;
}

interface DraftWithAutoJson {
  draftId: string;
  revision: string;
  brandId: string;
  brandDisplayName: string;
  brandAssignmentStatus: string;
  dealId?: string;
  dealShortName?: string;
  assignmentStatus: string;
  autoAssignmentState?: string;
  autoActions?: AutoActionJson[];
  similarBrands?: SimilarCandidateJson[];
  similarDeals?: SimilarCandidateJson[];
  todos: { todoId: string; state: string; dealId?: string; autoState?: string; revision: string }[];
  brandFacts: { brandFactId: string; brandId: string; dealId?: string }[];
}

interface BrandListJson {
  brands: { brandId: string; displayName: string; revision: string }[];
}

interface DealListJson {
  deals: { dealId: string; brandId: string; shortName: string; revision: string }[];
}

interface UndoResultJson {
  receipt: { status: string; revision: string };
  draft: DraftWithAutoJson;
  keptTodoCount?: number;
  keptCount?: number;
  removedBrandId?: string;
  removedDealId?: string;
}

function appWithPlan(patch: Partial<DraftPlan>): App {
  return makeApp({
    providers: createFakeProviders({
      llm: { plan: { ...FIXED_DRAFT_PLAN, ...patch } },
    }),
  });
}

async function listBrands(app: App, token: string): Promise<BrandListJson["brands"]> {
  return (await call<BrandListJson>(app, "GET", "/v1/brands", { token })).body.brands ?? [];
}

async function listAllDeals(app: App, token: string): Promise<DealListJson["deals"]> {
  return (await call<DealListJson>(app, "GET", "/v1/deals", { token })).body.deals ?? [];
}

async function undoAuto(
  app: App,
  token: string,
  workspace: string,
  draftId: string,
  baseRevision: string,
  mutationId: string,
  scope = "DRAFT_AUTO_UNDO_SCOPE_ALL",
): Promise<UndoResultJson> {
  const res = await call<UndoResultJson>(app, "POST", `/v1/drafts/${draftId}/auto-actions/undo`, {
    token,
    json: {
      mutation: {
        workspace_id: workspace,
        client_mutation_id: mutationId,
        entity_id: draftId,
        base_revision: baseRevision,
      },
      scope,
    },
  });
  expect(res.status).toBe(200);
  return res.body;
}

describe("票 #510：新客戶與新案子直接建好、改名、復原與相近候選", () => {
  it("新品牌＋新商機 → 直接建好並把草稿與待辦歸進去；一次復原回到原樣不留空品牌或商機", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const app = appWithPlan({
      suggestedBrandName: "星河咖啡",
      suggestedDealShortName: "雙北加盟",
    });

    const created = (await createDraft(app, token, "rec_new_bd_1", "")) as unknown as DraftWithAutoJson;
    expect(created.brandDisplayName).toBe("星河咖啡");
    expect(created.dealShortName).toBe("雙北加盟");
    expect(created.dealId).toBeTruthy();
    expect(created.todos.length).toBeGreaterThan(0);
    expect(created.todos.every((todo) => todo.dealId === created.dealId && todo.state === "TODO_STATE_ADDED")).toBe(true);
    expect(created.autoActions?.some((a) => a.kind === "DRAFT_AUTO_ACTION_KIND_CREATE_BRAND" && a.state === "DRAFT_AUTO_STATE_APPLIED" && a.text === "星河咖啡")).toBe(true);
    expect(created.autoActions?.some((a) => a.kind === "DRAFT_AUTO_ACTION_KIND_CREATE_DEAL" && a.state === "DRAFT_AUTO_STATE_APPLIED" && a.text === "雙北加盟")).toBe(true);

    const brandsBefore = await listBrands(app, token);
    const dealsBefore = await listAllDeals(app, token);
    expect(brandsBefore).toHaveLength(1);
    expect(dealsBefore).toHaveLength(1);
    const createdBrandId = created.brandId;
    const createdDealId = created.dealId!;

    // 一次全部復原 → 兩個都刪掉，品牌與商機清單回到空
    const undone = await undoAuto(app, token, workspace, created.draftId, created.revision, "cm_undo_bd_1");
    expect(undone.receipt.status).toBe("RECEIPT_STATUS_APPLIED");
    expect(undone.removedBrandId).toBe(createdBrandId);
    expect(undone.removedDealId).toBe(createdDealId);
    expect(undone.draft.dealId ?? "").toBe("");
    expect(undone.draft.brandAssignmentStatus).toBe("DRAFT_ASSIGNMENT_STATUS_UNASSIGNED");
    expect(undone.draft.assignmentStatus).toBe("DRAFT_ASSIGNMENT_STATUS_UNASSIGNED");
    expect(undone.draft.todos.every((todo) => (todo.dealId ?? "") === "" && todo.state === "TODO_STATE_SUGGESTED")).toBe(true);
    expect(undone.draft.autoActions?.some((a) => a.kind === "DRAFT_AUTO_ACTION_KIND_CREATE_BRAND" && a.state === "DRAFT_AUTO_STATE_UNDONE")).toBe(true);
    expect(undone.draft.autoActions?.some((a) => a.kind === "DRAFT_AUTO_ACTION_KIND_CREATE_DEAL" && a.state === "DRAFT_AUTO_STATE_UNDONE")).toBe(true);
    expect(await listBrands(app, token)).toEqual([]);
    expect(await listAllDeals(app, token)).toEqual([]);

    // 重送同一個 clientMutationId 冪等
    const replay = await undoAuto(app, token, workspace, created.draftId, created.revision, "cm_undo_bd_1");
    expect(replay).toEqual(undone);

    // 換一個新的 clientMutationId 再按一次復原仍冪等不報錯
    const again = await undoAuto(app, token, workspace, created.draftId, undone.draft.revision, "cm_undo_bd_2");
    expect(again.receipt.status).toBe("RECEIPT_STATUS_APPLIED");
    expect(again.removedBrandId ?? "").toBe("");
    expect(again.removedDealId ?? "").toBe("");
  });

  it("使用者在新商機加了往來紀錄才復原 → 保留商機、品牌與紀錄，不刪客戶資料", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const app = appWithPlan({
      suggestedBrandName: "晨光烘焙",
      suggestedDealShortName: "母親節禮盒",
    });

    const created = (await createDraft(app, token, "rec_keep_note", "")) as unknown as DraftWithAutoJson;
    const dealId = created.dealId!;
    const noteRes = await call(app, "POST", `/v1/deals/${dealId}/notes`, {
      token,
      json: {
        mutation: { workspace_id: workspace, client_mutation_id: "cm_note_keep", entity_id: dealId, base_revision: "0" },
        text: "客戶寄來試吃回饋",
        occurred_on: "2026-12-20",
      },
    });
    expect(noteRes.status).toBe(200);

    const undone = await undoAuto(app, token, workspace, created.draftId, created.revision, "cm_undo_keep_note");
    expect(undone.receipt.status).toBe("RECEIPT_STATUS_APPLIED");
    expect(undone.removedDealId ?? "").toBe("");
    expect(undone.removedBrandId ?? "").toBe("");
    expect(undone.keptCount).toBeGreaterThanOrEqual(2);
    expect((await listBrands(app, token)).map((b) => b.brandId)).toContain(created.brandId);
    expect((await listAllDeals(app, token)).map((d) => d.dealId)).toContain(dealId);
    expect(undone.draft.autoActions?.some((a) => a.kind === "DRAFT_AUTO_ACTION_KIND_CREATE_DEAL" && a.state === "DRAFT_AUTO_STATE_KEPT")).toBe(true);
    expect(undone.draft.autoActions?.some((a) => a.kind === "DRAFT_AUTO_ACTION_KIND_CREATE_BRAND" && a.state === "DRAFT_AUTO_STATE_KEPT")).toBe(true);
  });

  it("使用者把新建品牌改名但沒動商機 → 復原刪掉空商機、保留改過名的品牌", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const app = appWithPlan({
      suggestedBrandName: "海風選品",
      suggestedDealShortName: "快閃店",
    });

    const created = (await createDraft(app, token, "rec_rename_brand", "")) as unknown as DraftWithAutoJson;
    const renameRes = await call(app, "POST", `/v1/brands/${created.brandId}/renames`, {
      token,
      json: {
        mutation: { workspace_id: workspace, client_mutation_id: "cm_ren_brand", entity_id: created.brandId, base_revision: "1" },
        display_name: "海風生活選品",
      },
    });
    expect(renameRes.status).toBe(200);

    const undone = await undoAuto(app, token, workspace, created.draftId, created.revision, "cm_undo_ren_brand");
    expect(undone.removedDealId).toBe(created.dealId);
    expect(undone.removedBrandId ?? "").toBe("");
    const brands = await listBrands(app, token);
    expect(brands).toHaveLength(1);
    expect(brands[0]?.displayName).toBe("海風生活選品");
    expect(await listAllDeals(app, token)).toEqual([]);
  });

  it("使用者把新建商機改名 → 復原保留商機與所屬品牌", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const app = appWithPlan({
      suggestedBrandName: "雲杉戶外",
      suggestedDealShortName: "登山包",
    });

    const created = (await createDraft(app, token, "rec_rename_deal", "")) as unknown as DraftWithAutoJson;
    const renameRes = await call(app, "POST", `/v1/deals/${created.dealId}/renames`, {
      token,
      json: {
        mutation: { workspace_id: workspace, client_mutation_id: "cm_ren_deal", entity_id: created.dealId, base_revision: "1" },
        short_name: "夏季登山包團購",
      },
    });
    expect(renameRes.status).toBe(200);

    const undone = await undoAuto(app, token, workspace, created.draftId, created.revision, "cm_undo_ren_deal");
    expect(undone.removedDealId ?? "").toBe("");
    expect(undone.removedBrandId ?? "").toBe("");
    expect((await listAllDeals(app, token))[0]?.shortName).toBe("夏季登山包團購");
    expect((await listBrands(app, token))[0]?.displayName).toBe("雲杉戶外");
  });

  it("重送同一場與連兩場談同一個新客戶（含公司尾綴差異）→ 只建一個品牌，第二場列出相近候選", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const app1 = appWithPlan({ suggestedBrandName: "星河咖啡", suggestedDealShortName: "雙北加盟" });
    const first = (await createDraft(app1, token, "rec_dup_1", "")) as unknown as DraftWithAutoJson;
    const retry = (await createDraft(app1, token, "rec_dup_1", "")) as unknown as DraftWithAutoJson;
    expect(retry.draftId).toBe(first.draftId);
    expect(await listBrands(app1, token)).toHaveLength(1);
    expect(await listAllDeals(app1, token)).toHaveLength(1);

    // 另一場錄音但名稱加了股份有限公司
    const app2 = appWithPlan({ suggestedBrandName: "星河咖啡股份有限公司", suggestedDealShortName: "高雄展店" });
    const second = (await createDraft(app2, token, "rec_dup_2", "")) as unknown as DraftWithAutoJson;
    expect(second.brandAssignmentStatus).toBe("DRAFT_ASSIGNMENT_STATUS_UNASSIGNED");
    expect(second.dealId ?? "").toBe("");
    expect(second.similarBrands?.map((b) => b.entityId)).toEqual([first.brandId]);
    expect(await listBrands(app2, token)).toHaveLength(1);
  });

  it.each(["案子", "新案", "新案子", "這案", "這個案子", "案件", "新案件", "案子2", "新案A"])("「%s」是泛稱，不拿來當商機名", (name) => {
    expect(isGenericEntityName(name, "deal")).toBe(true);
  });

  it.each(["門市擴點案", "茶包禮盒提案", "案場安裝"])("「%s」是真的名字", (name) => {
    expect(isGenericEntityName(name, "deal")).toBe(false);
  });

  it("泛稱與非業務通話不建任何品牌或商機；只聽得出品牌名時不建假商機", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);

    const genericApp = appWithPlan({ suggestedBrandName: "新客戶", suggestedDealShortName: "未命名商機" });
    const genericDraft = (await createDraft(genericApp, token, "rec_generic", "")) as unknown as DraftWithAutoJson;
    expect(genericDraft.brandAssignmentStatus).toBe("DRAFT_ASSIGNMENT_STATUS_UNASSIGNED");
    expect(genericDraft.dealId ?? "").toBe("");
    expect(await listBrands(genericApp, token)).toEqual([]);

    const privateApp = appWithPlan({ isBusiness: false, suggestedBrandName: "王媽媽便當", suggestedDealShortName: "晚餐" });
    const privateDraft = (await createDraft(privateApp, token, "rec_private", "")) as unknown as DraftWithAutoJson;
    expect(privateDraft.brandAssignmentStatus).toBe("DRAFT_ASSIGNMENT_STATUS_UNASSIGNED");
    expect(privateDraft.dealId ?? "").toBe("");
    expect(await listBrands(privateApp, token)).toEqual([]);

    const brandOnlyApp = appWithPlan({ suggestedBrandName: "青鳥書店", suggestedDealShortName: "新專案" });
    const brandOnlyDraft = (await createDraft(brandOnlyApp, token, "rec_brand_only", "")) as unknown as DraftWithAutoJson;
    expect(brandOnlyDraft.brandDisplayName).toBe("青鳥書店");
    expect(brandOnlyDraft.dealId ?? "").toBe("");
    expect(await listBrands(brandOnlyApp, token)).toHaveLength(1);
    expect(await listAllDeals(brandOnlyApp, token)).toEqual([]);
  });

  it("相近商機不重複建立，直接列出可點選的既有商機", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const app1 = appWithPlan({ suggestedBrandName: "山嵐茶業", suggestedDealShortName: "五店擴點" });
    const first = (await createDraft(app1, token, "rec_sd_1", "")) as unknown as DraftWithAutoJson;

    const app2 = appWithPlan({ brandId: first.brandId, suggestedDealShortName: "五店擴點計畫" });
    const second = (await createDraft(app2, token, "rec_sd_2", "")) as unknown as DraftWithAutoJson;
    expect(second.brandId).toBe(first.brandId);
    expect(second.dealId ?? "").toBe("");
    expect(second.similarDeals?.map((d) => d.entityId)).toEqual([first.dealId]);
    expect(await listAllDeals(app2, token)).toHaveLength(1);
  });

  it("跨租戶隔離：模型吐別帳號的 similarBrandIds 不會外洩也不阻擋建立", async () => {
    const wsA = uniqueWorkspace("ws_a");
    const tokenA = await tokenFor(wsA);
    const appA = appWithPlan({ suggestedBrandName: "別家品牌" });
    const foreign = (await createDraft(appA, tokenA, "rec_foreign", "")) as unknown as DraftWithAutoJson;

    const wsB = uniqueWorkspace("ws_b");
    const tokenB = await tokenFor(wsB);
    const appB = appWithPlan({ similarBrandIds: [foreign.brandId], suggestedBrandName: "我的品牌" });
    const mine = (await createDraft(appB, tokenB, "rec_mine", "")) as unknown as DraftWithAutoJson;
    expect(mine.brandDisplayName).toBe("我的品牌");
    expect(mine.similarBrands ?? []).toEqual([]);
  });

  it("contract/vectors/brand-deal-auto.json 黃金向量逐例通過", () => {
    for (const c of vector.creationCases) {
      const plan = planAutoEntityCreation(c.input);
      expect(plan.brand.kind, c.name).toBe(c.expect.brandAction);
      expect(plan.deal.kind, c.name).toBe(c.expect.dealAction);
      expect(plan.similarBrandIds, c.name).toEqual(c.expect.similarBrandIds);
      expect(plan.similarDealIds, c.name).toEqual(c.expect.similarDealIds);
      if (c.expect.brandName !== undefined && plan.brand.kind === "create") {
        expect(plan.brand.displayName, c.name).toBe(c.expect.brandName);
      }
      if (c.expect.dealShortName !== undefined && plan.deal.kind === "create") {
        expect(plan.deal.shortName, c.name).toBe(c.expect.dealShortName);
      }
    }
    for (const c of vector.undoCases) {
      const result = projectEntityAuto({
        brand: c.input.brand as BrandAutoFact | null,
        deal: c.input.deal as DealAutoFact | null,
        undoRequested: c.input.undoRequested,
      });
      expect(result, c.name).toMatchObject(c.expect);
    }
  });

  it("V39 → V40 遷移只增不改且重跑冪等", async () => {
    const workspace = uniqueWorkspace();
    const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(workspace));
    const check = await runInDurableObject(stub, (_instance, state) => {
      const sql = state.storage.sql as unknown as SqlExecutor;
      const tables = sql.exec("SELECT name FROM sqlite_master WHERE type = 'table'").toArray() as { name: string }[];
      for (const table of tables) sql.exec(`DROP TABLE "${table.name}"`);
      const v39 = migrate(sql, 39);
      const v40 = migrate(sql);
      sql.exec("DELETE FROM schema_migration WHERE version = 40");
      const rerun = migrate(sql);
      const added = sql
        .exec("SELECT name FROM sqlite_master WHERE type = 'table' AND name IN ('draft_auto_brand', 'draft_auto_deal', 'draft_similar_candidate') ORDER BY name")
        .toArray() as { name: string }[];
      return { v39, v40, rerun, added: added.map((t) => t.name) };
    });
    expect(check.v39).toBe(39);
    expect(check.v40).toBe(SCHEMA_VERSION);
    expect(check.rerun).toBe(SCHEMA_VERSION);
    expect(check.added).toEqual(["draft_auto_brand", "draft_auto_deal", "draft_similar_candidate"]);
  });
});
