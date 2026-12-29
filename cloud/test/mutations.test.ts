import { env, runInDurableObject } from "cloudflare:test";
import { describe, expect, it, vi } from "vitest";
import { SummarizeFailure } from "../../contract/gen/ts/missy/v2/summarization_pb.js";
import { createFakeProviders } from "../src/providers/index";
import { FIXED_DRAFT_PLAN } from "../src/providers/llm";
import { create } from "@bufbuild/protobuf";
import { LetterParagraphSchema } from "../../contract/gen/ts/missy/v2/letter_pb.js";
import { applyBodyEdit } from "../src/workspace-do";
import {
  BRAND_OTHER,
  BRAND_QINGHE,
  call,
  createDeal,
  createDraft,
  letterOfChannel,
  makeApp,
  pendingByKey,
  resetGlobalUsage,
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

  it("同一個 client_mutation_id 換端點重用要回 409，不會拿別人的回執冒充這次的結果", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const app = makeApp();
    const draft = await createDraft(app, token, RECORDING);
    const letter = letterOfChannel(draft, "EMAIL");

    const edited = await call<ReceiptJson>(app, "POST", `/v1/letters/${letter.letterId}/edits`, {
      token,
      json: {
        mutation: mutation(letter.letterId, workspace, "cm_cross_endpoint", letter.revision),
        field: "LETTER_FIELD_SUBJECT",
        text: "新主旨",
      },
    });
    expect(edited.body.status).toBe("RECEIPT_STATUS_APPLIED");

    const deal = await createDeal(app, token, workspace, "cm_cross_endpoint_deal", "五店擴點");
    const crossed = await call<{ error: { code: string } }>(app, "POST", `/v1/drafts/${draft.draftId}/assignments`, {
      token,
      json: {
        mutation: mutation(draft.draftId, workspace, "cm_cross_endpoint", draft.revision),
        target: "DRAFT_ASSIGNMENT_TARGET_EXISTING_DEAL",
        deal_id: deal.dealId,
      },
    });

    // 回 200 加一張信稿回執就等於「假裝歸案成功」；這裡必須是明確的 409。
    expect(crossed.status).toBe(409);
    expect(crossed.body.error.code).toBe("conflict");

    const after = await getDraft(app, token, draft.draftId);
    expect(after.dealId ?? "").toBe("");
    expect(after.revision).toBe(draft.revision);
  });

  it("同一個 client_mutation_id 換一份草稿重用要回 409，第二份草稿不會被靜默跳過", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const app = makeApp();
    const deal = await createDeal(app, token, workspace, "cm_cross_entity_deal", "五店擴點");
    const first = await createDraft(app, token, RECORDING);
    const second = await createDraft(app, token, RECORDING_NEXT);

    const assign = (draft: DraftJson) => ({
      mutation: mutation(draft.draftId, workspace, "cm_cross_entity", draft.revision),
      target: "DRAFT_ASSIGNMENT_TARGET_EXISTING_DEAL",
      deal_id: deal.dealId,
    });
    const applied = await call<{ receipt: ReceiptJson }>(app, "POST", `/v1/drafts/${first.draftId}/assignments`, {
      token,
      json: assign(first),
    });
    expect(applied.body.receipt.status).toBe("RECEIPT_STATUS_APPLIED");

    const wrongEntity = await call<{ error: { code: string } }>(app, "POST", `/v1/drafts/${second.draftId}/assignments`, {
      token,
      json: assign(second),
    });
    expect(wrongEntity.status).toBe(409);
    expect(wrongEntity.body.error.code).toBe("conflict");

    const untouched = await getDraft(app, token, second.draftId);
    expect(untouched.dealId ?? "").toBe("");
    expect(untouched.revision).toBe(second.revision);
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

  it("模型標成不可確認的問句：CONFIRM 被拒、不寫事實，草稿照常保留", async () => {
    const question = "預算是誰核准的？";
    const providers = createFakeProviders({
      llm: {
        plan: {
          ...FIXED_DRAFT_PLAN,
          summary: {
            ...FIXED_DRAFT_PLAN.summary,
            points: FIXED_DRAFT_PLAN.summary.points.map((point) =>
              point.pendingKey === "budget_owner" ? { ...point, text: question } : point,
            ),
          },
          pending: FIXED_DRAFT_PLAN.pending.map((pending) =>
            pending.questionKey === "budget_owner" ? { ...pending, confirmable: false } : pending,
          ),
        },
      },
    });
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const app = makeApp({ providers });
    const draft = await createDraft(app, token, RECORDING);
    const pending = pendingByKey(draft, "budget_owner");
    expect(pending.confirmable ?? false).toBe(false);
    const point = draft.summary.points.find((item) => item.pendingId === pending.pendingId);
    expect(point?.text).toBe(question);

    const refused = await call<{ error: { code: string } }>(app, "POST", `/v1/pending/${pending.pendingId}/answers`, {
      token,
      json: {
        mutation: mutation(pending.pendingId, workspace, "cm_pending_question", pending.revision),
        pending_id: pending.pendingId,
        kind: "PENDING_ANSWER_KIND_CONFIRM",
        text: question,
      },
    });
    expect(refused.status).toBe(400);
    expect(refused.body.error.code).toBe("bad_request");
    const after = await getDraft(app, token, draft.draftId);
    expect(after.brandFacts ?? []).toEqual([]);
    expect(pendingByKey(after, "budget_owner").status).toBe("PENDING_STATUS_OPEN");
    expect(after.summary.points.find((item) => item.pendingId === pending.pendingId)?.text).toBe(question);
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

  it("待辦手勢走版本鎖；回覆改期限由模型讀懂（D5Q）", async () => {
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

    const snoozed = await call<ReceiptJson>(app, "POST", `/v1/todos/${draft.todos[1]?.todoId}/actions`, {
      token,
      json: {
        mutation: mutation(draft.todos[1]?.todoId ?? "", workspace, "cm_todo_snooze", "1"),
        kind: "TODO_ACTION_KIND_SNOOZE",
        snooze_until: "2026-12-15T01:00:00Z",
      },
    });
    expect(snoozed.body.status).toBe("RECEIPT_STATUS_APPLIED");
    // 還沒決定的待辦按稍後：照舊轉 SNOOZED。
    expect((await getDraft(app, token, draft.draftId)).todos[1]?.state).toBe("TODO_STATE_SNOOZED");

    const removed = await call<ReceiptJson>(app, "POST", `/v1/todos/${todo.todoId}/actions`, {
      token,
      json: {
        mutation: mutation(todo.todoId, workspace, "cm_todo_remove", "2"),
        kind: "TODO_ACTION_KIND_REMOVE",
        removal_reason: "SUPPRESSION_REASON_TOO_EARLY",
      },
    });
    expect(removed.body.status).toBe("RECEIPT_STATUS_APPLIED");
    expect((await getDraft(app, token, draft.draftId)).todos[0]?.state).toBe("TODO_STATE_DISMISSED");

    const reply = await call<ReceiptJson>(app, "POST", `/v1/todos/${todo.todoId}/actions`, {
      token,
      json: {
        mutation: mutation(todo.todoId, workspace, "cm_todo_reply", "3"),
        kind: "TODO_ACTION_KIND_REPLY",
        reply_text: "2026-12-14",
        replied_at: "2026-12-11T10:00:00Z",
        timezone: "Asia/Taipei",
      },
    });
    expect(reply.body.status).toBe("RECEIPT_STATUS_APPLIED");

    // 只換期限與來源；待辦文字與 state 不動。
    const replied = (await getDraft(app, token, draft.draftId)).todos[0];
    expect(replied?.text).toBe(todo.text);
    expect(replied?.state).toBe("TODO_STATE_DISMISSED");
    expect(replied?.due).toMatchObject({
      state: "TODO_DUE_STATE_FIXED",
      source: "TODO_DUE_SOURCE_AGENT_FROM_USER_REPLY",
      dueDate: "2026-12-14",
    });
  });

  it("未決待辦的稍後過期後再改期，仍要看得見（不能留下沒有喚回時間的 SNOOZED）", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const app = makeApp();
    const draft = await createDraft(app, token, RECORDING);
    const todo = draft.todos[1];
    if (!todo) throw new Error("草稿沒有第二張待辦");
    const url = `/v1/todos/${todo.todoId}/actions`;

    const snoozed = await call<ReceiptJson>(app, "POST", url, {
      token,
      json: {
        mutation: mutation(todo.todoId, workspace, "cm_undecided_snooze", todo.revision),
        kind: "TODO_ACTION_KIND_SNOOZE",
        snooze_until: "2026-01-01T01:00:00Z",
      },
    });
    expect(snoozed.body.status).toBe("RECEIPT_STATUS_APPLIED");

    const replied = await call<ReceiptJson>(app, "POST", url, {
      token,
      json: {
        mutation: mutation(todo.todoId, workspace, "cm_undecided_reply", snoozed.body.revision),
        kind: "TODO_ACTION_KIND_REPLY",
        reply_text: "2026-12-19",
        replied_at: "2026-12-11T10:00:00Z",
        timezone: "Asia/Taipei",
      },
    });
    expect(replied.body.status).toBe("RECEIPT_STATUS_APPLIED");

    const after = (await getDraft(app, token, draft.draftId)).todos.find((x) => x.todoId === todo.todoId);
    expect(after?.due?.dueDate).toBe("2026-12-19");
    // 保留原本的喚回時間（或回到 SUGGESTED），不能是「SNOOZED 但沒有時間」而永久消失。
    expect([after?.state, after?.snoozedUntil ?? "missing"]).not.toEqual(["TODO_STATE_SNOOZED", "missing"]);
  });

  it("已加入的稍後維持已加入、只記喚回時間；完成是 DONE、不寫 Suppression、重送回同一張回執", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const app = makeApp();
    const draft = await createDraft(app, token, RECORDING);
    const todo = draft.todos[0];
    if (!todo) throw new Error("草稿沒有待辦");
    const url = `/v1/todos/${todo.todoId}/actions`;

    const added = await call<ReceiptJson>(app, "POST", url, {
      token,
      json: { mutation: mutation(todo.todoId, workspace, "cm_added_add", todo.revision), kind: "TODO_ACTION_KIND_ADD" },
    });
    expect(added.body.status).toBe("RECEIPT_STATUS_APPLIED");

    // 已加入的稍後不換狀態，只記真實喚回時間（票 #329）。
    const snoozeBody = {
      mutation: mutation(todo.todoId, workspace, "cm_added_snooze", "2"),
      kind: "TODO_ACTION_KIND_SNOOZE",
      snooze_until: "2099-12-15T01:00:00Z",
    };
    const snoozed = await call<ReceiptJson>(app, "POST", url, { token, json: snoozeBody });
    expect(snoozed.body.status).toBe("RECEIPT_STATUS_APPLIED");
    const afterSnooze = (await getDraft(app, token, draft.draftId)).todos[0];
    expect(afterSnooze?.state).toBe("TODO_STATE_ADDED");
    expect(afterSnooze?.snoozedUntil).toBeDefined();
    // 同一個稍後重送：同一張回執，卡片不變。
    const again = await call<ReceiptJson>(app, "POST", url, { token, json: snoozeBody });
    expect(again.body).toEqual(snoozed.body);
    expect((await getDraft(app, token, draft.draftId)).todos[0]).toEqual(afterSnooze);

    // 過期的稍後仍由手機端可見性規則接手，雲端不把時間吃掉。
    const expired = await call<ReceiptJson>(app, "POST", url, {
      token,
      json: {
        mutation: mutation(todo.todoId, workspace, "cm_added_snooze_expired", "3"),
        kind: "TODO_ACTION_KIND_SNOOZE",
        snooze_until: "2020-01-01T00:00:00Z",
      },
    });
    expect(expired.body.status).toBe("RECEIPT_STATUS_APPLIED");
    const afterExpired = (await getDraft(app, token, draft.draftId)).todos[0];
    expect(afterExpired?.state).toBe("TODO_STATE_ADDED");
    expect(afterExpired?.snoozedUntil).toBeDefined();

    const completeBody = {
      mutation: mutation(todo.todoId, workspace, "cm_added_complete", "4"),
      kind: "TODO_ACTION_KIND_COMPLETE",
    };
    const completed = await call<ReceiptJson>(app, "POST", url, { token, json: completeBody });
    expect(completed.body.status).toBe("RECEIPT_STATUS_APPLIED");
    expect((await getDraft(app, token, draft.draftId)).todos[0]?.state).toBe("TODO_STATE_DONE");

    const replay = await call<ReceiptJson>(app, "POST", url, { token, json: completeBody });
    expect(replay.body).toEqual(completed.body);

    const stale = await call<ReceiptJson>(app, "POST", url, {
      token,
      json: { mutation: mutation(todo.todoId, workspace, "cm_added_complete_stale", "4"), kind: "TODO_ACTION_KIND_COMPLETE" },
    });
    expect(stale.body.status).toBe("RECEIPT_STATUS_CONFLICT");

    const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(workspace));
    const suppressed = await runInDurableObject(stub, (_instance, state) => {
      const row = state.storage.sql
        .exec("SELECT COUNT(*) AS count FROM suppression WHERE question_key = ?", `projection:todo:${todo.todoId}`)
        .one() as { count: number };
      return row.count;
    });
    expect(suppressed).toBe(0);
  });
});

