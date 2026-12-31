import { companyInfoLibraryWire } from "../src/companyInfoManage";
import { env, runInDurableObject } from "cloudflare:test";
import { create, toJson } from "@bufbuild/protobuf";
import { describe, expect, it } from "vitest";

import { MeddicFrameworkSchema } from "../../contract/gen/ts/missy/v2/meddic_pb.js";
import { MEDDIC_FRAMEWORK } from "../src/draftProtocol";
import { migrate, migrationVersions, SCHEMA_VERSION, type SqlExecutor } from "../src/migrations";
import { call, makeApp, tokenFor, uniqueWorkspace, type BrandListJson, type DealSnapshotJson, type DraftJson } from "./support";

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
      // Gmail 連接只存狀態與密文：新租戶要有這張表，欄位是 *_sealed 而不是明文權杖。
      const gmailTable = sql
        .exec("SELECT sql FROM sqlite_master WHERE type = 'table' AND name = 'gmail_connection'")
        .toArray() as { sql: string }[];
      // 票 #164 的「處理中」記號表：舊租戶升上來也要有，不需要先跑過一筆請求。
      const claimTable = sql
        .exec("SELECT sql FROM sqlite_master WHERE type = 'table' AND name = 'mutation_claim'")
        .toArray() as { sql: string }[];
      const claimRows = sql.exec("SELECT COUNT(*) AS count FROM mutation_claim").one() as { count: number };
      const suggestionColumn = sql
        .exec("SELECT name FROM pragma_table_info('draft') WHERE name = 'terminology_suggestions_json'")
        .toArray();
      return { atV1, atLatest, row, todo, pendingRow, cleanupTable, termTable, gmailTable, claimTable, claimRows, suggestionColumn };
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
    expect(result.gmailTable.length).toBe(1);
    expect(result.gmailTable[0]?.sql).toContain("refresh_token_sealed TEXT");
    expect(result.gmailTable[0]?.sql).toContain("access_token_sealed TEXT");
    expect(result.claimTable.length).toBe(1);
    expect(result.claimTable[0]?.sql).toContain("result_json TEXT");
    expect(result.claimRows.count).toBe(0);
    expect(result.suggestionColumn.length).toBe(1);
    expect(migrationVersions()).toEqual([1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20, 21, 22, 23, 24, 25, 26, 27, 28, 29, 30, 31, 32, 33, 34, 35, 36, 37, 38, 39, 40, 41, 42, 43, 44, 45, 46, 47, 48]);
  });

  it("v13 → v14 只補 brand.listed：舊品牌資料原封不動，明確建立或改名的品牌才一定進清單", async () => {
    const workspace = uniqueWorkspace();
    const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(workspace));
    const result = await runInDurableObject(stub, (_instance, state) => {
      const sql = state.storage.sql as unknown as SqlExecutor;
      const tables = sql.exec("SELECT name FROM sqlite_master WHERE type = 'table'").toArray() as { name: string }[];
      for (const table of tables) sql.exec(`DROP TABLE "${table.name}"`);
      const atV13 = migrate(sql, 13);
      sql.exec(
        `INSERT INTO brand (brand_id, display_name, revision, created_at, updated_at) VALUES (?, ?, ?, ?, ?)`,
        "brand_old_unnamed",
        "未命名品牌",
        1,
        "2026-12-01T00:00:00.000Z",
        "2026-12-01T00:00:00.000Z",
      );
      sql.exec(
        `INSERT INTO brand (brand_id, display_name, revision, created_at, updated_at) VALUES (?, ?, ?, ?, ?)`,
        "brand_old_named",
        "晴禾選品",
        3,
        "2026-12-01T00:00:00.000Z",
        "2026-12-02T00:00:00.000Z",
      );
      const atLatest = migrate(sql);
      const rows = sql
        .exec("SELECT brand_id, display_name, revision, listed FROM brand ORDER BY brand_id")
        .toArray() as { brand_id: string; display_name: string; revision: number; listed: number }[];
      return { atV13, atLatest, rows };
    });
    expect(result.atV13).toBe(13);
    expect(result.atLatest).toBe(SCHEMA_VERSION);
    expect(result.rows).toEqual([
      { brand_id: "brand_old_named", display_name: "晴禾選品", revision: 3, listed: 0 },
      { brand_id: "brand_old_unnamed", display_name: "未命名品牌", revision: 1, listed: 0 },
    ]);

    const token = await tokenFor(workspace);
    const app = makeApp();
    expect((await call<BrandListJson>(app, "GET", "/v1/brands", { token })).body.brands?.map((brand) => brand.brandId)).toEqual([
      "brand_old_named",
    ]);
    const explicit = await call<{ brandId: string; displayName: string }>(app, "POST", "/v1/brands", {
      token,
      json: { request_id: "brand_req_v14_unnamed", display_name: "未命名品牌" },
    });
    expect(explicit.status).toBe(201);
    expect((await call<BrandListJson>(app, "GET", "/v1/brands", { token })).body.brands?.map((brand) => brand.brandId)).toEqual([
      "brand_old_named",
      explicit.body.brandId,
    ]);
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

  it("v26 → v27 只補背景讀信的表，舊的 Gmail 連接原封不動（票 #433）", async () => {
    const workspace = uniqueWorkspace();
    const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(workspace));

    const result = await runInDurableObject(stub, (_instance, state) => {
      const sql = state.storage.sql as unknown as SqlExecutor;
      const tables = sql.exec("SELECT name FROM sqlite_master WHERE type = 'table'").toArray() as { name: string }[];
      for (const table of tables) sql.exec(`DROP TABLE "${table.name}"`);

      const atV26 = migrate(sql, 26);
      sql.exec(
        `INSERT INTO gmail_connection (workspace_id, state, google_account_email, scopes_json, connected_at,
                                       refresh_token_sealed, access_token_sealed, access_token_expires_at, client_mutation_id)
         VALUES (?, 2, 'tom@qinghe.example', '[]', '2030-01-01T00:00:00Z', 'sealed', NULL, NULL, 'cm_v26')`,
        workspace,
      );

      const atLatest = migrate(sql);
      const connection = sql.exec("SELECT state, client_mutation_id FROM gmail_connection").one() as Record<string, unknown>;
      const mail = sql.exec("SELECT COUNT(*) AS count FROM mail_record").one() as { count: number };
      return { atV26, atLatest, connection, mail: mail.count };
    });

    expect(result.atV26).toBe(26);
    expect(result.atLatest).toBe(SCHEMA_VERSION);
    expect(result.connection).toEqual({ state: 2, client_mutation_id: "cm_v26" });
    expect(result.mail).toBe(0);
  });

  it("v29 → v30 補匯入建議表、移除原因表與早報隔離表，不改動舊商機與待辦（票 #444）", async () => {
    const workspace = uniqueWorkspace();
    const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(workspace));

    const result = await runInDurableObject(stub, (_instance, state) => {
      const sql = state.storage.sql as unknown as SqlExecutor;
      const tables = sql.exec("SELECT name FROM sqlite_master WHERE type = 'table'").toArray() as { name: string }[];
      for (const table of tables) sql.exec(`DROP TABLE "${table.name}"`);

      const atV29 = migrate(sql, 29);
      sql.exec(
        "INSERT INTO deal (deal_id, brand_id, short_name, revision, created_at, updated_at) VALUES ('deal_v29', 'brand_v29', '舊商機', 1, '2030-01-01T00:00:00Z', '2030-01-01T00:00:00Z')",
      );
      sql.exec(
        `INSERT INTO todo (todo_id, draft_id, text, due_state, due_at, due_date, due_source, state, snoozed_until,
                           accepts_input, quick_replies_json, source_ref_json, removal_reason, revision, reminder_title, deal_id)
         VALUES ('todo_v29', '', '舊待辦', 1, NULL, NULL, 1, 2, NULL, 0, '[]', NULL, NULL, 1, '', 'deal_v29')`,
      );

      const atLatest = migrate(sql);
      const deal = sql.exec("SELECT deal_id FROM deal WHERE deal_id = 'deal_v29'").one() as Record<string, unknown>;
      const todo = sql.exec("SELECT todo_id FROM todo WHERE todo_id = 'todo_v29'").one() as Record<string, unknown>;
      const importedDeals = sql.exec("SELECT COUNT(*) AS count FROM imported_deal").one() as { count: number };
      const importedTodos = sql.exec("SELECT COUNT(*) AS count FROM imported_todo").one() as { count: number };
      const opps = sql.exec("SELECT COUNT(*) AS count FROM import_opportunity").one() as { count: number };
      const removed = sql.exec("SELECT COUNT(*) AS count FROM import_opportunity_removed").one() as { count: number };
      return { atV29, atLatest, deal, todo, importedDeals: importedDeals.count, importedTodos: importedTodos.count, opps: opps.count, removed: removed.count };
    });

    expect(result.atV29).toBe(29);
    expect(result.atLatest).toBe(SCHEMA_VERSION);
    expect(result.deal).toEqual({ deal_id: "deal_v29" });
    expect(result.todo).toEqual({ todo_id: "todo_v29" });
    expect(result.importedDeals).toBe(0);
    expect(result.importedTodos).toBe(0);
    expect(result.opps).toBe(0);
    expect(result.removed).toBe(0);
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
    expect(versions.rows).toBe(migrationVersions().length);
  });
});

/**
 * 案子是 v7 新增。升級要讓舊資料自己找到家：每個已有資料的品牌一個預設案子，
 * 舊事實、待辦、草稿全部歸進去並標「已確認」，舊版手機讀到的欄位一個都沒少。
 */
