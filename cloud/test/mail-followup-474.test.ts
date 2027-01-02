import { env, runInDurableObject } from "cloudflare:test";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

import { materializeMailJudgement, type RawMailJudgement } from "../src/mailJudgement";
import { migrate, SCHEMA_VERSION, type SqlExecutor } from "../src/migrations";
import { collectCandidates } from "../src/morningBrief";
import { mailSetup, type FakeMail } from "./mail-support";
import { at, stubModel } from "./morning-brief-support";
import { call, makeApp, storageContains, tokenFor, uniqueWorkspace } from "./support";

/** 票 #474：客戶回信後輪到誰跟進、為什麼是今天、可做什麼；沒有新信到約定日也要重看。 */

beforeEach(() => {
  vi.useFakeTimers({ toFake: ["Date"] });
  vi.setSystemTime(at("2030-03-07T22:00:00"));
});

afterEach(() => {
  vi.restoreAllMocks();
  vi.useRealTimers();
  vi.unstubAllGlobals();
});

type Context = Awaited<ReturnType<typeof mailSetup>>;

interface BriefItem {
  itemId: string;
  dealId: string;
  brandName: string;
  reason: string;
  nextStep: string;
  todo?: { todoId: string; text: string };
}

interface BriefJson {
  day: string;
  items?: BriefItem[];
  pendingMails?: unknown[];
}

interface WaitingJson {
  mails?: { mailId: string }[];
}

const rows = async <T>(context: Context, sql: string, ...args: (string | number)[]) =>
  runInDurableObject(context.stub, (_instance, state) =>
    (state.storage.sql as unknown as SqlExecutor).exec(sql, ...args).toArray() as T[],
  );

const brief = async (context: Context) => {
  const result = await call<BriefJson>(context.app, "GET", "/v1/brief", { token: context.token });
  if (result.status !== 200) throw new Error(`讀早報失敗 ${result.status}`);
  return result.body;
};

const waiting = async (context: Context) =>
  (await call<WaitingJson>(context.app, "GET", "/v1/mails/waiting", { token: context.token })).body.mails ?? [];

/** 一家品牌、一個商機、一位已核實回過信的聯絡人；Gmail 連好但還沒讀信。 */
async function customer() {
  const context = await mailSetup();
  const deal = await context.deal("山霧美業", "會員系統");
  await context.contact([deal.brandId], "Amy", "amy@mist.example");
  await context.qualify("amy@mist.example");
  return { context, ...deal };
}

async function promisedQuote() {
  const made = await customer();
  await scheduleBrief(made.context);
  routeBrief(made.context.gmail.fetch, () => []);
  vi.setSystemTime(at("2030-03-10T20:00:00"));
  await made.context.connect();
  made.context.gmail.mails = [reply("sun_ask", "請你明天補報價，謝謝。", "2030-03-10T19:30:00")];
  made.context.gmail.judge = () => ({
    isCustomer: true,
    brandId: null,
    waitingForReply: false,
    summary: "請明天補報價",
    followUp: followUp("act", "2030-03-11", "補報價", "客戶請你明天補報價"),
  });
  await made.context.read();
  return made;
}

const reply = (id: string, body: string, time: string, threadId = "th_1"): FakeMail => ({
  id,
  threadId,
  at: time,
  from: "Amy <amy@mist.example>",
  subject: "Re: 方案",
  text: body,
});

const sentTo = (id: string, time: string, threadId = "th_1"): FakeMail => ({
  id,
  threadId,
  at: time,
  from: "tom@qinghe.example",
  labels: ["SENT"],
  headers: { To: "amy@mist.example" },
});

const followUp = (decision: "wait" | "act" | "clear" | "keep" | "uncertain" | "none", dueDate: string, nextStep: string, basis: string, sources?: readonly { readonly kind: string; readonly id: string; readonly revision: number }[]) => ({
  decision,
  dueDate,
  nextStep,
  basis,
  ...(sources === undefined ? {} : { sources }),
});


/** 早報與讀信共用一個 fetch：Google／讀信判斷走假 Gmail，其他模型呼叫（今天先追）走假模型。 */
function routeBrief(gmailFetch: typeof fetch, reply: () => readonly { dealId: string; reason: string; nextStep: string }[]) {
  const model = stubModel(reply);
  const briefFetch = globalThis.fetch;
  vi.stubGlobal("fetch", (input: RequestInfo | URL, init?: RequestInit) => {
    if (/googleapis\.com/.test(String(input))) return gmailFetch(input, init);
    const body = String(init?.body ?? "");
    if (body.includes("isCustomer") || body.includes("跟進狀態判斷器")) return gmailFetch(input, init);
    return briefFetch(input, init);
  });
  return model;
}

/** 週五早上先排好每天的早報（不先連 Gmail）。 */
async function scheduleBrief(context: Context) {
  vi.setSystemTime(at("2030-03-07T22:00:00"));
  await brief(context);
}

/** 早上 06:31 讓既有鬧鐘跑一次：先讀信再整理今天先追。 */
async function morningAlarm(context: Context, day: string) {
  vi.setSystemTime(at(`${day}T06:31:00`));
  await context.read();
  vi.setSystemTime(at(`${day}T08:00:00`));
}

async function latestNoteSource(context: Context, dealId: string) {
  const snap = await call<{ notes?: { noteId: string; revision: string | number }[] }>(context.app, "GET", `/v1/deals/${dealId}`, { token: context.token });
  const row = snap.body.notes?.[0];
  if (row === undefined) throw new Error("找不到剛寫下的紀錄");
  return { kind: "note" as const, id: row.noteId, revision: Number(row.revision) };
}

async function todoRevision(context: Context, todoId: string): Promise<number> {
  const found = await rows<{ revision: number }>(context, "SELECT revision FROM todo WHERE todo_id = ?", todoId);
  if (found[0] === undefined) throw new Error("找不到待辦");
  return Number(found[0].revision);
}

async function createTodo(context: Context, dealId: string, text: string, dueDate: string): Promise<string> {
  const result = await call<{ todo: { todoId: string } }>(context.app, "POST", `/v1/deals/${dealId}/todos`, {
    token: context.token,
    json: { mutation: context.mutation(dealId), text, due_date: dueDate },
  });
  if (result.status !== 200) throw new Error(`建待辦失敗 ${result.status}`);
  return result.body.todo.todoId;
}

