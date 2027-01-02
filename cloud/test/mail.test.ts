import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

import { base64Url, mailSetup, textPart, type FakeMail } from "./mail-support";
import { at, stubModel } from "./morning-brief-support";
import { call, storageContains } from "./support";

/** 票 #433 第一段：背景讀信，已知聯絡人的來信記成一筆往來。今天是 2030-03-10（台北）。 */

beforeEach(() => {
  vi.useFakeTimers({ toFake: ["Date"] });
  vi.setSystemTime(at("2030-03-10T10:00:00"));
});

afterEach(() => {
  vi.useRealTimers();
  vi.unstubAllGlobals();
});

/** 山霧美業的會員系統商機，聯絡人 Amy。 */
async function withCustomer() {
  const context = await mailSetup();
  const deal = await context.deal("山霧美業", "會員系統");
  await context.contact([deal.brandId], "Amy", "amy@mist.example");
  await context.qualify("amy@mist.example");
  return { context, ...deal };
}

describe("背景讀信記成往來", () => {
  it("已知聯絡人的來信出現在那個商機，只留寄件人、日期和本文開頭", async () => {
    const { context, dealId } = await withCustomer();
    context.gmail.mails = [
      {
        id: "m1",
        at: "2030-03-10T09:40:00",
        from: "Amy Lin <Amy@Mist.example>",
        subject: "報價",
        text: "請問報價可以分兩期付嗎？\n\n另外想知道導入要多久，我們老闆希望下個月可以開始用，麻煩再回覆一下細節，謝謝。",
      },
    ];
    await context.connect();

    await context.read();

    expect(await context.mails(dealId)).toEqual([
      { mailId: "m1", senderName: "Amy", senderEmail: "amy@mist.example", receivedOn: "2030-03-10", excerpt: "請問報價可以分兩期付嗎？ 另外想知道導入要多久，我們老闆希望下個月可以開始用，麻煩再回覆一下細節，謝謝。" },
    ]);
    expect((await context.snapshot(dealId)).deal.lastNoteOn).toBe("2030-03-10");
  });
});

const fromAmy = (id: string, time: string, text: string, extra: Partial<FakeMail> = {}): FakeMail => ({
  id,
  at: time,
  from: "Amy <amy@mist.example>",
  subject: `主旨 ${id}`,
  text,
  ...extra,
});

const idsOf = async (context: Awaited<ReturnType<typeof mailSetup>>, dealId: string) =>
  (await context.mails(dealId)).map((mail) => mail.mailId).sort();

/** 走過半天（一定跨過下一個讀信時段），鬧鐘響一次。 */
async function later(context: Awaited<ReturnType<typeof mailSetup>>) {
  vi.setSystemTime(Date.now() + 12 * 3_600_000);
  await context.read();
}

// 現況反例，修正主旨誤攔時，兩種信件都應送判並出現在往來。
it.each([
  ["自動回覆功能的報價", 0, []],
  ["報價：自動回覆功能", 1, ["quote"]],
] as const)("#584 客戶詢價，主旨「%s」", async (subject, calls, ids) => {
  const { context, dealId } = await withCustomer();
  context.gmail.mails = [fromAmy("quote", "2030-03-10T09:01:00", "請問這個功能的報價是多少？", { subject })];
  await context.connect();
  await context.read();
  expect(context.gmail.judgeCalls).toHaveLength(calls);
  expect(await idsOf(context, dealId)).toEqual(ids);
});