describe("商機升級（v6 → v7）", () => {
  const frameworkJson = (workspace: string): string =>
    JSON.stringify(
      toJson(
        MeddicFrameworkSchema,
        create(MeddicFrameworkSchema, {
          workspaceId: workspace,
          frameworkId: MEDDIC_FRAMEWORK.frameworkId,
          name: MEDDIC_FRAMEWORK.name,
          version: MEDDIC_FRAMEWORK.version,
          facets: MEDDIC_FRAMEWORK.facets.map((facet) => ({ key: facet.key, label: facet.label, order: facet.order })),
        }),
      ),
    );

  /** 回到上一版的形狀（v6：登入世代已有、案子還沒有）並塞兩場舊會議：舊租戶醒來時就是這個樣子。 */
  async function seedPreviousVersion(workspace: string): Promise<void> {
    const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(workspace));
    await runInDurableObject(stub, (_instance, state) => {
      const sql = state.storage.sql as unknown as SqlExecutor;
      const tables = sql.exec("SELECT name FROM sqlite_master WHERE type = 'table'").toArray() as { name: string }[];
      for (const table of tables) sql.exec(`DROP TABLE "${table.name}"`);
      migrate(sql, 6);

      for (const [suffix, brandId] of [
        ["qinghe", "brand_qinghe"],
        ["other", "brand_other"],
      ] as const) {
        sql.exec(
          `INSERT INTO draft (draft_id, recording_id, brand_id, revision, state, read_at, created_at, framework_json, transcript_meta_json)
           VALUES (?, ?, ?, 1, 1, NULL, ?, ?, NULL)`,
          `draft_${suffix}`,
          `rec_${suffix}`,
          brandId,
          "2026-12-11T06:00:00.000Z",
          frameworkJson(workspace),
        );
        sql.exec("INSERT INTO summary (draft_id, conclusion) VALUES (?, ?)", `draft_${suffix}`, `${suffix} 的結論`);
        sql.exec(
          `INSERT INTO todo (todo_id, draft_id, text, due_state, due_at, due_date, due_source, state, snoozed_until,
                             accepts_input, quick_replies_json, source_ref_json, removal_reason, revision, reminder_title)
           VALUES (?, ?, ?, 2, NULL, ?, 1, 1, NULL, 1, '[]', NULL, NULL, 1, '')`,
          `todo_${suffix}`,
          `draft_${suffix}`,
          `${suffix} 的舊待辦`,
          "2026-12-14",
        );
        sql.exec(
          `INSERT INTO brand_fact (brand_fact_id, draft_id, brand_id, text, pending_id, created_at)
           VALUES (?, ?, ?, ?, NULL, ?)`,
          `bfact_seed_${suffix}`,
          `draft_${suffix}`,
          brandId,
          `${suffix} 的舊事實`,
          "2026-12-11T09:00:00.000Z",
        );
        sql.exec(
          `INSERT INTO pending (pending_id, draft_id, question_key, reason, status, brand_fact_id, nearest_source_ref_json, revision, confirmable)
           VALUES (?, ?, ?, ?, 1, NULL, NULL, 1, 1)`,
          `pending_${suffix}_v5`,
          `draft_${suffix}`,
          "budget_owner",
          `${suffix} 的舊待查`,
        );
      }
      // 下一次開機：舊租戶醒來，跑最新遷移。
      migrate(sql);
    });
  }

  it("v7 跑到一半中斷（版本號沒落帳）重跑會收斂，不會因表已存在而永久失敗", async () => {
    const workspace = uniqueWorkspace();
    const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(workspace));
    const outcome = await runInDurableObject(stub, (_instance, state) => {
      const sql = state.storage.sql as unknown as SqlExecutor;
      const tables = sql.exec("SELECT name FROM sqlite_master WHERE type = 'table'").toArray() as { name: string }[];
      for (const table of tables) sql.exec(`DROP TABLE "${table.name}"`);
      migrate(sql, 6);
      sql.exec(
        `INSERT INTO draft (draft_id, recording_id, brand_id, revision, state, read_at, created_at, framework_json, transcript_meta_json)
         VALUES ('draft_partial', 'rec_partial', 'brand_qinghe', 1, 1, NULL, '2026-12-11T06:00:00.000Z', ?, NULL)`,
        frameworkJson(workspace),
      );
      migrate(sql, 7);
      // 模擬「DDL 已套用、版本號還沒寫進去就斷電」：重跑時表與欄位都已存在。
      sql.exec("DELETE FROM schema_migration WHERE version = 7");
      let error: string | null = null;
      try {
        migrate(sql, 7);
      } catch (failure) {
        error = failure instanceof Error ? failure.message : String(failure);
      }
      // 再跑一次也不能多出第二個預設案。
      migrate(sql, 7);
      const deals = sql.exec("SELECT deal_id FROM deal ORDER BY deal_id").toArray() as { deal_id: string }[];
      const drafts = sql.exec("SELECT draft_id, deal_id, assignment_status FROM draft").toArray();
      const versions = sql.exec("SELECT COUNT(*) AS count FROM schema_migration WHERE version = 7").one() as { count: number };
      // 舊租戶下一次開機（WorkspaceDO 建構子的那一條路）會跑到最新版，之後的讀取才看得到品牌表。
      migrate(sql);
      return { error, deals, drafts, versionRows: versions.count };
    });

    expect(outcome.error).toBeNull();
    expect(outcome.deals.map((deal) => deal.deal_id)).toEqual(["deal_qinghe"]);
    expect(outcome.drafts).toEqual([{ draft_id: "draft_partial", deal_id: "deal_qinghe", assignment_status: 2 }]);
    expect(outcome.versionRows).toBe(1);

    const token = await tokenFor(workspace);
    const app = makeApp();
    const snapshot = await call<DealSnapshotJson>(app, "GET", "/v1/deals/deal_qinghe", { token });
    expect(snapshot.status).toBe(200);
    expect(snapshot.body.draftIds).toEqual(["draft_partial"]);
  });

  it("合法的長 brand_id 升級後預設案 id 仍在上限內，讀案不會 500", async () => {
    const workspace = uniqueWorkspace();
    // brand_ 加 160 字尾碼是 BrandId 允許的最長值；預設案 id 不能跟著無限變長。
    const longBrand = `brand_${"a".repeat(160)}`;
    const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(workspace));
    await runInDurableObject(stub, (_instance, state) => {
      const sql = state.storage.sql as unknown as SqlExecutor;
      const tables = sql.exec("SELECT name FROM sqlite_master WHERE type = 'table'").toArray() as { name: string }[];
      for (const table of tables) sql.exec(`DROP TABLE "${table.name}"`);
      migrate(sql, 6);
      sql.exec(
        `INSERT INTO draft (draft_id, recording_id, brand_id, revision, state, read_at, created_at, framework_json, transcript_meta_json)
         VALUES ('draft_long_b', 'rec_long_b', ?, 1, 1, NULL, '2026-12-11T06:00:00.000Z', ?, NULL)`,
        longBrand,
        frameworkJson(workspace),
      );
      sql.exec("INSERT INTO summary (draft_id, conclusion) VALUES ('draft_long_b', '長品牌結論')");
      migrate(sql, 7);
      // 模擬舊租戶下一次開機跑到最新版（品牌表在 v9 才有）。
      migrate(sql);
    });

    const token = await tokenFor(workspace);
    const app = makeApp();
    const draftResult = await call<DraftJson>(app, "GET", "/v1/drafts/draft_long_b", { token });
    expect(draftResult.status).toBe(200);
    expect(draftResult.body.dealId).toBe("deal_" + "a".repeat(160));

    const deals = await call<{ deals: { dealId: string; brandId: string }[] }>(app, "GET", `/v1/brands/${longBrand}/deals`, {
      token,
    });
    expect(deals.status).toBe(200);
    expect(deals.body.deals.map((deal) => deal.dealId)).toEqual(["deal_" + "a".repeat(160)]);

    const snapshot = await call<DealSnapshotJson>(app, "GET", `/v1/deals/deal_${"a".repeat(160)}`, { token });
    expect(snapshot.status).toBe(200);
    expect(snapshot.body.draftIds).toEqual(["draft_long_b"]);
  });

  it("每個已有資料的品牌自動建一個預設商機，舊事實、待辦、草稿都歸進去並標已確認", async () => {
    const workspace = uniqueWorkspace();
    await seedPreviousVersion(workspace);
    const token = await tokenFor(workspace);
    const app = makeApp();

    // 舊版手機讀到的欄位一個都不能少（新增的只多不少）。
    const draftResult = await call<DraftJson & { dealId?: string; assignmentStatus?: string }>(
      app,
      "GET",
      "/v1/drafts/draft_qinghe",
      { token },
    );
    expect(draftResult.status).toBe(200);
    const draft = draftResult.body;
    expect(draft.todos.map((item) => item.text)).toEqual(["qinghe 的舊待辦"]);
    expect(draft.brandFacts.map((item) => item.text)).toEqual(["qinghe 的舊事實"]);
    expect(draft.pending.map((item) => item.pendingId)).toEqual(["pending_qinghe_v5"]);
    expect(draft.dealId).toBe("deal_qinghe");
    expect(draft.assignmentStatus).toBe("DRAFT_ASSIGNMENT_STATUS_CONFIRMED");

    const deals = await call<{ deals: { dealId: string; brandId: string; shortName: string; revision: string }[] }>(
      app,
      "GET",
      "/v1/brands/brand_qinghe/deals",
      { token },
    );
    expect(deals.status).toBe(200);
    expect(deals.body.deals).toEqual([
      expect.objectContaining({ dealId: "deal_qinghe", brandId: "brand_qinghe", shortName: "未命名商機", revision: "2" }),
    ]);

    // 查一個案子只看到自己的：另一個品牌的舊資料不會混進來。
    const snapshot = await call<DealSnapshotJson>(app, "GET", "/v1/deals/deal_qinghe", { token });
    expect(snapshot.status).toBe(200);
    expect(snapshot.body.facts.map((fact) => fact.text)).toEqual(["qinghe 的舊事實"]);
    expect(snapshot.body.todos.map((todo) => todo.text)).toEqual(["qinghe 的舊待辦"]);
    expect(snapshot.body.draftIds).toEqual(["draft_qinghe"]);

    const otherSnapshot = await call<DealSnapshotJson>(app, "GET", "/v1/deals/deal_other", { token });
    expect(otherSnapshot.body.facts.map((fact) => fact.text)).toEqual(["other 的舊事實"]);
    expect(otherSnapshot.body.todos.map((todo) => todo.text)).toEqual(["other 的舊待辦"]);
    expect(otherSnapshot.body.draftIds).toEqual(["draft_other"]);
  });

  it("升級後舊版手機照常補答待查，新事實落在同一個商機裡", async () => {
    const workspace = uniqueWorkspace();
    await seedPreviousVersion(workspace);
    const token = await tokenFor(workspace);
    const app = makeApp();

    const answered = await call<{ status: string; revision: string }>(app, "POST", "/v1/pending/pending_qinghe_v5/answers", {
      token,
      json: {
        // 舊版手機不認得 deal 欄位，只送牠知道的東西。
        mutation: {
          workspace_id: workspace,
          client_mutation_id: "cm_answer_old_phone",
          entity_id: "pending_qinghe_v5",
          base_revision: "1",
        },
        pending_id: "pending_qinghe_v5",
        kind: "PENDING_ANSWER_KIND_TEXT",
        text: "預算由營運長核准",
      },
    });
    expect(answered.status).toBe(200);
    expect(answered.body.status).toBe("RECEIPT_STATUS_APPLIED");

    const snapshot = await call<DealSnapshotJson>(app, "GET", "/v1/deals/deal_qinghe", { token });
    expect(snapshot.body.facts.map((fact) => fact.text).sort()).toEqual(["qinghe 的舊事實", "預算由營運長核准"].sort());
    expect(snapshot.body.facts.every((fact) => fact.dealId === "deal_qinghe")).toBe(true);
  });
});

