import { env, runInDurableObject } from "cloudflare:test";
import { describe, expect, it } from "vitest";

import {
  call,
  createDeal,
  createDraft,
  makeApp,
  tokenFor,
  uniqueWorkspace,
  type BrandJson,
  type DraftJson,
} from "./support";
import { callTool, finish, scriptedModel, toolReply, type Seen } from "./chat-model";

/**
 * 票 #421：問某一家的來龍去脈。Missy 查往來紀錄、會議重點、案情、待查、小蛇卡和待辦，
 * 每一句重點附出處；出處由程式核對，沒有出處的不顯示。走 `POST /v1/chat/turns`，資料用畫面上同一組端點建。
 */

interface SourceJson {
  kind: string;
  id: string;
  date?: string;
  dealId?: string;
  draftId?: string;
  recordingId?: string;
  brandId?: string;
  basis?: string;
}

interface TurnJson {
  reply?: string;
  notes?: string;
  points?: { text: string; sources: SourceJson[] }[];
  cards?: { kind: string; id: string }[];
  options?: { label?: string; card?: { kind: string; id: string } }[];
  actions?: { action: string }[];
}

interface Entry {
  readonly code: string;
  readonly kind: string;
  readonly date?: string;
  readonly status?: string;
  readonly text: string;
}

interface History {
  readonly recordCount: number;
  readonly total: number;
  readonly entries: readonly Entry[];
}

const setup = makeApp();
let sequence = 0;
const next = () => (sequence += 1);

async function workspaceWithBrand(name = "山嵐茶飲") {
  const workspace = uniqueWorkspace("ws_history");
  const token = await tokenFor(workspace);
  const brandId = await addBrand({ workspace, token }, name);
  return { workspace, token, brandId };
}

async function addBrand(account: { workspace: string; token: string }, name: string) {
  const brand = await call<BrandJson>(setup, "POST", "/v1/brands", {
    token: account.token,
    json: { request_id: `req_brand_${account.workspace}_${next()}`, display_name: name },
  });
  return brand.body.brandId;
}

type Account = Awaited<ReturnType<typeof workspaceWithBrand>>;

const mutation = (account: Account, entityId: string, baseRevision = "0") => ({
  workspace_id: account.workspace,
  client_mutation_id: `cm_history_${next()}`,
  entity_id: entityId,
  base_revision: baseRevision,
});

async function dealIn(account: Account, shortName = "秋季補貨", brandId = account.brandId) {
  const deal = await createDeal(setup, account.token, account.workspace, `cm_history_deal_${next()}`, shortName, brandId);
  return deal.dealId;
}

async function noteOn(account: Account, dealId: string, text: string, occurredOn: string) {
  const result = await call<{ notes: { noteId: string; text: string }[] }>(setup, "POST", `/v1/deals/${dealId}/notes`, {
    token: account.token,
    json: { mutation: mutation(account, dealId), text, occurred_on: occurredOn },
  });
  expect(result.status).toBeLessThan(300);
  return result.body.notes.find((note) => note.text === text)!.noteId;
}

async function todoOn(account: Account, dealId: string, text: string, dueDate = "") {
  const result = await call<{ todo: { todoId: string } }>(setup, "POST", `/v1/deals/${dealId}/todos`, {
    token: account.token,
    json: { mutation: mutation(account, dealId), text, due_date: dueDate },
  });
  expect(result.status).toBeLessThan(300);
  return result.body.todo.todoId;
}

/** 一場會議（固定的整理結果）歸到這個商機。 */
async function meetingOn(account: Account, dealId: string, recordingId = `rec_history_${next()}`): Promise<DraftJson> {
  const draft = await createDraft(setup, account.token, recordingId, account.brandId);
  const current = (await call<DraftJson>(setup, "GET", `/v1/drafts/${draft.draftId}`, { token: account.token })).body;
  const moved = await call(setup, "POST", `/v1/drafts/${draft.draftId}/assignments`, {
    token: account.token,
    json: {
      mutation: mutation(account, draft.draftId, current.revision),
      target: "DRAFT_ASSIGNMENT_TARGET_EXISTING_DEAL",
      deal_id: dealId,
    },
  });
  expect(moved.status).toBe(200);
  return draft;
}

async function inWorkspace(account: Account, sql: string, ...bindings: (string | number | null)[]) {
  const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(account.workspace));
  await runInDurableObject(stub, (_instance, ctx) => {
    ctx.storage.sql.exec(sql, ...bindings);
  });
}

