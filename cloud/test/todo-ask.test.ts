// 票 #543（Tom 定案）：提問就是待辦。從使用者路徑驗：整理完會議拿到那件待辦、三種回答走待辦動作、
// 復原連階段一起退、每天最多主動拿出兩件、舊版 App 照一般待辦讀。
import { env, runInDurableObject } from "cloudflare:test";
import { create, fromJson, toJson, type JsonValue } from "@bufbuild/protobuf";
import { timestampFromDate } from "@bufbuild/protobuf/wkt";
import fc from "fast-check";
import { describe, expect, it } from "vitest";

import { AssignDraftSchema, DealStage, DraftAssignmentTarget } from "../../contract/gen/ts/missy/v2/deal_pb.js";
import { SummarizeFailure } from "../../contract/gen/ts/missy/v2/summarization_pb.js";
import {
  TodoActionKind,
  TodoActionSchema,
  TodoAskListSchema,
  TodoState,
  type TodoCard,
} from "../../contract/gen/ts/missy/v2/todo_pb.js";
import { dealProgress } from "../src/dealProgress";
import { recordHumanStageChange } from "../src/dealStageAuto";
import { openTodos } from "../src/morningBrief";
import { migrate, SCHEMA_VERSION, type SqlExecutor } from "../src/migrations";
import { createFakeProviders, setProviderOverride } from "../src/providers";
import { estimateTextTokens } from "../src/draftProtocol";
import { mintTraceId, WorkspaceId } from "../src/ids";
import { buildTodoAskDecisionUser, TODO_ASK_DECISION_SYSTEM, type TodoAskDecisionInput, type TodoAskDecisionOutput } from "../src/todoAskPrompt";
import { askedTodos, purgeExpiredTodoAskQuotes, suppressedAskTopics } from "../src/todoAsk";
import { loadTodoAskEvalContext, type TodoAskEvalContext } from "../src/todoAskContext";
import { evaluateDraftTodoAsk, tryAutoEvaluateDraftInDo, type TodoAskRouteDeps } from "../src/todoAskRoute";
import { call, makeApp, pullTranscription, runWorkspaceAlarm, tokenFor, uniqueWorkspace, uploadSegments, type TestApp } from "./support";

const DAY = 24 * 60 * 60 * 1000;
const MONDAY = Date.parse("2026-12-29T03:00:00.000Z");

type Ask = Extract<TodoAskDecisionOutput, { ask: true }>;

const askFor = (dealName: string, over: Partial<Ask> = {}): Ask => ({
  ask: true,
  trigger: "post_meeting",
  existingTodoId: "",
  itemId: "proposal_and_quote_sent",
  topicKey: "proposal_and_quote_sent",
  reason: "下週一預算送審，報價還沒確認送出。",
  options: { done: "送了", notYet: "還沒", skip: "不用送" },
  targetStage: DealStage.NEGOTIATION,
  sourceExcerpt: "預算由總部核准",
  todoText: `寄${dealName}報價給林經理`,
  todoDueDate: "",
  notYetDueDate: "",
  ...over,
});

/** 商機 id 只收英數，畫面名稱照樣用中文。 */
const DEAL_IDS: Readonly<Record<string, string>> = { 擴點: "deal_main", 甲: "deal_a", 乙: "deal_b", 丙: "deal_c" };
const idOf = (deal: string): string => DEAL_IDS[deal] as string;

async function workspaceWithDeals(deals: readonly string[], stage: DealStage = DealStage.PROPOSAL) {
  const workspace = uniqueWorkspace();
  const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(workspace));
  await runInDurableObject(stub, (_instance, state) => {
    const sql = state.storage.sql as unknown as SqlExecutor;
    migrate(sql);
    const now = new Date(MONDAY).toISOString();
    sql.exec(
      "INSERT INTO brand (brand_id, display_name, note, revision, created_at, updated_at) VALUES ('brand_q', '晴禾選品', '', 1, ?, ?)",
      now,
      now,
    );
    for (const deal of deals) {
      sql.exec(
        `INSERT INTO deal (deal_id, brand_id, short_name, stage, stage_human, stage_revision, revision, created_at, updated_at)
         VALUES (?, 'brand_q', ?, ?, 0, 0, 1, ?, ?)`,
        idOf(deal),
        deal,
        stage,
        now,
        now,
      );
    }
  });
  return { workspace, stub, token: await tokenFor(workspace) };
}

/** 假模型照商機回指定的判斷；時鐘可以往後撥。 */
function harness(decide: (input: TodoAskDecisionInput) => TodoAskDecisionOutput | Promise<TodoAskDecisionOutput>) {
  const clock = { now: MONDAY };
  const seen: TodoAskDecisionInput[] = [];
  const app = makeApp({
    now: () => clock.now,
    providers: createFakeProviders({
      llm: {
        judgeTodoAsk: (input: TodoAskDecisionInput) => {
          seen.push(input);
          return decide(input);
        },
      },
    }),
  });
  return { app, clock, seen };
}

async function meeting(app: TestApp, token: string, recording: string, deal: string): Promise<string> {
  const created = await call<{ draftId: string }>(app, "POST", `/v1/recordings/${recording}/draft`, {
    token,
    json: {
      brandId: "brand_q",
      dealId: idOf(deal),
      startedAt: "2026-12-29T03:00:00.000Z",
      durationMs: 120000,
      segmentCount: 1,
      timezone: "Asia/Taipei",
      transcript: [{ speakerLabel: "林經理", startMs: 0, endMs: 8000, text: "下週一預算要送審，報價要一起附進去。" }],
    },
  });
  expect(created.status).toBe(201);
  return created.body.draftId;
}

async function asks(app: TestApp, token: string): Promise<TodoCard[]> {
  const res = await call<JsonValue>(app, "GET", "/v1/todos/asks", { token });
  expect(res.status).toBe(200);
  return fromJson(TodoAskListSchema, res.body, { ignoreUnknownFields: true }).todos;
}

let mutation = 0;
async function act(
  app: TestApp,
  token: string,
  workspace: string,
  card: { todoId: string; revision: bigint },
  kind: TodoActionKind,
  extra: { snoozeUntil?: number; dueDate?: string } = {},
): Promise<string> {
  mutation += 1;
  const res = await call<{ status: string }>(app, "POST", `/v1/todos/${card.todoId}/actions`, {
    token,
    json: toJson(
      TodoActionSchema,
      create(TodoActionSchema, {
        mutation: { workspaceId: workspace, clientMutationId: `m_ask_${mutation}`, entityId: card.todoId, baseRevision: card.revision },
        kind,
        ...(extra.snoozeUntil === undefined ? {} : { snoozeUntil: timestampFromDate(new Date(extra.snoozeUntil)) }),
        ...(extra.dueDate === undefined ? {} : { dueDate: extra.dueDate }),
      }),
    ),
  });
  expect(res.status).toBe(200);
  return res.body.status;
}

async function inDb<T>(workspace: string, read: (sql: SqlExecutor) => T): Promise<T> {
  const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(workspace));
  return runInDurableObject(stub, (_instance, state) => read(state.storage.sql as unknown as SqlExecutor));
}

const stageOf = (workspace: string, deal: string): Promise<number> =>
  inDb(workspace, (sql) => Number((sql.exec("SELECT stage FROM deal WHERE deal_id = ?", idOf(deal)).one() as { stage: number }).stage));

const progressDone = (workspace: string, deal: string): Promise<boolean> =>
  inDb(workspace, (sql) =>
    dealProgress(sql, idOf(deal)).entries.some((entry) => entry.itemId === "proposal_and_quote_sent" && entry.done),
  );

