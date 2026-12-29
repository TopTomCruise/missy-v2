/**
 * 票 #510：評測用的模型呼叫紀錄。包在 fetch 外面旁路看串流，內容原樣交給用戶端。
 * 只記代碼、數字與上游的錯誤訊息；不記標頭、金鑰、提示詞或回應內容。
 */
const LAST_EVENTS = 8;
const MESSAGE_LIMIT = 300;

const asObject = (value) => (typeof value === "object" && value !== null && !Array.isArray(value) ? value : null);
const parseJson = (text) => {
  try {
    return JSON.parse(text);
  } catch {
    return undefined;
  }
};

function errorCode(error) {
  const cause = error?.cause?.code;
  return `${error?.name ?? "Error"}${cause ? `:${cause}` : ""}`;
}

/** 回應內容只留下「能不能解析」這類判斷結果。 */
function contentFacts(content) {
  if (content.length === 0) return { json_valid: null };
  try {
    const value = asObject(JSON.parse(content));
    return { json_valid: true, ack_present: typeof value?.["ack"] === "string" };
  } catch (error) {
    const position = /position (\d+)/.exec(String(error));
    return { json_valid: false, json_error_pos: position === null ? null : Number(position[1]), ends_with_brace: content.trimEnd().endsWith("}") };
  }
}