describe("待辦回覆（D5Q）：模型讀懂人話、重放不花額度", () => {
  interface ReplySeen {
    readonly todoText: string;
    readonly currentDue: string;
    readonly repliedAt: Date;
    readonly timezone: string;
    readonly replyText: string;
  }

  async function setup(
    options: {
      readonly due?: { dueDate?: string; dueAt?: string };
      readonly seen?: ReplySeen[];
      readonly gate?: Promise<void>;
      readonly fail?: SummarizeFailure;
    } = {},
  ) {
    const providers = createFakeProviders({
      llm: {
        async todoReply(request) {
          options.seen?.push(request);
          if (options.gate !== undefined) await options.gate;
          if (options.fail !== undefined) return options.fail;
          return options.due ?? { dueDate: "2026-12-14" };
        },
      },
    });
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const app = makeApp({ providers });
    const draft = await createDraft(app, token, RECORDING);
    const todo = draft.todos[0];
    if (!todo) throw new Error("草稿沒有待辦");
    return { app, token, workspace, draft, todo };
  }

  function replyBody(todoId: string, workspace: string, clientMutationId: string, baseRevision: string, extra: Record<string, unknown> = {}) {
    return {
      mutation: mutation(todoId, workspace, clientMutationId, baseRevision),
      kind: "TODO_ACTION_KIND_REPLY",
      reply_text: "這週五前",
      ...extra,
    };
  }

  it("同一 client_mutation_id 重放：回同一張回執、不再呼叫模型", async () => {
    const seen: ReplySeen[] = [];
    const { app, token, workspace, draft, todo } = await setup({ seen });
    const body = replyBody(todo.todoId, workspace, "cm_reply_replay", todo.revision);

    const first = await call<ReceiptJson>(app, "POST", `/v1/todos/${todo.todoId}/actions`, { token, json: body });
    const replay = await call<ReceiptJson>(app, "POST", `/v1/todos/${todo.todoId}/actions`, { token, json: body });

    expect(first.status).toBe(200);
    expect(first.body.status).toBe("RECEIPT_STATUS_APPLIED");
    expect(replay.body).toEqual(first.body);
    expect(seen).toHaveLength(1);
    // 只前進一次版本、只有一個期限。
    const after = (await getDraft(app, token, draft.draftId)).todos[0];
    expect(after?.revision).toBe("2");
    expect(after?.due?.dueDate).toBe("2026-12-14");
  });

  it("已加入的待辦改期限：狀態不動，固定日期也能改", async () => {
    const { app, token, workspace, draft, todo } = await setup({ due: { dueDate: "2026-12-23" } });
    const added = await call<ReceiptJson>(app, "POST", `/v1/todos/${todo.todoId}/actions`, {
      token,
      json: { mutation: mutation(todo.todoId, workspace, "cm_reply_added_add", todo.revision), kind: "TODO_ACTION_KIND_ADD" },
    });
    expect(added.body.status).toBe("RECEIPT_STATUS_APPLIED");

    const snoozed = await call<ReceiptJson>(app, "POST", `/v1/todos/${todo.todoId}/actions`, {
      token,
      json: {
        mutation: mutation(todo.todoId, workspace, "cm_reply_added_snooze", "2"),
        kind: "TODO_ACTION_KIND_SNOOZE",
        snooze_until: "2099-12-15T01:00:00Z",
      },
    });
    expect(snoozed.body.status).toBe("RECEIPT_STATUS_APPLIED");

    const reply = await call<ReceiptJson>(app, "POST", `/v1/todos/${todo.todoId}/actions`, {
      token,
      json: replyBody(todo.todoId, workspace, "cm_reply_added", "3", { reply_text: "改到 12/23" }),
    });
    expect(reply.body.status).toBe("RECEIPT_STATUS_APPLIED");
    const after = (await getDraft(app, token, draft.draftId)).todos[0];
    expect(after?.state).toBe("TODO_STATE_ADDED");
    // 改期限不動 state，也不清掉喚回時間；手機端可見性規則知道它還在等。
    expect(after?.snoozedUntil).toBeDefined();
    expect(after?.due).toMatchObject({
      state: "TODO_DUE_STATE_FIXED",
      source: "TODO_DUE_SOURCE_AGENT_FROM_USER_REPLY",
      dueDate: "2026-12-23",
    });
  });

  it("呼叫模型期間版本被推進：回衝突、不改期限", async () => {
    let release = (): void => undefined;
    const gate = new Promise<void>((resolve) => {
      release = resolve;
    });
    const { app, token, workspace, draft, todo } = await setup({ gate });

    const pending = call<ReceiptJson>(app, "POST", `/v1/todos/${todo.todoId}/actions`, {
      token,
      json: replyBody(todo.todoId, workspace, "cm_reply_race", todo.revision),
    });
    // 模型還在跑：別人先把這張待辦改成「稍後」（版本 +1）。
    const snoozed = await call<ReceiptJson>(app, "POST", `/v1/todos/${todo.todoId}/actions`, {
      token,
      json: {
        mutation: mutation(todo.todoId, workspace, "cm_snooze_race", "1"),
        kind: "TODO_ACTION_KIND_SNOOZE",
        snooze_until: "2026-12-15T01:00:00Z",
      },
    });
    expect(snoozed.body.status).toBe("RECEIPT_STATUS_APPLIED");
    release();

    const reply = await pending;
    expect(reply.body.status).toBe("RECEIPT_STATUS_CONFLICT");
    const after = (await getDraft(app, token, draft.draftId)).todos[0];
    // 期限仍是原本那一份，沒有被這次回覆蓋掉。
    expect(after?.due?.source).toBe("TODO_DUE_SOURCE_AGENT");
    expect(after?.due?.dueDate).toBe(todo.due?.dueDate);
    expect(after?.state).toBe("TODO_STATE_SNOOZED");
  });

  it("看不出期限：400、狀態與版本都不變", async () => {
    const { app, token, workspace, draft, todo } = await setup({ due: {} });
    const reply = await call<{ error: { code: string } }>(app, "POST", `/v1/todos/${todo.todoId}/actions`, {
      token,
      json: replyBody(todo.todoId, workspace, "cm_reply_nodate", todo.revision),
    });

    expect(reply.status).toBe(400);
    expect(reply.body.error.code).toBe("bad_request");
    const after = (await getDraft(app, token, draft.draftId)).todos[0];
    expect(after?.revision).toBe(todo.revision);
    expect(after?.due).toEqual(todo.due);
  });

  it("上游失敗：可重試的錯誤、狀態不變、不存回執", async () => {
    const { app, token, workspace, draft, todo } = await setup({ fail: SummarizeFailure.UPSTREAM_UNAVAILABLE });
    const body = replyBody(todo.todoId, workspace, "cm_reply_upstream", todo.revision);
    const failed = await call<{ error: { code: string } }>(app, "POST", `/v1/todos/${todo.todoId}/actions`, {
      token,
      json: body,
    });

    expect(failed.status).toBe(502);
    expect(failed.body.error.code).toBe("upstream_unavailable");
    const after = (await getDraft(app, token, draft.draftId)).todos[0];
    expect(after?.revision).toBe(todo.revision);
    expect(after?.due).toEqual(todo.due);
  });

  it("以按下的時間與裝置時區算期限；缺欄位時用收到時間與 Asia/Taipei", async () => {
    // 這個測試會建第二份草稿；全域用量跨測試累計，先歸零才不會被前面的測試擠爆配額。
    await resetGlobalUsage();
    const seen: ReplySeen[] = [];
    const { app, token, workspace, todo } = await setup({ seen });
    const repliedAt = "2026-12-11T10:00:00Z";

    await call(app, "POST", `/v1/todos/${todo.todoId}/actions`, {
      token,
      json: replyBody(todo.todoId, workspace, "cm_reply_tz", todo.revision, { replied_at: repliedAt, timezone: "Asia/Tokyo" }),
    });
    expect(seen[0]?.repliedAt.getTime()).toBe(Date.parse(repliedAt));
    expect(seen[0]?.timezone).toBe("Asia/Tokyo");
    expect(seen[0]?.replyText).toBe("這週五前");
    expect(seen[0]?.todoText).toBe(todo.text);

    // 舊版手機沒有這兩個欄位：用伺服器收到的時間與預設時區，不擋。
    const draft2 = await createDraft(app, token, RECORDING_NEXT);
    const todo2 = draft2.todos[0];
    if (!todo2) throw new Error("草稿沒有待辦");
    await call(app, "POST", `/v1/todos/${todo2.todoId}/actions`, {
      token,
      json: replyBody(todo2.todoId, workspace, "cm_reply_default_tz", todo2.revision),
    });
    expect(seen[1]?.timezone).toBe("Asia/Taipei");
    expect(Math.abs(seen[1]!.repliedAt.getTime() - Date.now())).toBeLessThan(60_000);
  });
});

