import { describe, expect, it } from "vitest";
import { createFakeProviders } from "../src/providers/index";
import {
  BRAND_OTHER,
  BRAND_QINGHE,
  call,
  createDraft,
  letterOfChannel,
  makeApp,
  pendingByKey,
  tokenFor,
  uniqueWorkspace,
  type DraftJson,
  type ReceiptJson,
} from "./support";

const RECORDING = "rec_qinghe_20261211";
const RECORDING_NEXT = "rec_qinghe_20261218";
const RECORDING_OTHER_BRAND = "rec_other_20261218";

function mutation(entityId: string, workspace: string, clientMutationId: string, baseRevision: string) {
  return {
    workspace_id: workspace,
    client_mutation_id: clientMutationId,
    entity_id: entityId,
    base_revision: baseRevision,
  };
}

async function getDraft(app: ReturnType<typeof makeApp>, token: string, draftId: string): Promise<DraftJson> {
  const result = await call<DraftJson>(app, "GET", `/v1/drafts/${draftId}`, { token });
  expect(result.status).toBe(200);
  return result.body;
}

describe("變更：版本鎖與冪等", () => {
  it("同一 client_mutation_id 重放回同一張回執，版本只前進一次", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const app = makeApp();
    const draft = await createDraft(app, token, RECORDING);
    const letter = letterOfChannel(draft, "EMAIL");
    const body = {
      mutation: mutation(letter.letterId, workspace, "cm_subject_1", letter.revision),
      field: "LETTER_FIELD_SUBJECT",
      text: "今日門市導入訪談重點（我改的）",
    };

    const first = await call<ReceiptJson>(app, "POST", `/v1/letters/${letter.letterId}/edits`, { token, json: body });
    const replay = await call<ReceiptJson>(app, "POST", `/v1/letters/${letter.letterId}/edits`, { token, json: body });

    expect(first.status).toBe(200);
    expect(first.body.status).toBe("RECEIPT_STATUS_APPLIED");
    expect(first.body.revision).toBe("2");
    expect(replay.body).toEqual(first.body);
    const after = await getDraft(app, token, draft.draftId);
    expect(letterOfChannel(after, "EMAIL").revision).toBe("2");
    expect(letterOfChannel(after, "EMAIL").subject).toBe("今日門市導入訪談重點（我改的）");
  });

  it("拿舊版本改字會被擋成 CONFLICT，不會覆蓋較新的內容", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const app = makeApp();
    const draft = await createDraft(app, token, RECORDING);
    const letter = letterOfChannel(draft, "EMAIL");

    const applied = await call<ReceiptJson>(app, "POST", `/v1/letters/${letter.letterId}/edits`, {
      token,
      json: {
        mutation: mutation(letter.letterId, workspace, "cm_subject_1", letter.revision),
        field: "LETTER_FIELD_SUBJECT",
        text: "人寫的主旨",
      },
    });
    const stale = await call<ReceiptJson>(app, "POST", `/v1/letters/${letter.letterId}/edits`, {
      token,
      json: {
        mutation: mutation(letter.letterId, workspace, "cm_subject_stale", letter.revision),
        field: "LETTER_FIELD_SUBJECT",
        text: "離線時打的主旨",
      },
    });

    expect(applied.body.status).toBe("RECEIPT_STATUS_APPLIED");
    expect(stale.body.status).toBe("RECEIPT_STATUS_CONFLICT");
    expect(stale.body.conflicts[0]).toMatchObject({ field: "subject", baseRevision: "1", serverRevision: "2" });
    const after = await getDraft(app, token, draft.draftId);
    expect(letterOfChannel(after, "EMAIL").subject).toBe("人寫的主旨");
  });

  it("人碰過的欄位歸人，AI 新版只停在建議", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const app = makeApp();
    const draft = await createDraft(app, token, RECORDING);
    const letter = letterOfChannel(draft, "EMAIL");
    await call(app, "POST", `/v1/letters/${letter.letterId}/edits`, {
      token,
      json: {
        mutation: mutation(letter.letterId, workspace, "cm_subject_1", letter.revision),
        field: "LETTER_FIELD_SUBJECT",
        text: "人改的主旨",
      },
    });

    const suggestion = await call<{
      suggestionId: string;
      state: string;
      field: string;
      baseRevision: string;
      proposedText: string;
    }>(app, "POST", `/v1/letters/${letter.letterId}/rewrite`, { token, json: { field: "subject", ask: "shorter" } });

    expect(suggestion.status).toBe(201);
    expect(suggestion.body.state).toBe("SUGGESTION_STATE_PENDING");
    expect(suggestion.body.field).toBe("LETTER_FIELD_SUBJECT");
    expect(suggestion.body.baseRevision).toBe("2");
    expect(suggestion.body.proposedText).not.toBe("人改的主旨");
    const after = await getDraft(app, token, draft.draftId);
    const edited = letterOfChannel(after, "EMAIL");
    expect(edited.subject).toBe("人改的主旨");
    expect(edited.revision).toBe("2");
    expect(edited.ownership).toEqual([{ field: "LETTER_FIELD_SUBJECT", owner: "FIELD_OWNER_HUMAN", revision: "2" }]);
  });

  it("採用建議才寫入信稿；保留原文不留下 AI 的版本", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const app = makeApp();
    const draft = await createDraft(app, token, RECORDING);
    const letter = letterOfChannel(draft, "EMAIL");
    const suggestion = await call<{ suggestionId: string; baseRevision: string; proposedText: string }>(
      app,
      "POST",
      `/v1/letters/${letter.letterId}/rewrite`,
      { token, json: { field: "subject", ask: "more_formal" } },
    );

    const accepted = await call<ReceiptJson>(app, "POST", `/v1/suggestions/${suggestion.body.suggestionId}/decisions`, {
      token,
      json: {
        mutation: mutation(suggestion.body.suggestionId, workspace, "cm_accept_1", suggestion.body.baseRevision),
        suggestion_id: suggestion.body.suggestionId,
        kind: "SUGGESTION_DECISION_KIND_ACCEPT",
      },
    });
    expect(accepted.body.status).toBe("RECEIPT_STATUS_APPLIED");
    const applied = await getDraft(app, token, draft.draftId);
    expect(letterOfChannel(applied, "EMAIL").subject).toBe(suggestion.body.proposedText);
    expect((letterOfChannel(applied, "EMAIL").ownership ?? [])[0]?.owner).toBe("FIELD_OWNER_HUMAN");

    const second = await call<{ suggestionId: string; baseRevision: string; proposedText: string }>(
      app,
      "POST",
      `/v1/letters/${letter.letterId}/rewrite`,
      { token, json: { field: "subject", ask: "shorter" } },
    );
    const kept = await call<ReceiptJson>(app, "POST", `/v1/suggestions/${second.body.suggestionId}/decisions`, {
      token,
      json: {
        mutation: mutation(second.body.suggestionId, workspace, "cm_keep_1", second.body.baseRevision),
        suggestion_id: second.body.suggestionId,
        kind: "SUGGESTION_DECISION_KIND_KEEP_ORIGINAL",
      },
    });
    expect(kept.body.status).toBe("RECEIPT_STATUS_APPLIED");
    // 保留原文不動信稿：回執的 revision 仍是目前信稿版本。
    expect(kept.body.revision).toBe("2");
    const keptLetter = letterOfChannel(await getDraft(app, token, draft.draftId), "EMAIL");
    expect(keptLetter.subject).toBe(suggestion.body.proposedText);
    expect(keptLetter.revision).toBe("2");
  });

  it("人移除附件留 tombstone；AI 建議裡有也不會回到信稿", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const app = makeApp();
    const draft = await createDraft(app, token, RECORDING);
    const letter = letterOfChannel(draft, "EMAIL");
    const removed = letter.attachments[0];
    expect(removed?.state).toBe("ATTACHMENT_STATE_PRESENT");

    const removal = await call<ReceiptJson>(app, "POST", `/v1/letters/${letter.letterId}/attachments`, {
      token,
      json: {
        mutation: mutation(letter.letterId, workspace, "cm_attach_remove", letter.revision),
        attachment_id: removed?.attachmentId,
        action: "ATTACHMENT_EDIT_ACTION_REMOVE",
      },
    });
    expect(removal.body.status).toBe("RECEIPT_STATUS_APPLIED");
    const withTombstone = letterOfChannel(await getDraft(app, token, draft.draftId), "EMAIL");
    expect(withTombstone.attachments[0]?.state).toBe("ATTACHMENT_STATE_REMOVED_BY_HUMAN");

    const withProposals = makeApp({
      providers: createFakeProviders({
        llm: {
          rewrite: () => ({
            proposedText: "",
            proposedAttachments: [
              { attachmentId: removed?.attachmentId ?? "att_missing", fileName: "POS欄位對照表.xlsx", sizeBytes: 49152 },
              { attachmentId: "att_case_study", fileName: "晴禾案例分享.pdf", sizeBytes: 102400 },
            ],
          }),
        },
      }),
    });
    const suggestion = await call<{
      suggestionId: string;
      proposedAttachments: { attachmentId: string }[];
      baseRevision: string;
    }>(withProposals, "POST", `/v1/letters/${letter.letterId}/rewrite`, { token, json: { field: "attachments" } });

    expect(suggestion.status).toBe(201);
    expect(suggestion.body.proposedAttachments.map((item) => item.attachmentId).sort()).toEqual([
      "att_case_study",
      removed?.attachmentId,
    ]);
    const afterProposal = letterOfChannel(await getDraft(withProposals, token, draft.draftId), "EMAIL");
    expect(afterProposal.attachments.some((item) => item.attachmentId === "att_case_study")).toBe(false);
    expect(afterProposal.attachments.find((item) => item.attachmentId === removed?.attachmentId)?.state).toBe(
      "ATTACHMENT_STATE_REMOVED_BY_HUMAN",
    );
    // 附件建議沒有變更信稿版本，AI 不能偷偷寫入。
    expect(afterProposal.revision).toBe("2");
  });

  it("待查補一次，摘要／MEDDIC／信稿都指向同一筆品牌事實", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const app = makeApp();
    const draft = await createDraft(app, token, RECORDING);
    const pending = pendingByKey(draft, "budget_owner");

    const answer = await call<ReceiptJson>(app, "POST", `/v1/pending/${pending.pendingId}/answers`, {
      token,
      json: {
        mutation: mutation(pending.pendingId, workspace, "cm_pending_1", pending.revision),
        pending_id: pending.pendingId,
        kind: "PENDING_ANSWER_KIND_TEXT",
        text: "林經理說由總部營運長核准",
      },
    });
    expect(answer.body.status).toBe("RECEIPT_STATUS_APPLIED");
    expect(answer.body.revision).toBe("2");

    const after = await getDraft(app, token, draft.draftId);
    const answered = pendingByKey(after, "budget_owner");
    expect(answered.status).toBe("PENDING_STATUS_ANSWERED");
    expect(answered.brandFactId.length).toBeGreaterThan(0);
    expect(after.brandFacts).toHaveLength(1);
    expect(after.brandFacts[0]?.text).toBe("林經理說由總部營運長核准");
    expect(after.brandFacts[0]?.pendingId).toBe(pending.pendingId);
    expect(after.summary.points.some((point) => point.pendingId === pending.pendingId)).toBe(true);
    expect(after.evidence.some((item) => item.pendingId === pending.pendingId)).toBe(true);
    expect(letterOfChannel(after, "EMAIL").paragraphs.some((item) => item.pendingId === pending.pendingId)).toBe(true);
  });

  it("「這場沒談到」不建事實也不抑制；「不用再問」只抑制同品牌同題", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const app = makeApp();
    const draft = await createDraft(app, token, RECORDING);
    const pending = pendingByKey(draft, "quant_target");
    const notDiscussed = await call<ReceiptJson>(app, "POST", `/v1/pending/${pending.pendingId}/answers`, {
      token,
      json: {
        mutation: mutation(pending.pendingId, workspace, "cm_pending_nd", pending.revision),
        pending_id: pending.pendingId,
        kind: "PENDING_ANSWER_KIND_NOT_DISCUSSED",
      },
    });
    expect(notDiscussed.body.status).toBe("RECEIPT_STATUS_APPLIED");
    const afterNotDiscussed = await getDraft(app, token, draft.draftId);
    expect(pendingByKey(afterNotDiscussed, "quant_target").status).toBe("PENDING_STATUS_NOT_DISCUSSED");
    expect(afterNotDiscussed.brandFacts ?? []).toEqual([]);

    const budget = pendingByKey(draft, "budget_owner");
    const never = await call<ReceiptJson>(app, "POST", `/v1/pending/${budget.pendingId}/answers`, {
      token,
      json: {
        mutation: mutation(budget.pendingId, workspace, "cm_pending_never", budget.revision),
        pending_id: budget.pendingId,
        kind: "PENDING_ANSWER_KIND_NEVER_ASK_AGAIN",
      },
    });
    expect(never.body.status).toBe("RECEIPT_STATUS_APPLIED");
    const afterNever = await getDraft(app, token, draft.draftId);
    expect(pendingByKey(afterNever, "budget_owner").status).toBe("PENDING_STATUS_NEVER_ASK_AGAIN");
    expect(afterNever.brandFacts ?? []).toEqual([]);

    const sameBrand = await createDraft(app, token, RECORDING_NEXT, BRAND_QINGHE);
    expect(sameBrand.pending.map((item) => item.questionKey)).not.toContain("budget_owner");
    expect(sameBrand.pending.map((item) => item.questionKey)).toContain("quant_target");

    const otherBrand = await createDraft(app, token, RECORDING_OTHER_BRAND, BRAND_OTHER);
    expect(otherBrand.pending.map((item) => item.questionKey)).toContain("budget_owner");
  });

  it("待辦手勢走版本鎖；快速回覆解析屬 T2，明確拒絕", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const app = makeApp();
    const draft = await createDraft(app, token, RECORDING);
    const todo = draft.todos[0];
    if (!todo) throw new Error("草稿沒有待辦");

    const added = await call<ReceiptJson>(app, "POST", `/v1/todos/${todo.todoId}/actions`, {
      token,
      json: {
        mutation: mutation(todo.todoId, workspace, "cm_todo_add", todo.revision),
        kind: "TODO_ACTION_KIND_ADD",
      },
    });
    expect(added.body.status).toBe("RECEIPT_STATUS_APPLIED");
    expect((await getDraft(app, token, draft.draftId)).todos[0]?.state).toBe("TODO_STATE_ADDED");

    const snoozed = await call<ReceiptJson>(app, "POST", `/v1/todos/${todo.todoId}/actions`, {
      token,
      json: {
        mutation: mutation(todo.todoId, workspace, "cm_todo_snooze", "2"),
        kind: "TODO_ACTION_KIND_SNOOZE",
        snooze_until: "2026-12-15T01:00:00Z",
      },
    });
    expect(snoozed.body.status).toBe("RECEIPT_STATUS_APPLIED");
    expect((await getDraft(app, token, draft.draftId)).todos[0]?.state).toBe("TODO_STATE_SNOOZED");

    const removed = await call<ReceiptJson>(app, "POST", `/v1/todos/${todo.todoId}/actions`, {
      token,
      json: {
        mutation: mutation(todo.todoId, workspace, "cm_todo_remove", "3"),
        kind: "TODO_ACTION_KIND_REMOVE",
        removal_reason: "SUPPRESSION_REASON_TOO_EARLY",
      },
    });
    expect(removed.body.status).toBe("RECEIPT_STATUS_APPLIED");
    expect((await getDraft(app, token, draft.draftId)).todos[0]?.state).toBe("TODO_STATE_DISMISSED");

    const reply = await call<{ error: { code: string } }>(app, "POST", `/v1/todos/${todo.todoId}/actions`, {
      token,
      json: {
        mutation: mutation(todo.todoId, workspace, "cm_todo_reply", "4"),
        kind: "TODO_ACTION_KIND_REPLY",
        reply_text: "下週一前",
      },
    });
    expect(reply.status).toBe(422);
    expect(reply.body.error.code).toBe("unsupported_action");
  });
});