export function makeCallTracer({ baseFetch, secrets, inspect = () => ({}), now = () => performance.now() }) {
  let calls = [];
  let retries = 0;

  const scrub = (text) =>
    secrets.reduce((out, secret) => (secret.length === 0 ? out : out.split(secret).join("[已遮蔽]")), String(text)).slice(0, MESSAGE_LIMIT);

  const errorOf = (raw) => {
    if (raw === undefined || raw === null) return null;
    const error = asObject(raw);
    if (error === null) return { code: null, message: scrub(raw) };
    const code = error["code"] ?? error["type"] ?? null;
    return { code: code === null ? null : scrub(code), message: scrub(error["message"] ?? "") };
  };

  function open(init) {
    const system = parseJson(init?.body ?? "")?.messages?.[0]?.content ?? "";
    const startedAt = now();
    const seconds = () => Math.round((now() - startedAt) / 100) / 10;
    const record = {
      call: system.startsWith("（批次") ? 2 + retries++ : 1,
      status: null,
      headers_s: null,
      end_s: null,
      ending: "open",
      error: null,
      sse_error: null,
      done: false,
      finish_reason: null,
      reasoning_chars: 0,
      content_chars: 0,
      delta_keys: [],
      last_events: [],
      usage: null,
      chunks: 0,
      max_gap_s: 0,
      comment_lines: 0,
      bad_events: 0,
    };
    const groups = [];
    const keys = new Set();
    let content = "";
    let buffer = "";
    let lastChunkAt = startedAt;
    const decoder = new TextDecoder();

    const push = (kind) => {
      const last = groups[groups.length - 1];
      if (last?.kind === kind) last.count += 1;
      else groups.push({ kind, count: 1 });
      if (groups.length > LAST_EVENTS) groups.shift();
    };

    const consume = (event) => {
      const data = [];
      for (const line of event.split("\n")) {
        if (line.startsWith("data:")) data.push(line.slice(5).replace(/^ /, ""));
        else if (line.startsWith(":")) record.comment_lines += 1;
        else if (line.startsWith("event:")) push(`event:${scrub(line.slice(6).trim()).slice(0, 40)}`);
      }
      const payload = data.join("\n").trim();
      if (payload === "") return;
      if (payload === "[DONE]") {
        record.done = true;
        push("[DONE]");
        return;
      }
      const chunk = asObject(parseJson(payload));
      if (chunk === null) {
        record.bad_events += 1;
        push("not_json");
        return;
      }
      const choice = asObject(Array.isArray(chunk["choices"]) ? chunk["choices"][0] : null);
      const delta = asObject(choice?.["delta"]) ?? asObject(choice?.["message"]);
      let seen = false;
      const note = (kind) => {
        seen = true;
        push(kind);
      };
      for (const [key, value] of Object.entries(delta ?? {})) {
        if (value !== null && value !== "") keys.add(key);
      }
      const reasoning = delta?.["reasoning_content"] ?? delta?.["reasoning"];
      if (typeof reasoning === "string" && reasoning.length > 0) {
        record.reasoning_chars += reasoning.length;
        note("reasoning");
      }
      if (typeof delta?.["content"] === "string" && delta["content"].length > 0) {
        content += delta["content"];
        record.content_chars = content.length;
        note("content");
      }
      if (typeof choice?.["finish_reason"] === "string") {
        record.finish_reason = scrub(choice["finish_reason"]).slice(0, 40);
        note(`finish:${record.finish_reason}`);
      }
      const usage = asObject(chunk["usage"]);
      if (usage !== null) {
        record.usage = {
          prompt_tokens: usage["prompt_tokens"] ?? null,
          completion_tokens: usage["completion_tokens"] ?? null,
          reasoning_tokens: asObject(usage["completion_tokens_details"])?.["reasoning_tokens"] ?? usage["reasoning_tokens"] ?? null,
        };
        note("usage");
      }
      if (chunk["error"] !== undefined) {
        record.sse_error = errorOf(chunk["error"]);
        note("error");
      }
      if (!seen) push("empty");
    };

    const ingest = (bytes) => {
      const at = now();
      record.max_gap_s = Math.max(record.max_gap_s, Math.round((at - lastChunkAt) / 100) / 10);
      lastChunkAt = at;
      record.chunks += 1;
      buffer += decoder.decode(bytes, { stream: true }).replace(/\r\n/g, "\n");
      let boundary = buffer.indexOf("\n\n");
      while (boundary >= 0) {
        consume(buffer.slice(0, boundary));
        buffer = buffer.slice(boundary + 2);
        boundary = buffer.indexOf("\n\n");
      }
    };

    const finish = (ending) => {
      if (record.ending !== "open") return;
      const rest = buffer.trim();
      // 200 卻不是串流（整包 JSON 錯誤）也要看得出來。
      if (rest.startsWith("{")) {
        const body = asObject(parseJson(rest));
        record.sse_error ??= errorOf(body?.["error"]);
        push("non_sse_body");
      } else if (rest !== "") consume(rest);
      record.ending = ending;
      // 丟著沒讀完的串流沒有「結束時間」：算到最後一段到達。
      record.end_s = ending === "client_stopped_reading" ? Math.round((lastChunkAt - startedAt) / 100) / 10 : seconds();
      record.delta_keys = [...keys].sort();
      record.last_events = groups.map((group) => (group.count === 1 ? group.kind : `${group.kind}×${group.count}`));
      Object.assign(record, contentFacts(content));
      // 分析只是旁觀：丟錯不能傳進串流，否則正式 client 收到的就不是上游給的。
      try {
        if (content.length > 0) Object.assign(record, inspect(content));
      } catch (error) {
        record.inspect_error = errorCode(error);
      }
    };

    const entry = { record, finish, release: null };
    calls.push(entry);
    return { entry, ingest, seconds };
  }

  async function tracedFetch(url, init) {
    const { entry, ingest, seconds } = open(init);
    const { record, finish } = entry;
    let response;
    try {
      response = await baseFetch(url, init);
    } catch (error) {
      const blocked = String(error?.message ?? "").startsWith("eval_stopped:");
      record.error = blocked ? scrub(error.message) : errorCode(error);
      finish(blocked ? "not_sent" : init?.signal?.aborted ? "aborted" : "fetch_error");
      throw error;
    }
    record.status = response.status;
    record.headers_s = seconds();
    if (!response.ok || response.body === null) {
      const text = response.body === null ? "" : await response.text().catch(() => "");
      const body = asObject(parseJson(text));
      record.sse_error = errorOf(body?.["error"] ?? (body === null ? undefined : body));
      finish(response.ok ? "empty_body" : "http_error");
      return new Response(response.body === null ? null : text, { status: response.status, headers: response.headers });
    }
    const reader = response.body.getReader();
    entry.release = () => reader.cancel().catch(() => undefined);
    const body = new ReadableStream(
      {
        async pull(controller) {
          try {
            const { done, value } = await reader.read();
            if (done) {
              finish("eof");
              controller.close();
              return;
            }
            ingest(value);
            controller.enqueue(value);
          } catch (error) {
            record.error = errorCode(error);
            finish(init?.signal?.aborted ? "aborted" : "read_error");
            controller.error(error);
          }
        },
        async cancel(reason) {
          finish("client_closed");
          await reader.cancel(reason).catch(() => undefined);
        },
      },
      { highWaterMark: 0 },
    );
    return new Response(body, { status: response.status, headers: response.headers });
  }

  return {
    fetch: tracedFetch,
    /** 交出這一段的紀錄並歸零；用戶端丟下沒讀完的串流在這裡收掉。 */
    drain() {
      const records = calls.map((entry) => {
        if (entry.record.ending === "open") {
          entry.finish("client_stopped_reading");
          void entry.release?.();
        }
        return entry.record;
      });
      calls = [];
      retries = 0;
      return records;
    },
  };
}