/**
 * 品牌是 v9 新增。雲端沒有存過品牌名，所以每個既有的品牌鍵各自變成一個品牌、
 * 顯示名稱先用「未命名品牌」（不從摘要或信稿主旨猜名字），同名也不自動合併：
 * 升級只補欄位，不合併任何兩個品牌。
 */
describe("品牌升級（v8 → v9）", () => {
  it("每個既有品牌鍵各自變成一個品牌，重跑與中斷都不會多出第二個", async () => {
    const workspace = uniqueWorkspace();
    const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(workspace));
    const result = await runInDurableObject(stub, (_instance, state) => {
      const sql = state.storage.sql as unknown as SqlExecutor;
      const tables = sql.exec("SELECT name FROM sqlite_master WHERE type = 'table'").toArray() as { name: string }[];
      for (const table of tables) sql.exec(`DROP TABLE "${table.name}"`);
      migrate(sql, 8);

      // 三場舊會議：兩場各自用錄音派生的品牌鍵（看起來很像），一場有指定品牌。
      for (const [suffix, brandId] of [
        ["a", "brand_rec_a"],
        ["b", "brand_rec_b"],
        ["qinghe", "brand_qinghe"],
      ] as const) {
        sql.exec(
          `INSERT INTO draft (draft_id, recording_id, brand_id, revision, state, read_at, created_at, framework_json, transcript_meta_json)
           VALUES (?, ?, ?, 1, 1, NULL, '2026-12-11T06:00:00.000Z', '{}', NULL)`,
          `draft_${suffix}`,
          `rec_${suffix}`,
          brandId,
        );
        sql.exec(
          `INSERT INTO brand_fact (brand_fact_id, draft_id, brand_id, text, pending_id, created_at)
           VALUES (?, ?, ?, ?, NULL, '2026-12-11T09:00:00.000Z')`,
          `bfact_${suffix}`,
          `draft_${suffix}`,
          brandId,
          `${suffix} 的舊事實`,
        );
      }
      // 只出現在案子上的品牌（v7 建的預設案）：升級也要給它一個品牌。
      sql.exec(
        `INSERT INTO deal (deal_id, brand_id, short_name, revision, created_at, updated_at)
         VALUES ('deal_orphan', 'brand_orphan', '只有商機的品牌', 1, '2026-12-11T06:00:00.000Z', '2026-12-11T06:00:00.000Z')`,
      );

      const atLatest = migrate(sql);
      // 模擬「DDL 已套用、版本號還沒寫進去就斷電」：重跑時表與欄位都已存在。
      sql.exec("DELETE FROM schema_migration WHERE version = 9");
      migrate(sql);

      const brands = sql
        .exec("SELECT brand_id, display_name, revision FROM brand ORDER BY brand_id")
        .toArray() as { brand_id: string; display_name: string; revision: number }[];
      const drafts = sql
        .exec("SELECT draft_id, brand_id, brand_assignment_status FROM draft ORDER BY draft_id")
        .toArray() as { draft_id: string; brand_id: string; brand_assignment_status: number }[];
      return { atLatest, brands, drafts };
    });

    expect(result.atLatest).toBe(SCHEMA_VERSION);
    // 同一個顯示名稱、四個不同品牌：不合併、也不併進「看起來一樣」的那個。
    expect(result.brands).toEqual([
      { brand_id: "brand_orphan", display_name: "未命名品牌", revision: 1 },
      { brand_id: "brand_qinghe", display_name: "未命名品牌", revision: 1 },
      { brand_id: "brand_rec_a", display_name: "未命名品牌", revision: 1 },
      { brand_id: "brand_rec_b", display_name: "未命名品牌", revision: 1 },
    ]);
    // 舊草稿的品牌歸屬是資料的一部分，不是「系統猜的」：升級後標成已確認。
    expect(result.drafts.map((draft) => [draft.brand_id, draft.brand_assignment_status])).toEqual([
      ["brand_rec_a", 2],
      ["brand_rec_b", 2],
      ["brand_qinghe", 2],
    ]);

    // 升級上來的品牌看得到、可以改名：有已確認的草稿（或案子）就不是「只有 id 沒有列」的暫存鍵。
    const token = await tokenFor(workspace);
    const app = makeApp();
    const listed = await call<BrandListJson>(app, "GET", "/v1/brands", { token });
    expect(listed.status).toBe(200);
    expect((listed.body.brands ?? []).map((brand) => [brand.brandId, brand.displayName])).toEqual([
      ["brand_orphan", "未命名品牌"],
      ["brand_qinghe", "未命名品牌"],
      ["brand_rec_a", "未命名品牌"],
      ["brand_rec_b", "未命名品牌"],
    ]);
  });
});

/**
 * 「處理中」記號是 v10 新增（票 #164）。升級只多一張表：
 * 既有的回執、草稿、待辦一列都不動，舊租戶醒來後第一次同時送兩筆才開始用到它。
 */
describe("處理中記號升級（v9 → v10）", () => {
  it("只多一張記號表，既有回執與待辦原封不動", async () => {
    const workspace = uniqueWorkspace();
    const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(workspace));

    const result = await runInDurableObject(stub, (_instance, state) => {
      const sql = state.storage.sql as unknown as SqlExecutor;
      const tables = sql.exec("SELECT name FROM sqlite_master WHERE type = 'table'").toArray() as { name: string }[];
      for (const table of tables) sql.exec(`DROP TABLE "${table.name}"`);

      const atV9 = migrate(sql, 9);
      sql.exec(
        `INSERT INTO todo (todo_id, draft_id, text, due_state, due_at, due_date, due_source, state, snoozed_until,
                           accepts_input, quick_replies_json, source_ref_json, removal_reason, revision, reminder_title)
         VALUES ('todo_v9', 'draft_v9', 'v9 的待辦', 2, NULL, '2026-12-14', 1, 2, NULL, 1, '[]', NULL, NULL, 4, '')`,
      );
      sql.exec(
        "INSERT INTO receipt (client_mutation_id, operation, receipt_json) VALUES ('cm_v9', 'todo_action', '{\"old\":true}')",
      );
      const atV10 = migrate(sql);

      const tablesAfter = sql
        .exec("SELECT name FROM sqlite_master WHERE type = 'table' AND name = 'mutation_claim'")
        .toArray() as { name: string }[];
      const todo = sql.exec("SELECT text, revision FROM todo WHERE todo_id = 'todo_v9'").one() as {
        text: string;
        revision: number;
      };
      const receipt = sql.exec("SELECT receipt_json FROM receipt WHERE client_mutation_id = 'cm_v9'").one() as {
        receipt_json: string;
      };
      const claimRows = sql.exec("SELECT COUNT(*) AS count FROM mutation_claim").one() as { count: number };
      return { atV9, atV10, tablesAfter, todo, receipt, claimRows };
    });

    expect(result.atV9).toBe(9);
    expect(result.atV10).toBe(SCHEMA_VERSION);
    expect(result.tablesAfter).toEqual([{ name: "mutation_claim" }]);
    expect(result.todo).toEqual({ text: "v9 的待辦", revision: 4 });
    expect(result.receipt.receipt_json).toBe('{"old":true}');
    expect(result.claimRows.count).toBe(0);
  });
});

/**
 * 事實的確認層級是 v11 新增（票 #58）。舊事實都是人確認過的（v7 起就是這個語意），
 * 所以升級一律補成已確認；confirmed_at 用建立時間回填，不捏造新的確認時間。
 */
