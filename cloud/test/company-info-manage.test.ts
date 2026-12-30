import { env, runDurableObjectAlarm, runInDurableObject } from "cloudflare:test";
import { describe, expect, it } from "vitest";

import { callTool, scriptedModel } from "./chat-model";
import { call, makeApp, storageContains, tokenFor, uniqueWorkspace, type TestApp } from "./support";

/** 票 #526：使用者管理公司資料（停用、開回、刪除、救回、30 天清除、待確認）。 */

interface ItemJson {
  infoId: string;
  category: string;
  content: string;
  state?: string;
  edited?: boolean;
  revision?: string;
  deletedAt?: string;
  reviewChoices?: { label: string; options: string[] }[];
}

interface Library {
  items?: ItemJson[];
  deleted?: ItemJson[];
}

const DAY_MS = 24 * 60 * 60_000;
let seq = 0;

/** `daysAgo` 讓這個 App 的時鐘停在幾天前（刪除時間由雲端決定）。 */
async function account(daysAgo = 0, workspace = uniqueWorkspace()) {
  const app = daysAgo === 0 ? makeApp() : makeApp({ now: () => Date.now() - daysAgo * DAY_MS });
  const token = await tokenFor(workspace);
  return { app, token, workspace };
}

const paste = (excerpt: string) => ({ kind: "COMPANY_INFO_SOURCE_KIND_PASTE", label: "貼上的文字", date: "2026-12-29", excerpt });

async function save(app: TestApp, token: string, items: readonly Record<string, unknown>[], id = `ci_${++seq}`) {
  const result = await call<{ saved?: ItemJson[]; skippedDuplicate?: number; skippedEdited?: number }>(app, "POST", "/v1/company-info/batch", {
    token,
    json: { client_mutation_id: id, items },
  });
  expect(result.status, JSON.stringify(result.body)).toBe(200);
  return result.body.saved ?? [];
}

const item = (category: string, content: string, extra: Record<string, unknown> = {}) => ({ category, content, source: paste(content), ...extra });

const change = (app: TestApp, token: string, target: ItemJson, action: string, id = `cis_${++seq}`) =>
  call<{ item?: ItemJson; error?: { code: string; message: string } }>(app, "POST", "/v1/company-info/state", {
    token,
    json: { client_mutation_id: id, info_id: target.infoId, base_revision: Number(target.revision ?? 1), action: `COMPANY_INFO_ACTION_${action}` },
  });

async function changed(app: TestApp, token: string, target: ItemJson, action: string): Promise<ItemJson> {
  const result = await change(app, token, target, action);
  expect(result.status, JSON.stringify(result.body)).toBe(200);
  return result.body.item!;
}

const update = (app: TestApp, token: string, target: ItemJson, content: string, id = `ciu_${++seq}`) =>
  call<{ item?: ItemJson }>(app, "POST", "/v1/company-info/update", {
    token,
    json: { client_mutation_id: id, info_id: target.infoId, base_revision: Number(target.revision ?? 1), category: target.category, content },
  });

async function library(app: TestApp, token: string): Promise<Required<Library>> {
  const result = await call<Library>(app, "GET", "/v1/company-info/library", { token });
  expect(result.status, JSON.stringify(result.body)).toBe(200);
  return { items: result.body.items ?? [], deleted: result.body.deleted ?? [] };
}

const active = async (app: TestApp, token: string): Promise<string[]> =>
  ((await call<Library>(app, "GET", "/v1/company-info", { token })).body.items ?? []).map((entry) => entry.content);

const search = async (app: TestApp, token: string, query: string): Promise<string[]> =>
  ((await call<Library>(app, "POST", "/v1/company-info/search", { token, json: { query, include_disabled: true } })).body.items ?? []).map(
    (entry) => entry.content,
  );

const PRICE = "SL-240 崁燈單價 1,450 元。";
const LEAD = "常備款下單後 14 天出貨。";

/**
 * 問一次產品問題。回傳模型這一輪看到的全部東西：查詢結果、對話歷史、系統提示。
 * 舊價格只要還在裡面任何一處，模型就可能拿它回答。
 */