/** 使用者自己建的那件：沒有提問、不屬於任何草稿。 */
const insertMine = (workspace: string) => inDb(workspace, (sql) => {
  sql.exec(
    `INSERT INTO todo (todo_id, draft_id, text, due_state, due_source, state, accepts_input, quick_replies_json, revision, deal_id)
     VALUES ('todo_mine', '', '寄報價', 1, 1, ?, 0, '[]', 1, 'deal_main')`,
    TodoState.ADDED,
  );
});

const only = (cards: TodoCard[]): TodoCard => {
  expect(cards).toHaveLength(1);
  return cards[0] as TodoCard;
};

describe("Missy 要拿出來問的事就是待辦（票 #543）", () => {
  it("升級保留既有待辦，第一階段的提問表整個拿掉", async () => {
    const workspace = uniqueWorkspace();
    const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(workspace));
    const result = await runInDurableObject(stub, (_instance, state) => {
      const sql = state.storage.sql as unknown as SqlExecutor;
      for (const table of sql.exec("SELECT name FROM sqlite_master WHERE type = 'table'").toArray() as { name: string }[]) {
        sql.exec(`DROP TABLE "${table.name}"`);
      }
      migrate(sql, 45);
      sql.exec(
        `INSERT INTO todo (todo_id, draft_id, text, due_state, due_source, state, accepts_input, quick_replies_json, revision)
         VALUES ('todo_old', '', '舊的待辦', 1, 1, ?, 0, '[]', 3)`,
        TodoState.ADDED,
      );
      const latest = migrate(sql);
      return {
        latest,
        rerun: migrate(sql),
        old: sql.exec("SELECT text, revision, ask_json, ask_show FROM todo WHERE todo_id = 'todo_old'").one(),
        phaseOne: sql.exec("SELECT name FROM sqlite_master WHERE name LIKE 'progress_ask%'").toArray().length,
      };
    });
    expect(result.latest).toBe(SCHEMA_VERSION);
    expect(result.rerun).toBe(SCHEMA_VERSION);
    expect(result.old).toEqual({ text: "舊的待辦", revision: 3, ask_json: null, ask_show: 0 });
    expect(result.phaseOne).toBe(0);
  });

  it("整理完會議就拿得到那件待辦，帶為什麼現在拿出來與三顆鈕；別的租戶看不到", async () => {
    const { token } = await workspaceWithDeals(["擴點"]);
    const other = await workspaceWithDeals(["擴點"]);
    const { app } = harness((input) => askFor(input.deal.dealName));
    const draftId = await meeting(app, token, "rec_1", "擴點");

    const card = only(await asks(app, token));
    expect(card.text).toBe("寄擴點報價給林經理");
    expect(card.state).toBe(TodoState.ADDED);
    expect(card.dealShortName).toBe("擴點");
    expect(card.draftId).toBe(draftId);
    expect(card.ask?.reason).toBe("下週一預算送審，報價還沒確認送出。");
    expect([card.ask?.doneLabel, card.ask?.notYetLabel, card.ask?.skipLabel]).toEqual(["送了", "還沒", "不用送"]);
    expect(card.ask?.surfacedDate).toBe("2026-12-29");
    expect(card.ask?.quote).toBe("預算由總部核准");
    expect(card.ask?.quoteDraftId).toBe(draftId);
    expect(await asks(app, other.token)).toHaveLength(0);
  });

  it("每天最多主動拿出兩件、同一商機一件；沒拿出來的隔天再拿", async () => {
    const { token } = await workspaceWithDeals(["甲", "乙", "丙"]);
    let topic = 0;
    const { app, clock } = harness((input) => {
      topic += 1;
      return askFor(input.deal.dealName, { topicKey: `t${topic}`, itemId: "", todoText: `第${topic}件` });
    });
    await meeting(app, token, "rec_a", "甲");
    await meeting(app, token, "rec_a2", "甲");
    await meeting(app, token, "rec_b", "乙");
    await meeting(app, token, "rec_c", "丙");
    const surfaced = async () =>
      (await asks(app, token)).filter((card) => card.ask?.surfacedDate !== "").map((card) => card.text).sort();

    expect(await surfaced()).toEqual(["第1件", "第3件"]);
    expect(await asks(app, token)).toHaveLength(4);
    clock.now += DAY;
    expect(await surfaced()).toEqual(["第1件", "第2件", "第3件", "第4件"]);
  });

  it("按送了：完成並推階段、記推進項目；過很久按復原一起退回", async () => {
    const { token, workspace } = await workspaceWithDeals(["擴點"]);
    const { app, clock } = harness((input) => askFor(input.deal.dealName));
    await meeting(app, token, "rec_1", "擴點");

    await act(app, token, workspace, only(await asks(app, token)), TodoActionKind.COMPLETE);
    const done = only(await asks(app, token));
    expect(done.state).toBe(TodoState.DONE);
    expect(done.ask?.resultText).toBe("已記下完成，階段從「提案／報價」改為「議價」。");
    expect(await stageOf(workspace, "擴點")).toBe(DealStage.NEGOTIATION);
    expect(await progressDone(workspace, "擴點")).toBe(true);

    clock.now += 60_000;
    await act(app, token, workspace, done, TodoActionKind.ADD);
    const back = only(await asks(app, token));
    expect(back.state).toBe(TodoState.ADDED);
    expect(back.ask?.resultText).toBe("已復原，階段回到「提案／報價」。");
    expect(await stageOf(workspace, "擴點")).toBe(DealStage.PROPOSAL);
    expect(await progressDone(workspace, "擴點")).toBe(false);
  });

  it("後來有人改過階段，復原不蓋掉並說清楚", async () => {
    const { token, workspace } = await workspaceWithDeals(["擴點"]);
    const { app } = harness((input) => askFor(input.deal.dealName));
    await meeting(app, token, "rec_1", "擴點");
    await act(app, token, workspace, only(await asks(app, token)), TodoActionKind.COMPLETE);
    await inDb(workspace, (sql) => {
      recordHumanStageChange(sql, "deal_main", DealStage.NEGOTIATION, DealStage.WON, "2026-12-29T04:00:00.000Z");
    });

    await act(app, token, workspace, only(await asks(app, token)), TodoActionKind.ADD);
    const back = only(await asks(app, token));
    expect(back.state).toBe(TodoState.ADDED);
    expect(back.ask?.resultText).toBe("已復原。階段後來改過，所以沒有改回。");
    expect(await stageOf(workspace, "擴點")).toBe(DealStage.WON);
  });

  it("做完會到成交時不直接改，先問", async () => {
    const { token, workspace } = await workspaceWithDeals(["擴點"], DealStage.NEGOTIATION);
    const { app } = harness((input) => askFor(input.deal.dealName, { targetStage: DealStage.WON, itemId: "" }));
    await meeting(app, token, "rec_1", "擴點");
    await act(app, token, workspace, only(await asks(app, token)), TodoActionKind.COMPLETE);
    const done = only(await asks(app, token));
    expect(done.ask?.needsWonConfirm).toBe(true);
    expect(done.ask?.resultText).toBe("要標成成交嗎？我還沒幫你改。");
    expect(await stageOf(workspace, "擴點")).toBe(DealStage.NEGOTIATION);
  });

  it("按不用送：移除、同一商機同一件事不再拿出來；復原後又可以", async () => {
    const { token, workspace } = await workspaceWithDeals(["擴點"]);
    const { app, clock, seen } = harness((input) => askFor(input.deal.dealName, { itemId: "" }));
    await meeting(app, token, "rec_1", "擴點");
    await act(app, token, workspace, only(await asks(app, token)), TodoActionKind.REMOVE);
    const removed = only(await asks(app, token));
    expect(removed.state).toBe(TodoState.DISMISSED);

    clock.now += DAY;
    await meeting(app, token, "rec_2", "擴點");
    expect(seen.at(-1)?.suppressedTopics).toEqual(["proposal_and_quote_sent"]);
    expect((await asks(app, token)).filter((card) => card.state === TodoState.ADDED)).toHaveLength(0);

    await act(app, token, workspace, removed, TodoActionKind.ADD);
    await meeting(app, token, "rec_3", "擴點");
    expect(seen.at(-1)?.suppressedTopics).toEqual([]);
  });

  it("還沒（沒有日期）就稍後，隔天再拿出來要算進當天上限", async () => {
    const { token, workspace } = await workspaceWithDeals(["甲", "乙", "丙"]);
    let topic = 0;
    const { app, clock } = harness((input) => {
      topic += 1;
      return askFor(input.deal.dealName, { topicKey: `t${topic}`, itemId: "" });
    });
    await meeting(app, token, "rec_a", "甲");
    await act(app, token, workspace, only(await asks(app, token)), TodoActionKind.SNOOZE, { snoozeUntil: MONDAY + DAY });
    expect(only(await asks(app, token)).ask?.surfacedDate).toBe("");

    clock.now = MONDAY + DAY + 60_000;
    await meeting(app, token, "rec_b", "乙");
    await meeting(app, token, "rec_c", "丙");
    const shown = (await asks(app, token)).filter((card) => card.ask?.surfacedDate === "2026-12-30");
    expect(shown.map((card) => card.dealShortName).sort()).toEqual(["乙", "甲"]);
  });

  it("還沒（改日期）後到期前不再拿出來；復原把日期改回去", async () => {
    const { token, workspace } = await workspaceWithDeals(["擴點"]);
    const { app, clock } = harness((input) => askFor(input.deal.dealName, { notYetDueDate: "2027-01-03" }));
    await meeting(app, token, "rec_1", "擴點");
    const first = only(await asks(app, token));
    expect(first.ask?.notYetDueDate).toBe("2027-01-03");

    await act(app, token, workspace, first, TodoActionKind.REPLY, { dueDate: "2027-01-03" });
    const later = only(await asks(app, token));
    expect(later.due?.dueDate).toBe("2027-01-03");
    expect(later.ask?.surfacedDate).toBe("");
    // 對話框那張卡要能顯示「回過了」並給復原：說好的那天到之前都帶著，到了就不再帶。
    expect(later.ask?.resultText).toBe("好，1月3日再拿出來。");
    const week = await tokenFor(workspace, undefined, 7 * 24 * 60 * 60);
    clock.now = MONDAY + 3 * DAY;
    expect(only(await asks(app, week)).ask?.resultText).toBe("好，1月3日再拿出來。");
    clock.now = MONDAY + 5 * DAY;
    expect(only(await asks(app, week)).ask?.resultText).toBe("");
    clock.now = MONDAY;

    await act(app, token, workspace, later, TodoActionKind.ADD);
    const back = only(await asks(app, token));
    expect(back.due?.dueDate ?? "").toBe("");
    expect(back.ask?.surfacedDate).toBe("2026-12-29");
  });

  it("說好的日子還沒到：商機頁有這件待辦，但不主動拿出來、早報也不挑它", async () => {
    const { token, workspace } = await workspaceWithDeals(["擴點"]);
    const { app } = harness((input) => askFor(input.deal.dealName, { trigger: "agreed_date", todoDueDate: "2027-01-05" }));
    await meeting(app, token, "rec_1", "擴點");
    const card = only(await asks(app, token));
    expect(card.due?.dueDate).toBe("2027-01-05");
    expect(card.ask?.surfacedDate).toBe("");
    const brief = await inDb(workspace, (sql) => openTodos(sql, "deal_main", MONDAY).map((todo) => todo.todoId));
    expect(brief).not.toContain(card.todoId);
    const onDay = await inDb(workspace, (sql) =>
      openTodos(sql, "deal_main", Date.parse("2027-01-05T03:00:00.000Z")).map((todo) => todo.todoId),
    );
    expect(onDay).toContain(card.todoId);
  });

  it("掛在沒日期的既有待辦上、講定了哪一天：把那天記到待辦上，到那天才拿出來", async () => {
    const { token, workspace } = await workspaceWithDeals(["擴點"]);
    await inDb(workspace, (sql) => {
      sql.exec(
        `INSERT INTO todo (todo_id, draft_id, text, due_state, due_source, state, accepts_input, quick_replies_json, revision, deal_id)
         VALUES ('todo_mine', '', '寄報價', 1, 1, ?, 0, '[]', 1, 'deal_main')`,
        TodoState.ADDED,
      );
    });
    const { app } = harness((input) =>
      askFor(input.deal.dealName, { existingTodoId: "todo_mine", todoText: "", trigger: "agreed_date", todoDueDate: "2027-01-05" }),
    );
    await meeting(app, token, "rec_1", "擴點");
    const card = only(await asks(app, token));
    expect(card.due?.dueDate).toBe("2027-01-05");
    expect(card.ask?.surfacedDate).toBe("");
  });

  it("舊版 App 讀到還沒到期的這種待辦：除了多一個它不認得的 ask，就是一件一般的已加入待辦", async () => {
    const { token } = await workspaceWithDeals(["擴點"]);
    const { app } = harness((input) => askFor(input.deal.dealName, { trigger: "agreed_date", todoDueDate: "2027-01-05" }));
    const draftId = await meeting(app, token, "rec_1", "擴點");
    // 舊版 App 從草稿拿這件待辦；它只認得下面這些欄位，其他的略過。
    const draft = await call<{ todos: Record<string, unknown>[] }>(app, "GET", `/v1/drafts/${draftId}`, { token });
    const card = draft.body.todos.find((todo) => todo["ask"] !== undefined) as Record<string, unknown>;
    const known = ["workspaceId", "todoId", "draftId", "text", "due", "sourceRef", "state", "snoozedUntil", "acceptsInput",
      "quickReplies", "revision", "reminderTitle", "dealId", "closeSource", "autoState", "dealShortName"];
    expect(Object.keys(card).filter((key) => !known.includes(key))).toEqual(["ask"]);
    expect(card).toMatchObject({ state: "TODO_STATE_ADDED", text: "寄擴點報價給林經理", due: { dueDate: "2027-01-05" } });
  });

  it("同一件事已經有待辦就掛在那件上，不另外開一件", async () => {
    const { token, workspace } = await workspaceWithDeals(["擴點"]);
    await inDb(workspace, (sql) => {
      sql.exec(
        `INSERT INTO todo (todo_id, draft_id, text, due_state, due_source, state, accepts_input, quick_replies_json, revision, deal_id)
         VALUES ('todo_mine', '', '寄報價', 1, 1, ?, 0, '[]', 1, 'deal_main')`,
        TodoState.ADDED,
      );
    });
    const { app, seen } = harness((input) => askFor(input.deal.dealName, { existingTodoId: "todo_mine", todoText: "" }));
    await meeting(app, token, "rec_1", "擴點");
    expect(seen[0]?.openTodos.map((todo) => todo.todoId)).toContain("todo_mine");
    const card = only(await asks(app, token));
    expect(card.todoId).toBe("todo_mine");
    expect(card.text).toBe("寄報價");
    expect(card.ask?.surfacedDate).toBe("2026-12-29");
  });

  it("Missy 找到答案就附原句完成、不推階段；使用者按復原回到待辦", async () => {
    const { token, workspace } = await workspaceWithDeals(["擴點"]);
    await inDb(workspace, (sql) => {
      sql.exec(
        `INSERT INTO todo (todo_id, draft_id, text, due_state, due_source, state, accepts_input, quick_replies_json, revision, deal_id)
         VALUES ('todo_mine', '', '寄報價', 1, 1, ?, 0, '[]', 1, 'deal_main')`,
        TodoState.ADDED,
      );
    });
    let excerpt = "報價昨天寄了";
    const { app } = harness(() => ({ ask: false, reasonCode: "already_covered", completeTodoId: "todo_mine", sourceExcerpt: excerpt }));
    const state = () =>
      inDb(workspace, (sql) => sql.exec("SELECT state, close_source_json, revision FROM todo WHERE todo_id = 'todo_mine'").one()) as Promise<{
        state: number;
        close_source_json: string | null;
        revision: number;
      }>;

    // 原句在這場找不到＝沒有依據，不能完成。
    await meeting(app, token, "rec_1", "擴點");
    expect((await state()).state).toBe(TodoState.ADDED);

    excerpt = "下週三再對欄位";
    await meeting(app, token, "rec_2", "擴點");
    const closed = await state();
    expect(closed.state).toBe(TodoState.DONE);
    expect(closed.close_source_json).toContain("下週三再對欄位");
    expect(await stageOf(workspace, "擴點")).toBe(DealStage.PROPOSAL);
    // 手機只靠這份清單知道舊會議那件被收掉了：首頁才不會還列著它。
    const listed = only(await asks(app, token));
    expect(listed).toMatchObject({ todoId: "todo_mine", state: TodoState.DONE });
    expect(listed.closeSource?.suggestionId).toMatch(/^missy:/);
    expect(listed.ask).toBeUndefined();

    await act(app, token, workspace, { todoId: "todo_mine", revision: BigInt(closed.revision) }, TodoActionKind.ADD);
    expect(await state()).toMatchObject({ state: TodoState.ADDED, close_source_json: null });
  });

  it("判斷期間這場被刪掉就不再新增", async () => {
    const { token, workspace } = await workspaceWithDeals(["擴點"]);
    let app!: TestApp;
    ({ app } = harness(async (input) => {
      const deleted = await call(app, "POST", "/v1/recordings/rec_1/private-deletion", {
        token,
        json: { mutation: { workspaceId: workspace, clientMutationId: "m_private", entityId: "rec_1" }, deletionId: "privdel_1" },
      });
      expect(deleted.status).toBe(200);
      return askFor(input.deal.dealName);
    }));
    await meeting(app, token, "rec_1", "擴點");
    expect(await asks(app, token)).toHaveLength(0);
    expect(await inDb(workspace, (sql) => sql.exec("SELECT todo_id FROM todo WHERE ask_json IS NOT NULL").toArray())).toHaveLength(0);
  });

  it("原句到期就清掉，待辦還在", async () => {
    const { token, workspace } = await workspaceWithDeals(["擴點"]);
    const { app } = harness((input) => askFor(input.deal.dealName));
    await meeting(app, token, "rec_1", "擴點");
    await inDb(workspace, (sql) => purgeExpiredTodoAskQuotes(sql, "2027-03-01T00:00:00.000Z"));
    const stored = await inDb(workspace, (sql) => sql.exec("SELECT ask_json FROM todo WHERE ask_json IS NOT NULL").one()) as { ask_json: string };
    expect(stored.ask_json).not.toContain("預算由總部核准");
    expect(only(await asks(app, token)).ask?.quote).toBe("");
  });

  it("背景資料只看同一商機的會議、信件、筆記、案情與做完或移除的待辦", async () => {
    const { workspace } = await workspaceWithDeals(["擴點", "甲"]);
    const context = await inDb(workspace, (sql) => {
      sql.exec(
        `INSERT INTO draft (draft_id, recording_id, brand_id, deal_id, state, framework_json, transcript_meta_json, revision, created_at)
         VALUES ('d_prev', 'r_prev', 'brand_q', 'deal_main', 1, '{}', '{}', 1, '2026-12-22T03:00:00.000Z'),
                ('d_curr', 'r_curr', 'brand_q', 'deal_main', 1, '{}', '{}', 1, '2026-12-29T03:00:00.000Z'),
                ('d_other', 'r_other', 'brand_q', 'deal_a', 1, '{}', '{}', 1, '2026-12-25T03:00:00.000Z')`,
      );
      sql.exec("INSERT INTO summary (draft_id, conclusion) VALUES ('d_prev', '前一場已交報價單'), ('d_curr', '今天談訓練'), ('d_other', '別案秘密')");
      sql.exec(
        `INSERT INTO mail_record (message_id, brand_id, deal_id, sender_email, sender_name, received_ms, day, excerpt)
         VALUES ('m1', 'brand_q', 'deal_main', 'a@b.test', '林經理', 1000, '2026-12-26', '報價單已收到'),
                ('m2', 'brand_q', 'deal_a', 'x@y.test', '陳總', 1001, '2026-12-27', '別案信件')`,
      );
      sql.exec(
        `INSERT INTO deal_note (note_id, deal_id, text, occurred_on, revision, created_at, updated_at)
         VALUES ('n1', 'deal_main', '對話補記：已給財務報價', '2026-12-27', 1, '2026-12-27T00:00:00.000Z', '2026-12-27T00:00:00.000Z'),
                ('n2', 'deal_a', '別案筆記', '2026-12-27', 1, '2026-12-27T00:00:00.000Z', '2026-12-27T00:00:00.000Z')`,
      );
      sql.exec(
        `INSERT INTO todo (todo_id, draft_id, text, due_state, due_source, state, accepts_input, quick_replies_json, revision, deal_id, done_ms, removed_at)
         VALUES ('t1', '', '高層簡報', 1, 1, ?, 0, '[]', 1, 'deal_main', ?, NULL),
                ('t2', '', '寄樣品', 1, 1, ?, 0, '[]', 1, 'deal_main', 0, '2026-12-28T00:00:00.000Z'),
                ('t3', '', '別案待辦', 1, 1, ?, 0, '[]', 1, 'deal_a', ?, NULL)`,
        TodoState.DONE,
        MONDAY,
        TodoState.DISMISSED,
        TodoState.DONE,
        MONDAY,
      );
      return loadTodoAskEvalContext(sql, "d_curr");
    });
    expect(context?.input.priorMeetings?.map((m) => m.summary)).toEqual(["前一場已交報價單"]);
    expect(context?.input.priorMails?.map((m) => m.excerpt)).toEqual(["報價單已收到"]);
    const chat = context?.input.priorChatAndNotes?.map((entry) => entry.text) ?? [];
    expect(chat).toContain("高層簡報（已完成）");
    expect(chat).toContain("寄樣品（使用者移除，不用做）");
    expect(chat).toContain("對話補記：已給財務報價");
    expect(JSON.stringify(context)).not.toContain("別案");
  });

  it("歸案回執重送只判斷一次；改歸別的商機後提問拿掉、待辦照一般待辦跟著走", async () => {
    const { workspace, token } = await workspaceWithDeals(["擴點", "甲"]);
    const { app, seen } = harness((input) =>
      input.deal.dealName === "擴點" ? askFor("擴點", { sourceExcerpt: "下週送審" }) : { ask: false, reasonCode: "no_stage_blocker", completeTodoId: "", sourceExcerpt: "" },
    );
    await inDb(workspace, (sql) => {
      sql.exec(
        `INSERT INTO draft (draft_id, recording_id, brand_id, deal_id, state, framework_json, transcript_meta_json, revision, created_at)
         VALUES ('draft_later', 'rec_later', 'brand_q', NULL, 1, '{}', '{}', 1, '2026-12-29T03:00:00.000Z')`,
      );
      sql.exec("INSERT INTO summary (draft_id, conclusion) VALUES ('draft_later', '下週送審')");
    });
    const assign = async (dealId: string, revision: bigint) => {
      const res = await call<{ receipt: { status: string } }>(app, "POST", "/v1/drafts/draft_later/assignments", {
        token,
        json: toJson(
          AssignDraftSchema,
          create(AssignDraftSchema, {
            mutation: { workspaceId: workspace, entityId: "draft_later", baseRevision: revision, clientMutationId: `assign_${revision}` },
            target: DraftAssignmentTarget.EXISTING_DEAL,
            dealId,
          }),
        ),
      });
      expect(res.body.receipt.status).toBe("RECEIPT_STATUS_APPLIED");
    };
    await assign("deal_main", 1n);
    await assign("deal_main", 1n);
    expect(seen).toHaveLength(1);
    const first = only(await asks(app, token));
    expect(first.ask?.quote).toBe("下週送審");

    await assign("deal_a", 2n);
    expect(await asks(app, token)).toHaveLength(0);
    const moved = await inDb(workspace, (sql) => sql.exec("SELECT deal_id, state, ask_json FROM todo WHERE todo_id = ?", first.todoId).one());
    expect(moved).toEqual({ deal_id: "deal_a", state: TodoState.ADDED, ask_json: null });
  });

  it("信件裡的句子不能當成這場的原句", async () => {
    const { token, workspace } = await workspaceWithDeals(["擴點"]);
    await inDb(workspace, (sql) => {
      sql.exec(
        "INSERT INTO mail_record (message_id, brand_id, deal_id, sender_email, sender_name, received_ms, day, excerpt) VALUES ('m1', 'brand_q', 'deal_main', 'a@example.test', 'A', 1, '2026-12-27', '報價要附在信裡')",
      );
    });
    const { app } = harness((input) => askFor(input.deal.dealName, { sourceExcerpt: "報價要附在信裡" }));
    await meeting(app, token, "rec_1", "擴點");
    expect(only(await asks(app, token)).ask?.quote).toBe("");
  });

  it("非同步整理：手機看到草稿編號時，那件待辦已經在了", async () => {
    const { token, workspace } = await workspaceWithDeals(["擴點"]);
    const draftIdDuringJudgement: string[] = [];
    let app!: TestApp;
    const providers = createFakeProviders({
      llm: {
        judgeTodoAsk: async (input: TodoAskDecisionInput) => {
          draftIdDuringJudgement.push((await pullTranscription(app, token, "rec_async")).body.draftId ?? "");
          return askFor(input.deal.dealName, { sourceExcerpt: "" });
        },
      },
    });
    app = makeApp({ providers, now: () => Date.now() });
    setProviderOverride(workspace, providers);
    try {
      // 手機在上傳最後一段時把要整理到哪個商機帶在標頭上。
      // 手機在上傳分段時把要整理到哪個商機帶在標頭上。
      await uploadSegments(app, token, "rec_async", 1, {
        headers: {
          "x-timezone": "Asia/Taipei",
          "x-duration-ms": "600000",
          "x-segment-count": "1",
          "x-brand-id": "brand_q",
          "x-deal-id": "deal_main",
        },
      });
      for (let turn = 0; turn < 6 && draftIdDuringJudgement.length === 0; turn += 1) await runWorkspaceAlarm(workspace);
      expect(draftIdDuringJudgement).toEqual([""]);
      expect((await pullTranscription(app, token, "rec_async")).body.draftId).not.toBe("");
      expect(only(await asks(app, token)).ask?.doneLabel).toBe("送了");
    } finally {
      setProviderOverride(workspace, null);
    }
  });

  it("預扣涵蓋系統提示與完整輸入；判斷失敗退款一次、結算後寫入失敗不再退款", async () => {
    const evalCtx: TodoAskEvalContext = {
      dealId: "deal_main",
      brandId: "brand_q",
      draftId: "draft_q",
      occurredAt: "2026-12-29T03:00:00.000Z",
      input: {
        deal: { brandName: "晴禾選品", dealName: "擴點", stage: 2, stageLabel: "提案／報價", nextStage: 3, nextStageLabel: "議價" },
        meeting: { summary: "討論五店導入", highlights: ["預算下週送審"], transcriptLines: [] },
        completedItems: [],
        openTodos: [],
        openWatches: [],
        suppressedTopics: [],
      },
    };
    const run = async (judge: () => unknown) => {
      const ledger = { reserved: 0, settled: 0, refunded: 0 };
      const deps: TodoAskRouteDeps = {
        workspace: () => ({ workspaceId: WorkspaceId.parse("ws_quota_ask")! }),
        traceId: () => mintTraceId(),
        durableObject: () => ({
          listTodoAsks: async () => "{}",
          todoAskEvalContext: async () => evalCtx,
          applyTodoAskDecision: async () => {
            throw new Error("db write failed after settle");
          },
          hasTodoAskForDraft: async () => false,
          hasReceipt: async () => false,
        }),
        llm: () => createFakeProviders({ llm: { usage: { promptTokens: 100, completionTokens: 50, totalTokens: 150 }, judgeTodoAsk: judge } }).llm,
        now: () => MONDAY,
        spendQuota: async (_c, cost) => {
          ledger.reserved = cost.tokens;
          return "2026-12-29";
        },
        settleTokenQuota: async () => {
          ledger.settled += 1;
        },
        refundTokenQuota: async () => {
          ledger.refunded += 1;
        },
        jsonResponse: (payload, status) => new Response(JSON.stringify(payload), { status }),
      };
      const error = await evaluateDraftTodoAsk({} as never, "draft_q", deps).then(
        () => "",
        (thrown: Error) => thrown.message,
      );
      return { ...ledger, error };
    };
    const atLeast = estimateTextTokens(
      TODO_ASK_DECISION_SYSTEM + buildTodoAskDecisionUser({ now: new Date(MONDAY), ...evalCtx.input }),
    );
    const written = await run(() => askFor("擴點"));
    expect(written.reserved).toBeGreaterThanOrEqual(atLeast);
    expect(written).toMatchObject({ settled: 1, refunded: 0, error: "db write failed after settle" });
    expect(await run(() => SummarizeFailure.UPSTREAM_UNAVAILABLE)).toMatchObject({ settled: 0, refunded: 1, error: "" });
  });

  it("背景評估額度不足時不呼叫模型；夠用就照實際用量結算", async () => {
    const { workspace } = await workspaceWithDeals(["擴點"]);
    const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(workspace));
    const events = await runInDurableObject(stub, async (_instance, state) => {
      const sql = state.storage.sql as unknown as SqlExecutor;
      sql.exec(
        `INSERT INTO draft (draft_id, recording_id, brand_id, deal_id, state, framework_json, transcript_meta_json, revision, created_at)
         VALUES ('draft_b', 'rec_b', 'brand_q', 'deal_main', 1, '{}', '{}', 1, '2026-12-29T03:00:00.000Z')`,
      );
      const log: string[] = [];
      for (const allowed of [false, true]) {
        await tryAutoEvaluateDraftInDo({
          sql,
          workspaceId: WorkspaceId.parse(workspace)!,
          draftId: "draft_b",
          nowMs: MONDAY,
          transaction: (work) => state.storage.transactionSync(work),
          llm: createFakeProviders({
            llm: {
              usage: { promptTokens: 100, completionTokens: 50, totalTokens: 150 },
              judgeTodoAsk: () => {
                log.push("judge");
                return { ask: false, reasonCode: "already_covered" };
              },
            },
          }).llm,
          quota: {
            spend: async (tokens) => {
              log.push(tokens > 0 ? "spend" : "zero");
              return allowed ? "2026-12-29" : null;
            },
            settle: async (_day, _reserved, actual) => {
              log.push(`settle:${actual}`);
            },
          },
        });
      }
      return log;
    });
    expect(events).toEqual(["spend", "spend", "judge", "settle:150"]);
  });
});

