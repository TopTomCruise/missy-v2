import { env, runInDurableObject } from "cloudflare:test";
import { describe, expect, it } from "vitest";

import { createFakeProviders } from "../src/providers/index";
import { FIXED_DRAFT_PLAN, type DraftPlan } from "../src/providers/llm";
import {
  call,
  createDraft,
  letterOfChannel,
  makeApp,
  pendingByKey,
  tokenFor,
  uniqueWorkspace,
  type BrandFactMutationResultJson,
  type DraftJson,
  type ReceiptJson,
} from "./support";

/**
 * 票 #401：待查編號在路徑上，路徑會進紀錄；`key` 是模型自己取的字，不能出現在編號裡。
 * 舊草稿的編號（尾段是 key）照舊使用、不改寫。
 */

const RECORDING = "rec_pending_id_1";
const SUFFIX = "pending_id_1";

/** 模型可能把人名、電話、中文放進 key。 */
const NAMED_KEY = "wang_0912345678_budget";
const CHINESE_KEY = "王經理預算";

function appWithKeys(keys: readonly string[]): ReturnType<typeof makeApp> {
  const plan: DraftPlan = {
    ...FIXED_DRAFT_PLAN,
    pending: keys.map((questionKey) => ({ questionKey, reason: "待確認", confirmable: false })),
  };
  return makeApp({ providers: createFakeProviders({ llm: { plan } }) });
}

async function fresh(): Promise<{ workspace: string; token: string }> {
  const workspace = uniqueWorkspace();
  return { workspace, token: await tokenFor(workspace) };
}

const ids = (draft: DraftJson): string[] => draft.pending.map((item) => item.pendingId);

describe("待查編號不含模型取的字（票 #401）", () => {
  it("key 帶人名、電話或中文：草稿照常建立，編號尾段只有雜湊", async () => {
    const { token } = await fresh();
    const draft = await createDraft(appWithKeys([NAMED_KEY, CHINESE_KEY]), token, RECORDING);

    expect(draft.pending.map((item) => item.questionKey)).toEqual([NAMED_KEY, CHINESE_KEY]);
    for (const pendingId of ids(draft)) {
      expect(pendingId).toMatch(new RegExp(`^pending_${SUFFIX}_[0-9a-f]{16}$`));
    }
    expect(new Set(ids(draft)).size).toBe(2);
  });

  it("同一場錄音、同一個 key 永遠是同一個編號；重送與重讀不多出一筆", async () => {
    const first = await fresh();
    const app = appWithKeys([NAMED_KEY]);
    const draft = await createDraft(app, first.token, RECORDING);

    const resent = await createDraft(app, first.token, RECORDING);
    const reread = await call<DraftJson>(app, "GET", `/v1/drafts/${draft.draftId}`, { token: first.token });
    const elsewhere = await createDraft(app, (await fresh()).token, RECORDING);

    expect(ids(resent)).toEqual(ids(draft));
    expect(ids(reread.body)).toEqual(ids(draft));
    expect(ids(elsewhere)).toEqual(ids(draft));
  });

  it("新舊並存：舊編號照樣能回答、轉成的事實照樣能操作、不被改寫；新草稿用雜湊", async () => {
    const { workspace, token } = await fresh();
    const app = makeApp();
    const created = await createDraft(app, token, RECORDING);
    const oldId = `pending_${SUFFIX}_budget_owner`;
    await rewriteStored(workspace, pendingByKey(created, "budget_owner").pendingId, oldId);

    const draft = await createDraft(app, token, RECORDING);
    const pending = pendingByKey(draft, "budget_owner");
    expect(pending.pendingId).toBe(oldId);

    const answer = await call<ReceiptJson>(app, "POST", `/v1/pending/${oldId}/answers`, {
      token,
      json: {
        mutation: mutation(workspace, "cm_old_answer", oldId, pending.revision),
        pending_id: oldId,
        kind: "PENDING_ANSWER_KIND_TEXT",
        text: "由總部營運長核准",
      },
    });
    expect(answer.body.status).toBe("RECEIPT_STATUS_APPLIED");

    const after = (await call<DraftJson>(app, "GET", `/v1/drafts/${draft.draftId}`, { token })).body;
    const answered = pendingByKey(after, "budget_owner");
    const factId = `bfact_${SUFFIX}_budget_owner`;
    expect(answered).toMatchObject({ pendingId: oldId, brandFactId: factId });
    expect(letterOfChannel(after, "EMAIL").paragraphs.some((item) => item.pendingId === oldId)).toBe(true);

    const action = await call<BrandFactMutationResultJson>(app, "POST", `/v1/facts/${factId}/actions`, {
      token,
      json: {
        mutation: mutation(workspace, "cm_old_fact", factId, "1"),
        kind: "BRAND_FACT_ACTION_KIND_PROMOTE_TO_CONFIRMED",
      },
    });
    expect(action.status).toBe(200);
    expect(action.body.receipt.status).toBe("RECEIPT_STATUS_APPLIED");

    const next = await createDraft(app, token, "rec_pending_id_2");
    expect(pendingByKey(next, "budget_owner").pendingId).toMatch(/^pending_pending_id_2_[0-9a-f]{16}$/);
  });
});

function mutation(workspace: string, clientMutationId: string, entityId: string, baseRevision: string) {
  return { workspace_id: workspace, client_mutation_id: clientMutationId, entity_id: entityId, base_revision: baseRevision };
}

/** 把存好的編號換成舊格式，重現升級前就在雲端的草稿（每張表的每個字串欄位都換）。 */
async function rewriteStored(workspace: string, from: string, to: string): Promise<void> {
  const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(workspace));
  await runInDurableObject(stub, (_instance, state) => {
    const tables = state.storage.sql
      .exec("SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE '\\_%' ESCAPE '\\' AND name NOT LIKE 'sqlite%'")
      .toArray()
      .map((row) => String(row["name"]));
    for (const table of tables) {
      for (const column of state.storage.sql.exec(`PRAGMA table_info(${table})`).toArray()) {
        const name = String(column["name"]);
        if (String(column["type"]) !== "TEXT") continue;
        state.storage.sql.exec(`UPDATE ${table} SET ${name} = replace(${name}, ?, ?) WHERE instr(${name}, ?) > 0`, from, to, from);
      }
    }
  });
}