describe("#474 週五說下週一再聊：週五先等，週一沒新信仍提醒", () => {
  it("週五、週六、週日不催；週一仍未約，模型沒挑也會因為今天到期進今天先追", async () => {
    const { context, dealId } = await customer();
    await scheduleBrief(context);
    const model = routeBrief(context.gmail.fetch, () => []);

    vi.setSystemTime(at("2030-03-08T10:00:00"));
    await context.connect();
    context.gmail.mails = [reply("fri_promise", "我們先內部討論，下週一再聊。", "2030-03-08T09:30:00")];
    context.gmail.judge = () => ({
      isCustomer: true,
      brandId: null,
      waitingForReply: false,
      summary: "先內部討論，下週一再聊",
      followUp: followUp("wait", "2030-03-11", "確認是否已約好時間", "對方說先內部討論，下週一再聊"),
    });
    await context.read();

    expect(await rows(context, "SELECT brand_id, due_date, action, next_step FROM mail_followup WHERE action != 'clear'")).toEqual([
      { brand_id: expect.any(String), due_date: "2030-03-11", action: "wait", next_step: "確認是否已約好時間" },
    ]);
    // 週五 10:00 讀到信、整理當天早報：還沒到約定日，不進候選。
    vi.setSystemTime(at("2030-03-08T10:05:00"));
    expect((await brief(context)).items ?? []).toEqual([]);
    expect(model.prompts.some((prompt) => prompt.includes("今天先等"))).toBe(false);

    await morningAlarm(context, "2030-03-09");
    expect((await brief(context)).items ?? []).toEqual([]);
    await morningAlarm(context, "2030-03-10");
    expect((await brief(context)).items ?? []).toEqual([]);

    // 週一完全沒有新信，鬧鐘照常只跑既有時段，沒有再叫一次模型判斷信。
    const judgeBefore = context.gmail.judgeCalls.length;
    await morningAlarm(context, "2030-03-11");
    expect(context.gmail.judgeCalls.length).toBe(judgeBefore);
    const monday = await brief(context);
    expect(monday.day).toBe("2030-03-11");
    expect(monday.items).toHaveLength(1);
    expect(monday.items?.[0]).toMatchObject({ dealId, brandName: "山霧美業", nextStep: "確認是否已約好時間" });
    expect(monday.items?.[0]?.reason).toContain("今天");
    expect(monday.items?.[0]?.reason).toContain("下週一再聊");
    expect(await waiting(context)).toEqual([]);
  });

  it("同一份早報重讀、同一封信重播都不重複出現或重複判斷", async () => {
    const { context } = await customer();
    await scheduleBrief(context);
    routeBrief(context.gmail.fetch, () => []);
    vi.setSystemTime(at("2030-03-08T10:00:00"));
    await context.connect();
    context.gmail.mails = [reply("fri_replay", "下週一再聊。", "2030-03-08T09:30:00")];
    context.gmail.judge = () => ({
      isCustomer: true,
      brandId: null,
      waitingForReply: false,
      summary: "下週一再聊",
      followUp: followUp("wait", "2030-03-11", "確認時間", "下週一再聊"),
    });
    await context.read();
    const calls = context.gmail.judgeCalls.length;
    await context.read();
    await morningAlarm(context, "2030-03-11");
    const once = await brief(context);
    await brief(context);
    expect((await brief(context)).items).toHaveLength(1);
    expect(once.items).toHaveLength(1);
    expect(await rows(context, "SELECT brand_id FROM mail_followup WHERE action != 'clear'")).toHaveLength(1);
    expect(context.gmail.judgeCalls.length).toBe(calls);
  });
});

describe("#474 週日已約、取消或改期：週一不催，改期跟新時間", () => {
  async function fridayPromise() {
    const made = await customer();
    await scheduleBrief(made.context);
    routeBrief(made.context.gmail.fetch, () => []);
    vi.setSystemTime(at("2030-03-08T10:00:00"));
    await made.context.connect();
    made.context.gmail.mails = [reply("fri_base", "先內部討論，下週一再聊。", "2030-03-08T09:30:00")];
    made.context.gmail.judge = () => ({
      isCustomer: true,
      brandId: null,
      waitingForReply: false,
      summary: "下週一再聊",
      followUp: followUp("wait", "2030-03-11", "確認時間", "下週一再聊"),
    });
    await made.context.read();
    return made;
  }

  // 同一句只換模型輸出。clear、wait 故意給錯決定，用來辨認誰決定了提醒。
  it.each([
    ["keep", ["補報價"]],
    ["clear", []],
    ["act", ["今天向客戶補報價。"]],
  ] as const)("#584 紀錄「已補報價嗎？」固定回 %s", async (decision, expected) => {
    const { context, dealId } = await promisedQuote();
    const text = "已補報價嗎？";
    const added = await call(context.app, "POST", `/v1/deals/${dealId}/notes`, {
      token: context.token, json: { mutation: context.mutation(dealId), text, occurred_on: "2030-03-10" },
    });
    expect(added.status).toBe(200);
    const source = await latestNoteSource(context, dealId);
    context.gmail.followUpJudge = (prompt) => {
      if (decision !== "act") return followUp(decision, "", "", text, [source]);
      // 真模型 f05 輸出，來源換成本次虛構帳號的編號與版本。
      const current = /kind=followup｜id=([^｜]+)｜revision=(\d+)/.exec(prompt);
      if (!current) throw new Error("缺少週一約定");
      return followUp("act", "2030-03-11", "今天向客戶補報價。", "客戶3/10來信請你明天補報價，今天到期；紀錄僅詢問是否已補，未見完成證據。", [
        { kind: "followup", id: current[1]!, revision: Number(current[2]) },
        { kind: "mail", id: "sun_ask", revision: 0 }, source,
      ]);
    };
    await morningAlarm(context, "2030-03-11");
    expect(context.gmail.followUpCalls).toEqual([expect.stringContaining(text)]);
    const steps = (await brief(context)).items?.map((item) => item.nextStep) ?? [];
    expect(steps).toEqual(expected);
  });

  it.each(["uncertain", "keep", "wait"] as const)("#584 來信「週三可能，還沒確定」固定回 %s", async (decision) => {
    const { context } = await fridayPromise();
    const text = "週三可能，還沒確定";
    vi.setSystemTime(at("2030-03-10T12:01:00"));
    context.gmail.mails.push(reply("pending", text, "2030-03-10T11:50:00"));
    context.gmail.judge = () => ({
      isCustomer: true, brandId: null, waitingForReply: false, summary: text,
      followUp: decision !== "wait"
        ? followUp(decision, "", "", text)
        : followUp("wait", "2030-03-13", "週三確認時間", text),
    });
    await context.read();
    expect(context.gmail.judgeCalls.at(-1)).toContain(text);
    await morningAlarm(context, "2030-03-11");
    const monday = (await brief(context)).items?.map((item) => item.nextStep) ?? [];
    expect(monday).toEqual(decision === "wait" ? [] : ["確認時間"]);
    if (decision === "wait") {
      await morningAlarm(context, "2030-03-13");
      expect((await brief(context)).items?.map((item) => item.nextStep)).toEqual(["週三確認時間"]);
    }
  });

  it("四審：詢問是否完成並非交付證據", async () => {
    const { context, dealId } = await promisedQuote();
    const added = await call(context.app, "POST", `/v1/deals/${dealId}/notes`, {
      token: context.token,
      json: { mutation: context.mutation(dealId), text: "已補報價嗎？", occurred_on: "2030-03-10" },
    });
    expect(added.status).toBe(200);
    await morningAlarm(context, "2030-03-11");
    expect((await brief(context)).items?.[0]?.nextStep).toBe("補報價");
  });

  it("四審：明說尚未確定的改期不能覆蓋週一", async () => {
    const { context } = await fridayPromise();
    vi.setSystemTime(at("2030-03-10T12:01:00"));
    context.gmail.mails.push(reply("pending", "週一可能改到週三，還沒確定。", "2030-03-10T11:50:00"));
    context.gmail.judge = () => ({ isCustomer: true, brandId: null, waitingForReply: false,
      summary: "可能改到週三", followUp: followUp("uncertain", "", "", "週一可能改到週三，還沒確定") });
    await context.read();
    await morningAlarm(context, "2030-03-11");
    expect((await brief(context)).items?.[0]?.nextStep).toBe("確認時間");
  });

  it.each([
    ["已約好", "已跟同事約好，謝謝", followUp("clear", "", "", ""), null],
    ["取消", "這個合作先取消，不用再聯絡。", followUp("clear", "", "", ""), null],
  ])("週日%s：週一不催", async (_label, body, update, due) => {
    const { context } = await fridayPromise();
    vi.setSystemTime(at("2030-03-10T10:00:00"));
    context.gmail.mails.push(reply("sun_update", body, "2030-03-10T09:50:00"));
    context.gmail.judge = () => ({
      isCustomer: true,
      brandId: null,
      waitingForReply: false,
      summary: body.slice(0, 20),
      followUp: update,
    });
    await context.read();
    expect(await rows(context, "SELECT due_date FROM mail_followup WHERE action != 'clear'")).toEqual(due === null ? [] : [{ due_date: due }]);
    await morningAlarm(context, "2030-03-11");
    expect((await brief(context)).items ?? []).toEqual([]);
  });

  it("三審：週一改到週三，週一不催", async () => {
    const { context } = await fridayPromise();
    vi.setSystemTime(at("2030-03-10T12:01:00"));
    context.gmail.mails.push(reply("move", "原訂週一改到週三再聊。", "2030-03-10T11:50:00"));
    context.gmail.judge = () => ({ isCustomer: true, brandId: null, waitingForReply: false,
      summary: "改到週三", followUp: followUp("wait", "2030-03-13", "週三確認時間", "原訂週一改到週三再聊") });
    await context.read();
    await morningAlarm(context, "2030-03-11");
    expect((await brief(context)).items ?? []).toEqual([]);
    await morningAlarm(context, "2030-03-13");
    expect((await brief(context)).items?.[0]?.nextStep).toBe("週三確認時間");
  });

  it("三審：報價已交付，另一項未完成", async () => {
    const { context, dealId } = await promisedQuote();
    const added = await call(context.app, "POST", `/v1/deals/${dealId}/notes`, {
      token: context.token,
      json: { mutation: context.mutation(dealId), text: "已補報價，合約尚未完成", occurred_on: "2030-03-10" },
    });
    expect(added.status).toBe(200);
    const source = await latestNoteSource(context, dealId);
    context.gmail.followUpJudge = () => ({ decision: "clear", dueDate: "", nextStep: "", basis: "已補報價", sources: [source] });
    await morningAlarm(context, "2030-03-11");
    expect((await brief(context)).items ?? []).toEqual([]);
  });

  it("三審：無關待辦期限不能替 t06 指定週一", async () => {
    const { context, dealId } = await customer();
    await scheduleBrief(context);
    routeBrief(context.gmail.fetch, () => []);
    await createTodo(context, dealId, "寄發票", "2030-03-11");
    vi.setSystemTime(at("2030-03-08T10:00:00"));
    await context.connect();
    context.gmail.mails = [reply("t06_todo", "下週再看看。", "2030-03-08T09:30:00")];
    context.gmail.judge = () => ({ isCustomer: true, brandId: null, waitingForReply: false, summary: "下週再看看", followUp: followUp("keep", "", "", "下週再看看") });
    await context.read();
    expect(await rows(context, "SELECT brand_id FROM mail_followup WHERE action != 'clear'")).toEqual([]);
    await morningAlarm(context, "2030-03-11");
    expect((await brief(context)).items ?? []).toEqual([]);
  });

  it("只有同一件事的期限能佐證我的下一步，不能挪用其他紀錄的日期", async () => {
    const { context, dealId } = await customer();
    await scheduleBrief(context);
    routeBrief(context.gmail.fetch, () => []);
    const todoId = await createTodo(context, dealId, "補報價", "2030-03-11");
    const revision = await todoRevision(context, todoId);
    vi.setSystemTime(at("2030-03-08T10:00:00"));
    await context.connect();
    context.gmail.mails = [reply("thanks_todo", "謝謝", "2030-03-08T09:30:00")];
    context.gmail.judge = () => ({
      isCustomer: true, brandId: null, waitingForReply: false, summary: "謝謝",
      followUp: followUp("act", "2030-03-11", "補報價", "待辦期限是這天", [{ kind: "todo", id: todoId, revision }]),
    });
    await context.read();
    expect(await rows(context, "SELECT due_date, next_step FROM mail_followup WHERE action != 'clear'")).toEqual([
      { due_date: "2030-03-11", next_step: "補報價" },
    ]);
  });

  it("週日改到週三：週一不催，週三跟新時間提醒", async () => {
    const { context } = await fridayPromise();
    vi.setSystemTime(at("2030-03-10T10:00:00"));
    context.gmail.mails.push(reply("sun_move", "改到週三再聊。", "2030-03-10T09:50:00"));
    context.gmail.judge = () => ({
      isCustomer: true,
      brandId: null,
      waitingForReply: false,
      summary: "改到週三再聊",
      followUp: followUp("wait", "2030-03-13", "週三確認時間", "改到週三再聊"),
    });
    await context.read();
    expect(await rows(context, "SELECT due_date, next_step FROM mail_followup WHERE action != 'clear'")).toEqual([
      { due_date: "2030-03-13", next_step: "週三確認時間" },
    ]);
    await morningAlarm(context, "2030-03-11");
    expect((await brief(context)).items ?? []).toEqual([]);
    await morningAlarm(context, "2030-03-12");
    expect((await brief(context)).items ?? []).toEqual([]);
    await morningAlarm(context, "2030-03-13");
    const wed = await brief(context);
    expect(wed.items).toHaveLength(1);
    expect(wed.items?.[0]?.nextStep).toBe("週三確認時間");
    expect(wed.items?.[0]?.reason).toContain("週三再聊");
  });
});

