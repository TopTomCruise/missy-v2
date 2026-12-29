import { equals, fromJson, toJson, type JsonValue } from "@bufbuild/protobuf";
import { describe, expect, it } from "vitest";

import {
  AttachmentState,
} from "../../contract/gen/ts/missy/v2/letter_pb.js";
import { ConsentRecordSchema } from "../../contract/gen/ts/missy/v2/consent_pb.js";
import { PendingStatus } from "../../contract/gen/ts/missy/v2/pending_pb.js";
import { ReceiptSchema, ReceiptStatus, UndoWindowSchema } from "../../contract/gen/ts/missy/v2/mutation_pb.js";
import { SuggestionState } from "../../contract/gen/ts/missy/v2/suggestion_pb.js";
import { TodoActionKind, TodoAutoState, TodoCardSchema, TodoDueState, TodoState } from "../../contract/gen/ts/missy/v2/todo_pb.js";
import { DraftAutoAssignmentState, DraftSchema } from "../../contract/gen/ts/missy/v2/draft_pb.js";
import { DraftAutoActionKind } from "../../contract/gen/ts/missy/v2/auto_action_pb.js";
import { DraftAutoState } from "../../contract/gen/ts/missy/v2/auto_state_pb.js";
import { DealSnapshotSchema, DraftAssignmentStatus } from "../../contract/gen/ts/missy/v2/deal_pb.js";
import { AssignDraftTodoDealResultSchema, AssignDraftTodoDealSchema, DraftAutoUndoScope, UndoDraftAutoActionsResultSchema, UndoDraftAutoActionsSchema } from "../../contract/gen/ts/missy/v2/draft_auto_pb.js";
import {
  DealUpdateApplyResultSchema,
  DealUpdateItemSchema,
  DealUpdateSuggestionSchema,
} from "../../contract/gen/ts/missy/v2/deal_update_pb.js";

import { MutationInProgressResponseSchema, RewriteLetterRequestSchema } from "../../contract/gen/ts/missy/v2/http_pb.js";
import { ApiError, errorBody } from "../src/errors";
import { FIXED_DRAFT_PLAN } from "../src/providers/llm";
import { createFakeProviders } from "../src/providers/index";
import {
  BRAND_OTHER,
  BRAND_QINGHE,
  call,
  createDeal,
  createDraft,
  letterOfChannel,
  makeApp,
  pendingByKey,
  seedFixtureBrand,
  tokenFor,
  uniqueWorkspace,
  type BrandAssignmentResultJson,
  type BrandListJson,
  type BrandMutationResultJson,
  type DealSnapshotJson,
  type DraftJson,
  type ReceiptJson,
} from "./support";

/**
 * 契約向量在雲端實作上重放：同一份 `contract/vectors/*.json` 也由 Android 端斷言。
 * 這裡刻意把向量當「情境腳本」：能用原文 payload 的地方就直接送進 API，
 * 只有 `base_revision` 這種依賴當時伺服器狀態的欄位，先推進到同一個版本再重放。
 */
const modules = import.meta.glob("../../contract/vectors/*.json", { eager: true, import: "default" }) as Record<
  string,
  Record<string, unknown>
>;

function vector(fileName: string): Record<string, unknown> {
  const key = Object.keys(modules).find((path) => path.endsWith(`/${fileName}`));
  if (!key) throw new Error(`找不到向量檔 ${fileName}`);
  const loaded = modules[key];
  if (!loaded) throw new Error(`向量檔 ${fileName} 讀不到`);
  return loaded;
}

function editBody(workspace: string, letterId: string, clientMutationId: string, baseRevision: string, text: string) {
  return {
    mutation: { workspace_id: workspace, client_mutation_id: clientMutationId, entity_id: letterId, base_revision: baseRevision },
    field: "LETTER_FIELD_SUBJECT",
    text,
  };
}

/** 只改寫 workspace_id，其餘欄位保持向量原文（租戶由 token 決定，不信任客戶端字串）。 */
function withLocalEntity<T>(payload: T, workspace: string, entityId: string): T {
  const clone = structuredClone(payload) as unknown as Record<string, unknown>;
  const mutation = clone["mutation"];
  if (typeof mutation === "object" && mutation !== null) {
    const record = mutation as Record<string, unknown>;
    // 租戶與實體 id 由伺服器現況決定；向量給的是示意 id，語義照原文其餘欄位。
    record["workspace_id"] = workspace;
    record["entity_id"] = entityId;
  }
  return clone as unknown as T;
}

async function draftOf(app: ReturnType<typeof makeApp>, token: string, draftId: string): Promise<DraftJson> {
  const result = await call<DraftJson>(app, "GET", `/v1/drafts/${draftId}`, { token });
  expect(result.status).toBe(200);
  return result.body;
}

