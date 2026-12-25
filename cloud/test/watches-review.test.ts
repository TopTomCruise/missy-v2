import { describe, expect, it } from "vitest";
import { env, runInDurableObject } from "cloudflare:test";

import { DealStage } from "../../contract/gen/ts/missy/v2/deal_pb.js";
import { workspaceObjectName } from "../src/auth";
import { WorkspaceId } from "../src/ids";
import { pendingWatchBriefNotices } from "../src/watches";
import { call, makeApp, tokenFor, uniqueWorkspace } from "./support";

const id = (p: string) => `${p}_${crypto.randomUUID().replaceAll("-", "")}`;

async function setup(startIso: string) {
  let now = Date.parse(startIso);
  const app = makeApp({ now: () => now });
  const workspaceId = uniqueWorkspace();
  const token = await tokenFor(workspaceId, null, 86400 * 30);
  const brand = async (name: string) =>
    (await call<{ brandId: string }>(app, "POST", "/v1/brands", { token, json: { request_id: id("req"), display_name: name } })).body.brandId;
  const deal = async (brandId: string, shortName: string) => {
    const res = await call<{ dealId?: string; deal?: { dealId: string } }>(app, "POST", `/v1/brands/${brandId}/deals`, {
      token,
      json: { mutation: { workspaceId, clientMutationId: id("cm"), entityId: brandId }, brandId, shortName },
    });
    return res.body.dealId ?? res.body.deal?.dealId ?? "";
  };
  const post = <T>(path: string, json: Record<string, unknown>) => call<T>(app, "POST", path, { token, json });
  const list = async () =>
    (await call<{ watches?: { watchId: string; targetDate?: string; quietDays?: number; reminderText?: string; state: string }[] }>(app, "GET", "/v1/watches", { token })).body.watches ?? [];
  const parsed = WorkspaceId.parse(workspaceId)!;
  const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(workspaceObjectName(parsed)));
  return { brand, deal, post, list, stub, setNow: (iso: string) => (now = Date.parse(iso)) };
}

type Created = { watch: { watchId: string }; merged?: boolean };

describe("審查 #468", () => {
  it("同一家說兩件不同日期的提醒，兩件都要在", async () => {
    const t = await setup("2026-12-25T10:00:00+08:00");
    const brandId = await t.brand("晴禾選品");
    const dealId = await t.deal(brandId, "門市導入");
    const base = { brandId, dealId, kind: "WATCH_KIND_AT_TIME" };
    await t.post("/v1/watches", { ...base, clientMutationId: id("cm"), targetDate: "2026-12-30", reminderText: "問預算" });
    await t.post("/v1/watches", { ...base, clientMutationId: id("cm"), targetDate: "2027-01-05", reminderText: "寄合約" });
    expect((await t.list()).map((w) => `${w.targetDate} ${w.reminderText}`).sort()).toEqual(["2026-12-30 問預算", "2027-01-05 寄合約"]);
  });

  it("白天結束商機，隔天早報要說一句", async () => {
    const t = await setup("2026-12-25T10:00:00+08:00");
    const brandId = await t.brand("晴禾選品");
    const dealId = await t.deal(brandId, "門市導入");
    await t.post("/v1/watches", { clientMutationId: id("cm"), brandId, dealId, kind: "WATCH_KIND_MEETING_CHANGED" });
    await runInDurableObject(t.stub, (_i, state) => {
      state.storage.sql.exec("UPDATE deal SET stage = ? WHERE deal_id = ?", DealStage.WON, dealId);
    });
    t.setNow("2026-12-28T15:00:00+08:00");
    await t.list();
    const messages = await runInDurableObject(t.stub, (_i, state) =>
      pendingWatchBriefNotices(state.storage.sql, Date.parse("2026-12-29T07:30:00+08:00")).map((n) => n.message),
    );
    expect(messages).toEqual(["晴禾選品商機已結束，已停止追蹤。"]);
  });

  it("同一個 clientMutationId 拿去停另一筆，要 409，不能回別筆的結果", async () => {
    const t = await setup("2026-12-25T10:00:00+08:00");
    const make = async (name: string) => {
      const brandId = await t.brand(name);
      return (await t.post<Created>("/v1/watches", { clientMutationId: id("cm"), brandId, kind: "WATCH_KIND_QUIET_DAYS", quietDays: 3 })).body.watch.watchId;
    };
    const a = await make("山霧美業");
    const b = await make("小島餐飲");
    const reused = id("cm");
    expect((await t.post(`/v1/watches/${a}/stop`, { clientMutationId: reused })).status).toBe(200);
    expect((await t.post(`/v1/watches/${b}/stop`, { clientMutationId: reused })).status).toBe(409);
  });

  it("沒有 clientMutationId 的寫入要被拒，兩筆不能互相當成重送", async () => {
    const t = await setup("2026-12-25T10:00:00+08:00");
    const brandId = await t.brand("山霧美業");
    const res = await t.post("/v1/watches", { brandId, kind: "WATCH_KIND_QUIET_DAYS", quietDays: 3 });
    expect(res.status).toBe(400);
  });

  it("改成最新說的之後復原，只退回那一步，原本那筆還在盯", async () => {
    const t = await setup("2026-12-25T10:00:00+08:00");
    const brandId = await t.brand("山霧美業");
    const base = { brandId, kind: "WATCH_KIND_QUIET_DAYS" };
    await t.post("/v1/watches", { ...base, clientMutationId: id("cm"), quietDays: 3 });
    const second = await t.post<Created>("/v1/watches", { ...base, clientMutationId: id("cm"), quietDays: 5 });
    await t.post(`/v1/watches/${second.body.watch.watchId}/undo-create`, { clientMutationId: id("cm") });
    const list = await t.list();
    expect(list.length).toBe(1);
    expect(list[0]!.quietDays).toBe(3);
  });
});
