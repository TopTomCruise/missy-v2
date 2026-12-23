import { describe, expect, it } from "vitest";

import { call, createDeal, createDraft, listDeals, makeApp, tokenFor, uniqueWorkspace, type BrandJson } from "./support";

/**
 * 票 #375：對話建出的商機附「復原」。`undo-create` 只能反轉一次建立，不是一般的刪除商機。
 */

type App = ReturnType<typeof makeApp>;

async function setup(mutationId = "cm_undo_deal_new") {
  const app = makeApp();
  const workspace = uniqueWorkspace();
  const token = await tokenFor(workspace);
  const brand = await call<BrandJson>(app, "POST", "/v1/brands", { token, json: { request_id: "req_undo_brand", display_name: "山霧美業" } });
  const brandId = brand.body.brandId;
  const deal = await createDeal(app, token, workspace, mutationId, "週年慶", brandId);
  return { app, workspace, token, brandId, deal };
}

const undo = (app: App, token: string, dealId: string) =>
  call<{ dealId?: string; error?: { code: string } }>(app, "POST", `/v1/deals/${dealId}/undo-create`, { token });

const names = async (app: App, token: string, brandId: string) =>
  ((await listDeals(app, token, brandId)).deals ?? []).map((deal) => deal.shortName);

const mutation = (workspace: string, dealId: string, id: string) => ({
  workspace_id: workspace,
  client_mutation_id: id,
  entity_id: dealId,
  base_revision: "1",
});

describe("POST /v1/deals/:dealId/undo-create", () => {
  it("剛建好、還沒被用過：復原後從清單消失，品牌也能接著復原", async () => {
    const { app, token, brandId, deal } = await setup();

    const result = await undo(app, token, deal.dealId);

    expect(result.status).toBe(200);
    expect(result.body.dealId).toBe(deal.dealId);
    expect(await names(app, token, brandId)).toEqual([]);
    expect((await call(app, "POST", `/v1/brands/${brandId}/undo-create`, { token })).status).toBe(200);
  });

  it("回應遺失後重送：回同一份結果，不是 404", async () => {
    const { app, token, deal } = await setup();

    const first = await undo(app, token, deal.dealId);
    const replay = await undo(app, token, deal.dealId);

    expect(replay.status).toBe(200);
    expect(replay.body).toEqual(first.body);
  });

  it("復原之後，晚到的建立重送不會把商機長回來", async () => {
    const { app, workspace, token, brandId, deal } = await setup("cm_undo_deal_late");
    await undo(app, token, deal.dealId);

    await createDeal(app, token, workspace, "cm_undo_deal_late", "週年慶", brandId);

    expect(await names(app, token, brandId)).toEqual([]);
  });

  it("別的帳號回 404，原本那一案還在", async () => {
    const { app, token, brandId, deal } = await setup();
    const other = await tokenFor(uniqueWorkspace());

    const result = await undo(app, other, deal.dealId);

    expect(result.status).toBe(404);
    expect(await names(app, token, brandId)).toEqual(["週年慶"]);
  });

  const uses: ReadonlyArray<readonly [string, (context: Awaited<ReturnType<typeof setup>>) => Promise<{ status: number }>]> = [
    [
      "改過名",
      ({ app, workspace, token, deal }) =>
        call(app, "POST", `/v1/deals/${deal.dealId}/renames`, {
          token,
          json: { mutation: mutation(workspace, deal.dealId, "cm_undo_deal_rename"), short_name: "週年慶加碼" },
        }),
    ],
    [
      "改過階段",
      ({ app, workspace, token, deal }) =>
        call(app, "POST", `/v1/deals/${deal.dealId}/stage`, {
          token,
          json: { mutation: mutation(workspace, deal.dealId, "cm_undo_deal_stage"), stage: "DEAL_STAGE_PROPOSAL" },
        }),
    ],
    [
      "有更新建議",
      ({ app, token, deal }) =>
        call(app, "POST", `/v1/deals/${deal.dealId}/update-suggestions`, {
          token,
          json: { text: "客戶說下週三要看報價", clientMutationId: "cm_undo_deal_update" },
        }),
    ],
    [
      "寫過往來紀錄",
      ({ app, workspace, token, deal }) =>
        call(app, "POST", `/v1/deals/${deal.dealId}/notes`, {
          token,
          json: { mutation: mutation(workspace, deal.dealId, "cm_undo_deal_note"), text: "電話裡說下週三看報價", occurred_on: "2026-01-05" },
        }),
    ],
    [
      "紀錄寫了又刪掉",
      async ({ app, workspace, token, deal }) => {
        const added = await call<{ notes: { noteId: string }[] }>(app, "POST", `/v1/deals/${deal.dealId}/notes`, {
          token,
          json: { mutation: mutation(workspace, deal.dealId, "cm_undo_deal_note"), text: "記錯了", occurred_on: "2026-01-05" },
        });
        const noteId = added.body.notes[0]?.noteId ?? "";
        return call(app, "POST", `/v1/notes/${noteId}/delete`, {
          token,
          json: { mutation: mutation(workspace, noteId, "cm_undo_deal_note_delete") },
        });
      },
    ],
    [
      "有歸進來的草稿",
      async ({ app, workspace, token, brandId, deal }) => {
        const draft = await createDraft(app, token, "rec_undo_deal_draft", brandId);
        return call(app, "POST", `/v1/drafts/${draft.draftId}/assignments`, {
          token,
          json: {
            mutation: mutation(workspace, draft.draftId, "cm_undo_deal_assign"),
            target: "DRAFT_ASSIGNMENT_TARGET_EXISTING_DEAL",
            deal_id: deal.dealId,
          },
        });
      },
    ],
  ];

  it.each(uses)("已經用過（%s）：409，商機還在", async (_label, use) => {
    const context = await setup();
    const used = await use(context);
    expect([200, 201]).toContain(used.status);

    const result = await undo(context.app, context.token, context.deal.dealId);

    expect(result.status).toBe(409);
    expect(await names(context.app, context.token, context.brandId)).toHaveLength(1);
  });
});
