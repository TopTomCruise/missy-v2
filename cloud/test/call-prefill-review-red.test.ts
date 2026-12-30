import { describe, expect, it } from "vitest";
import { env, runInDurableObject } from "cloudflare:test";

import { type SqlExecutor } from "../src/migrations";
import { expireTranscriptIfDue } from "../src/asyncTranscriptionStore";
import { createFakeProviders } from "../src/providers/index";
import { call, makeApp, tokenFor, uniqueWorkspace } from "./support";

function toBase64Url(value: string): string {
  const bytes = new TextEncoder().encode(value);
  let binary = "";
  for (const byte of bytes) binary += String.fromCharCode(byte);
  return btoa(binary).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/g, "");
}

describe("票 #541 審查紅燈：非同步排隊中的 LINE 通話在產生草稿前標為私人刪除", () => {
  it("私人刪除進行中的非同步 LINE 通話後，transcription_job.draft_context_json 必須立刻清掉暫存的 LINE 名稱", async () => {
    const secretLine = "小周私密本名LINE";
    const ws = uniqueWorkspace();
    const app = makeApp({ providers: createFakeProviders() });
    const token = await tokenFor(ws);
    const wav = new Uint8Array(64).fill(1);

    const put = await call(app, "PUT", "/v1/recordings/rec_541_priv_queue/segments/0", {
      token,
      raw: wav,
      headers: {
        "content-type": "audio/wav",
        "x-local-digest": "sha256_541_priv_queue",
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

    const del = await call(app, "POST", "/v1/recordings/rec_541_priv_queue/private-deletion", {
      token,
      json: {
        mutation: {
          workspaceId: ws,
          clientMutationId: "mut_541_priv_queue_del",
          entityId: "rec_541_priv_queue",
          baseRevision: "0",
        },
      },
    });
    expect(del.status).toBe(200);

    const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(ws));
    const remaining = await runInDurableObject(stub, (_instance, state) => {
      const sql = state.storage.sql as unknown as SqlExecutor;
      expireTranscriptIfDue(sql, "rec_541_priv_queue", "2027-01-05T00:00:00.000Z");
      const rows = sql
        .exec("SELECT draft_context_json FROM transcription_job WHERE recording_id = ?", "rec_541_priv_queue")
        .toArray() as { draft_context_json: string | null }[];
      return rows.map((r) => r.draft_context_json ?? "").join("\n");
    });
    expect(remaining).not.toContain(secretLine);
  });
});