describe("事實確認層級升級（v10 → v11）", () => {
  it("舊事實一律變成已確認，確認時間就是建立時間，來源留空", async () => {
    const workspace = uniqueWorkspace();
    const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(workspace));
    const result = await runInDurableObject(stub, (_instance, state) => {
      const sql = state.storage.sql as unknown as SqlExecutor;
      const tables = sql.exec("SELECT name FROM sqlite_master WHERE type = 'table'").toArray() as { name: string }[];
      for (const table of tables) sql.exec(`DROP TABLE "${table.name}"`);
      migrate(sql, 10);
      sql.exec(
        `INSERT INTO brand_fact (brand_fact_id, draft_id, brand_id, text, pending_id, created_at, deal_id)
         VALUES ('bfact_old', 'draft_old', 'brand_qinghe', '舊事實', NULL, '2026-12-11T09:00:00.000Z', NULL)`,
      );
      const atLatest = migrate(sql);
      const row = sql
        .exec("SELECT state, revision, confirmed_at, later_until, source_json FROM brand_fact WHERE brand_fact_id = 'bfact_old'")
        .one() as Record<string, unknown>;
      // 模擬中斷重跑：欄位與版本都已存在，再跑一次不會改掉確認時間。
      sql.exec("DELETE FROM schema_migration WHERE version = 11");
      migrate(sql);
      const again = sql
        .exec("SELECT state, revision, confirmed_at FROM brand_fact WHERE brand_fact_id = 'bfact_old'")
        .one() as Record<string, unknown>;
      return { atLatest, row, again };
    });

    expect(result.atLatest).toBe(SCHEMA_VERSION);
    expect(result.row).toEqual({
      state: 1,
      revision: 1,
      confirmed_at: "2026-12-11T09:00:00.000Z",
      later_until: null,
      source_json: null,
    });
    expect(result.again).toEqual({ state: 1, revision: 1, confirmed_at: "2026-12-11T09:00:00.000Z" });
  });
});

/**
 * 更新狀況建議表是 v12 新增（票 #222）。升級只多一張表，既有的品牌、案子、草稿、
 * 事實、待辦與回執一列都不動；中斷後重跑遷移也只會收斂，不會重建資料。
 */
describe("更新狀況建議表升級（v11 → v12）", () => {
  it("只補建議表，舊的商機、事實、待辦與回執原封不動", async () => {
    const workspace = uniqueWorkspace();
    const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(workspace));

    const result = await runInDurableObject(stub, (_instance, state) => {
      const sql = state.storage.sql as unknown as SqlExecutor;
      const tables = sql.exec("SELECT name FROM sqlite_master WHERE type = 'table'").toArray() as { name: string }[];
      for (const table of tables) sql.exec(`DROP TABLE "${table.name}"`);

      const atV11 = migrate(sql, 11);
      sql.exec(
        `INSERT INTO brand (brand_id, display_name, revision, created_at, updated_at)
         VALUES ('brand_qinghe', '晴禾選品', 2, '2026-12-01T00:00:00.000Z', '2026-12-02T00:00:00.000Z')`,
      );
      sql.exec(
        `INSERT INTO deal (deal_id, brand_id, short_name, revision, created_at, updated_at)
         VALUES ('deal_qinghe_wudian', 'brand_qinghe', '五店擴點', 3, '2026-12-01T00:00:00.000Z', '2026-12-02T00:00:00.000Z')`,
      );
      sql.exec(
        `INSERT INTO brand_fact (brand_fact_id, draft_id, brand_id, text, pending_id, created_at, deal_id, state, revision, confirmed_at, later_until, source_json)
         VALUES ('bfact_old', 'draft_old', 'brand_qinghe', '目前三店', NULL, '2026-12-01T00:00:00.000Z', 'deal_qinghe_wudian', 2, 4, NULL, NULL, '{"kind":1}')`,
      );
      sql.exec(
        `INSERT INTO todo (todo_id, draft_id, text, due_state, due_at, due_date, due_source, state, snoozed_until, accepts_input, quick_replies_json, source_ref_json, removal_reason, revision, reminder_title, deal_id)
         VALUES ('todo_old', 'draft_old', '約下週三對齊', 2, NULL, '2026-12-16', 1, 2, NULL, 1, '[]', NULL, NULL, 5, '', 'deal_qinghe_wudian')`,
      );
      sql.exec(
        "INSERT INTO receipt (client_mutation_id, operation, receipt_json) VALUES ('cm_old', 'todo_action', '{\"old\":true}')",
      );
      const factColumns =
        "brand_fact_id, draft_id, brand_id, text, pending_id, created_at, deal_id, state, revision, confirmed_at, later_until, source_json";
      // v19 多了 stage 欄（票 #395）；這裡比的是舊欄位原封不動。
      const dealColumns = "deal_id, brand_id, short_name, revision, created_at, updated_at";
      const todoColumns =
        "todo_id, draft_id, text, due_state, due_at, due_date, due_source, state, snoozed_until, accepts_input, quick_replies_json, source_ref_json, removal_reason, revision, reminder_title, deal_id";
      const before = {
        brand: sql.exec("SELECT brand_id, display_name, revision, created_at, updated_at FROM brand").toArray(),
        deal: sql.exec(`SELECT ${dealColumns} FROM deal`).toArray(),
        fact: sql.exec(`SELECT ${factColumns} FROM brand_fact`).toArray(),
        todo: sql.exec(`SELECT ${todoColumns} FROM todo`).toArray(),
        receipt: sql.exec("SELECT * FROM receipt").toArray(),
      };

      const atLatest = migrate(sql);
      // 模擬中斷重跑：表已存在，再跑一次仍不會改動舊資料或把表重建。
      sql.exec("DELETE FROM schema_migration WHERE version = 12");
      const rerun = migrate(sql);
      const after = {
        brand: sql.exec("SELECT brand_id, display_name, revision, created_at, updated_at FROM brand").toArray(),
        deal: sql.exec(`SELECT ${dealColumns} FROM deal`).toArray(),
        fact: sql.exec(`SELECT ${factColumns} FROM brand_fact`).toArray(),
        todo: sql.exec(`SELECT ${todoColumns} FROM todo`).toArray(),
        receipt: sql.exec("SELECT * FROM receipt").toArray(),
      };
      const table = sql
        .exec("SELECT sql FROM sqlite_master WHERE type = 'table' AND name = 'deal_update_suggestion'")
        .toArray() as { sql: string }[];
      const count = sql.exec("SELECT COUNT(*) AS count FROM deal_update_suggestion").one() as { count: number };
      return { atV11, atLatest, rerun, before, after, table, count };
    });

    expect(result.atV11).toBe(11);
    expect(result.atLatest).toBe(SCHEMA_VERSION);
    expect(result.rerun).toBe(SCHEMA_VERSION);
    expect(result.after).toEqual(result.before);
    expect(result.table).toHaveLength(1);
    expect(result.table[0]?.sql).toContain("client_mutation_id TEXT NOT NULL UNIQUE");
    expect(result.table[0]?.sql).toContain("items_json TEXT NOT NULL");
    expect(result.count.count).toBe(0);
  });
});

/**
 * 按完成套用（票 #223）是 v13：建議多存逐項結果、待辦多存「被更新收掉」的來源、
 * 案情多存取代時間供排序。既有案情、待辦、待處理建議與已過期記號的值都不動。
 */
describe("更新狀況套用欄位升級（v12 → v13）", () => {
  it("只補三個欄位，既有案情、待辦、待處理建議與已過期記號都不變", async () => {
    const workspace = uniqueWorkspace();
    const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(workspace));
    const result = await runInDurableObject(stub, (_instance, state) => {
      const sql = state.storage.sql as unknown as SqlExecutor;
      const tables = sql.exec("SELECT name FROM sqlite_master WHERE type = 'table'").toArray() as { name: string }[];
      for (const table of tables) sql.exec(`DROP TABLE "${table.name}"`);

      const atV12 = migrate(sql, 12);
      sql.exec(
        `INSERT INTO brand (brand_id, display_name, revision, created_at, updated_at)
         VALUES ('brand_qinghe', '晴禾選品', 2, '2026-12-01T00:00:00.000Z', '2026-12-02T00:00:00.000Z')`,
      );
      sql.exec(
        `INSERT INTO deal (deal_id, brand_id, short_name, revision, created_at, updated_at)
         VALUES ('deal_qinghe_wudian', 'brand_qinghe', '五店擴點', 3, '2026-12-01T00:00:00.000Z', '2026-12-02T00:00:00.000Z')`,
      );
      sql.exec(
        `INSERT INTO brand_fact (brand_fact_id, draft_id, brand_id, text, pending_id, created_at, deal_id, state, revision, confirmed_at, later_until, source_json)
         VALUES ('bfact_old', 'draft_old', 'brand_qinghe', '目前三店', NULL, '2026-12-01T00:00:00.000Z', 'deal_qinghe_wudian', 2, 4, '2026-12-02T00:00:00.000Z', '2026-12-05T00:00:00.000Z', '{"kind":1,"quote":"目前三店"}')`,
      );
      sql.exec(
        `INSERT INTO todo (todo_id, draft_id, text, due_state, due_at, due_date, due_source, state, snoozed_until, accepts_input, quick_replies_json, source_ref_json, removal_reason, revision, reminder_title, deal_id)
         VALUES ('todo_old', 'draft_old', '約下週三對齊', 2, NULL, '2026-12-16', 1, 3, '2026-12-17T01:00:00.000Z', 1, '["這週五前"]', NULL, NULL, 5, '對齊', 'deal_qinghe_wudian')`,
      );
      sql.exec(
        `INSERT INTO deal_update_suggestion (suggestion_id, client_mutation_id, deal_id, status, source, items_json, created_at, expires_at)
         VALUES ('sugg_pending', 'cm_pending', 'deal_qinghe_wudian', 1, 3, '[{"kind":"add_fact","text":"本季先暫緩","quote":"先暫緩"}]', '2026-12-20T06:00:00.000Z', '2027-01-19T06:00:00.000Z')`,
      );
      sql.exec(
        `INSERT INTO deal_update_suggestion (suggestion_id, client_mutation_id, deal_id, status, source, items_json, created_at, expires_at)
         VALUES ('sugg_expired', 'cm_expired', 'deal_qinghe_wudian', 5, 0, '[]', '2026-11-20T06:00:00.000Z', '2026-12-20T06:00:00.000Z')`,
      );
      sql.exec(
        "INSERT INTO receipt (client_mutation_id, operation, receipt_json) VALUES ('cm_old', 'todo_action', '{\"old\":true}')",
      );
      const factColumns =
        "brand_fact_id, draft_id, brand_id, text, pending_id, created_at, deal_id, state, revision, confirmed_at, later_until, source_json";
      const todoColumns =
        "todo_id, draft_id, text, due_state, due_at, due_date, due_source, state, snoozed_until, accepts_input, quick_replies_json, source_ref_json, removal_reason, revision, reminder_title, deal_id";
      const suggestionColumns = "suggestion_id, client_mutation_id, deal_id, status, source, items_json, created_at, expires_at";
      const snapshot = () => ({
        fact: sql.exec(`SELECT ${factColumns} FROM brand_fact`).toArray(),
        todo: sql.exec(`SELECT ${todoColumns} FROM todo`).toArray(),
        suggestions: sql.exec(`SELECT ${suggestionColumns} FROM deal_update_suggestion ORDER BY rowid`).toArray(),
        receipt: sql.exec("SELECT * FROM receipt").toArray(),
      });
      const before = snapshot();

      const atLatest = migrate(sql);
      const after = snapshot();
      // 模擬中斷重跑：欄位已存在，再跑一次仍收斂且不動舊資料。
      sql.exec("DELETE FROM schema_migration WHERE version >= 13");
      const rerun = migrate(sql);
      const again = snapshot();
      const newValues = {
        factUpdatedAt: sql.exec("SELECT updated_at FROM brand_fact WHERE brand_fact_id = 'bfact_old'").one(),
        todoCloseSource: sql.exec("SELECT close_source_json FROM todo WHERE todo_id = 'todo_old'").one(),
        pendingApplyResult: sql.exec("SELECT apply_result_json FROM deal_update_suggestion WHERE suggestion_id = 'sugg_pending'").one(),
        expiredApplyResult: sql.exec("SELECT apply_result_json FROM deal_update_suggestion WHERE suggestion_id = 'sugg_expired'").one(),
      };
      const columns = sql
        .exec(
          "SELECT name FROM pragma_table_info(?) WHERE name IN ('apply_result_json', 'close_source_json', 'updated_at') ORDER BY name",
          "todo",
        )
        .toArray() as { name: string }[];
      return { atV12, atLatest, rerun, before, after, again, newValues, columns };
    });

    expect(result.atV12).toBe(12);
    expect(result.atLatest).toBe(SCHEMA_VERSION);
    expect(result.rerun).toBe(SCHEMA_VERSION);
    expect(result.after).toEqual(result.before);
    expect(result.again).toEqual(result.before);
    expect(result.newValues).toEqual({
      factUpdatedAt: { updated_at: null },
      todoCloseSource: { close_source_json: null },
      pendingApplyResult: { apply_result_json: null },
      expiredApplyResult: { apply_result_json: null },
    });
    expect(result.columns).toEqual([{ name: "close_source_json" }]);
  });
});