describe("contract/vectors 在雲端重放", () => {
  it("所有向量檔都有 name 與 note（雲端讀同一份目錄）", () => {
    const files = Object.keys(modules);
    expect(files.length).toBeGreaterThanOrEqual(9);
    for (const file of files) {
      const loaded = modules[file];
      expect(typeof loaded?.["name"], file).toBe("string");
      expect(typeof loaded?.["note"], file).toBe("string");
    }
  });

  it("draft-request-transcript-lines：原封不動送進 API，空 brand_id 由錄音派生", async () => {
    const data = vector("draft-request-transcript-lines.json");
    const token = await tokenFor(uniqueWorkspace());
    const app = makeApp();
    const response = await call<DraftJson>(app, "POST", "/v1/recordings/rec_vector_lines/draft", {
      token,
      json: data["request"],
    });
    expect(response.status).toBe(201);
    expect(response.body.draftId).toBe("draft_vector_lines");
    expect(response.body.transcript?.segmentCount).toBe(5);
  });

  it("mutation-replay：同一 client_mutation_id 回同一張回執，版本只前進一次", async () => {
    const data = vector("mutation-replay.json");
    const edit = data["letter_edit"] as Record<string, unknown>;
    const editMutation = edit["mutation"] as Record<string, string>;
    const firstReceipt = fromJson(ReceiptSchema, data["first_receipt"] as never);
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const app = makeApp();
    const draft = await createDraft(app, token, "rec_qinghe_20261211");
    const letter = letterOfChannel(draft, "EMAIL");

    // 向量的 base_revision 是 4；先把信稿推到同一版，重放才算同一情境。
    for (let step = 1; step <= 3; step++) {
      const bump = await call<ReceiptJson>(app, "POST", `/v1/letters/${letter.letterId}/edits`, {
        token,
        json: editBody(workspace, letter.letterId, `cm_replay_bump_${step}`, String(step), `版本 ${step + 1}`),
      });
      expect(bump.body.status, JSON.stringify(bump.body)).toBe("RECEIPT_STATUS_APPLIED");
    }

    const literal = withLocalEntity(edit, workspace, letter.letterId);
    const first = await call<ReceiptJson>(app, "POST", `/v1/letters/${letter.letterId}/edits`, { token, json: literal });
    const replay = await call<ReceiptJson>(app, "POST", `/v1/letters/${letter.letterId}/edits`, { token, json: literal });

    expect(first.body.status).toBe("RECEIPT_STATUS_APPLIED");
    expect(first.body.revision).toBe(`${(data["expect"] as Record<string, string>)["revision"]}`);
    expect(first.body.mutation.clientMutationId).toBe(editMutation["client_mutation_id"]);
    expect(firstReceipt.status).toBe(ReceiptStatus.APPLIED);
    expect(replay.body).toEqual(first.body);
    const after = await draftOf(app, token, draft.draftId);
    expect(letterOfChannel(after, "EMAIL").subject).toBe(literal["text"]);
    expect(letterOfChannel(after, "EMAIL").revision).toBe("5");
  });

  it("subject-human-wins：人改過主旨後，AI 新版只成建議", async () => {
    const data = vector("subject-human-wins.json");
    const aiSuggestion = data["ai_suggestion"] as Record<string, unknown>;
    const expectations = data["expect"] as Record<string, string>;
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const app = makeApp({
      providers: createFakeProviders({
        llm: { rewrite: () => ({ proposedText: String(aiSuggestion["proposed_text"]) }) },
      }),
    });
    const draft = await createDraft(app, token, "rec_qinghe_20261211");
    const letter = letterOfChannel(draft, "EMAIL");

    const human = await call<ReceiptJson>(app, "POST", `/v1/letters/${letter.letterId}/edits`, {
      token,
      json: editBody(workspace, letter.letterId, "cm_human_subject", letter.revision, expectations["human_subject"] ?? ""),
    });
    expect(human.body.status).toBe("RECEIPT_STATUS_APPLIED");

    const suggestion = await call<{
      state: string;
      field: string;
      baseRevision: string;
      proposedText: string;
    }>(app, "POST", `/v1/letters/${letter.letterId}/rewrite`, { token, json: { field: "subject" } });
    const after = await draftOf(app, token, draft.draftId);
    const current = letterOfChannel(after, "EMAIL");

    expect(suggestion.body.state).toBe("SUGGESTION_STATE_PENDING");
    expect(suggestion.body.field).toBe(expectations["suggestion_field"] ?? "LETTER_FIELD_SUBJECT");
    expect(Number(suggestion.body.baseRevision)).toBe(Number(current.revision));
    expect(suggestion.body.proposedText).toBe(aiSuggestion["proposed_text"]);
    expect(suggestion.body.proposedText).not.toBe(current.subject);
    expect(current.subject).toBe(expectations["human_subject"]);
    expect((current.ownership ?? []).find((entry) => entry.field === "LETTER_FIELD_SUBJECT")?.owner).toBe(
      expectations["subject_owner"],
    );
    expect(SuggestionState.PENDING).toBe(1);
  });

  it("attachments-no-resurrection：人移除的附件不會被 AI 復活", async () => {
    const data = vector("attachments-no-resurrection.json");
    const proposal = data["ai_proposal"] as {
      proposed_attachments: { attachment_id: string; file_name: string; size_bytes: string }[];
    };
    const expectations = data["expect"] as Record<string, string>;
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const app = makeApp();
    const draft = await createDraft(app, token, "rec_qinghe_20261211");
    const letter = letterOfChannel(draft, "EMAIL");
    const target = letter.attachments[0];
    if (!target) throw new Error("假草稿應該有一個附件");

    const removal = await call<ReceiptJson>(app, "POST", `/v1/letters/${letter.letterId}/attachments`, {
      token,
      json: {
        mutation: {
          workspace_id: workspace,
          client_mutation_id: "cm_vector_attach_remove",
          entity_id: letter.letterId,
          base_revision: letter.revision,
        },
        attachment_id: target.attachmentId,
        action: "ATTACHMENT_EDIT_ACTION_REMOVE",
      },
    });
    expect(removal.body.status).toBe("RECEIPT_STATUS_APPLIED");
    const tombstoned = letterOfChannel(await draftOf(app, token, draft.draftId), "EMAIL");
    expect(tombstoned.attachments[0]?.state).toBe("ATTACHMENT_STATE_REMOVED_BY_HUMAN");
    expect(AttachmentState.REMOVED_BY_HUMAN).toBe(2);
    const revisionAfterRemoval = tombstoned.revision;

    const proposing = makeApp({
      providers: createFakeProviders({
        llm: {
          rewrite: () => ({
            proposedText: "",
            proposedAttachments: [
              // 向量要求：AI 可以「提議」被人移除的那個附件，但只能停在建議。
              { attachmentId: target.attachmentId, fileName: target.fileName, sizeBytes: Number(target.sizeBytes) },
              { attachmentId: "att_case_study", fileName: "晴禾案例分享.pdf", sizeBytes: 102400 },
            ],
          }),
        },
      }),
    });
    const suggestion = await call<{ proposedAttachments: { attachmentId: string }[] }>(
      proposing,
      "POST",
      `/v1/letters/${letter.letterId}/rewrite`,
      { token, json: { field: "attachments" } },
    );
    expect(suggestion.status).toBe(201);
    expect(suggestion.body.proposedAttachments.some((item) => item.attachmentId === target.attachmentId)).toBe(true);
    expect(proposal.proposed_attachments.length).toBeGreaterThan(0);

    const after = letterOfChannel(await draftOf(proposing, token, draft.draftId), "EMAIL");
    expect(after.revision).toBe(revisionAfterRemoval);
    expect(after.attachments.find((item) => item.attachmentId === target.attachmentId)?.state).toBe(
      expectations["removed_state"],
    );
    expect(after.attachments.some((item) => item.attachmentId === expectations["ai_only_attachment_id"])).toBe(false);
    // 向量本身也說 AI 不得直接送出任何變更。
    expect((data["mutations"] as unknown[]).length).toBe(0);
  });

  it("pending-answer-one-source：一筆待查只補一次，三個畫面共用同一筆事實", async () => {
    const data = vector("pending-answer-one-source.json");
    const answer = data["answer"] as { pending_id: string; text: string };
    const fact = data["brand_fact"] as { text: string; pending_id: string };
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const app = makeApp();
    const draft = await createDraft(app, token, "rec_qinghe_20261211");
    const pending = pendingByKey(draft, "budget_owner");

    const receipt = await call<ReceiptJson>(app, "POST", `/v1/pending/${pending.pendingId}/answers`, {
      token,
      json: {
        mutation: {
          workspace_id: workspace,
          client_mutation_id: "cm_vector_pending",
          entity_id: pending.pendingId,
          base_revision: pending.revision,
        },
        pending_id: pending.pendingId,
        kind: "PENDING_ANSWER_KIND_TEXT",
        text: answer.text,
      },
    });
    expect(receipt.body.status).toBe("RECEIPT_STATUS_APPLIED");

    const after = await draftOf(app, token, draft.draftId);
    const answered = pendingByKey(after, "budget_owner");
    expect(answered.status).toBe("PENDING_STATUS_ANSWERED");
    expect(PendingStatus.ANSWERED).toBe(2);
    expect(after.brandFacts[0]?.text).toBe(fact.text);
    expect(after.brandFacts[0]?.pendingId).toBe(pending.pendingId);
    for (const surface of [
      after.summary.points.find((point) => point.pendingId !== undefined)?.pendingId,
      after.evidence.find((item) => item.pendingId !== undefined)?.pendingId,
      letterOfChannel(after, "EMAIL").paragraphs.find((item) => item.pendingId !== undefined)?.pendingId,
    ]) {
      expect(surface).toBe(pending.pendingId);
    }
    // 向量裡的 pending_id 是本機示意 id；雲端用 recording 衍生 id，語義相同：三處共用一筆。
    expect(answer.pending_id).toBe("pending_budget_owner");
  });

  it("never-ask-again：只抑制同品牌同題，且不寫成負面事實", async () => {
    const data = vector("never-ask-again.json");
    const expectations = data["expect"] as Record<string, boolean | string>;
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const app = makeApp();
    const draft = await createDraft(app, token, "rec_qinghe_20261211");
    const pending = pendingByKey(draft, "budget_owner");

    const receipt = await call<ReceiptJson>(app, "POST", `/v1/pending/${pending.pendingId}/answers`, {
      token,
      json: {
        mutation: {
          workspace_id: workspace,
          client_mutation_id: "cm_vector_never",
          entity_id: pending.pendingId,
          base_revision: pending.revision,
        },
        pending_id: pending.pendingId,
        kind: "PENDING_ANSWER_KIND_NEVER_ASK_AGAIN",
      },
    });
    expect(receipt.body.status).toBe("RECEIPT_STATUS_APPLIED");
    const answered = pendingByKey(await draftOf(app, token, draft.draftId), "budget_owner");
    expect(answered.status).toBe("PENDING_STATUS_NEVER_ASK_AGAIN");
    expect(answered.brandFactId ?? "").toBe("");

    const sameBrand = await createDraft(app, token, "rec_qinghe_20261218", BRAND_QINGHE);
    expect(sameBrand.pending.map((item) => item.questionKey)).not.toContain("budget_owner");
    expect(sameBrand.pending.map((item) => item.questionKey)).toContain("quant_target");
    const otherBrand = await createDraft(app, token, "rec_other_20261218", BRAND_OTHER);
    expect(otherBrand.pending.map((item) => item.questionKey)).toContain("budget_owner");
    expect(expectations["negative_brand_fact"]).toBe(false);
    expect(otherBrand.brandFacts ?? []).toEqual([]);
  });

  it("todo-date-only：只有日期的期限序列化後不帶時刻", async () => {
    const data = vector("todo-date-only.json");
    const expectation = data["expect"] as Record<string, boolean>;
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const app = makeApp();
    const draft = await createDraft(app, token, "rec_qinghe_20261211");
    const todo = draft.todos.find((item) => item.text.includes("POS 欄位對照表"));
    if (!todo) throw new Error("草稿缺少向量對應的待辦");

    expect(todo.due?.state).toBe("TODO_DUE_STATE_FIXED");
    expect(TodoDueState.FIXED).toBe(2);
    expect(todo.due?.dueDate).toBe("2026-12-14");
    expect(todo.due?.dueAt).toBeUndefined();
    expect(expectation["has_due_date"]).toBe(true);
    expect(expectation["has_due_at"]).toBe(false);
    expect(JSON.stringify(todo)).not.toContain("09:00");
  });

  it("todo-reminder-title：新欄位可讀、不認得欄位可忽略，COMPLETE=5", async () => {
    const data = vector("todo-reminder-title.json");
    const expectation = data["expect"] as Record<string, unknown>;
    const todo = fromJson(TodoCardSchema, data["todo"] as never);
    expect(todo.reminderTitle).toBe("整理 POS 欄位對照表");
    expect(todo.state).toBe(TodoState.ADDED);
    expect(TodoActionKind.COMPLETE).toBe(expectation["complete_kind"]);
    expect(TodoActionKind.UPDATE_TEXT).toBe(expectation["update_text_kind"]);
    expect(expectation["complete_cloud_state"]).toBe("TODO_STATE_DONE");
    expect(expectation["suppression_on_complete"]).toBe(false);

    const withUnknown = { ...(data["todo"] as Record<string, unknown>), future_additive_field: "x" };
    const parsed = fromJson(TodoCardSchema, withUnknown, { ignoreUnknownFields: true });
    expect(equals(TodoCardSchema, todo, parsed)).toBe(true);

    // 實作端：模型給了短主題，草稿投影就要帶出來。
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const app = makeApp();
    const draft = await createDraft(app, token, "rec_qinghe_20261211");
    expect(draft.todos.find((item) => item.text.includes("POS 欄位對照表"))?.reminderTitle).toBe("整理 POS 欄位對照表");
  });

  it("undo-window：4 秒內復原不送出，雲端收不到任何變更", async () => {
    const data = vector("undo-window.json");
    const window = fromJson(UndoWindowSchema, data["undo_window"] as never);
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const app = makeApp();
    const draft = await createDraft(app, token, "rec_qinghe_20261211");
    const todo = draft.todos[0];
    if (!todo) throw new Error("草稿沒有待辦");

    expect(window.windowMs).toBe(4000);
    expect(Number(data["undone_after_ms"])).toBeLessThan(window.windowMs);
    expect((data["sent_mutations"] as unknown[]).length).toBe(0);
    // 手機沒有送出任何變更，雲端狀態就維持原樣（也沒有 Suppression）。
    expect(todo.state).toBe((data["expect"] as Record<string, string>)["todo_state_after"]);
    expect(TodoState.SUGGESTED).toBe(1);
    const after = await draftOf(app, token, draft.draftId);
    expect(after.todos[0]?.revision).toBe("1");
    expect(after.todos[0]?.state).toBe("TODO_STATE_SUGGESTED");
  });

  it("other-device-excerpt：換手機仍看得到短摘錄，但不假裝能播放", async () => {
    const data = vector("other-device-excerpt.json");
    const sourceRef = data["source_ref"] as Record<string, string>;
    const expectations = data["expect"] as Record<string, boolean>;
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const app = makeApp();
    const draft = await createDraft(app, token, "rec_qinghe_20261211");
    const point = draft.summary.points.find((item) => item.sourceRef !== undefined);
    const evidence = draft.evidence.find((item) => item.sourceRefs.length > 0);

    expect(point?.sourceRef?.excerpt).toBe(sourceRef["excerpt"]);
    expect(point?.sourceRef?.deviceId).toBe(sourceRef["device_id"]);
    expect(point?.sourceRef?.recordingId).toBe(sourceRef["recording_id"]);
    expect(point?.sourceRef?.startMs).toBe(sourceRef["start_ms"]);
    expect(point?.sourceRef?.endMs).toBe(sourceRef["end_ms"]);
    expect(evidence?.sourceRefs[0]?.excerpt).toBe(sourceRef["excerpt"]);
    expect(expectations["excerpt_kept"]).toBe(true);

    // 雲端沒有音檔、也沒有完整逐字稿欄位，所以 E4 只能誠實顯示「僅存原錄音裝置」。
    const serialized = JSON.stringify(draft);
    expect(serialized).not.toContain("audioUrl");
    const transcription = await call<{ segments: unknown[] }>(app, "GET", `/v1/recordings/rec_qinghe_20261211/transcription`, {
      token,
    });
    expect(JSON.stringify(transcription.body)).not.toContain(sourceRef["excerpt"]);
    expect(expectations["audio_playable"]).toBe(false);
    expect(expectations["full_transcript_available"]).toBe(false);
  });

  it("consent-workspace-scope：同意紀錄只能是 workspace 範圍，雲端收不到裝置與告知全文", () => {
    const data = vector("consent-workspace-scope.json");
    const consent = fromJson(ConsentRecordSchema, data["consent"] as never);
    const roundTripped = toJson(ConsentRecordSchema, consent);
    const expectations = data["expect"] as Record<string, unknown>;

    expect(consent.workspaceId).toBe("ws_qinghe");
    expect(consent.noticeVersion).toBe(3);
    expect(expectations["scope"]).toBe("workspace");
    // 契約沒有這些欄位，雲端就算想存也存不到（T1 尚未有同意路由）。
    expect(Object.keys(roundTripped as object)).not.toContain("deviceId");
    expect(Object.keys(roundTripped as object)).not.toContain("noticeText");
    expect(expectations["has_device_id"]).toBe(false);
    expect(expectations["stores_notice_text"]).toBe(false);
  });

  it("FIXED_DRAFT_PLAN 的待查題目與向量一致，改版時兩邊一起紅", () => {
    const pendingKeys = FIXED_DRAFT_PLAN.pending.map((item) => item.questionKey);
    const never = vector("never-ask-again.json") as {
      question: { question_key: string };
      next_meeting_same_brand: { pending: { question_key: string }[] };
    };
    expect(pendingKeys).toContain(never.question.question_key);
    expect(pendingKeys).toContain(never.next_meeting_same_brand.pending[0]?.question_key);
  });

  it("deal-assignment-undo：改選把整場搬到另一案，反向改選回到原樣，落後版本拿 CONFLICT", async () => {
    const data = vector("deal-assignment-undo.json");
    const expectation = data["expect"] as Record<string, string | boolean>;
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    // 夾具：這個帳號先前已有品牌（正式流程由草稿或升級建立），案子才掛得上去。
    await seedFixtureBrand(workspace, BRAND_QINGHE);

    // 兩個案子由伺服器發 id；向量的 deal_id 是示意值，重放時換成真的。
    const setup = makeApp();
    const fromDeal = await call<{ deal: { dealId: string } }>(setup, "POST", `/v1/brands/${BRAND_QINGHE}/deals`, {
      token,
      json: {
        mutation: { workspace_id: workspace, client_mutation_id: "cm_vector_deal_from", entity_id: BRAND_QINGHE, base_revision: "0" },
        brand_id: BRAND_QINGHE,
        short_name: "五店擴點",
      },
    });
    const toDeal = await call<{ deal: { dealId: string } }>(setup, "POST", `/v1/brands/${BRAND_QINGHE}/deals`, {
      token,
      json: {
        mutation: { workspace_id: workspace, client_mutation_id: "cm_vector_deal_to", entity_id: BRAND_QINGHE, base_revision: "0" },
        brand_id: BRAND_QINGHE,
        short_name: "品牌官網改版",
      },
    });
    const fromId = fromDeal.body.deal.dealId;
    const toId = toDeal.body.deal.dealId;

    const app = makeApp({
      providers: createFakeProviders({ llm: { plan: { ...FIXED_DRAFT_PLAN, dealId: fromId } } }),
    });
    const draft = await createDraft(app, token, "rec_qinghe_20261211");
    expect(draft.dealId).toBe(fromId);

    const assign = data["assign"] as Record<string, unknown>;
    const assignBody = {
      ...assign,
      mutation: { ...(assign["mutation"] as Record<string, unknown>), workspace_id: workspace, entity_id: draft.draftId },
      deal_id: toId,
    };
    const applied = await call<{ receipt: ReceiptJson; deal: { dealId: string } }>(
      app,
      "POST",
      `/v1/drafts/${draft.draftId}/assignments`,
      { token, json: assignBody },
    );
    expect(applied.body.receipt.status).toBe(expectation["assign_status"]);
    expect(applied.body.receipt.revision).toBe(expectation["assign_revision"]);
    expect(applied.body.deal.dealId).toBe(toId);

    const moved = await call<DealSnapshotJson>(app, "GET", `/v1/deals/${toId}`, { token });
    expect(moved.body.draftIds).toEqual([draft.draftId]);
    expect(moved.body.todos.length).toBe(draft.todos.length);
    const emptied = await call<DealSnapshotJson>(app, "GET", `/v1/deals/${fromId}`, { token });
    expect(emptied.body.todos ?? []).toEqual([]);
    expect(emptied.body.facts ?? []).toEqual([]);

    // 另一台手機還拿著版本 1：CONFLICT，資料留在先成功的那一案。
    const stale = data["stale"] as Record<string, unknown>;
    const staleBody = {
      ...stale,
      mutation: { ...(stale["mutation"] as Record<string, unknown>), workspace_id: workspace, entity_id: draft.draftId },
    };
    const late = await call<{ receipt: ReceiptJson }>(app, "POST", `/v1/drafts/${draft.draftId}/assignments`, {
      token,
      json: staleBody,
    });
    expect(late.body.receipt.status).toBe(expectation["stale_status"]);
    expect(late.body.receipt.revision).toBe(expectation["stale_revision"]);
    expect(late.body.receipt.conflicts[0]?.field).toBe(expectation["stale_field"]);

    // 4 秒內按復原：送反向的同一組指令，回到原樣。
    const undo = data["undo"] as Record<string, unknown>;
    const undoBody = {
      ...undo,
      mutation: { ...(undo["mutation"] as Record<string, unknown>), workspace_id: workspace, entity_id: draft.draftId },
      deal_id: fromId,
    };
    const restored = await call<{ receipt: ReceiptJson }>(app, "POST", `/v1/drafts/${draft.draftId}/assignments`, {
      token,
      json: undoBody,
    });
    expect(restored.body.receipt.status).toBe(expectation["undo_status"]);
    expect(restored.body.receipt.revision).toBe(expectation["undo_revision"]);

    const back = await call<DealSnapshotJson>(app, "GET", `/v1/deals/${fromId}`, { token });
    expect(back.body.draftIds).toEqual([draft.draftId]);
    expect(back.body.todos.length).toBe(draft.todos.length);
    const backTo = await call<DealSnapshotJson>(app, "GET", `/v1/deals/${toId}`, { token });
    expect(backTo.body.todos ?? []).toEqual([]);
    expect(backTo.body.facts ?? []).toEqual([]);
  });

  it("brand-identity：改選品牌把整場搬到新品牌、商機退回未歸，反向動作帶回原本那一案，落後版本拿 CONFLICT", async () => {
    const data = vector("brand-identity.json");
    const expectation = data["expect"] as Record<string, string | boolean>;
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const assignTemplate = data["assign"] as Record<string, unknown>;

    /** 用向量的 assign 腳本建品牌；只有 id、mutation 與名稱換成這次的。 */
    const makeBrand = async (recordingId: string, displayName: string, clientMutationId: string): Promise<string> => {
      const setup = makeApp();
      const holder = await createDraft(setup, token, recordingId, "");
      const payload = {
        ...assignTemplate,
        mutation: {
          ...(assignTemplate["mutation"] as Record<string, unknown>),
          workspace_id: workspace,
          client_mutation_id: clientMutationId,
          entity_id: holder.draftId,
        },
        display_name: displayName,
      };
      const created = await call<BrandAssignmentResultJson>(setup, "POST", `/v1/drafts/${holder.draftId}/brand-assignments`, {
        token,
        json: payload,
      });
      expect(created.body.receipt.status).toBe(expectation["assign_status"]);
      return created.body.brand.brandId;
    };

    const fromBrand = await makeBrand("rec_vector_brand_from", "未命名品牌", "cm_vector_brand_from");
    const fromDeal = await createDeal(makeApp(), token, workspace, "cm_vector_brand_deal", "五店擴點", fromBrand);

    // 這一場原本在 fromBrand、已歸到 fromDeal，還補了一筆事實（改選時要跟著搬）。
    const app = makeApp({ providers: createFakeProviders({ llm: { plan: { ...FIXED_DRAFT_PLAN, dealId: fromDeal.dealId } } }) });
    const draft = await createDraft(app, token, "rec_vector_brand_move", fromBrand);
    expect(draft.dealId).toBe(fromDeal.dealId);
    const pending = pendingByKey(draft, "budget_owner");
    await call(app, "POST", `/v1/pending/${pending.pendingId}/answers`, {
      token,
      json: {
        mutation: {
          workspace_id: workspace,
          client_mutation_id: "cm_vector_brand_fact",
          entity_id: pending.pendingId,
          base_revision: pending.revision,
        },
        pending_id: pending.pendingId,
        kind: "PENDING_ANSWER_KIND_TEXT",
        text: "預算由營運長核准",
      },
    });

    type BrandDraft = DraftJson & {
      dealId?: string;
      brandId?: string;
      brandDisplayName?: string;
      brandAssignmentStatus?: string;
      suggestedBrandName?: string;
      brandFacts: { brandId: string }[];
    };

    // 改選到新品牌：草稿、待辦、事實一起移過去，案子退回未歸。
    const moved = await call<BrandAssignmentResultJson>(app, "POST", `/v1/drafts/${draft.draftId}/brand-assignments`, {
      token,
      json: withLocalEntity(assignTemplate, workspace, draft.draftId),
    });
    expect(moved.body.receipt.status).toBe(expectation["assign_status"]);
    expect(moved.body.receipt.revision).toBe(expectation["assign_revision"]);
    expect(moved.body.previousBrandId).toBe(fromBrand);
    expect(moved.body.previousDealId).toBe(fromDeal.dealId);
    expect(moved.body.brand.displayName).toBe("山霧設計");
    const movedDraft = (await call<BrandDraft>(app, "GET", `/v1/drafts/${draft.draftId}`, { token })).body;
    expect(movedDraft.dealId ?? "").toBe("");
    expect(expectation["deal_reset_on_brand_change"]).toBe(true);
    expect(movedDraft.brandAssignmentStatus).toBe(expectation["brand_assignment_status_after_assign"]);
    expect(movedDraft.brandFacts.map((fact) => fact.brandId)).toEqual([moved.body.brand.brandId]);
    expect(expectation["items_move_together"]).toBe(true);
    const emptied = await call<DealSnapshotJson>(app, "GET", `/v1/deals/${fromDeal.dealId}`, { token });
    expect(emptied.body.draftIds ?? []).toEqual([]);
    expect(emptied.body.todos ?? []).toEqual([]);
    expect(emptied.body.facts ?? []).toEqual([]);

    // 另一台手機還拿著版本 1：CONFLICT，資料留在先改成功的新品牌。
    const stale = data["stale"] as Record<string, unknown>;
    const late = await call<BrandAssignmentResultJson>(app, "POST", `/v1/drafts/${draft.draftId}/brand-assignments`, {
      token,
      json: { ...withLocalEntity(stale, workspace, draft.draftId), brand_id: fromBrand },
    });
    expect(late.body.receipt.status).toBe(expectation["stale_status"]);
    expect(late.body.receipt.revision).toBe(expectation["stale_revision"]);
    expect(late.body.receipt.conflicts[0]?.field).toBe(expectation["stale_field"]);

    // 4 秒內按復原：反向的品牌改選把品牌、原本那一案與整場資料一起帶回來。
    const undo = data["undo"] as Record<string, unknown>;
    const restored = await call<BrandAssignmentResultJson>(app, "POST", `/v1/drafts/${draft.draftId}/brand-assignments`, {
      token,
      json: { ...withLocalEntity(undo, workspace, draft.draftId), brand_id: fromBrand, restore_deal_id: fromDeal.dealId },
    });
    expect(restored.body.receipt.status).toBe(expectation["undo_status"]);
    expect(restored.body.receipt.revision).toBe(expectation["undo_revision"]);
    const back = (await call<BrandDraft>(app, "GET", `/v1/drafts/${draft.draftId}`, { token })).body;
    expect(back.brandId).toBe(fromBrand);
    expect(back.dealId).toBe(fromDeal.dealId);
    expect(back.brandFacts.map((fact) => fact.brandId)).toEqual([fromBrand]);
    const restoredDeal = await call<DealSnapshotJson>(app, "GET", `/v1/deals/${fromDeal.dealId}`, { token });
    expect(restoredDeal.body.draftIds).toEqual([draft.draftId]);
    expect(restoredDeal.body.todos.length).toBe(draft.todos.length);

    // 改名：品牌、案子與草稿下一次讀就是新名字。
    const rename = data["rename"] as Record<string, unknown>;
    const renamed = await call<BrandMutationResultJson>(app, "POST", `/v1/brands/${fromBrand}/renames`, {
      token,
      json: withLocalEntity(rename, workspace, fromBrand),
    });
    expect(renamed.body.receipt.status).toBe("RECEIPT_STATUS_APPLIED");
    expect(renamed.body.brand.displayName).toBe("晴禾選品");
    const dealRead = await call<DealSnapshotJson>(app, "GET", `/v1/deals/${fromDeal.dealId}`, { token });
    expect(dealRead.body.deal.brandDisplayName).toBe("晴禾選品");
    expect((await call<BrandDraft>(app, "GET", `/v1/drafts/${draft.draftId}`, { token })).body.brandDisplayName).toBe("晴禾選品");

    // 模型說的新品牌和既有品牌同名：不自動建立也不合併，列進相近候選（票 #510）。
    const sameNameApp = makeApp({
      providers: createFakeProviders({ llm: { plan: { ...FIXED_DRAFT_PLAN, suggestedBrandName: "晴禾選品" } } }),
    });
    const sameName = (await createDraft(sameNameApp, token, "rec_vector_brand_same_name", "")) as BrandDraft & {
      similarBrands?: { entityId: string; displayName: string }[];
    };
    expect(sameName.brandAssignmentStatus).toBe("DRAFT_ASSIGNMENT_STATUS_UNASSIGNED");
    expect(sameName.suggestedBrandName).toBe("晴禾選品");
    expect(sameName.brandId).not.toBe(fromBrand);
    expect(sameName.similarBrands?.map((b) => b.entityId)).toEqual([fromBrand]);
    expect(expectation["same_name_not_merged"]).toBe(true);
    const brandsAfterSameName = await call<BrandListJson>(sameNameApp, "GET", "/v1/brands", { token });
    expect(brandsAfterSameName.body.brands.filter((brand) => brand.displayName === "晴禾選品")).toHaveLength(1);

    // 模型挑了不存在的品牌 id：當成未歸，不寫入。
    const ghostApp = makeApp({ providers: createFakeProviders({ llm: { plan: { ...FIXED_DRAFT_PLAN, brandId: "brand_ghost" } } }) });
    const ghost = await createDraft(ghostApp, token, "rec_vector_brand_ghost", "");
    expect(ghost.brandAssignmentStatus).toBe("DRAFT_ASSIGNMENT_STATUS_UNASSIGNED");
    expect(expectation["unknown_brand_is_unassigned"]).toBe(true);
    const finalBrands = await call<BrandListJson>(ghostApp, "GET", "/v1/brands", { token });
    expect(finalBrands.body.brands.map((brand) => brand.brandId)).not.toContain("brand_ghost");
  });
});

