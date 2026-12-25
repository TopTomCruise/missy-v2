import { expect, it } from "vitest";
import { env, runInDurableObject } from "cloudflare:test";
import { create } from "@bufbuild/protobuf";

import { PendingMailActionKind, PendingMailActionSchema } from "../../contract/gen/ts/missy/v2/brief_pb.js";
import { CreateWatchRequestSchema, WatchKind, WatchState } from "../../contract/gen/ts/missy/v2/watch_pb.js";
import { workspaceObjectName } from "../src/auth";
import { WorkspaceId } from "../src/ids";
import { applyPendingMailAction, recordJudgedMail } from "../src/mailStore";
import { migrate, type SqlExecutor } from "../src/migrations";
import { createOrMergeWatch, loadWatch } from "../src/watches";
import { uniqueWorkspace } from "./support";

const NOW = Date.parse("2026-12-25T10:00:00+08:00");

function insertContact(sql: SqlExecutor, contactId: string, name: string, title: string, email: string, brandId = "brand_a"): void {
  const iso = new Date(NOW).toISOString();
  sql.exec(
    "INSERT INTO contact (contact_id, name, email, email_norm, title, revision, state, created_at, updated_at) VALUES (?, ?, ?, ?, ?, 1, 1, ?, ?)",
    contactId,
    name,
    email,
    email.trim().toLowerCase(),
    title,
    iso,
    iso,
  );
  sql.exec("INSERT INTO contact_brand (contact_id, brand_id) VALUES (?, ?)", contactId, brandId);
}

async function withBrand<T>(work: (sql: SqlExecutor, ws: string) => T): Promise<T> {
  const ws = uniqueWorkspace();
  const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(workspaceObjectName(WorkspaceId.parse(ws)!)));
  return runInDurableObject(stub, (_i, state) => {
    const sql = state.storage.sql;
    migrate(sql);
    sql.exec("INSERT INTO brand (brand_id, display_name, revision, created_at, updated_at, listed) VALUES ('brand_a', '山霧美業', 1, '2026-12-01T00:00:00Z', '2026-12-01T00:00:00Z', 1)");
    return work(sql, ws);
  });
}

const mail = (id: string, senderName: string, senderEmail: string, offsetMs = 60_000) => ({
  id, threadId: `th_${id}`, senderEmail, senderName, subject: "回覆", body: "收到", receivedMs: NOW + offsetMs, ignorable: false,
});
const judged = (waitingForReply = false) => ({ isCustomer: true, brandId: "brand_a", waitingForReply, summary: "收到了" });

it("1. 對得到唯一有信箱的聯絡人：只盯該信箱，別人回信不觸發", async () => {
  const result = await withBrand((sql, ws) => {
    insertContact(sql, "c_lin", "林志明", "經理", "lin@mist.example");
    insertContact(sql, "c_chen", "陳助理", "助理", "chen@mist.example");
    const req = create(CreateWatchRequestSchema, { clientMutationId: "cm_1", brandId: "brand_a", kind: WatchKind.MAIL_REPLY, contactLabel: "林經理回信" });
    const created = createOrMergeWatch(sql, ws, req, NOW, true);
    expect(created.watch.contactId).toBe("c_lin");
    expect(created.watch.anySender).toBe(false);
    expect(created.watch.contactLabel).toBe("林經理回信");

    recordJudgedMail(sql, mail("m_1", "陳助理", "chen@mist.example"), judged(), [{ brandId: "brand_a", name: "陳助理" }], true);
    expect(loadWatch(sql, created.watch.watchId)!.state).toBe(WatchState.ACTIVE);

    recordJudgedMail(sql, mail("m_2", "林志明", "lin@mist.example", 120_000), judged(), [{ brandId: "brand_a", name: "林志明" }], true);
    return loadWatch(sql, created.watch.watchId)!;
  });
  expect(result.state).toBe(WatchState.TRIGGERED);
  expect(result.triggerTitle).toContain("林經理回信");
});

it("2. 對不到、或該位沒有信箱：盯這家任何人，觸發標題寫實際寄件人且不冒用林經理", async () => {
  const title = await withBrand((sql, ws) => {
    insertContact(sql, "c_chen", "陳助理", "助理", "chen@mist.example");
    const req = create(CreateWatchRequestSchema, { clientMutationId: "cm_1", brandId: "brand_a", kind: WatchKind.MAIL_REPLY, contactLabel: "林經理回信" });
    const created = createOrMergeWatch(sql, ws, req, NOW, true);
    expect(created.watch.contactId).toBe("");
    expect(created.watch.anySender).toBe(true);
    expect(created.note).toContain("這家任何人回信都會告訴你");
    recordJudgedMail(sql, mail("m_1", "陳助理", "chen@mist.example"), judged(), [{ brandId: "brand_a", name: "陳助理" }], true);
    return loadWatch(sql, created.watch.watchId)!.triggerTitle;
  });
  expect(title).not.toContain("林經理");
  expect(title).toContain("陳助理");

  const noEmailTitle = await withBrand((sql, ws) => {
    insertContact(sql, "c_lin", "林志明", "經理", "");
    const req = create(CreateWatchRequestSchema, { clientMutationId: "cm_1", brandId: "brand_a", kind: WatchKind.MAIL_REPLY, contactLabel: "林經理回信" });
    const created = createOrMergeWatch(sql, ws, req, NOW, true);
    expect(created.watch.contactId).toBe("");
    expect(created.watch.anySender).toBe(true);
    recordJudgedMail(sql, mail("m_1", "", "unknown@mist.example"), judged(), [], true);
    return loadWatch(sql, created.watch.watchId)!.triggerTitle;
  });
  expect(noEmailTitle).not.toContain("林經理");
  expect(noEmailTitle).toContain("unknown@mist.example");
});