describe("不是客戶的信不留紀錄", () => {
  it("陌生人、廣告分類、社群分類、垃圾信、電子報、自動回覆、行事曆邀請、系統信、自己寄的都不記", async () => {
    const { context, dealId } = await withCustomer();
    const noise: FakeMail[] = [
      { id: "stranger", at: "2030-03-10T09:00:00", from: "路人 <someone@elsewhere.example>", subject: "私事甲", text: "晚上吃飯嗎甲" },
      fromAmy("promo", "2030-03-10T09:01:00", "促銷內容乙", { labels: ["INBOX", "CATEGORY_PROMOTIONS"] }),
      fromAmy("social", "2030-03-10T09:02:00", "社群內容丙", { labels: ["INBOX", "CATEGORY_SOCIAL"] }),
      fromAmy("spam", "2030-03-10T09:03:00", "垃圾內容丁", { labels: ["SPAM"] }),
      fromAmy("list", "2030-03-10T09:04:00", "電子報內容戊", { headers: { "List-Unsubscribe": "<mailto:x@y.example>" } }),
      fromAmy("auto", "2030-03-10T09:05:00", "自動回覆內容己", { headers: { "Auto-Submitted": "auto-replied" } }),
      fromAmy("away", "2030-03-10T09:06:00", "休假內容庚", { subject: "自動回覆：我休假中" }),
      fromAmy("invite", "2030-03-10T09:07:00", "", {
        subject: "邀請內容辛",
        payload: {
          mimeType: "multipart/mixed",
          filename: "",
          headers: [],
          parts: [textPart("text/plain", "邀請內容辛"), textPart("text/calendar", "BEGIN:VCALENDAR")],
        },
      }),
      { id: "robot", at: "2030-03-10T09:08:00", from: "no-reply@mist.example", subject: "系統通知壬", text: "系統通知壬" },
      { id: "mine", at: "2030-03-10T09:09:00", from: "tom@qinghe.example", subject: "自己寄的癸", text: "自己寄的癸" },
    ];
    await context.contact([(await context.deal("系統品牌", "系統案")).brandId], "系統", "no-reply@mist.example");
    await context.contact([(await context.deal("自己品牌", "自己案")).brandId], "自己", "tom@qinghe.example");
    context.gmail.mails = [...noise, fromAmy("real", "2030-03-10T09:10:00", "真的那一封")];
    await context.connect();

    await context.read();

    // 陌生、系統、自己寄的只查 From 標頭，連內文都不下載；只有已核實回過信的寄件人才抓全文分類。
    expect([...context.gmail.gets()].sort()).toEqual(["auto", "away", "invite", "list", "promo", "real", "social", "spam"]);
    expect(context.gmail.metadataGets()).toContain("stranger");
    expect(context.gmail.metadataGets()).toContain("robot");
    expect(context.gmail.metadataGets()).toContain("mine");
    expect(await idsOf(context, dealId)).toEqual(["real"]);
    for (const needle of ["私事甲", "吃飯嗎甲", "someone@elsewhere", "內容乙", "內容丙", "內容丁", "內容戊", "內容己", "內容庚", "內容辛", "通知壬", "寄的癸"]) {
      expect(await storageContains(context.workspace, needle), needle).toBe(false);
    }
  });

  it("信件全文不落地、不進日誌：只留開頭 60 個字", async () => {
    const lines: string[] = [];
    vi.spyOn(console, "log").mockImplementation((line: string) => void lines.push(line));
    const { context, dealId } = await withCustomer();
    context.gmail.mails = [fromAmy("m1", "2030-03-10T09:00:00", `想再確認交期。\n${"內文很長".repeat(30)}尾段祕密字串`)];
    await context.connect();

    await context.read();

    expect([...((await context.mails(dealId))[0]?.excerpt ?? "")]).toHaveLength(60);
    expect(await storageContains(context.workspace, "尾段祕密字串")).toBe(false);
    expect(lines.join("\n")).not.toContain("尾段祕密字串");
    expect(lines.join("\n")).not.toContain("想再確認交期");
    expect(lines.join("\n")).not.toContain("amy@mist.example");
    vi.restoreAllMocks();
  });
});