interface AskOptions {
  readonly acceptsPoints?: boolean;
  readonly before?: readonly { role: string; text: string }[];
}

const ask = (app: ReturnType<typeof makeApp>, account: Account, text: string, options: AskOptions = {}) =>
  call<TurnJson>(app, "POST", "/v1/chat/turns", {
    token: account.token,
    json: {
      request_id: `req_history_ask_${next()}`,
      messages: [...(options.before ?? []), { role: "CHAT_ROLE_USER", text }],
      accepts_points: options.acceptsPoints ?? true,
    },
  });

const history = (seen: Seen) => seen.results.at(-1) as History;

/** 照內容找模型看到的那一筆代號。 */
const codeOf = (seen: Seen, needle: string): string => {
  const hit = history(seen).entries.find((entry) => entry.text.includes(needle));
  if (hit === undefined) throw new Error(`紀錄裡沒有「${needle}」：${JSON.stringify(seen.results.at(-1))}`);
  return hit.code;
};

type Point = { text: string; from: readonly string[] };

/** 查一次這一家的紀錄，照看到的內容交出重點。 */
const readThenSay = (points: (seen: Seen) => readonly Point[], extra: Record<string, unknown> = {}, args: Record<string, unknown> = {}) =>
  scriptedModel(
    (seen) => [callTool("read_history", { brandCode: seen.user.brands[0]?.code, ...args })],
    (seen) => [finishWith(points(seen), extra)],
  );

const finishWith = (points: readonly Point[], extra: Record<string, unknown> = {}) => {
  const base = finish(typeof extra["reply"] === "string" ? extra["reply"] : "", extra);
  return callTool("finish", {
    ...base.args,
    points,
    ...(extra["transcript"] === undefined ? {} : { transcript: extra["transcript"] }),
    ...(extra["progress"] === undefined ? {} : { progress: extra["progress"] }),
  });
};

const textsOf = (body: TurnJson) => (body.points ?? []).map((point) => point.text);