/**
 * 刪除原因時間是 v15 新增（票 #280）：只補 todo.removed_at，
 * 既有的待辦、原因與回執一列都不動；中斷後重跑遷移也只會收斂。
 */
describe("刪除原因時間升級（v14 → v15）", () => {
  it("只補 todo.removed_at，舊待辦與既有原因原封不動，中斷重跑不變", async () => {
    const workspace = uniqueWorkspace();
    const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(workspace));
    const result = await runInDurableObject(stub, (_instance, state) => {
      const sql = state.storage.sql as unknown as SqlExecutor;
      const tables = sql.exec("SELECT name FROM sqlite_master WHERE type = 'table'").toArray() as { name: string }[];
      for (const table of tables) sql.exec(`DROP TABLE "${table.name}"`);

      const atV14 = migrate(sql, 14);
      sql.exec(
        `INSERT INTO todo (todo_id, draft_id, text, due_state, due_at, due_date, due_source, state, snoozed_until,
                           accepts_input, quick_replies_json, source_ref_json, removal_reason, revision, reminder_title, deal_id)
         VALUES ('todo_v14', 'draft_v14', '舊待辦', 2, NULL, '2026-12-14', 1, 5, NULL, 1, '[]', NULL, 3, 4, '', 'deal_qinghe')`,
      );
      const atLatest = migrate(sql);
      const first = sql
        .exec("SELECT state, removal_reason, removed_at, revision FROM todo WHERE todo_id = 'todo_v14'")
        .one() as Record<string, unknown>;
      // 模擬中斷重跑：欄位與版本都已存在，再跑一次不會改掉舊資料。
      sql.exec("DELETE FROM schema_migration WHERE version = 15");
      const rerun = migrate(sql);
      const again = sql
        .exec("SELECT state, removal_reason, removed_at, revision FROM todo WHERE todo_id = 'todo_v14'")
        .one() as Record<string, unknown>;
      return { atV14, atLatest, rerun, first, again };
    });

    expect(result.atV14).toBe(14);
    expect(result.atLatest).toBe(SCHEMA_VERSION);
    expect(result.rerun).toBe(SCHEMA_VERSION);
    expect(result.first).toEqual({ state: 5, removal_reason: 3, removed_at: null, revision: 4 });
    expect(result.again).toEqual(result.first);
  });
});

/**
 * 聯絡人上雲是 v17 新增（票 #291）：只補 contact／contact_brand 兩張表與 active email 唯一索引。
 * 既有草稿、待辦與詞彙建議一列都不動；中斷後重跑遷移也只會收斂。
 */
describe("聯絡人上雲升級（v15 → v17）", () => {
  it("只補詞彙建議欄與聯絡人表，舊草稿原封不動，中斷重跑收斂", async () => {
    const workspace = uniqueWorkspace();
    const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(workspace));
    const result = await runInDurableObject(stub, (_instance, state) => {
      const sql = state.storage.sql as unknown as SqlExecutor;
      const tables = sql.exec("SELECT name FROM sqlite_master WHERE type = 'table'").toArray() as { name: string }[];
      for (const table of tables) sql.exec(`DROP TABLE "${table.name}"`);

      const atV15 = migrate(sql, 15);
      sql.exec(
        `INSERT INTO draft (draft_id, recording_id, brand_id, revision, state, read_at, created_at, framework_json, transcript_meta_json)
         VALUES ('draft_v15', 'rec_v15', 'brand_qinghe', 2, 1, NULL, '2026-12-20T00:00:00.000Z', '{}', NULL)`,
      );
      const atLatest = migrate(sql);
      const draft = sql
        .exec("SELECT draft_id, recording_id, brand_id, revision, state, terminology_suggestions_json FROM draft WHERE draft_id = 'draft_v15'")
        .one() as Record<string, unknown>;
      const contactTable = sql.exec("SELECT name FROM sqlite_master WHERE type = 'table' AND name = 'contact'").toArray();
      const contactBrandTable = sql.exec("SELECT name FROM sqlite_master WHERE type = 'table' AND name = 'contact_brand'").toArray();
      const activeEmailIndex = sql
        .exec("SELECT sql FROM sqlite_master WHERE type = 'index' AND name = 'contact_active_email'")
        .toArray() as { sql: string }[];
      // 模擬中斷重跑：表已存在但版本號沒落帳，再跑一次仍收斂且不動舊資料。
      sql.exec("DELETE FROM schema_migration WHERE version >= 17");
      const rerun = migrate(sql);
      const draftAgain = sql
        .exec("SELECT draft_id, recording_id, brand_id, revision, state, terminology_suggestions_json FROM draft WHERE draft_id = 'draft_v15'")
        .one() as Record<string, unknown>;
      const versions = sql
        .exec("SELECT version FROM schema_migration WHERE version >= 16 ORDER BY version")
        .toArray() as { version: number }[];
      return { atV15, atLatest, draft, draftAgain, contactTable, contactBrandTable, activeEmailIndex, rerun, versions };
    });

    expect(result.atV15).toBe(15);
    expect(result.atLatest).toBe(SCHEMA_VERSION);
    expect(result.rerun).toBe(SCHEMA_VERSION);
    expect(result.draft).toEqual({
      draft_id: "draft_v15",
      recording_id: "rec_v15",
      brand_id: "brand_qinghe",
      revision: 2,
      state: 1,
      terminology_suggestions_json: null,
    });
    expect(result.draftAgain).toEqual(result.draft);
    expect(result.contactTable).toEqual([{ name: "contact" }]);
    expect(result.contactBrandTable).toEqual([{ name: "contact_brand" }]);
    expect(result.activeEmailIndex).toHaveLength(1);
    expect(result.activeEmailIndex[0]?.sql).toContain("UNIQUE");
    expect(result.activeEmailIndex[0]?.sql).toContain("WHERE state = 1 AND email_norm <> ''");
    expect(result.versions).toEqual([{ version: 16 }, { version: 17 }, { version: 18 }, { version: 19 }, { version: 20 }, { version: 21 }, { version: 22 }, { version: 23 }, { version: 24 }, { version: 25 }, { version: 26 }, { version: 27 }, { version: 28 }, { version: 29 }, { version: 30 }, { version: 31 }, { version: 32 }, { version: 33 }, { version: 34 }, { version: 35 }, { version: 36 }, { version: 37 }, { version: 38 }, { version: 39 }, { version: 40 }, { version: 41 }, { version: 42 }, { version: 43 }, { version: 44 }, { version: 45 }, { version: 46 }, { version: 47 }, { version: 48 }]);
  });
});

/**
 * v16 已有會後草稿的詞彙建議（票 #304）：升到 v17 只補聯絡人表，
 * 既不重跑也不清掉既有的詞彙建議；中斷後重跑遷移同樣收斂。
 */