describe("刪卡原因（票 #280）", () => {
  async function todoRow(workspace: string, todoId: string) {
    const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(workspace));
    return runInDurableObject(stub, (_instance, state) => {
      const row = state.storage.sql
        .exec("SELECT state, removal_reason, removed_at, revision FROM todo WHERE todo_id = ?", todoId)
        .one() as { state: number; removal_reason: number | null; removed_at: string | null; revision: number };
      const suppressed = state.storage.sql
        .exec("SELECT COUNT(*) AS count FROM suppression WHERE question_key = ?", `projection:todo:${todoId}`)
        .one() as { count: number };
      return { ...row, suppressed: suppressed.count };
    });
  }

  it("帶原因的 REMOVE 一起存進 todo；同一筆重送只生效一次，日誌不記待辦內容", async () => {
    await resetGlobalUsage();
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const app = makeApp();
    const draft = await createDraft(app, token, RECORDING);
    const todo = draft.todos[0];
    if (!todo) throw new Error("草稿沒有待辦");
    const body = {
      mutation: mutation(todo.todoId, workspace, "cm_todo_reason_once", todo.revision),
      kind: "TODO_ACTION_KIND_REMOVE",
      removal_reason: "SUPPRESSION_REASON_DONT_SUGGEST_THIS_KIND",
    };
    const logs: string[] = [];
    const spy = vi.spyOn(console, "log").mockImplementation((line: unknown) => {
      logs.push(String(line));
    });
    try {
      const first = await call<ReceiptJson>(app, "POST", `/v1/todos/${todo.todoId}/actions`, { token, json: body });
      const replay = await call<ReceiptJson>(app, "POST", `/v1/todos/${todo.todoId}/actions`, { token, json: body });
      expect(first.status).toBe(200);
      expect(first.body.status).toBe("RECEIPT_STATUS_APPLIED");
      expect(first.body.revision).toBe("2");
      expect(replay.body).toEqual(first.body);
      const row = await todoRow(workspace, todo.todoId);
      expect(row).toMatchObject({ state: 5, removal_reason: 3, revision: 2, suppressed: 1 });
      expect(typeof row.removed_at).toBe("string");
      expect(logs.length).toBeGreaterThan(0);
      expect(logs.some((line) => line.includes("todo_action"))).toBe(true);
      expect(logs.join("\n")).not.toContain(todo.text);
    } finally {
      spy.mockRestore();
    }
  });

  it("舊版手機送 REMOVE 不帶原因：照常移除，removal_reason 留空", async () => {
    await resetGlobalUsage();
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const app = makeApp();
    const draft = await createDraft(app, token, RECORDING_NEXT);
    const todo = draft.todos[0];
    if (!todo) throw new Error("草稿沒有待辦");
    const removed = await call<ReceiptJson>(app, "POST", `/v1/todos/${todo.todoId}/actions`, {
      token,
      json: {
        mutation: mutation(todo.todoId, workspace, "cm_todo_old_apk_remove", todo.revision),
        kind: "TODO_ACTION_KIND_REMOVE",
      },
    });
    expect(removed.status).toBe(200);
    expect(removed.body.status).toBe("RECEIPT_STATUS_APPLIED");
    const row = await todoRow(workspace, todo.todoId);
    expect(row).toMatchObject({ state: 5, removal_reason: null, revision: 2, suppressed: 1 });
  });
});

