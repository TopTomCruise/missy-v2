// 票 #543：打字回答 Missy 拿出來的那件待辦。雲端只把「回答了什麼」交給手機，手機走跟三顆鈕同一條路。
import { env, runInDurableObject } from "cloudflare:test";
import { describe, expect, it } from "vitest";

import { DealStage } from "../../contract/gen/ts/missy/v2/deal_pb.js";
import { TodoState } from "../../contract/gen/ts/missy/v2/todo_pb.js";
import type { ChatAskedEntry } from "../src/chatProtocol";
import { migrate, type SqlExecutor } from "../src/migrations";
import { createFakeProviders } from "../src/providers/index";
import type { FileReaderClient } from "../src/providers/llm";
import { createTodoAsk } from "../src/todoAsk";
import { scriptedFileReader, testPage } from "./file-reader-model";
import { call, makeApp, tokenFor, uniqueWorkspace } from "./support";

interface AnswerJson {
  todoId: string;
  kind: string;
  dueDate?: string;
  text?: string;
}

interface ChatJson {
  reply?: string;
  actions?: { action: string; todoAskAnswer?: AnswerJson; todoChangeDue?: { todoId: string; dueDate: string } }[];
}

/** 台北的今天加 [days] 天。 */
const taipei = (days: number): string =>
  new Intl.DateTimeFormat("en-CA", { timeZone: "Asia/Taipei" }).format(new Date(Date.now() + days * 86_400_000));

/** 一件已經拿出來問的待辦（寄報價）與一件一般待辦（寄樣品）。 */
async function setup(say: (asked: readonly ChatAskedEntry[], shown: readonly { code?: string }[]) => unknown, files?: FileReaderClient) {
  const workspace = uniqueWorkspace();
  const token = await tokenFor(workspace);
  const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(workspace));
  const askedTodoId = await runInDurableObject(stub, (_instance, state) => {
    const sql = state.storage.sql as unknown as SqlExecutor;
    migrate(sql);
    const now = new Date().toISOString();
    sql.exec(
      "INSERT INTO brand (brand_id, display_name, note, revision, created_at, updated_at) VALUES ('brand_q', '晴禾選品', '', 1, ?, ?)",
      now,
      now,
    );
    sql.exec(
      `INSERT INTO deal (deal_id, brand_id, short_name, stage, stage_human, stage_revision, revision, created_at, updated_at)
       VALUES ('deal_main', 'brand_q', '擴點', ?, 0, 0, 1, ?, ?)`,
      DealStage.PROPOSAL,
      now,
      now,
    );
    sql.exec(
      `INSERT INTO draft (draft_id, recording_id, brand_id, deal_id, state, revision, created_at, framework_json)
       VALUES ('draft_1', 'rec_1', 'brand_q', 'deal_main', 1, 1, ?, '{}')`,
      now,
    );
    sql.exec(
      `INSERT INTO todo (todo_id, draft_id, text, due_state, due_source, state, accepts_input, quick_replies_json, revision, deal_id)
       VALUES ('todo_plain', 'draft_1', '寄樣品', 1, 1, ?, 0, '[]', 1, 'deal_main')`,
      TodoState.ADDED,
    );
    const saved = createTodoAsk(sql, {
      dealId: "deal_main",
      brandId: "brand_q",
      draftId: "draft_1",
      decision: {
        ask: true,
        trigger: "post_meeting",
        existingTodoId: "",
        itemId: "proposal_and_quote_sent",
        topicKey: "proposal_and_quote_sent",
        reason: "下週一預算送審，報價還沒確認送出。",
        options: { done: "送了", notYet: "還沒", skip: "不用送" },
        targetStage: DealStage.NEGOTIATION,
        sourceExcerpt: "",
        todoText: "寄擴點報價給林經理",
        todoDueDate: "",
        notYetDueDate: "",
      },
      quote: "",
      occurredAt: now,
      nowMs: Date.now(),
    });
    if (!saved.saved) throw new Error(saved.reason);
    // 同一個商機今天的第二件：建好了但還沒拿出來，不能當成正在問。
    sql.exec(
      `INSERT INTO draft (draft_id, recording_id, brand_id, deal_id, state, revision, created_at, framework_json)
       VALUES ('draft_2', 'rec_2', 'brand_q', 'deal_main', 1, 1, ?, '{}')`,
      now,
    );
    const waiting = createTodoAsk(sql, {
      dealId: "deal_main",
      brandId: "brand_q",
      draftId: "draft_2",
      decision: {
        ask: true,
        trigger: "post_meeting",
        existingTodoId: "",
        itemId: "",
        topicKey: "約老闆",
        reason: "還沒約到決策者。",
        options: { done: "約了", notYet: "還沒", skip: "不用約" },
        targetStage: DealStage.PROPOSAL,
        sourceExcerpt: "",
        todoText: "約老闆吃飯",
        todoDueDate: "",
        notYetDueDate: "",
      },
      quote: "",
      occurredAt: now,
      nowMs: Date.now(),
    });
    if (!waiting.saved) throw new Error(waiting.reason);
    return saved.todoId;
  });
  let sent = "";
  let listed: readonly ChatAskedEntry[] = [];
  const app = makeApp({
    providers: { ...createFakeProviders({
      llm: {
        chat: (request) => {
          const first = request.messages[0];
          sent = first?.role === "user" ? first.content : "";
          listed = (JSON.parse(sent) as { asked?: ChatAskedEntry[] }).asked ?? [];
          return say(listed, (JSON.parse(sent) as { shown?: { code?: string }[] }).shown ?? []);
        },
      },
    }), ...(files === undefined ? {} : { files }) },
  });
  const send = (text: string, acceptsTodoAnswers = true, showing: readonly string[] = [], extra: Record<string, unknown> = {}) =>
    call<ChatJson>(app, "POST", "/v1/chat/turns", {
      token,
      json: {
        request_id: "req_ask",
        messages: [{ role: "CHAT_ROLE_USER", text }],
        accepts_todo_answers: acceptsTodoAnswers,
        recent_cards: showing.map((id) => ({ kind: "CHAT_CARD_KIND_TODO", id, turns_ago: 1 })),
        ...extra,
      },
    });
  return { send, askedTodoId, sent: () => sent, listed: () => listed };
}

