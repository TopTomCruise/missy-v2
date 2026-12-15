import { describe, expect, it } from "vitest";

import {
  BRAND_QINGHE,
  call,
  tokenFor,
  uniqueWorkspace,
  makeApp,
  type DealJson,
  type DealListJson,
  type DealMutationResultJson,
  type DealSnapshotJson,
} from "./support";

/** 建立案子的請求：新實體沒有版本可比，base_revision 固定 0（deal.proto CreateDeal）。 */
export function createDealBody(workspace: string, brandId: string, clientMutationId: string, shortName: string) {
  return {
    mutation: {
      workspace_id: workspace,
      client_mutation_id: clientMutationId,
      entity_id: brandId,
      base_revision: "0",
    },
    brand_id: brandId,
    short_name: shortName,
  };
}

async function createDeal(
  app: ReturnType<typeof makeApp>,
  token: string,
  workspace: string,
  clientMutationId: string,
  shortName: string,
  brandId: string = BRAND_QINGHE,
): Promise<DealJson> {
  const result = await call<DealMutationResultJson>(app, "POST", `/v1/brands/${brandId}/deals`, {
    token,
    json: createDealBody(workspace, brandId, clientMutationId, shortName),
  });
  expect(result.status).toBe(201);
  expect(result.body.receipt.status).toBe("RECEIPT_STATUS_APPLIED");
  return result.body.deal;
}

async function listDeals(
  app: ReturnType<typeof makeApp>,
  token: string,
  brandId: string = BRAND_QINGHE,
): Promise<DealListJson> {
  const result = await call<DealListJson>(app, "GET", `/v1/brands/${brandId}/deals`, { token });
  expect(result.status).toBe(200);
  return result.body;
}

describe("案子", () => {
  it("同品牌可以有多個案子，各自帶自己的短名稱", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const app = makeApp();

    const store = await createDeal(app, token, workspace, "cm_deal_store", "五店擴點");
    const site = await createDeal(app, token, workspace, "cm_deal_site", "品牌官網改版");

    expect(store.dealId).not.toBe(site.dealId);
    expect(store.brandId).toBe(BRAND_QINGHE);
    expect(store.shortName).toBe("五店擴點");
    expect(store.revision).toBe("1");
    expect(site.shortName).toBe("品牌官網改版");

    const list = await listDeals(app, token);
    expect(list.brandId).toBe(BRAND_QINGHE);
    expect((list.deals ?? []).map((deal) => deal.shortName)).toEqual(["五店擴點", "品牌官網改版"]);
  });

  it("同一個 client_mutation_id 重送只建一個案子，回同一張回執", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const app = makeApp();
    const body = createDealBody(workspace, BRAND_QINGHE, "cm_deal_once", "五店擴點");

    const first = await call<DealMutationResultJson>(app, "POST", `/v1/brands/${BRAND_QINGHE}/deals`, { token, json: body });
    const replay = await call<DealMutationResultJson>(app, "POST", `/v1/brands/${BRAND_QINGHE}/deals`, { token, json: body });

    expect(first.status).toBe(201);
    expect(replay.body).toEqual(first.body);
    const list = await listDeals(app, token);
    expect((list.deals ?? []).map((deal) => deal.dealId)).toEqual([first.body.deal.dealId]);
  });

  it("短名稱空白、太長或含換行都會被拒絕，且不會建出案子", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const app = makeApp();

    for (const [index, shortName] of ["   ", "一二三四五六七八九十一二三四五六七八九十一二三四五", "五店\n擴點"].entries()) {
      const result = await call(app, "POST", `/v1/brands/${BRAND_QINGHE}/deals`, {
        token,
        json: createDealBody(workspace, BRAND_QINGHE, `cm_deal_bad_${index}`, shortName),
      });
      expect(result.status).toBe(400);
      expect((result.body as { error: { code: string } }).error.code).toBe("bad_request");
    }
    expect((await listDeals(app, token)).deals ?? []).toEqual([]);
  });

  it("改名只改名字，重送回同一張回執，案子裡的事實與待辦不動", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const app = makeApp();
    const deal = await createDeal(app, token, workspace, "cm_deal_rename", "五店擴點");

    const body = {
      mutation: {
        workspace_id: workspace,
        client_mutation_id: "cm_rename_1",
        entity_id: deal.dealId,
        base_revision: deal.revision,
      },
      short_name: "五店擴點（含官網）",
    };
    const renamed = await call<DealMutationResultJson>(app, "POST", `/v1/deals/${deal.dealId}/renames`, { token, json: body });
    const replay = await call<DealMutationResultJson>(app, "POST", `/v1/deals/${deal.dealId}/renames`, { token, json: body });

    expect(renamed.status).toBe(200);
    expect(renamed.body.receipt.status).toBe("RECEIPT_STATUS_APPLIED");
    expect(renamed.body.receipt.revision).toBe("2");
    expect(renamed.body.deal.shortName).toBe("五店擴點（含官網）");
    expect(replay.body).toEqual(renamed.body);

    const snapshot = await call<DealSnapshotJson>(app, "GET", `/v1/deals/${deal.dealId}`, { token });
    expect(snapshot.status).toBe(200);
    expect(snapshot.body.deal.shortName).toBe("五店擴點（含官網）");
    expect(snapshot.body.deal.revision).toBe("2");
  });

  it("改名用了落後的版本會被擋成 CONFLICT，名字不會被默默覆蓋", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const app = makeApp();
    const deal = await createDeal(app, token, workspace, "cm_deal_stale", "五店擴點");

    const first = await call<DealMutationResultJson>(app, "POST", `/v1/deals/${deal.dealId}/renames`, {
      token,
      json: {
        mutation: { workspace_id: workspace, client_mutation_id: "cm_rename_a", entity_id: deal.dealId, base_revision: "1" },
        short_name: "先改的",
      },
    });
    const stale = await call<DealMutationResultJson>(app, "POST", `/v1/deals/${deal.dealId}/renames`, {
      token,
      json: {
        mutation: { workspace_id: workspace, client_mutation_id: "cm_rename_b", entity_id: deal.dealId, base_revision: "1" },
        short_name: "後改的",
      },
    });

    expect(first.body.receipt.status).toBe("RECEIPT_STATUS_APPLIED");
    expect(stale.status).toBe(200);
    expect(stale.body.receipt.status).toBe("RECEIPT_STATUS_CONFLICT");
    expect(stale.body.receipt.conflicts[0]?.field).toBe("short_name");
    expect(stale.body.deal.shortName).toBe("先改的");
  });

  it("別的帳號看不到也改不到這個案子", async () => {
    const workspaceA = uniqueWorkspace("ws_qinghe");
    const workspaceB = uniqueWorkspace("ws_other");
    const tokenA = await tokenFor(workspaceA);
    const tokenB = await tokenFor(workspaceB);
    const app = makeApp();
    const deal = await createDeal(app, tokenA, workspaceA, "cm_deal_tenant", "五店擴點");

    const read = await call(app, "GET", `/v1/deals/${deal.dealId}`, { token: tokenB });
    const rename = await call(app, "POST", `/v1/deals/${deal.dealId}/renames`, {
      token: tokenB,
      json: {
        mutation: { workspace_id: workspaceB, client_mutation_id: "cm_rename_other", entity_id: deal.dealId, base_revision: "1" },
        short_name: "別人的名字",
      },
    });

    expect(read.status).toBe(404);
    expect(rename.status).toBe(404);
    const own = await listDeals(app, tokenA);
    expect((own.deals ?? []).map((item) => item.shortName)).toEqual(["五店擴點"]);
  });
});