it("3. 對到兩位以上：先盯任何人並回傳可選候選人", async () => {
  const candidates = await withBrand((sql, ws) => {
    insertContact(sql, "c_lin1", "林志明", "經理", "lin1@mist.example");
    insertContact(sql, "c_lin2", "林大華", "經理", "lin2@mist.example");
    const req = create(CreateWatchRequestSchema, { clientMutationId: "cm_1", brandId: "brand_a", kind: WatchKind.MAIL_REPLY, contactLabel: "林經理回信" });
    const created = createOrMergeWatch(sql, ws, req, NOW, true);
    expect(created.watch.contactId).toBe("");
    expect(created.watch.anySender).toBe(true);
    const parsed = JSON.parse(created.json) as { contactCandidates?: { contactId: string; name: string }[] };
    return parsed.contactCandidates ?? [];
  });
  expect(candidates.map((c) => c.contactId).sort()).toEqual(["c_lin1", "c_lin2"]);
});

it("4a. 盯的期間聯絡人信箱改了，跟著新的信箱走", async () => {
  const state = await withBrand((sql, ws) => {
    insertContact(sql, "c_lin", "林志明", "經理", "old@mist.example");
    const req = create(CreateWatchRequestSchema, { clientMutationId: "cm_1", brandId: "brand_a", kind: WatchKind.MAIL_REPLY, contactLabel: "林經理回信" });
    const created = createOrMergeWatch(sql, ws, req, NOW, true);
    sql.exec("UPDATE contact SET email = 'new@mist.example', email_norm = 'new@mist.example' WHERE contact_id = 'c_lin'");
    recordJudgedMail(sql, mail("m_1", "林志明", "old@mist.example"), judged(), [{ brandId: "brand_a", name: "林志明" }], true);
    expect(loadWatch(sql, created.watch.watchId)!.state).toBe(WatchState.ACTIVE);
    recordJudgedMail(sql, mail("m_2", "林志明", "new@mist.example", 120_000), judged(), [{ brandId: "brand_a", name: "林志明" }], true);
    return loadWatch(sql, created.watch.watchId)!.state;
  });
  expect(state).toBe(WatchState.TRIGGERED);
});

it("4b. 盯的期間聯絡人被刪，回到盯這家任何人且寫實際寄件人", async () => {
  const watch = await withBrand((sql, ws) => {
    insertContact(sql, "c_lin", "林志明", "經理", "lin@mist.example");
    const req = create(CreateWatchRequestSchema, { clientMutationId: "cm_1", brandId: "brand_a", kind: WatchKind.MAIL_REPLY, contactLabel: "林經理回信" });
    const created = createOrMergeWatch(sql, ws, req, NOW, true);
    sql.exec("UPDATE contact SET state = 2 WHERE contact_id = 'c_lin'");
    recordJudgedMail(sql, mail("m_1", "陳助理", "chen@mist.example"), judged(), [{ brandId: "brand_a", name: "陳助理" }], true);
    return loadWatch(sql, created.watch.watchId)!;
  });
  expect(watch.state).toBe(WatchState.TRIGGERED);
  expect(watch.triggerTitle).toContain("陳助理");
  expect(watch.triggerTitle).not.toContain("林經理");
});

it("5. 同一封信 triggerMailWatches 記下 triggerMailId（供手機去重避免響兩次）", async () => {
  const watch = await withBrand((sql, ws) => {
    insertContact(sql, "c_lin", "林志明", "經理", "lin@mist.example");
    const req = create(CreateWatchRequestSchema, { clientMutationId: "cm_1", brandId: "brand_a", kind: WatchKind.MAIL_REPLY, contactLabel: "林經理回信" });
    const created = createOrMergeWatch(sql, ws, req, NOW, true);
    recordJudgedMail(sql, mail("m_dedup", "林志明", "lin@mist.example"), judged(true), [{ brandId: "brand_a", name: "林志明" }], true);
    return loadWatch(sql, created.watch.watchId)!;
  });
  expect(watch.state).toBe(WatchState.TRIGGERED);
  expect(watch.triggerMailId).toBe("m_dedup");
});

it("6. 還沒存信箱的客戶回信，歸到品牌後要提醒", async () => {
  const state = await withBrand((sql, ws) => {
    const req = create(CreateWatchRequestSchema, { clientMutationId: "cm_1", brandId: "brand_a", kind: WatchKind.MAIL_REPLY });
    const created = createOrMergeWatch(sql, ws, req, NOW, true);
    recordJudgedMail(sql, mail("m_1", "林經理", "lin@mist.example"), judged(), [], false);
    expect(loadWatch(sql, created.watch.watchId)!.state).toBe(WatchState.ACTIVE);
    const action = create(PendingMailActionSchema, { kind: PendingMailActionKind.ASSIGN_BRAND, brandId: "brand_a" });
    applyPendingMailAction(sql, "m_1", action, NOW + 120_000, () => "brand_new");
    return loadWatch(sql, created.watch.watchId)!.state;
  });
  expect(state).toBe(WatchState.TRIGGERED);
});