/**
 * 票 #164 退修：409「還在處理」與改寫請求是新的線路格式，兩端不再各手寫一份。
 * 這一份黃金本文手機（JUnit）也讀；這裡驗雲端產生出來的就是同一份。
 */
describe("409 還在處理與改寫請求（票 #164 退修）", () => {
  it("雲端回的 409 本文與 contract/vectors 的黃金本文逐位元相同", () => {
    const data = vector("mutation-in-progress.json");
    expect(data["status"]).toBe(409);
    expect(errorBody(ApiError.inProgress(1_000))).toEqual(data["body"]);
    // 作者照契約寫的中間商（另一個服務、錯誤頁）也解析得到同一個數字。
    const parsed = fromJson(MutationInProgressResponseSchema, data["body"] as JsonValue);
    expect(parsed.error?.code).toBe("mutation_in_progress");
    expect(parsed.error?.retryAfterMs).toBe(1_000);
  });

  it("改寫請求的 clientMutationId 在契約的請求本文裡，舊版手機沒有它也不變", () => {
    const data = vector("mutation-in-progress.json");
    const request = fromJson(RewriteLetterRequestSchema, data["rewriteRequest"] as JsonValue);
    expect(request.clientMutationId).toBe("cm_vector_rewrite");
    expect(toJson(RewriteLetterRequestSchema, request)).toEqual(data["rewriteRequest"]);
  });

  it("deal-update-suggestion：向量在雲端重放，add_todo 建立同一種待辦、update_todo 改內容與期限走手動同一條路，舊版忽略未知 oneof", async () => {
    const data = vector("deal-update-suggestion.json");
    const suggestionVector = fromJson(DealUpdateSuggestionSchema, data["suggestion"] as never);
    expect(suggestionVector.items.map((item) => item.item.case)).toEqual([
      "addFact",
      "replaceFact",
      "closeTodo",
      "addTodo",
      "updateTodo",
      "answerPending",
      "reviseLetter",
      "renameBrand",
    ]);
    const addTodo = suggestionVector.items[3]?.item.value;
    if (addTodo === undefined || !("text" in addTodo) || !("dueDate" in addTodo)) throw new Error("向量缺少 addTodo");
    const updateTodo = suggestionVector.items[4]?.item.value;
    if (
      updateTodo === undefined ||
      !("todoId" in updateTodo) ||
      !("text" in updateTodo) ||
      !("dueDate" in updateTodo)
    ) {
      throw new Error("向量缺少 updateTodo");
    }
    const suggestionJson = toJson(DealUpdateSuggestionSchema, suggestionVector) as { items: Record<string, Record<string, unknown>>[] };
    const addTodoJson = suggestionJson.items[3]?.["addTodo"] as Record<string, unknown>;
    expect(addTodoJson).toEqual({
      text: "寄出新版型錄",
      dueDate: "2026-12-30",
      quote: "12 月 30 日前寄出新版型錄",
    });
    const updateTodoJson = suggestionJson.items[4]?.["updateTodo"] as Record<string, unknown>;
    expect(updateTodoJson).toEqual({
      todoId: "todo_quote",
      text: "寄出第一階段正式報價單給陳協理",
      dueDate: "2026-12-28",
      quote: "報價單改到 12 月 28 日前寄給陳協理",
    });

    // 雲端 HTTP 重放：同一份向量輸入與 add_todo 建議，按完成後真的建立待辦。
    const workspace = uniqueWorkspace("ws_vector_deal_update");
    const token = await tokenFor(workspace);
    const request = data["request"] as { text: string; clientMutationId: string };
    const setup = makeApp();
    const deal = await createDeal(setup, token, workspace, "cm_vector_update_deal", "五店擴點");
    const seedPlanApp = makeApp({
      providers: createFakeProviders({
        llm: {
          plan: {
            ...FIXED_DRAFT_PLAN,
            dealId: deal.dealId,
            todos: [
              {
                ...(FIXED_DRAFT_PLAN.todos[0] ?? { text: "寄出第一階段正式報價單" }),
                text: "寄出第一階段正式報價單",
                dueDate: "2026-12-20",
              },
            ],
          },
        },
      }),
    });
    const draft = await createDraft(seedPlanApp, token, "rec_vector_update_seed");
    const quoteTodo = draft.todos.find((todo) => todo.text === "寄出第一階段正式報價單");
    if (quoteTodo === undefined) throw new Error("種子草稿缺少報價單待辦");
    let modelCall = 0;
    const app = makeApp({
      providers: createFakeProviders({
        llm: {
          dealUpdate: () => {
            modelCall += 1;
            if (modelCall === 1) {
              return {
                items: [
                  {
                    kind: "add_todo",
                    text: addTodoJson["text"],
                    dueDate: addTodoJson["dueDate"],
                    quote: addTodoJson["quote"],
                  },
                ],
              };
            }
            return {
              items: [
                {
                  kind: "update_todo",
                  todoId: quoteTodo.todoId,
                  text: updateTodoJson["text"],
                  dueDate: updateTodoJson["dueDate"],
                  quote: updateTodoJson["quote"],
                },
              ],
            };
          },
        },
      }),
    });
    const created = await call<{ suggestionId: string; status: string; items?: Record<string, unknown>[] }>(
      app,
      "POST",
      `/v1/deals/${deal.dealId}/update-suggestions`,
      { token, json: { text: request.text, clientMutationId: "cm_vector_update_1" } },
    );
    expect(created.status).toBe(201);
    expect(created.body.status).toBe("DEAL_UPDATE_STATUS_PENDING");
    expect(created.body.items).toEqual([{ addTodo: addTodoJson }]);

    const applyRequest = data["applyRequest"] as { mutation: Record<string, unknown> };
    const applied = await call<{
      receipt: { status: string };
      items: { item?: Record<string, unknown>; applied?: boolean }[];
      todos: { todoId: string; draftId?: string; text: string; state: string; due?: { dueDate?: string; state?: string }; dealId?: string }[];
    }>(app, "POST", `/v1/deals/${deal.dealId}/update-suggestions/${created.body.suggestionId}/apply`, {
      token,
      json: {
        mutation: {
          ...applyRequest.mutation,
          workspace_id: workspace,
          entity_id: created.body.suggestionId,
        },
      },
    });
    expect(applied.status).toBe(200);
    expect(applied.body.receipt.status).toBe("RECEIPT_STATUS_APPLIED");
    expect(applied.body.items[0]?.applied).toBe(true);
    expect(applied.body.items[0]?.item).toEqual({ addTodo: addTodoJson });
    const added = applied.body.todos.find((todo) => todo.text === "寄出新版型錄");
    expect(added).toBeDefined();
    expect(added?.state).toBe("TODO_STATE_ADDED");
    expect(added?.dealId).toBe(deal.dealId);
    expect(added?.draftId).toBe(draft.draftId);
    expect(added?.due?.state).toBe("TODO_DUE_STATE_FIXED");
    expect(added?.due?.dueDate).toBe("2026-12-30");

    // 第二份建議：update_todo 改內容與期限；期限欄位與來源跟人手動改期限相同，內容走一般待辦更新路徑。
    const createdDue = await call<{ suggestionId: string; status: string; items?: Record<string, unknown>[] }>(
      app,
      "POST",
      `/v1/deals/${deal.dealId}/update-suggestions`,
      { token, json: { text: request.text, clientMutationId: "cm_vector_update_1_due" } },
    );
    expect(createdDue.status).toBe(201);
    const expectedDueItem = {
      updateTodo: {
        todoId: quoteTodo.todoId,
        text: updateTodoJson["text"],
        dueDate: updateTodoJson["dueDate"],
        quote: updateTodoJson["quote"],
      },
    };
    expect(createdDue.body.items).toEqual([expectedDueItem]);
    const appliedDue = await call<{
      receipt: { status: string };
      items: { item?: Record<string, unknown>; applied?: boolean }[];
      todos: { todoId: string; text: string; state: string; due?: { dueDate?: string; source?: string; state?: string }; revision?: string }[];
    }>(app, "POST", `/v1/deals/${deal.dealId}/update-suggestions/${createdDue.body.suggestionId}/apply`, {
      token,
      json: {
        mutation: {
          ...applyRequest.mutation,
          workspace_id: workspace,
          entity_id: createdDue.body.suggestionId,
          client_mutation_id: "cm_vector_update_1_due_apply",
        },
      },
    });
    expect(appliedDue.status).toBe(200);
    expect(appliedDue.body.items[0]?.item).toEqual(expectedDueItem);
    expect(appliedDue.body.items[0]?.applied).toBe(true);
    const changed = appliedDue.body.todos.find((todo) => todo.todoId === quoteTodo.todoId);
    expect(changed?.text).toBe(updateTodoJson["text"]);
    expect(changed?.due).toEqual({
      state: "TODO_DUE_STATE_FIXED",
      dueDate: "2026-12-28",
      source: "TODO_DUE_SOURCE_AGENT_FROM_USER_REPLY",
    });
    expect(changed?.revision).toBe(String(BigInt(quoteTodo.revision) + 1n));
    // 舊手機（不知道 addTodo）用 ignoreUnknownFields 解析：該 oneof 被忽略，不讓整包失敗。
    const legacyParsed = fromJson(
      DealUpdateItemSchema,
      { futureUnknownOneof: { text: "x", quote: "y" } },
      { ignoreUnknownFields: true },
    );
    expect(legacyParsed.item.case).toBeUndefined();
  });


  it("deal-update-suggestion：answer_pending 向量在雲端重放，走 PendingAnswer 路徑存成事實且舊版忽略未知 oneof", async () => {
    const data = vector("deal-update-suggestion.json");
    const suggestionVector = fromJson(DealUpdateSuggestionSchema, data["suggestion"] as never);
    const answerPending = suggestionVector.items[5]?.item.value;
    if (
      answerPending === undefined ||
      !("pendingId" in answerPending) ||
      !("answer" in answerPending) ||
      !("quote" in answerPending)
    ) {
      throw new Error("向量缺少 answerPending");
    }
    const suggestionJson = toJson(DealUpdateSuggestionSchema, suggestionVector) as {
      items: Record<string, Record<string, unknown>>[];
    };
    const answerPendingJson = suggestionJson.items[5]?.["answerPending"] as Record<string, unknown>;
    expect(answerPendingJson).toEqual({
      pendingId: "pending_qinghe_budget_owner",
      answer: "預算上限 48 萬元，由總部陳協理核准",
      quote: "預算上限 48 萬元，由陳協理核准",
    });
    const applyResultVector = fromJson(
      DealUpdateApplyResultSchema,
      data["applyResult"] as never,
    );
    expect(applyResultVector.items).toHaveLength(8);
    expect(applyResultVector.items[5]?.item?.item.case).toBe("answerPending");
    expect(applyResultVector.items[5]?.applied).toBe(true);
    const vectorFact = applyResultVector.facts.find((fact) => fact.pendingId === "pending_qinghe_budget_owner");
    expect(vectorFact?.text).toBe("預算上限 48 萬元，由總部陳協理核准");
    expect(vectorFact?.state).toBe(1);
    expect(vectorFact?.source).toBeUndefined();

    const workspace = uniqueWorkspace("ws_vector_answer_pending");
    const token = await tokenFor(workspace);
    const request = data["request"] as { text: string; clientMutationId: string };
    const setup = makeApp();
    const deal = await createDeal(setup, token, workspace, "cm_vector_answer_deal", "五店擴點");
    const seedPlanApp = makeApp({
      providers: createFakeProviders({ llm: { plan: { ...FIXED_DRAFT_PLAN, dealId: deal.dealId } } }),
    });
    const draft = await createDraft(seedPlanApp, token, "rec_vector_answer_seed");
    const pending = draft.pending.find((item) => item.questionKey === "budget_owner");
    if (pending === undefined) throw new Error("測試草稿缺少待查");
    const app = makeApp({
      providers: createFakeProviders({
        llm: {
          dealUpdate: () => ({
            items: [
              {
                kind: "answer_pending",
                pendingId: pending.pendingId,
                answer: answerPendingJson["answer"],
                quote: answerPendingJson["quote"],
              },
            ],
          }),
        },
      }),
    });
    const created = await call<{ suggestionId: string; status: string; items?: Record<string, unknown>[] }>(
      app,
      "POST",
      `/v1/deals/${deal.dealId}/update-suggestions`,
      { token, json: { text: request.text, clientMutationId: "cm_vector_answer_update_1" } },
    );
    expect(created.status).toBe(201);
    expect(created.body.status).toBe("DEAL_UPDATE_STATUS_PENDING");
    expect(created.body.items).toEqual([
      {
        answerPending: {
          pendingId: pending.pendingId,
          answer: answerPendingJson["answer"],
          quote: answerPendingJson["quote"],
        },
      },
    ]);

    const applyRequest = data["applyRequest"] as { mutation: Record<string, unknown> };
    const applied = await call<{
      receipt: { status: string };
      items: { item?: Record<string, unknown>; applied?: boolean }[];
      facts: { brandFactId: string; text: string; pendingId?: string; state: string; source?: unknown; dealId?: string }[];
    }>(app, "POST", `/v1/deals/${deal.dealId}/update-suggestions/${created.body.suggestionId}/apply`, {
      token,
      json: {
        mutation: {
          ...applyRequest.mutation,
          workspace_id: workspace,
          entity_id: created.body.suggestionId,
        },
      },
    });
    expect(applied.status).toBe(200);
    expect(applied.body.receipt.status).toBe("RECEIPT_STATUS_APPLIED");
    expect(applied.body.items).toHaveLength(1);
    expect(applied.body.items[0]?.applied).toBe(true);
    expect(applied.body.items[0]?.item).toEqual({
      answerPending: {
        pendingId: pending.pendingId,
        answer: answerPendingJson["answer"],
        quote: answerPendingJson["quote"],
      },
    });
    const answeredFactId = `bfact_${pending.pendingId.slice("pending_".length)}`;
    const fact = applied.body.facts.find((item) => item.pendingId === pending.pendingId);
    expect(fact?.brandFactId).toBe(answeredFactId);
    expect(fact?.text).toBe(answerPendingJson["answer"]);
    expect(fact?.state).toBe("BRAND_FACT_STATE_CONFIRMED");
    expect(fact?.source).toBeUndefined();
    expect(fact?.dealId).toBe(deal.dealId);

    const draftAfter = await call<DraftJson>(app, "GET", `/v1/drafts/${draft.draftId}`, { token });
    expect(draftAfter.status).toBe(200);
    const pendingAfter = draftAfter.body.pending.find((item) => item.pendingId === pending.pendingId);
    expect(pendingAfter?.status).toBe("PENDING_STATUS_ANSWERED");
    expect(pendingAfter?.brandFactId).toBe(answeredFactId);
    expect(draftAfter.body.brandFacts.find((item) => item.brandFactId === answeredFactId)?.text).toBe(
      answerPendingJson["answer"],
    );

    // 舊版手機（不知道 answerPending）用 ignoreUnknownFields 解析：未知 oneof 被忽略，不讓整包失敗。
    const legacyParsed = fromJson(
      DealUpdateItemSchema,
      { futureUnknownAnswerPending: { pendingId: "pending_x", answer: "y", quote: "z" } },
      { ignoreUnknownFields: true },
    );
    expect(legacyParsed.item.case).toBeUndefined();
  });


  it("deal-update-suggestion：revise_letter 向量在雲端重放，套用走信稿欄位合併路徑且舊版忽略未知 oneof", async () => {
    const data = vector("deal-update-suggestion.json");
    const suggestionVector = fromJson(DealUpdateSuggestionSchema, data["suggestion"] as never);
    const revise = suggestionVector.items[6]?.item.value;
    if (revise === undefined || !("letterId" in revise) || !("reason" in revise) || !("body" in revise)) {
      throw new Error("向量缺少 reviseLetter");
    }
    const suggestionJson = toJson(DealUpdateSuggestionSchema, suggestionVector) as {
      items: Record<string, Record<string, unknown>>[];
    };
    const reviseJson = suggestionJson.items[6]?.["reviseLetter"] as Record<string, unknown>;
    expect(reviseJson).toEqual({
      letterId: "letter_qinghe_1_email",
      reason: "本季先暫緩，先改信稿說明",
      subject: "門市導入先暫緩，待確認後重啟",
      body: "林經理您好：\n\n本季先暫緩，等確認後再重啟導入。\n\n下週三再一起對匯入欄位。",
      quote: "林經理說本季先暫緩",
    });

    const workspace = uniqueWorkspace("ws_vector_revise_letter");
    const token = await tokenFor(workspace);
    const request = data["request"] as { text: string; clientMutationId: string };
    const setup = makeApp();
    const deal = await createDeal(setup, token, workspace, "cm_vector_revise_deal", "五店擴點");
    const seedPlanApp = makeApp({
      providers: createFakeProviders({ llm: { plan: { ...FIXED_DRAFT_PLAN, dealId: deal.dealId } } }),
    });
    const draft = await createDraft(seedPlanApp, token, "rec_vector_revise_seed");
    const email = letterOfChannel(draft, "EMAIL");
    const reviseItem = { ...reviseJson, letterId: email.letterId };
    const app = makeApp({
      providers: createFakeProviders({
        llm: {
          dealUpdate: () => ({
            items: [
              {
                kind: "revise_letter",
                letterId: email.letterId,
                reason: reviseJson["reason"],
                subject: reviseJson["subject"],
                body: reviseJson["body"],
                quote: reviseJson["quote"],
              },
            ],
          }),
        },
      }),
    });
    const created = await call<{ suggestionId: string; status: string; items?: Record<string, unknown>[] }>(
      app,
      "POST",
      `/v1/deals/${deal.dealId}/update-suggestions`,
      { token, json: { text: request.text, clientMutationId: "cm_vector_revise_update_1" } },
    );
    expect(created.status).toBe(201);
    expect(created.body.status).toBe("DEAL_UPDATE_STATUS_PENDING");
    expect(created.body.items).toEqual([{ reviseLetter: reviseItem }]);

    const applyRequest = data["applyRequest"] as { mutation: Record<string, unknown> };
    const applied = await call<{
      receipt: { status: string };
      items: { item?: Record<string, unknown>; applied?: boolean }[];
      letters?: { letterId: string; subject?: string; paragraphs: { text: string }[]; revision: string; ownership?: { field: string; owner: string; revision: string }[] }[];
    }>(app, "POST", `/v1/deals/${deal.dealId}/update-suggestions/${created.body.suggestionId}/apply`, {
      token,
      json: {
        mutation: {
          ...applyRequest.mutation,
          workspace_id: workspace,
          entity_id: created.body.suggestionId,
        },
      },
    });
    expect(applied.status).toBe(200);
    expect(applied.body.receipt.status).toBe("RECEIPT_STATUS_APPLIED");
    expect(applied.body.items[0]?.applied).toBe(true);
    expect(applied.body.items[0]?.item).toEqual({ reviseLetter: reviseItem });
    const updatedLetter = applied.body.letters?.find((letter) => letter.letterId === email.letterId);
    expect(updatedLetter?.subject).toBe(reviseJson["subject"]);
    expect(updatedLetter?.paragraphs.map((paragraph) => paragraph.text).join("\n\n")).toBe(String(reviseJson["body"]));
    expect(updatedLetter?.revision).toBe(String(Number(email.revision) + 1));
    const draftAfter = await call<DraftJson>(app, "GET", `/v1/drafts/${draft.draftId}`, { token });
    expect(letterOfChannel(draftAfter.body, "EMAIL").subject).toBe(reviseJson["subject"]);
    const legacyParsed = fromJson(
      DealUpdateItemSchema,
      { futureUnknownReviseLetter: { letterId: "letter_x", reason: "r", quote: "q" } },
      { ignoreUnknownFields: true },
    );
    expect(legacyParsed.item.case).toBeUndefined();
  });

  it("deal-update-suggestion：rename_brand 向量在雲端重放，套用走手動改名路徑且舊版忽略未知 oneof", async () => {
    const data = vector("deal-update-suggestion.json");
    const suggestionVector = fromJson(DealUpdateSuggestionSchema, data["suggestion"] as never);
    const rename = suggestionVector.items[7]?.item.value;
    if (rename === undefined || !("brandId" in rename) || !("newName" in rename) || !("quote" in rename)) throw new Error("向量缺少 renameBrand");
    const suggestionJson = toJson(DealUpdateSuggestionSchema, suggestionVector) as { items: Record<string, Record<string, unknown>>[] };
    const renameJson = suggestionJson.items[7]?.["renameBrand"] as Record<string, unknown>;
    expect(renameJson).toEqual({ brandId: "brand_qinghe", newName: "晴禾生活選品", quote: "品牌正式改為晴禾生活選品" });
    const applyResultVector = fromJson(DealUpdateApplyResultSchema, data["applyResult"] as never);
    expect(applyResultVector.items).toHaveLength(8);
    expect(applyResultVector.items[7]?.item?.item.case).toBe("renameBrand");
    expect(applyResultVector.items[7]?.applied).toBe(true);

    const workspace = uniqueWorkspace("ws_vector_rename_brand");
    const token = await tokenFor(workspace);
    const request = data["request"] as { text: string; clientMutationId: string };
    const deal = await createDeal(makeApp(), token, workspace, "cm_vector_rename_deal", "五店擴點");
    const app = makeApp({
      providers: createFakeProviders({
        llm: { dealUpdate: () => ({ items: [{ kind: "rename_brand", brandId: BRAND_QINGHE, newName: renameJson["newName"], quote: renameJson["quote"] }] }) },
      }),
    });
    const created = await call<{ suggestionId: string; status: string; items?: Record<string, unknown>[] }>(
      app, "POST", `/v1/deals/${deal.dealId}/update-suggestions`, { token, json: { text: request.text, clientMutationId: "cm_vector_rename_update_1" } },
    );
    expect(created.status).toBe(201);
    expect(created.body.status).toBe("DEAL_UPDATE_STATUS_PENDING");
    expect(created.body.items).toEqual([{ renameBrand: renameJson }]);
    const applyRequest = data["applyRequest"] as { mutation: Record<string, unknown> };
    const applied = await call<{ receipt: { status: string }; items: { item?: Record<string, unknown>; applied?: boolean }[] }>(
      app, "POST", `/v1/deals/${deal.dealId}/update-suggestions/${created.body.suggestionId}/apply`,
      { token, json: { mutation: { ...applyRequest.mutation, workspace_id: workspace, entity_id: created.body.suggestionId } } },
    );
    expect(applied.status).toBe(200);
    expect(applied.body.receipt.status).toBe("RECEIPT_STATUS_APPLIED");
    expect(applied.body.items[0]?.applied).toBe(true);
    expect(applied.body.items[0]?.item).toEqual({ renameBrand: renameJson });
    const brands = await call<BrandListJson>(app, "GET", "/v1/brands", { token });
    expect(brands.body.brands.find((brand) => brand.brandId === BRAND_QINGHE)?.displayName).toBe("晴禾生活選品");
    expect((await call<DealSnapshotJson>(app, "GET", `/v1/deals/${deal.dealId}`, { token })).body.deal.brandDisplayName).toBe("晴禾生活選品");
    const legacyParsed = fromJson(DealUpdateItemSchema, { futureUnknownRenameBrand: { brandId: "brand_x", newName: "新名字", quote: "q" } }, { ignoreUnknownFields: true });
    expect(legacyParsed.item.case).toBeUndefined();
  });
});


