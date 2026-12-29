import { env, runInDurableObject } from "cloudflare:test";
import { describe, expect, it } from "vitest";

import { migrate, SCHEMA_VERSION, type SqlExecutor } from "../src/migrations";
import { createFakeProviders } from "../src/providers/index";
import {
  BRAND_QINGHE,
  call,
  createDeal,
  createDraft,
  listAllDeals,
  makeApp,
  storageContains,
  tokenFor,
  uniqueWorkspace,
  type DealJson,
  type DealSnapshotJson,
  type DraftJson,
  type ReceiptJson,
  type TestApp,
} from "./support";

/** 票 #396：往來紀錄、品牌備註，以及往來時間軸要的資料。 */

interface NoteResultJson {
  receipt: ReceiptJson;
  deal: DealJson;
  notes?: NonNullable<DealSnapshotJson["notes"]>;
}

function mutation(workspace: string, entityId: string, clientMutationId: string, baseRevision = "0") {
  return { workspace_id: workspace, client_mutation_id: clientMutationId, entity_id: entityId, base_revision: baseRevision };
}

async function setup(app: TestApp = makeApp()) {
  const workspace = uniqueWorkspace();
  const token = await tokenFor(workspace);
  const deal = await createDeal(app, token, workspace, "cm_note_deal", "五店擴點");
  const add = (clientMutationId: string, text: string, occurredOn = "2026-12-10") =>
    call<NoteResultJson>(app, "POST", `/v1/deals/${deal.dealId}/notes`, {
      token,
      json: { mutation: mutation(workspace, deal.dealId, clientMutationId), text, occurred_on: occurredOn },
    });
  const edit = (noteId: string, clientMutationId: string, baseRevision: string, text: string, occurredOn = "2026-12-10") =>
    call<NoteResultJson>(app, "POST", `/v1/notes/${noteId}/edits`, {
      token,
      json: { mutation: mutation(workspace, noteId, clientMutationId, baseRevision), text, occurred_on: occurredOn },
    });
  const remove = (noteId: string, clientMutationId: string, baseRevision: string) =>
    call<NoteResultJson>(app, "POST", `/v1/notes/${noteId}/delete`, {
      token,
      json: { mutation: mutation(workspace, noteId, clientMutationId, baseRevision) },
    });
  const snapshot = async () => (await call<DealSnapshotJson>(app, "GET", `/v1/deals/${deal.dealId}`, { token })).body;
  return { app, workspace, token, deal, add, edit, remove, snapshot };
}

const texts = (notes: DealSnapshotJson["notes"]) => (notes ?? []).map((note) => [note.occurredOn, note.text, note.revision]);

