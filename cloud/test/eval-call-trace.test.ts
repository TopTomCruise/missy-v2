import { describe, expect, it } from "vitest";

import { makeCallTracer } from "../scripts/evalCallTrace.mjs";

/** 票 #510：評測的呼叫紀錄只用假回應驗證；這裡不呼叫模型。 */

const KEY = "test-key-not-real";

const sse = (...events: unknown[]) =>
  events.map((event) => `data: ${typeof event === "string" ? event : JSON.stringify(event)}\n\n`).join("");

const delta = (value: Record<string, unknown>, finish: string | null = null) => ({
  choices: [{ delta: value, finish_reason: finish }],
});

const request = (system: string): RequestInit => ({
  method: "POST",
  headers: { authorization: `Bearer ${KEY}` },
  body: JSON.stringify({ messages: [{ role: "system", content: system }] }),
});

async function traced(response: () => Response, system = "系統指示") {
  const tracer = makeCallTracer({ baseFetch: async () => response(), secrets: [KEY] });
  const received = await tracer.fetch("https://example.invalid/chat/completions", request(system));
  const text = await received.text().catch(() => null);
  return { text, records: tracer.drain() };
}

describe("評測呼叫紀錄", () => {
  it("串流中的 error 事件：記下代碼與訊息，內容原樣交給用戶端", async () => {
    const body = sse(delta({ reasoning_content: "想一下" }), { error: { code: "upstream_overloaded", message: `busy ${KEY}` } });
    const { text, records } = await traced(() => new Response(body));
    expect(text).toBe(body);
    expect(records).toHaveLength(1);
    expect(records[0]).toMatchObject({
      call: 1,
      status: 200,
      done: false,
      ending: "eof",
      sse_error: { code: "upstream_overloaded", message: "busy [已遮蔽]" },
      reasoning_chars: 3,
      content_chars: 0,
      last_events: ["reasoning", "error"],
    });
    expect(JSON.stringify(records)).not.toContain(KEY);
  });

  it("正常回應：字數、finish_reason、[DONE] 與用量", async () => {
    const body = sse(
      delta({ reasoning_content: "想" }),
      delta({ content: "{\"a\":" }),
      delta({ content: "1}" }, "stop"),
      { choices: [], usage: { prompt_tokens: 10, completion_tokens: 4, completion_tokens_details: { reasoning_tokens: 1 } } },
      "[DONE]",
    );
    const { records } = await traced(() => new Response(body));
    expect(records[0]).toMatchObject({
      done: true,
      finish_reason: "stop",
      reasoning_chars: 1,
      content_chars: 7,
      usage: { prompt_tokens: 10, completion_tokens: 4, reasoning_tokens: 1 },
      sse_error: null,
      json_valid: true,
      last_events: ["reasoning", "content×2", "finish:stop", "usage", "[DONE]"],
    });
  });

  it("HTTP 錯誤：狀態與錯誤代碼", async () => {
    const { records } = await traced(
      () => new Response(JSON.stringify({ error: { type: "server_error", message: "no capacity" } }), { status: 503 }),
    );
    expect(records[0]).toMatchObject({ status: 503, ending: "http_error", sse_error: { code: "server_error", message: "no capacity" } });
  });

  it("讀到一半連線斷掉：記下斷線代碼", async () => {
    const broken = () =>
      new Response(
        new ReadableStream({
          start(controller) {
            controller.enqueue(new TextEncoder().encode(sse(delta({ content: "半" }))));
          },
          pull(controller) {
            controller.error(Object.assign(new TypeError("terminated"), { cause: { code: "UND_ERR_SOCKET" } }));
          },
        }),
      );
    const { text, records } = await traced(broken);
    expect(text).toBeNull();
    expect(records[0]).toMatchObject({ ending: "read_error", error: "TypeError:UND_ERR_SOCKET", content_chars: 1, done: false });
  });

  it("有批次行的是重打或第二份，依送出順序編 2、3", async () => {
    const tracer = makeCallTracer({ baseFetch: async () => new Response(sse("[DONE]")), secrets: [] });
    for (const system of ["（批次 ab）\n系統指示", "系統指示", "（批次 cd）\n系統指示"]) {
      await (await tracer.fetch("https://example.invalid", request(system))).text();
    }
    expect(tracer.drain().map((record) => record.call)).toEqual([2, 1, 3]);
  });

  it("上限擋下、沒送出的請求另外標記", async () => {
    const tracer = makeCallTracer({
      baseFetch: async () => {
        throw new Error("eval_stopped:rate_limited_429");
      },
      secrets: [],
    });
    await expect(tracer.fetch("https://example.invalid", request("系統指示"))).rejects.toThrow("eval_stopped");
    expect(tracer.drain()[0]).toMatchObject({ ending: "not_sent", status: null });
  });

  it("用戶端丟著不讀的串流，秒數算到最後一段到達，不算到收尾", async () => {
    let clock = 0;
    const tracer = makeCallTracer({
      baseFetch: async () => new Response(new ReadableStream({ start: (c) => c.enqueue(new TextEncoder().encode(sse({ error: "x" }))) })),
      secrets: [],
      now: () => clock,
    });
    const reader = (await tracer.fetch("https://example.invalid", request("系統指示"))).body!.getReader();
    clock = 2_000;
    await reader.read();
    clock = 31_000;
    expect(tracer.drain()[0]).toMatchObject({ ending: "client_stopped_reading", end_s: 2 });
  });

  it("分析回應內容時丟錯，不影響用戶端收到的串流", async () => {
    const body = sse(delta({ content: "```json\n{}\n```" }, "stop"), "[DONE]");
    const tracer = makeCallTracer({
      baseFetch: async () => new Response(body),
      secrets: [],
      inspect: () => {
        throw new SyntaxError("not json");
      },
    });
    const text = await (await tracer.fetch("https://example.invalid", request("系統指示"))).text();
    expect(text).toBe(body);
    expect(tracer.drain()[0]).toMatchObject({ ending: "eof", done: true, json_valid: false, inspect_error: "SyntaxError" });
  });
});
