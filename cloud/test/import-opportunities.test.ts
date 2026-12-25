/**
 * 票 #444：匯入名單完成後的「近期有機會」建議 API，以及匯入舊客戶不佔滿首頁「今天先追」。
 */
import { env, runDurableObjectAlarm, runInDurableObject } from "cloudflare:test";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

import { SummarizeFailure } from "../../contract/gen/ts/missy/v2/summarization_pb.js";
import { purgeExpiredOpportunities } from "../src/importOpportunities";
import { collectCandidates } from "../src/morningBrief";
import type { SqlExecutor } from "../src/migrations";
import { createFakeProviders } from "../src/providers/index";
import type { ImportOpportunitiesRequest } from "../src/providers/llm";
import { at, overnight, setup as setupBrief, stubModel, TODAY } from "./morning-brief-support";
import { call, makeApp, tokenFor, uniqueWorkspace, type BrandJson } from "./support";

const DAY_MS = 24 * 60 * 60 * 1000;

interface OpportunityJson {
  opportunityId: string;
  batchId: string;
  dealId: string;
  brandId: string;
  brandName: string;
  dealName: string;
  currentStage: string;
  suggestedStage: string;
  nextStep: string;
  dueDate?: string;
  quote: string;
  expiresAt: string;
}

interface OpportunityListJson {
  workspaceId: string;
  items?: OpportunityJson[];
}

async function setupWithModel(
  model: (request: ImportOpportunitiesRequest) => unknown | number = () => ({ items: [] }),
  now: () => number = () => at("2030-03-09T12:00:00"),
) {
  const seen: ImportOpportunitiesRequest[] = [];
  const app = makeApp({
    now,
    providers: createFakeProviders({
      llm: {
        importOpportunities: (request) => {
          seen.push(request);
          return model(request);
        },
      },
    }),
  });
  const workspace = uniqueWorkspace("ws_impopp");
  const token = await tokenFor(workspace, undefined, 30 * 24 * 60 * 60);
  const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(workspace));
  let seq = 0;
  const next = () => `cm_impopp_${(seq += 1)}`;
  const mutation = (entityId: string, clientMutationId = next(), baseRevision = "0") => ({
    workspace_id: workspace,
    client_mutation_id: clientMutationId,
    entity_id: entityId,
    base_revision: baseRevision,
  });

  async function importedDeal(brandName: string, dealName: string, stage = "DEAL_STAGE_PROSPECT", imported = true) {
    const brand = await call<BrandJson>(app, "POST", "/v1/brands", {
      token,
      json: { request_id: `req_${next()}`, display_name: brandName },
    });
    const deal = await call<{ deal: { dealId: string; brandId: string; revision: string } }>(
      app,
      "POST",
      `/v1/brands/${brand.body.brandId}/deals`,
      {
        token,
        json: {
          mutation: mutation(brand.body.brandId),
          brand_id: brand.body.brandId,
          short_name: dealName,
          stage,
          imported,
        },
      },
    );
    expect(deal.status).toBe(201);
    return { dealId: deal.body.deal.dealId, brandId: deal.body.deal.brandId, brandName, dealName };
  }

  async function importedNote(dealId: string, text: string, occurredOn: string, imported = true) {
    const res = await call(app, "POST", `/v1/deals/${dealId}/notes`, {
      token,
      json: { mutation: mutation(dealId), text, occurred_on: occurredOn, imported },
    });
    expect([200, 201]).toContain(res.status);
  }

  async function importedTodo(dealId: string, text: string, dueDate: string, imported = true) {
    const res = await call<{ todo: { todoId: string } }>(app, "POST", `/v1/deals/${dealId}/todos`, {
      token,
      json: { mutation: mutation(dealId), text, due_date: dueDate, imported },
    });
    expect(res.status).toBe(200);
    return res.body.todo.todoId;
  }

  async function stage(dealId: string, toStage: string) {
    const snap = await call<{ deal: { revision: string } }>(app, "GET", `/v1/deals/${dealId}`, { token });
    const res = await call(app, "POST", `/v1/deals/${dealId}/stage`, {
      token,
      json: { mutation: mutation(dealId, next(), snap.body.deal.revision), stage: toStage },
    });
    expect(res.status).toBe(200);
  }

  async function rename(dealId: string, shortName: string) {
    const snap = await call<{ deal: { revision: string } }>(app, "GET", `/v1/deals/${dealId}`, { token });
    const res = await call(app, "POST", `/v1/deals/${dealId}/renames`, {
      token,
      json: { mutation: mutation(dealId, next(), snap.body.deal.revision), short_name: shortName },
    });
    expect(res.status).toBe(200);
  }

  return {
    app,
    workspace,
    token,
    stub,
    seen,
    mutation,
    importedDeal,
    importedNote,
    importedTodo,
    stage,
    rename,
    generate: (batchId: string, today: string, candidates: { deal_id: string; brand_id: string; source_lines: string[] }[]) =>
      call<OpportunityListJson>(app, "POST", "/v1/brand-imports/opportunities", {
        token,
        json: { batch_id: batchId, today, candidates },
      }),
    list: () => call<OpportunityListJson>(app, "GET", "/v1/brand-imports/opportunities", { token }),
    act: (opportunityId: string, kind: "ADOPT" | "SNOOZE" | "REMOVE", extra: Record<string, unknown> = {}, id = next()) =>
      call<{ status?: string }>(app, "POST", `/v1/brand-imports/opportunities/${opportunityId}/actions`, {
        token,
        json: { mutation: mutation(opportunityId, id), kind: `IMPORT_OPPORTUNITY_ACTION_KIND_${kind}`, ...extra },
      }),
    alarm: () => runDurableObjectAlarm(stub),
    todoAction: (todoId: string, kind: string) =>
      call(app, "POST", `/v1/todos/${todoId}/actions`, { token, json: { mutation: mutation(todoId, next(), "1"), kind } }),
  };
}

