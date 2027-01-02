import { describe, expect, it } from "vitest";

import { createFakeProviders } from "../src/providers/index";
import { FIXED_DRAFT_PLAN } from "../src/providers/llm";
import { scriptedFileReader, testPage } from "./file-reader-model";
import { call, draftRequestJson, makeApp, tokenFor, uniqueWorkspace, type BrandJson, type DraftJson } from "./support";
import { callTool, scriptedModel, type ModelCall, type Seen } from "./chat-model";
import vector from "../../contract/vectors/chat-draft-ask.json";
import { scriptedReader } from "./web-reader-model";
import { fakeSite, html } from "./web-site";

/**
 * 票 #577 第 4 點：還沒歸品牌的會議，對話問到時 Missy 問一句就歸好並回答。
 * 走 `POST /v1/chat/turns`；手機的歸屬走 `POST /v1/drafts/:draftId/brand-assignments`。內容全部虛構。
 */

interface OptionJson {
  label?: string;
  picks?: { kind: string; id: string };
  card?: { kind: string; id: string };
}

interface ActionJson {
  action: string;
  brandCreate?: { displayName: string };
  draftAssignBrand?: { draftId: string; baseRevision?: string; brandId?: string; brandActionIndex?: number };
}

interface TurnJson {
  reply?: string;
  points?: { text: string; sources: { draftId?: string; brandId?: string; kind: string }[] }[];
  options?: OptionJson[];
  actions?: ActionJson[];
  draftAsk?: { draftId: string; brandId?: string; preview?: string };
  skippedDraftId?: string;
}

const PROMISE = "答應下週三前寄三款樣品";

let sequence = 0;
const next = () => (sequence += 1);
const setup = makeApp();

type Account = { workspace: string; token: string };

async function account(): Promise<Account> {
  const workspace = uniqueWorkspace("ws_meetings");
  return { workspace, token: await tokenFor(workspace) };
}

async function addBrand(who: Account, name: string): Promise<string> {
  const brand = await call<BrandJson>(setup, "POST", "/v1/brands", {
    token: who.token,
    json: { request_id: `req_meetings_brand_${next()}`, display_name: name },
  });
  return brand.body.brandId;
}

/** 一場沒聽出是哪一家的會議。 */
async function unassigned(who: Account, conclusion = `這次${PROMISE}`): Promise<DraftJson> {
  const app = makeApp({
    providers: createFakeProviders({
      llm: { plan: { ...FIXED_DRAFT_PLAN, summary: { conclusion, points: [{ text: "樣品要附成分表" }] }, pending: [], todos: [], letters: [] } },
    }),
  });
  const result = await call<DraftJson>(app, "POST", `/v1/recordings/rec_meetings_${next()}/draft`, {
    token: who.token,
    json: draftRequestJson(conclusion, undefined),
  });
  expect([200, 201]).toContain(result.status);
  return result.body;
}

const draftNow = async (who: Account, draftId: string) => (await call<DraftJson & { brandId?: string; brandAssignmentStatus?: string }>(setup, "GET", `/v1/drafts/${draftId}`, { token: who.token })).body;

interface Ask {
  readonly asks?: readonly Record<string, unknown>[];
  readonly before?: readonly { role: string; text: string }[];
  readonly oldApp?: boolean;
  readonly picked?: Record<string, unknown>;
  readonly file?: Record<string, unknown>;
}

const ask = (app: ReturnType<typeof makeApp>, who: Account, text: string, options: Ask = {}) =>
  call<TurnJson>(app, "POST", "/v1/chat/turns", {
    token: who.token,
    json: {
      request_id: `req_meetings_ask_${next()}`,
      messages: [...(options.before ?? []), { role: "CHAT_ROLE_USER", text }],
      accepts_points: true,
      ...(options.oldApp === true ? {} : { accepts_draft_brand: true }),
      ...(options.asks === undefined ? {} : { draft_asks: options.asks }),
      ...(options.picked === undefined ? {} : { picked: options.picked }),
      ...(options.file === undefined ? {} : { file: options.file }),
    },
  });

interface Meeting {
  readonly code: string;
  readonly entries: readonly { readonly code: string; readonly text: string }[];
}

const meetingsSeen = (seen: Seen): readonly Meeting[] => (seen.results.at(-1) as { meetings: Meeting[] }).meetings;
const brandCodeOf = (seen: Seen, name: string): string => seen.user.brands.find((brand) => brand.name === name)!.code;

const done = (extra: Record<string, unknown> = {}): ModelCall => callTool("finish", { reply: "", actions: [], cards: [], options: [], points: [], ...extra });
const lookUp = () => [callTool("search_unassigned_meetings")];

/** 模型查未歸會議，照第一場回答 finish 的 meeting 欄位。 */
const askingAbout = (name: string) =>
  scriptedModel(lookUp, (seen) => [done({ meeting: { code: meetingsSeen(seen)[0]!.code, decision: "ask", brandCode: brandCodeOf(seen, name) } })]);

