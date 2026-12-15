import { describe, expect, it } from "vitest";

import { createFakeProviders } from "../src/providers/index";
import { FIXED_DRAFT_PLAN, type DraftPlan } from "../src/providers/llm";
import {
  BRAND_OTHER,
  BRAND_QINGHE,
  call,
  createDraft,
  draftRequestJson,
  makeApp,
  pendingByKey,
  tokenFor,
  uniqueWorkspace,
  type DealJson,
  type DealListJson,
  type DealMutationResultJson,
  type DealSnapshotJson,
  type DraftJson,
  type ReceiptJson,
} from "./support";

type App = ReturnType<typeof makeApp>;

/** 模型給的案子猜測：用既有的假模型注入，不打真模型。 */
function appWithGuess(dealId: string | undefined, suggestedShortName?: string): App {
  const plan: DraftPlan = {
    ...FIXED_DRAFT_PLAN,
    ...(dealId === undefined ? {} : { dealId }),
    ...(suggestedShortName === undefined ? {} : { suggestedDealShortName: suggestedShortName }),
  };
  return makeApp({ providers: createFakeProviders({ llm: { plan } }) });
}

async function createDeal(
  app: App,
  token: string,
  workspace: string,
  clientMutationId: string,
  shortName: string,
  brandId: string = BRAND_QINGHE,
): Promise<DealJson> {
  const result = await call<DealMutationResultJson>(app, "POST", `/v1/brands/${brandId}/deals`, {
    token,
    json: {
      mutation: { workspace_id: workspace, client_mutation_id: clientMutationId, entity_id: brandId, base_revision: "0" },
      brand_id: brandId,
      short_name: shortName,
    },
  });
  expect(result.status).toBe(201);
  return result.body.deal;
}

async function listDeals(app: App, token: string, brandId: string = BRAND_QINGHE): Promise<DealJson[]> {
  const result = await call<DealListJson>(app, "GET", `/v1/brands/${brandId}/deals`, { token });
  expect(result.status).toBe(200);
  return result.body.deals ?? [];
}

async function snapshot(app: App, token: string, dealId: string): Promise<DealSnapshotJson> {
  const result = await call<DealSnapshotJson>(app, "GET", `/v1/deals/${dealId}`, { token });
  expect(result.status).toBe(200);
  return result.body;
}

async function getDraft(app: App, token: string, draftId: string): Promise<DraftJson & { dealId?: string; dealShortName?: string; assignmentStatus?: string; assignmentSource?: string; suggestedDealShortName?: string }> {
  const result = await call<DraftJson>(app, "GET", `/v1/drafts/${draftId}`, { token });
  expect(result.status).toBe(200);
  return result.body;
}

function assignBody(workspace: string, draftId: string, clientMutationId: string, baseRevision: string, extra: Record<string, unknown>) {
  return {
    mutation: {
      workspace_id: workspace,
      client_mutation_id: clientMutationId,
      entity_id: draftId,
      base_revision: baseRevision,
    },
    ...extra,
  };
}