describe("#474 亂序處理：較新的取消不會被較舊的承諾蓋掉", () => {
  it("同一輪先處理週日取消、再處理週五下週一再聊：清掉後不會補回來", async () => {
    const { context } = await customer();
    await scheduleBrief(context);
    routeBrief(context.gmail.fetch, () => []);
    vi.setSystemTime(at("2030-03-10T10:00:00"));
    await context.connect();
    context.gmail.mails = [
      reply("a_sun_clear", "已跟同事約好，謝謝。", "2030-03-10T09:50:00"),
      reply("b_fri_wait", "先內部討論，下週一再聊。", "2030-03-08T09:30:00"),
    ];
    context.gmail.judge = (input) =>
      input.includes("已跟同事約好")
        ? { isCustomer: true, brandId: null, waitingForReply: false, summary: "已約好", followUp: followUp("clear", "", "", "") }
        : {
            isCustomer: true,
            brandId: null,
            waitingForReply: false,
            summary: "下週一再聊",
            followUp: followUp("wait", "2030-03-11", "確認時間", "下週一再聊"),
          };
    await context.read();
    expect(await rows(context, "SELECT brand_id FROM mail_followup WHERE action != 'clear'")).toEqual([]);
    expect(await rows(context, "SELECT action FROM mail_followup")).toEqual([{ action: "clear" }]);
    await morningAlarm(context, "2030-03-11");
    expect((await brief(context)).items ?? []).toEqual([]);
  });
});

