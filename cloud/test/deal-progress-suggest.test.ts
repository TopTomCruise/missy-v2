import { beforeEach, describe, expect, it } from "vitest";

import { buildDealUpdateUserMessage } from "../src/dealUpdateProtocol";
import { createFakeProviders } from "../src/providers";
import { call, createDeal, makeApp, resetGlobalUsage, tokenFor, uniqueWorkspace, type ReceiptJson } from "./support";

/** 票 #413 第二段：「更新狀況」讀到清單上的事，建議勾哪一項或填哪個條件，你按了才算。 */

interface TermJson {
  date?: string;
  text?: string;
  paymentTerms?: { option?: string; days?: number; other?: string };
  paymentMethod?: string;
}
interface EntryJson {
  itemId: string;
  done?: boolean;
  value?: TermJson;
  revision?: string;
}
interface ProgressJson {
  entries?: EntryJson[];
  dismissedItemIds?: string[];
}
interface SetProgressJson {
  itemId: string;
  value?: TermJson;
  quote: string;
  baseRevision?: string;
}
interface SuggestionJson {
  suggestionId: string;
  status: string;
  items?: { setProgress?: SetProgressJson }[];
}
interface ApplyJson {
  receipt: ReceiptJson;
  items: { applied?: boolean; reason?: string }[];
  progress?: ProgressJson;
}

const NOT_CHOSEN = "DEAL_UPDATE_APPLY_SKIP_REASON_NOT_CHOSEN";
const CHANGED = "DEAL_UPDATE_APPLY_SKIP_REASON_TARGET_CHANGED";

const INPUT = "今天跟各部門做完簡報了。付款是驗收後 60 天匯款，系統 3 月 15 日上線。";

async function setup(modelItems: () => unknown[] = () => []) {
  const workspace = uniqueWorkspace();
  const token = await tokenFor(workspace);
  const app = makeApp({ providers: createFakeProviders({ llm: { dealUpdate: () => ({ items: modelItems() }) } }) });
  const deal = await createDeal(app, token, workspace, "cm_suggest_deal", "五店擴點");
  let count = 0;
  const mutation = (entityId: string, base: number, id = `cm_suggest_${(count += 1)}`) => ({
    workspace_id: workspace,
    client_mutation_id: id,
    entity_id: entityId,
    base_revision: String(base),
  });
  const read = async (): Promise<ProgressJson> =>
    (await call<{ progress?: ProgressJson }>(app, "GET", `/v1/deals/${deal.dealId}`, { token })).body.progress ?? {};
  const entry = async (itemId: string) => (await read()).entries?.find((item) => item.itemId === itemId);
  const write = (itemId: string, change: Record<string, unknown>, base = 0) =>
    call(app, "POST", `/v1/deals/${deal.dealId}/progress`, {
      token,
      json: { mutation: mutation(deal.dealId, base), item_id: itemId, ...change },
    });
  const suggest = async (text = INPUT) =>
    (
      await call<SuggestionJson>(app, "POST", `/v1/deals/${deal.dealId}/update-suggestions`, {
        token,
        json: { text, clientMutationId: `cm_suggest_input_${(count += 1)}` },
      })
    ).body;
  const apply = (suggestionId: string, progressIndexes: number[], id?: string) =>
    call<ApplyJson>(app, "POST", `/v1/deals/${deal.dealId}/update-suggestions/${suggestionId}/apply`, {
      token,
      json: { mutation: mutation(suggestionId, 0, id), progress_indexes: progressIndexes },
    });
  const items = async (text = INPUT) => (await suggest(text)).items?.map((item) => item.setProgress) ?? [];
  return { app, workspace, token, deal, mutation, read, entry, write, suggest, apply, items };
}

const briefing = { kind: "set_progress", itemId: "cross_department_briefing", quote: "今天跟各部門做完簡報了" };
const terms = {
  kind: "set_progress",
  itemId: "payment_terms",
  value: { option: "acceptance_then_days", days: 60 },
  quote: "付款是驗收後 60 天匯款",
};
const method = { kind: "set_progress", itemId: "payment_method", value: "bank_transfer", quote: "付款是驗收後 60 天匯款" };
const launch = { kind: "set_progress", itemId: "launch_date", value: "2027-03-15", quote: "系統 3 月 15 日上線" };