describe("往來紀錄", () => {
  it("新增一筆：商機頁讀得到，清單帶最後紀錄日期，商機版本與更新時間不動", async () => {
    const { app, token, deal, add, snapshot } = await setup();

    const added = await add("cm_note_1", "電話確認下週報價");

    expect(added.status).toBe(200);
    expect(added.body.receipt.status).toBe("RECEIPT_STATUS_APPLIED");
    expect(texts(added.body.notes)).toEqual([["2026-12-10", "電話確認下週報價", "1"]]);
    expect(texts((await snapshot()).notes)).toEqual(texts(added.body.notes));
    const listed = (await listAllDeals(app, token)).deals[0]!;
    expect(listed.lastNoteOn).toBe("2026-12-10");
    expect(listed.notesRevision).toBe("1");
    expect(listed.revision).toBe(deal.revision);
    expect(listed.updatedAt).toBe(deal.updatedAt);
  });

  it("回應遺失後同一個編號重送：只記一筆", async () => {
    const { add, snapshot } = await setup();

    await add("cm_note_once", "只記一次");
    const replay = await add("cm_note_once", "只記一次");

    expect(replay.status).toBe(200);
    expect(replay.body.receipt.status).toBe("RECEIPT_STATUS_APPLIED");
    expect((await snapshot()).notes).toHaveLength(1);
    expect((await snapshot()).deal.notesRevision).toBe("1");
  });

  it("改內容與日期：版本加一，最後紀錄日期跟著重算", async () => {
    const { add, edit, snapshot } = await setup();
    await add("cm_note_old", "較早那筆", "2026-12-01");
    const added = await add("cm_note_new", "較新那筆", "2026-12-10");
    const noteId = added.body.notes!.find((note) => note.text === "較新那筆")!.noteId;

    const edited = await edit(noteId, "cm_note_edit", "1", "改過的內容", "2026-12-09");

    expect(edited.body.receipt.status).toBe("RECEIPT_STATUS_APPLIED");
    expect((await snapshot()).deal.lastNoteOn).toBe("2026-12-09");
    expect(texts((await snapshot()).notes)).toContainEqual(["2026-12-09", "改過的內容", "2"]);
    expect((await snapshot()).deal.notesRevision).toBe("3");
  });

  it("別台先改過：不蓋掉，回目前內容", async () => {
    const { add, edit, snapshot } = await setup();
    const noteId = (await add("cm_note_c", "原本")).body.notes![0]!.noteId;
    await edit(noteId, "cm_note_first", "1", "第一台改的");

    const late = await edit(noteId, "cm_note_second", "1", "第二台改的");

    expect(late.status).toBe(200);
    expect(late.body.receipt.status).toBe("RECEIPT_STATUS_CONFLICT");
    expect(texts(late.body.notes)).toEqual([["2026-12-10", "第一台改的", "2"]]);
    expect(texts((await snapshot()).notes)).toEqual(texts(late.body.notes));
  });

  it("刪除：資料庫不留那段文字，重送一樣成功", async () => {
    const { workspace, add, remove, snapshot } = await setup();
    const noteId = (await add("cm_note_d", "要刪掉的祕密內容")).body.notes![0]!.noteId;

    const removed = await remove(noteId, "cm_note_delete", "1");
    const replay = await remove(noteId, "cm_note_delete", "1");

    expect(removed.body.receipt.status).toBe("RECEIPT_STATUS_APPLIED");
    expect(replay.body.receipt).toEqual(removed.body.receipt);
    expect((await snapshot()).notes ?? []).toEqual([]);
    expect((await snapshot()).deal.lastNoteOn ?? "").toBe("");
    expect(await storageContains(workspace, "要刪掉的祕密內容")).toBe(false);
  });

  it("刪的時候別台剛改過：不刪", async () => {
    const { add, edit, remove, snapshot } = await setup();
    const noteId = (await add("cm_note_e", "原本")).body.notes![0]!.noteId;
    await edit(noteId, "cm_note_e_edit", "1", "別台改的");

    const late = await remove(noteId, "cm_note_e_delete", "1");

    expect(late.body.receipt.status).toBe("RECEIPT_STATUS_CONFLICT");
    expect(texts((await snapshot()).notes)).toEqual([["2026-12-10", "別台改的", "2"]]);
  });

  it.each([
    ["空白", "   ", "2026-12-10"],
    ["超過 1000 字", "字".repeat(1001), "2026-12-10"],
    ["日期格式不對", "內容", "12/10"],
    ["不存在的日期", "內容", "2026-02-30"],
    ["未來日期", "內容", "2999-01-01"],
  ])("%s回 400，什麼都不寫", async (_name, text, occurredOn) => {
    const { add, snapshot } = await setup();

    const result = await add("cm_note_bad", text, occurredOn);

    expect(result.status).toBe(400);
    expect((await snapshot()).notes ?? []).toEqual([]);
  });

  it("別的帳號讀不到也改不到：404", async () => {
    const owner = await setup();
    const noteId = (await owner.add("cm_note_owner", "別人看不到")).body.notes![0]!.noteId;
    const other = uniqueWorkspace("ws_other");
    const token = await tokenFor(other);
    const attempts = [
      ["POST", `/v1/deals/${owner.deal.dealId}/notes`, { mutation: mutation(other, owner.deal.dealId, "cm_x1"), text: "偷寫", occurred_on: "2026-12-10" }],
      ["POST", `/v1/notes/${noteId}/edits`, { mutation: mutation(other, noteId, "cm_x2", "1"), text: "偷改", occurred_on: "2026-12-10" }],
      ["POST", `/v1/notes/${noteId}/delete`, { mutation: mutation(other, noteId, "cm_x3", "1") }],
    ] as const;

    for (const [method, path, json] of attempts) {
      expect((await call(owner.app, method, path, { token, json })).status, path).toBe(404);
    }
    expect((await owner.snapshot()).notes).toHaveLength(1);
  });
});

