import { describe, expect, it, vi } from "vitest";
import { env, runInDurableObject } from "cloudflare:test";

import { migrate, SCHEMA_VERSION, type SqlExecutor } from "../src/migrations";
import { createFakeProviders } from "../src/providers/index";
import { FIXED_DRAFT_PLAN, type DraftRequest } from "../src/providers/llm";
import { runAsyncTranscription } from "../src/asyncTranscription";
import { call, makeApp, tokenFor, uniqueWorkspace } from "./support";

interface SuggestedCounterpartJson {
  name?: string;
  confidence?: string;
  options?: string[];
}

interface DraftJson {
  draftId: string;
  suggestedCounterpart?: SuggestedCounterpartJson;
  brandId: string;
  brandDisplayName: string;
}

function toBase64Url(value: string): string {
  const bytes = new TextEncoder().encode(value);
  let binary = "";
  for (const byte of bytes) binary += String.fromCharCode(byte);
  return btoa(binary).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/g, "");
}

function draftBody(overrides: Record<string, unknown> = {}) {
  return {
    brandId: "",
    transcript: [
      { speakerLabel: "講者 1", startMs: "0", endMs: "4000", text: "你好，我是晴禾選品的陳怡君。" },
      { speakerLabel: "講者 2", startMs: "4000", endMs: "8000", text: "陳小姐你好。" },
    ],
    startedAt: "2026-12-29T06:00:00Z",
    timezone: "Asia/Taipei",
    durationMs: "8000",
    segmentCount: 1,
    missingRanges: [],
    ...overrides,
  };
}