describe("#474 我答應今天補報價：客戶只回謝謝仍提醒，已交付不催", () => {
  it("複審：尚未完成補報價仍要提醒", async () => {
    const { context, dealId } = await promisedQuote();
    const added = await call(context.app, "POST", `/v1/deals/${dealId}/notes`, {
      token: context.token,
      json: { mutation: context.mutation(dealId), text: "尚未完成補報價", occurred_on: "2030-03-10" },
    });
    expect(added.status).toBe(200);
    await morningAlarm(context, "2030-03-11");
    expect((await brief(context)).items?.[0]?.nextStep).toBe("補報價");
  });

  it("複審：題庫 t06 下週再看看沒有指定週一", async () => {
    const { context } = await customer();
    await scheduleBrief(context);
    routeBrief(context.gmail.fetch, () => []);
    vi.setSystemTime(at("2030-03-08T10:00:00"));
    await context.connect();
    context.gmail.mails = [reply("t06_mail", "下週再看看。", "2030-03-08T09:30:00")];
    context.gmail.judge = () => ({ isCustomer: true, brandId: null, waitingForReply: false, summary: "下週再看看", followUp: followUp("keep", "", "", "下週再看看") });
    await context.read();
    expect(await rows(context, "SELECT brand_id FROM mail_followup WHERE action != 'clear'")).toEqual([]);
    await morningAlarm(context, "2030-03-11");
    expect((await brief(context)).items ?? []).toEqual([]);
  });

  it("複審：上午同品牌已有一般卡，中午仍應看到今天補報價", async () => {
    const { context, dealId } = await customer();
    await scheduleBrief(context);
    routeBrief(context.gmail.fetch, () => [{ dealId, reason: "確認進度", nextStep: "約時間", counterpartNoReply: false, nextStepCounterpartNoReply: false }]);
    await context.connect();
    await morningAlarm(context, "2030-03-11");
    expect((await brief(context)).items?.[0]?.nextStep).toBe("約時間");
    context.gmail.mails = [reply("today", "請今天補報價", "2030-03-11T10:30:00")];
    context.gmail.judge = () => ({ isCustomer: true, brandId: null, waitingForReply: false,
      summary: "今天補報價", followUp: followUp("act", "2030-03-11", "補報價", "今天補報價") });
    vi.setSystemTime(at("2030-03-11T12:01:00"));
    await context.read();
    expect(context.gmail.judgeCalls.length).toBe(1);
    expect((await brief(context)).items?.[0]?.nextStep).toBe("補報價");
  });

  it("週一客戶只回謝謝且已讀：仍放進今天先追，下一步是補報價", async () => {
    const { context, dealId } = await promisedQuote();
    vi.setSystemTime(at("2030-03-11T05:55:00"));
    context.gmail.mails.push({ ...reply("mon_thanks", "謝謝", "2030-03-11T05:50:00"), labels: ["INBOX"] });
    context.gmail.judge = () => ({
      isCustomer: true,
      brandId: null,
      waitingForReply: false,
      summary: "謝謝",
      followUp: null,
    });
    await morningAlarm(context, "2030-03-11");
    const monday = await brief(context);
    expect(monday.items).toHaveLength(1);
    expect(monday.items?.[0]).toMatchObject({ dealId, nextStep: "補報價" });
    expect(monday.items?.[0]?.reason).toContain("今天");
    expect(await waiting(context)).toEqual([]);
  });

  it("既有紀錄寫著答應今天補報價、客戶只回謝謝：讀信看得到紀錄並提醒", async () => {
    const { context, dealId } = await customer();
    await scheduleBrief(context);
    routeBrief(context.gmail.fetch, () => []);
    vi.setSystemTime(at("2030-03-10T20:00:00"));
    await context.connect();
    const noted = await call(context.app, "POST", `/v1/deals/${dealId}/notes`, {
      token: context.token,
      json: { mutation: context.mutation(dealId), text: "答應客戶明天補報價", occurred_on: "2030-03-10" },
    });
    expect(noted.status).toBe(200);
    context.gmail.mails = [reply("sun_thanks", "謝謝", "2030-03-10T19:50:00")];
    context.gmail.judge = (input) => ({
      isCustomer: true,
      brandId: null,
      waitingForReply: false,
      summary: "謝謝",
      followUp: input.includes("答應客戶明天補報價") ? followUp("act", "2030-03-11", "補報價", "紀錄說答應明天補報價") : null,
    });
    await context.read();
    expect(context.gmail.judgeCalls[0]).toContain("答應客戶明天補報價");
    await morningAlarm(context, "2030-03-11");
    const monday = await brief(context);
    expect(monday.items).toHaveLength(1);
    expect(monday.items?.[0]).toMatchObject({ dealId, nextStep: "補報價" });
  });

  it("已完成同一件待辦（補報價）：不重提，也不留舊追蹤", async () => {
    const { context, dealId } = await promisedQuote();
    const todoId = await createTodo(context, dealId, "補報價", "2030-03-11");
    const done = await call(context.app, "POST", `/v1/todos/${todoId}/actions`, {
      token: context.token,
      json: { mutation: context.mutation(todoId, "1"), kind: "TODO_ACTION_KIND_COMPLETE" },
    });
    expect(done.status).toBe(200);
    const revision = await todoRevision(context, todoId);
    context.gmail.followUpJudge = () => ({
      decision: "clear", dueDate: "", nextStep: "", basis: "補報價已完成",
      sources: [{ kind: "todo", id: todoId, revision }],
    });
    await morningAlarm(context, "2030-03-11");
    expect((await brief(context)).items ?? []).toEqual([]);
    expect(await rows(context, "SELECT brand_id FROM mail_followup WHERE action != 'clear'")).toEqual([]);
  });

  it("審查：同串只回收到，還沒補報價", async () => {
    const { context } = await promisedQuote();
    vi.setSystemTime(at("2030-03-10T21:00:00"));
    context.gmail.mails.push({ ...sentTo("ack", "2030-03-10T20:30:00"), text: "收到，我明天補報價" });
    await context.read();
    await morningAlarm(context, "2030-03-11");
    expect((await brief(context)).items?.[0]?.nextStep).toBe("補報價");
  });

  it("審查：後續紀錄已明確交付", async () => {
    const { context, dealId } = await promisedQuote();
    const added = await call(context.app, "POST", `/v1/deals/${dealId}/notes`, {
      token: context.token,
      json: { mutation: context.mutation(dealId), text: "已補報價，客戶已收到報價單", occurred_on: "2030-03-10" },
    });
    expect(added.status).toBe(200);
    const source = await latestNoteSource(context, dealId);
    context.gmail.followUpJudge = () => ({ decision: "clear", dueDate: "", nextStep: "", basis: "已補報價", sources: [source] });
    await morningAlarm(context, "2030-03-11");
    expect((await brief(context)).items ?? []).toEqual([]);
  });

  it("審查：上次完成的報價不抵銷本次承諾", async () => {
    const { context, dealId } = await customer();
    await scheduleBrief(context);
    routeBrief(context.gmail.fetch, () => []);
    const todoId = await createTodo(context, dealId, "補報價", "2030-03-07");
    const done = await call(context.app, "POST", `/v1/todos/${todoId}/actions`, {
      token: context.token, json: { mutation: context.mutation(todoId, "1"), kind: "TODO_ACTION_KIND_COMPLETE" },
    });
    expect(done.status).toBe(200);
    vi.setSystemTime(at("2030-03-10T20:00:00"));
    await context.connect();
    context.gmail.mails = [reply("new_quote", "請你明天再補報價", "2030-03-10T19:30:00")];
    context.gmail.judge = () => ({ isCustomer: true, brandId: null, waitingForReply: false,
      summary: "明天再補報價", followUp: followUp("act", "2030-03-11", "補報價", "明天再補報價") });
    await context.read();
    await morningAlarm(context, "2030-03-11");
    expect((await brief(context)).items?.[0]?.nextStep).toBe("補報價");
  });

  it("審查：中午才讀到今天到期的承諾", async () => {
    const { context } = await customer();
    await scheduleBrief(context);
    routeBrief(context.gmail.fetch, () => []);
    await context.connect();
    await morningAlarm(context, "2030-03-11");
    context.gmail.mails = [reply("today", "請今天補報價", "2030-03-11T10:30:00")];
    context.gmail.judge = () => ({ isCustomer: true, brandId: null, waitingForReply: false,
      summary: "今天補報價", followUp: followUp("act", "2030-03-11", "補報價", "今天補報價") });
    vi.setSystemTime(at("2030-03-11T12:01:00"));
    await context.read();
    expect(context.gmail.judgeCalls.length).toBe(1);
    expect((await brief(context)).items?.[0]?.nextStep).toBe("補報價");
  });
});

