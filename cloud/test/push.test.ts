import { beforeEach, describe, expect, it, vi } from "vitest";
import { env, runInDurableObject } from "cloudflare:test";

import { TranscriptionFailure } from "../../contract/gen/ts/missy/v2/transcription_pb.js";
import { createFakeProviders, type FakeProviders, type Providers } from "../src/providers/index";
import { createFakePushClient, type FakePushClient } from "../src/providers/fcm";
import { doorbellOpaqueId } from "../src/push";
import { WorkspaceId } from "../src/ids";
import { call, makeApp, pullTranscription, quotaUsage, resetGlobalUsage, runWorkspaceAlarm, storageContains, tokenFor, uniqueWorkspace, type TestApp } from "./support";

const RECORDING = "rec_doorbell_20261228";
const opaque = (workspace: string, recordingId: string) => doorbellOpaqueId(WorkspaceId.trust(workspace), recordingId);
const SECRET = "林經理-晴禾選品-九萬八-逐字稿機密";
const DRAFT_HEADERS = {
  "x-recording-started-at": String(Date.parse("2026-12-28T06:00:00.000Z")),
  "x-timezone": "Asia/Taipei",
  "x-duration-ms": "600000",
  "x-segment-count": "1",
  "x-brand-id": "brand_qinghe",
};

function segmentHeaders(index = 0) {
  return {
    "x-local-digest": `sha256_push_${index}`,
    "x-segment-start-ms": String(index * 600_000),
    "x-segment-end-ms": String(index * 600_000 + 600_000),
    ...DRAFT_HEADERS,
  };
}

async function upload(app: TestApp, token: string, recordingId = RECORDING) {
  const result = await call(app, "PUT", `/v1/recordings/${recordingId}/segments/0`, {
    token,
    raw: new TextEncoder().encode("fake-audio"),
    headers: segmentHeaders(0),
  });
  expect(result.status).toBe(202);
}

async function register(app: TestApp, token: string, pushToken: string) {
  const result = await call<{ device: { workspaceId: string; deviceId: string }; revokeToken: string }>(app, "PUT", "/v1/push/devices", {
    token,
    json: { token: pushToken },
  });
  expect(result.status).toBe(200);
  expect(result.body.revokeToken).toMatch(/^prv_ws[A-Za-z0-9_-]+\.[0-9a-f]{64}$/);
  return result;
}

function pushApp(options: { sttTranscript?: string } = {}): { app: TestApp; push: FakePushClient; providers: FakeProviders } {
  const base = createFakeProviders(options.sttTranscript === undefined ? {} : { stt: { transcript: options.sttTranscript } });
  const push = createFakePushClient();
  const providers: Providers = { ...base, push };
  return { app: makeApp({ providers }), push, providers: { ...base, push } };
}