describe("舊 PR #226 的九點", () => {
  it("1 讀到一半中斷 Gmail：馬上停，不再抓下一封、什麼都不寫", async () => {
    const { context, dealId } = await withCustomer();
    context.gmail.mails = [fromAmy("m1", "2030-03-10T09:00:00", "第一封"), fromAmy("m2", "2030-03-10T09:30:00", "第二封")];
    await context.connect();
    context.gmail.intercept = async (url) => {
      if (url.searchParams.get("format") !== "full") return null;
      context.gmail.intercept = null;
      await context.disconnect();
      return null;
    };

    await context.read();

    expect(context.gmail.gets()).toHaveLength(1);
    expect(await context.mails(dealId)).toEqual([]);
    const before = context.gmail.requests.length;
    await later(context);
    expect(context.gmail.requests).toHaveLength(before);
  });

  it("2 HTML 本文加一個純文字附件：附件內容不會被當成客戶原話", async () => {
    const { context, dealId } = await withCustomer();
    context.gmail.mails = [
      fromAmy("m1", "2030-03-10T09:00:00", "", {
        payload: {
          mimeType: "multipart/mixed",
          filename: "",
          headers: [],
          parts: [
            textPart("text/html", "<div>Tom 您好，</div><div>合約第三條想改。</div>"),
            textPart("text/plain", "附件裡的機器紀錄。", { filename: "log.txt" }),
          ],
        },
      }),
    ];
    await context.connect();

    await context.read();

    expect((await context.mails(dealId))[0]?.excerpt).toBe("Tom 您好， 合約第三條想改。");
    expect(await storageContains(context.workspace, "機器紀錄")).toBe(false);
  });

  it("3 同一個信箱供應商子網域的另一個人，不會被當成同一個客戶", async () => {
    const context = await mailSetup();
    const { brandId, dealId } = await context.deal("阿明麵店", "點餐系統");
    await context.contact([brandId], "阿明", "ming@ms1.hinet.net");
    await context.qualify("ming@ms1.hinet.net");
    context.gmail.mails = [
      { id: "other", at: "2030-03-10T09:00:00", from: "someone@ms1.hinet.net", subject: "別人", text: "別人的信" },
      { id: "ming", at: "2030-03-10T09:10:00", from: "ming@ms1.hinet.net", subject: "訂單", text: "我是阿明" },
    ];
    await context.connect();

    await context.read();

    expect(await idsOf(context, dealId)).toEqual(["ming"]);
  });

  it("4 帶填補字元的 base64url 內文照樣讀得到", async () => {
    const { context, dealId } = await withCustomer();
    const padded = base64Url("可以改到週五嗎謝謝a", true);
    expect(padded.endsWith("=")).toBe(true);
    context.gmail.mails = [
      fromAmy("m1", "2030-03-10T09:00:00", "", {
        subject: "",
        payload: { mimeType: "text/plain", filename: "", headers: [], body: { data: padded } },
      }),
    ];
    await context.connect();

    await context.read();

    expect((await context.mails(dealId))[0]?.excerpt).toBe("可以改到週五嗎謝謝a");
  });

  it.each([
    ["JSON 壞掉", () => new Response("{\"messages\":[", { status: 200 })],
    ["少了清單欄位", () => Response.json({})],
    ["清單裡不是信件", () => Response.json({ messages: "nope" })],
  ])("5 Gmail 回 200 但%s：不當成沒有更多信，下次照樣讀到", async (_name, broken) => {
    const { context, dealId } = await withCustomer();
    context.gmail.mails = [fromAmy("m1", "2030-03-08T09:00:00", "兩天前那一封")];
    await context.connect();
    context.gmail.intercept = (url) => {
      if ((url.searchParams.get("q") ?? "").includes("in:sent")) return null;
      context.gmail.intercept = null;
      return broken();
    };

    await context.read();
    expect(await context.mails(dealId)).toEqual([]);
    // 一天後再讀：時間窗沒有往前推，兩天前的信還在範圍裡。
    vi.setSystemTime(at("2030-03-11T10:00:00"));
    await context.read();

    expect(await idsOf(context, dealId)).toEqual(["m1"]);
  });

  it("6 翻頁記號失效：同一個時間窗從頭重來，後面的信讀得到", async () => {
    const { context, dealId } = await withCustomer();
    context.gmail.mails = [1, 2, 3].map((n) => fromAmy(`m${n}`, `2030-03-0${n}T09:00:00`, `第 ${n} 封`));
    context.gmail.pageSize = 1;
    await context.connect();
    // 第一個拿到的記號從此一直被 Gmail 拒絕。
    let dead = "";
    context.gmail.intercept = (url) => {
      const token = url.searchParams.get("pageToken");
      dead ||= token ?? "";
      return token !== null && token === dead ? Response.json({ error: {} }, { status: 400 }) : null;
    };

    for (let round = 0; round < 6; round += 1) await later(context);

    expect(await idsOf(context, dealId)).toEqual(["m1", "m2", "m3"]);
  });

  it("7 翻頁途中又來新信：每一封只抓一次、只記一筆", async () => {
    const { context, dealId } = await withCustomer();
    context.gmail.mails = [1, 2, 3].map((n) => fromAmy(`m${n}`, `2030-03-0${n}T09:00:00`, `第 ${n} 封`));
    context.gmail.pageSize = 2;
    await context.connect();
    await context.read();
    context.gmail.mails.push(fromAmy("m4", "2030-03-10T10:10:00", "剛到的"));

    for (let round = 0; round < 4; round += 1) await later(context);

    expect(await idsOf(context, dealId)).toEqual(["m1", "m2", "m3", "m4"]);
    expect([...context.gmail.gets()].sort()).toEqual(["m1", "m2", "m3", "m4"]);
  });

  it("8 第一次只往回讀 30 天；Gmail 多給了更舊的也不記", async () => {
    const { context, dealId } = await withCustomer();
    context.gmail.mails = [fromAmy("old", "2030-01-01T09:00:00", "很舊的那封"), fromAmy("new", "2030-03-01T09:00:00", "近的那封")];
    await context.connect();
    context.gmail.intercept = (url) =>
      url.pathname.endsWith("/messages")
        ? Response.json({ messages: [{ id: "old" }, { id: "new" }], resultSizeEstimate: 2 })
        : null;

    await context.read();

    const q = new URL(context.gmail.requests[0] ?? "", "https://gmail.test").searchParams.get("q") ?? "";
    expect(q).toContain(`after:${Date.parse("2030-02-08T10:00:00+08:00") / 1000} `);
    expect(await idsOf(context, dealId)).toEqual(["new"]);
    expect(await storageContains(context.workspace, "很舊的那封")).toBe(false);
  });

  it("9 等你決定的信 30 天到期自己刪，不用打開 App、授權過期了也一樣", async () => {
    const context = await mailSetup();
    const first = await context.deal("山霧美業", "會員系統");
    const second = await context.deal("晨光髮藝", "線上預約");
    await context.contact([first.brandId, second.brandId], "Amy", "amy@mist.example");
    await context.qualify("amy@mist.example");
    context.gmail.mails = [fromAmy("m1", "2030-03-10T09:00:00", "兩家都有我的名字。")];
    await context.connect();
    await context.read();
    // 選了哪一家才歸入：兩邊都還看不到。
    expect(await context.mails(first.dealId)).toEqual([]);
    expect(await context.mails(second.dealId)).toEqual([]);
    expect(await storageContains(context.workspace, "兩家都有我的名字")).toBe(true);
    context.gmail.revokedByUser = true;
    vi.setSystemTime(at("2030-03-10T12:00:00"));
    await context.read();
    expect(await context.alarmAt()).toBe(at("2030-04-09T09:00:00"));

    vi.setSystemTime(at("2030-04-09T09:00:01"));
    await context.read();

    expect(await storageContains(context.workspace, "兩家都有我的名字")).toBe(false);
  });
});