describe("對話問到還沒歸的會議", () => {
  it("先問「可能是這家嗎？」給是／否，不拿內容當那一家的答案，也不歸", async () => {
    const who = await account();
    const tea = await addBrand(who, "山嵐茶飲");
    const draft = await unassigned(who);
    const model = scriptedModel(lookUp, (seen) => [
      done({
        meeting: { code: meetingsSeen(seen)[0]!.code, decision: "ask", brandCode: brandCodeOf(seen, "山嵐茶飲") },
        points: [{ text: PROMISE, from: [meetingsSeen(seen)[0]!.entries[0]!.code] }],
      }),
    ]);

    const result = await ask(model.app, who, "上次會議答應了什麼");

    expect(result.status).toBe(200);
    expect(result.body.reply).toContain("可能是「山嵐茶飲」嗎？");
    // 摘要只給畫面看，不在會被手機當歷史帶回的那一句裡。
    expect(result.body.reply).not.toContain(PROMISE);
    expect(result.body.draftAsk?.preview).toContain(PROMISE);
    // 按「是」＝指這一家：手機照 picks 帶回來。
    expect(result.body.options).toEqual([{ label: "是", picks: { kind: "CHAT_CARD_KIND_BRAND", id: tea } }, { label: "否" }]);
    expect(result.body.draftAsk).toMatchObject({ draftId: draft.draftId, brandId: tea });
    expect(result.body.actions ?? []).toEqual([]);
    expect(result.body.points ?? []).toEqual([]);
    // 模型只拿到短代號。
    expect(model.requests.map((request) => request.body).join()).not.toContain(draft.draftId);
  });

  const WAITING = (draftId: string, brandId = "") => [{ draft_id: draftId, brand_id: brandId, waiting: true }];
  const QUESTION = { role: "CHAT_ROLE_USER", text: "上次會議答應了什麼" };
  const ASKED_BRAND = (name: string) => [QUESTION, { role: "CHAT_ROLE_MISSY", text: `有一場會議還沒歸品牌。可能是「${name}」嗎？` }];
  const ASKED_WHICH = [QUESTION, { role: "CHAT_ROLE_MISSY", text: "有一場會議還沒歸品牌。是哪一家的？" }];

  /** 使用者回答了上一句：模型讀 asking 那一場，照 [decide] 收尾。 */
  interface Asking {
    readonly code: string;
    readonly brandCode?: string;
    readonly entries: Meeting["entries"];
  }
  const askingOf = (seen: Seen): Asking => (seen.user as unknown as { asking: Asking }).asking;
  const promiseCode = (entries: Meeting["entries"]) => entries.find((entry) => entry.text.includes(PROMISE))!.code;

  const assignTo = (seen: Seen, fields: Record<string, unknown>) => [{ action: "draft.assignBrand", fields: { meeting: askingOf(seen).code, ...fields } }];
  const assigning = (fields: (seen: Seen) => Record<string, unknown>) =>
    scriptedModel((seen) => [
      done({ meetingAnswered: true, actions: assignTo(seen, fields(seen)), points: [{ text: PROMISE, from: [promiseCode(askingOf(seen).entries)] }] }),
    ]);

  it("回「對啊就是他們」：同一輪交出歸屬動作並回答原本的問題，出處掛在那一家", async () => {
    const who = await account();
    const brandId = await addBrand(who, "山嵐茶飲");
    const draft = await unassigned(who);
    const model = assigning((seen) => ({ brandCode: askingOf(seen).brandCode }));

    const result = await ask(model.app, who, "對啊就是他們", { before: ASKED_BRAND("山嵐茶飲"), asks: WAITING(draft.draftId, brandId) });

    expect(result.status).toBe(200);
    expect(result.body.actions).toEqual([
      { action: "draft.assignBrand", draftAssignBrand: { draftId: draft.draftId, baseRevision: draft.revision, brandId } },
    ]);
    expect(result.body.points?.map((point) => [point.text, point.sources[0]!.draftId, point.sources[0]!.brandId])).toEqual([
      [PROMISE, draft.draftId, brandId],
    ]);
    expect(result.body.reply).toBe("「山嵐茶飲」的紀錄整理如下，點出處看原本那一筆。");
    // 雲端只讀：歸屬由手機做。
    expect((await draftNow(who, draft.draftId)).brandAssignmentStatus).toBe("DRAFT_ASSIGNMENT_STATUS_UNASSIGNED");
  });

  it("沒問過就不歸、不拿內容回答：模型自己猜的只能拿來問", async () => {
    const who = await account();
    await addBrand(who, "山嵐茶飲");
    const draft = await unassigned(who);
    const model = scriptedModel(lookUp, (seen) => [
      done({
        actions: [{ action: "draft.assignBrand", fields: { meeting: meetingsSeen(seen)[0]!.code, brandCode: brandCodeOf(seen, "山嵐茶飲") } }],
        points: [{ text: PROMISE, from: [promiseCode(meetingsSeen(seen)[0]!.entries)] }],
      }),
    ]);

    const result = await ask(model.app, who, "上次會議答應了什麼");

    expect(result.body.actions ?? []).toEqual([]);
    expect(result.body.points ?? []).toEqual([]);
    expect(result.body.options?.map((option) => option.label)).toEqual(["是", "否"]);
    expect(result.body.draftAsk?.draftId).toBe(draft.draftId);
  });

  it("答「否」：每一家都給他按（最可能的在前、剛說不是的排最後），另有「先不用」", async () => {
    const who = await account();
    const ids: string[] = [];
    for (const name of ["山嵐茶飲", "晨光烘焙", "青田家居", "和風食品", "北海漁產", "松濤文具"]) ids.push(await addBrand(who, name));
    const draft = await unassigned(who);
    const model = scriptedModel((seen) => [
      done({ meeting: { code: askingOf(seen).code, decision: "ask", brandCode: "" }, options: [brandCodeOf(seen, "晨光烘焙")] }),
    ]);

    const result = await ask(model.app, who, "否", { before: ASKED_BRAND("山嵐茶飲"), asks: WAITING(draft.draftId, ids[0]) });

    const cards = result.body.options!.flatMap((option) => (option.card === undefined ? [] : [option.card.id]));
    expect(cards).toHaveLength(6);
    expect(cards[0]).toBe(ids[1]);
    expect(cards.at(-1)).toBe(ids[0]);
    expect(result.body.options!.at(-1)).toEqual({ label: "先不用" });
    expect(result.body.reply).toContain("是哪一家的？");
    expect(result.body.draftAsk).toEqual({ draftId: draft.draftId, preview: expect.any(String) });
    expect(result.body.points ?? []).toEqual([]);
  });

  /** 第二次呼叫：看不到未歸會議的模型。 */
  const clean = (extra: Record<string, unknown>) => () => [done(extra)];
  const RECORD = { action: "recording.start", fields: {} };

  it("接話後叫他做別的事（模型判斷沒在回答）：就算放了歸屬動作也不歸，別的事照做", async () => {
    const who = await account();
    const brandId = await addBrand(who, "山嵐茶飲");
    const draft = await unassigned(who);
    const model = scriptedModel(
      (seen) => [
        done({
          meetingAnswered: false,
          reply: PROMISE,
          actions: [RECORD, ...assignTo(seen, { brandCode: askingOf(seen).brandCode })],
          points: [{ text: PROMISE, from: [promiseCode(askingOf(seen).entries)] }],
        }),
      ],
      clean({ actions: [RECORD] }),
    );

    const result = await ask(model.app, who, "好，那幫我開始錄音", { before: ASKED_BRAND("山嵐茶飲"), asks: WAITING(draft.draftId, brandId) });

    expect(result.body.actions?.map((action) => action.action)).toEqual(["recording.start"]);
    expect(result.body.points ?? []).toEqual([]);
    expect(result.body.reply ?? "").not.toContain("寄三款樣品");
    expect(model.requests[1]!.body).not.toContain(PROMISE);
  });

  it("按了清單上的某一家：以他按的為準", async () => {
    const who = await account();
    await addBrand(who, "山嵐茶飲");
    const chosen = await addBrand(who, "晨光烘焙");
    const draft = await unassigned(who);
    // 模型指錯家。
    const model = assigning((seen) => ({ brandCode: brandCodeOf(seen, "山嵐茶飲") }));

    const result = await ask(model.app, who, "晨光烘焙", {
      before: ASKED_WHICH,
      asks: WAITING(draft.draftId),
      picked: { kind: "CHAT_CARD_KIND_BRAND", id: chosen },
    });

    expect(result.body.actions?.[0]?.draftAssignBrand?.brandId).toBe(chosen);
  });

  it("講一家還沒建過的客戶：先照現有規則新建，再把那一場歸過去", async () => {
    const who = await account();
    await addBrand(who, "山嵐茶飲");
    const draft = await unassigned(who);
    const model = assigning(() => ({ brandCode: "", newBrandName: "晨光烘焙" }));

    const result = await ask(model.app, who, "不是，是晨光烘焙", { before: ASKED_BRAND("山嵐茶飲"), asks: WAITING(draft.draftId) });

    expect(result.body.actions).toEqual([
      { action: "brand.create", brandCreate: { displayName: "晨光烘焙" } },
      { action: "draft.assignBrand", draftAssignBrand: { draftId: draft.draftId, baseRevision: draft.revision, brandActionIndex: 0 } },
    ]);
    expect(result.body.points?.map((point) => point.text)).toEqual([PROMISE]);
    expect(result.body.reply).toBe("「晨光烘焙」的紀錄整理如下，點出處看原本那一筆。");
  });

  it("模型給的新客戶名字他沒打過：不建、不歸、不拿內容回答", async () => {
    const who = await account();
    await addBrand(who, "山嵐茶飲");
    const draft = await unassigned(who);
    const model = scriptedModel(
      (seen) => [done({ meetingAnswered: true, actions: assignTo(seen, { brandCode: "", newBrandName: "晨光烘焙" }), reply: PROMISE })],
      clean({ reply: "好的。" }),
    );

    const result = await ask(model.app, who, "不是他們", { before: ASKED_BRAND("山嵐茶飲"), asks: WAITING(draft.draftId) });

    expect(result.body.actions ?? []).toEqual([]);
    expect(result.body.points ?? []).toEqual([]);
  });

  const SKIPPED = (draftId: string) => ({ draft_id: draftId, brand_id: "", skipped: true });

  it("說先不用：不歸，也不拿那一場的內容回答", async () => {
    const who = await account();
    const brandId = await addBrand(who, "山嵐茶飲");
    const draft = await unassigned(who);
    const model = scriptedModel((seen) => [
      done({
        meeting: { code: askingOf(seen).code, decision: "skip" },
        points: [{ text: PROMISE, from: [promiseCode(askingOf(seen).entries)] }],
      }),
    ]);

    const skipped = await ask(model.app, who, "先不用", { before: ASKED_BRAND("山嵐茶飲"), asks: WAITING(draft.draftId, brandId) });

    expect(skipped.body.reply).toBe("好，那一場先不歸。");
    expect(skipped.body.skippedDraftId).toBe(draft.draftId);
    expect(skipped.body.actions ?? []).toEqual([]);
    expect(skipped.body.points ?? []).toEqual([]);
  });

  it("說過先不用、他自己又問到那一場：不回查不到，直接問是哪一家並列品牌，不猜、不拿內容回答", async () => {
    const who = await account();
    const brandId = await addBrand(who, "山嵐茶飲");
    const draft = await unassigned(who);
    // 模型照樣猜了一家、還放了重點。
    const model = scriptedModel(lookUp, (seen) => [
      done({
        meeting: { code: meetingsSeen(seen)[0]!.code, decision: "ask", brandCode: brandCodeOf(seen, "山嵐茶飲") },
        points: [{ text: PROMISE, from: [meetingsSeen(seen)[0]!.entries[0]!.code] }],
      }),
    ]);

    const again = await ask(model.app, who, "上次會議答應了什麼", { asks: [SKIPPED(draft.draftId)] });

    expect(again.body.reply).toContain("是哪一家的？");
    expect(again.body.reply).not.toContain("可能是");
    expect(again.body.options).toEqual([{ card: { kind: "CHAT_CARD_KIND_BRAND", id: brandId } }, { label: "先不用" }]);
    expect(again.body.draftAsk).toEqual({ draftId: draft.draftId, preview: expect.any(String) });
    expect(again.body.points ?? []).toEqual([]);
    expect(again.body.actions ?? []).toEqual([]);
    // 模型知道這一場他說過先不用，才不會主動提。
    expect((model.seen.at(-1)!.results.at(-1) as { meetings: { deferred?: boolean }[] }).meetings[0]!.deferred).toBe(true);
  });

  it("說過先不用、又問到、這次講了哪一家：照樣歸好並回答", async () => {
    const who = await account();
    const brandId = await addBrand(who, "山嵐茶飲");
    const draft = await unassigned(who);
    const model = assigning((seen) => ({ brandCode: brandCodeOf(seen, "山嵐茶飲") }));

    // 手機把同一場的「先不用」和「剛問的那一題」併成一筆帶回來。
    const result = await ask(model.app, who, "是山嵐茶飲", { before: ASKED_WHICH, asks: [{ ...SKIPPED(draft.draftId), waiting: true }] });

    expect(result.body.actions?.[0]?.draftAssignBrand).toEqual({ draftId: draft.draftId, baseRevision: draft.revision, brandId });
    expect(result.body.points?.map((point) => point.text)).toEqual([PROMISE]);
  });

  it("同一場問過那一家、他換話題沒回：再問到時改讓他挑，不重問同一句", async () => {
    const who = await account();
    const brandId = await addBrand(who, "山嵐茶飲");
    const draft = await unassigned(who);
    const model = askingAbout("山嵐茶飲");

    const result = await ask(model.app, who, "所以上次會議答應了什麼", { asks: [{ draft_id: draft.draftId, brand_id: brandId }] });

    expect(result.body.reply).not.toContain("可能是");
    expect(result.body.options).toContainEqual({ card: { kind: "CHAT_CARD_KIND_BRAND", id: brandId } });
    expect(result.body.draftAsk).toEqual({ draftId: draft.draftId, preview: expect.any(String) });
  });

  it("換話題：模型沒帶 meeting 就照那一句做，不歸", async () => {
    const who = await account();
    const brandId = await addBrand(who, "山嵐茶飲");
    const draft = await unassigned(who);
    // 看過那一場的模型順口把它講出來：整份不用。
    const model = scriptedModel(() => [done({ reply: `目前沒有待辦，另外你${PROMISE}。`, replyKind: "fact" })], clean({ reply: "目前沒有待辦。", replyKind: "chat" }));

    const result = await ask(model.app, who, "對了，我還有哪些待辦", { before: ASKED_BRAND("山嵐茶飲"), asks: WAITING(draft.draftId, brandId) });

    expect(result.body.reply).toBe("目前沒有待辦。");
    expect(result.body.actions ?? []).toEqual([]);
    expect(result.body.draftAsk).toBeUndefined();
  });

  it("沒確認就拿那一場的內容答某一家：整份不用，回話出自看不到它的那一次", async () => {
    const who = await account();
    await addBrand(who, "山嵐茶飲");
    await unassigned(who);
    const model = scriptedModel(
      () => [callTool("search_brands"), ...lookUp()],
      (seen) => [done({ reply: `山嵐茶飲上次會議${meetingsSeen(seen)[0]!.entries.find((e) => e.text.includes(PROMISE))!.text}` })],
      (seen) => [callTool("read_history", { brandCode: brandCodeOf(seen, "山嵐茶飲") })],
      clean({}),
    );

    const result = await ask(model.app, who, "山嵐茶飲上次會議答應了什麼");

    expect(result.status).toBe(200);
    expect(result.body.reply).toBe("「山嵐茶飲」還沒有紀錄。");
    expect(model.seen[2]!.tools).not.toContain("search_unassigned_meetings");
    expect(model.requests[2]!.body).not.toContain(PROMISE);
  });

  it("「先不用」後面接著別的事：別的事照做，回話不出自看過那一場的那一次", async () => {
    const who = await account();
    const brandId = await addBrand(who, "山嵐茶飲");
    const draft = await unassigned(who);
    const model = scriptedModel(
      (seen) => [done({ meeting: { code: askingOf(seen).code, decision: "skip" }, actions: [RECORD], reply: PROMISE })],
      clean({ actions: [RECORD] }),
    );

    const result = await ask(model.app, who, "先不用，幫我開始錄音", { before: ASKED_BRAND("山嵐茶飲"), asks: WAITING(draft.draftId, brandId) });

    expect(result.body.actions?.map((action) => action.action)).toEqual(["recording.start"]);
    expect(result.body.skippedDraftId).toBe(draft.draftId);
    expect(result.body.reply ?? "").not.toContain("寄三款樣品");
  });

  it("選了晨光之後，山嵐的承諾不能混進這一場的答案", async () => {
    const who = await account();
    const tea = await addBrand(who, "山嵐茶飲");
    const bread = await addBrand(who, "晨光烘焙");
    const old = await unassigned(who, "月底前要給展場報價");
    const moved = await call(setup, "POST", `/v1/drafts/${old.draftId}/brand-assignments`, {
      token: who.token,
      json: {
        mutation: { workspace_id: who.workspace, client_mutation_id: `cm_meetings_old_${next()}`, entity_id: old.draftId, base_revision: old.revision },
        target: "BRAND_ASSIGNMENT_TARGET_EXISTING_BRAND",
        brand_id: tea,
      },
    });
    expect(moved.status).toBe(200);
    const draft = await unassigned(who);
    const model = scriptedModel(
      (seen) => [callTool("read_history", { brandCode: brandCodeOf(seen, "山嵐茶飲") })],
      (seen) => {
        const history = seen.results.at(-1) as { entries: Meeting["entries"] };
        const other = history.entries.find((entry) => entry.text.includes("展場報價"))!;
        return [
          done({
            meetingAnswered: true,
            actions: assignTo(seen, { brandCode: brandCodeOf(seen, "山嵐茶飲") }),
            points: [
              { text: PROMISE, from: [promiseCode(askingOf(seen).entries)] },
              { text: "月底前要給展場報價", from: [other.code] },
            ],
          }),
        ];
      },
    );

    const result = await ask(model.app, who, "晨光烘焙", {
      before: ASKED_WHICH,
      asks: WAITING(draft.draftId),
      picked: { kind: "CHAT_CARD_KIND_BRAND", id: bread },
    });

    expect(result.body.actions?.[0]?.draftAssignBrand?.brandId).toBe(bread);
    expect(result.body.points?.map((point) => point.text)).toEqual([PROMISE]);
    expect(result.body.reply).toBe("「晨光烘焙」的紀錄整理如下，點出處看原本那一筆。");
  });

  it("另一場問過的品牌，這一場照樣可以排第一", async () => {
    const who = await account();
    const tea = await addBrand(who, "山嵐茶飲");
    const bread = await addBrand(who, "晨光烘焙");
    await addBrand(who, "青田家居");
    const older = await unassigned(who, "月底看展場");
    const draft = await unassigned(who);
    const model = scriptedModel((seen) => [
      done({ meeting: { code: askingOf(seen).code, decision: "ask", brandCode: "" }, options: [brandCodeOf(seen, "晨光烘焙")] }),
    ]);

    const result = await ask(model.app, who, "否", {
      before: ASKED_BRAND("山嵐茶飲"),
      asks: [{ draft_id: older.draftId, brand_id: bread }, ...WAITING(draft.draftId, tea)],
    });

    expect(result.body.options?.[0]?.card?.id).toBe(bread);
  });

  it("說過先不用的那一場被五場新會議擠下去，他再問照樣問得到", async () => {
    const who = await account();
    await addBrand(who, "山嵐茶飲");
    const old = await unassigned(who, "紅茶樣品下週寄出");
    for (let i = 0; i < 5; i++) await unassigned(who, `展場勘查第${i}場`);
    const model = scriptedModel(
      lookUp,
      (seen) => {
        const match = meetingsSeen(seen).find((meeting) => meeting.entries.some((entry) => entry.text.includes("紅茶")));
        return [done(match ? { meeting: { code: match.code, decision: "ask", brandCode: "" } } : { reply: "查不到。" })];
      },
      clean({ reply: "查不到。" }),
    );

    const result = await ask(model.app, who, "紅茶樣品那場答應了什麼", { asks: [SKIPPED(old.draftId)] });

    expect(result.body.draftAsk?.draftId).toBe(old.draftId);
  });

  const SITE = "https://www.qinghe.example/";
  const READING = "晴禾食品做常溫禮盒。";
  /** 同一套假模型，外加一個假網站和讀網頁模型。 */
  const withWeb = (model: ReturnType<typeof scriptedModel>) => {
    const site = fakeSite({ [SITE]: html(`<p>${READING}</p>`, "晴禾食品") });
    const reader = scriptedReader(() => ({ reply: READING, items: [], status: "ok" }));
    return { app: makeApp({ providers: { ...createFakeProviders(), llm: model.llm, web: { pages: site.reader, reader: reader.reader } } }), reader };
  };
  const wantsWeb = (extra: Record<string, unknown> = {}) => done({ web: { url: SITE, use: "answer" }, ...extra });

  it("等回答時貼網址要它讀：網頁只讀一次，回話不出自看過那一場的那一次", async () => {
    const who = await account();
    const brandId = await addBrand(who, "山嵐茶飲");
    const draft = await unassigned(who);
    const model = scriptedModel(
      () => [wantsWeb({ reply: PROMISE })],
      () => [wantsWeb()],
    );
    const web = withWeb(model);

    const result = await ask(web.app, who, `幫我看這頁 ${SITE}`, { before: ASKED_BRAND("山嵐茶飲"), asks: WAITING(draft.draftId, brandId) });

    expect(result.status).toBe(200);
    expect(result.body.reply).toContain(READING);
    expect(result.body.reply).not.toContain("寄三款樣品");
    expect(web.reader.seen).toHaveLength(1);
    expect(model.requests[1]!.body).not.toContain(PROMISE);
  });

  it("「是，順便看這頁」：先歸好回答那一場，網頁那件明講要再說一次", async () => {
    const who = await account();
    const brandId = await addBrand(who, "山嵐茶飲");
    const draft = await unassigned(who);
    const model = scriptedModel((seen) => [
      wantsWeb({
        meetingAnswered: true,
        actions: assignTo(seen, { brandCode: askingOf(seen).brandCode }),
        points: [{ text: PROMISE, from: [promiseCode(askingOf(seen).entries)] }],
      }),
    ]);
    const web = withWeb(model);

    const result = await ask(web.app, who, `是，順便看這頁 ${SITE}`, { before: ASKED_BRAND("山嵐茶飲"), asks: WAITING(draft.draftId, brandId) });

    expect(result.body.actions?.map((action) => action.action)).toEqual(["draft.assignBrand"]);
    expect(result.body.points?.map((point) => point.text)).toEqual([PROMISE]);
    expect(result.body.reply).toContain("網頁那件等一下再跟我說一次。");
    expect(web.reader.seen).toHaveLength(0);
  });

  it("兩份未歸草稿：只歸上一句問的那一場，出處也只收那一場的", async () => {
    const who = await account();
    const brandId = await addBrand(who, "山嵐茶飲");
    const older = await unassigned(who);
    const newer = await unassigned(who, "這次約好月底再看展場");
    const model = scriptedModel(lookUp, (seen) => [
      done({
        meetingAnswered: true,
        actions: assignTo(seen, { brandCode: askingOf(seen).brandCode }),
        points: [
          { text: PROMISE, from: [promiseCode(askingOf(seen).entries)] },
          { text: "約好月底再看展場", from: [meetingsSeen(seen).find((meeting) => meeting.code !== askingOf(seen).code)!.entries[0]!.code] },
        ],
      }),
    ]);

    const result = await ask(model.app, who, "是", { before: ASKED_BRAND("山嵐茶飲"), asks: WAITING(older.draftId, brandId) });

    expect(result.body.actions?.map((action) => action.draftAssignBrand?.draftId)).toEqual([older.draftId]);
    expect(result.body.points?.map((point) => point.text)).toEqual([PROMISE]);
    expect(newer.draftId).not.toBe(older.draftId);
  });

  it("別的帳號的草稿編號：看不到、歸不了", async () => {
    const other = await account();
    const theirs = await unassigned(other);
    const who = await account();
    const brandId = await addBrand(who, "山嵐茶飲");
    const model = scriptedModel(() => [done({ actions: [{ action: "draft.assignBrand", fields: { meeting: "m1", brandCode: "b1" } }], reply: "紀錄裡沒有。" })]);

    const result = await ask(model.app, who, "是", { asks: WAITING(theirs.draftId, brandId) });

    expect(model.requests[0]!.body).not.toContain(PROMISE);
    expect(result.body.actions ?? []).toEqual([]);
  });

  it("沒有還沒歸的會議：不多給工具，也不提", async () => {
    const who = await account();
    await addBrand(who, "山嵐茶飲");
    const model = scriptedModel(() => [done({ reply: "還沒有紀錄。" })]);

    await ask(model.app, who, "上次會議答應了什麼");

    expect(model.seen[0]!.tools).not.toContain("search_unassigned_meetings");
    expect(model.requests[0]!.body).not.toContain("unassignedMeetings");
  });

  it("問句帶回去、換話題：那一輪和下一輪的模型都讀不到那一場的摘要", async () => {
    const who = await account();
    const tea = await addBrand(who, vector.brand);
    const draft = await unassigned(who);
    const [first, second, third] = vector.says;
    const asked = await ask(askingAbout(vector.brand).app, who, first!);
    // 手機拿到的就是向量裡那一份（Android 拿同一份驗它送出的歷史）。
    expect({ reply: asked.body.reply, preview: asked.body.draftAsk?.preview }).toEqual(vector.first);

    const model = scriptedModel(
      () => [done({ meetingAnswered: false, reply: "改查品牌。" })],
      (seen) => [callTool("read_history", { brandCode: brandCodeOf(seen, vector.brand) })],
      () => [done()],
    );
    const switched = await ask(model.app, who, second!, { before: vector.sent.second.slice(0, -1), asks: WAITING(draft.draftId, tea) });
    expect(switched.body.reply).toBe(vector.second.reply);
    // 第一版看得到正在等回答的那一場（雲端自己重讀），重答的那一版完全讀不到。
    expect(model.requests.slice(1).map((request) => request.body).join()).not.toContain("寄三款樣品");

    const later = scriptedModel(
      () => [callTool("search_brands")],
      (seen) => [done({ reply: seen.raw.includes("寄三款樣品") ? PROMISE : "照紀錄看還沒有下一步。", replyKind: "fact" })],
    );
    const after = await ask(later.app, who, third!, {
      before: vector.sent.third.slice(0, -1),
      asks: [{ draft_id: draft.draftId, brand_id: tea }],
    });
    expect(after.body.reply).toBe("照紀錄看還沒有下一步。");
    expect(later.requests.map((request) => request.body).join()).not.toContain("寄三款樣品");
  });

  it("複審：帶回真實問句後換話題，不能把摘要當成山嵐的承諾", async () => {
    const who = await account();
    const tea = await addBrand(who, "山嵐茶飲");
    const draft = await unassigned(who);
    const first = await ask(askingAbout("山嵐茶飲").app, who, QUESTION.text);
    expect(first.body.draftAsk?.brandId).toBe(tea);
    const model = scriptedModel(
      () => [done({ meetingAnswered: false, reply: "改查品牌。" })],
      () => [callTool("search_brands")],
      (seen) => [done({ reply: seen.raw.includes(PROMISE) ? "山嵐茶飲上次會議" + PROMISE : "還沒有紀錄。" })],
    );
    const result = await ask(model.app, who, "那山嵐自己有什麼承諾紀錄？", {
      before: [QUESTION, { role: "CHAT_ROLE_MISSY", text: first.body.reply! }],
      asks: WAITING(draft.draftId, tea),
    });
    expect(result.status).toBe(200);
    expect(result.body.reply).not.toContain("寄三款樣品");
  });

  it("複審：按是帶回實際 picks，模型誤指另一家仍歸到被問的品牌", async () => {
    const who = await account();
    const tea = await addBrand(who, "山嵐茶飲");
    await addBrand(who, "晨光烘焙");
    const draft = await unassigned(who);
    const first = await ask(askingAbout("山嵐茶飲").app, who, QUESTION.text);
    const model = assigning((seen) => ({ brandCode: brandCodeOf(seen, "晨光烘焙") }));
    const result = await ask(model.app, who, "是", {
      before: [QUESTION, { role: "CHAT_ROLE_MISSY", text: first.body.reply! }],
      asks: WAITING(draft.draftId, tea),
      picked: first.body.options![0]!.picks!,
    });
    expect(result.body.actions?.[0]?.draftAssignBrand?.brandId).toBe(tea);
    expect(result.body.points?.map((point) => point.text)).toEqual([PROMISE]);
  });

  /** 選了晨光，另一重點同時引到別處的一筆和那一場的一筆。 */
  const mixed = (other: (seen: Seen) => string) => (seen: Seen) => [
    done({
      meetingAnswered: true,
      actions: assignTo(seen, { brandCode: brandCodeOf(seen, "晨光烘焙") }),
      points: [
        { text: PROMISE, from: [promiseCode(askingOf(seen).entries)] },
        { text: "月底前要給展場報價", from: [other(seen), promiseCode(askingOf(seen).entries)] },
      ],
    }),
  ];

  it("複審：同一個重點同時引用兩家不能混入山嵐承諾", async () => {
    const who = await account();
    const tea = await addBrand(who, "山嵐茶飲");
    const bread = await addBrand(who, "晨光烘焙");
    const old = await unassigned(who, "月底前要給展場報價");
    const moved = await call(setup, "POST", `/v1/drafts/${old.draftId}/brand-assignments`, {
      token: who.token,
      json: {
        mutation: { workspace_id: who.workspace, client_mutation_id: `cm_meetings_old_${next()}`, entity_id: old.draftId, base_revision: old.revision },
        target: "BRAND_ASSIGNMENT_TARGET_EXISTING_BRAND",
        brand_id: tea,
      },
    });
    expect(moved.status).toBe(200);
    const draft = await unassigned(who);
    const model = scriptedModel(
      (seen) => [callTool("read_history", { brandCode: brandCodeOf(seen, "山嵐茶飲") })],
      (seen) => {
        const history = seen.results.at(-1) as { entries: Meeting["entries"] };
        return mixed(() => history.entries.find((entry) => entry.text.includes("展場報價"))!.code)(seen);
      },
    );

    const result = await ask(model.app, who, "晨光烘焙", {
      before: ASKED_WHICH,
      asks: WAITING(draft.draftId),
      picked: { kind: "CHAT_CARD_KIND_BRAND", id: bread },
    });

    expect(result.body.actions?.[0]?.draftAssignBrand?.brandId).toBe(bread);
    expect(result.body.points?.map((point) => point.text)).toEqual([PROMISE]);
    expect(result.body.reply).toBe("「晨光烘焙」的紀錄整理如下，點出處看原本那一筆。");
  });

  it("一個重點混到另一場還沒歸的會議：整個不要", async () => {
    const who = await account();
    await addBrand(who, "晨光烘焙");
    await unassigned(who, "月底前要給展場報價");
    const draft = await unassigned(who);
    const model = scriptedModel(
      () => lookUp(),
      (seen) => {
        const meetings = meetingsSeen(seen);
        const asking = askingOf(seen);
        const elsewhere = meetings.find((meeting) => meeting.code !== asking.code)!.entries[0]!.code;
        return mixed(() => elsewhere)(seen);
      },
    );

    const result = await ask(model.app, who, "晨光烘焙", { before: ASKED_WHICH, asks: WAITING(draft.draftId) });

    expect(result.body.points?.map((point) => point.text)).toEqual([PROMISE]);
  });

  it("複審：確認後若模型只用文字回答，照實說歸好了、這次沒整理出答案", async () => {
    const who = await account();
    const tea = await addBrand(who, "山嵐茶飲");
    const draft = await unassigned(who);
    const model = scriptedModel((seen) => [
      done({ meetingAnswered: true, actions: assignTo(seen, { brandCode: askingOf(seen).brandCode }), reply: "模型沒附出處的說法" }),
    ]);
    const result = await ask(model.app, who, "對啊就是他們", { before: ASKED_BRAND("山嵐茶飲"), asks: WAITING(draft.draftId, tea) });
    expect(result.body.actions?.[0]?.draftAssignBrand?.brandId).toBe(tea);
    expect(result.body.reply).toBe("那一場歸好了，不過這次沒整理出答案，再問我一次。");
    expect(result.body.points ?? []).toEqual([]);
  });

  it("舊版 App（沒帶 accepts_draft_brand）：看不到未歸的會議", async () => {
    const who = await account();
    await addBrand(who, "山嵐茶飲");
    await unassigned(who);
    const model = scriptedModel(() => [done({ reply: "還沒有紀錄。" })]);

    await ask(model.app, who, "上次會議答應了什麼", { oldApp: true });

    expect(model.seen[0]!.tools).not.toContain("search_unassigned_meetings");
    expect(model.requests[0]!.body).not.toContain(PROMISE);
    expect(model.requests[0]!.body).not.toContain("unassignedMeetings");
    expect(model.requests[0]!.body).not.toContain("還沒歸品牌");
  });
});

