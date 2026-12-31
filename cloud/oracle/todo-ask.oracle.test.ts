import { DatabaseSync } from "node:sqlite";
import fc from "fast-check";
import { describe, expect, it } from "vitest";

import { DealStage } from "../../contract/gen/ts/missy/v2/deal_pb.js";
import { TodoActionKind, TodoState } from "../../contract/gen/ts/missy/v2/todo_pb.js";
import { dealProgress } from "../src/dealProgress";
import { migrate, type SqlExecutor } from "../src/migrations";
import { createTodoAsk, surfaceTodoAsks, todoAskAfterAction, todoAskDueChanging } from "../src/todoAsk";

/**
 * 票 #543 屬性測試：node:sqlite 真的跑 todoAsk.ts，待辦本身的狀態照 workspace-do 的寫法改。
 *
 * 定律只從票上的話推，不看實作怎麼取名額或怎麼記復原：
 * 1. 每天最多主動拿出兩件、同一商機一件（到期的不算）；有名額時等著的不能一直不拿出來。
 * 2. 任一種回答（完成、移除、稍後、改期限）馬上復原，階段、推進項目、不再提、期限、狀態都回原狀。
 * 3. 移除後同一商機同一件事不再開；復原後可以；別的商機不受影響。
 * 4. 完成只把階段往前推到那一步；成交一律不自動改。
 */

const DAY = 24 * 60 * 60 * 1000;
const START = Date.parse("2026-12-29T03:00:00.000Z");
const DEALS = ["deal_a", "deal_b", "deal_c"] as const;
const TOPICS = ["proposal_and_quote_sent", "送樣品", "約老闆"] as const;
const dayOf = (ms: number): string => new Intl.DateTimeFormat("en-CA", { timeZone: "Asia/Taipei" }).format(ms);

function database(): { db: DatabaseSync; sql: SqlExecutor } {
  const db = new DatabaseSync(":memory:");
  const sql: SqlExecutor = {
    exec(query: string, ...bindings: (string | number | null)[]) {
      const statement = db.prepare(query);
      const rows = /^\s*SELECT/i.test(query) ? (statement.all(...bindings) as Record<string, unknown>[]) : (statement.run(...bindings), []);
      return {
        toArray: () => rows,
        one: () => {
          if (rows.length !== 1) throw new Error(`expected 1 row, got ${rows.length}`);
          return rows[0]!;
        },
        rowsWritten: 0,
      };
    },
  };
  return { db, sql };
}

function world(): SqlExecutor {
  const { sql } = database();
  migrate(sql);
  const now = new Date(START).toISOString();
  sql.exec("INSERT INTO brand (brand_id, display_name, note, revision, created_at, updated_at) VALUES ('brand_q', '晴禾', '', 1, ?, ?)", now, now);
  for (const deal of DEALS) {
    sql.exec(
      `INSERT INTO deal (deal_id, brand_id, short_name, stage, stage_human, stage_revision, revision, created_at, updated_at)
       VALUES (?, 'brand_q', ?, ?, 0, 0, 1, ?, ?)`,
      deal,
      deal,
      DealStage.PROPOSAL,
      now,
      now,
    );
  }
  return sql;
}

type Answer = "complete" | "remove" | "snooze" | "due";
type Op =
  | { readonly kind: "create"; readonly deal: number; readonly topic: number; readonly dueIn: number | null; readonly won: boolean }
  | { readonly kind: "nextDay" }
  | { readonly kind: "answer"; readonly pick: number; readonly how: Answer; readonly undo: boolean };

const opArb: fc.Arbitrary<Op> = fc.oneof(
  { weight: 4, arbitrary: fc.record({ kind: fc.constant("create" as const), deal: fc.nat(2), topic: fc.nat(2), dueIn: fc.constantFrom(null, null, -1, 0, 3), won: fc.boolean() }) },
  { weight: 1, arbitrary: fc.record({ kind: fc.constant("nextDay" as const) }) },
  { weight: 3, arbitrary: fc.record({ kind: fc.constant("answer" as const), pick: fc.nat(9), how: fc.constantFrom<Answer>("complete", "remove", "snooze", "due"), undo: fc.boolean() }) },
);