beforeEach(() => {
  vi.useFakeTimers({ toFake: ["Date"] });
  vi.setSystemTime(at("2030-03-09T12:00:00"));
});

afterEach(() => {
  vi.useRealTimers();
  vi.unstubAllGlobals();
});

describe("近期有機會建議 API（票 #444）", () => {
  it("只留原文找得到、不含電話代號、沒編造數字、不重複品牌、最多 5 家的建議", async () => {
    const names = ["山霧美業", "泓宇餐飲", "晨光髮藝", "小島咖啡", "禾日選物", "海風書店"];
    let currentDeals: { dealId: string; brandId: string }[] = [];
    const ctx = await setupWithModel(() => ({
      items: [
        // 合格 #1
        { dealId: currentDeals[0]!.dealId, suggestedStage: "NEGOTIATION", nextStep: "約陳老闆談價格", dueDate: "2030-03-15", quote: "報價 80 萬，嫌貴" },
        // 同一家重複 → 丟
        { dealId: currentDeals[0]!.dealId, suggestedStage: "PROPOSAL", nextStep: "再寄一次", dueDate: "", quote: "報價 80 萬，嫌貴" },
        // 引句不在原文 → 丟
        { dealId: currentDeals[1]!.dealId, suggestedStage: "PROPOSAL", nextStep: "寄方案", dueDate: "", quote: "他說一定會簽約" },
        // 引句含〔電話1〕 → 丟
        { dealId: currentDeals[1]!.dealId, suggestedStage: "PROPOSAL", nextStep: "打電話", dueDate: "", quote: "打 〔電話1〕 確認" },
        // nextStep 編造數字 → 丟
        { dealId: currentDeals[1]!.dealId, suggestedStage: "PROPOSAL", nextStep: "報價 999 萬", dueDate: "", quote: "想先看會員方案" },
        // 合格 #2～#6（應只收前 5 家）
        { dealId: currentDeals[1]!.dealId, suggestedStage: "PROPOSAL", nextStep: "寄會員方案給林經理", dueDate: "bad-date", quote: "想先看會員方案" },
        { dealId: currentDeals[2]!.dealId, suggestedStage: "PROPOSAL", nextStep: "跟進試用", dueDate: "", quote: "本週安排試用" },
        { dealId: currentDeals[3]!.dealId, suggestedStage: "PROSPECT", nextStep: "約初訪", dueDate: "", quote: "下週想了解方案" },
        { dealId: currentDeals[4]!.dealId, suggestedStage: "NEGOTIATION", nextStep: "確認合約條款", dueDate: "", quote: "合約法務審核中" },
        { dealId: currentDeals[5]!.dealId, suggestedStage: "PROPOSAL", nextStep: "補寄簡報", dueDate: "", quote: "請再寄簡報" },
      ],
    }));
    const lines = [
      "山霧美業 報價 80 萬，嫌貴",
      "泓宇餐飲 林經理 打 〔電話1〕 確認 想先看會員方案",
      "晨光髮藝 本週安排試用",
      "小島咖啡 下週想了解方案",
      "禾日選物 合約法務審核中",
      "海風書店 請再寄簡報",
    ];
    currentDeals = [];
    for (const name of names) currentDeals.push(await ctx.importedDeal(name, `${name}案`));
    const res = await ctx.generate(
      "batch_01",
      "2030-03-09",
      currentDeals.map((deal, i) => ({ deal_id: deal.dealId, brand_id: deal.brandId, source_lines: [lines[i]!] })),
    );

    expect(res.status).toBe(200);
    expect(res.body.items?.map((item) => [item.brandName, item.suggestedStage, item.nextStep, item.dueDate ?? "", item.quote])).toEqual([
      ["山霧美業", "DEAL_STAGE_NEGOTIATION", "約陳老闆談價格", "2030-03-15", "報價 80 萬，嫌貴"],
      ["泓宇餐飲", "DEAL_STAGE_PROPOSAL", "寄會員方案給林經理", "", "想先看會員方案"],
      ["晨光髮藝", "DEAL_STAGE_PROPOSAL", "跟進試用", "", "本週安排試用"],
      ["小島咖啡", "DEAL_STAGE_PROSPECT", "約初訪", "", "下週想了解方案"],
      ["禾日選物", "DEAL_STAGE_NEGOTIATION", "確認合約條款", "", "合約法務審核中"],
    ]);
  });

  it("模型說沒有近期有機會的：回空陣列", async () => {
    const ctx = await setupWithModel(() => ({ items: [] }));
    const deal = await ctx.importedDeal("舊客戶", "舊案");
    const res = await ctx.generate("batch_empty", "2030-03-09", [
      { deal_id: deal.dealId, brand_id: deal.brandId, source_lines: ["舊客戶 半年沒聯絡"] },
    ]);

    expect(res.status).toBe(200);
    expect(res.body.items ?? []).toEqual([]);
  });

  it("同一個 batch_id 重送不重複產生、不再叫模型；失敗時不鎖住，下次能重試", async () => {
    let calls = 0;
    let fail = true;
    let targetId = "";
    const ctx = await setupWithModel(() => {
      calls += 1;
      if (fail) return 1; // SummarizeFailure.UPSTREAM_UNAVAILABLE
      return { items: [{ dealId: targetId, suggestedStage: "PROPOSAL", nextStep: "寄報價", dueDate: "", quote: "想看報價" }] };
    });
    const deal = await ctx.importedDeal("山霧美業", "會員案");
    targetId = deal.dealId;
    const candidates = [{ deal_id: deal.dealId, brand_id: deal.brandId, source_lines: ["山霧美業 想看報價"] }];

    const failed = await ctx.generate("batch_retry", "2030-03-09", candidates);
    expect(failed.status).toBeGreaterThanOrEqual(500);
    expect(calls).toBe(1);

    fail = false;
    const first = await ctx.generate("batch_retry", "2030-03-09", candidates);
    expect(first.status).toBe(200);
    expect(first.body.items).toHaveLength(1);
    expect(calls).toBe(2);

    const replay = await ctx.generate("batch_retry", "2030-03-09", candidates);
    expect(replay.status).toBe(200);
    expect(replay.body.items).toEqual(first.body.items);
    expect(calls).toBe(2);
  });

  it("商機結束或被移除後卡片不再顯示；7 天後自動收掉；別的帳號看不到也改不到", async () => {
    let nowMs = at("2030-03-09T12:00:00");
    let dealIds: string[] = [];
    const ctx = await setupWithModel(
      () => ({
        items: [
          { dealId: dealIds[0]!, suggestedStage: "PROPOSAL", nextStep: "追報價", dueDate: "", quote: "想看報價" },
          { dealId: dealIds[1]!, suggestedStage: "NEGOTIATION", nextStep: "確認合約", dueDate: "", quote: "談合約" },
        ],
      }),
      () => nowMs,
    );
    const a = await ctx.importedDeal("山霧美業", "甲案");
    const b = await ctx.importedDeal("泓宇餐飲", "乙案");
    dealIds = [a.dealId, b.dealId];

    const created = await ctx.generate("batch_life", "2030-03-09", [
      { deal_id: a.dealId, brand_id: a.brandId, source_lines: ["想看報價"] },
      { deal_id: b.dealId, brand_id: b.brandId, source_lines: ["談合約"] },
    ]);
    expect(created.body.items).toHaveLength(2);

    // 跨帳號隔離
    const stranger = await setupWithModel();
    expect((await stranger.list()).body.items ?? []).toEqual([]);
    expect((await stranger.act(created.body.items![0]!.opportunityId, "REMOVE")).status).toBe(404);

    // 商機結束 → 不再顯示
    await ctx.stage(a.dealId, "DEAL_STAGE_WON");
    expect((await ctx.list()).body.items?.map((item) => item.dealId)).toEqual([b.dealId]);

    // 6 天 23 小時還在
    nowMs = at("2030-03-09T12:00:00") + 7 * DAY_MS - 3_600_000;
    expect((await ctx.list()).body.items?.map((item) => item.dealId)).toEqual([b.dealId]);

    // 滿 7 天自動收掉
    nowMs = at("2030-03-09T12:00:00") + 7 * DAY_MS + 1_000;
    expect((await ctx.list()).body.items ?? []).toEqual([]);
  });

  it("左滑稍後明天再出現、移除記進移除紀錄、採用後不能再移除或稍後", async () => {
    let nowMs = at("2030-03-09T12:00:00");
    let dealIds: string[] = [];
    const ctx = await setupWithModel(
      () => ({
        items: dealIds.map((dealId) => ({ dealId, suggestedStage: "PROPOSAL", nextStep: "追報價", dueDate: "", quote: "想看報價" })),
      }),
      () => nowMs,
    );
    const a = await ctx.importedDeal("甲牌", "甲案");
    const b = await ctx.importedDeal("乙牌", "乙案");
    const c = await ctx.importedDeal("丙牌", "丙案");
    dealIds = [a.dealId, b.dealId, c.dealId];

    const created = await ctx.generate("batch_act", "2030-03-09", dealIds.map((dealId, i) => ({
      deal_id: dealId,
      brand_id: [a, b, c][i]!.brandId,
      source_lines: ["想看報價"],
    })));
    const [cardA, cardB, cardC] = created.body.items!;

    expect((await ctx.act(cardA!.opportunityId, "SNOOZE")).body.status).toBe("RECEIPT_STATUS_APPLIED");
    expect((await ctx.act(cardB!.opportunityId, "REMOVE", { removal_reason: "SUPPRESSION_REASON_TOO_EARLY" })).body.status).toBe("RECEIPT_STATUS_APPLIED");
    expect((await ctx.act(cardC!.opportunityId, "ADOPT")).body.status).toBe("RECEIPT_STATUS_APPLIED");
    expect((await ctx.act(cardC!.opportunityId, "REMOVE")).body.status).toBe("RECEIPT_STATUS_CONFLICT");
    expect((await ctx.list()).body.items ?? []).toEqual([]);

    // 隔天：稍後那張回來（7 天內）
    nowMs = at("2030-03-10T09:00:00");
    expect((await ctx.list()).body.items?.map((item) => item.opportunityId)).toEqual([cardA!.opportunityId]);

    // 移除建議不塞假待辦（免得舊客戶誤進「今天先追」或擋住整批復原）
    const snapB = await call<{ todos?: { text: string; state: string }[] }>(ctx.app, "GET", `/v1/deals/${b.dealId}`, { token: ctx.token });
    expect(snapB.body.todos ?? []).toEqual([]);
  });

  it("已經在首頁「今天先追」的品牌，不再出現在「近期有機會」", async () => {
    const brief = await setupBrief();
    const existing = await brief.deal("山霧美業", "舊案");
    await brief.note(existing.dealId, "寄出報價單", "2030-03-04");
    stubModel(() => [{ dealId: existing.dealId, reason: "6 天沒有新往來", nextStep: "打電話問報價" }]);
    await overnight(brief);
    expect((await brief.brief()).items?.map((item) => item.brandId)).toEqual([existing.brandId]);

    let targetDeal = "";
    const oppApp = makeApp({
      now: () => at("2030-03-10T09:00:00"),
      providers: createFakeProviders({
        llm: {
          importOpportunities: () => ({
            items: [{ dealId: targetDeal, suggestedStage: "PROPOSAL", nextStep: "跟進", dueDate: "", quote: "想再談" }],
          }),
        },
      }),
    });
    const newDeal = await call<{ deal: { dealId: string } }>(oppApp, "POST", `/v1/brands/${existing.brandId}/deals`, {
      token: brief.token,
      json: { mutation: brief.mutation(existing.brandId), brand_id: existing.brandId, short_name: "新案", imported: true },
    });
    targetDeal = newDeal.body.deal.dealId;

    const gen = await call<OpportunityListJson>(oppApp, "POST", "/v1/brand-imports/opportunities", {
      token: brief.token,
      json: { batch_id: "batch_dup_brief", today: TODAY, candidates: [{ deal_id: targetDeal, brand_id: existing.brandId, source_lines: ["想再談"] }] },
    });
    expect(gen.status).toBe(200);
    expect(gen.body.items ?? []).toEqual([]);
  });
});

