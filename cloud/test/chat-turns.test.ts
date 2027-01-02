import { describe, expect, it, vi } from "vitest";
import { fromJson } from "@bufbuild/protobuf";

import { ChatActionSchema } from "../../contract/gen/ts/missy/v2/chat_pb.js";
import { createFakeProviders } from "../src/providers/index";
import type { ChatRequest, FakeLlmOptions } from "../src/providers/llm";
import { SummarizeFailure } from "../../contract/gen/ts/missy/v2/summarization_pb.js";
import { call, makeApp, quotaUsage, resetGlobalUsage, tokenFor, uniqueWorkspace, workspaceRows } from "./support";

/**
 * 票 #374：`POST /v1/chat/turns` 只聽懂。模型輸出是不可信資料，這裡用假模型直接給「原始 JSON」，
 * 驗手機實際收到的回應。
 */

interface ActionJson {
  action: string;
  brandCreate?: { displayName?: string; createDuplicate?: boolean };
  recordingStart?: Record<string, never>;
  dealUpdateSubmit?: Record<string, never>;
}

interface TurnJson {
  requestId?: string;
  reply?: string;
  actions?: ActionJson[];
  error?: { code: string };
}

type Turn = { readonly role: "CHAT_ROLE_USER" | "CHAT_ROLE_MISSY"; readonly text: string };

const user = (text: string): Turn => ({ role: "CHAT_ROLE_USER", text });

/** 假模型回固定的原始 JSON。 */
function appSaying(raw: unknown, options: Partial<FakeLlmOptions> = {}) {
  return makeApp({ providers: createFakeProviders({ llm: { chat: () => raw, ...options } }) });
}

async function turn(app: ReturnType<typeof makeApp>, messages: readonly Turn[], workspace = uniqueWorkspace()) {
  return call<TurnJson>(app, "POST", "/v1/chat/turns", {
    token: await tokenFor(workspace),
    json: { request_id: "req_chat_1", messages },
  });
}

const create = (displayName: string, createDuplicate = false) => ({ action: "brand.create", fields: { displayName, createDuplicate } });

describe("POST /v1/chat/turns", () => {
  it("改待辦期限是新增的 oneof：舊手機忽略不認得的欄位，不讓整包失敗", () => {
    const parsed = fromJson(ChatActionSchema, {
      action: "todo.changeDue",
      todoChangeDue: {
        todoId: "todo_1",
        text: "寄樣品",
        dueDate: "2026-12-23",
        previousDueDate: "2026-12-20",
        baseRevision: "2",
        dealId: "deal_1",
      },
    });
    expect(parsed.action).toBe("todo.changeDue");
    expect(parsed.fields.case).toBe("todoChangeDue");

    const oldPhone = fromJson(
      ChatActionSchema,
      { action: "todo.changeDue", futureUnknownAction: { todoId: "todo_1", dueDate: "2026-12-23" } },
      { ignoreUnknownFields: true },
    );
    expect(oldPhone.action).toBe("todo.changeDue");
    expect(oldPhone.fields.case).toBeUndefined();
  });

  it("說「新增山霧美業」：回一個型別化的建品牌動作", async () => {
    const app = appSaying({ reply: "", actions: [create("山霧美業")] });

    const result = await turn(app, [user("新增山霧美業")]);

    expect(result.status).toBe(200);
    expect(result.body.requestId).toBe("req_chat_1");
    expect(result.body.actions).toEqual([{ action: "brand.create", brandCreate: { displayName: "山霧美業" } }]);
  });
});

describe("模型回的東西哪些算數", () => {
  it("清單外的動作不執行，回一句做不到什麼；清單上的照做", async () => {
    const app = appSaying({ reply: "好的", actions: [{ action: "brand.delete", fields: { displayName: "山霧美業" } }, create("晴禾選品")] });

    const result = await turn(app, [user("新增晴禾選品，再把山霧美業刪掉")]);

    expect(result.body.actions).toEqual([{ action: "brand.create", brandCreate: { displayName: "晴禾選品" } }]);
    expect(result.body.reply).toBe("這件事我還做不到。我目前能開始錄音、把會議歸到品牌、新增品牌、改品牌名稱、新增商機、加聯絡人、加待辦、改待辦期限、更新商機狀況、幫我盯著、列出記得你的事、記住你的自我介紹、記住公司與產品資料、修改公司資料、回報我問你的待辦。");
  });
});

