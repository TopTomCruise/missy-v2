import { env, runInDurableObject } from "cloudflare:test";
import { beforeEach, describe, expect, it } from "vitest";

import { migrate, SCHEMA_VERSION, type SqlExecutor } from "../src/migrations";
import {
  call,
  createDeal,
  makeApp,
  resetGlobalUsage,
  tokenFor,
  uniqueWorkspace,
  type ReceiptJson,
} from "./support";

/** 票 #413：商機頁的「推進」。勾的與填的存雲端，逐項帶版本；忽略過的階段建議也記在雲端。 */

interface TermJson {
  date?: string;
  text?: string;
  paymentTerms?: { option?: string; days?: number; other?: string };
  paymentMethod?: string;
}
interface EntryJson {
  itemId: string;
  done?: boolean;
  note?: string;
  value?: TermJson;
  revision?: string;
  recordedAt?: string;
}
interface ProgressJson {
  revision?: string;
  entries?: EntryJson[];
  dismissedItemIds?: string[];
}
interface ResultJson {
  receipt: ReceiptJson;
  progress?: ProgressJson;
}

const APPLIED = "RECEIPT_STATUS_APPLIED";
const CONFLICT = "RECEIPT_STATUS_CONFLICT";

async function setup() {
  const workspace = uniqueWorkspace();
  const token = await tokenFor(workspace);
  const app = makeApp();
  const deal = await createDeal(app, token, workspace, "cm_prog_deal", "五店擴點");
  let count = 0;
  const mutation = (base: number, clientMutationId = `cm_prog_${(count += 1)}`) => ({
    workspace_id: workspace,
    client_mutation_id: clientMutationId,
    entity_id: deal.dealId,
    base_revision: String(base),
  });
  const read = async (): Promise<ProgressJson> =>
    (await call<{ progress?: ProgressJson }>(app, "GET", `/v1/deals/${deal.dealId}`, { token })).body.progress ?? {};
  const entry = async (itemId: string) => (await read()).entries?.find((item) => item.itemId === itemId);
  const post = (path: string, json: unknown, as = token) =>
    call<ResultJson>(app, "POST", `/v1/deals/${deal.dealId}/progress${path}`, { token: as, json });
  const write = (itemId: string, change: Record<string, unknown>, base = 0, id?: string) =>
    post("", { mutation: mutation(base, id), item_id: itemId, ...change });
  const check = (itemId: string, done: boolean, base = 0, note = "") => write(itemId, { check: { done, note } }, base);
  const term = (itemId: string, value: TermJson | Record<string, unknown>, base = 0) => write(itemId, { term: value }, base);
  const clear = (itemId: string, base: number) => write(itemId, { clear: true }, base);
  const dismiss = (ids: string[]) => post("/dismiss-suggestion", { mutation: mutation(0), completed_item_ids: ids });
  return { workspace, token, app, deal, mutation, read, entry, post, write, check, term, clear, dismiss };
}

