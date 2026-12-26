import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

import { mailSetup } from "./mail-support";
import { at } from "./morning-brief-support";
import { call } from "./support";

/** 票 #453 第 2 段：門鈴 API（只查圈內或疊合通知、短時間節流、不碰排程）與寄過信名單 API。 */

beforeEach(() => {
  vi.useFakeTimers({ toFake: ["Date"] });
  vi.setSystemTime(at("2030-03-11T10:00:00"));
});

afterEach(() => {
  vi.restoreAllMocks();
  vi.useRealTimers();
  vi.unstubAllGlobals();
});

interface DoorbellJson {
  checked?: boolean;
  read?: number;
}

interface CircleJson {
  emails?: string[];
  names?: string[];
}

describe("GET /v1/mails/circle", () => {
  it("回傳使用者寄過信的人；沒連或中斷 Gmail 後回空清單", async () => {
    const context = await mailSetup();
    const emptyBefore = await call<CircleJson>(context.app, "GET", "/v1/mails/circle", { token: context.token });
    expect(emptyBefore.status).toBe(200);
    expect(emptyBefore.body.emails ?? []).toEqual([]);

    context.gmail.mails = [
      {
        id: "sent_1",
        threadId: "th_1",
        at: "2030-03-11T09:30:00",
        from: "tom@qinghe.example",
        labels: ["SENT"],
        headers: { To: "林經理 <lin@mist.example>" },
      },
    ];
    await context.connect();
    await context.read();

    const circle = await call<CircleJson>(context.app, "GET", "/v1/mails/circle", { token: context.token });
    expect(circle.status).toBe(200);
    expect(circle.body.emails).toEqual(["lin@mist.example"]);
    expect(circle.body.names).toEqual(["林經理"]);

    await context.disconnect();
    const afterDisconnect = await call<CircleJson>(context.app, "GET", "/v1/mails/circle", { token: context.token });
    expect(afterDisconnect.body.emails ?? []).toEqual([]);
    expect(afterDisconnect.body.names ?? []).toEqual([]);
  });
});