describe("聯絡人上雲升級（v16 → v17）", () => {
  it("只補聯絡人表，既有詞彙建議原封不動，中斷重跑不變", async () => {
    const workspace = uniqueWorkspace();
    const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(workspace));
    const result = await runInDurableObject(stub, (_instance, state) => {
      const sql = state.storage.sql as unknown as SqlExecutor;
      const tables = sql.exec("SELECT name FROM sqlite_master WHERE type = 'table'").toArray() as { name: string }[];
      for (const table of tables) sql.exec(`DROP TABLE "${table.name}"`);

      const atV16 = migrate(sql, 16);
      sql.exec(
        `INSERT INTO draft (draft_id, recording_id, brand_id, revision, state, read_at, created_at, framework_json,
                            transcript_meta_json, terminology_suggestions_json)
         VALUES ('draft_v16', 'rec_v16', 'brand_qinghe', 3, 1, NULL, '2026-12-20T00:00:00.000Z', '{}', NULL,
                 '[{"wrong":"晴合選品","right":"晴禾選品"}]')`,
      );
      const atLatest = migrate(sql);
      const draft = sql
        .exec("SELECT draft_id, revision, terminology_suggestions_json FROM draft WHERE draft_id = 'draft_v16'")
        .one() as Record<string, unknown>;
      const contactTable = sql.exec("SELECT name FROM sqlite_master WHERE type = 'table' AND name = 'contact'").toArray();
      // 模擬中斷重跑：表已存在但版本號沒落帳，再跑一次仍收斂且不動舊資料。
      sql.exec("DELETE FROM schema_migration WHERE version >= 17");
      const rerun = migrate(sql);
      const draftAgain = sql
        .exec("SELECT draft_id, revision, terminology_suggestions_json FROM draft WHERE draft_id = 'draft_v16'")
        .one() as Record<string, unknown>;
      const versions = sql
        .exec("SELECT version FROM schema_migration WHERE version >= 16 ORDER BY version")
        .toArray() as { version: number }[];
      return { atV16, atLatest, draft, draftAgain, contactTable, rerun, versions };
    });

    expect(result.atV16).toBe(16);
    expect(result.atLatest).toBe(SCHEMA_VERSION);
    expect(result.rerun).toBe(SCHEMA_VERSION);
    expect(result.draft).toEqual({
      draft_id: "draft_v16",
      revision: 3,
      terminology_suggestions_json: '[{"wrong":"晴合選品","right":"晴禾選品"}]',
    });
    expect(result.draftAgain).toEqual(result.draft);
    expect(result.contactTable).toEqual([{ name: "contact" }]);
    expect(result.versions).toEqual([{ version: 16 }, { version: 17 }, { version: 18 }, { version: 19 }, { version: 20 }, { version: 21 }, { version: 22 }, { version: 23 }, { version: 24 }, { version: 25 }, { version: 26 }, { version: 27 }, { version: 28 }, { version: 29 }, { version: 30 }, { version: 31 }, { version: 32 }, { version: 33 }, { version: 34 }, { version: 35 }, { version: 36 }, { version: 37 }, { version: 38 }, { version: 39 }, { version: 40 }, { version: 41 }, { version: 42 }, { version: 43 }, { version: 44 }, { version: 45 }, { version: 46 }, { version: 47 }, { version: 48 }]);
  });
});

describe("代碼商機名稱升級（v17 → v18）", () => {
  it("只把名稱等於自己品牌代碼的商機改成「未命名商機」並加版號，改過名的不動，重跑結果一樣", async () => {
    const workspace = uniqueWorkspace();
    const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(workspace));
    const result = await runInDurableObject(stub, (_instance, state) => {
      const sql = state.storage.sql as unknown as SqlExecutor;
      const tables = sql.exec("SELECT name FROM sqlite_master WHERE type = 'table'").toArray() as { name: string }[];
      for (const table of tables) sql.exec(`DROP TABLE "${table.name}"`);

      const atV17 = migrate(sql, 17);
      const insert = (dealId: string, brandId: string, shortName: string, revision: number) =>
        sql.exec(
          `INSERT INTO deal (deal_id, brand_id, short_name, revision, created_at, updated_at)
           VALUES (?, ?, ?, ?, '2026-12-01T00:00:00.000Z', '2026-12-01T00:00:00.000Z')`,
          dealId,
          brandId,
          shortName,
          revision,
        );
      insert("deal_code", "brand_3a71", "brand_3a71", 1);
      insert("deal_renamed", "brand_qinghe", "會員系統", 4);
      // 名稱是「別的」品牌代碼：不是系統自己填的那一種，不動。
      insert("deal_other", "brand_shanlan", "brand_3a71", 2);
      const read = () =>
        sql.exec("SELECT deal_id, short_name, revision, updated_at FROM deal ORDER BY deal_id").toArray() as {
          deal_id: string;
          short_name: string;
          revision: number;
          updated_at: string;
        }[];

      const atLatest = migrate(sql);
      const upgraded = read();
      sql.exec("DELETE FROM schema_migration WHERE version = 18");
      const rerun = migrate(sql);
      return { atV17, atLatest, upgraded, rerun, again: read() };
    });

    expect(result.atV17).toBe(17);
    expect(result.atLatest).toBe(SCHEMA_VERSION);
    expect(result.rerun).toBe(SCHEMA_VERSION);
    expect(result.upgraded.map(({ deal_id, short_name, revision }) => ({ deal_id, short_name, revision }))).toEqual([
      { deal_id: "deal_code", short_name: "未命名商機", revision: 2 },
      { deal_id: "deal_other", short_name: "brand_3a71", revision: 2 },
      { deal_id: "deal_renamed", short_name: "會員系統", revision: 4 },
    ]);
    // 資料升級不算「有更新」：品牌清單照最近更新排序，動了時間這些品牌會整批跳到最前面。
    expect(result.upgraded.map((row) => row.updated_at)).toEqual(Array(3).fill("2026-12-01T00:00:00.000Z"));
    expect(result.again).toEqual(result.upgraded);
  });
});

describe("待處理清單補收到時間（v28 → v29）", () => {
  it("既有佇列補上 received_ms = 0，既有資料不動，中斷重跑收斂", async () => {
    const workspace = uniqueWorkspace();
    const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(workspace));
    const result = await runInDurableObject(stub, (_instance, state) => {
      const sql = state.storage.sql as unknown as SqlExecutor;
      const tables = sql.exec("SELECT name FROM sqlite_master WHERE type = 'table'").toArray() as { name: string }[];
      for (const table of tables) sql.exec(`DROP TABLE "${table.name}"`);

      const atV28 = migrate(sql, 28);
      sql.exec(
        "INSERT INTO mail_queue (message_id, kind, thread_id, scan_all, attempts, next_at, enqueued_ms) VALUES ('m_v28', 'inbox', 't_v28', 0, 2, 100, 50)",
      );
      const atLatest = migrate(sql);
      const row = sql.exec("SELECT message_id, attempts, next_at, enqueued_ms, received_ms FROM mail_queue WHERE message_id = 'm_v28'").one();
      sql.exec("DELETE FROM schema_migration WHERE version = 29");
      const rerun = migrate(sql);
      return { atV28, atLatest, rerun, row };
    });

    expect(result.atV28).toBe(28);
    expect(result.atLatest).toBe(SCHEMA_VERSION);
    expect(result.rerun).toBe(SCHEMA_VERSION);
    expect(result.row).toEqual({ message_id: "m_v28", attempts: 2, next_at: 100, enqueued_ms: 50, received_ms: 0 });
  });
});

describe("授權過期計時與陌生寄件人選擇（v30 → v31）", () => {
  it("既有 gmail_connection 補上過期欄位，建出 mail_sender_choice，中斷重跑收斂", async () => {
    const workspace = uniqueWorkspace();
    const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(workspace));
    const result = await runInDurableObject(stub, (_instance, state) => {
      const sql = state.storage.sql as unknown as SqlExecutor;
      const tables = sql.exec("SELECT name FROM sqlite_master WHERE type = 'table'").toArray() as { name: string }[];
      for (const table of tables) sql.exec(`DROP TABLE "${table.name}"`);

      const atV30 = migrate(sql, 30);
      sql.exec(
        `INSERT INTO gmail_connection (workspace_id, state, google_account_email, scopes_json, connected_at,
                                       refresh_token_sealed, access_token_sealed, access_token_expires_at, client_mutation_id)
         VALUES ('ws_v30', 3, 'tom@qinghe.example', '[]', '2026-12-01T00:00:00.000Z', NULL, NULL, NULL, 'cm_1')`,
      );
      const atLatest = migrate(sql);
      const row = sql
        .exec("SELECT state, expired_at_ms, expiry_reminded_ms FROM gmail_connection WHERE workspace_id = 'ws_v30'")
        .one();
      const choiceTable = sql.exec("SELECT name FROM sqlite_master WHERE type = 'table' AND name = 'mail_sender_choice'").toArray();
      sql.exec("DELETE FROM schema_migration WHERE version = 31");
      const rerun = migrate(sql);
      return { atV30, atLatest, rerun, row, choiceTable };
    });

    expect(result.atV30).toBe(30);
    expect(result.atLatest).toBe(SCHEMA_VERSION);
    expect(result.rerun).toBe(SCHEMA_VERSION);
    expect(result.row).toEqual({ state: 3, expired_at_ms: 0, expiry_reminded_ms: 0 });
    expect(result.choiceTable).toEqual([{ name: "mail_sender_choice" }]);
  });
});