const answer = (fields: Record<string, unknown>) => (asked: readonly ChatAskedEntry[]) => ({
  reply: "好，記下了。",
  actions: [{ action: "todoAsk.answer", fields: { target: asked[0]?.code, ...fields } }],
});

describe("打字回答 Missy 拿出來的待辦（票 #543）", () => {
  it("模型看得到拿出來問的那一件（含三顆鈕的字）；一般待辦、還沒拿出來的不在裡面", async () => {
    const { send, listed, sent } = await setup(() => ({ reply: "嗨", actions: [] }));
    await send("嗨");
    expect(listed()).toEqual([
      expect.objectContaining({
        name: "寄擴點報價給林經理",
        brand: "晴禾選品",
        deal: "擴點",
        why: "下週一預算送審，報價還沒確認送出。",
        buttons: ["送了", "還沒", "不用送"],
      }),
    ]);
    expect(sent()).toContain("寄擴點報價給林經理");
    expect(sent()).not.toContain("寄樣品");
    expect(sent()).not.toContain("約老闆吃飯");
  });

  it.each([
    ["寄出去了", "done", "CHAT_TODO_ASK_ANSWER_KIND_DONE"],
    ["還沒", "notYet", "CHAT_TODO_ASK_ANSWER_KIND_NOT_YET"],
    ["不用送了", "skip", "CHAT_TODO_ASK_ANSWER_KIND_SKIP"],
  ])("打「%s」：交給手機回答那一件", async (words, kind, wire) => {
    const { send, askedTodoId } = await setup(answer({ answer: kind, words }));
    const result = await send(words);
    expect(result.body.actions).toEqual([
      { action: "todoAsk.answer", todoAskAnswer: { todoId: askedTodoId, kind: wire, text: "寄擴點報價給林經理" } },
    ]);
  });

  it("還沒並講了哪一天：日期一起交給手機", async () => {
    const due = taipei(3);
    const { send, askedTodoId } = await setup(answer({ answer: "notYet", words: "還沒", dueWords: "三天後", dueDate: due }));
    const result = await send("還沒，三天後寄");
    expect(result.body.actions?.[0]?.todoAskAnswer).toEqual({
      todoId: askedTodoId,
      kind: "CHAT_TODO_ASK_ANSWER_KIND_NOT_YET",
      dueDate: due,
      text: "寄擴點報價給林經理",
    });
  });

  it("模型對這一件用改期限：一樣當成「還沒」回答，畫面只有一張卡", async () => {
    const due = taipei(3);
    const { send, askedTodoId } = await setup((asked) => ({
      reply: "",
      actions: [{ action: "todo.changeDue", fields: { target: asked[0]?.code, dueWords: "三天後", dueDate: due } }],
    }));
    const result = await send("三天後再寄");
    expect(result.body.actions).toEqual([
      {
        action: "todoAsk.answer",
        todoAskAnswer: { todoId: askedTodoId, kind: "CHAT_TODO_ASK_ANSWER_KIND_NOT_YET", dueDate: due, text: "寄擴點報價給林經理" },
      },
    ]);
  });

  it("舊版手機：不給動作、不說做好了，請他更新", async () => {
    const { send } = await setup(answer({ answer: "done", words: "寄出去了" }));
    const result = await send("寄出去了", false);
    expect(result.body.actions ?? []).toEqual([]);
    expect(result.body.reply).toBe("更新 App 後才能用打字回報；現在請到待辦上按完成、稍後或移除。");
  });

  it("模型附的字不是他打的：不替他回答", async () => {
    const { send } = await setup(answer({ answer: "done", words: "已經寄了" }));
    const result = await send("明天天氣好嗎");
    expect(result.body.actions ?? []).toEqual([]);
  });

  it("指著畫面上一般的待辦回答：不做，也不說記下了", async () => {
    const { send } = await setup((_asked, shown) => ({
      reply: "好，記下了。",
      actions: [{ action: "todoAsk.answer", fields: { target: shown[0]?.code, answer: "done", words: "寄出去了" } }],
    }));
    const result = await send("寄出去了", true, ["todo_plain"]);
    expect(result.body.actions ?? []).toEqual([]);
    expect(result.body.reply).toBe("你要回報哪一件待辦？");
  });
});

