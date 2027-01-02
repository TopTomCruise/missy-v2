/**
 * 票 #419：照劇本回工具呼叫的假 OpenKodo。走的是正式 client（核對碼、串流、重試都是真的），
 * 只有上游換成這裡；每一輪拿得到模型實際看到的訊息與工具。
 */
import { createFakeProviders } from "../src/providers/index";
import { createOpenkodoLlmClient } from "../src/providers/openkodo";
import { whitelistedSpecs, ZdrEndpoint } from "../src/providers/zdr";
import { checkCodeOf, fakeUpstream, TEST_CODE, type FakeReply, type RecordedRequest } from "./fake-upstream";
import { makeApp } from "./support";

export interface ModelCall {
  readonly name: string;
  readonly args: Record<string, unknown>;
}

/** 這一輪模型看到的東西。 */
export interface Seen {
  readonly system: string;
  /** 使用者訊息裡的 JSON（日期表、品牌、對話）。 */
  readonly user: { readonly brands: readonly { readonly code: string; readonly name: string }[]; readonly currentBrand?: string };
  readonly tools: readonly string[];
  /** 到目前為止每一個工具的回覆，依順序；不是 JSON 的（錯誤訊息）照原文。 */
  readonly results: readonly unknown[];
  readonly raw: string;
}

/** 回工具呼叫；回字串＝模型沒叫工具、直接寫字；回 FakeReply＝上游出事。 */
export type Turn = (seen: Seen) => readonly ModelCall[] | FakeReply;

export const callTool = (name: string, args: Record<string, unknown> = {}): ModelCall => ({ name, args });

export const finish = (
  reply: string,
  extra: {
    cards?: readonly string[];
    actions?: readonly unknown[];
    options?: readonly string[];
    replyKind?: string;
    questionKind?: string;
    answeringPriorAsk?: boolean;
  } = {},
): ModelCall =>
  callTool("finish", {
    reply,
    actions: extra.actions ?? [],
    cards: extra.cards ?? [],
    ...(extra.options === undefined ? {} : { options: extra.options }),
    ...(extra.replyKind === undefined ? {} : { replyKind: extra.replyKind }),
    ...(extra.questionKind === undefined ? {} : { questionKind: extra.questionKind }),
    ...(extra.answeringPriorAsk === undefined ? {} : { answeringPriorAsk: extra.answeringPriorAsk }),
  });

export const USAGE = { prompt_tokens: 100, completion_tokens: 20, total_tokens: 120 };

export function toolReply(calls: readonly ModelCall[], code: string | null = TEST_CODE): FakeReply {
  const chunk = (delta: unknown, extra: Record<string, unknown> = {}) => `data: ${JSON.stringify({ choices: [{ delta }], ...extra })}\n\n`;
  return {
    sse: [
      ...calls.flatMap((one, index) => {
        const args = JSON.stringify(code === null ? one.args : { ...one.args, ack: code });
        const half = Math.floor(args.length / 2);
        // 引數分兩段送，跟真的上游一樣要自己接起來。
        return [
          chunk({ tool_calls: [{ index, id: `call_${index}_${one.name}`, type: "function", function: { name: one.name, arguments: args.slice(0, half) } }] }),
          chunk({ tool_calls: [{ index, function: { arguments: args.slice(half) } }] }),
        ];
      }),
      `data: ${JSON.stringify({ choices: [], usage: USAGE })}\n\n`,
      "data: [DONE]\n\n",
    ],
  };
}

interface Body {
  readonly messages: readonly { readonly role: string; readonly content: string | null }[];
  readonly tools: readonly { readonly function: { readonly name: string } }[];
}

function seenBy(request: RecordedRequest): Seen {
  const body = JSON.parse(request.body ?? "{}") as Body;
  const userMessage = body.messages[1]?.content ?? "";
  return {
    system: body.messages[0]?.content ?? "",
    user: JSON.parse(userMessage.slice(0, userMessage.lastIndexOf("\n"))) as Seen["user"],
    tools: body.tools.map((tool) => tool.function.name),
    results: body.messages
      .filter((message) => message.role === "tool")
      .map((message) => {
        try {
          return JSON.parse(message.content ?? "") as unknown;
        } catch {
          return message.content;
        }
      }),
    raw: request.body ?? "",
  };
}

export function scriptedModel(...turns: Turn[]) {
  const seen: Seen[] = [];
  const upstream = fakeUpstream((request, index) => {
    const turn = turns[index];
    if (turn === undefined) return { status: 500 };
    const current = seenBy(request);
    seen.push(current);
    const reply = turn(current);
    return Array.isArray(reply) ? toolReply(reply, checkCodeOf(request)) : (reply as FakeReply);
  });
  const spec = whitelistedSpecs().find((candidate) => candidate.kind === "llm");
  if (spec === undefined) throw new Error("ZDR 白名單缺少 LLM endpoint");
  const llm = createOpenkodoLlmClient(ZdrEndpoint.approve(spec), {
    apiKey: "test-openkodo-key-not-real",
    fetch: upstream.fetch,
    random: () => TEST_CODE,
    retryDelayMs: 1,
    attempts: 1,
  });
  return { app: makeApp({ providers: { ...createFakeProviders(), llm } }), llm, requests: upstream.requests, seen };
}