describe("審查重現：人工內容、刪除、回覆與上限（票 #543）", () => {
  it("私人刪除後不再列出這場自動產生的提問", async () => {
    const { token, workspace } = await workspaceWithDeals(["擴點"]);
    const { app } = harness(() => askFor("擴點"));
    await meeting(app, token, "rec_1", "擴點");
    only(await asks(app, token));
    const res = await call(app, "POST", "/v1/recordings/rec_1/private-deletion", {
      token, json: { mutation: { workspaceId: workspace, clientMutationId: "m_del", entityId: "rec_1" } },
    });
    expect(res.status).toBe(200);
    expect(await asks(app, token)).toHaveLength(0);
    // 整件都是這場產出的：待辦本身也要不在，不能只是拿掉提問。
    expect(await inDb(workspace, (sql) => sql.exec("SELECT todo_id FROM todo WHERE todo_id LIKE 'todo_ask_%'").toArray())).toHaveLength(0);
  });

  it("刪掉提供完成依據的草稿後不再回傳該場摘錄", async () => {
    const { token, workspace } = await workspaceWithDeals(["擴點"]);
    let id = "";
    const { app } = harness(() => id === "" ? askFor("擴點") :
      { ask: false, reasonCode: "already_covered", completeTodoId: id, sourceExcerpt: "下週三再對欄位" });
    await meeting(app, token, "rec_1", "擴點");
    id = only(await asks(app, token)).todoId;
    await meeting(app, token, "rec_2", "擴點");
    expect(only(await asks(app, token)).closeSource?.quote).toBe("下週三再對欄位");
    const res = await call(app, "POST", "/v1/recordings/rec_2/draft-deletion", {
      token, json: { mutation: { workspaceId: workspace, clientMutationId: "m_del", entityId: "rec_2" },
        scope: "DRAFT_DELETION_SCOPE_DRAFT_ONLY" },
    });
    expect(res.status).toBe(200);
    expect(only(await asks(app, token)).closeSource?.quote ?? "").toBe("");
  });

  it("復原 Missy 自動完成後回到原來可回答的提問", async () => {
    const { token, workspace } = await workspaceWithDeals(["擴點"]);
    let id = "";
    const { app } = harness(() => id === "" ? askFor("擴點") :
      { ask: false, reasonCode: "already_covered", completeTodoId: id, sourceExcerpt: "下週三再對欄位" });
    await meeting(app, token, "rec_1", "擴點");
    const first = only(await asks(app, token));
    id = first.todoId;
    await meeting(app, token, "rec_2", "擴點");
    const closed = only(await asks(app, token));
    expect(closed.state).toBe(TodoState.DONE);
    expect(closed.ask).toBeUndefined();
    expect(await act(app, token, workspace, closed, TodoActionKind.ADD)).toBe("RECEIPT_STATUS_APPLIED");
    expect(only(await asks(app, token)).ask).toEqual(first.ask);
  });

  it("改到下週後第三天仍有結果可復原", async () => {
    const { token, workspace } = await workspaceWithDeals(["擴點"]);
    const { app, clock } = harness(() => askFor("擴點"));
    await meeting(app, token, "rec_1", "擴點");
    await act(app, token, workspace, only(await asks(app, token)), TodoActionKind.REPLY, { dueDate: "2027-01-05" });
    clock.now += 3 * DAY;
    const week = await tokenFor(workspace, undefined, 7 * 24 * 60 * 60);
    expect(only(await asks(app, week)).ask?.resultText).toBe("好，1月5日再拿出來。");
  });

  it("同步整理第一份草稿回應就含剛開的提問待辦", async () => {
    const { token } = await workspaceWithDeals(["擴點"]);
    const { app } = harness(() => askFor("擴點"));
    const res = await call<{ todos?: {todoId: string}[] }>(app, "POST", "/v1/recordings/rec_sync/draft", {
      token, json: { brandId: "brand_q", dealId: "deal_main", startedAt: "2026-12-29T03:00:00.000Z",
        durationMs: 120000, segmentCount: 1, timezone: "Asia/Taipei",
        transcript: [{ speakerLabel: "林經理", startMs: 0, endMs: 8000, text: "下週一預算要送審，報價要一起附進去。" }] },
    });
    expect(res.status).toBe(201);
    const created = only(await asks(app, token));
    expect(res.body.todos?.some(t => t.todoId === created.todoId)).toBe(true);
  });

  it("改過待辦文字後改歸新品牌保留人工內容", async () => {
    const { token, workspace } = await workspaceWithDeals(["擴點"]);
    const { app } = harness(() => askFor("擴點"));
    const draftId = await meeting(app, token, "rec_edit", "擴點");
    const card = only(await asks(app, token));
    const edit = await call<{status:string}>(app, "POST", `/v1/todos/${card.todoId}/actions`, {
      token, json: { mutation: { workspaceId: workspace, clientMutationId: "m_edit", entityId: card.todoId,
        baseRevision: String(card.revision) }, kind: "TODO_ACTION_KIND_UPDATE_TEXT", text: "我改過的報價" },
    });
    expect(edit.body.status).toBe("RECEIPT_STATUS_APPLIED");
    const read = async () => (await call<{revision:string; todos:{text:string}[]}>(app, "GET", `/v1/drafts/${draftId}`, {token})).body;
    const before = await read();
    expect(before.todos.map(t => t.text)).toContain("我改過的報價");
    const res = await call<{receipt:{status:string}}>(app, "POST", `/v1/drafts/${draftId}/brand-assignments`, {
      token, json: { mutation: { workspaceId: workspace, clientMutationId: "m_brand", entityId: draftId,
        baseRevision: before.revision }, target: "BRAND_ASSIGNMENT_TARGET_NEW_BRAND", displayName: "山霧設計" },
    });
    expect(res.body.receipt.status).toBe("RECEIPT_STATUS_APPLIED");
    expect((await read()).todos.map(t => t.text)).toContain("我改過的報價");
  });

  it("到期日按還沒稍後，明天再拿出時也算進上限", async () => {
    const { token, workspace } = await workspaceWithDeals(["甲", "乙", "丙"]);
    const { app, clock } = harness(({deal}) => askFor(deal.dealName,
      deal.dealName === "甲" ? {trigger: "agreed_date", todoDueDate: "2026-12-29"} : {}));
    await meeting(app, token, "rec_a", "甲");
    await act(app, token, workspace, only(await asks(app, token)), TodoActionKind.SNOOZE, { snoozeUntil: MONDAY + DAY });
    clock.now = MONDAY + DAY + 60_000;
    await meeting(app, token, "rec_b", "乙");
    await meeting(app, token, "rec_c", "丙");
    await asks(app, token);
    const { askedTodos } = await import("../src/todoAsk");
    expect(await inDb(workspace, sql => askedTodos(sql, clock.now))).toHaveLength(2);
  });

  const remove = (app: TestApp, token: string, workspace: string, recording: string, path: "private-deletion" | "draft-deletion") =>
    call(app, "POST", `/v1/recordings/${recording}/${path}`, {
      token, json: { mutation: { workspaceId: workspace, clientMutationId: `m_${path}_${recording}`, entityId: recording },
        ...(path === "draft-deletion" ? { scope: "DRAFT_DELETION_SCOPE_DRAFT_ONLY" } : {}) },
    });
  it("一般刪草稿：留下的提問待辦不再指向那場", async () => {
    const { token, workspace } = await workspaceWithDeals(["擴點"]);
    const { app } = harness(() => askFor("擴點"));
    await meeting(app, token, "rec_1", "擴點");
    const before = only(await asks(app, token));
    expect((await remove(app, token, workspace, "rec_1", "draft-deletion")).status).toBe(200);
    const after = only(await asks(app, token));
    expect(after.ask?.quoteDraftId).toBe("");
    expect(after.ask?.quote).toBe("");
    expect(after.revision > before.revision).toBe(true);
  });

  it("私人刪除：掛在別件待辦上的提問拿掉，那件待辦留著", async () => {
    const { token, workspace } = await workspaceWithDeals(["擴點"]);
    await insertMine(workspace);
    const { app } = harness(() => askFor("擴點", { existingTodoId: "todo_mine", todoText: "" }));
    await meeting(app, token, "rec_1", "擴點");
    expect(only(await asks(app, token)).todoId).toBe("todo_mine");
    expect((await remove(app, token, workspace, "rec_1", "private-deletion")).status).toBe(200);
    expect(await asks(app, token)).toHaveLength(0);
    expect(await inDb(workspace, (sql) => sql.exec("SELECT state, ask_json FROM todo WHERE todo_id = 'todo_mine'").one())).toEqual({
      state: TodoState.ADDED,
      ask_json: null,
    });
  });

  it("Missy 收掉時附的那句到期也清掉，待辦照舊完成", async () => {
    const { workspace, token } = await workspaceWithDeals(["擴點"]);
    await insertMine(workspace);
    const { app } = harness(() => ({ ask: false, reasonCode: "already_covered", completeTodoId: "todo_mine", sourceExcerpt: "下週三再對欄位" }));
    await meeting(app, token, "rec_1", "擴點");
    expect(only(await asks(app, token)).closeSource?.quote).toBe("下週三再對欄位");
    const { nextTodoAskQuoteExpiryMs } = await import("../src/todoAsk");
    expect(await inDb(workspace, (sql) => nextTodoAskQuoteExpiryMs(sql))).toBe(MONDAY + 30 * DAY);
    await inDb(workspace, (sql) => purgeExpiredTodoAskQuotes(sql, "2027-03-01T00:00:00.000Z"));
    const closed = only(await asks(app, token));
    expect(closed.closeSource?.quote).toBe("");
    expect(closed.state).toBe(TodoState.DONE);
    expect(await inDb(workspace, (sql) => nextTodoAskQuoteExpiryMs(sql))).toBeNull();
  });

  it("按還沒稍後：標明要等名額，拿到名額才再問", async () => {
    const { token, workspace } = await workspaceWithDeals(["擴點"]);
    const { app, clock } = harness(() => askFor("擴點", { trigger: "agreed_date", todoDueDate: "2026-12-29" }));
    await meeting(app, token, "rec_1", "擴點");
    const first = only(await asks(app, token));
    expect(first.ask?.awaitingTurn).toBe(false);
    await act(app, token, workspace, first, TodoActionKind.SNOOZE, { snoozeUntil: MONDAY + DAY });
    expect(only(await asks(app, token)).ask?.awaitingTurn).toBe(true);
    clock.now = MONDAY + DAY + 60_000;
    const { askedTodos } = await import("../src/todoAsk");
    // 到期日已過也一樣：還沒拿到名額就不算正在問。
    expect(await inDb(workspace, (sql) => askedTodos(sql, clock.now))).toHaveLength(0);
    const next = only(await asks(app, token));
    expect(next.ask?.awaitingTurn).toBe(false);
    expect(next.ask?.surfacedDate).toBe("2026-12-30");
  });
});