/** 模型把這一句誤當成回答正在問的那件（照上一輪看過的代號）。 */
const misread = (code: () => string | undefined, words: string, extra: Record<string, unknown> = {}) => ({
  reply: "好，記下了。",
  actions: [{ action: "todoAsk.answer", fields: { target: code(), answer: "done", words } }],
  ...extra,
});

describe("Missy 正在問一件待辦時傳檔案（票 #527、#543）", () => {
  const WARRANTY = () => scriptedFileReader({}, () => ({ status: "ok", reply: "保固 3 年。" })).reader;
  const PHOTO = { name: "型錄.png", pages: [testPage("482913")] };

  it("附了檔案的那一句：照常回答檔案，模型誤當成回答也不算數，那件還在問", async () => {
    let code: string | undefined;
    const world = await setup((asked) => {
      code ??= asked[0]?.code;
      return misread(() => code, "保固幾年", { file: { use: "answer" } });
    }, WARRANTY());
    await world.send("嗨");

    const { body } = await world.send("保固幾年", true, [], { file: PHOTO });

    expect(body.actions ?? []).toEqual([]);
    expect(body.reply).toBe("保固 3 年。");
    await world.send("嗨");
    expect(world.listed().map((entry) => entry.name)).toEqual(["寄擴點報價給林經理"]);
  });

  it("接著問先前那份檔案：先請手機帶上檔案，不順便回答那件", async () => {
    let code: string | undefined;
    const world = await setup((asked) => {
      code ??= asked[0]?.code;
      return misread(() => code, "那保固呢", { file: { use: "answer" } });
    });

    const { body } = await world.send("那保固呢", true, [], { has_file: true });

    expect(body.actions ?? []).toEqual([]);
    expect((body as { file?: { outcome?: string } }).file?.outcome).toBe("CHAT_FILE_OUTCOME_NEEDED");
  });
});