describe("回過信才算回覆（v32 → v33）", () => {
  it("保留主線 V32 的 watch_rule 與舊郵件資料，新增寄出收件人、核實回信表與待核實收件匣，中斷重跑收斂", async () => {
    const workspace = uniqueWorkspace();
    const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(workspace));
    const result = await runInDurableObject(stub, (_instance, state) => {
      const sql = state.storage.sql as unknown as SqlExecutor;
      const tables = sql.exec("SELECT name FROM sqlite_master WHERE type = 'table'").toArray() as { name: string }[];
      for (const table of tables) sql.exec(`DROP TABLE "${table.name}"`);

      const atV32 = migrate(sql, 32);
      sql.exec(
        `INSERT INTO watch_rule (watch_id, brand_id, deal_id, kind, state, expires_on, revision, created_at, updated_at)
         VALUES ('watch_keep', 'brand_a', 'deal_a', 1, 1, '2030-04-01', 1, '2030-03-01T00:00:00Z', '2030-03-01T00:00:00Z')`,
      );
      sql.exec(
        `INSERT INTO mail_pending (message_id, sender_email, sender_name, received_ms, day, excerpt, brand_ids_json, kind, thread_id, summary, waiting)
         VALUES ('old_pending', 'old@stranger.example', '舊陌生人', 1000, '2030-03-01', '舊開頭', '[]', 'unknown', 'th_old', '', 0)`,
      );
      sql.exec(
        `INSERT INTO mail_record (message_id, brand_id, deal_id, sender_email, sender_name, received_ms, day, excerpt, waiting, thread_id, summary)
         VALUES ('old_record', 'brand_a', 'deal_a', 'old@client.example', '舊客戶', 1000, '2030-03-01', '舊往來', 1, 'th_old', '')`,
      );
      const atLatest = migrate(sql);
      const sentTable = sql.exec("SELECT name FROM sqlite_master WHERE type = 'table' AND name = 'mail_sent_recipient'").toArray();
      const repliedTable = sql.exec("SELECT name FROM sqlite_master WHERE type = 'table' AND name = 'mail_replied_sender'").toArray();
      const unverifiedTable = sql.exec("SELECT name FROM sqlite_master WHERE type = 'table' AND name = 'mail_unverified'").toArray();
      sql.exec("DELETE FROM schema_migration WHERE version = 33");
      const rerun = migrate(sql);
      const watch = sql.exec("SELECT watch_id, brand_id, state FROM watch_rule WHERE watch_id = 'watch_keep'").one();
      const pending = sql.exec("SELECT message_id, excerpt FROM mail_pending WHERE message_id = 'old_pending'").one();
      const record = sql.exec("SELECT message_id, excerpt FROM mail_record WHERE message_id = 'old_record'").one();
      return { atV32, atLatest, rerun, sentTable, repliedTable, unverifiedTable, watch, pending, record };
    });

    expect(result.atV32).toBe(32);
    expect(result.atLatest).toBe(SCHEMA_VERSION);
    expect(result.rerun).toBe(SCHEMA_VERSION);
    expect(result.sentTable).toEqual([{ name: "mail_sent_recipient" }]);
    expect(result.repliedTable).toEqual([{ name: "mail_replied_sender" }]);
    expect(result.unverifiedTable).toEqual([{ name: "mail_unverified" }]);
    expect(result.watch).toEqual({ watch_id: "watch_keep", brand_id: "brand_a", state: 1 });
    expect(result.pending).toEqual({ message_id: "old_pending", excerpt: "舊開頭" });
    expect(result.record).toEqual({ message_id: "old_record", excerpt: "舊往來" });
  });
});

describe("會後整理量測（v36 → v37）", () => {
  it("既有 transcription_job 補上 audio_uploaded_at_ms = 0，舊資料不動，中斷重跑收斂", async () => {
    const workspace = uniqueWorkspace();
    const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(workspace));
    const result = await runInDurableObject(stub, (_instance, state) => {
      const sql = state.storage.sql as unknown as SqlExecutor;
      const tables = sql.exec("SELECT name FROM sqlite_master WHERE type = 'table'").toArray() as { name: string }[];
      for (const table of tables) sql.exec(`DROP TABLE "${table.name}"`);

      const atV36 = migrate(sql, 36);
      sql.exec(
        "INSERT INTO transcription_job (recording_id, device_id, started_at, updated_at, draft_id) VALUES ('rec_v36', 'device_old', '2026-12-01T00:00:00.000Z', '2026-12-01T00:00:00.000Z', 'draft_v36')",
      );
      const atLatest = migrate(sql);
      const row = sql.exec("SELECT recording_id, device_id, draft_id, audio_uploaded_at_ms FROM transcription_job WHERE recording_id = 'rec_v36'").one();
      sql.exec("DELETE FROM schema_migration WHERE version = 37");
      const rerun = migrate(sql);
      return { atV36, atLatest, rerun, row };
    });

    expect(result.atV36).toBe(36);
    expect(result.atLatest).toBe(SCHEMA_VERSION);
    expect(result.rerun).toBe(SCHEMA_VERSION);
    expect(result.row).toEqual({ recording_id: "rec_v36", device_id: "device_old", draft_id: "draft_v36", audio_uploaded_at_ms: 0 });
  });
});
describe("草稿自動歸案與待辦（v36 → v38 與 v37 → v38）", () => {
  it("v36 舊資料直接升到 v38：保留原資料，補上音檔時間與自動狀態預設，中斷重跑收斂", async () => {
    const workspace = uniqueWorkspace();
    const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(workspace));
    const result = await runInDurableObject(stub, (_instance, state) => {
      const sql = state.storage.sql as unknown as SqlExecutor;
      const tables = sql.exec("SELECT name FROM sqlite_master WHERE type = 'table'").toArray() as { name: string }[];
      for (const table of tables) sql.exec(`DROP TABLE "${table.name}"`);

      const atV36 = migrate(sql, 36);
      sql.exec(
        "INSERT INTO draft (draft_id, recording_id, brand_id, revision, state, created_at, framework_json) VALUES ('draft_v36', 'rec_v36', 'brand_a', 1, 3, '2026-12-01T00:00:00.000Z', '{}')",
      );
      sql.exec(
        "INSERT INTO todo (todo_id, draft_id, text, due_state, due_source, state, accepts_input, quick_replies_json, revision) VALUES ('todo_v36', 'draft_v36', '舊待辦', 1, 1, 1, 0, '[]', 1)",
      );
      sql.exec(
        "INSERT INTO transcription_job (recording_id, device_id, started_at, updated_at, draft_id) VALUES ('rec_v36', 'device_old', '2026-12-01T00:00:00.000Z', '2026-12-01T00:00:00.000Z', 'draft_v36')",
      );
      const atLatest = migrate(sql);
      const draft = sql.exec("SELECT draft_id, auto_actions_enabled, auto_assignment_state FROM draft WHERE draft_id = 'draft_v36'").one();
      const todo = sql.exec("SELECT todo_id, auto_state, deal_follows_draft, auto_base_revision FROM todo WHERE todo_id = 'todo_v36'").one();
      const job = sql.exec("SELECT recording_id, audio_uploaded_at_ms FROM transcription_job WHERE recording_id = 'rec_v36'").one();
      sql.exec("DELETE FROM schema_migration WHERE version >= 38");
      const rerun = migrate(sql);
      return { atV36, atLatest, rerun, draft, todo, job };
    });

    expect(result.atV36).toBe(36);
    expect(result.atLatest).toBe(SCHEMA_VERSION);
    expect(result.rerun).toBe(SCHEMA_VERSION);
    expect(result.draft).toEqual({ draft_id: "draft_v36", auto_actions_enabled: 0, auto_assignment_state: 0 });
    expect(result.todo).toEqual({ todo_id: "todo_v36", auto_state: 0, deal_follows_draft: 1, auto_base_revision: 1 });
    expect(result.job).toEqual({ recording_id: "rec_v36", audio_uploaded_at_ms: 0 });
  });

  it("v37 已上線資料升到 v38：音檔上傳時間留著，補上草稿與待辦自動狀態預設", async () => {
    const workspace = uniqueWorkspace();
    const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(workspace));
    const result = await runInDurableObject(stub, (_instance, state) => {
      const sql = state.storage.sql as unknown as SqlExecutor;
      const tables = sql.exec("SELECT name FROM sqlite_master WHERE type = 'table'").toArray() as { name: string }[];
      for (const table of tables) sql.exec(`DROP TABLE "${table.name}"`);

      const atV37 = migrate(sql, 37);
      sql.exec(
        "INSERT INTO draft (draft_id, recording_id, brand_id, revision, state, created_at, framework_json) VALUES ('draft_v37', 'rec_v37', 'brand_a', 1, 3, '2026-12-01T00:00:00.000Z', '{}')",
      );
      sql.exec(
        "INSERT INTO todo (todo_id, draft_id, text, due_state, due_source, state, accepts_input, quick_replies_json, revision) VALUES ('todo_v37', 'draft_v37', '舊待辦', 1, 1, 1, 0, '[]', 1)",
      );
      sql.exec(
        "INSERT INTO transcription_job (recording_id, device_id, started_at, updated_at, draft_id, audio_uploaded_at_ms) VALUES ('rec_v37', 'device_old', '2026-12-01T00:00:00.000Z', '2026-12-01T00:00:00.000Z', 'draft_v37', 1767225600123)",
      );
      const atLatest = migrate(sql);
      const draft = sql.exec("SELECT draft_id, auto_actions_enabled, auto_assignment_state FROM draft WHERE draft_id = 'draft_v37'").one();
      const todo = sql.exec("SELECT todo_id, auto_state, deal_follows_draft, auto_base_revision FROM todo WHERE todo_id = 'todo_v37'").one();
      const job = sql.exec("SELECT recording_id, audio_uploaded_at_ms FROM transcription_job WHERE recording_id = 'rec_v37'").one();
      sql.exec("DELETE FROM schema_migration WHERE version >= 38");
      const rerun = migrate(sql);
      return { atV37, atLatest, rerun, draft, todo, job };
    });

    expect(result.atV37).toBe(37);
    expect(result.atLatest).toBe(SCHEMA_VERSION);
    expect(result.rerun).toBe(SCHEMA_VERSION);
    expect(result.draft).toEqual({ draft_id: "draft_v37", auto_actions_enabled: 0, auto_assignment_state: 0 });
    expect(result.todo).toEqual({ todo_id: "todo_v37", auto_state: 0, deal_follows_draft: 1, auto_base_revision: 1 });
    expect(result.job).toEqual({ recording_id: "rec_v37", audio_uploaded_at_ms: 1767225600123 });
  });
});



