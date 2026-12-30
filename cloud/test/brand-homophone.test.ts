import { describe, expect, it } from "vitest";
import { env, runInDurableObject } from "cloudflare:test";

import { DealStage } from "../../contract/gen/ts/missy/v2/deal_pb.js";
import { DRAFT_SYSTEM } from "../src/draftProtocol";
import { planAutoEntityCreation } from "../src/entityAutoFacts";
import type { SqlExecutor } from "../src/migrations";
import { saveProgressAsk } from "../src/progressAsk";
import { createFakeProviders } from "../src/providers/index";
import { FIXED_DRAFT_PLAN, type DraftPlan } from "../src/providers/llm";
import {
  BRAND_QINGHE,
  call,
  createDeal,
  draftRequestJson,
  makeApp,
  tokenFor,
  uniqueWorkspace,
  type DealSnapshotJson,
  type DraftJson,
} from "./support";

type App = ReturnType<typeof makeApp>;

function appWithPlan(patch: Partial<DraftPlan>): App {
  return makeApp({
    providers: createFakeProviders({
      llm: { plan: { ...FIXED_DRAFT_PLAN, ...patch } },
    }),
  });
}

async function seedExistingBrand(workspace: string, brandId = BRAND_QINGHE, displayName = "晴禾選品") {
  const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(workspace));
  await runInDurableObject(stub, (_instance, state) => {
    state.storage.sql.exec(
      "INSERT OR REPLACE INTO brand (brand_id, display_name, revision, created_at, updated_at, listed) VALUES (?, ?, 1, '2026-12-01T00:00:00Z', '2026-12-01T00:00:00Z', 1)",
      brandId,
      displayName,
    );
  });
}

async function createHomophoneDraft(app: App, token: string, recordingId: string, transcript = "剛剛跟青禾選品對了一下進度") {
  const res = await call<DraftJson>(app, "POST", `/v1/recordings/${recordingId}/draft`, {
    token,
    json: draftRequestJson(transcript, undefined),
  });
  expect([200, 201]).toContain(res.status);
  return res.body;
}

