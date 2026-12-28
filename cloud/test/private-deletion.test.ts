import { env, runInDurableObject } from "cloudflare:test";
import { afterEach, describe, expect, it, vi } from "vitest";

import { migrate, type SqlExecutor } from "../src/migrations";
import { DRAFT_ID_TABLES } from "../src/privateDeletion";
import { createFakeProviders } from "../src/providers/index";
import { FIXED_DRAFT_PLAN, type DraftPlan } from "../src/providers/llm";
import {
  call,
  callRaw,
  createDeal,
  createDraft,
  draftRequestJson,
  letterOfChannel,
  makeApp,
  pendingByKey,
  storageContains,
  tokenFor,
  uniqueWorkspace,
  BRAND_QINGHE,
  type BrandFactJson,
  type DealJson,
  type DealSnapshotJson,
  type DraftJson,
  type ReceiptJson,
  type TestApp,
  type TodoJson,
} from "./support";

/** 私人通話裡才出現的字：刪掉之後任何一條讀取路徑、任何一次模型輸入都不該再看到。 */
const SECRET = "離婚官司";

/** 每個模型會寫進雲端的欄位都帶私人內容，漏刪哪一格，整庫掃描就找得到。 */
function privatePlan(dealId: string): DraftPlan {
  const ref = { startMs: 0, endMs: 500, excerpt: `${SECRET}原話` };
  return {
    ...FIXED_DRAFT_PLAN,
    dealId,
    summary: {
      conclusion: `${SECRET}結論`,
      points: [{ text: `${SECRET}重點`, pendingKey: "budget_owner", sourceRef: ref }],
    },
    pending: [
      { questionKey: "budget_owner", reason: `${SECRET}誰付`, confirmable: true },
      { questionKey: `${SECRET}_never`, reason: `${SECRET}別問`, confirmable: false },
    ],
    todos: [
      { text: `${SECRET}開庭後打給王小姐`, dueDate: "2026-12-19", quickReplies: [`${SECRET}之後`], acceptsInput: true, sourceRef: ref },
      { text: `${SECRET}先不寄報價`, dueDate: "2026-12-20" },
    ],
    letters: [{ channel: "email", subject: `${SECRET}主旨`, paragraphs: [{ text: `${SECRET}內文` }] }],
    evidence: [{ facetKey: "E", status: "evidence", point: `${SECRET}依據`, sourceRefs: [ref] }],
    customerHopes: [{ text: `${SECRET}期間先不加店`, sourceRef: ref }],
    terminologySuggestions: [{ term: `${SECRET}詞`, heardAs: "離婚官思", line: 1 }],
  };
}

function appWith(dealId: string): TestApp {
  return makeApp({ providers: createFakeProviders({ llm: { plan: privatePlan(dealId) } }) });
}

function plainPlan(dealId: string): DraftPlan {
  return {
    ...FIXED_DRAFT_PLAN,
    dealId,
    customerHopes: [{ text: "目前三店", sourceRef: { startMs: 0, endMs: 500, excerpt: "目前三店" } }],
    todos: [{ text: "寄導入時程", dueDate: "2026-12-19" }],
  };
}

async function newDeal(token: string, workspace: string): Promise<DealJson> {
  return createDeal(makeApp(), token, workspace, "cm_seed_private", "五店擴點");
}

async function seedPrivateCall(token: string, workspace: string, recordingId: string): Promise<{ deal: DealJson; draft: DraftJson }> {
  const deal = await newDeal(token, workspace);
  const draft = await createDraft(appWith(deal.dealId), token, recordingId);
  return { deal, draft };
}

/** 把 Missy 自動加的待辦復原成待決，讓刪除測試回到「已處理 vs 未處理」的原始前提。 */
async function undoAutoAll(token: string, workspace: string, draft: DraftJson): Promise<DraftJson> {
  const result = await call<{ receipt: ReceiptJson; draft: DraftJson }>(makeApp(), "POST", `/v1/drafts/${draft.draftId}/auto-actions/undo`, {
    token,
    json: {
      mutation: mutation(workspace, draft.draftId, `cm_undo_auto_${draft.draftId}`, draft.revision),
      scope: "DRAFT_AUTO_UNDO_SCOPE_ALL",
    },
  });
  expect(result.status).toBe(200);
  expect(result.body.receipt.status).toBe("RECEIPT_STATUS_APPLIED");
  return result.body.draft;
}

function mutation(workspace: string, entityId: string, clientMutationId: string, baseRevision = "0") {
  return { workspaceId: workspace, clientMutationId, entityId, baseRevision };
}

async function deletePrivate(token: string, workspace: string, recordingId: string, deletionId: string) {
  return call<ReceiptJson & { error?: { code: string; message: string } }>(
    makeApp(),
    "POST",
    `/v1/recordings/${recordingId}/private-deletion`,
    { token, json: { mutation: mutation(workspace, recordingId, deletionId) } },
  );
}