describe("品牌名稱只能是使用者自己打過的字", () => {
  const ASK = "要新增的品牌叫什麼名字？";

  it.each([
    ["空白", "   "],
    ["使用者沒打過（模型自己編的）", "雲端生技"],
  ])("%s：不建，只問名字", async (_label, name) => {
    const app = appSaying({ reply: "", actions: [create(name)] });

    const result = await turn(app, [user("幫我新增一個品牌")]);

    expect(result.body.actions).toBeUndefined();
    expect(result.body.reply).toBe(ASK);
  });

  it("超過 40 字：不建，說明上限", async () => {
    const long = "山".repeat(41);
    const app = appSaying({ reply: "", actions: [create(long)] });

    const result = await turn(app, [user(`新增${long}`)]);

    expect(result.body.actions).toBeUndefined();
    expect(result.body.reply).toBe("品牌名稱最多 40 字，換個短一點的好嗎？");
  });

  it("模型改了空白、大小寫或轉成簡體：照使用者打的那幾個字建", async () => {
    const app = appSaying({ reply: "", actions: [create("abc美业")] });

    const result = await turn(app, [user("新增 ABC 美業，謝謝")]);

    expect(result.body.actions).toEqual([{ action: "brand.create", brandCreate: { displayName: "ABC 美業" } }]);
  });

  it("名字在前一句（Missy 問了、使用者只回名字）也算打過", async () => {
    const app = appSaying({ reply: "", actions: [create("山霧美業")], answeringPriorAsk: true });

    const result = await turn(app, [user("幫我新增一個品牌"), { role: "CHAT_ROLE_MISSY", text: ASK }, user("山霧美業")]);

    expect(result.body.actions).toEqual([{ action: "brand.create", brandCreate: { displayName: "山霧美業" } }]);
  });

  it("只有 Missy 那邊出現過的名字不算", async () => {
    const app = appSaying({ reply: "", actions: [create("雲端生技")] });

    const result = await turn(app, [{ role: "CHAT_ROLE_MISSY", text: "要叫雲端生技嗎？" }, user("新增品牌")]);

    expect(result.body.actions).toBeUndefined();
  });
});

const NOTHING = "我還沒做任何事。可以再說一次你要什麼嗎？";

describe("回的話不能宣稱做完了", () => {
  it.each(["已新增山霧美業。", "好的，山霧美業建好了！", "已經幫你開始錄音"])("模型說做了、動作清單是空的（%s）：不顯示那句", async (claim) => {
    const app = appSaying({ reply: claim, actions: [] });

    const result = await turn(app, [user("新增山霧美業")]);

    expect(result.body.reply).toBe(NOTHING);
  });

  it("有動作時做完的話由手機寫：雲端那句拿掉", async () => {
    const app = appSaying({ reply: "已新增山霧美業", actions: [create("山霧美業")] });

    const result = await turn(app, [user("新增山霧美業")]);

    expect(result.body.reply).toBeUndefined();
    expect(result.body.actions).toHaveLength(1);
  });

  it.each([
    ["question", "你想新增哪一個品牌？"],
    ["question", "已經有山霧美業了，要另外建立嗎？"],
    ["cannot", "我還不能刪除品牌。"],
  ])("提問與做不到照原句回（%s: %s）", async (replyKind, reply) => {
    const app = appSaying({ reply, replyKind, actions: [] });

    expect((await turn(app, [user("新增山霧美業")])).body.reply).toBe(reply);
  });

  it("什麼都沒回：問使用者要做什麼", async () => {
    const app = appSaying({ reply: "", actions: [] });

    expect((await turn(app, [user("嗯")])).body.reply).toBe(NOTHING);
  });
});

