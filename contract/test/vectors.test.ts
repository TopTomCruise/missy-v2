import { test } from "node:test";
import assert from "node:assert/strict";
import { readFileSync, readdirSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";
import { create, equals, fromJson, toJson, type JsonValue } from "@bufbuild/protobuf";

import { ChatTodoChangeDueSchema, ChatTurnEventSchema } from "../gen/ts/missy/v2/chat_pb.js";
import { MorningBriefActionSchema, MorningBriefItemSchema, MorningBriefSchema } from "../gen/ts/missy/v2/brief_pb.js";
import { ReceiptSchema, ReceiptStatus, UndoWindowSchema } from "../gen/ts/missy/v2/mutation_pb.js";
import {
  AttachmentState,
  FieldOwner,
  LetterChannel,
  LetterEditSchema,
  LetterField,
  LetterParagraphSchema,
  LetterSchema,
} from "../gen/ts/missy/v2/letter_pb.js";
import { SuggestionOrigin, SuggestionSchema, SuggestionState } from "../gen/ts/missy/v2/suggestion_pb.js";
import { SuppressionReason } from "../gen/ts/missy/v2/card_pb.js";
import { CreateTodoRequestSchema, TodoActionKind, TodoActionSchema, TodoCardSchema, TodoDueSource, TodoDueState, TodoState } from "../gen/ts/missy/v2/todo_pb.js";
import {
  BrandFactSourceKind,
  BrandFactSchema,
  BrandFactState,
  PendingAnswerKind,
  PendingAnswerSchema,
  PendingQuestionSchema,
  PendingQuestionSuppressionSchema,
  PendingStatus,
} from "../gen/ts/missy/v2/pending_pb.js";
import { SummaryPointSchema } from "../gen/ts/missy/v2/summarization_pb.js";
import { FacetEvidenceSchema } from "../gen/ts/missy/v2/meddic_pb.js";
import { ConsentRecordSchema } from "../gen/ts/missy/v2/consent_pb.js";
import {
  LocalSourceRefSchema,
  SourceAvailability,
  SourceAvailabilitySchema,
} from "../gen/ts/missy/v2/local_source_pb.js";
import { DraftAutoAssignmentState, DraftSchema } from "../gen/ts/missy/v2/draft_pb.js";
import { DraftAutoActionKind } from "../gen/ts/missy/v2/auto_action_pb.js";
import { DraftAutoState } from "../gen/ts/missy/v2/auto_state_pb.js";
import { TodoAutoState } from "../gen/ts/missy/v2/todo_pb.js";
import { AssignDraftTodoDealResultSchema, AssignDraftTodoDealSchema, DraftAutoUndoScope, UndoDraftAutoActionsResultSchema, UndoDraftAutoActionsSchema } from "../gen/ts/missy/v2/draft_auto_pb.js";
import {
  DealSchema,
  DealSnapshotSchema,
  DraftAssignmentSource,
  DraftAssignmentStatus,
  DraftAssignmentTarget,
  WorkspaceDealsSchema,
} from "../gen/ts/missy/v2/deal_pb.js";
import {
  AssignDraftBrandSchema,
  BrandAssignmentResultSchema,
  BrandAssignmentTarget,
  BrandListSchema,
  BrandSchema,
  CreateBrandRequestSchema,
} from "../gen/ts/missy/v2/brand_pb.js";
import { CreateDraftRequestSchema, DraftSource } from "../gen/ts/missy/v2/draft_request_pb.js";
import { RememberedTermsSchema } from "../gen/ts/missy/v2/terminology_pb.js";
import { SegmentUploadResponseSchema, TranscriptSegmentSchema } from "../gen/ts/missy/v2/transcription_pb.js";
import {
  ApplyDealUpdateRequestSchema,
  CreateDealUpdateRequestSchema,
  DealUpdateAddTodoSchema,
  DealUpdateAnswerPendingSchema,
  DealUpdateApplyResultSchema,
  DealUpdateApplySkipReason,
  DealUpdateItemSchema,
  DealUpdateRenameBrandSchema,
  DealUpdateSetExpectedCloseSchema,
  DealUpdateSetProgressSchema,
  DealUpdateStatus,
  DealUpdateStatusSchema,
  DealUpdateSuggestionSchema,
  DealUpdateUpdateTodoSchema,
} from "../gen/ts/missy/v2/deal_update_pb.js";
import {
  ConnectGmailRequestSchema,
  GmailConnectionSchema,
  GmailConnectionState,
} from "../gen/ts/missy/v2/gmail_pb.js";
import {
  CallJudgementResponseSchema,
  CallJudgementResult,
  CallJudgementResultSchema,
} from "../gen/ts/missy/v2/call_judgement_pb.js";
import {
  CalendarEventJudgementRequestSchema,
  CalendarEventJudgementResponseSchema,
  CalendarEventJudgementResultSchema,
  CalendarEventVerdict,
  CalendarEventVerdictSchema,
} from "../gen/ts/missy/v2/calendar_event_judgement_pb.js";
import { PushDoorbellSchema } from "../gen/ts/missy/v2/push_pb.js";

/**
 * proto JSON 的列舉是全名（DRAFT_ASSIGNMENT_TARGET_EXISTING_DEAL），
 * 產生的 TypeScript 列舉是短名（EXISTING_DEAL）；去掉前綴再查，認不得就讓測試紅。
 */
function fromEnum(enumType: Record<string, string | number>, name: unknown, prefix: string): number | undefined {
  if (typeof name !== "string" || !name.startsWith(prefix)) return undefined;
  const value = enumType[name.slice(prefix.length)];
  return typeof value === "number" ? value : undefined;
}

const VECTOR_DIR = join(dirname(fileURLToPath(import.meta.url)), "..", "..", "vectors");
const files = readdirSync(VECTOR_DIR).filter((file) => file.endsWith(".json")).sort();
const read = (file: string) => JSON.parse(readFileSync(join(VECTOR_DIR, file), "utf8"));

test("對話串流向量的每個事件都讀得進契約", () => {
  const vector = read("chat-turn-events.json");
  const kinds = (body: string) =>
    body
      .split("\n\n")
      .filter((block) => block !== "")
      .map((block) => fromJson(ChatTurnEventSchema, JSON.parse(block.slice("data: ".length)) as JsonValue).event.case);

  assert.deepEqual(kinds(vector.success.body), ["progress", "response"]);
  assert.deepEqual(kinds(vector.failure.body), ["progress", "failure"]);
  assert.deepEqual(kinds(vector.cut_off.body), ["progress"]);
});

test("向量檔都有 name 與 note，且名稱不重複", () => {
  assert.ok(files.length >= 4, "至少要有四個必要情境");
  const names = new Set<string>();
  for (const file of files) {
    const vector = read(file);
    assert.equal(typeof vector.name, "string", `${file} 少了 name`);
    assert.ok(vector.name.length > 0, `${file} 的 name 是空的`);
    assert.equal(typeof vector.note, "string", `${file} 少了 note（雲端與 Android 都靠它理解情境）`);
    assert.ok(!names.has(vector.name), `${file} 的 name 重複：${vector.name}`);
    names.add(vector.name);
  }
});

test("會後草稿請求用結構化行，空 brand_id 代表尚未指定品牌", () => {
  const vector = read("draft-request-transcript-lines.json");
  const request = fromJson(CreateDraftRequestSchema, vector.request);

  assert.equal(request.brandId, "");
  assert.equal(request.transcript.length, vector.expect.line_count);
  assert.equal(request.transcript[0]?.speakerLabel, vector.expect.first_speaker);
  assert.equal(request.transcript[0]?.startMs, BigInt(vector.expect.first_start_ms));
  assert.equal(request.startedAt?.seconds, 1796968800n);
  assert.equal(request.timezone, vector.expect.timezone);
  assert.equal(request.durationMs, BigInt(vector.expect.duration_ms));
  assert.equal(request.segmentCount, vector.expect.segment_count);
  assert.equal(request.missingRanges.length, vector.expect.missing_range_count);
  assert.equal(request.brandId.length === 0, vector.expect.brand_id_empty_means_derived);

  const roundTrip = fromJson(CreateDraftRequestSchema, toJson(CreateDraftRequestSchema, request) as JsonValue);
  assert.ok(equals(CreateDraftRequestSchema, request, roundTrip));
  assert.deepEqual(
    Object.keys(toJson(CreateDraftRequestSchema, request) as Record<string, unknown>).sort(),
    ["durationMs", "missingRanges", "segmentCount", "startedAt", "timezone", "transcript"],
  );
});

test("草稿來源是新增的可選欄位：舊手機不帶，其餘欄位逐位元不變", () => {
  const vector = read("draft-source.json");
  const expect = vector.expect as Record<string, unknown>;
  const parse = (json: unknown) => fromJson(CreateDraftRequestSchema, json as JsonValue);
  const legacy = parse(vector.request);
  const legacyJson = toJson(CreateDraftRequestSchema, legacy) as Record<string, unknown>;
  assert.equal(legacy.source, fromEnum(DraftSource, expect["legacy_source"], "DRAFT_SOURCE_"));
  assert.equal("source" in legacyJson, expect["legacy_json_has_source_key"], "未指定時不送 source，舊手機的請求形狀不變");

  const phoneJson = toJson(CreateDraftRequestSchema, parse({ ...(vector.request as object), ...(vector.request_extra as object) })) as Record<
    string,
    unknown
  >;
  assert.equal(phoneJson["source"], "DRAFT_SOURCE_PHONE_CALL");
  // 來源只多一個欄位：其他欄位原封不動，草稿結構與欄位不受影響。
  const withoutSource = { ...phoneJson };
  delete withoutSource["source"];
  assert.deepEqual(withoutSource, legacyJson);

  const sentences = expect["sentences"] as readonly { source: string; kind: string; same_as_today: boolean; sentence: string }[];
  const seen = new Set<number>();
  for (const entry of sentences) {
    const value = fromEnum(DraftSource, entry.source, "DRAFT_SOURCE_");
    assert.ok(typeof value === "number", `${entry.source} 不是契約裡的來源`);
    assert.ok(!seen.has(value), `來源重複：${entry.source}`);
    seen.add(value);
    const request = create(CreateDraftRequestSchema, { source: value });
    assert.equal(request.source, value);
  }
  assert.equal(seen.size, Object.keys(DraftSource).length / 2, "每一種來源都要有一條");
});

test("會後草稿的已記住詞與詞彙建議：新增可選欄位，舊請求與舊回應形狀不變", () => {
  const vector = read("terminology-suggestions.json");
  const request = fromJson(CreateDraftRequestSchema, vector.request);
  const expectRequest = vector.expect_request as Record<string, unknown>;
  assert.equal(request.rememberedTerms.length, expectRequest["remembered_terms_count"]);
  assert.equal(request.rememberedTerms[0], expectRequest["first_remembered_term"]);
  const requestJson = toJson(CreateDraftRequestSchema, request) as Record<string, unknown>;
  assert.deepEqual(requestJson["rememberedTerms"], ["晴禾選品", "果嶺會員卡"]);
  const legacyRequest = fromJson(CreateDraftRequestSchema, vector.legacy_request);
  assert.equal(legacyRequest.rememberedTerms.length, 0);
  const legacyRequestJson = toJson(CreateDraftRequestSchema, legacyRequest) as Record<string, unknown>;
  assert.equal("rememberedTerms" in legacyRequestJson, expectRequest["legacy_json_has_remembered_terms"]);
  const roundTrip = fromJson(CreateDraftRequestSchema, requestJson as JsonValue);
  assert.ok(equals(CreateDraftRequestSchema, request, roundTrip));

  const response = fromJson(DraftSchema, vector.response);
  const expectResponse = vector.expect_response as Record<string, unknown>;
  assert.equal(response.terminologySuggestions.length, expectResponse["suggestion_count"]);
  assert.equal(response.terminologySuggestions[0]?.term, expectResponse["first_term"]);
  assert.equal(response.terminologySuggestions[0]?.heardAs, expectResponse["first_heard_as"]);
  assert.equal(response.terminologySuggestions[0]?.line, expectResponse["first_line"]);
  const responseJson = toJson(DraftSchema, response) as JsonValue;
  const responseRoundTrip = fromJson(DraftSchema, responseJson);
  assert.ok(equals(DraftSchema, response, responseRoundTrip));

  // 舊版草稿 JSON（沒有新欄位）照樣讀得進來，序列化時也不會多出新欄位。
  const legacyResponse = fromJson(DraftSchema, vector.legacy_response);
  assert.equal(legacyResponse.terminologySuggestions.length, 0);
  const legacyResponseJson = toJson(DraftSchema, legacyResponse) as Record<string, unknown>;
  assert.equal(
    "terminologySuggestions" in legacyResponseJson,
    expectResponse["legacy_json_has_terminology_suggestions"],
  );
  // 新回應只多 terminologySuggestions，其他欄位與舊回應完全相同。
  const withoutSuggestions = { ...(responseJson as Record<string, unknown>) };
  delete withoutSuggestions["terminologySuggestions"];
  assert.deepEqual(withoutSuggestions, legacyResponseJson);
});

test("同一個 client_mutation_id 重放得到同一張回執", () => {
  const vector = read("mutation-replay.json");
  const edit = fromJson(LetterEditSchema, vector.letter_edit);
  const first = fromJson(ReceiptSchema, vector.first_receipt);
  const replay = fromJson(ReceiptSchema, vector.replayed_receipt);

  assert.equal(edit.mutation?.clientMutationId, first.mutation?.clientMutationId);
  assert.equal(edit.mutation?.entityId, first.mutation?.entityId);
  assert.equal(edit.mutation?.baseRevision, 4n);
  assert.equal(edit.field, LetterField.SUBJECT);
  assert.equal(edit.mutation?.workspaceId, "ws_qinghe");
  assert.equal(first.status, ReceiptStatus.APPLIED);
  assert.equal(first.revision, BigInt(vector.expect.revision));
  assert.ok(equals(ReceiptSchema, first, replay), "重放必須回傳原封不動的回執");
});

test("人改過主旨後，AI 新版只成建議", () => {
  const vector = read("subject-human-wins.json");
  const letter = fromJson(LetterSchema, vector.letter);
  const suggestion = fromJson(SuggestionSchema, vector.ai_suggestion);

  assert.equal(letter.channel, LetterChannel.EMAIL);
  assert.equal(letter.subject, vector.expect.human_subject, "主旨必須維持人的版本");
  const ownership = letter.ownership.find((item) => item.field === LetterField.SUBJECT);
  assert.equal(ownership?.owner, FieldOwner.HUMAN, "人碰過的欄位歸人");
  assert.equal(suggestion.field, LetterField.SUBJECT);
  assert.equal(suggestion.state, SuggestionState.PENDING);
  assert.equal(suggestion.origin, SuggestionOrigin.AGENT_PROACTIVE);
  assert.ok(suggestion.baseRevision < letter.revision, "建議是照舊版產生的");
  assert.notEqual(suggestion.proposedText, letter.subject, "AI 新版不能直接變成主旨");
});

test("人移除的附件不會被 AI 復活", () => {
  const vector = read("attachments-no-resurrection.json");
  const letter = fromJson(LetterSchema, vector.letter);
  const proposal = fromJson(SuggestionSchema, vector.ai_proposal);

  const removed = letter.attachments.find(
    (item) => item.attachmentId === vector.expect.removed_attachment_id,
  );
  assert.equal(removed?.state, AttachmentState.REMOVED_BY_HUMAN, "移除後要留 tombstone");
  assert.equal(vector.mutations.length, 0, "AI 只能建議，不能直接寫附件");
  assert.ok(
    proposal.proposedAttachments.some((item) => item.attachmentId === vector.expect.removed_attachment_id),
    "AI 可以提議，但只能是建議",
  );
  assert.ok(
    !letter.attachments.some((item) => item.attachmentId === vector.expect.ai_only_attachment_id),
    "AI 新增的附件不能直接進信稿",
  );
});

test("4 秒內刪卡再復原，雲端收不到刪除", () => {
  const vector = read("undo-window.json");
  const window = fromJson(UndoWindowSchema, vector.undo_window);
  const action = fromJson(TodoActionSchema, vector.action);

  assert.equal(window.windowMs, 4000);
  assert.equal(action.kind, TodoActionKind.REMOVE);
  assert.equal(action.removalReason, SuppressionReason.TOO_EARLY);
  assert.ok(vector.undone_after_ms < window.windowMs, "復原發生在視窗內");
  assert.deepEqual(vector.sent_mutations, [], "復原後不該有任何變更送出");
  assert.deepEqual(vector.expect.cloud_received, []);
  assert.equal(vector.expect.suppression_created, false);
});

test("一筆待查只補一次，三個畫面共用同一筆品牌事實", () => {
  const vector = read("pending-answer-one-source.json");
  const answer = fromJson(PendingAnswerSchema, vector.answer);
  const fact = fromJson(BrandFactSchema, vector.brand_fact);
  const point = fromJson(SummaryPointSchema, vector.summary_point);
  const evidence = fromJson(FacetEvidenceSchema, vector.facet_evidence);
  const paragraph = fromJson(LetterParagraphSchema, vector.letter_paragraph);

  assert.equal(answer.kind, PendingAnswerKind.TEXT);
  assert.equal(fact.text, answer.text);
  assert.equal(fact.pendingId, answer.pendingId);
  for (const surface of [point.pendingId, evidence.pendingId, paragraph.pendingId]) {
    assert.equal(surface, answer.pendingId, "摘要、MEDDIC、信稿都指向同一筆待查");
  }
});

test("未知列舉值會被擋下，不在兩端各自猜", () => {
  const vector = read("subject-human-wins.json");
  assert.throws(
    () => fromJson(SuggestionSchema, { ...vector.ai_suggestion, state: "SUGGESTION_STATE_FROM_THE_FUTURE" }),
    /enum/,
  );
});

test("同意紀錄是 workspace 層級，不記裝置也不存告知內容", () => {
  const vector = read("consent-workspace-scope.json");
  const consent = fromJson(ConsentRecordSchema, vector.consent);

  assert.equal(consent.workspaceId, "ws_qinghe");
  assert.equal(consent.noticeVersion, 3);
  assert.ok(consent.acceptedAt, "同意時間是必要欄位");
  assert.equal("deviceId" in consent, false, "存 workspace 就不該再帶 device_id");
  assert.equal("noticeText" in consent, false, "告知內容不進雲端");
  assert.equal(vector.expect.scope, "workspace");
});

test("換手機後保留摘要與 MEDDIC 的短摘錄，但不假裝能播放", () => {
  const vector = read("other-device-excerpt.json");
  const ref = fromJson(LocalSourceRefSchema, vector.source_ref);
  const point = fromJson(SummaryPointSchema, vector.summary_point);
  const evidence = fromJson(FacetEvidenceSchema, vector.facet_evidence);

  assert.equal(ref.excerpt, "總部這邊就能簽", "短摘錄要留著，換手機才看得到當時那句");
  assert.equal(point.sourceRef?.excerpt, ref.excerpt);
  assert.equal(evidence.sourceRefs[0]?.excerpt, ref.excerpt);
  const availability = SourceAvailabilitySchema.values.find((value) => value.name === vector.availability);
  assert.equal(availability?.number, SourceAvailability.OTHER_DEVICE);
  assert.equal(vector.expect.audio_playable, false);
  assert.equal(vector.expect.full_transcript_available, false);
});

test("「不用再問」只抑制同品牌同題，不記負面事實", () => {
  const vector = read("never-ask-again.json");
  const question = fromJson(PendingQuestionSchema, vector.question);
  const answer = fromJson(PendingAnswerSchema, vector.answer);
  const answered = fromJson(PendingQuestionSchema, vector.answered_question);
  const suppression = fromJson(PendingQuestionSuppressionSchema, vector.suppression);
  const sameBrand = fromJson(DraftSchema, vector.next_meeting_same_brand);
  const otherBrand = fromJson(DraftSchema, vector.next_meeting_other_brand);

  assert.equal(question.questionKey, "budget_owner");
  assert.equal(answer.kind, PendingAnswerKind.NEVER_ASK_AGAIN);
  assert.equal(answered.status, PendingStatus.NEVER_ASK_AGAIN);
  assert.equal(suppression.brandId, "brand_qinghe");
  assert.equal(suppression.questionKey, question.questionKey);
  assert.ok(
    !sameBrand.pending.some((item) => item.questionKey === question.questionKey),
    "同品牌同題不該再成為待查",
  );
  assert.ok(
    sameBrand.pending.some((item) => item.questionKey === "quant_target"),
    "同品牌其他題照常問",
  );
  assert.ok(
    otherBrand.pending.some((item) => item.questionKey === question.questionKey),
    "其他品牌同題照常問",
  );
  assert.equal(vector.expect.negative_brand_fact, false);
});

test("只有日期的期限，序列化後不帶時刻", () => {
  const vector = read("todo-date-only.json");
  const todo = fromJson(TodoCardSchema, vector.todo);

  assert.equal(todo.due?.state, TodoDueState.FIXED);
  assert.equal(todo.due?.dueDate, "2026-12-14");
  assert.equal(todo.due?.dueAt, undefined, "只有日期時 due_at 不能有值");

  const json = toJson(TodoCardSchema, todo) as unknown as { due?: Record<string, unknown> };
  assert.equal(json.due?.dueDate, "2026-12-14");
  assert.equal("dueAt" in (json.due ?? {}), false, "序列化後不能冒出 dueAt");
  assert.equal(JSON.stringify(json).includes("09:00"), false, "不能硬塞早上九點");
  assert.equal(vector.expect.reminder_time_in_contract, false);
});

test("reminder_title 是新增可選欄位；舊版 App 忽略不認得的欄位", () => {
  const vector = read("todo-reminder-title.json");
  const expectation = vector.expect as Record<string, unknown>;
  const todo = fromJson(TodoCardSchema, vector.todo);

  assert.equal(todo.reminderTitle, "整理 POS 欄位對照表");
  assert.equal(todo.state, TodoState.ADDED);
  // 新動作 COMPLETE 是欄位尾端新增的列舉值；雲端狀態是 DONE，不寫 Suppression。
  assert.equal(TodoActionKind.COMPLETE, expectation.complete_kind);
  assert.equal(TodoActionKind.UPDATE_TEXT, expectation.update_text_kind);
  const textAction = fromJson(TodoActionSchema, {
    mutation: { workspace_id: "ws_qinghe", client_mutation_id: "cm_text", entity_id: "todo_qinghe_2", base_revision: "2" },
    kind: "TODO_ACTION_KIND_UPDATE_TEXT",
    text: "整理 POS 欄位對照表寄給林經理與倉管主管",
  });
  assert.equal(textAction.kind, TodoActionKind.UPDATE_TEXT);
  assert.equal(textAction.text, "整理 POS 欄位對照表寄給林經理與倉管主管");
  assert.equal(expectation.complete_cloud_state, "TODO_STATE_DONE");
  assert.equal(expectation.suppression_on_complete, false);

  // 舊 APK 會遇到它不認得的欄位：必須可以忽略，而不是整包失敗。
  const withUnknown = { ...(vector.todo as Record<string, unknown>), future_additive_field: "x" };
  const parsed = fromJson(TodoCardSchema, withUnknown, { ignoreUnknownFields: true });
  assert.ok(equals(TodoCardSchema, todo, parsed), "不認得的欄位不能改變已知欄位");
  assert.equal(expectation.unknown_field_ignored, true);

  const json = toJson(TodoCardSchema, todo) as unknown as Record<string, unknown>;
  assert.equal(json["reminderTitle"], "整理 POS 欄位對照表");
});

test("記住的詞只存在手機，上傳時用標頭帶進 context.terms", () => {
  const vector = read("remembered-terms-context.json");
  const terms = fromJson(RememberedTermsSchema, { terms: vector.terms });
  const request = vector.stt_request as {
    language_hints: string[];
    enable_language_identification: boolean;
    enable_speaker_diarization: boolean;
    context: { terms: string[] };
  };

  // 標頭是 base64url(JSON)，內容就是 RememberedTerms；雲端沒有 workspace_id 或時間戳可存。
  const header = vector.header as { name: string; encoding: string; max_bytes: number };
  assert.equal(header.name, "x-remembered-terms");
  assert.equal(header.encoding, "base64url(JSON)");
  assert.equal(header.max_bytes, 8192, "標頭值（base64url 後）上限 8 KB");
  const encoded = Buffer.from(JSON.stringify(toJson(RememberedTermsSchema, terms)), "utf8").toString("base64url");
  assert.ok(Buffer.byteLength(encoded, "utf8") <= header.max_bytes);
  const decoded = fromJson(RememberedTermsSchema, JSON.parse(Buffer.from(encoded, "base64url").toString("utf8")));
  assert.deepEqual(
    decoded.terms.map((term) => term.replacement),
    vector.expect.context_terms,
    "送 Soniox 的提示是正確的詞",
  );
  for (const term of terms.terms) {
    assert.deepEqual(Object.keys(term).sort(), ["$typeName", "original", "replacement"]);
  }
  assert.deepEqual(request.context.terms, vector.expect.context_terms);
  assert.deepEqual(request.language_hints, ["zh", "en"]);
  assert.equal(request.enable_language_identification, true);
  assert.equal(request.enable_speaker_diarization, true);
  assert.equal(vector.expect.cloud_stores_terms, false, "雲端不另存詞彙清單");
  assert.equal(vector.expect.logs_include_terms, false, "日誌不印詞彙內容");
});

test("登出所有裝置：端點、成功碼與失效登入的錯誤碼固定，重送不多撤一次", () => {
  const vector = read("session-logout-all.json");
  const endpoint = vector.endpoint as Record<string, unknown>;
  const sessionError = vector.session_error as Record<string, unknown>;
  const generation = vector.generation as Record<string, unknown>;

  // 手機的按鈕直接打這條路；改路徑或方法就是跨端破壞，必須先動這份向量。
  assert.deepEqual(Object.keys(endpoint).sort(), ["auth", "method", "path", "success_body", "success_status"]);
  assert.equal(endpoint.method, "POST");
  assert.equal(endpoint.path, "/v1/session/logout-all");
  assert.equal(endpoint.auth, "bearer_session", "登出所有裝置要帶自己的登入，才知道撤銷哪個帳號");
  assert.equal(endpoint.success_status, 204);
  assert.equal(endpoint.success_body, null, "204 沒有本文；新世代不回給手機");

  // 已撤銷的登入跟過期走同一條路：手機只認 code，不解析訊息文字。
  assert.deepEqual(Object.keys(sessionError).sort(), ["code", "renew_header", "status"]);
  assert.equal(sessionError.status, 401);
  assert.equal(sessionError.code, "unauthorized", "舊版手機沒有新錯誤碼的分支，撤回沿用既有的 unauthorized");
  assert.equal(sessionError.renew_header, null, "失效的登入拿不到新登入");

  // 舊 token 沒有世代欄位＝0：升級不會把所有登入一起登出。
  assert.deepEqual(Object.keys(generation).sort(), ["absent_means", "bump_on_success", "replay_bumps_again"]);
  assert.equal(generation.absent_means, 0);
  assert.equal(generation.bump_on_success, 1);
  assert.equal(generation.replay_bumps_again, false, "重送不得撤銷後來的登入");
  assert.equal(vector.scope, "workspace", "A 帳號登出所有裝置不影響 B 帳號");
});

test("講者分段只在回應裡：時間碼換成整場毫秒，雲端不存", () => {
  const vector = read("transcript-speaker-segments.json");
  const offset = Number(vector.segment_offset_ms);
  const segments = (vector.expected_segments as Record<string, unknown>[]).map((segment) =>
    fromJson(TranscriptSegmentSchema, segment as unknown as JsonValue),
  );

  assert.equal(segments.length, 2, "同一講者連續的 token 合成一段");
  assert.equal(segments[0]?.speakerLabel, "講者 1");
  assert.equal(segments[1]?.speakerLabel, "講者 2");
  for (const segment of segments) {
    assert.ok(Number(segment.startMs) >= offset, "時間碼是整場錄音的毫秒，不是這段音檔的相對時間");
    assert.ok(segment.endMs > segment.startMs);
    assert.deepEqual(Object.keys(toJson(TranscriptSegmentSchema, segment) as Record<string, unknown>).sort(), [
      "endMs",
      "speakerLabel",
      "startMs",
      "text",
    ]);
  }
  // 回應封裝的 repeated 欄位：手機可直接用 SegmentUploadResponse 解碼。
  const response = fromJson(SegmentUploadResponseSchema, {
    text: "我們先用POS。好，下週再對。",
    segments: vector.expected_segments as JsonValue,
  });
  assert.equal(response.segments.length, 2);
  assert.equal(response.segments[1]?.speakerLabel, "講者 2");
  assert.equal(vector.expect.response_only, true);
  assert.equal(vector.expect.stored_in_cloud, false);
  assert.equal(vector.expect.logs_include_text, false);
});

test("案子是新增可選欄位：升級後舊草稿歸到預設案並標已確認，舊版 App 忽略不認得的欄位", () => {
  const vector = read("deal-default-upgrade.json");
  const expectation = vector.expect as Record<string, unknown>;

  const draft = fromJson(DraftSchema, vector.draft);
  assert.equal(draft.dealId, expectation["deal_id"]);
  assert.equal(draft.assignmentStatus, DraftAssignmentStatus.CONFIRMED);
  assert.equal(DraftAssignmentStatus.UNASSIGNED, expectation["assignment_status_unassigned"]);
  assert.equal(draft.dealShortName, "晴禾選品");
  assert.equal(expectation["unknown_fields_ignored"], true);

  // 舊 APK 會遇到它不認得的欄位：必須可以忽略，而不是整包失敗。
  const withUnknown = {
    ...(vector.draft as Record<string, unknown>),
    ...(vector.unknown_field as Record<string, unknown>),
  } as JsonValue;
  const parsed = fromJson(DraftSchema, withUnknown, { ignoreUnknownFields: true });
  assert.ok(equals(DraftSchema, draft, parsed), "不認得的欄位不能改變已知欄位");

  const json = toJson(DraftSchema, draft) as unknown as Record<string, unknown>;
  assert.equal(json["dealId"], expectation["deal_id"]);
  assert.equal(json["assignmentStatus"], expectation["assignment_status"]);
});

test("案子歸案與復原是同一組指令：改選、反向改選、落後版本拿 CONFLICT", () => {
  const vector = read("deal-assignment-undo.json");
  const expectation = vector.expect as Record<string, unknown>;

  // 列舉的數字是線路契約的一部分：兩端不能各自編號。
  assert.equal(fromEnum(DraftAssignmentTarget, vector.assign.target, "DRAFT_ASSIGNMENT_TARGET_"), DraftAssignmentTarget.EXISTING_DEAL);
  assert.equal(fromEnum(DraftAssignmentTarget, vector.undo.target, "DRAFT_ASSIGNMENT_TARGET_"), DraftAssignmentTarget.EXISTING_DEAL);
  assert.equal(fromEnum(DraftAssignmentTarget, vector.stale.target, "DRAFT_ASSIGNMENT_TARGET_"), DraftAssignmentTarget.NEW_DEAL);
  assert.equal(
    fromEnum(DraftAssignmentStatus, expectation["draft_assignment_status_after_assign"], "DRAFT_ASSIGNMENT_STATUS_"),
    DraftAssignmentStatus.CONFIRMED,
  );
  assert.equal(expectation["items_move_together"], true);
  assert.equal(vector.undo_window_ms, 4000);

  // 反向改選的 base_revision 就是改選回執給的版本：手機拿著回執就能送復原。
  const assign = vector.assign as { mutation: { base_revision: string } };
  const undo = vector.undo as { mutation: { base_revision: string } };
  assert.equal(String(Number(assign.mutation.base_revision) + 1), expectation["assign_revision"]);
  assert.equal(undo.mutation.base_revision, expectation["assign_revision"]);
});

test("連接 Gmail：同一 Google 帳號才准接、三態固定、撤銷後重送一致，權杖永不進回應", () => {
  const vector = read("gmail-connection.json");
  const endpoints = vector.endpoints as Record<string, Record<string, unknown>>;

  // 手機的按鈕與設定頁直接打這三條；改路徑或方法就是跨端破壞，必須先動這份向量。
  const methods = { status: "GET", connect: "POST", disconnect: "DELETE" } as const;
  for (const [name, method] of Object.entries(methods)) {
    const endpoint = endpoints[name];
    assert.ok(endpoint, `缺少 ${name} 端點`);
    assert.deepEqual(Object.keys(endpoint).sort(), ["auth", "method", "path", "success_status"]);
    assert.equal(endpoint.method, method);
    assert.equal(endpoint.path, "/v1/gmail/connection");
    assert.equal(endpoint.auth, "bearer_session", "連接與狀態都綁登入的 workspace");
    assert.equal(endpoint.success_status, 200, "三種狀態都是 200；已過期也要回得出帳號資訊");
  }

  // 已授權的讀信 scope 只有一個；少了它就連不起來（使用者取消勾選）。
  assert.equal(vector.scope, "https://www.googleapis.com/auth/gmail.readonly");
  const states = vector.states as Record<string, string>;
  const wireName = (state: GmailConnectionState): string =>
    String((toJson(GmailConnectionSchema, create(GmailConnectionSchema, { state })) as Record<string, unknown>)["state"]);
  assert.equal(states.not_connected, wireName(GmailConnectionState.NOT_CONNECTED));
  assert.equal(states.connected, wireName(GmailConnectionState.CONNECTED));
  assert.equal(states.expired, wireName(GmailConnectionState.EXPIRED));
  assert.equal(vector.missing_read_scope_means, states.not_connected, "取消讀信權限等於未連接");

  // 狀態只帶四樣東西：狀態、帳號、scope、連接時間。任何權杖都不在契約裡。
  const status = toJson(
    GmailConnectionSchema,
    create(GmailConnectionSchema, {
      state: GmailConnectionState.CONNECTED,
      googleAccountEmail: "tom@qinghe.example",
      scopes: ["https://www.googleapis.com/auth/gmail.readonly"],
      connectedAt: { seconds: 1_766_000_000n, nanos: 0 },
    }),
  ) as Record<string, unknown>;
  assert.deepEqual(Object.keys(status).sort(), ["connectedAt", "googleAccountEmail", "scopes", "state"]);
  assert.equal(status.state, states.connected);

  // 手機送上來的只有這兩個欄位；授權碼本身不是可回放的憑證（一個只能用一次）。
  const request = fromJson(ConnectGmailRequestSchema, { clientMutationId: "cm_gmail_1", serverAuthCode: "code-1" });
  assert.deepEqual(
    Object.keys(toJson(ConnectGmailRequestSchema, request) as Record<string, unknown>).sort(),
    ["clientMutationId", "serverAuthCode"],
  );

  const errors = vector.errors as Record<string, Record<string, unknown>>;
  assert.deepEqual(errors.other_google_account, { status: 403, code: "forbidden" });
  assert.deepEqual(errors.auth_code_unusable, { status: 400, code: "bad_request" });
  // 已撤銷的登入走既有的 401，不新增手機還不認得的錯誤碼。
  assert.deepEqual(errors.session_revoked, { status: 401, code: "unauthorized" });
  assert.deepEqual(vector.disconnect_replay, { same_status: true, revokes_again: false }, "重送不再多撤一次");
  assert.equal(vector.scope_isolation, "workspace", "A 帳號的 Gmail 狀態 B 帳號看不到");
  assert.ok(
    (vector.never_in_response_or_log as string[]).includes("refresh_token") &&
      (vector.never_in_response_or_log as string[]).includes("access_token"),
    "權杖永不進回應與日誌",
  );
});

test("品牌身分：端點、列舉與可選欄位固定，舊版 App 忽略不認得的品牌欄位", () => {
  const vector = read("brand-identity.json");

  // 手機直接打這三條；改路徑或方法就是跨端破壞，必須先動這份向量。
  const endpoints = vector.endpoints as Record<string, Record<string, unknown>>;
  const expected: Record<string, { method: string; path: string; status: number }> = {
    list: { method: "GET", path: "/v1/brands", status: 200 },
    assign: { method: "POST", path: "/v1/drafts/:draftId/brand-assignments", status: 200 },
    rename: { method: "POST", path: "/v1/brands/:brandId/renames", status: 200 },
  };
  for (const [name, want] of Object.entries(expected)) {
    const endpoint = endpoints[name];
    assert.ok(endpoint, `缺少 ${name} 端點`);
    assert.equal(endpoint.method, want.method);
    assert.equal(endpoint.path, want.path);
    assert.equal(endpoint.success_status, want.status);
    assert.equal(endpoint.auth, "bearer_session", "品牌清單與改選都要帶自己的登入");
  }

  // 列舉的數字是線路契約的一部分：兩端不能各自編號。
  const expectation = vector.expect as Record<string, unknown>;
  assert.equal(fromEnum(BrandAssignmentTarget, (vector.assign as Record<string, unknown>).target, "BRAND_ASSIGNMENT_TARGET_"), BrandAssignmentTarget.NEW_BRAND);
  assert.equal(fromEnum(BrandAssignmentTarget, (vector.undo as Record<string, unknown>).target, "BRAND_ASSIGNMENT_TARGET_"), BrandAssignmentTarget.EXISTING_BRAND);
  assert.equal(fromEnum(BrandAssignmentTarget, (vector.stale as Record<string, unknown>).target, "BRAND_ASSIGNMENT_TARGET_"), BrandAssignmentTarget.EXISTING_BRAND);
  assert.equal(
    fromEnum(DraftAssignmentStatus, expectation["brand_assignment_status_after_assign"], "DRAFT_ASSIGNMENT_STATUS_"),
    DraftAssignmentStatus.CONFIRMED,
  );
  assert.equal(
    fromEnum(DraftAssignmentSource, expectation["brand_assignment_source_after_assign"], "DRAFT_ASSIGNMENT_SOURCE_"),
    DraftAssignmentSource.HUMAN,
  );

  // 名稱規則與升級名稱：雲端與手機讀同一個數字、同一個字。
  const brandName = vector.brand_name as Record<string, unknown>;
  assert.equal(brandName.max_chars, 40, "品牌顯示名稱上限是跨端常數，不是各端各自決定");
  assert.equal(brandName.unnamed_display_name, "未命名品牌", "升級時不從摘要或信稿主旨猜品牌名");

  // 反向動作的 base_revision 就是改選回執給的版本：手機拿著回執就能送復原。
  const assign = vector.assign as { mutation: { base_revision: string } };
  const undo = vector.undo as { mutation: { base_revision: string } };
  assert.equal(assign.mutation.base_revision, "1");
  assert.equal(undo.mutation.base_revision, expectation["assign_revision"]);
  assert.equal(vector.undo_window_ms, 4000, "4 秒復原");

  // 伺服器收的就是這一包：請求可以直接解成契約型別。
  const assignRequest = fromJson(AssignDraftBrandSchema, vector.assign as unknown as JsonValue);
  assert.equal(assignRequest.target, BrandAssignmentTarget.NEW_BRAND);
  assert.equal(assignRequest.displayName, "山霧設計");
  assert.equal(assignRequest.brandId, "");
  const undoRequest = fromJson(AssignDraftBrandSchema, vector.undo as unknown as JsonValue);
  assert.equal(undoRequest.brandId, "brand_from");
  assert.equal(undoRequest.restoreDealId, "deal_from", "反向動作要帶回原本的案子");
});

test("單獨建立品牌：request_id 與 display_name 固定，回應沿用 Brand，同名照建不合併", () => {
  const vector = read("brand-create.json");
  assert.deepEqual(vector.endpoint, {
    auth: "bearer_session",
    method: "POST",
    path: "/v1/brands",
    success_status: 201,
  });

  const request = fromJson(CreateBrandRequestSchema, vector.request as JsonValue);
  assert.equal(request.requestId, "brand_req_20261221");
  assert.equal(request.displayName, " 山霧設計 ");
  assert.deepEqual(
    Object.keys(toJson(CreateBrandRequestSchema, request) as Record<string, unknown>).sort(),
    ["displayName", "requestId"],
  );
  const roundTrip = fromJson(
    CreateBrandRequestSchema,
    toJson(CreateBrandRequestSchema, request) as JsonValue,
  );
  assert.ok(equals(CreateBrandRequestSchema, request, roundTrip));

  const brand = fromJson(BrandSchema, vector.brand as JsonValue);
  assert.equal(brand.displayName, "山霧設計");
  assert.equal(brand.revision, 1n);
  assert.equal(vector.expect.display_name_trimmed_by_cloud, brand.displayName);
  assert.equal(vector.expect.same_request_id_returns_same_brand, true);
  assert.equal(vector.expect.different_request_id_same_name_creates_another, true);
  assert.equal(vector.expect.rejected_name_codes, "bad_request");
  assert.equal(vector.expect.other_account_brand_not_listed, true);
  assert.deepEqual(
    Object.keys(toJson(BrandSchema, brand) as Record<string, unknown>).sort(),
    (vector.expect.brand_fields as string[]).slice().sort(),
  );
});

test("歸案清單可選別的品牌的案子：一次列出所有品牌的案子，一筆改選品牌指令搬整場", () => {
  const vector = read("cross-brand-deal.json");

  // 手機直接打這兩條；改路徑或方法就是跨端破壞，必須先動這份向量。
  const endpoints = vector.endpoints as Record<string, Record<string, unknown>>;
  const expected: Record<string, { method: string; path: string; status: number }> = {
    list_all: { method: "GET", path: "/v1/deals", status: 200 },
    assign: { method: "POST", path: "/v1/drafts/:draftId/brand-assignments", status: 200 },
  };
  for (const [name, want] of Object.entries(expected)) {
    const endpoint = endpoints[name];
    assert.ok(endpoint, `缺少 ${name} 端點`);
    assert.equal(endpoint.method, want.method);
    assert.equal(endpoint.path, want.path);
    assert.equal(endpoint.success_status, want.status);
    assert.equal(endpoint.auth, "bearer_session", "案子清單與跨品牌搬移都要帶自己的登入");
  }

  // 跨品牌選案就是一筆改選品牌指令：選定的案子帶在 restore_deal_id（這次一併歸到的案子）。
  const pick = fromJson(AssignDraftBrandSchema, vector.cross_brand_pick as JsonValue);
  assert.equal(pick.target, BrandAssignmentTarget.EXISTING_BRAND);
  assert.equal(pick.brandId, "brand_qinghe");
  assert.equal(pick.restoreDealId, "deal_qinghe_wudian");
  assert.equal(pick.displayName, "", "選既有品牌不必再給名字");
  assert.equal(pick.mutation?.baseRevision, 1n);

  // 4 秒後才按復原：拿回執的舊品牌、舊案子再送一筆同樣的指令，不另外做第二套交易。
  const receipt = fromJson(BrandAssignmentResultSchema, vector.receipt as JsonValue);
  assert.equal(receipt.receipt?.status, ReceiptStatus.APPLIED);
  assert.equal(receipt.receipt?.revision, 2n);
  assert.equal(receipt.previousBrandId, "brand_shanwu_20261215");
  assert.equal(receipt.previousDealId, "", "原本未歸案就復原成未歸");
  const undo = fromJson(AssignDraftBrandSchema, vector.undo_after_sent as JsonValue);
  assert.equal(undo.target, BrandAssignmentTarget.EXISTING_BRAND);
  assert.equal(undo.brandId, receipt.previousBrandId);
  assert.equal(undo.restoreDealId, receipt.previousDealId);
  assert.equal(undo.mutation?.baseRevision, receipt.receipt?.revision);
  assert.equal(vector.undo_window_ms, 4000, "4 秒內按復原雲端完全沒收到");

  // 清單：這個帳號所有品牌的案子，依品牌建立序、品牌內案子建立序；案子自己帶品牌顯示名稱。
  const list = fromJson(WorkspaceDealsSchema, vector.workspace_deals as JsonValue);
  assert.deepEqual(
    list.deals.map((deal) => deal.dealId),
    ["deal_qinghe_wudian", "deal_qinghe_web", "deal_shanwu_coop"],
  );
  assert.equal(list.deals[2].brandDisplayName, "山霧設計", "清單分組用品牌顯示名稱，不必再問品牌端點");
  assert.equal(list.deals[0].brandId, "brand_qinghe");

  const expectation = vector.expect as Record<string, unknown>;
  assert.equal(expectation.same_brand_keeps_queue_path, true, "同一個品牌照原本的歸案走法，不進這條");
  assert.equal(expectation.other_account_deal_not_listed, true);
  assert.equal(expectation.undo_inside_window_sends_nothing, true);
});

test("品牌的品牌名與案子：草稿帶品牌狀態（系統猜的／已確認）與名稱建議，案子帶品牌顯示名稱", () => {
  const vector = read("brand-identity.json");
  const expectation = vector.expect as Record<string, unknown>;

  // 已確認的草稿：有品牌、有顯示名稱，沒有新品牌的名字建議。
  const draft = fromJson(DraftSchema, vector.draft as JsonValue);
  assert.equal(draft.brandId, "brand_qinghe");
  assert.equal(draft.brandDisplayName, "晴禾選品");
  assert.equal(draft.brandAssignmentStatus, DraftAssignmentStatus.CONFIRMED);
  assert.equal(draft.brandAssignmentSource, DraftAssignmentSource.HUMAN);
  assert.equal(draft.suggestedBrandName, "");

  // 系統猜的新品牌：草稿建立時一定有品牌列，未命名時顯示「未命名品牌」，只有名字建議，案子還沒歸。
  const guessed = fromJson(DraftSchema, vector.guessed_new_brand_draft as JsonValue);
  assert.equal(guessed.brandId, "brand_shanwu_20261215", "未歸時仍是這場錄音的穩定鍵");
  assert.equal(guessed.brandDisplayName, "未命名品牌");
  assert.equal(guessed.brandAssignmentStatus, DraftAssignmentStatus.SUGGESTED);
  assert.equal(guessed.brandAssignmentSource, DraftAssignmentSource.MODEL);
  assert.equal(guessed.suggestedBrandName, "山霧設計");
  assert.equal(guessed.assignmentStatus, DraftAssignmentStatus.UNASSIGNED, "品牌未確定時案子不歸");

  // 案子回應帶品牌顯示名稱；品牌本身只有顯示名稱與版本會變。
  const deal = fromJson(DealSchema, vector.deal as JsonValue);
  assert.equal(deal.brandDisplayName, "晴禾選品");
  assert.equal(deal.shortName, "五店擴點");
  const brand = fromJson(BrandSchema, vector.brand as JsonValue);
  assert.equal(brand.displayName, "晴禾選品");
  assert.equal(brand.revision, 2n);
  assert.deepEqual(Object.keys(toJson(BrandSchema, brand) as Record<string, unknown>).sort(), [
    "brandId",
    "createdAt",
    "displayName",
    "revision",
    "updatedAt",
    "workspaceId",
  ]);

  // 品牌清單是同一個訊息重複：手機選品牌與模型挑品牌讀同一份。
  const list = fromJson(BrandListSchema, { workspaceId: "ws_qinghe", brands: [vector.brand] } as JsonValue);
  assert.deepEqual(list.brands.map((item) => item.brandId), ["brand_qinghe"]);

  // 舊 APK 會遇到它不認得的欄位：必須可以忽略，而不是整包失敗。
  const withUnknown = { ...(vector.draft as Record<string, unknown>), ...(vector.unknown_field as Record<string, unknown>) } as JsonValue;
  const parsed = fromJson(DraftSchema, withUnknown, { ignoreUnknownFields: true });
  assert.ok(equals(DraftSchema, draft, parsed), "不認得的欄位不能改變已知欄位");
  assert.equal(expectation["brand_fields_additive"], true);
  assert.equal(expectation["unknown_fields_ignored"], true);
});

test("更新狀況：契約固定輸入上限、業務補充來源、九種建議（含新增待辦、改既有待辦、回答待查、調整未寄出的信稿、品牌改名與預期成交日）與未處理狀態", () => {
  const vector = read("deal-update-suggestion.json");
  const endpoints = vector.endpoints as Record<string, Record<string, unknown>>;
  assert.deepEqual(endpoints["create"], {
    method: "POST",
    path: "/v1/deals/:dealId/update-suggestions",
    auth: "bearer_session",
    success_status: 201,
  });
  assert.deepEqual(endpoints["list"], {
    method: "GET",
    path: "/v1/deals/:dealId/update-suggestions",
    auth: "bearer_session",
    success_status: 200,
  });
  assert.deepEqual(endpoints["apply"], {
    method: "POST",
    path: "/v1/deals/:dealId/update-suggestions/:suggestionId/apply",
    auth: "bearer_session",
    success_status: 200,
  });

  const limits = vector.limits as Record<string, unknown>;
  assert.equal(limits["input_max_chars"], 4000);
  assert.equal(limits["quote_max_chars"], 60);
  assert.equal(limits["retention_days"], 30);

  const request = fromJson(CreateDealUpdateRequestSchema, vector.request as JsonValue);
  assert.equal(request.clientMutationId, "cm_update_1");
  assert.equal(request.text, "林經理說本季先暫緩；三店改五店；12 月 30 日前寄出新版型錄；報價單改到 12 月 28 日前寄給陳協理；預算上限 48 萬元，由陳協理核准；品牌正式改為晴禾生活選品");
  assert.deepEqual(Object.keys(toJson(CreateDealUpdateRequestSchema, request) as Record<string, unknown>).sort(), [
    "clientMutationId",
    "text",
  ]);

  // 來源固定是業務補充，不是客戶原話；模型沒有欄位可以標成已確認。
  assert.equal(
    fromEnum(BrandFactSourceKind, vector.source, "BRAND_FACT_SOURCE_KIND_"),
    BrandFactSourceKind.BUSINESS_SUPPLEMENT,
  );
  assert.equal(BrandFactSourceKind.MEETING, 1, "既有的會議來源數字不能動");
  assert.equal(BrandFactSourceKind.EMAIL, 2, "既有的來信來源數字不能動");

  const suggestion = fromJson(DealUpdateSuggestionSchema, vector.suggestion as JsonValue);
  assert.equal(suggestion.status, DealUpdateStatus.PENDING);
  assert.equal(suggestion.source, BrandFactSourceKind.BUSINESS_SUPPLEMENT);
  assert.equal(suggestion.items.length, 8);
  assert.deepEqual(
    suggestion.items.map((item) => item.item.case),
    ["addFact", "replaceFact", "closeTodo", "addTodo", "updateTodo", "answerPending", "reviseLetter", "renameBrand"],
  );
  const asJson = toJson(DealUpdateSuggestionSchema, suggestion) as Record<string, unknown>;
  const items = asJson["items"] as Record<string, Record<string, unknown>>[];
  assert.equal((items[0]?.["addFact"]?.["quote"] as string).length <= 60, true);
  assert.equal(items[1]?.["replaceFact"]?.["baseRevision"], "1");
  assert.equal(items[2]?.["closeTodo"]?.["baseRevision"], "2");
  assert.deepEqual(items[3]?.["addTodo"], {
    text: "寄出新版型錄",
    dueDate: "2026-12-30",
    quote: "12 月 30 日前寄出新版型錄",
  });
  assert.deepEqual(items[4]?.["updateTodo"], {
    todoId: "todo_quote",
    text: "寄出第一階段正式報價單給陳協理",
    dueDate: "2026-12-28",
    quote: "報價單改到 12 月 28 日前寄給陳協理",
  });
  const updateTodo = fromJson(DealUpdateUpdateTodoSchema, {
    todoId: "todo_quote",
    text: "寄出第一階段正式報價單給陳協理",
    dueDate: "2026-12-28",
    quote: "報價單改到 12 月 28 日前寄給陳協理",
  });
  assert.equal(updateTodo.todoId, "todo_quote");
  assert.equal(updateTodo.text, "寄出第一階段正式報價單給陳協理");
  assert.equal(updateTodo.dueDate, "2026-12-28");
  assert.equal(updateTodo.quote, "報價單改到 12 月 28 日前寄給陳協理");
  const emptyUpdate = fromJson(DealUpdateUpdateTodoSchema, { todoId: "todo_quote", quote: "原句" });
  assert.equal(emptyUpdate.text, "");
  assert.equal(emptyUpdate.dueDate, "");
  assert.deepEqual(items[5]?.["answerPending"], {
    pendingId: "pending_qinghe_budget_owner",
    answer: "預算上限 48 萬元，由總部陳協理核准",
    quote: "預算上限 48 萬元，由陳協理核准",
  });
  assert.deepEqual(items[6]?.["reviseLetter"], {
    letterId: "letter_qinghe_1_email",
    reason: "本季先暫緩，先改信稿說明",
    subject: "門市導入先暫緩，待確認後重啟",
    body: "林經理您好：\n\n本季先暫緩，等確認後再重啟導入。\n\n下週三再一起對匯入欄位。",
    quote: "林經理說本季先暫緩",
  });
  const renameJson = { brandId: "brand_qinghe", newName: "晴禾生活選品", quote: "品牌正式改為晴禾生活選品" };
  assert.deepEqual(items[7]?.["renameBrand"], renameJson);
  assert.deepEqual({ ...fromJson(DealUpdateRenameBrandSchema, renameJson) }, { $typeName: "missy.v2.DealUpdateRenameBrand", ...renameJson });
  // 回答待查欄位照票 #286：pending_id、answer、quote。
  const answerPending = fromJson(DealUpdateAnswerPendingSchema, {
    pendingId: "pending_qinghe_budget_owner",
    answer: "預算上限 48 萬元，由總部陳協理核准",
    quote: "預算上限 48 萬元，由陳協理核准",
  });
  assert.equal(answerPending.pendingId, "pending_qinghe_budget_owner");
  assert.equal(answerPending.answer, "預算上限 48 萬元，由總部陳協理核准");
  assert.equal(answerPending.quote, "預算上限 48 萬元，由陳協理核准");
  // 新增待辦與會後草稿待辦共用同一個 DealUpdateAddTodo 形狀：期限可空、原句必填。
  const addTodo = fromJson(DealUpdateAddTodoSchema, { text: "寄出新版型錄", dueDate: "2026-12-30", quote: "12 月 30 日前寄出新版型錄" });
  assert.equal(addTodo.text, "寄出新版型錄");
  assert.equal(addTodo.dueDate, "2026-12-30");
  assert.equal(fromJson(DealUpdateAddTodoSchema, { text: "沒有期限", quote: "原句" }).dueDate, "");
  assert.equal("inputText" in asJson, false, "建議不保存輸入全文");
  assert.equal("text" in asJson, false, "建議不保存輸入全文");

  const none = fromJson(DealUpdateSuggestionSchema, vector.noSuggestion as JsonValue);
  assert.equal(none.status, DealUpdateStatus.NO_SUGGESTION);
  assert.equal(none.items.length, 0);
  assert.deepEqual(
    (vector.expect as Record<string, unknown>)["statuses"],
    DealUpdateStatusSchema.values.filter((value) => value.number !== 0).map((value) => value.name),
  );
  const expect = vector.expect as Record<string, unknown>;
  assert.equal(expect["input_text_stored"], false);
  assert.equal(expect["case_changed_before_confirm"], false);
  assert.equal(expect["source_is_customer_quote"], false);
  assert.equal(expect["model_may_mark_confirmed"], false);
  assert.deepEqual(expect["expired_response"], {
    status: 410,
    code: "expired",
    message: "這筆更新建議已過期，請重新送出",
  });

  // 套用（#223）：請求只帶 MutationRef；回應一次帶齊回執、逐項結果、取代前的舊案情與更新後案情／待辦。
  const applyRequest = fromJson(ApplyDealUpdateRequestSchema, vector.applyRequest as JsonValue);
  assert.equal(applyRequest.mutation?.clientMutationId, "cm_apply_1");
  assert.equal(applyRequest.mutation?.entityId, "sugg_update_1");
  assert.equal(applyRequest.mutation?.baseRevision, 0n);
  assert.deepEqual(Object.keys(toJson(ApplyDealUpdateRequestSchema, applyRequest) as Record<string, unknown>), ["mutation"]);
  assert.equal(DealUpdateApplySkipReason.TARGET_CHANGED, 1);
  assert.equal(DealUpdateApplySkipReason.TARGET_NOT_IN_DEAL, 2);
  assert.equal(DealUpdateApplySkipReason.PENDING_ALREADY_ANSWERED, 3);
  assert.equal(DealUpdateApplySkipReason.LETTER_UNAVAILABLE, 4);
  assert.equal(DealUpdateApplySkipReason.BRAND_NAME_TAKEN, 5);

  const applyResult = fromJson(DealUpdateApplyResultSchema, vector.applyResult as JsonValue);
  assert.equal(applyResult.receipt?.status, ReceiptStatus.APPLIED);
  assert.equal(applyResult.items.length, 8);
  assert.deepEqual(applyResult.items.map((item) => item.applied), [true, true, false, true, true, true, true, true]);
  assert.equal(applyResult.items[3]?.item?.item.case, "addTodo");
  assert.equal(applyResult.items[4]?.item?.item.case, "updateTodo");
  assert.equal(applyResult.items[5]?.item?.item.case, "answerPending");
  assert.equal(applyResult.items[6]?.item?.item.case, "reviseLetter");
  assert.equal(applyResult.items[7]?.item?.item.case, "renameBrand");
  const answeredPendingFact = applyResult.facts.find((fact) => fact.pendingId === "pending_qinghe_budget_owner");
  assert.equal(answeredPendingFact?.text, "預算上限 48 萬元，由總部陳協理核准");
  assert.equal(answeredPendingFact?.state, BrandFactState.CONFIRMED);
  assert.equal(applyResult.items[1]?.previousFact?.text, "目前三店");
  assert.equal(applyResult.items[1]?.previousFact?.revision, 1n);
  assert.equal(applyResult.items[2]?.reason, DealUpdateApplySkipReason.TARGET_CHANGED);
  assert.equal(applyResult.items[2]?.previousFact, undefined);
  assert.equal(applyResult.facts.some((fact) => fact.text === "林經理說本季先暫緩" && fact.source?.kind === BrandFactSourceKind.BUSINESS_SUPPLEMENT && fact.source?.quote === "林經理說本季先暫緩"), true);
  const closed = applyResult.todos.find((todo) => todo.todoId === "todo_followup");
  assert.equal(closed?.state, TodoState.DONE);
  assert.equal(closed?.closeSource?.suggestionId, "sugg_update_1");
  assert.equal(closed?.closeSource?.quote, "本季先暫緩");
  assert.ok(closed?.closeSource?.closedAt);
  const addedTodo = applyResult.todos.find((todo) => todo.todoId === "todo_update_1");
  assert.equal(addedTodo?.text, "寄出新版型錄");
  assert.equal(addedTodo?.state, TodoState.ADDED);
  assert.equal(addedTodo?.due?.state, TodoDueState.FIXED);
  assert.equal(addedTodo?.due?.dueDate, "2026-12-30");
  assert.equal(addedTodo?.due?.source, TodoDueSource.AGENT);
  assert.equal(addedTodo?.acceptsInput, true);
  assert.equal(addedTodo?.dealId, "deal_qinghe_wudian");
  const updatedTodo = applyResult.todos.find((todo) => todo.todoId === "todo_quote");
  assert.equal(updatedTodo?.text, "寄出第一階段正式報價單給陳協理");
  assert.equal(updatedTodo?.state, TodoState.ADDED);
  assert.equal(updatedTodo?.due?.state, TodoDueState.FIXED);
  assert.equal(updatedTodo?.due?.dueDate, "2026-12-28");
  assert.equal(updatedTodo?.due?.source, TodoDueSource.AGENT_FROM_USER_REPLY);
  assert.equal(updatedTodo?.revision, 2n);
  const revisedLetter = applyResult.letters.find((letter) => letter.letterId === "letter_qinghe_1_email");
  assert.equal(revisedLetter?.subject, "門市導入先暫緩，待確認後重啟");
  assert.equal(revisedLetter?.revision, 3n);
  assert.equal(revisedLetter?.paragraphs.map((paragraph) => paragraph.text).join("\n\n"), "林經理您好：\n\n本季先暫緩，等確認後再重啟導入。\n\n下週三再一起對匯入欄位。");
  assert.deepEqual(
    revisedLetter?.ownership.map((entry) => [entry.field, entry.owner, entry.revision]),
    [
      [LetterField.SUBJECT, FieldOwner.HUMAN, 3n],
      [LetterField.BODY, FieldOwner.HUMAN, 3n],
    ],
  );
  assert.equal((vector.expect as Record<string, unknown>)["revise_letter_edits_draft_only"], true);
  // Additive-only：新增 add_todo 不改變既有 oneof 的欄位編號；舊版解析 ignoreUnknownFields 仍讀得到其他欄位。
  const oneof = DealUpdateItemSchema.oneofs.find((entry) => entry.localName === "item");
  const oneofNames = oneof?.fields.map((field) => [field.localName, field.number]);
  assert.deepEqual(oneofNames, [
    ["addFact", 1],
    ["replaceFact", 2],
    ["closeTodo", 3],
    ["addTodo", 4],
    ["updateTodo", 5],
    ["answerPending", 6],
    ["reviseLetter", 7],
    ["renameBrand", 8],
    ["setExpectedClose", 9],
    ["setProgress", 10],
  ]);
  // 推進清單（票 #413）：不帶 value 是勾完成；套用只套手機點名的序號。
  const setProgress = fromJson(DealUpdateSetProgressSchema, { itemId: "negotiation_outcome", quote: "價格談定了", baseRevision: "1" });
  assert.equal(setProgress.value, undefined);
  assert.equal(setProgress.baseRevision, 1n);
  assert.deepEqual(fromJson(ApplyDealUpdateRequestSchema, { progressIndexes: [0, 2] }).progressIndexes, [0, 2]);
  assert.equal(DealUpdateApplySkipReason.NOT_CHOSEN, 6);
  // 預期成交日（票 #412）：日期、原句與讀到的版本。
  const setClose = fromJson(DealUpdateSetExpectedCloseSchema, {
    date: "2027-01-15",
    quote: "下個月中可以簽約",
    baseRevision: "2",
  });
  assert.equal(setClose.date, "2027-01-15");
  assert.equal(setClose.quote, "下個月中可以簽約");
  assert.equal(setClose.baseRevision, 2n);
  assert.equal((vector.expect as Record<string, unknown>)["answer_pending_same_as_pending_answer"], true);
  assert.equal((vector.expect as Record<string, unknown>)["rename_brand_same_as_manual_rename"], true);
  const legacyItem = fromJson(DealUpdateItemSchema, { futureUnknownKind: { text: "x" } }, { ignoreUnknownFields: true });
  assert.equal(legacyItem.item.case, undefined, "舊版收到不認得的 oneof 只會得到 ITEM_NOT_SET，不整包失敗");
});

test("通話判斷回應只有結果列舉：業務、私人、不確定，沒有機率或理由", () => {
  const vector = read("call-judgement.json");
  const endpoint = vector.endpoint as Record<string, unknown>;
  assert.deepEqual(endpoint, {
    method: "POST",
    path: "/v1/recordings/:recordingId/call-judgement",
    auth: "bearer_session",
    body: "raw_wav_bytes",
    success_status: 200,
  });
  const cases = vector.cases as readonly { result: string; meaning: string }[];
  const expect = vector.expect as Record<string, unknown>;
  assert.equal(cases.length, expect["result_count"]);
  const meanings: string[] = [];
  for (const entry of cases) {
    const result = fromEnum(CallJudgementResult, entry.result, "CALL_JUDGEMENT_RESULT_");
    assert.ok(typeof result === "number", `${entry.result} 不是契約裡的結果`);
    const response = create(CallJudgementResponseSchema, { result });
    const json = toJson(CallJudgementResponseSchema, response) as Record<string, unknown>;
    assert.deepEqual(Object.keys(json), expect["response_fields"]);
    assert.equal(json["result"], entry.result);
    assert.equal("probabilities" in json, expect["has_probabilities"]);
    assert.equal("reason" in json, expect["has_reason"]);
    const roundTrip = fromJson(CallJudgementResponseSchema, json as JsonValue);
    assert.ok(equals(CallJudgementResponseSchema, response, roundTrip));
    meanings.push(entry.meaning);
  }
  assert.deepEqual(meanings.sort(), ["business", "personal", "uncertain"]);
  assert.deepEqual(
    CallJudgementResultSchema.values.filter((value) => value.number !== 0).map((value) => value.name).sort(),
    ["CALL_JUDGEMENT_RESULT_BUSINESS", "CALL_JUDGEMENT_RESULT_PERSONAL", "CALL_JUDGEMENT_RESULT_UNCERTAIN"],
  );
  assert.equal(CallJudgementResult.BUSINESS, 1);
  assert.equal(CallJudgementResult.PERSONAL, 2);
  assert.equal(CallJudgementResult.UNCERTAIN, 3);
});

test("行程判斷請求只帶標題與時間，回應只有 occurrence_key 與 verdict，列舉三種結果", () => {
  const vector = read("calendar-event-judgement.json");
  assert.deepEqual(vector.endpoint as Record<string, unknown>, {
    method: "POST",
    path: "/v1/calendar/event-judgements",
    auth: "bearer_session",
    body: "proto_json",
    success_status: 200,
  });
  assert.deepEqual(vector.limits as Record<string, unknown>, { max_events: 30, max_examples: 20 });
  const expect = vector.expect as Record<string, unknown>;

  const request = fromJson(CalendarEventJudgementRequestSchema, vector.request as JsonValue);
  assert.equal(request.events.length, 2);
  assert.equal(request.events[0]?.occurrenceKey, "work|ev1|0");
  assert.equal(request.events[0]?.title, "晴禾選品・五店擴點討論");
  assert.equal(request.events[0]?.startMs, 1797559200000n);
  assert.equal(request.events[0]?.endMs, 1797562800000n);
  assert.equal(request.examples.length, 2);
  assert.equal(request.examples[0]?.record, true);
  assert.equal(request.examples[1]?.record, false);
  const requestJson = toJson(CalendarEventJudgementRequestSchema, request) as Record<string, JsonValue>;
  assert.deepEqual(Object.keys(requestJson).sort(), expect["request_fields"]);
  const eventJson = (requestJson["events"] as Record<string, JsonValue>[])[0] ?? {};
  assert.deepEqual(Object.keys(eventJson).sort(), expect["event_fields"]);
  const exampleJson = (requestJson["examples"] as Record<string, JsonValue>[])[0] ?? {};
  assert.deepEqual(Object.keys(exampleJson).sort(), expect["example_fields"]);
  const requestRaw = JSON.stringify(requestJson);
  for (const forbidden of ["attendee", "location", "description", "calendarName", "calendar_name"]) {
    assert.equal(requestRaw.includes(forbidden), false, `請求不得帶 ${forbidden}`);
  }
  assert.ok(equals(CalendarEventJudgementRequestSchema, request, fromJson(CalendarEventJudgementRequestSchema, requestJson)));

  const cases = vector.cases as readonly { verdict: string; meaning: string }[];
  assert.equal(cases.length, expect["verdict_count"]);
  const meanings: string[] = [];
  for (const entry of cases) {
    const verdict = fromEnum(CalendarEventVerdict, entry.verdict, "CALENDAR_EVENT_VERDICT_");
    assert.ok(typeof verdict === "number", `${entry.verdict} 不是契約裡的結果`);
    const result = create(CalendarEventJudgementResultSchema, { occurrenceKey: "work|ev1|0", verdict });
    const response = create(CalendarEventJudgementResponseSchema, { results: [result] });
    const json = toJson(CalendarEventJudgementResponseSchema, response) as Record<string, JsonValue>;
    assert.deepEqual(Object.keys(json), ["results"]);
    const resultJson = (json["results"] as Record<string, JsonValue>[])[0] ?? {};
    assert.deepEqual(Object.keys(resultJson).sort(), expect["result_fields"]);
    assert.equal(resultJson["verdict"], entry.verdict);
    assert.equal("reason" in resultJson, false);
    assert.ok(equals(CalendarEventJudgementResponseSchema, response, fromJson(CalendarEventJudgementResponseSchema, json)));
    meanings.push(entry.meaning);
  }
  assert.deepEqual(meanings.sort(), ["business", "not_business", "uncertain"]);
  assert.deepEqual(
    CalendarEventVerdictSchema.values.filter((value) => value.number !== 0).map((value) => value.name).sort(),
    ["CALENDAR_EVENT_VERDICT_BUSINESS", "CALENDAR_EVENT_VERDICT_NOT_BUSINESS", "CALENDAR_EVENT_VERDICT_UNCERTAIN"],
  );
  assert.equal(CalendarEventVerdict.BUSINESS, 1);
  assert.equal(CalendarEventVerdict.NOT_BUSINESS, 2);
  assert.equal(CalendarEventVerdict.UNCERTAIN, 3);
  assert.equal(expect["has_attendees"], false);
  assert.equal(expect["has_location"], false);
  assert.equal(expect["has_description"], false);
  assert.equal(expect["has_calendar_name"], false);
  assert.equal(expect["missing_key_is_uncertain"], true);
  assert.equal(expect["unknown_key_ignored"], true);
});

test("推播門鈴契約只有事件類型與不透明編號，沒有任何內容欄位", () => {
  assert.deepEqual(
    PushDoorbellSchema.fields.map((field) => field.name).sort(),
    ["event", "id"],
  );
});


test("會後草稿自動歸案與加入待辦：新欄位 additive，舊版仍能改選與不重複加，復原回報留下件數", () => {
  const vector = read("draft-auto-actions.json");
  const expect = vector.expect as Record<string, unknown>;
  const draft = fromJson(DraftSchema, vector.draft);
  assert.equal(draft.assignmentStatus, DraftAssignmentStatus.SUGGESTED, "舊版看到 SUGGESTED 才能繼續改選");
  assert.equal(draft.autoAssignmentState, DraftAutoAssignmentState.APPLIED);
  assert.equal(draft.autoActionsEnabled, true);
  assert.equal(draft.todos[0]?.state, TodoState.ADDED, "舊版看到 ADDED 不會再按一次加入");
  assert.equal(draft.todos[0]?.autoState, TodoAutoState.APPLIED);
  assert.equal(draft.todos[1]?.autoState, TodoAutoState.MODIFIED);
  assert.equal(draft.autoAssignmentState, expect["applied_auto_assignment"]);
  assert.equal(DraftAutoAssignmentState.UNDONE, expect["undone_auto_assignment"]);
  assert.equal(DraftAutoAssignmentState.SUPERSEDED, expect["superseded_auto_assignment"]);
  assert.equal(TodoAutoState.APPLIED, expect["todo_applied"]);
  assert.equal(TodoAutoState.MODIFIED, expect["todo_modified"]);
  assert.equal(TodoAutoState.UNDONE, expect["todo_undone"]);
  assert.equal(TodoAutoState.KEPT, expect["todo_kept"]);
  assert.equal(TodoAutoState.ANSWERED, expect["todo_answered"]);

  // 舊版 App 的 ProtoJson ignoringUnknownFields：不認得的新欄位忽略，舊欄位照常讀到。
  const legacy = fromJson(DraftSchema, vector.legacy_draft);
  assert.equal(legacy.assignmentStatus, DraftAssignmentStatus.SUGGESTED);
  assert.equal(legacy.autoAssignmentState, DraftAutoAssignmentState.UNSPECIFIED);
  assert.equal(legacy.autoActionsEnabled, false);
  assert.equal(legacy.todos[0]?.state, TodoState.ADDED);
  assert.equal(legacy.todos[0]?.autoState, TodoAutoState.UNSPECIFIED);
  const legacyWithUnknown = fromJson(
    DraftSchema,
    { ...(vector.legacy_draft as Record<string, unknown>), futureField: "x" },
    { ignoreUnknownFields: true },
  );
  assert.equal(legacyWithUnknown.assignmentStatus, DraftAssignmentStatus.SUGGESTED);
  assert.equal(legacyWithUnknown.autoAssignmentState, DraftAutoAssignmentState.UNSPECIFIED);
  assert.equal(expect["legacy_ignores_new_fields"], true);

  const request = fromJson(UndoDraftAutoActionsSchema, vector.undo_request);
  assert.equal(request.scope, DraftAutoUndoScope.ALL);
  assert.equal(request.scope, expect["undo_scope_all"]);
  assert.equal(DraftAutoUndoScope.ASSIGNMENT, expect["undo_scope_assignment"]);
  assert.equal(DraftAutoUndoScope.TODO, expect["undo_scope_todo"]);
  assert.equal(request.mutation?.entityId, "draft_qinghe_20261211");
  const result = fromJson(UndoDraftAutoActionsResultSchema, vector.undo_result);
  assert.equal(result.receipt?.status, ReceiptStatus.APPLIED);
  assert.equal(result.receipt?.revision, 2n);
  assert.equal(result.keptTodoCount, 1);
  assert.equal(result.draft?.autoAssignmentState, DraftAutoAssignmentState.UNDONE);
  assert.equal(result.draft?.todos[0]?.state, TodoState.SUGGESTED);
  assert.equal(result.draft?.todos[0]?.autoState, TodoAutoState.UNDONE);
  assert.equal(result.draft?.todos[1]?.state, TodoState.ADDED);
  assert.equal(result.draft?.todos[1]?.autoState, TodoAutoState.KEPT);
  const roundTrip = fromJson(UndoDraftAutoActionsResultSchema, toJson(UndoDraftAutoActionsResultSchema, result) as JsonValue);
  assert.ok(equals(UndoDraftAutoActionsResultSchema, result, roundTrip));

  const multi = fromJson(DraftSchema, vector.multi_deal_draft);
  assert.equal(multi.brandId, "brand_qinghe");
  assert.equal(multi.brandDisplayName, "晴禾選品");
  assert.equal(multi.brandAssignmentStatus, DraftAssignmentStatus.SUGGESTED);
  assert.equal(multi.assignmentStatus, DraftAssignmentStatus.UNASSIGNED);
  assert.equal(multi.todos[0]?.dealId, "deal_qinghe_wudian");
  assert.equal(multi.todos[0]?.dealShortName, "五店擴點");
  assert.equal(multi.todos[1]?.dealId, "deal_qinghe_web");
  assert.equal(multi.todos[1]?.dealShortName, "品牌官網改版");
  assert.equal(multi.todos[2]?.dealId ?? "", "");
  assert.equal(multi.todos[2]?.state, TodoState.SUGGESTED);
  const brandOnly = fromJson(DraftSchema, vector.brand_only_draft);
  assert.equal(brandOnly.brandId, "brand_qinghe");
  assert.equal(brandOnly.brandDisplayName, "晴禾選品");
  assert.equal(brandOnly.brandAssignmentStatus, DraftAssignmentStatus.SUGGESTED);
  assert.equal(brandOnly.assignmentStatus, DraftAssignmentStatus.UNASSIGNED);

  const assignRequest = fromJson(AssignDraftTodoDealSchema, vector.assign_request);
  assert.equal(assignRequest.todoId, "todo_qinghe_20261211_1");
  assert.equal(assignRequest.dealId, "deal_qinghe_web");
  const assignResult = fromJson(AssignDraftTodoDealResultSchema, vector.assign_result);
  assert.equal(assignResult.receipt?.status, ReceiptStatus.APPLIED);
  assert.equal(assignResult.draft?.todos[0]?.autoState, TodoAutoState.ANSWERED);
  assert.equal(assignResult.draft?.todos[0]?.dealId, "deal_qinghe_web");
  assert.equal(assignResult.draft?.todos[0]?.dealShortName, "品牌官網改版");
});


test("會後直接記推進、階段與成交日：新欄位 additive、舊版仍能看與復原", () => {
  const vector = read("deal-direct-record.json");
  const expect = vector.expect as Record<string, unknown>;
  const draft = fromJson(DraftSchema, vector.draft);
  assert.equal(draft.autoActionsEnabled, true);
  assert.equal(draft.autoActions.length, 3);
  assert.deepEqual(draft.autoActions.map((action) => action.kind), [
    DraftAutoActionKind.PROGRESS,
    DraftAutoActionKind.STAGE,
    DraftAutoActionKind.EXPECTED_CLOSE,
  ]);
  assert.equal(draft.autoActions[0]?.state, DraftAutoState.APPLIED);
  assert.equal(draft.autoActions[0]?.itemId, "signing_date");
  assert.equal(draft.autoActions[0]?.value.case, "term");
  assert.equal(draft.autoActions[1]?.value.case, "stage");
  assert.equal(draft.autoActions[2]?.value.case, "text");
  assert.equal(expect["progress_auto_applied"], DraftAutoState.APPLIED);
  assert.equal(expect["progress_auto_undone"], DraftAutoState.UNDONE);
  assert.equal(DraftAutoUndoScope.PROGRESS, expect["scope_progress"]);
  assert.equal(DraftAutoUndoScope.STAGE, expect["scope_stage"]);
  assert.equal(DraftAutoUndoScope.EXPECTED_CLOSE, expect["scope_expected_close"]);

  const legacy = fromJson(DraftSchema, vector.legacy_draft);
  assert.equal(legacy.autoActionsEnabled, false);
  assert.equal(legacy.autoActions.length, 0);
  const legacyWithUnknown = fromJson(
    DraftSchema,
    { ...(vector.legacy_draft as Record<string, unknown>), futureField: "x" },
    { ignoreUnknownFields: true },
  );
  assert.equal(legacyWithUnknown.autoActions.length, 0);
  assert.equal(expect["legacy_ignores_new_fields"], true);

  const snapshot = fromJson(DealSnapshotSchema, vector.snapshot);
  assert.equal(snapshot.deal?.stage, 2);
  assert.equal(snapshot.progress?.candidates[0]?.state, 2);
  assert.equal(snapshot.progress?.candidates[0]?.autoState, DraftAutoState.APPLIED);
  assert.equal(expect["old_app_progress_state"], "DEAL_PROGRESS_CANDIDATE_STATE_CONFIRMED");
  assert.equal(expect["old_app_can_restore_with_legacy_endpoint"], true);
  assert.deepEqual(snapshot.autoActions.map((action) => action.kind), [
    DraftAutoActionKind.PROGRESS,
    DraftAutoActionKind.STAGE,
    DraftAutoActionKind.EXPECTED_CLOSE,
  ]);

  const request = fromJson(UndoDraftAutoActionsSchema, vector.undo_request);
  assert.equal(request.scope, DraftAutoUndoScope.PROGRESS);
  assert.equal(request.itemId, "signing_date");
  const result = fromJson(UndoDraftAutoActionsResultSchema, vector.undo_result);
  assert.equal(result.receipt?.status, ReceiptStatus.APPLIED);
  assert.equal(result.draft?.autoActions[0]?.state, DraftAutoState.UNDONE);
  assert.equal(result.draft?.autoActions[1]?.state, DraftAutoState.APPLIED);
  assert.equal(result.progress?.candidates[0]?.autoState, DraftAutoState.UNDONE);
  assert.equal(result.keptCount, 0);
  const roundTrip = fromJson(UndoDraftAutoActionsResultSchema, toJson(UndoDraftAutoActionsResultSchema, result) as JsonValue);
  assert.ok(equals(UndoDraftAutoActionsResultSchema, result, roundTrip));
});

test("雙平台契約基準（#644）：三條旅程案例對回既有 proto，舊版忽略新欄位、嚴格解析擋未知列舉，iOS 標未驗證", () => {
  const vector = read("cross-platform-baseline.json") as {
    ticket: number;
    platforms: Record<string, { status: string; test: string | null }>;
    field_meanings: Record<string, string>;
    known_client_gaps: { id: string; location: string; target_tickets: number[] }[];
    cases: { id: string; journey: string; category: string; input: Record<string, unknown>; expect: Record<string, unknown> }[];
  };
  assert.equal(vector.ticket, 644);
  assert.equal(vector.platforms.cloud?.status, "verified");
  assert.equal(vector.platforms.android?.status, "verified");
  assert.equal(vector.platforms.ios?.status, "unverified");
  assert.equal(vector.platforms.ios?.test, null);
  assert.deepEqual(
    Object.keys(vector.field_meanings).sort(),
    ["available_actions", "confirmation", "failure", "identity", "revision", "source", "time_and_timezone", "undo", "unknown_result"],
  );

  const ids = new Set<string>();
  const journeys = new Set<string>();
  for (const entry of vector.cases) {
    assert.ok(!ids.has(entry.id), `case id 重複：${entry.id}`);
    ids.add(entry.id);
    journeys.add(entry.journey);
  }
  assert.deepEqual([...journeys].sort(), ["brief_todo", "meeting_reassign", "todo_reschedule"]);
  assert.ok(vector.known_client_gaps.length >= 4);

  const byId = (id: string) => {
    const found = vector.cases.find((item) => item.id === id);
    assert.ok(found, `缺少基準案例：${id}`);
    return found;
  };

  // 待辦先追
  const briefWithTodo = byId("brief-open-with-todo");
  const item = fromJson(MorningBriefItemSchema, briefWithTodo.input["brief_item"] as JsonValue);
  assert.equal(item.todo?.todoId, "todo_qinghe_brief_1");
  assert.equal(item.todo?.due?.dueDate, briefWithTodo.expect["due_date"]);
  assert.equal(item.todo?.due?.dueAt, undefined);
  fromJson(MorningBriefActionSchema, briefWithTodo.input["remove_action"] as JsonValue);

  const briefAdd = byId("brief-duplicate-add-idempotent");
  const createReq = fromJson(CreateTodoRequestSchema, briefAdd.input["create_request"] as JsonValue);
  assert.equal(createReq.mutation?.clientMutationId, "brief-add:brief_item_no_todo");

  const briefLegacy = byId("brief-legacy-additive-fields");
  const legacyBrief = fromJson(MorningBriefSchema, briefLegacy.input["brief"] as JsonValue, { ignoreUnknownFields: true });
  assert.equal(legacyBrief.day, briefLegacy.expect["day"]);
  assert.equal(legacyBrief.items.length, briefLegacy.expect["item_count"]);
  assert.equal(legacyBrief.items[0]?.itemId, briefLegacy.expect["item_id"]);

  const briefMissing = byId("brief-missing-optional-fields");
  const minimalTodo = fromJson(TodoCardSchema, briefMissing.input["todo"] as JsonValue);
  assert.equal(minimalTodo.reminderTitle, "");
  assert.equal(minimalTodo.due, undefined);

  const briefUnknown = byId("brief-unknown-status");
  assert.equal(fromJson(ReceiptSchema, briefUnknown.input["receipt_unspecified"] as JsonValue).status, ReceiptStatus.UNSPECIFIED);
  assert.throws(() => fromJson(ReceiptSchema, briefUnknown.input["receipt_future_enum"] as JsonValue), /enum/);

  // 會議改歸
  const reassignMove = byId("reassign-brand-moves-items");
  const assignReq = fromJson(AssignDraftBrandSchema, reassignMove.input["assign"] as JsonValue);
  assert.equal(assignReq.target, BrandAssignmentTarget.EXISTING_BRAND);
  assert.equal(assignReq.restoreDealId, "");

  const reassignUndo = byId("reassign-brand-cross-deal-and-undo");
  const undoReq = fromJson(AssignDraftBrandSchema, reassignUndo.input["undo"] as JsonValue);
  assert.equal(undoReq.mutation?.baseRevision, 2n);
  assert.equal(undoReq.restoreDealId, "deal_qinghe_wudian");

  const reassignLegacy = byId("reassign-brand-legacy-additive");
  const legacyResult = fromJson(BrandAssignmentResultSchema, reassignLegacy.input["result"] as JsonValue, {
    ignoreUnknownFields: true,
  });
  assert.equal(legacyResult.receipt?.status, ReceiptStatus.APPLIED);
  assert.equal(legacyResult.previousBrandId, reassignLegacy.expect["previous_brand_id"]);
  assert.equal(legacyResult.previousDealId, reassignLegacy.expect["previous_deal_id"]);

  const reassignUnknown = byId("reassign-brand-unknown-status");
  assert.equal(
    fromJson(BrandAssignmentResultSchema, reassignUnknown.input["result_unspecified"] as JsonValue).receipt?.status,
    ReceiptStatus.UNSPECIFIED,
  );
  assert.throws(
    () => fromJson(BrandAssignmentResultSchema, reassignUnknown.input["result_future_enum"] as JsonValue),
    /enum/,
  );

  // 待辦改期
  const rescheduleDate = byId("reschedule-date-only");
  const dateAction = fromJson(TodoActionSchema, rescheduleDate.input["action"] as JsonValue);
  assert.equal(dateAction.kind, TodoActionKind.REPLY);
  assert.equal(dateAction.dueDate, "2026-12-22");
  assert.equal(dateAction.dueAt, undefined);

  const rescheduleTz = byId("reschedule-timezone-due-at");
  const tzTodo = fromJson(TodoCardSchema, rescheduleTz.input["todo"] as JsonValue);
  assert.ok(tzTodo.due?.dueAt);
  assert.equal(tzTodo.due?.dueDate, "");

  const rescheduleClear = byId("reschedule-clear-due-undo");
  const clearAction = fromJson(TodoActionSchema, rescheduleClear.input["undo_action"] as JsonValue);
  assert.equal(clearAction.clearDue, true);

  const rescheduleLegacy = byId("reschedule-legacy-additive");
  const legacyChangeDue = fromJson(ChatTodoChangeDueSchema, rescheduleLegacy.input["change_due"] as JsonValue, {
    ignoreUnknownFields: true,
  });
  assert.equal(legacyChangeDue.todoId, rescheduleLegacy.expect["todo_id"]);
  assert.equal(legacyChangeDue.dueDate, rescheduleLegacy.expect["due_date"]);
  assert.equal(legacyChangeDue.previousDueDate, rescheduleLegacy.expect["previous_due_date"]);
  assert.equal(legacyChangeDue.baseRevision, 1n);

  const rescheduleUnknown = byId("reschedule-unknown-status");
  assert.equal(fromJson(ReceiptSchema, rescheduleUnknown.input["receipt_unspecified"] as JsonValue).status, ReceiptStatus.UNSPECIFIED);
  assert.throws(() => fromJson(ReceiptSchema, rescheduleUnknown.input["receipt_future_enum"] as JsonValue), /enum/);

  for (const key of ["both_date_and_at", "clear_with_date", "invalid_calendar_date"]) {
    fromJson(TodoActionSchema, byId("reschedule-invalid-combos-rejected").input[key] as JsonValue);
  }
  fromJson(TodoActionSchema, byId("reschedule-missing-optional").input["action"] as JsonValue);
});