async function deleteDraft(token: string, workspace: string, recordingId: string, deletionId: string) {
  return call<ReceiptJson & { error?: { code: string; message: string } }>(
    makeApp(),
    "POST",
    `/v1/recordings/${recordingId}/draft-deletion`,
    { token, json: { mutation: mutation(workspace, recordingId, deletionId), scope: "DRAFT_DELETION_SCOPE_DRAFT_ONLY" } },
  );
}

async function snapshotOf(token: string, dealId: string): Promise<DealSnapshotJson> {
  const result = await call<DealSnapshotJson>(makeApp(), "GET", `/v1/deals/${dealId}`, { token });
  expect(result.status).toBe(200);
  return result.body;
}

async function draftStatus(token: string, draftId: string): Promise<number> {
  return (await call(makeApp(), "GET", `/v1/drafts/${draftId}`, { token })).status;
}

/** 手機重新整理同一場（舊重送，或帶撤銷編號的救回）。 */
async function reprocess(app: TestApp, token: string, recordingId: string, revoke?: string) {
  return call<DraftJson & { error?: { code: string; message: string } }>(app, "POST", `/v1/recordings/${recordingId}/draft`, {
    token,
    json: draftRequestJson(undefined, BRAND_QINGHE, revoke === undefined ? {} : { revokePrivateDeletionId: revoke }),
  });
}

/** 模型停在半路，等測試放行。 */
function gate(): { wait: Promise<void>; open: () => void; reached: Promise<void>; arrive: () => void } {
  let open!: () => void;
  let arrive!: () => void;
  const wait = new Promise<void>((resolve) => (open = resolve));
  const reached = new Promise<void>((resolve) => (arrive = resolve));
  return { wait, open, reached, arrive };
}

/** 業務在草稿上做過各種動作：完成、改字、確認、回答待查、別再問、改信、套用更新。 */
async function workOnDraft(token: string, workspace: string, deal: DealJson, draft: DraftJson): Promise<void> {
  const app = makeApp();
  const post = async (path: string, json: unknown, on: TestApp = app) => {
    const result = await call(on, "POST", path, { token, json });
    expect(result.status, `${path} ${JSON.stringify(result.body)}`).toBeLessThan(300);
  };
  const [first, second] = draft.todos as [TodoJson, TodoJson];
  await post(`/v1/todos/${first.todoId}/actions`, {
    mutation: mutation(workspace, first.todoId, "cm_done", first.revision),
    kind: "TODO_ACTION_KIND_COMPLETE",
  });
  await post(`/v1/todos/${second.todoId}/actions`, {
    mutation: mutation(workspace, second.todoId, "cm_remove", second.revision),
    kind: "TODO_ACTION_KIND_REMOVE",
  });
  const hope = draft.brandFacts[0] as BrandFactJson;
  await post(`/v1/facts/${hope.brandFactId}/actions`, {
    mutation: mutation(workspace, hope.brandFactId, "cm_promote", "1"),
    kind: "BRAND_FACT_ACTION_KIND_PROMOTE_TO_CONFIRMED",
  });
  const answered = pendingByKey(draft, "budget_owner");
  await post(`/v1/pending/${answered.pendingId}/answers`, {
    mutation: mutation(workspace, answered.pendingId, "cm_answer", answered.revision),
    pendingId: answered.pendingId,
    kind: "PENDING_ANSWER_KIND_TEXT",
    text: `${SECRET}由前妻付`,
  });
  const never = pendingByKey(draft, `${SECRET}_never`);
  await post(`/v1/pending/${never.pendingId}/answers`, {
    mutation: mutation(workspace, never.pendingId, "cm_never", never.revision),
    pendingId: never.pendingId,
    kind: "PENDING_ANSWER_KIND_NEVER_ASK_AGAIN",
  });
  const letter = letterOfChannel(draft, "EMAIL");
  await post(`/v1/letters/${letter.letterId}/rewrite`, { field: "subject", ask: "短一點", clientMutationId: "cm_rewrite" });

  const snapshot = await snapshotOf(token, deal.dealId);
  const fact = snapshot.facts.find((item) => item.brandFactId === hope.brandFactId) as BrandFactJson;
  const updater = makeApp({
    providers: createFakeProviders({
      llm: {
        dealUpdate: () => ({
          items: [{ kind: "replace_fact", factId: fact.brandFactId, text: "改成明年再加店", quote: "明年再說" }],
        }),
      },
    }),
  });
  const suggestion = await call<{ suggestionId: string }>(updater, "POST", `/v1/deals/${deal.dealId}/update-suggestions`, {
    token,
    json: { text: "明年再說", clientMutationId: "cm_update_replace" },
  });
  expect(suggestion.status).toBe(201);
  await post(`/v1/deals/${deal.dealId}/update-suggestions/${suggestion.body.suggestionId}/apply`, {
    mutation: mutation(workspace, suggestion.body.suggestionId, "cm_apply"),
  });
}