describe("更新狀況建議勾推進清單：解析", () => {
  beforeEach(resetGlobalUsage);

  it("勾選類不帶值、條件類帶值，各附原句與當時的版本", async () => {
    const { items } = await setup(() => [briefing, terms, method, launch]);

    expect(await items()).toEqual([
      { itemId: "cross_department_briefing", quote: briefing.quote },
      { itemId: "payment_terms", quote: terms.quote, value: { paymentTerms: { option: "DEAL_PAYMENT_TERMS_OPTION_ACCEPTANCE_THEN_DAYS", days: 60 } } },
      { itemId: "payment_method", quote: method.quote, value: { paymentMethod: "DEAL_PAYMENT_METHOD_OPTION_BANK_TRANSFER" } },
      { itemId: "launch_date", quote: launch.quote, value: { date: "2027-03-15" } },
    ]);
  });

  it.each([
    ["清單上沒有的項目", { ...briefing, itemId: "poc_finished" }],
    ["小蛇卡算的項目", { ...briefing, itemId: "economic_buyer" }],
    ["有會議就自動完成的項目", { ...briefing, itemId: "first_sales_meeting" }],
    ["原句不在輸入裡", { ...briefing, quote: "我們開了跨部門會議" }],
    ["日期不是日期", { ...launch, value: "三月中" }],
    ["付款方式不是那三種", { ...method, value: "cash" }],
    ["天數沒在原句裡", { ...terms, value: { option: "acceptance_then_days", days: 90 } }],
    ["文字裡的數字沒在原句裡", { kind: "set_progress", itemId: "cooperation_and_launch_timeline", value: "4 月 1 日上線", quote: launch.quote }],
    ["條件類沒帶值", { kind: "set_progress", itemId: "payment_date", quote: launch.quote }],
  ])("%s：只丟那一項", async (_name, bad) => {
    const { items } = await setup(() => [bad, method]);

    expect((await items()).map((item) => item?.itemId)).toEqual(["payment_method"]);
  });

  it("中文數字寫的天數算有照抄", async () => {
    const text = "付款照舊，驗收後六十天。";
    const { items } = await setup(() => [{ ...terms, quote: "驗收後六十天" }]);

    expect((await items(text))[0]?.value?.paymentTerms?.days).toBe(60);
  });

  it("同一項只收一次", async () => {
    const { items } = await setup(() => [launch, { ...launch, value: "2027-03-16" }]);

    expect((await items()).map((item) => item?.value?.date)).toEqual(["2027-03-15"]);
  });

  it("已經勾過、或值一樣的不再建議；值不同的照樣建議並記下版本", async () => {
    const { items, write } = await setup(() => [briefing, method, launch]);
    await write("cross_department_briefing", { check: { done: true } });
    await write("payment_method", { term: { paymentMethod: "DEAL_PAYMENT_METHOD_OPTION_BANK_TRANSFER" } });
    await write("launch_date", { term: { date: "2027-04-01" } });

    expect(await items()).toEqual([{ itemId: "launch_date", quote: launch.quote, value: { date: "2027-03-15" }, baseRevision: "1" }]);
  });

  it("未成交的商機不建議", async () => {
    const { items, app, token, deal, mutation } = await setup(() => [briefing]);
    await call(app, "POST", `/v1/deals/${deal.dealId}/stage`, {
      token,
      json: { mutation: mutation(deal.dealId, 1), stage: "DEAL_STAGE_LOST" },
    });

    expect(await items()).toEqual([]);
  });

  it("給模型看這一案已經記下的項目與值", () => {
    const message = buildDealUpdateUserMessage(
      {
        dealId: "deal_a",
        shortName: "五店擴點",
        facts: [],
        todos: [],
        pendings: [],
        progress: {
          lost: false,
          entries: [
            { itemId: "cross_department_briefing", done: true, valueJson: null, revision: 1 },
            {
              itemId: "payment_terms",
              done: false,
              valueJson: '{"paymentTerms":{"option":"DEAL_PAYMENT_TERMS_OPTION_ACCEPTANCE_THEN_DAYS","days":30}}',
              revision: 2,
            },
          ],
        },
      },
      INPUT,
    );

    expect(message).toContain("cross_department_briefing｜跨部門提報｜已完成");
    expect(message).toContain('payment_terms｜付款條件｜已填 {"option":"acceptance_then_days","days":30}');
  });
});