async function ask(
  token: string,
  history: readonly { role: string; text: string; company_info_ids?: string[] }[] = [],
  question = "SL-240 多少錢？",
): Promise<{ found: string; raw: string }> {
  const model = scriptedModel(
    () => [callTool("search_company_info", { query: "SL-240 單價" })],
    () => [callTool("finish", { reply: "查好了。", actions: [], cards: [], options: [], points: [], companySources: [], companyNotFound: true })],
  );
  const result = await call(model.app, "POST", "/v1/chat/turns", {
    token,
    json: {
      request_id: `req_${++seq}`,
      messages: [...history, { role: "CHAT_ROLE_USER", text: question }],
      accepts_company_info: true,
    },
  });
  expect(result.status, JSON.stringify(result.body)).toBe(200);
  return { found: JSON.stringify(model.seen.at(-1)!.results), raw: model.seen.map((seen) => seen.raw).join("") };
}

describe("停用與開回（#526）", () => {
  it("停用後產品問題查不到，開回又查得到；內容一直留著", async () => {
    const { app, token } = await account();
    const [price] = await save(app, token, [item("價格", PRICE)]);
    expect((await ask(token)).found).toContain("1,450");

    const disabled = await changed(app, token, price!, "DISABLE");
    expect(disabled.state).toBe("COMPANY_INFO_STATE_DISABLED");
    expect((await ask(token)).found).not.toContain("1,450");
    expect(await active(app, token)).toEqual([]);
    expect((await library(app, token)).items.map((entry) => entry.content)).toEqual([PRICE]);

    const enabled = await changed(app, token, disabled, "ENABLE");
    expect(enabled.state).toBe("COMPANY_INFO_STATE_ACTIVE");
    expect((await ask(token)).found).toContain("1,450");
  });

  it("同一個 client_mutation_id 重送只生效一次；舊版號回 409 不蓋掉", async () => {
    const { app, token } = await account();
    const [price] = await save(app, token, [item("價格", PRICE)]);
    const first = await change(app, token, price!, "DISABLE", "cis_same");
    const again = await change(app, token, price!, "DISABLE", "cis_same");
    expect(again.body).toEqual(first.body);

    const stale = await change(app, token, price!, "DELETE");
    expect(stale.status).toBe(409);
    expect((await library(app, token)).items.map((entry) => entry.state)).toEqual(["COMPANY_INFO_STATE_DISABLED"]);
  });

  it("別的工作區看不到也改不了", async () => {
    const a = await account();
    const b = await account();
    const [price] = await save(a.app, a.token, [item("價格", PRICE)]);
    expect((await change(b.app, b.token, price!, "DELETE")).status).toBe(404);
    expect((await library(b.app, b.token)).items).toEqual([]);
    expect(await active(a.app, a.token)).toEqual([PRICE]);
  });
});

describe("刪除與救回（#526）", () => {
  it("刪除後問不到、列在最近刪除；救回後回到刪除前的狀態又查得到", async () => {
    const { app, token } = await account();
    const [price, lead] = await save(app, token, [item("價格", PRICE), item("交期", LEAD)]);
    const off = await changed(app, token, lead!, "DISABLE");

    const gone = await changed(app, token, price!, "DELETE");
    const goneLead = await changed(app, token, off, "DELETE");
    expect((await ask(token)).found).not.toContain("1,450");
    const deleted = await library(app, token);
    expect(deleted.items).toEqual([]);
    expect(deleted.deleted.map((entry) => entry.content).sort()).toEqual([PRICE, LEAD].sort());
    expect(deleted.deleted[0]!.deletedAt).toBeTruthy();

    expect((await changed(app, token, gone, "RESTORE")).state).toBe("COMPANY_INFO_STATE_ACTIVE");
    expect((await changed(app, token, goneLead, "RESTORE")).state).toBe("COMPANY_INFO_STATE_DISABLED");
    expect((await ask(token)).found).toContain("1,450");
    expect((await library(app, token)).deleted).toEqual([]);
    expect(await search(app, token, "SL-240")).toEqual([PRICE]);
  });

  it("對話卡「復原」掉的那批不會出現在最近刪除，也不能當成刪除救回", async () => {
    const { app, token } = await account();
    const [price] = await save(app, token, [item("價格", PRICE)]);
    await call(app, "POST", "/v1/company-info/undo", {
      token,
      json: { client_mutation_id: `ciundo_${++seq}`, items: [{ info_id: price!.infoId, base_revision: 1 }] },
    });
    expect((await library(app, token)).deleted).toEqual([]);
    expect((await change(app, token, { ...price!, revision: "2" }, "RESTORE")).status).toBe(404);
  });
});