describe("POST /v1/mails/doorbell", () => {
  it("不相干的人 0 次 Gmail 請求；名字或信箱對上就馬上查，不動固定排程", async () => {
    const context = await mailSetup();
    const mist = await context.deal("山霧美業", "會員系統");
    await context.contact([mist.brandId], "林經理", "lin@mist.example");
    await context.connect();
    await context.read();
    await context.qualify("lin@mist.example");
    const alarmBefore = await context.alarmAt();
    const requestsBefore = context.gmail.requests.length;

    const ignored = await call<DoorbellJson>(context.app, "POST", "/v1/mails/doorbell", {
      token: context.token,
      json: { email: "spam@ads.example", name: "廣告王" },
    });
    expect(ignored.status).toBe(200);
    expect(ignored.body.checked ?? false).toBe(false);
    expect(context.gmail.requests).toHaveLength(requestsBefore);

    context.gmail.mails = [
      { id: "m_bell_1", at: "2030-03-11T09:59:00", from: "林經理 <lin@mist.example>", text: "今天能對報價嗎？" },
    ];
    context.gmail.judge = () => ({ isCustomer: true, brandId: null, waitingForReply: true, summary: "問今天能否對報價" });

    const hit = await call<DoorbellJson>(context.app, "POST", "/v1/mails/doorbell", {
      token: context.token,
      json: { name: "林經理" },
    });
    expect(hit.status).toBe(200);
    expect(hit.body).toEqual({ checked: true, read: 1 });
    expect((await context.mails(mist.dealId)).map((mail) => mail.mailId)).toEqual(["m_bell_1"]);
    expect(await context.alarmAt()).toBe(alarmBefore);
  });

  it("疊合通知（stacked=true）只查圈內且 60 秒內節流只查一次", async () => {
    const context = await mailSetup();
    const mist = await context.deal("山霧美業", "會員系統");
    await context.contact([mist.brandId], "林經理", "lin@mist.example");
    await context.connect();
    await context.read();
    await context.qualify("lin@mist.example");

    context.gmail.mails = [
      { id: "m_stack_cust", at: "2030-03-11T09:59:00", from: "林經理 <lin@mist.example>", text: "報價收到沒？" },
      { id: "m_stack_spam", at: "2030-03-11T09:59:30", from: "促銷 <promo@shop.example>", text: "限時特賣" },
    ];
    context.gmail.judge = () => ({ isCustomer: true, brandId: null, waitingForReply: true, summary: "問報價進度" });

    const first = await call<DoorbellJson>(context.app, "POST", "/v1/mails/doorbell", {
      token: context.token,
      json: { stacked: true },
    });
    expect(first.status).toBe(200);
    expect(first.body).toEqual({ checked: true, read: 1 });
    expect((await context.mails(mist.dealId)).map((mail) => mail.mailId)).toEqual(["m_stack_cust"]);

    const requestsAfterFirst = context.gmail.requests.length;
    vi.setSystemTime(at("2030-03-11T10:00:30"));
    const throttled = await call<DoorbellJson>(context.app, "POST", "/v1/mails/doorbell", {
      token: context.token,
      json: { stacked: true },
    });
    expect(throttled.status).toBe(200);
    expect(throttled.body.checked ?? false).toBe(false);
    expect(context.gmail.requests).toHaveLength(requestsAfterFirst);
  });

  it("門鈴只觸發查證：單向寄信後另開新串不算回信；同串首封真正回覆要抓到且不重複提醒", async () => {
    const context = await mailSetup();
    const mist = await context.deal("山霧美業", "會員系統");
    context.gmail.mails = [
      { id: "sent_lin", threadId: "th_lin", at: "2030-03-11T09:30:00", from: "tom@qinghe.example", labels: ["SENT"], headers: { To: "林 <lin@mist.example>" } },
    ];
    await context.connect();
    await context.read();
    context.gmail.mails.push(
      { id: "one_way_new_thread", threadId: "th_new", at: "2030-03-11T09:58:00", from: "林 <lin@mist.example>", text: "新串主動詢價" },
      { id: "first_real_reply", threadId: "th_lin", at: "2030-03-11T09:59:00", from: "林 <lin@mist.example>", text: "同串真的回覆" },
    );
    context.gmail.judge = () => ({ isCustomer: true, brandId: mist.brandId, waitingForReply: true, summary: "問報價" });

    const hit = await call<DoorbellJson>(context.app, "POST", "/v1/mails/doorbell", {
      token: context.token,
      json: { email: "lin@mist.example", name: "林" },
    });
    expect(hit.status).toBe(200);
    expect(hit.body).toEqual({ checked: true, read: 1 });
    expect((await context.mails(mist.dealId)).map((mail) => mail.mailId)).toEqual(["first_real_reply"]);

    const replay = await call<DoorbellJson>(context.app, "POST", "/v1/mails/doorbell", {
      token: context.token,
      json: { email: "lin@mist.example", name: "林" },
    });
    expect(replay.body.read ?? 0).toBe(0);
    expect((await context.mails(mist.dealId)).map((mail) => mail.mailId)).toEqual(["first_real_reply"]);
  });

  it("同一則通知有兩位客戶、門鈴只帶排第一的信箱：後面那位剛回信也要查得到", async () => {
    const context = await mailSetup();
    const mist = await context.deal("山霧美業", "會員系統");
    await context.contact([mist.brandId], "Amy", "amy@mist.example");
    await context.contact([mist.brandId], "Bo", "bo@mist.example");
    await context.connect();
    await context.read();
    await context.qualify("bo@mist.example");

    // 門鈴帶的是排第一的 Amy，真正剛回信的是排第二的 Bo。
    context.gmail.mails = [
      { id: "m_bo_reply", at: "2030-03-11T09:59:00", from: "Bo <bo@mist.example>", text: "週三下午方便簽約嗎？" },
    ];
    context.gmail.judge = () => ({ isCustomer: true, brandId: null, waitingForReply: true, summary: "問週三能否簽約" });

    const hit = await call<DoorbellJson>(context.app, "POST", "/v1/mails/doorbell", {
      token: context.token,
      json: { email: "amy@mist.example", name: "Amy" },
    });
    expect(hit.status).toBe(200);
    expect(hit.body).toEqual({ checked: true, read: 1 });
    expect((await context.mails(mist.dealId)).map((mail) => mail.mailId)).toEqual(["m_bo_reply"]);
  });
});