describe("推進清單：勾選與填值", () => {
  beforeEach(resetGlobalUsage);

  it("勾完成加一句備註：讀得回來，帶版本與時間", async () => {
    const { check, read } = await setup();

    const result = await check("cross_department_briefing", true, 0, "  行銷和門市都到了 ");

    expect(result.status).toBe(200);
    expect(result.body.receipt).toMatchObject({ status: APPLIED, revision: "1" });
    expect((await read()).entries).toEqual([
      { itemId: "cross_department_briefing", done: true, note: "行銷和門市都到了", revision: "1", recordedAt: expect.any(String) as string },
    ]);
    expect(result.body.progress).toEqual(await read());
  });

  it("取消勾選：備註一起清掉，版本前進", async () => {
    const { check, entry } = await setup();
    await check("negotiation_outcome", true, 0, "折扣談定");

    await check("negotiation_outcome", false, 1, "折扣談定");

    expect(await entry("negotiation_outcome")).toEqual({
      itemId: "negotiation_outcome",
      revision: "2",
      recordedAt: expect.any(String) as string,
    });
  });

  it("各種條件填值：日期、文字、付款條件、付款方式", async () => {
    const { term, entry } = await setup();

    await term("signing_date", { date: "2027-01-15" });
    await term("seal_process_timeline", { text: " 法務看兩週 " });
    await term("payment_terms", { payment_terms: { option: "DEAL_PAYMENT_TERMS_OPTION_ACCEPTANCE_THEN_DAYS", days: 0 } });
    await term("payment_method", { payment_method: "DEAL_PAYMENT_METHOD_OPTION_CHEQUE" });

    expect((await entry("signing_date"))?.value).toEqual({ date: "2027-01-15" });
    expect((await entry("seal_process_timeline"))?.value).toEqual({ text: "法務看兩週" });
    expect((await entry("payment_terms"))?.value).toEqual({
      paymentTerms: { option: "DEAL_PAYMENT_TERMS_OPTION_ACCEPTANCE_THEN_DAYS", days: 0 },
    });
    expect((await entry("payment_method"))?.value).toEqual({ paymentMethod: "DEAL_PAYMENT_METHOD_OPTION_CHEQUE" });
  });

  it("清掉條件的值：這一列留著、沒有值", async () => {
    const { term, clear, entry } = await setup();
    await term("launch_date", { date: "2027-03-01" });

    expect((await clear("launch_date", 1)).body.receipt.status).toBe(APPLIED);

    expect(await entry("launch_date")).toEqual({ itemId: "launch_date", revision: "2", recordedAt: expect.any(String) as string });
  });

  it("填一樣的值：版本不動", async () => {
    const { term, entry } = await setup();
    await term("signing_date", { date: "2027-01-15" });

    const again = await term("signing_date", { date: "2027-01-15" }, 1);

    expect(again.body.receipt).toMatchObject({ status: APPLIED, revision: "1" });
    expect((await entry("signing_date"))?.revision).toBe("1");
  });

  it("兩台同時改同一項：後到的不蓋掉，回目前的值", async () => {
    const { term, entry } = await setup();
    await term("signing_date", { date: "2027-01-15" });

    const late = await term("signing_date", { date: "2027-02-01" }, 0);

    expect(late.body.receipt.status).toBe(CONFLICT);
    expect(late.body.progress?.entries?.[0]?.value).toEqual({ date: "2027-01-15" });
    expect((await entry("signing_date"))?.value).toEqual({ date: "2027-01-15" });
  });

  it("兩台改不同項目：互相不擋", async () => {
    const { check, term, read } = await setup();

    const first = await check("cross_department_briefing", true);
    const second = await term("signing_date", { date: "2027-01-15" });

    expect([first.body.receipt.status, second.body.receipt.status]).toEqual([APPLIED, APPLIED]);
    expect((await read()).revision).toBe("2");
  });

  it("同一個編號重送：同一份結果、不寫第二次；換操作重用是 409", async () => {
    const { write, read, post, mutation } = await setup();
    const first = await write("contract_signed_back", { check: { done: true } }, 0, "cm_prog_same");

    const again = await write("contract_signed_back", { check: { done: true } }, 0, "cm_prog_same");

    expect(again.body).toEqual(first.body);
    expect((await read()).revision).toBe("1");
    const reused = await post("/dismiss-suggestion", {
      mutation: mutation(0, "cm_prog_same"),
      completed_item_ids: ["contract_signed_back"],
    });
    expect(reused.status).toBe(409);
  });

  it("收不了的寫入一律 400，什麼都不寫", async () => {
    const { check, term, clear, read, post, mutation } = await setup();
    const options = (option: string, extra: Record<string, unknown> = {}) => ({
      payment_terms: { option: `DEAL_PAYMENT_TERMS_OPTION_${option}`, ...extra },
    });
    const bad = [
      () => check("no_such_item", true),
      () => check("identify_pain", true),
      () => check("first_sales_meeting", true),
      () => check("signing_date", true),
      () => term("cross_department_briefing", { text: "x" }),
      () => clear("cross_department_briefing", 0),
      () => check("cross_department_briefing", true, 0, "字".repeat(101)),
      () => term("signing_date", { text: "下週" }),
      () => term("signing_date", { date: "2027-02-30" }),
      () => term("seal_process_timeline", { text: "   " }),
      () => term("seal_process_timeline", { text: "字".repeat(201) }),
      () => term("payment_method", { payment_method: "DEAL_PAYMENT_METHOD_OPTION_UNSPECIFIED" }),
      () => term("payment_terms", options("UNSPECIFIED")),
      () => term("payment_terms", options("PREPAID", { days: 30 })),
      () => term("payment_terms", options("INVOICE_THEN_DAYS")),
      () => term("payment_terms", options("INVOICE_THEN_DAYS", { days: 366 })),
      () => term("payment_terms", options("OTHER")),
      () => term("payment_terms", options("OTHER", { other: "字".repeat(201) })),
      () => post("", { mutation: mutation(0), item_id: "signing_date" }),
      () => post("/dismiss-suggestion", { mutation: mutation(0), completed_item_ids: [] }),
      () => post("/dismiss-suggestion", { mutation: mutation(0), completed_item_ids: ["no_such_item"] }),
    ];

    for (const [index, attempt] of bad.entries()) expect((await attempt()).status, String(index)).toBe(400);

    expect(await read()).toEqual({});
  });

  it("退回前一階：勾過的留著", async () => {
    const { app, token, deal, mutation, check, read } = await setup();
    await check("negotiation_outcome", true);
    const move = async (stage: string, base: number) =>
      (await call<{ receipt: ReceiptJson }>(app, "POST", `/v1/deals/${deal.dealId}/stage`, { token, json: { mutation: mutation(base), stage } }))
        .body.receipt.status;
    expect(await move("DEAL_STAGE_NEGOTIATION", 1)).toBe(APPLIED);

    expect(await move("DEAL_STAGE_PROSPECT", 2)).toBe(APPLIED);

    expect((await read()).entries?.map((item) => [item.itemId, item.done])).toEqual([["negotiation_outcome", true]]);
  });

  it("別的帳號讀寫都是 404", async () => {
    const { post, mutation } = await setup();
    const strangerWorkspace = uniqueWorkspace();
    const stranger = await tokenFor(strangerWorkspace);
    const theirs = { ...mutation(0), workspace_id: strangerWorkspace };

    const set = await post("", { mutation: theirs, item_id: "signing_date", term: { date: "2027-01-15" } }, stranger);
    const ignored = await post("/dismiss-suggestion", { mutation: { ...theirs, client_mutation_id: "cm_prog_stranger" }, completed_item_ids: ["signing_date"] }, stranger);

    expect([set.status, ignored.status]).toEqual([404, 404]);
  });

  it("動過推進的商機不能用「復原建立」收掉", async () => {
    const { app, token, deal, check } = await setup();
    await check("cross_department_briefing", true);

    const undone = await call(app, "POST", `/v1/deals/${deal.dealId}/undo-create`, { token });

    expect(undone.status).toBe(409);
  });
});