describe("品牌備註", () => {
  async function brandSetup() {
    const base = await setup();
    const set = (clientMutationId: string, baseRevision: string, note: string, brandId = BRAND_QINGHE) =>
      call<{ receipt: ReceiptJson; brand: { note?: string; revision: string } }>(base.app, "POST", `/v1/brands/${brandId}/note`, {
        token: base.token,
        json: { mutation: mutation(base.workspace, brandId, clientMutationId, baseRevision), note },
      });
    const brand = async () =>
      (await call<{ brands: { brandId: string; note?: string; revision: string }[] }>(base.app, "GET", "/v1/brands", { token: base.token })).body.brands.find(
        (item) => item.brandId === BRAND_QINGHE,
      )!;
    return { ...base, set, brand };
  }

  it("寫入、讀回、清掉", async () => {
    const { set, brand } = await brandSetup();

    const written = await set("cm_brand_note", "1", "  採購要走比價，週五不接電話  ");

    expect(written.body.receipt.status).toBe("RECEIPT_STATUS_APPLIED");
    expect((await brand()).note).toBe("採購要走比價，週五不接電話");
    expect((await brand()).revision).toBe("2");
    await set("cm_brand_note_clear", "2", "");
    expect((await brand()).note ?? "").toBe("");
  });

  it("別台先改過（含改名）：不蓋掉，回目前內容", async () => {
    const { set, brand } = await brandSetup();
    await set("cm_brand_first", "1", "第一台寫的");

    const late = await set("cm_brand_second", "1", "第二台寫的");

    expect(late.body.receipt.status).toBe("RECEIPT_STATUS_CONFLICT");
    expect(late.body.receipt.conflicts[0]?.field).toBe("note");
    expect(late.body.brand.note).toBe("第一台寫的");
    expect((await brand()).note).toBe("第一台寫的");
  });

  it("寫一樣的內容不動版本；重送回同一份結果", async () => {
    const { set, brand } = await brandSetup();
    const first = await set("cm_brand_once", "1", "一樣的");
    const replay = await set("cm_brand_once", "1", "一樣的");
    await set("cm_brand_same", "2", "一樣的");

    expect(replay.body).toEqual(first.body);
    expect((await brand()).revision).toBe("2");
  });

  it("超過 1000 字回 400；別的帳號回 404", async () => {
    const { app, set, brand } = await brandSetup();

    expect((await set("cm_brand_long", "1", "字".repeat(1001))).status).toBe(400);
    const other = uniqueWorkspace("ws_other");
    const foreign = await call(app, "POST", `/v1/brands/${BRAND_QINGHE}/note`, {
      token: await tokenFor(other),
      json: { mutation: mutation(other, BRAND_QINGHE, "cm_brand_foreign", "1"), note: "偷寫" },
    });
    expect(foreign.status).toBe(404);
    expect((await brand()).note ?? "").toBe("");
  });
});

