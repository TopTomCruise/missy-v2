import { env, runInDurableObject } from "cloudflare:test";
import { beforeEach, describe, expect, it } from "vitest";

import { migrate, SCHEMA_VERSION, type SqlExecutor } from "../src/migrations";
import { createFakeProviders } from "../src/providers";
import {
  call,
  createDeal,
  makeApp,
  resetGlobalUsage,
  tokenFor,
  uniqueWorkspace,
  type ReceiptJson,
} from "./support";

/** 票 #412：預期成交日。自己填、清除、4 秒復原，以及「更新狀況」建議按完成才改。 */

interface CloseJson {
  date?: string;
  origin?: string;
  basis?: { suggestionId?: string; quote?: string; occurredAt?: string };
  revision?: string;
}
interface CloseResultJson {
  receipt: ReceiptJson;
  expectedClose?: CloseJson;
}
interface SuggestionJson {
  suggestionId: string;
  status: string;
  items?: { setExpectedClose?: { date: string; quote: string; baseRevision?: string } }[];
}
interface ApplyJson {
  items: { applied?: boolean; reason?: string }[];
  expectedClose?: CloseJson;
}

async function setup(modelItems: () => unknown[] = () => []) {
  const workspace = uniqueWorkspace();
  const token = await tokenFor(workspace);
  const app = makeApp({ providers: createFakeProviders({ llm: { dealUpdate: () => ({ items: modelItems() }) } }) });
  const deal = await createDeal(app, token, workspace, "cm_close_deal", "五店擴點");
  const read = async (): Promise<CloseJson> =>
    (await call<{ expectedClose?: CloseJson }>(app, "GET", `/v1/deals/${deal.dealId}`, { token })).body.expectedClose ?? {};
  const mutation = (id: string, base: number) => ({
    workspace_id: workspace,
    client_mutation_id: id,
    entity_id: deal.dealId,
    base_revision: String(base),
  });
  const set = (date: string, base: number, id: string) =>
    call<CloseResultJson>(app, "POST", `/v1/deals/${deal.dealId}/expected-close`, { token, json: { mutation: mutation(id, base), date } });
  const undo = (base: number, id: string) =>
    call<CloseResultJson>(app, "POST", `/v1/deals/${deal.dealId}/expected-close/undo`, { token, json: { mutation: mutation(id, base) } });
  const suggest = async (text: string, id: string) =>
    (await call<SuggestionJson>(app, "POST", `/v1/deals/${deal.dealId}/update-suggestions`, { token, json: { text, clientMutationId: id } })).body;
  const apply = (suggestionId: string, id: string) =>
    call<ApplyJson>(app, "POST", `/v1/deals/${deal.dealId}/update-suggestions/${suggestionId}/apply`, {
      token,
      json: { mutation: { workspace_id: workspace, client_mutation_id: id, entity_id: suggestionId, base_revision: "0" } },
    });
  return { app, workspace, token, deal, read, set, undo, suggest, apply };
}

const QUOTE = "預計 2030 年 1 月 30 日簽約";
const closeItem = () => [{ kind: "set_expected_close", date: "2030-01-30", quote: QUOTE }];

