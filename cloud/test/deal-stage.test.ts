import { env, runInDurableObject } from "cloudflare:test";
import { describe, expect, it } from "vitest";

import { migrate, SCHEMA_VERSION, type SqlExecutor } from "../src/migrations";
import {
  call,
  createDeal,
  listAllDeals,
  listDeals,
  makeApp,
  tokenFor,
  uniqueWorkspace,
  type DealMutationResultJson,
  type DealSnapshotJson,
  type TestApp,
} from "./support";

/** 票 #395：商機階段與只增不改的階段紀錄。 */

function body(workspace: string, dealId: string, clientMutationId: string, baseRevision: string, stage: string) {
  return {
    mutation: { workspace_id: workspace, client_mutation_id: clientMutationId, entity_id: dealId, base_revision: baseRevision },
    stage,
  };
}

async function setup(app: TestApp = makeApp()) {
  const workspace = uniqueWorkspace();
  const token = await tokenFor(workspace);
  const deal = await createDeal(app, token, workspace, "cm_stage_deal", "五店擴點");
  const change = (clientMutationId: string, baseRevision: string, stage: string) =>
    call<DealMutationResultJson>(app, "POST", `/v1/deals/${deal.dealId}/stage`, {
      token,
      json: body(workspace, deal.dealId, clientMutationId, baseRevision, stage),
    });
  const read = async () => (await call<DealSnapshotJson>(app, "GET", `/v1/deals/${deal.dealId}`, { token })).body.deal;
  return { app, workspace, token, deal, change, read };
}

function history(deal: { stageHistory?: { fromStage?: string; toStage?: string; actor?: string }[] }) {
  return (deal.stageHistory ?? []).map((item) => [item.fromStage, item.toStage, item.actor]);
}

describe("商機階段", () => {
  it("新建的商機是潛在，沒有任何紀錄", async () => {
    const { app, token, deal, read } = await setup();

    expect(deal.stage).toBe("DEAL_STAGE_PROSPECT");
    expect(history(deal)).toEqual([]);
    expect((await read()).stage).toBe("DEAL_STAGE_PROSPECT");
    expect((await listDeals(app, token)).deals?.[0]?.stage).toBe("DEAL_STAGE_PROSPECT");
  });

  it("改階段記下何時從哪一階到哪一階、是人改的，清單與商機頁都讀得到", async () => {
    const { app, token, change, read } = await setup();

    const changed = await change("cm_stage_1", "1", "DEAL_STAGE_PROPOSAL");

    expect(changed.status).toBe(200);
    expect(changed.body.receipt.status).toBe("RECEIPT_STATUS_APPLIED");
    expect(changed.body.deal.stage).toBe("DEAL_STAGE_PROPOSAL");
    expect(changed.body.deal.revision).toBe("2");
    expect(history(changed.body.deal)).toEqual([["DEAL_STAGE_PROSPECT", "DEAL_STAGE_PROPOSAL", "DEAL_STAGE_ACTOR_HUMAN"]]);
    expect(changed.body.deal.stageHistory?.[0]?.changedAt).toBe(changed.body.deal.updatedAt);
    expect(history(await read())).toEqual(history(changed.body.deal));
    expect(history((await listAllDeals(app, token)).deals[0]!)).toEqual(history(changed.body.deal));
  });

  it("從成交改回前面可以，紀錄留著（舊到新）", async () => {
    const { change, read } = await setup();
    await change("cm_stage_won", "1", "DEAL_STAGE_WON");

    await change("cm_stage_back", "2", "DEAL_STAGE_NEGOTIATION");

    expect((await read()).stage).toBe("DEAL_STAGE_NEGOTIATION");
    expect(history(await read())).toEqual([
      ["DEAL_STAGE_PROSPECT", "DEAL_STAGE_WON", "DEAL_STAGE_ACTOR_HUMAN"],
      ["DEAL_STAGE_WON", "DEAL_STAGE_NEGOTIATION", "DEAL_STAGE_ACTOR_HUMAN"],
    ]);
  });

  it("改成一樣的階段不多記一筆，版本與更新時間不動", async () => {
    const { change, read } = await setup();
    await change("cm_stage_first", "1", "DEAL_STAGE_PROPOSAL");
    const before = await read();

    const same = await change("cm_stage_same", "2", "DEAL_STAGE_PROPOSAL");

    expect(same.body.receipt.status).toBe("RECEIPT_STATUS_APPLIED");
    expect(await read()).toEqual(before);
  });

  it("回應遺失後同一個編號重送：回同一張回執，只記一筆", async () => {
    const { change, read } = await setup();

    const first = await change("cm_stage_once", "1", "DEAL_STAGE_PROPOSAL");
    const replay = await change("cm_stage_once", "1", "DEAL_STAGE_PROPOSAL");

    expect(replay.body).toEqual(first.body);
    expect(history(await read())).toHaveLength(1);
  });

  it("兩台同時改：後到的不蓋掉，回目前最新的", async () => {
    const { change, read } = await setup();
    await change("cm_stage_first_phone", "1", "DEAL_STAGE_WON");

    const late = await change("cm_stage_second_phone", "1", "DEAL_STAGE_LOST");

    expect(late.status).toBe(200);
    expect(late.body.receipt.status).toBe("RECEIPT_STATUS_CONFLICT");
    expect(late.body.receipt.conflicts[0]?.field).toBe("stage");
    expect(late.body.deal.stage).toBe("DEAL_STAGE_WON");
    expect(history(await read())).toHaveLength(1);
  });

  it("沒指定階段或不認得的值回 400，什麼都不改", async () => {
    const { change, read } = await setup();

    for (const [index, stage] of ["DEAL_STAGE_UNSPECIFIED", "DEAL_STAGE_NOPE"].entries()) {
      const result = await change(`cm_stage_bad_${index}`, "1", stage);
      expect(result.status).toBe(400);
    }
    expect((await read()).revision).toBe("1");
    expect(history(await read())).toEqual([]);
  });

  it("回執寫不進去就整筆回滾：階段與紀錄都不動，重送照樣套用", async () => {
    const { workspace, change, read } = await setup();
    const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(workspace));
    await runInDurableObject(stub, (_instance, state) => {
      state.storage.sql.exec(`
        CREATE TRIGGER fail_receipt_insert BEFORE INSERT ON receipt
        BEGIN
          SELECT RAISE(ABORT, 'injected_receipt_failure');
        END
      `);
    });

    expect((await change("cm_stage_tx", "1", "DEAL_STAGE_PROPOSAL")).status).toBe(500);
    await runInDurableObject(stub, (_instance, state) => {
      state.storage.sql.exec("DROP TRIGGER fail_receipt_insert");
    });

    expect((await read()).stage).toBe("DEAL_STAGE_PROSPECT");
    expect(history(await read())).toEqual([]);
    const retried = await change("cm_stage_tx", "1", "DEAL_STAGE_PROPOSAL");
    expect(retried.body.receipt.status).toBe("RECEIPT_STATUS_APPLIED");
    expect(history(await read())).toHaveLength(1);
  });

  it("別的帳號改這個商機的階段回 404，原本的不動", async () => {
    const { app, deal, read } = await setup();
    const other = uniqueWorkspace("ws_other");
    const otherToken = await tokenFor(other);

    const result = await call(app, "POST", `/v1/deals/${deal.dealId}/stage`, {
      token: otherToken,
      json: body(other, deal.dealId, "cm_stage_other", "1", "DEAL_STAGE_WON"),
    });

    expect(result.status).toBe(404);
    expect((await read()).stage).toBe("DEAL_STAGE_PROSPECT");
  });
});

