/**
 * 假上游：固定回應、可注入狀態碼與「卡住直到逾時」。
 * 真供應商的 client 只差在 fetch 換成這個函式，其餘請求組裝與刪除流程都是正式程式碼。
 */
export interface RecordedRequest {
  readonly method: string;
  readonly url: string;
  readonly path: string;
  readonly headers: Record<string, string>;
  readonly authorization: string | null;
  readonly body: string | null;
  readonly form: FormData | null;
  /** 這次請求的中止訊號：測試看輸掉的那一份有沒有被收掉。 */
  readonly signal: AbortSignal | null;
}

export interface FakeReply {
  readonly status?: number;
  readonly headers?: Record<string, string>;
  readonly json?: unknown;
  /** 直接回純文字 body（模擬 200 但截斷或壞掉的 JSON）。 */
  readonly text?: string;
  /** 不回應，等到 client 的逾時 abort。 */
  readonly hang?: boolean;
  /** 過這麼久才回應（配假時鐘）；被中止就直接失敗。 */
  readonly afterMs?: number;
  /** 每隔這麼久送一行 keepalive、永遠不結束：閒置計時器不會響，只有總時限收得掉。 */
  readonly trickleMs?: number;
  /** 回應 headers 到了，但讀 body 時連線中斷。 */
  readonly bodyError?: boolean;
  /** 直接回 SSE bytes；可切在多位元字元中間，或用 stall／errorAfterChunks 模擬斷線。 */
  readonly sse?: readonly (string | Uint8Array)[];
  readonly stall?: boolean;
  readonly errorAfterChunks?: boolean;
}

export interface FakeUpstream {
  readonly fetch: typeof fetch;
  readonly requests: RecordedRequest[];
}

export function fakeUpstream(handler: (request: RecordedRequest, index: number) => FakeReply): FakeUpstream {
  const requests: RecordedRequest[] = [];
  const fake = async (input: RequestInfo | URL, init?: RequestInit): Promise<Response> => {
    const url = typeof input === "string" ? input : input instanceof URL ? input.toString() : input.url;
    const initBody = init?.body ?? null;
    const headers = new Headers(init?.headers);
    let bodyText: string | null = null;
    if (typeof initBody === "string") bodyText = initBody;
    else if (ArrayBuffer.isView(initBody)) {
      bodyText = new TextDecoder().decode(new Uint8Array(initBody.buffer, initBody.byteOffset, initBody.byteLength));
    } else if (initBody instanceof ArrayBuffer) bodyText = new TextDecoder().decode(new Uint8Array(initBody));
    const recorded: RecordedRequest = {
      method: init?.method ?? "GET",
      url,
      path: new URL(url).pathname,
      headers: Object.fromEntries(headers.entries()),
      authorization: headers.get("authorization"),
      body: bodyText,
      form: initBody instanceof FormData ? initBody : null,
      signal: init?.signal ?? null,
    };
    requests.push(recorded);
    const reply = handler(recorded, requests.length - 1);
    if (reply.afterMs !== undefined) {
      const signal = init?.signal;
      await new Promise<void>((resolve, reject) => {
        const timer = setTimeout(resolve, reply.afterMs);
        signal?.addEventListener(
          "abort",
          () => {
            clearTimeout(timer);
            reject(new DOMException("aborted", "AbortError"));
          },
          { once: true },
        );
      });
    }
    if (reply.trickleMs !== undefined) {
      const signal = init?.signal;
      if (!signal) throw new Error("trickle 需要 AbortSignal");
      let timer: ReturnType<typeof setInterval> | undefined;
      const stream = new ReadableStream<Uint8Array>({
        start(controller) {
          timer = setInterval(() => controller.enqueue(new TextEncoder().encode(": keepalive\n\n")), reply.trickleMs);
          signal.addEventListener(
            "abort",
            () => {
              clearInterval(timer);
              controller.error(new DOMException("aborted", "AbortError"));
            },
            { once: true },
          );
        },
        cancel() {
          clearInterval(timer);
        },
      });
      return new Response(stream, { status: 200, headers: { "content-type": "text/event-stream" } });
    }
    if (reply.hang === true) {
      const signal = init?.signal;
      if (!signal) throw new Error("hang 需要 AbortSignal");
      await new Promise<never>((_resolve, reject) => {
        const abort = () => reject(new DOMException("aborted", "AbortError"));
        if (signal.aborted) abort();
        else signal.addEventListener("abort", abort, { once: true });
      });
    }
    if (reply.bodyError === true) {
      const stream = new ReadableStream<Uint8Array>({
        start(controller) {
          controller.error(new Error("連線中斷"));
        },
      });
      return new Response(stream, { status: reply.status ?? 200 });
    }
    if (reply.sse !== undefined) {
      const signal = init?.signal;
      const encoder = new TextEncoder();
      const stream = new ReadableStream<Uint8Array>({
        start(controller) {
          for (const chunk of reply.sse ?? []) controller.enqueue(typeof chunk === "string" ? encoder.encode(chunk) : chunk);
          if (reply.stall === true) {
            if (!signal) throw new Error("stall 需要 AbortSignal");
            const abort = () => controller.error(new DOMException("aborted", "AbortError"));
            if (signal.aborted) abort();
            else signal.addEventListener("abort", abort, { once: true });
            return;
          }
          if (reply.errorAfterChunks === true) {
            controller.error(new Error("上游串流中斷"));
            return;
          }
          controller.close();
        },
      });
      return new Response(stream, {
        status: reply.status ?? 200,
        headers: { "content-type": "text/event-stream" },
      });
    }
    if (reply.text !== undefined) {
      return new Response(reply.text, {
        status: reply.status ?? 200,
        headers: { "content-type": "application/json" },
      });
    }
    return new Response(reply.json === undefined ? null : JSON.stringify(reply.json), {
      status: reply.status ?? 200,
      headers: { "content-type": "application/json", ...reply.headers },
    });
  };
  return { fetch: fake as typeof fetch, requests };
}

/** 測試用的固定核對碼：client 用 `random: () => TEST_CODE` 注入同一值。 */
export const TEST_CODE = "c0de0398";

/** 假模型有讀到使用者訊息：回的 JSON 物件照抄固定核對碼（票 #398）；不是 JSON 物件的原樣回。 */
export function echoed(content: string): string {
  let value: unknown;
  try {
    value = JSON.parse(content);
  } catch {
    return content;
  }
  return typeof value === "object" && value !== null && !Array.isArray(value)
    ? JSON.stringify({ ...value, ack: TEST_CODE })
    : content;
}

/** 這次請求放在使用者訊息最後一行的核對碼。 */
export function checkCodeOf(request: RecordedRequest): string {
  const { messages } = JSON.parse(request.body ?? "{}") as { messages: { content: string | { type: string; text?: string }[] }[] };
  // 帶圖的訊息（票 #527）：核對碼在文字那一段。
  const content = messages[1]?.content ?? "";
  const text = typeof content === "string" ? content : (content.find((part) => part.type === "text")?.text ?? "");
  return (text.split("\n").at(-1) ?? "").replace("核對碼：", "");
}