describe("刪除滿 30 天真的清掉（#526）", () => {
  const stubOf = (workspace: string) => env.WORKSPACE.get(env.WORKSPACE.idFromName(workspace));

  it("過期的連回執裡的內容一起清掉；沒過期的、停用的、使用中的都不動", async () => {
    const old = await account(31);
    const now = await account(0, old.workspace);
    const recent = await account(29, old.workspace);
    const [expired, young, off, kept] = await save(old.app, old.token, [
      item("價格", "過期刪掉的機密單價 7,777 元。"),
      item("交期", "二十九天前刪掉的交期 9 天。"),
      item("保固", "停用中的保固 3 年。"),
      item("付款", "使用中的付款月結 30 天。"),
    ]);
    const edited = (await update(old.app, old.token, expired!, "過期刪掉的機密單價 8,888 元。")).body.item!;
    await changed(old.app, old.token, edited, "DELETE");
    await changed(recent.app, recent.token, young!, "DELETE");
    await changed(old.app, old.token, off!, "DISABLE");

    await runDurableObjectAlarm(stubOf(old.workspace));

    expect(await storageContains(old.workspace, "7,777")).toBe(false);
    expect(await storageContains(old.workspace, "8,888")).toBe(false);
    const after = await library(now.app, now.token);
    expect(after.deleted.map((entry) => entry.content)).toEqual(["二十九天前刪掉的交期 9 天。"]);
    expect(after.items.map((entry) => entry.content).sort()).toEqual(["停用中的保固 3 年。", kept!.content].sort());
    expect((await change(now.app, now.token, { ...expired!, revision: "3" }, "RESTORE")).status).toBe(404);
  });

  it("還沒清到以前，過期的就已經看不到也救不回", async () => {
    const old = await account(31);
    const now = await account(0, old.workspace);
    const [price] = await save(old.app, old.token, [item("價格", PRICE)]);
    const gone = await changed(old.app, old.token, price!, "DELETE");
    expect((await library(now.app, now.token)).deleted).toEqual([]);
    expect((await change(now.app, now.token, gone, "RESTORE")).status).toBe(404);
  });

  it("刪除時就排好 30 天後的清除，不靠使用者再打開", async () => {
    const { app, token, workspace } = await account();
    const [price] = await save(app, token, [item("價格", PRICE)]);
    await changed(app, token, price!, "DELETE");
    const alarm = await runInDurableObject(stubOf(workspace), (_instance, state) => state.storage.getAlarm());
    expect(alarm).not.toBeNull();
    expect(alarm!).toBeLessThanOrEqual(Date.now() + 30 * DAY_MS);
    expect(alarm!).toBeGreaterThan(Date.now() + 29 * DAY_MS);
  });
});