describe("#474 第三輪回歸對照：證據要肯定同一件事、日期要唯一確定、當日名額看有效卡", () => {
  it.each([
    ["尚未完成補報價", true],
    ["還沒完成補報價", true],
    ["沒有完成補報價", true],
    ["不確定是否已補報價", true],
    ["明天要完成補報價", true],
    ["已答應明天補報價", true],
    ["已補報價", false],
    ["已完成補報價", false],
    ["合約尚未完成，已補報價", false],
    ["已完成合約，尚未完成補報價", true],
  ])("承諾後的紀錄「%s」：模擬模型判斷後 %s保留提醒", async (noteText, keeps) => {
    const { context, dealId } = await promisedQuote();
    const added = await call(context.app, "POST", `/v1/deals/${dealId}/notes`, {
      token: context.token,
      json: { mutation: context.mutation(dealId), text: noteText, occurred_on: "2030-03-10" },
    });
    expect(added.status).toBe(200);
    const source = await latestNoteSource(context, dealId);
    context.gmail.followUpJudge = () => ({
      decision: keeps ? "keep" : "clear",
      dueDate: "", nextStep: "", basis: noteText, sources: [source],
    });
    await morningAlarm(context, "2030-03-11");
    const items = (await brief(context)).items ?? [];
    if (keeps) expect(items[0]?.nextStep).toBe("補報價");
    else expect(items).toEqual([]);
  });

  it("日期只驗合法與結構：合法日期加來源可收；怪日期、空日期或缺來源不收", () => {
    const source = [{ kind: "mail" as const, id: "m1", revision: 0 }];
    const judge = (decision: "wait" | "act", dueDate: string, sources = source) =>
      materializeMailJudgement(
        { isCustomer: true, brandId: null, waitingForReply: false, summary: "摘要", followUp: { decision, dueDate, nextStep: "確認時間", basis: "約定", sources } },
        { brands: [], fixedBrandId: null, canNotify: false, fallbackExcerpt: "摘要" },
      ).followUp;
    expect(judge("wait", "2030-03-11")).toMatchObject({ decision: "wait", dueDate: "2030-03-11" });
    expect(judge("act", "2030-03-11")).toMatchObject({ decision: "act", dueDate: "2030-03-11" });
    expect(judge("wait", "2030-02-30")).toBeNull();
    expect(judge("wait", "下週一")).toBeNull();
    expect(judge("wait", "")).toBeNull();
    expect(judge("wait", "2030-03-11", [])).toBeNull();
  });

  it("證據不足不覆蓋有效承諾：原有週一約定遇到下週再看看仍保留", async () => {
    const { context } = await customer();
    await scheduleBrief(context);
    routeBrief(context.gmail.fetch, () => []);
    vi.setSystemTime(at("2030-03-08T10:00:00"));
    await context.connect();
    context.gmail.mails = [reply("fri_hold", "下週一再聊。", "2030-03-08T09:30:00")];
    context.gmail.judge = () => ({
      isCustomer: true,
      brandId: null,
      waitingForReply: false,
      summary: "下週一再聊",
      followUp: followUp("wait", "2030-03-11", "確認時間", "下週一再聊"),
    });
    await context.read();
    vi.setSystemTime(at("2030-03-10T12:00:00"));
    context.gmail.mails.push(reply("sun_vague", "下週再看看。", "2030-03-10T11:50:00", "th_vague"));
    context.gmail.judge = (input) =>
      input.includes("下週再看看")
        ? { isCustomer: true, brandId: null, waitingForReply: false, summary: "再看看", followUp: followUp("uncertain", "", "", "下週再看看") }
        : { isCustomer: true, brandId: null, waitingForReply: false, summary: "下週一再聊", followUp: followUp("wait", "2030-03-11", "確認時間", "下週一再聊") };
    await context.read();
    expect(await rows(context, "SELECT due_date FROM mail_followup WHERE action != 'clear'")).toEqual([{ due_date: "2030-03-11" }]);
    await morningAlarm(context, "2030-03-11");
    expect((await brief(context)).items?.[0]?.nextStep).toBe("確認時間");
  });

  it("中午同一品牌上午卡片失效：只顯示新的補報價一次，重讀不重複", async () => {
    const { context, dealId } = await customer();
    await scheduleBrief(context);
    routeBrief(context.gmail.fetch, () => [{ dealId, reason: "確認進度", nextStep: "約時間", counterpartNoReply: false, nextStepCounterpartNoReply: false }]);
    await context.connect();
    await morningAlarm(context, "2030-03-11");
    expect((await brief(context)).items).toHaveLength(1);
    context.gmail.mails = [reply("today_once", "請今天補報價", "2030-03-11T10:30:00")];
    context.gmail.judge = () => ({ isCustomer: true, brandId: null, waitingForReply: false,
      summary: "今天補報價", followUp: followUp("act", "2030-03-11", "補報價", "今天補報價") });
    vi.setSystemTime(at("2030-03-11T12:01:00"));
    await context.read();
    const first = await brief(context);
    expect(first.items).toHaveLength(1);
    expect(first.items?.[0]?.nextStep).toBe("補報價");
    expect((await brief(context)).items).toHaveLength(1);
    expect(context.gmail.judgeCalls.length).toBe(1);
  });

  it.each(["SNOOZE", "REMOVE"])("保留上午卡片%s的決定：中午新承諾不蓋掉", async (actionKind) => {
    const { context, dealId } = await customer();
    await scheduleBrief(context);
    routeBrief(context.gmail.fetch, () => [{ dealId, reason: "確認進度", nextStep: "約時間", counterpartNoReply: false, nextStepCounterpartNoReply: false }]);
    await context.connect();
    await morningAlarm(context, "2030-03-11");
    const itemId = (await brief(context)).items?.[0]?.itemId ?? "";
    await call(context.app, "POST", `/v1/brief/items/${itemId}/actions`, {
      token: context.token,
      json: { mutation: context.mutation(itemId), kind: `MORNING_BRIEF_ACTION_KIND_${actionKind}` },
    });
    context.gmail.mails = [reply("today_after_action", "請今天補報價", "2030-03-11T10:30:00")];
    context.gmail.judge = () => ({ isCustomer: true, brandId: null, waitingForReply: false,
      summary: "今天補報價", followUp: followUp("act", "2030-03-11", "補報價", "今天補報價") });
    vi.setSystemTime(at("2030-03-11T12:01:00"));
    await context.read();
    expect((await brief(context)).items ?? []).toEqual([]);
  });

  it("中午補進今天先追仍守上限 3 家：上午已有 3 張有效卡不擠第 4 張", async () => {
    const context = await mailSetup();
    await scheduleBrief(context);
    const a = await context.deal("山霧美業", "會員系統");
    const b = await context.deal("晨光髮藝", "線上預約");
    const c = await context.deal("小島餐飲", "POS 導入");
    const d = await context.deal("大樹書店", "進銷存");
    const picks = [a, b, c].map((item) => ({ dealId: item.dealId, reason: "確認進度", nextStep: "約時間" }));
    routeBrief(context.gmail.fetch, () => picks);
    for (const item of [a, b, c]) {
      await context.contact([item.brandId], "Amy", `a${item.brandId}@mist.example`);
      await context.qualify(`a${item.brandId}@mist.example`);
    }
    await context.contact([d.brandId], "Amy", "amy@mist.example");
    await context.qualify("amy@mist.example");
    await context.connect();
    await morningAlarm(context, "2030-03-11");
    expect((await brief(context)).items).toHaveLength(3);
    context.gmail.mails = [
      { id: "today_fourth", threadId: "th_4", at: "2030-03-11T10:30:00", from: "Amy <amy@mist.example>", subject: "Re: 方案", text: "請今天補報價" },
    ];
    context.gmail.judge = () => ({ isCustomer: true, brandId: d.brandId, waitingForReply: false,
      summary: "今天補報價", followUp: followUp("act", "2030-03-11", "補報價", "今天補報價") });
    vi.setSystemTime(at("2030-03-11T12:01:00"));
    await context.read();
    const noon = await brief(context);
    expect(noon.items).toHaveLength(3);
    expect(noon.items?.some((item) => item.nextStep === "補報價")).toBe(false);
  });
});

