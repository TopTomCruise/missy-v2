import { env, runDurableObjectAlarm, runInDurableObject } from "cloudflare:test";
import { beforeEach, describe, expect, it } from "vitest";

import { materializeDraftPlan } from "../src/draftProtocol";
import { migrate, SCHEMA_VERSION, type SqlExecutor } from "../src/migrations";
import { createFakeProviders } from "../src/providers";
import { FIXED_DRAFT_PLAN } from "../src/providers/llm";
import {
  BRAND_QINGHE,
  call,
  createDeal,
  createDraft,
  makeApp,
  resetGlobalUsage,
  tokenFor,
  uniqueWorkspace,
  type DraftJson,
  type ReceiptJson,
} from "./support";

/** 票 #412 第二段：會後草稿估成交日。沒填過就直接是「Missy 估」，你定過的只放建議。 */

interface BasisJson {
  draftId?: string;
  quote?: string;
  occurredAt?: string;
}
interface CloseJson {
  date?: string;
  origin?: string;
  basis?: BasisJson;
  revision?: string;
  suggestion?: { date?: string; basis?: BasisJson };
}
interface CloseResultJson {
  receipt: ReceiptJson;
  expectedClose?: CloseJson;
}

const MISSY = "EXPECTED_CLOSE_ORIGIN_MISSY";
const HUMAN = "EXPECTED_CLOSE_ORIGIN_HUMAN";
const APPLIED = "RECEIPT_STATUS_APPLIED";
const CONFLICT = "RECEIPT_STATUS_CONFLICT";

async function setup() {
  const workspace = uniqueWorkspace();
  const token = await tokenFor(workspace);
  const plain = makeApp();
  const deal = await createDeal(plain, token, workspace, "cm_est_deal", "五店擴點");
  const other = await createDeal(plain, token, workspace, "cm_est_other", "官網改版");
  let count = 0;
  const id = () => `cm_est_${(count += 1)}`;

  /** 整理一場：模型估到 `date`、依據是 `quote` 那一句，商機猜成 `dealId`。 */
  const meeting = async (recordingId: string, date: string, quote: string, startedAt = "2026-12-11T06:00:00.000Z", dealId = deal.dealId) => {
    const plan = { ...FIXED_DRAFT_PLAN, dealId, expectedClose: { date, sourceRef: { startMs: 1000, endMs: 2000, excerpt: quote } } };
    const app = makeApp({ providers: createFakeProviders({ llm: { draft: () => plan } }) });
    const response = await call<DraftJson>(app, "POST", `/v1/recordings/${recordingId}/draft`, {
      token,
      json: {
        brandId: BRAND_QINGHE,
        transcript: [{ speakerLabel: "講者", startMs: 0, endMs: 60_000, text: quote }],
        startedAt,
        timezone: "Asia/Taipei",
        durationMs: 60_000,
        segmentCount: 1,
        missingRanges: [],
      },
    });
    expect([200, 201]).toContain(response.status);
    return response.body;
  };
  const read = async (dealId = deal.dealId): Promise<CloseJson> =>
    (await call<{ expectedClose?: CloseJson }>(plain, "GET", `/v1/deals/${dealId}`, { token })).body.expectedClose ?? {};
  const mutation = (base: number, clientMutationId = id()) => ({
    workspace_id: workspace,
    client_mutation_id: clientMutationId,
    entity_id: deal.dealId,
    base_revision: String(base),
  });
  const revision = async () => Number((await read()).revision ?? 0);
  const write = async (path: string, extra: Record<string, unknown>, base?: number) =>
    (
      await call<CloseResultJson>(plain, "POST", `/v1/deals/${deal.dealId}/expected-close${path}`, {
        token,
        json: { mutation: mutation(base ?? (await revision())), ...extra },
      })
    ).body;
  const set = (date: string, base?: number) => write("", { date }, base);
  const undo = (base?: number) => write("/undo", {}, base);
  const adopt = (draftId: string, base?: number) => write("/suggestion", { draft_id: draftId, adopt: true }, base);
  const dismiss = (draftId: string, base?: number) => write("/suggestion", { draft_id: draftId, adopt: false }, base);
  const assign = async (draftId: string, dealId: string) => {
    const current = (await call<DraftJson>(plain, "GET", `/v1/drafts/${draftId}`, { token })).body;
    const moved = await call(plain, "POST", `/v1/drafts/${draftId}/assignments`, {
      token,
      json: {
        mutation: { workspace_id: workspace, client_mutation_id: id(), entity_id: draftId, base_revision: current.revision },
        target: "DRAFT_ASSIGNMENT_TARGET_EXISTING_DEAL",
        deal_id: dealId,
      },
    });
    expect(moved.status).toBe(200);
  };
  const changeStage = async (stage: string) => {
    const current = (await call<{ deal: { revision: string } }>(plain, "GET", `/v1/deals/${deal.dealId}`, { token })).body.deal;
    const moved = await call(plain, "POST", `/v1/deals/${deal.dealId}/stage`, {
      token,
      json: {
        mutation: { workspace_id: workspace, client_mutation_id: id(), entity_id: deal.dealId, base_revision: current.revision },
        stage,
      },
    });
    expect(moved.status).toBe(200);
  };
  const win = () => changeStage("DEAL_STAGE_WON");
  const reopen = () => changeStage("DEAL_STAGE_PROPOSAL");
  const sqlOf = <T>(run: (sql: SqlExecutor) => T) =>
    runInDurableObject(env.WORKSPACE.get(env.WORKSPACE.idFromName(workspace)), (_instance, state) =>
      run(state.storage.sql as unknown as SqlExecutor),
    );
  const stub = () => env.WORKSPACE.get(env.WORKSPACE.idFromName(workspace));
  const alarmAt = () => runInDurableObject(stub(), (_instance, state) => state.storage.getAlarm());
  const runAlarm = () => runDurableObjectAlarm(stub());
  const undoAuto = async (draftId: string, baseRevision: string, scope: "EXPECTED_CLOSE" | "ALL" | "ASSIGNMENT", clientMutationId = id()) =>
    (
      await call<{ receipt: ReceiptJson; draft: DraftJson & { autoActions?: { kind: string; state: string; quote?: string }[] }; keptCount?: number; expectedClose?: CloseJson }>(
        plain,
        "POST",
        `/v1/drafts/${draftId}/auto-actions/undo`,
        {
          token,
          json: {
            mutation: { workspace_id: workspace, client_mutation_id: clientMutationId, entity_id: draftId, base_revision: baseRevision },
            scope: `DRAFT_AUTO_UNDO_SCOPE_${scope}`,
          },
        },
      )
    ).body;
  return { workspace, token, plain, deal, other, meeting, read, set, undo, adopt, dismiss, assign, win, reopen, sqlOf, mutation, alarmAt, runAlarm, undoAuto };
}

