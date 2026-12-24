import { env, runInDurableObject } from "cloudflare:test";
import { beforeEach, describe, expect, it } from "vitest";

import { migrate, SCHEMA_VERSION, type SqlExecutor } from "../src/migrations";
import {
  call,
  createDeal,
  createDraft,
  makeApp,
  pendingByKey,
  resetGlobalUsage,
  tokenFor,
  uniqueWorkspace,
  uploadSegments,
  BRAND_QINGHE,
  type DraftJson,
  type ReceiptJson,
} from "./support";

/** 票 #412：雲端記下待查是右滑確認的還是自己打字的，換手機後商機頁寫得出「已確認」或「你補的」。 */

async function setup() {
  const workspace = uniqueWorkspace();
  const app = makeApp();
  const token = await tokenFor(workspace);
  await uploadSegments(app, token, "rec_answered_with", 5);
  const draft = await createDraft(app, token, "rec_answered_with", BRAND_QINGHE);
  const answer = async (questionKey: string, kind: "CONFIRM" | "TEXT", text: string) => {
    const pending = pendingByKey(draft, questionKey);
    const result = await call<ReceiptJson>(app, "POST", `/v1/pending/${pending.pendingId}/answers`, {
      token,
      json: {
        mutation: {
          workspace_id: workspace,
          client_mutation_id: `cm_answered_${questionKey}_${kind}`,
          entity_id: pending.pendingId,
          base_revision: pending.revision,
        },
        pending_id: pending.pendingId,
        kind: `PENDING_ANSWER_KIND_${kind}`,
        text,
      },
    });
    expect(result.status).toBe(200);
  };
  const read = async (questionKey: string) =>
    pendingByKey((await call<DraftJson>(app, "GET", `/v1/drafts/${draft.draftId}`, { token })).body, questionKey);
  return { app, workspace, token, draft, answer, read };
}

describe("待查是怎麼答的", () => {
  beforeEach(resetGlobalUsage);

  it("右滑確認記成確認，打字記成打字；還沒答的沒有記錄", async () => {
    const { answer, read } = await setup();
    expect((await read("budget_owner")).answeredWith).toBeUndefined();

    await answer("budget_owner", "CONFIRM", "預算由總部決定");
    await answer("quant_target", "TEXT", "省下三成人工核對時間");

    expect((await read("budget_owner")).answeredWith).toBe("PENDING_ANSWER_KIND_CONFIRM");
    expect((await read("quant_target")).answeredWith).toBe("PENDING_ANSWER_KIND_TEXT");
  });

  it("商機快照的 MEDDIC 待查帶同一個記錄", async () => {
    const { app, token, workspace, draft, answer, read } = await setup();
    const deal = await createDeal(app, token, workspace, "cm_answered_deal", "五店擴點");
    const current = (await call<DraftJson>(app, "GET", `/v1/drafts/${draft.draftId}`, { token })).body;
    const moved = await call(app, "POST", `/v1/drafts/${draft.draftId}/assignments`, {
      token,
      json: {
        mutation: { workspace_id: workspace, client_mutation_id: "cm_answered_assign", entity_id: draft.draftId, base_revision: current.revision },
        target: "DRAFT_ASSIGNMENT_TARGET_EXISTING_DEAL",
        deal_id: deal.dealId,
      },
    });
    expect(moved.status).toBe(200);
    await answer("quant_target", "TEXT", "省下三成人工核對時間");

    const snapshot = await call<{ meddic: { pending?: { pendingId: string; answeredWith?: string } }[] }>(app, "GET", `/v1/deals/${deal.dealId}`, { token });

    const pendingId = (await read("quant_target")).pendingId;
    expect(snapshot.body.meddic.find((item) => item.pending?.pendingId === pendingId)?.pending?.answeredWith).toBe(
      "PENDING_ANSWER_KIND_TEXT",
    );
  });
});

describe("待查回答種類升級（v21 → v22）", () => {
  it("升級前答好的沒有記錄，其他欄位不變，重跑結果一樣", async () => {
    const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(uniqueWorkspace()));
    const result = await runInDurableObject(stub, (_instance, state) => {
      const sql = state.storage.sql as unknown as SqlExecutor;
      const tables = sql.exec("SELECT name FROM sqlite_master WHERE type = 'table'").toArray() as { name: string }[];
      for (const table of tables) {
        if (!table.name.startsWith("sqlite_")) sql.exec(`DROP TABLE "${table.name}"`);
      }
      migrate(sql, 21);
      sql.exec(
        `INSERT INTO pending (pending_id, draft_id, reason, nearest_source_ref_json, status, brand_fact_id, revision, question_key)
         VALUES ('pending_old', 'draft_old', '沒提到是誰', NULL, 2, 'bfact_old', 3, 'budget_owner')`,
      );
      const read = () => sql.exec("SELECT pending_id, status, brand_fact_id, revision, question_key, answered_with FROM pending").toArray();
      const atLatest = migrate(sql);
      const upgraded = read();
      sql.exec("DELETE FROM schema_migration WHERE version = 22");
      const rerun = migrate(sql);
      return { atLatest, upgraded, rerun, again: read() };
    });

    expect(result.atLatest).toBe(SCHEMA_VERSION);
    expect(result.rerun).toBe(SCHEMA_VERSION);
    expect(result.upgraded).toEqual([
      { pending_id: "pending_old", status: 2, brand_fact_id: "bfact_old", revision: 3, question_key: "budget_owner", answered_with: 0 },
    ]);
    expect(result.again).toEqual(result.upgraded);
  });
});