const rows = (sql: SqlExecutor, query: string, ...bindings: (string | number | null)[]): Record<string, unknown>[] =>
  sql.exec(query, ...bindings).toArray() as Record<string, unknown>[];

const stageOf = (sql: SqlExecutor, deal: string): number => Number(rows(sql, "SELECT stage FROM deal WHERE deal_id = ?", deal)[0]!["stage"]);

/** 使用者看得到、復原要回到原狀的那些東西。 */
function visible(sql: SqlExecutor, todoId: string, deal: string) {
  return {
    stage: stageOf(sql, deal),
    done: dealProgress(sql, deal).entries.filter((entry) => entry.done).map((entry) => entry.itemId).sort(),
    suppressed: rows(sql, "SELECT question_key FROM suppression ORDER BY question_key").map((row) => row["question_key"]),
    todo: rows(sql, "SELECT state, due_state, due_date, due_at, snoozed_until, ask_show FROM todo WHERE todo_id = ?", todoId)[0],
  };
}

/** 跟 workspace-do 對那一列待辦寫的一樣，再呼叫提問的連帶動作。 */
function press(sql: SqlExecutor, todoId: string, how: Answer | "add", nowMs: number): void {
  const before = rows(sql, "SELECT * FROM todo WHERE todo_id = ?", todoId)[0]!;
  switch (how) {
    case "complete":
      sql.exec("UPDATE todo SET state = ?, snoozed_until = NULL, done_ms = ? WHERE todo_id = ?", TodoState.DONE, nowMs, todoId);
      todoAskAfterAction(sql, before, TodoActionKind.COMPLETE, nowMs);
      return;
    case "remove":
      sql.exec("UPDATE todo SET state = ?, snoozed_until = NULL, removed_at = ? WHERE todo_id = ?", TodoState.DISMISSED, new Date(nowMs).toISOString(), todoId);
      sql.exec("INSERT INTO suppression (brand_id, question_key, created_at) VALUES ('brand_q', ?, ?)", `projection:todo:${todoId}`, new Date(nowMs).toISOString());
      todoAskAfterAction(sql, before, TodoActionKind.REMOVE, nowMs);
      return;
    case "snooze":
      sql.exec("UPDATE todo SET snoozed_until = ? WHERE todo_id = ?", new Date(nowMs + DAY).toISOString(), todoId);
      todoAskAfterAction(sql, before, TodoActionKind.SNOOZE, nowMs);
      return;
    case "due":
      todoAskDueChanging(sql, todoId);
      sql.exec("UPDATE todo SET due_state = 1, due_date = ?, due_at = NULL WHERE todo_id = ?", dayOf(nowMs + 5 * DAY), todoId);
      return;
    case "add":
      sql.exec("UPDATE todo SET state = ?, snoozed_until = NULL, removed_at = NULL, done_ms = 0 WHERE todo_id = ?", TodoState.ADDED, todoId);
      todoAskAfterAction(sql, before, TodoActionKind.ADD, nowMs);
  }
}

interface Asked {
  readonly todoId: string;
  readonly deal: string;
  readonly topic: string;
  readonly won: boolean;
}