describe("忽略過的階段建議", () => {
  beforeEach(resetGlobalUsage);

  it("記下當下完成的項目", async () => {
    const { dismiss, read } = await setup();

    const result = await dismiss(["first_sales_meeting", "cross_department_briefing"]);

    expect(result.body.receipt.status).toBe(APPLIED);
    expect((await read()).dismissedItemIds).toEqual(["first_sales_meeting", "cross_department_briefing"]);
  });

  it("之後多完成一項沒記過的：忽略紀錄作廢", async () => {
    const { dismiss, check, term, read } = await setup();
    await dismiss(["cross_department_briefing"]);

    await check("negotiation_outcome", true);

    expect((await read()).dismissedItemIds).toBeUndefined();
    await dismiss(["negotiation_outcome"]);
    await term("signing_date", { date: "2027-01-15" });
    expect((await read()).dismissedItemIds).toBeUndefined();
  });

  it("記過的項目取消又勾回來：從紀錄拿掉，再完成就再提", async () => {
    const { check, dismiss, read } = await setup();
    await check("cross_department_briefing", true);
    await check("negotiation_outcome", true);
    await dismiss(["cross_department_briefing", "negotiation_outcome"]);

    await check("negotiation_outcome", false, 1);
    expect((await read()).dismissedItemIds).toEqual(["cross_department_briefing"]);

    await check("negotiation_outcome", true, 2);
    expect((await read()).dismissedItemIds).toBeUndefined();
  });

  it("改備註或改同一項已完成的值：紀錄照舊", async () => {
    const { check, term, dismiss, read } = await setup();
    await check("cross_department_briefing", true);
    await term("signing_date", { date: "2027-01-15" });
    await dismiss(["cross_department_briefing", "signing_date"]);

    await check("cross_department_briefing", true, 1, "補一句");
    await term("signing_date", { date: "2027-02-01" }, 1);

    expect((await read()).dismissedItemIds).toEqual(["cross_department_briefing", "signing_date"]);
  });
});

