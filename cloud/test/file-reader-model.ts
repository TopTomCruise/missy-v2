/**
 * 票 #527：照劇本回答的假讀檔模型。走正式 client（核對碼、串流、解析、重試都是真的），只有上游換掉。
 * 它只從收到的圖片「看」得到東西：測試圖片的位元組裡寫著蓋上去的核對碼，圖片被拿掉就讀不到。
 */
import { createOpenkodoLlmClient } from "../src/providers/openkodo";
import { whitelistedSpecs, ZdrEndpoint } from "../src/providers/zdr";
import { checkCodeOf, fakeUpstream, TEST_CODE, type FakeReply } from "./fake-upstream";

export interface FileSaw {
  readonly model: string;
  readonly system: string;
  readonly user: { readonly question: string; readonly use: string };
  /** 收到的圖片（base64 解開後的位元組）。 */
  readonly images: readonly Uint8Array[];
  /** 從圖片上讀到的核對碼，照順序。 */
  readonly codes: readonly string[];
  readonly raw: string;
}

/** 回模型要輸出的 JSON（不用自己填 codes）；回 `{ upstream }`＝上游出事。 */
export type FileTurn = (saw: FileSaw) => Record<string, unknown> | { readonly upstream: FakeReply };

type Part = { readonly type: string; readonly text?: string; readonly image_url?: { readonly url: string } };

const decode = (base64: string): Uint8Array => Uint8Array.from(atob(base64), (char) => char.charCodeAt(0));

/** 測試用的一頁：JPEG 開頭加上寫在上面的核對碼。 */
export function testPage(code: string, body = "page", page?: number): { readonly jpeg: string; readonly check_code: string; readonly page?: number } {
  const bytes = [0xff, 0xd8, 0xff, 0xe0, ...new TextEncoder().encode(`${body}|STAMP:${code}|`), 0xff, 0xd9];
  return { jpeg: btoa(String.fromCharCode(...bytes)), check_code: code, ...(page === undefined ? {} : { page }) };
}

export function scriptedFileReader(options: { readonly dropImages?: boolean; readonly dropImage?: number; readonly attempts?: number } = {}, ...turns: FileTurn[]) {
  const seen: FileSaw[] = [];
  const upstream = fakeUpstream((request, index) => {
    const turn = turns[Math.min(index, turns.length - 1)];
    if (turn === undefined) return { status: 500 };
    const body = JSON.parse(request.body ?? "{}") as { model: string; messages: { role: string; content: string | Part[] }[] };
    const parts = body.messages[1]?.content;
    const list: Part[] = typeof parts === "string" ? [{ type: "text", text: parts }] : (parts ?? []);
    const text = list.find((part) => part.type === "text")?.text ?? "";
    // 「拿掉圖片」＝上游收下請求、模型卻沒看到圖（實測過的壞法）。
    const sent = list.flatMap((part) => (part.image_url ? [decode(part.image_url.url.split(",")[1] ?? "")] : []));
    // 只漏掉一張（票 #527 PDF）：模型看到的是其他幾頁。
    const images = options.dropImages === true ? [] : sent.filter((_, at) => at !== options.dropImage);
    const saw: FileSaw = {
      model: body.model,
      system: typeof body.messages[0]?.content === "string" ? body.messages[0].content : "",
      user: JSON.parse(text.slice(0, text.lastIndexOf("\n"))) as FileSaw["user"],
      images,
      codes: images.flatMap((image) => /STAMP:(\d+)\|/.exec(new TextDecoder().decode(image))?.[1] ?? []),
      raw: request.body ?? "",
    };
    seen.push(saw);
    const reply = turn(saw);
    if ("upstream" in reply) return reply.upstream as FakeReply;
    const content = JSON.stringify({ codes: saw.codes, ...reply, ack: checkCodeOf(request) });
    return {
      sse: [
        `data: ${JSON.stringify({ choices: [{ delta: { content } }] })}\n\n`,
        `data: ${JSON.stringify({ choices: [], usage: { prompt_tokens: 1700, completion_tokens: 70, total_tokens: 1770 } })}\n\n`,
        "data: [DONE]\n\n",
      ],
    };
  });
  const spec = whitelistedSpecs().find((candidate) => candidate.kind === "web_reader");
  if (spec === undefined) throw new Error("ZDR 白名單缺少讀檔 endpoint");
  const reader = createOpenkodoLlmClient(ZdrEndpoint.approve(spec), {
    apiKey: "test-openkodo-key-not-real",
    fetch: upstream.fetch,
    random: () => TEST_CODE,
    retryDelayMs: 1,
    attempts: options.attempts ?? 1,
  });
  return { reader, seen, requests: upstream.requests };
}