describe("票 #541：雲端草稿對方聯絡人預填與 LINE 名稱暫存隱私", () => {
  it("line_call 才把 LINE 名稱交給模型，回傳 suggestedCounterpart 且不落庫、不進回應、不進日誌", async () => {
    const seen: DraftRequest[] = [];
    const logs: string[] = [];
    const spy = vi.spyOn(console, "log").mockImplementation((msg: unknown) => {
      logs.push(String(msg));
    });
    try {
      const secretLine = "晴禾-陳怡君秘賴";
      const app = makeApp({
        providers: createFakeProviders({
          llm: {
            draft(req) {
              seen.push(req);
              return {
                ...FIXED_DRAFT_PLAN,
                suggestedCounterpart: { name: "陳怡君", confidence: "high" },
              };
            },
          },
        }),
      });
      const ws = uniqueWorkspace();
      const token = await tokenFor(ws);

      const lineRes = await call<DraftJson>(app, "POST", "/v1/recordings/rec_541_line_1/draft", {
        token,
        json: draftBody({ source: "DRAFT_SOURCE_LINE_CALL", counterpartLineName: secretLine }),
      });
      expect(lineRes.status).toBe(201);
      expect(seen).toHaveLength(1);
      expect(seen[0]?.counterpartLineName).toBe(secretLine);
      expect(lineRes.body.suggestedCounterpart).toEqual({
        name: "陳怡君",
        confidence: "COUNTERPART_CONFIDENCE_HIGH",
      });
      expect(JSON.stringify(lineRes.body)).not.toContain(secretLine);

      const fetched = await call<DraftJson>(app, "GET", `/v1/drafts/${lineRes.body.draftId}`, { token });
      expect(fetched.status).toBe(200);
      expect(fetched.body.suggestedCounterpart).toEqual({
        name: "陳怡君",
        confidence: "COUNTERPART_CONFIDENCE_HIGH",
      });
      expect(JSON.stringify(fetched.body)).not.toContain(secretLine);

      // 別的帳號看不到這份草稿與對方建議。
      const otherToken = await tokenFor(uniqueWorkspace());
      const denied = await call(app, "GET", `/v1/drafts/${lineRes.body.draftId}`, { token: otherToken });
      expect(denied.status).toBe(404);

      // 非 LINE 通話就算客戶端硬帶 counterpartLineName，也不交給模型。
      const phoneRes = await call<DraftJson>(app, "POST", "/v1/recordings/rec_541_phone_1/draft", {
        token,
        json: draftBody({ source: "DRAFT_SOURCE_PHONE_CALL", counterpartLineName: secretLine }),
      });
      expect(phoneRes.status).toBe(201);
      expect(seen[1]?.counterpartLineName).toBeUndefined();

      // 日誌不得包含 LINE 名稱。
      expect(logs.join("\n")).not.toContain(secretLine);

      // 資料庫任何欄位都不得留下 LINE 名稱。
      const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(ws));
      const leaked = await runInDurableObject(stub, (_instance, state) => {
        const sql = state.storage.sql as unknown as SqlExecutor;
        const rows = sql.exec("SELECT draft_id, payload_json FROM draft_suggested_counterpart").toArray() as { payload_json: string }[];
        return rows.some((row) => row.payload_json.includes(secretLine));
      });
      expect(leaked).toBe(false);
    } finally {
      spy.mockRestore();
    }
  });

  it("私人通話不存 suggestedCounterpart，舊版 App（不帶新欄位）維持原樣", async () => {
    const app = makeApp({
      providers: createFakeProviders({
        llm: {
          draft(req) {
            if (req.traceId !== undefined && req.source === "line_call") {
              return {
                ...FIXED_DRAFT_PLAN,
                isBusiness: false,
                suggestedCounterpart: { name: "家人", confidence: "high" },
              };
            }
            return FIXED_DRAFT_PLAN;
          },
        },
      }),
    });
    const ws = uniqueWorkspace();
    const token = await tokenFor(ws);

    const privRes = await call<DraftJson>(app, "POST", "/v1/recordings/rec_541_priv_1/draft", {
      token,
      json: draftBody({ source: "DRAFT_SOURCE_LINE_CALL" }),
    });
    expect(privRes.status).toBe(201);
    expect(privRes.body.suggestedCounterpart).toBeUndefined();

    const oldRes = await call<DraftJson>(app, "POST", "/v1/recordings/rec_541_old_1/draft", {
      token,
      json: draftBody(),
    });
    expect(oldRes.status).toBe(201);
    expect(oldRes.body.suggestedCounterpart).toBeUndefined();
  });

  it("非同步上傳暫存 LINE 名稱於 draft_context_json，整理成功或失敗／過期後清掉", async () => {
    const secretLine = "小周私密顯示名";
    const ws = uniqueWorkspace();
    const app = makeApp({ providers: createFakeProviders() });
    const token = await tokenFor(ws);
    const wav = new Uint8Array(64).fill(1);
    const put = await call(app, "PUT", "/v1/recordings/rec_541_async_1/segments/0", {
      token,
      raw: wav,
      headers: {
        "content-type": "audio/wav",
        "x-local-digest": "sha256_541_async_1",
        "x-segment-start-ms": "0",
        "x-segment-end-ms": "5000",
        "x-recording-started-at": String(Date.parse("2026-12-29T06:00:00Z")),
        "x-timezone": "Asia/Taipei",
        "x-duration-ms": "5000",
        "x-segment-count": "1",
        "x-recording-source": "line_call",
        "x-line-name": toBase64Url(secretLine),
      },
    });
    expect(put.status).toBe(202);

    const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(ws));
    const queued = await runInDurableObject(stub, (_instance, state) => {
      const sql = state.storage.sql as unknown as SqlExecutor;
      const row = sql.exec("SELECT draft_context_json FROM transcription_job WHERE recording_id = ?", "rec_541_async_1").one() as { draft_context_json: string };
      return JSON.parse(row.draft_context_json) as { counterpartLineName?: string };
    });
    expect(queued.counterpartLineName).toBe(secretLine);

    // 模擬整理失敗（空白逐字稿）→ 必須清掉暫存的 counterpartLineName。
    await runInDurableObject(stub, async (_instance, state) => {
      const sql = state.storage.sql as unknown as SqlExecutor;
      sql.exec("DELETE FROM async_transcription_job WHERE recording_id = ?", "rec_541_async_1");
      sql.exec("UPDATE segment SET state = 3 WHERE recording_id = ?", "rec_541_async_1");
      sql.exec(
        "INSERT INTO pending_transcript (recording_id, idx, text, segments_json, created_at, expires_at) VALUES (?, 0, '', '[]', ?, ?)",
        "rec_541_async_1",
        "2026-12-29T06:00:00.000Z",
        "2026-12-30T06:00:00.000Z",
      );
      await runAsyncTranscription({
        sql,
        workspaceId: ws as never,
        env,
        nowMs: Date.parse("2026-12-29T06:01:00.000Z"),
        providers: createFakeProviders(),
        transaction: (work) => state.storage.transactionSync(work),
        makeContext: () => { throw new Error("not used"); },
        brandCandidates: async () => [],
        dealCandidates: async () => [],
        contactCandidates: async () => [],
        createDraft: async () => { throw new Error("not used"); },
      });
    });

    const afterFail = await runInDurableObject(stub, (_instance, state) => {
      const sql = state.storage.sql as unknown as SqlExecutor;
      const row = sql.exec("SELECT draft_context_json FROM transcription_job WHERE recording_id = ?", "rec_541_async_1").one() as { draft_context_json: string | null };
      return row.draft_context_json;
    });
    expect(afterFail ?? "").not.toContain(secretLine);
  });

  it("私人刪除會一併刪掉 draft_suggested_counterpart，遷移從 v40 升到最新版本可重跑", async () => {
    const app = makeApp({
      providers: createFakeProviders({
        llm: {
          plan: {
            ...FIXED_DRAFT_PLAN,
            suggestedCounterpart: { name: "陳怡君", confidence: "high" },
          },
        },
      }),
    });
    const ws = uniqueWorkspace();
    const token = await tokenFor(ws);
    const created = await call<DraftJson>(app, "POST", "/v1/recordings/rec_541_del_1/draft", {
      token,
      json: draftBody({ source: "DRAFT_SOURCE_PHONE_CALL" }),
    });
    expect(created.status).toBe(201);
    const draftId = created.body.draftId;

    const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(ws));
    const before = await runInDurableObject(stub, (_instance, state) => {
      const sql = state.storage.sql as unknown as SqlExecutor;
      return sql.exec("SELECT COUNT(*) AS n FROM draft_suggested_counterpart WHERE draft_id = ?", draftId).one() as { n: number };
    });
    expect(before.n).toBe(1);

    const del = await call(app, "POST", "/v1/recordings/rec_541_del_1/draft-deletion", {
      token,
      json: {
        mutation: { workspaceId: ws, clientMutationId: "mut_541_del", entityId: "rec_541_del_1", baseRevision: "0" },
        scope: "DRAFT_DELETION_SCOPE_DRAFT_ONLY",
      },
    });
    expect(del.status).toBe(200);

    const after = await runInDurableObject(stub, (_instance, state) => {
      const sql = state.storage.sql as unknown as SqlExecutor;
      return sql.exec("SELECT COUNT(*) AS n FROM draft_suggested_counterpart WHERE draft_id = ?", draftId).one() as { n: number };
    });
    expect(after.n).toBe(0);

    // 遷移冪等驗證
    const check = await runInDurableObject(stub, (_instance, state) => {
      const sql = state.storage.sql as unknown as SqlExecutor;
      const v = migrate(sql, SCHEMA_VERSION);
      const rerun = migrate(sql, SCHEMA_VERSION);
      return { v, rerun };
    });
    expect(check.v).toBe(SCHEMA_VERSION);
    expect(check.rerun).toBe(SCHEMA_VERSION);
  });
});
