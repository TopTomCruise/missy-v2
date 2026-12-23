import { describe, expect, it } from "vitest";

import {
  addContact,
  call,
  createDeal,
  createDraft,
  makeApp,
  tokenFor,
  uniqueWorkspace,
  type BrandJson,
  type BrandListJson,
} from "./support";

/**
 * 票 #374：對話建出的品牌附「復原」。`undo-create` 只能反轉一次建立，不是一般的刪除品牌。
 */

type App = ReturnType<typeof makeApp>;

async function createBrand(app: App, token: string, name: string, requestId: string): Promise<BrandJson> {
  const result = await call<BrandJson>(app, "POST", "/v1/brands", { token, json: { request_id: requestId, display_name: name } });
  expect(result.status).toBe(201);
  return result.body;
}

async function brandNames(app: App, token: string): Promise<string[]> {
  const result = await call<BrandListJson>(app, "GET", "/v1/brands", { token });
  return (result.body.brands ?? []).map((brand) => brand.displayName);
}

function undo(app: App, token: string, brandId: string) {
  return call<{ brandId?: string; error?: { code: string } }>(app, "POST", `/v1/brands/${brandId}/undo-create`, { token });
}

describe("POST /v1/brands/:brandId/undo-create", () => {
  it("剛建好、還沒被用過的品牌：復原後從清單消失", async () => {
    const app = makeApp();
    const token = await tokenFor(uniqueWorkspace());
    const brand = await createBrand(app, token, "山霧美業", "req_undo_fresh");

    const result = await undo(app, token, brand.brandId);

    expect(result.status).toBe(200);
    expect(result.body.brandId).toBe(brand.brandId);
    expect(await brandNames(app, token)).toEqual([]);
  });

  it("回應遺失後重送：回同一份結果，不是 404", async () => {
    const app = makeApp();
    const token = await tokenFor(uniqueWorkspace());
    const brand = await createBrand(app, token, "山霧美業", "req_undo_retry");

    const first = await undo(app, token, brand.brandId);
    const replay = await undo(app, token, brand.brandId);

    expect(replay.status).toBe(200);
    expect(replay.body).toEqual(first.body);
  });

  it("復原之後，晚到的建立重送不會把品牌長回來", async () => {
    const app = makeApp();
    const token = await tokenFor(uniqueWorkspace());
    const brand = await createBrand(app, token, "山霧美業", "req_undo_late");
    await undo(app, token, brand.brandId);

    await createBrand(app, token, "山霧美業", "req_undo_late");

    expect(await brandNames(app, token)).toEqual([]);
  });

  it("別的帳號回 404，原本那家的品牌還在", async () => {
    const app = makeApp();
    const mine = await tokenFor(uniqueWorkspace());
    const other = await tokenFor(uniqueWorkspace());
    const brand = await createBrand(app, mine, "山霧美業", "req_undo_other");

    const result = await undo(app, other, brand.brandId);

    expect(result.status).toBe(404);
    expect(await brandNames(app, mine)).toEqual(["山霧美業"]);
  });

  const uses: ReadonlyArray<readonly [string, (app: App, token: string, workspace: string, brandId: string) => Promise<unknown>]> = [
    ["有商機", (app, token, workspace, brandId) => createDeal(app, token, workspace, "cm_undo_deal", "五店擴點", brandId)],
    ["有聯絡人", (app, token, workspace, brandId) => addContact(app, token, workspace, { name: "王小明", brandIds: [brandId] })],
    ["有草稿", (app, token, _workspace, brandId) => createDraft(app, token, "rec_undo_draft", brandId)],
    [
      "改過名",
      (app, token, workspace, brandId) =>
        call(app, "POST", `/v1/brands/${brandId}/renames`, {
          token,
          json: {
            mutation: { workspace_id: workspace, client_mutation_id: "cm_undo_rename", entity_id: brandId, base_revision: "1" },
            display_name: "山霧生技",
          },
        }),
    ],
  ];

  it("掛過的聯絡人已經刪掉：手機看到的是沒人在用，復原照樣成功", async () => {
    const app = makeApp();
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const brand = await createBrand(app, token, "山霧美業", "req_undo_deleted_contact");
    const contactId = await addContact(app, token, workspace, { name: "王小明", brandIds: [brand.brandId] });
    await call(app, "POST", `/v1/contacts/${contactId}/delete`, {
      token,
      json: { mutation: { workspace_id: workspace, client_mutation_id: "cm_undo_contact_del", entity_id: contactId, base_revision: "1" } },
    });

    expect((await undo(app, token, brand.brandId)).status).toBe(200);
    expect(await brandNames(app, token)).toEqual([]);
  });

  it.each(uses)("已經用過（%s）：409，品牌還在", async (_label, use) => {
    const app = makeApp();
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const brand = await createBrand(app, token, "山霧美業", "req_undo_used");
    await use(app, token, workspace, brand.brandId);

    const result = await undo(app, token, brand.brandId);

    expect(result.status).toBe(409);
    expect(result.body.error?.code).toBe("conflict");
    expect(await brandNames(app, token)).toHaveLength(1);
  });
});
