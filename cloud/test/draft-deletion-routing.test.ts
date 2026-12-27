import { env, runInDurableObject } from "cloudflare:test";
import { describe, expect, it } from "vitest";

import { signSessionToken, verifySessionToken } from "../src/auth";
import { WorkspaceId } from "../src/ids";
import {
  BRAND_QINGHE,
  call,
  createDraft,
  makeApp,
  tokenFor,
  uniqueWorkspace,
  type DraftJson,
  type ReceiptJson,
} from "./support";

/**
 * 票 #484：統一草稿刪除的對外 HTTP 與 WorkspaceDO 多租戶／授權帳號隔離。
 * 刪除記號只留在被授權的 workspace；過期的登入世代不能刪除也不能寫記號。
 */
function deletionBody(workspace: string, entityId: string, clientMutationId: string) {
  return {
    mutation: { workspaceId: workspace, clientMutationId, entityId, baseRevision: "0" },
    scope: "DRAFT_DELETION_SCOPE_DRAFT_ONLY",
  };
}

async function deleteDraftRequest(token: string, recordingId: string, workspace: string, mutationId: string) {
  return call<ReceiptJson & { error?: { code: string } }>(
    makeApp(),
    "POST",
    `/v1/recordings/${recordingId}/private-deletion`,
    { token, json: deletionBody(workspace, recordingId, mutationId) },
  );
}

async function marksIn(workspace: string): Promise<number> {
  const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(workspace));
  return runInDurableObject(stub, (_instance, state) => {
    const sql = state.storage.sql;
    const row = sql.exec("SELECT COUNT(*) AS n FROM private_deletion").one() as { n: number };
    return row.n;
  });
}

describe("草稿刪除路由：跨帳號與跨 workspace 隔離（票 #484）", () => {
  it("其他 workspace 的 token 刪不到別人的草稿，也不會留下刪除記號", async () => {
    const workspace = uniqueWorkspace();
    const other = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const otherToken = await tokenFor(other);
    const draft = await createDraft(makeApp(), token, "rec_delete_mine", BRAND_QINGHE);

    expect((await call(makeApp(), "GET", `/v1/drafts/${draft.draftId}`, { token })).status).toBe(200);
    const stolen = await deleteDraftRequest(otherToken, "rec_delete_mine", other, "privdel_other_ws");
    const forged = await deleteDraftRequest(otherToken, "rec_delete_mine", workspace, "privdel_forged_ws");
    expect(stolen.status).toBe(404);
    expect(forged.status).toBe(403);
    expect(await marksIn(other)).toBe(0);
    expect(await marksIn(workspace)).toBe(0);
    expect((await call(makeApp(), "GET", `/v1/drafts/${draft.draftId}`, { token })).status).toBe(200);

    const deleted = await deleteDraftRequest(token, "rec_delete_mine", workspace, "privdel_mine");
    expect(deleted.status).toBe(200);
    expect(deleted.body.status).toBe("RECEIPT_STATUS_APPLIED");
    expect(await marksIn(workspace)).toBe(1);
    expect(await marksIn(other)).toBe(0);
    expect((await call(makeApp(), "GET", `/v1/drafts/${draft.draftId}`, { token })).status).toBe(404);

    // 同一 recording id 在另一個 workspace 仍可建立自己的草稿，不被別人的刪除記號擋住。
    const otherDraft = await createDraft(makeApp(), otherToken, "rec_delete_mine", BRAND_QINGHE);
    expect(otherDraft.draftId).toBe(draft.draftId);
    expect(await marksIn(other)).toBe(0);
  });

  it("重送同一個刪除編號只生效一次，重複請求回相同回執", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    await createDraft(makeApp(), token, "rec_delete_replay", BRAND_QINGHE);

    const first = await deleteDraftRequest(token, "rec_delete_replay", workspace, "privdel_replay_same");
    const second = await deleteDraftRequest(token, "rec_delete_replay", workspace, "privdel_replay_same");
    expect(first.status).toBe(200);
    expect(second.status).toBe(200);
    expect(second.body).toEqual(first.body);
    expect(await marksIn(workspace)).toBe(1);

    // 換一個刪除編號重送也不報錯、不重複留記號。
    const other = await deleteDraftRequest(token, "rec_delete_replay", workspace, "privdel_replay_other");
    expect(other.status).toBe(200);
    expect(other.body.mutation.clientMutationId).toBe("privdel_replay_other");
    expect(await marksIn(workspace)).toBe(2);
  });

  it("登出全部裝置後的舊 token 不能刪除，也不能寫入刪除記號", async () => {
    const workspace = uniqueWorkspace();
    const workspaceId = WorkspaceId.parse(workspace);
    if (!workspaceId) throw new Error("bad workspace id");
    const token = await tokenFor(workspace);
    const draft = await createDraft(makeApp(), token, "rec_delete_logout", BRAND_QINGHE);

    expect((await call(makeApp(), "POST", "/v1/session/logout-all", { token })).status).toBe(204);
    const stale = await deleteDraftRequest(token, "rec_delete_logout", workspace, "privdel_stale");
    expect(stale.status).toBe(401);
    expect(stale.body.error?.code).toBe("unauthorized");
    expect(await marksIn(workspace)).toBe(0);

    // 新的一代登入可以刪，且舊 token 仍不能動。
    const fresh = await signSessionToken(env.DEV_TOKEN_SECRET, { workspaceId, generation: 1, ttlSeconds: 3600 });
    const freshSession = await verifySessionToken(env.DEV_TOKEN_SECRET, fresh, Math.floor(Date.now() / 1000));
    expect(freshSession?.generation).toBe(1);
    const deleted = await deleteDraftRequest(fresh, "rec_delete_logout", workspace, "privdel_fresh");
    expect(deleted.status).toBe(200);
    expect(await marksIn(workspace)).toBe(1);
    expect((await call(makeApp(), "GET", `/v1/drafts/${draft.draftId}`, { token: fresh })).status).toBe(404);
    expect((await call(makeApp(), "GET", `/v1/drafts/${draft.draftId}`, { token })).status).toBe(401);
  });

  it("mutation.workspace_id 與 token 不符時拒絕，且不改任何一方的刪除記號", async () => {
    const workspace = uniqueWorkspace();
    const other = uniqueWorkspace();
    const token = await tokenFor(workspace);
    await createDraft(makeApp(), token, "rec_delete_wrong_body", BRAND_QINGHE);
    const wrong = await deleteDraftRequest(token, "rec_delete_wrong_body", other, "privdel_wrong_body");
    expect(wrong.status).toBe(403);
    expect(await marksIn(workspace)).toBe(0);
    expect(await marksIn(other)).toBe(0);
    expect((await call<DraftJson>(makeApp(), "GET", `/v1/drafts/${(await createDraft(makeApp(), await tokenFor(other), "rec_delete_other_ok", BRAND_QINGHE)).draftId}`, { token })).status).toBe(404);
  });
});
