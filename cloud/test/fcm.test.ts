import { describe, expect, it } from "vitest";

import type { Env } from "../src/env";
import { TraceId, WorkspaceId } from "../src/ids";
import { createFcmPushClient } from "../src/providers/fcm";

function base64(bytes: Uint8Array): string {
  let binary = "";
  for (const byte of bytes) binary += String.fromCharCode(byte);
  return btoa(binary);
}

async function serviceAccountJson(): Promise<string> {
  const pair = (await crypto.subtle.generateKey(
    { name: "RSASSA-PKCS1-v1_5", modulusLength: 2048, publicExponent: new Uint8Array([1, 0, 1]), hash: "SHA-256" },
    true,
    ["sign", "verify"],
  )) as CryptoKeyPair;
  const exported = await crypto.subtle.exportKey("pkcs8", pair.privateKey);
  if (!(exported instanceof ArrayBuffer)) throw new Error("測試金鑰不是 PKCS8 ArrayBuffer");
  const der = new Uint8Array(exported);
  const pem = `-----BEGIN PRIVATE KEY-----\n${base64(der).match(/.{1,64}/g)?.join("\n")}\n-----END PRIVATE KEY-----\n`;
  return JSON.stringify({
    project_id: "missy-test-project",
    client_email: "firebase-adminsdk@missy-test-project.iam.gserviceaccount.com",
    private_key: pem,
  });
}

interface SeenRequest {
  readonly url: string;
  readonly method: string;
  readonly headers: Headers;
  readonly body: string;
}

function fakeFcmFetch(
  replies: readonly { readonly status: number; readonly json?: unknown; readonly text?: string }[],
  seen: SeenRequest[],
): typeof fetch {
  let index = 0;
  return (async (input: RequestInfo | URL, init?: RequestInit) => {
    const request = input instanceof Request ? input : new Request(input, init);
    seen.push({
      url: request.url,
      method: request.method,
      headers: request.headers,
      body: await request.text(),
    });
    const reply = replies[Math.min(index, replies.length - 1)] ?? { status: 200 };
    index += 1;
    const body = reply.text ?? JSON.stringify(reply.json ?? {});
    return new Response(body, { status: reply.status, headers: { "content-type": "application/json" } });
  }) as typeof fetch;
}

const WORKSPACE = WorkspaceId.parse("ws_fcm")!;
const TRACE = TraceId.trust("trace_fcm_test");

describe("FCM HTTP v1 無內容門鈴 client（票 #487）", () => {
  it("未設定憑據就停用：不發任何外呼", async () => {
    const seen: SeenRequest[] = [];
    const client = createFcmPushClient({ FCM_SERVICE_ACCOUNT_JSON: "" } as unknown as Env, fakeFcmFetch([{ status: 200 }], seen));
    expect(client.configured).toBe(false);
    const outcome = await client.send({
      workspaceId: WORKSPACE,
      traceId: TRACE,
      token: "fcm_token_abc",
      signal: { event: "draft_ready", id: "rec_opaque_1" },
    });
    expect(outcome.ok).toBe(false);
    expect(seen).toEqual([]);
  });

  it("送出的 FCM 本文只有 data.event／data.id 與高優先權，沒有 notification 或任何內容欄位；access token 會快取", async () => {
    const seen: SeenRequest[] = [];
    const serviceAccount = await serviceAccountJson();
    const fetchImpl = fakeFcmFetch(
      [
        { status: 200, json: { access_token: "ya29.test-token", expires_in: 3600 } },
        { status: 200, json: { name: "projects/missy-test-project/messages/1" } },
        { status: 200, json: { name: "projects/missy-test-project/messages/2" } },
      ],
      seen,
    );
    const client = createFcmPushClient({ FCM_SERVICE_ACCOUNT_JSON: serviceAccount } as unknown as Env, fetchImpl);
    expect(client.configured).toBe(true);
    const input = {
      workspaceId: WORKSPACE,
      traceId: TRACE,
      token: "fcm_token_abc",
      signal: { event: "draft_ready" as const, id: "rec_opaque_1" },
    };
    expect(await client.send(input)).toEqual({ ok: true });
    expect(await client.send({ ...input, token: "fcm_token_def", signal: { event: "draft_ready", id: "rec_opaque_2" } })).toEqual({
      ok: true,
    });

    expect(seen).toHaveLength(3);
    expect(seen[0]?.url).toBe("https://oauth2.googleapis.com/token");
    expect(seen[0]?.method).toBe("POST");
    expect(seen[0]?.body).toContain("grant_type=urn:ietf:params:oauth:grant-type:jwt-bearer");
    expect(seen[1]?.url).toBe("https://fcm.googleapis.com/v1/projects/missy-test-project/messages:send");
    expect(seen[1]?.headers.get("authorization")).toBe("Bearer ya29.test-token");
    const firstBody = JSON.parse(seen[1]!.body) as Record<string, unknown>;
    const message = firstBody["message"] as Record<string, unknown>;
    expect(Object.keys(message).sort()).toEqual(["android", "data", "token"]);
    expect(message["token"]).toBe("fcm_token_abc");
    expect(message["data"]).toEqual({ event: "draft_ready", id: "rec_opaque_1" });
    expect(message["android"]).toEqual({ priority: "high" });
    expect("notification" in message).toBe(false);
    const serialized = seen[1]!.body;
    for (const forbidden of ["title", "body", "林經理", "晴禾", "摘要", "逐字稿"]) {
      expect(serialized).not.toContain(forbidden);
    }
    // 第二次送沿用快取的 access token，不再打一次 token 端點。
    expect(seen[2]?.url).toContain("/messages:send");
    expect(seen[2]?.headers.get("authorization")).toBe("Bearer ya29.test-token");
  });

  it("UNREGISTERED／404 標成失效權杖；429／5xx 標成可重試；轉址不跟隨", async () => {
    const serviceAccount = await serviceAccountJson();
    const replies = [
      { status: 200, json: { access_token: "ya29.test-token", expires_in: 3600 } },
      { status: 404, json: { error: { status: "NOT_FOUND", details: [{ errorCode: "UNREGISTERED" }] } } },
      { status: 503, json: { error: { status: "UNAVAILABLE" } } },
      { status: 302, text: "" },
    ];
    const seen: SeenRequest[] = [];
    const client = createFcmPushClient({ FCM_SERVICE_ACCOUNT_JSON: serviceAccount } as unknown as Env, fakeFcmFetch(replies, seen));
    const input = { workspaceId: WORKSPACE, traceId: TRACE, token: "fcm_token_abc", signal: { event: "draft_ready" as const, id: "rec_1" } };
    expect(await client.send(input)).toEqual({ ok: false, invalidToken: true, retryable: false });
    expect(await client.send(input)).toEqual({ ok: false, invalidToken: false, retryable: true });
    const redirect = await client.send(input);
    expect(redirect.ok).toBe(false);
    if (!redirect.ok) expect(redirect.retryable).toBe(false);
    expect(seen[3]?.url).toContain("/messages:send");
  });
});