describe("整封信稿的段落", () => {
  const letter = [
    create(LetterParagraphSchema, { text: "林經理您好" }),
    create(LetterParagraphSchema, { text: "預算等總經理確認", pendingId: "pd_budget" }),
    create(LetterParagraphSchema, { text: "王小明\n業務部" }),
  ];
  const asShown = (paragraphs: readonly { text: string }[]) => paragraphs.map((item) => item.text).join("\n\n");

  it("照畫面上的內容原樣存回，存幾次段落都不變", () => {
    const once = applyBodyEdit(letter, asShown(letter), 0);
    expect(once).toEqual(letter);
    expect(applyBodyEdit(once, asShown(once), 0)).toEqual(letter);
  });

  it("改了有待查的那一段，待查引用還在；刪掉一段不會張冠李戴", () => {
    const edited = applyBodyEdit(letter, asShown(letter).replace("預算等總經理確認", "預算一月初定案"), 0);
    expect(edited[1]).toMatchObject({ text: "預算一月初定案", pendingId: "pd_budget" });
    const removed = applyBodyEdit(letter, asShown(letter.slice(1)), 0);
    expect(removed.map((item) => item.pendingId)).toEqual(["pd_budget", ""]);
  });
});


describe("待辦改期限（票 #521）：對話已讀懂的期限直接寫，與手動改期限同一條路徑", () => {
  async function setupDirect() {
    let modelCalls = 0;
    const providers = createFakeProviders({
      llm: {
        todoReply: () => {
          modelCalls += 1;
          return { dueDate: "2026-12-14" };
        },
      },
    });
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const app = makeApp({ providers });
    const draft = await createDraft(app, token, RECORDING);
    const todo = draft.todos[0];
    if (!todo) throw new Error("草稿沒有待辦");
    return { app, token, workspace, draft, todo, calls: () => modelCalls };
  }

  const dueBody = (
    todoId: string,
    workspace: string,
    clientMutationId: string,
    baseRevision: string,
    extra: Record<string, unknown> = {},
  ) => ({
    mutation: mutation(todoId, workspace, clientMutationId, baseRevision),
    kind: "TODO_ACTION_KIND_REPLY",
    ...extra,
  });

  it("帶 due_date 就直接改，不叫期限解析模型；只換期限與來源、文字與狀態不動，日誌不記內容", async () => {
    const { app, token, workspace, draft, todo, calls } = await setupDirect();
    const logs: string[] = [];
    const spy = vi.spyOn(console, "log").mockImplementation((line: unknown) => logs.push(String(line)));
    let result: Awaited<ReturnType<typeof call<ReceiptJson>>>;
    try {
      result = await call<ReceiptJson>(app, "POST", `/v1/todos/${todo.todoId}/actions`, {
        token,
        json: dueBody(todo.todoId, workspace, "cm_direct_due", todo.revision, { due_date: "2026-12-23" }),
      });
    } finally {
      spy.mockRestore();
    }

    expect(result.status).toBe(200);
    expect(result.body.status).toBe("RECEIPT_STATUS_APPLIED");
    expect(calls()).toBe(0);
    expect(logs.join("\n")).not.toContain(todo.text);
    const after = (await getDraft(app, token, draft.draftId)).todos.find((item) => item.todoId === todo.todoId);
    expect(after?.text).toBe(todo.text);
    expect(after?.state).toBe(todo.state);
    expect(after?.revision).toBe("2");
    expect(after?.due).toMatchObject({
      state: "TODO_DUE_STATE_FIXED",
      source: "TODO_DUE_SOURCE_AGENT_FROM_USER_REPLY",
      dueDate: "2026-12-23",
    });
  });

  it("同一個 client_mutation_id 重放拿回同一張回執，只生效一次", async () => {
    const { app, token, workspace, draft, todo, calls } = await setupDirect();
    const body = dueBody(todo.todoId, workspace, "cm_direct_replay", todo.revision, { due_date: "2026-12-23" });

    const first = await call<ReceiptJson>(app, "POST", `/v1/todos/${todo.todoId}/actions`, { token, json: body });
    const replay = await call<ReceiptJson>(app, "POST", `/v1/todos/${todo.todoId}/actions`, { token, json: body });

    expect(first.body.status).toBe("RECEIPT_STATUS_APPLIED");
    expect(replay.body).toEqual(first.body);
    expect(calls()).toBe(0);
    const after = (await getDraft(app, token, draft.draftId)).todos.find((item) => item.todoId === todo.todoId);
    expect(after?.revision).toBe("2");
    expect(after?.due?.dueDate).toBe("2026-12-23");
  });

  it("別台先改過（版號對不上）：回衝突，不蓋掉新期限", async () => {
    const { app, token, workspace, draft, todo } = await setupDirect();
    const first = await call<ReceiptJson>(app, "POST", `/v1/todos/${todo.todoId}/actions`, {
      token,
      json: dueBody(todo.todoId, workspace, "cm_direct_first", todo.revision, { due_date: "2026-12-23" }),
    });
    expect(first.body.status).toBe("RECEIPT_STATUS_APPLIED");

    const stale = await call<ReceiptJson>(app, "POST", `/v1/todos/${todo.todoId}/actions`, {
      token,
      json: dueBody(todo.todoId, workspace, "cm_direct_stale", todo.revision, { due_date: "2026-12-30" }),
    });

    expect(stale.body.status).toBe("RECEIPT_STATUS_CONFLICT");
    const after = (await getDraft(app, token, draft.draftId)).todos.find((item) => item.todoId === todo.todoId);
    expect(after?.due?.dueDate).toBe("2026-12-23");
    expect(after?.revision).toBe("2");
  });

  it("已完成的那件：版號剛好一樣也不改期限，回衝突", async () => {
    const { app, token, workspace, draft, todo } = await setupDirect();
    const completed = await call<ReceiptJson>(app, "POST", `/v1/todos/${todo.todoId}/actions`, {
      token,
      json: { mutation: mutation(todo.todoId, workspace, "cm_direct_done", todo.revision), kind: "TODO_ACTION_KIND_COMPLETE" },
    });
    expect(completed.body.status).toBe("RECEIPT_STATUS_APPLIED");

    const result = await call<ReceiptJson>(app, "POST", `/v1/todos/${todo.todoId}/actions`, {
      token,
      json: dueBody(todo.todoId, workspace, "cm_direct_after_done", "2", { due_date: "2026-12-30" }),
    });

    expect(result.body.status).toBe("RECEIPT_STATUS_CONFLICT");
    const after = (await getDraft(app, token, draft.draftId)).todos.find((item) => item.todoId === todo.todoId);
    expect(after?.state).toBe("TODO_STATE_DONE");
    expect(after?.due).toEqual(todo.due);
  });

  it("clear_due 復原到原本沒有期限；due_at 寫入明確時刻", async () => {
    const { app, token, workspace, draft, todo } = await setupDirect();
    const dated = await call<ReceiptJson>(app, "POST", `/v1/todos/${todo.todoId}/actions`, {
      token,
      json: dueBody(todo.todoId, workspace, "cm_direct_set", todo.revision, { due_date: "2026-12-23" }),
    });
    expect(dated.body.status).toBe("RECEIPT_STATUS_APPLIED");

    const cleared = await call<ReceiptJson>(app, "POST", `/v1/todos/${todo.todoId}/actions`, {
      token,
      json: dueBody(todo.todoId, workspace, "cm_direct_clear", "2", { clear_due: true }),
    });
    expect(cleared.body.status).toBe("RECEIPT_STATUS_APPLIED");
    const afterClear = (await getDraft(app, token, draft.draftId)).todos.find((item) => item.todoId === todo.todoId);
    expect(afterClear?.due).toMatchObject({ state: "TODO_DUE_STATE_PENDING", source: "TODO_DUE_SOURCE_AGENT_FROM_USER_REPLY" });
    expect(afterClear?.due?.dueDate).toBeUndefined();
    expect(afterClear?.due?.dueAt).toBeUndefined();

    const timed = await call<ReceiptJson>(app, "POST", `/v1/todos/${todo.todoId}/actions`, {
      token,
      json: dueBody(todo.todoId, workspace, "cm_direct_time", "3", { due_at: "2026-12-25T07:00:00Z" }),
    });
    expect(timed.body.status).toBe("RECEIPT_STATUS_APPLIED");
    const afterTime = (await getDraft(app, token, draft.draftId)).todos.find((item) => item.todoId === todo.todoId);
    expect(afterTime?.due?.state).toBe("TODO_DUE_STATE_FIXED");
    expect(Date.parse(afterTime?.due?.dueAt ?? "")).toBe(Date.parse("2026-12-25T07:00:00Z"));
    expect(afterTime?.due?.dueDate).toBeUndefined();
  });

  it.each([
    ["日期格式不對", { due_date: "2026-13-40" }],
    ["同時給日期和時刻", { due_date: "2026-12-23", due_at: "2026-12-25T07:00:00Z" }],
    ["清除又給日期", { clear_due: true, due_date: "2026-12-23" }],
  ])("%s：400，期限與版號都不變", async (_case, extra) => {
    const { app, token, workspace, draft, todo } = await setupDirect();
    const result = await call<{ error?: { code?: string } }>(app, "POST", `/v1/todos/${todo.todoId}/actions`, {
      token,
      json: dueBody(todo.todoId, workspace, "cm_direct_bad", todo.revision, extra),
    });
    expect(result.status).toBe(400);
    expect(result.body.error?.code).toBe("bad_request");
    const after = (await getDraft(app, token, draft.draftId)).todos.find((item) => item.todoId === todo.todoId);
    expect(after?.revision).toBe(todo.revision);
    expect(after?.due).toEqual(todo.due);
  });
});