describe("問一家的來龍去脈", () => {
  it("「上次跟山嵐談到哪」：查會議重點與往來紀錄，每一句重點附哪一天、哪一場、哪一則", async () => {
    const account = await workspaceWithBrand();
    const dealId = await dealIn(account);
    const draft = await meetingOn(account, dealId, "rec_history_main");
    const noteId = await noteOn(account, dealId, "王經理說報價要含安裝", "2026-12-18");
    const model = readThenSay((seen) => [
      { text: "上次談到預算由總部核准", from: [codeOf(seen, "預算由總部核准")] },
      { text: "王經理要報價含安裝", from: [codeOf(seen, "報價要含安裝")] },
    ]);

    const result = await ask(model.app, account, "上次跟山嵐談到哪");

    expect(result.status).toBe(200);
    expect(result.body.points).toEqual([
      {
        text: "上次談到預算由總部核准",
        sources: [
          {
            kind: "CHAT_SOURCE_KIND_MEETING",
            id: draft.draftId,
            date: "2026-12-11",
            dealId,
            draftId: draft.draftId,
            recordingId: "rec_history_main",
            brandId: account.brandId,
          },
        ],
      },
      {
        text: "王經理要報價含安裝",
        sources: [{ kind: "CHAT_SOURCE_KIND_NOTE", id: noteId, date: "2026-12-18", dealId, brandId: account.brandId }],
      },
    ]);
    expect(result.body.reply).toBe("「山嵐茶飲」的紀錄整理如下，點出處看原本那一筆。");
    // 模型只拿到短代號，拿不到真正的編號。
    const sent = model.requests.map((request) => request.body).join();
    for (const id of [draft.draftId, noteId, dealId, account.brandId]) expect(sent).not.toContain(id);
  });

  it("「他們卡在什麼、誰能決定」：案情、待查、小蛇卡和待辦都查得到，逐字稿那幾句不送", async () => {
    const account = await workspaceWithBrand();
    const dealId = await dealIn(account);
    await meetingOn(account, dealId);
    await todoOn(account, dealId, "寄樣品給王經理", "2026-12-29");
    await inWorkspace(
      account,
      `INSERT INTO brand_fact (brand_fact_id, draft_id, brand_id, text, created_at, deal_id, state, revision)
       VALUES ('fact_history_1', '', ?, '目前三間門市', '2026-12-05T02:00:00.000Z', ?, 1, 1)`,
      account.brandId,
      dealId,
    );
    const model = readThenSay(() => []);

    await ask(model.app, account, "他們卡在什麼，誰能決定");

    const seen = history(model.seen[1]!);
    const kinds = new Set(seen.entries.map((entry) => entry.kind));
    expect([...kinds].sort()).toEqual(["商機", "待查", "待辦", "案情", "會議", "MEDDIC"].sort());
    const texts = seen.entries.map((entry) => entry.text).join("\n");
    expect(texts).toContain("目前三間門市");
    expect(texts).toContain("沒有說明最後由誰簽核");
    expect(texts).toContain("總部就能簽，但沒說是誰");
    expect(texts).toContain("寄樣品給王經理");
    expect(model.requests[1]!.body).not.toContain("總部這邊就能簽");
  });

  it("更新狀況只查得到真的套用的那幾項，引的原話不送", async () => {
    const account = await workspaceWithBrand();
    const dealId = await dealIn(account);
    const items = [
      { kind: "add_fact", text: "付款改成月結 30 天", quote: "我們一律月結三十天" },
      { kind: "add_fact", text: "沒有套用的那一項" },
    ];
    const outcomes = items.map((_item, index) => ({ index, applied: index === 0, reason: null, previousFact: null }));
    await inWorkspace(
      account,
      `INSERT INTO deal_update_suggestion (suggestion_id, client_mutation_id, deal_id, status, source, items_json, apply_result_json, created_at, expires_at)
       VALUES ('dus_history', 'cm_history_update', ?, 3, 1, ?, ?, '2026-12-20T02:00:00.000Z', '2027-12-20T02:00:00.000Z')`,
      dealId,
      JSON.stringify(items),
      JSON.stringify(outcomes),
    );
    const model = readThenSay((seen) => [{ text: "付款改成月結 30 天", from: [codeOf(seen, "月結")] }]);

    const result = await ask(model.app, account, "山嵐付款條件是什麼");

    expect(result.body.points?.[0]?.sources).toEqual([
      { kind: "CHAT_SOURCE_KIND_UPDATE", id: "dus_history", date: "2026-12-20", dealId, brandId: account.brandId },
    ]);
    expect(model.requests[1]!.body).not.toContain("沒有套用的那一項");
    expect(model.requests[1]!.body).not.toContain("月結三十天");
  });

  it("接著問「那報價呢」：上一輪的重點在對話裡，再查一次照樣附出處", async () => {
    const account = await workspaceWithBrand();
    const dealId = await dealIn(account);
    const noteId = await noteOn(account, dealId, "報價 12 萬含安裝", "2026-12-18");
    const model = readThenSay((seen) => [{ text: "報價是 12 萬，含安裝", from: [codeOf(seen, "報價 12 萬")] }]);

    const result = await ask(model.app, account, "那報價呢", {
      before: [
        { role: "CHAT_ROLE_USER", text: "上次跟山嵐談到哪" },
        { role: "CHAT_ROLE_MISSY", text: "「山嵐茶飲」的紀錄整理如下。上次談到安裝時間" },
      ],
    });

    expect(model.seen[0]!.raw).toContain("上次談到安裝時間");
    expect(result.body.points?.[0]?.sources.map((source) => source.id)).toEqual([noteId]);
  });
});