describe("私人通話：雲端那份草稿與整理出的內容也刪掉（票 #415）", () => {
  afterEach(() => vi.restoreAllMocks());

  it("刪掉之後草稿讀不到、商機頁也沒有那一場的案情與待辦", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const { deal, draft } = await seedPrivateCall(token, workspace, "rec_private_basic");
    expect(JSON.stringify(await snapshotOf(token, deal.dealId))).toContain(SECRET);

    const deleted = await deletePrivate(token, workspace, "rec_private_basic", "privdel_basic");

    expect(deleted.status).toBe(200);
    expect(deleted.body.status).toBe("RECEIPT_STATUS_APPLIED");
    expect(await draftStatus(token, draft.draftId)).toBe(404);
    const after = await snapshotOf(token, deal.dealId);
    expect(JSON.stringify(after)).not.toContain(SECRET);
    expect(after.draftIds ?? []).not.toContain(draft.draftId);
  });

  it("做完的待辦、確認或改過的案情、待查答案、信稿與建議全部刪掉：整個資料庫找不到那一場的字", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const { deal, draft } = await seedPrivateCall(token, workspace, "rec_private_worked");
    await workOnDraft(token, workspace, deal, draft);
    expect(await storageContains(workspace, SECRET)).toBe(true);

    await deletePrivate(token, workspace, "rec_private_worked", "privdel_worked");

    expect(await storageContains(workspace, SECRET)).toBe(false);
    // 業務後來改寫上去的那條案情出處仍是這一場，一起刪。
    expect(await storageContains(workspace, "改成明年再加店")).toBe(false);
  });

  it("商機與品牌就算空了也留著", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const { deal } = await seedPrivateCall(token, workspace, "rec_private_empty");

    await deletePrivate(token, workspace, "rec_private_empty", "privdel_empty");

    expect((await snapshotOf(token, deal.dealId)).deal.shortName).toBe("五店擴點");
    const brands = await call<{ brands: { brandId: string }[] }>(makeApp(), "GET", "/v1/brands", { token });
    expect(brands.body.brands.map((brand) => brand.brandId)).toContain(BRAND_QINGHE);
  });

  it("同一品牌另一場講過同一件事：只刪出處是這一場的那筆", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const deal = await newDeal(token, workspace);
    const app = makeApp({ providers: createFakeProviders({ llm: { plan: plainPlan(deal.dealId) } }) });
    const work = await createDraft(app, token, "rec_work_call");
    const personal = await createDraft(app, token, "rec_personal_call");

    await deletePrivate(token, workspace, "rec_personal_call", "privdel_same_fact");

    const after = await snapshotOf(token, deal.dealId);
    expect(after.facts.map((fact) => [fact.text, fact.source?.draftId])).toEqual([["目前三店", work.draftId]]);
    expect(after.todos.map((todo) => todo.draftId)).toEqual([work.draftId]);
    expect(await draftStatus(token, work.draftId)).toBe(200);
    expect(await draftStatus(token, personal.draftId)).toBe(404);
  });

  it("手動加的紀錄與更新狀況新增的案情、待辦留著", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const { deal } = await seedPrivateCall(token, workspace, "rec_private_manual");
    const app = makeApp({
      providers: createFakeProviders({
        llm: {
          dealUpdate: () => ({
            items: [
              { kind: "add_fact", text: "總部在台中", quote: "總部在台中" },
              { kind: "add_todo", text: "寄台中門市清單", quote: "總部在台中" },
            ],
          }),
        },
      }),
    });
    const note = await call(app, "POST", `/v1/deals/${deal.dealId}/notes`, {
      token,
      json: { mutation: mutation(workspace, deal.dealId, "cm_note"), text: "自己記的一筆", occurredOn: "2026-12-10" },
    });
    expect(note.status).toBeLessThan(300);
    const suggestion = await call<{ suggestionId: string }>(app, "POST", `/v1/deals/${deal.dealId}/update-suggestions`, {
      token,
      json: { text: "總部在台中", clientMutationId: "cm_update_add" },
    });
    const applyPath = `/v1/deals/${deal.dealId}/update-suggestions/${suggestion.body.suggestionId}/apply`;
    const applyBody = { mutation: mutation(workspace, suggestion.body.suggestionId, "cm_apply_add") };
    expect((await call(app, "POST", applyPath, { token, json: applyBody })).status).toBe(200);

    await deletePrivate(token, workspace, "rec_private_manual", "privdel_manual");

    const after = await snapshotOf(token, deal.dealId);
    expect(after.facts.map((fact) => fact.text)).toEqual(["總部在台中"]);
    expect(after.todos.map((todo) => [todo.text, todo.draftId])).toEqual([["寄台中門市清單", undefined]]);
    expect(after.notes?.map((item) => item.text)).toEqual(["自己記的一筆"]);
    // 手機重送那次套用：拿到的是現況，沒有刪掉的內容。
    const replay = await call(app, "POST", applyPath, { token, json: applyBody });
    expect(replay.status).toBe(200);
    expect(JSON.stringify(replay.body)).not.toContain(SECRET);
    expect(JSON.stringify(replay.body)).toContain("寄台中門市清單");
  });

  it("刪掉之後：讀商機、下一場整理、更新狀況、對話的模型輸入都沒有那一場的任何字", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const { deal, draft } = await seedPrivateCall(token, workspace, "rec_private_model");
    await workOnDraft(token, workspace, deal, draft);
    await deletePrivate(token, workspace, "rec_private_model", "privdel_model");

    const inputs: string[] = [];
    const providers = createFakeProviders();
    // transcript 是這次新送的逐字稿（不可序列化的 Ephemeral 容器），其餘全部是雲端自己帶給模型的。
    const capture = <Request extends object, Result>(method: (request: Request) => Promise<Result>) => (request: Request) => {
      inputs.push(JSON.stringify({ ...request, transcript: undefined }));
      return method(request);
    };
    const app = makeApp({
      providers: {
        stt: providers.stt,
        judgement: providers.judgement,
        llm: {
          ...providers.llm,
          draft: capture(providers.llm.draft.bind(providers.llm)),
          dealUpdate: capture(providers.llm.dealUpdate.bind(providers.llm)),
          chat: capture(providers.llm.chat.bind(providers.llm)),
        },
      },
    });

    const update = await call(app, "POST", `/v1/deals/${deal.dealId}/update-suggestions`, {
      token,
      json: { text: "本季先暫緩", clientMutationId: "cm_update_after" },
    });
    expect(update.status).toBe(201);
    const chat = await call(app, "POST", "/v1/chat/turns", {
      token,
      json: { request_id: "req_after_delete", messages: [{ role: "CHAT_ROLE_USER", text: "上次聊到什麼" }] },
    });
    expect(chat.status, JSON.stringify(chat.body)).toBe(200);
    expect((await reprocess(app, token, "rec_next_call")).status).toBe(201);

    expect(inputs).toHaveLength(3);
    for (const input of inputs) expect(input).not.toContain(SECRET);
    expect(JSON.stringify(await snapshotOf(token, deal.dealId))).not.toContain(SECRET);
  });

  it("重送或收到兩次：結果一樣、不報錯", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    await seedPrivateCall(token, workspace, "rec_private_twice");

    const first = await deletePrivate(token, workspace, "rec_private_twice", "privdel_twice");
    const again = await deletePrivate(token, workspace, "rec_private_twice", "privdel_twice");
    const otherId = await deletePrivate(token, workspace, "rec_private_twice", "privdel_twice_b");

    expect(again.status).toBe(200);
    expect(again.body).toEqual(first.body);
    expect(otherId.status).toBe(200);
  });

  it("整理還沒做完就刪掉：刪除為準，晚回來的結果不寫回去", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const deal = await newDeal(token, workspace);
    const model = gate();
    const providers = createFakeProviders({ llm: { plan: privatePlan(deal.dealId) } });
    const slow = makeApp({
      providers: {
        ...providers,
        llm: {
          ...providers.llm,
          draft: async (request) => {
            model.arrive();
            await model.wait;
            return providers.llm.draft(request);
          },
        },
      },
    });

    const processing = reprocess(slow, token, "rec_private_inflight");
    await model.reached;
    expect((await deletePrivate(token, workspace, "rec_private_inflight", "privdel_inflight")).status).toBe(200);
    model.open();

    expect((await processing).status).toBe(409);
    expect(await storageContains(workspace, SECRET)).toBe(false);
  });

  it("刪掉之後舊的整理請求重送：擋下來、不叫模型", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    await seedPrivateCall(token, workspace, "rec_private_resend");
    await deletePrivate(token, workspace, "rec_private_resend", "privdel_resend");
    const model = vi.fn();
    const providers = createFakeProviders();
    const app = makeApp({ providers: { ...providers, llm: { ...providers.llm, draft: model } } });

    const resent = await reprocess(app, token, "rec_private_resend");

    expect(resent.status).toBe(409);
    expect(model).not.toHaveBeenCalled();
    expect(await storageContains(workspace, SECRET)).toBe(false);
  });

  it("更新狀況跑到一半刪掉：拿著舊內容的結果寫不進去", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const { deal } = await seedPrivateCall(token, workspace, "rec_private_update_inflight");
    const model = gate();
    const providers = createFakeProviders();
    const slow = makeApp({
      providers: {
        ...providers,
        llm: {
          ...providers.llm,
          dealUpdate: async () => {
            model.arrive();
            await model.wait;
            return {
              ok: true as const,
              value: { items: [{ kind: "add_fact" as const, text: `${SECRET}暫緩`, quote: "暫緩" }] },
            };
          },
        },
      },
    });

    const pending = call(slow, "POST", `/v1/deals/${deal.dealId}/update-suggestions`, {
      token,
      json: { text: "暫緩", clientMutationId: "cm_update_inflight" },
    });
    await model.reached;
    await deletePrivate(token, workspace, "rec_private_update_inflight", "privdel_update_inflight");
    model.open();

    expect((await pending).status).toBe(409);
    expect(await storageContains(workspace, SECRET)).toBe(false);
  });

  it("救回：帶上那一次刪除的編號才重新整理；舊刪除重送不再動它；再標一次私人會真的再刪", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const { deal, draft } = await seedPrivateCall(token, workspace, "rec_private_rescue");
    await deletePrivate(token, workspace, "rec_private_rescue", "privdel_first");

    const rescued = await reprocess(appWith(deal.dealId), token, "rec_private_rescue", "privdel_first");
    expect(rescued.status).toBe(201);
    expect(await draftStatus(token, draft.draftId)).toBe(200);

    await deletePrivate(token, workspace, "rec_private_rescue", "privdel_first");
    expect(await draftStatus(token, draft.draftId)).toBe(200);

    await deletePrivate(token, workspace, "rec_private_rescue", "privdel_second");
    expect(await draftStatus(token, draft.draftId)).toBe(404);
    expect(await storageContains(workspace, SECRET)).toBe(false);
  });

  it("救回比刪除先到：記住撤銷過的編號，晚到的刪除不執行", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const { deal, draft } = await seedPrivateCall(token, workspace, "rec_private_revoke_first");

    // 刪除送出後結果不明、其實還沒到：手機按救回，雲端沿用原草稿。
    const rescued = await reprocess(appWith(deal.dealId), token, "rec_private_revoke_first", "privdel_late");
    expect(rescued.status).toBe(200);
    const late = await deletePrivate(token, workspace, "rec_private_revoke_first", "privdel_late");

    expect(late.status).toBe(200);
    expect(await draftStatus(token, draft.draftId)).toBe(200);
  });

  it("沒帶編號或編號不符的整理照樣被擋", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const { deal } = await seedPrivateCall(token, workspace, "rec_private_wrong_id");
    await deletePrivate(token, workspace, "rec_private_wrong_id", "privdel_real");

    expect((await reprocess(appWith(deal.dealId), token, "rec_private_wrong_id")).status).toBe(409);
    expect((await reprocess(appWith(deal.dealId), token, "rec_private_wrong_id", "privdel_other")).status).toBe(409);
    expect(await storageContains(workspace, SECRET)).toBe(false);
  });

  it("別的帳號刪不到（404），原帳號的內容一字不動", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const { draft } = await seedPrivateCall(token, workspace, "rec_private_mine");
    const intruder = uniqueWorkspace();
    const intruderToken = await tokenFor(intruder);

    const stolen = await deletePrivate(intruderToken, intruder, "rec_private_mine", "privdel_theirs");
    const forged = await deletePrivate(intruderToken, workspace, "rec_private_mine", "privdel_forged");

    expect(stolen.status).toBe(404);
    expect(forged.status).toBe(403);
    expect(await draftStatus(token, draft.draftId)).toBe(200);
    expect(await storageContains(intruder, "rec_private_mine")).toBe(false);
  });

  it("日誌與錯誤訊息沒有內容", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const { deal, draft } = await seedPrivateCall(token, workspace, "rec_private_logs");
    await workOnDraft(token, workspace, deal, draft);
    const logged: string[] = [];
    for (const level of ["log", "info", "warn", "error"] as const) {
      vi.spyOn(console, level).mockImplementation((...args: unknown[]) => void logged.push(JSON.stringify(args)));
    }

    await deletePrivate(token, workspace, "rec_private_logs", "privdel_logs");
    const blocked = await callRaw(appWith(deal.dealId), "POST", "/v1/recordings/rec_private_logs/draft", {
      token,
      json: draftRequestJson(`${SECRET}逐字稿`, BRAND_QINGHE),
    });

    expect(blocked.status).toBe(409);
    expect(blocked.text).not.toContain(SECRET);
    expect(logged.join("\n")).toContain("private_deletion");
    expect(logged.join("\n")).not.toContain(SECRET);
  });

  it("帶 draft_id 的表都要決定刪或留", async () => {
    const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(uniqueWorkspace()));
    const tables = await runInDurableObject(stub, (_instance, state) => {
      const sql = state.storage.sql as unknown as SqlExecutor;
      migrate(sql);
      return sql
        .exec(
          `SELECT m.name AS name FROM sqlite_master m JOIN pragma_table_info(m.name) c
            WHERE m.type = 'table' AND m.name NOT LIKE '\\_cf%' ESCAPE '\\' AND c.name = 'draft_id'`,
        )
        .toArray()
        .map((row) => (row as { name: string }).name);
    });

    expect(tables.sort()).toEqual(Object.keys(DRAFT_ID_TABLES).sort());
  });

  it("v20 → v21：加上刪除記號表，舊資料原樣保留", async () => {
    const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(uniqueWorkspace()));
    const result = await runInDurableObject(stub, (_instance, state) => {
      const sql = state.storage.sql as unknown as SqlExecutor;
      const names = sql.exec("SELECT name FROM sqlite_master WHERE type = 'table'").toArray() as { name: string }[];
      for (const table of names) if (!table.name.startsWith("_cf")) sql.exec(`DROP TABLE "${table.name}"`);
      migrate(sql, 20);
      sql.exec("INSERT INTO summary (draft_id, conclusion) VALUES ('draft_old', '舊結論')");
      const version = migrate(sql, 21);
      return {
        version,
        kept: sql.exec("SELECT conclusion FROM summary").toArray(),
        marks: sql.exec("SELECT COUNT(*) AS n FROM private_deletion").toArray(),
      };
    });

    expect(result).toEqual({ version: 21, kept: [{ conclusion: "舊結論" }], marks: [{ n: 0 }] });
  });
});

