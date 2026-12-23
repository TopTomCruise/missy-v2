import { env, runInDurableObject } from "cloudflare:test";
import { describe, expect, it } from "vitest";

import {
  BRAND_QINGHE,
  call,
  createDeal,
  createDealBody,
  createDraft,
  letterOfChannel,
  listDeals,
  makeApp,
  seedFixtureBrand,
  tokenFor,
  uniqueWorkspace,
  type DealMutationResultJson,
  type DealSnapshotJson,
  type ReceiptJson,
} from "./support";


describe("商機", () => {
  it("同品牌可以有多個商機，各自帶自己的短名稱", async () => {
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

  it("同一個 client_mutation_id 重送只建一個商機，回同一張回執", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const app = makeApp();
    await seedFixtureBrand(workspace, BRAND_QINGHE);
    const body = createDealBody(workspace, BRAND_QINGHE, "cm_deal_once", "五店擴點");

    const first = await call<DealMutationResultJson>(app, "POST", `/v1/brands/${BRAND_QINGHE}/deals`, { token, json: body });
    const replay = await call<DealMutationResultJson>(app, "POST", `/v1/brands/${BRAND_QINGHE}/deals`, { token, json: body });

    expect(first.status).toBe(201);
    expect(replay.body).toEqual(first.body);
    const list = await listDeals(app, token);
    expect((list.deals ?? []).map((deal) => deal.dealId)).toEqual([first.body.deal.dealId]);
  });

  it("短名稱空白、太長或含換行都會被拒絕，且不會建出商機", async () => {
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

  it("改名只改名字，重送回同一張回執，商機裡的事實與待辦不動", async () => {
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

  it("改名時回執寫不進去就整筆回滾：名字與版本都不動，重送也不會撞 CONFLICT", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const app = makeApp();
    const deal = await createDeal(app, token, workspace, "cm_rename_tx_create", "原名");

    // 注人寫回執失敗，模擬「改名寫完但回執没落帳」：兩步要在同一個交易裡，失敗就一起回滾。
    const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(workspace));
    await runInDurableObject(stub, (_instance, state) => {
      state.storage.sql.exec(`
        CREATE TRIGGER fail_receipt_insert BEFORE INSERT ON receipt
        BEGIN
          SELECT RAISE(ABORT, 'injected_receipt_failure');
        END
      `);
    });

    const body = {
      mutation: {
        workspace_id: workspace,
        client_mutation_id: "cm_rename_tx",
        entity_id: deal.dealId,
        base_revision: "1",
      },
      short_name: "改名後",
    };
    const failed = await call<DealMutationResultJson>(app, "POST", `/v1/deals/${deal.dealId}/renames`, { token, json: body });
    expect(failed.status).toBe(500);

    await runInDurableObject(stub, (_instance, state) => {
      state.storage.sql.exec("DROP TRIGGER fail_receipt_insert");
    });

    const snapshot = await call<DealSnapshotJson>(app, "GET", `/v1/deals/${deal.dealId}`, { token });
    expect(snapshot.body.deal.shortName).toBe("原名");
    expect(snapshot.body.deal.revision).toBe("1");

    // 回執没寫成，這個 client_mutation_id 就沒生效過：重送要直接套用，不是拿舊版本撞 CONFLICT。
    const retried = await call<DealMutationResultJson>(app, "POST", `/v1/deals/${deal.dealId}/renames`, { token, json: body });
    expect(retried.status).toBe(200);
    expect(retried.body.receipt.status).toBe("RECEIPT_STATUS_APPLIED");
    expect(retried.body.deal.shortName).toBe("改名後");
    expect(retried.body.deal.revision).toBe("2");
  });

  it("同一個 client_mutation_id 換端點或換商機重用要回 409，不會回別人的回執", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const app = makeApp();
    const dealA = await createDeal(app, token, workspace, "cm_deal_cross_a", "五店擴點");
    const dealB = await createDeal(app, token, workspace, "cm_deal_cross_b", "品牌官網改版");
    const draft = await createDraft(app, token, "rec_deal_cross");
    const letter = letterOfChannel(draft, "EMAIL");

    const edited = await call<ReceiptJson>(app, "POST", `/v1/letters/${letter.letterId}/edits`, {
      token,
      json: {
        mutation: { workspace_id: workspace, client_mutation_id: "cm_deal_cross", entity_id: letter.letterId, base_revision: letter.revision },
        field: "LETTER_FIELD_SUBJECT",
        text: "新主旨",
      },
    });
    expect(edited.body.status).toBe("RECEIPT_STATUS_APPLIED");

    // ① 換端點（信稿編輯 → 改名）：不能把信稿的回執當成改名的結果。
    const crossedEndpoint = await call<{ error: { code: string } }>(app, "POST", `/v1/deals/${dealA.dealId}/renames`, {
      token,
      json: {
        mutation: { workspace_id: workspace, client_mutation_id: "cm_deal_cross", entity_id: dealA.dealId, base_revision: dealA.revision },
        short_name: "偷改的名字",
      },
    });
    expect(crossedEndpoint.status).toBe(409);
    expect(crossedEndpoint.body.error.code).toBe("conflict");

    // ② 換實體（同一個改名端點、別的案子）：第二個案子不能被靜默跳過。
    const renamed = await call<DealMutationResultJson>(app, "POST", `/v1/deals/${dealA.dealId}/renames`, {
      token,
      json: {
        mutation: { workspace_id: workspace, client_mutation_id: "cm_deal_cross_rename", entity_id: dealA.dealId, base_revision: dealA.revision },
        short_name: "A 改好",
      },
    });
    expect(renamed.body.receipt.status).toBe("RECEIPT_STATUS_APPLIED");
    const crossedEntity = await call<{ error: { code: string } }>(app, "POST", `/v1/deals/${dealB.dealId}/renames`, {
      token,
      json: {
        mutation: { workspace_id: workspace, client_mutation_id: "cm_deal_cross_rename", entity_id: dealB.dealId, base_revision: dealB.revision },
        short_name: "B 被偷改",
      },
    });
    expect(crossedEntity.status).toBe(409);
    expect(crossedEntity.body.error.code).toBe("conflict");

    const left = await call<DealSnapshotJson>(app, "GET", `/v1/deals/${dealA.dealId}`, { token });
    expect(left.body.deal.shortName).toBe("A 改好");
    const untouched = await call<DealSnapshotJson>(app, "GET", `/v1/deals/${dealB.dealId}`, { token });
    expect(untouched.body.deal.shortName).toBe("品牌官網改版");
    expect(untouched.body.deal.revision).toBe("1");
  });

  it("別的帳號看不到也改不到這個商機", async () => {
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