describe("歸案", () => {
  it("模型從既有案子猜，草稿標成系統猜的，待辦跟著那一案", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const deal = await createDeal(makeApp(), token, workspace, "cm_deal_guess", "五店擴點");
    const app = appWithGuess(deal.dealId);
    const draft = await createDraft(app, token, "rec_qinghe_guess");

    const stored = await getDraft(app, token, draft.draftId);
    expect(stored.dealId).toBe(deal.dealId);
    expect(stored.dealShortName).toBe("五店擴點");
    expect(stored.assignmentStatus).toBe("DRAFT_ASSIGNMENT_STATUS_SUGGESTED");
    expect(stored.assignmentSource).toBe("DRAFT_ASSIGNMENT_SOURCE_MODEL");

    const inDeal = await snapshot(app, token, deal.dealId);
    expect(inDeal.draftIds).toEqual([draft.draftId]);
    expect(inDeal.todos.map((todo) => todo.todoId).sort()).toEqual(draft.todos.map((todo) => todo.todoId).sort());
    expect(inDeal.todos.every((todo) => todo.dealId === deal.dealId)).toBe(true);
  });

  it("第一次見的品牌：草稿停在未歸案，並保留模型給的新案短名稱建議", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const app = appWithGuess(undefined, "門市導入");
    const draft = await createDraft(app, token, "rec_qinghe_first_time");

    const stored = await getDraft(app, token, draft.draftId);
    expect(stored.dealId ?? "").toBe("");
    expect(stored.assignmentStatus).toBe("DRAFT_ASSIGNMENT_STATUS_UNASSIGNED");
    expect(stored.suggestedDealShortName).toBe("門市導入");
    expect(stored.todos.every((todo) => (todo.dealId ?? "") === "")).toBe(true);
  });

  it("模型挑到別的品牌的案子時退回未歸案，資料不會掛到那個案上", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const otherBrandDeal = await createDeal(makeApp(), token, workspace, "cm_deal_other_brand", "別的品牌的案", BRAND_OTHER);
    const app = appWithGuess(otherBrandDeal.dealId, "官網改版");
    const draft = await createDraft(app, token, "rec_qinghe_wrong_brand");

    const stored = await getDraft(app, token, draft.draftId);
    expect(stored.dealId ?? "").toBe("");
    expect(stored.assignmentStatus).toBe("DRAFT_ASSIGNMENT_STATUS_UNASSIGNED");
    const other = await snapshot(app, token, otherBrandDeal.dealId);
    expect(other.todos ?? []).toEqual([]);
    expect(other.draftIds ?? []).toEqual([]);
  });
});