describe("會後直接記到商機（v38 → v39）", () => {
  it("舊草稿、舊商機與推進資料保留，補上自動狀態與階段欄位；中斷重跑收斂", async () => {
    const workspace = uniqueWorkspace();
    const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(workspace));
    const result = await runInDurableObject(stub, (_instance, state) => {
      const sql = state.storage.sql as unknown as SqlExecutor;
      const tables = sql.exec("SELECT name FROM sqlite_master WHERE type = 'table'").toArray() as { name: string }[];
      for (const table of tables) sql.exec(`DROP TABLE "${table.name}"`);

      const atV38 = migrate(sql, 38);
      sql.exec(
        `INSERT INTO deal (deal_id, brand_id, short_name, stage, revision, created_at, updated_at)
         VALUES ('deal_old', 'brand_a', '舊商機', 3, 2, '2026-12-01T00:00:00.000Z', '2026-12-02T00:00:00.000Z')`,
      );
      sql.exec(
        "INSERT INTO deal_stage_change (deal_id, from_stage, to_stage, changed_at, actor) VALUES ('deal_old', 1, 3, '2026-12-02T00:00:00.000Z', 1)",
      );
      sql.exec(
        "INSERT INTO draft (draft_id, recording_id, brand_id, revision, state, created_at, framework_json, auto_actions_enabled) VALUES ('draft_old', 'rec_old', 'brand_a', 1, 3, '2026-12-01T00:00:00.000Z', '{}', 0)",
      );
      sql.exec(
        `INSERT INTO draft_progress_candidate (draft_id, item_id, value_json, quote, occurred_at, expires_at, state, previous_json, confirmed_revision)
         VALUES ('draft_old', 'signing_date', '{"date":"2027-01-08"}', '1 月 8 日簽約', '2026-12-01T00:00:00.000Z', '2026-12-31T00:00:00.000Z', 1, NULL, 0)`,
      );
      sql.exec(
        `INSERT INTO draft_close_estimate (draft_id, seq, date, quote, quote_hash, occurred_at, expires_at, created_at)
         VALUES ('draft_old', 1, '2027-01-08', '1 月 8 日簽約', 'abc', '2026-12-01T00:00:00.000Z', '2026-12-31T00:00:00.000Z', '2026-12-01T00:00:00.000Z')`,
      );
      const atLatest = migrate(sql);
      const deal = sql.exec("SELECT stage, stage_human, stage_revision FROM deal WHERE deal_id = 'deal_old'").one();
      const candidate = sql.exec("SELECT fact_seq FROM draft_progress_candidate WHERE draft_id = 'draft_old'").one();
      const estimate = sql.exec("SELECT auto_state, auto_revision FROM draft_close_estimate WHERE draft_id = 'draft_old'").one();
      const stageTable = sql.exec("SELECT name FROM sqlite_master WHERE type = 'table' AND name = 'draft_stage_candidate'").toArray();
      const stageBase = sql.exec("SELECT stage FROM deal_stage_base WHERE deal_id = 'deal_old'").one();
      const humanCount = sql.exec("SELECT COUNT(*) AS n FROM deal_stage_human_change WHERE deal_id = 'deal_old'").one();
      sql.exec("DELETE FROM schema_migration WHERE version = 39");
      const rerun = migrate(sql);
      const humanCountAgain = sql.exec("SELECT COUNT(*) AS n FROM deal_stage_human_change WHERE deal_id = 'deal_old'").one();
      return { atV38, atLatest, rerun, deal, candidate, estimate, stageTable, stageBase, humanCount, humanCountAgain };
    });

    expect(result.atV38).toBe(38);
    expect(result.atLatest).toBe(SCHEMA_VERSION);
    expect(result.rerun).toBe(SCHEMA_VERSION);
    expect(result.deal).toEqual({ stage: 3, stage_human: 1, stage_revision: 0 });
    expect(result.candidate).toEqual({ fact_seq: 0 });
    expect(result.estimate).toEqual({ auto_state: 0, auto_revision: 0 });
    expect(result.stageTable).toEqual([{ name: "draft_stage_candidate" }]);
    expect(result.stageBase).toEqual({ stage: 3 });
    expect(result.humanCount).toEqual({ n: 1 });
    expect(result.humanCountAgain).toEqual({ n: 1 });
  });
});

describe("公司與產品資料（v41 → v43）", () => {
  it("既有自我介紹保留，補上 company_info 與 company_info_term；中斷重跑收斂", async () => {
    const workspace = uniqueWorkspace();
    const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(workspace));
    const result = await runInDurableObject(stub, (_instance, state) => {
      const sql = state.storage.sql as unknown as SqlExecutor;
      const tables = sql.exec("SELECT name FROM sqlite_master WHERE type = 'table'").toArray() as { name: string }[];
      for (const table of tables) sql.exec(`DROP TABLE "${table.name}"`);

      const atV41 = migrate(sql, 41);
      sql.exec(
        "INSERT INTO user_profile (id, company, sells, target, other, updated_at) VALUES (1, '霽雲算力', 'GPU 租賃', '', '', '2026-12-29T00:00:00.000Z')",
      );
      const atLatest = migrate(sql);
      const profile = sql.exec("SELECT company, sells FROM user_profile WHERE id = 1").one();
      const ciTables = sql
        .exec("SELECT name FROM sqlite_master WHERE type = 'table' AND name IN ('company_info', 'company_info_term') ORDER BY name")
        .toArray();
      sql.exec("DELETE FROM schema_migration WHERE version = 43");
      const rerun = migrate(sql);
      return { atV41, atLatest, rerun, profile, ciTables };
    });

    expect(result.atV41).toBe(41);
    expect(result.atLatest).toBe(SCHEMA_VERSION);
    expect(result.rerun).toBe(SCHEMA_VERSION);
    expect(result.profile).toEqual({ company: "霽雲算力", sells: "GPU 租賃" });
    expect(result.ciTables).toEqual([{ name: "company_info" }, { name: "company_info_term" }]);
  });
});

describe("公司資料管理（v43 → v46）", () => {
  it("舊資料原樣留著；#463 復原掉的不會跑進最近刪除；中斷重跑收斂", async () => {
    const workspace = uniqueWorkspace();
    const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(workspace));
    const result = await runInDurableObject(stub, (_instance, state) => {
      const sql = state.storage.sql as unknown as SqlExecutor;
      const tables = sql.exec("SELECT name FROM sqlite_master WHERE type = 'table'").toArray() as { name: string }[];
      for (const table of tables) sql.exec(`DROP TABLE "${table.name}"`);

      migrate(sql, 43);
      const insert = (id: string, content: string, kind: number, deletedAt: string | null) =>
        sql.exec(
          `INSERT INTO company_info (info_id, category, content, original_content, content_hash, original_hash,
             source_kind, source_label, source_date, state, edited, revision, created_at, updated_at, deleted_at)
           VALUES (?, '價格', ?, ?, ?, ?, 1, '貼上的文字', '2026-12-29', ?, 0, 1, '2026-12-29T00:00:00.000Z', '2026-12-29T00:00:00.000Z', ?)`,
          id, content, content, content, content, kind, deletedAt,
        );
      insert("cinfo_old", "舊的單價 100 元", 1, null);
      insert("cinfo_undone", "復原掉的單價 200 元", 3, new Date().toISOString());
      const atLatest = migrate(sql);
      sql.exec("DELETE FROM schema_migration WHERE version = 46");
      const rerun = migrate(sql);
      return { atLatest, rerun, library: companyInfoLibraryWire(sql, Date.now()) };
    });

    expect(result.atLatest).toBe(SCHEMA_VERSION);
    expect(result.rerun).toBe(SCHEMA_VERSION);
    const library = JSON.parse(result.library) as { items: { content: string; state: string }[]; deleted?: unknown[] };
    expect(library.items).toEqual([expect.objectContaining({ content: "舊的單價 100 元", state: "COMPANY_INFO_STATE_ACTIVE" })]);
    expect(library.deleted ?? []).toEqual([]);
  });
});

describe("換名紀錄欄升級（v47 → v48，票 #575）", () => {
  it("舊草稿原封不動、新欄是空字串，中斷重跑一樣", async () => {
    const workspace = uniqueWorkspace();
    const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(workspace));
    const result = await runInDurableObject(stub, (_instance, state) => {
      const sql = state.storage.sql as unknown as SqlExecutor;
      const tables = sql.exec("SELECT name FROM sqlite_master WHERE type = 'table'").toArray() as { name: string }[];
      for (const table of tables) sql.exec(`DROP TABLE "${table.name}"`);

      const atV47 = migrate(sql, 47);
      sql.exec(
        `INSERT INTO draft (draft_id, recording_id, brand_id, revision, state, read_at, created_at, framework_json, transcript_meta_json)
         VALUES ('draft_v47', 'rec_v47', 'brand_qinghe', 3, 1, NULL, '2026-12-20T00:00:00.000Z', '{}', NULL)`,
      );
      const read = () => sql.exec("SELECT revision, name_fixes_json FROM draft WHERE draft_id = 'draft_v47'").one();
      const atLatest = migrate(sql);
      const upgraded = read();
      sql.exec("DELETE FROM schema_migration WHERE version >= 48");
      const rerun = migrate(sql);
      return { atV47, atLatest, upgraded, rerun, again: read() };
    });

    expect(result.atV47).toBe(47);
    expect(result.atLatest).toBe(SCHEMA_VERSION);
    expect(result.rerun).toBe(SCHEMA_VERSION);
    expect(result.upgraded).toEqual({ revision: 3, name_fixes_json: "" });
    expect(result.again).toEqual(result.upgraded);
  });
});