describe("草稿完成後 FCM 無內容門鈴（票 #487）", () => {
  beforeEach(resetGlobalUsage);

  it("草稿就緒時對已登記裝置送一則門鈴：payload 只有事件類型與不透明編號，重跑 alarm 不重送", async () => {
    const workspace = uniqueWorkspace("ws_doorbell");
    const token = await tokenFor(workspace);
    const { app, push } = pushApp({ sttTranscript: SECRET });
    await register(app, token, "fcm_token_device_a_0123456789");

    await upload(app, token);
    // 尚未完成前不送門鈴。
    expect(push.calls).toHaveLength(0);

    expect(await runWorkspaceAlarm(workspace)).toBe(true);
    expect(push.calls).toHaveLength(1);
    const callRecord = push.calls[0]!;
    expect(callRecord.workspaceId).toBe(workspace);
    expect(callRecord.token).toBe("fcm_token_device_a_0123456789");
    const expectedId = await opaque(workspace, RECORDING);
    expect(callRecord.signal).toEqual({ event: "draft_ready", id: expectedId });
    expect(expectedId).toMatch(/^[0-9a-f]{64}$/);
    expect(await opaque("ws_test", "rec_1")).toBe("e00622621d64fec0bbaf85b3d8ed24c8c253858b982e90a0de1852216d5ec37f");
    expect(Object.keys(callRecord.signal).sort()).toEqual(["event", "id"]);
    const payload = JSON.stringify(callRecord.signal);
    for (const secret of [SECRET, "林經理", "晴禾", "九萬八", "逐字稿", "draft_qinghe"]) {
      expect(payload).not.toContain(secret);
    }
    // 同一個 draft 再跑 alarm 或重試都不得重複送門鈴。
    await runWorkspaceAlarm(workspace);
    expect(push.calls).toHaveLength(1);
    expect(await storageContains(workspace, SECRET)).toBe(true);
  });

  it("權杖輪替：同一裝置更新權杖後只送新權杖，舊權杖不再收到", async () => {
    const workspace = uniqueWorkspace("ws_rotate");
    const token = await tokenFor(workspace);
    const { app, push } = pushApp();
    await register(app, token, "fcm_token_old_0123456789");
    await register(app, token, "fcm_token_new_0123456789");
    await upload(app, token);
    await runWorkspaceAlarm(workspace);
    expect(push.calls.map((item) => item.token)).toEqual(["fcm_token_new_0123456789"]);
  });

  it("多裝置：同一個 workspace 兩台已登記裝置都收到；失效權杖立刻清掉，其他裝置照送", async () => {
    const workspace = uniqueWorkspace("ws_multi");
    const tokenA = await tokenFor(workspace, "device_record_phone");
    const tokenB = await tokenFor(workspace, "device_second_phone");
    const { app, push } = pushApp();
    await register(app, tokenA, "fcm_token_phone_a_0123456789");
    await register(app, tokenB, "fcm_token_phone_b_0123456789");
    push.invalidTokens.add("fcm_token_phone_a_0123456789");
    await upload(app, tokenA);
    await runWorkspaceAlarm(workspace);
    expect(push.calls.map((item) => item.token).sort()).toEqual([
      "fcm_token_phone_a_0123456789",
      "fcm_token_phone_b_0123456789",
    ]);
    // 失效的那一台已清掉，下一場只送還有效的裝置。
    const recording2 = "rec_doorbell_next";
    await upload(app, tokenB, recording2);
    await runWorkspaceAlarm(workspace);
    const secondId = await opaque(workspace, recording2);
    expect(push.calls.filter((item) => item.signal.id === secondId).map((item) => item.token)).toEqual([
      "fcm_token_phone_b_0123456789",
    ]);
  });

  it("登出所有裝置與 DELETE 撤銷：註銷後不再推給舊權杖，其他裝置不受 DELETE 影響", async () => {
    const workspace = uniqueWorkspace("ws_revoke");
    const tokenA = await tokenFor(workspace, "device_record_phone");
    const tokenB = await tokenFor(workspace, "device_second_phone");
    const { app, push } = pushApp();
    await register(app, tokenA, "fcm_token_revoke_a_0123456789");
    await register(app, tokenB, "fcm_token_revoke_b_0123456789");

    expect((await call(app, "DELETE", "/v1/push/devices", { token: tokenA })).status).toBe(204);
    await upload(app, tokenB);
    await runWorkspaceAlarm(workspace);
    expect(push.calls.map((item) => item.token)).toEqual(["fcm_token_revoke_b_0123456789"]);

    // 登出所有裝置立刻撤銷全部權杖：先前已受理、背景才完成的場次也不再推給舊權杖。
    await register(app, tokenB, "fcm_token_after_logout_0123456789");
    await upload(app, tokenB, "rec_after_logout");
    expect((await call(app, "POST", "/v1/session/logout-all", { token: tokenB })).status).toBe(204);
    await runWorkspaceAlarm(workspace);
    const afterLogoutId = await opaque(workspace, "rec_after_logout");
    expect(push.calls.filter((item) => item.signal.id === afterLogoutId)).toEqual([]);
  });

  it("跨工作區隔離：A 登記的權杖不會收到 B 工作區的門鈴；同權杖轉到 B 前先撤銷 A", async () => {
    const workspaceA = uniqueWorkspace("ws_push_a");
    const workspaceB = uniqueWorkspace("ws_push_b");
    const tokenA = await tokenFor(workspaceA, "device_record_phone");
    const tokenB = await tokenFor(workspaceB, "device_record_phone");
    const { app, push } = pushApp();
    await register(app, tokenA, "fcm_token_shared_device_0123456789");
    await upload(app, tokenB, "rec_workspace_b");
    await runWorkspaceAlarm(workspaceB);
    expect(push.calls).toEqual([]);

    // 換帳號：即使舊帳號的列還沒被刪（例如離線登出），同一權杖在 B 登記後就改綁 B；
    // A 的門鈴不再送給這支權杖，B 的門鈴才送得到。
    await register(app, tokenB, "fcm_token_shared_device_0123456789");
    await upload(app, tokenA, "rec_workspace_a_after_switch");
    await runWorkspaceAlarm(workspaceA);
    const afterSwitchAId = await opaque(workspaceA, "rec_workspace_a_after_switch");
    expect(push.calls.filter((item) => item.signal.id === afterSwitchAId)).toEqual([]);
    await upload(app, tokenB, "rec_workspace_b_after_switch");
    await runWorkspaceAlarm(workspaceB);
    const afterSwitchBId = await opaque(workspaceB, "rec_workspace_b_after_switch");
    expect(push.calls.map((item) => `${item.workspaceId}:${item.signal.id}`)).toEqual([
      `${workspaceB}:${afterSwitchBId}`,
    ]);
    // 明確註銷 B 後，B 也不再推這支權杖。
    expect((await call(app, "DELETE", "/v1/push/devices", { token: tokenB })).status).toBe(204);
    await upload(app, tokenB, "rec_workspace_b_revoked");
    await runWorkspaceAlarm(workspaceB);
    const revokedBId = await opaque(workspaceB, "rec_workspace_b_revoked");
    expect(push.calls.filter((item) => item.signal.id === revokedBId)).toEqual([]);
  });

  it("權杖格式錯誤、缺少裝置 id 都拒絕，且不寫入任何權杖", async () => {
    const workspace = uniqueWorkspace("ws_push_bad");
    const { app } = pushApp();
    const withDevice = await tokenFor(workspace, "device_record_phone");
    const noDevice = await tokenFor(workspace, null);
    for (const bad of ["", "has space", "x".repeat(5000), "含中文"]) {
      expect((await call(app, "PUT", "/v1/push/devices", { token: withDevice, json: { token: bad } })).status).toBe(400);
    }
    expect((await call(app, "PUT", "/v1/push/devices", { token: noDevice, json: { token: "fcm_token_ok_0123456789" } })).status).toBe(400);
    expect((await call(app, "PUT", "/v1/push/devices", { token: withDevice, json: { token: "fcm_token_ok_0123456789", extra: "x" } })).status).toBe(400);
  });

  it("聯合驗收一：第一次查詢雲端還在轉錄不變成失敗，稍後完成才送門鈴並可拉回", async () => {
    const workspace = uniqueWorkspace("ws_joint_poll");
    const token = await tokenFor(workspace);
    const base = createFakeProviders({ stt: { pendingPolls: 1 } });
    const push = createFakePushClient();
    const app = makeApp({ providers: { ...base, push } });
    await register(app, token, "fcm_token_joint_0123456789");
    await upload(app, token);

    const first = await pullTranscription(app, token, RECORDING);
    expect(first.body.state).toBe("TRANSCRIPTION_JOB_STATE_ACTIVE");
    expect(first.body.draftId).toBeUndefined();
    expect(push.calls).toEqual([]);

    // 第一次 alarm 只到 pending，不會出稿或推門鈴；第二次完成才推。
    await runWorkspaceAlarm(workspace);
    expect(push.calls).toEqual([]);
    expect((await pullTranscription(app, token, RECORDING)).body.state).toBe("TRANSCRIPTION_JOB_STATE_ACTIVE");

    await runWorkspaceAlarm(workspace);
    expect(push.calls).toHaveLength(1);
    const ready = await pullTranscription(app, token, RECORDING);
    expect(ready.body.state).toBe("TRANSCRIPTION_JOB_STATE_WAITING_PULL");
    expect(ready.body.draftId).toBe("draft_doorbell_20261228");
    expect(ready.body.transcripts).toHaveLength(1);
  });

  it("聯合驗收二：每日額度不足失敗後額度恢復，按再試一次成功且不再拿到同一個舊失敗", async () => {
    const workspace = uniqueWorkspace("ws_joint_quota");
    const token = await tokenFor(workspace);
    const base = createFakeProviders({ llm: { usage: { promptTokens: 10, completionTokens: 5, totalTokens: 15 } } });
    let draftCalls = 0;
    const push = createFakePushClient();
    const app = makeApp({
      providers: {
        ...base,
        push,
        llm: { ...base.llm, draft: async (input) => { draftCalls += 1; return base.llm.draft(input); } },
      },
    });
    const { DirectoryDO } = await import("../src/directory-do");
    const spend = DirectoryDO.prototype.spend;
    let exhausted = true;
    const spy = vi.spyOn(DirectoryDO.prototype, "spend").mockImplementation(async function (
      this: InstanceType<typeof DirectoryDO>,
      input: Parameters<typeof spend>[0],
    ) {
      if (input.tokens > 0 && exhausted) {
        return { ok: false as const, details: { kind: "llm_tokens" as const, limit: 1, used: 1, resetsAt: "2026-12-29T00:00:00.000Z" } };
      }
      return spend.call(this, input);
    });
    try {
      await register(app, token, "fcm_token_quota_0123456789");
      await upload(app, token);
      await runWorkspaceAlarm(workspace);
      const failed = await pullTranscription(app, token, RECORDING);
      expect(failed.body.state).toBe("TRANSCRIPTION_JOB_STATE_FAILED");
      expect(failed.body.failure).toBe("TRANSCRIPTION_FAILURE_DRAFT_UNAVAILABLE");
      expect(push.calls).toEqual([]);

      exhausted = false;
      const retried = await call<{ state: string; draftId?: string; transcripts?: unknown[]; failure?: string }>(
        app,
        "GET",
        `/v1/recordings/${RECORDING}/transcription/pull`,
        { token, headers: { "x-retry-transcription": "1" } },
      );
      expect(retried.status).toBe(200);
      expect(retried.body.state).toBe("TRANSCRIPTION_JOB_STATE_WAITING_PULL");
      expect(retried.body.failure).toBeUndefined();
      expect(retried.body.draftId).toBe("draft_doorbell_20261228");
      expect(retried.body.transcripts).toHaveLength(1);
      expect(draftCalls).toBe(1);
      expect(push.calls).toHaveLength(1);
      expect(push.calls[0]?.signal).toEqual({ event: "draft_ready", id: await opaque(workspace, RECORDING) });

      // 重按一次不再多跑模型、不多扣款、不多送門鈴。
      const replay = await call<{ state: string; draftId?: string }>(
        app,
        "GET",
        `/v1/recordings/${RECORDING}/transcription/pull`,
        { token, headers: { "x-retry-transcription": "1" } },
      );
      expect(replay.body.state).toBe("TRANSCRIPTION_JOB_STATE_WAITING_PULL");
      expect(replay.body.draftId).toBe("draft_doorbell_20261228");
      expect(draftCalls).toBe(1);
      expect(push.calls).toHaveLength(1);
      expect((await quotaUsage()).tokens).toBe(15);
    } finally {
      spy.mockRestore();
    }
  });

  it("門鈴失敗不影響草稿完成；之後 alarm 不重送，靠手機補拉", async () => {
    const workspace = uniqueWorkspace("ws_push_fail");
    const token = await tokenFor(workspace);
    const { app, push } = pushApp();
    push.failAll = true;
    await register(app, token, "fcm_token_fail_0123456789");
    await upload(app, token);
    await runWorkspaceAlarm(workspace);
    expect(push.calls).toHaveLength(1);
    const ready = await pullTranscription(app, token, RECORDING);
    expect(ready.body.state).toBe("TRANSCRIPTION_JOB_STATE_WAITING_PULL");
    expect(ready.body.draftId).toBe("draft_doorbell_20261228");
    await runWorkspaceAlarm(workspace);
    expect(push.calls).toHaveLength(1);
  });

  it("審查回歸：客戶端可控的 recordingId 不會原樣進 FCM（工作區限定不透明編號）", async () => {
    const workspace = uniqueWorkspace("ws_private");
    const token = await tokenFor(workspace);
    const { app, push } = pushApp();
    await register(app, token, "fcm_token_private_0123456789");
    await upload(app, token, "rec_0900000000");
    await runWorkspaceAlarm(workspace);
    expect(push.calls).toHaveLength(1);
    const signal = push.calls[0]!.signal;
    expect(signal.id).toMatch(/^[0-9a-f]{64}$/);
    expect(JSON.stringify(signal)).not.toContain("0900000000");
    expect(signal.id).toBe(await opaque(workspace, "rec_0900000000"));
    // 同一 recordingId 在另一個 workspace 會得到不同不透明編號。
    const other = uniqueWorkspace("ws_private_other");
    expect(await opaque(other, "rec_0900000000")).not.toBe(signal.id);
  });

  it("審查回歸：多裝置發送途中第二台改綁 B，A 不再送給第二台（每台送前重驗）", async () => {
    const workspaceA = uniqueWorkspace("ws_old");
    const workspaceB = uniqueWorkspace("ws_new");
    const first = await tokenFor(workspaceA, "device_a");
    const second = await tokenFor(workspaceA, "device_b");
    const next = await tokenFor(workspaceB, "device_b");
    const { app, push } = pushApp();
    await register(app, first, "fake_a");
    await register(app, second, "fake_b");
    const send = push.send.bind(push);
    let switched = false;
    push.send = async (input) => {
      if (input.token === "fake_a") {
        await register(app, next, "fake_b");
        switched = true;
      }
      return send(input);
    };
    await upload(app, first);
    await runWorkspaceAlarm(workspaceA);
    expect(switched).toBe(true);
    expect(push.calls.map((item) => item.token)).toEqual(["fake_a"]);
  });

  it("審查回歸：權杖輪替與失效清理會同步釋放 Directory 歸屬", async () => {
    const workspace = uniqueWorkspace("ws_cleanup");
    const token = await tokenFor(workspace);
    const { app, push } = pushApp();
    await register(app, token, "fake_old");
    await register(app, token, "fake_invalid");
    push.invalidTokens.add("fake_invalid");
    await upload(app, token);
    await runWorkspaceAlarm(workspace);
    expect(push.calls.map((item) => item.token)).toEqual(["fake_invalid"]);
    const directory = env.DIRECTORY.get(env.DIRECTORY.idFromName("directory"));
    expect(await directory.ownedPushTokens({ workspaceId: WorkspaceId.trust(workspace), tokens: ["fake_old", "fake_invalid"] })).toEqual([]);
  });

  it("審查回歸：過期登入 DELETE 仍 401，但只註銷該次登記，不再推給已登出的舊裝置", async () => {
    const w = uniqueWorkspace("ws_expired");
    const old = await tokenFor(w, "device_old", 30 * 86400);
    const other = await tokenFor(w, "device_other", 32 * 86400);
    let now = Date.now();
    const providers = createFakeProviders();
    const app = makeApp({ providers, now: () => now });
    await register(app, old, "fake_logged_out");
    await register(app, other, "fake_active");
    now += 31 * 86400000;
    expect((await call(app, "DELETE", "/v1/push/devices", { token: old })).status).toBe(401);
    await upload(app, other);
    await runWorkspaceAlarm(w);
    expect(providers.push.calls.map((c) => c.token)).toEqual(["fake_active"]);
  });

  it("審查回歸：舊 session 晚到的 DELETE 不刪同帳號新登記的權杖；舊撤銷憑證也失效", async () => {
    const w = uniqueWorkspace("ws_relogin");
    const old = await tokenFor(w, "device_same", 3600);
    const current = await tokenFor(w, "device_same", 7200);
    const { app, push } = pushApp();
    const first = await register(app, old, "fake_same");
    await register(app, current, "fake_same");
    expect((await call(app, "DELETE", "/v1/push/devices", { token: old })).status).toBe(204);
    expect((await call(app, "POST", "/v1/push/devices/revoke", { json: { revokeToken: first.body.revokeToken } })).status).toBe(204);
    await upload(app, current);
    await runWorkspaceAlarm(w);
    expect(push.calls.map((c) => c.token)).toEqual(["fake_same"]);
  });

  it("能力的撤銷憑證不需要 session：登入過期後仍可註銷自己的登記，且不影響其他裝置", async () => {
    const w = uniqueWorkspace("ws_cred");
    const old = await tokenFor(w, "device_old", 30 * 86400);
    const other = await tokenFor(w, "device_other", 32 * 86400);
    let now = Date.now();
    const providers = createFakeProviders();
    const app = makeApp({ providers, now: () => now });
    const registered = await register(app, old, "fake_logged_out");
    await register(app, other, "fake_active");
    now += 31 * 86400000;
    expect((await call(app, "POST", "/v1/push/devices/revoke", { json: { revokeToken: registered.body.revokeToken } })).status).toBe(204);
    // 無效或過期的憑證格式回 204 但沒有作用。
    expect((await call(app, "POST", "/v1/push/devices/revoke", { json: { revokeToken: "not-a-token" } })).status).toBe(204);
    await upload(app, other);
    await runWorkspaceAlarm(w);
    expect(providers.push.calls.map((c) => c.token)).toEqual(["fake_active"]);
  });
});