describe("沒有出處的重點不顯示", () => {
  it("沒寫出處、自己編的代號、數字對不上原文的，全部拿掉", async () => {
    const account = await workspaceWithBrand();
    const dealId = await dealIn(account);
    await noteOn(account, dealId, "王經理說報價 12 萬", "2026-12-18");
    const model = readThenSay((seen) => {
      const code = codeOf(seen, "報價 12 萬");
      return [
        { text: "王經理提到報價 12 萬", from: [code] },
        { text: "對方很有興趣", from: [] },
        { text: "年底前要簽約", from: ["s99", "t1", dealId] },
        { text: "報價是 15 萬", from: [code] },
        { text: "12 月 18 日談過報價", from: [code] },
      ];
    });

    const result = await ask(model.app, account, "山嵐的報價");

    expect(textsOf(result.body)).toEqual(["王經理提到報價 12 萬", "12 月 18 日談過報價"]);
  });

  it("模型在回話裡自己講的事不顯示，只留附出處的重點", async () => {
    const account = await workspaceWithBrand();
    const dealId = await dealIn(account);
    await noteOn(account, dealId, "王經理要樣品", "2026-12-18");
    const model = readThenSay((seen) => [{ text: "王經理要樣品", from: [codeOf(seen, "要樣品")] }], {
      reply: "王經理已經答應下週簽 30 萬。",
    });

    const result = await ask(model.app, account, "山嵐怎麼樣了");

    expect(result.body.reply).toBe("「山嵐茶飲」的紀錄整理如下，點出處看原本那一筆。");
  });

  it("查過卻一句都附不上：照實說沒查到，不放模型的話", async () => {
    const account = await workspaceWithBrand();
    const dealId = await dealIn(account);
    await noteOn(account, dealId, "王經理要樣品", "2026-12-18");
    const model = readThenSay(() => [{ text: "他們想要月結", from: [] }], { reply: "他們想要月結。" });

    const result = await ask(model.app, account, "山嵐的付款條件");

    expect(result.body.points ?? []).toEqual([]);
    expect(result.body.reply).toBe("「山嵐茶飲」的紀錄裡沒查到可以回答的內容。");
  });

  it("查了紀錄又拿出卡片、沒有重點：不說沒查到，也不放模型的話", async () => {
    const account = await workspaceWithBrand();
    await todoOn(account, await dealIn(account), "寄報價");
    const model = scriptedModel(
      (seen) => [callTool("read_history", { brandCode: seen.user.brands[0]?.code }), callTool("search_todos")],
      () => [finishWith([], { reply: "王經理很急。", cards: ["t1"] })],
    );

    const result = await ask(model.app, account, "山嵐有什麼要做的");

    expect(result.body.reply).toBe("查到的列在下面。");
    expect(result.body.cards).toHaveLength(1);
  });

  it("這家沒有任何紀錄：說還沒有紀錄", async () => {
    const account = await workspaceWithBrand();
    await dealIn(account);
    const model = readThenSay(() => [], { reply: "他們上次說要考慮。" });

    const result = await ask(model.app, account, "山嵐談到哪了");

    expect(result.body.reply).toBe("「山嵐茶飲」還沒有紀錄。");
    expect(result.body.points ?? []).toEqual([]);
  });

  it("同一句交代了回信習慣：「還沒有紀錄」照說，後面接記不住", async () => {
    const account = await workspaceWithBrand();
    await dealIn(account);
    const model = scriptedModel(
      (seen) => [callTool("read_history", { brandCode: seen.user.brands[0]?.code })],
      () => [callTool("finish", { ...finish("").args, points: [], unkept: true })],
    );

    const result = await ask(model.app, account, "山嵐談到哪了？以後回信短一點");

    expect(result.body.reply).toBe("「山嵐茶飲」還沒有紀錄。習慣和語氣這類做法我目前還記不住，之後不會照著做。");
  });

  it("兩筆紀錄說法不同：兩筆都列、各帶日期，不替他決定", async () => {
    const account = await workspaceWithBrand();
    const dealId = await dealIn(account);
    await noteOn(account, dealId, "交期要 2 週", "2026-12-10");
    await noteOn(account, dealId, "交期要 4 週", "2026-12-20");
    const model = readThenSay((seen) => [
      { text: "12 月 10 日說交期 2 週", from: [codeOf(seen, "交期要 2 週")] },
      { text: "12 月 20 日說交期 4 週", from: [codeOf(seen, "交期要 4 週")] },
    ]);

    const result = await ask(model.app, account, "山嵐交期多久");

    expect((result.body.points ?? []).map((point) => [point.text, point.sources[0]?.date])).toEqual([
      ["12 月 10 日說交期 2 週", "2026-12-10"],
      ["12 月 20 日說交期 4 週", "2026-12-20"],
    ]);
  });

  it("一句又問又交代做事：模型在回話裡自己講的事一樣不顯示，只留附出處的重點", async () => {
    const account = await workspaceWithBrand();
    await noteOn(account, await dealIn(account), "王經理要樣品", "2026-12-18");
    const model = readThenSay((seen) => [{ text: "王經理要樣品", from: [codeOf(seen, "要樣品")] }], {
      reply: "王經理已經答應下週簽 30 萬。",
      actions: [{ action: "todo.add", fields: { brandName: "山嵐茶飲", text: "寄報價" } }],
    });

    const result = await ask(model.app, account, "上次跟山嵐談到哪？順便幫我記得寄報價");

    expect(result.body.actions).toHaveLength(1);
    expect(textsOf(result.body)).toEqual(["王經理要樣品"]);
    expect(JSON.stringify(result.body)).not.toContain("30 萬");
  });

  it("一句又問又交代做事：有一筆沒寫成時顯示的那句也帶開頭句，舊手機的重點併在裡面", async () => {
    const account = await workspaceWithBrand();
    await noteOn(account, await dealIn(account), "王經理要樣品", "2026-12-18");
    const model = () =>
      readThenSay((seen) => [{ text: "王經理要樣品", from: [codeOf(seen, "要樣品")] }], {
        actions: [{ action: "todo.add", fields: { brandName: "山嵐茶飲", text: "寄報價" } }],
      });

    const tap = await ask(model().app, account, "上次跟山嵐談到哪？順便幫我記得寄報價");
    const old = await ask(model().app, account, "上次跟山嵐談到哪？順便幫我記得寄報價", { acceptsPoints: false });

    const lead = "「山嵐茶飲」的紀錄整理如下";
    expect(tap.body.reply).toContain(lead);
    expect(tap.body.notes).toContain(lead);
    expect(old.body.reply).toContain("王經理要樣品（12月18日 往來紀錄）");
    expect(old.body.notes).toContain("王經理要樣品（12月18日 往來紀錄）");
  });

  it("一句又問又交代做事、那件事做不了：查到的重點照給，也照樣說沒做", async () => {
    const account = await workspaceWithBrand();
    await noteOn(account, await dealIn(account), "王經理要樣品", "2026-12-18");
    const model = readThenSay((seen) => [{ text: "王經理要樣品", from: [codeOf(seen, "要樣品")] }], {
      actions: [{ action: "mail.send", fields: {} }],
    });

    const result = await ask(model.app, account, "上次跟山嵐談到哪？順便把報價寄給他");

    expect(result.body.actions ?? []).toHaveLength(0);
    expect(textsOf(result.body)).toEqual(["王經理要樣品"]);
    expect(result.body.reply).toContain("「山嵐茶飲」的紀錄整理如下");
    expect(result.body.reply).toContain("這件事我還做不到");
  });
});