describe("更新狀況建議勾推進清單：套用", () => {
  beforeEach(resetGlobalUsage);

  it("點名的才勾、才填；沒點名的照實說沒套用", async () => {
    const { suggest, apply, entry } = await setup(() => [briefing, terms, method]);
    const suggestion = await suggest();

    const applied = await apply(suggestion.suggestionId, [0, 1]);

    expect(applied.body.items.map((item) => item.reason ?? "applied")).toEqual(["applied", "applied", NOT_CHOSEN]);
    expect(await entry("cross_department_briefing")).toMatchObject({ done: true, revision: "1" });
    expect((await entry("payment_terms"))?.value?.paymentTerms?.days).toBe(60);
    expect(await entry("payment_method")).toBeUndefined();
    expect(applied.body.progress?.entries?.map((item) => item.itemId)).toEqual(["cross_department_briefing", "payment_terms"]);
  });

  it("舊手機不點名：一項都不動", async () => {
    const { suggest, apply, read } = await setup(() => [briefing, terms]);
    const suggestion = await suggest();

    await apply(suggestion.suggestionId, []);

    expect((await read()).entries ?? []).toEqual([]);
  });

  it("已經填過又讀到不同的：點名才換掉", async () => {
    const { suggest, apply, write, entry } = await setup(() => [launch]);
    await write("launch_date", { term: { date: "2027-04-01" } });
    const kept = await suggest();
    await apply(kept.suggestionId, []);
    expect((await entry("launch_date"))?.value?.date).toBe("2027-04-01");

    const replaced = await suggest();
    await apply(replaced.suggestionId, [0]);

    expect((await entry("launch_date"))?.value?.date).toBe("2027-03-15");
  });

  it("建議出來後你先自己改了：那一項不套用", async () => {
    const { suggest, apply, write, entry } = await setup(() => [launch, briefing]);
    const suggestion = await suggest();
    await write("launch_date", { term: { date: "2027-05-01" } });

    const applied = await apply(suggestion.suggestionId, [0, 1]);

    expect(applied.body.items.map((item) => item.reason ?? "applied")).toEqual([CHANGED, "applied"]);
    expect((await entry("launch_date"))?.value?.date).toBe("2027-05-01");
  });

  it("回應遺失後同一個編號再送：回一樣的結果，只記一次", async () => {
    const { suggest, apply, entry } = await setup(() => [briefing]);
    const suggestion = await suggest();

    const first = await apply(suggestion.suggestionId, [0], "cm_suggest_apply");
    const again = await apply(suggestion.suggestionId, [0], "cm_suggest_apply");

    expect(again.body).toEqual(first.body);
    expect((await entry("cross_department_briefing"))?.revision).toBe("1");
  });

  it("忽略過階段建議後，套用勾了新的一項就再提", async () => {
    const { app, token, deal, mutation, suggest, apply, read, write } = await setup(() => [briefing]);
    await write("contract_signed_back", { check: { done: true } });
    await call(app, "POST", `/v1/deals/${deal.dealId}/progress/dismiss-suggestion`, {
      token,
      json: { mutation: mutation(deal.dealId, 0), completed_item_ids: ["contract_signed_back"] },
    });
    const suggestion = await suggest();

    await apply(suggestion.suggestionId, [0]);

    expect((await read()).dismissedItemIds ?? []).toEqual([]);
  });
});
