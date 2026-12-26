import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

import { mailSetup } from "./mail-support";
import { at } from "./morning-brief-support";
import { call } from "./support";

interface Snippet {
  readonly mailId: string;
  readonly excerpt?: string;
  readonly excerptIsSummary?: boolean;
}

beforeEach(() => {
  vi.useFakeTimers({ toFake: ["Date"] });
  vi.setSystemTime(at("2030-03-11T05:50:00"));
});

afterEach(() => {
  vi.restoreAllMocks();
  vi.useRealTimers();
  vi.unstubAllGlobals();
});

describe("票 #466：AI 沒寫出重點、退回信件開頭時，那是客戶原話", () => {
  it.each([
    ["空的重點", ""],
    ["重點只有網址", "https://mist.example/quote"],
  ])("%s：早報來信卡與商機往來都不標成 Missy 整理", async (_label, summary) => {
    const context = await mailSetup();
    const { brandId, dealId } = await context.deal("山霧美業", "會員系統");
    await context.contact([brandId], "Amy", "amy@mist.example");
    await context.connect();
    await context.read();
    await context.qualify("amy@mist.example");
    await context.qualify("chen@newshop.example");
    context.gmail.mails = [
      { id: "known", at: "2030-03-11T05:52:00", from: "Amy <amy@mist.example>", text: "請問報價可以分兩期付嗎？" },
      { id: "stranger", at: "2030-03-11T05:55:00", from: "陳店長 <chen@newshop.example>", text: "想問導入方案多少錢？" },
    ];
    context.gmail.judge = () => ({ isCustomer: true, brandId: null, waitingForReply: false, summary });
    vi.setSystemTime(at("2030-03-11T06:00:00"));
    await context.read();

    const brief = await call<{ pendingMails?: Snippet[] }>(context.app, "GET", "/v1/brief", { token: context.token });
    const pending = brief.body.pendingMails?.find((mail) => mail.mailId === "stranger");
    const record = ((await context.mails(dealId)) as Snippet[]).find((mail) => mail.mailId === "known");
    const shown = (mail: Snippet | undefined) => ({ excerpt: mail?.excerpt, isSummary: mail?.excerptIsSummary ?? false });

    expect({ pending: shown(pending), record: shown(record) }).toEqual({
      pending: { excerpt: "想問導入方案多少錢？", isSummary: false },
      record: { excerpt: "請問報價可以分兩期付嗎？", isSummary: false },
    });
  });
});
