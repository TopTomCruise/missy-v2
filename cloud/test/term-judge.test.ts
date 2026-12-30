/**
 * 票 #578：POST /v1/terms/judge。使用者改掉 Missy 寫的字之後，判斷是不是在改聽錯字。
 * 是不是聽錯字由模型決定；這裡守的是程式那一層：原詞與正確寫法要真的出現、判斷完不留內容。
 */
import { describe, expect, it, vi } from "vitest";
import { SummarizeFailure } from "../../contract/gen/ts/missy/v2/summarization_pb.js";
import { EphemeralLeakError } from "../src/ephemeral";
import { createFakeProviders } from "../src/providers/index";
import { buildTermJudgeUserMessage } from "../src/termJudge";
import { call, makeApp, quotaUsage, resetGlobalUsage, tokenFor, uniqueWorkspace, workspaceRows } from "./support";

interface JudgeJson {
  terms?: { original: string; replacement: string }[];
}

const RENAME = { kind: "TERM_EDIT_KIND_BRAND_NAME", before: "許海科技", after: "旭海科技" };

function appAnswering(answer: unknown) {
  return makeApp({ providers: createFakeProviders({ llm: { judgeTerms: () => answer } }) });
}

async function judge(app: ReturnType<typeof makeApp>, json: unknown) {
  const token = await tokenFor(uniqueWorkspace());
  return call<JudgeJson>(app, "POST", "/v1/terms/judge", { token, json });
}

describe("POST /v1/terms/judge (票 #578)", () => {
  it("模型認定是聽錯字：回原詞與正確寫法", async () => {
    const app = appAnswering({ terms: [{ original: "許海", replacement: "旭海" }] });
    const res = await judge(app, RENAME);
    expect(res.status).toBe(200);
    expect(res.body.terms).toEqual([{ original: "許海", replacement: "旭海" }]);
  });

  it("原詞不在改之前也不在逐字稿、或正確寫法不在改後：那一筆丟掉", async () => {
    const app = appAnswering({
      terms: [
        { original: "沒出現過的詞", replacement: "旭海" },
        { original: "許海", replacement: "模型自己想的" },
        { original: "科技", replacement: "科技" },
        { original: "許海", replacement: "旭海" },
        { original: "許海" },
      ],
    });
    const res = await judge(app, RENAME);
    expect(res.body.terms).toEqual([{ original: "許海", replacement: "旭海" }]);
  });

  it("原詞只出現在那一場逐字稿也算", async () => {
    const app = appAnswering({ terms: [{ original: "續海", replacement: "旭海" }] });
    const res = await judge(app, { ...RENAME, transcript: "我明天去續海那邊一趟" });
    expect(res.body.terms).toEqual([{ original: "續海", replacement: "旭海" }]);
  });

  it("模型說不是聽錯字：回空清單", async () => {
    const res = await judge(appAnswering({ terms: [] }), { ...RENAME, after: "晴禾選品" });
    expect(res.status).toBe(200);
    expect(res.body.terms ?? []).toEqual([]);
  });

  it("超過 40 字的詞不收（手機帶不上收音）", async () => {
    const long = "長".repeat(41);
    const app = appAnswering({ terms: [{ original: long, replacement: "旭海" }] });
    const res = await judge(app, { ...RENAME, before: long });
    expect(res.body.terms ?? []).toEqual([]);
  });

  it("判斷完不留內容：資料表與日誌都找不到改前改後的字", async () => {
    const ws = uniqueWorkspace();
    const token = await tokenFor(ws);
    const logs: string[] = [];
    const spies = (["log", "warn", "error", "info"] as const).map((level) =>
      vi.spyOn(console, level).mockImplementation((...args: unknown[]) => void logs.push(args.join(" "))),
    );
    try {
      const app = appAnswering({ terms: [{ original: "許海", replacement: "旭海" }] });
      const res = await call<JudgeJson>(app, "POST", "/v1/terms/judge", {
        token,
        json: { ...RENAME, transcript: "逐字稿裡的秘密句子" },
      });
      expect(res.status).toBe(200);
    } finally {
      for (const spy of spies) spy.mockRestore();
    }
    const stored = JSON.stringify(await workspaceRows(ws));
    for (const text of ["許海", "旭海", "秘密句子"]) {
      expect(logs.join("\n")).not.toContain(text);
      expect(stored).not.toContain(text);
    }
    expect(logs.join("\n")).toContain("term_judge");
  });

  it("逐字稿原話包在 Ephemeral 裡：整包請求序列化就拋錯", async () => {
    let sent: unknown;
    const app = makeApp({
      providers: createFakeProviders({ llm: { judgeTerms: (request) => ((sent = request), { terms: [] }) } }),
    });
    expect((await judge(app, { ...RENAME, transcript: "逐字稿裡的秘密句子" })).status).toBe(200);
    expect(() => JSON.stringify(sent)).toThrow(EphemeralLeakError);
  });

  it("電話號碼不送給模型", async () => {
    let seen = "";
    const app = makeApp({
      providers: createFakeProviders({
        llm: {
          judgeTerms: (request) => {
            seen = buildTermJudgeUserMessage(request);
            return { terms: [] };
          },
        },
      }),
    });
    await judge(app, { kind: "TERM_EDIT_KIND_TODO_TEXT", before: "回電 0912345678 給王曉明", after: "回電 0912345678 給王小明" });
    expect(seen).toContain("王小明");
    expect(seen).not.toContain("0912345678");
  });

  it("模型失敗或回怪格式：回錯誤、不佔當天額度", async () => {
    for (const answer of [SummarizeFailure.UPSTREAM_UNAVAILABLE, { nope: 1 }]) {
      await resetGlobalUsage();
      const res = await judge(appAnswering(answer), RENAME);
      expect(res.status).toBe(502);
      expect((await quotaUsage()).tokens).toBe(0);
    }
  });

  it("沒給修改位置、缺改前改後、文字太長：400，不叫模型", async () => {
    let calls = 0;
    const app = makeApp({
      providers: createFakeProviders({ llm: { judgeTerms: () => (calls++, { terms: [] }) } }),
    });
    for (const bad of [
      { before: "許海", after: "旭海" },
      { ...RENAME, before: " " },
      { ...RENAME, after: "" },
      { ...RENAME, before: "字".repeat(2_001) },
      { ...RENAME, transcript: "字".repeat(12_001) },
    ]) {
      expect((await judge(app, bad)).status).toBe(400);
    }
    expect(calls).toBe(0);
  });
});
