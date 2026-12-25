import { beforeEach, describe, expect, it, vi } from "vitest";
import { FacetEvidenceStatus } from "../../contract/gen/ts/missy/v2/meddic_pb.js";
import { SummarizeFailure } from "../../contract/gen/ts/missy/v2/summarization_pb.js";
import { createFakeProviders } from "../src/providers/index";
import { createOpenkodoLlmClient } from "../src/providers/openkodo";
import { whitelistedSpecs, ZdrEndpoint } from "../src/providers/zdr";
import { FIXED_DRAFT_PLAN, type DraftPlan, type DraftRequest } from "../src/providers/llm";
import { echoed, fakeUpstream, TEST_CODE, type FakeReply } from "./fake-upstream";
import {
  BRAND_QINGHE,
  call,
  createDraft,
  draftRequestJson,
  makeApp,
  pendingByKey,
  quotaUsage,
  resetGlobalUsage,
  storageContains,
  tokenFor,
  uniqueWorkspace,
  uploadSegments,
  type DraftJson,
} from "./support";

function llmEndpoint(): ZdrEndpoint {
  const spec = whitelistedSpecs().find((candidate) => candidate.kind === "llm");
  if (spec === undefined) throw new Error("ZDR 白名單缺少 LLM endpoint");
  return ZdrEndpoint.approve(spec);
}

function sseReply(content: string): FakeReply {
  return {
    sse: [
      `data: ${JSON.stringify({ choices: [{ delta: { content: echoed(content) } }] })}\n\n`,
      "data: [DONE]\n\n",
    ],
  };
}

const RECORDING = "rec_qinghe_20261211";
const NEEDLE = "機密原話-不可落地-9f2c";

type Mutable<T> = { -readonly [K in keyof T]: Mutable<T[K]> };