describe("Missy 估的和你確認的分得出來", () => {
  it("預期成交日、案情、小蛇卡各帶自己的身分", async () => {
    const account = await workspaceWithBrand();
    const dealId = await dealIn(account);
    const estimated = await dealIn(account, "春季禮盒");
    await inWorkspace(
      account,
      "INSERT INTO deal_expected_close (deal_id, date, origin, set_seq, revision) VALUES (?, '2027-01-15', 1, 0, 1)",
      dealId,
    );
    await meetingOn(account, dealId);
    await inWorkspace(
      account,
      `INSERT INTO draft (draft_id, recording_id, brand_id, revision, state, created_at, framework_json, deal_id)
       VALUES ('draft_estimate', 'rec_estimate', ?, 1, 1, '2026-12-12T02:00:00.000Z', '{}', ?)`,
      account.brandId,
      estimated,
    );
    await inWorkspace(
      account,
      `INSERT INTO draft_close_estimate (draft_id, seq, date, quote, quote_hash, occurred_at, expires_at, created_at)
       VALUES ('draft_estimate', 1, '2027-02-20', '', '', '2026-12-12T02:00:00.000Z', '2027-03-01T00:00:00.000Z', '2026-12-12T02:00:00.000Z')`,
    );
    await inWorkspace(
      account,
      `INSERT INTO brand_fact (brand_fact_id, draft_id, brand_id, text, created_at, deal_id, state, revision)
       VALUES ('fact_hope', '', ?, '希望過年前到貨', '2026-12-05T02:00:00.000Z', ?, 2, 1)`,
      account.brandId,
      dealId,
    );
    const model = readThenSay((seen) => [
      { text: "秋季補貨 1 月 15 日成交", from: [codeOf(seen, "2027-01-15")] },
      { text: "春季禮盒估 2 月 20 日", from: [codeOf(seen, "2027-02-20")] },
      { text: "客戶希望過年前到貨", from: [codeOf(seen, "希望過年前到貨")] },
      { text: "總部能簽，還沒確認是誰", from: [codeOf(seen, "總部就能簽")] },
    ]);

    const result = await ask(model.app, account, "山嵐什麼時候成交");

    expect((result.body.points ?? []).map((point) => point.sources[0]?.basis)).toEqual([
      "CHAT_SOURCE_BASIS_USER_CONFIRMED",
      "CHAT_SOURCE_BASIS_MISSY_ESTIMATE",
      "CHAT_SOURCE_BASIS_CUSTOMER_HOPE",
      "CHAT_SOURCE_BASIS_UNCONFIRMED",
    ]);
  });
});