function run(ops: readonly Op[]): void {
  const sql = world();
  let now = START;
  let drafts = 0;
  const asked: Asked[] = [];
  const suppressed = new Set<string>();
  /** 那一天主動拿出過的那幾件 → 商機。 */
  const surfaced = new Map<string, Map<string, string>>();

  for (const op of ops) {
    if (op.kind === "nextDay") {
      now += DAY;
    } else if (op.kind === "create") {
      const deal = DEALS[op.deal]!;
      const topic = TOPICS[op.topic]!;
      drafts += 1;
      const draftId = `draft_${drafts}`;
      sql.exec(
        "INSERT INTO draft (draft_id, recording_id, brand_id, deal_id, state, revision, created_at, framework_json) VALUES (?, ?, 'brand_q', ?, 1, 1, ?, '{}')",
        draftId,
        `rec_${drafts}`,
        deal,
        new Date(now).toISOString(),
      );
      const already = asked.some((one) => {
        const state = Number(rows(sql, "SELECT state FROM todo WHERE todo_id = ?", one.todoId)[0]!["state"]);
        return one.deal === deal && one.topic === topic && (state === TodoState.ADDED || state === TodoState.DONE);
      });
      const open = stageOf(sql, deal) !== DealStage.WON;
      const made = createTodoAsk(sql, {
        dealId: deal,
        brandId: "brand_q",
        draftId,
        decision: {
          ask: true,
          trigger: "post_meeting",
          existingTodoId: "",
          itemId: topic === TOPICS[0] ? topic : "",
          topicKey: topic,
          reason: "該問了",
          options: { done: "做了", notYet: "還沒", skip: "不用" },
          targetStage: op.won ? DealStage.WON : DealStage.NEGOTIATION,
          sourceExcerpt: "",
          todoText: topic,
          todoDueDate: op.dueIn === null ? "" : dayOf(now + op.dueIn * DAY),
          notYetDueDate: "",
        },
        quote: "",
        occurredAt: new Date(now).toISOString(),
        nowMs: now,
      });
      // 定律 3：移除過的同一件事不再開。
      expect(made.saved).toBe(open && !already && !suppressed.has(`${deal}:${topic}`));
      if (made.saved) asked.push({ todoId: made.todoId, deal, topic, won: op.won });
    } else {
      const live = asked.filter((one) => Number(rows(sql, "SELECT state FROM todo WHERE todo_id = ?", one.todoId)[0]!["state"]) === TodoState.ADDED);
      const one = live[op.pick % Math.max(1, live.length)];
      if (one !== undefined) {
        const before = visible(sql, one.todoId, one.deal);
        // 復原走既有待辦的「加入」，它一律清掉「稍後」：按之前稍後著的，復原後就是沒稍後。
        const unsnoozed = { ...before, todo: { ...before.todo, snoozed_until: null } };
        press(sql, one.todoId, op.how, now);
        if (op.how === "complete") {
          // 定律 4：只往前推到那一步；成交不自動改。
          expect(stageOf(sql, one.deal)).toBe(one.won || before.stage >= DealStage.NEGOTIATION ? before.stage : DealStage.NEGOTIATION);
        }
        if (op.how === "remove") suppressed.add(`${one.deal}:${one.topic}`);
        if (op.undo) {
          press(sql, one.todoId, "add", now);
          // 定律 2
          expect(visible(sql, one.todoId, one.deal)).toEqual(unsnoozed);
          if (op.how === "remove") suppressed.delete(`${one.deal}:${one.topic}`);
        }
      }
    }

    surfaceTodoAsks(sql, now);
    const today = dayOf(now);
    const shown = surfaced.get(today) ?? new Map<string, string>();
    surfaced.set(today, shown);
    for (const row of rows(sql, "SELECT todo_id, json_extract(ask_json, '$.dealId') AS deal FROM todo WHERE ask_surfaced_date = ?", today)) {
      shown.set(String(row["todo_id"]), String(row["deal"]));
    }
    // 定律 1：上限。
    expect(shown.size).toBeLessThanOrEqual(2);
    expect(new Set(shown.values()).size).toBe(shown.size);
    // 定律 1：有名額就要拿出來。
    for (const row of rows(sql, "SELECT *, json_extract(ask_json, '$.dealId') AS deal FROM todo WHERE ask_json IS NOT NULL AND state = ?", TodoState.ADDED)) {
      const snoozed = typeof row["snoozed_until"] === "string" && Date.parse(row["snoozed_until"]) > now;
      const due = typeof row["due_date"] === "string" && row["due_date"] !== "";
      // ask_show 2＝已經拿出來（可能是前幾天拿出的，還沒回答）。
      if (snoozed || due || Number(row["ask_show"]) === 2) continue;
      const full = shown.size >= 2 || [...shown.values()].includes(String(row["deal"]));
      expect(full, `${String(row["todo_id"])} 有名額卻沒拿出來`).toBe(true);
    }
  }
}

describe("提問待辦 oracle（票 #543）", () => {
  it("任意建立、回答、復原、換日的順序都守住四條定律", () => {
    fc.assert(fc.property(fc.array(opArb, { minLength: 1, maxLength: 14 }), run), { numRuns: 150 });
  }, 30_000);
});