describe("預期成交日", () => {
  beforeEach(resetGlobalUsage);

  it("沒填是空的；自己填的記你定的", async () => {
    const { read, set } = await setup();
    expect(await read()).toEqual({});

    const saved = await set("2030-03-01", 0, "cm_close_set");

    expect(saved.body.receipt.status).toBe("RECEIPT_STATUS_APPLIED");
    expect(await read()).toEqual({ date: "2030-03-01", origin: "EXPECTED_CLOSE_ORIGIN_HUMAN", revision: "1" });
  });

  it("兩台同時改：後到的不蓋掉，回目前最新的", async () => {
    const { read, set } = await setup();
    await set("2030-03-01", 0, "cm_close_a");

    const late = await set("2030-05-01", 0, "cm_close_b");

    expect(late.body.receipt.status).toBe("RECEIPT_STATUS_CONFLICT");
    expect(late.body.expectedClose?.date).toBe("2030-03-01");
    expect((await read()).date).toBe("2030-03-01");
  });

  it("清除後復原回到原本那一版的內容；再復原一次不動", async () => {
    const { read, set, undo } = await setup();
    await set("2030-03-01", 0, "cm_close_set");
    await set("", 1, "cm_close_clear");
    expect(await read()).toEqual({ revision: "2" });

    const undone = await undo(2, "cm_close_undo");

    expect(undone.body.receipt.status).toBe("RECEIPT_STATUS_APPLIED");
    expect(await read()).toEqual({ date: "2030-03-01", origin: "EXPECTED_CLOSE_ORIGIN_HUMAN", revision: "3" });
    expect((await undo(3, "cm_close_undo_again")).body.receipt.status).toBe("RECEIPT_STATUS_CONFLICT");
  });

  it("別台改過之後按復原：不撤別人的", async () => {
    const { read, set, undo } = await setup();
    await set("2030-03-01", 0, "cm_close_set");
    await set("2030-04-01", 1, "cm_close_other");

    const late = await undo(1, "cm_close_late_undo");

    expect(late.body.receipt.status).toBe("RECEIPT_STATUS_CONFLICT");
    expect((await read()).date).toBe("2030-04-01");
  });

  it("同一個送出編號重送只改一次", async () => {
    const { read, set } = await setup();
    const first = await set("2030-03-01", 0, "cm_close_same");
    const again = await set("2030-03-01", 0, "cm_close_same");

    expect(again.body).toEqual(first.body);
    expect((await read()).revision).toBe("1");
  });

  it("日期格式不對回 400；別的帳號回 404", async () => {
    const { app, deal, set } = await setup();
    expect((await set("2030-02-30", 0, "cm_close_bad")).status).toBe(400);
    expect((await set("下個月", 0, "cm_close_bad_2")).status).toBe(400);

    const other = uniqueWorkspace();
    const result = await call(app, "POST", `/v1/deals/${deal.dealId}/expected-close`, {
      token: await tokenFor(other),
      json: { mutation: { workspace_id: other, client_mutation_id: "cm_close_x", entity_id: deal.dealId, base_revision: "0" }, date: "2030-03-01" },
    });
    expect(result.status).toBe(404);
  });

  it("填了日期的商機不能當成剛建立的收掉", async () => {
    const { app, token, deal, set } = await setup();
    await set("2030-03-01", 0, "cm_close_set");

    const undone = await call(app, "POST", `/v1/deals/${deal.dealId}/undo-create`, { token });

    expect(undone.status).toBe(409);
  });
});