describe("匯入的舊客戶不佔滿首頁「今天先追」（票 #444）", () => {
  it("匯入 40 家半年沒聯絡的舊客戶（含匯入前就過期的待辦）：隔天候選與沒匯入時一樣", async () => {
    const ctx = await setupWithModel();
    const regular = await ctx.importedDeal("既有客戶", "既有案", "DEAL_STAGE_PROPOSAL", false);
    await ctx.importedNote(regular.dealId, "昨天剛聯絡", "2030-03-09", false);

    const before = await runInDurableObject(ctx.stub, (_i, state) =>
      collectCandidates(state.storage.sql as unknown as SqlExecutor, at("2030-03-10T03:00:05")).map((c) => c.dealId),
    );
    expect(before).toEqual([regular.dealId]);

    for (let i = 0; i < 40; i += 1) {
      const d = await ctx.importedDeal(`舊客戶${i}`, `舊案${i}`, "DEAL_STAGE_PROSPECT", true);
      await ctx.importedNote(d.dealId, "半年前拜訪過", "2029-09-01", true);
      if (i < 10) await ctx.importedTodo(d.dealId, "早就過期的待辦", "2029-10-01", true);
    }

    const after = await runInDurableObject(ctx.stub, (_i, state) =>
      collectCandidates(state.storage.sql as unknown as SqlExecutor, at("2030-03-10T03:00:05")).map((c) => c.dealId),
    );
    expect(after).toEqual(before);
  });

  it("匯入的商機在使用者動過後（改階段、加非匯入待辦、改名、手動往來），或檔案待辦在匯入後到期，才進「今天先追」", async () => {
    const ctx = await setupWithModel();
    const untouched = await ctx.importedDeal("沒動過", "案0", "DEAL_STAGE_PROSPECT", true);
    const staged = await ctx.importedDeal("改階段", "案1", "DEAL_STAGE_PROSPECT", true);
    const addedTodo = await ctx.importedDeal("加待辦", "案2", "DEAL_STAGE_PROSPECT", true);
    const noted = await ctx.importedDeal("新往來", "案3", "DEAL_STAGE_PROSPECT", true);
    const futureTodo = await ctx.importedDeal("未來到期", "案4", "DEAL_STAGE_PROSPECT", true);

    await ctx.stage(staged.dealId, "DEAL_STAGE_PROPOSAL");
    await ctx.importedTodo(addedTodo.dealId, "採用建議加的待辦", "2030-03-12", false);
    await ctx.importedNote(noted.dealId, "今天打電話", "2030-03-09", false);
    await ctx.importedTodo(futureTodo.dealId, "匯入後才到期", "2030-03-11", true);

    // 匯入隔天（2030-03-10）：futureTodo 還沒到期，不該出現
    const day1 = await runInDurableObject(ctx.stub, (_i, state) =>
      collectCandidates(state.storage.sql as unknown as SqlExecutor, at("2030-03-10T03:00:05")).map((c) => c.dealId),
    );
    expect(new Set(day1)).toEqual(new Set([staged.dealId, addedTodo.dealId, noted.dealId]));
    expect(day1).not.toContain(untouched.dealId);
    expect(day1).not.toContain(futureTodo.dealId);

    // 到 2030-03-11：futureTodo 到期了，應該進入候選
    const day2 = await runInDurableObject(ctx.stub, (_i, state) =>
      collectCandidates(state.storage.sql as unknown as SqlExecutor, at("2030-03-11T03:00:05")).map((c) => c.dealId),
    );
    expect(new Set(day2)).toEqual(new Set([staged.dealId, addedTodo.dealId, noted.dealId, futureTodo.dealId]));
    expect(day2).not.toContain(untouched.dealId);
  });
});