const Q1 = "下個月中可以簽約";
const Q2 = "一月底前把合約簽掉";

describe("會後草稿估成交日", () => {
  beforeEach(resetGlobalUsage);

  it("沒填過：直接是 Missy 估的，帶那一場那句話", async () => {
    const { meeting, read } = await setup();

    const draft = await meeting("rec_est_1", "2030-01-15", Q1);

    expect(await read()).toEqual({
      date: "2030-01-15",
      origin: MISSY,
      basis: { draftId: draft.draftId, quote: Q1, occurredAt: "2026-12-11T06:00:00Z" },
      revision: "1",
    });
  });

  it("同一場重送：不重複、版本不動", async () => {
    const { meeting, read } = await setup();
    await meeting("rec_est_1", "2030-01-15", Q1);

    await meeting("rec_est_1", "2030-02-20", "換一句");

    expect(await read()).toMatchObject({ date: "2030-01-15", revision: "1" });
  });

  it("後一場估的取代前一場", async () => {
    const { meeting, read } = await setup();
    await meeting("rec_est_1", "2030-01-15", Q1, "2026-12-11T06:00:00.000Z");

    await meeting("rec_est_2", "2030-01-31", Q2, "2026-12-12T06:00:00.000Z");

    expect(await read()).toMatchObject({ date: "2030-01-31", origin: MISSY, basis: { quote: Q2 } });
  });

  it("會議日期以前的估計不收", async () => {
    const { meeting, read } = await setup();

    await meeting("rec_est_1", "2026-12-01", Q1);

    expect(await read()).toEqual({});
  });

  it("就用這天：變成你定的，依據留著", async () => {
    const { meeting, read, set } = await setup();
    const draft = await meeting("rec_est_1", "2030-01-15", Q1);

    expect((await set("2030-01-15")).receipt.status).toBe(APPLIED);

    expect(await read()).toMatchObject({ date: "2030-01-15", origin: HUMAN, basis: { draftId: draft.draftId, quote: Q1 } });
  });

  it("你填過了：原位不動，估的放建議", async () => {
    const { meeting, read, set } = await setup();
    await set("2030-03-01");

    const draft = await meeting("rec_est_1", "2030-01-15", Q1);

    expect(await read()).toMatchObject({
      date: "2030-03-01",
      origin: HUMAN,
      suggestion: { date: "2030-01-15", basis: { draftId: draft.draftId, quote: Q1 } },
    });
  });

  it("估的和你填的同一天：不放建議", async () => {
    const { meeting, read, set } = await setup();
    await set("2030-01-15");

    await meeting("rec_est_1", "2030-01-15", Q1);

    expect((await read()).suggestion).toBeUndefined();
  });

  it("改用：換成建議那天、算你定的；復原回原本的日期和建議", async () => {
    const { meeting, read, set, adopt, undo } = await setup();
    await set("2030-03-01");
    const draft = await meeting("rec_est_1", "2030-01-15", Q1);

    expect((await adopt(draft.draftId)).receipt.status).toBe(APPLIED);
    expect(await read()).toMatchObject({ date: "2030-01-15", origin: HUMAN, basis: { quote: Q1 } });
    expect((await read()).suggestion).toBeUndefined();

    expect((await undo()).receipt.status).toBe(APPLIED);
    expect(await read()).toMatchObject({ date: "2030-03-01", suggestion: { date: "2030-01-15" } });
  });

  it("略過：同一句話不再提，有新的話才提", async () => {
    const { meeting, read, set, dismiss } = await setup();
    await set("2030-03-01");
    const draft = await meeting("rec_est_1", "2030-01-15", Q1);

    expect((await dismiss(draft.draftId)).receipt.status).toBe(APPLIED);
    expect(await read()).toMatchObject({ date: "2030-03-01" });
    expect((await read()).suggestion).toBeUndefined();

    await meeting("rec_est_2", "2030-01-15", `${Q1}。`, "2026-12-12T06:00:00.000Z");
    expect((await read()).suggestion).toBeUndefined();

    await meeting("rec_est_3", "2030-01-31", Q2, "2026-12-13T06:00:00.000Z");
    expect(await read()).toMatchObject({ suggestion: { date: "2030-01-31" } });
  });

  it("略過之後復原：建議回來", async () => {
    const { meeting, read, set, dismiss, undo } = await setup();
    await set("2030-03-01");
    const draft = await meeting("rec_est_1", "2030-01-15", Q1);
    await dismiss(draft.draftId);

    await undo();

    expect(await read()).toMatchObject({ suggestion: { date: "2030-01-15" } });
  });

  it("清掉 Missy 估的：同一句話不再估；復原回得來", async () => {
    const { meeting, read, set, undo } = await setup();
    await meeting("rec_est_1", "2030-01-15", Q1);

    expect((await set("")).receipt.status).toBe(APPLIED);
    expect((await read()).date).toBeUndefined();

    await meeting("rec_est_2", "2030-01-15", Q1, "2026-12-12T06:00:00.000Z");
    expect((await read()).date).toBeUndefined();

    await meeting("rec_est_3", "2030-01-31", Q2, "2026-12-13T06:00:00.000Z");
    expect(await read()).toMatchObject({ date: "2030-01-31", origin: MISSY });
  });

  it("清掉後按復原：原本那個估計回來", async () => {
    const { meeting, read, set, undo } = await setup();
    await meeting("rec_est_1", "2030-01-15", Q1);
    await set("");

    await undo();

    expect(await read()).toMatchObject({ date: "2030-01-15", origin: MISSY });
  });

  it("清掉你的日期：底下的建議一起清掉，較早的估計不會冒出來", async () => {
    const { meeting, read, set } = await setup();
    await set("2030-03-01");
    await meeting("rec_est_1", "2030-01-15", Q1);

    await set("");

    expect((await read()).date).toBeUndefined();
    expect((await read()).suggestion).toBeUndefined();
  });

  it("你改過之後，較早的估計不再變成建議", async () => {
    const { meeting, read, set } = await setup();
    await meeting("rec_est_1", "2030-01-15", Q1);

    await set("2030-03-01");

    expect(await read()).toMatchObject({ date: "2030-03-01", origin: HUMAN });
    expect((await read()).suggestion).toBeUndefined();
  });

  it("手上是舊版本：新的估計到了之後，清除不蓋掉它", async () => {
    const { meeting, read, set } = await setup();
    await meeting("rec_est_1", "2030-01-15", Q1);
    await meeting("rec_est_2", "2030-01-31", Q2, "2026-12-12T06:00:00.000Z");

    const late = await set("", 1);

    expect(late.receipt.status).toBe(CONFLICT);
    expect(late.expectedClose).toMatchObject({ date: "2030-01-31" });
    expect(await read()).toMatchObject({ date: "2030-01-31" });
  });

  it("改用的不是現在這個建議：不套用，回目前的", async () => {
    const { meeting, read, set, adopt } = await setup();
    await set("2030-03-01");
    await meeting("rec_est_1", "2030-01-15", Q1);

    const stale = await adopt("draft_gone");

    expect(stale.receipt.status).toBe(CONFLICT);
    expect(await read()).toMatchObject({ date: "2030-03-01", suggestion: { date: "2030-01-15" } });
  });

  it("改選別的商機：Missy 估的跟著搬，版本前進", async () => {
    const { meeting, read, assign, other } = await setup();
    const draft = await meeting("rec_est_1", "2030-01-15", Q1);

    await assign(draft.draftId, other.dealId);

    expect((await read()).date).toBeUndefined();
    expect((await read()).revision).toBe("2");
    expect(await read(other.dealId)).toMatchObject({ date: "2030-01-15", origin: MISSY });
  });

  it("改選別的商機：你定的留在原商機", async () => {
    const { meeting, read, set, assign, other } = await setup();
    const draft = await meeting("rec_est_1", "2030-01-15", Q1);
    await set("2030-01-15");

    await assign(draft.draftId, other.dealId);

    expect(await read()).toMatchObject({ date: "2030-01-15", origin: HUMAN });
    expect((await read(other.dealId)).suggestion).toBeUndefined();
  });

  it("已成交：原本估的留著，之後的不再估", async () => {
    const { meeting, read, win } = await setup();
    await meeting("rec_est_1", "2030-01-15", Q1);
    await win();

    await meeting("rec_est_2", "2030-01-31", Q2, "2026-12-12T06:00:00.000Z");

    expect(await read()).toMatchObject({ date: "2030-01-15", origin: MISSY });
  });

  it("猜到已成交的商機：那一案不估，改選後估計跟著走", async () => {
    const { meeting, read, assign, win, other } = await setup();
    await win();
    const draft = await meeting("rec_est_1", "2030-01-15", Q1);
    expect((await read()).date).toBeUndefined();

    await assign(draft.draftId, other.dealId);

    expect(await read(other.dealId)).toMatchObject({ date: "2030-01-15", origin: MISSY });
  });

  it("猜到已成交的商機：之後改回進行中，也不冒出結束期間估的日期", async () => {
    const { meeting, read, win, reopen } = await setup();
    await win();
    await meeting("rec_est_1", "2030-01-15", Q1);

    await reopen();

    expect((await read()).date).toBeUndefined();
  });

  it("已成交：你的日期旁邊不再有建議", async () => {
    const { meeting, read, set, win } = await setup();
    await set("2030-03-01");
    await meeting("rec_est_1", "2030-01-15", Q1);

    await win();

    expect((await read()).suggestion).toBeUndefined();
  });

  it("標成私人：估的整個拿掉；你已採用的日期留著，原句清掉", async () => {
    const { meeting, read, set, plain, token, workspace } = await setup();
    await meeting("rec_est_1", "2030-01-15", Q1);
    await set("2030-01-15");
    await meeting("rec_est_2", "2030-01-31", Q2, "2026-12-12T06:00:00.000Z");
    const remove = (recordingId: string) =>
      call<ReceiptJson>(plain, "POST", `/v1/recordings/${recordingId}/private-deletion`, {
        token,
        json: { mutation: { workspaceId: workspace, clientMutationId: `cm_private_${recordingId}`, entityId: recordingId, baseRevision: "0" } },
      });

    expect((await remove("rec_est_1")).status).toBe(200);
    expect((await remove("rec_est_2")).status).toBe(200);

    const close = await read();
    expect(close).toMatchObject({ date: "2030-01-15", origin: HUMAN });
    expect(close.basis?.quote ?? "").toBe("");
    expect(close.suggestion).toBeUndefined();
    expect(JSON.stringify(close)).not.toContain(Q1);
    expect(JSON.stringify(close)).not.toContain(Q2);
  });

  it("逐字稿過 30 天：日期和依據那一場留著，原句清掉", async () => {
    const { meeting, read, sqlOf } = await setup();
    const draft = await meeting("rec_est_1", "2030-01-15", Q1);
    await sqlOf((sql) => sql.exec("UPDATE draft_close_estimate SET expires_at = '2000-01-01T00:00:00.000Z'"));

    const close = await read();

    expect(close).toMatchObject({ date: "2030-01-15", origin: MISSY, basis: { draftId: draft.draftId } });
    expect(close.basis?.quote ?? "").toBe("");
    const stored = await sqlOf((sql) => sql.exec("SELECT quote FROM draft_close_estimate").one());
    expect(stored).toEqual({ quote: "" });
  });

  it("整理完就排好：30 天後叫醒，清掉那句話", async () => {
    const { meeting, alarmAt } = await setup();
    const before = Date.now();

    await meeting("rec_est_1", "2030-01-15", Q1);

    const month = 30 * 24 * 60 * 60 * 1000;
    const at = await alarmAt();
    expect(at).not.toBeNull();
    expect(at!).toBeGreaterThanOrEqual(before + month);
    expect(at!).toBeLessThanOrEqual(Date.now() + month);
  });

  it("滿 30 天沒人打開商機：alarm 一樣清掉原句，復原用的上一版也是", async () => {
    const { meeting, set, sqlOf, runAlarm } = await setup();
    await meeting("rec_est_1", "2030-01-15", Q1);
    await set("2030-03-01");
    await sqlOf((sql) => {
      sql.exec("UPDATE draft_close_estimate SET expires_at = '2000-01-01T00:00:00.000Z'");
      sql.exec(`UPDATE deal_expected_close SET previous_json = replace(previous_json, '"expiresAt":"20', '"expiresAt":"19')`);
    });

    expect(await runAlarm()).toBe(true);

    const kept = await sqlOf((sql) => ({
      estimate: sql.exec("SELECT quote FROM draft_close_estimate").one(),
      hand: sql.exec("SELECT previous_json FROM deal_expected_close").toArray(),
    }));
    expect(kept.estimate).toEqual({ quote: "" });
    expect(JSON.stringify(kept.hand)).not.toContain(Q1);
  });

  it("別的帳號：404", async () => {
    const { plain, deal, mutation } = await setup();
    const strangerWorkspace = uniqueWorkspace();
    const stranger = await tokenFor(strangerWorkspace);

    const result = await call(plain, "POST", `/v1/deals/${deal.dealId}/expected-close/suggestion`, {
      token: stranger,
      json: { mutation: { ...mutation(0), workspace_id: strangerWorkspace }, draft_id: "draft_x", adopt: true },
    });

    expect(result.status).toBe(404);
  });

  it("沒估到的草稿什麼都不寫", async () => {
    const { token, read, deal } = await setup();
    const app = makeApp({ providers: createFakeProviders({ llm: { draft: () => ({ ...FIXED_DRAFT_PLAN, dealId: deal.dealId }) } }) });

    await createDraft(app, token, "rec_est_none");

    expect(await read()).toEqual({});
  });
});