describe("會後草稿", () => {
  // 全域 token 上限跨測試累計；每個測試從 0 開始，429 才是這個測試造成的。
  beforeEach(resetGlobalUsage);
  it("一份草稿同時帶摘要、待查、待辦、兩封信稿與 MEDDIC", async () => {
    const workspace = uniqueWorkspace();
    const app = makeApp();
    const token = await tokenFor(workspace);
    await uploadSegments(app, token, RECORDING, 5);
    const draft = await createDraft(app, token, RECORDING);

    expect(draft.draftId).toBe("draft_qinghe_20261211");
    expect(draft.revision).toBe("1");
    expect(draft.summary.conclusion.length).toBeGreaterThan(0);
    expect(draft.pending.map((item) => item.questionKey).sort()).toEqual(["budget_owner", "decision_process", "quant_target"]);
    expect(draft.pending.every((item) => item.status === "PENDING_STATUS_OPEN")).toBe(true);
    // 模型標的可確認旗標要原樣帶給手機：陳述 true，問句／占位 false。
    expect(pendingByKey(draft, "budget_owner").confirmable).toBe(true);
    // proto3 JSON 會省略預設值 false；手機讀不到就是 false。
    expect(pendingByKey(draft, "quant_target").confirmable ?? false).toBe(false);
    expect(pendingByKey(draft, "decision_process").confirmable ?? false).toBe(false);
    expect(draft.todos.length).toBe(2);
    expect(draft.letters.map((letter) => letter.channel).sort()).toEqual(["LETTER_CHANNEL_EMAIL", "LETTER_CHANNEL_LINE"]);
    expect(draft.evidence.map((item) => item.facetKey).sort()).toEqual(["E", "M"]);
    expect(draft.items.map((item) => item.kind)).toEqual([
      "DRAFT_ITEM_KIND_PENDING",
      "DRAFT_ITEM_KIND_PENDING",
      "DRAFT_ITEM_KIND_PENDING",
      "DRAFT_ITEM_KIND_TODO",
      "DRAFT_ITEM_KIND_TODO",
      "DRAFT_ITEM_KIND_LETTER",
      "DRAFT_ITEM_KIND_LETTER",
    ]);
    expect(draft.transcript?.coverage).toBe("TRANSCRIPT_COVERAGE_FULL");
    expect(draft.brandFacts ?? []).toEqual([]);
  });

  it("引用一律用 LocalSourceRef（座標＋短摘錄＋段落 digest），不帶完整原話", async () => {
    const workspace = uniqueWorkspace();
    const app = makeApp();
    const token = await tokenFor(workspace);
    await uploadSegments(app, token, RECORDING, 5);
    const draft = await createDraft(app, token, RECORDING, BRAND_QINGHE, `林經理：總部這邊就能簽。${NEEDLE}`);

    const point = draft.summary.points.find((item) => item.pendingId !== undefined);
    expect(point?.sourceRef).toMatchObject({
      recordingId: RECORDING,
      startMs: "258000",
      endMs: "266000",
      excerpt: "總部這邊就能簽",
      deviceId: "device_record_phone",
      localDigest: "sha256_seg_0",
    });
    const evidence = draft.evidence.find((item) => item.facetKey === "E");
    expect(evidence?.sourceRefs[0]?.excerpt).toBe("總部這邊就能簽");
    // 完整逐字稿不上雲：摘要引用只有短摘錄，正文不存在任何欄位。
    expect(JSON.stringify(draft)).not.toContain(NEEDLE);
    expect(await storageContains(workspace, NEEDLE)).toBe(false);
  });

  it("模型不能把 MEDDIC 證據寫成 user／confirmed", async () => {
    const plan = structuredClone(FIXED_DRAFT_PLAN) as Mutable<DraftPlan>;
    plan.evidence.push(
      {
        facetKey: "D1",
        status: FacetEvidenceStatus.USER as unknown as DraftPlan["evidence"][number]["status"],
        point: "應該是使用者補的",
      },
      {
        facetKey: "C",
        status: FacetEvidenceStatus.CONFIRMED as unknown as DraftPlan["evidence"][number]["status"],
        point: "應該是確認過的",
      },
    );
    const app = makeApp({ providers: createFakeProviders({ llm: { plan } }) });
    const token = await tokenFor(uniqueWorkspace());

    const draft = await createDraft(app, token, RECORDING);

    expect(draft.evidence.map((item) => item.status)).toEqual([
      "FACET_EVIDENCE_STATUS_EVIDENCE",
      "FACET_EVIDENCE_STATUS_PENDING",
    ]);
    expect(draft.evidence.map((item) => item.point)).not.toContain("應該是使用者補的");
    expect(draft.evidence.map((item) => item.point)).not.toContain("應該是確認過的");
  });

  it("摘錄只留 60 字；待查與待辦不存摘錄", async () => {
    const marker = "TAIL-不可落地-摘錄尾巴";
    const longExcerpt = "摘".repeat(70) + marker;
    const plan = structuredClone(FIXED_DRAFT_PLAN) as Mutable<DraftPlan>;
    for (const point of plan.summary.points) {
      if (point.sourceRef) point.sourceRef.excerpt = longExcerpt;
    }
    for (const pending of plan.pending) {
      if (pending.nearest) pending.nearest.excerpt = longExcerpt;
    }
    for (const todo of plan.todos) {
      if (todo.sourceRef) todo.sourceRef.excerpt = longExcerpt;
    }
    for (const evidence of plan.evidence) {
      for (const ref of evidence.sourceRefs ?? []) ref.excerpt = longExcerpt;
    }
    const app = makeApp({ providers: createFakeProviders({ llm: { plan } }) });
    const token = await tokenFor(uniqueWorkspace());

    const draft = await createDraft(app, token, RECORDING);

    const point = draft.summary.points.find((item) => item.sourceRef !== undefined);
    expect(point?.sourceRef?.excerpt).toHaveLength(60);
    expect(point?.sourceRef?.excerpt).toBe("摘".repeat(60));
    const evidence = draft.evidence.find((item) => item.facetKey === "E");
    expect(evidence?.sourceRefs[0]?.excerpt).toHaveLength(60);
    const pending = draft.pending.find((item) => item.questionKey === "budget_owner") as
      | (typeof draft.pending)[number] & { nearestSourceRef?: { excerpt?: string } }
      | undefined;
    expect(pending?.nearestSourceRef?.excerpt ?? "").toBe("");
    const todo = draft.todos.find((item) => item.text.includes("POS 欄位對照表")) as
      | (typeof draft.todos)[number] & { sourceRef?: { excerpt?: string } }
      | undefined;
    expect(todo?.sourceRef?.excerpt ?? "").toBe("");
    expect(JSON.stringify(draft)).not.toContain(marker);
  });

  it("待辦只有日期時不帶時刻", async () => {
    const workspace = uniqueWorkspace();
    const app = makeApp();
    const token = await tokenFor(workspace);
    const draft = await createDraft(app, token, RECORDING);
    const todo = draft.todos.find((item) => item.text.includes("POS 欄位對照表"));

    expect(todo?.due?.state).toBe("TODO_DUE_STATE_FIXED");
    expect(todo?.due?.dueDate).toBe("2026-12-14");
    expect(todo?.due?.dueAt).toBeUndefined();
    expect(JSON.stringify(todo)).not.toContain("09:00");
    expect(todo?.quickReplies).toEqual(["這週五前", "下週一前"]);
    expect(todo?.acceptsInput).toBe(true);
    expect(todo?.reminderTitle).toBe("整理 POS 欄位對照表");
    // 模型沒給的那一張留空，手機顯示通用句，不擋草稿。
    expect(draft.todos.find((item) => item.text.includes("對齊匯入欄位"))?.reminderTitle).toBeUndefined();
  });

  it("模型沒給 reminderTitle：待辦照樣建立，欄位留空", async () => {
    const plan = structuredClone(FIXED_DRAFT_PLAN) as Mutable<DraftPlan>;
    for (const todo of plan.todos) delete (todo as { reminderTitle?: string }).reminderTitle;
    const app = makeApp({ providers: createFakeProviders({ llm: { plan } }) });
    const token = await tokenFor(uniqueWorkspace());

    const draft = await createDraft(app, token, RECORDING);

    expect(draft.todos).toHaveLength(2);
    expect(draft.todos.every((item) => item.reminderTitle === undefined)).toBe(true);
  });

  it("同一場錄音重送只回同一份草稿，不會產生第二份", async () => {
    const workspace = uniqueWorkspace();
    const app = makeApp();
    const token = await tokenFor(workspace);
    const first = await createDraft(app, token, RECORDING);
    const replay = await call<DraftJson>(app, "POST", `/v1/recordings/${RECORDING}/draft`, {
      token,
      json: draftRequestJson("不同的逐字稿", BRAND_QINGHE, { durationMs: 1, segmentCount: 1 }),
    });

    expect(replay.status).toBe(200);
    expect(replay.body.draftId).toBe(first.draftId);
    expect(replay.body.revision).toBe(first.revision);
    expect(replay.body.summary.conclusion).toBe(first.summary.conclusion);
  });

  it("這一場的來源送到模型：電話是 phone_call、舊手機不帶就是 unspecified（票 #184）", async () => {
    const seen: DraftRequest[] = [];
    const app = makeApp({
      providers: createFakeProviders({
        llm: {
          draft: (request) => {
            seen.push(request);
            return FIXED_DRAFT_PLAN;
          },
        },
      }),
    });
    const token = await tokenFor(uniqueWorkspace());

    const phone = await call<DraftJson>(app, "POST", "/v1/recordings/rec_source_phone/draft", {
      token,
      json: draftRequestJson("林經理：總部這邊就能簽。", BRAND_QINGHE, { source: "DRAFT_SOURCE_PHONE_CALL" }),
    });
    // 舊手機：請求裡根本沒有這個欄位（不是空字串），照常產生草稿。
    const legacy = await call<DraftJson>(app, "POST", "/v1/recordings/rec_source_legacy/draft", {
      token,
      json: draftRequestJson("林經理：總部這邊就能簽。", BRAND_QINGHE),
    });

    expect(phone.status).toBe(201);
    expect(legacy.status).toBe(201);
    expect(seen.map((request) => request.source)).toEqual(["phone_call", "unspecified"]);
  });

  it("同一場錄音換了來源重送：還是同一份草稿，模型也只跑一次（票 #184）", async () => {
    let modelCalls = 0;
    const app = makeApp({
      providers: createFakeProviders({
        llm: {
          draft: () => {
            modelCalls += 1;
            return FIXED_DRAFT_PLAN;
          },
        },
      }),
    });
    const token = await tokenFor(uniqueWorkspace());
    const first = await call<DraftJson>(app, "POST", `/v1/recordings/${RECORDING}/draft`, {
      token,
      json: draftRequestJson("林經理：總部這邊就能簽。", BRAND_QINGHE, { source: "DRAFT_SOURCE_MEETING" }),
    });
    const replay = await call<DraftJson>(app, "POST", `/v1/recordings/${RECORDING}/draft`, {
      token,
      json: draftRequestJson("林經理：總部這邊就能簽。", BRAND_QINGHE, { source: "DRAFT_SOURCE_PHONE_CALL" }),
    });

    expect(first.status).toBe(201);
    expect(replay.status).toBe(200);
    // 重送拿到完整結果：整份草稿逐欄相同，不是只有 id。
    expect(replay.body).toEqual(first.body);
    // 來源不是鍵的一部分：換了來源重送不會再叫一次模型，也不會多一份草稿。
    expect(modelCalls).toBe(1);
  });

  it("來源是列舉以外的值：查草稿與扣額度之前就回 400，缺欄位與 0 照舊（票 #184）", async () => {
    let modelCalls = 0;
    const app = makeApp({
      providers: createFakeProviders({
        llm: {
          draft: () => {
            modelCalls += 1;
            return FIXED_DRAFT_PLAN;
          },
        },
      }),
    });
    const token = await tokenFor(uniqueWorkspace());
    const quotaBefore = await quotaUsage();

    const unknown = await call<{ error: { code: string } }>(app, "POST", "/v1/recordings/rec_source_999/draft", {
      token,
      json: draftRequestJson("林經理：總部這邊就能簽。", BRAND_QINGHE, { source: 999 }),
    });

    expect(unknown.status).toBe(400);
    expect(unknown.body.error.code).toBe("bad_request");
    // 沒有叫模型、沒有扣額度：拒絕發生在 peekDraft 與 spendQuota 之前。
    expect(modelCalls).toBe(0);
    expect(await quotaUsage()).toEqual(quotaBefore);
    // 被擋掉的請求沒有留下草稿：同一個錄音補送合法請求是「新建」而不是重播。
    const retry = await call<DraftJson>(app, "POST", "/v1/recordings/rec_source_999/draft", {
      token,
      json: draftRequestJson("林經理：總部這邊就能簽。", BRAND_QINGHE, { source: "DRAFT_SOURCE_UNSPECIFIED" }),
    });
    expect(retry.status).toBe(201);
    expect(modelCalls).toBe(1);
  });

  it("沒有指定品牌是合法狀態：空與缺欄位都建立草稿，品牌 id 由錄音派生且重試不變", async () => {
    const workspace = uniqueWorkspace();
    const app = makeApp();
    const token = await tokenFor(workspace);
    const missing = await call<DraftJson>(app, "POST", "/v1/recordings/rec_unspecified_a/draft", {
      token,
      json: draftRequestJson("林經理：總部這邊就能簽。", undefined, { durationMs: 60_000, segmentCount: 1 }),
    });

    expect(missing.status).toBe(201);
    expect(missing.body.draftId).toBe("draft_unspecified_a");

    // 同一場重試（明確送空字串）拿到同一份草稿，派生品牌 id 也一樣。
    const replay = await call<DraftJson>(app, "POST", "/v1/recordings/rec_unspecified_a/draft", {
      token,
      json: draftRequestJson("重試的逐字稿", "", { durationMs: 60_000, segmentCount: 1 }),
    });
    expect(replay.status).toBe(200);
    expect(replay.body.draftId).toBe(missing.body.draftId);

    const pending = pendingByKey(missing.body, "budget_owner");
    const answer = await call(app, "POST", `/v1/pending/${pending.pendingId}/answers`, {
      token,
      json: {
        mutation: {
          workspace_id: workspace,
          client_mutation_id: "cm_unspecified_fact",
          entity_id: pending.pendingId,
          base_revision: pending.revision,
        },
        pending_id: pending.pendingId,
        kind: "PENDING_ANSWER_KIND_TEXT",
        text: "林經理說由總部營運長核准",
      },
    });
    expect(answer.status).toBe(200);

    const after = await call<DraftJson>(app, "GET", `/v1/drafts/${missing.body.draftId}`, { token });
    expect(after.body.brandFacts).toHaveLength(1);
    expect(after.body.brandFacts[0]?.brandId).toBe("brand_unspecified_a");
  });

  it("非空但格式錯誤的 brandId 仍回 400", async () => {
    const app = makeApp();
    const token = await tokenFor(uniqueWorkspace());
    const result = await call<{ error: { code: string } }>(app, "POST", `/v1/recordings/${RECORDING}/draft`, {
      token,
      json: draftRequestJson("逐字稿", "not_a_brand", { durationMs: 1, segmentCount: 1 }),
    });

    expect(result.status).toBe(400);
    expect(result.body.error.code).toBe("bad_request");
  });

  it("兩場未指定品牌的錄音，抑制與品牌事實互不影響", async () => {
    const workspace = uniqueWorkspace();
    const app = makeApp();
    const token = await tokenFor(workspace);
    const first = await call<DraftJson>(app, "POST", "/v1/recordings/rec_unspecified_a/draft", {
      token,
      json: draftRequestJson("第一場逐字稿", undefined, { durationMs: 60_000, segmentCount: 1 }),
    });
    expect(first.status).toBe(201);
    const budget = pendingByKey(first.body, "budget_owner");
    const never = await call(app, "POST", `/v1/pending/${budget.pendingId}/answers`, {
      token,
      json: {
        mutation: {
          workspace_id: workspace,
          client_mutation_id: "cm_unspecified_never",
          entity_id: budget.pendingId,
          base_revision: budget.revision,
        },
        pending_id: budget.pendingId,
        kind: "PENDING_ANSWER_KIND_NEVER_ASK_AGAIN",
      },
    });
    expect(never.status).toBe(200);

    // 另一場未指定品牌的錄音仍要問同一題：抑制鍵是各自派生的 brand_id，不是共用「未指定」。
    const second = await call<DraftJson>(app, "POST", "/v1/recordings/rec_unspecified_b/draft", {
      token,
      json: draftRequestJson("第二場逐字稿", "", { durationMs: 60_000, segmentCount: 1 }),
    });
    expect(second.status).toBe(201);
    expect(second.body.pending.map((item) => item.questionKey)).toContain("budget_owner");

    const quant = pendingByKey(second.body, "quant_target");
    const answered = await call(app, "POST", `/v1/pending/${quant.pendingId}/answers`, {
      token,
      json: {
        mutation: {
          workspace_id: workspace,
          client_mutation_id: "cm_unspecified_second_fact",
          entity_id: quant.pendingId,
          base_revision: quant.revision,
        },
        pending_id: quant.pendingId,
        kind: "PENDING_ANSWER_KIND_TEXT",
        text: "第二場才有的品牌事實",
      },
    });
    expect(answered.status).toBe(200);

    const firstAfter = await call<DraftJson>(app, "GET", `/v1/drafts/${first.body.draftId}`, { token });
    expect(firstAfter.body.brandFacts ?? []).toEqual([]);
    const secondAfter = await call<DraftJson>(app, "GET", `/v1/drafts/${second.body.draftId}`, { token });
    expect(secondAfter.body.brandFacts).toHaveLength(1);
    expect(secondAfter.body.brandFacts[0]?.brandId).toBe("brand_unspecified_b");
    expect(secondAfter.body.brandFacts[0]?.text).toBe("第二場才有的品牌事實");
  });

  it("同一 channel 的第二封信不會撞主鍵，DO 只寫第一封", async () => {
    const plan = structuredClone(FIXED_DRAFT_PLAN) as Mutable<DraftPlan>;
    const first = plan.letters[0];
    if (first === undefined) throw new Error("固定草稿缺少第一封");
    plan.letters = [first, { ...first, subject: "第二封 email 不該寫入" }, ...plan.letters.slice(1)];
    const app = makeApp({ providers: createFakeProviders({ llm: { plan } }) });
    const token = await tokenFor(uniqueWorkspace());

    const result = await call<DraftJson>(app, "POST", `/v1/recordings/${RECORDING}/draft`, {
      token,
      json: draftRequestJson("逐字稿", BRAND_QINGHE, { durationMs: 1, segmentCount: 1 }),
    });

    expect(result.status).toBe(201);
    expect(result.body.letters.filter((letter) => letter.channel === "LETTER_CHANNEL_EMAIL")).toHaveLength(1);
    expect(result.body.letters.find((letter) => letter.channel === "LETTER_CHANNEL_EMAIL")?.subject).toBe(first.subject);
  });

  it("全部逐字稿行都是空白：400、不呼叫模型、不扣額度", async () => {
    let calls = 0;
    const providers = createFakeProviders();
    const app = makeApp({
      providers: {
        stt: providers.stt,
        llm: {
          async draft() {
            calls += 1;
            return { ok: true, value: FIXED_DRAFT_PLAN };
          },
          rewrite: providers.llm.rewrite,
          todoReply: providers.llm.todoReply,
          dealUpdate: providers.llm.dealUpdate,
          brandImport: providers.llm.brandImport,
          importOpportunities: providers.llm.importOpportunities,
          chat: providers.llm.chat,
        },
        judgement: providers.judgement,
      },
    });
    const token = await tokenFor(uniqueWorkspace());
    const result = await call<{ error: { code: string } }>(app, "POST", `/v1/recordings/${RECORDING}/draft`, {
      token,
      json: draftRequestJson("   \n  ", BRAND_QINGHE, { durationMs: 1, segmentCount: 1 }),
    });

    expect(result.status).toBe(400);
    expect(result.body.error.code).toBe("bad_request");
    expect(calls).toBe(0);
    expect((await quotaUsage()).tokens).toBe(0);
  });

  it("LLM 失敗回 502 且不留半份草稿", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const app = makeApp({ providers: createFakeProviders({ llm: { failure: SummarizeFailure.UPSTREAM_UNAVAILABLE } }) });
    const failed = await call<{ error: { code: string } }>(app, "POST", `/v1/recordings/${RECORDING}/draft`, {
      token,
      json: draftRequestJson("逐字稿", BRAND_QINGHE, { durationMs: 1, segmentCount: 1 }),
    });

    expect(failed.status).toBe(502);
    expect(failed.body.error.code).toBe("upstream_unavailable");
    const missing = await call(app, "GET", `/v1/drafts/draft_qinghe_20261211`, { token });
    expect(missing.status).toBe(404);
  });

  it("草稿失敗的回應與結構化日誌都不含逐字稿或模型內容", async () => {
    const marker = "客戶說預算只有三百萬-不可外洩-6a1b";
    const logs: string[] = [];
    const spy = vi.spyOn(console, "log").mockImplementation((line: unknown) => {
      logs.push(String(line));
    });
    const app = makeApp({ providers: createFakeProviders({ llm: { failure: SummarizeFailure.UPSTREAM_UNAVAILABLE } }) });
    const token = await tokenFor(uniqueWorkspace());
    const result = await call(app, "POST", `/v1/recordings/${RECORDING}/draft`, {
      token,
      json: draftRequestJson(`林經理：${marker}`, BRAND_QINGHE, { durationMs: 1, segmentCount: 1 }),
    });
    spy.mockRestore();

    expect(result.status).toBe(502);
    expect(JSON.stringify(result.body)).not.toContain(marker);
    expect(logs.join("\n")).not.toContain(marker);
  });

  it("超過每日 token 上限回 429，之後小請求仍可正常整理", async () => {
    const workspace = uniqueWorkspace();
    const app = makeApp();
    const token = await tokenFor(workspace);
    const huge = "字".repeat(1_700_000);
    const blocked = await call<{ error: { code: string; details: { kind: string } } }>(
      app,
      "POST",
      `/v1/recordings/${RECORDING}/draft`,
      // 這條測的是「超過當日上限」，上限自己指定：測試環境的全域上限刻意調高，才不會讓別的測試撞到。
      { token, bindings: { LLM_TOKENS_PER_DAY: "400000" }, json: draftRequestJson(huge, BRAND_QINGHE, { durationMs: 1, segmentCount: 1 }) },
    );

    expect(blocked.status).toBe(429);
    expect(blocked.body.error.details.kind).toBe("llm_tokens");

    const ok = await createDraft(app, token, RECORDING);
    expect(ok.draftId).toBe("draft_qinghe_20261211");
  });

  it("已記住的詞交給模型、建議過濾後隨草稿保存；詞表不存進 DO 也不進日誌", async () => {
    const workspace = uniqueWorkspace();
    const known = "已記住秘密牌-8f3a";
    const upstream = fakeUpstream(() =>
      sseReply(
        JSON.stringify({
          conclusion: "青禾選品要換會員卡",
          points: [{ text: "青禾選品要換會員卡", lines: [1] }],
          pending: [],
          todos: [],
          letters: [],
          meddic: [],
          terminologySuggestions: [
            { term: known, heardAs: "聽錯牌", line: 1 },
            { term: "   ", heardAs: "空詞", line: 1 },
            { term: "同字", heardAs: "同字", line: 1 },
            { term: "錯行", heardAs: "錯行聽", line: 99 },
            { term: "晴禾選品", heardAs: "青禾選品", line: 1 },
            { term: "果嶺會員卡", heardAs: "果林會員卡", line: 2 },
            { term: "第三個", heardAs: "第三聽錯", line: 1 },
            { term: "第四個", heardAs: "第四聽錯", line: 2 },
          ],
        }),
      ),
    );
    const app = makeApp({
      providers: {
        ...createFakeProviders(),
        llm: createOpenkodoLlmClient(llmEndpoint(), {
          apiKey: "test-key-do-not-log-not-a-real-key",
          fetch: upstream.fetch,
          random: () => TEST_CODE,
          retryDelayMs: 1,
        }),
      },
    });
    const token = await tokenFor(workspace);
    const logs: string[] = [];
    const spy = vi.spyOn(console, "log").mockImplementation((line: unknown) => {
      logs.push(String(line));
    });
    let created;
    try {
      created = await call<DraftJson>(app, "POST", `/v1/recordings/${RECORDING}/draft`, {
        token,
        json: draftRequestJson("ignored", BRAND_QINGHE, {
          durationMs: 60_000,
          segmentCount: 2,
          rememberedTerms: [known],
          transcript: [
            { speakerLabel: "林經理", startMs: 0, endMs: 12_000, text: "我們是青禾選品。" },
            { speakerLabel: "業務", startMs: 12_000, endMs: 24_000, text: "會員卡叫果林會員卡。" },
          ],
        }),
      });
    } finally {
      spy.mockRestore();
    }
    expect(created.status).toBe(201);
    expect(created.body.terminologySuggestions).toEqual([
      { term: "晴禾選品", heardAs: "青禾選品", line: 1 },
      { term: "果嶺會員卡", heardAs: "果林會員卡", line: 2 },
      { term: "第三個", heardAs: "第三聽錯", line: 1 },
    ]);

    const body = JSON.parse(upstream.requests[0]?.body ?? "{}") as {
      messages?: { role: string; content: string }[];
    };
    const user = body.messages?.find((message) => message.role === "user")?.content ?? "";
    expect(user).toContain("已記住的詞");
    expect(user).toContain(`- ${known}`);
    expect(user).not.toContain("聽錯牌");

    const fetched = await call<DraftJson>(app, "GET", `/v1/drafts/${created.body.draftId}`, { token });
    expect(fetched.status).toBe(200);
    expect(fetched.body.terminologySuggestions).toEqual(created.body.terminologySuggestions);
    const replay = await call<DraftJson>(app, "POST", `/v1/recordings/${RECORDING}/draft`, {
      token,
      json: draftRequestJson("不同", BRAND_QINGHE, { durationMs: 60_000, segmentCount: 1, rememberedTerms: [known] }),
    });
    expect(replay.status).toBe(200);
    expect(replay.body.terminologySuggestions).toEqual(created.body.terminologySuggestions);

    // 詞表只是這次請求的輸入：不進 DO、不進回應、不進日誌。
    expect(JSON.stringify(created.body)).not.toContain(known);
    expect(JSON.stringify(fetched.body)).not.toContain(known);
    expect(await storageContains(workspace, known)).toBe(false);
    expect(logs.join("\n")).not.toContain(known);
  });

  it("token 沒有裝置 id 就拒絕建立草稿（才知道 LocalSourceRef 指回哪支手機）", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace, null);
    const app = makeApp();
    const result = await call<{ error: { code: string } }>(app, "POST", `/v1/recordings/${RECORDING}/draft`, {
      token,
      json: draftRequestJson("逐字稿", BRAND_QINGHE, { durationMs: 1, segmentCount: 1 }),
    });
    expect(result.status).toBe(400);
    expect(result.body.error.code).toBe("bad_request");
  });
});