describe("來源讀不清楚的待確認（#526）", () => {
  const unclear = item("規格", "特殊色溫最小訂量 30 盞，交期約 21 天。", {
    needs_review: true,
    review_choices: [
      { label: "最小訂量", options: ["30 盞", "50 盞"] },
      { label: "交期", options: ["21 天", "24 天"] },
      { label: "壞掉的", options: ["內容裡沒有", "也沒有"] },
    ],
  });

  it("確認前回答不用、排最前面；改好內容後才用得到，再匯入同一份不蓋掉", async () => {
    const { app, token } = await account();
    await save(app, token, [item("價格", PRICE)]);
    const [saved] = await save(app, token, [unclear]);
    expect(saved!.state).toBe("COMPANY_INFO_STATE_REVIEW");
    expect(saved!.reviewChoices?.map((choice) => choice.label)).toEqual(["最小訂量", "交期"]);
    expect(await active(app, token)).toEqual([PRICE]);
    expect((await library(app, token)).items[0]!.infoId).toBe(saved!.infoId);

    const confirmed = (await update(app, token, saved!, "特殊色溫最小訂量 50 盞，交期約 24 天。")).body.item!;
    expect(confirmed.state).toBe("COMPANY_INFO_STATE_ACTIVE");
    expect(confirmed.reviewChoices ?? []).toEqual([]);
    expect(await active(app, token)).toContain("特殊色溫最小訂量 50 盞，交期約 24 天。");
    expect(await save(app, token, [unclear])).toEqual([]);
  });

  it("待確認的停用後開回，還是待確認", async () => {
    const { app, token } = await account();
    const [saved] = await save(app, token, [unclear]);
    const off = await changed(app, token, saved!, "DISABLE");
    expect((await changed(app, token, off, "ENABLE")).state).toBe("COMPANY_INFO_STATE_REVIEW");
  });
});

describe("管理頁搜尋（#526）", () => {
  it("照內容或來源的字篩，停用的也找得到", async () => {
    const { app, token } = await account();
    const [, lead] = await save(app, token, [
      { category: "價格", content: PRICE, source: { kind: "COMPANY_INFO_SOURCE_KIND_FILE", label: "型錄報價.pdf", ref: "第 3 頁" } },
      item("交期", LEAD),
    ]);
    await changed(app, token, lead!, "DISABLE");
    expect(await search(app, token, "型錄")).toEqual([PRICE]);
    expect(await search(app, token, "單")).toEqual(expect.arrayContaining([PRICE, LEAD]));
    expect(await search(app, token, "出貨")).toEqual([LEAD]);
    expect(await search(app, token, "海外")).toEqual([]);
  });
});

describe("停用或刪除後，舊對話裡的內容也不給模型（#526）", () => {
  const pasted = `幫我記下來：${PRICE}`;

  it("貼過那段話、引用過它的回答，停用後都不在模型看到的內容裡；開回又回來", async () => {
    const { app, token } = await account();
    const [price] = await save(app, token, [{ category: "價格", content: PRICE, source: paste(pasted) }]);
    const history = [
      { role: "CHAT_ROLE_USER", text: pasted, company_info_ids: [price!.infoId] },
      { role: "CHAT_ROLE_MISSY", text: "一支一千四百五十塊（SL240 報價甲）。", company_info_ids: [price!.infoId] },
      { role: "CHAT_ROLE_USER", text: "陳經理下週要來" },
    ];
    const before = await ask(token, history);
    expect(before.raw).toContain("1,450");
    expect(before.raw).toContain("報價甲");

    const off = await changed(app, token, price!, "DISABLE");
    const after = await ask(token, history);
    expect(after.raw).not.toContain("1,450");
    expect(after.raw).not.toContain("報價甲");
    expect(after.raw).toContain("陳經理下週要來");

    const gone = await changed(app, token, await changed(app, token, off, "ENABLE"), "DELETE");
    expect((await ask(token, history)).raw).not.toContain("1,450");
    await changed(app, token, gone, "RESTORE");
    expect((await ask(token, history)).raw).toContain("1,450");
  });

  it("舊手機沒帶編號：那段貼過的原文一樣拿掉", async () => {
    const { app, token } = await account();
    const [price] = await save(app, token, [{ category: "價格", content: PRICE, source: paste(pasted) }]);
    await changed(app, token, price!, "DELETE");
    const after = await ask(token, [{ role: "CHAT_ROLE_USER", text: pasted }]);
    expect(after.raw).not.toContain("1,450");
  });

  it("這次打的那句話永遠保留", async () => {
    const { app, token } = await account();
    const [price] = await save(app, token, [item("價格", PRICE)]);
    await changed(app, token, price!, "DELETE");
    expect((await ask(token, [], PRICE)).raw).toContain("1,450");
  });
});