describe("一般草稿刪除：只刪草稿與未確認內容，保留已處理結果（票 #484）", () => {
  it.each(["ADD", "COMPLETE"])("刪草稿保留已處理待辦 %s", async (kind) => {
    const ws = uniqueWorkspace();
    const token = await tokenFor(ws);
    const { deal, draft } = await seedPrivateCall(token, ws, "rec_keep");
    const fresh = await undoAutoAll(token, ws, draft);
    const todo = fresh.todos[0]!;
    const action = await call<ReceiptJson>(makeApp(), "POST", `/v1/todos/${todo.todoId}/actions`, {
      token,
      json: {
        mutation: mutation(ws, todo.todoId, "cm_keep", todo.revision),
        kind: `TODO_ACTION_KIND_${kind}`,
      },
    });
    expect(action.body.status).toBe("RECEIPT_STATUS_APPLIED");
    const ids = async () => ((await snapshotOf(token, deal.dealId)).todos ?? []).map((t) => t.todoId);
    expect(await ids()).toContain(todo.todoId);
    expect((await deleteDraft(token, ws, "rec_keep", "cm_delete_source")).status).toBe(200);
    expect(await draftStatus(token, draft.draftId)).toBe(404);
    expect(await ids()).toContain(todo.todoId);
    expect(await ids()).not.toContain(fresh.todos[1]!.todoId);
  });

  it("刪草稿保留稍後與移除的待辦", async () => {
    const ws = uniqueWorkspace();
    const token = await tokenFor(ws);
    const { deal, draft } = await seedPrivateCall(token, ws, "rec_keep_states");
    const fresh = await undoAutoAll(token, ws, draft);
    const [snoozedTodo, removedTodo] = fresh.todos as [TodoJson, TodoJson];
    const snoozed = await call<ReceiptJson>(makeApp(), "POST", `/v1/todos/${snoozedTodo.todoId}/actions`, {
      token,
      json: {
        mutation: mutation(ws, snoozedTodo.todoId, "cm_keep_snooze", snoozedTodo.revision),
        kind: "TODO_ACTION_KIND_SNOOZE",
        snooze_until: "2027-01-01T01:00:00Z",
      },
    });
    expect(snoozed.body.status).toBe("RECEIPT_STATUS_APPLIED");
    const removed = await call<ReceiptJson>(makeApp(), "POST", `/v1/todos/${removedTodo.todoId}/actions`, {
      token,
      json: {
        mutation: mutation(ws, removedTodo.todoId, "cm_keep_remove", removedTodo.revision),
        kind: "TODO_ACTION_KIND_REMOVE",
        removal_reason: "SUPPRESSION_REASON_TOO_EARLY",
      },
    });
    expect(removed.body.status).toBe("RECEIPT_STATUS_APPLIED");

    expect((await deleteDraft(token, ws, "rec_keep_states", "privdel_keep_states")).status).toBe(200);
    expect(await draftStatus(token, draft.draftId)).toBe(404);
    const after = await snapshotOf(token, deal.dealId);
    expect(after.todos.map((todo) => [todo.todoId, todo.state])).toEqual([
      [snoozedTodo.todoId, "TODO_STATE_SNOOZED"],
      [removedTodo.todoId, "TODO_STATE_DISMISSED"],
    ]);
  });

  it("刪草稿保留已確認案情，清掉指回草稿與逐字稿的出處", async () => {
    const ws = uniqueWorkspace();
    const token = await tokenFor(ws);
    const { deal, draft } = await seedPrivateCall(token, ws, "rec_keep_fact");
    const hope = draft.brandFacts[0] as BrandFactJson;
    const promoted = await call<{ receipt: { status: string }; fact: BrandFactJson }>(
      makeApp(),
      "POST",
      `/v1/facts/${hope.brandFactId}/actions`,
      {
        token,
        json: {
          mutation: mutation(ws, hope.brandFactId, "cm_promote_keep", "1"),
          kind: "BRAND_FACT_ACTION_KIND_PROMOTE_TO_CONFIRMED",
        },
      },
    );
    expect(promoted.body.receipt.status).toBe("RECEIPT_STATUS_APPLIED");

    expect((await deleteDraft(token, ws, "rec_keep_fact", "privdel_keep_fact")).status).toBe(200);
    expect(await draftStatus(token, draft.draftId)).toBe(404);
    const after = await snapshotOf(token, deal.dealId);
    const facts = after.facts ?? [];
    expect(facts).toHaveLength(1);
    expect(facts[0]).toMatchObject({
      brandFactId: hope.brandFactId,
      text: `${SECRET}期間先不加店`,
      state: "BRAND_FACT_STATE_CONFIRMED",
    });
    expect(facts[0]?.pendingId ?? "").toBe("");
    expect(facts[0]?.source).toBeUndefined();
  });

  it("刪草稿清掉回答商機的回執與內容，不再從舊回執或商機頁看到", async () => {
    const ws = uniqueWorkspace();
    const token = await tokenFor(ws);
    const deal = await newDeal(token, ws);
    const base = privatePlan(deal.dealId);
    const plan: DraftPlan = { ...base, todos: [{ ...base.todos[0]!, text: `${SECRET}分不出商機`, dealId: "" }] };
    const app = makeApp({ providers: createFakeProviders({ llm: { plan } }) });
    const draft = await createDraft(app, token, "rec_answer_cleanup");
    const unresolved = draft.todos[0]!;
    const answered = await call<{ receipt: ReceiptJson; draft: DraftJson }>(
      app,
      "POST",
      `/v1/drafts/${draft.draftId}/auto-actions/assign`,
      {
        token,
        json: {
          mutation: mutation(ws, draft.draftId, "cm_answer_cleanup", draft.revision),
          todo_id: unresolved.todoId,
          deal_id: deal.dealId,
        },
      },
    );
    expect(answered.status).toBe(200);
    expect(answered.body.receipt.status).toBe("RECEIPT_STATUS_APPLIED");
    expect(answered.body.draft.todos[0]?.state).toBe("TODO_STATE_ADDED");

    expect((await deletePrivate(token, ws, "rec_answer_cleanup", "privdel_answer_cleanup")).status).toBe(200);
    expect(await draftStatus(token, draft.draftId)).toBe(404);
    expect((await snapshotOf(token, deal.dealId)).todos ?? []).toEqual([]);
    expect(await storageContains(ws, SECRET)).toBe(false);
    const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(ws));
    const remaining = await runInDurableObject(stub, (_instance, state) =>
      state.storage.sql.exec("SELECT COUNT(*) AS n FROM receipt WHERE client_mutation_id = ?", "cm_answer_cleanup").one(),
    );
    expect(remaining).toEqual({ n: 0 });
  });

  it("刪草稿刪掉未確認的客戶希望、草稿摘要、待查與信稿", async () => {
    const ws = uniqueWorkspace();
    const token = await tokenFor(ws);
    const { deal, draft } = await seedPrivateCall(token, ws, "rec_drop_hope");
    await undoAutoAll(token, ws, draft);

    expect((await deleteDraft(token, ws, "rec_drop_hope", "privdel_drop_hope")).status).toBe(200);
    expect(await draftStatus(token, draft.draftId)).toBe(404);
    const after = await snapshotOf(token, deal.dealId);
    expect(after.facts ?? []).toEqual([]);
    expect(after.todos ?? []).toEqual([]);
    expect(await storageContains(ws, SECRET)).toBe(false);
  });

  it("舊私人刪除路由拒絕 DRAFT_ONLY scope，不刪草稿也不動已加入待辦", async () => {
    const ws = uniqueWorkspace();
    const token = await tokenFor(ws);
    const { deal, draft } = await seedPrivateCall(token, ws, "rec_scope_legacy");
    const todo = draft.todos[0]!;
    const added = await call<ReceiptJson>(makeApp(), "POST", `/v1/todos/${todo.todoId}/actions`, {
      token,
      json: { mutation: mutation(ws, todo.todoId, "cm_legacy_add", todo.revision), kind: "TODO_ACTION_KIND_ADD" },
    });
    expect(added.body.status).toBe("RECEIPT_STATUS_APPLIED");

    const rejected = await call<{ error?: { code: string } }>(
      makeApp(),
      "POST",
      "/v1/recordings/rec_scope_legacy/private-deletion",
      { token, json: { mutation: mutation(ws, "rec_scope_legacy", "cm_wrong_scope"), scope: "DRAFT_DELETION_SCOPE_DRAFT_ONLY" } },
    );

    expect(rejected.status).toBe(400);
    expect(rejected.body.error?.code).toBe("bad_request");
    expect(await draftStatus(token, draft.draftId)).toBe(200);
    expect(((await snapshotOf(token, deal.dealId)).todos ?? []).map((item) => item.todoId)).toContain(todo.todoId);
  });

  it("新草稿刪除路由拒絕省略 scope 或 UNSPECIFIED，不刪任何內容", async () => {
    const ws = uniqueWorkspace();
    const token = await tokenFor(ws);
    const { deal, draft } = await seedPrivateCall(token, ws, "rec_scope_draft_missing");
    const bodies = [
      { mutation: mutation(ws, "rec_scope_draft_missing", "cm_missing_scope") },
      {
        mutation: mutation(ws, "rec_scope_draft_missing", "cm_unspecified_scope"),
        scope: "DRAFT_DELETION_SCOPE_UNSPECIFIED",
      },
    ];
    for (const body of bodies) {
      const rejected = await call<{ error?: { code: string } }>(
        makeApp(),
        "POST",
        "/v1/recordings/rec_scope_draft_missing/draft-deletion",
        { token, json: body },
      );
      expect(rejected.status).toBe(400);
      expect(rejected.body.error?.code).toBe("bad_request");
    }
    expect(await draftStatus(token, draft.draftId)).toBe(200);
    expect((await snapshotOf(token, deal.dealId)).draftIds ?? []).toContain(draft.draftId);
  });

  it("未知 scope 在兩條刪除路由都拒絕，不能擴大刪除", async () => {
    const ws = uniqueWorkspace();
    const token = await tokenFor(ws);
    const { deal, draft } = await seedPrivateCall(token, ws, "rec_scope_unknown");
    for (const [route, id, scope] of [
      ["draft-deletion", "cm_unknown_draft", 99],
      ["private-deletion", "cm_unknown_private", 99],
      ["draft-deletion", "cm_unknown_draft_name", "DRAFT_DELETION_SCOPE_FUTURE"],
      ["private-deletion", "cm_unknown_private_name", "DRAFT_DELETION_SCOPE_FUTURE"],
      ["private-deletion", "cm_zero_number", 0],
      ["draft-deletion", "cm_one_number", 1],
    ] as const) {
      const rejected = await call<{ error?: { code: string } }>(
        makeApp(),
        "POST",
        `/v1/recordings/rec_scope_unknown/${route}`,
        { token, json: { mutation: mutation(ws, "rec_scope_unknown", id), scope } },
      );
      expect(rejected.status, `route=${route} scope=${String(scope)}`).toBe(400);
      expect(rejected.body.error?.code).toBe("bad_request");
    }
    expect(await draftStatus(token, draft.draftId)).toBe(200);
    expect((await snapshotOf(token, deal.dealId)).draftIds ?? []).toContain(draft.draftId);
  });

  it("舊私人路由拒絕未知的字串 scope，保留草稿", async () => {
    const ws = uniqueWorkspace();
    const token = await tokenFor(ws);
    const rec = "rec_unknown_name";
    const { draft } = await seedPrivateCall(token, ws, rec);
    const res = await call(makeApp(), "POST", `/v1/recordings/${rec}/private-deletion`, {
      token,
      json: {
        mutation: mutation(ws, rec, "cm_unknown_name"),
        scope: "DRAFT_DELETION_SCOPE_FUTURE",
      },
    });
    expect([res.status, await draftStatus(token, draft.draftId)]).toEqual([400, 200]);
  });

  it("舊私人路由省略或明示 UNSPECIFIED 仍相容整場私刪；錯配 scope 不重播舊回執", async () => {
    const ws = uniqueWorkspace();
    const token = await tokenFor(ws);
    const { deal, draft } = await seedPrivateCall(token, ws, "rec_old_compatible");
    const deleted = await call<ReceiptJson>(makeApp(), "POST", "/v1/recordings/rec_old_compatible/private-deletion", {
      token,
      json: {
        mutation: mutation(ws, "rec_old_compatible", "cm_old_unspecified"),
        scope: "DRAFT_DELETION_SCOPE_UNSPECIFIED",
      },
    });
    expect(deleted.status).toBe(200);
    expect(await draftStatus(token, draft.draftId)).toBe(404);
    expect((await snapshotOf(token, deal.dealId)).draftIds ?? []).not.toContain(draft.draftId);

    const replayWrongScope = await call<{ error?: { code: string } }>(
      makeApp(),
      "POST",
      "/v1/recordings/rec_old_compatible/private-deletion",
      {
        token,
        json: {
          mutation: mutation(ws, "rec_old_compatible", "cm_old_unspecified"),
          scope: "DRAFT_DELETION_SCOPE_FUTURE",
        },
      },
    );
    expect(replayWrongScope.status).toBe(400);
    expect(replayWrongScope.body.error?.code).toBe("bad_request");
  });
});