describe("票 #577 第 2、3 點：同音錯字唯一既有品牌直接歸，兩個以上或疑似另一家不硬歸", () => {
  it("prompt 明定：唯一既有品牌（含同音錯字／簡稱／後綴）直接填 brandId；兩個以上或疑似另一家放 similarBrandIds", () => {
    expect(DRAFT_SYSTEM).toContain("唯一一家");
    expect(DRAFT_SYSTEM).toContain("直接把那一家填進 brandId");
    expect(DRAFT_SYSTEM).toContain("兩個以上可能");
    expect(DRAFT_SYSTEM).toContain("similarBrandIds");
  });

  it("模型同時填了 brandId 與另一個有效的 similarBrandIds → 程式擋下不硬歸，保留兩個候選", () => {
    const plan = planAutoEntityCreation({
      isBusiness: true,
      requestedBrandId: null,
      requestedDealId: null,
      existingBrands: [
        { brandId: "brand_qinghe", displayName: "晴禾選品" },
        { brandId: "brand_qinghe_trade", displayName: "青禾貿易" },
      ],
      existingDeals: [],
      model: {
        brandId: "brand_qinghe",
        similarBrandIds: ["brand_qinghe_trade"],
        suggestedDealShortName: "官網改版",
      },
    });
    expect(plan.brand).toEqual({
      kind: "similar",
      candidateIds: ["brand_qinghe", "brand_qinghe_trade"],
    });
    expect(plan.similarBrandIds).toEqual(["brand_qinghe", "brand_qinghe_trade"]);
    expect(plan.deal).toEqual({ kind: "none" });
  });

  it("模型只填一個 similarBrandIds（沒把握是不是同一家）→ 不硬歸，照舊列選項", () => {
    const plan = planAutoEntityCreation({
      isBusiness: true,
      requestedBrandId: null,
      requestedDealId: null,
      existingBrands: [{ brandId: "brand_qinghe", displayName: "晴禾選品" }],
      existingDeals: [],
      model: {
        brandId: "",
        similarBrandIds: ["brand_qinghe"],
        suggestedDealShortName: "新案",
      },
    });
    expect(plan.brand).toEqual({
      kind: "similar",
      candidateIds: ["brand_qinghe"],
    });
    expect(plan.deal).toEqual({ kind: "none" });
  });

  it("模型填了唯一合法 brandId（且 similarBrandIds 沒別家）→ 直接歸入且標明 model 填的", () => {
    const plan = planAutoEntityCreation({
      isBusiness: true,
      requestedBrandId: null,
      requestedDealId: null,
      existingBrands: [{ brandId: "brand_qinghe", displayName: "晴禾選品" }],
      existingDeals: [{ dealId: "deal_pos", brandId: "brand_qinghe", shortName: "門市POS" }],
      model: {
        brandId: "brand_qinghe",
        similarBrandIds: ["brand_qinghe"],
        dealId: "deal_pos",
      },
    });
    expect(plan.brand).toEqual({
      kind: "existing",
      brandId: "brand_qinghe",
      source: "model",
    });
    expect(plan.deal).toEqual({
      kind: "existing",
      dealId: "deal_pos",
      source: "model",
    });
  });

  it("HTTP：同音錯字唯一既有品牌 → 直接歸進去、標明 Missy 填的，商機與待辦跟著走", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const setupApp = makeApp();
    const deal = await createDeal(setupApp, token, workspace, "cm_hp_deal_1", "門市POS導入");
    await seedExistingBrand(workspace, BRAND_QINGHE, "晴禾選品");

    const app = appWithPlan({
      brandId: BRAND_QINGHE,
      dealId: deal.dealId,
      todos: [{ text: "寄 POS 報價給晴禾", dueDate: "2026-12-30" }],
    });
    const created = await createHomophoneDraft(app, token, "rec_hp_single");
    expect(created.brandId).toBe(BRAND_QINGHE);
    expect(created.brandDisplayName).toBe("晴禾選品");
    expect(created.brandAssignmentStatus).toBe("DRAFT_ASSIGNMENT_STATUS_SUGGESTED");
    expect(created.brandAssignmentSource).toBe("DRAFT_ASSIGNMENT_SOURCE_MODEL");
    expect(created.dealId).toBe(deal.dealId);
    expect(created.autoAssignmentState).toBe("DRAFT_AUTO_ASSIGNMENT_STATE_APPLIED");
    expect(created.todos[0]?.state).toBe("TODO_STATE_ADDED");
    expect(created.todos[0]?.dealId).toBe(deal.dealId);

    const dealView = await call<DealSnapshotJson>(app, "GET", `/v1/deals/${deal.dealId}`, { token });
    expect(dealView.body.draftIds).toEqual([created.draftId]);
    expect(dealView.body.todos?.map((t) => t.todoId)).toEqual([created.todos[0]?.todoId]);
  });

  async function undoAuto(
    app: App,
    token: string,
    workspace: string,
    draftId: string,
    baseRevision: string,
    clientMutationId: string,
    scope = "DRAFT_AUTO_UNDO_SCOPE_ALL",
  ) {
    return call<{
      receipt: { status: string; revision: string };
      draft: DraftJson;
      keptCount?: number;
      removedBrandId?: string;
      removedDealId?: string;
      facts?: DealSnapshotJson["facts"];
    }>(app, "POST", `/v1/drafts/${draftId}/auto-actions/undo`, {
      token,
      json: {
        mutation: {
          workspace_id: workspace,
          client_mutation_id: clientMutationId,
          entity_id: draftId,
          base_revision: baseRevision,
        },
        scope,
      },
    });
  }

  it("復原（既有品牌＋既有商機＋待辦）：草稿、商機頁與待辦不留殘影，既有品牌與商機不被刪，重送冪等", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const setupApp = makeApp();
    const deal = await createDeal(setupApp, token, workspace, "cm_hp_undo_deal", "門市POS導入");
    await seedExistingBrand(workspace, BRAND_QINGHE, "晴禾選品");

    const app = appWithPlan({
      brandId: BRAND_QINGHE,
      dealId: deal.dealId,
      todos: [{ text: "寄 POS 報價", dueDate: "2026-12-30" }],
    });
    const created = await createHomophoneDraft(app, token, "rec_hp_undo_exist");
    expect(created.brandId).toBe(BRAND_QINGHE);
    expect(created.dealId).toBe(deal.dealId);

    const undone = await undoAuto(app, token, workspace, created.draftId, created.revision, "cm_hp_undo_1");
    expect(undone.status).toBe(200);
    expect(undone.body.receipt.status).toBe("RECEIPT_STATUS_APPLIED");
    expect(undone.body.draft.brandId).not.toBe(BRAND_QINGHE);
    expect(undone.body.draft.brandAssignmentStatus).toBe("DRAFT_ASSIGNMENT_STATUS_UNASSIGNED");
    expect(undone.body.draft.brandAssignmentSource ?? "DRAFT_ASSIGNMENT_SOURCE_UNSPECIFIED").toBe("DRAFT_ASSIGNMENT_SOURCE_UNSPECIFIED");
    expect(undone.body.draft.dealId ?? "").toBe("");
    expect(undone.body.draft.assignmentStatus).toBe("DRAFT_ASSIGNMENT_STATUS_UNASSIGNED");
    expect(undone.body.draft.autoAssignmentState).toBe("DRAFT_AUTO_ASSIGNMENT_STATE_UNDONE");
    expect(undone.body.draft.todos.every((t) => t.state === "TODO_STATE_SUGGESTED" && t.autoState === "TODO_AUTO_STATE_UNDONE" && (t.dealId ?? "") === "")).toBe(true);
    expect(undone.body.removedBrandId ?? "").toBe("");
    expect(undone.body.removedDealId ?? "").toBe("");

    // 商機頁不留殘影，既有品牌與商機都還在
    const dealView = await call<DealSnapshotJson>(app, "GET", `/v1/deals/${deal.dealId}`, { token });
    expect(dealView.status).toBe(200);
    expect(dealView.body.draftIds ?? []).toEqual([]);
    expect(dealView.body.todos ?? []).toEqual([]);
    expect(dealView.body.facts ?? []).toEqual([]);
    const brands = await call<{ brands?: { brandId: string }[] }>(app, "GET", "/v1/brands", { token });
    expect(brands.body.brands?.map((b) => b.brandId)).toContain(BRAND_QINGHE);

    // 冪等：同 clientMutationId 與新 clientMutationId 再送都不報錯、結果一致
    const replay = await undoAuto(app, token, workspace, created.draftId, created.revision, "cm_hp_undo_1");
    expect(replay.body).toEqual(undone.body);
    const again = await undoAuto(app, token, workspace, created.draftId, undone.body.draft.revision, "cm_hp_undo_2");
    expect(again.body.receipt.status).toBe("RECEIPT_STATUS_APPLIED");
    expect(again.body.draft.brandAssignmentStatus).toBe("DRAFT_ASSIGNMENT_STATUS_UNASSIGNED");
  });

  it("復原（既有品牌＋新建商機＋待辦）：刪掉空的新建商機、退回草稿品牌、保留既有品牌", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    await seedExistingBrand(workspace, BRAND_QINGHE, "晴禾選品");

    const app = appWithPlan({
      brandId: BRAND_QINGHE,
      suggestedDealShortName: "會員集點",
      todos: [{ text: "寄集點方案", dueDate: "2026-12-30", dealId: "new" }],
    });
    const created = await createHomophoneDraft(app, token, "rec_hp_undo_newdeal");
    expect(created.brandId).toBe(BRAND_QINGHE);
    const newDealId = created.dealId!;
    expect(newDealId).toBeTruthy();

    const undone = await undoAuto(app, token, workspace, created.draftId, created.revision, "cm_hp_undo_newdeal_1");
    expect(undone.body.receipt.status).toBe("RECEIPT_STATUS_APPLIED");
    expect(undone.body.removedDealId).toBe(newDealId);
    expect(undone.body.removedBrandId ?? "").toBe("");
    expect(undone.body.draft.brandId).not.toBe(BRAND_QINGHE);
    expect(undone.body.draft.brandAssignmentStatus).toBe("DRAFT_ASSIGNMENT_STATUS_UNASSIGNED");
    expect(undone.body.draft.dealId ?? "").toBe("");
    expect(undone.body.draft.todos.every((t) => (t.dealId ?? "") === "" && t.state === "TODO_STATE_SUGGESTED")).toBe(true);

    const deals = await call<{ deals?: { dealId: string }[] }>(app, "GET", "/v1/deals", { token });
    expect(deals.body.deals ?? []).toEqual([]);
    const brands = await call<{ brands?: { brandId: string }[] }>(app, "GET", "/v1/brands", { token });
    expect(brands.body.brands?.map((b) => b.brandId)).toContain(BRAND_QINGHE);
  });

  it("復原（只歸了既有品牌、沒商機也沒待辦）：ASSIGNMENT 也能退回未歸且冪等", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    await seedExistingBrand(workspace, BRAND_QINGHE, "晴禾選品");

    const app = appWithPlan({ brandId: BRAND_QINGHE, todos: [] });
    const created = await createHomophoneDraft(app, token, "rec_hp_brand_only");
    expect(created.brandId).toBe(BRAND_QINGHE);
    expect(created.brandAssignmentStatus).toBe("DRAFT_ASSIGNMENT_STATUS_SUGGESTED");

    const undone = await undoAuto(app, token, workspace, created.draftId, created.revision, "cm_hp_bo_1", "DRAFT_AUTO_UNDO_SCOPE_ASSIGNMENT");
    expect(undone.body.receipt.status).toBe("RECEIPT_STATUS_APPLIED");
    expect(undone.body.draft.brandId).not.toBe(BRAND_QINGHE);
    expect(undone.body.draft.brandAssignmentStatus).toBe("DRAFT_ASSIGNMENT_STATUS_UNASSIGNED");
    expect(undone.body.draft.brandAssignmentSource ?? "DRAFT_ASSIGNMENT_SOURCE_UNSPECIFIED").toBe("DRAFT_ASSIGNMENT_SOURCE_UNSPECIFIED");
  });

  it("復原（使用者改過其中一件待辦）：留下改過的待辦，不把草稿品牌拆開跨品牌", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const setupApp = makeApp();
    const deal = await createDeal(setupApp, token, workspace, "cm_hp_keep_deal", "門市POS導入");
    await seedExistingBrand(workspace, BRAND_QINGHE, "晴禾選品");

    const app = appWithPlan({
      brandId: BRAND_QINGHE,
      dealId: deal.dealId,
      todos: [
        { text: "使用者會改的待辦", dueDate: "2026-12-30" },
        { text: "沒動過的待辦", dueDate: "2026-12-30" },
      ],
    });
    const created = await createHomophoneDraft(app, token, "rec_hp_keep_todo");
    const edited = created.todos[0]!;
    const untouched = created.todos[1]!;

    const editRes = await call<{ receipt?: { status: string } }>(app, "POST", `/v1/todos/${edited.todoId}/actions`, {
      token,
      json: {
        mutation: { workspace_id: workspace, client_mutation_id: "cm_hp_edit_todo", entity_id: edited.todoId, base_revision: edited.revision },
        kind: "TODO_ACTION_KIND_UPDATE_TEXT",
        text: "改過的待辦內容",
      },
    });
    expect(editRes.status).toBe(200);

    const undone = await undoAuto(app, token, workspace, created.draftId, created.revision, "cm_hp_undo_keep");
    expect(undone.body.receipt.status).toBe("RECEIPT_STATUS_APPLIED");
    expect(undone.body.keptCount).toBeGreaterThanOrEqual(1);
    expect(undone.body.draft.brandId).toBe(BRAND_QINGHE);
    expect(undone.body.draft.dealId).toBe(deal.dealId);
    const byId = new Map(undone.body.draft.todos.map((t) => [t.todoId, t]));
    expect(byId.get(edited.todoId)?.text).toBe("改過的待辦內容");
    expect(byId.get(edited.todoId)?.autoState).toBe("TODO_AUTO_STATE_KEPT");
    expect(byId.get(untouched.todoId)?.autoState).toBe("TODO_AUTO_STATE_UNDONE");

    const dealView = await call<DealSnapshotJson>(app, "GET", `/v1/deals/${deal.dealId}`, { token });
    expect(dealView.body.todos?.map((t) => t.todoId)).toEqual([edited.todoId]);
  });

  it("復原（既有品牌＋跨商機待辦）：只復原歸屬時不動跨商機待辦與品牌；全部復原時兩個商機頁與品牌都不留殘影", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const setupApp = makeApp();
    const dealA = await createDeal(setupApp, token, workspace, "cm_hp_xa", "五店擴點");
    const dealB = await createDeal(setupApp, token, workspace, "cm_hp_xb", "官網改版");
    await seedExistingBrand(workspace, BRAND_QINGHE, "晴禾選品");

    const app = appWithPlan({
      brandId: BRAND_QINGHE,
      todos: [
        { text: "整理五店時程", dueDate: "2026-12-30", dealId: dealA.dealId },
        { text: "寄官網報價", dueDate: "2026-12-30", dealId: dealB.dealId },
      ],
    });
    const created = await createHomophoneDraft(app, token, "rec_hp_cross_deals");
    expect(created.brandId).toBe(BRAND_QINGHE);

    const assignUndone = await undoAuto(app, token, workspace, created.draftId, created.revision, "cm_hp_xa_undo_assign", "DRAFT_AUTO_UNDO_SCOPE_ASSIGNMENT");
    expect(assignUndone.body.draft.brandId).toBe(BRAND_QINGHE);
    expect((await call<DealSnapshotJson>(app, "GET", `/v1/deals/${dealA.dealId}`, { token })).body.todos).toHaveLength(1);

    const allUndone = await undoAuto(app, token, workspace, created.draftId, assignUndone.body.draft.revision, "cm_hp_xa_undo_all", "DRAFT_AUTO_UNDO_SCOPE_ALL");
    expect(allUndone.body.receipt.status).toBe("RECEIPT_STATUS_APPLIED");
    expect(allUndone.body.draft.brandId).not.toBe(BRAND_QINGHE);
    expect(allUndone.body.draft.brandAssignmentStatus).toBe("DRAFT_ASSIGNMENT_STATUS_UNASSIGNED");
    expect(allUndone.body.draft.todos.every((t) => (t.dealId ?? "") === "" && t.state === "TODO_STATE_SUGGESTED")).toBe(true);
    expect((await call<DealSnapshotJson>(app, "GET", `/v1/deals/${dealA.dealId}`, { token })).body.todos ?? []).toEqual([]);
    expect((await call<DealSnapshotJson>(app, "GET", `/v1/deals/${dealB.dealId}`, { token })).body.todos ?? []).toEqual([]);
  });

  it("使用者已經手動確認或改選商機 → 復原不動使用者確認過的商機與所屬品牌", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const setupApp = makeApp();
    const deal = await createDeal(setupApp, token, workspace, "cm_hp_conf_deal", "門市POS導入");
    await seedExistingBrand(workspace, BRAND_QINGHE, "晴禾選品");

    const app = appWithPlan({ brandId: BRAND_QINGHE, todos: [] });
    const created = await createHomophoneDraft(app, token, "rec_hp_confirmed_deal");
    const assignRes = await call<{ receipt: { status: string }; draft?: DraftJson }>(app, "POST", `/v1/drafts/${created.draftId}/assignments`, {
      token,
      json: {
        mutation: { workspace_id: workspace, client_mutation_id: "cm_hp_confirm_deal", entity_id: created.draftId, base_revision: created.revision },
        target: "DRAFT_ASSIGNMENT_TARGET_EXISTING_DEAL",
        deal_id: deal.dealId,
      },
    });
    expect(assignRes.status).toBe(200);
    const latest = await call<DraftJson>(app, "GET", `/v1/drafts/${created.draftId}`, { token });

    const undone = await undoAuto(app, token, workspace, created.draftId, latest.body.revision, "cm_hp_undo_confirmed");
    expect(undone.body.draft.brandId).toBe(BRAND_QINGHE);
    expect(undone.body.draft.dealId).toBe(deal.dealId);
    expect(undone.body.draft.assignmentStatus).toBe("DRAFT_ASSIGNMENT_STATUS_CONFIRMED");
  });

  it("Bug A：復原模型自動歸入的既有品牌後，草稿信件不應殘留原品牌聯絡人的自動收件人 Email", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(workspace));
    await runInDurableObject(stub, (_instance, state) => {
      state.storage.sql.exec(
        "INSERT OR REPLACE INTO brand (brand_id, display_name, revision, created_at, updated_at, listed) VALUES (?, '晴禾選品', 1, '2026-12-01T00:00:00Z', '2026-12-01T00:00:00Z', 1)",
        BRAND_QINGHE,
      );
      state.storage.sql.exec(
        "INSERT OR REPLACE INTO contact (contact_id, name, email, email_norm, title, state, revision, created_at, updated_at) VALUES ('contact_qinghe_lin', '林怡君', 'lin@qinghe.example', 'lin@qinghe.example', '採購經理', 1, 1, '2026-12-01T00:00:00Z', '2026-12-01T00:00:00Z')",
      );
      state.storage.sql.exec(
        "INSERT OR REPLACE INTO contact_brand (contact_id, brand_id) VALUES ('contact_qinghe_lin', ?)",
        BRAND_QINGHE,
      );
    });

    const app = appWithPlan({
      brandId: BRAND_QINGHE,
      letters: [
        {
          channel: "email",
          subject: "會後跟進",
          to: [{ contactId: "contact_qinghe_lin", name: "林小姐", email: "" }],
          paragraphs: [{ text: "感謝今天撥空討論。" }],
        },
      ],
      todos: [],
    });

    const created = await createHomophoneDraft(app, token, "rec_repro_recipient", "剛剛跟青禾選品的林小姐開會");
    expect(created.brandId).toBe(BRAND_QINGHE);
    expect(created.letters[0]?.to?.[0]?.email).toBe("lin@qinghe.example");

    const undone = await undoAuto(app, token, workspace, created.draftId, created.revision, "cm_repro_recipient_undo", "DRAFT_AUTO_UNDO_SCOPE_ALL");
    expect(undone.status).toBe(200);
    expect(undone.body.receipt.status).toBe("RECEIPT_STATUS_APPLIED");
    expect(undone.body.draft.brandAssignmentStatus).toBe("DRAFT_ASSIGNMENT_STATUS_UNASSIGNED");
    expect(undone.body.draft.letters[0]?.to?.[0]?.email ?? "").toBe("");
  });

  it("Bug B：復原模型自動歸入的既有品牌＋既有商機（含自動階段／推進／成交日）時，回應應帶回原商機最新快照以清掉手機快取殘影", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const setupApp = makeApp();
    const deal = await createDeal(setupApp, token, workspace, "cm_repro_deal_b", "門市POS導入");
    await seedExistingBrand(workspace, BRAND_QINGHE, "晴禾選品");

    const sourceRef = { startMs: 0, endMs: 1000, excerpt: "今天已經正式送提案了，一月中簽約" };
    const app = appWithPlan({
      brandId: BRAND_QINGHE,
      dealId: deal.dealId,
      stage: { stage: DealStage.PROPOSAL, sourceRef },
      expectedClose: { date: "2030-01-15", sourceRef },
      progress: [{ itemId: "signing_date", valueJson: JSON.stringify({ date: "2030-01-15" }), sourceRef }],
      todos: [{ text: "寄 POS 報價", dueDate: "2026-12-30" }],
    });

    const created = await createHomophoneDraft(app, token, "rec_repro_deal_extras", "剛剛跟青禾選品對完門市POS導入，今天已經正式送提案了，一月中簽約");

    const undone = await call<{
      receipt: { status: string; revision: string };
      draft: DraftJson;
      deal?: { dealId?: string; stage?: string };
      progress?: { entries?: unknown[] };
      expectedClose?: { date?: string };
    }>(app, "POST", `/v1/drafts/${created.draftId}/auto-actions/undo`, {
      token,
      json: {
        mutation: {
          workspace_id: workspace,
          client_mutation_id: "cm_repro_extras_undo",
          entity_id: created.draftId,
          base_revision: created.revision,
        },
        scope: "DRAFT_AUTO_UNDO_SCOPE_ALL",
      },
    });
    expect(undone.status).toBe(200);
    expect(undone.body.receipt.status).toBe("RECEIPT_STATUS_APPLIED");
    expect(undone.body.draft.brandAssignmentStatus).toBe("DRAFT_ASSIGNMENT_STATUS_UNASSIGNED");
    expect(undone.body.draft.dealId ?? "").toBe("");
    expect(undone.body.deal?.dealId).toBe(deal.dealId);
    expect(undone.body.deal?.stage).toBe("DEAL_STAGE_PROSPECT");
    expect(undone.body.progress?.entries ?? []).toEqual([]);
    expect(undone.body.expectedClose?.date ?? "").toBe("");
  });

  it("Bug C（補強）：使用者手動改過階段後，先全部復原（留下歸屬）再送復原歸屬，不應把保留下來的品牌與商機拆開", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const setupApp = makeApp();
    const deal = await createDeal(setupApp, token, workspace, "cm_repro_deal_c", "門市POS導入");
    await seedExistingBrand(workspace, BRAND_QINGHE, "晴禾選品");

    const sourceRef = { startMs: 0, endMs: 1000, excerpt: "今天已經正式送提案了" };
    const app = appWithPlan({
      brandId: BRAND_QINGHE,
      dealId: deal.dealId,
      stage: { stage: DealStage.PROPOSAL, sourceRef },
      todos: [],
    });

    const created = await createHomophoneDraft(app, token, "rec_repro_stage_keep", "青禾選品今天已經正式送提案了");
    const snapBefore = await call<{ deal?: { revision: string } }>(app, "GET", `/v1/deals/${deal.dealId}`, { token });
    const stageRes = await call(app, "POST", `/v1/deals/${deal.dealId}/stage`, {
      token,
      json: {
        mutation: { workspace_id: workspace, client_mutation_id: "cm_repro_stage_human", entity_id: deal.dealId, base_revision: snapBefore.body.deal!.revision },
        stage: "DEAL_STAGE_NEGOTIATION",
      },
    });
    expect(stageRes.status).toBe(200);

    const firstUndo = await undoAuto(app, token, workspace, created.draftId, created.revision, "cm_repro_c_all", "DRAFT_AUTO_UNDO_SCOPE_ALL");
    expect(firstUndo.body.receipt.status).toBe("RECEIPT_STATUS_APPLIED");
    expect(firstUndo.body.draft.brandId).toBe(BRAND_QINGHE);
    expect(firstUndo.body.draft.dealId).toBe(deal.dealId);

    const secondUndo = await undoAuto(app, token, workspace, created.draftId, firstUndo.body.draft.revision, "cm_repro_c_assign", "DRAFT_AUTO_UNDO_SCOPE_ASSIGNMENT");
    expect(secondUndo.body.draft.brandId).toBe(BRAND_QINGHE);
    expect(secondUndo.body.draft.dealId).toBe(deal.dealId);
  });

  it.each(["階段沒變", "後一場更新階段", "後一場更新推進"])("%s，復原仍要解除誤歸", async (mode) => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const deal = await createDeal(makeApp(), token, workspace, "cm_r2_deal", "門市POS導入");
    await seedExistingBrand(workspace);
    const makeSession = (later: boolean) => {
      const date = later ? "2030-02-15" : "2030-01-15";
      const stage = mode === "階段沒變" ? DealStage.PROSPECT : later ? DealStage.NEGOTIATION : DealStage.PROPOSAL;
      const excerpt = mode === "後一場更新推進" ? date + " 簽約" :
        mode === "階段沒變" ? "還在初步接洽" : later ? "進入議價階段" : "進入提案階段";
      const sourceRef = { startMs: 0, endMs: 1000, excerpt };
      const app = appWithPlan({
        brandId: BRAND_QINGHE, dealId: deal.dealId, todos: [],
        ...(mode === "後一場更新推進"
          ? { progress: [{ itemId: "signing_date", valueJson: JSON.stringify({ date }), sourceRef }] }
          : { stage: { stage, sourceRef } }),
      });
      return { app, excerpt };
    };
    const first = makeSession(false);
    const draft = await createHomophoneDraft(first.app, token, "rec_first", "青禾選品" + first.excerpt);
    expect(draft.dealId).toBe(deal.dealId);
    const remaining: string[] = [];
    if (mode !== "階段沒變") {
      const second = makeSession(true);
      const next = await call<DraftJson>(second.app, "POST", "/v1/recordings/rec_second/draft", {
        token, json: draftRequestJson("晴禾選品" + second.excerpt, undefined, { startedAt: "2026-12-12T06:00:00.000Z" }),
      });
      expect(next.body.dealId).toBe(deal.dealId);
      remaining.push(next.body.draftId);
    }
    const undo = await undoAuto(first.app, token, workspace, draft.draftId, draft.revision, "cm_r2_all");
    expect(undo.body.receipt.status).toBe("RECEIPT_STATUS_APPLIED");
    const view = await call<DealSnapshotJson>(first.app, "GET", `/v1/deals/${deal.dealId}`, { token });
    if (mode === "後一場更新推進") expect(view.body.progress?.entries?.[0]?.value?.date).toBe("2030-02-15");
    else expect(view.body.deal.stage).toBe(mode === "階段沒變" ? "DEAL_STAGE_PROSPECT" : "DEAL_STAGE_NEGOTIATION");
    expect.soft(view.body.draftIds ?? []).toEqual(remaining);
    expect.soft(undo.body.draft.brandAssignmentStatus).toBe("DRAFT_ASSIGNMENT_STATUS_UNASSIGNED");
    expect.soft(undo.body.draft.dealId ?? "").toBe("");
  });

  /** 同一個工作區裡的兩場會議：都歸到晴禾選品，後一場晚一個月。 */
  async function twoMeetings(first: Partial<DraftPlan>, second: (firstDraft: DraftJson) => Partial<DraftPlan>) {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    await seedExistingBrand(workspace);
    const firstApp = appWithPlan({ brandId: BRAND_QINGHE, todos: [], ...first });
    const firstDraft = await createHomophoneDraft(firstApp, token, "rec_two_first");
    const secondApp = appWithPlan({ brandId: BRAND_QINGHE, todos: [], ...second(firstDraft) });
    const next = await call<DraftJson>(secondApp, "POST", "/v1/recordings/rec_two_second/draft", {
      token,
      json: draftRequestJson("晴禾選品下一次的進度", undefined, { startedAt: "2026-12-12T06:00:00.000Z" }),
    });
    return { workspace, token, app: firstApp, first: firstDraft, second: next.body };
  }

  const stageOf = (stage: DealStage, excerpt: string) => ({
    stage: { stage, sourceRef: { startMs: 0, endMs: 1000, excerpt } },
  });

  it("前一場新建的商機後一場也在用：復原前一場仍解除歸屬，商機與後一場留著", async () => {
    const w = await twoMeetings({ suggestedDealShortName: "會員集點" }, (first) => ({ dealId: first.dealId! }));
    expect(w.second.dealId).toBe(w.first.dealId);

    const undone = await undoAuto(w.app, w.token, w.workspace, w.first.draftId, w.first.revision, "cm_two_newdeal");
    expect(undone.body.draft.brandAssignmentStatus).toBe("DRAFT_ASSIGNMENT_STATUS_UNASSIGNED");
    expect(undone.body.draft.dealId ?? "").toBe("");
    expect(undone.body.removedDealId ?? "").toBe("");
    const view = await call<DealSnapshotJson>(w.app, "GET", `/v1/deals/${w.first.dealId}`, { token: w.token });
    expect(view.body.draftIds).toEqual([w.second.draftId]);
  });

  it("解除歸屬後，原商機的階段紀錄不再有那一場推進的那一筆", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const deal = await createDeal(makeApp(), token, workspace, "cm_history_deal", "門市POS導入");
    await seedExistingBrand(workspace);
    const first = appWithPlan({ brandId: BRAND_QINGHE, dealId: deal.dealId, todos: [], ...stageOf(DealStage.PROPOSAL, "進入提案") });
    const draft = await createHomophoneDraft(first, token, "rec_history_first");
    const second = appWithPlan({ brandId: BRAND_QINGHE, dealId: deal.dealId, todos: [], ...stageOf(DealStage.NEGOTIATION, "進入議價") });
    await call<DraftJson>(second, "POST", "/v1/recordings/rec_history_second/draft", {
      token,
      json: draftRequestJson("晴禾選品進入議價", undefined, { startedAt: "2026-12-12T06:00:00.000Z" }),
    });

    await undoAuto(first, token, workspace, draft.draftId, draft.revision, "cm_history_undo");
    const view = await call<{ deal: { stageHistory?: { fromStage: string; toStage: string }[] } }>(first, "GET", `/v1/deals/${deal.dealId}`, { token });
    expect(view.body.deal.stageHistory?.map((change) => [change.fromStage, change.toStage])).toEqual([
      ["DEAL_STAGE_PROSPECT", "DEAL_STAGE_NEGOTIATION"],
    ]);
  });

  it("使用者照 Missy 問的把商機改成成交 → 這一場算確認過，復原不解除", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const deal = await createDeal(makeApp(), token, workspace, "cm_won_deal", "門市POS導入");
    await seedExistingBrand(workspace);
    const app = appWithPlan({ brandId: BRAND_QINGHE, dealId: deal.dealId, todos: [], ...stageOf(DealStage.WON, "成交了") });
    const draft = await createHomophoneDraft(app, token, "rec_won");
    const before = await call<DealSnapshotJson>(app, "GET", `/v1/deals/${deal.dealId}`, { token });
    await call(app, "POST", `/v1/deals/${deal.dealId}/stage`, {
      token,
      json: {
        mutation: { workspace_id: workspace, client_mutation_id: "cm_won_confirm", entity_id: deal.dealId, base_revision: before.body.deal.revision },
        stage: "DEAL_STAGE_WON",
      },
    });

    const undone = await undoAuto(app, token, workspace, draft.draftId, draft.revision, "cm_won_undo");
    expect(undone.body.draft.brandId).toBe(BRAND_QINGHE);
    expect(undone.body.draft.dealId).toBe(deal.dealId);
  });

  it("使用者改過 Missy 新建商機的名稱 → 復原不把那一場拆出去", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    await seedExistingBrand(workspace);
    const app = appWithPlan({ brandId: BRAND_QINGHE, suggestedDealShortName: "會員集點", todos: [] });
    const draft = await createHomophoneDraft(app, token, "rec_renamed_deal");
    const before = await call<DealSnapshotJson>(app, "GET", `/v1/deals/${draft.dealId}`, { token });
    await call(app, "POST", `/v1/deals/${draft.dealId}/renames`, {
      token,
      json: {
        mutation: { workspace_id: workspace, client_mutation_id: "cm_rename_deal", entity_id: draft.dealId, base_revision: before.body.deal.revision },
        short_name: "會員點數",
      },
    });

    const undone = await undoAuto(app, token, workspace, draft.draftId, draft.revision, "cm_renamed_undo");
    expect(undone.body.draft.brandId).toBe(BRAND_QINGHE);
    expect(undone.body.draft.dealId).toBe(draft.dealId);
  });

  /** 商機上先有手填的值，之後那場會議講了不一樣的：Missy 只能問。回傳改這個商機的工具。 */
  async function askedDeal() {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const setup = makeApp();
    const deal = await createDeal(setup, token, workspace, "cm_asked_deal", "門市POS導入");
    await seedExistingBrand(workspace);
    let counter = 0;
    const post = async (path: string, base: string | number, body: Record<string, unknown>) => {
      const res = await call<{ receipt: { status: string } }>(setup, "POST", `/v1/deals/${deal.dealId}${path}`, {
        token,
        json: {
          mutation: { workspace_id: workspace, client_mutation_id: `cm_asked_${(counter += 1)}`, entity_id: deal.dealId, base_revision: String(base) },
          ...body,
        },
      });
      expect(res.body.receipt.status).toBe("RECEIPT_STATUS_APPLIED");
    };
    const view = async () => (await call<DealSnapshotJson>(setup, "GET", `/v1/deals/${deal.dealId}`, { token })).body;
    const meeting = async (patch: Partial<DraftPlan>) => {
      const app = appWithPlan({ brandId: BRAND_QINGHE, dealId: deal.dealId, todos: [], ...patch });
      const draft = await createHomophoneDraft(app, token, "rec_asked");
      const undo = () => undoAuto(app, token, workspace, draft.draftId, draft.revision, "cm_asked_undo");
      return { draft, undo };
    };
    return { deal, post, view, meeting };
  }

  const signing = (date: string) => ({
    progress: [
      { itemId: "signing_date", valueJson: JSON.stringify({ date }), sourceRef: { startMs: 0, endMs: 1000, excerpt: "講定簽約日" } },
    ],
  });

  it("簽約日：使用者照那一場講的填上去 → 算確認過，復原不解除", async () => {
    const w = await askedDeal();
    await w.post("/progress", 0, { item_id: "signing_date", term: { date: "2030-03-01" } });
    const m = await w.meeting(signing("2030-03-02"));
    await w.post("/progress", (await w.view()).progress!.entries![0]!.revision!, { item_id: "signing_date", term: { date: "2030-03-02" } });

    expect((await m.undo()).body.draft.dealId).toBe(w.deal.dealId);
  });

  it("簽約日：使用者改掉 Missy 記的又改回來 → 動過就是動過，復原不解除", async () => {
    const w = await askedDeal();
    const m = await w.meeting(signing("2030-03-01"));
    for (const date of ["2030-03-02", "2030-03-01"]) {
      await w.post("/progress", (await w.view()).progress!.entries![0]!.revision!, { item_id: "signing_date", term: { date } });
    }

    expect((await m.undo()).body.draft.dealId).toBe(w.deal.dealId);
  });

  it("預期成交日：按過「改用」，之後又改一次日期 → 復原仍不解除", async () => {
    const w = await askedDeal();
    await w.post("/expected-close", 0, { date: "2030-05-01" });
    const m = await w.meeting({
      expectedClose: { date: "2030-05-02", sourceRef: { startMs: 0, endMs: 1000, excerpt: "五月二號簽" } },
    });
    await w.post("/expected-close/suggestion", (await w.view()).expectedClose!.revision!, { draft_id: m.draft.draftId, adopt: true });
    await w.post("/expected-close", (await w.view()).expectedClose!.revision!, { date: "2030-06-30" });

    expect((await m.undo()).body.draft.dealId).toBe(w.deal.dealId);
    expect((await w.view()).expectedClose?.date).toBe("2030-06-30");
  });

  it("預期成交日：建議沒理它 → 不算確認，復原照樣解除，手填的日期留著", async () => {
    const w = await askedDeal();
    await w.post("/expected-close", 0, { date: "2030-05-01" });
    const m = await w.meeting({
      expectedClose: { date: "2030-05-02", sourceRef: { startMs: 0, endMs: 1000, excerpt: "五月二號簽" } },
    });

    const undone = await m.undo();
    expect(undone.body.draft.brandAssignmentStatus).toBe("DRAFT_ASSIGNMENT_STATUS_UNASSIGNED");
    expect(undone.body.draft.dealId ?? "").toBe("");
    const view = await w.view();
    expect(view.expectedClose?.date).toBe("2030-05-01");
    expect(view.expectedClose?.suggestion).toBeUndefined();
  });

  const hope = (text: string, extra: { matchFactId?: string; change?: "new" | "same" | "updated" } = {}) => ({
    customerHopes: [{ text, change: "new" as const, sourceRef: { startMs: 0, endMs: 1000, excerpt: text }, ...extra }],
  });

  /** 兩場歸到同一案、第二場併進第一場那張「客戶在意的事」。 */
  async function mergedCard(change: "same" | "updated") {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const deal = await createDeal(makeApp(), token, workspace, "cm_merged_deal", "門市POS");
    await seedExistingBrand(workspace);
    const app = appWithPlan({ brandId: BRAND_QINGHE, dealId: deal.dealId, todos: [], ...hope("五店同月上線") });
    const first = await createHomophoneDraft(app, token, "rec_card_first");
    const factId = first.brandFacts![0]!.brandFactId;
    const secondText = change === "same" ? "五間門市一起開" : "改為三店先上線";
    const cards = async () =>
      (await call<DealSnapshotJson>(app, "GET", `/v1/deals/${deal.dealId}`, { token })).body.facts ?? [];
    const meetAgain = async (day = 12, text = secondText, how = change) => {
      const laterApp = appWithPlan({
        brandId: BRAND_QINGHE,
        dealId: deal.dealId,
        todos: [],
        ...hope(text, { matchFactId: factId, change: how }),
      });
      const next = await call<DraftJson>(laterApp, "POST", `/v1/recordings/rec_card_${day}/draft`, {
        token,
        json: draftRequestJson("晴禾選品下一次的進度", undefined, { startedAt: `2026-12-${day}T06:00:00.000Z` }),
      });
      return next.body.draftId;
    };
    const act = async (kind: "PROMOTE_TO_CONFIRMED" | "SNOOZE") => {
      const res = await call(app, "POST", `/v1/facts/${factId}/actions`, {
        token,
        json: {
          mutation: { workspaceId: workspace, clientMutationId: `cm_card_${kind}`, entityId: factId, baseRevision: (await cards())[0]!.revision },
          kind: `BRAND_FACT_ACTION_KIND_${kind}`,
          ...(kind === "SNOOZE" ? { laterUntil: "2027-01-10T01:00:00.000Z" } : {}),
        },
      });
      expect(res.status).toBe(200);
    };
    const undo = async (draftId = first.draftId) => {
      const latest = await call<DraftJson>(app, "GET", `/v1/drafts/${draftId}`, { token });
      const res = await undoAuto(app, token, workspace, draftId, latest.body.revision, "cm_card_undo");
      expect(res.body.receipt.status).toBe("RECEIPT_STATUS_APPLIED");
      return res.body.draft;
    };
    return { factId, secondText, cards, meetAgain, act, undo };
  }

  it("後一場講同一件事併進來 → 復原前一場仍解除歸屬，卡片與後一場的出處留在原商機", async () => {
    const w = await mergedCard("same");
    const secondDraftId = await w.meetAgain();
    const draft = await w.undo();
    expect(draft.brandAssignmentStatus).toBe("DRAFT_ASSIGNMENT_STATUS_UNASSIGNED");
    expect(draft.dealId ?? "").toBe("");
    const left = await w.cards();
    expect(left.map((card) => card.brandFactId)).toEqual([w.factId]);
    expect(left[0]!.sources?.map((source) => source.draftId)).toEqual([secondDraftId]);
  });

  it("後一場改了說法、使用者才按確認 → 確認的是後一場，前一場照樣解除，已確認的卡不動", async () => {
    const w = await mergedCard("updated");
    await w.meetAgain();
    await w.act("PROMOTE_TO_CONFIRMED");
    const draft = await w.undo();
    expect(draft.brandAssignmentStatus).toBe("DRAFT_ASSIGNMENT_STATUS_UNASSIGNED");
    const left = await w.cards();
    expect(left.map((card) => [card.brandFactId, card.text, card.state])).toEqual([
      [w.factId, w.secondText, "BRAND_FACT_STATE_CONFIRMED"],
    ]);
  });

  it("中間那一場的說法已被再下一場改掉、使用者才按確認 → 中間那一場照樣解除", async () => {
    const w = await mergedCard("updated");
    const middle = await w.meetAgain();
    await w.meetAgain(13, "改為兩店先上線");
    await w.act("PROMOTE_TO_CONFIRMED");
    const draft = await w.undo(middle);
    expect(draft.brandAssignmentStatus).toBe("DRAFT_ASSIGNMENT_STATUS_UNASSIGNED");
    expect((await w.cards()).map((card) => [card.text, card.state])).toEqual([["改為兩店先上線", "BRAND_FACT_STATE_CONFIRMED"]]);
  });

  it("使用者先按確認、後一場才改說法 → 前一場算確認過，復原不解除", async () => {
    const w = await mergedCard("updated");
    await w.act("PROMOTE_TO_CONFIRMED");
    await w.meetAgain();
    const draft = await w.undo();
    expect(draft.brandAssignmentStatus).toBe("DRAFT_ASSIGNMENT_STATUS_SUGGESTED");
    expect(draft.dealId ?? "").not.toBe("");
  });

  it("只按了稍後不算確認 → 復原照樣解除，卡片離開原商機", async () => {
    const w = await mergedCard("same");
    await w.act("SNOOZE");
    const draft = await w.undo();
    expect(draft.brandAssignmentStatus).toBe("DRAFT_ASSIGNMENT_STATUS_UNASSIGNED");
    expect(await w.cards()).toEqual([]);
  });

  it("解除歸屬時，Missy 為這一場在原商機問的問題一起收掉", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const deal = await createDeal(makeApp(), token, workspace, "cm_ask_deal", "門市POS");
    await seedExistingBrand(workspace);
    const app = appWithPlan({ brandId: BRAND_QINGHE, dealId: deal.dealId, todos: [] });
    const draft = await createHomophoneDraft(app, token, "rec_ask");
    const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(workspace));
    await runInDurableObject(stub, (_instance, state) => {
      const saved = saveProgressAsk(state.storage.sql as unknown as SqlExecutor, {
        questionId: "ask_detach",
        dealId: deal.dealId,
        brandId: BRAND_QINGHE,
        draftId: draft.draftId,
        itemId: "proposal_and_quote_sent",
        topicKey: "quote",
        trigger: "post_meeting",
        question: "晴禾的報價送出去了嗎？",
        reason: "下週一送審",
        options: { done: "送了", notYet: "還沒", skip: "不用送" },
        sourceQuote: "下週一預算要送審",
        sourceOccurredAt: "2026-12-11T06:00:00.000Z",
        targetStage: DealStage.NEGOTIATION,
        suggestedTodoText: "寄報價",
        suggestedTodoDue: "",
        askedDate: "2026-12-11",
        askedAt: "2026-12-11T07:00:00.000Z",
      });
      expect(saved.saved).toBe(true);
    });
    const asks = async () =>
      (await call<{ questions?: unknown[] }>(app, "GET", `/v1/progress-asks?dealId=${deal.dealId}`, { token })).body.questions ?? [];
    expect(await asks()).toHaveLength(1);
    await undoAuto(app, token, workspace, draft.draftId, draft.revision, "cm_ask_undo");
    expect(await asks()).toEqual([]);
  });

  it.each([
    ["same", "DRAFT_AUTO_UNDO_SCOPE_ALL"],
    ["updated", "DRAFT_AUTO_UNDO_SCOPE_ALL"],
    ["same", "DRAFT_AUTO_UNDO_SCOPE_ASSIGNMENT"],
  ] as const)("復原合併卡第一場，回應要帶原商機留下的卡與最新出處（%s、%s）", async (change, scope) => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const deal = await createDeal(makeApp(), token, workspace, "cm_r3_card", "門市POS");
    await seedExistingBrand(workspace);
    const base = { brandId: BRAND_QINGHE, dealId: deal.dealId, todos: [] };
    const app = appWithPlan({ ...base, ...hope("五店同月上線") });
    const first = await createHomophoneDraft(app, token, "rec_r3_first");
    const id = first.brandFacts[0]!.brandFactId;
    const later = appWithPlan({ ...base, ...hope(change === "same" ? "五間門市一起開" : "改為三店先上線", { matchFactId: id, change }) });
    const second = await call<DraftJson>(later, "POST", "/v1/recordings/rec_r3_second/draft", {
      token, json: draftRequestJson("晴禾選品再次確認上線", undefined, { startedAt: "2026-12-12T06:00:00.000Z" }),
    });
    const read = async () => (await call<DealSnapshotJson>(app, "GET", `/v1/deals/${deal.dealId}`, { token })).body.facts;
    expect((await read())[0]!.sources).toHaveLength(2);
    const latest = (await call<DraftJson>(app, "GET", `/v1/drafts/${first.draftId}`, { token })).body;
    const result = await undoAuto(app, token, workspace, first.draftId, latest.revision, "cm_r3_undo", scope);
    expect(result.body.receipt.status).toBe("RECEIPT_STATUS_APPLIED");
    expect(result.body.draft.dealId ?? "").toBe("");
    const saved = await read();
    expect(saved[0]!.brandFactId).toBe(id);
    expect(saved[0]!.sources?.map((source) => source.draftId)).toEqual([second.body.draftId]);
    expect(result.body.facts?.find((fact) => fact.brandFactId === id)).toEqual(saved[0]);
  });
});