describe("商機階段升級（v18 → v19）", () => {
  it("舊商機變潛在、不補假紀錄，其他欄位與 updated_at 不變，重跑結果一樣", async () => {
    const workspace = uniqueWorkspace();
    const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(workspace));
    const result = await runInDurableObject(stub, (_instance, state) => {
      const sql = state.storage.sql as unknown as SqlExecutor;
      const tables = sql.exec("SELECT name FROM sqlite_master WHERE type = 'table'").toArray() as { name: string }[];
      for (const table of tables) {
        if (!table.name.startsWith("sqlite_")) sql.exec(`DROP TABLE "${table.name}"`);
      }

      migrate(sql, 18);
      sql.exec(
        `INSERT INTO deal (deal_id, brand_id, short_name, revision, created_at, updated_at)
         VALUES ('deal_old', 'brand_qinghe', '會員系統', 4, '2026-12-01T00:00:00.000Z', '2026-12-02T00:00:00.000Z')`,
      );
      const read = () =>
        sql.exec("SELECT deal_id, brand_id, short_name, revision, created_at, updated_at, stage FROM deal").toArray();
      const events = () => sql.exec("SELECT COUNT(*) AS n FROM deal_stage_change").one();

      const atLatest = migrate(sql);
      const upgraded = { rows: read(), events: events() };
      sql.exec("DELETE FROM schema_migration WHERE version = 19");
      const rerun = migrate(sql);
      return { atLatest, upgraded, rerun, again: { rows: read(), events: events() } };
    });

    expect(result.atLatest).toBe(SCHEMA_VERSION);
    expect(result.rerun).toBe(SCHEMA_VERSION);
    expect(result.upgraded.rows).toEqual([
      {
        deal_id: "deal_old",
        brand_id: "brand_qinghe",
        short_name: "會員系統",
        revision: 4,
        created_at: "2026-12-01T00:00:00.000Z",
        updated_at: "2026-12-02T00:00:00.000Z",
        stage: 1,
      },
    ]);
    expect(result.upgraded.events).toEqual({ n: 0 });
    expect(result.again).toEqual(result.upgraded);
  });
});