describe("更新狀況建議預期成交日", () => {
  beforeEach(resetGlobalUsage);

  it("多列一項、按完成前不改；完成後是你定的，帶那句話", async () => {
    const { read, suggest, apply } = await setup(closeItem);

    const suggestion = await suggest(`客戶說${QUOTE}`, "cm_close_suggest");

    expect(suggestion.items).toEqual([{ setExpectedClose: { date: "2030-01-30", quote: QUOTE } }]);
    expect(await read()).toEqual({});

    const applied = await apply(suggestion.suggestionId, "cm_close_apply");

    expect(applied.body.items[0]?.applied).toBe(true);
    expect(applied.body.expectedClose).toEqual(await read());
    expect(await read()).toMatchObject({
      date: "2030-01-30",
      origin: "EXPECTED_CLOSE_ORIGIN_HUMAN",
      basis: { suggestionId: suggestion.suggestionId, quote: QUOTE },
      revision: "1",
    });
  });

  it("建議出來後你先自己改了：那一項不套用", async () => {
    const { read, set, suggest, apply } = await setup(closeItem);
    const suggestion = await suggest(`客戶說${QUOTE}`, "cm_close_suggest");
    await set("2030-06-01", 0, "cm_close_hand");

    const applied = await apply(suggestion.suggestionId, "cm_close_apply");

    expect(applied.body.items[0]).toMatchObject({ reason: "DEAL_UPDATE_APPLY_SKIP_REASON_TARGET_CHANGED" });
    expect((await read()).date).toBe("2030-06-01");
  });

  it("建議出來後案子成交了：那一項不套用", async () => {
    const { app, token, workspace, deal, read, suggest, apply } = await setup(closeItem);
    const suggestion = await suggest(`客戶說${QUOTE}`, "cm_close_suggest");
    const moved = await call(app, "POST", `/v1/deals/${deal.dealId}/stage`, {
      token,
      json: {
        mutation: { workspace_id: workspace, client_mutation_id: "cm_close_won", entity_id: deal.dealId, base_revision: deal.revision },
        stage: "DEAL_STAGE_WON",
      },
    });
    expect(moved.status).toBe(200);

    const applied = await apply(suggestion.suggestionId, "cm_close_apply");

    expect(applied.body.items[0]).toMatchObject({ reason: "DEAL_UPDATE_APPLY_SKIP_REASON_TARGET_CHANGED" });
    expect(await read()).toEqual({});
  });

  it("清除過的同一句話不再提；有新的話才提", async () => {
    let quote = QUOTE;
    const { set, suggest, apply } = await setup(() => [{ kind: "set_expected_close", date: "2030-01-30", quote }]);
    const first = await suggest(`客戶說${QUOTE}`, "cm_close_first");
    await apply(first.suggestionId, "cm_close_apply");
    await set("", 1, "cm_close_clear");

    expect((await suggest(`客戶說${QUOTE}。`, "cm_close_again")).items ?? []).toEqual([]);

    quote = "董事會通過，1 月 30 日簽";
    expect((await suggest(quote, "cm_close_new")).items).toHaveLength(1);
  });

  it("清除後按復原：那句話不算清除過", async () => {
    const { set, undo, suggest, apply } = await setup(closeItem);
    const first = await suggest(`客戶說${QUOTE}`, "cm_close_first");
    await apply(first.suggestionId, "cm_close_apply");
    await set("", 1, "cm_close_clear");
    await undo(2, "cm_close_undo");
    await set("2030-02-15", 3, "cm_close_move");

    expect((await suggest(`客戶說${QUOTE}`, "cm_close_again")).items).toHaveLength(1);
  });

  it("已經過去的日期、和你定的一樣的日期、清單外的格式：丟掉那一項", async () => {
    let date = "2020-01-30";
    const { set, suggest } = await setup(() => [{ kind: "set_expected_close", date, quote: QUOTE }]);
    expect((await suggest(`客戶說${QUOTE}`, "cm_close_past")).items ?? []).toEqual([]);

    await set("2030-01-30", 0, "cm_close_set");
    date = "2030-01-30";
    expect((await suggest(`客戶說${QUOTE}`, "cm_close_same_day")).items ?? []).toEqual([]);

    date = "1 月底";
    expect((await suggest(`客戶說${QUOTE}`, "cm_close_vague")).items ?? []).toEqual([]);
  });

  it("已成交或未成交的商機不建議", async () => {
    const { app, token, workspace, deal, suggest } = await setup(closeItem);
    await call(app, "POST", `/v1/deals/${deal.dealId}/stage`, {
      token,
      json: {
        mutation: { workspace_id: workspace, client_mutation_id: "cm_close_won", entity_id: deal.dealId, base_revision: deal.revision },
        stage: "DEAL_STAGE_WON",
      },
    });

    expect((await suggest(`客戶說${QUOTE}`, "cm_close_after_won")).items ?? []).toEqual([]);
  });
});

describe("預期成交日升級（v21 → v22）", () => {
  it("舊商機是未填，其他欄位與 updated_at 不變，重跑結果一樣", async () => {
    const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(uniqueWorkspace()));
    const result = await runInDurableObject(stub, (_instance, state) => {
      const sql = state.storage.sql as unknown as SqlExecutor;
      const tables = sql.exec("SELECT name FROM sqlite_master WHERE type = 'table'").toArray() as { name: string }[];
      for (const table of tables) if (!table.name.startsWith("sqlite_")) sql.exec(`DROP TABLE "${table.name}"`);
      migrate(sql, 21);
      sql.exec(
        `INSERT INTO deal (deal_id, brand_id, short_name, revision, created_at, updated_at)
         VALUES ('deal_old', 'brand_qinghe', '會員系統', 4, '2026-12-01T00:00:00.000Z', '2026-12-02T00:00:00.000Z')`,
      );
      const read = () => sql.exec("SELECT deal_id, revision, updated_at FROM deal").toArray();
      const closes = () => sql.exec("SELECT COUNT(*) AS n FROM deal_expected_close").one();
      const atLatest = migrate(sql);
      const upgraded = { rows: read(), closes: closes() };
      sql.exec("DELETE FROM schema_migration WHERE version = 22");
      const rerun = migrate(sql);
      return { atLatest, upgraded, rerun, again: { rows: read(), closes: closes() } };
    });

    expect(result.atLatest).toBe(SCHEMA_VERSION);
    expect(result.rerun).toBe(SCHEMA_VERSION);
    expect(result.upgraded).toEqual({ rows: [{ deal_id: "deal_old", revision: 4, updated_at: "2026-12-02T00:00:00.000Z" }], closes: { n: 0 } });
    expect(result.again).toEqual(result.upgraded);
  });
});
