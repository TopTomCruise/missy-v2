import { DatabaseSync } from "node:sqlite";

import fc from "fast-check";
import { vi } from "vitest";

import { differs, oracleProperty, pass, type Observation } from "@tanstack/oracles";

import { GmailConnectionState } from "../../contract/gen/ts/missy/v2/gmail_pb.js";
import type { Env } from "../src/env";
import { sealGmailSecret } from "../src/gmail";
import { WorkspaceId } from "../src/ids";
import { runMailRead, type MailHost } from "../src/mailSync";
import { migrate, type SqlExecutor } from "../src/migrations";

/**
 * 背景讀信（票 #433）的 oracle。
 *
 * 參考模型只用票上的話：30 天內、寄件人是某一個品牌的聯絡人、不是廣告的信，每一封記一筆；
 * 兩個品牌的聯絡人先放著等使用者選；其他什麼都不留。中間任何一次 Gmail 失敗都不能讓它少一筆或多一筆。
 */

const NOW = Date.parse("2030-03-10T10:00:00+08:00");
const DAY = 86_400_000;
const WORKSPACE = WorkspaceId.trust("ws_goracle0001");
const SECRET = "oracle-gmail-encryption-key-0123456789abcdef";
const SENDERS = { one: "amy@mist.example", two: "bo@two.example", stranger: "someone@else.example" } as const;

interface Mail {
  readonly sender: keyof typeof SENDERS;
  readonly ageDays: number;
  readonly promo: boolean;
  /** 第幾輪讀信之前寄到。 */
  readonly arrives: number;
}

interface Plan {
  readonly mails: readonly Mail[];
  readonly pageSize: number;
  /** 第幾個 Gmail 請求要壞掉，壞成哪一種。 */
  readonly faults: readonly { readonly at: number; readonly kind: "boom" | "broken" | "unauthorized" | "page" }[];
}

const planArb: fc.Arbitrary<Plan> = fc.record({
  mails: fc.array(
    fc.record({
      sender: fc.constantFrom("one", "two", "stranger"),
      ageDays: fc.oneof(fc.integer({ min: 0, max: 28 }), fc.integer({ min: 32, max: 60 })),
      promo: fc.boolean(),
      arrives: fc.integer({ min: 0, max: 3 }),
    }),
    { maxLength: 8 },
  ),
  pageSize: fc.integer({ min: 1, max: 3 }),
  faults: fc.array(
    fc.record({ at: fc.integer({ min: 0, max: 20 }), kind: fc.constantFrom("boom", "broken", "unauthorized", "page") }),
    { maxLength: 6 },
  ),
});

interface Expectation {
  readonly recorded: readonly string[];
  readonly waiting: readonly string[];
  readonly queue: readonly string[];
}

/** 晚到的信收件時間是它寄到那一輪；一開始就在的照 ageDays。 */
const receivedMs = (mail: Mail): number => (mail.arrives === 0 ? NOW - mail.ageDays * DAY - 60_000 : NOW + (mail.arrives - 1) * 3_600_000 + 1_000);

function sqlite(): SqlExecutor {
  const db = new DatabaseSync(":memory:");
  return {
    exec(query: string, ...args: unknown[]) {
      const statement = db.prepare(query);
      const reads = /^\s*(SELECT|WITH|PRAGMA)/i.test(query);
      const rows = reads ? statement.all(...(args as never[])) : [];
      const written = reads ? 0 : Number(statement.run(...(args as never[])).changes);
      return {
        toArray: () => rows,
        one: () => {
          if (rows.length !== 1) throw new Error("不是剛好一列");
          return rows[0];
        },
        rowsWritten: written,
      };
    },
  } as unknown as SqlExecutor;
}