describe("推進清單升級（v23 → v24）", () => {
  it("舊資料不變、updated_at 不變，重跑一樣", async () => {
    const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(uniqueWorkspace()));
    const result = await runInDurableObject(stub, (_instance, state) => {
      const sql = state.storage.sql as unknown as SqlExecutor;
      const tables = sql.exec("SELECT name FROM sqlite_master WHERE type = 'table'").toArray() as { name: string }[];
      for (const table of tables) if (!table.name.startsWith("sqlite_")) sql.exec(`DROP TABLE "${table.name}"`);
      migrate(sql, 23);
      sql.exec(
        `INSERT INTO deal (deal_id, brand_id, short_name, revision, created_at, updated_at, stage)
         VALUES ('deal_old', 'brand_old', '舊商機', 3, '2026-12-01T00:00:00.000Z', '2026-12-02T00:00:00.000Z', 2)`,
      );
      const read = () => sql.exec("SELECT * FROM deal").toArray();
      const before = read();
      const atLatest = migrate(sql);
      const upgraded = read();
      sql.exec("DELETE FROM schema_migration WHERE version = 24");
      const rerun = migrate(sql);
      return { atLatest, rerun, before, upgraded, again: read() };
    });

    expect(result.atLatest).toBe(SCHEMA_VERSION);
    expect(result.rerun).toBe(SCHEMA_VERSION);
    expect(SCHEMA_VERSION).toBeGreaterThanOrEqual(24);
    expect(result.upgraded).toEqual(result.before);
    expect(result.again).toEqual(result.before);
  });
});

describe("推進清單：完成日期只在「未完成 → 完成」時記（V0 S-117）", () => {
  beforeEach(resetGlobalUsage);

  const ITEM = "cross_department_briefing";
  const TICKED = "2026-12-10T02:00:00.000Z";

  /** 勾好一項，並把完成時間改成以前的某一天。 */
  async function tickedEarlier() {
    const context = await setup();
    await context.check(ITEM, true);
    const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(context.workspace));
    await runInDurableObject(stub, (_instance, state) => {
      state.storage.sql.exec("UPDATE deal_progress SET recorded_at = ? WHERE deal_id = ?", TICKED, context.deal.dealId);
    });
    const recordedAt = async () => new Date((await context.entry(ITEM))?.recordedAt ?? 0).toISOString();
    return { ...context, recordedAt };
  }

  it("事後補一句備註：還是當初勾的那天", async () => {
    const { check, entry, recordedAt } = await tickedEarlier();

    const noted = await check(ITEM, true, 1, "行銷也到了");

    expect(noted.body.receipt.status).toBe(APPLIED);
    expect((await entry(ITEM))?.note).toBe("行銷也到了");
    expect(await recordedAt()).toBe(TICKED);
  });

  it("取消後按復原：回到當初勾的那天", async () => {
    const { check, write, entry, recordedAt } = await tickedEarlier();
    await check(ITEM, false, 1);

    const undone = await write(ITEM, { check: { done: true, note: "", restore: true } }, 2);

    expect(undone.body.receipt.status).toBe(APPLIED);
    expect((await entry(ITEM))?.done).toBe(true);
    expect(await recordedAt()).toBe(TICKED);
  });

  it("取消後過一陣子自己再勾一次：記新的日期", async () => {
    const { check, recordedAt } = await tickedEarlier();
    await check(ITEM, false, 1);

    await check(ITEM, true, 2);

    expect(await recordedAt()).not.toBe(TICKED);
  });
});