describe("歸進去之後復原", () => {
  const assign = (who: Account, draftId: string, baseRevision: string, brandId: string, mutationId: string) =>
    call<{ receipt: { status: string; revision: string } }>(setup, "POST", `/v1/drafts/${draftId}/brand-assignments`, {
      token: who.token,
      json: {
        mutation: { workspace_id: who.workspace, client_mutation_id: mutationId, entity_id: draftId, base_revision: baseRevision },
        target: "BRAND_ASSIGNMENT_TARGET_EXISTING_BRAND",
        brand_id: brandId,
      },
    });

  it("指回原本的佔位品牌就回到未歸：品牌清單不多出「未命名品牌」，之後可以再歸", async () => {
    const who = await account();
    const brandId = await addBrand(who, "山嵐茶飲");
    const draft = await unassigned(who);
    const before = await draftNow(who, draft.draftId);
    const assigned = await assign(who, draft.draftId, before.revision, brandId, `cm_meetings_go_${next()}`);
    expect(assigned.body.receipt.status).toBe("RECEIPT_STATUS_APPLIED");

    const undone = await assign(who, draft.draftId, assigned.body.receipt.revision, before.brandId!, `cm_meetings_undo_${next()}`);

    expect(undone.body.receipt.status).toBe("RECEIPT_STATUS_APPLIED");
    expect((await draftNow(who, draft.draftId)).brandAssignmentStatus).toBe("DRAFT_ASSIGNMENT_STATUS_UNASSIGNED");
    const listed = await call<{ brands: BrandJson[] }>(setup, "GET", "/v1/brands", { token: who.token });
    expect(listed.body.brands.map((brand) => brand.brandId)).toEqual([brandId]);
  });
});

describe("附了檔案又有未歸的會議（票 #527）", () => {
  it("那一句只談檔案：不讓模型看未歸的會議，沒確認的內容混不進答案", async () => {
    const who = await account();
    await unassigned(who);
    const model = scriptedModel(() => [done({ file: { use: "answer" } })]);
    const muse = scriptedFileReader({}, () => ({ status: "ok", reply: "保固 3 年。" }));
    const app = makeApp({ providers: { ...createFakeProviders(), llm: model.llm, files: muse.reader } });

    const { body } = await ask(app, who, "保固幾年？", { file: { name: "型錄.png", pages: [testPage("482913")] } });

    expect(model.seen[0]!.tools).not.toContain("search_unassigned_meetings");
    expect(body.reply).toBe("保固 3 年。");
  });
});
