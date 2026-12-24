import { env, runDurableObjectAlarm, runInDurableObject } from "cloudflare:test";
import { beforeEach, describe, expect, it } from "vitest";

import { compileDraftLines, materializeDraftPlanWithDiagnostics } from "../src/draftProtocol";
import { migrate, SCHEMA_VERSION, type SqlExecutor } from "../src/migrations";
import { createFakeProviders } from "../src/providers";
import { FIXED_DRAFT_PLAN } from "../src/providers/llm";
import {
  BRAND_QINGHE,
  call,
  createDeal,
  makeApp,
  resetGlobalUsage,
  tokenFor,
  uniqueWorkspace,
  type DraftJson,
  type ReceiptJson,
} from "./support";

/** 票 #413 第二段之二：會後草稿建議勾推進清單、填條件。你按了才算。 */

interface ValueJson {
  date?: string;
  text?: string;
  paymentTerms?: { option?: string; days?: number };
}
interface CandidateJson {
  draftId: string;
  itemId: string;
  value?: ValueJson;
  quote?: string;
  occurredAt?: string;
  state: string;
}
interface ProgressJson {
  revision?: string;
  entries?: { itemId: string; done?: boolean; value?: ValueJson; revision?: string }[];
  candidates?: CandidateJson[];
}
interface ResultJson {
  receipt: ReceiptJson;
  progress?: ProgressJson;
}

const APPLIED = "RECEIPT_STATUS_APPLIED";
const CONFLICT = "RECEIPT_STATUS_CONFLICT";
const PENDING = "DEAL_PROGRESS_CANDIDATE_STATE_PENDING";
const CONFIRMED = "DEAL_PROGRESS_CANDIDATE_STATE_CONFIRMED";
const REJECTED = "DEAL_PROGRESS_CANDIDATE_STATE_REJECTED";
const KEPT = "DEAL_PROGRESS_CANDIDATE_STATE_KEPT";

const SIGNED = "合約簽好寄回來了";
const SIGN_DATE = "1 月 8 日簽約講定了";

const signedBack = { itemId: "contract_signed_back", valueJson: null, quote: SIGNED };
const signingDate = { itemId: "signing_date", valueJson: JSON.stringify({ date: "2027-01-08" }), quote: SIGN_DATE };

type Planned = { itemId: string; valueJson: string | null; quote: string };

