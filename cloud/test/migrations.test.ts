import { env, runInDurableObject } from "cloudflare:test";
import { describe, expect, it } from "vitest";

import { migrate, migrationVersions, SCHEMA_VERSION, type SqlExecutor } from "../src/migrations";
import { uniqueWorkspace } from "./support";

/**
 * 遷移要在真的 DO SQLite 上驗，不是假物件：舊租戶醒來時就是這條路徑。
 * 先把表全刪、回到 v1 的形狀，塞一列舊資料，再跑最新遷移確認資料升級而不是被重建。
 */
describe("WorkspaceDO 結構遷移", () => {
  it("v1 → 最新版會補上 ownership_json、confirmable、reminder_title 與記住的詞表，並保留舊資料", async () => {
    const workspace = uniqueWorkspace();
    const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(workspace));

    const result = await runInDurableObject(stub, (_instance, state) => {
      const sql = state.storage.sql as unknown as SqlExecutor;
      const tables = sql
        .exec("SELECT name FROM sqlite_master WHERE type = 'table'")
        .toArray() as { name: string }[];
      for (const table of tables) sql.exec(`DROP TABLE "${table.name}"`);

      const atV1 = migrate(sql, 1);
      sql.exec(
        `INSERT INTO letter (letter_id, draft_id, channel, subject, revision, to_json, cc_json, bcc_json,
                             paragraphs_json, attachments_json)
         VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
        "letter_old_email",
        "draft_old",
        1,
        "舊版主旨",
        3,
        "[]",
        "[]",
        "[]",
        "[]",
        "[]",
      );
      // v1 的 todo 沒有 reminder_title、pending 沒有 confirmable；升級後都要有安全的預設值。
      sql.exec(
        `INSERT INTO todo (todo_id, draft_id, text, due_state, due_at, due_date, due_source, state, snoozed_until,
                           accepts_input, quick_replies_json, source_ref_json, removal_reason, revision)
         VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
        "todo_old",
        "draft_old",
        "舊待辦",
        2,
        null,
        "2026-12-14",
        1,
        2,
        null,
        1,
        "[]",
        null,
        null,
        1,
      );
      sql.exec(
        `INSERT INTO pending (pending_id, draft_id, question_key, reason, status, brand_fact_id, nearest_source_ref_json, revision)
         VALUES (?, ?, ?, ?, ?, NULL, NULL, ?)`,
        "pending_old",
        "draft_old",
        "budget_owner",
        "舊版的待查",
        1,
        1,
      );

      const atLatest = migrate(sql);
      const row = sql.exec("SELECT subject, revision, ownership_json FROM letter WHERE letter_id = ?", "letter_old_email").one() as {
        subject: string;
        revision: number;
        ownership_json: string;
      };
      const todo = sql.exec("SELECT text, state, reminder_title FROM todo WHERE todo_id = ?", "todo_old").one() as {
        text: string;
        state: number;
        reminder_title: string;
      };
      const pendingRow = sql
        .exec("SELECT reason, revision, confirmable FROM pending WHERE pending_id = ?", "pending_old")
        .one() as { reason: string; revision: number; confirmable: number };
      const cleanupTable = sql.exec("SELECT name FROM sqlite_master WHERE type = 'table' AND name = 'pending_cleanup'").toArray();
      // 「記住的詞」只存在手機：雲端不該有這張表。
      const termTable = sql.exec("SELECT name FROM sqlite_master WHERE type = 'table' AND name = 'remembered_term'").toArray();
      return { atV1, atLatest, row, todo, pendingRow, cleanupTable, termTable };
    });

    expect(result.atV1).toBe(1);
    expect(result.atLatest).toBe(SCHEMA_VERSION);
    expect(result.row.subject).toBe("舊版主旨");
    expect(result.row.revision).toBe(3);
    expect(result.row.ownership_json).toBe("[]");
    expect(result.todo).toEqual({ text: "舊待辦", state: 2, reminder_title: "" });
    expect(result.pendingRow.reason).toBe("舊版的待查");
    expect(result.pendingRow.revision).toBe(1);
    // 舊草稿沒有語意旗標：一律不可確認，只能補答。
    expect(result.pendingRow.confirmable).toBe(0);
    expect(result.cleanupTable.length).toBe(1);
    expect(result.termTable.length).toBe(0);
    expect(migrationVersions()).toEqual([1, 2, 3, 4, 5, 6]);
  });

  it("v5 → v6 只補登入世代表，既有資料原封不動，世代從 0 起算", async () => {
    const workspace = uniqueWorkspace();
    const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(workspace));

    const result = await runInDurableObject(stub, (_instance, state) => {
      const sql = state.storage.sql as unknown as SqlExecutor;
      const tables = sql.exec("SELECT name FROM sqlite_master WHERE type = 'table'").toArray() as { name: string }[];
      for (const table of tables) sql.exec(`DROP TABLE "${table.name}"`);

      const atV5 = migrate(sql, 5);
      sql.exec(
        `INSERT INTO letter (letter_id, draft_id, channel, subject, revision, to_json, cc_json, bcc_json,
                             paragraphs_json, attachments_json, ownership_json)
         VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
        "letter_v5",
        "draft_v5",
        1,
        "v5 的主旨",
        4,
        "[]",
        "[]",
        "[]",
        "[]",
        "[]",
        "[]",
      );

      const atLatest = migrate(sql);
      const letter = sql.exec("SELECT subject, revision FROM letter WHERE letter_id = ?", "letter_v5").one() as {
        subject: string;
        revision: number;
      };
      const generation = sql.exec("SELECT generation FROM session_generation WHERE id = 1").one() as {
        generation: number;
      };
      return { atV5, atLatest, letter, generation };
    });

    expect(result.atV5).toBe(5);
    expect(result.atLatest).toBe(SCHEMA_VERSION);
    expect(result.letter).toEqual({ subject: "v5 的主旨", revision: 4 });
    // 舊租戶沒有「登出所有裝置」過：世代 0，所以升級不會把現有登入一起登出。
    expect(result.generation.generation).toBe(0);
  });

  it("v4 → v5 只補 todo.reminder_title，既有待辦與版本原封不動", async () => {
    const workspace = uniqueWorkspace();
    const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(workspace));

    const result = await runInDurableObject(stub, (_instance, state) => {
      const sql = state.storage.sql as unknown as SqlExecutor;
      const tables = sql.exec("SELECT name FROM sqlite_master WHERE type = 'table'").toArray() as { name: string }[];
      for (const table of tables) sql.exec(`DROP TABLE "${table.name}"`);

      const atV4 = migrate(sql, 4);
      sql.exec(
        `INSERT INTO todo (todo_id, draft_id, text, due_state, due_at, due_date, due_source, state, snoozed_until,
                           accepts_input, quick_replies_json, source_ref_json, removal_reason, revision)
         VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
        "todo_v4",
        "draft_v4",
        "v4 的待辦",
        2,
        null,
        "2026-12-14",
        1,
        2,
        null,
        1,
        "[]",
        null,
        null,
        7,
      );

      const atLatest = migrate(sql);
      const todo = sql.exec("SELECT text, state, revision, reminder_title FROM todo WHERE todo_id = ?", "todo_v4").one() as {
        text: string;
        state: number;
        revision: number;
        reminder_title: string;
      };
      return { atV4, atLatest, todo };
    });

    expect(result.atV4).toBe(4);
    expect(result.atLatest).toBe(SCHEMA_VERSION);
    expect(result.todo).toEqual({ text: "v4 的待辦", state: 2, revision: 7, reminder_title: "" });
  });

  it("重跑遷移是冪等的（不會重複建表或掉版本）", async () => {
    const workspace = uniqueWorkspace();
    const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(workspace));
    const versions = await runInDurableObject(stub, (_instance, state) => {
      const sql = state.storage.sql as unknown as SqlExecutor;
      const first = migrate(sql);
      const second = migrate(sql);
      const rows = sql.exec("SELECT COUNT(*) AS count FROM schema_migration").one() as { count: number };
      return { first, second, rows: rows.count };
    });
    expect(versions.first).toBe(SCHEMA_VERSION);
    expect(versions.second).toBe(SCHEMA_VERSION);
    expect(versions.rows).toBe(SCHEMA_VERSION);
  });
});
