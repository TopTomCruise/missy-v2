import { env, runInDurableObject } from "cloudflare:test";
import { describe, expect, it, vi } from "vitest";

import { createFakeProviders } from "../src/providers/index";
import { createSonioxSttClient } from "../src/providers/stt";
import { whitelistedSpecs, ZdrEndpoint } from "../src/providers/zdr";
import { mergeSttHints, rankSttNameHints } from "../src/sttHints";
import { UNNAMED_BRAND_DISPLAY_NAME } from "../src/brands";
import { makeApp, call, runWorkspaceAlarm, storageContains, tokenFor, uniqueWorkspace } from "./support";

const API_KEY = "soniox_fake_test_key";
const RECORDING = "rec_stt_hints_577";

function termsHeader(terms: { original: string; replacement: string }[]): string {
  const bytes = new TextEncoder().encode(JSON.stringify({ terms }));
  let binary = "";
  for (const byte of bytes) binary += String.fromCharCode(byte);
  return btoa(binary).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/g, "");
}

function fakeSonioxFetch() {
  const captured: { path: string; method: string; body: string }[] = [];
  const fetchImpl: typeof fetch = async (input, init) => {
    const url = new URL(typeof input === "string" ? input : input instanceof URL ? input.href : input.url);
    const method = init?.method ?? "GET";
    const body = typeof init?.body === "string" ? init.body : "";
    captured.push({ path: url.pathname, method, body });
    if (method === "POST" && url.pathname === "/v1/files") {
      return new Response(JSON.stringify({ id: "file_hints_1" }), { status: 201, headers: { "content-type": "application/json" } });
    }
    if (method === "POST" && url.pathname === "/v1/transcriptions") {
      return new Response(JSON.stringify({ id: "tr_hints_1", status: "queued" }), { status: 201, headers: { "content-type": "application/json" } });
    }
    if (method === "GET" && url.pathname === "/v1/transcriptions/tr_hints_1") {
      return new Response(JSON.stringify({ id: "tr_hints_1", status: "completed", audio_duration_ms: 1000 }), {
        status: 200,
        headers: { "content-type": "application/json" },
      });
    }
    if (method === "GET" && url.pathname === "/v1/transcriptions/tr_hints_1/transcript") {
      return new Response(JSON.stringify({ text: "測試逐字稿", tokens: [{ text: "測試逐字稿", start_ms: 0, end_ms: 1000, speaker: "1" }] }), {
        status: 200,
        headers: { "content-type": "application/json" },
      });
    }
    if (method === "DELETE") return new Response(null, { status: 204 });
    return new Response("not found", { status: 404 });
  };
  return { fetchImpl, captured };
}

function sonioxEndpoint(): ZdrEndpoint {
  const spec = whitelistedSpecs().find((candidate) => candidate.kind === "stt");
  if (!spec) throw new Error("白名單缺少 STT");
  return ZdrEndpoint.approve(spec);
}

function appWithSoniox(fetchImpl: typeof fetch) {
  const fake = createFakeProviders();
  return makeApp({
    providers: {
      stt: createSonioxSttClient(sonioxEndpoint(), { apiKey: API_KEY, fetch: fetchImpl, pollIntervalMs: 1, retryDelayMs: 1 }),
      llm: fake.llm,
      judgement: fake.judgement,
    },
  });
}