describe("#474 模型來源核對、重判與失敗保留", () => {
  it("來源不存在、屬於別商機或舊版本：不寫入也不蓋掉已確認提醒", async () => {
    const { context, dealId } = await promisedQuote();
    const other = await context.deal("晴禾選品", "POS 導入");
    await call(context.app, "POST", `/v1/deals/${other.dealId}/notes`, {
      token: context.token,
      json: { mutation: context.mutation(other.dealId), text: "已補報價", occurred_on: "2030-03-10" },
    });
    const otherNote = await rows<{ note_id: string; revision: number }>(
      context,
      "SELECT note_id, revision FROM deal_note WHERE deal_id = ? ORDER BY rowid DESC LIMIT 1",
      other.dealId,
    );
    context.gmail.followUpJudge = () => ({
      decision: "clear", dueDate: "", nextStep: "", basis: "已補報價",
      sources: [{ kind: "note", id: otherNote[0]!.note_id, revision: Number(otherNote[0]!.revision) }],
    });
    await morningAlarm(context, "2030-03-11");
    expect((await brief(context)).items?.[0]?.nextStep).toBe("補報價");

    // 同商機但版本過期：先把紀錄改成新版本，再讓模型引用舊版。
    const added = await call(context.app, "POST", `/v1/deals/${dealId}/notes`, {
      token: context.token,
      json: { mutation: context.mutation(dealId), text: "已補報價", occurred_on: "2030-03-10" },
    });
    expect(added.status).toBe(200);
    const source = await latestNoteSource(context, dealId);
    const noteId = source.id;
    const edited = await call(context.app, "POST", `/v1/notes/${noteId}/edits`, {
      token: context.token,
      json: { mutation: context.mutation(noteId, "1"), text: "已補報價，客戶已收到", occurred_on: "2030-03-10" },
    });
    expect(edited.status).toBe(200);
    context.gmail.followUpJudge = () => ({
      decision: "clear", dueDate: "", nextStep: "", basis: "已補報價",
      sources: [{ kind: "note", id: noteId, revision: 1 }],
    });
    await morningAlarm(context, "2030-03-11");
    expect((await brief(context)).items?.[0]?.nextStep).toBe("補報價");
  });

  it("模型判斷失敗保留舊提醒；下次既有檢查同一上下文重試成功才清掉", async () => {
    const { context, dealId } = await promisedQuote();
    await call(context.app, "POST", `/v1/deals/${dealId}/notes`, {
      token: context.token,
      json: { mutation: context.mutation(dealId), text: "已補報價", occurred_on: "2030-03-10" },
    });
    const source = await latestNoteSource(context, dealId);
    context.gmail.followUpJudge = () => null;
    await morningAlarm(context, "2030-03-11");
    expect(context.gmail.followUpCalls).toHaveLength(1);
    expect((await brief(context)).items?.[0]?.nextStep).toBe("補報價");

    context.gmail.followUpJudge = () => ({ decision: "clear", dueDate: "", nextStep: "", basis: "已補報價", sources: [source] });
    await morningAlarm(context, "2030-03-11");
    expect(context.gmail.followUpCalls).toHaveLength(2);
    expect((await brief(context)).items ?? []).toEqual([]);
  });

  it("上下文沒變不重跑模型：讀早報兩次、再跑一次鬧鐘都不多叫", async () => {
    const { context, dealId } = await promisedQuote();
    await call(context.app, "POST", `/v1/deals/${dealId}/notes`, {
      token: context.token,
      json: { mutation: context.mutation(dealId), text: "已補報價嗎？", occurred_on: "2030-03-10" },
    });
    const source = await latestNoteSource(context, dealId);
    context.gmail.followUpJudge = () => ({ decision: "keep", dueDate: "", nextStep: "", basis: "問句不算交付", sources: [source] });
    await morningAlarm(context, "2030-03-11");
    expect(context.gmail.followUpCalls).toHaveLength(1);
    await brief(context);
    await brief(context);
    await morningAlarm(context, "2030-03-11");
    expect(context.gmail.followUpCalls).toHaveLength(1);
  });

  it("mail followUp 沒有來源或來源編號不存在：不新增日期", async () => {
    const { context } = await customer();
    await scheduleBrief(context);
    routeBrief(context.gmail.fetch, () => []);
    vi.setSystemTime(at("2030-03-11T10:00:00"));
    await context.connect();
    context.gmail.mails = [
      reply("no_src", "請今天補報價", "2030-03-11T09:30:00", "th_a"),
      reply("bad_src", "請今天補報價", "2030-03-11T09:40:00", "th_b"),
    ];
    context.gmail.judge = (input) => ({
      isCustomer: true, brandId: null, waitingForReply: false, summary: "今天補報價",
      followUp: input.includes("no_src")
        ? { decision: "act", dueDate: "2030-03-11", nextStep: "補報價", basis: "客戶要求", sources: [] }
        : { decision: "act", dueDate: "2030-03-11", nextStep: "補報價", basis: "客戶要求", sources: [{ kind: "mail", id: "missing", revision: 0 }] },
    });
    await context.read();
    expect(await rows(context, "SELECT brand_id FROM mail_followup WHERE action != 'clear'")).toEqual([]);
  });
});

describe("#474 今天先追模型捏造內容：改寫成約定的事實句", () => {
  it("模型寫了不存在的人名與金額，卡片仍用約定的下一步與保守事實句", async () => {
    const { context, dealId } = await customer();
    await scheduleBrief(context);
    routeBrief(context.gmail.fetch, () => [{ dealId, reason: "王董今天要跟進", nextStep: "匯款 300 萬" }]);
    vi.setSystemTime(at("2030-03-08T10:00:00"));
    await context.connect();
    context.gmail.mails = [reply("fri_made_up", "下週一再聊。", "2030-03-08T09:30:00")];
    context.gmail.judge = () => ({
      isCustomer: true,
      brandId: null,
      waitingForReply: false,
      summary: "下週一再聊",
      followUp: followUp("wait", "2030-03-11", "確認是否已約好時間", "下週一再聊"),
    });
    await context.read();
    await morningAlarm(context, "2030-03-11");
    const monday = await brief(context);
    expect(monday.items).toHaveLength(1);
    expect(monday.items?.[0]?.reason).not.toContain("王董");
    expect(monday.items?.[0]?.nextStep).not.toContain("300");
    expect(monday.items?.[0]?.nextStep).toBe("確認是否已約好時間");
    expect(monday.items?.[0]?.reason).toContain("下週一再聊");
  });
});

describe("#474 資料不足、離線與失敗不可把未知當成已處理", () => {
  it("模型沒給日期或給了怪日期：不猜、不建立追蹤", async () => {
    const { context } = await customer();
    await scheduleBrief(context);
    routeBrief(context.gmail.fetch, () => []);
    vi.setSystemTime(at("2030-03-08T10:00:00"));
    await context.connect();
    context.gmail.mails = [
      reply("no_date", "下週再看看。", "2030-03-08T09:30:00"),
      reply("bad_date", "下週三再聊。", "2030-03-08T09:40:00", "th_2"),
    ];
    context.gmail.judge = (input) =>
      input.includes("下週再看看")
        ? { isCustomer: true, brandId: null, waitingForReply: false, summary: "再看看", followUp: followUp("wait", "", "再看看", "再看看") }
        : { isCustomer: true, brandId: null, waitingForReply: false, summary: "下週三", followUp: followUp("wait", "2030-02-30", "聯絡", "下週三再聊") };
    await context.read();
    await morningAlarm(context, "2030-03-11");
    expect(await rows(context, "SELECT brand_id FROM mail_followup WHERE action != 'clear'")).toEqual([]);
    expect((await brief(context)).items ?? []).toEqual([]);
  });

  it("週日模型失敗時不動舊承諾；之後補查成功才改期", async () => {
    const { context } = await customer();
    await scheduleBrief(context);
    routeBrief(context.gmail.fetch, () => []);
    vi.setSystemTime(at("2030-03-08T10:00:00"));
    await context.connect();
    context.gmail.mails = [reply("fri_hold", "下週一再聊。", "2030-03-08T09:30:00")];
    context.gmail.judge = () => ({
      isCustomer: true,
      brandId: null,
      waitingForReply: false,
      summary: "下週一再聊",
      followUp: followUp("wait", "2030-03-11", "確認時間", "下週一再聊"),
    });
    await context.read();

    vi.setSystemTime(at("2030-03-10T12:00:00"));
    context.gmail.mails.push(reply("sun_late", "改到週三再聊。", "2030-03-10T11:50:00"));
    let fail = true;
    context.gmail.judge = () =>
      fail ? null : { isCustomer: true, brandId: null, waitingForReply: false, summary: "改週三", followUp: followUp("wait", "2030-03-13", "週三確認", "改到週三再聊") };
    await context.read();
    // 判斷失敗：舊約定還留著，沒有被清掉。
    expect(await rows(context, "SELECT due_date FROM mail_followup WHERE action != 'clear'")).toEqual([{ due_date: "2030-03-11" }]);
    expect(await rows(context, "SELECT message_id FROM mail_seen WHERE message_id = 'sun_late'")).toEqual([]);

    // 斷網恢復後同一個佇列補查成功：改期到週三。
    vi.setSystemTime(at("2030-03-10T12:15:00"));
    fail = false;
    await context.read();
    expect(await rows(context, "SELECT due_date, next_step FROM mail_followup WHERE action != 'clear'")).toEqual([
      { due_date: "2030-03-13", next_step: "週三確認" },
    ]);
    await morningAlarm(context, "2030-03-11");
    expect((await brief(context)).items ?? []).toEqual([]);
    await morningAlarm(context, "2030-03-13");
    expect((await brief(context)).items).toHaveLength(1);
  });
});

