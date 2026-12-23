import { describe, expect, it } from "vitest";

import { createFakeProviders } from "../src/providers/index";
import { createOpenkodoLlmClient } from "../src/providers/openkodo";
import { whitelistedSpecs, ZdrEndpoint } from "../src/providers/zdr";
import { fakeUpstream } from "./fake-upstream";
import { call, makeApp, tokenFor, uniqueWorkspace } from "./support";

/**
 * 實測上游約 7% 的請求沒把使用者訊息交給模型（票 #374）：它只看得到指示，會憑空決定要做什麼。
 * 所以模型要先照抄使用者最後那句（`heard`），抄不出來就當沒收到、重打。
 */
function appAnswering(...contents: readonly unknown[]) {
  const spec = whitelistedSpecs().find((candidate) => candidate.kind === "llm");
  if (!spec) throw new Error("白名單缺少 LLM");
  let index = 0;
  const upstream = fakeUpstream(() => {
    const content = contents[Math.min(index++, contents.length - 1)];
    return { sse: [`data: ${JSON.stringify({ choices: [{ delta: { content: JSON.stringify(content) } }] })}\n\n`, "data: [DONE]\n\n"] };
  });
  const llm = createOpenkodoLlmClient(ZdrEndpoint.approve(spec), {
    apiKey: "test-openkodo-key-not-real",
    fetch: upstream.fetch,
    retryDelayMs: 1,
  });
  return { app: makeApp({ providers: { ...createFakeProviders(), llm } }), upstream };
}

async function send(app: ReturnType<typeof makeApp>, text: string) {
  return call<{ reply?: string; actions?: { action: string }[] }>(app, "POST", "/v1/chat/turns", {
    token: await tokenFor(uniqueWorkspace()),
    json: { request_id: "req_heard", messages: [{ role: "CHAT_ROLE_USER", text }] },
  });
}

const RECORD = { action: "recording.start" };
const DEAF = { reply: "你有金和豐、永鑫兩個品牌。", actions: [RECORD] };

describe("模型沒收到使用者的話：回的東西一律不算", () => {
  it("第一次沒收到、第二次收到：用第二次的，不會憑空開始錄音", async () => {
    const { app, upstream } = appAnswering(DEAF, { heard: "你會做什麼", reply: "我可以幫你開始錄音。", actions: [] });

    const result = await send(app, "你會做什麼");

    expect(result.body.actions).toBeUndefined();
    expect(result.body.reply).toBe("我可以幫你開始錄音。");
    // 照抄的那句只給雲端比對，手機收不到。
    expect(JSON.stringify(result.body)).not.toContain("你會做什麼");
    expect(result.body).not.toHaveProperty("heard");
    expect(upstream.requests).toHaveLength(2);
  });

  it.each([
    ["沒有照抄", DEAF],
    ["抄成別的話", { ...DEAF, heard: "有哪些品牌" }],
    ["填 NONE", { ...DEAF, heard: "NONE" }],
  ])("一直%s：整輪當沒成功，手機可以再送", async (_label, content) => {
    const { app } = appAnswering(content);

    const result = await send(app, "我有哪些品牌");

    expect(result.status).toBe(502);
    expect(JSON.stringify(result.body)).not.toContain("金和豐");
  });

  it.each([
    ["只抄前面一段", "幫我建一個新品牌叫青川木作，然後順便開始錄音好嗎", "幫我建一個新品牌叫青川木作，然後順便"],
    ["標點與空白不同", "開始 錄音！", "開始錄音"],
    ["簡體轉成台灣繁體", "开始录音", "開始錄音"],
    ["繁體抄成原樣以外的全半形", "開始錄音ＡＢ", "開始錄音AB"],
  ])("抄得出來就算數（%s）", async (_label, text, heard) => {
    const { app, upstream } = appAnswering({ heard, reply: "", actions: [RECORD] });

    const result = await send(app, text);

    expect(result.body.actions).toHaveLength(1);
    expect(upstream.requests).toHaveLength(1);
  });

  it("只打符號或表情：沒有字可以比對，照收", async () => {
    const { app } = appAnswering({ heard: "", reply: "想做什麼？", actions: [] });

    expect((await send(app, "？？")).body.reply).toBe("想做什麼？");
  });
});