describe("私人、已刪除、別家、別的帳號的內容不出現", () => {
  it("標成私人的那一場刪掉後，重點、原話都查不到", async () => {
    const account = await workspaceWithBrand();
    const dealId = await dealIn(account);
    await meetingOn(account, dealId, "rec_history_private");
    await noteOn(account, dealId, "公開的一筆", "2026-12-18");
    const deleted = await call(setup, "POST", "/v1/recordings/rec_history_private/private-deletion", {
      token: account.token,
      json: { mutation: mutation(account, "rec_history_private") },
    });
    expect(deleted.status).toBe(200);
    const model = readThenSay(() => []);

    await ask(model.app, account, "山嵐上次談什麼");

    expect(history(model.seen[1]!).entries.map((entry) => entry.kind).sort()).toEqual(["商機", "往來紀錄"].sort());
    expect(model.requests[1]!.body).not.toContain("預算由總部核准");
  });

  it("查到之後那一筆才被刪：那一句重點拿掉", async () => {
    const account = await workspaceWithBrand();
    const dealId = await dealIn(account);
    const noteId = await noteOn(account, dealId, "等一下會刪掉的話", "2026-12-18");
    await noteOn(account, dealId, "留著的話", "2026-12-19");
    let removal: Promise<unknown> = Promise.resolve();
    const model = scriptedModel(
      (seen) => [callTool("read_history", { brandCode: seen.user.brands[0]?.code })],
      (seen) => {
        removal = inWorkspace(account, "DELETE FROM deal_note WHERE note_id = ?", noteId);
        const said = finishWith([
          { text: "會刪掉的那句", from: [codeOf(seen, "等一下會刪掉")] },
          { text: "留著的那句", from: [codeOf(seen, "留著的話")] },
        ]);
        // 回應晚一點到：刪除一定先做完，收尾的核對才看得到。
        return { ...toolReply([said]), afterMs: 300 };
      },
    );

    const result = await ask(model.app, account, "山嵐談到哪");
    await removal;

    expect(textsOf(result.body)).toEqual(["留著的那句"]);
  });

  it("別家和別的帳號的紀錄不在這一家裡；講到別家名字的重點也拿掉", async () => {
    const account = await workspaceWithBrand();
    const dealId = await dealIn(account);
    await noteOn(account, dealId, "山嵐的紀錄", "2026-12-18");
    const otherBrand = await addBrand(account, "海角食堂");
    await noteOn(account, await dealIn(account, "海角的案", otherBrand), "海角的底價 8 萬", "2026-12-18");
    const stranger = await workspaceWithBrand();
    await noteOn(stranger, await dealIn(stranger), "別人帳號的紀錄", "2026-12-18");
    const model = readThenSay((seen) => [
      { text: "海角食堂也在比價", from: [codeOf(seen, "山嵐的紀錄")] },
      { text: "山嵐有一筆紀錄", from: [codeOf(seen, "山嵐的紀錄")] },
    ]);

    const result = await ask(model.app, account, "山嵐的狀況");

    const sent = model.requests[1]!.body!;
    expect(sent).not.toContain("海角的底價");
    expect(sent).not.toContain("別人帳號的紀錄");
    expect(textsOf(result.body)).toEqual(["山嵐有一筆紀錄"]);
  });

  it("一句重點不能同時掛兩家的出處", async () => {
    const account = await workspaceWithBrand();
    await noteOn(account, await dealIn(account), "山嵐的紀錄", "2026-12-18");
    const otherBrand = await addBrand(account, "海角食堂");
    await noteOn(account, await dealIn(account, "海角的案", otherBrand), "海角的紀錄", "2026-12-18");
    let first = "";
    const model = scriptedModel(
      (seen) => [callTool("read_history", { brandCode: seen.user.brands[0]?.code })],
      (seen) => {
        first = codeOf(seen, "山嵐的紀錄");
        return [callTool("read_history", { brandCode: seen.user.brands[1]?.code })];
      },
      (seen) => [finishWith([{ text: "兩家都在談", from: [first, codeOf(seen, "海角的紀錄")] }])],
    );

    const result = await ask(model.app, account, "山嵐跟海角");

    expect(result.body.points ?? []).toEqual([]);
  });

  it("紀錄裡的電話先遮掉才給模型", async () => {
    const account = await workspaceWithBrand();
    await noteOn(account, await dealIn(account), "王經理手機 0912-345-678", "2026-12-18");
    const model = readThenSay(() => []);

    await ask(model.app, account, "山嵐的紀錄");

    expect(model.requests[1]!.body).not.toContain("0912-345-678");
    expect(history(model.seen[1]!).entries.some((entry) => entry.text.includes("王經理手機"))).toBe(true);
  });
});