describe("審查 #456", () => {
  it("一次匯入 61 個商機：照樣挑得出近期有機會的", async () => {
    let target = "";
    const ctx = await setupWithModel(() => ({
      items: [{ dealId: target, suggestedStage: "PROPOSAL", nextStep: "寄報價", dueDate: "", quote: "想看報價" }],
    }));
    const deals: { dealId: string; brandId: string }[] = [];
    for (let i = 0; i < 61; i += 1) deals.push(await ctx.importedDeal(`客戶${i}`, `案子${i}`));
    target = deals[0]!.dealId;
    const res = await ctx.generate(
      "batch_61",
      "2030-03-09",
      deals.map((deal, i) => ({ deal_id: deal.dealId, brand_id: deal.brandId, source_lines: [i === 0 ? "客戶0 想看報價" : `客戶${i} 半年沒聯絡`] })),
    );
    expect(res.status).toBe(200);
    expect(res.body.items?.map((item) => item.dealId)).toEqual([target]);
  });

  it("移除「近期有機會」的建議，不會讓那個舊客戶隔天進「今天先追」", async () => {
    let target = "";
    const ctx = await setupWithModel(() => ({
      items: [{ dealId: target, suggestedStage: "PROPOSAL", nextStep: "寄報價", dueDate: "", quote: "想看報價" }],
    }));
    const deal = await ctx.importedDeal("山霧美業", "會員案");
    await ctx.importedNote(deal.dealId, "半年前拜訪過", "2029-09-01");
    target = deal.dealId;
    const made = await ctx.generate("batch_rm", "2030-03-09", [{ deal_id: deal.dealId, brand_id: deal.brandId, source_lines: ["想看報價"] }]);
    const candidates = () =>
      runInDurableObject(ctx.stub, (_i, state) =>
        collectCandidates(state.storage.sql as unknown as SqlExecutor, at("2030-03-10T03:00:05")).map((c) => c.dealId),
      );
    expect(await candidates()).toEqual([]);
    expect((await ctx.act(made.body.items![0]!.opportunityId, "REMOVE")).body.status).toBe("RECEIPT_STATUS_APPLIED");
    expect(await candidates()).toEqual([]);
  });

  it("下一步不出現〔電話N〕代號", async () => {
    let target = "";
    const ctx = await setupWithModel(() => ({
      items: [{ dealId: target, suggestedStage: "PROPOSAL", nextStep: "打〔電話1〕約王經理", dueDate: "", quote: "想看報價" }],
    }));
    const deal = await ctx.importedDeal("山霧美業", "會員案");
    target = deal.dealId;
    const res = await ctx.generate("batch_tok", "2030-03-09", [
      { deal_id: deal.dealId, brand_id: deal.brandId, source_lines: ["王經理 〔電話1〕 想看報價"] },
    ]);
    expect(res.status).toBe(200);
    expect((res.body.items ?? []).filter((item) => item.nextStep.includes("〔電話"))).toEqual([]);
  });

  it("引句帶〔號碼N〕代號的不給：那不是檔案原文", async () => {
    let target = "";
    const ctx = await setupWithModel(() => ({
      items: [{ dealId: target, suggestedStage: "NEGOTIATION", nextStep: "約陳老闆談價格", dueDate: "", quote: "報價 〔號碼1〕，嫌貴" }],
    }));
    const deal = await ctx.importedDeal("山霧美業", "會員案");
    target = deal.dealId;
    const res = await ctx.generate("batch_num", "2030-03-09", [
      { deal_id: deal.dealId, brand_id: deal.brandId, source_lines: ["山霧美業 報價 〔號碼1〕，嫌貴"] },
    ]);
    expect(res.status).toBe(200);
    expect(JSON.stringify(res.body.items ?? [])).not.toContain("〔號碼");
  });
});

