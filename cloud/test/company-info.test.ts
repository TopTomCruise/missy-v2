import { describe, expect, it } from "vitest";

import { call, makeApp, tokenFor, uniqueWorkspace, type TestApp } from "./support";

/** 票 #463：公司資料的讀寫、搜尋、去重、改過不被蓋掉、復原與工作區隔離。 */

interface SourceJson {
  kind?: string;
  label?: string;
  ref?: string;
  date?: string;
  excerpt?: string;
}

interface ItemJson {
  infoId: string;
  category: string;
  content: string;
  source?: SourceJson;
  state?: string;
  edited?: boolean;
  revision?: string | number;
  updatedAt?: string;
}

interface DraftJson {
  category: string;
  content: string;
  source?: SourceJson;
}

interface BatchResultJson {
  saved?: ItemJson[];
  skippedDuplicate?: number;
  skippedEdited?: number;
  error?: { code: string; message: string };
}

let seq = 0;

async function account() {
  const app = makeApp();
  const token = await tokenFor(uniqueWorkspace());
  return { app, token };
}

const pasteSource = (excerpt = ""): SourceJson => ({
  kind: "COMPANY_INFO_SOURCE_KIND_PASTE",
  label: "貼上的文字",
  ref: "",
  date: "2026-12-29",
  excerpt,
});

const saveBatch = (app: TestApp, token: string, items: readonly DraftJson[], id = `ci_${++seq}`) =>
  call<BatchResultJson>(app, "POST", "/v1/company-info/batch", {
    token,
    json: { client_mutation_id: id, items },
  });

const updateItem = (
  app: TestApp,
  token: string,
  infoId: string,
  baseRevision: string | number,
  category: string,
  content: string,
  id = `ciu_${++seq}`,
) =>
  call<{ item?: ItemJson; previousCategory?: string; previousContent?: string; error?: { code: string; message: string } }>(
    app,
    "POST",
    "/v1/company-info/update",
    {
      token,
      json: { client_mutation_id: id, info_id: infoId, base_revision: Number(baseRevision), category, content },
    },
  );

const undoBatch = (app: TestApp, token: string, items: readonly { infoId: string; baseRevision: string | number }[], id = `ciundo_${++seq}`) =>
  call<{ deletedIds?: string[]; error?: { code: string; message: string } }>(app, "POST", "/v1/company-info/undo", {
    token,
    json: {
      client_mutation_id: id,
      items: items.map((item) => ({ info_id: item.infoId, base_revision: Number(item.baseRevision) })),
    },
  });

const list = (app: TestApp, token: string, query = "", includeDisabled = false) =>
  query === "" && !includeDisabled
    ? call<{ items?: ItemJson[]; total?: number }>(app, "GET", "/v1/company-info", { token })
    : call<{ items?: ItemJson[]; total?: number }>(app, "POST", "/v1/company-info/search", {
        token,
        json: { query, include_disabled: includeDisabled },
      });

