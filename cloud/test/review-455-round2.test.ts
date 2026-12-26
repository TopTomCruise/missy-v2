import { runInDurableObject } from "cloudflare:test";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

import type { SqlExecutor } from "../src/migrations";
import { mailSetup, type FakeMail } from "./mail-support";
import { at } from "./morning-brief-support";

beforeEach(() => {
  vi.useFakeTimers({ toFake: ["Date"] });
  vi.setSystemTime(at("2030-03-10T10:00:00"));
});

afterEach(() => {
  vi.restoreAllMocks();
  vi.useRealTimers();
  vi.unstubAllGlobals();
});

type Context = Awaited<ReturnType<typeof mailSetup>>;

const idsIn = async (context: Context, table: "mail_record" | "mail_pending") =>
  runInDurableObject(context.stub, (_instance, state) =>
    ((state.storage.sql as unknown as SqlExecutor).exec(`SELECT message_id FROM ${table} ORDER BY message_id`).toArray() as { message_id: string }[]).map(
      (row) => row.message_id,
    ),
  );

/** 照排好的鬧鐘一路響到 `until`（含）。 */
async function runAlarmsUntil(context: Context, until: string) {
  for (let guard = 0; guard < 120; guard += 1) {
    const next = await context.alarmAt();
    if (next === null || next > at(until)) break;
    vi.setSystemTime(Math.max(next, Date.now()));
    await context.read();
  }
  vi.setSystemTime(at(until));
}

async function withAmy() {
  const context = await mailSetup();
  const deal = await context.deal("山霧美業", "會員系統");
  await context.contact([deal.brandId], "Amy", "amy@mist.example");
  await context.qualify("amy@mist.example");
  return { context, ...deal };
}

/** 把讀信與模型秒數上限縮成十分之一；其他計時照舊。 */
function tenthSpeedLimits() {
  const real = globalThis.setTimeout;
  vi.spyOn(globalThis, "setTimeout").mockImplementation(((fn: () => void, ms?: number) =>
    real(fn, ms !== undefined && ms >= 5_000 ? ms / 10 : ms)) as typeof setTimeout);
  return (ms: number) => new Promise<void>((resolve) => real(resolve, ms / 10));
}

describe("PR #455 複審", () => {
  it("一頁以上的信、其中一封模型暫時答不出來：之後會補上，不漏", async () => {
    const { context } = await withAmy();
    context.gmail.mails = Array.from({ length: 30 }, (_, index): FakeMail => ({
      id: `m${String(index).padStart(2, "0")}`,
      at: `2030-03-09T10:${String(59 - index).padStart(2, "0")}:00`,
      from: "Amy <amy@mist.example>",
      text: `第 ${index} 封`,
    }));
    let failures = 1;
    context.gmail.judge = (user) => {
      if (user.includes("第 3 封") && failures > 0) {
        failures -= 1;
        return null;
      }
      return { isCustomer: true, brandId: null, waitingForReply: true, summary: "問報價" };
    };
    await context.connect();
    await runAlarmsUntil(context, "2030-03-12T19:00:00");

    expect(await idsIn(context, "mail_record")).toHaveLength(30);
  });

  it("模型要 11 秒才答完（真模型實測常見）：客戶來信當天記得下來", async () => {
    const { context } = await withAmy();
    const wait = tenthSpeedLimits();
    context.gmail.mails = [{ id: "slow", at: "2030-03-10T09:50:00", from: "Amy <amy@mist.example>", text: "請問報價？" }];
    // 真的 fetch 收到中止訊號會丟錯；假模型不會，這裡補上。
    vi.stubGlobal("fetch", (input: RequestInfo | URL, init?: RequestInit) =>
      Promise.race([
        context.gmail.fetch(input, init),
        new Promise<Response>((_resolve, reject) => {
          init?.signal?.addEventListener("abort", () => reject(new DOMException("aborted", "AbortError")), { once: true });
        }),
      ]),
    );
    context.gmail.judge = async () => {
      await wait(11_000);
      return { isCustomer: true, brandId: null, waitingForReply: true, summary: "問報價" };
    };
    await context.connect();
    await runAlarmsUntil(context, "2030-03-10T19:00:00");

    expect(await idsIn(context, "mail_record")).toEqual(["slow"]);
  });

  it("30 天寄出 300 封、Gmail 每次 0.1 秒：客戶來信當天還是讀得到", async () => {
    const { context } = await withAmy();
    const wait = tenthSpeedLimits();
    context.gmail.mails = [
      { id: "reply", at: "2030-03-10T09:50:00", from: "Amy <amy@mist.example>", text: "請問報價？" },
      ...Array.from({ length: 300 }, (_, index): FakeMail => ({
        id: `sent${index}`,
        at: `2030-03-0${1 + (index % 9)}T${String(8 + (Math.floor(index / 9) % 12)).padStart(2, "0")}:${String(index % 60).padStart(2, "0")}:00`,
        from: "tom@qinghe.example",
        labels: ["SENT"],
        headers: { To: `customer${index}@shop.example` },
      })),
    ];
    context.gmail.intercept = async () => {
      await wait(100);
      return null;
    };
    context.gmail.judge = () => ({ isCustomer: true, brandId: null, waitingForReply: true, summary: "問報價" });
    await context.connect();
    await runAlarmsUntil(context, "2030-03-10T19:00:00");

    expect(await idsIn(context, "mail_record")).toEqual(["reply"]);
  });
});

describe("探針", () => {
  it("最新兩封都答不出來：更早的客戶信照樣記下", async () => {
    const { context } = await withAmy();
    context.gmail.mails = [
      { id: "bad1", at: "2030-03-10T09:50:00", from: "Amy <amy@mist.example>", text: "怪信一" },
      { id: "bad2", at: "2030-03-10T09:45:00", from: "Amy <amy@mist.example>", text: "怪信二" },
      { id: "good", at: "2030-03-10T09:40:00", from: "Amy <amy@mist.example>", text: "請問報價？" },
    ];
    context.gmail.judge = (user) =>
      user.includes("怪信") ? null : { isCustomer: true, brandId: null, waitingForReply: true, summary: "問報價" };
    await context.connect();
    await runAlarmsUntil(context, "2030-03-12T19:00:00");

    expect(await idsIn(context, "mail_record")).toEqual(["bad1", "bad2", "good"]);
    const rows = await runInDurableObject(context.stub, (_instance, state) =>
      (state.storage.sql as unknown as SqlExecutor).exec("SELECT message_id, waiting, summary, excerpt FROM mail_record ORDER BY message_id").toArray(),
    );
    expect(rows).toEqual([
      { message_id: "bad1", waiting: 0, summary: "", excerpt: "怪信一" },
      { message_id: "bad2", waiting: 0, summary: "", excerpt: "怪信二" },
      { message_id: "good", waiting: 0, summary: "問報價", excerpt: "" },
    ]);
  });
});