describe("接得上、不漏信", () => {
  it("讀到一半失敗：下次從沒讀完的那一封接著讀", async () => {
    const { context, dealId } = await withCustomer();
    context.gmail.mails = [fromAmy("m1", "2030-03-09T09:00:00", "先到"), fromAmy("m2", "2030-03-10T09:00:00", "後到")];
    await context.connect();
    context.gmail.intercept = (url) => (url.pathname.endsWith("/m1") ? new Response("boom", { status: 500 }) : null);
    await context.read();
    expect(await idsOf(context, dealId)).toEqual(["m2"]);
    context.gmail.intercept = null;

    await later(context);

    expect(await idsOf(context, dealId)).toEqual(["m1", "m2"]);
    expect(context.gmail.gets().filter((id) => id === "m2")).toHaveLength(1);
  });

  it("之後的新信接著讀進來", async () => {
    const { context, dealId } = await withCustomer();
    await context.connect();
    await context.read();
    context.gmail.mails = [fromAmy("m1", "2030-03-10T10:20:00", "剛寄的")];

    await later(context);

    expect(await idsOf(context, dealId)).toEqual(["m1"]);
  });
});

describe("Gmail 授權", () => {
  it("單一次 401 不算過期：換新權杖再讀一次", async () => {
    const { context, dealId } = await withCustomer();
    context.gmail.mails = [fromAmy("m1", "2030-03-10T09:00:00", "讀得到")];
    await context.connect();
    context.gmail.intercept = () => {
      context.gmail.intercept = null;
      return Response.json({ error: {} }, { status: 401 });
    };

    await context.read();

    expect(context.gmail.refreshes).toBe(1);
    expect(await idsOf(context, dealId)).toEqual(["m1"]);
    expect(await context.connectionState()).toBe("GMAIL_CONNECTION_STATE_CONNECTED");
  });

  it("授權被撤銷：停止讀信，狀態變成要重新連接，商機照常打開", async () => {
    const { context, dealId } = await withCustomer();
    await context.connect();
    context.gmail.mails = [fromAmy("m1", "2030-03-10T09:00:00", "讀不到")];
    context.gmail.revokedByUser = true;
    vi.setSystemTime(at("2030-03-10T12:00:00"));

    await context.read();

    expect(await context.connectionState()).toBe("GMAIL_CONNECTION_STATE_EXPIRED");
    expect(context.gmail.requests).toEqual([]);
    expect(await context.mails(dealId)).toEqual([]);
  });

  it("中斷連接：馬上停讀，從信裡讀來的全部刪掉，自己寫的紀錄留著", async () => {
    const { context, brandId, dealId } = await withCustomer();
    const other = await context.deal("晨光髮藝", "線上預約");
    await context.contact([brandId, other.brandId], "Bo", "bo@two.example");
    await call(context.app, "POST", `/v1/deals/${dealId}/notes`, {
      token: context.token,
      json: { mutation: context.mutation(dealId), text: "自己寫的拜訪紀錄", occurred_on: "2030-03-01" },
    });
    context.gmail.mails = [
      fromAmy("m1", "2030-03-10T09:00:00", "記進往來的那封"),
      { id: "both", at: "2030-03-10T09:05:00", from: "bo@two.example", subject: "兩家", text: "等你選的那封" },
    ];
    await context.connect();
    await context.read();
    expect(await idsOf(context, dealId)).toEqual(["m1"]);

    await context.disconnect();

    expect(await context.mails(dealId)).toEqual([]);
    expect(await storageContains(context.workspace, "記進往來的那封")).toBe(false);
    expect(await storageContains(context.workspace, "等你選的那封")).toBe(false);
    expect(await storageContains(context.workspace, "自己寫的拜訪紀錄")).toBe(true);
    expect((await context.snapshot(dealId)).deal.lastNoteOn).toBe("2030-03-01");
    const before = context.gmail.requests.length;
    context.gmail.mails.push(fromAmy("m2", "2030-03-10T10:10:00", "中斷後來的"));

    await later(context);

    expect(context.gmail.requests).toHaveLength(before);
    expect(await context.mails(dealId)).toEqual([]);
  });
});