describe("確認、改選與復原", () => {
  /** 一個品牌兩個案子，草稿被模型猜在 A，還補了一筆事實（跟著草稿走）。 */
  async function twoDeals() {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const setup = makeApp();
    const dealA = await createDeal(setup, token, workspace, "cm_deal_a", "五店擴點");
    const dealB = await createDeal(setup, token, workspace, "cm_deal_b", "品牌官網改版");
    const app = appWithGuess(dealA.dealId);
    const draft = await createDraft(app, token, "rec_qinghe_switch");
    await addFact(app, token, workspace, draft.draftId, "budget_owner", "預算由營運長核准");
    const before = await snapshot(app, token, dealA.dealId);
    return { workspace, token, app, dealA, dealB, draft, before };
  }

  it("確認：系統猜的那一案變成已確認，資料留在同一個案子", async () => {
    const { workspace, token, app, dealA, draft, before } = await twoDeals();
    const confirmed = await call<DealMutationResultJson>(app, "POST", `/v1/drafts/${draft.draftId}/assignments`, {
      token,
      json: assignBody(workspace, draft.draftId, "cm_confirm_1", "1", {
        target: "DRAFT_ASSIGNMENT_TARGET_EXISTING_DEAL",
        deal_id: dealA.dealId,
      }),
    });

    expect(confirmed.status).toBe(200);
    expect(confirmed.body.receipt.status).toBe("RECEIPT_STATUS_APPLIED");
    expect(confirmed.body.receipt.revision).toBe("2");
    expect(confirmed.body.deal.dealId).toBe(dealA.dealId);

    const stored = await getDraft(app, token, draft.draftId);
    expect(stored.dealId).toBe(dealA.dealId);
    expect(stored.assignmentStatus).toBe("DRAFT_ASSIGNMENT_STATUS_CONFIRMED");
    const after = await snapshot(app, token, dealA.dealId);
    expect(after.todos.map((todo) => todo.todoId).sort()).toEqual(before.todos.map((todo) => todo.todoId).sort());
    expect(after.facts.map((fact) => fact.text)).toEqual(before.facts.map((fact) => fact.text));
  });

  it("改選：草稿、待辦、事實一起搬到另一案，原案沒有殘影", async () => {
    const { workspace, token, app, dealA, dealB, draft, before } = await twoDeals();
    const moved = await call<DealMutationResultJson>(app, "POST", `/v1/drafts/${draft.draftId}/assignments`, {
      token,
      json: assignBody(workspace, draft.draftId, "cm_move_1", "1", {
        target: "DRAFT_ASSIGNMENT_TARGET_EXISTING_DEAL",
        deal_id: dealB.dealId,
      }),
    });
    expect(moved.status).toBe(200);
    expect(moved.body.receipt.revision).toBe("2");

    const stored = await getDraft(app, token, draft.draftId);
    expect(stored.dealId).toBe(dealB.dealId);
    expect(stored.dealShortName).toBe("品牌官網改版");
    expect(stored.assignmentStatus).toBe("DRAFT_ASSIGNMENT_STATUS_CONFIRMED");

    // 原案：這一場的草稿、待辦、事實一件都不留（改選只搬一半的話這裡會紅）。
    const afterA = await snapshot(app, token, dealA.dealId);
    expect(afterA.draftIds ?? []).toEqual([]);
    expect(afterA.todos ?? []).toEqual([]);
    expect(afterA.facts ?? []).toEqual([]);

    const afterB = await snapshot(app, token, dealB.dealId);
    expect(afterB.draftIds).toEqual([draft.draftId]);
    expect(afterB.todos.map((todo) => todo.todoId).sort()).toEqual(before.todos.map((todo) => todo.todoId).sort());
    expect(afterB.facts.map((fact) => fact.text)).toEqual(before.facts.map((fact) => fact.text));
    expect(afterB.todos.every((todo) => todo.dealId === dealB.dealId)).toBe(true);
    expect(afterB.facts.every((fact) => fact.dealId === dealB.dealId)).toBe(true);
  });

  it("復原：改選後送反向的改選，結果回到原樣", async () => {
    const { workspace, token, app, dealA, dealB, draft, before } = await twoDeals();
    await call(app, "POST", `/v1/drafts/${draft.draftId}/assignments`, {
      token,
      json: assignBody(workspace, draft.draftId, "cm_move_1", "1", {
        target: "DRAFT_ASSIGNMENT_TARGET_EXISTING_DEAL",
        deal_id: dealB.dealId,
      }),
    });
    const restored = await call<DealMutationResultJson>(app, "POST", `/v1/drafts/${draft.draftId}/assignments`, {
      token,
      json: assignBody(workspace, draft.draftId, "cm_move_undo", "2", {
        target: "DRAFT_ASSIGNMENT_TARGET_EXISTING_DEAL",
        deal_id: dealA.dealId,
      }),
    });
    expect(restored.status).toBe(200);
    expect(restored.body.receipt.status).toBe("RECEIPT_STATUS_APPLIED");
    expect(restored.body.receipt.revision).toBe("3");

    const afterA = await snapshot(app, token, dealA.dealId);
    expect(afterA.draftIds).toEqual(before.draftIds);
    expect(afterA.todos.map((todo) => todo.todoId).sort()).toEqual(before.todos.map((todo) => todo.todoId).sort());
    expect(afterA.facts.map((fact) => fact.brandFactId).sort()).toEqual(before.facts.map((fact) => fact.brandFactId).sort());
    const afterB = await snapshot(app, token, dealB.dealId);
    expect(afterB.draftIds ?? []).toEqual([]);
    expect(afterB.todos ?? []).toEqual([]);
    expect(afterB.facts ?? []).toEqual([]);
  });

  it("兩台手機同時改選同一場：較晚的那台被 revision 擋下，資料留在先成功的那一案", async () => {
    const { workspace, token, app, dealA, dealB, draft } = await twoDeals();
    const first = await call<DealMutationResultJson>(app, "POST", `/v1/drafts/${draft.draftId}/assignments`, {
      token,
      json: assignBody(workspace, draft.draftId, "cm_race_a", "1", {
        target: "DRAFT_ASSIGNMENT_TARGET_EXISTING_DEAL",
        deal_id: dealB.dealId,
      }),
    });
    // 另一台手機還拿著版本 1。
    const late = await call<DealMutationResultJson>(app, "POST", `/v1/drafts/${draft.draftId}/assignments`, {
      token,
      json: assignBody(workspace, draft.draftId, "cm_race_b", "1", {
        target: "DRAFT_ASSIGNMENT_TARGET_NEW_DEAL",
        brand_id: "brand_qinghe",
        short_name: "第三案",
      }),
    });

    expect(first.body.receipt.status).toBe("RECEIPT_STATUS_APPLIED");
    expect(late.status).toBe(200);
    expect(late.body.receipt.status).toBe("RECEIPT_STATUS_CONFLICT");
    expect(late.body.receipt.revision).toBe("2");
    expect(late.body.receipt.conflicts[0]?.field).toBe("deal_id");
    // 先成功的那一案拿到全部；沒有被後到的那台搬走，也沒有多出第三案。
    const inB = await snapshot(app, token, dealB.dealId);
    expect(inB.draftIds).toEqual([draft.draftId]);
    expect((await listDeals(app, token)).map((deal) => deal.shortName)).toEqual(["五店擴點", "品牌官網改版"]);
    const stored = await getDraft(app, token, draft.draftId);
    expect(stored.dealId).toBe(dealB.dealId);
    expect(stored.revision).toBe("2");
  });

  it("重送改選只生效一次，回同一張回執；開新案重送不會多第二個案", async () => {
    const { workspace, token, app, dealA, draft } = await twoDeals();
    const body = assignBody(workspace, draft.draftId, "cm_new_deal_once", "1", {
      target: "DRAFT_ASSIGNMENT_TARGET_NEW_DEAL",
      brand_id: "brand_qinghe",
      short_name: "旗艦店導入",
    });
    const first = await call<DealMutationResultJson>(app, "POST", `/v1/drafts/${draft.draftId}/assignments`, { token, json: body });
    const replay = await call<DealMutationResultJson>(app, "POST", `/v1/drafts/${draft.draftId}/assignments`, { token, json: body });

    expect(first.status).toBe(200);
    expect(first.body.receipt.status).toBe("RECEIPT_STATUS_APPLIED");
    expect(replay.body).toEqual(first.body);
    expect((await listDeals(app, token)).filter((deal) => deal.shortName === "旗艦店導入").length).toBe(1);

    const inNew = await snapshot(app, token, first.body.deal.dealId);
    expect(inNew.draftIds).toEqual([draft.draftId]);
    expect(inNew.todos.length).toBe(draft.todos.length);
    const stored = await getDraft(app, token, draft.draftId);
    expect(stored.revision).toBe("2");
    expect((await snapshot(app, token, dealA.dealId)).todos ?? []).toEqual([]);
  });

  it("改選到別的品牌的案子會被拒絕，資料一件都不動", async () => {
    const { workspace, token, app, dealA, draft, before } = await twoDeals();
    const otherBrandDeal = await createDeal(app, token, workspace, "cm_deal_other_brand", "別的案", "brand_other");
    const rejected = await call(app, "POST", `/v1/drafts/${draft.draftId}/assignments`, {
      token,
      json: assignBody(workspace, draft.draftId, "cm_move_other_brand", "1", {
        target: "DRAFT_ASSIGNMENT_TARGET_EXISTING_DEAL",
        deal_id: otherBrandDeal.dealId,
      }),
    });

    expect(rejected.status).toBe(400);
    expect((rejected.body as { error: { code: string } }).error.code).toBe("bad_request");
    const stored = await getDraft(app, token, draft.draftId);
    expect(stored.dealId).toBe(dealA.dealId);
    expect(stored.revision).toBe("1");
    const afterA = await snapshot(app, token, dealA.dealId);
    expect(afterA.todos.map((todo) => todo.todoId).sort()).toEqual(before.todos.map((todo) => todo.todoId).sort());
    expect(afterA.facts.length).toBe(before.facts.length);
  });

  it("開新案的短名稱不合法時全部不動，也不會多出半個案", async () => {
    const { workspace, token, app, dealA, draft, before } = await twoDeals();
    const rejected = await call(app, "POST", `/v1/drafts/${draft.draftId}/assignments`, {
      token,
      json: assignBody(workspace, draft.draftId, "cm_move_blank_name", "1", {
        target: "DRAFT_ASSIGNMENT_TARGET_NEW_DEAL",
        brand_id: "brand_qinghe",
        short_name: "   ",
      }),
    });

    expect(rejected.status).toBe(400);
    const stored = await getDraft(app, token, draft.draftId);
    expect(stored.dealId).toBe(dealA.dealId);
    expect(stored.revision).toBe("1");
    expect((await listDeals(app, token)).map((deal) => deal.shortName)).toEqual(["五店擴點", "品牌官網改版"]);
    const afterA = await snapshot(app, token, dealA.dealId);
    expect(afterA.draftIds).toEqual(before.draftIds);
    expect(afterA.todos.length).toBe(before.todos.length);
    expect(afterA.facts.length).toBe(before.facts.length);
  });

  it("別的帳號不能改選我的草稿，也不會因此動到我的資料", async () => {
    const { workspace, token, app, dealA, dealB, draft, before } = await twoDeals();
    const workspaceB = uniqueWorkspace("ws_other");
    const tokenB = await tokenFor(workspaceB);
    // 拿 A 的 workspace_id 混進 B 的請求：租戶對帳當場擋掉。
    const spoofed = await call<{ error: { code: string } }>(app, "POST", `/v1/drafts/${draft.draftId}/assignments`, {
      token: tokenB,
      json: assignBody(workspace, draft.draftId, "cm_move_foreign", "1", {
        target: "DRAFT_ASSIGNMENT_TARGET_EXISTING_DEAL",
        deal_id: dealB.dealId,
      }),
    });
    expect(spoofed.status).toBe(403);
    expect(spoofed.body.error.code).toBe("workspace_mismatch");

    // 用自己的 workspace_id 去改別人的草稿 id：自己的 DO 裡沒有這份草稿，404 不透露存在。
    const foreign = await call(app, "POST", `/v1/drafts/${draft.draftId}/assignments`, {
      token: tokenB,
      json: assignBody(workspaceB, draft.draftId, "cm_move_foreign", "1", {
        target: "DRAFT_ASSIGNMENT_TARGET_EXISTING_DEAL",
        deal_id: dealB.dealId,
      }),
    });
    expect(foreign.status).toBe(404);
    const stored = await getDraft(app, token, draft.draftId);
    expect(stored.dealId).toBe(dealA.dealId);
    const afterA = await snapshot(app, token, dealA.dealId);
    expect(afterA.draftIds).toEqual(before.draftIds);
    expect(afterA.todos.length).toBe(before.todos.length);
  });
});

/** 補一題待查，讓這一場在案子裡有一筆事實（改選時要跟著搬）。 */
async function addFact(app: App, token: string, workspace: string, draftId: string, questionKey: string, text: string): Promise<string> {
  const draft = await getDraft(app, token, draftId);
  const pending = draft.pending.find((item) => item.questionKey === questionKey);
  if (pending === undefined) throw new Error(`草稿沒有待查 ${questionKey}`);
  const result = await call<ReceiptJson>(app, "POST", `/v1/pending/${pending.pendingId}/answers`, {
    token,
    json: {
      mutation: {
        workspace_id: workspace,
        client_mutation_id: `cm_fact_${questionKey}`,
        entity_id: pending.pendingId,
        base_revision: pending.revision,
      },
      pending_id: pending.pendingId,
      kind: "PENDING_ANSWER_KIND_TEXT",
      text,
    },
  });
  expect(result.status).toBe(200);
  return text;
}
