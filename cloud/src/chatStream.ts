/**
 * 票 #419：手機帶 `Accept: text/event-stream` 時，先逐步送「正在查什麼」，最後送完整回應或失敗。
 * 手機中途斷線不取消工作：查詢是唯讀的，用量照樣結清。
 */
import { create, toJson, type MessageInitShape } from "@bufbuild/protobuf";

import { ChatFileState, ChatTurnEventSchema, type ChatTurnResponse } from "../../contract/gen/ts/missy/v2/chat_pb.js";
import type { ChatFileHooks } from "./chatFile";
import { toApiError } from "./errors";

export interface ChatStreamOutcome {
  readonly status: number;
  readonly errorClass: ReturnType<typeof toApiError>["errorClass"] | "none";
}

export interface ChatStream {
  readonly response: Response;
  /** 整個跑完（含用量結算）才解析；請求日誌等它才知道真正的結果。 */
  readonly outcome: Promise<ChatStreamOutcome>;
}

export const wantsEventStream = (accept: string | undefined): boolean => accept?.includes("text/event-stream") === true;

export function chatEventStream(
  run: (onProgress: (label: string) => void, files: ChatFileHooks) => Promise<ChatTurnResponse>,
): ChatStream {
  const encoder = new TextEncoder();
  // 手機不收了：只用來讓排隊中的讀檔停下來（票 #527），其他工作照舊做完。
  const gone = new AbortController();
  let outcome!: Promise<ChatStreamOutcome>;
  const body = new ReadableStream<Uint8Array>({
    start(controller) {
      let open = true;
      const send = (event: MessageInitShape<typeof ChatTurnEventSchema>): void => {
        if (!open) return;
        const json = JSON.stringify(toJson(ChatTurnEventSchema, create(ChatTurnEventSchema, event)));
        try {
          controller.enqueue(encoder.encode(`data: ${json}\n\n`));
        } catch {
          open = false; // 對面已經不收了。
        }
      };
      outcome = (async (): Promise<ChatStreamOutcome> => {
        try {
          const response = await run((label) => send({ event: { case: "progress", value: label } }), {
            onFileState: (state) => send({ event: { case: "fileState", value: state === "queued" ? ChatFileState.QUEUED : ChatFileState.READING } }),
            signal: gone.signal,
          });
          send({ event: { case: "response", value: response } });
          return { status: 200, errorClass: "none" };
        } catch (error) {
          const { code, message, status, errorClass } = toApiError(error);
          send({ event: { case: "failure", value: { code, message, status } } });
          return { status, errorClass };
        } finally {
          try {
            controller.close();
          } catch {
            // 對面取消過了。
          }
        }
      })();
    },
    cancel() {
      gone.abort();
    },
  });
  return {
    response: new Response(body, { headers: { "content-type": "text/event-stream; charset=utf-8", "cache-control": "no-store" } }),
    outcome,
  };
}
