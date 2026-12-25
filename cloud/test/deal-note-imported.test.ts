/**
 * 票 #443：匯入名單寫進商機與往來的規則。階段是建立時的起始值；匯入的往來認得出來、
 * 算不出日期可以空著；整批復原只收回還沒人動過的。
 */
import { describe, expect, it } from "vitest";

import {
  BRAND_QINGHE,
  call,
  createDeal,
  makeApp,
  seedFixtureBrand,
  tokenFor,
  uniqueWorkspace,
  type DealJson,
  type DealSnapshotJson,
  type ReceiptJson,
  type TestApp,
} from "./support";

interface NoteJson {
  noteId: string;
  text: string;
  occurredOn?: string;
  imported?: boolean;
}
interface NoteResult {
  receipt: ReceiptJson;
  deal: DealJson;
  notes?: NoteJson[];
  createdNoteId?: string;
}

function mutation(workspace: string, entityId: string, clientMutationId: string, baseRevision = "0") {
  return { workspace_id: workspace, client_mutation_id: clientMutationId, entity_id: entityId, base_revision: baseRevision };
}

async function setup(app: TestApp = makeApp()) {
  const workspace = uniqueWorkspace();
  const token = await tokenFor(workspace);
  await seedFixtureBrand(workspace, BRAND_QINGHE);
  const open = async (clientMutationId: string, stage?: string, name = "禮盒案") => {
    const result = await call<{ receipt: ReceiptJson; deal: DealJson }>(app, "POST", `/v1/brands/${BRAND_QINGHE}/deals`, {
      token,
      json: {
        mutation: mutation(workspace, BRAND_QINGHE, clientMutationId),
        brand_id: BRAND_QINGHE,
        short_name: name,
        ...(stage === undefined ? {} : { stage }),
      },
    });
    expect(result.status).toBe(201);
    return result.body.deal;
  };
  const add = (dealId: string, clientMutationId: string, text: string, occurredOn: string, imported = true) =>
    call<NoteResult>(app, "POST", `/v1/deals/${dealId}/notes`, {
      token,
      json: { mutation: mutation(workspace, dealId, clientMutationId), text, occurred_on: occurredOn, imported },
    });
  const edit = (noteId: string, clientMutationId: string, text: string) =>
    call<NoteResult>(app, "POST", `/v1/notes/${noteId}/edits`, {
      token,
      json: { mutation: mutation(workspace, noteId, clientMutationId, "1"), text, occurred_on: "2026-12-10" },
    });
  const remove = (noteId: string, clientMutationId: string) =>
    call<NoteResult>(app, "POST", `/v1/notes/${noteId}/delete`, {
      token,
      json: { mutation: mutation(workspace, noteId, clientMutationId, "1") },
    });
  const undoNote = (noteId: string, as = token) => call<NoteResult & { noteId?: string }>(app, "POST", `/v1/notes/${noteId}/undo-create`, { token: as });
  const undoDeal = (dealId: string) => call(app, "POST", `/v1/deals/${dealId}/undo-create`, { token });
  const snapshot = async (dealId: string) => (await call<DealSnapshotJson>(app, "GET", `/v1/deals/${dealId}`, { token })).body;
  const notes = async (dealId: string) => ((await snapshot(dealId)).notes ?? []) as unknown as NoteJson[];
  return { app, workspace, token, open, add, edit, remove, undoNote, undoDeal, snapshot, notes };
}

async function added(result: Awaited<ReturnType<Awaited<ReturnType<typeof setup>>["add"]>>): Promise<string> {
  expect(result.status).toBe(200);
  const id = result.body.createdNoteId ?? "";
  expect(id).not.toBe("");
  return id;
}

