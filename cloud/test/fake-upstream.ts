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
}

export interface FakeReply {
  readonly status?: number;
  readonly json?: unknown;
  /** 直接回純文字 body（模擬 200 但截斷或壞掉的 JSON）。 */
  readonly text?: string;
  /** 不回應，等到 client 的逾時 abort。 */
  readonly hang?: boolean;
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
    };
    requests.push(recorded);
    const reply = handler(recorded, requests.length - 1);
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
      headers: { "content-type": "application/json" },
    });
  };
  return { fetch: fake as typeof fetch, requests };
}