describe("要逐字稿原話", () => {
  it("說原話只在手機，給整理過的重點和那場會議的入口", async () => {
    const account = await workspaceWithBrand();
    const dealId = await dealIn(account);
    const draft = await meetingOn(account, dealId);
    const model = readThenSay((seen) => [{ text: "預算由總部核准", from: [codeOf(seen, "預算由總部核准")] }], { transcript: true });

    const result = await ask(model.app, account, "他原話怎麼說的");

    expect(result.body.reply).toBe("原話只在這支手機上，我看不到。這是整理過的重點，點出處看那一場。");
    expect(result.body.points?.[0]?.sources).toMatchObject([{ kind: "CHAT_SOURCE_KIND_MEETING", draftId: draft.draftId }]);
  });
});

describe("舊手機與查法", () => {
  it("舊手機（沒說畫得出出處）：重點連日期寫進回話", async () => {
    const account = await workspaceWithBrand();
    await noteOn(account, await dealIn(account), "王經理要樣品", "2026-12-18");
    const model = readThenSay((seen) => [{ text: "王經理要樣品", from: [codeOf(seen, "要樣品")] }]);

    const result = await ask(model.app, account, "山嵐談到哪", { acceptsPoints: false });

    expect(result.body.reply).toBe("「山嵐茶飲」的紀錄整理如下。\n・王經理要樣品（12月18日 往來紀錄）");
    expect(result.body.points ?? []).toEqual([]);
  });

  it("可以只看某一種、或用關鍵字找", async () => {
    const account = await workspaceWithBrand();
    const dealId = await dealIn(account);
    await meetingOn(account, dealId);
    await noteOn(account, dealId, "報價含安裝", "2026-12-18");
    await noteOn(account, dealId, "約好看場地", "2026-12-19");
    const model = scriptedModel(
      (seen) => [
        callTool("read_history", { brandCode: seen.user.brands[0]?.code, type: "note" }),
        callTool("read_history", { brandCode: seen.user.brands[0]?.code, keyword: "報價" }),
      ],
      () => [finishWith([])],
    );

    await ask(model.app, account, "山嵐的紀錄");

    const [notes, quoted] = model.seen[1]!.results as History[];
    expect(notes?.entries.map((entry) => entry.text)).toEqual(["約好看場地", "報價含安裝"]);
    expect(quoted?.entries.every((entry) => entry.text.includes("報價"))).toBe(true);
    expect(quoted?.recordCount).toBeGreaterThan(2);
  });

  it("六家以上、查到兩家但模型沒給選項：補的選項是查到的那兩家", async () => {
    const account = await workspaceWithBrand("山嵐茶飲");
    const second = await addBrand(account, "山嵐食品");
    for (const name of ["甲", "乙", "丙", "丁"]) await addBrand(account, `${name}公司`);
    const model = scriptedModel(
      () => [callTool("search_brands", { keyword: "山嵐" })],
      () => [finish("你是問哪一家？", { replyKind: "question", questionKind: "pick_brand" })],
      () => [finish("你是問哪一家？", { replyKind: "question", questionKind: "pick_brand" })],
    );

    const result = await ask(model.app, account, "山嵐的案子到哪了");

    expect((result.body.options ?? []).map((option) => option.card?.id).sort()).toEqual([account.brandId, second].sort());
  });
});