describe("幾天沒有新往來", () => {
  it("來信也算往來：半夜整理看到的是最後那封信的日期", async () => {
    const { context, dealId } = await withCustomer();
    context.gmail.mails = [fromAmy("m1", "2030-03-09T18:00:00", "昨天的信")];
    await context.connect();
    const model = stubModel(() => [{ dealId, reason: "信之後沒下文", nextStep: "打給 Amy" }]);
    const gmail = context.gmail.fetch;
    const openkodo = globalThis.fetch;
    vi.stubGlobal("fetch", (input: RequestInfo | URL, init?: RequestInit) => {
      if (/googleapis\.com/.test(String(input))) return gmail(input, init);
      const body = String(init?.body ?? "");
      if (body.includes("isCustomer")) return gmail(input, init);
      return openkodo(input, init);
    });

    await call(context.app, "GET", "/v1/brief", { token: context.token });
    vi.setSystemTime(at("2030-03-11T06:30:05"));
    await context.read();

    expect(model.prompts[0]).toContain("最後一次往來：2030-03-09（2 天沒有新往來）");
    expect((await context.snapshot(dealId)).deal.lastNoteOn).toBe("2030-03-09");
    expect(await storageContains(context.workspace, "2030-03-09")).toBe(true);

    await context.disconnect();

    // 早報卡的依據欄也記過由信推出的日期。
    expect(await storageContains(context.workspace, "2030-03-09")).toBe(false);
  });
});

describe("帳號隔離", () => {
  it("同一個客戶信箱，甲讀到的信乙看不到", async () => {
    const first = await withCustomer();
    first.context.gmail.mails = [fromAmy("m1", "2030-03-10T09:00:00", "只有甲有")];
    await first.context.connect();
    await first.context.read();
    const second = await withCustomer();

    expect(await second.context.mails(second.dealId)).toEqual([]);
    expect((await call(second.context.app, "GET", `/v1/deals/${first.dealId}`, { token: second.context.token })).status).toBe(404);
    expect(await storageContains(second.context.workspace, "只有甲有")).toBe(false);
  });
});