describe("票 #577 第 1 點：語音辨識前帶入帳號品牌與聯絡人名字當提示", () => {
  it("記住的詞排最前面，其次依最近往來排序，超過 200 個時保留最近的", () => {
    const remembered = Array.from({ length: 195 }, (_, i) => `詞${i}`);
    const ranked = rankSttNameHints([
      { name: "舊品牌", kind: "brand", lastContact: "2026-01-01", updatedAt: "2026-01-01T00:00:00Z" },
      { name: "沒往來品牌", kind: "brand", lastContact: "", updatedAt: "2026-12-30T00:00:00Z" },
      { name: "王大明", kind: "contact", lastContact: "2026-12-29", updatedAt: "2026-12-20T00:00:00Z" },
      { name: "晴禾選品", kind: "brand", lastContact: "2026-12-29", updatedAt: "2026-12-01T00:00:00Z" },
      { name: "陳小姐", kind: "contact", lastContact: "2026-12-28", updatedAt: "2026-12-28T00:00:00Z" },
      { name: "星河咖啡", kind: "brand", lastContact: "2026-12-27", updatedAt: "2026-12-27T00:00:00Z" },
      { name: "李經理", kind: "contact", lastContact: "2026-12-26", updatedAt: "2026-12-26T00:00:00Z" },
      { name: "更舊聯絡人", kind: "contact", lastContact: "2025-12-01", updatedAt: "2025-12-01T00:00:00Z" },
    ]);
    expect(ranked.slice(0, 5)).toEqual(["晴禾選品", "王大明", "陳小姐", "星河咖啡", "李經理"]);

    const merged = mergeSttHints(remembered, ranked);
    expect(merged).toHaveLength(200);
    expect(merged.slice(0, 195)).toEqual(remembered);
    expect(merged.slice(195)).toEqual(["晴禾選品", "王大明", "陳小姐", "星河咖啡", "李經理"]);
  });

  it("過濾未命名品牌、空白、Email、電話號碼、過長與控制字元，保留正常含數字品牌", () => {
    const merged = mergeSttHints(
      ["91APP", "晴禾選品"],
      [
        UNNAMED_BRAND_DISPLAY_NAME,
        "",
        "   ",
        "alice@example.com",
        "聯絡 alice@example.com",
        "0912-345-678",
        "+886 912 345 678",
        "(02)2345-6789",
        "換行\n名字",
        "晴禾選品",
        "50嵐",
        "3M",
        "陳怡君",
      ],
    );
    expect(merged).toEqual(["91APP", "晴禾選品", "50嵐", "3M", "陳怡君"]);
  });

  it("上傳分段送給 Soniox 的 context.terms 含帳號品牌與聯絡人名字，不含 Email／職稱／別帳號資料／日誌", async () => {
    const wsA = uniqueWorkspace();
    const wsB = uniqueWorkspace();
    const tokenA = await tokenFor(wsA);
    const tokenB = await tokenFor(wsB);

    const upstream = fakeSonioxFetch();
    const app = appWithSoniox(upstream.fetchImpl);
    // 先在 A 與 B 建立品牌與聯絡人（直接寫進各自 DO，避免依賴假 STT override）。
    const stubA = env.WORKSPACE.get(env.WORKSPACE.idFromName(wsA));
    const stubB = env.WORKSPACE.get(env.WORKSPACE.idFromName(wsB));
    await runInDurableObject(stubA, (_instance, state) => {
      state.storage.sql.exec(
        "INSERT OR REPLACE INTO brand (brand_id, display_name, revision, created_at, updated_at, listed) VALUES ('brand_a_old', '舊時代貿易', 1, '2026-01-01T00:00:00Z', '2026-01-01T00:00:00Z', 1)",
      );
      state.storage.sql.exec(
        "INSERT OR REPLACE INTO brand (brand_id, display_name, revision, created_at, updated_at, listed) VALUES ('brand_a_recent', '晴禾選品', 1, '2026-06-01T00:00:00Z', '2026-06-01T00:00:00Z', 1)",
      );
      state.storage.sql.exec(
        "INSERT OR REPLACE INTO brand (brand_id, display_name, revision, created_at, updated_at, listed) VALUES ('brand_a_unnamed', ?, 1, '2026-12-29T00:00:00Z', '2026-12-29T00:00:00Z', 0)",
        UNNAMED_BRAND_DISPLAY_NAME,
      );
      state.storage.sql.exec(
        "INSERT OR REPLACE INTO mail_record (message_id, brand_id, deal_id, sender_email, sender_name, received_ms, day, excerpt) VALUES ('mail_recent', 'brand_a_recent', 'deal_a_recent', 'lin.secret@example.com', '林怡君', 1798506000000, '2026-12-29', '主旨')",
      );
      state.storage.sql.exec(
        "INSERT OR REPLACE INTO contact (contact_id, name, email, email_norm, title, state, revision, created_at, updated_at) VALUES ('ct_a_1', '林怡君', 'lin.secret@example.com', 'lin.secret@example.com', '採購總監', 1, 1, '2026-12-28T00:00:00Z', '2026-12-28T00:00:00Z')",
      );
      state.storage.sql.exec(
        "INSERT OR REPLACE INTO contact_brand (contact_id, brand_id) VALUES ('ct_a_1', 'brand_a_recent')",
      );
      state.storage.sql.exec(
        "INSERT OR REPLACE INTO contact (contact_id, name, email, email_norm, title, state, revision, created_at, updated_at) VALUES ('ct_a_email_only', '', 'only.email@example.com', 'only.email@example.com', '秘密職稱', 1, 1, '2026-12-29T00:00:00Z', '2026-12-29T00:00:00Z')",
      );
      state.storage.sql.exec(
        "INSERT OR REPLACE INTO contact (contact_id, name, email, email_norm, title, state, revision, created_at, updated_at) VALUES ('ct_a_deleted', '已刪除的人', 'gone@example.com', 'gone@example.com', '', 2, 2, '2026-12-29T00:00:00Z', '2026-12-29T00:00:00Z')",
      );
    });
    await runInDurableObject(stubB, (_instance, state) => {
      state.storage.sql.exec(
        "INSERT OR REPLACE INTO brand (brand_id, display_name, revision, created_at, updated_at, listed) VALUES ('brand_b_secret', '別家機密品牌', 1, '2026-12-29T00:00:00Z', '2026-12-29T00:00:00Z', 1)",
      );
      state.storage.sql.exec(
        "INSERT OR REPLACE INTO contact (contact_id, name, email, email_norm, title, state, revision, created_at, updated_at) VALUES ('ct_b_secret', '別家機密聯絡人', 'other@example.com', 'other@example.com', '', 1, 1, '2026-12-29T00:00:00Z', '2026-12-29T00:00:00Z')",
      );
    });

    const logs: string[] = [];
    const spy = vi.spyOn(console, "log").mockImplementation((line: unknown) => {
      logs.push(String(line));
    });
    let uploaded;
    try {
      uploaded = await call(app, "PUT", `/v1/recordings/${RECORDING}/segments/0`, {
        token: tokenA,
        raw: new Uint8Array([1, 2, 3]),
        headers: {
          "x-recording-started-at": "1797000000000",
          "x-local-digest": "sha256_hints_577",
          "x-segment-start-ms": "0",
          "x-segment-end-ms": "60000",
          "x-remembered-terms": termsHeader([{ original: "九一APP", replacement: "91APP" }]),
        },
      });
    } finally {
      spy.mockRestore();
    }
    expect(uploaded.status).toBe(202);
    const created = upstream.captured.find((req) => req.method === "POST" && req.path === "/v1/transcriptions");
    expect(created).toBeDefined();
    const body = JSON.parse(created?.body ?? "{}") as { context?: { terms?: string[] } };
    expect(body.context?.terms).toEqual(["91APP", "晴禾選品", "林怡君", "舊時代貿易"]);
    expect(body.context?.terms).not.toContain("lin.secret@example.com");
    expect(body.context?.terms).not.toContain("only.email@example.com");
    expect(body.context?.terms).not.toContain("採購總監");
    expect(body.context?.terms).not.toContain("秘密職稱");
    expect(body.context?.terms).not.toContain("已刪除的人");
    expect(body.context?.terms).not.toContain("別家機密品牌");
    expect(body.context?.terms).not.toContain("別家機密聯絡人");
    expect(body.context?.terms).not.toContain(UNNAMED_BRAND_DISPLAY_NAME);

    // 不進日誌
    const logText = logs.join("\n");
    expect(logText).not.toContain("晴禾選品");
    expect(logText).not.toContain("林怡君");
    expect(logText).not.toContain("91APP");
    expect(logText).not.toContain("lin.secret@example.com");
    expect(logText).not.toContain(API_KEY);

    // B 上傳看不到 A 的名字
    upstream.captured.length = 0;
    const uploadedB = await call(app, "PUT", `/v1/recordings/rec_hints_b/segments/0`, {
      token: tokenB,
      raw: new Uint8Array([4, 5, 6]),
      headers: {
        "x-recording-started-at": "1797000000000",
        "x-local-digest": "sha256_hints_b",
        "x-segment-start-ms": "0",
        "x-segment-end-ms": "60000",
      },
    });
    expect(uploadedB.status).toBe(202);
    const createdB = upstream.captured.find((req) => req.method === "POST" && req.path === "/v1/transcriptions");
    const bodyB = JSON.parse(createdB?.body ?? "{}") as { context?: { terms?: string[] } };
    expect(bodyB.context?.terms).toEqual(["別家機密品牌", "別家機密聯絡人"]);
    expect(bodyB.context?.terms).not.toContain("晴禾選品");
    expect(bodyB.context?.terms).not.toContain("林怡君");

    // 雲端不會把記住的詞存進 DO
    expect(await storageContains(wsA, "91APP")).toBe(false);
    await runWorkspaceAlarm(wsA);
  });

  it("舊版同步上傳路徑也會帶入帳號品牌與聯絡人名字當提示", async () => {
    const ws = uniqueWorkspace();
    const token = await tokenFor(ws);
    const upstream = fakeSonioxFetch();
    const app = appWithSoniox(upstream.fetchImpl);
    const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(ws));
    await runInDurableObject(stub, (_instance, state) => {
      state.storage.sql.exec(
        "INSERT OR REPLACE INTO brand (brand_id, display_name, revision, created_at, updated_at, listed) VALUES ('brand_leg', '山嵐茶業', 1, '2026-12-01T00:00:00Z', '2026-12-01T00:00:00Z', 1)",
      );
      state.storage.sql.exec(
        "INSERT OR REPLACE INTO contact (contact_id, name, email, email_norm, title, state, revision, created_at, updated_at) VALUES ('ct_leg', '王大明', 'wang@example.com', 'wang@example.com', '經理', 1, 1, '2026-12-01T00:00:00Z', '2026-12-01T00:00:00Z')",
      );
    });
    const res = await call(app, "PUT", `/v1/recordings/rec_legacy_hints/segments/0`, {
      token,
      raw: new Uint8Array([7, 8, 9]),
      headers: {
        "x-local-digest": "sha256_legacy_hints",
        "x-segment-start-ms": "0",
        "x-segment-end-ms": "60000",
        "x-remembered-terms": termsHeader([{ original: "歐卡", replacement: "Ocard" }]),
      },
    });
    expect(res.status).toBe(200);
    const created = upstream.captured.find((req) => req.method === "POST" && req.path === "/v1/transcriptions");
    const body = JSON.parse(created?.body ?? "{}") as { context?: { terms?: string[] } };
    expect(body.context?.terms).toEqual(["Ocard", "山嵐茶業", "王大明"]);
  });
});
