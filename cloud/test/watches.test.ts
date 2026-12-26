import { describe, expect, it } from "vitest";
import { env, runInDurableObject } from "cloudflare:test";
import { create } from "@bufbuild/protobuf";

import { DealStage } from "../../contract/gen/ts/missy/v2/deal_pb.js";
import { GmailConnectionState } from "../../contract/gen/ts/missy/v2/gmail_pb.js";
import { CreateWatchRequestSchema, WatchKind, WatchState } from "../../contract/gen/ts/missy/v2/watch_pb.js";
import { workspaceObjectName } from "../src/auth";
import { runChatLookup } from "../src/chatDirectory";
import { parseWatchCreate } from "../src/chatWatches";
import { saveGmailConnectionRow } from "../src/gmailStore";
import { WorkspaceId } from "../src/ids";
import { recordJudgedMail } from "../src/mailStore";
import { migrate } from "../src/migrations";
import {
  addDays,
  createOrMergeWatch,
  evaluateTimeWatches,
  pendingWatchBriefNotices,
  watchDay,
} from "../src/watches";
import { call, makeApp, tokenFor, uniqueWorkspace } from "./support";

const DAY_MS = 86_400_000;
const BASE_NOW = Date.parse("2026-12-25T10:00:00+08:00");

async function seedBrandAndDeal(workspaceId: string, token: string, app: ReturnType<typeof makeApp>, brandName: string, dealName: string) {
  const bRes = await call<{ brandId: string; displayName: string }>(app, "POST", "/v1/brands", {
    token,
    json: { request_id: `req_b_${crypto.randomUUID().replaceAll("-", "")}`, display_name: brandName },
  });
  expect(bRes.status).toBe(201);
  const dRes = await call<{ dealId?: string; deal?: { dealId: string } }>(app, "POST", `/v1/brands/${bRes.body.brandId}/deals`, {
    token,
    json: {
      mutation: {
        workspaceId,
        clientMutationId: `cm_d_${crypto.randomUUID().replaceAll("-", "")}`,
        entityId: bRes.body.brandId,
      },
      brandId: bRes.body.brandId,
      shortName: dealName,
    },
  });
  expect([200, 201]).toContain(dRes.status);
  const dealId = dRes.body.dealId ?? dRes.body.deal?.dealId ?? "";
  expect(dealId).not.toBe("");
  return { brandId: bRes.body.brandId, dealId };
}

function makeDoStub(workspaceId: string) {
  const id = WorkspaceId.parse(workspaceId);
  if (id === null) throw new Error(`invalid workspaceId: ${workspaceId}`);
  return env.WORKSPACE.get(env.WORKSPACE.idFromName(workspaceObjectName(id)));
}

async function runWithSql<T>(stub: DurableObjectStub, work: (sql: Parameters<typeof migrate>[0]) => T): Promise<T> {
  return runInDurableObject(stub, (_instance, state) => work(state.storage.sql));
}