/** 30 天刪原文是對使用者的承諾：寫入端點存下的回執也不能留著那句話。 */
describe("回執裡的原句", () => {
  beforeEach(resetGlobalUsage);

  const UPDATE_TEXT = "對方要加一間門市";
  type Stored = CloseResultJson;
  interface ApplyJson extends CloseResultJson {
    items?: unknown[];
  }
  /** 拿掉原句之後該長的樣子（proto JSON 不寫空字串）。 */
  const blanked = (value: unknown): unknown =>
    JSON.parse(JSON.stringify(value, (key, field: unknown) => (key === "quote" && field === Q1 ? undefined : field)));

  /** 做出四份帶著 Q1 的回執：就用這天、復原、舊版本衝突、更新狀況套用。 */
  async function withReceipts() {
    const base = await setup();
    const { meeting, plain, token, deal, workspace, mutation, sqlOf } = base;
    const draft = await meeting("rec_est_1", "2030-01-15", Q1);
    const app = makeApp({
      providers: createFakeProviders({ llm: { dealUpdate: () => ({ items: [{ kind: "add_fact", text: "要加一間門市", quote: UPDATE_TEXT }] }) } }),
    });
    const send = (path: string, json: unknown) =>
      call<Stored>(plain, "POST", `/v1/deals/${deal.dealId}/expected-close${path}`, { token, json });

    const useDay = { path: "", json: { mutation: mutation(1, "cm_receipt_use"), date: "2030-01-15" } };
    const used = (await send(useDay.path, useDay.json)).body;
    const undoIt = { path: "/undo", json: { mutation: mutation(2, "cm_receipt_undo") } };
    const undone = (await send(undoIt.path, undoIt.json)).body;
    const late = { path: "", json: { mutation: mutation(1, "cm_receipt_late"), date: "" } };
    const conflicted = (await send(late.path, late.json)).body;
    await send("", { mutation: mutation(3, "cm_receipt_again"), date: "2030-01-15" });

    const suggestion = (
      await call<{ suggestionId: string }>(app, "POST", `/v1/deals/${deal.dealId}/update-suggestions`, {
        token,
        json: { text: UPDATE_TEXT, clientMutationId: "cm_receipt_suggest" },
      })
    ).body;
    const applyIt = () =>
      call<ApplyJson>(app, "POST", `/v1/deals/${deal.dealId}/update-suggestions/${suggestion.suggestionId}/apply`, {
        token,
        json: { mutation: { workspace_id: workspace, client_mutation_id: "cm_receipt_apply", entity_id: suggestion.suggestionId, base_revision: "0" } },
      });
    const applied = (await applyIt()).body;

    const hand = [
      { ...useDay, first: used },
      { ...undoIt, first: undone },
      { ...late, first: conflicted },
    ];
    for (const { first } of hand) expect(JSON.stringify(first)).toContain(Q1);
    expect(JSON.stringify(applied.expectedClose)).toContain(Q1);

    const receipts = () => sqlOf((sql) => JSON.stringify(sql.exec("SELECT receipt_json FROM receipt").toArray()));
    /** 同一個操作重送：同樣的結果，只差原句。 */
    const replaysWithoutQuote = async (applyRebuilt = false) => {
      for (const { path, json, first } of hand) {
        const again = await send(path, json);
        expect(again.status).toBe(200);
        expect(again.body).toEqual(blanked(first));
      }
      const again = await applyIt();
      expect(again.status).toBe(200);
      expect(again.body.receipt.status).toBe(APPLIED);
      expect(again.body.items).toEqual(applied.items);
      const close = blanked(applied.expectedClose) as CloseJson;
      expect(again.body.expectedClose).toEqual(applyRebuilt ? { ...close, revision: expect.any(String) as string } : close);
    };
    const expire = () =>
      sqlOf((sql) => {
        sql.exec("UPDATE draft_close_estimate SET expires_at = '2000-01-01T00:00:00.000Z'");
        sql.exec("UPDATE deal_expected_close SET basis_expires_at = '2000-01-01T00:00:00.000Z' WHERE basis_expires_at IS NOT NULL");
      });
    return { ...base, draft, receipts, replaysWithoutQuote, expire };
  }

  it("滿 30 天沒人打開商機：alarm 清掉回執裡的那句話，重送結果一樣", async () => {
    const { receipts, replaysWithoutQuote, expire, runAlarm } = await withReceipts();
    await expire();

    expect(await runAlarm()).toBe(true);

    expect(await receipts()).not.toContain(Q1);
    await replaysWithoutQuote();
  });

  it("滿 30 天先打開了商機：回執一樣清掉", async () => {
    const { read, receipts, replaysWithoutQuote, expire } = await withReceipts();
    await expire();

    await read();

    expect(await receipts()).not.toContain(Q1);
    await replaysWithoutQuote();
  });

  it("還沒到期：別場到期不動到這一場的回執", async () => {
    const { meeting, receipts, sqlOf, runAlarm, draft } = await withReceipts();
    await meeting("rec_est_2", "2030-01-31", Q2, "2026-12-12T06:00:00.000Z");
    await sqlOf((sql) => sql.exec("UPDATE draft_close_estimate SET expires_at = '2000-01-01T00:00:00.000Z' WHERE draft_id <> ?", draft.draftId));

    await runAlarm();

    expect(await receipts()).toContain(Q1);
  });

  it("標成私人：回執裡找不到那句話，重送仍是同樣的成功結果", async () => {
    const { plain, token, workspace, receipts, replaysWithoutQuote } = await withReceipts();

    const removed = await call<ReceiptJson>(plain, "POST", "/v1/recordings/rec_est_1/private-deletion", {
      token,
      json: { mutation: { workspaceId: workspace, clientMutationId: "cm_receipt_private", entityId: "rec_est_1", baseRevision: "0" } },
    });
    expect(removed.status).toBe(200);

    expect(await receipts()).not.toContain(Q1);
    // 套用回執還帶著這場的案情與待辦，整筆刪掉（票 #415）；重送由已套用的建議組回，版本是現在的。
    await replaysWithoutQuote(true);
  });
});