describe("審查 #456 第二輪", () => {
  it("一次匯入 65 個商機：前 60 個已經挑滿 5 家時，後面更值得追的照樣出現", async () => {
    // 假模型照急迫程度挑：「本週要簽約」排在「想看報價」前面，一次最多 5 家。
    const ctx = await setupWithModel((request) => {
      const urgent = (candidate: (typeof request.candidates)[number]) => (candidate.sourceLines[0]!.includes("本週要簽約") ? 0 : 1);
      return {
        items: [...request.candidates].sort((x, y) => urgent(x) - urgent(y)).slice(0, 5).map((candidate) => ({
          dealId: candidate.dealId, suggestedStage: "PROPOSAL", nextStep: "約時間談", dueDate: "", quote: candidate.sourceLines[0]!,
        })),
      };
    });
    const deals: { dealId: string; brandId: string }[] = [];
    for (let i = 0; i < 65; i += 1) deals.push(await ctx.importedDeal(`客戶${i}`, `案子${i}`));
    const res = await ctx.generate(
      "batch_65",
      "2030-03-09",
      deals.map((deal, i) => ({ deal_id: deal.dealId, brand_id: deal.brandId, source_lines: [i === 64 ? "本週要簽約" : "想看報價"] })),
    );
    expect(res.status).toBe(200);
    expect(res.body.items).toHaveLength(5);
    expect(res.body.items!.map((item) => item.dealId)).toContain(deals[64]!.dealId);
  });

  it("超過一批時第二次呼叫失敗，不留半份結果而且可以重試", async () => {
    let calls = 0;
    const ctx = await setupWithModel((request) => {
      calls += 1;
      // 兩批各挑 1 家後，第三次（最終比較）失敗；重試時全部成功。
      if (calls === 3) return SummarizeFailure.UPSTREAM_UNAVAILABLE;
      const urgent = (candidate: (typeof request.candidates)[number]) => (candidate.sourceLines[0]!.includes("本週要簽約") ? 0 : 1);
      return {
        items: [...request.candidates].sort((x, y) => urgent(x) - urgent(y)).slice(0, 5).map((candidate) => ({
          dealId: candidate.dealId, suggestedStage: "PROPOSAL", nextStep: "約時間談", dueDate: "", quote: candidate.sourceLines[0]!,
        })),
      };
    });
    const deals: { dealId: string; brandId: string }[] = [];
    for (let i = 0; i < 65; i += 1) deals.push(await ctx.importedDeal(`客戶${i}`, `案子${i}`));
    const payload = deals.map((deal, i) => ({ deal_id: deal.dealId, brand_id: deal.brandId, source_lines: [i === 64 ? "本週要簽約" : "想看報價"] }));

    const first = await ctx.generate("batch_retry_final", "2030-03-09", payload);
    expect(first.status).toBe(502);
    expect(calls).toBe(3);
    expect((await ctx.list()).body.items ?? []).toEqual([]);

    const second = await ctx.generate("batch_retry_final", "2030-03-09", payload);
    expect(second.status).toBe(200);
    expect(second.body.items).toHaveLength(5);
    expect(second.body.items!.map((item) => item.dealId)).toContain(deals[64]!.dealId);
    expect(calls).toBe(6);
  });

  it("移除建議時點的原因要留下來：之後這家進「今天先追」候選時，模型看得到他移除過什麼、為什麼", async () => {
    let target = "";
    const ctx = await setupWithModel(() => ({
      items: [{ dealId: target, suggestedStage: "PROPOSAL", nextStep: "寄報價", dueDate: "", quote: "想看報價" }],
    }));
    const deal = await ctx.importedDeal("山霧美業", "會員案");
    target = deal.dealId;
    const made = await ctx.generate("batch_reason", "2030-03-09", [{ deal_id: deal.dealId, brand_id: deal.brandId, source_lines: ["想看報價"] }]);
    await ctx.act(made.body.items![0]!.opportunityId, "REMOVE", { removal_reason: "SUPPRESSION_REASON_TOO_EARLY" });
    await ctx.importedNote(deal.dealId, "今天打電話", "2030-03-09", false);

    const candidates = await runInDurableObject(ctx.stub, (_i, state) =>
      collectCandidates(state.storage.sql as unknown as SqlExecutor, at("2030-03-10T03:00:05")),
    );
    expect(candidates.map((c) => [c.dealId, c.removed])).toEqual([[deal.dealId, ["寄報價（時機太早）"]]]);
  });

  it("建議過期清掉之後，移除原因還在（含以後別推這類）", async () => {
    let nowMs = at("2030-03-09T12:00:00");
    let target = "";
    const ctx = await setupWithModel(
      () => ({
        items: [{ dealId: target, suggestedStage: "PROPOSAL", nextStep: "寄報價", dueDate: "", quote: "想看報價" }],
      }),
      () => nowMs,
    );
    const deal = await ctx.importedDeal("山霧美業", "會員案");
    target = deal.dealId;
    const made = await ctx.generate("batch_expire_reason", "2030-03-09", [{ deal_id: deal.dealId, brand_id: deal.brandId, source_lines: ["想看報價"] }]);
    await ctx.act(made.body.items![0]!.opportunityId, "REMOVE", { removal_reason: "SUPPRESSION_REASON_DONT_SUGGEST_THIS_KIND" });
    await ctx.importedNote(deal.dealId, "今天打電話", "2030-03-09", false);

    // 超過 7 天建議過期並由 alarm 清理，但在 14 天移除保留窗內。
    nowMs = at("2030-03-18T12:00:00");
    await runInDurableObject(ctx.stub, (_i, state) =>
      purgeExpiredOpportunities(state.storage.sql as unknown as SqlExecutor, nowMs),
    );
    expect((await ctx.list()).body.items ?? []).toEqual([]);
    const leftover = await runInDurableObject(ctx.stub, (_i, state) =>
      (state.storage.sql as unknown as SqlExecutor).exec("SELECT COUNT(*) AS count FROM import_opportunity").one() as { count: number },
    );
    expect(leftover.count).toBe(0);

    const candidates = await runInDurableObject(ctx.stub, (_i, state) =>
      collectCandidates(state.storage.sql as unknown as SqlExecutor, nowMs),
    );
    expect(candidates.map((c) => [c.dealId, c.removed, c.dontSuggest])).toEqual([[deal.dealId, ["寄報價"], ["寄報價"]]]);
  });

  it("移除建議之後，整批復原仍收得回這個商機，且移除紀錄跟著收掉", async () => {
    let target = "";
    const ctx = await setupWithModel(() => ({
      items: [{ dealId: target, suggestedStage: "PROPOSAL", nextStep: "寄報價", dueDate: "", quote: "想看報價" }],
    }));
    const deal = await ctx.importedDeal("山霧美業", "會員案");
    target = deal.dealId;
    const made = await ctx.generate("batch_undo", "2030-03-09", [{ deal_id: deal.dealId, brand_id: deal.brandId, source_lines: ["想看報價"] }]);
    await ctx.act(made.body.items![0]!.opportunityId, "REMOVE", { removal_reason: "SUPPRESSION_REASON_TOO_EARLY" });
    expect((await call(ctx.app, "POST", `/v1/deals/${deal.dealId}/undo-create`, { token: ctx.token })).status).toBe(200);
    const removedCount = await runInDurableObject(ctx.stub, (_i, state) =>
      (state.storage.sql as unknown as SqlExecutor).exec("SELECT COUNT(*) AS count FROM import_opportunity_removed WHERE deal_id = ?", deal.dealId).one() as { count: number },
    );
    expect(removedCount.count).toBe(0);
  });
});