it("draft-auto-actions-and-undo：直接歸案與加入待辦後，全部復原留下使用者改過的那一件", async () => {
  const data = vector("draft-auto-actions.json");
  const expectation = data.expect as Record<string, unknown>;
  const parsedDraft = fromJson(DraftSchema, data.draft as JsonValue);
  expect(parsedDraft.assignmentStatus).toBe(DraftAssignmentStatus.SUGGESTED);
  expect(parsedDraft.autoAssignmentState).toBe(DraftAutoAssignmentState.APPLIED);
  expect(parsedDraft.autoActionsEnabled).toBe(true);
  expect(parsedDraft.todos[0]?.autoState).toBe(TodoAutoState.APPLIED);
  expect(parsedDraft.todos[1]?.autoState).toBe(TodoAutoState.MODIFIED);
  expect(expectation["applied_auto_assignment"]).toBe(DraftAutoAssignmentState.APPLIED);
  expect(expectation["undo_scope_all"]).toBe(DraftAutoUndoScope.ALL);
  expect(expectation["todo_answered"]).toBe(TodoAutoState.ANSWERED);
  const request = fromJson(UndoDraftAutoActionsSchema, data.undo_request as JsonValue);
  expect(request.scope).toBe(DraftAutoUndoScope.ALL);

  const workspace = uniqueWorkspace();
  const token = await tokenFor(workspace);
  const setupApp = makeApp();
  const deal = await createDeal(setupApp, token, workspace, "cm_vector_auto_deal", "五店擴點");
  const app = makeApp({
    providers: createFakeProviders({
      llm: { plan: { ...FIXED_DRAFT_PLAN, dealId: deal.dealId, todos: FIXED_DRAFT_PLAN.todos.slice(0, 2) } },
    }),
  });
  const created = await createDraft(app, token, "rec_qinghe_20261211");
  const first = created.todos[0]!;
  const edited = await call<ReceiptJson>(app, "POST", `/v1/todos/${first.todoId}/actions`, {
    token,
    json: {
      mutation: { workspace_id: workspace, client_mutation_id: "cm_vector_auto_edit", entity_id: first.todoId, base_revision: first.revision },
      kind: "TODO_ACTION_KIND_UPDATE_TEXT",
      text: "使用者改過的待辦",
    },
  });
  expect(edited.body.status).toBe("RECEIPT_STATUS_APPLIED");
  const undoBody = {
    ...(data.undo_request as Record<string, unknown>),
    mutation: {
      ...((data.undo_request as { mutation: Record<string, unknown> }).mutation),
      workspace_id: workspace,
      entity_id: created.draftId,
      base_revision: created.revision,
    },
  };
  const undone = await call<{ receipt: ReceiptJson; draft: DraftJson; keptTodoCount?: number }>(
    app,
    "POST",
    `/v1/drafts/${created.draftId}/auto-actions/undo`,
    { token, json: undoBody },
  );
  expect(undone.status).toBe(200);
  expect(undone.body.receipt.status).toBe("RECEIPT_STATUS_APPLIED");
  expect(undone.body.receipt.revision).toBe("2");
  expect(undone.body.keptTodoCount).toBe(1);
  expect(undone.body.draft.autoAssignmentState).toBe("DRAFT_AUTO_ASSIGNMENT_STATE_UNDONE");
  expect(undone.body.draft.todos.find((item) => item.todoId === first.todoId)).toMatchObject({
    state: "TODO_STATE_ADDED",
    text: "使用者改過的待辦",
    autoState: "TODO_AUTO_STATE_KEPT",
  });
  expect(undone.body.draft.todos.find((item) => item.todoId !== first.todoId)).toMatchObject({
    state: "TODO_STATE_SUGGESTED",
    autoState: "TODO_AUTO_STATE_UNDONE",
  });
  const vectorResult = fromJson(UndoDraftAutoActionsResultSchema, data.undo_result as JsonValue);
  expect(vectorResult.keptTodoCount).toBe(undone.body.keptTodoCount);
  expect(vectorResult.draft?.autoAssignmentState).toBe(DraftAutoAssignmentState.UNDONE);
  expect(vectorResult.draft?.todos[1]?.autoState).toBe(TodoAutoState.KEPT);

  // 同一品牌兩個既有商機：品牌歸到既有那家、整場商機留白，每件待辦各自歸到自己的商機，分不出的留著。
  const multi = fromJson(DraftSchema, data.multi_deal_draft as JsonValue);
  expect(multi.brandId).toBe("brand_qinghe");
  expect(multi.brandDisplayName).toBe("晴禾選品");
  expect(multi.brandAssignmentStatus).toBe(DraftAssignmentStatus.SUGGESTED);
  expect(multi.assignmentStatus).toBe(DraftAssignmentStatus.UNASSIGNED);
  expect(multi.todos.map((item) => [item.dealId, item.dealShortName, item.state, item.autoState])).toEqual([
    ["deal_qinghe_wudian", "五店擴點", TodoState.ADDED, TodoAutoState.APPLIED],
    ["deal_qinghe_web", "品牌官網改版", TodoState.ADDED, TodoAutoState.APPLIED],
    ["", "", TodoState.SUGGESTED, TodoAutoState.UNSPECIFIED],
  ]);
  const brandOnly = fromJson(DraftSchema, data.brand_only_draft as JsonValue);
  expect(brandOnly.brandId).toBe("brand_qinghe");
  expect(brandOnly.brandDisplayName).toBe("晴禾選品");
  expect(brandOnly.brandAssignmentStatus).toBe(DraftAssignmentStatus.SUGGESTED);
  expect(brandOnly.assignmentStatus).toBe(DraftAssignmentStatus.UNASSIGNED);
  expect(brandOnly.todos[0]?.state).toBe(TodoState.SUGGESTED);
  const assignRequest = fromJson(AssignDraftTodoDealSchema, data.assign_request as JsonValue);
  expect(assignRequest.todoId).toBe("todo_qinghe_20261211_1");
  expect(assignRequest.dealId).toBe("deal_qinghe_web");
  const assignResult = fromJson(AssignDraftTodoDealResultSchema, data.assign_result as JsonValue);
  expect(assignResult.receipt?.status).toBe(ReceiptStatus.APPLIED);
  expect(assignResult.draft?.todos[0]?.autoState).toBe(TodoAutoState.ANSWERED);
  expect(assignResult.draft?.todos[0]?.dealShortName).toBe("品牌官網改版");
});