async function run(plan: Plan): Promise<Expectation> {
  const sql = sqlite();
  migrate(sql);
  const addContact = (id: string, email: string, brands: string[]): void => {
    sql.exec(
      "INSERT INTO contact (contact_id, name, email, email_norm, title, revision, state, created_at, updated_at) VALUES (?, ?, ?, ?, '', 1, 1, '', '')",
      id,
      id,
      email,
      email,
    );
    for (const brand of brands) sql.exec("INSERT INTO contact_brand (contact_id, brand_id) VALUES (?, ?)", id, brand);
  };
  addContact("amy", SENDERS.one, ["brand_a"]);
  addContact("bo", SENDERS.two, ["brand_a", "brand_b"]);

  const access = await sealGmailSecret({ secret: SECRET, workspaceId: WORKSPACE, purpose: "access", plaintext: "token" });
  const connection = {
    state: GmailConnectionState.CONNECTED,
    googleAccountEmail: "tom@qinghe.example",
    scopes: [],
    connectedAt: new Date(NOW).toISOString(),
    refreshTokenSealed: await sealGmailSecret({ secret: SECRET, workspaceId: WORKSPACE, purpose: "refresh", plaintext: "refresh" }),
    accessTokenSealed: access,
    accessTokenExpiresAt: new Date(NOW + 365 * DAY).toISOString(),
    clientMutationId: "cm_1",
  };
  const host: MailHost = {
    sql,
    transaction: (work) => work(),
    gmail: {
      connection: async () => connection,
      saveAccessToken: async () => true,
      markExpired: async () => false,
    },
    isCurrent: () => true,
    judge: async (input) => ({ ok: true, value: { isCustomer: input.contactBrandCount > 0, brandId: null, waitingForReply: false, summary: "" } }),
  };

  let round = 0;
  let requests = 0;
  let healthy = false;
  const present = (): [string, Mail][] => plan.mails.map((mail, index): [string, Mail] => [`m${index}`, mail]).filter(([, mail]) => mail.arrives <= round);
  vi.stubGlobal("fetch", async (input: string) => {
    const url = new URL(input);
    if (url.hostname === "oauth2.googleapis.com") return Response.json({ access_token: "token2", expires_in: 3600 });
    const fault = healthy ? undefined : plan.faults.find((entry) => entry.at === requests);
    requests += 1;
    if (fault?.kind === "boom") return new Response("boom", { status: 500 });
    if (fault?.kind === "broken") return Response.json({});
    if (fault?.kind === "unauthorized") return new Response("", { status: 401 });
    if (fault?.kind === "page" && url.searchParams.has("pageToken")) return new Response("", { status: 400 });
    const id = /\/messages\/(\w+)$/.exec(url.pathname)?.[1];
    if (id !== undefined) {
      const mail = plan.mails[Number(id.slice(1))];
      if (mail === undefined) return new Response("", { status: 404 });
      return Response.json({
        id,
        internalDate: String(receivedMs(mail)),
        labelIds: mail.promo ? ["CATEGORY_PROMOTIONS"] : ["INBOX"],
        payload: { mimeType: "text/plain", headers: [{ name: "From", value: SENDERS[mail.sender] }], body: {} },
      });
    }
    const q = url.searchParams.get("q") ?? "";
    if (/(?:^|\s)in:sent(?:\s|$)/.test(q)) return Response.json({ resultSizeEstimate: 0 });
    const after = Number(/after:(\d+)/.exec(q)?.[1]) * 1000;
    const before = Number(/before:(\d+)/.exec(q)?.[1]) * 1000;
    const matched = present()
      .filter(([, mail]) => receivedMs(mail) >= after && receivedMs(mail) < before)
      .sort(([, a], [, b]) => receivedMs(b) - receivedMs(a));
    const start = Number(url.searchParams.get("pageToken") ?? 0);
    const page = matched.slice(start, start + plan.pageSize);
    return Response.json({
      ...(page.length === 0 ? {} : { messages: page.map(([mailId]) => ({ id: mailId })) }),
      ...(start + plan.pageSize < matched.length ? { nextPageToken: String(start + plan.pageSize) } : {}),
      resultSizeEstimate: matched.length,
    });
  });

  const env = { GMAIL_TOKEN_ENCRYPTION_KEY: SECRET, GOOGLE_OAUTH_CLIENT_ID: "id", GOOGLE_OAUTH_CLIENT_SECRET: "secret" } as unknown as Env;
  // 信在前幾輪陸續寄到、Gmail 隨時可能壞；之後恢復正常，讀到收斂。
  for (round = 0; round < 4; round += 1) await runMailRead(env, WORKSPACE, host, NOW + round * 3_600_000 + 2_000);
  round = 3;
  healthy = true;
  for (let extra = 4; extra < 24; extra += 1) await runMailRead(env, WORKSPACE, host, NOW + extra * 3_600_000 + 2_000);
  vi.unstubAllGlobals();

  const ids = (table: string): string[] =>
    (sql.exec(`SELECT message_id FROM ${table} ORDER BY message_id`).toArray() as { message_id: string }[]).map((row) => row.message_id);
  return { recorded: ids("mail_record"), waiting: ids("mail_pending"), queue: ids("mail_queue") };
}

function observed(trace: ReadonlyArray<Observation>): unknown {
  const hit = trace.find((entry) => entry.checkpoint === "settled");
  if (!hit) throw new Error("缺少 settled 這一筆觀察");
  return hit.value;
}

oracleProperty<Plan, Expectation>({
  id: "mail.every-customer-letter-recorded-exactly-once",
  law: {
    statement:
      "For every 信件到達順序、分頁大小與 Gmail 失敗（500、壞掉的 200、401、翻頁記號一次失效），恢復正常後：30 天內、單一品牌聯絡人、非廣告的信各記一筆；兩個品牌的聯絡人各放一筆等使用者選；其他信什麼都不留。",
    authority: "票 #433「同一封信只處理一次；讀到一半失敗，下次接得上、不漏信」「不是客戶的信不留任何紀錄」。",
    limits: "不檢查中斷連接、寄件人解析與 MIME；晚到的信都在讀信之後幾小時內寄到。",
  },
  histories: { arbitrary: planArb, runs: 60, fixedSeeds: [1] },
  model(plan) {
    const keep = (sender: Mail["sender"]) =>
      plan.mails
        .map((mail, index) => ({ mail, id: `m${index}` }))
        .filter(({ mail }) => mail.sender === sender && !mail.promo && (mail.arrives > 0 || mail.ageDays < 30))
        .map(({ id }) => id)
        .sort();
    return { recorded: keep("one"), waiting: keep("two"), queue: [] };
  },
  async driver(plan, observe) {
    observe("settled", await run(plan));
  },
  check(_plan, trace, expected) {
    const actual = observed(trace);
    return (
      (JSON.stringify(actual) === JSON.stringify(expected)
        ? undefined
        : differs("settled", "讀到收斂後的紀錄與參考模型不一致", actual, expected, "少記、多記或放錯地方")) ?? pass
    );
  },
});