describe("預期成交日升級（v22 → v23）", () => {
  it("第一段存的值與可復原的上一版照舊，重跑結果一樣", async () => {
    const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(uniqueWorkspace()));
    const result = await runInDurableObject(stub, (_instance, state) => {
      const sql = state.storage.sql as unknown as SqlExecutor;
      const tables = sql.exec("SELECT name FROM sqlite_master WHERE type = 'table'").toArray() as { name: string }[];
      for (const table of tables) if (!table.name.startsWith("sqlite_")) sql.exec(`DROP TABLE "${table.name}"`);
      migrate(sql, 22);
      sql.exec(
        `INSERT INTO deal_expected_close (deal_id, date, origin, basis_suggestion_id, basis_quote, basis_at, revision, previous_json)
         VALUES ('deal_old', '2030-03-01', 1, NULL, NULL, NULL, 2, '{"date":null,"origin":0,"basis":null,"dismissed":"abc"}')`,
      );
      const read = () => sql.exec("SELECT deal_id, date, origin, revision, previous_json FROM deal_expected_close").toArray();
      const before = read();
      const atLatest = migrate(sql);
      const upgraded = read();
      sql.exec("DELETE FROM schema_migration WHERE version = 23");
      const rerun = migrate(sql);
      return { atLatest, rerun, before, upgraded, again: read() };
    });

    expect(result.atLatest).toBe(SCHEMA_VERSION);
    expect(result.rerun).toBe(SCHEMA_VERSION);
    expect(SCHEMA_VERSION).toBeGreaterThanOrEqual(23);
    expect(result.upgraded).toEqual(result.before);
    expect(result.again).toEqual(result.before);
  });
});