it("deal-direct-record-and-undo：直接記推進、階段與成交日後可復原，舊版仍看得到與復原", () => {
  const data = vector("deal-direct-record.json");
  const expectation = data.expect as Record<string, unknown>;
  const draft = fromJson(DraftSchema, data.draft as JsonValue);
  expect(draft.autoActionsEnabled).toBe(true);
  expect(draft.autoActions.map((action) => action.kind)).toEqual([
    DraftAutoActionKind.PROGRESS,
    DraftAutoActionKind.STAGE,
    DraftAutoActionKind.EXPECTED_CLOSE,
  ]);
  expect(draft.autoActions[0]?.state).toBe(DraftAutoState.APPLIED);
  expect(expectation["progress_auto_applied"]).toBe(DraftAutoState.APPLIED);
  expect(expectation["progress_auto_undone"]).toBe(DraftAutoState.UNDONE);
  expect(expectation["scope_progress"]).toBe(DraftAutoUndoScope.PROGRESS);
  expect(expectation["scope_stage"]).toBe(DraftAutoUndoScope.STAGE);
  expect(expectation["scope_expected_close"]).toBe(DraftAutoUndoScope.EXPECTED_CLOSE);

  const legacy = fromJson(DraftSchema, data.legacy_draft as JsonValue, { ignoreUnknownFields: true });
  expect(legacy.autoActionsEnabled).toBe(false);
  expect(legacy.autoActions).toEqual([]);
  const snapshot = fromJson(DealSnapshotSchema, data.snapshot as JsonValue);
  expect(snapshot.autoActions.map((action) => action.kind)).toEqual([
    DraftAutoActionKind.PROGRESS,
    DraftAutoActionKind.STAGE,
    DraftAutoActionKind.EXPECTED_CLOSE,
  ]);
  expect(snapshot.progress?.candidates[0]?.autoState).toBe(DraftAutoState.APPLIED);
  expect(snapshot.progress?.candidates[0]?.state).toBe(2);
  expect(expectation["old_app_progress_state"]).toBe("DEAL_PROGRESS_CANDIDATE_STATE_CONFIRMED");
  const request = fromJson(UndoDraftAutoActionsSchema, data.undo_request as JsonValue);
  expect(request.scope).toBe(DraftAutoUndoScope.PROGRESS);
  expect(request.itemId).toBe("signing_date");
  const result = fromJson(UndoDraftAutoActionsResultSchema, data.undo_result as JsonValue);
  expect(result.receipt?.status).toBe(ReceiptStatus.APPLIED);
  expect(result.draft?.autoActions[0]?.state).toBe(DraftAutoState.UNDONE);
  expect(result.progress?.candidates[0]?.autoState).toBe(DraftAutoState.UNDONE);
  expect(result.keptCount).toBe(0);
  const roundTrip = fromJson(UndoDraftAutoActionsResultSchema, toJson(UndoDraftAutoActionsResultSchema, result) as JsonValue);
  expect(equals(UndoDraftAutoActionsResultSchema, result, roundTrip)).toBe(true);
});