describe("幫我盯著（票 #434）雲端路由與規則", () => {
  it("建立、列出、合併重複、修改、停掉、復原與冪等重送", async () => {
    let now = BASE_NOW;
    const app = makeApp({ now: () => now });
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const { brandId, dealId } = await seedBrandAndDeal(workspace, token, app, "山霧美業", "會員系統");

    const cm1 = "cm_watch_create_1";
    const c1 = await call<{ watch: Record<string, unknown>; merged: boolean; note: string }>(app, "POST", "/v1/watches", {
      token,
      json: {
        clientMutationId: cm1,
        brandId,
        dealId,
        kind: "WATCH_KIND_QUIET_DAYS",
        quietDays: 3,
        reminderText: "問報價",
      },
    });
    expect(c1.status).toBe(200);
    expect(c1.body.merged ?? false).toBe(false);
    expect(c1.body.watch["expiresOn"]).toBe(addDays(watchDay(BASE_NOW), 30));
    expect(c1.body.watch["state"]).toBe("WATCH_STATE_ACTIVE");
    const watchId = String(c1.body.watch["watchId"]);

    // 重送同一個 clientMutationId：冪等回同結果、不重複建
    const replay = await call<{ watch: { watchId: string } }>(app, "POST", "/v1/watches", {
      token,
      json: {
        clientMutationId: cm1,
        brandId,
        dealId,
        kind: "WATCH_KIND_QUIET_DAYS",
        quietDays: 3,
        reminderText: "問報價",
      },
    });
    expect(replay.status).toBe(200);
    expect(replay.body.watch.watchId).toBe(watchId);

    // 同一家、同一條件再說一次：不重複，改成最新說的
    const c2 = await call<{ watch: { watchId: string; quietDays: number; reminderText: string }; merged: boolean }>(app, "POST", "/v1/watches", {
      token,
      json: {
        clientMutationId: "cm_watch_create_2",
        brandId,
        dealId,
        kind: "WATCH_KIND_QUIET_DAYS",
        quietDays: 5,
        reminderText: "改盯五天",
      },
    });
    expect(c2.status).toBe(200);
    expect(c2.body.merged).toBe(true);
    expect(c2.body.watch.watchId).toBe(watchId);
    expect(c2.body.watch.quietDays).toBe(5);
    expect(c2.body.watch.reminderText).toBe("改盯五天");

    // 列出只有 1 筆
    const list1 = await call<{ watches: { watchId: string }[] }>(app, "GET", "/v1/watches", { token });
    expect(list1.body.watches.map((w) => w.watchId)).toEqual([watchId]);

    // 修改（點卡片展開改天數）；版本落後會被拒
    const u1 = await call<{ quietDays: number }>(app, "POST", `/v1/watches/${watchId}/update`, {
      token,
      json: { clientMutationId: "cm_w_upd_1", baseRevision: "2", kind: "WATCH_KIND_QUIET_DAYS", quietDays: 7 },
    });
    expect(u1.status).toBe(200);
    expect(u1.body.quietDays).toBe(7);

    const stale = await call(app, "POST", `/v1/watches/${watchId}/update`, {
      token,
      json: { clientMutationId: "cm_w_upd_stale", baseRevision: "1", kind: "WATCH_KIND_QUIET_DAYS", quietDays: 14 },
    });
    expect(stale.status).toBe(409);

    // 停掉 → 不會因為時間到了而觸發；復原 → 又恢復 active
    const stopped = await call<{ state: string }>(app, "POST", `/v1/watches/${watchId}/stop`, {
      token,
      json: { clientMutationId: "cm_w_stop_1" },
    });
    expect(stopped.status).toBe(200);
    expect(stopped.body.state).toBe("WATCH_STATE_STOPPED");

    now = BASE_NOW + 10 * DAY_MS;
    const laterToken = await tokenFor(workspace, null, 86400 * 30);
    const listWhileStopped = await call<{ watches: unknown[] }>(app, "GET", "/v1/watches", { token: laterToken });
    expect(listWhileStopped.status).toBe(200);
    expect(listWhileStopped.body.watches ?? []).toEqual([]);

    const resumed = await call<{ state: string }>(app, "POST", `/v1/watches/${watchId}/resume`, {
      token: laterToken,
      json: { clientMutationId: "cm_w_resume_1" },
    });
    expect(resumed.status).toBe(200);
    expect(resumed.body.state).toBe("WATCH_STATE_ACTIVE");
  });

  it("時間類只響一次；剛建立就復原後不會再響；安靜時段指定時間會提示改到早上", async () => {
    let now = BASE_NOW;
    const app = makeApp({ now: () => now });
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const { brandId, dealId } = await seedBrandAndDeal(workspace, token, app, "晴禾選品", "門市導入");

    const wUndo = await call<{ watch: { watchId: string }; note: string }>(app, "POST", "/v1/watches", {
      token,
      json: {
        clientMutationId: "cm_undo_w",
        brandId,
        dealId,
        kind: "WATCH_KIND_AT_TIME",
        targetDate: "2026-12-26",
        timeOfDay: "10:00",
        reminderText: "問預算",
      },
    });
    expect(wUndo.body.note ?? "").toBe("");
    const undone = await call<{ state: string }>(app, "POST", `/v1/watches/${wUndo.body.watch.watchId}/undo-create`, {
      token,
      json: { clientMutationId: "cm_undo_do" },
    });
    expect(undone.status).toBe(200);
    expect(undone.body.state).toBe("WATCH_STATE_UNDONE");

    const wQuiet = await call<{ watch: { watchId: string; movedToMorning: boolean }; note: string }>(app, "POST", "/v1/watches", {
      token,
      json: {
        clientMutationId: "cm_quiet_t",
        brandId,
        dealId,
        kind: "WATCH_KIND_AT_TIME",
        targetDate: "2026-12-26",
        timeOfDay: "22:30",
        reminderText: "確認合同",
      },
    });
    expect(wQuiet.body.watch.movedToMorning).toBe(true);
    expect(wQuiet.body.note).toContain("7:30");

    const before = await call<{ watches: { watchId: string; state: string }[] }>(app, "GET", "/v1/watches", { token });
    expect(before.body.watches.find((w) => w.watchId === wQuiet.body.watch.watchId)?.state).toBe("WATCH_STATE_ACTIVE");
    expect(before.body.watches.find((w) => w.watchId === wUndo.body.watch.watchId)).toBeUndefined();

    now = Date.parse("2026-12-26T23:00:00+08:00");
    const afterToken = await tokenFor(workspace, null, 86400 * 30);
    const after = await call<{
      watches: { watchId: string; state: string; triggerBody: string; triggeredAtMs: string }[];
    }>(app, "GET", "/v1/watches", { token: afterToken });
    expect(after.status).toBe(200);
    const hit = after.body.watches.find((w) => w.watchId === wQuiet.body.watch.watchId)!;
    expect(hit.state).toBe("WATCH_STATE_TRIGGERED");
    expect(hit.triggerBody).toBe("確認合同");
    const firstTriggeredAt = hit.triggeredAtMs;

    now = Date.parse("2026-12-27T09:00:00+08:00");
    const againToken = await tokenFor(workspace, null, 86400 * 30);
    const again = await call<{ watches: { watchId: string; triggeredAtMs: string }[] }>(app, "GET", "/v1/watches", { token: againToken });
    expect(again.status).toBe(200);
    expect(again.body.watches.find((w) => w.watchId === wQuiet.body.watch.watchId)?.triggeredAtMs).toBe(firstTriggeredAt);
  });

  it("沒連 Gmail 說「三天沒回」改盯沒有新往來；沒給天數則直說不能盯", async () => {
    const app = makeApp({ now: () => BASE_NOW });
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const { brandId, dealId } = await seedBrandAndDeal(workspace, token, app, "小島餐飲", "POS 導入");

    const fallbackRes = await call<{ watch: { kind: string; fallbackFromMail: boolean; quietDays: number }; note: string }>(
      app,
      "POST",
      "/v1/watches",
      {
        token,
        json: {
          clientMutationId: "cm_fb_1",
          brandId,
          dealId,
          kind: "WATCH_KIND_MAIL_REPLY",
          quietDays: 3,
        },
      },
    );
    expect(fallbackRes.status).toBe(200);
    expect(fallbackRes.body.watch.kind).toBe("WATCH_KIND_QUIET_DAYS");
    expect(fallbackRes.body.watch.fallbackFromMail).toBe(true);
    expect(fallbackRes.body.watch.quietDays).toBe(3);
    expect(fallbackRes.body.note).toContain("還沒連 Gmail");

    const rejectRes = await call(app, "POST", "/v1/watches", {
      token,
      json: {
        clientMutationId: "cm_fb_2",
        brandId,
        dealId,
        kind: "WATCH_KIND_MAIL_REPLY",
      },
    });
    expect(rejectRes.status).toBe(400);
  });

  it("到期沒發生與商機結束會在早報各說一句，不另外響", async () => {
    const workspace = uniqueWorkspace();
    const stub = makeDoStub(workspace);
    const app = makeApp({ now: () => BASE_NOW });
    const token = await tokenFor(workspace);
    const a = await seedBrandAndDeal(workspace, token, app, "山霧美業", "案A");
    const b = await seedBrandAndDeal(workspace, token, app, "晴禾選品", "案B");

    await runWithSql(stub, (sql) => {
      migrate(sql);
      createOrMergeWatch(
        sql,
        workspace,
        create(CreateWatchRequestSchema, {
          clientMutationId: "cm_exp",
          brandId: a.brandId,
          dealId: a.dealId,
          kind: WatchKind.MEETING_CHANGED,
          expiresOn: "2026-12-26",
        }),
        BASE_NOW,
        true,
      );
      createOrMergeWatch(
        sql,
        workspace,
        create(CreateWatchRequestSchema, {
          clientMutationId: "cm_cls",
          brandId: b.brandId,
          dealId: b.dealId,
          kind: WatchKind.MEETING_CHANGED,
        }),
        BASE_NOW,
        true,
      );
      sql.exec("UPDATE deal SET stage = ? WHERE deal_id = ?", DealStage.WON, b.dealId);
    });

    const notices = await runWithSql(stub, (sql) => pendingWatchBriefNotices(sql, Date.parse("2026-12-27T07:30:00+08:00")));
    expect(notices.map((n) => ({ reason: n.reason, msg: n.message }))).toEqual([
      { reason: WatchState.EXPIRED, msg: "山霧美業盯到今天，沒有發生。" },
      { reason: WatchState.DEAL_CLOSED, msg: "晴禾選品商機已結束，已停止追蹤。" },
    ]);
  });

  it("事件類：來信寫入自動觸發回信追蹤；會議異動由手機上報且只觸發一次；跨帳號隔離", async () => {
    const app = makeApp({ now: () => BASE_NOW });
    const wsA = uniqueWorkspace();
    const wsB = uniqueWorkspace();
    const tokA = await tokenFor(wsA);
    const tokB = await tokenFor(wsB);
    const { brandId, dealId } = await seedBrandAndDeal(wsA, tokA, app, "小島餐飲", "POS 導入");
    const stubA = makeDoStub(wsA);

    const mailWatchId = await runWithSql(stubA, (sql) => {
      migrate(sql);
      saveGmailConnectionRow(sql, wsA, {
        state: GmailConnectionState.CONNECTED,
        googleAccountEmail: "tom@example.com",
        scopes: [],
        connectedAt: new Date(BASE_NOW).toISOString(),
        refreshTokenSealed: null,
        accessTokenSealed: null,
        accessTokenExpiresAt: null,
        clientMutationId: "cm_g_1",
      });
      sql.exec(
        "INSERT INTO contact (contact_id, name, email, email_norm, title, revision, state, created_at, updated_at) VALUES ('ct_1', '老闆', 'boss@island.example', 'boss@island.example', '', 1, 1, '2026-12-01T00:00:00Z', '2026-12-01T00:00:00Z')",
      );
      sql.exec("INSERT INTO contact_brand (contact_id, brand_id) VALUES ('ct_1', ?)", brandId);
      const res = createOrMergeWatch(
        sql,
        wsA,
        create(CreateWatchRequestSchema, {
          clientMutationId: "cm_mr",
          brandId,
          dealId,
          kind: WatchKind.MAIL_REPLY,
          contactLabel: "老闆回信",
        }),
        BASE_NOW,
        true,
      );
      recordJudgedMail(
        sql,
        {
          id: "msg_old",
          threadId: "th_old",
          senderEmail: "boss@island.example",
          senderName: "老闆",
          subject: "舊信",
          body: "之前的",
          receivedMs: BASE_NOW - 60_000,
          ignorable: false,
        },
        { isCustomer: true, brandId, waitingForReply: true, summary: "舊內容" },
        [{ brandId, name: "老闆" }],
        true,
      );
      return res.watch.watchId;
    });

    const afterOld = await call<{ watches: { watchId: string; state: string }[] }>(app, "GET", "/v1/watches", { token: tokA });
    expect(afterOld.body.watches.find((w) => w.watchId === mailWatchId)?.state).toBe("WATCH_STATE_ACTIVE");

    await runWithSql(stubA, (sql) => {
      recordJudgedMail(
        sql,
        {
          id: "msg_new",
          threadId: "th_new",
          senderEmail: "boss@island.example",
          senderName: "老闆",
          subject: "報價確認",
          body: "預算沒問題",
          receivedMs: BASE_NOW + 60_000,
          ignorable: false,
        },
        { isCustomer: true, brandId, waitingForReply: true, summary: "老闆說預算沒問題" },
        [{ brandId, name: "老闆" }],
        true,
      );
    });
    const afterNew = await call<{
      watches: { watchId: string; state: string; triggerTitle: string; triggerBody: string }[];
    }>(app, "GET", "/v1/watches", { token: tokA });
    const triggeredMail = afterNew.body.watches.find((w) => w.watchId === mailWatchId)!;
    expect(triggeredMail.state).toBe("WATCH_STATE_TRIGGERED");
    expect(triggeredMail.triggerTitle).toContain("小島餐飲");
    expect(triggeredMail.triggerBody).toBe("老闆說預算沒問題");

    const mtgRes = await call<{ watch: { watchId: string } }>(app, "POST", "/v1/watches", {
      token: tokA,
      json: { clientMutationId: "cm_mtg_w", brandId, dealId, kind: "WATCH_KIND_MEETING_CHANGED" },
    });
    const mtgId = mtgRes.body.watch.watchId;

    const bList = await call<{ watches: unknown[] }>(app, "GET", "/v1/watches", { token: tokB });
    expect(bList.body.watches ?? []).toEqual([]);
    const bTrig = await call(app, "POST", `/v1/watches/${mtgId}/trigger-meeting`, {
      token: tokB,
      json: { clientMutationId: "cm_b_trig", changeKind: "cancelled", changeSummary: "已取消" },
    });
    expect(bTrig.status).toBe(404);

    const aTrig = await call<{ state: string; triggerTitle: string; triggerBody: string }>(app, "POST", `/v1/watches/${mtgId}/trigger-meeting`, {
      token: tokA,
      json: { clientMutationId: "cm_a_trig", changeKind: "rescheduled", changeSummary: "改到 12/30 15:00" },
    });
    expect(aTrig.status).toBe(200);
    expect(aTrig.body.state).toBe("WATCH_STATE_TRIGGERED");
    expect(aTrig.body.triggerTitle).toBe("小島餐飲會議改時間");
    expect(aTrig.body.triggerBody).toBe("改到 12/30 15:00");

    const activeAfter = await runWithSql(stubA, (sql) => {
      evaluateTimeWatches(sql, BASE_NOW);
      return runChatLookup(sql, [{ brandId, displayName: "小島餐飲" }], { of: "watches", nowMs: BASE_NOW });
    });
    expect(activeAfter).toEqual([]);
  });

  it("chat parser 拒絕盯不了的條件並正確處理未連 Gmail 與安靜時段", () => {
    const ctx = {
      turns: [{ role: "user" as const, text: "盯一下" }],
      brands: [{ brandId: "brand_1", displayName: "山霧美業" }],
      now: new Date(BASE_NOW),
      gmailConnected: false,
    };
    const bad = parseWatchCreate({ kind: "stock_price" }, ctx, { brandId: "brand_1" }, undefined);
    expect(bad.ok).toBe(false);
    if (!bad.ok) expect(bad.reply).toContain("盯不了");

    const fb = parseWatchCreate(
      { kind: "quiet_days", quietDays: 3, askedNoReply: true },
      ctx,
      { brandId: "brand_1" },
      undefined,
    );
    expect(fb.ok).toBe(true);
    if (fb.ok) {
      expect(fb.action.fallbackFromMail).toBe(true);
      expect(fb.note).toContain("還沒連 Gmail");
    }

    const quiet = parseWatchCreate(
      { kind: "at_time", targetDate: "2026-12-26", timeOfDay: "23:00", reminderText: "看報價" },
      ctx,
      { brandId: "brand_1" },
      undefined,
    );
    expect(quiet.ok).toBe(true);
    if (quiet.ok) {
      expect(quiet.action.movedToMorning).toBe(true);
      expect(quiet.note).toContain("7:30");
    }
  });

  it("materializeChatPlan 支援用 brandCode 建立 meeting_changed（不用 target），並保留日期與時間語意", async () => {
    const { materializeChatPlan } = await import("../src/chatProtocol");
    const ctx = {
      turns: [{ role: "user" as const, text: "跟小島的會議改時間或取消就提醒我" }],
      brands: [
        { brandId: "brand_shanwu", displayName: "山霧美業" },
        { brandId: "brand_island", displayName: "小島餐飲" },
      ],
      now: new Date(BASE_NOW),
      gmailConnected: true,
    };
    const plan = materializeChatPlan(
      {
        reply: "",
        actions: [{ action: "watch.create", fields: { brandCode: "b2", kind: "meeting_changed" } }],
      },
      ctx,
      { queried: false, cards: 0 },
    );
    expect(plan).not.toBeNull();
    expect(plan!.actions).toHaveLength(1);
    const act = plan!.actions[0]!;
    expect(act.action).toBe("watch.create");
    if (act.action === "watch.create") {
      expect(act.brand).toEqual({ brandId: "brand_island" });
      expect(act.kind).toBe(WatchKind.MEETING_CHANGED);
    }
  });
});