describe("往來時間軸要的資料", () => {
  it("商機頁帶按完成套用過的更新狀況，只列真的套用的項目", async () => {
    const { app, workspace, token, deal, snapshot } = await setup();
    const update = makeApp({
      providers: createFakeProviders({
        llm: {
          dealUpdate: () => ({
            items: [
              { kind: "add_fact", text: "本季先暫緩", quote: "本季先暫緩" },
              { kind: "add_fact", text: "原句不在輸入", quote: "要打八折" },
            ],
          }),
        },
      }),
    });
    const created = await call<{ suggestionId: string }>(update, "POST", `/v1/deals/${deal.dealId}/update-suggestions`, {
      token,
      json: { text: "林經理說本季先暫緩。", clientMutationId: "cm_tl_update" },
    });
    expect((await snapshot()).appliedUpdates ?? []).toEqual([]);

    await call(app, "POST", `/v1/deals/${deal.dealId}/update-suggestions/${created.body.suggestionId}/apply`, {
      token,
      json: { mutation: mutation(workspace, created.body.suggestionId, "cm_tl_apply") },
    });

    const applied = (await snapshot()).appliedUpdates ?? [];
    expect(applied.map((item) => item.suggestionId)).toEqual([created.body.suggestionId]);
    expect(applied[0]!.items?.map((item) => item.addFact?.text)).toEqual(["本季先暫緩"]);
    expect(applied[0]!.createdAt).toBeTruthy();
  });

  it("草稿帶這一場的開始時間（換手機沒有本機錄音時往來照它排）", async () => {
    const app = makeApp();
    const token = await tokenFor(uniqueWorkspace());

    const draft = await createDraft(app, token, "rec_timeline_when");

    expect(draft.occurredAt).toBe("2026-12-11T06:00:00Z");
    const read = await call<DraftJson>(app, "GET", `/v1/drafts/${draft.draftId}`, { token });
    expect(read.body.occurredAt).toBe("2026-12-11T06:00:00Z");
  });
});

describe("資料升級（v20）", () => {
  it("舊資料：紀錄是空的、備註是空字串、草稿開始時間用建立時間，重跑一樣", async () => {
    const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(uniqueWorkspace("ws_migrate20")));
    await runInDurableObject(stub, (_instance, state) => {
      const sql = state.storage.sql as unknown as SqlExecutor;
      for (const row of sql.exec("SELECT name FROM sqlite_master WHERE type = 'table'").toArray() as { name: string }[]) {
        if (!row.name.startsWith("_cf_") && !row.name.startsWith("sqlite_")) sql.exec(`DROP TABLE IF EXISTS "${row.name}"`);
      }
      migrate(sql, 19);
      sql.exec(
        `INSERT INTO deal (deal_id, brand_id, short_name, revision, created_at, updated_at) VALUES ('deal_old', 'brand_old', '舊商機', 3, '2026-01-01T00:00:00.000Z', '2026-02-02T00:00:00.000Z')`,
      );
      sql.exec(
        `INSERT INTO brand (brand_id, display_name, revision, created_at, updated_at, listed) VALUES ('brand_old', '舊品牌', 2, '2026-01-01T00:00:00.000Z', '2026-02-02T00:00:00.000Z', 1)`,
      );
      const before = JSON.stringify([sql.exec("SELECT * FROM deal").toArray(), sql.exec("SELECT * FROM brand").toArray()]);

      migrate(sql);
      sql.exec("DELETE FROM schema_migration WHERE version = 20");
      migrate(sql);

      const deal = sql.exec("SELECT * FROM deal").toArray()[0] as Record<string, unknown>;
      const brand = sql.exec("SELECT * FROM brand").toArray()[0] as Record<string, unknown>;
      expect(deal["notes_revision"]).toBe(0);
      expect(brand["note"]).toBe("");
      const { notes_revision: _n, stage_human: _h, stage_revision: _r, ...oldDeal } = deal;
      const { note: _m, ...oldBrand } = brand;
      expect(JSON.stringify([[oldDeal], [oldBrand]])).toBe(before);
      expect(sql.exec("SELECT COUNT(*) AS n FROM deal_note").toArray()[0]).toEqual({ n: 0 });
      expect((sql.exec("SELECT name FROM pragma_table_info('draft')").toArray() as { name: string }[]).map((c) => c.name)).toContain("started_at");
      expect(SCHEMA_VERSION).toBeGreaterThanOrEqual(20);
    });
  });
});