/** 一場會開出提問，下一場 Missy 依原句把那件收掉。 */
async function closableByMissy(seed?: (workspace: string) => Promise<string>) {
  const { workspace } = await workspaceWithDeals(["擴點", "甲"]);
  // 屬性測試會把時鐘撥過好幾天。
  const token = await tokenFor(workspace, undefined, 30 * 24 * 60 * 60);
  let id = "";
  const h = harness(({ deal }) => {
    if (id !== "") return { ask: false, reasonCode: "already_covered", completeTodoId: id, sourceExcerpt: "下週三再對欄位" };
    return seed === undefined && deal.dealName === "擴點"
      ? askFor("擴點")
      : { ask: false, reasonCode: "no_stage_blocker", completeTodoId: "", sourceExcerpt: "" };
  });
  const draftId = await meeting(h.app, token, "rec_1", "擴點");
  const todoId = seed === undefined ? only(await asks(h.app, token)).todoId : await seed(workspace);
  const card = async (): Promise<{ todoId: string; revision: bigint }> => ({
    todoId,
    revision: BigInt(Number((await row())["revision"])),
  });
  const row = (): Promise<Record<string, unknown>> =>
    inDb(workspace, (sql) => sql.exec("SELECT * FROM todo WHERE todo_id = ?", todoId).one() as Record<string, unknown>);
  const press = async (kind: TodoActionKind, extra: Parameters<typeof act>[5] = {}) =>
    act(h.app, token, workspace, await card(), kind, extra);
  const missyCompletes = async (): Promise<void> => {
    id = todoId;
    await meeting(h.app, token, "rec_2", "擴點");
    expect((await row())["state"]).toBe(TodoState.DONE);
  };
  return { ...h, token, workspace, draftId, todoId, card, row, press, missyCompletes };
}