describe("匯入的往來紀錄", () => {
  it("帶匯入記號；算不出日期可以空著；重送拿回同一個編號、不多一筆", async () => {
    const t = await setup();
    const deal = await t.open("cm_a");

    const first = await t.add(deal.dealId, "cm_n1", "上週聊過樣品", "");
    const replay = await t.add(deal.dealId, "cm_n1", "上週聊過樣品", "");

    expect(await added(replay)).toBe(await added(first));
    expect((await t.notes(deal.dealId)).map((note) => [note.text, note.occurredOn, note.imported])).toEqual([["上週聊過樣品", undefined, true]]);
  });

  it("自己手動記的沒有記號，日期照舊必填", async () => {
    const t = await setup();
    const deal = await t.open("cm_a");

    expect((await t.add(deal.dealId, "cm_n1", "沒日期", "", false)).status).toBe(400);
    await added(await t.add(deal.dealId, "cm_n2", "手動記的", "2026-12-10", false));

    expect((await t.notes(deal.dealId)).map((note) => note.imported)).toEqual([undefined]);
  });

  it("改過之後記號還在", async () => {
    const t = await setup();
    const deal = await t.open("cm_a");
    const noteId = await added(await t.add(deal.dealId, "cm_n1", "11/28 拜訪", "2026-11-28"));

    expect((await t.edit(noteId, "cm_e1", "11/28 拜訪，嫌貴")).status).toBe(200);

    expect((await t.notes(deal.dealId))[0]?.imported).toBe(true);
  });
});

describe("建立時帶階段", () => {
  it("直接是那一階、版本 1、不多一筆階段紀錄；沒帶照舊是潛在", async () => {
    const t = await setup();

    const talking = await t.open("cm_a", "DEAL_STAGE_NEGOTIATION");
    const plain = await t.open("cm_b", undefined, "官網案");

    expect([talking.stage, talking.revision, talking.stageHistory]).toEqual(["DEAL_STAGE_NEGOTIATION", "1", undefined]);
    expect(plain.stage).toBe("DEAL_STAGE_PROSPECT");
  });
});

describe("整批復原用的收回", () => {
  it("沒動過的匯入往來收得回來；重送同一份結果", async () => {
    const t = await setup();
    const deal = await t.open("cm_a", "DEAL_STAGE_PROPOSAL");
    const noteId = await added(await t.add(deal.dealId, "cm_n1", "11/28 拜訪", "2026-11-28"));

    const first = await t.undoNote(noteId);
    const replay = await t.undoNote(noteId);

    expect([first.status, replay.status]).toEqual([200, 200]);
    expect(replay.body.noteId).toBe(noteId);
    expect(await t.notes(deal.dealId)).toEqual([]);
    // 收回的不算「用過」：匯入開的商機可以一起收掉。
    expect((await t.undoDeal(deal.dealId)).status).toBe(200);
  });

  it("改過的、手動記的收不回；別人的帳號找不到", async () => {
    const t = await setup();
    const deal = await t.open("cm_a");
    const edited = await added(await t.add(deal.dealId, "cm_n1", "11/28 拜訪", "2026-11-28"));
    const manual = await added(await t.add(deal.dealId, "cm_n2", "我自己記的", "2026-12-10", false));
    await t.edit(edited, "cm_e1", "改過了");

    expect((await t.undoNote(edited)).status).toBe(409);
    expect((await t.undoNote(manual)).status).toBe(409);
    expect((await t.undoNote(edited, await tokenFor(uniqueWorkspace()))).status).toBe(404);
    expect(await t.notes(deal.dealId)).toHaveLength(2);
    expect((await t.undoDeal(deal.dealId)).status).toBe(409);
  });

  it("使用者自己記過又刪掉的商機算用過，不收掉", async () => {
    const t = await setup();
    const deal = await t.open("cm_a");
    const imported = await added(await t.add(deal.dealId, "cm_n1", "11/28 拜訪", "2026-11-28"));
    const manual = await added(await t.add(deal.dealId, "cm_n2", "我自己記的", "2026-12-10", false));
    await t.remove(manual, "cm_r1");
    await t.undoNote(imported);

    expect((await t.undoDeal(deal.dealId)).status).toBe(409);
  });

  it("一般建立的商機照舊收得回", async () => {
    const t = await setup();
    const deal = await createDeal(t.app, t.token, t.workspace, "cm_plain", "一般案");

    expect((await t.undoDeal(deal.dealId)).status).toBe(200);
  });
});