describe("一次講好幾件事", () => {
  const record = { action: "recording.start" };
  const update = { action: "dealUpdate.submit" };

  it("開始錄音放最後，其餘照順序；同一件不做兩次", async () => {
    const app = appSaying({ reply: "", actions: [record, create("山霧美業"), update, record, create("山霧美業")] });

    const result = await turn(app, [user("開始錄音，新增山霧美業，然後更新狀況")]);

    expect(result.body.actions).toEqual([
      { action: "brand.create", brandCreate: { displayName: "山霧美業" } },
      { action: "dealUpdate.submit", dealUpdateSubmit: {} },
      { action: "recording.start", recordingStart: {} },
    ]);
  });

  it("超過 5 個：只做前 5 個，說剩下的再講一次；開始錄音不被擠掉", async () => {
    const names = ["甲一", "乙二", "丙三", "丁四", "戊五"];
    const app = appSaying({ reply: "", actions: [...names.map((name) => create(name)), record] });

    const result = await turn(app, [user(`新增${names.join("、")}，然後開始錄音`)]);

    expect(result.body.actions?.map((action) => action.brandCreate?.displayName ?? action.action)).toEqual([
      "甲一",
      "乙二",
      "丙三",
      "丁四",
      "recording.start",
    ]);
    expect(result.body.reply).toBe("一次最多做 5 件事，還有 1 件沒做，再跟我說一次。");
  });
});

describe("已有同名時的「還是要」", () => {
  const asked: Turn = { role: "CHAT_ROLE_MISSY", text: "已經有「山霧美業」了。要另外建一個嗎？" };

  it("Missy 問過、使用者回還是要：帶 createDuplicate", async () => {
    const app = appSaying({ reply: "", actions: [create("山霧美業", true)] });

    const result = await turn(app, [user("新增山霧美業"), asked, user("還是要")]);

    expect(result.body.actions).toEqual([{ action: "brand.create", brandCreate: { displayName: "山霧美業", createDuplicate: true } }]);
  });

  it("還沒問過，模型自己填 true：不帶", async () => {
    const app = appSaying({ reply: "", actions: [create("山霧美業", true)] });

    const result = await turn(app, [user("新增山霧美業")]);

    expect(result.body.actions).toEqual([{ action: "brand.create", brandCreate: { displayName: "山霧美業" } }]);
  });
});

/** 記下模型實際收到什麼。 */
function capturing() {
  const requests: ChatRequest[] = [];
  const app = makeApp({
    providers: createFakeProviders({
      llm: {
        chat: (request) => {
          requests.push(request);
          return { reply: "你要做什麼？", actions: [] };
        },
      },
    }),
  });
  return { app, requests };
}

describe("這次請求帶什麼進模型", () => {
  it("品牌清單由雲端讀這個帳號的，不收手機傳來的", async () => {
    const { app, requests } = capturing();
    const mine = uniqueWorkspace();
    const other = uniqueWorkspace();
    for (const [workspace, name] of [[mine, "晴禾選品"], [other, "別人的品牌"]] as const) {
      await call(app, "POST", "/v1/brands", { token: await tokenFor(workspace), json: { request_id: "req_seed", display_name: name } });
    }

    await call(app, "POST", "/v1/chat/turns", {
      token: await tokenFor(mine),
      json: { request_id: "req_chat_brands", messages: [user("你好")], brands: ["手機塞的品牌"] },
    });

    expect(requests[0]?.context.brands.map((brand) => brand.displayName)).toEqual(["晴禾選品"]);
  });

  it("超過 12 則丟最舊的；舊訊息太長只留前 2000 字", async () => {
    const { app, requests } = capturing();
    const long = "長".repeat(3000);
    const messages = [...Array.from({ length: 13 }, (_, index) => user(`第${index}句`)), user(long), user("最後一句")];

    expect((await turn(app, messages)).status).toBe(200);

    const turns = requests[0]?.context.turns ?? [];
    expect(turns).toHaveLength(12);
    expect(turns[0]?.text).toBe("第3句");
    expect([...(turns.at(-2)?.text ?? "")]).toHaveLength(2000);
    expect(turns.at(-1)?.text).toBe("最後一句");
  });

  it.each([
    ["沒有訊息", []],
    ["最後一則不是使用者的", [user("新增山霧美業"), { role: "CHAT_ROLE_MISSY", text: "好" } as const]],
    ["最後一則是空白", [user("   ")]],
    ["最後一則超過 2000 字", [user("長".repeat(2001))]],
  ])("%s：400，不叫模型", async (_label, messages) => {
    const { app, requests } = capturing();

    expect((await turn(app, messages)).status).toBe(400);
    expect(requests).toHaveLength(0);
  });
});