describe("草稿輸出的成交日", () => {
  const lines = [{ lineNo: 1, startMs: 1000, endMs: 4000, speaker: "客戶", text: "下個月中可以簽約" }];
  const parse = (expectedClose: unknown) =>
    materializeDraftPlan({ conclusion: "客戶要簽了", expectedClose }, lines, "Asia/Taipei")?.expectedClose;

  it("日期加得到那一行才收，原句取自逐字稿", () => {
    expect(parse({ date: "2027-01-15", lines: [1] })).toEqual({
      date: "2027-01-15",
      sourceRef: { startMs: 1000, endMs: 4000, excerpt: "下個月中可以簽約" },
    });
  });

  it("沒估到、日期不在日曆上、指不到那一行：都當作沒有，草稿照收", () => {
    for (const value of [null, undefined, { date: null }, { date: "2027-02-30", lines: [1] }, { date: "一月中", lines: [1] },
      { date: "2027-01-15", lines: [] }, { date: "2027-01-15", lines: [9] }]) {
      expect(parse(value), JSON.stringify(value)).toBeUndefined();
    }
  });
});


describe("票 #509：會後直接記預期成交日與復原", () => {
  it("r4 復原清除不應取消先前對重複原話的略過", async () => {
    const { meeting, read, set, undo, undoAuto } = await setup();
    const a = await meeting("rec_repeat_a", "2027-01-15", Q1);
    const b = await meeting("rec_repeat_b", "2027-01-15", Q1, "2026-12-12T06:00:00.000Z");
    expect((await undoAuto(b.draftId, b.revision, "EXPECTED_CLOSE")).receipt.status).toBe(APPLIED);
    expect((await read()).basis?.draftId).toBe(a.draftId);
    expect((await set("")).receipt.status).toBe(APPLIED);
    expect((await undo()).receipt.status).toBe(APPLIED);
    expect((await read()).basis?.draftId).toBe(a.draftId);
    await meeting("rec_repeat_c", "2027-02-15", Q1, "2027-01-13T06:00:00.000Z");
    expect(await read()).toMatchObject({ date: "2027-01-15", basis: { draftId: a.draftId } });
  });
  for (const reverse of [false, true]) {
    it("facts509 同句重述復原後可接續復原，倒序 " + reverse, async () => {
      const { meeting, read, undoAuto } = await setup();
      const old = () => meeting("rec_quote_a", "2030-01-15", Q1, "2026-12-11T06:00:00.000Z");
      const recent = () => meeting("rec_quote_b", "2030-01-15", Q1, "2026-12-12T06:00:00.000Z");
      const [a, b] = reverse ? [await recent(), await old()].reverse() : [await old(), await recent()];
      expect((await read()).basis?.draftId).toBe(b!.draftId);
      expect((await undoAuto(b!.draftId, b!.revision, "EXPECTED_CLOSE")).receipt.status).toBe(APPLIED);
      expect((await read()).basis?.draftId).toBe(a!.draftId);
      expect((await undoAuto(a!.draftId, a!.revision, "EXPECTED_CLOSE")).receipt.status).toBe(APPLIED);
      expect((await read()).date).toBeUndefined();
    });
  }
  beforeEach(resetGlobalUsage);

  it("會議講到的成交日直接記到商機、附原句；復原回原樣且同一句話不再做回去", async () => {
    const { meeting, read, undoAuto, sqlOf, runAlarm } = await setup();
    const draft = await meeting("rec_direct_close", "2030-01-15", Q1);
    const shown = await read();
    expect(shown).toMatchObject({ date: "2030-01-15", origin: MISSY, basis: { draftId: draft.draftId, quote: Q1 } });
    expect(draft.autoActions).toMatchObject([
      { kind: "DRAFT_AUTO_ACTION_KIND_EXPECTED_CLOSE", state: "DRAFT_AUTO_STATE_APPLIED", quote: Q1, text: "2030-01-15" },
    ]);

    const undone = await undoAuto(draft.draftId, draft.revision, "EXPECTED_CLOSE");
    expect(undone.receipt.status).toBe(APPLIED);
    expect(undone.receipt.revision).toBe("2");
    expect(undone.expectedClose).toMatchObject({ revision: "2" });
    expect((await read()).date).toBeUndefined();
    expect(undone.draft.autoActions).toMatchObject([{ kind: "DRAFT_AUTO_ACTION_KIND_EXPECTED_CLOSE", state: "DRAFT_AUTO_STATE_UNDONE" }]);

    // 同一場重送、同一句話的新會議都不會再做回去。
    const again = await meeting("rec_direct_close", "2030-01-15", Q1);
    expect(again.draftId).toBe(draft.draftId);
    expect((await read()).date).toBeUndefined();
    await meeting("rec_direct_close_2", "2030-01-15", `${Q1}。`, "2026-12-12T06:00:00.000Z");
    expect((await read()).date).toBeUndefined();

    // 原句到期回執也清掉。
    await sqlOf((sql) => sql.exec("UPDATE draft_close_estimate SET expires_at = '2000-01-01T00:00:00.000Z' WHERE draft_id = ?", draft.draftId));
    expect(await runAlarm()).toBe(true);
    const receipts = await sqlOf((sql) => JSON.stringify(sql.exec("SELECT receipt_json FROM receipt").toArray()));
    expect(receipts).not.toContain(Q1);
  });

  it("你親手定過日期：會議講不同的留成建議，不蓋掉；改用與復原照舊", async () => {
    const { meeting, read, set, adopt, undo } = await setup();
    await set("2030-03-01");
    const draft = await meeting("rec_direct_close_human", "2030-01-15", Q1);
    expect(draft.autoActions ?? []).toEqual([]);
    expect(await read()).toMatchObject({ date: "2030-03-01", origin: HUMAN, suggestion: { date: "2030-01-15", basis: { quote: Q1 } } });

    expect((await adopt(draft.draftId)).receipt.status).toBe(APPLIED);
    expect(await read()).toMatchObject({ date: "2030-01-15", origin: HUMAN, basis: { quote: Q1 } });
    expect((await undo()).receipt.status).toBe(APPLIED);
    expect(await read()).toMatchObject({ date: "2030-03-01", suggestion: { date: "2030-01-15" } });
  });

  it("直接記之後你改成別天：復原不洗掉你的日期", async () => {
    const { meeting, read, set, undoAuto } = await setup();
    const draft = await meeting("rec_direct_close_late", "2030-01-15", Q1);
    await set("2030-02-01");

    const late = await undoAuto(draft.draftId, draft.revision, "EXPECTED_CLOSE");

    expect(late.receipt.status).toBe(CONFLICT);
    expect(await read()).toMatchObject({ date: "2030-02-01", origin: HUMAN });
  });

  it("兩場會議先後到、順序相反：以較新的會議為準", async () => {
    const { meeting, read } = await setup();
    await meeting("rec_newer", "2030-01-31", Q2, "2026-12-12T06:00:00.000Z");
    await meeting("rec_older", "2030-01-15", Q1, "2026-12-11T06:00:00.000Z");
    expect(await read()).toMatchObject({ date: "2030-01-31", basis: { quote: Q2 } });
  });

  it("改選別的商機：未動過的自動成交日從原商機撤掉、跟著到新商機", async () => {
    const { meeting, read, assign, other } = await setup();
    const draft = await meeting("rec_direct_close_move", "2030-01-15", Q1);
    await assign(draft.draftId, other.dealId);
    expect((await read()).date).toBeUndefined();
    expect((await read()).revision).toBe("2");
    expect(await read(other.dealId)).toMatchObject({ date: "2030-01-15", origin: MISSY, basis: { draftId: draft.draftId, quote: Q1 } });
  });

  it("同一句原話的兩場會議：復原較新那場回到較舊那場，不被略過紀錄蓋掉", async () => {
    const { meeting, read, undoAuto } = await setup();
    const older = await meeting("rec_same_quote_old", "2030-01-15", Q1, "2026-12-11T06:00:00.000Z");
    const newer = await meeting("rec_same_quote_new", "2030-01-31", Q1, "2026-12-12T06:00:00.000Z");
    expect(await read()).toMatchObject({ date: "2030-01-31", basis: { draftId: newer.draftId, quote: Q1 } });
    const undone = await undoAuto(newer.draftId, newer.revision, "EXPECTED_CLOSE");
    expect(undone.receipt.status).toBe(APPLIED);
    expect(await read()).toMatchObject({ date: "2030-01-15", basis: { draftId: older.draftId, quote: Q1 } });
  });

  it("復原歸屬時記錯商機的成交日跟著撤，兩邊都不留殘值", async () => {
    const { meeting, read, undoAuto } = await setup();
    const draft = await meeting("rec_direct_close_undo_assign", "2030-01-15", Q1);
    const undone = await undoAuto(draft.draftId, draft.revision, "ASSIGNMENT");
    expect(undone.receipt.status).toBe(APPLIED);
    expect((await read()).date).toBeUndefined();
    expect(undone.draft.autoAssignmentState).toBe("DRAFT_AUTO_ASSIGNMENT_STATE_UNDONE");
    expect(undone.draft.autoActions).toMatchObject([{ kind: "DRAFT_AUTO_ACTION_KIND_EXPECTED_CLOSE", state: "DRAFT_AUTO_STATE_UNDONE" }]);
  });
});
