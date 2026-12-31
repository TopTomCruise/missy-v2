/**
 * 票 #530：照劇本回答的假 Muse Ember。走的是正式 client（核對碼、串流、解析都是真的），只有上游換掉。
 */
import { createOpenkodoLlmClient } from "../src/providers/openkodo";
import { whitelistedSpecs, ZdrEndpoint } from "../src/providers/zdr";
import { checkCodeOf, fakeUpstream, TEST_CODE, type FakeReply } from "./fake-upstream";

/** 這一次讀網頁模型看到的東西。 */
export interface ReaderSaw {
  readonly model: string;
  readonly system: string;
  readonly user: {
    readonly question: string;
    readonly use: string;
    readonly pages: readonly { readonly code: string; readonly title: string; readonly text: string }[];
    readonly links?: readonly { readonly code: string; readonly label: string; readonly path?: string }[];
  };
  readonly raw: string;
}

/** 回模型要輸出的 JSON 物件；回 `{ upstream }`＝上游出事。 */
export type ReaderTurn = (saw: ReaderSaw) => Record<string, unknown> | { readonly upstream: FakeReply };

export function scriptedReader(...turns: ReaderTurn[]) {
  return scriptedReaderWith({}, ...turns);
}

export function scriptedReaderWith(options: { readonly attempts?: number }, ...turns: ReaderTurn[]) {
  const seen: ReaderSaw[] = [];
  const upstream = fakeUpstream((request, index) => {
    const turn = turns[index];
    if (turn === undefined) return { status: 500 };
    const body = JSON.parse(request.body ?? "{}") as { model: string; messages: { content: string }[] };
    const user = body.messages[1]?.content ?? "";
    const saw: ReaderSaw = {
      model: body.model,
      system: body.messages[0]?.content ?? "",
      user: JSON.parse(user.slice(0, user.lastIndexOf("\n"))) as ReaderSaw["user"],
      raw: request.body ?? "",
    };
    seen.push(saw);
    const reply = turn(saw);
    if ("upstream" in reply) return reply.upstream as FakeReply;
    const content = JSON.stringify({ ...reply, ack: checkCodeOf(request) });
    return {
      sse: [
        `data: ${JSON.stringify({ choices: [{ delta: { content } }] })}\n\n`,
        `data: ${JSON.stringify({ choices: [], usage: { prompt_tokens: 700, completion_tokens: 70, total_tokens: 770 } })}\n\n`,
        "data: [DONE]\n\n",
      ],
    };
  });
  const spec = whitelistedSpecs().find((candidate) => candidate.kind === "web_reader");
  if (spec === undefined) throw new Error("ZDR 白名單缺少讀網頁 endpoint");
  const reader = createOpenkodoLlmClient(ZdrEndpoint.approve(spec), {
    apiKey: "test-openkodo-key-not-real",
    fetch: upstream.fetch,
    random: () => TEST_CODE,
    retryDelayMs: 1,
    attempts: options.attempts ?? 1,
  });
  return { reader, seen, requests: upstream.requests };
}
