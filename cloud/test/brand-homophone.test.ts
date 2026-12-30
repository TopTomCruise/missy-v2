import { describe, expect, it } from "vitest";
import { env, runInDurableObject } from "cloudflare:test";

import { DealStage } from "../../contract/gen/ts/missy/v2/deal_pb.js";
import { DRAFT_SYSTEM } from "../src/draftProtocol";
import { planAutoEntityCreation } from "../src/entityAutoFacts";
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
});