describe("#474 沿用 #473 資格、隱私與帳號隔離", () => {
  it("陌生首信即使模型給了 followUp 也不記錄、不送模型", async () => {
    const context = await mailSetup();
    await context.deal("山霧美業", "會員系統");
    await scheduleBrief(context);
    routeBrief(context.gmail.fetch, () => []);
    vi.setSystemTime(at("2030-03-08T10:00:00"));
    await context.connect();
    context.gmail.mails = [
      { id: "stranger", threadId: "th_s", at: "2030-03-08T09:30:00", from: "陌生人 <x@new.example>", text: "下週一聊，請給我報價" },
    ];
    context.gmail.judge = () => ({
      isCustomer: true,
      brandId: null,
      waitingForReply: true,
      summary: "下週一聊",
      followUp: followUp("wait", "2030-03-11", "聯絡", "下週一聊"),
    });
    await context.read();
    expect(context.gmail.judgeCalls).toEqual([]);
    expect(await rows(context, "SELECT brand_id FROM mail_followup WHERE action != 'clear'")).toEqual([]);
    expect(await waiting(context)).toEqual([]);
  });

  it("缺來源、來源種類不明或日期不合法都不收；語意捏造由模型評測另驗", () => {
    const base = { brands: [], fixedBrandId: null, canNotify: false, fallbackExcerpt: "x" };
    const raw: RawMailJudgement = {
      isCustomer: true, brandId: null, waitingForReply: false, summary: "詢問方案",
      followUp: { decision: "act", dueDate: "2030-03-11", nextStep: "補報價", basis: "客戶說", sources: [] },
    };
    expect(materializeMailJudgement(raw, base).followUp).toBeNull();
    expect(materializeMailJudgement({ ...raw, followUp: { ...raw.followUp!, sources: [{ kind: "weird", id: "x", revision: 0 }] } }, base).followUp).toBeNull();
    expect(materializeMailJudgement({ ...raw, followUp: { ...raw.followUp!, dueDate: "2030-02-30", sources: [{ kind: "mail", id: "m1", revision: 0 }] } }, base).followUp).toBeNull();
  });

  it("跨帳號互不影響；中斷 Gmail 清掉追蹤與早報那張卡", async () => {
    const first = await customer();
    await scheduleBrief(first.context);
    routeBrief(first.context.gmail.fetch, () => []);
    vi.setSystemTime(at("2030-03-08T10:00:00"));
    await first.context.connect();
    first.context.gmail.mails = [reply("a_mail", "下週一再聊。", "2030-03-08T09:30:00")];
    first.context.gmail.judge = () => ({
      isCustomer: true,
      brandId: null,
      waitingForReply: false,
      summary: "下週一再聊",
      followUp: followUp("wait", "2030-03-11", "確認時間", "下週一再聊"),
    });
    await first.context.read();

    const secondWorkspace = uniqueWorkspace("ws_other");
    const secondToken = await tokenFor(secondWorkspace);
    const app = makeApp();
    const secondBrief = (await call<BriefJson>(app, "GET", "/v1/brief", { token: secondToken })).body;
    expect(secondBrief.items ?? []).toEqual([]);

    await morningAlarm(first.context, "2030-03-11");
    expect((await brief(first.context)).items).toHaveLength(1);
    await first.context.disconnect();
    expect(await rows(first.context, "SELECT brand_id FROM mail_followup WHERE action != 'clear'")).toEqual([]);
    expect((await brief(first.context)).items ?? []).toEqual([]);
    expect(await storageContains(first.context.workspace, "下週一再聊")).toBe(false);
    expect(await storageContains(first.context.workspace, "確認時間")).toBe(false);
  });
});

describe("#474 模型回傳格式與模擬評測對照", () => {
  it("沒給 followUp 相容；有來源的 clear 可收；壞日期或無來源的 wait 不收", () => {
    const base = { brands: [{ brandId: "brand_mist", name: "山霧美業" }], fixedBrandId: "brand_mist", canNotify: false, fallbackExcerpt: "x" };
    const source = [{ kind: "mail" as const, id: "m1", revision: 0 }];
    expect(materializeMailJudgement({ isCustomer: true, brandId: null, waitingForReply: true, summary: "問報價" }, base).followUp).toBeNull();
    expect(materializeMailJudgement({ isCustomer: true, brandId: null, waitingForReply: false, summary: "x", followUp: followUp("clear", "", "", "", source) }, base).followUp)
      .toMatchObject({ decision: "clear", dueDate: "", nextStep: "", basis: "", sources: source });
    expect(materializeMailJudgement({ isCustomer: true, brandId: null, waitingForReply: false, summary: "x", followUp: followUp("wait", "下週一", "等", "等", source) }, base).followUp).toBeNull();
    expect(materializeMailJudgement({ isCustomer: true, brandId: null, waitingForReply: false, summary: "x", followUp: followUp("wait", "2030-03-11", "等", "等") }, base).followUp).toBeNull();
  });

  it("審查：純詢問不能變成指定日期的承諾", async () => {
    const { context } = await customer();
    await scheduleBrief(context);
    routeBrief(context.gmail.fetch, () => []);
    vi.setSystemTime(at("2030-03-08T10:00:00"));
    await context.connect();
    context.gmail.mails = [reply("pure_inquiry", "想請問方案內容。", "2030-03-08T09:30:00")];
    context.gmail.judge = () => ({ isCustomer: true, brandId: null, waitingForReply: false, summary: "詢問方案", followUp: followUp("keep", "", "", "只是詢問") });
    await context.read();
    expect(await rows(context, "SELECT brand_id FROM mail_followup WHERE action != 'clear'")).toEqual([]);
    await morningAlarm(context, "2030-03-11");
    expect((await brief(context)).items ?? []).toEqual([]);
  });

  it("沒有來源的承諾不能寫入", () => {
    const result = materializeMailJudgement({
      isCustomer: true, brandId: null, waitingForReply: false, summary: "詢問方案",
      followUp: { decision: "act", dueDate: "2030-03-11", nextStep: "補報價", basis: "已答應補報價", sources: [] },
    }, { brands: [], fixedBrandId: null, canNotify: false, fallbackExcerpt: "詢問方案" });
    expect(result.followUp).toBeNull();
  });

  it("升級 v33 → v34 建立追蹤表，保留既有資料，中斷重跑收斂", async () => {
    const workspace = uniqueWorkspace("ws_followup_v34");
    const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(workspace));
    const result = await runInDurableObject(stub, (_instance, state) => {
      const sql = state.storage.sql as unknown as SqlExecutor;
      for (const table of sql.exec("SELECT name FROM sqlite_master WHERE type = 'table'").toArray() as { name: string }[]) {
        sql.exec(`DROP TABLE "${table.name}"`);
      }
      const atV33 = migrate(sql, 33);
      sql.exec(
        `INSERT INTO mail_record (message_id, brand_id, deal_id, sender_email, sender_name, received_ms, day, excerpt, waiting, thread_id, summary, pre_upgrade)
         VALUES ('keep_mail', 'brand_a', 'deal_a', 'a@b.example', 'A', 1000, '2030-03-08', '舊往來', 0, 'th_a', '舊摘要', 0)`,
      );
      const atLatest = migrate(sql);
      const table = sql.exec("SELECT name FROM sqlite_master WHERE type = 'table' AND name = 'mail_followup'").toArray();
      const evalTable = sql.exec("SELECT name FROM sqlite_master WHERE type = 'table' AND name = 'followup_eval_state'").toArray();
      const doneColumn = sql.exec("SELECT name FROM pragma_table_info('todo') WHERE name = 'done_ms'").toArray();
      sql.exec("DELETE FROM schema_migration WHERE version = 34");
      const rerun = migrate(sql);
      const mail = sql.exec("SELECT message_id, excerpt FROM mail_record WHERE message_id = 'keep_mail'").one();
      return { atV33, atLatest, table, evalTable, doneColumn, rerun, mail };
    });
    expect(result.atV33).toBe(33);
    expect(result.atLatest).toBe(SCHEMA_VERSION);
    expect(result.table).toEqual([{ name: "mail_followup" }]);
    expect(result.evalTable).toEqual([{ name: "followup_eval_state" }]);
    expect(result.doneColumn).toEqual([{ name: "done_ms" }]);
    expect(result.rerun).toBe(SCHEMA_VERSION);
    expect(result.mail).toEqual({ message_id: "keep_mail", excerpt: "舊往來" });
  });
});