describe("問某一家的進度（票 #540）", () => {
  it("progress: true 時最多留 3 句重點；一般查詢仍可到 6 句", async () => {
    const account = await workspaceWithBrand();
    const dealId = await dealIn(account);
    await noteOn(account, dealId, "第一則紀錄", "2026-12-11");
    await noteOn(account, dealId, "第二則紀錄", "2026-12-12");
    await noteOn(account, dealId, "第三則紀錄", "2026-12-13");
    await noteOn(account, dealId, "第四則紀錄", "2026-12-14");
    const makePoints = (seen: Seen): Point[] => [
      { text: "第一則紀錄", from: [codeOf(seen, "第一則紀錄")] },
      { text: "第二則紀錄", from: [codeOf(seen, "第二則紀錄")] },
      { text: "第三則紀錄", from: [codeOf(seen, "第三則紀錄")] },
      { text: "第四則紀錄", from: [codeOf(seen, "第四則紀錄")] },
    ];
    const progressModel = readThenSay(makePoints, { progress: true });
    const detailModel = readThenSay(makePoints, { progress: false });

    const brief = await ask(progressModel.app, account, "給我看山嵐的進度");
    const detail = await ask(detailModel.app, account, "山嵐有哪些紀錄");

    expect(brief.body.points).toHaveLength(3);
    expect(detail.body.points).toHaveLength(4);
  });

  it("舊手機（accepts_points: false）問進度最多 3 句，MEDDIC 出處寫欄位名稱不出現小蛇卡", async () => {
    const account = await workspaceWithBrand();
    const dealId = await dealIn(account);
    await meetingOn(account, dealId, "rec_history_meddic");
    await noteOn(account, dealId, "第一則紀錄", "2026-12-12");
    await noteOn(account, dealId, "第二則紀錄", "2026-12-13");
    await noteOn(account, dealId, "第三則紀錄", "2026-12-14");
    const model = readThenSay(
      (seen) => [
        { text: "總部就能簽，但沒說是誰", from: [codeOf(seen, "總部就能簽")] },
        { text: "第一則紀錄", from: [codeOf(seen, "第一則紀錄")] },
        { text: "第二則紀錄", from: [codeOf(seen, "第二則紀錄")] },
        { text: "第三則紀錄", from: [codeOf(seen, "第三則紀錄")] },
      ],
      { progress: true },
    );

    const result = await ask(model.app, account, "山嵐進度如何", { acceptsPoints: false });

    expect(result.status).toBe(200);
    expect(result.body.points ?? []).toEqual([]);
    const reply = result.body.reply ?? "";
    expect(reply.split("\n").filter((line) => line.startsWith("・"))).toHaveLength(3);
    expect(reply).not.toContain("小蛇卡");
    expect(reply).toContain("經濟決策者");
  });

  it("read_history 讀到的 MEDDIC 紀錄不再寫成小蛇卡", async () => {
    const account = await workspaceWithBrand();
    const dealId = await dealIn(account);
    await meetingOn(account, dealId, "rec_history_meddic_2");
    const model = readThenSay(() => []);

    await ask(model.app, account, "山嵐的紀錄");

    const seen = history(model.seen[1]!);
    expect(model.requests[1]!.body).not.toContain("小蛇卡");
    expect(seen.entries.some((entry) => entry.kind === "MEDDIC")).toBe(true);
  });

  it("多個進行中商機分不出哪一個：反問並回傳可按的商機選項卡片", async () => {
    const account = await workspaceWithBrand();
    const dealA = await dealIn(account, "中秋禮盒");
    const dealB = await dealIn(account, "門市茶包");
    const model = scriptedModel(
      (seen) => [callTool("search_deals", { brandCode: seen.user.brands[0]?.code, status: "open" })],
      (seen) => {
        const listed = (seen.results.at(-1) as { deals: { code: string }[] }).deals;
        return [finishWith([], { reply: "你想看哪個商機的進度？", replyKind: "question", questionKind: "pick_record", options: listed.map((deal) => deal.code) })];
      },
    );

    const result = await ask(model.app, account, "給我看山嵐的進度");

    expect(result.status).toBe(200);
    expect(result.body.reply).toBe("你想看哪個商機的進度？");
    expect(result.body.points ?? []).toEqual([]);
    expect((result.body.options ?? []).map((option) => option.card?.id).sort()).toEqual([dealA, dealB].sort());
  });

  it("只查了 read_history 就反問哪個商機但沒給選項：程式退回一次要求補選項", async () => {
    const account = await workspaceWithBrand();
    const dealA = await dealIn(account, "中秋禮盒");
    const dealB = await dealIn(account, "門市茶包");
    const model = scriptedModel(
      (seen) => [callTool("read_history", { brandCode: seen.user.brands[0]?.code })],
      () => [finishWith([], { reply: "你想看哪個商機的進度？", replyKind: "question", questionKind: "pick_record", options: [] })],
      (seen) => [callTool("search_deals", { brandCode: seen.user.brands[0]?.code, status: "open" })],
      (seen) => {
        const listed = (seen.results.at(-1) as { deals: { code: string }[] }).deals;
        return [finishWith([], { reply: "你想看哪個商機的進度？", replyKind: "question", questionKind: "pick_record", options: listed.map((deal) => deal.code) })];
      },
    );

    const result = await ask(model.app, account, "給我看山嵐的進度");

    expect(result.status).toBe(200);
    expect(String(model.seen[2]?.results.at(-1))).toContain("search_deals");
    expect((result.body.options ?? []).map((option) => option.card?.id).sort()).toEqual([dealA, dealB].sort());
  });
});