describe("公司資料 CRUD、搜尋與保護規則（#463）", () => {
  it("新增一批後讀得到來源與狀態，同一個 client_mutation_id 重送冪等", async () => {
    const { app, token } = await account();
    const empty = await list(app, token);
    expect(empty.status, JSON.stringify(empty.body)).toBe(200);
    expect(empty.body.items ?? []).toEqual([]);

    const batch = [
      { category: "價格", content: "SL-240 崁燈單價 1,450 元，附電源驅動器。", source: pasteSource("SL-240 崁燈單價 1,450 元") },
      { category: "交期", content: "常備款下單後 14 天出貨。", source: pasteSource("常備款下單後 14 天出貨。") },
    ];
    const first = await saveBatch(app, token, batch, "ci_same");
    expect(first.status, JSON.stringify(first.body)).toBe(200);
    expect(first.body.saved?.length).toBe(2);
    expect(first.body.saved?.[0]?.source?.kind).toBe("COMPANY_INFO_SOURCE_KIND_PASTE");
    expect(first.body.saved?.[0]?.source?.label).toBe("貼上的文字");
    expect(first.body.saved?.[0]?.edited ?? false).toBe(false);
    expect(first.body.saved?.[0]?.state).toBe("COMPANY_INFO_STATE_ACTIVE");

    const replay = await saveBatch(app, token, batch, "ci_same");
    expect(replay.status).toBe(200);
    expect(replay.body).toEqual(first.body);
    expect((await list(app, token)).body.items?.length).toBe(2);
  });

  it("繁體中文短詞與產品代碼（含大小寫、去連字號、全形）都找得到", async () => {
    const { app, token } = await account();
    await saveBatch(app, token, [
      { category: "價格", content: "SL-240 崁燈單價 1,450 元；附電源驅動器。", source: pasteSource() },
      { category: "保固", content: "核心驅動模組保固 3 年，燈具本體保固 2 年。", source: pasteSource() },
      { category: "年約", content: "年約滿 50 盞享 85 折，MOQ 為 10 盞。", source: pasteSource() },
      { category: "交期", content: "臺灣本島常備款下單後 14 天出貨。", source: pasteSource() },
    ]);

    expect((await list(app, token, "SL-240")).body.items?.map((item) => item.category)).toContain("價格");
    expect((await list(app, token, "sl240")).body.items?.map((item) => item.category)).toContain("價格");
    expect((await list(app, token, "ＳＬ－２４０")).body.items?.map((item) => item.category)).toContain("價格");
    expect((await list(app, token, "保固")).body.items?.map((item) => item.category)[0]).toBe("保固");
    expect((await list(app, token, "年約")).body.items?.map((item) => item.category)[0]).toBe("年約");
    expect((await list(app, token, "MOQ")).body.items?.map((item) => item.category)[0]).toBe("年約");
    expect((await list(app, token, "台灣")).body.items?.map((item) => item.category)[0]).toBe("交期");
    expect((await list(app, token, "不存在的產品ZX-999")).body.items ?? []).toEqual([]);
  });

  it("重複匯入會略過；使用者改過後再匯入舊文字不會被蓋掉也不會多一筆", async () => {
    const { app, token } = await account();
    const first = await saveBatch(app, token, [
      { category: "價格", content: "SL-240 崁燈單價 1,450 元。", source: pasteSource() },
    ]);
    const item = first.body.saved![0]!;

    const dup = await saveBatch(app, token, [
      { category: "價格", content: "SL-240 崁燈單價 1,450 元。", source: pasteSource() },
    ]);
    expect(dup.body.saved ?? []).toEqual([]);
    expect(dup.body.skippedDuplicate).toBe(1);

    const edited = await updateItem(app, token, item.infoId, item.revision ?? 1, "價格", "SL-240 崁燈單價 1,380 元（特惠）。");
    expect(edited.status).toBe(200);
    expect(edited.body.item?.edited).toBe(true);
    expect(edited.body.previousContent).toBe("SL-240 崁燈單價 1,450 元。");

    const reimportOld = await saveBatch(app, token, [
      { category: "價格", content: "SL-240 崁燈單價 1,450 元。", source: pasteSource() },
      { category: "交期", content: "常備款下單後 14 天出貨。", source: pasteSource() },
    ]);
    expect(reimportOld.body.skippedEdited).toBe(1);
    expect(reimportOld.body.saved?.length).toBe(1);
    expect(reimportOld.body.saved?.[0]?.category).toBe("交期");

    const all = (await list(app, token)).body.items ?? [];
    expect(all.length).toBe(2);
    expect(all.find((entry) => entry.infoId === item.infoId)?.content).toBe("SL-240 崁燈單價 1,380 元（特惠）。");
  });

  it("改內容帶錯的 base_revision 回 409 不蓋掉別處的新內容", async () => {
    const { app, token } = await account();
    const first = await saveBatch(app, token, [{ category: "價格", content: "A 型單價 100 元。", source: pasteSource() }]);
    const item = first.body.saved![0]!;

    await updateItem(app, token, item.infoId, item.revision ?? 1, "價格", "A 型單價 120 元。");
    const stale = await updateItem(app, token, item.infoId, item.revision ?? 1, "價格", "A 型單價 90 元。");
    expect(stale.status).toBe(409);
    expect((await list(app, token)).body.items?.[0]?.content).toBe("A 型單價 120 元。");
  });

  it("復原整批新增：沒改過就清除且可重新貼上；其中一則改過就整批 409 不蓋掉", async () => {
    const { app, token } = await account();
    const batch = await saveBatch(app, token, [
      { category: "價格", content: "B-100 單價 500 元。", source: pasteSource() },
      { category: "保固", content: "B-100 保固 1 年。", source: pasteSource() },
    ]);
    const [first, second] = batch.body.saved!;

    const undone = await undoBatch(app, token, [
      { infoId: first!.infoId, baseRevision: first!.revision ?? 1 },
      { infoId: second!.infoId, baseRevision: second!.revision ?? 1 },
    ]);
    expect(undone.status).toBe(200);
    expect((await list(app, token)).body.items ?? []).toEqual([]);

    // 復原後再貼同樣內容可以重新存進來。
    const again = await saveBatch(app, token, [{ category: "價格", content: "B-100 單價 500 元。", source: pasteSource() }]);
    expect(again.body.saved?.length).toBe(1);
    const saved = again.body.saved![0]!;

    await updateItem(app, token, saved.infoId, saved.revision ?? 1, "價格", "B-100 單價 480 元。");
    const conflictUndo = await undoBatch(app, token, [{ infoId: saved.infoId, baseRevision: saved.revision ?? 1 }]);
    expect(conflictUndo.status).toBe(409);
    expect((await list(app, token)).body.items?.[0]?.content).toBe("B-100 單價 480 元。");
  });

  it("不同工作區互不可見，也不能改或復原別人的資料", async () => {
    const a = await account();
    const b = await account();
    const savedA = await saveBatch(a.app, a.token, [{ category: "價格", content: "秘密型號 X-9 單價 9,999 元。", source: pasteSource() }]);
    const itemA = savedA.body.saved![0]!;

    expect((await list(b.app, b.token)).body.items ?? []).toEqual([]);
    expect((await list(b.app, b.token, "X-9")).body.items ?? []).toEqual([]);
    const tamperUpdate = await updateItem(b.app, b.token, itemA.infoId, itemA.revision ?? 1, "價格", "偷改");
    expect(tamperUpdate.status).toBe(404);
    const tamperUndo = await undoBatch(b.app, b.token, [{ infoId: itemA.infoId, baseRevision: itemA.revision ?? 1 }]);
    expect(tamperUndo.status).toBe(404);
    expect((await list(a.app, a.token)).body.items?.[0]?.content).toBe("秘密型號 X-9 單價 9,999 元。");
  });
});