async function setup() {
  const workspace = uniqueWorkspace();
  const token = await tokenFor(workspace);
  const plain = makeApp();
  const deal = await createDeal(plain, token, workspace, "cm_cand_deal", "五店擴點");
  const other = await createDeal(plain, token, workspace, "cm_cand_other", "官網改版");
  let count = 0;
  const id = () => `cm_cand_${(count += 1)}`;

  /** 整理一場：模型建議 `planned` 那幾項，商機猜成 `dealId`。 */
  const meeting = async (recordingId: string, planned: Planned[], dealId = deal.dealId, startedAt = "2026-12-11T06:00:00.000Z") => {
    const progress = planned.map(({ itemId, valueJson, quote }) => ({
      itemId,
      valueJson,
      sourceRef: { startMs: 1000, endMs: 2000, excerpt: quote },
    }));
    const plan = { ...FIXED_DRAFT_PLAN, dealId, progress };
    const app = makeApp({ providers: createFakeProviders({ llm: { draft: () => plan } }) });
    const response = await call<DraftJson>(app, "POST", `/v1/recordings/${recordingId}/draft`, {
      token,
      json: {
        brandId: BRAND_QINGHE,
        transcript: [{ speakerLabel: "講者", startMs: 0, endMs: 60_000, text: planned[0]?.quote ?? "今天聊了一下" }],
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
  const read = async (dealId = deal.dealId): Promise<ProgressJson> =>
    (await call<{ progress?: ProgressJson }>(plain, "GET", `/v1/deals/${dealId}`, { token })).body.progress ?? {};
  const candidates = async (dealId = deal.dealId) => (await read(dealId)).candidates ?? [];
  const entry = async (itemId: string) => (await read()).entries?.find((one) => one.itemId === itemId);
  const mutation = (base: number, clientMutationId = id()) => ({
    workspace_id: workspace,
    client_mutation_id: clientMutationId,
    entity_id: deal.dealId,
    base_revision: String(base),
  });
  const decide = async (draftId: string, itemId: string, decision: string, base = 0, clientMutationId = id()) =>
    (
      await call<ResultJson>(plain, "POST", `/v1/deals/${deal.dealId}/progress/candidates`, {
        token,
        json: {
          mutation: mutation(base, clientMutationId),
          draft_id: draftId,
          item_id: itemId,
          decision: `DEAL_PROGRESS_DECISION_${decision}`,
        },
      })
    ).body;
  const write = async (itemId: string, change: Record<string, unknown>, base = 0) =>
    (
      await call<ResultJson>(plain, "POST", `/v1/deals/${deal.dealId}/progress`, {
        token,
        json: { mutation: mutation(base), item_id: itemId, ...change },
      })
    ).body;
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
  const lose = async () => {
    const current = (await call<{ deal: { revision: string } }>(plain, "GET", `/v1/deals/${deal.dealId}`, { token })).body.deal;
    const moved = await call(plain, "POST", `/v1/deals/${deal.dealId}/stage`, {
      token,
      json: {
        mutation: { workspace_id: workspace, client_mutation_id: id(), entity_id: deal.dealId, base_revision: current.revision },
        stage: "DEAL_STAGE_LOST",
      },
    });
    expect(moved.status).toBe(200);
  };
  const markPrivate = async (recordingId: string) => {
    const result = await call(plain, "POST", `/v1/recordings/${recordingId}/private-deletion`, {
      token,
      json: { mutation: { workspaceId: workspace, clientMutationId: `cm_private_${recordingId}`, entityId: recordingId, baseRevision: "0" } },
    });
    expect(result.status).toBe(200);
  };
  const stub = () => env.WORKSPACE.get(env.WORKSPACE.idFromName(workspace));
  const sqlOf = <T>(run: (sql: SqlExecutor) => T) =>
    runInDurableObject(stub(), (_instance, state) => run(state.storage.sql as unknown as SqlExecutor));
  const receipts = () => sqlOf((sql) => JSON.stringify(sql.exec("SELECT receipt_json FROM receipt").toArray()));
  const alarmAt = () => runInDurableObject(stub(), (_instance, state) => state.storage.getAlarm());
  const runAlarm = () => runDurableObjectAlarm(stub());
  return { workspace, token, plain, deal, other, meeting, read, candidates, entry, mutation, decide, write, assign, lose, markPrivate, sqlOf, receipts, alarmAt, runAlarm };
}

describe("會後草稿建議勾推進清單", () => {
  beforeEach(resetGlobalUsage);

  it("建議跟著那一場記下：帶值、原句和時間，清單本身不動", async () => {
    const { meeting, read } = await setup();

    const draft = await meeting("rec_cand_1", [signedBack, signingDate]);

    expect(await read()).toEqual({
      revision: "1",
      candidates: [
        { draftId: draft.draftId, itemId: "contract_signed_back", quote: SIGNED, occurredAt: "2026-12-11T06:00:00Z", state: PENDING },
        {
          draftId: draft.draftId,
          itemId: "signing_date",
          value: { date: "2027-01-08" },
          quote: SIGN_DATE,
          occurredAt: "2026-12-11T06:00:00Z",
          state: PENDING,
        },
      ],
    });
  });

  it("同一場重送：不重複、版本不動", async () => {
    const { meeting, read } = await setup();
    await meeting("rec_cand_1", [signedBack]);
    const before = await read();

    await meeting("rec_cand_1", [signingDate]);

    expect(await read()).toEqual(before);
  });

  it("確認：寫進清單、建議收成已記下；同一個操作重送只算一次", async () => {
    const { meeting, decide, entry, candidates, read } = await setup();
    const draft = await meeting("rec_cand_1", [signingDate]);

    const first = await decide(draft.draftId, "signing_date", "CONFIRM", 0, "cm_confirm");
    const again = await decide(draft.draftId, "signing_date", "CONFIRM", 0, "cm_confirm");

    expect(first.receipt).toMatchObject({ status: APPLIED, revision: "1" });
    expect(again).toEqual(first);
    expect(await entry("signing_date")).toMatchObject({ value: { date: "2027-01-08" }, revision: "1" });
    expect(await candidates()).toMatchObject([{ state: CONFIRMED }]);
    expect(first.progress).toEqual(await read());
  });

  it("你已經填過又讀到不同的：不蓋掉，兩個都在；選這次的才換", async () => {
    const { meeting, write, decide, entry, candidates } = await setup();
    await write("signing_date", { term: { date: "2027-02-01" } });

    const draft = await meeting("rec_cand_1", [signingDate]);

    expect(await entry("signing_date")).toMatchObject({ value: { date: "2027-02-01" } });
    expect(await candidates()).toMatchObject([{ value: { date: "2027-01-08" }, state: PENDING }]);
    expect((await decide(draft.draftId, "signing_date", "CONFIRM", 1)).receipt.status).toBe(APPLIED);
    expect(await entry("signing_date")).toMatchObject({ value: { date: "2027-01-08" }, revision: "2" });
  });

  it("建議出來後你先自己改了：按確認不套用，回現在的樣子", async () => {
    const { meeting, write, decide, entry, candidates } = await setup();
    const draft = await meeting("rec_cand_1", [signingDate]);
    await write("signing_date", { term: { date: "2027-02-01" } });

    const late = await decide(draft.draftId, "signing_date", "CONFIRM", 0);

    expect(late.receipt.status).toBe(CONFLICT);
    expect(await entry("signing_date")).toMatchObject({ value: { date: "2027-02-01" } });
    expect(await candidates()).toMatchObject([{ state: PENDING }]);
  });

  it("清單已經是那樣了：不再問", async () => {
    const { meeting, write, candidates } = await setup();
    await write("signing_date", { term: { date: "2027-01-08" } });
    await write("contract_signed_back", { check: { done: true } });

    await meeting("rec_cand_1", [signedBack, signingDate]);

    expect(await candidates()).toEqual([]);
  });

  it("不採用和留目前：清單不動，之後看得出你按過什麼，可以復原", async () => {
    const { meeting, write, decide, entry, candidates } = await setup();
    await write("signing_date", { term: { date: "2027-02-01" } });
    const draft = await meeting("rec_cand_1", [signedBack, signingDate]);

    await decide(draft.draftId, "contract_signed_back", "REJECT");
    await decide(draft.draftId, "signing_date", "KEEP");

    expect(await candidates()).toMatchObject([{ state: REJECTED }, { state: KEPT }]);
    expect(await entry("contract_signed_back")).toBeUndefined();
    expect(await entry("signing_date")).toMatchObject({ value: { date: "2027-02-01" }, revision: "1" });

    expect((await decide(draft.draftId, "contract_signed_back", "RESTORE")).receipt.status).toBe(APPLIED);
    expect(await candidates()).toMatchObject([{ state: PENDING }, { state: KEPT }]);
  });

  it("復原確認：清單回到確認前；之後你又改過就不蓋掉", async () => {
    const { meeting, write, decide, entry, candidates } = await setup();
    await write("signing_date", { term: { date: "2027-02-01" } });
    const draft = await meeting("rec_cand_1", [signingDate, signedBack]);
    await decide(draft.draftId, "signing_date", "CONFIRM", 1);
    await decide(draft.draftId, "contract_signed_back", "CONFIRM", 0);

    expect((await decide(draft.draftId, "signing_date", "RESTORE")).receipt.status).toBe(APPLIED);
    expect(await entry("signing_date")).toMatchObject({ value: { date: "2027-02-01" }, revision: "3" });

    await write("contract_signed_back", { check: { done: true, note: "正本收到" } }, 1);
    expect((await decide(draft.draftId, "contract_signed_back", "RESTORE")).receipt.status).toBe(CONFLICT);
    expect(await entry("contract_signed_back")).toMatchObject({ done: true });
    expect(await candidates()).toMatchObject([{ state: PENDING }, { state: CONFIRMED }]);
  });

  it("商機改成未成交：待按的不提，按過的還看得到", async () => {
    const { meeting, decide, candidates, lose } = await setup();
    const draft = await meeting("rec_cand_1", [signedBack, signingDate]);
    await decide(draft.draftId, "contract_signed_back", "REJECT");

    await lose();

    expect(await candidates()).toMatchObject([{ itemId: "contract_signed_back", state: REJECTED }]);
    expect((await decide(draft.draftId, "signing_date", "CONFIRM", 0)).receipt.status).toBe(CONFLICT);
  });

  it("改選別的商機：建議跟著搬，兩邊版本都前進", async () => {
    const { meeting, read, candidates, assign, other } = await setup();
    const draft = await meeting("rec_cand_1", [signedBack]);

    await assign(draft.draftId, other.dealId);

    expect(await read()).toEqual({ revision: "2" });
    expect(await candidates(other.dealId)).toMatchObject([{ draftId: draft.draftId, state: PENDING }]);
    expect((await read(other.dealId)).revision).toBe("1");
  });

  it("標成私人：建議和那句話整個拿掉，回執裡也是；按過寫進清單的值照留", async () => {
    const { meeting, decide, candidates, entry, read, markPrivate, receipts } = await setup();
    const draft = await meeting("rec_cand_1", [signingDate, signedBack]);
    await decide(draft.draftId, "signing_date", "CONFIRM", 0);
    const before = Number((await read()).revision);

    await markPrivate("rec_cand_1");

    expect(await candidates()).toEqual([]);
    expect(await entry("signing_date")).toMatchObject({ value: { date: "2027-01-08" } });
    expect(Number((await read()).revision)).toBeGreaterThan(before);
    const kept = await receipts();
    expect(kept).not.toContain(SIGNED);
    expect(kept).not.toContain(SIGN_DATE);
    expect(kept).not.toContain(draft.draftId);
  });

  it("整理完就排好：30 天後叫醒", async () => {
    const { meeting, alarmAt } = await setup();
    const before = Date.now();

    await meeting("rec_cand_1", [signedBack], undefined, new Date(before).toISOString());

    const month = 30 * 24 * 60 * 60 * 1000;
    const at = await alarmAt();
    expect(at).not.toBeNull();
    expect(at!).toBeGreaterThanOrEqual(before + month);
    expect(at!).toBeLessThanOrEqual(Date.now() + month);
  });

  it("逐字稿滿 30 天：原句清掉、建議留著；回執裡的也清", async () => {
    const { meeting, write, candidates, read, sqlOf, receipts, runAlarm } = await setup();
    await meeting("rec_cand_1", [signingDate]);
    await write("contract_signed_back", { check: { done: true } });
    expect(await receipts()).toContain(SIGN_DATE);
    const before = Number((await read()).revision);
    await sqlOf((sql) => sql.exec("UPDATE draft_progress_candidate SET expires_at = '2000-01-01T00:00:00.000Z'"));
    expect((await candidates())[0]?.quote).toBeUndefined();

    expect(await runAlarm()).toBe(true);

    expect(await candidates()).toMatchObject([{ itemId: "signing_date", state: PENDING }]);
    expect(await sqlOf((sql) => sql.exec("SELECT quote FROM draft_progress_candidate").one())).toEqual({ quote: "" });
    expect(await receipts()).not.toContain(SIGN_DATE);
    expect(Number((await read()).revision)).toBeGreaterThan(before);
  });

  it("別的帳號：404", async () => {
    const { plain, deal, mutation } = await setup();
    const strangerWorkspace = uniqueWorkspace();
    const stranger = await tokenFor(strangerWorkspace);

    const result = await call(plain, "POST", `/v1/deals/${deal.dealId}/progress/candidates`, {
      token: stranger,
      json: {
        mutation: { ...mutation(0), workspace_id: strangerWorkspace },
        draft_id: "draft_x",
        item_id: "signing_date",
        decision: "DEAL_PROGRESS_DECISION_CONFIRM",
      },
    });

    expect(result.status).toBe(404);
  });

  it("舊版雲端資料升級：多一張表，原有的推進資料照舊", async () => {
    const { write, read, sqlOf } = await setup();
    await write("contract_signed_back", { check: { done: true } });
    const before = await read();

    const upgraded = await sqlOf((sql) => {
      sql.exec("DROP TABLE draft_progress_candidate");
      sql.exec("DELETE FROM schema_migration WHERE version >= 25");
      migrate(sql);
      return sql.exec("SELECT COUNT(*) AS rows FROM draft_progress_candidate").one();
    });

    expect(SCHEMA_VERSION).toBeGreaterThanOrEqual(25);
    expect(upgraded).toEqual({ rows: 0 });
    expect(await read()).toEqual(before);
  });
});

describe("會後草稿的推進建議：模型給的東西怎麼收", () => {
  const lines = compileDraftLines([
    { speakerLabel: "客戶", startMs: 0, endMs: 1000, text: "付款條件講定驗收後 60 天。" },
    { speakerLabel: "客戶", startMs: 1000, endMs: 2000, text: "1 月 8 日簽約。" },
  ]);
  const parse = (progress: unknown) =>
    materializeDraftPlanWithDiagnostics({ conclusion: "今天對了付款與簽約。", progress }, lines, "Asia/Taipei", []);

  it("代號、值和行號都對才收，原句是指到的那一行", () => {
    const result = parse([
      { itemId: "payment_terms", value: { option: "acceptance_then_days", days: 60 }, lines: [1] },
      { itemId: "signing_date", value: "2027-01-08", lines: [2] },
    ]);

    expect(result.plan?.progress?.map(({ itemId, sourceRef }) => [itemId, sourceRef.excerpt])).toEqual([
      ["payment_terms", "付款條件講定驗收後 60 天。"],
      ["signing_date", "1 月 8 日簽約。"],
    ]);
    expect(JSON.parse(result.plan?.progress?.[1]?.valueJson ?? "null")).toEqual({ date: "2027-01-08" });
  });

  it("沒指到行、清單沒有的代號、數字或日期和原句對不上、重複：各自丟掉那一項", () => {
    const result = parse([
      { itemId: "contract_signed_back" },
      { itemId: "made_up", lines: [1] },
      { itemId: "payment_terms", value: { option: "acceptance_then_days", days: 30 }, lines: [1] },
      { itemId: "signing_date", value: "2027-01-09", lines: [2] },
      { itemId: "negotiation_outcome", lines: [1] },
      { itemId: "negotiation_outcome", lines: [2] },
    ]);

    expect(result.plan?.progress?.map((one) => one.itemId)).toEqual(["negotiation_outcome"]);
    expect(result.dropped.filter((one) => one.kind === "progress").map((one) => one.reason)).toEqual([
      "missing_source",
      "unknown_target",
      "invalid_value",
      "invalid_value",
      "duplicate",
    ]);
  });
});

describe("會後草稿的推進建議：同一位講者的一長行", () => {
  const lead = "好那我這邊跟大家同步一下今天早上跟客戶那邊開會的結論，他們財務跟採購都有到，前面先聊了門市裝機順序和教育訓練怎麼排，大家都沒有意見，";
  const parse = (text: string, item: Record<string, unknown>) => {
    const lines = compileDraftLines([{ speakerLabel: "講者 1", startMs: 0, endMs: 40_000, text }]);
    const result = materializeDraftPlanWithDiagnostics(
      { conclusion: "今天對了付款與簽約。", progress: [{ ...item, lines: [1] }] },
      lines,
      "Asia/Taipei",
      [],
    );
    return { found: result.plan?.progress?.[0], reasons: result.dropped.filter((one) => one.kind === "progress").map((one) => one.reason) };
  };

  it("模型抄回的那一句就是附的那句：勾選類在長行後段也看得到", () => {
    const item = { itemId: "contract_signed_back", quote: "簽好的合約今天寄回來了" };

    expect(parse(`${lead}然後簽好的合約今天寄回來了。`, item).found?.sourceRef.excerpt).toBe("簽好的合約今天寄回來了");
  });

  it("模型抄的句子原文裡沒有：那一項丟掉", () => {
    const item = { itemId: "contract_signed_back", quote: "合約已經簽回" };

    expect(parse(`${lead}簽好的合約下週才寄。`, item)).toEqual({ found: undefined, reasons: ["quote_not_found"] });
  });

  it("同一行別句有別的日期：抄回「下週三」那句照收", () => {
    const item = { itemId: "signing_date", value: "2026-12-30", quote: "下週三簽約" };

    expect(parse("系統 3 月 1 日上線。合約下週三簽約。", item).found?.sourceRef.excerpt).toBe("下週三簽約");
  });

  it("抄回的句子沒帶日期、同一句寫的是別天：不收", () => {
    const item = { itemId: "signing_date", value: "2027-01-18", quote: "簽約講定了" };

    expect(parse("1 月 8 日那天，簽約講定了。", item)).toEqual({ found: undefined, reasons: ["invalid_value"] });
  });
});