const seedPlain = async (workspace: string): Promise<string> => {
  await insertMine(workspace);
  return "todo_mine";
};

/** 除了版號與「使用者碰過」的內部記號，整件都要比得回去。 */
const comparable = (row: Record<string, unknown>): Record<string, unknown> => {
  const { revision: _, ask_json: askJson, ...rest } = row;
  const { touched: __, ...ask } = typeof askJson === "string" ? (JSON.parse(askJson) as Record<string, unknown>) : {};
  return { ...rest, ask };
};

describe("復原 Missy 自動完成＝回到完成前一刻（票 #543）", () => {
  it("改期後被自動完成，復原應保留原來的回答", async () => {
    const t = await closableByMissy();
    await t.press(TodoActionKind.REPLY, { dueDate: "2027-01-05" });
    expect(only(await asks(t.app, t.token)).ask?.resultText).toBe("好，1月5日再拿出來。");
    await t.missyCompletes();
    expect(await t.press(TodoActionKind.ADD)).toBe("RECEIPT_STATUS_APPLIED");
    expect(only(await asks(t.app, t.token)).ask?.resultText).toBe("好，1月5日再拿出來。");
    // 原本「還沒」的復原還在：再按一次就回到改期前。
    expect(await t.press(TodoActionKind.ADD)).toBe("RECEIPT_STATUS_APPLIED");
    expect((await t.row())["due_date"]).toBeNull();
  });

  it("稍後再自動完成，復原仍要等到明天，沒有提問的一般待辦也一樣", async () => {
    for (const seed of [undefined, seedPlain]) {
      const t = await closableByMissy(seed);
      await t.press(TodoActionKind.SNOOZE, { snoozeUntil: MONDAY + DAY });
      const before = comparable(await t.row());
      await t.missyCompletes();
      expect(await t.press(TodoActionKind.ADD)).toBe("RECEIPT_STATUS_APPLIED");
      expect(comparable(await t.row())).toEqual(before);
      // 今天已經問過、也還在稍後：不會因為復原又馬上被問。
      expect(await inDb(t.workspace, (sql) => askedTodos(sql, MONDAY))).toEqual([]);
    }
  });

  it("任意順序的還沒、改期、稍後、完成之後被自動完成，復原整件相同", async () => {
    type Step =
      | { readonly kind: "due"; readonly day: number }
      | { readonly kind: "snooze"; readonly days: number }
      | { readonly kind: "completeThenUndo" }
      | { readonly kind: "nextDay" };
    const step: fc.Arbitrary<Step> = fc.oneof(
      fc.record({ kind: fc.constant("due" as const), day: fc.integer({ min: 1, max: 20 }) }),
      fc.record({ kind: fc.constant("snooze" as const), days: fc.integer({ min: 1, max: 3 }) }),
      fc.constant({ kind: "completeThenUndo" as const }),
      fc.constant({ kind: "nextDay" as const }),
    );
    await fc.assert(
      fc.asyncProperty(fc.boolean(), fc.array(step, { maxLength: 5 }), async (plain, steps) => {
        const t = await closableByMissy(plain ? seedPlain : undefined);
        for (const s of steps) {
          if (s.kind === "nextDay") t.clock.now += DAY;
          else if (s.kind === "due") await t.press(TodoActionKind.REPLY, { dueDate: `2027-01-${String(s.day).padStart(2, "0")}` });
          else if (s.kind === "snooze") await t.press(TodoActionKind.SNOOZE, { snoozeUntil: t.clock.now + s.days * DAY });
          else {
            await t.press(TodoActionKind.COMPLETE);
            await t.press(TodoActionKind.ADD);
          }
        }
        const before = comparable(await t.row());
        await t.missyCompletes();
        expect(await t.press(TodoActionKind.ADD)).toBe("RECEIPT_STATUS_APPLIED");
        expect(comparable(await t.row())).toEqual(before);
      }),
      { numRuns: 25 },
    );
  }, 60_000);

  it("完成後自己改的文字與期限留著，改歸商機後不把舊提問帶回去", async () => {
    const t = await closableByMissy();
    await t.press(TodoActionKind.SNOOZE, { snoozeUntil: MONDAY + DAY });
    await t.missyCompletes();
    const send = async (path: string, json: unknown) =>
      (await call<{ status?: string; receipt?: { status: string } }>(t.app, "POST", path, { token: t.token, json })).body;
    const mutationFor = async (id: string) => ({
      workspaceId: t.workspace,
      clientMutationId: id,
      entityId: t.todoId,
      baseRevision: String((await t.card()).revision),
    });
    await send(`/v1/todos/${t.todoId}/actions`, {
      mutation: await mutationFor("m_text"),
      kind: "TODO_ACTION_KIND_UPDATE_TEXT",
      text: "我改過的報價",
    });
    await send(`/v1/todos/${t.todoId}/actions`, {
      mutation: await mutationFor("m_date"),
      kind: "TODO_ACTION_KIND_REPLY",
      replyText: "2027-01-08",
    });
    const edited = await t.row();
    expect(edited["due_date"]).toBe("2027-01-08");
    await send(`/v1/drafts/${t.draftId}/assignments`, {
      mutation: { workspaceId: t.workspace, clientMutationId: "m_move", entityId: t.draftId, baseRevision: "1" },
      target: "DRAFT_ASSIGNMENT_TARGET_EXISTING_DEAL",
      dealId: "deal_a",
    });
    expect(await t.press(TodoActionKind.ADD)).toBe("RECEIPT_STATUS_APPLIED");
    expect(await t.row()).toMatchObject({
      state: TodoState.ADDED,
      text: "我改過的報價",
      due_date: "2027-01-08",
      deal_id: "deal_a",
      ask_json: null,
      ask_show: 0,
      snoozed_until: expect.stringContaining("2026-12-30"),
    });
  });

  it("收掉後改歸商機再復原：稍後照舊，但不再是等名額的提問", async () => {
    const t = await closableByMissy();
    await t.press(TodoActionKind.SNOOZE, { snoozeUntil: MONDAY + DAY });
    await t.missyCompletes();
    await call(t.app, "POST", `/v1/drafts/${t.draftId}/assignments`, {
      token: t.token,
      json: {
        mutation: { workspaceId: t.workspace, clientMutationId: "m_move", entityId: t.draftId, baseRevision: "1" },
        target: "DRAFT_ASSIGNMENT_TARGET_EXISTING_DEAL",
        dealId: "deal_a",
      },
    });
    await t.press(TodoActionKind.ADD);
    expect(await t.row()).toMatchObject({ ask_json: null, ask_show: 0, snoozed_until: expect.stringContaining("2026-12-30") });
  });

  it("「還沒」改期後被收掉、又改了日期：復原後再按一次也不蓋掉新日期", async () => {
    const t = await closableByMissy();
    await t.press(TodoActionKind.REPLY, { dueDate: "2027-01-05" });
    await t.missyCompletes();
    await call(t.app, "POST", `/v1/todos/${t.todoId}/actions`, {
      token: t.token,
      json: {
        mutation: {
          workspaceId: t.workspace,
          clientMutationId: "m_date",
          entityId: t.todoId,
          baseRevision: String((await t.card()).revision),
        },
        kind: "TODO_ACTION_KIND_REPLY",
        replyText: "2027-01-08",
      },
    });
    await t.press(TodoActionKind.ADD);
    await t.press(TodoActionKind.ADD);
    expect((await t.row())["due_date"]).toBe("2027-01-08");
  });

  it("同一筆復原重送、或拿舊版號再按，結果都一樣", async () => {
    const t = await closableByMissy();
    await t.press(TodoActionKind.SNOOZE, { snoozeUntil: MONDAY + DAY });
    await t.missyCompletes();
    const json = {
      mutation: {
        workspaceId: t.workspace,
        clientMutationId: "m_undo",
        entityId: t.todoId,
        baseRevision: String((await t.card()).revision),
      },
      kind: "TODO_ACTION_KIND_ADD",
    };
    const post = async (body: unknown) =>
      (await call<{ status: string }>(t.app, "POST", `/v1/todos/${t.todoId}/actions`, { token: t.token, json: body })).body;
    const first = await post(json);
    const restored = await t.row();
    expect(await post(json)).toEqual(first);
    expect((await post({ ...json, mutation: { ...json.mutation, clientMutationId: "m_again" } })).status).toBe(
      "RECEIPT_STATUS_CONFLICT",
    );
    expect(await t.row()).toEqual(restored);
  });

  it("收掉之後又移除，復原仍回到完成前，之後同一件事還能再拿出來", async () => {
    const t = await closableByMissy();
    await t.press(TodoActionKind.SNOOZE, { snoozeUntil: MONDAY + DAY });
    const before = comparable(await t.row());
    await t.missyCompletes();
    await t.press(TodoActionKind.REMOVE);
    expect(await inDb(t.workspace, (sql) => suppressedAskTopics(sql, "deal_main"))).toHaveLength(1);
    expect(await t.press(TodoActionKind.ADD)).toBe("RECEIPT_STATUS_APPLIED");
    expect(comparable(await t.row())).toEqual(before);
    expect(await inDb(t.workspace, (sql) => suppressedAskTopics(sql, "deal_main"))).toHaveLength(0);
  });

  it("私人刪除提供完成依據的那場，復原資料與回執都不留原句", async () => {
    for (const seed of [undefined, seedPlain]) {
      const t = await closableByMissy(seed);
      await t.press(TodoActionKind.SNOOZE, { snoozeUntil: MONDAY + DAY });
      await t.missyCompletes();
      const res = await call(t.app, "POST", "/v1/recordings/rec_2/private-deletion", {
        token: t.token,
        json: { mutation: { workspaceId: t.workspace, clientMutationId: "m_del", entityId: "rec_2" } },
      });
      expect(res.status).toBe(200);
      const left = await inDb(t.workspace, (sql) => JSON.stringify(sql.exec("SELECT * FROM todo").toArray()));
      expect(left).not.toContain("下週三再對欄位");
    }
  });
});