it("五審：同品牌 B 案的清除不能結清 A 案", async () => {
  const { context, brandId, dealId } = await promisedQuote();
  vi.setSystemTime(at("2030-03-10T21:00:00"));
  const { createDeal } = await import("./support");
  const other = await createDeal(context.app, context.token, context.workspace, "mut_newdeal474", "門市裝修", brandId);
  context.gmail.mails.push(reply("other_done", "門市裝修已完成", "2030-03-11T05:30:00", "th_other"));
  context.gmail.judge = () => ({ isCustomer: true, brandId, waitingForReply: false,
    summary: "門市裝修已完成", followUp: followUp("clear", "", "", "", [{ kind: "mail", id: "other_done", revision: 0 }]) });
  await morningAlarm(context, "2030-03-11");
  expect(await rows(context, "SELECT deal_id FROM mail_record WHERE message_id = 'other_done'")).toEqual([{ deal_id: other.dealId }]);
  expect((await brief(context)).items ?? []).toContainEqual(expect.objectContaining({ dealId, nextStep: "補報價" }));
});

it("五審：判信中才寫的交付紀錄仍需重判", async () => {
  const { context, dealId } = await promisedQuote();
  context.gmail.mails.push(reply("thanks_now", "謝謝", "2030-03-11T05:30:00"));
  let saved = 0;
  context.gmail.judge = async () => {
    const added = await call(context.app, "POST", `/v1/deals/${dealId}/notes`, {
      token: context.token, json: { mutation: context.mutation(dealId), text: "已補報價", occurred_on: "2030-03-11" },
    });
    saved = added.status;
    const source = await latestNoteSource(context, dealId);
    context.gmail.followUpJudge = () => followUp("clear", "", "", "已補報價", [source]);
    return { isCustomer: true, brandId: null, waitingForReply: false, summary: "謝謝", followUp: null };
  };
  await morningAlarm(context, "2030-03-11");
  expect(saved).toBe(200);
  vi.setSystemTime(at("2030-03-11T12:01:00"));
  await context.read();
  expect((await brief(context)).items ?? []).toEqual([]);
});

it("五審：合格回信原先無約定，後續紀錄才確認補報價", async () => {
  const { context, dealId } = await customer();
  await scheduleBrief(context);
  routeBrief(context.gmail.fetch, () => []);
  vi.setSystemTime(at("2030-03-10T20:00:00"));
  await context.connect();
  context.gmail.mails = [reply("ask", "請問價格？", "2030-03-10T19:30:00")];
  context.gmail.judge = () => ({ isCustomer: true, brandId: null, waitingForReply: false, summary: "詢問價格", followUp: null });
  await context.read();
  expect(context.gmail.judgeCalls).toHaveLength(1);
  const added = await call(context.app, "POST", `/v1/deals/${dealId}/notes`, {
    token: context.token, json: { mutation: context.mutation(dealId), text: "電話答應明天補報價", occurred_on: "2030-03-10" },
  });
  expect(added.status).toBe(200);
  const source = await latestNoteSource(context, dealId);
  context.gmail.followUpJudge = () => followUp("act", "2030-03-11", "補報價", "電話答應明天補報價", [source]);
  await morningAlarm(context, "2030-03-11");
  expect((await brief(context)).items?.[0]?.nextStep).toBe("補報價");
});

it("五審：同品牌不同商機的排期各自保留，判信上下文不夾帶別案提醒", async () => {
  const { context, brandId, dealId } = await promisedQuote();
  vi.setSystemTime(at("2030-03-10T21:00:00"));
  const { createDeal } = await import("./support");
  const other = await createDeal(context.app, context.token, context.workspace, "mut_newdeal474_schedule", "門市裝修", brandId);
  context.gmail.mails.push(reply("other_next", "後天再聊", "2030-03-11T05:30:00", "th_other_next"));
  let seenPrompt = "";
  context.gmail.judge = (input) => {
    seenPrompt = input;
    return { isCustomer: true, brandId, waitingForReply: false, summary: "後天再聊",
      followUp: followUp("wait", "2030-03-13", "再聊裝修", "後天再聊", [{ kind: "mail", id: "other_next", revision: 0 }]) };
  };
  await morningAlarm(context, "2030-03-11");
  expect(seenPrompt).not.toContain("補報價");
  expect(await rows(context, "SELECT deal_id, action, due_date FROM mail_followup WHERE action != 'clear' ORDER BY deal_id")).toEqual(
    [
      { deal_id: dealId, action: "act", due_date: "2030-03-11" },
      { deal_id: other.dealId, action: "wait", due_date: "2030-03-13" },
    ].sort((a, b) => a.deal_id.localeCompare(b.deal_id)),
  );
});

it("五審：判信期間出現新資料時，過期的清除結果不能蓋掉原提醒", async () => {
  const { context, dealId } = await promisedQuote();
  context.gmail.mails.push(reply("thanks_stale_clear", "謝謝", "2030-03-11T05:30:00"));
  context.gmail.judge = async () => {
    const added = await call(context.app, "POST", `/v1/deals/${dealId}/notes`, {
      token: context.token, json: { mutation: context.mutation(dealId), text: "客戶補充新需求", occurred_on: "2030-03-11" },
    });
    expect(added.status).toBe(200);
    return { isCustomer: true, brandId: null, waitingForReply: false, summary: "謝謝",
      followUp: followUp("clear", "", "", "謝謝", [{ kind: "mail", id: "thanks_stale_clear", revision: 0 }]) };
  };
  await morningAlarm(context, "2030-03-11");
  expect((await brief(context)).items?.[0]?.nextStep).toBe("補報價");
});

it("六審：同品牌另開 B 案後，A 案原串確認取消仍要結清 A", async () => {
  const { context, brandId, dealId } = await promisedQuote();
  vi.setSystemTime(at("2030-03-10T21:00:00"));
  const { createDeal } = await import("./support");
  const other = await createDeal(context.app, context.token, context.workspace, "mut_r6_other", "門市裝修", brandId);
  context.gmail.mails.push(reply("cancel_a", "會員系統不用補報價了，取消。", "2030-03-11T05:30:00", "th_1"));
  context.gmail.judge = () => ({ isCustomer: true, brandId, waitingForReply: false,
    summary: "取消會員系統報價", followUp: followUp("clear", "", "", "取消報價",
      [{ kind: "mail", id: "cancel_a", revision: 0 }]) });
  await morningAlarm(context, "2030-03-11");
  expect(context.gmail.judgeCalls).toHaveLength(2);
  const saved = await rows(context, "SELECT deal_id FROM mail_record WHERE message_id = 'cancel_a'");
  expect.soft(saved).toEqual([{ deal_id: dealId }]);
  expect.soft(saved).not.toEqual([{ deal_id: other.dealId }]);
  expect((await brief(context)).items ?? []).not.toContainEqual(expect.objectContaining({ dealId, nextStep: "補報價" }));
});
