import { beforeEach, describe, expect, it } from "vitest";

import {
  BRAND_QINGHE,
  call,
  createDeal,
  createDraft,
  makeApp,
  resetGlobalUsage,
  tokenFor,
  uniqueWorkspace,
  uploadSegments,
  type DealSnapshotJson,
  type DraftJson,
  type ReceiptJson,
} from "./support";

/** 票 #411：商機頁把同一個商機每一場的 MEDDIC 合起來看，資料跟著商機一起讀。 */

async function setup() {
  const workspace = uniqueWorkspace();
  const app = makeApp();
  const token = await tokenFor(workspace);
  await uploadSegments(app, token, "rec_meddic_1", 5);
  const dealA = await createDeal(app, token, workspace, "cm_meddic_a", "五店擴點");
  const dealB = await createDeal(app, token, workspace, "cm_meddic_b", "官網改版");
  const draft = await createDraft(app, token, "rec_meddic_1", BRAND_QINGHE);
  const assign = async (dealId: string, clientMutationId: string) => {
    const current = (await call<DraftJson>(app, "GET", `/v1/drafts/${draft.draftId}`, { token })).body;
    const moved = await call(app, "POST", `/v1/drafts/${draft.draftId}/assignments`, {
      token,
      json: {
        mutation: {
          workspace_id: workspace,
          client_mutation_id: clientMutationId,
          entity_id: draft.draftId,
          base_revision: current.revision,
        },
        target: "DRAFT_ASSIGNMENT_TARGET_EXISTING_DEAL",
        deal_id: dealId,
      },
    });
    expect(moved.status).toBe(200);
  };
  const snapshot = async (dealId: string) => (await call<DealSnapshotJson>(app, "GET", `/v1/deals/${dealId}`, { token })).body;
  await assign(dealA.dealId, "cm_meddic_assign_a");
  return { app, workspace, token, dealA, dealB, draft, assign, snapshot };
}

const byFacet = (snapshot: DealSnapshotJson) =>
  Object.fromEntries((snapshot.meddic ?? []).map((item) => [item.evidence.facetKey, item]));

describe("商機的 MEDDIC 依據", () => {
  beforeEach(resetGlobalUsage);

  it("帶這一案各場的依據：原話、會議時間、錄音編號、待查現在的狀態", async () => {
    const { dealA, draft, snapshot } = await setup();

    const cells = byFacet(await snapshot(dealA.dealId));

    expect(Object.keys(cells).sort()).toEqual(["E", "M"]);
    expect(cells["E"]?.evidence).toMatchObject({ draftId: draft.draftId, status: "FACET_EVIDENCE_STATUS_EVIDENCE" });
    expect(cells["E"]?.evidence.sourceRefs?.[0]?.excerpt).toBe("總部這邊就能簽");
    expect(cells["E"]?.recordingId).toBe("rec_meddic_1");
    expect(cells["E"]?.occurredAt).toBe("2026-12-11T06:00:00Z");
    expect(cells["M"]?.pending?.status).toBe("PENDING_STATUS_OPEN");
  });

  it("補答之後帶待查已回答，和你打的那句話", async () => {
    const { app, token, workspace, dealA, snapshot } = await setup();
    const pending = byFacet(await snapshot(dealA.dealId))["M"]!.pending!;

    const answered = await call<ReceiptJson>(app, "POST", `/v1/pending/${pending.pendingId}/answers`, {
      token,
      json: {
        mutation: {
          workspace_id: workspace,
          client_mutation_id: "cm_meddic_answer",
          entity_id: pending.pendingId,
          base_revision: pending.revision,
        },
        pending_id: pending.pendingId,
        kind: "PENDING_ANSWER_KIND_TEXT",
        text: "今年要省下三成人工核對時間",
      },
    });
    expect(answered.status).toBe(200);

    const cell = byFacet(await snapshot(dealA.dealId))["M"];
    expect(cell?.pending?.status).toBe("PENDING_STATUS_ANSWERED");
    expect(cell?.answer).toBe("今年要省下三成人工核對時間");
  });

  it("這一場改歸別的商機，依據跟著搬過去", async () => {
    const { dealA, dealB, assign, snapshot } = await setup();

    await assign(dealB.dealId, "cm_meddic_assign_b");

    expect((await snapshot(dealA.dealId)).meddic ?? []).toEqual([]);
    expect(Object.keys(byFacet(await snapshot(dealB.dealId))).sort()).toEqual(["E", "M"]);
  });

  it("別的帳號讀不到：404", async () => {
    const { app, dealA } = await setup();
    const other = await tokenFor(uniqueWorkspace());

    const result = await call(app, "GET", `/v1/deals/${dealA.dealId}`, { token: other });

    expect(result.status).toBe(404);
  });
});