describe("只聽懂：不寫資料、不留內容", () => {
  it("一輪對話後資料庫一列都沒變，日誌沒有對話內容與品牌名", async () => {
    const logs: string[] = [];
    const spy = vi.spyOn(console, "log").mockImplementation((line: unknown) => logs.push(String(line)));
    try {
      const app = appSaying({ reply: "祕密回覆？", actions: [create("山霧美業")] });
      const workspace = uniqueWorkspace();
      await call(app, "GET", "/v1/brands", { token: await tokenFor(workspace) });
      const before = await workspaceRows(workspace);

      const result = await turn(app, [user("新增山霧美業，祕密內容")], workspace);

      expect(result.status).toBe(200);
      expect(await workspaceRows(workspace)).toBe(before);
      const written = logs.join("\n");
      expect(written).toContain('"route":"chat_turn"');
      expect(written).not.toMatch(/祕密|山霧/);
    } finally {
      spy.mockRestore();
    }
  });
});

describe("額度與失敗", () => {
  it("上游失敗：502，預扣的額度退回", async () => {
    await resetGlobalUsage();
    const app = appSaying({}, { failure: SummarizeFailure.UPSTREAM_UNAVAILABLE });

    const result = await turn(app, [user("新增山霧美業")]);

    expect(result.status).toBe(502);
    expect((await quotaUsage()).tokens).toBe(0);
  });

  it("今天額度用完：429，不叫模型", async () => {
    await resetGlobalUsage();
    const { app, requests } = capturing();

    const result = await call<TurnJson>(app, "POST", "/v1/chat/turns", {
      token: await tokenFor(uniqueWorkspace()),
      json: { request_id: "req_chat_quota", messages: [user("新增山霧美業")] },
      bindings: { LLM_TOKENS_PER_DAY: "1" },
    });

    expect(result.status).toBe(429);
    expect(result.body.error?.code).toBe("quota_exceeded");
    expect(requests).toHaveLength(0);
  });
});

describe("只打一個名字：先問，不直接建", () => {
  const build = (displayName: string) => ({ reply: "", actions: [{ action: "brand.create", fields: { displayName } }] });

  it.each(["海岸印刷", "海岸印刷。", " 「海岸印刷」 "])("第一句只有名字（%s），模型直接要建：改成問一句", async (text) => {
    const result = await turn(appSaying(build("海岸印刷")), [user(text)]);

    expect(result.body.actions).toBeUndefined();
    expect(result.body.reply).toBe("你是要新增品牌「海岸印刷」嗎？");
  });

  it("Missy 問過名字、使用者只回名字：照建", async () => {
    const result = await turn(appSaying({ ...build("海岸印刷"), answeringPriorAsk: true }), [
      user("幫我新增一個品牌"),
      { role: "CHAT_ROLE_MISSY", text: "要新增的品牌叫什麼名字？" },
      user("海岸印刷"),
    ]);

    expect(result.body.actions).toHaveLength(1);
  });

  it("上一句 Missy 不是在問：只打名字仍然先問", async () => {
    const result = await turn(appSaying(build("海岸印刷")), [
      user("開始錄音"),
      { role: "CHAT_ROLE_MISSY", text: "開始錄音了。" },
      user("海岸印刷"),
    ]);

    expect(result.body.actions).toBeUndefined();
  });
});
