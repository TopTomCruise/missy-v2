import { DurableObject } from "cloudflare:workers";
import { create, fromJson, toJson } from "@bufbuild/protobuf";
import type { JsonValue } from "@bufbuild/protobuf";
import { TimestampSchema, timestampFromDate } from "@bufbuild/protobuf/wkt";

import { SuppressionReason } from "../../contract/gen/ts/missy/v2/card_pb.js";

import {
  ApplyDealUpdateRequestSchema,
  DealUpdateApplyItemResultSchema,
  DealUpdateApplyResultSchema,
  DealUpdateStatus,
  DealUpdateSuggestionListSchema,
  DealUpdateSuggestionSchema,
  type DealUpdateApplyItemResult,
  type DealUpdateSuggestion,
} from "../../contract/gen/ts/missy/v2/deal_update_pb.js";
import { applySkipReason, dealUpdateItemMessage } from "./dealUpdateMessages";
import {
  CounterpartConfidence,
  DraftItemKind,
  DraftSchema,
  DraftState,
  SuggestedCounterpartSchema,
  type SuggestedCounterpart,
} from "../../contract/gen/ts/missy/v2/draft_pb.js";
import { assignDraftTodoDealResult, AssignDraftTodoDealSchema, autoAddTodosOnAssign, createTodoAutoPlan, draftAutoAssignmentStateMessage, undoDraftAutoActionsResult, UndoDraftAutoActionsSchema } from "./draftAutoActions";
import { insertTodoRow, todoCardMessage, type InsertTodoInput } from "./workspaceTodos";
import { GmailConnectionState } from "../../contract/gen/ts/missy/v2/gmail_pb.js";
import {
  ContactListSchema,
  ContactMutationResultSchema,
  ContactSchema,
  ContactState,
  CreateContactSchema,
  DeleteContactSchema,
  UpdateContactSchema,
  type Contact,
} from "../../contract/gen/ts/missy/v2/contact_pb.js";
import {
  AssignDraftBrandSchema,
  BrandAssignmentResultSchema,
  BrandAssignmentTarget,
  BrandListSchema,
  BrandMutationResultSchema,
  BrandSchema,
  CreateBrandRequestSchema,
  RenameBrandSchema,
  SetBrandNoteSchema,
  UndoCreateBrandResultSchema,
  type Brand,
} from "../../contract/gen/ts/missy/v2/brand_pb.js";
import {
  CreateDealSchema,
  DealListSchema,
  DealMutationResultSchema,
  DealSchema,
  DealSnapshotSchema,
  UndoCreateDealNoteResultSchema,
  UndoCreateDealResultSchema,
  AssignDraftSchema,
  DraftAssignmentSource,
  DraftAssignmentStatus,
  DraftAssignmentTarget,
  RenameDealSchema,
  ChangeDealStageSchema,
  CreateDealNoteSchema,
  DealNoteMutationResultSchema,
  DeleteDealNoteSchema,
  EditDealNoteSchema,
  DealStage,
  DealStageActor,
  DealStageChangeSchema,
  type DealStageChange,
  WorkspaceDealsSchema,
  type Deal,
} from "../../contract/gen/ts/missy/v2/deal_pb.js";
import {
  DecideDealProgressCandidateSchema,
  DismissDealStageSuggestionSchema,
  SetDealProgressSchema,
} from "../../contract/gen/ts/missy/v2/deal_progress_pb.js";
import { DecideExpectedCloseSuggestionSchema, SetExpectedCloseSchema, UndoExpectedCloseSchema } from "../../contract/gen/ts/missy/v2/expected_close_pb.js";
import {
  AttachmentEditAction,
  AttachmentState,
  FieldOwner,
  LetterAttachmentEditSchema,
  LetterChannel,
  LetterSchema,
  LetterEditSchema,
  LetterField,
  type FieldOwnership,
  type Letter,
  type LetterAttachment,
  type LetterParagraph,
  type Recipient,
  FieldOwnershipSchema,
  LetterAttachmentSchema,
  LetterParagraphSchema,
  RecipientSchema,
} from "../../contract/gen/ts/missy/v2/letter_pb.js";
import { LocalSourceRefSchema, type LocalSourceRef } from "../../contract/gen/ts/missy/v2/local_source_pb.js";
import { FacetEvidenceSchema, FacetEvidenceStatus, MeddicFacetSchema, MeddicFrameworkSchema, type FacetEvidence } from "../../contract/gen/ts/missy/v2/meddic_pb.js";
import { MutationRefSchema, ReceiptSchema, ReceiptStatus, type MutationRef, type Receipt } from "../../contract/gen/ts/missy/v2/mutation_pb.js";
import {
  PendingAnswerKind,
  PendingAnswerSchema,
  PendingQuestionSchema,
  PendingStatus,
  BrandFactActionKind,
  BrandFactActionSchema,
  BrandFactMutationResultSchema,
  BrandFactSchema,
  BrandFactSourceKind,
  BrandFactSourceSchema,
  BrandFactState,
  type BrandFact,
  type BrandFactSource,
  type PendingQuestion,
} from "../../contract/gen/ts/missy/v2/pending_pb.js";
import { SummaryPointSchema, SummarySchema } from "../../contract/gen/ts/missy/v2/summarization_pb.js";
import { RewriteAsk, SuggestionDecisionKind, SuggestionDecisionSchema, SuggestionOrigin, SuggestionSchema, SuggestionState } from "../../contract/gen/ts/missy/v2/suggestion_pb.js";
import {
  SegmentState,
  TranscriptionFailure,
  TranscriptionJobSchema,
  TranscriptionJobState,
  type RecordingSegment,
  RecordingSegmentSchema,
} from "../../contract/gen/ts/missy/v2/transcription_pb.js";
import {
  TranscriptCoverage,
  TranscriptMetaSchema,
  type TranscriptMeta,
} from "../../contract/gen/ts/missy/v2/transcript_pb.js";
import {
  TodoActionKind,
  TodoActionSchema,
  TodoCardSchema,
  TodoCloseSourceSchema,
  TodoDueSource,
  TodoDueState,
  TodoState,
  CreateTodoRequestSchema,
  TodoMutationResultSchema,
  UndoCreateTodoRequestSchema,
  UndoCreateTodoResultSchema,
  type TodoCard,
} from "../../contract/gen/ts/missy/v2/todo_pb.js";

import { runChatLookup, type ChatLookupHits, type ChatLookupRequest } from "./chatDirectory";
import { openBody, type CheckedBody } from "./body";
import { brandNoteText, deleteNote, insertNote, isImportedNote, lastNoteOn, loadNote, noteDate, noteMessages, noteText, updateNote } from "./dealNotes";
import type { PreSessionContext, WorkspaceContext } from "./auth";
import { brandInUse, checkNoteUndo, dealInUse, undoOnce } from "./undoCreate";
import { resolvedTodoDue, takeUnnamedDeal, todoWords, undoTodo } from "./chatTodos";
import { profileUpdateRequest, readProfile, updateProfile, type ProfileFields } from "./userProfile";
import { companyInfoBatchRequest, companyInfoSearchRequest, companyInfoUndoRequest, companyInfoUpdateRequest, listCompanyInfoWire, saveCompanyInfoBatch, searchCompanyInfo, undoCompanyInfoBatch, updateCompanyInfo, type CompanyInfoRecord } from "./companyInfo"; import { changeCompanyInfoState, companyInfoLibraryWire, companyInfoStateRequest, nextCompanyInfoPurgeMs, purgeExpiredCompanyInfo, withoutRetiredCompanyInfo, type SpokenTurn } from "./companyInfoManage";
import { dismissedTodosByDeal } from "./dismissedTodos";
import { MorningBriefActionKind, MorningBriefActionSchema, MorningBriefSchema, PendingMailActionSchema } from "../../contract/gen/ts/missy/v2/brief_pb.js";
import { runMorningBrief } from "./briefRun";
import { readMeetingPrepContext } from "./meetingPrepStore";
import { runBudgetedMailRead, runDoorbellMailCheck } from "./mailJudgeRun";
import { applyPendingMailAction, enforceGmailExpiry, forgetMail, gmailExpiryNotice, lastMailOn, listPendingMails, mailCircleJson, mailMessages, nextMailAlarmMs, nextMailPurgeMs, resetMailSyncOnConnect, waitingMailsJson } from "./mailStore";
import type { DoorbellHint } from "./mailSync";
import { ImportOpportunityActionKind, ImportOpportunityActionSchema } from "../../contract/gen/ts/missy/v2/brand_import_pb.js";
import { actOnOpportunity, forgetDealOpportunities, importOpportunityListJson, nextOpportunityExpiryMs, prepareOpportunityBatch, purgeExpiredOpportunities, storeOpportunityBatch, type OpportunityPick } from "./importOpportunities"; import { evaluateTimeWatches, listWatchesJson, nextWatchAlarmMs, pendingWatchBriefNotices, runWatchOp, type WatchOpBody, type WatchOpKind } from "./watches";
import { actOnBrief, briefDay, ensureBriefScheduled, nextBriefRunMs, readBrief, syncFollowUpBriefItems } from "./morningBrief";
import {
  CONTACT_STATE_ACTIVE,
  decideContactCreate,
  normalizeContactInput,
  type ContactCandidate,
  type ContactWriteInput,
} from "./contacts";
import { resolveDraftRecipients, selectDraftContacts } from "./draftContacts";
import { dealMeddic, facetEvidenceMessage, pendingMessage, sourceRefFrom } from "./draftEvidence";
import { jsonArray, maybeNum, maybeText, num, text } from "./rows";
import { writeContactDelete, writeContactUpdate, type ContactRow, type ContactWritePort } from "./contactWrites";
import { refitRecipients } from "./letterRecipients";
import {
  UNNAMED_BRAND_DISPLAY_NAME,
  resolveBrandAssignment,
  type BrandAssignmentProblem,
  type BrandRef,
  type BrandSelection,
} from "./brands";
import {
  decideDealUpdateApply,
  parseStoredApplyOutcomes,
  type ApplyBrandSnapshot,
  type ApplyFactSnapshot,
  type ApplyItemOutcome,
  type ApplyLetterSnapshot,
  type ApplyPendingSnapshot,
  type ApplyTodoSnapshot,
  type SuggestionApplyStatus,
} from "./dealUpdateApply";
import {
  DEAL_UPDATE_TIMEZONE,
  MAX_UPDATE_FACT_TEXT_CHARS,
  type DealUpdateDealContext,
  type DealUpdatePlanItem,
} from "./dealUpdateProtocol";
import * as dealClose from "./dealExpectedClose";
import { receiptEntityId } from "./receiptEntity";
import {
  applySuggestedProgress,
  dealProgress,
  decideProgressCandidate,
  dismissStageSuggestion,
  moveDraftProgress,
  purgeExpiredProgressQuotes,
  recordDraftProgress,
  progressApplyInput,
  progressContext,
  type ProgressOperation,
  writeDealProgress,
} from "./dealProgress";
import { nextCandidateExpiryMs } from "./dealProgressCandidates";
import { dealAutoActions, draftAutoActions } from "./dealAutoActions";
import { loadSimilarCandidates, recordDraftAutoEntityFacts, resolveAndCreateDraftEntities } from "./entityAutoSql";
import { autoUndoExtras } from "./dealAutoUndo";
import { dealStageHistoryMessages } from "./dealRead";
import { answerProgressAsk as execAnswerProgressAsk, getProgressAsk as execGetProgressAsk, hasProgressAskForDraftDeal, listProgressAsks as execListProgressAsks, lookupProgressAskReceipt, nextProgressAskQuoteExpiryMs, purgeExpiredProgressAskQuotes, retireDraftProgressAsksForMove, saveProgressAsk as execSaveProgressAsk, undoProgressAsk as execUndoProgressAsk, type ProgressAskOperation, type SaveProgressAskInput } from "./progressAsk"; import { loadProgressAskEvalContext } from "./progressAskSql"; import { AnswerProgressAskRequestSchema, ListProgressAsksResponseSchema, ProgressAskSchema, UndoProgressAskRequestSchema, type ProgressAskIntent, type ProgressAskStatus } from "../../contract/gen/ts/missy/v2/progress_ask_pb.js";
import { moveDraftStage, nextStageQuoteExpiryMs, purgeExpiredStageQuotes, recordDraftStage, recordHumanStageChange } from "./dealStageAuto";
import type { DealWriteHost } from "./dealWriteHost";
import { writeExpectedClose, type CloseEdit, type CloseOperation } from "./dealExpectedCloseWrites";
import type { Env } from "./env";
import { ApiError } from "./errors";
import { admitRecording, applyPrivateDeletion, deletionScopeForRoute, rejectIfPrivatelyDeleted } from "./privateDeletion";
import { DeletePrivateDraftSchema } from "../../contract/gen/ts/missy/v2/draft_request_pb.js";
import type { GmailConnectionRecord } from "./gmail";
import { expireGmail, loadGmailConnection, markGmailExpiryReminded, saveGmailConnectionRow, writeGmailAccessToken } from "./gmailStore";
import {
  resolveAssignment,
  type AssignmentProblem,
  type AssignmentRequest,
} from "./deals";
import {
  BrandFactId,
  BrandId,
  ContactId,
  DeviceId,
  DealId,
  DraftId,
  LetterId,
  NoteId,
  PendingId,
  RecordingId,
  SuggestionId,
  TodoId,
  brandFactIdFor,
  customerHopeFactIdFor,
  draftIdFor,
  evidenceIdFor,
  isSafeIdPart,
  letterIdFor,
  mintContactId,
  mintDealId,
  mintId,
  mintSuggestionId,
  mintTraceId,
  pendingIdFor,
  todoIdFor,
  transcriptIdFor,
  WorkspaceId,
} from "./ids";
import { logUpstreamCleanupStuck } from "./log";
import { migrate, type SqlExecutor } from "./migrations";
import { MAX_SOURCE_EXCERPT_CHARS, MAX_DEAL_FACTS, type DraftPlan, type PlanAttachment, type PlanBrand, type PlanDeal, type PlanDealFact, type PlanDismissedTodo, type PlanRecipient, type PlanSourceRef } from "./providers/llm";
import {
  createSonioxCleanupClient,
  type CleanupResource,
  type CleanupState,
  type SonioxCleanupClient,
} from "./providers/soniox-cleanup";
import { ZdrEndpoint, whitelistedSpecs } from "./providers/zdr";
import { createProviders } from "./providers/index";
import { cleanupLedger, nextAsyncAlarmMs, runAsyncTranscription } from "./asyncTranscription";
import { pushDeviceToken, registerPushDevice, revokeAllPushDevices, revokePushDevice } from "./pushStore";
import {
  assertLegacyUploadAllowed,
  claimSegmentUpload,
  completeSegmentSubmission,
  confirmTranscriptionJson,
  failSegmentClaim,
  expireTranscriptIfDue,
  getTranscriptionJson,
  prepareDraftRetry,
  pullTranscriptionJson,
  recordLegacySegment,
  releaseSegmentClaim,
  skipTranscriptionSegment,
  type ClaimSegmentResult,
  type CompleteSegmentResult,
} from "./asyncTranscriptionStore";
import { DIRECTORY_OBJECT_NAME } from "./directory-do";
import { brandDisplayName, brandNameErrorReason, contactInputErrorReason, contactStateFromDb, dealShortName, shortNameErrorReason } from "./workspaceInputs";

type Row = Record<string, unknown>;

interface DealRow {
  dealId: DealId;
  brandId: BrandId;
  shortName: string;
  stage: DealStage;
  stageHuman: boolean;
  stageRevision: number;
  notesRevision: number;
  revision: number;
  createdAt: string;
  updatedAt: string;
}

interface BrandRow {
  brandId: BrandId;
  displayName: string;
  note: string;
  revision: number;
  createdAt: string;
  updatedAt: string;
}

/** 待刪登記後先等 30 分鐘（10 分鐘音訊＋10 分鐘輪詢＋上傳緩衝）讓請求自己刪；中止才由 alarm 接手。 */
const CLEANUP_RETRY_BASE_MS = 60_000;
const CLEANUP_ORPHAN_DELAY_MS = 30 * 60_000;
const CLEANUP_RETRY_MAX_MS = 60 * 60_000;
const CLEANUP_STUCK_MS = 24 * 60 * 60_000;

/**
 * 手機的版本不會與雲端同步更新，客戶端多帶的新欄位必須被忽略（Additive-only），
 * 只有型別或列舉值真的認不得時才擋下。
 */
const JSON_READ = { ignoreUnknownFields: true } as const;

interface StoredTerminologySuggestion {
  readonly term: string;
  readonly heardAs: string;
  readonly line: number;
}

/** 草稿建議的詞存在 draft 的 JSON 欄位；壞資料當空陣列，不拖垮整份草稿讀取。 */
function parseStoredTerminologySuggestions(raw: string | null): StoredTerminologySuggestion[] {
  if (raw === null) return [];
  let parsed: unknown;
  try {
    parsed = JSON.parse(raw) as unknown;
  } catch {
    return [];
  }
  if (!Array.isArray(parsed)) return [];
  const result: StoredTerminologySuggestion[] = [];
  for (const item of parsed) {
    if (typeof item !== "object" || item === null || Array.isArray(item)) continue;
    const entry = item as Record<string, unknown>;
    const term = typeof entry["term"] === "string" ? entry["term"].trim() : "";
    const heardAs = typeof entry["heardAs"] === "string" ? entry["heardAs"].trim() : "";
    const line = entry["line"];
    if (term.length === 0 || heardAs.length === 0 || typeof line !== "number" || !Number.isInteger(line) || line < 1) continue;
    result.push({ term, heardAs, line });
    if (result.length >= 3) break;
  }
  return result;
}

function recipientsFrom(raw: string): Recipient[] {
  return jsonArray(raw).map((item) => fromJson(RecipientSchema, item));
}

function paragraphsFrom(raw: string): LetterParagraph[] {
  return jsonArray(raw).map((item) => fromJson(LetterParagraphSchema, item));
}

function attachmentsFrom(raw: string): LetterAttachment[] {
  return jsonArray(raw).map((item) => fromJson(LetterAttachmentSchema, item));
}

function ownershipFrom(raw: string): FieldOwnership[] {
  return jsonArray(raw).map((item) => fromJson(FieldOwnershipSchema, item));
}

/** 客戶希望的來源；舊資料沒有這個欄位，缺了就當沒有來源，不捏造。 */
function factSourceFrom(raw: string | null): BrandFactSource | null {
  return raw === null ? null : fromJson(BrandFactSourceSchema, JSON.parse(raw) as JsonValue, JSON_READ);
}

/** 缺欄位（升級前的舊資料）與 UNSPECIFIED 一律當已確認：舊事實都已經過人確認歸案。 */
function factStateOf(row: unknown): BrandFactState {
  const raw = maybeNum(row, "state") ?? BrandFactState.CONFIRMED;
  return raw === BrandFactState.UNSPECIFIED ? BrandFactState.CONFIRMED : (raw as BrandFactState);
}

function factRevisionOf(row: unknown): number {
  return maybeNum(row, "revision") ?? 1;
}

/** 兩個時間字串是不是同一個瞬間：同一台手機重按、兩台各自選了隔日 09:00 都算。 */
function sameInstant(left: string | null, right: string): boolean {
  if (left === null) return false;
  const leftMs = Date.parse(left);
  const rightMs = Date.parse(right);
  return Number.isFinite(leftMs) && leftMs === rightMs;
}

function recipientsJson(recipients: readonly Recipient[]): string {
  return JSON.stringify(recipients.map((recipient) => toJson(RecipientSchema, recipient)));
}

function paragraphsJson(paragraphs: readonly LetterParagraph[]): string {
  return JSON.stringify(paragraphs.map((paragraph) => toJson(LetterParagraphSchema, paragraph)));
}

function attachmentsJson(attachments: readonly LetterAttachment[]): string {
  return JSON.stringify(attachments.map((attachment) => toJson(LetterAttachmentSchema, attachment)));
}

function ownershipJson(ownership: readonly FieldOwnership[]): string {
  return JSON.stringify(ownership.map((entry) => toJson(FieldOwnershipSchema, entry)));
}

const LETTER_FIELD_NAME: Record<LetterField, string> = {
  [LetterField.UNSPECIFIED]: "unspecified",
  [LetterField.TO]: "to",
  [LetterField.CC]: "cc",
  [LetterField.BCC]: "bcc",
  [LetterField.SUBJECT]: "subject",
  [LetterField.BODY]: "body",
  [LetterField.ATTACHMENTS]: "attachments",
};

/** 把某個欄位標成人改過；同一欄位只留最後一次。 */
function upsertOwnership(
  ownership: readonly FieldOwnership[],
  field: LetterField,
  revision: number,
): FieldOwnership[] {
  const next = ownership.filter((entry) => entry.field !== field);
  next.push(create(FieldOwnershipSchema, { field, owner: FieldOwner.HUMAN, revision: BigInt(revision) }));
  return next;
}

export interface SegmentIngest {
  readonly recordingId: RecordingId;
  readonly index: number;
  readonly deviceId: string | null;
  readonly startMs: number;
  readonly endMs: number;
  readonly localDigest: string;
  readonly state: SegmentState;
  readonly failure: TranscriptionFailure | null;
  readonly transcribedAt: string | null;
}

export interface DraftIngest {
  readonly recordingId: RecordingId;
  /** 手機已經知道的品牌；null＝讓模型從這個帳號的既有品牌挑一個或提案。 */
  readonly requestedBrandId: BrandId | null;
  readonly requestedDealId?: DealId | null;
  /** 未指定品牌時的穩定鍵（每場錄音各自一個）；也是「系統猜的新品牌」暫放的鍵。 */
  readonly fallbackBrandId: BrandId;
  readonly deviceId: string;
  readonly plan: DraftPlan;
  /** 這一場的會議時間；客戶希望的來源要用它，由路由帶進來。 */
  readonly startedAt: string;
  readonly durationMs: number;
  readonly segmentCount: number;
  readonly missingRanges: readonly { readonly startMs: number; readonly endMs: number }[];
  readonly completedAt: string;
}

export interface DraftIngestResult {
  /** false 代表同一場錄音已有草稿：重放不會產生第二份。 */
  readonly created: boolean;
  readonly draftJson: string;
}

export interface LetterFieldSnapshot {
  readonly revision: number;
  readonly originalText: string;
}

export interface SuggestionIngest {
  readonly letterId: LetterId;
  readonly field: LetterField;
  readonly paragraphIndex: number;
  readonly baseRevision: number;
  readonly origin: SuggestionOrigin;
  readonly ask: RewriteAsk;
  readonly proposedText: string;
  readonly proposedAttachments: readonly PlanAttachment[];
  readonly proposedRecipients: readonly PlanRecipient[];
}

export interface DealUpdateIngest {
  readonly dealId: DealId;
  readonly clientMutationId: string;
  readonly items: readonly DealUpdatePlanItem[];
  readonly createdAt: string;
  readonly expiresAt: string;
}

export type BeginDealUpdateOutcome =
  | { readonly kind: "replayed"; readonly suggestionJson: string }
  | { readonly kind: "busy"; readonly retryAfterMs: number }
  | { readonly kind: "acquired"; readonly claim: ClaimHandover; readonly context: DealUpdateDealContext };

function pendingApplyStatusOf(status: number): ApplyPendingSnapshot["status"] {
  switch (status) {
    case PendingStatus.OPEN:
      return "open";
    case PendingStatus.ANSWERED:
      return "answered";
    case PendingStatus.NOT_DISCUSSED:
      return "not_discussed";
    case PendingStatus.NEVER_ASK_AGAIN:
      return "never_ask_again";
    default:
      return "answered";
  }
}

function dealUpdateApplyStatusOf(status: DealUpdateStatus): SuggestionApplyStatus {
  switch (status) {
    case DealUpdateStatus.PENDING:
      return "pending";
    case DealUpdateStatus.APPLIED:
      return "applied";
    case DealUpdateStatus.NO_SUGGESTION:
    case DealUpdateStatus.UNSPECIFIED:
      return "no_suggestion";
    case DealUpdateStatus.EXPIRED:
      return "expired";
    case DealUpdateStatus.DISMISSED:
      return "dismissed";
    default: {
      const _exhaustive: never = status;
      throw new Error(`未知的更新建議狀態：${String(_exhaustive)}`);
    }
  }
}

interface LetterRow {
  letterId: LetterId;
  draftId: DraftId;
  channel: LetterChannel;
  subject: string;
  revision: number;
  to: Recipient[];
  cc: Recipient[];
  bcc: Recipient[];
  paragraphs: LetterParagraph[];
  attachments: LetterAttachment[];
  ownership: FieldOwnership[];
}

interface LetterFieldChange {
  readonly field: LetterField;
  readonly text?: string;
  readonly paragraphIndex?: number;
  readonly recipients?: readonly Recipient[];
}

interface SuggestionRow {
  suggestionId: SuggestionId;
  letterId: LetterId;
  field: LetterField;
  paragraphIndex: number;
  originalText: string;
  proposedText: string;
  proposedAttachments: LetterAttachment[];
  proposedRecipients: Recipient[];
  state: SuggestionState;
  origin: SuggestionOrigin;
  ask: RewriteAsk;
  baseRevision: number;
}

/**
 * 回執綁定的「操作」＝端點（跟 app.ts 的 route 同名）：同一個 client_mutation_id
 * 換一個端點重用要拒絕，不能把信稿的回執當成歸案的回執回給手機。
 * 同一個端點的不同階段（例如待辦回覆的兩段）算同一個操作。
 */
type ReceiptOperation =
  | "suggestion_decision"
  | "pending_answer"
  | "todo_action"
  | "letter_edit"
  | "letter_attachment_edit"
  | "deal_create"
  | "todo_create"
  | "deal_rename"
  | "deal_stage"
  | CloseOperation | ProgressOperation | ProgressAskOperation
  | "deal_note_create"
  | "deal_note_edit"
  | "deal_note_delete"
  | "brand_note"
  | "draft_assign"
  | "brand_rename"
  | "brand_create"
  | "contact_create"
  | "contact_edit"
  | "contact_delete"
  | "draft_brand_assign"
  | "brand_fact_action"
  | "deal_update_apply" | "private_deletion" | "brief_action" | "import_opportunity_action" | "watch_create" | "watch_update" | "watch_stop" | "watch_resume" | "watch_undo_create" | "watch_trigger_meeting" | "draft_auto_undo" | "draft_todo_assign" | "profile_update" | "company_info_batch" | "company_info_update" | "company_info_undo" | "company_info_state";

/**
 * v7 之後才有的操作（案子、品牌）：更早寫的舊回執沒有操作名（NULL），
 * 它們只可能是純回執，遇到這幾個操作一定是不符。
 */
const LATER_RECEIPT_OPERATIONS: ReadonlySet<ReceiptOperation> = new Set([
  "deal_create",
  "deal_rename",
  "deal_stage",
  "deal_close_set", "deal_close_undo", "deal_close_decide", "deal_progress_set", "deal_progress_dismiss", "deal_progress_decide", "progress_ask_answer", "progress_ask_undo",
  "deal_note_create",
  "deal_note_edit",
  "deal_note_delete",
  "brand_note",
  "draft_assign",
  "brand_rename",
  "brand_create",
  "contact_create",
  "contact_edit", "watch_create", "watch_update", "watch_stop", "watch_resume", "watch_undo_create", "watch_trigger_meeting",
  "contact_delete",
  "draft_brand_assign",
  "brand_fact_action",
  "deal_update_apply", "private_deletion", "brief_action", "import_opportunity_action", "draft_auto_undo", "draft_todo_assign", "profile_update", "company_info_batch", "company_info_update", "company_info_undo", "company_info_state",
]);

/**
 * 「先查回執 → 叫模型／扣額度 → 寫回執」的每一條路徑共用同一個「處理中」記號（票 #164）。
 * 鍵就是那個動作的重放身分：`client_mutation_id`，或本來就有唯一鍵的路徑
 * （錄音產生草稿用 recording_id，那條路徑沒有 mutation）。
 */
export type ClaimedOperation = ReceiptOperation | "letter_rewrite" | "draft_create" | "deal_update_suggest";

export interface MutationClaim {
  readonly key: string;
  readonly operation: ClaimedOperation;
  readonly entityId: string;
}

/** 搶到記號的憑證：帶著它才能把結果寫回那一列（中途被接手時不覆蓋對方的結果）。 */
export interface ClaimHandover extends MutationClaim {
  /** 搶到的那一刻；同時是這一列的擁有憑證（接手後就對不上）。 */
  readonly token: string;
}

export type ClaimOutcome =
  | { readonly kind: "acquired"; readonly claim: ClaimHandover }
  | { readonly kind: "busy"; readonly retryAfterMs: number }
  | { readonly kind: "replayed"; readonly resultJson: string };

/**
 * 記號的有效期：超過就當上一次請求死在半路，下一個同一個 id 的請求接手做完，不會永久卡住。
 * 要比任何一次模型呼叫長（上游讀取逾時 180 秒）才不會把還在跑的第一筆踢掉。
 */
export const CLAIM_IN_PROGRESS_MS = 5 * 60_000;

/** 完成的結果留這麼久，供同一個 id 重放；更久的長期來源還是回執與草稿表。 */
export const CLAIM_RETENTION_MS = 24 * 60 * 60_000;

/**
 * 「還在處理」時請手機多久之後再問一次（票 #164 退修）。
 *
 * 這個數字和上面那個接手期限是兩件事：期限是「多久沒動靜就換人做」，
 * 這裡是「多久問一次好了沒」。回期限本身（好幾分鐘）會讓手機空等整段時間——
 * 第一筆往往幾秒就做完，等到的卻是 5 分鐘後才再問。
 */
export const CLAIM_POLL_MS = 1_000;

/**
 * 每個 Workspace 一個 DO：業務狀態只在這裡的 SQLite，租戶隔離靠「名字就是 workspace id」。
 * 所有方法都收 `WorkspaceContext`，第一步就 `authorize()`：先用自己的名字對帳，再比對登入世代；
 * 就算上層不小心把別人的 context 送進來，這裡也只會看到自己的資料（回 403／404，不透露對方存在）。
 */
export class WorkspaceDO extends DurableObject<Env> {
  readonly #workspaceId: WorkspaceId;
  #alarmRunning = false;

  constructor(state: DurableObjectState, env: Env) {
    super(state, env);
    const name = state.id.name;
    if (!name) throw new Error("WorkspaceDO 必須以 workspace id 建立（idFromName）");
    const workspaceId = WorkspaceId.parse(name);
    if (!workspaceId) throw new Error("WorkspaceDO 的名字不是合法 workspace id");
    this.#workspaceId = workspaceId;
    state.blockConcurrencyWhile(async () => {
      // 一版的 DDL 與版本號要一起成立：中斷時整版回滾（DO 內不允許 SQL 的 BEGIN／COMMIT），
      // 再加上 migrations 自身的重跑守衛，兩種半套狀態都收斂得回來。
      this.ctx.storage.transactionSync(() => migrate(this.sql()));
    });
  }

  private sql(): SqlExecutor {
    // SqlStorage 與遷移用最小介面同構；轉一次讓 migrations 也能以純 SQLite 測試重用。
    return this.ctx.storage.sql as unknown as SqlExecutor;
  }

  /**
   * 每一個收 `WorkspaceContext` 的公開方法第一步都要呼叫這裡：
   * ① 用自己的名字對帳（租戶隔離）② 比對登入世代（「登出所有裝置」之後舊 token 一律 401）。
   *
   * 世代放在這種「每個已認證請求本來就會讀一次自己的 DO」的路徑上，不是每個請求多一次 RPC。
   * `lint`（scripts/checkRules.mjs）擋掉忘了先呼叫這裡的新方法。
   */
  private authorize(ctx: WorkspaceContext): WorkspaceId {
    if (ctx.workspaceId !== this.#workspaceId) throw ApiError.workspaceMismatch();
    if (ctx.generation !== this.sessionGeneration()) throw ApiError.unauthorized("這個登入已失效，請重新登入");
    return ctx.workspaceId;
  }

  /** 目前登入世代；表只有一列，不是數字就是資料壞了。 */
  private sessionGeneration(): number {
    return num(this.sql().exec("SELECT generation FROM session_generation WHERE id = 1").one(), "generation");
  }

  /**
   * 只驗身分、不動任何資料。給「還沒碰到業務狀態就要先扣全域配額或叫上游」的路徑用，
   * 也用在回應換發新登入之前：沒有這一步，已撤銷的登入可以在 authorize() 之前就把
   * 其他租戶的額度燒掉，或先拿到一個新的 30 天登入。
   */
  async assertSession(ctx: WorkspaceContext): Promise<void> {
    this.authorize(ctx);
  }

  /**
   * 登出所有裝置：世代 +1，之前發出的登入（含呼叫的這台）下一個請求就 401。
   * 只增不減，所以重複呼叫不會把「重送之前才登入的裝置」也撤銷：重送的登入已不在目前世代，
   * 在 `authorize()` 就被擋下，不會走到這裡再加一次。
   */
  async revokeAllSessions(ctx: WorkspaceContext): Promise<number> {
    this.authorize(ctx);
    const next = this.ctx.storage.transactionSync(() => {
      const next = this.sessionGeneration() + 1;
      this.sql().exec("UPDATE session_generation SET generation = ? WHERE id = 1", next);
      revokeAllPushDevices(this.sql(), this.#workspaceId);
      return next;
    });
    await this.env.DIRECTORY.get(this.env.DIRECTORY.idFromName("directory")).releaseWorkspacePushTokens(this.#workspaceId);
    return next;
  }

  /** 票 #487：登記／輪替 FCM 權杖；同一裝置只留最新一個，舊權杖同步釋放全域歸屬。 */
  async registerPushDevice(ctx: WorkspaceContext, token: string): Promise<void> { this.authorize(ctx); const deviceId = ctx.deviceId; if (deviceId === null) throw ApiError.badRequest("缺少裝置 id"); const nowIso = new Date().toISOString(); const previous = pushDeviceToken(this.sql(), this.#workspaceId, deviceId); const directory = this.env.DIRECTORY.get(this.env.DIRECTORY.idFromName("directory")); await directory.claimPushToken({ token, workspaceId: this.#workspaceId, deviceId, nowIso }); this.ctx.storage.transactionSync(() => registerPushDevice(this.sql(), { workspaceId: this.#workspaceId, deviceId, token, nowIso })); if (previous !== null && previous !== token) await directory.releasePushTokens({ workspaceId: this.#workspaceId, tokens: [previous] }); }

  /** 票 #487：登出／換帳號立刻註銷這台裝置在這個 workspace 的權杖。 */
  async revokePushDevice(ctx: WorkspaceContext): Promise<void> { this.authorize(ctx); const deviceId = ctx.deviceId; if (deviceId === null) return; this.ctx.storage.transactionSync(() => revokePushDevice(this.sql(), this.#workspaceId, deviceId)); await this.env.DIRECTORY.get(this.env.DIRECTORY.idFromName("directory")).releasePushDevice({ workspaceId: this.#workspaceId, deviceId }); }

  /**
   * 發登入前讀目前的世代（兩個登入端點用）。登入還沒有 session，這裡只讀一個整數、
   * 不碰任何業務資料；workspace 由驗簽後的身分推導（Google 的 `sub`）或本機 dev 指定。
   */
  async sessionGenerationForLogin(pre: PreSessionContext): Promise<number> {
    if (pre.workspaceId !== this.#workspaceId) throw ApiError.workspaceMismatch();
    return this.sessionGeneration();
  }
  // ---------------------------------------------------------------- 轉寫進度

  async getTranscription(ctx: WorkspaceContext, recordingId: string): Promise<string> { this.authorize(ctx); return getTranscriptionJson(this.sql(), this.#workspaceId, recordingId); }

  async assertTranscriptionWritable(ctx: WorkspaceContext, recordingId: string, index: number, localDigest: string): Promise<void> {
    this.authorize(ctx); const parsed = RecordingId.parse(recordingId);
    if (!parsed) throw ApiError.badRequest("recording_id 格式不正確");
    assertLegacyUploadAllowed(this.sql(), parsed, index, localDigest, new Date().toISOString());
  }
  /** 票 #486：先在上傳前卡位（同 digest 重送回既有狀態，不重複送上游／扣額度）。 */
  async claimSegmentUpload(ctx: WorkspaceContext, input: { readonly recordingId: string; readonly index: number; readonly startMs: number; readonly endMs: number; readonly localDigest: string; readonly draftContextJson: string }): Promise<ClaimSegmentResult> {
    this.authorize(ctx);
    const recordingId = RecordingId.parse(input.recordingId);
    if (!recordingId) throw ApiError.badRequest("recording_id 格式不正確");
    return claimSegmentUpload(this.sql(), { workspaceId: this.#workspaceId, recordingId, index: input.index, deviceId: ctx.deviceId, startMs: input.startMs, endMs: input.endMs, localDigest: input.localDigest, draftContextJson: input.draftContextJson, nowIso: new Date().toISOString() });
  }

  async releaseSegmentClaim(ctx: WorkspaceContext, recordingId: string, index: number): Promise<void> { this.authorize(ctx); releaseSegmentClaim(this.sql(), recordingId, index); }

  async completeSegmentSubmission(ctx: WorkspaceContext, input: { readonly recordingId: string; readonly index: number; readonly outcome: { readonly ok: true; readonly transcriptionId: string; readonly fileId: string; readonly quotaDay: string; readonly reservedMs: number } | { readonly ok: false; readonly failure: TranscriptionFailure } }): Promise<CompleteSegmentResult> {
    this.authorize(ctx);
    const recordingId = RecordingId.parse(input.recordingId);
    if (!recordingId) throw ApiError.badRequest("recording_id 格式不正確");
    const json = completeSegmentSubmission(this.sql(), { workspaceId: this.#workspaceId, recordingId, index: input.index, nowIso: new Date().toISOString(), outcome: input.outcome });
    await this.scheduleEarliestAlarm();
    return json;
  }

  async failSegmentClaim(ctx: WorkspaceContext, recordingId: string, index: number, failure: TranscriptionFailure): Promise<string> {
    this.authorize(ctx);
    const parsed = RecordingId.parse(recordingId);
    if (!parsed) throw ApiError.badRequest("recording_id 格式不正確");
    const json = failSegmentClaim(this.sql(), this.#workspaceId, parsed, index, failure, new Date().toISOString());
    await this.scheduleEarliestAlarm();
    return json;
  }

  async ingestLegacySegment(ctx: WorkspaceContext, input: { readonly recordingId: string; readonly index: number; readonly startMs: number; readonly endMs: number; readonly localDigest: string; readonly state: SegmentState; readonly failure: TranscriptionFailure | null; readonly transcribedAt: string | null }): Promise<string> {
    this.authorize(ctx);
    const recordingId = RecordingId.parse(input.recordingId);
    if (!recordingId) throw ApiError.badRequest("recording_id 格式不正確");
    return recordLegacySegment(this.sql(), { workspaceId: this.#workspaceId, recordingId, index: input.index, deviceId: ctx.deviceId, startMs: input.startMs, endMs: input.endMs, localDigest: input.localDigest, state: input.state, failure: input.failure, transcribedAt: input.transcribedAt, nowIso: new Date().toISOString() });
  }

  async pullTranscription(ctx: WorkspaceContext, recordingId: string, retry = false): Promise<string> {
    this.authorize(ctx);
    if (retry) {
      const parsed = RecordingId.parse(recordingId);
      if (parsed && prepareDraftRetry(this.sql(), parsed, new Date().toISOString())) {
        await this.runAsyncTranscriptionWork(Date.now(), parsed);
        await this.scheduleEarliestAlarm();
      }
    }
    // 兩個 await 期間可能已登出所有裝置：回正文前再對一次世代，撤權後一律 401 不帶內容。
    this.authorize(ctx);
    // 等待期間也可能已跨過期限：回正文前用當下時間清暫存並回 EXPIRED，不帶逐字稿。
    const recordId = RecordingId.parse(recordingId);
    if (recordId) expireTranscriptIfDue(this.sql(), recordId, new Date().toISOString());
    return pullTranscriptionJson(this.sql(), this.#workspaceId, recordingId);
  }

  async confirmTranscription(ctx: WorkspaceContext, recordingId: string, request: { readonly draftId: string; readonly segmentIndices: readonly number[] }): Promise<string> {
    this.authorize(ctx);
    const json = confirmTranscriptionJson(this.sql(), recordingId, request, new Date().toISOString());
    await this.scheduleEarliestAlarm();
    return json;
  }

  /** 票 #503：使用者明確略過背景轉錄失敗的那一段；狀態與晚到結果的守門在 asyncTranscriptionStore。 */
  async skipTranscriptionSegment(ctx: WorkspaceContext, recordingId: string, index: number): Promise<string> {
    this.authorize(ctx);
    const parsed = RecordingId.parse(recordingId);
    if (!parsed) throw ApiError.badRequest("recording_id 格式不正確");
    const nowMs = Date.now();
    const outcome = this.ctx.storage.transactionSync(() =>
      skipTranscriptionSegment(this.sql(), this.#workspaceId, parsed, index, new Date(nowMs).toISOString()),
    );
    if (outcome.refund !== null) {
      const directory = this.env.DIRECTORY.get(this.env.DIRECTORY.idFromName(DIRECTORY_OBJECT_NAME));
      await directory.settle({ day: outcome.refund.day, audioMsDelta: -outcome.refund.reservedMs });
    }
    if (outcome.discard !== null) {
      const providers = createProviders(this.env, undefined, this.#workspaceId);
      await providers.stt.discard({
        workspaceId: this.#workspaceId,
        traceId: mintTraceId(),
        ...outcome.discard,
        cleanup: cleanupLedger(this.sql()),
      });
    }
    await this.scheduleEarliestAlarm();
    return outcome.json;
  }
  // ---------------------------------------------------------------- 上游刪除待辦

  /**
   * 逐字稿取回後，Soniox 的轉寫與檔案必須刪掉（Soniox 沒有零留存開關）。
   * 供應商拿到 id 的當下就呼叫這裡登記；請求中途中止時，alarm 仍會接手刪除。
   * 只存 id，不存任何內容。
   */
  async trackPendingCleanup(ctx: WorkspaceContext, resource: CleanupResource, externalId: string): Promise<void> {
    this.authorize(ctx);
    if (resource !== "transcription" && resource !== "file") throw ApiError.badRequest("上游資源種類不正確");
    if (externalId.length === 0 || externalId.length > 128) throw ApiError.badRequest("上游資源 id 格式不正確");
    this.sql().exec(
      `INSERT OR IGNORE INTO pending_cleanup (resource, external_id, created_at, attempts) VALUES (?, ?, ?, 0)`,
      resource,
      externalId,
      new Date().toISOString(),
    );
    // 給進行中的請求 30 分鐘完成與自行刪除；真的中止了再由 alarm 接手。
    // 一律走共用排程器，由它讀目前所有期限取最早（只准提早，不覆蓋成更晚）。
    // alarm 執行中登記的新檔由 alarm 尾端統一重讀再排。
    if (!this.#alarmRunning) await this.scheduleEarliestAlarm();
  }

  /** DELETE 成功（含 404 已刪）後銷帳。 */
  async clearPendingCleanup(ctx: WorkspaceContext, resource: CleanupResource, externalId: string): Promise<void> {
    this.authorize(ctx);
    this.sql().exec("DELETE FROM pending_cleanup WHERE resource = ? AND external_id = ?", resource, externalId);
  }

  /** DO alarm：把到期未處理的更新建議清成無內容記號，並重試所有待刪資源（成功清掉、失敗加倍退避）。 */
  override async alarm(): Promise<void> {
    this.#alarmRunning = true;
    let retryDeadline: number | null = null;
    try {
      retryDeadline = await this.runAlarmWork();
      const transaction = <T>(work: () => T): T => this.ctx.storage.transactionSync(work);
      // 票 #433：先讀信（設上限，不擋早報）；還有沒處理完的下一分鐘接著做。
      await runBudgetedMailRead(this.env, this.#workspaceId, this.sql(), transaction);
      // 票 #431：放最後，整理失敗或很慢都不影響前面的工作。
      const store = { sql: this.sql(), transaction };
      await runMorningBrief(this.env, this.#workspaceId, store, Date.now()); transaction(() => evaluateTimeWatches(this.sql(), Date.now()));
    } finally {
      // 清掉旗標後才排下一次：若新待刪檔剛好在最後排程的 await 期間進來，它會自己排程。
      this.#alarmRunning = false;
    }
    await this.scheduleEarliestAlarm(retryDeadline ?? undefined);
  }

  private async runAsyncTranscriptionWork(nowMs: number, onlyRecordingId?: RecordingId): Promise<void> {
    const contextFor = (deviceIdRaw: string | null): WorkspaceContext => ({
      workspaceId: this.#workspaceId,
      deviceId: deviceIdRaw === null ? null : DeviceId.parse(deviceIdRaw),
      traceId: mintTraceId(),
      generation: this.sessionGeneration(),
    });
    const providers = createProviders(this.env, undefined, this.#workspaceId);
    await runAsyncTranscription({
      sql: this.sql(),
      workspaceId: this.#workspaceId,
      env: this.env,
      nowMs,
      ...(onlyRecordingId === undefined ? {} : { onlyRecordingId }),
      providers,
      ...(providers.push === undefined ? {} : { push: providers.push }),
      ownedPushTokens: (tokens) => this.env.DIRECTORY.get(this.env.DIRECTORY.idFromName("directory")).ownedPushTokens({ workspaceId: this.#workspaceId, tokens }),
      releaseOwnedPushTokens: (tokens) => this.env.DIRECTORY.get(this.env.DIRECTORY.idFromName("directory")).releasePushTokens({ workspaceId: this.#workspaceId, tokens }),
      transaction: <T>(work: () => T): T => this.ctx.storage.transactionSync(work),
      makeContext: (deviceIdRaw) => contextFor(deviceIdRaw),
      brandCandidates: (ctx) => this.brandCandidates(ctx),
      dealCandidates: (ctx, brandId) => this.dealCandidates(ctx, brandId),
      contactCandidates: (ctx, brandId) => this.contactCandidates(ctx, brandId),
      createDraft: (ctx, input) => this.createDraft(ctx, input),
    });
  }

  private async runAlarmWork(): Promise<number | null> {
    const nowMs = Date.now();
    const nowIso = new Date(nowMs).toISOString();
    // 票 #486：先推非同步轉錄與草稿，再處理清理與其他背景工作。
    await this.runAsyncTranscriptionWork(nowMs);
    // 票 #222：到期先刪掉建議內容（含 mutation_claim 副本），只留下無內容的過期記號。
    this.expireDealUpdateSuggestions(nowMs);
    dealClose.purgeAllExpiredCloseQuotes(this.sql(), nowIso); // 票 #412：逐字稿到期的那句話
    purgeExpiredProgressQuotes(this.sql(), nowIso); // 票 #413：同上
    purgeExpiredStageQuotes(this.sql(), nowIso); purgeExpiredProgressAskQuotes(this.sql(), nowIso); // 票 #509／#543：階段與提問原句到期
    purgeExpiredOpportunities(this.sql(), nowMs); this.ctx.storage.transactionSync(() => purgeExpiredCompanyInfo(this.sql(), nowMs)); // 票 #444：7 天後自動收掉；票 #526：公司資料刪除滿 30 天
    const rows = this.sql().exec("SELECT * FROM pending_cleanup ORDER BY created_at, resource").toArray();
    let failed = 0;
    if (rows.length > 0) {
      let client: SonioxCleanupClient | null = null;
      try {
        client = this.cleanupClient();
      } catch {
        // 缺金鑰或白名單壞掉時不能讓 alarm 直接爆掉；照樣計次，24 小時後留下卡住事件。
        client = null;
      }
      for (const row of rows) {
        const createdAt = Date.parse(text(row, "created_at"));
        // 進行中的請求可能還沒刪；先跳過，等它自己完成或到期再接手。
        if (Number.isFinite(createdAt) && nowMs - createdAt < CLEANUP_ORPHAN_DELAY_MS) continue;
        const resource = text(row, "resource") as CleanupResource;
        const externalId = text(row, "external_id");
        const attempts = num(row, "attempts") + 1;
        let state: CleanupState = "failed";
        if (client !== null) {
          try {
            const outcome =
              resource === "transcription" ? await client.deleteTranscription(externalId) : await client.deleteFile(externalId);
            state = outcome.state;
          } catch {
            state = "failed";
          }
        }
        if (state === "deleted") {
          this.sql().exec("DELETE FROM pending_cleanup WHERE resource = ? AND external_id = ?", resource, externalId);
          continue;
        }
        failed += 1;
        const stuckAt = maybeText(row, "stuck_at");
        const stuck = Number.isFinite(createdAt) && nowMs - createdAt >= CLEANUP_STUCK_MS;
        this.sql().exec(
          "UPDATE pending_cleanup SET attempts = ?, stuck_at = ? WHERE resource = ? AND external_id = ?",
          attempts,
          stuck ? (stuckAt ?? nowIso) : stuckAt,
          resource,
          externalId,
        );
        if (stuck && stuckAt === null) {
          logUpstreamCleanupStuck({
            evt: "upstream_cleanup_stuck",
            traceId: mintTraceId(),
            workspaceId: this.#workspaceId,
            upstream: "soniox",
            resource,
            attempts,
            errorClass: "delete_stuck",
          });
        }
      }
    }
    const remaining = this.sql().exec("SELECT MAX(attempts) AS attempts FROM pending_cleanup").one() as Row | null;
    const maxAttempts = remaining === null ? null : maybeNum(remaining, "attempts");
    let retryDeadline: number | null = null;
    if (failed > 0 && maxAttempts !== null) {
      const delay = Math.min(CLEANUP_RETRY_BASE_MS * 2 ** Math.min(Math.max(maxAttempts - 1, 0), 6), CLEANUP_RETRY_MAX_MS);
      retryDeadline = nowMs + delay;
    }
    return retryDeadline;
  }

  private cleanupClient(): SonioxCleanupClient {
    const spec = whitelistedSpecs().find((candidate) => candidate.kind === "stt");
    if (spec === undefined) throw new Error("ZDR 白名單缺少 stt endpoint");
    return createSonioxCleanupClient(ZdrEndpoint.approve(spec), { apiKey: this.env.SONIOX_API_KEY ?? "" });
  }
  // ---------------------------------------------------------------- Gmail 連接

  /** 一個 workspace 最多一個連接；沒有就回 null（未連接）。 */
  async gmailConnection(ctx: WorkspaceContext): Promise<GmailConnectionRecord | null> {
    this.authorize(ctx);
    return loadGmailConnection(this.sql(), this.#workspaceId);
  }

  /** 新連接直接覆蓋舊的（同一個 Google 帳號重新授權）；單一揮發性語句，不會留一半。 */
  async saveGmailConnection(ctx: WorkspaceContext, record: GmailConnectionRecord): Promise<GmailConnectionRecord> {
    this.authorize(ctx);
    const stored = saveGmailConnectionRow(this.sql(), this.#workspaceId, record);
    if (stored === null) throw ApiError.notFound("找不到 Gmail 連接");
    resetMailSyncOnConnect(this.sql());
    await this.scheduleEarliestAlarm();
    return stored;
  }

  /** 票 #466：畫面真的顯示過刪前提醒後才記已提醒。 */
  async ackGmailExpiryNotice(ctx: WorkspaceContext, nowMs: number): Promise<{ readonly ok: true }> {
    this.authorize(ctx);
    markGmailExpiryReminded(this.sql(), this.#workspaceId, nowMs);
    return { ok: true };
  }

  /** 票 #433：處理早報上的待確認來信按鈕（歸到品牌／新增品牌／不是客戶）。 */
  async applyPendingMailAction(ctx: WorkspaceContext, mailId: string, raw: CheckedBody<typeof PendingMailActionSchema>, nowMs: number): Promise<{ readonly ok: true }> {
    this.authorize(ctx);
    const action = openBody(PendingMailActionSchema, raw);
    return this.ctx.storage.transactionSync(() => applyPendingMailAction(this.sql(), mailId, action, nowMs, () => mintId("brand")));
  }

  /** 票 #433：給手機通知用的「正在等回覆的客戶來信」。 */
  async waitingMails(ctx: WorkspaceContext): Promise<string> { this.authorize(ctx); return waitingMailsJson(this.sql()); }
  /** 票 #453：給手機組門鈴名單的「寄過信的人」。 */
  async mailCircle(ctx: WorkspaceContext): Promise<string> { this.authorize(ctx); return mailCircleJson(this.sql(), this.#workspaceId); }
  #lastStackedDoorbellMs = 0;
  /** 票 #433／#453：門鈴入口——手機通知看到這個人寄信來，馬上查一次（疊合通知 60 秒內節流）。 */
  async checkMailFromSender(ctx: WorkspaceContext, hint: DoorbellHint, nowMs: number): Promise<{ readonly checked: boolean; readonly read: number }> {
    this.authorize(ctx);
    if (hint.stacked) { if (nowMs - this.#lastStackedDoorbellMs < 60_000) return { checked: false, read: 0 }; this.#lastStackedDoorbellMs = nowMs; }
    return runDoorbellMailCheck(this.env, this.#workspaceId, this.sql(), (work) => this.ctx.storage.transactionSync(work), hint, nowMs);
  }

  /**
   * 只更新 access token 快取，而且只在還是同一版連接（同一個 client_mutation_id）時寫：
   * 外呼期間使用者重新連接的話，舊請求的結果不能蓋掉剛存好的新憑證。回傳有沒有真的寫進去。
   */
  async saveGmailAccessToken(
    ctx: WorkspaceContext,
    input: {
      readonly accessTokenSealed: string;
      readonly accessTokenExpiresAt: string;
      readonly expectedClientMutationId: string;
    },
  ): Promise<boolean> {
    this.authorize(ctx);
    return writeGmailAccessToken(this.sql(), this.#workspaceId, input);
  }

  /**
   * Google 說這個授權沒了（invalid_grant）或密文已經解不開：標成已過期並把權杖丢掉。
   * 保留帳號信箱、scope 與連接時間，手機才知道是哪個帳號要重新連接。
   * 同樣只動「發起這次刷新時的那一版」：外呼回來時使用者已經重新連接，就不能把它抹掉。
   * 回傳有沒有真的標到（false＝這筆連接已經被較新的版本取代）。
   */
  async markGmailExpired(ctx: WorkspaceContext, expectedClientMutationId: string): Promise<boolean> {
    this.authorize(ctx);
    return expireGmail(this.sql(), this.#workspaceId, expectedClientMutationId);
  }

  /** 中斷連接：整列刪掉（憑證與帳號資訊都不留）。 */
  async clearGmailConnection(ctx: WorkspaceContext): Promise<void> {
    this.authorize(ctx);
    this.ctx.storage.transactionSync(() => {
      this.sql().exec("DELETE FROM gmail_connection WHERE workspace_id = ?", this.#workspaceId);
      forgetMail(this.sql());
    });
  }
  // ---------------------------------------------------------------- 更新狀況（票 #222）

  /**
   * 更新狀況第一階段：驗案子存在、查同一個送出 id 的既有建議、原子搶處理中記號，
   * 並在叫模型前讀定這一案的事實與待辦版本。模型呼叫期間別台改了案情，
   * 建議仍帶著這份快照的 base_revision，讓 #223 判斷哪一項不能套用。
   */
  async beginDealUpdate(
    ctx: WorkspaceContext,
    dealIdRaw: string,
    clientMutationId: string,
    nowMs: number,
  ): Promise<BeginDealUpdateOutcome> {
    this.authorize(ctx);
    const dealId = DealId.parse(dealIdRaw);
    if (!dealId) throw ApiError.badRequest("deal_id 格式不正確");
    if (!isSafeIdPart(clientMutationId)) throw ApiError.badRequest("client_mutation_id 格式不正確");
    const deal = this.loadDeal(dealId);
    if (deal === null) throw ApiError.notFound("找不到這個商機");
    // 到期但 alarm 還沒跑時也在這裡先清掉內容；結果與 alarm 跑過一樣。
    this.expireDealUpdateSuggestions(nowMs);

    const existing = this.sql()
      .exec("SELECT suggestion_id, deal_id, status FROM deal_update_suggestion WHERE client_mutation_id = ?", clientMutationId)
      .toArray()[0];
    if (existing !== undefined) {
      if (text(existing, "deal_id") !== dealId) {
        throw ApiError.conflict("這個 client_mutation_id 已用於其他操作，請換一個新的");
      }
      if (num(existing, "status") === DealUpdateStatus.EXPIRED) throw ApiError.expired();
      return {
        kind: "replayed",
        suggestionJson: this.dealUpdateSuggestionJson(SuggestionId.trust(text(existing, "suggestion_id"))),
      };
    }

    const claimed = this.claim({ key: clientMutationId, operation: "deal_update_suggest", entityId: dealId });
    if (claimed.kind === "replayed") return { kind: "replayed", suggestionJson: claimed.resultJson };
    if (claimed.kind === "busy") return claimed;
    return { kind: "acquired", claim: claimed.claim, context: this.loadDealUpdateContext(deal, nowMs) };
  }

  /**
   * 更新狀況第二階段：模型回來後只寫建議與處理中記號，同一個交易成立或全不成立。
   * 案情、待辦、草稿、信稿一列都不動（套用屬 #223）；輸入全文也不寫入。
   */
  async finishDealUpdate(ctx: WorkspaceContext, input: DealUpdateIngest, claim: ClaimHandover): Promise<string> {
    this.authorize(ctx);
    const suggestionJson = this.ctx.storage.transactionSync(() => {
      const existing = this.sql()
        .exec("SELECT suggestion_id, deal_id, status FROM deal_update_suggestion WHERE client_mutation_id = ?", input.clientMutationId)
        .toArray()[0];
      let resultJson: string;
      if (existing !== undefined) {
        if (text(existing, "deal_id") !== input.dealId) {
          throw ApiError.conflict("這個 client_mutation_id 已用於其他操作，請換一個新的");
        }
        if (num(existing, "status") === DealUpdateStatus.EXPIRED) throw ApiError.expired();
        resultJson = this.dealUpdateSuggestionJson(SuggestionId.trust(text(existing, "suggestion_id")));
      } else {
        const suggestionId = mintSuggestionId();
        const status = input.items.length === 0 ? DealUpdateStatus.NO_SUGGESTION : DealUpdateStatus.PENDING;
        this.sql().exec(
          `INSERT INTO deal_update_suggestion (suggestion_id, client_mutation_id, deal_id, status, source, items_json, created_at, expires_at)
           VALUES (?, ?, ?, ?, ?, ?, ?, ?)`,
          suggestionId,
          input.clientMutationId,
          input.dealId,
          status,
          BrandFactSourceKind.BUSINESS_SUPPLEMENT,
          JSON.stringify(input.items),
          input.createdAt,
          input.expiresAt,
        );
        resultJson = this.dealUpdateSuggestionJson(suggestionId);
      }
      if (this.complete(claim, resultJson) === 0) {
        throw ApiError.conflict("這個動作已經由另一個請求接手，請用同一個 id 重送");
      }
      return resultJson;
    });
    // 沒有建議的結果不是待處理建議，不排 30 天定時器；有建議才依共用排程器重排。
    if (input.items.length > 0) await this.scheduleEarliestAlarm();
    return suggestionJson;
  }

  /** 重開 App 拿回這一案未處理（PENDING）的建議，新的排前面；過期的絕不出現。 */
  async listDealUpdateSuggestions(ctx: WorkspaceContext, dealIdRaw: string, nowMs: number): Promise<string> {
    this.authorize(ctx);
    const dealId = DealId.parse(dealIdRaw);
    if (!dealId) throw ApiError.badRequest("deal_id 格式不正確");
    if (this.loadDeal(dealId) === null) throw ApiError.notFound("找不到這個商機");
    this.expireDealUpdateSuggestions(nowMs);
    const nowIso = new Date(nowMs).toISOString();
    const rows = this.sql()
      .exec(
        `SELECT suggestion_id FROM deal_update_suggestion
          WHERE deal_id = ? AND status = ? AND expires_at > ?
          ORDER BY created_at DESC, rowid DESC`,
        dealId,
        DealUpdateStatus.PENDING,
        nowIso,
      )
      .toArray();
    return JSON.stringify(
      toJson(
        DealUpdateSuggestionListSchema,
        create(DealUpdateSuggestionListSchema, {
          workspaceId: this.#workspaceId,
          dealId,
          suggestions: rows.map((row) => this.dealUpdateSuggestionMessage(SuggestionId.trust(text(row, "suggestion_id")))),
        }),
      ),
    );
  }

  /**
   * 按完成套用（票 #223）：整份建議在同一個交易裡套用並寫回執；
   * 同一 client_mutation_id 重送直接拿回原封不動的完整結果（receipt 一併保存），
   * 已套用的建議換新編號再按只回同一份逐項結果與自己的回執，不再套第二次。
   */
  async applyDealUpdateSuggestion(
    ctx: WorkspaceContext,
    dealIdRaw: string,
    suggestionIdRaw: string,
    raw: CheckedBody<typeof ApplyDealUpdateRequestSchema>,
    nowMs: number,
  ): Promise<string> {
    this.authorize(ctx);
    const request = openBody(ApplyDealUpdateRequestSchema, raw);
    const mutation = this.mutationOf(request.mutation);
    const dealId = DealId.parse(dealIdRaw);
    if (!dealId) throw ApiError.badRequest("deal_id 格式不正確");
    const suggestionId = SuggestionId.parse(suggestionIdRaw);
    if (!suggestionId) throw ApiError.badRequest("suggestion_id 格式不正確");
    if (mutation.entityId !== suggestionId) throw ApiError.badRequest("mutation.entity_id 必須等於 suggestion_id");

    const deal = this.loadDeal(dealId);
    if (deal === null) throw ApiError.notFound("找不到這筆更新建議");
    const owned = this.sql()
      .exec("SELECT deal_id FROM deal_update_suggestion WHERE suggestion_id = ?", suggestionId)
      .toArray()[0];
    if (owned === undefined || text(owned, "deal_id") !== dealId) throw ApiError.notFound("找不到這筆更新建議");
    const replayed = this.replayReceipt("deal_update_apply", mutation);
    if (replayed !== null) return replayed;
    this.expireDealUpdateSuggestions(nowMs);

    return this.ctx.storage.transactionSync(() => {
      const row = this.sql().exec("SELECT * FROM deal_update_suggestion WHERE suggestion_id = ?", suggestionId).toArray()[0];
      if (row === undefined || text(row, "deal_id") !== dealId) throw ApiError.notFound("找不到這筆更新建議");
      const status = num(row, "status") as DealUpdateStatus;
      const statusKind = dealUpdateApplyStatusOf(status);
      const items = JSON.parse(text(row, "items_json")) as DealUpdatePlanItem[];
      const storedResults = statusKind === "applied" ? parseStoredApplyOutcomes(maybeText(row, "apply_result_json")) : null;
      if (statusKind === "applied" && storedResults === null) {
        throw new Error("已套用的更新建議缺少逐項結果");
      }
      const facts = this.sql()
        .exec("SELECT * FROM brand_fact WHERE deal_id = ? ORDER BY rowid", dealId)
        .toArray()
        .map((factRow) => this.applyFactSnapshot(factRow));
      const todos: ApplyTodoSnapshot[] = this.sql()
        .exec("SELECT todo_id, deal_id, revision, state FROM todo WHERE deal_id = ? ORDER BY rowid", dealId)
        .toArray()
        .map((todoRow) => {
          const state = num(todoRow, "state");
          return {
            todoId: text(todoRow, "todo_id"),
            dealId: maybeText(todoRow, "deal_id"),
            revision: num(todoRow, "revision"),
            finished: state === TodoState.DONE || state === TodoState.DISMISSED,
          };
        });
      const pendings: ApplyPendingSnapshot[] = this.sql()
        .exec(
          `SELECT p.pending_id, p.status FROM pending p
             JOIN draft d ON d.draft_id = p.draft_id
            WHERE d.deal_id = ? ORDER BY p.rowid`,
          dealId,
        )
        .toArray()
        .map((pendingRow) => ({
          pendingId: text(pendingRow, "pending_id"),
          status: pendingApplyStatusOf(num(pendingRow, "status")),
        }));
      const letters: ApplyLetterSnapshot[] = this.dealLetterRows(dealId).map(({ letter }) => ({
        letterId: letter.letterId,
        dealId,
        revision: letter.revision,
        subject: letter.subject,
        body: letterBodyText(letter.paragraphs),
        ownership: letter.ownership
          .filter((entry) => entry.field === LetterField.SUBJECT || entry.field === LetterField.BODY)
          .map((entry) => ({
            field: entry.field === LetterField.SUBJECT ? ("subject" as const) : ("body" as const),
            revision: Number(entry.revision),
          })),
      }));
      const brands: ApplyBrandSnapshot[] = this.sql()
        .exec("SELECT brand_id, display_name, revision FROM brand ORDER BY rowid")
        .toArray()
        .map((brandRow) => ({
          brandId: text(brandRow, "brand_id"),
          displayName: text(brandRow, "display_name"),
          revision: num(brandRow, "revision"),
        }));
      const decision = decideDealUpdateApply({
        suggestionId,
        dealId,
        brandId: deal.brandId,
        status: statusKind,
        expiresAt: text(row, "expires_at"),
        items,
        facts,
        todos,
        pendings,
        letters,
        brands,
        expectedClose: { revision: dealClose.presentClose(this.sql(), dealId).revision, closed: dealClose.isClosedStage(deal.stage) },
        progress: progressApplyInput(this.sql(), dealId, request.progressIndexes),
        storedResults,
        nowMs,
        timezone: DEAL_UPDATE_TIMEZONE,
        nextFactId: (index) => BrandFactId.trust(`bfact_${suggestionId.slice("sugg_".length)}_update_${index}`),
        nextTodoId: (index) => TodoId.trust(`todo_${suggestionId.slice("sugg_".length)}_update_${index}`),
      });
      if (decision.kind === "expired") throw ApiError.expired();
      if (decision.kind === "no_suggestion") throw ApiError.conflict("這筆更新沒有建議可套用");

      if (decision.kind === "apply") {
        for (const change of decision.changes) {
          switch (change.kind) {
            case "add_fact":
              this.sql().exec(
                `INSERT INTO brand_fact (brand_fact_id, draft_id, brand_id, text, pending_id, created_at, deal_id,
                                         state, source_json, confirmed_at, later_until, revision, updated_at)
                 VALUES (?, '', ?, ?, NULL, ?, ?, ?, ?, ?, NULL, 1, ?)`,
                change.factId,
                change.brandId,
                change.text,
                change.occurredAt,
                change.dealId,
                BrandFactState.CONFIRMED,
                this.businessSupplementSourceJson(change.quote, change.occurredAt),
                change.occurredAt,
                change.occurredAt,
              );
              break;
            case "replace_fact": {
              const updated = this.sql().exec(
                `UPDATE brand_fact
                    SET text = ?, source_json = ?, later_until = NULL, revision = revision + 1, updated_at = ?
                  WHERE brand_fact_id = ? AND deal_id = ?`,
                change.text,
                this.businessSupplementSourceJson(change.quote, change.occurredAt),
                change.occurredAt,
                change.factId,
                dealId,
              );
              if (updated.rowsWritten !== 1) throw new Error("取代案情時目標已不在這個商機");
              break;
            }
            case "close_todo": {
              const updated = this.sql().exec(
                `UPDATE todo
                    SET state = ?, snoozed_until = NULL, revision = revision + 1, close_source_json = ?, done_ms = ?
                  WHERE todo_id = ? AND deal_id = ?`,
                TodoState.DONE,
                this.todoCloseSourceJson(change.suggestionId, change.quote, change.closedAt),
                Math.max(0, Date.parse(change.closedAt) || 0),
                change.todoId,
                dealId,
              );
              if (updated.rowsWritten !== 1) throw new Error("收掉待辦時目標已不在這個商機");
              break;
            }
            case "add_todo": {
              // 與會後草稿待辦同一張表、同一個建立程式；掛在這一案最新的草稿下，沒有草稿時只憑 deal_id 屬於案子。
              this.insertTodo({
                todoId: TodoId.trust(change.todoId),
                draftId: this.latestDraftIdForDeal(dealId) ?? "",
                text: change.text,
                dueDate: change.dueDate ?? undefined,
                dueAt: change.dueAt ?? undefined,
                dueSource: TodoDueSource.AGENT,
                state: TodoState.ADDED,
                acceptsInput: true,
                quickReplies: [],
                sourceRefJson: null,
                reminderTitle: "",
                dealId,
              });
              break;
            }
            case "answer_pending": {
              // 跟人手動回答待查共用的同一條寫入路徑；答案是 Missy 整理、你按完成的，記成確認。
              const pendingRow = this.sql()
                .exec("SELECT * FROM pending WHERE pending_id = ?", change.pendingId)
                .toArray()[0];
              if (pendingRow === undefined || num(pendingRow, "status") !== PendingStatus.OPEN) {
                throw new Error("回答待查時目標狀態已改變");
              }
              this.applyPendingTextAnswer(pendingRow, change.answer, change.occurredAt, PendingAnswerKind.CONFIRM);
              break;
            }
            case "update_todo": {
              const todoId = TodoId.trust(change.todoId);
              if (change.text !== null) {
                // 跟人手動改內容同一條一般待辦更新路徑（applyTodoAction 的 UPDATE_TEXT 也呼叫 applyTodoTextUpdate）。
                const textMutation = create(MutationRefSchema, {
                  workspaceId: mutation.workspaceId,
                  clientMutationId: `cm_${suggestionId}_todo_${change.index}`,
                  entityId: todoId,
                  baseRevision: BigInt(change.revision - 1),
                });
                const textResult = this.applyTodoTextUpdate(textMutation, todoId, change.text);
                if (textResult.kind !== "applied") throw new Error("改待辦內容時目標版本不一致");
              }
              if (change.dueDate !== null || change.dueAt !== null) {
                // 改期限跟人手動改期限同一條路（finishTodoReply 也用這個 helper）：只換期限與來源，不動文字與狀態。
                const updatedDue = this.updateTodoDue(
                  todoId,
                  {
                    ...(change.dueDate === null ? {} : { dueDate: change.dueDate }),
                    ...(change.dueAt === null ? {} : { dueAt: change.dueAt }),
                  },
                  TodoDueSource.AGENT_FROM_USER_REPLY,
                  change.revision,
                  dealId,
                );
                if (updatedDue !== 1) throw new Error("改待辦期限時目標已不在這個商機");
              }
              break;
            }
            case "set_expected_close":
              dealClose.applyExpectedCloseSuggestion(this.sql(), dealId, change.date, { suggestionId, quote: change.quote, at: change.occurredAt });
              break;
            case "set_progress":
              applySuggestedProgress(this.sql(), dealId, change.itemId, change.valueJson);
              break;
            case "revise_letter": {
              const current = this.loadLetter(LetterId.trust(change.letterId));
              if (current === null) throw new Error("調整信稿時目標已不存在");
              const edits: LetterFieldChange[] = [];
              if (change.subject !== undefined) edits.push({ field: LetterField.SUBJECT, text: change.subject });
              if (change.body !== undefined) edits.push({ field: LetterField.BODY, text: change.body, paragraphIndex: 0 });
              this.saveLetter(this.applyLetterFieldChanges(current, edits));
              break;
            }
            case "rename_brand": {
              // 跟人手動改名（renameBrand）共用同一支寫入；名字與版本在同一個交易更新。
              const current = this.loadBrand(BrandId.trust(change.brandId));
              if (current === null) throw new Error("改名時品牌已不存在");
              this.applyBrandRename(current, change.displayName, change.renamedAt);
              break;
            }
            default: {
              const _exhaustive: never = change;
              throw new Error(`未知的套用變更：${String(_exhaustive)}`);
            }
          }
        }
        const written = this.sql().exec(
          "UPDATE deal_update_suggestion SET status = ?, apply_result_json = ? WHERE suggestion_id = ? AND status = ?",
          DealUpdateStatus.APPLIED,
          JSON.stringify(decision.results),
          suggestionId,
          DealUpdateStatus.PENDING,
        );
        if (written.rowsWritten !== 1) throw new Error("更新建議狀態未寫入");
      }

      const factsAfter = this.sql().exec("SELECT * FROM brand_fact WHERE deal_id = ? ORDER BY rowid", dealId).toArray();
      const todosAfter = this.sql().exec("SELECT * FROM todo WHERE deal_id = ? ORDER BY rowid", dealId).toArray();
      const dealLetterById = new Map<string, LetterRow>();
      for (const { letter } of this.dealLetterRows(dealId)) dealLetterById.set(letter.letterId, letter);
      const referencedLetterIds = new Set<string>();
      for (const item of items) {
        if (item.kind === "revise_letter") referencedLetterIds.add(item.letterId);
      }
      const lettersAfter = [...referencedLetterIds]
        .map((letterId) => dealLetterById.get(letterId))
        .filter((letter): letter is LetterRow => letter !== undefined)
        .map((letter) => this.letterMessage(letter));
      const receiptJson = this.appliedReceipt(mutation, 1, nowMs);
      const resultJson = JSON.stringify(
        toJson(
          DealUpdateApplyResultSchema,
          create(DealUpdateApplyResultSchema, {
            receipt: fromJson(ReceiptSchema, JSON.parse(receiptJson) as JsonValue),
            items: decision.results.map((outcome) => this.dealUpdateApplyItemResultMessage(outcome, items[outcome.index])),
            facts: factsAfter.map((factRow) => this.brandFactMessage(factRow)),
            todos: todosAfter.map((todoRow) => this.todoMessage(todoRow, text(todoRow, "draft_id"))),
            letters: lettersAfter,
            expectedClose: dealClose.expectedCloseMessage(dealClose.presentClose(this.sql(), dealId)),
            progress: dealProgress(this.sql(), dealId),
          }),
        ),
      );
      return this.saveReceipt("deal_update_apply", mutation, resultJson);
    });
  }

  private applyFactSnapshot(row: unknown): ApplyFactSnapshot {
    return {
      factId: text(row, "brand_fact_id"),
      dealId: maybeText(row, "deal_id"),
      brandId: text(row, "brand_id"),
      draftId: text(row, "draft_id"),
      pendingId: maybeText(row, "pending_id"),
      text: text(row, "text"),
      state: factStateOf(row) === BrandFactState.CUSTOMER_HOPE ? "customer_hope" : "confirmed",
      revision: factRevisionOf(row),
      createdAt: text(row, "created_at"),
      updatedAt: maybeText(row, "updated_at"),
      confirmedAt: maybeText(row, "confirmed_at"),
      laterUntil: maybeText(row, "later_until"),
      sourceJson: maybeText(row, "source_json"),
    };
  }

  private businessSupplementSourceJson(quote: string, occurredAt: string): string {
    const source = create(BrandFactSourceSchema, {
      kind: BrandFactSourceKind.BUSINESS_SUPPLEMENT,
      quote,
      occurredAt: timestampFromDate(new Date(occurredAt)),
    });
    return JSON.stringify(toJson(BrandFactSourceSchema, source));
  }

  private todoCloseSourceJson(suggestionId: string, quote: string, closedAt: string): string {
    const source = create(TodoCloseSourceSchema, {
      suggestionId,
      quote,
      closedAt: timestampFromDate(new Date(closedAt)),
    });
    return JSON.stringify(toJson(TodoCloseSourceSchema, source));
  }

  private dealUpdateApplyItemResultMessage(
    outcome: ApplyItemOutcome,
    item: DealUpdatePlanItem | undefined,
  ): DealUpdateApplyItemResult {
    if (item === undefined) throw new Error("更新建議缺少對應項目");
    return create(DealUpdateApplyItemResultSchema, {
      index: outcome.index,
      item: dealUpdateItemMessage(item),
      applied: outcome.applied,
      reason: applySkipReason(outcome.reason),
      ...(outcome.previousFact === null ? {} : { previousFact: this.brandFactMessageFromSnapshot(outcome.previousFact) }),
    });
  }

  private brandFactMessageFromSnapshot(fact: ApplyFactSnapshot): BrandFact {
    const source = factSourceFrom(fact.sourceJson);
    return create(BrandFactSchema, {
      workspaceId: this.#workspaceId,
      brandFactId: fact.factId,
      brandId: fact.brandId,
      text: fact.text,
      pendingId: fact.pendingId ?? "",
      createdAt: timestampFromDate(new Date(fact.createdAt)),
      ...(fact.dealId === null ? {} : { dealId: fact.dealId }),
      state: fact.state === "customer_hope" ? BrandFactState.CUSTOMER_HOPE : BrandFactState.CONFIRMED,
      ...(source === null ? {} : { source }),
      ...(fact.confirmedAt === null ? {} : { confirmedAt: timestampFromDate(new Date(fact.confirmedAt)) }),
      ...(fact.laterUntil === null ? {} : { laterUntil: timestampFromDate(new Date(fact.laterUntil)) }),
      revision: BigInt(fact.revision),
    });
  }

  private loadDealUpdateContext(deal: DealRow, nowMs: number): DealUpdateDealContext {
    const brand = this.loadBrand(deal.brandId);
    const factRows = this.sql()
      .exec("SELECT brand_fact_id, text, state, revision FROM brand_fact WHERE deal_id = ? ORDER BY rowid", deal.dealId)
      .toArray();
    const todoRows = this.sql()
      .exec(
        "SELECT todo_id, text, state, revision, due_date, due_at FROM todo WHERE deal_id = ? AND state NOT IN (?, ?) ORDER BY rowid",
        deal.dealId,
        TodoState.DONE,
        TodoState.DISMISSED,
      )
      .toArray();
    const dismissedTodos = dismissedTodosByDeal(this.sql(), deal.brandId).get(deal.dealId) ?? [];
    const pendingRows = this.sql()
      .exec(
        `SELECT p.pending_id, p.reason FROM pending p
           JOIN draft d ON d.draft_id = p.draft_id
          WHERE d.deal_id = ? AND p.status = ? ORDER BY p.rowid`,
        deal.dealId,
        PendingStatus.OPEN,
      )
      .toArray();
    const letterRows = this.dealLetterRows(deal.dealId).slice(0, 2);
    return {
      dealId: deal.dealId,
      shortName: deal.shortName,
      expectedClose: dealClose.closeContext(this.sql(), deal.dealId, deal.stage),
      progress: progressContext(this.sql(), deal.dealId, deal.stage),
      ...(brand === null ? {} : { brand: { brandId: brand.brandId, displayName: brand.displayName, revision: brand.revision } }),
      asOf: { now: new Date(nowMs).toISOString(), timezone: DEAL_UPDATE_TIMEZONE },
      ...(dismissedTodos.length === 0 ? {} : { dismissedTodos }),
      facts: factRows.map((row) => ({
        factId: text(row, "brand_fact_id"),
        text: text(row, "text"),
        state: factStateOf(row) === BrandFactState.CUSTOMER_HOPE ? "customer_hope" : "confirmed",
        revision: factRevisionOf(row),
      })),
      todos: todoRows.map((row) => {
        const dueDate = maybeText(row, "due_date");
        const dueAt = maybeText(row, "due_at");
        return {
          todoId: text(row, "todo_id"),
          text: text(row, "text"),
          state: TodoState[num(row, "state")] ?? String(num(row, "state")),
          revision: num(row, "revision"),
          ...(dueDate === null ? {} : { dueDate }),
          ...(dueAt === null ? {} : { dueAt }),
        };
      }),
      pendings: pendingRows.map((row) => ({
        pendingId: text(row, "pending_id"),
        question: text(row, "reason"),
      })),
      letters: letterRows.map(({ letter }) => ({
        letterId: letter.letterId,
        channel: letter.channel === LetterChannel.LINE ? "line" : "email",
        subject: letter.subject,
        body: letterBodyText(letter.paragraphs),
        revision: letter.revision,
      })),
    };
  }

  /** 這一案的信稿（最新草稿最新的信稿排前面），只讀草稿仍屬於這一案的信稿。 */
  private dealLetterRows(dealId: DealId): { letter: LetterRow; dealId: DealId }[] {
    const rows = this.sql()
      .exec(
        `SELECT l.letter_id FROM letter l JOIN draft d ON d.draft_id = l.draft_id
          WHERE d.deal_id = ? ORDER BY d.created_at DESC, l.rowid DESC`,
        dealId,
      )
      .toArray();
    const result: { letter: LetterRow; dealId: DealId }[] = [];
    for (const row of rows) {
      const letter = this.loadLetter(LetterId.trust(text(row, "letter_id")));
      if (letter !== null) result.push({ letter, dealId });
    }
    return result;
  }

  private dealUpdateSuggestionMessage(suggestionId: SuggestionId): DealUpdateSuggestion {
    const row = this.sql().exec("SELECT * FROM deal_update_suggestion WHERE suggestion_id = ?", suggestionId).toArray()[0];
    if (row === undefined) throw ApiError.notFound("找不到這筆更新建議");
    const items = JSON.parse(text(row, "items_json")) as DealUpdatePlanItem[];
    return create(DealUpdateSuggestionSchema, {
      workspaceId: this.#workspaceId,
      suggestionId,
      dealId: text(row, "deal_id"),
      status: num(row, "status") as DealUpdateStatus,
      source: num(row, "source") as BrandFactSourceKind,
      items: items.map((item) => dealUpdateItemMessage(item)),
      createdAt: timestampFromDate(new Date(text(row, "created_at"))),
      expiresAt: timestampFromDate(new Date(text(row, "expires_at"))),
    });
  }

  private dealUpdateSuggestionJson(suggestionId: SuggestionId): string {
    return JSON.stringify(toJson(DealUpdateSuggestionSchema, this.dealUpdateSuggestionMessage(suggestionId)));
  }

  /** 刪到期未處理建議的內容與處理記號副本，留下不含任何內容的 EXPIRED 記號。 */
  private expireDealUpdateSuggestions(nowMs: number): void {
    const nowIso = new Date(nowMs).toISOString();
    const expired = this.sql()
      .exec(
        "SELECT client_mutation_id FROM deal_update_suggestion WHERE status IN (?, ?) AND expires_at <= ?",
        DealUpdateStatus.PENDING,
        DealUpdateStatus.NO_SUGGESTION,
        nowIso,
      )
      .toArray();
    if (expired.length === 0) return;
    this.ctx.storage.transactionSync(() => {
      this.sql().exec(
        "UPDATE deal_update_suggestion SET status = ?, source = ?, items_json = '[]' WHERE status IN (?, ?) AND expires_at <= ?",
        DealUpdateStatus.EXPIRED,
        BrandFactSourceKind.UNSPECIFIED,
        DealUpdateStatus.PENDING,
        DealUpdateStatus.NO_SUGGESTION,
        nowIso,
      );
      for (const row of expired) {
        this.sql().exec(
          "DELETE FROM mutation_claim WHERE operation = ? AND claim_key = ?",
          "deal_update_suggest",
          text(row, "client_mutation_id"),
        );
      }
    });
  }

  private nextDealUpdateExpiryMs(): number | null {
    const row = this.sql()
      .exec("SELECT MIN(expires_at) AS expires_at FROM deal_update_suggestion WHERE status = ?", DealUpdateStatus.PENDING)
      .one() as Row | null;
    const raw = row === null ? null : maybeText(row, "expires_at");
    if (raw === null) return null;
    const ms = Date.parse(raw);
    return Number.isFinite(ms) ? ms : null;
  }

  /**
   * 全 DO 唯一設定 alarm 的地方：讀當下所有待刪資源與待處理建議的期限，取最早的那一個。
   * 只准提早、不准蓋成更晚（目前已有更早的喚醒時間就保留）；alarm 尾端也呼叫同一支，
   * 所以執行到一半新登記的待刪檔會被重新讀到。
   */
  private async scheduleEarliestAlarm(extraDeadlineMs?: number): Promise<void> {
    const nowMs = Date.now();
    let earliest: number | null = extraDeadlineMs ?? null;
    const rows = this.sql().exec("SELECT created_at, attempts FROM pending_cleanup").toArray();
    for (const row of rows) {
      const createdAt = Date.parse(text(row, "created_at"));
      if (!Number.isFinite(createdAt)) continue;
      const due = createdAt + CLEANUP_ORPHAN_DELAY_MS;
      // 已失敗且在退避中的列由 alarm 尾端傳入下一次重試時間；不在這裡當成逾期立刻重排。
      if (num(row, "attempts") > 0 && nowMs >= due) continue;
      earliest = earliest === null ? due : Math.min(earliest, due);
    }
    const sql = this.sql();
    // 票 #433：連著 Gmail 就定時看信（含待處理清單）；等你決定的信到期要刪。
    const connected = loadGmailConnection(this.sql(), this.#workspaceId)?.state === GmailConnectionState.CONNECTED;
    const mailNext = nextMailAlarmMs(sql, connected, nowMs);
    for (const expiry of [mailNext, nextMailPurgeMs(sql, this.#workspaceId), this.nextDealUpdateExpiryMs(), dealClose.nextCloseQuoteExpiryMs(sql), nextCandidateExpiryMs(sql), nextStageQuoteExpiryMs(sql), nextProgressAskQuoteExpiryMs(sql), nextBriefRunMs(sql), nextOpportunityExpiryMs(sql), nextWatchAlarmMs(sql, nowMs), nextAsyncAlarmMs(sql, nowMs), nextCompanyInfoPurgeMs(sql)]) {
      if (expiry !== null) earliest = earliest === null ? expiry : Math.min(earliest, expiry);
    }
    if (earliest === null) {
      // 沒有任何待辦時把舊的 TTL／清理計時器收掉，避免已確認清除後還留著空跑的 alarm。
      if (!this.#alarmRunning) {
        const current = await this.ctx.storage.getAlarm();
        if (current !== null) await this.ctx.storage.deleteAlarm();
      }
      return;
    }
    const current = await this.ctx.storage.getAlarm();
    // 目前已有更早的喚醒時間就原樣保留（不是延後）；同一時間也重寫一次，
    // 確保在 alarm handler 執行中呼叫時，結束後不會被系統清掉。
    await this.ctx.storage.setAlarm(current === null ? earliest : Math.min(earliest, current));
  }

  /** 票 #444：準備「近期有機會」建議的候選；同一批已經跑過就直接回現有的。 */
  async prepareImportOpportunities(ctx: WorkspaceContext, batchId: string, entries: readonly (readonly [string, readonly string[]])[], nowMs: number) { this.authorize(ctx); return prepareOpportunityBatch(this.sql(), this.#workspaceId, batchId, entries, nowMs); }
  async finishImportOpportunities(ctx: WorkspaceContext, batchId: string, entries: readonly (readonly [string, readonly string[]])[], picks: readonly OpportunityPick[], today: string, nowMs: number): Promise<string> {
    this.authorize(ctx); this.ctx.storage.transactionSync(() => storeOpportunityBatch(this.sql(), batchId, entries, picks, today, nowMs)); await this.scheduleEarliestAlarm(); return importOpportunityListJson(this.sql(), this.#workspaceId, nowMs);
  }
  async listImportOpportunities(ctx: WorkspaceContext, nowMs: number): Promise<string> { this.authorize(ctx); return importOpportunityListJson(this.sql(), this.#workspaceId, nowMs); }
  async applyImportOpportunityAction(ctx: WorkspaceContext, opportunityId: string, raw: CheckedBody<typeof ImportOpportunityActionSchema>, nowMs: number): Promise<string> {
    this.authorize(ctx); const { mutation: ref, kind, removalReason } = openBody(ImportOpportunityActionSchema, raw); const mutation = this.mutationOf(ref);
    if (mutation.entityId !== opportunityId) throw ApiError.badRequest("mutation.entity_id 必須等於 opportunity_id");
    const action = kind === ImportOpportunityActionKind.ADOPT ? "adopt" : kind === ImportOpportunityActionKind.SNOOZE ? "snooze" : kind === ImportOpportunityActionKind.REMOVE ? "remove" : null;
    if (action === null) throw ApiError.badRequest("不支援的動作");
    const replayed = this.replayReceipt("import_opportunity_action", mutation); if (replayed !== null) return replayed;
    return this.ctx.storage.transactionSync(() => {
      const { applied } = actOnOpportunity(this.sql(), opportunityId, action, nowMs, removalReason);
      return this.saveReceipt("import_opportunity_action", mutation, applied ? this.appliedReceipt(mutation, 0, nowMs) : this.staleReceipt(mutation, "state", 0));
    });
  }

  /** 票 #431：首頁「今天先追」。第一次讀到就排下一個半夜的整理。 */
  async listWatches(ctx: WorkspaceContext, nowMs: number): Promise<string> { this.authorize(ctx); const j = this.ctx.storage.transactionSync(() => listWatchesJson(this.sql(), this.#workspaceId, nowMs)); await this.scheduleEarliestAlarm(); return j; }; async watchOp(ctx: WorkspaceContext, op: WatchOpKind, id: string, raw: WatchOpBody, nowMs: number): Promise<string> { this.authorize(ctx); const sql = this.sql(); const g = () => loadGmailConnection(sql, this.#workspaceId)?.state === GmailConnectionState.CONNECTED; const out = runWatchOp(sql, this.#workspaceId, op, id, raw, nowMs, g, (name, rawId, entityId, base, fn) => { const cid = rawId.trim(); if (cid === "") throw ApiError.badRequest("缺少 client_mutation_id"); const m = create(MutationRefSchema, { workspaceId: this.#workspaceId, clientMutationId: cid, entityId, baseRevision: BigInt(base) }); return this.replayReceipt(name, m) ?? this.ctx.storage.transactionSync(() => this.saveReceipt(name, m, fn())); }); if (op === "create" || op === "update" || op === "resume") await this.scheduleEarliestAlarm(); return out; }
  async getMorningBrief(ctx: WorkspaceContext, nowMs: number): Promise<string> {
    this.authorize(ctx);
    ensureBriefScheduled(this.sql(), nowMs);
    this.ctx.storage.transactionSync(() => { enforceGmailExpiry(this.sql(), this.#workspaceId, nowMs); syncFollowUpBriefItems(this.sql(), nowMs); });
    await this.scheduleEarliestAlarm();
    const { cards, snoozedTodoIds } = readBrief(this.sql(), nowMs);
    const items = cards.map(({ todoId, ...card }) => {
      if (todoId === "") return card;
      const row = this.sql().exec("SELECT * FROM todo WHERE todo_id = ?", todoId).one();
      return { ...card, todo: this.todoMessage(row, text(row, "draft_id")) };
    });
    const brief = create(MorningBriefSchema, {
      workspaceId: this.#workspaceId,
      day: briefDay(nowMs),
      items,
      snoozedTodoIds,
      pendingMails: listPendingMails(this.sql()),
      gmailExpiryNotice: gmailExpiryNotice(this.sql(), this.#workspaceId, nowMs), watchNotices: this.ctx.storage.transactionSync(() => pendingWatchBriefNotices(this.sql(), nowMs)),
    });
    return JSON.stringify(toJson(MorningBriefSchema, brief));
  }
  async meetingPrepContext(ctx: WorkspaceContext, input: { readonly title: string; readonly confirmedDealId: string; readonly today: string }, nowMs: number): Promise<ReturnType<typeof readMeetingPrepContext>> { this.authorize(ctx); return readMeetingPrepContext(this.sql(), input, nowMs); }

  /** 票 #431：左滑「明天再提」與移除。移除記成一筆移除掉的待辦，跟待辦移除同一份紀錄。 */
  async applyBriefAction(ctx: WorkspaceContext, itemId: string, raw: CheckedBody<typeof MorningBriefActionSchema>, nowMs: number): Promise<string> {
    this.authorize(ctx);
    const { mutation: ref, kind, removalReason } = openBody(MorningBriefActionSchema, raw);
    const mutation = this.mutationOf(ref);
    if (mutation.entityId !== itemId) throw ApiError.badRequest("mutation.entity_id 必須等於 item_id");
    if (kind !== MorningBriefActionKind.SNOOZE && kind !== MorningBriefActionKind.REMOVE) throw ApiError.badRequest("不支援的動作");
    const replayed = this.replayReceipt("brief_action", mutation);
    if (replayed !== null) return replayed;
    return this.ctx.storage.transactionSync(() => {
      const { applied, dismiss } = actOnBrief(this.sql(), itemId, kind === MorningBriefActionKind.REMOVE ? "remove" : "snooze");
      if (dismiss !== null) {
        const todoId = TodoId.trust(mintId("todo"));
        this.insertTodo({ ...dismiss, todoId, draftId: "", dueDate: undefined, dueAt: undefined, dueSource: TodoDueSource.AGENT, state: TodoState.DISMISSED, acceptsInput: false, quickReplies: [], sourceRefJson: null, reminderTitle: "" });
        const reason = removalReason === SuppressionReason.UNSPECIFIED ? null : removalReason;
        this.sql().exec("UPDATE todo SET removal_reason = ?, removed_at = ? WHERE todo_id = ?", reason, new Date(nowMs).toISOString(), todoId);
        this.sql().exec("INSERT INTO morning_brief_removed (todo_id) VALUES (?)", todoId);
      }
      const receipt = applied ? this.appliedReceipt(mutation, 0, nowMs) : this.staleReceipt(mutation, "state", 0);
      return this.saveReceipt("brief_action", mutation, receipt);
    });
  }

  /** 票 #415／#484：刪掉那一場；scope 決定整場私人刪除或只刪草稿與未處理內容。 */
  async deletePrivateDraft(ctx: WorkspaceContext, recordingId: string, raw: CheckedBody<typeof DeletePrivateDraftSchema>, draftOnly = false): Promise<string> {
    this.authorize(ctx);
    const request = openBody(DeletePrivateDraftSchema, raw), mutation = this.mutationOf(request.mutation);
    const scope = deletionScopeForRoute(draftOnly, request.scope);
    return this.replayReceipt("private_deletion", mutation) ?? this.ctx.storage.transactionSync(() => {
      applyPrivateDeletion(this.sql(), this.recording(recordingId), mutation, scope);
      return this.saveReceipt("private_deletion", mutation, this.appliedReceipt(mutation, 0));
    });
  }
  // ---------------------------------------------------------------- 會後草稿

  async createDraft(ctx: WorkspaceContext, input: DraftIngest): Promise<DraftIngestResult> {
    this.authorize(ctx);
    const draftId = draftIdFor(input.recordingId);
    // 摘要要 await：放在查既有草稿之前，下面的查與寫之間才不會插進同一場的另一個請求。
    const planned = await Promise.all(
      input.plan.pending.map(async (pending) => ({ ...pending, pendingId: await pendingIdFor(draftId, pending.questionKey) })),
    );
    rejectIfPrivatelyDeleted(this.sql(), input.recordingId); // 整理到一半被標成私人：晚回來的結果不寫
    const existing = this.sql().exec("SELECT draft_id FROM draft WHERE recording_id = ?", input.recordingId).toArray()[0];
    if (existing !== undefined) {
      return { created: false, draftJson: this.draftJson(DraftId.trust(text(existing, "draft_id"))) };
    }

    const createdAt = new Date().toISOString();
    const sourceRef = (ref: PlanSourceRef | undefined, withExcerpt = true): LocalSourceRef | undefined =>
      ref === undefined
        ? undefined
        : create(LocalSourceRefSchema, {
            deviceId: input.deviceId,
            recordingId: input.recordingId,
            startMs: BigInt(ref.startMs),
            endMs: BigInt(ref.endMs),
            // 用同一段錄音的 digest 指回手機本地檔案；找不到就留空，不捏造。
            localDigest: this.digestAt(input.recordingId, ref.startMs),
            // 摘要與 MEDDIC 留一句（上限 60 字）；待辦與待查只留座標，不存摘錄。
            excerpt: withExcerpt ? [...ref.excerpt].slice(0, MAX_SOURCE_EXCERPT_CHARS).join("") : "",
          });
    this.ctx.storage.transactionSync(() => {
      // 票 #510：在交易內重讀最新品牌與商機，併發兩場談同一個新客戶時只建一次。
      const resolved = resolveAndCreateDraftEntities({
        sql: this.sql(),
        isBusiness: input.plan.isBusiness !== false,
        requestedBrandId: input.requestedBrandId,
        requestedDealId: input.requestedDealId ?? null,
        fallbackBrandId: input.fallbackBrandId,
        model: {
          brandId: input.plan.brandId,
          suggestedBrandName: input.plan.suggestedBrandName,
          similarBrandIds: input.plan.similarBrandIds,
          dealId: input.plan.dealId,
          suggestedDealShortName: input.plan.suggestedDealShortName,
          similarDealIds: input.plan.similarDealIds,
        },
        visibleBrands: () => this.brandRefs(),
        hasBrand: (brandId) => this.loadBrand(brandId) !== null,
        insertBrand: (displayName, listed) => this.insertBrand(displayName, listed),
        insertDeal: (brandId, shortName, stage, imported) => this.insertDeal(brandId, shortName, stage, imported),
        ensureBrand: (brandId) => { this.ensureBrand(brandId); },
      });
      const brand = { brandId: resolved.brandId, status: resolved.brandStatus, source: resolved.brandSource, suggestedName: resolved.suggestedBrandName };
      const guess = resolved.dealId;
      const newDeal = resolved.autoCreatedDeal === null ? undefined : { multipleDeals: input.plan.multipleDeals === true };
      const autoTodos = createTodoAutoPlan(this.sql(), guess, resolved.validDeals, input.plan.todos, resolved.modelDealId, newDeal);
      const suppressed = new Set(
        this.sql().exec("SELECT question_key FROM suppression WHERE brand_id = ?", brand.brandId).toArray().map((row) => text(row, "question_key")),
      );
      const keptPending = planned.filter((pending) => !suppressed.has(pending.questionKey));
      const pendingIds = new Map<string, PendingId>(keptPending.map((pending) => [pending.questionKey, pending.pendingId]));
      const pendingRef = (key: string | undefined): string | null =>
        key !== undefined && pendingIds.has(key) ? (pendingIds.get(key) as string) : null;
      this.sql().exec(
        `INSERT INTO draft (draft_id, recording_id, brand_id, revision, state, read_at, created_at, framework_json, transcript_meta_json,
                            started_at, deal_id, assignment_status, assignment_source, suggested_short_name,
                            brand_assignment_status, brand_assignment_source, suggested_brand_name, terminology_suggestions_json,
                            auto_actions_enabled, auto_assignment_state)
         VALUES (?, ?, ?, ?, ?, NULL, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
        draftId,
        input.recordingId,
        brand.brandId,
        1,
        DraftState.READY,
        createdAt,
        JSON.stringify(
          toJson(
            MeddicFrameworkSchema,
            create(MeddicFrameworkSchema, {
              workspaceId: this.#workspaceId,
              frameworkId: input.plan.framework.frameworkId,
              name: input.plan.framework.name,
              version: input.plan.framework.version,
              facets: input.plan.framework.facets.map((facet) =>
                create(MeddicFacetSchema, { key: facet.key, label: facet.label, order: facet.order }),
              ),
            }),
          ),
        ),
        JSON.stringify(
          toJson(
            TranscriptMetaSchema,
            create(TranscriptMetaSchema, {
              workspaceId: this.#workspaceId,
              recordingId: input.recordingId,
              transcriptId: transcriptIdFor(input.recordingId),
              durationMs: BigInt(input.durationMs),
              segmentCount: input.segmentCount,
              coverage: input.missingRanges.length === 0 ? TranscriptCoverage.FULL : TranscriptCoverage.PARTIAL,
              missingRanges: input.missingRanges.map((range) => ({
                startMs: BigInt(range.startMs),
                endMs: BigInt(range.endMs),
              })),
              completedAt: timestampFromDate(new Date(input.completedAt)),
              transcriptExpiresAt: timestampFromDate(new Date(Date.parse(input.completedAt) + 30 * 24 * 60 * 60 * 1000)),
            }),
          ),
        ),
        input.startedAt,
        guess,
        resolved.dealStatus,
        resolved.dealSource,
        resolved.suggestedDealShortName,
        brand.status,
        brand.source,
        brand.suggestedName,
        JSON.stringify(input.plan.terminologySuggestions),
        1,
        resolved.autoAssignmentState,
      );
      recordDraftAutoEntityFacts(this.sql(), draftId, resolved);
      if (input.plan.isBusiness !== false && input.plan.suggestedCounterpart !== undefined) {
        const sc = input.plan.suggestedCounterpart;
        const message = create(SuggestedCounterpartSchema, {
          name: sc.name,
          confidence: sc.confidence === "high" ? CounterpartConfidence.HIGH : CounterpartConfidence.LOW,
          ...(sc.options === undefined || sc.options.length === 0 ? {} : { options: [...sc.options] }),
        });
        this.sql().exec(
          "INSERT OR REPLACE INTO draft_suggested_counterpart (draft_id, payload_json) VALUES (?, ?)",
          draftId,
          JSON.stringify(toJson(SuggestedCounterpartSchema, message)),
        );
      }
      this.sql().exec("INSERT INTO summary (draft_id, conclusion) VALUES (?, ?)", draftId, input.plan.summary.conclusion);
      dealClose.recordPlannedClose(this.sql(), draftId, guess, input);
      recordDraftProgress(this.sql(), draftId, guess, input);
      recordDraftStage(this.sql(), draftId, guess, input);
      input.plan.summary.points.forEach((point, index) => {
        const ref = sourceRef(point.sourceRef);
        this.sql().exec(
          "INSERT INTO summary_point (draft_id, idx, text, pending_id, source_ref_json) VALUES (?, ?, ?, ?, ?)",
          draftId,
          index,
          point.text,
          pendingRef(point.pendingKey),
          ref ? JSON.stringify(toJson(LocalSourceRefSchema, ref)) : null,
        );
      });
      for (const pending of keptPending) {
        const nearest = sourceRef(pending.nearest, false);
        this.sql().exec(
          `INSERT INTO pending (pending_id, draft_id, question_key, reason, status, brand_fact_id, nearest_source_ref_json, revision, confirmable)
           VALUES (?, ?, ?, ?, ?, NULL, ?, ?, ?)`,
          pending.pendingId,
          draftId,
          pending.questionKey,
          pending.reason,
          PendingStatus.OPEN,
          nearest ? JSON.stringify(toJson(LocalSourceRefSchema, nearest)) : null,
          1,
          pending.confirmable === true ? 1 : 0,
        );
      }
      input.plan.todos.forEach((todo, index) => {
        const ref = sourceRef(todo.sourceRef, false);
        this.insertTodo({
          todoId: todoIdFor(draftId, index),
          draftId,
          text: todo.text,
          dueDate: todo.dueDate,
          dueAt: todo.dueAt,
          dueSource: TodoDueSource.AGENT,
          state: autoTodos[index]!.state,
          autoState: autoTodos[index]!.autoState,
          acceptsInput: todo.acceptsInput === true,
          quickReplies: todo.quickReplies ?? [],
          sourceRefJson: ref ? JSON.stringify(toJson(LocalSourceRefSchema, ref)) : null,
          reminderTitle: todo.reminderTitle ?? "",
          dealId: autoTodos[index]!.dealId,
          dealFollowsDraft: autoTodos[index]!.dealFollowsDraft,
        });
      });
      // 收件人的姓名與 Email 只從這個品牌仍在的聯絡人查（票 #294）；模型寫的不採用。
      const brandContacts = this.contactsOfBrand(brand.brandId);
      const recipientsOf = (planned: readonly PlanRecipient[] | undefined) =>
        resolveDraftRecipients(planned ?? [], brandContacts).map((recipient) => create(RecipientSchema, recipient));
      const seenLetterChannels = new Set<unknown>();
      for (const letter of input.plan.letters) {
        // 契約的 letter_id 由 channel 決定；同一 channel 的第二封不進 INSERT，避免整份草稿 500。
        if (seenLetterChannels.has(letter.channel)) continue;
        seenLetterChannels.add(letter.channel);
        const channel = letter.channel;
        const channelValue = channel === "line" ? LetterChannel.LINE : LetterChannel.EMAIL;
        const to = recipientsOf(letter.to);
        const cc = recipientsOf(letter.cc);
        const bcc = recipientsOf(letter.bcc);
        const paragraphs = letter.paragraphs.map((paragraph) => {
          const ref = pendingRef(paragraph.pendingKey);
          return create(LetterParagraphSchema, {
            text: paragraph.text,
            ...(ref === null ? {} : { pendingId: ref }),
          });
        });
        const attachments = (letter.attachments ?? []).map((attachment) =>
          create(LetterAttachmentSchema, {
            attachmentId: attachment.attachmentId,
            fileName: attachment.fileName,
            sizeBytes: BigInt(attachment.sizeBytes),
            state: AttachmentState.PRESENT,
          }),
        );
        this.sql().exec(
          `INSERT INTO letter (letter_id, draft_id, channel, subject, revision, to_json, cc_json, bcc_json,
                               paragraphs_json, attachments_json, ownership_json)
           VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
          letterIdFor(draftId, channel),
          draftId,
          channelValue,
          letter.subject,
          1,
          recipientsJson(to),
          recipientsJson(cc),
          recipientsJson(bcc),
          paragraphsJson(paragraphs),
          attachmentsJson(attachments),
          "[]",
        );
      }
      input.plan.evidence.forEach((item, index) => {
        // 防線：就算供應商繞過 parser 直接回傳 USER／CONFIRMED，也不能寫進 evidence。
        const status = item.status as string;
        if (status !== "evidence" && status !== "pending") return;
        const refs = (item.sourceRefs ?? []).map((ref) => sourceRef(ref));
        this.sql().exec(
          `INSERT INTO evidence (evidence_id, draft_id, facet_key, status, point, source_refs_json, pending_id, revision,
                                 later_until, confirmed_at)
           VALUES (?, ?, ?, ?, ?, ?, ?, ?, NULL, NULL)`,
          evidenceIdFor(draftId, item.facetKey, index),
          draftId,
          item.facetKey,
          status === "pending" ? FacetEvidenceStatus.PENDING : FacetEvidenceStatus.EVIDENCE,
          item.point,
          JSON.stringify(refs.filter((ref): ref is LocalSourceRef => ref !== undefined).map((ref) => toJson(LocalSourceRefSchema, ref))),
          pendingRef(item.pendingKey),
          1,
        );
      });
      // 客戶希望：模型只能寫這一種事實，狀態與來源由雲端決定；重播同一場也不回寫。
      input.plan.customerHopes.forEach((hope, index) => {
        const source = create(BrandFactSourceSchema, {
          kind: BrandFactSourceKind.MEETING,
          draftId,
          quote: hope.sourceRef?.excerpt ?? "",
          startMs: BigInt(hope.sourceRef?.startMs ?? 0),
          occurredAt: timestampFromDate(new Date(input.startedAt)),
        });
        this.sql().exec(
          `INSERT INTO brand_fact (brand_fact_id, draft_id, brand_id, text, pending_id, created_at, deal_id,
                                     state, source_json, confirmed_at, later_until, revision)
             VALUES (?, ?, ?, ?, NULL, ?, ?, ?, ?, NULL, NULL, 1)
             ON CONFLICT (brand_fact_id) DO NOTHING`,
          customerHopeFactIdFor(draftId, index),
          draftId,
          brand.brandId,
          hope.text,
          createdAt,
          guess === null ? null : guess,
          BrandFactState.CUSTOMER_HOPE,
          JSON.stringify(toJson(BrandFactSourceSchema, source)),
        );
      });
    });

    if (input.plan.expectedClose !== undefined || input.plan.progress !== undefined || input.plan.stage !== undefined) await this.scheduleEarliestAlarm();
    return { created: true, draftJson: this.draftJson(draftId) };
  }

  /** 重試前先看有沒有草稿：有的話直接回，不再呼叫 LLM、不重複扣 token。 */
  async peekDraft(ctx: WorkspaceContext, recordingId: string, revokeDeletionId = ""): Promise<string | null> {
    this.authorize(ctx);
    admitRecording(this.sql(), this.recording(recordingId), revokeDeletionId); // 私人通話沒撤銷就不叫模型
    const row = this.sql()
      .exec("SELECT draft_id FROM draft WHERE recording_id = ?", this.recording(recordingId))
      .toArray()[0];
    return row === undefined ? null : this.draftJson(DraftId.trust(text(row, "draft_id")));
  }

  async getDraft(ctx: WorkspaceContext, draftId: string): Promise<string> {
    this.authorize(ctx);
    return this.draftJson(DraftId.trust(draftId));
  }

  /** 讓改寫流程先讀到目前文字與版本；AI 永遠不直接寫 Letter。 */
  async readLetterField(
    ctx: WorkspaceContext,
    letterId: string,
    field: LetterField,
    paragraphIndex: number,
  ): Promise<LetterFieldSnapshot> {
    this.authorize(ctx);
    const letter = this.loadLetter(LetterId.trust(letterId));
    if (letter === null) throw ApiError.notFound("找不到這封信稿");
    if (field === LetterField.SUBJECT) return { revision: letter.revision, originalText: letter.subject };
    if (field === LetterField.BODY) {
      const originalText =
        paragraphIndex > 0
          ? (letter.paragraphs[paragraphIndex]?.text ?? "")
          : letterBodyText(letter.paragraphs);
      return { revision: letter.revision, originalText };
    }
    if (field === LetterField.ATTACHMENTS) {
      return { revision: letter.revision, originalText: letter.attachments.map((item) => item.fileName).join("\n") };
    }
    return { revision: letter.revision, originalText: "" };
  }

  async createSuggestion(ctx: WorkspaceContext, input: SuggestionIngest): Promise<string> {
    this.authorize(ctx);
    return this.insertSuggestion(input);
  }

  /**
   * 改寫：寫下建議與「這一筆做完了」在同一個交易（票 #164 退修）。
   *
   * 兩步分開寫的話，中間斷掉會留下一則沒人認領的建議，同一個 id 重送又多一則：
   * 使用者看到兩張一樣的建議膠囊，兩張都指回同一封信。合在一個交易裡，
   * 中斷就是「兩件都沒發生」，重送那次才是唯一的一次。
   */
  async createSuggestionForClaim(ctx: WorkspaceContext, input: SuggestionIngest, claim: ClaimHandover): Promise<string> {
    this.authorize(ctx);
    return this.ctx.storage.transactionSync(() => {
      const suggestionJson = this.insertSuggestion(input);
      // 記號已經不是自己的（中途被接手）：這一則不能留，整筆回滾，對方那一次才是結果。
      if (this.complete(claim, suggestionJson) === 0) {
        throw ApiError.conflict("這個動作已經由另一個請求接手，請用同一個 id 重送");
      }
      return suggestionJson;
    });
  }

  /** 寫入一則建議（含版本與內容檢查）；呼叫端負責交易與授權。 */
  private insertSuggestion(input: SuggestionIngest): string {
    const letter = this.loadLetter(input.letterId);
    if (letter === null) throw ApiError.notFound("找不到這封信稿");
    // 人看到舊版之後又改了字：新提案只能依現行版本重算，不套用過期版本。
    if (letter.revision !== input.baseRevision) throw ApiError.conflict("信稿已更新，請依最新版本重新產生建議");
    if (input.proposedText.length === 0 && input.proposedAttachments.length === 0) {
      throw ApiError.badRequest("建議內容不可為空");
    }
    const suggestionId = mintSuggestionId();
    const attachments = input.proposedAttachments.map((attachment) =>
      create(LetterAttachmentSchema, {
        attachmentId: attachment.attachmentId,
        fileName: attachment.fileName,
        sizeBytes: BigInt(attachment.sizeBytes),
        state: AttachmentState.PRESENT,
      }),
    );
    const recipients = input.proposedRecipients.map((recipient) =>
      create(RecipientSchema, { name: recipient.name, email: recipient.email }),
    );
    const original = this.readLetterFieldSync(letter, input.field, input.paragraphIndex);
    this.sql().exec(
      `INSERT INTO suggestion (suggestion_id, letter_id, field, paragraph_index, original_text, proposed_text,
                               proposed_attachments_json, proposed_recipients_json, state, origin, ask, base_revision)
       VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
      suggestionId,
      input.letterId,
      input.field,
      input.paragraphIndex,
      original,
      input.proposedText,
      attachmentsJson(attachments),
      recipientsJson(recipients),
      SuggestionState.PENDING,
      input.origin,
      input.ask,
      input.baseRevision,
    );
    return JSON.stringify(this.suggestionJson(suggestionId));
  }

  async decideSuggestion(ctx: WorkspaceContext, suggestionIdRaw: string, raw: CheckedBody<typeof SuggestionDecisionSchema>): Promise<string> {
    this.authorize(ctx);
    const decision = openBody(SuggestionDecisionSchema, raw);
    const mutation = this.mutationOf(decision.mutation);
    const replayed = this.replayReceipt("suggestion_decision", mutation);
    if (replayed !== null) return replayed;
    const suggestionId = SuggestionId.parse(decision.suggestionId);
    if (!suggestionId) throw ApiError.badRequest("suggestion_id 格式不正確");
    if (suggestionId !== suggestionIdRaw) throw ApiError.badRequest("路徑與內容的 suggestion_id 不一致");
    if (mutation.entityId !== suggestionId) throw ApiError.badRequest("mutation.entity_id 必須等於 suggestion_id");

    const suggestion = this.loadSuggestion(suggestionId);
    if (suggestion === null) throw ApiError.notFound("找不到這筆建議");
    const letter = this.loadLetter(suggestion.letterId);
    if (letter === null) throw ApiError.notFound("找不到這封信稿");
    if (suggestion.state !== SuggestionState.PENDING || mutation.baseRevision !== BigInt(suggestion.baseRevision)) {
      return this.saveReceipt("suggestion_decision", mutation, this.staleReceipt(mutation, "suggestion", letter.revision));
    }

    if (decision.kind === SuggestionDecisionKind.KEEP_ORIGINAL) {
      this.sql().exec("UPDATE suggestion SET state = ? WHERE suggestion_id = ?", SuggestionState.KEPT_ORIGINAL, suggestionId);
      return this.saveReceipt("suggestion_decision", mutation, this.appliedReceipt(mutation, letter.revision));
    }
    if (decision.kind !== SuggestionDecisionKind.ACCEPT) throw ApiError.badRequest("未知的建議決定");

    if (letter.revision !== suggestion.baseRevision) {
      return this.saveReceipt("suggestion_decision", mutation, this.staleReceipt(mutation, LETTER_FIELD_NAME[suggestion.field], letter.revision));
    }

    const applied = this.applySuggestionToLetter(letter, suggestion);
    this.ctx.storage.transactionSync(() => {
      this.saveLetter(applied);
      this.sql().exec("UPDATE suggestion SET state = ? WHERE suggestion_id = ?", SuggestionState.ACCEPTED, suggestionId);
    });
    return this.saveReceipt("suggestion_decision", mutation, this.appliedReceipt(mutation, applied.revision));
  }
  // ---------------------------------------------------------------- 待查 / 待辦 / 信稿

  /**
   * 人手動回答（PendingAnswer CONFIRM／TEXT）與更新狀況建議回答待查共用的唯一寫入路徑：
   * 存成已確認品牌事實（跟著草稿的案子走），並把待查標成已回答、版號加一。
   */
  private applyPendingTextAnswer(row: unknown, answerText: string, createdAt: string, answeredWith: PendingAnswerKind): void {
    const pendingId = PendingId.trust(text(row, "pending_id"));
    const draftRow = this.sql().exec("SELECT brand_id, deal_id FROM draft WHERE draft_id = ?", text(row, "draft_id")).one();
    const brandId = BrandId.trust(text(draftRow, "brand_id"));
    // 新事實跟著這一場的案子走；未歸案的草稿留空，之後歸案時一起搬。
    const dealId = maybeText(draftRow, "deal_id");
    const factId = brandFactIdFor(pendingId);
    this.sql().exec(
      `INSERT INTO brand_fact (brand_fact_id, draft_id, brand_id, text, pending_id, created_at, deal_id,
                                 state, source_json, confirmed_at, later_until, revision, updated_at)
       VALUES (?, ?, ?, ?, ?, ?, ?, ?, NULL, ?, NULL, 1, ?)
       ON CONFLICT (brand_fact_id) DO UPDATE SET text = excluded.text,
         state = excluded.state, source_json = NULL, confirmed_at = excluded.confirmed_at,
         later_until = NULL, revision = brand_fact.revision + 1, updated_at = excluded.updated_at`,
      factId,
      text(row, "draft_id"),
      brandId,
      answerText,
      pendingId,
      createdAt,
      dealId,
      BrandFactState.CONFIRMED,
      createdAt,
      createdAt,
    );
    this.sql().exec(
      "UPDATE pending SET status = ?, brand_fact_id = ?, answered_with = ?, revision = ? WHERE pending_id = ?",
      PendingStatus.ANSWERED,
      factId,
      answeredWith,
      num(row, "revision") + 1,
      pendingId,
    );
  }

  async answerPending(ctx: WorkspaceContext, pendingIdRaw: string, raw: CheckedBody<typeof PendingAnswerSchema>): Promise<string> {
    this.authorize(ctx);
    const answer = openBody(PendingAnswerSchema, raw);
    const mutation = this.mutationOf(answer.mutation);
    const replayed = this.replayReceipt("pending_answer", mutation);
    if (replayed !== null) return replayed;
    const pendingId = PendingId.parse(answer.pendingId);
    if (!pendingId) throw ApiError.badRequest("pending_id 格式不正確");
    if (pendingId !== pendingIdRaw) throw ApiError.badRequest("路徑與內容的 pending_id 不一致");
    if (mutation.entityId !== pendingId) throw ApiError.badRequest("mutation.entity_id 必須等於 pending_id");

    const row = this.sql().exec("SELECT * FROM pending WHERE pending_id = ?", pendingId).toArray()[0];
    if (row === undefined) throw ApiError.notFound("找不到這筆待查");
    const revision = num(row, "revision");
    if (mutation.baseRevision !== BigInt(revision)) {
      return this.saveReceipt("pending_answer", mutation, this.staleReceipt(mutation, "status", revision));
    }
    // 只有模型標成「完整陳述」的題目才能按確認；問句／占位字一律只能補答。
    if (answer.kind === PendingAnswerKind.CONFIRM && num(row, "confirmable") !== 1) {
      throw ApiError.badRequest("這一題沒有可確認的陳述");
    }
    const draftRow = this.sql().exec("SELECT brand_id, deal_id FROM draft WHERE draft_id = ?", text(row, "draft_id")).one();
    const brandId = BrandId.trust(text(draftRow, "brand_id"));
    const createdAt = new Date().toISOString();

    switch (answer.kind) {
      case PendingAnswerKind.CONFIRM:
      case PendingAnswerKind.TEXT: {
        if (answer.text.trim().length === 0) throw ApiError.badRequest("這一題需要內容才能存成品牌事實");
        this.ctx.storage.transactionSync(() => {
          this.applyPendingTextAnswer(row, answer.text, createdAt, answer.kind);
        });
        return this.saveReceipt("pending_answer", mutation, this.appliedReceipt(mutation, revision + 1));
      }
      case PendingAnswerKind.NOT_DISCUSSED: {
        this.sql().exec(
          "UPDATE pending SET status = ?, revision = ? WHERE pending_id = ?",
          PendingStatus.NOT_DISCUSSED,
          revision + 1,
          pendingId,
        );
        return this.saveReceipt("pending_answer", mutation, this.appliedReceipt(mutation, revision + 1));
      }
      case PendingAnswerKind.NEVER_ASK_AGAIN: {
        // 抑制範圍只有「這個品牌 × 這一題」；不寫成負面事實（Q4）。
        this.ctx.storage.transactionSync(() => {
          this.sql().exec(
            "UPDATE pending SET status = ?, revision = ? WHERE pending_id = ?",
            PendingStatus.NEVER_ASK_AGAIN,
            revision + 1,
            pendingId,
          );
          this.sql().exec(
            "INSERT OR IGNORE INTO suppression (brand_id, question_key, created_at) VALUES (?, ?, ?)",
            brandId,
            text(row, "question_key"),
            createdAt,
          );
        });
        return this.saveReceipt("pending_answer", mutation, this.appliedReceipt(mutation, revision + 1));
      }
      default:
        throw ApiError.badRequest("未知的待查回答種類");
    }
  }

  async applyTodoAction(ctx: WorkspaceContext, todoIdRaw: string, raw: CheckedBody<typeof TodoActionSchema>, nowMs: number = Date.now()): Promise<string> {
    this.authorize(ctx);
    const action = openBody(TodoActionSchema, raw);
    const mutation = this.mutationOf(action.mutation);
    const todoId = TodoId.parse(mutation.entityId);
    if (!todoId) throw ApiError.badRequest("todo_id 格式不正確");
    if (todoId !== todoIdRaw) throw ApiError.badRequest("路徑與內容的 todo_id 不一致");
    if (action.kind === TodoActionKind.UPDATE_TEXT) {
      // 一般的待辦內容更新（票 #285／#295）：人手動改與 update_todo 套用呼叫同一個函式與同一條路由語意。
      return this.applyTodoTextUpdate(mutation, todoId, action.text).receiptJson;
    }
    const replayed = this.replayReceipt("todo_action", mutation);
    if (replayed !== null) return replayed;
    const row = this.sql().exec("SELECT * FROM todo WHERE todo_id = ?", todoId).toArray()[0];
    if (row === undefined) throw ApiError.notFound("找不到這張待辦");
    const revision = num(row, "revision");
    if (mutation.baseRevision !== BigInt(revision)) {
      return this.saveReceipt("todo_action", mutation, this.staleReceipt(mutation, "state", revision));
    }
    const next = revision + 1;
    switch (action.kind) {
      case TodoActionKind.ADD: {
        const draftRow = maybeText(row, "draft_id") === null ? undefined : this.sql().exec("SELECT deal_id FROM draft WHERE draft_id = ?", text(row, "draft_id")).toArray()[0];
        const addedDeal = maybeText(row, "deal_id") ?? (draftRow === undefined ? null : maybeText(draftRow, "deal_id"));
        this.sql().exec(
          "UPDATE todo SET state = ?, deal_id = ?, deal_follows_draft = CASE WHEN deal_id IS NULL THEN 1 ELSE deal_follows_draft END, snoozed_until = NULL, close_source_json = NULL, removal_reason = NULL, removed_at = NULL, done_ms = 0, revision = ? WHERE todo_id = ?",
          TodoState.ADDED,
          addedDeal,
          next,
          todoId,
        );
        return this.saveReceipt("todo_action", mutation, this.appliedReceipt(mutation, next));
      }
      case TodoActionKind.SNOOZE: {
        if (!action.snoozeUntil) throw ApiError.badRequest("稍後需要真實的喚回時間");
        // 已加入的維持已加入、只記喚回時間（手機清單先收起來，期限提醒照響）；手機同一條規則（票 #329）。
        this.sql().exec(
          "UPDATE todo SET state = ?, snoozed_until = ?, close_source_json = NULL, removal_reason = NULL, removed_at = NULL, done_ms = 0, revision = ? WHERE todo_id = ?",
          num(row, "state") === TodoState.ADDED ? TodoState.ADDED : TodoState.SNOOZED,
          toJson(TimestampSchema, action.snoozeUntil),
          next,
          todoId,
        );
        return this.saveReceipt("todo_action", mutation, this.appliedReceipt(mutation, next));
      }
      case TodoActionKind.COMPLETE:
        // 完成就是 DONE；業務自己按完成的待辦不帶「被更新收掉」的來源，也不寫 Suppression。
        this.sql().exec(
          "UPDATE todo SET state = ?, snoozed_until = NULL, close_source_json = NULL, removal_reason = NULL, removed_at = NULL, done_ms = ?, revision = ? WHERE todo_id = ?",
          TodoState.DONE, nowMs, next, todoId,
        );
        return this.saveReceipt("todo_action", mutation, this.appliedReceipt(mutation, next));
      case TodoActionKind.REMOVE: {
        const reason = action.removalReason;
        if (
          reason !== SuppressionReason.UNSPECIFIED &&
          reason !== SuppressionReason.ALREADY_HANDLED &&
          reason !== SuppressionReason.TOO_EARLY &&
          reason !== SuppressionReason.DONT_SUGGEST_THIS_KIND
        ) {
          throw ApiError.badRequest("移除原因不認得");
        }
        const storedReason = reason === SuppressionReason.UNSPECIFIED ? null : reason;
        const draftRow = this.sql().exec("SELECT brand_id FROM draft WHERE draft_id = ?", text(row, "draft_id")).toArray()[0];
        const dealId = maybeText(row, "deal_id");
        const dealRow =
          draftRow !== undefined || dealId === null
            ? undefined
            : this.sql().exec("SELECT brand_id FROM deal WHERE deal_id = ?", dealId).toArray()[0];
        const brandRow = draftRow ?? dealRow;
        if (brandRow === undefined) throw new Error("待辦找不到所屬品牌");
        const brandId = BrandId.trust(text(brandRow, "brand_id"));
        const removedAt = new Date(nowMs).toISOString();
        return this.ctx.storage.transactionSync(() => {
          this.sql().exec(
            "UPDATE todo SET state = ?, snoozed_until = NULL, close_source_json = NULL, removal_reason = ?, removed_at = ?, done_ms = 0, revision = ? WHERE todo_id = ?",
            TodoState.DISMISSED,
            storedReason,
            removedAt,
            next,
            todoId,
          );
          // 單次刪卡只抑制這一個投影、這一版，不泛化成全域靜默（ARCHITECTURE 8）。
          this.sql().exec(
            "INSERT OR IGNORE INTO suppression (brand_id, question_key, created_at) VALUES (?, ?, ?)",
            brandId,
            `projection:todo:${todoId}`,
            removedAt,
          );
          return this.saveReceipt("todo_action", mutation, this.appliedReceipt(mutation, next, nowMs));
        });
      }
      case TodoActionKind.REPLY: {
        const resolved = resolvedTodoDue(action);
        const state = num(row, "state");
        if (state === TodoState.DONE || state === TodoState.DISMISSED) return this.saveReceipt("todo_action", mutation, this.staleReceipt(mutation, "state", revision));
        return this.ctx.storage.transactionSync(() => {
          this.updateTodoDue(todoId, { ...resolved.due, state: resolved.dueState }, TodoDueSource.AGENT_FROM_USER_REPLY, next);
          return this.saveReceipt("todo_action", mutation, this.appliedReceipt(mutation, next));
        });
      }
      default:
        throw ApiError.badRequest("未知的待辦動作");
    }
  }
  /**
   * 案情事實的兩個動作：改成已確認、稍後。
   *
   * 動作以「最後要的狀態」判断，不比版號：已經是最後要的狀態就回成功並附上目前那一筆，
   * 重複按、別台先按都不會變成衝突；只有「會改到東西、base 又過時」才回衝突。
   * 稍後只延後「要不要改成已確認」這個提問，事實本身一直在案情裡。
   */
  async applyBrandFactAction(ctx: WorkspaceContext, brandFactIdRaw: string, raw: CheckedBody<typeof BrandFactActionSchema>): Promise<string> {
    this.authorize(ctx);
    const action = openBody(BrandFactActionSchema, raw);
    const mutation = this.mutationOf(action.mutation);
    const brandFactId = BrandFactId.parse(brandFactIdRaw);
    if (!brandFactId) throw ApiError.badRequest("brand_fact_id 格式不正確");
    if (mutation.entityId !== brandFactId) throw ApiError.badRequest("mutation.entity_id 必須等於 brand_fact_id");
    const replayed = this.replayReceipt("brand_fact_action", mutation);
    if (replayed !== null) return replayed;
    const row = this.sql().exec("SELECT * FROM brand_fact WHERE brand_fact_id = ?", brandFactId).toArray()[0];
    if (row === undefined) throw ApiError.notFound("找不到這筆事實");
    const revision = factRevisionOf(row);
    const state = factStateOf(row);

    switch (action.kind) {
      case BrandFactActionKind.PROMOTE_TO_CONFIRMED: {
        // 已經是最後要的狀態：不管 base 多舊都回成功，版號與確認時間都不動。
        if (state === BrandFactState.CONFIRMED) {
          return this.saveReceipt("brand_fact_action", mutation, this.factMutationResult(this.appliedReceipt(mutation, revision), row));
        }
        if (mutation.baseRevision !== BigInt(revision)) {
          return this.saveReceipt(
            "brand_fact_action",
            mutation,
            this.factMutationResult(this.staleReceipt(mutation, "state", revision), row),
          );
        }
        const next = revision + 1;
        const nowIso = new Date().toISOString();
        this.sql().exec(
          "UPDATE brand_fact SET state = ?, confirmed_at = ?, later_until = NULL, revision = ?, updated_at = ? WHERE brand_fact_id = ?",
          BrandFactState.CONFIRMED,
          nowIso,
          next,
          nowIso,
          brandFactId,
        );
        const updated = this.sql().exec("SELECT * FROM brand_fact WHERE brand_fact_id = ?", brandFactId).toArray()[0];
        return this.saveReceipt("brand_fact_action", mutation, this.factMutationResult(this.appliedReceipt(mutation, next), updated));
      }
      case BrandFactActionKind.SNOOZE: {
        // 已確認沒有「要不要確認」可問：回成功，什麼都不改。
        if (state === BrandFactState.CONFIRMED) {
          return this.saveReceipt("brand_fact_action", mutation, this.factMutationResult(this.appliedReceipt(mutation, revision), row));
        }
        if (!action.laterUntil) throw ApiError.badRequest("稍後需要真實的喚回時間");
        // 目標時間已經是這個：另一台（或同一台重按）要的東西已經滿足了，
        // 不再比版號、也不加版號，回目前那一筆。
        if (sameInstant(maybeText(row, "later_until"), toJson(TimestampSchema, action.laterUntil))) {
          return this.saveReceipt("brand_fact_action", mutation, this.factMutationResult(this.appliedReceipt(mutation, revision), row));
        }
        if (mutation.baseRevision !== BigInt(revision)) {
          return this.saveReceipt(
            "brand_fact_action",
            mutation,
            this.factMutationResult(this.staleReceipt(mutation, "later_until", revision), row),
          );
        }
        const next = revision + 1;
        this.sql().exec(
          "UPDATE brand_fact SET later_until = ?, revision = ? WHERE brand_fact_id = ?",
          toJson(TimestampSchema, action.laterUntil),
          next,
          brandFactId,
        );
        const updated = this.sql().exec("SELECT * FROM brand_fact WHERE brand_fact_id = ?", brandFactId).toArray()[0];
        return this.saveReceipt("brand_fact_action", mutation, this.factMutationResult(this.appliedReceipt(mutation, next), updated));
      }
      default:
        throw ApiError.badRequest("未知的事實動作");
    }
  }

  /**
   * 待辦回覆的第一階段：查回執與版本、搶「處理中」記號，都在同一個同步交易裡，不花模型額度。
   *
   * 順序就是票 #164 的重點：重放直接回同一張回執；版本被推進回衝突；
   * 兩者都不是時**先搶記號**才回可以叫模型。同一個 client_mutation_id 的第二筆
   * 撞在「記號還在、結果還沒寫」的窗口裡時拿到「處理中」，因此不會再叫一次模型、再扣一份額度。
   */
  async claimTodoReply(
    ctx: WorkspaceContext,
    todoIdRaw: string,
    raw: CheckedBody<typeof TodoActionSchema>,
  ): Promise<
    | { readonly kind: "replayed"; readonly receipt: string }
    | { readonly kind: "busy"; readonly retryAfterMs: number }
    | {
        readonly kind: "acquired";
        readonly claim: ClaimHandover;
        readonly todoText: string;
        readonly currentDue: string;
        readonly revision: number;
      }
  > {
    this.authorize(ctx);
    const action = openBody(TodoActionSchema, raw);
    const mutation = this.mutationOf(action.mutation);
    const replayed = this.replayReceipt("todo_action", mutation);
    if (replayed !== null) return { kind: "replayed", receipt: replayed };
    const todoId = TodoId.parse(mutation.entityId);
    if (!todoId) throw ApiError.badRequest("todo_id 格式不正確");
    if (todoId !== todoIdRaw) throw ApiError.badRequest("路徑與內容的 todo_id 不一致");
    const row = this.sql().exec("SELECT * FROM todo WHERE todo_id = ?", todoId).toArray()[0];
    if (row === undefined) throw ApiError.notFound("找不到這張待辦");
    const revision = num(row, "revision");
    if (mutation.baseRevision !== BigInt(revision)) {
      return {
        kind: "replayed",
        receipt: this.saveReceipt("todo_action", mutation, this.staleReceipt(mutation, "state", revision)),
      };
    }
    const claimed = this.claim({
      key: mutation.clientMutationId,
      operation: "todo_action",
      entityId: mutation.entityId,
    });
    if (claimed.kind === "replayed") return { kind: "replayed", receipt: claimed.resultJson };
    if (claimed.kind === "busy") return claimed;
    return {
      kind: "acquired",
      claim: claimed.claim,
      todoText: text(row, "text"),
      currentDue: maybeText(row, "due_date") ?? maybeText(row, "due_at") ?? "",
      revision,
    };
  }

  /**
   * 待辦回覆的第二階段：模型回來後重查回執與版本才寫入。
   * 模型呼叫期間別人推進了版本，就回衝突（不是拿舊版本覆蓋）；同一個 client_mutation_id 只生效一次。
   *
   * 改期限、寫回執與寫完記號在同一個交易裡：中斷只會「全部沒寫」，下次還是重做一次，
   * 不會留下「改了期限卻沒有記號」或相反。
   */
  async finishTodoReply(
    ctx: WorkspaceContext,
    todoIdRaw: string,
    raw: CheckedBody<typeof TodoActionSchema>,
    due: { readonly dueDate?: string; readonly dueAt?: string },
    claim: ClaimHandover,
  ): Promise<string> {
    this.authorize(ctx);
    const action = openBody(TodoActionSchema, raw);
    const mutation = this.mutationOf(action.mutation);
    const replayed = this.replayReceipt("todo_action", mutation);
    if (replayed !== null) {
      // 已經寫完（例如另一個請求先收工）：補上記號的結果，兩邊拿到的是同一張。
      this.complete(claim, replayed);
      return replayed;
    }
    const todoId = TodoId.parse(mutation.entityId);
    if (!todoId) throw ApiError.badRequest("todo_id 格式不正確");
    if (todoId !== todoIdRaw) throw ApiError.badRequest("路徑與內容的 todo_id 不一致");
    const row = this.sql().exec("SELECT * FROM todo WHERE todo_id = ?", todoId).toArray()[0];
    if (row === undefined) throw ApiError.notFound("找不到這張待辦");
    const revision = num(row, "revision");
    if (mutation.baseRevision !== BigInt(revision)) {
      const stale = this.saveReceipt("todo_action", mutation, this.staleReceipt(mutation, "state", revision));
      this.complete(claim, stale);
      return stale;
    }
    const next = revision + 1;
    return this.ctx.storage.transactionSync(() => {
      // 只換期限與來源；待辦文字與 state 不動（回覆不是重新命名，也不是加入／稍後）。
      this.updateTodoDue(todoId, due, TodoDueSource.AGENT_FROM_USER_REPLY, next);
      const receipt = this.saveReceipt("todo_action", mutation, this.appliedReceipt(mutation, next));
      this.complete(claim, receipt);
      return receipt;
    });
  }

  /**
   * 一般待辦內容更新（票 #285／#295）：人手動改與 update_todo 套用共用同一個雲端函式。
   * 以 MutationRef 綁定實體、基底版號與冪等回執；只換文字與版號，期限、狀態與來源不動。
   */
  private applyTodoTextUpdate(
    mutation: MutationRef,
    todoId: TodoId,
    rawText: string,
  ): { readonly kind: "applied" | "replayed" | "stale"; readonly receiptJson: string } {
    const nextText = rawText.trim();
    // 模型建議超過 120 字時會截成 120 字加「…」（最多 121 個字元），人手動改也走同一個上限。
    if (nextText.length === 0 || [...nextText].length > MAX_UPDATE_FACT_TEXT_CHARS + 1) {
      throw ApiError.badRequest("待辦內容需 1–120 字");
    }
    const replayed = this.replayReceipt("todo_action", mutation);
    if (replayed !== null) return { kind: "replayed", receiptJson: replayed };
    const row = this.sql().exec("SELECT revision FROM todo WHERE todo_id = ?", todoId).toArray()[0];
    if (row === undefined) throw ApiError.notFound("找不到這張待辦");
    const revision = num(row, "revision");
    if (mutation.baseRevision !== BigInt(revision)) {
      return {
        kind: "stale",
        receiptJson: this.saveReceipt("todo_action", mutation, this.staleReceipt(mutation, "text", revision)),
      };
    }
    const next = revision + 1;
    const updated = this.updateTodoText(todoId, nextText, next);
    if (updated !== 1) throw new Error("改待辦內容時目標已不存在");
    return {
      kind: "applied",
      receiptJson: this.saveReceipt("todo_action", mutation, this.appliedReceipt(mutation, next)),
    };
  }

  /** 只換文字與版號的 SQL；applyTodoTextUpdate 與 update_todo 套用都會走這裡（有 dealId 時鎖定這一案）。 */
  private updateTodoText(todoId: TodoId, nextText: string, nextRevision: number, dealId?: DealId): number {
    const updated =
      dealId === undefined
        ? this.sql().exec(
            "UPDATE todo SET text = ?, revision = ? WHERE todo_id = ?",
            nextText,
            nextRevision,
            todoId,
          )
        : this.sql().exec(
            "UPDATE todo SET text = ?, revision = ? WHERE todo_id = ? AND deal_id = ?",
            nextText,
            nextRevision,
            todoId,
            dealId,
          );
    return updated.rowsWritten;
  }
  /**
   * 改既有待辦的期限：手動回覆（D5Q）與更新狀況建議（票 #285）共用同一條寫入路徑。
   * 只換期限、來源與版號，不動待辦文字、狀態與稍後時間；有 dealId 時同時鎖定這一案。
   */
  private updateTodoDue(
    todoId: TodoId,
    due: { readonly dueDate?: string; readonly dueAt?: string; readonly state?: TodoDueState },
    source: TodoDueSource,
    nextRevision: number,
    dealId?: DealId,
  ): number {
    const dueState = due.state ?? TodoDueState.FIXED;
    const updated =
      dealId === undefined
        ? this.sql().exec(
            "UPDATE todo SET due_state = ?, due_date = ?, due_at = ?, due_source = ?, revision = ? WHERE todo_id = ?",
            dueState,
            due.dueDate ?? null,
            due.dueAt ?? null,
            source,
            nextRevision,
            todoId,
          )
        : this.sql().exec(
            "UPDATE todo SET due_state = ?, due_date = ?, due_at = ?, due_source = ?, revision = ? WHERE todo_id = ? AND deal_id = ?",
            dueState,
            due.dueDate ?? null,
            due.dueAt ?? null,
            source,
            nextRevision,
            todoId,
            dealId,
          );
    return updated.rowsWritten;
  }
  // ---------------------------------------------------------------- 處理中記號（票 #164）

  /**
   * 搶「處理中」記號：同一個動作同時只有一個請求叫得到模型、扣得到額度。
   * 給沒有專用兩段式方法的「查回執 → 叫模型 → 寫回執」路徑（信稿改寫、錄音產生草稿）用。
   */
  async claimMutation(ctx: WorkspaceContext, input: MutationClaim): Promise<ClaimOutcome> {
    this.authorize(ctx);
    return this.claim(input);
  }

  /** 這次的結果寫回去（與正本的同一次回應一模一樣）：同一個 id 重放就拿得到它。 */
  async completeMutation(ctx: WorkspaceContext, claim: ClaimHandover, resultJson: string): Promise<void> {
    this.authorize(ctx);
    this.complete(claim, resultJson);
  }

  /** 這次沒有結果（上游失敗、額度不足、模型看不懂）：記號放掉，同一個 id 重送可以重做。 */
  async releaseMutation(ctx: WorkspaceContext, claim: ClaimHandover): Promise<void> {
    this.authorize(ctx);
    this.release(claim);
  }

  async applyLetterEdit(ctx: WorkspaceContext, letterIdRaw: string, raw: CheckedBody<typeof LetterEditSchema>): Promise<string> {    this.authorize(ctx);
    const edit = openBody(LetterEditSchema, raw);
    const mutation = this.mutationOf(edit.mutation);
    const replayed = this.replayReceipt("letter_edit", mutation);
    if (replayed !== null) return replayed;
    const letterId = LetterId.parse(mutation.entityId);
    if (!letterId) throw ApiError.badRequest("letter_id 格式不正確");
    if (letterId !== letterIdRaw) throw ApiError.badRequest("路徑與內容的 letter_id 不一致");
    const letter = this.loadLetter(letterId);
    if (letter === null) throw ApiError.notFound("找不到這封信稿");
    if (edit.field === LetterField.ATTACHMENTS) throw ApiError.badRequest("附件請走 LetterAttachmentEdit");
    const current = letter.revision;
    if (mutation.baseRevision !== BigInt(current)) {
      return this.saveReceipt("letter_edit", mutation, this.staleReceipt(mutation, LETTER_FIELD_NAME[edit.field], current));
    }

    // 人碰過的欄位整欄歸人，AI 之後只能提建議（contract/AGENTS.md §2）。
    const next = this.applyLetterFieldChanges(letter, [
      { field: edit.field, text: edit.text, paragraphIndex: edit.paragraphIndex, recipients: edit.recipients },
    ]);
    this.saveLetter(next);
    return this.saveReceipt("letter_edit", mutation, this.appliedReceipt(mutation, next.revision));
  }

  async applyLetterAttachmentEdit(ctx: WorkspaceContext, letterIdRaw: string, raw: CheckedBody<typeof LetterAttachmentEditSchema>): Promise<string> {
    this.authorize(ctx);
    const edit = openBody(LetterAttachmentEditSchema, raw);
    const mutation = this.mutationOf(edit.mutation);
    const replayed = this.replayReceipt("letter_attachment_edit", mutation);
    if (replayed !== null) return replayed;
    const letterId = LetterId.parse(mutation.entityId);
    if (!letterId) throw ApiError.badRequest("letter_id 格式不正確");
    if (letterId !== letterIdRaw) throw ApiError.badRequest("路徑與內容的 letter_id 不一致");
    const letter = this.loadLetter(letterId);
    if (letter === null) throw ApiError.notFound("找不到這封信稿");
    if (mutation.baseRevision !== BigInt(letter.revision)) {
      return this.saveReceipt("letter_attachment_edit", mutation, this.staleReceipt(mutation, LETTER_FIELD_NAME[LetterField.ATTACHMENTS], letter.revision));
    }
    if (!isSafeIdPart(edit.attachmentId)) throw ApiError.badRequest("attachment_id 格式不正確");

    const attachments = [...letter.attachments];
    const index = attachments.findIndex((item) => item.attachmentId === edit.attachmentId);
    if (edit.action === AttachmentEditAction.ADD) {
      if (!edit.attachment) throw ApiError.badRequest("新增附件需要檔名與大小");
      const added = create(LetterAttachmentSchema, {
        attachmentId: edit.attachmentId,
        fileName: edit.attachment.fileName,
        sizeBytes: edit.attachment.sizeBytes,
        state: AttachmentState.PRESENT,
      });
      // 人自己把移除的附件加回來是允許的；只有 AI 不能讓 tombstone 復活。
      if (index >= 0) attachments[index] = added;
      else attachments.push(added);
    } else if (edit.action === AttachmentEditAction.REMOVE) {
      const existing = index < 0 ? undefined : attachments[index];
      if (!existing) throw ApiError.notFound("找不到這個附件");
      attachments[index] = create(LetterAttachmentSchema, {
        attachmentId: existing.attachmentId,
        fileName: existing.fileName,
        sizeBytes: existing.sizeBytes,
        state: AttachmentState.REMOVED_BY_HUMAN,
      });
    } else {
      throw ApiError.badRequest("未知的附件動作");
    }
    this.saveLetter({
      ...letter,
      revision: letter.revision + 1,
      attachments,
      ownership: upsertOwnership(letter.ownership, LetterField.ATTACHMENTS, letter.revision + 1),
    });
    return this.saveReceipt("letter_attachment_edit", mutation, this.appliedReceipt(mutation, letter.revision + 1));
  }
  // ---------------------------------------------------------------- 聯絡人（票 #291）

  /** 這個帳號所有活躍聯絡人（建立順序）；雲端只存品牌、稱呼、Email 與職稱。 */
  async listContacts(ctx: WorkspaceContext): Promise<string> {
    this.authorize(ctx);
    return JSON.stringify(
      toJson(
        ContactListSchema,
        create(ContactListSchema, {
          workspaceId: this.#workspaceId,
          contacts: this.contactRows().map((row) => this.contactMessage(row)),
        }),
      ),
    );
  }

  /**
   * 建立聯絡人：mutation.entity_id 是 workspace_id、base_revision 固定 0。
   * 同一個 client_mutation_id 重送回同一份結果；同帳號活躍 Email 重複回 CONFLICT(email)
   * 並附 existing_contact，不覆蓋、不合併、不建第二筆。
   */
  async createContact(
    ctx: WorkspaceContext,
    raw: CheckedBody<typeof CreateContactSchema>,
  ): Promise<{ readonly created: boolean; readonly resultJson: string }> {
    this.authorize(ctx);
    const request = openBody(CreateContactSchema, raw);
    const mutation = this.mutationOf(request.mutation);
    if (mutation.entityId !== this.#workspaceId) throw ApiError.badRequest("mutation.entity_id 必須等於 workspace_id");
    if (mutation.baseRevision !== 0n) throw ApiError.badRequest("新增聯絡人的 base_revision 必須是 0");
    const value = this.contactInput(request);
    const replayed = this.replayReceipt("contact_create", mutation);
    if (replayed !== null) return { created: false, resultJson: replayed };
    return this.ctx.storage.transactionSync(() => {
      const emailOwner = value.email.length === 0 ? null : this.contactRowByActiveEmail(value.email);
      const decision = decideContactCreate({
        normalized: value,
        activeEmailOwner:
          emailOwner === null ? null : { contactId: emailOwner.contactId, revision: emailOwner.revision },
      });
      if (decision.kind === "duplicate_email") {
        const existing = this.loadContactRow(ContactId.trust(decision.existing.contactId));
        if (existing === null) throw new Error("active email 對不到既有聯絡人");
        const receipt = create(ReceiptSchema, {
          workspaceId: this.#workspaceId,
          mutation,
          status: ReceiptStatus.CONFLICT,
          revision: BigInt(existing.revision),
          conflicts: [{ field: "email", baseRevision: 0n, serverRevision: BigInt(existing.revision), suggestionId: "" }],
          appliedAt: timestampFromDate(new Date()),
        });
        const resultJson = this.contactMutationResult(receipt, null, existing);
        this.saveReceipt("contact_create", mutation, resultJson);
        return { created: false, resultJson };
      }
      const now = new Date().toISOString();
      const contactId = mintContactId();
      this.sql().exec(
        `INSERT INTO contact (contact_id, name, email, email_norm, title, revision, state, created_at, updated_at, deleted_at)
         VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, NULL)`,
        contactId,
        value.name,
        value.email,
        value.email,
        value.title,
        1,
        CONTACT_STATE_ACTIVE,
        now,
        now,
      );
      for (const brandId of value.brandIds) {
        this.sql().exec("INSERT INTO contact_brand (contact_id, brand_id) VALUES (?, ?)", contactId, brandId);
      }
      const contact = this.loadContactRow(contactId);
      if (contact === null) throw new Error("剛寫入的聯絡人讀不到");
      const receipt = fromJson(ReceiptSchema, JSON.parse(this.appliedReceipt(mutation, 1)) as JsonValue);
      const resultJson = this.contactMutationResult(receipt, contact, null);
      this.saveReceipt("contact_create", mutation, resultJson);
      return { created: true, resultJson };
    });
  }

  /** 修改聯絡人（票 #292）：base_revision 樂觀鎖；判斷與寫入在 contactWrites.ts。 */
  async updateContact(ctx: WorkspaceContext, contactIdRaw: string, raw: CheckedBody<typeof UpdateContactSchema>): Promise<string> {
    this.authorize(ctx);
    const request = openBody(UpdateContactSchema, raw);
    const mutation = this.mutationOf(request.mutation);
    const contactId = this.contactTarget(contactIdRaw, mutation);
    const value = this.contactInput(request);
    return this.contactWrite("contact_edit", mutation, () => writeContactUpdate(this.contactPort(), contactId, mutation, value));
  }

  /** 軟刪除聯絡人（票 #292）。 */
  async deleteContact(ctx: WorkspaceContext, contactIdRaw: string, raw: CheckedBody<typeof DeleteContactSchema>): Promise<string> {
    this.authorize(ctx);
    const request = openBody(DeleteContactSchema, raw);
    const mutation = this.mutationOf(request.mutation);
    const contactId = this.contactTarget(contactIdRaw, mutation);
    return this.contactWrite("contact_delete", mutation, () => writeContactDelete(this.contactPort(), contactId, mutation));
  }

  private contactTarget(raw: string, mutation: MutationRef): ContactId {
    const contactId = ContactId.parse(raw);
    if (contactId === null) throw ApiError.badRequest("contact_id 格式不正確");
    if (mutation.entityId !== contactId) throw ApiError.badRequest("mutation.entity_id 必須等於 contact_id");
    return contactId;
  }

  /** 正規化四個雲端欄位並確認品牌都是這個帳號的。 */
  private contactInput(input: ContactWriteInput): ContactWriteInput {
    const normalized = normalizeContactInput(input);
    if (!normalized.ok) throw ApiError.badRequest(contactInputErrorReason(normalized.problem));
    for (const rawBrandId of normalized.value.brandIds) {
      const brandId = BrandId.parse(rawBrandId);
      if (brandId === null || this.loadBrand(brandId) === null) throw ApiError.notFound("找不到這個品牌");
    }
    return normalized.value;
  }

  private contactWrite(operation: ReceiptOperation, mutation: MutationRef, write: () => string): string {
    const replayed = this.replayReceipt(operation, mutation);
    if (replayed !== null) return replayed;
    return this.ctx.storage.transactionSync(() => this.saveReceipt(operation, mutation, write()));
  }

  private contactPort(): ContactWritePort {
    const receipt = (json: string): Receipt => fromJson(ReceiptSchema, JSON.parse(json) as JsonValue);
    return {
      sql: this.sql(),
      load: (contactId) => this.loadContactRow(contactId),
      activeByEmail: (email) => this.contactRowByActiveEmail(email),
      applied: (mutation, revision) => receipt(this.appliedReceipt(mutation, revision)),
      conflict: (mutation, field, serverRevision) => receipt(this.staleReceipt(mutation, field, serverRevision)),
      result: (value, contact, existing) => this.contactMutationResult(value, contact, existing),
    };
  }
  // ---------------------------------------------------------------- 品牌

  /** 這個帳號的品牌清單（建立順序）。 */
  async listBrands(ctx: WorkspaceContext): Promise<string> {
    this.authorize(ctx);
    const rows = this.visibleBrandRows();
    return JSON.stringify(
      toJson(
        BrandListSchema,
        create(BrandListSchema, {
          workspaceId: this.#workspaceId,
          brands: rows.map((row) => this.brandMessage(this.brandRow(row))),
        }),
      ),
    );
  }

  /**
   * 單獨建立品牌（票 #246）：還沒有會議或案子的新品牌也可以先建好，等聯絡人來掛。
   * 同一個帳號同一個 request_id 重送回同一份 Brand JSON、不多建；request_id 存在
   * 既有的 receipt 表（跟草稿歸案、案子建立同一套重放鍵），撞到別的端點明確 409。
   * 名稱規則與 AssignDraftBrand 的 NEW_BRAND 相同；同名不擋、不合併。
   */
  async createBrand(ctx: WorkspaceContext, raw: CheckedBody<typeof CreateBrandRequestSchema>): Promise<string> {
    this.authorize(ctx);
    const request = openBody(CreateBrandRequestSchema, raw);
    if (!isSafeIdPart(request.requestId)) throw ApiError.badRequest("request_id 格式不正確");
    const displayName = brandDisplayName(request.displayName);
    const note = brandNoteText(request.note);
    const replayed = this.replayBrandCreate(request.requestId);
    if (replayed !== null) return replayed;
    return this.ctx.storage.transactionSync(() => {
      const brand = this.insertBrand(displayName, true, note);
      return this.saveBrandCreate(request.requestId, JSON.stringify(toJson(BrandSchema, this.brandMessage(brand))));
    });
  }

  /** 票 #374：收回剛剛那次建立。 */
  async undoCreateBrand(ctx: WorkspaceContext, brandIdRaw: string): Promise<string> {
    this.authorize(ctx);
    const brandId = BrandId.parse(brandIdRaw);
    if (!brandId) throw ApiError.badRequest("brand_id 格式不正確");
    return this.ctx.storage.transactionSync(() =>
      undoOnce(this.sql(), `undo-create/${brandId}`, "brand_undo_create", () => {
        // 別的帳號的品牌不在這個 DO 裡：讀不到就是 404。
        const brand = this.loadBrand(brandId);
        if (brand === null) throw ApiError.notFound("找不到這個品牌");
        if (brand.revision !== 1 || brandInUse(this.sql(), brandId)) throw ApiError.conflict("這個品牌已經用過，不能復原");
        this.sql().exec("DELETE FROM brand WHERE brand_id = ?", brandId);
        return JSON.stringify(toJson(UndoCreateBrandResultSchema, create(UndoCreateBrandResultSchema, { brandId })));
      }),
    );
  }

  /**
   * 給模型挑的品牌清單：只有 id 與顯示名稱，而且只有這個帳號的（呼叫端就是這個 DO）。
   * 模型輸出不可信，猜回來的 id 還要再過 resolveModelBrandGuess 一次才寫進資料庫。
   */
  async brandCandidates(ctx: WorkspaceContext): Promise<PlanBrand[]> {
    this.authorize(ctx);
    return this.brandRefs();
  }

  /** 票 #495：自我介紹的讀寫；規則在 userProfile.ts。同一個 client_mutation_id 回同一份結果。 */
  async getProfile(ctx: WorkspaceContext): Promise<ProfileFields> { this.authorize(ctx); return readProfile(this.sql()); }
  async setProfile(ctx: WorkspaceContext, raw: Parameters<typeof profileUpdateRequest>[0]): Promise<string> { this.authorize(ctx); const { clientMutationId, changes } = profileUpdateRequest(raw); const m = create(MutationRefSchema, { workspaceId: this.#workspaceId, clientMutationId, entityId: "user_profile" }); return this.replayReceipt("profile_update", m) ?? this.ctx.storage.transactionSync(() => this.saveReceipt("profile_update", m, updateProfile(this.sql(), m, changes))); }

  /** 票 #463：公司與產品資料的讀寫；規則在 companyInfo.ts。所有寫入同 client_mutation_id 冪等。 */
  async listCompanyInfo(ctx: WorkspaceContext, options: { readonly query?: string; readonly includeDisabled?: boolean } = {}): Promise<string> { this.authorize(ctx); return listCompanyInfoWire(this.sql(), options); }; async companyInfoLibrary(ctx: WorkspaceContext, nowMs: number): Promise<string> { this.authorize(ctx); return companyInfoLibraryWire(this.sql(), nowMs); }; async withoutRetiredCompanyInfo(ctx: WorkspaceContext, turns: readonly SpokenTurn[]) { this.authorize(ctx); return withoutRetiredCompanyInfo(this.sql(), turns); }; async changeCompanyInfoState(ctx: WorkspaceContext, raw: Parameters<typeof companyInfoStateRequest>[0], nowIso?: string): Promise<string> { this.authorize(ctx); const input = companyInfoStateRequest(raw); const m = create(MutationRefSchema, { workspaceId: this.#workspaceId, clientMutationId: input.clientMutationId, entityId: input.infoId }); const done = this.replayReceipt("company_info_state", m) ?? this.ctx.storage.transactionSync(() => this.saveReceipt("company_info_state", m, changeCompanyInfoState(this.sql(), m, input, nowIso))); await this.scheduleEarliestAlarm(); return done; }
  async searchCompanyInfoWire(ctx: WorkspaceContext, raw: Parameters<typeof companyInfoSearchRequest>[0]): Promise<string> { this.authorize(ctx); return listCompanyInfoWire(this.sql(), companyInfoSearchRequest(raw)); }
  async activeCompanyInfo(ctx: WorkspaceContext, limit = 20): Promise<CompanyInfoRecord[]> { this.authorize(ctx); return searchCompanyInfo(this.sql(), { limit }); }
  async saveCompanyInfoBatch(ctx: WorkspaceContext, raw: Parameters<typeof companyInfoBatchRequest>[0], nowIso?: string): Promise<string> { this.authorize(ctx); const { clientMutationId, items } = companyInfoBatchRequest(raw, nowIso === undefined ? undefined : new Date(nowIso)); const m = create(MutationRefSchema, { workspaceId: this.#workspaceId, clientMutationId, entityId: "company_info" }); return this.replayReceipt("company_info_batch", m) ?? this.ctx.storage.transactionSync(() => this.saveReceipt("company_info_batch", m, saveCompanyInfoBatch(this.sql(), m, items, nowIso))); }
  async updateCompanyInfo(ctx: WorkspaceContext, raw: Parameters<typeof companyInfoUpdateRequest>[0], nowIso?: string): Promise<string> { this.authorize(ctx); const { clientMutationId, ...input } = companyInfoUpdateRequest(raw); const m = create(MutationRefSchema, { workspaceId: this.#workspaceId, clientMutationId, entityId: input.infoId }); return this.replayReceipt("company_info_update", m) ?? this.ctx.storage.transactionSync(() => this.saveReceipt("company_info_update", m, updateCompanyInfo(this.sql(), m, input, nowIso))); }
  async undoCompanyInfoBatch(ctx: WorkspaceContext, raw: Parameters<typeof companyInfoUndoRequest>[0], nowIso?: string): Promise<string> { this.authorize(ctx); const { clientMutationId, items } = companyInfoUndoRequest(raw); const m = create(MutationRefSchema, { workspaceId: this.#workspaceId, clientMutationId, entityId: "company_info" }); return this.replayReceipt("company_info_undo", m) ?? this.ctx.storage.transactionSync(() => this.saveReceipt("company_info_undo", m, undoCompanyInfoBatch(this.sql(), m, items, nowIso))); }

  /** 票 #419：對話的查詢（只讀）；查法在 chatDirectory.ts 與 chatLookups.ts。 */
  async chatLookup(ctx: WorkspaceContext, request: ChatLookupRequest): Promise<ChatLookupHits> {
    this.authorize(ctx);
    return runChatLookup(this.sql(), this.brandRefs(), request);
  }

  /** 給會後草稿模型的聯絡人（票 #294）：只有這個帳號的活躍聯絡人；挑幾位在 draftContacts.ts。 */
  async contactCandidates(ctx: WorkspaceContext, brandIdRaw: string | null): Promise<ContactCandidate[]> {
    this.authorize(ctx);
    const ordered = this.sql()
      .exec(
        "SELECT * FROM contact WHERE state = ? ORDER BY (email_norm <> '') DESC, updated_at DESC, rowid DESC",
        ContactState.ACTIVE,
      )
      .toArray()
      .map((row) => this.contactRow(row));
    return selectDraftContacts(ordered, brandIdRaw, this.brandRefs().map((brand) => brand.brandId));
  }

  /** 只改顯示名稱；品牌底下的案子、草稿、事實一概不動。 */
  async renameBrand(ctx: WorkspaceContext, brandIdRaw: string, raw: CheckedBody<typeof RenameBrandSchema>): Promise<string> {
    this.authorize(ctx);
    const request = openBody(RenameBrandSchema, raw);
    const mutation = this.mutationOf(request.mutation);
    const brandId = BrandId.parse(brandIdRaw);
    if (!brandId) throw ApiError.badRequest("brand_id 格式不正確");
    if (mutation.entityId !== brandId) throw ApiError.badRequest("mutation.entity_id 必須等於 brand_id");
    // 先驗名稱再看回執：重放的請求也不能繞過身分檢查。
    const displayName = brandDisplayName(request.displayName);
    const replayed = this.replayReceipt("brand_rename", mutation);
    if (replayed !== null) return replayed;
    const brand = this.loadBrand(brandId);
    if (brand === null) throw ApiError.notFound("找不到這個品牌");
    return this.ctx.storage.transactionSync(() => {
      if (mutation.baseRevision !== BigInt(brand.revision)) {
        return this.saveReceipt("brand_rename", mutation, this.brandMutationResult(this.staleReceipt(mutation, "display_name", brand.revision), brand));
      }
      const updated = this.applyBrandRename(brand, displayName, new Date().toISOString());
      return this.saveReceipt("brand_rename", mutation, this.brandMutationResult(this.appliedReceipt(mutation, updated.revision), updated));
    });
  }

  /** 品牌備註（票 #396）：和改名比同一個版本；寫一樣的內容不動。 */
  async setBrandNote(ctx: WorkspaceContext, brandIdRaw: string, raw: CheckedBody<typeof SetBrandNoteSchema>): Promise<string> {
    this.authorize(ctx);
    const request = openBody(SetBrandNoteSchema, raw);
    const mutation = this.mutationOf(request.mutation);
    const brandId = BrandId.parse(brandIdRaw);
    if (!brandId) throw ApiError.badRequest("brand_id 格式不正確");
    if (mutation.entityId !== brandId) throw ApiError.badRequest("mutation.entity_id 必須等於 brand_id");
    const note = brandNoteText(request.note);
    const replayed = this.replayReceipt("brand_note", mutation);
    if (replayed !== null) return replayed;
    const brand = this.loadBrand(brandId);
    if (brand === null) throw ApiError.notFound("找不到這個品牌");
    return this.ctx.storage.transactionSync(() => {
      if (mutation.baseRevision !== BigInt(brand.revision)) {
        return this.saveReceipt("brand_note", mutation, this.brandMutationResult(this.staleReceipt(mutation, "note", brand.revision), brand));
      }
      if (brand.note === note) {
        return this.saveReceipt("brand_note", mutation, this.brandMutationResult(this.appliedReceipt(mutation, brand.revision), brand));
      }
      const updated: BrandRow = { ...brand, note, revision: brand.revision + 1, updatedAt: new Date().toISOString() };
      this.sql().exec(
        "UPDATE brand SET note = ?, revision = ?, updated_at = ?, listed = 1 WHERE brand_id = ?",
        updated.note,
        updated.revision,
        updated.updatedAt,
        brandId,
      );
      return this.saveReceipt("brand_note", mutation, this.brandMutationResult(this.appliedReceipt(mutation, updated.revision), updated));
    });
  }

  /** 品牌改名唯一寫入路徑：人手動改名與更新狀況建議套用共用，只換名稱與版本、listed 標成清單可見。 */
  private applyBrandRename(brand: BrandRow, displayName: string, updatedAt: string): BrandRow {
    const updated: BrandRow = {
      ...brand,
      displayName,
      revision: brand.revision + 1,
      updatedAt,
    };
    this.sql().exec(
      "UPDATE brand SET display_name = ?, revision = ?, updated_at = ?, listed = 1 WHERE brand_id = ?",
      updated.displayName,
      updated.revision,
      updated.updatedAt,
      brand.brandId,
    );
    return updated;
  }

  /**
   * 改選品牌：確認、改選、建新品牌都是同一個動作。草稿、這一場的待辦與事實要在一起
   * （transactionSync），失敗就全部不動，不會一半在 A 一半在 B。
   * 換品牌時原本的案子不屬於新品牌，所以案子一起退回未歸；反向動作（restore_deal_id）
   * 可以把原本那一案與整場資料一起還原。兩台手機同時改選時，版本較晚的拿到 CONFLICT。
   */
  async assignDraftBrand(ctx: WorkspaceContext, draftIdRaw: string, raw: CheckedBody<typeof AssignDraftBrandSchema>): Promise<string> {
    this.authorize(ctx);
    const request = openBody(AssignDraftBrandSchema, raw);
    const mutation = this.mutationOf(request.mutation);
    const draftId = DraftId.parse(draftIdRaw);
    if (!draftId) throw ApiError.badRequest("draft_id 格式不正確");
    if (mutation.entityId !== draftId) throw ApiError.badRequest("mutation.entity_id 必須等於 draft_id");
    const selection = this.brandSelection(request.target, request.brandId, request.displayName);
    if (request.restoreDealId.length > 0 && selection.target === "new") {
      throw ApiError.badRequest("新品牌沒有商機可以還原");
    }
    const replayed = this.replayReceipt("draft_brand_assign", mutation);
    if (replayed !== null) return replayed;
    const draftRow = this.sql().exec("SELECT brand_id, deal_id, revision, assignment_status, auto_actions_enabled, auto_assignment_state FROM draft WHERE draft_id = ?", draftId).toArray()[0];
    if (draftRow === undefined) throw ApiError.notFound("找不到這份草稿");
    const previousBrandId = BrandId.trust(text(draftRow, "brand_id"));
    const previousDealId = maybeText(draftRow, "deal_id");
    const revision = num(draftRow, "revision");
    if (mutation.baseRevision !== BigInt(revision)) {
      return this.saveReceipt(
        "draft_brand_assign",
        mutation,
        this.brandAssignmentResult(
          this.staleReceipt(mutation, "brand_id", revision),
          this.loadBrand(previousBrandId),
          previousBrandId,
          previousDealId,
        ),
      );
    }

    const targetBrand = selection.target === "existing" ? this.loadBrand(BrandId.parse(selection.brandId)) : null;
    const resolved = resolveBrandAssignment(targetBrand === null ? null : { brandId: targetBrand.brandId, displayName: targetBrand.displayName }, selection);
    if (!resolved.ok) throw this.brandAssignmentError(resolved.problem);

    // 反向動作要還原的案子：必須是這個帳號、而且屬於這次選定的品牌。
    let restoreDeal: DealRow | null = null;
    if (request.restoreDealId.length > 0 && targetBrand !== null) {
      const dealId = DealId.parse(request.restoreDealId);
      if (dealId === null) throw ApiError.badRequest("restore_deal_id 格式不正確");
      const candidate = this.loadDeal(dealId);
      const check = resolveAssignment(
        targetBrand.brandId,
        candidate === null ? null : { dealId: candidate.dealId, brandId: candidate.brandId },
        { target: "existing", dealId: request.restoreDealId },
      );
      if (!check.ok) throw this.assignmentError(check.problem);
      restoreDeal = candidate;
    }

    return this.ctx.storage.transactionSync(() => {
      let brand: BrandRow;
      if (resolved.brandId === null) {
        brand = this.insertBrand(resolved.displayName, true);
      } else if (targetBrand !== null) {
        brand = targetBrand;
      } else {
        // resolveBrandAssignment 只有在 targetBrand 存在時才會回 brandId；走到這裡代表決策與資料不一致。
        throw new Error("品牌改選決策與目標品牌不一致");
      }
      const brandChanged = brand.brandId !== previousBrandId;
      const nextRevision = revision + 1;
      this.sql().exec(
        `UPDATE draft SET brand_id = ?, brand_assignment_status = ?, brand_assignment_source = ?,
                          suggested_brand_name = NULL, revision = ?
         WHERE draft_id = ?`,
        brand.brandId,
        DraftAssignmentStatus.CONFIRMED,
        DraftAssignmentSource.HUMAN,
        nextRevision,
        draftId,
      );
      if (restoreDeal !== null) {
        // 反向動作：品牌、案子與這一場的資料一起回到原樣。
        this.sql().exec(
          `UPDATE draft SET deal_id = ?, assignment_status = ?, assignment_source = ?, suggested_short_name = NULL
           WHERE draft_id = ?`,
          restoreDeal.dealId,
          DraftAssignmentStatus.CONFIRMED,
          DraftAssignmentSource.HUMAN,
          draftId,
        );
        this.sql().exec("UPDATE todo SET deal_id = ? WHERE draft_id = ? AND deal_follows_draft = 1", restoreDeal.dealId, draftId);
        this.sql().exec(
          "UPDATE brand_fact SET brand_id = ?, deal_id = ? WHERE draft_id = ?",
          brand.brandId,
          restoreDeal.dealId,
          draftId,
        );
      } else if (brandChanged) {
        // 案子不屬於新品牌：一起退回未歸；只搬草稿會在原案留下殘影。
        this.sql().exec(
          `UPDATE draft SET deal_id = NULL, assignment_status = ?, assignment_source = ?, suggested_short_name = NULL
           WHERE draft_id = ?`,
          DraftAssignmentStatus.UNASSIGNED,
          DraftAssignmentSource.UNSPECIFIED,
          draftId,
        );
        this.sql().exec("UPDATE todo SET deal_id = NULL WHERE draft_id = ? AND deal_follows_draft = 1", draftId);
        this.sql().exec("UPDATE brand_fact SET brand_id = ?, deal_id = NULL WHERE draft_id = ?", brand.brandId, draftId);
      }
      // 自動填的收件人跟著品牌走（票 #314）：同一個交易，不會只換品牌、信還寄給原品牌的人。
      // 確認原品牌也重算：聯絡人在這之間刪掉或改了 Email，舊地址不能留著。
      this.refitDraftRecipients(draftId, brand.brandId);
      const dealNow = restoreDeal !== null ? restoreDeal.dealId : brandChanged ? null : previousDealId;
      if (restoreDeal !== null && num(draftRow, "auto_actions_enabled") === 1 && num(draftRow, "assignment_status") === DraftAssignmentStatus.UNASSIGNED) autoAddTodosOnAssign(this.sql(), draftId, restoreDeal.dealId);
      if (num(draftRow, "auto_assignment_state") === 1) this.sql().exec("UPDATE draft SET auto_assignment_state = 3 WHERE draft_id = ?", draftId);
      dealClose.moveDraftEstimate(this.sql(), draftId, previousDealId, dealNow);
      moveDraftProgress(this.sql(), draftId, previousDealId, dealNow);
      moveDraftStage(this.sql(), draftId, previousDealId, dealNow); if (dealNow !== previousDealId) retireDraftProgressAsksForMove(this.sql(), draftId, dealNow ?? "");
      return this.saveReceipt(
        "draft_brand_assign",
        mutation,
        this.brandAssignmentResult(this.appliedReceipt(mutation, nextRevision), brand, previousBrandId, previousDealId),
      );
    });
  }

  /** 呼叫端負責交易。 */
  private refitDraftRecipients(draftId: DraftId, brandId: BrandId): void {
    const brandEmails = new Set([...this.contactsOfBrand(brandId).values()].map((contact) => contact.email));
    for (const row of this.sql().exec("SELECT letter_id FROM letter WHERE draft_id = ?", draftId).toArray()) {
      const letter = this.loadLetter(LetterId.trust(text(row, "letter_id")));
      const refitted = letter === null ? null : refitRecipients(letter, brandEmails);
      if (refitted !== null) this.saveLetter(refitted);
    }
  }

  /** 品牌改選被拒的理由轉成 HTTP 錯誤：跨帳號找不到就 404，不透露對方存在。 */
  private brandAssignmentError(problem: BrandAssignmentProblem): ApiError {
    switch (problem) {
      case "unknown_brand":
        return ApiError.notFound("找不到這個品牌");
      default:
        return ApiError.badRequest(brandNameErrorReason(problem));
    }
  }

  private brandSelection(target: BrandAssignmentTarget, brandId: string, displayName: string): BrandSelection {
    switch (target) {
      case BrandAssignmentTarget.EXISTING_BRAND:
        return { target: "existing", brandId };
      case BrandAssignmentTarget.NEW_BRAND:
        return { target: "new", displayName };
      default:
        throw ApiError.badRequest("未知的品牌改選方式");
    }
  }
  // ---------------------------------------------------------------- 案子

  /**
   * 給模型挑的案子清單：id、所屬品牌、短名稱，加上這一案目前的事實與「以後別推這類」的已刪待辦。
   * - 手機已指定品牌：只給那個品牌的案子；
   * - 手機不知道品牌：給這個帳號的案子並附上品牌 id，模型才能「先挑品牌、再挑該品牌的案子」，
   *   寫入前照樣由 `resolveModelGuess` 驗「這個案子屬於已確定的品牌」。別的帳號的案子不會進來。
   * 事實與已刪待辦都只跟著那一案走（`brand_fact.deal_id`／`todo.deal_id`）：同品牌另一案與別的帳號不會混進來。
   */
  async dealCandidates(ctx: WorkspaceContext, brandIdRaw: string | null): Promise<PlanDeal[]> {
    this.authorize(ctx);
    const brandId = brandIdRaw === null ? null : BrandId.parse(brandIdRaw);
    if (brandIdRaw !== null && brandId === null) throw ApiError.badRequest("brand_id 格式不正確");
    const rows =
      brandId === null
        ? this.sql().exec("SELECT deal_id, brand_id, short_name FROM deal ORDER BY rowid").toArray()
        : this.sql().exec("SELECT deal_id, brand_id, short_name FROM deal WHERE brand_id = ? ORDER BY rowid", brandId).toArray();
    // 只有掛在案子底下的事實才算案情（沒歸案的事實留在草稿裡，不屬於任何一案）。
    const factRows =
      brandId === null
        ? this.sql()
            .exec(
              `SELECT brand_fact.deal_id AS deal_id, brand_fact.text AS text, brand_fact.state AS state
                 FROM brand_fact JOIN deal ON deal.deal_id = brand_fact.deal_id
                ORDER BY MAX(COALESCE(brand_fact.updated_at, ''), COALESCE(brand_fact.confirmed_at, ''), brand_fact.created_at) DESC,
                         CASE WHEN brand_fact.updated_at IS NULL THEN 1 ELSE 0 END ASC,
                         brand_fact.rowid DESC`,
            )
            .toArray()
        : this.sql()
            .exec(
              `SELECT brand_fact.deal_id AS deal_id, brand_fact.text AS text, brand_fact.state AS state
                 FROM brand_fact JOIN deal ON deal.deal_id = brand_fact.deal_id
                WHERE deal.brand_id = ?
                ORDER BY MAX(COALESCE(brand_fact.updated_at, ''), COALESCE(brand_fact.confirmed_at, ''), brand_fact.created_at) DESC,
                         CASE WHEN brand_fact.updated_at IS NULL THEN 1 ELSE 0 END ASC,
                         brand_fact.rowid DESC`,
              brandId,
            )
            .toArray();
    const factsByDeal = new Map<string, PlanDealFact[]>();
    for (const fact of factRows) {
      const dealId = text(fact, "deal_id");
      const facts = factsByDeal.get(dealId) ?? [];
      const content = text(fact, "text").trim();
      if (facts.length >= MAX_DEAL_FACTS || content.length === 0) continue;
      // 契約的 PAUSED 屬 #61，目前沒有寫入者；不是客戶希望的一律照已確認的事實帶（不當成期望）。
      facts.push({
        text: content,
        state: factStateOf(fact) === BrandFactState.CUSTOMER_HOPE ? "customer_hope" : "confirmed",
      });
      factsByDeal.set(dealId, facts);
    }
    const dismissedByDeal = dismissedTodosByDeal(this.sql(), brandId);
    return rows.map((row) => {
      const dealId = text(row, "deal_id");
      const dismissedTodos = dismissedByDeal.get(dealId) ?? [];
      return {
        dealId,
        brandId: text(row, "brand_id"),
        shortName: text(row, "short_name"),
        facts: factsByDeal.get(dealId) ?? [],
        ...(dismissedTodos.length === 0 ? {} : { dismissedTodos }),
      };
    });
  }

  /** 品牌的案子清單（建立順序）；查一個案子只看到自己的事實與待辦。 */
  async listDeals(ctx: WorkspaceContext, brandIdRaw: string): Promise<string> {
    this.authorize(ctx);
    const brandId = BrandId.parse(brandIdRaw);
    if (!brandId) throw ApiError.badRequest("brand_id 格式不正確");
    const rows = this.sql().exec("SELECT * FROM deal WHERE brand_id = ? ORDER BY rowid", brandId).toArray();
    return JSON.stringify(
      toJson(
        DealListSchema,
        create(DealListSchema, {
          workspaceId: this.#workspaceId,
          brandId,
          deals: rows.map((row) => this.dealMessage(this.dealRow(row))),
        }),
      ),
    );
  }

  /**
   * 這個帳號所有品牌的案子（依品牌建立順序、同一品牌內依案子建立順序）。
   * 歸案清單要能挑別的品牌的案子，手機才知道除了這一場的品牌以外還有什麼；
   * 別的帳號的案子不會出現（這個 DO 只看得到自己的資料）。
   */
  async listAllDeals(ctx: WorkspaceContext): Promise<string> {
    this.authorize(ctx);
    const rows = this.sql()
      .exec(
        `SELECT deal.deal_id AS deal_id, deal.brand_id AS brand_id, deal.short_name AS short_name,
                deal.stage AS stage, deal.stage_human AS stage_human, deal.stage_revision AS stage_revision, deal.notes_revision AS notes_revision, deal.revision AS revision,
                deal.created_at AS created_at, deal.updated_at AS updated_at
           FROM deal JOIN brand ON brand.brand_id = deal.brand_id
          ORDER BY brand.rowid, deal.rowid`,
      )
      .toArray();
    return JSON.stringify(
      toJson(
        WorkspaceDealsSchema,
        create(WorkspaceDealsSchema, {
          workspaceId: this.#workspaceId,
          deals: rows.map((row) => this.dealMessage(this.dealRow(row))),
        }),
      ),
    );
  }

  async dealSnapshot(ctx: WorkspaceContext, dealIdRaw: string): Promise<string> {
    this.authorize(ctx);
    const dealId = DealId.parse(dealIdRaw);
    if (!dealId) throw ApiError.badRequest("deal_id 格式不正確");
    const deal = this.loadDeal(dealId);
    if (deal === null) throw ApiError.notFound("找不到這個商機");
    const facts = this.sql().exec("SELECT * FROM brand_fact WHERE deal_id = ? ORDER BY rowid", dealId).toArray();
    const todos = this.sql().exec(
      "SELECT * FROM todo WHERE deal_id = ? AND NOT (state = ? AND auto_state = 2) ORDER BY rowid",
      dealId,
      TodoState.SUGGESTED,
    ).toArray();
    const drafts = this.sql().exec("SELECT draft_id FROM draft WHERE deal_id = ? ORDER BY rowid", dealId).toArray();
    return JSON.stringify(
      toJson(
        DealSnapshotSchema,
        create(DealSnapshotSchema, {
          workspaceId: this.#workspaceId,
          deal: this.dealMessage(deal),
          facts: facts.map((row) => this.brandFactMessage(row)),
          todos: todos.map((row) => this.todoMessage(row, text(row, "draft_id"))),
          draftIds: drafts.map((row) => text(row, "draft_id")),
          notes: noteMessages(this.sql(), dealId),
          mails: mailMessages(this.sql(), dealId),
          appliedUpdates: this.appliedDealUpdates(dealId),
          meddic: dealMeddic(this.sql(), this.#workspaceId, dealId),
          progress: dealProgress(this.sql(), dealId),
          expectedClose: dealClose.expectedCloseMessage(dealClose.presentClose(this.sql(), dealId)),
          autoActions: dealAutoActions(this.sql(), dealId),
        }),
      ),
    );
  }

  /** 按完成套用過的更新狀況（票 #396）：只列真的套用的項目，給往來時間軸唯讀顯示。 */
  private appliedDealUpdates(dealId: DealId): DealUpdateSuggestion[] {
    return this.sql()
      .exec(
        "SELECT suggestion_id, apply_result_json FROM deal_update_suggestion WHERE deal_id = ? AND status = ? ORDER BY created_at DESC, rowid DESC",
        dealId,
        DealUpdateStatus.APPLIED,
      )
      .toArray()
      .map((row) => {
        const message = this.dealUpdateSuggestionMessage(SuggestionId.trust(text(row, "suggestion_id")));
        const outcomes = parseStoredApplyOutcomes(maybeText(row, "apply_result_json"));
        message.items = message.items.filter((_item, index) => outcomes?.[index]?.applied === true);
        delete message.expiresAt; // 套用過的不再到期
        return message;
      })
      .filter((message) => message.items.length > 0);
  }

  /** 品牌頁手動開案；草稿歸案時走 AssignDraft，在同一個交易裡建案加搬遷。 */
  async createDeal(ctx: WorkspaceContext, brandIdRaw: string, raw: CheckedBody<typeof CreateDealSchema>): Promise<string> {
    this.authorize(ctx);
    const request = openBody(CreateDealSchema, raw);
    const mutation = this.mutationOf(request.mutation);
    // 先驗路徑與內容，再看回執：重放的請求也不能绕過身分檢查。
    const brandId = BrandId.parse(brandIdRaw);
    if (!brandId) throw ApiError.badRequest("brand_id 格式不正確");
    if (request.brandId !== brandId) throw ApiError.badRequest("路徑與內容的 brand_id 不一致");
    if (mutation.entityId !== brandId) throw ApiError.badRequest("mutation.entity_id 必須等於 brand_id");
    const shortName = dealShortName(request.shortName);
    if (!(request.stage in DealStage)) throw ApiError.badRequest("沒有這個階段");
    const stage = request.stage === DealStage.UNSPECIFIED ? DealStage.PROSPECT : request.stage;
    const replayed = this.replayReceipt("deal_create", mutation);
    if (replayed !== null) return replayed;
    // 案子只能掛在這個帳號真的有的品牌底下：客戶端說一個沒建立過的 id 不會長出品牌或孤兒案。
    if (this.loadBrand(brandId) === null) throw ApiError.notFound("找不到這個品牌");
    return this.ctx.storage.transactionSync(() => {
      const taken = request.reuseUnnamed ? takeUnnamedDeal(this.sql(), brandId, shortName) : null;
      const deal = (taken === null ? null : this.loadDeal(DealId.trust(taken))) ?? this.insertDeal(brandId, shortName, stage, request.imported);
      return this.saveReceipt("deal_create", mutation, this.dealMutationResult(this.appliedReceipt(mutation, deal.revision), deal));
    });
  }

  /** 票 #375：收回剛剛那次建立（同 [undoCreateBrand] 的規則）：版本仍是 1、底下什麼都沒掛才刪。 */
  async undoCreateDeal(ctx: WorkspaceContext, dealIdRaw: string): Promise<string> {
    this.authorize(ctx);
    const dealId = DealId.parse(dealIdRaw);
    if (!dealId) throw ApiError.badRequest("deal_id 格式不正確");
    return this.ctx.storage.transactionSync(() =>
      undoOnce(this.sql(), `undo-create/${dealId}`, "deal_undo_create", () => {
        const deal = this.loadDeal(dealId);
        if (deal === null) throw ApiError.notFound("找不到這個商機");
        if (deal.revision !== 1 || dealInUse(this.sql(), dealId)) throw ApiError.conflict("這個商機已經用過，不能復原");
        forgetDealOpportunities(this.sql(), dealId); this.sql().exec("DELETE FROM deal WHERE deal_id = ?", dealId);
        return JSON.stringify(toJson(UndoCreateDealResultSchema, create(UndoCreateDealResultSchema, { dealId })));
      }),
    );
  }

  /** 票 #375：對話在商機上加一件待辦（沒有草稿）；同一個編號重送拿回同一件。 */
  async createDealTodo(ctx: WorkspaceContext, dealIdRaw: string, raw: CheckedBody<typeof CreateTodoRequestSchema>): Promise<string> {
    this.authorize(ctx);
    const request = openBody(CreateTodoRequestSchema, raw);
    const mutation = this.mutationOf(request.mutation);
    const dealId = DealId.parse(dealIdRaw);
    if (!dealId || mutation.entityId !== dealId) throw ApiError.badRequest("deal_id 格式不正確或與內容不一致");
    const words = todoWords(request.text, request.dueDate);
    const replayed = this.replayReceipt("todo_create", mutation);
    if (replayed !== null) return replayed;
    if (this.loadDeal(dealId) === null) throw ApiError.notFound("找不到這個商機");
    return this.ctx.storage.transactionSync(() => {
      const todoId = TodoId.trust(mintId("todo"));
      this.insertTodo({ ...words, todoId, draftId: "", dealId, dueAt: undefined, dueSource: TodoDueSource.AGENT, state: TodoState.ADDED, acceptsInput: true, quickReplies: [], sourceRefJson: null, reminderTitle: "", imported: request.imported });
      const row = this.sql().exec("SELECT * FROM todo WHERE todo_id = ?", todoId).one();
      const result = create(TodoMutationResultSchema, { receipt: this.receiptOf(this.appliedReceipt(mutation, 1)), todo: this.todoMessage(row, "") });
      return this.saveReceipt("todo_create", mutation, JSON.stringify(toJson(TodoMutationResultSchema, result)));
    });
  }

  /** 票 #375：收回對話剛建的那一件；順手開的商機也沒人動過才一起刪。 */
  async undoCreateTodo(ctx: WorkspaceContext, todoIdRaw: string, raw: CheckedBody<typeof UndoCreateTodoRequestSchema>): Promise<string> {
    this.authorize(ctx);
    const { removeDeal } = openBody(UndoCreateTodoRequestSchema, raw);
    const todoId = TodoId.parse(todoIdRaw);
    if (!todoId) throw ApiError.badRequest("todo_id 格式不正確");
    return this.ctx.storage.transactionSync(() =>
      undoOnce(this.sql(), `undo-create/${todoId}`, "todo_undo_create", () => {
        const removedDealId = undoTodo(this.sql(), todoId, removeDeal);
        const row = this.sql().exec("SELECT * FROM todo WHERE todo_id = ?", todoId).one();
        const result = create(UndoCreateTodoResultSchema, { removedDealId, todo: this.todoMessage(row, text(row, "draft_id")) });
        return JSON.stringify(toJson(UndoCreateTodoResultSchema, result));
      }),
    );
  }

  /** 只改短名稱；案子裡的事實、待辦、草稿一概不動。 */
  async renameDeal(ctx: WorkspaceContext, dealIdRaw: string, raw: CheckedBody<typeof RenameDealSchema>): Promise<string> {
    this.authorize(ctx);
    const request = openBody(RenameDealSchema, raw);
    const mutation = this.mutationOf(request.mutation);
    const dealId = DealId.parse(dealIdRaw);
    if (!dealId) throw ApiError.badRequest("deal_id 格式不正確");
    if (mutation.entityId !== dealId) throw ApiError.badRequest("mutation.entity_id 必須等於 deal_id");
    const replayed = this.replayReceipt("deal_rename", mutation);
    if (replayed !== null) return replayed;
    const deal = this.loadDeal(dealId);
    if (deal === null) throw ApiError.notFound("找不到這個商機");
    const updated: DealRow = {
      ...deal,
      shortName: dealShortName(request.shortName),
      revision: deal.revision + 1,
      updatedAt: new Date().toISOString(),
    };
    // 改名與回執同一個交易：回執沒寫成就整筆回滾，不會變成「改了但手機不知道」的殘結果。
    return this.ctx.storage.transactionSync(() => {
      if (mutation.baseRevision !== BigInt(deal.revision)) {
        return this.saveReceipt("deal_rename", mutation, this.dealMutationResult(this.staleReceipt(mutation, "short_name", deal.revision), deal));
      }
      this.sql().exec(
        "UPDATE deal SET short_name = ?, revision = ?, updated_at = ? WHERE deal_id = ?",
        updated.shortName,
        updated.revision,
        updated.updatedAt,
        dealId,
      );
      return this.saveReceipt("deal_rename", mutation, this.dealMutationResult(this.appliedReceipt(mutation, updated.revision), updated));
    });
  }

  /**
   * 改階段（票 #395）：版本對不上回目前最新的；改成一樣的不多記；
   * 階段、紀錄與回執同一個交易。
   */
  async changeDealStage(ctx: WorkspaceContext, dealIdRaw: string, raw: CheckedBody<typeof ChangeDealStageSchema>): Promise<string> {
    this.authorize(ctx);
    const request = openBody(ChangeDealStageSchema, raw);
    const mutation = this.mutationOf(request.mutation);
    const dealId = DealId.parse(dealIdRaw);
    if (!dealId) throw ApiError.badRequest("deal_id 格式不正確");
    if (mutation.entityId !== dealId) throw ApiError.badRequest("mutation.entity_id 必須等於 deal_id");
    const stage = request.stage;
    if (stage === DealStage.UNSPECIFIED || !(stage in DealStage)) throw ApiError.badRequest("要指定改到哪一個階段");
    const replayed = this.replayReceipt("deal_stage", mutation);
    if (replayed !== null) return replayed;
    const deal = this.loadDeal(dealId);
    if (deal === null) throw ApiError.notFound("找不到這個商機");
    return this.ctx.storage.transactionSync(() => {
      if (mutation.baseRevision !== BigInt(deal.revision)) {
        return this.saveReceipt("deal_stage", mutation, this.dealMutationResult(this.staleReceipt(mutation, "stage", deal.revision), deal));
      }
      if (deal.stage === stage) {
        return this.saveReceipt("deal_stage", mutation, this.dealMutationResult(this.appliedReceipt(mutation, deal.revision), deal));
      }
      recordHumanStageChange(this.sql(), dealId, deal.stage, stage, new Date().toISOString());
      const updated = this.loadDeal(dealId);
      if (updated === null) throw ApiError.notFound("找不到這個商機");
      return this.saveReceipt("deal_stage", mutation, this.dealMutationResult(this.appliedReceipt(mutation, updated.revision), updated));
    });
  }
  // ---------------------------------------------------------------- 預期成交日（票 #412）

  async setExpectedClose(ctx: WorkspaceContext, dealIdRaw: string, raw: CheckedBody<typeof SetExpectedCloseSchema>): Promise<string> {
    this.authorize(ctx);
    const request = openBody(SetExpectedCloseSchema, raw);
    return this.editExpectedClose(dealIdRaw, request.mutation, { kind: "set", date: request.date });
  }

  async undoExpectedClose(ctx: WorkspaceContext, dealIdRaw: string, raw: CheckedBody<typeof UndoExpectedCloseSchema>): Promise<string> {
    this.authorize(ctx);
    return this.editExpectedClose(dealIdRaw, openBody(UndoExpectedCloseSchema, raw).mutation, { kind: "undo" });
  }

  async decideExpectedClose(ctx: WorkspaceContext, dealIdRaw: string, raw: CheckedBody<typeof DecideExpectedCloseSuggestionSchema>): Promise<string> {
    this.authorize(ctx);
    const request = openBody(DecideExpectedCloseSuggestionSchema, raw);
    return this.editExpectedClose(dealIdRaw, request.mutation, { kind: "decide", draftId: request.draftId, adopt: request.adopt });
  }

  private editExpectedClose(dealIdRaw: string, mutation: MutationRef | undefined, edit: CloseEdit): string {
    return writeExpectedClose(this.dealWriteHost("expected_close"), dealIdRaw, this.mutationOf(mutation), edit);
  }

  private dealWriteHost(field: string): DealWriteHost<ReceiptOperation> {
    return {
      sql: this.sql(),
      replay: (operation, ref) => this.replayReceipt(operation, ref),
      save: (operation, ref, json) => this.saveReceipt(operation, ref, json),
      receipt: (ref, applied, revision) => (applied ? this.appliedReceipt(ref, revision) : this.staleReceipt(ref, field, revision)),
      dealExists: (dealId) => this.loadDeal(dealId) !== null,
      transaction: (run) => this.ctx.storage.transactionSync(run),
    };
  }
  async setDealProgress(ctx: WorkspaceContext, dealIdRaw: string, raw: CheckedBody<typeof SetDealProgressSchema>): Promise<string> {
    this.authorize(ctx);
    const request = openBody(SetDealProgressSchema, raw);
    return writeDealProgress(this.dealWriteHost("progress"), dealIdRaw, this.mutationOf(request.mutation), request);
  }
  async decideProgressCandidate(
    ctx: WorkspaceContext,
    dealIdRaw: string,
    raw: CheckedBody<typeof DecideDealProgressCandidateSchema>,
  ): Promise<string> {
    this.authorize(ctx);
    const request = openBody(DecideDealProgressCandidateSchema, raw);
    return decideProgressCandidate(this.dealWriteHost("progress"), dealIdRaw, this.mutationOf(request.mutation), request);
  }
  async dismissStageSuggestion(ctx: WorkspaceContext, dealIdRaw: string, raw: CheckedBody<typeof DismissDealStageSuggestionSchema>): Promise<string> {
    this.authorize(ctx);
    const { mutation, completedItemIds } = openBody(DismissDealStageSuggestionSchema, raw);
    return dismissStageSuggestion(this.dealWriteHost("progress"), dealIdRaw, this.mutationOf(mutation), completedItemIds);
  } async listProgressAsks(ctx: WorkspaceContext, filter: { dealId?: string; status?: ProgressAskStatus } = {}): Promise<string> { this.authorize(ctx); return JSON.stringify(toJson(ListProgressAsksResponseSchema, create(ListProgressAsksResponseSchema, { questions: execListProgressAsks(this.sql(), filter) }))); } async getProgressAsk(ctx: WorkspaceContext, questionId: string): Promise<string | null> { this.authorize(ctx); const found = execGetProgressAsk(this.sql(), questionId); return found === null ? null : JSON.stringify(toJson(ProgressAskSchema, found)); } async progressAskEvalContext(ctx: WorkspaceContext, draftId: string) { this.authorize(ctx); return loadProgressAskEvalContext(this.sql(), draftId); } async saveProgressAsk(ctx: WorkspaceContext, input: SaveProgressAskInput): Promise<string> { this.authorize(ctx); const saved = this.ctx.storage.transactionSync(() => execSaveProgressAsk(this.sql(), input)); return JSON.stringify(saved.saved ? { saved: true, question: toJson(ProgressAskSchema, saved.question) } : saved); } async answerProgressAsk(ctx: WorkspaceContext, questionId: string, raw: CheckedBody<typeof AnswerProgressAskRequestSchema>, interpreted?: { intent: ProgressAskIntent; note: string; todoDueDate: string; nowIso: string }): Promise<string> { this.authorize(ctx); const request = openBody(AnswerProgressAskRequestSchema, raw); return execAnswerProgressAsk(this.dealWriteHost("progress_ask"), questionId, this.mutationOf(request.mutation), { intent: interpreted?.intent ?? request.chosenIntent, answerText: request.answerText, ...(interpreted === undefined ? {} : { note: interpreted.note, todoDueDate: interpreted.todoDueDate }), nowIso: interpreted?.nowIso ?? new Date().toISOString() }); } async undoProgressAsk(ctx: WorkspaceContext, questionId: string, raw: CheckedBody<typeof UndoProgressAskRequestSchema>): Promise<string> { this.authorize(ctx); return execUndoProgressAsk(this.dealWriteHost("progress_ask"), questionId, this.mutationOf(openBody(UndoProgressAskRequestSchema, raw).mutation)); } async progressAskReceipt(ctx: WorkspaceContext, op: "progress_ask_answer" | "draft_assign", entityId: string, id: string): Promise<string | null> { this.authorize(ctx); return lookupProgressAskReceipt(this.sql(), op, entityId, id); } async hasProgressAskForDraft(ctx: WorkspaceContext, draftId: string, dealId: string): Promise<boolean> { this.authorize(ctx); return hasProgressAskForDraftDeal(this.sql(), draftId, dealId); }
  // ---------------------------------------------------------------- 往來紀錄（票 #396）

  async createDealNote(ctx: WorkspaceContext, dealIdRaw: string, raw: CheckedBody<typeof CreateDealNoteSchema>): Promise<string> {
    this.authorize(ctx);
    const request = openBody(CreateDealNoteSchema, raw);
    const mutation = this.mutationOf(request.mutation);
    const dealId = DealId.parse(dealIdRaw);
    if (!dealId) throw ApiError.badRequest("deal_id 格式不正確");
    if (mutation.entityId !== dealId) throw ApiError.badRequest("mutation.entity_id 必須等於 deal_id");
    const text = noteText(request.text);
    const occurredOn = noteDate(request.occurredOn, Date.now(), request.imported);
    const replayed = this.replayReceipt("deal_note_create", mutation);
    if (replayed !== null) return this.noteResult(replayed);
    if (this.loadDeal(dealId) === null) throw ApiError.notFound("找不到這個商機");
    return this.ctx.storage.transactionSync(() => {
      const noteId = insertNote(this.sql(), dealId, text, occurredOn, new Date().toISOString(), request.imported);
      return this.saveNoteReceipt("deal_note_create", mutation, this.appliedReceipt(mutation, 1), dealId, noteId);
    });
  }

  async editDealNote(ctx: WorkspaceContext, noteIdRaw: string, raw: CheckedBody<typeof EditDealNoteSchema>): Promise<string> {
    this.authorize(ctx);
    const noteId = NoteId.parse(noteIdRaw);
    if (!noteId) throw ApiError.badRequest("note_id 格式不正確");
    const request = openBody(EditDealNoteSchema, raw);
    const mutation = this.mutationOf(request.mutation);
    if (mutation.entityId !== noteId) throw ApiError.badRequest("mutation.entity_id 必須等於 note_id");
    const text = noteText(request.text);
    const occurredOn = noteDate(request.occurredOn, Date.now(), isImportedNote(noteId));
    const replayed = this.replayReceipt("deal_note_edit", mutation);
    if (replayed !== null) return this.noteResult(replayed);
    const note = loadNote(this.sql(), noteId);
    if (note === null) throw ApiError.notFound("找不到這筆紀錄");
    return this.ctx.storage.transactionSync(() => {
      if (mutation.baseRevision !== BigInt(note.revision)) {
        return this.saveNoteReceipt("deal_note_edit", mutation, this.staleReceipt(mutation, "note", note.revision), note.dealId);
      }
      updateNote(this.sql(), note, text, occurredOn, new Date().toISOString());
      const revision = loadNote(this.sql(), noteId)?.revision ?? note.revision;
      return this.saveNoteReceipt("deal_note_edit", mutation, this.appliedReceipt(mutation, revision), note.dealId);
    });
  }

  async deleteDealNote(ctx: WorkspaceContext, noteIdRaw: string, raw: CheckedBody<typeof DeleteDealNoteSchema>): Promise<string> {
    this.authorize(ctx);
    const noteId = NoteId.parse(noteIdRaw);
    if (!noteId) throw ApiError.badRequest("note_id 格式不正確");
    const mutation = this.mutationOf(openBody(DeleteDealNoteSchema, raw).mutation);
    if (mutation.entityId !== noteId) throw ApiError.badRequest("mutation.entity_id 必須等於 note_id");
    const replayed = this.replayReceipt("deal_note_delete", mutation);
    if (replayed !== null) return this.noteResult(replayed);
    const note = loadNote(this.sql(), noteId);
    if (note === null) throw ApiError.notFound("找不到這筆紀錄");
    return this.ctx.storage.transactionSync(() => {
      if (mutation.baseRevision !== BigInt(note.revision)) {
        return this.saveNoteReceipt("deal_note_delete", mutation, this.staleReceipt(mutation, "note", note.revision), note.dealId);
      }
      deleteNote(this.sql(), note);
      return this.saveNoteReceipt("deal_note_delete", mutation, this.appliedReceipt(mutation, note.revision), note.dealId);
    });
  }

  /** 票 #443：匯入整批復原用；只收還沒人動過的匯入紀錄，重送回同一份結果。 */
  async undoCreateDealNote(ctx: WorkspaceContext, noteIdRaw: string): Promise<string> {
    this.authorize(ctx);
    const noteId = NoteId.parse(noteIdRaw);
    if (!noteId) throw ApiError.badRequest("note_id 格式不正確");
    return this.ctx.storage.transactionSync(() => {
      const stored = undoOnce(this.sql(), `undo-create/${noteId}`, "deal_note_undo_create", () => {
        const note = checkNoteUndo(loadNote(this.sql(), noteId));
        deleteNote(this.sql(), note);
        return JSON.stringify({ noteId, dealId: note.dealId });
      });
      const { dealId } = JSON.parse(stored) as { dealId: string };
      const deal = this.loadDeal(DealId.trust(dealId));
      return JSON.stringify(
        toJson(
          UndoCreateDealNoteResultSchema,
          create(UndoCreateDealNoteResultSchema, {
            noteId,
            ...(deal === null ? {} : { deal: this.dealMessage(deal) }),
            notes: noteMessages(this.sql(), dealId),
          }),
        ),
      );
    });
  }

  private saveNoteReceipt(operation: ReceiptOperation, mutation: MutationRef, receiptJson: string, dealId: string, createdNoteId = ""): string {
    const stored = `{"receipt":${receiptJson},"dealId":${JSON.stringify(dealId)},"createdNoteId":${JSON.stringify(createdNoteId)}}`;
    return this.noteResult(this.saveReceipt(operation, mutation, stored));
  }

  /** 回執加上商機與它現在的全部紀錄；重送拿到的也是現在的內容。 */
  private noteResult(stored: string): string {
    const { receipt, dealId, createdNoteId = "" } = JSON.parse(stored) as { receipt: JsonValue; dealId: string; createdNoteId?: string };
    const deal = this.loadDeal(DealId.trust(dealId));
    const latest = create(DealNoteMutationResultSchema, {
      ...(deal === null ? {} : { deal: this.dealMessage(deal) }),
      createdNoteId,
      notes: noteMessages(this.sql(), dealId),
    });
    return JSON.stringify({ ...(toJson(DealNoteMutationResultSchema, latest) as Record<string, JsonValue>), receipt });
  }

  /**
   * 歸案：確認、改選、開新案都是同一個動作。草稿、這一場的待辦與事實要在一起
   * （transactionSync），失敗就全部不動，不會一半在 A 一半在 B。
   * 兩台手機同時改選時，版本較晚的那台拿到 CONFLICT，不會覆蓋先成功的那一案。
   */
  async assignDraft(ctx: WorkspaceContext, draftIdRaw: string, raw: CheckedBody<typeof AssignDraftSchema>): Promise<string> {
    this.authorize(ctx);
    const request = openBody(AssignDraftSchema, raw);
    const mutation = this.mutationOf(request.mutation);
    const draftId = DraftId.parse(draftIdRaw);
    if (!draftId) throw ApiError.badRequest("draft_id 格式不正確");
    if (mutation.entityId !== draftId) throw ApiError.badRequest("mutation.entity_id 必須等於 draft_id");
    const replayed = this.replayReceipt("draft_assign", mutation);
    if (replayed !== null) return replayed;
    const draftRow = this.sql().exec("SELECT brand_id, deal_id, revision, assignment_status, auto_actions_enabled, auto_assignment_state FROM draft WHERE draft_id = ?", draftId).toArray()[0];
    if (draftRow === undefined) throw ApiError.notFound("找不到這份草稿");
    const brandId = BrandId.trust(text(draftRow, "brand_id"));
    const revision = num(draftRow, "revision");
    const currentDeal = maybeText(draftRow, "deal_id");
    if (mutation.baseRevision !== BigInt(revision)) {
      const deal = currentDeal === null ? null : this.loadDeal(DealId.trust(currentDeal));
      return this.saveReceipt("draft_assign", mutation, this.dealMutationResult(this.staleReceipt(mutation, "deal_id", revision), deal));
    }

    const assignment: AssignmentRequest =
      request.target === DraftAssignmentTarget.EXISTING_DEAL
        ? { target: "existing", dealId: request.dealId }
        : request.target === DraftAssignmentTarget.NEW_DEAL
          ? { target: "new", brandId: request.brandId, shortName: request.shortName }
          : (() => {
              throw ApiError.badRequest("未知的歸入商機方式");
            })();
    let targetDeal: DealRow | null = null;
    if (assignment.target === "existing") {
      const dealId = DealId.parse(assignment.dealId);
      targetDeal = dealId === null ? null : this.loadDeal(dealId);
    }
    const resolved = resolveAssignment(brandId, targetDeal === null ? null : { dealId: targetDeal.dealId, brandId: targetDeal.brandId }, assignment);
    if (!resolved.ok) throw this.assignmentError(resolved.problem);
    // 不變量：草稿的品牌一定有列（草稿建立與 v9 升級都建列）。真的有洞就別在假品牌下建案。
    if (this.loadBrand(brandId) === null) throw ApiError.badRequest("這個品牌還沒建立，先確認品牌再歸入商機");

    return this.ctx.storage.transactionSync(() => {
      let deal: DealRow;
      if (resolved.dealId === null) {
        deal = this.insertDeal(brandId, resolved.shortName);
      } else if (targetDeal !== null) {
        deal = targetDeal;
      } else {
        // resolveAssignment 只有在 targetDeal 存在時才會回 dealId；走到這裡代表決策與資料不一致。
        throw new Error("歸入商機的決定與目標商機不一致");
      }
      const nextRevision = revision + 1;
      this.sql().exec(
        "UPDATE draft SET deal_id = ?, assignment_status = ?, revision = ? WHERE draft_id = ?",
        deal.dealId,
        DraftAssignmentStatus.CONFIRMED,
        nextRevision,
        draftId,
      );
      // 這一場的待辦與事實跟著草稿走：只搬草稿會在原案留下殘影（改選要一次搬完）。
      dealClose.moveDraftEstimate(this.sql(), draftId, currentDeal, deal.dealId);
      moveDraftProgress(this.sql(), draftId, currentDeal, deal.dealId);
      moveDraftStage(this.sql(), draftId, currentDeal, deal.dealId); retireDraftProgressAsksForMove(this.sql(), draftId, deal.dealId);
      this.sql().exec("UPDATE todo SET deal_id = ? WHERE draft_id = ? AND deal_follows_draft = 1", deal.dealId, draftId);
      this.sql().exec("UPDATE brand_fact SET deal_id = ? WHERE draft_id = ?", deal.dealId, draftId);
      if (num(draftRow, "auto_assignment_state") === 1) this.sql().exec("UPDATE draft SET auto_assignment_state = 3 WHERE draft_id = ?", draftId);
      if (num(draftRow, "auto_actions_enabled") === 1 && num(draftRow, "assignment_status") === DraftAssignmentStatus.UNASSIGNED) autoAddTodosOnAssign(this.sql(), draftId, deal.dealId);
      return this.saveReceipt("draft_assign", mutation, this.dealMutationResult(this.appliedReceipt(mutation, nextRevision), deal));
    });
  }

  /** 票 #508：復原 Missy 直接做的歸案或自動加入的待辦；使用者改過的留下。 */
  async undoDraftAutoActions(ctx: WorkspaceContext, draftIdRaw: string, raw: CheckedBody<typeof UndoDraftAutoActionsSchema>): Promise<string> {
    this.authorize(ctx);
    const request = openBody(UndoDraftAutoActionsSchema, raw);
    const mutation = this.mutationOf(request.mutation);
    const draftId = DraftId.parse(draftIdRaw);
    if (!draftId) throw ApiError.badRequest("draft_id 格式不正確");
    if (mutation.entityId !== draftId) throw ApiError.badRequest("mutation.entity_id 必須等於 draft_id");
    const replayed = this.replayReceipt("draft_auto_undo", mutation);
    if (replayed !== null) return replayed;
    return this.ctx.storage.transactionSync(() =>
      undoDraftAutoActionsResult({
        sql: this.sql(),
        draftId,
        mutation,
        request,
        appliedReceipt: (revision) => this.receiptOf(this.appliedReceipt(mutation, revision)),
        staleReceipt: (revision) => this.receiptOf(this.staleReceipt(mutation, "revision", revision)),
        draftJson: () => this.draftJson(draftId),
        saveReceipt: (json) => this.saveReceipt("draft_auto_undo", mutation, json),
        extras: (keptCount) => autoUndoExtras(this.sql(), draftId, keptCount, (dealId) => {
          const deal = this.loadDeal(dealId);
          return deal === null ? null : this.dealMessage(deal);
        }),
      }),
    );
  }

  /** 票 #508：使用者回答分不出商機的待辦，歸到選定的商機並直接加入。 */
  async assignDraftTodoDeal(ctx: WorkspaceContext, draftIdRaw: string, raw: CheckedBody<typeof AssignDraftTodoDealSchema>): Promise<string> {
    this.authorize(ctx);
    const request = openBody(AssignDraftTodoDealSchema, raw);
    const mutation = this.mutationOf(request.mutation);
    const draftId = DraftId.parse(draftIdRaw);
    if (!draftId) throw ApiError.badRequest("draft_id 格式不正確");
    if (mutation.entityId !== draftId) throw ApiError.badRequest("mutation.entity_id 必須等於 draft_id");
    const replayed = this.replayReceipt("draft_todo_assign", mutation);
    if (replayed !== null) return replayed;
    return this.ctx.storage.transactionSync(() =>
      assignDraftTodoDealResult({
        sql: this.sql(),
        draftId,
        mutation,
        request,
        appliedReceipt: (revision) => this.receiptOf(this.appliedReceipt(mutation, revision)),
        staleReceipt: (revision) => this.receiptOf(this.staleReceipt(mutation, "revision", revision)),
        draft: () => fromJson(DraftSchema, JSON.parse(this.draftJson(draftId)) as JsonValue),
        saveReceipt: (json) => this.saveReceipt("draft_todo_assign", mutation, json),
      }),
    );
  }

  /** 歸案被拒的理由轉成 HTTP 錯誤：跨帳號找不到就 404，不透露對方存在。 */
  private assignmentError(problem: AssignmentProblem): ApiError {
    switch (problem) {
      case "unknown_deal":
        return ApiError.notFound("找不到這個商機");
      case "other_brand":
        return ApiError.badRequest("這個商機不屬於這份草稿的品牌");
      case "new_deal_brand_mismatch":
        return ApiError.badRequest("新商機必須是這份草稿的品牌");
      default:
        return ApiError.badRequest(shortNameErrorReason(problem));
    }
  }
  // ---------------------------------------------------------------- 內部：回執
  private mutationOf(raw: MutationRef | undefined): MutationRef {
    const mutation = fromJson(MutationRefSchema, raw === undefined ? {} : toJson(MutationRefSchema, raw));
    if (mutation.workspaceId !== this.#workspaceId) throw ApiError.workspaceMismatch();
    if (mutation.clientMutationId.length === 0 || !isSafeIdPart(mutation.clientMutationId)) {
      throw ApiError.badRequest("client_mutation_id 格式不正確");
    }
    if (mutation.entityId.length === 0) throw ApiError.badRequest("mutation.entity_id 不可為空");
    return mutation;
  }

  private replayReceipt(operation: ReceiptOperation, mutation: MutationRef): string | null {
    const row = this.sql()
      .exec("SELECT operation, receipt_json FROM receipt WHERE client_mutation_id = ?", mutation.clientMutationId)
      .toArray()[0];
    if (row === undefined) return null;
    const receiptJson = text(row, "receipt_json");
    // 回執綁「操作＋實體」：同一個 client_mutation_id 換一個端點或換一個實體重用時，
    // 回 200 加別人的回執等於默默跳過這次的寫入，所以一律回明確的 409。
    // v7 之前的舊回執沒有操作名（NULL）：它們只可能是純回執、也只認同一實體的重放；
    // 案子相關的操作是 v7 才有的，遇到舊回執一定是不符。
    const bound = maybeText(row, "operation");
    if (bound !== null && bound !== operation) {
      throw ApiError.conflict("這個 client_mutation_id 已用於其他操作，請換一個新的");
    }
    if (bound === null && LATER_RECEIPT_OPERATIONS.has(operation)) {
      throw ApiError.conflict("這個 client_mutation_id 已用於其他操作，請換一個新的");
    }
    if (receiptEntityId(receiptJson) !== mutation.entityId) {
      throw ApiError.conflict("這個 client_mutation_id 已用於其他實體，請換一個新的");
    }
    return receiptJson;
  }

  /**
   * 單獨建立品牌的重放鍵：request_id 存在同一個 receipt 表，只認自己的操作名。
   * 同一個編號被別的操作或舊版純回執用過就 409，跟 replayReceipt 同一條規則。
   */
  private replayBrandCreate(requestId: string): string | null {
    const row = this.sql()
      .exec("SELECT operation, receipt_json FROM receipt WHERE client_mutation_id = ?", requestId)
      .toArray()[0];
    if (row === undefined) return null;
    const bound = maybeText(row, "operation");
    if (bound !== "brand_create") {
      throw ApiError.conflict("這個 request_id 已用於其他操作，請換一個新的");
    }
    return text(row, "receipt_json");
  }

  private saveBrandCreate(requestId: string, brandJson: string): string {
    this.sql().exec(
      "INSERT OR REPLACE INTO receipt (client_mutation_id, operation, receipt_json) VALUES (?, ?, ?)",
      requestId,
      "brand_create",
      brandJson,
    );
    return brandJson;
  }

  private appliedReceipt(mutation: MutationRef, revision: number, nowMs: number = Date.now()): string {
    return JSON.stringify(
      toJson(
        ReceiptSchema,
        create(ReceiptSchema, {
          workspaceId: this.#workspaceId,
          mutation,
          status: ReceiptStatus.APPLIED,
          revision: BigInt(revision),
          appliedAt: timestampFromDate(new Date(nowMs)),
        }),
      ),
    );
  }

  /** 版本衝突回執：base 用客戶端送來的版本（不是現行版本），server 才是現行版本。 */
  private staleReceipt(mutation: MutationRef, field: string, serverRevision: number): string {
    return this.conflictReceipt(mutation, field, Number(mutation.baseRevision), serverRevision, "");
  }

  private conflictReceipt(mutation: MutationRef, field: string, baseRevision: number, serverRevision: number, suggestionId: string): string {
    return JSON.stringify(
      toJson(
        ReceiptSchema,
        create(ReceiptSchema, {
          workspaceId: this.#workspaceId,
          mutation,
          status: ReceiptStatus.CONFLICT,
          revision: BigInt(serverRevision),
          conflicts: [{ field, baseRevision: BigInt(baseRevision), serverRevision: BigInt(serverRevision), suggestionId }],
          appliedAt: timestampFromDate(new Date()),
        }),
      ),
    );
  }

  private saveReceipt(operation: ReceiptOperation, mutation: MutationRef, receiptJson: string): string {
    this.sql().exec(
      "INSERT OR REPLACE INTO receipt (client_mutation_id, operation, receipt_json) VALUES (?, ?, ?)",
      mutation.clientMutationId,
      operation,
      receiptJson,
    );
    return receiptJson;
  }

  // ---------------------------------------------------------------- 內部：處理中記號（票 #164）

  /**
   * 搶「處理中」記號：同一個鍵同時只有一個請求做得到事。
   * 已完成（有結果）就直接回那次的結果；還在處理中就回「處理中」與可重試的時間。
   *
   * 只用一次寫入定輸贏：`INSERT ... ON CONFLICT DO UPDATE ... WHERE 過期`，
   * 影響列數 1 代表這一列現在是我的（新插入或接手過期），0 代表別人正拿著或已經做完。
   * 不靠「先讀再寫」：那正是票 #164 要修掉的空窗。
   */
  private claim(input: MutationClaim): ClaimOutcome {
    const known = this.claimRow(input);
    if (known !== null && known.resultJson !== null) return { kind: "replayed", resultJson: known.resultJson };
    for (let attempt = 0; attempt < 2; attempt++) {
      const nowMs = Date.now();
      const token = new Date(nowMs).toISOString();
      const staleBefore = new Date(nowMs - CLAIM_IN_PROGRESS_MS).toISOString();
      const retentionBefore = new Date(nowMs - CLAIM_RETENTION_MS).toISOString();
      const won = this.ctx.storage.transactionSync(() => {
        const cursor = this.sql().exec(
          `INSERT INTO mutation_claim (claim_key, operation, entity_id, claimed_at, result_json)
           VALUES (?, ?, ?, ?, NULL)
           ON CONFLICT (claim_key) DO UPDATE SET
             claimed_at = excluded.claimed_at,
             operation = excluded.operation,
             entity_id = excluded.entity_id
           WHERE mutation_claim.result_json IS NULL AND mutation_claim.claimed_at < ?`,
          input.key,
          input.operation,
          input.entityId,
          token,
          staleBefore,
        );
        // 順手清掉過舊的列（含完成的結果），這張表才不會無限長大。
        this.sql().exec("DELETE FROM mutation_claim WHERE claimed_at < ?", retentionBefore);
        return cursor.rowsWritten > 0;
      });
      if (won) return { kind: "acquired", claim: { ...input, token } };
      const live = this.claimRow(input);
      // 上一筆剛好在這次寫入與讀取之間被清掉：再搶一次，不要回一個沒有列在手上的「搶到」。
      if (live === null) continue;
      if (live.resultJson !== null) return { kind: "replayed", resultJson: live.resultJson };
      // 只回「下次可以再問」的短間隔，剩下的接手期限不關手機的事；
      // 記號已經接近過期時就以剩下的時間為準（下一刻就輪到接手的人）。
      const leftMs = Date.parse(live.claimedAt) + CLAIM_IN_PROGRESS_MS - nowMs;
      return { kind: "busy", retryAfterMs: Math.max(1, Math.min(leftMs, CLAIM_POLL_MS)) };
    }
    // 兩次都撞上「剛好被清掉」：當作還在處理，手機重試就會走到上面兩條。
    return { kind: "busy", retryAfterMs: 1 };
  }

  /** 這一列的現況；同一個鍵換一個操作或實體重用時與回執一樣回明確的 409。 */
  private claimRow(input: MutationClaim): { readonly resultJson: string | null; readonly claimedAt: string } | null {
    const row = this.sql()
      .exec(
        "SELECT operation, entity_id, claimed_at, result_json FROM mutation_claim WHERE claim_key = ?",
        input.key,
      )
      .toArray()[0];
    if (row === undefined) return null;
    if (text(row, "operation") !== input.operation || text(row, "entity_id") !== input.entityId) {
      throw ApiError.conflict("這個 client_mutation_id 已用於其他操作，請換一個新的");
    }
    return { resultJson: maybeText(row, "result_json"), claimedAt: text(row, "claimed_at") };
  }

  /**
   * 寫回結果：只有還拿著同一個憑證的那個請求寫得進去（中途被接手就不覆蓋對方的結果）。
   * 回傳真的寫進去幾列：0 代表記號已經換人，呼叫端不能把這一次的寫入當成結果。
   */
  private complete(claim: ClaimHandover, resultJson: string): number {
    const cursor = this.sql().exec(
      `UPDATE mutation_claim SET result_json = ?, claimed_at = ?
       WHERE claim_key = ? AND operation = ? AND entity_id = ? AND claimed_at = ? AND result_json IS NULL`,
      resultJson,
      new Date().toISOString(),
      claim.key,
      claim.operation,
      claim.entityId,
      claim.token,
    );
    return cursor.rowsWritten;
  }

  /** 這次沒有結果：記號放掉（已完成的不動），同一個 id 重送可以重做。 */
  private release(claim: ClaimHandover): void {
    this.sql().exec(
      "DELETE FROM mutation_claim WHERE claim_key = ? AND claimed_at = ? AND result_json IS NULL",
      claim.key,
      claim.token,
    );
  }

  // ---------------------------------------------------------------- 內部：實體

  private recording(raw: string): string {
    const recordingId = RecordingId.parse(raw);
    if (!recordingId) throw ApiError.badRequest("recording_id 格式不正確");
    return recordingId;
  }

  private brandRefs(): BrandRef[] {
    return this.visibleBrandRows()
      .map((row) => ({ brandId: text(row, "brand_id"), displayName: text(row, "display_name") }));
  }

  /**
   * 品牌清單與模型清單看到的是同一份「真的品牌」：有名稱的、底下已經有案子的、
   * 或已有業務確認過的草稿的。
   * 草稿一建立就有的備用品牌（未命名、只有未歸或系統猜的草稿）只是資料上的落腳處，
   * 不是業務能挑的品牌；它的列一定存在（`loadBrand` 找得到、復原與歸案不會 404），
   * 只是不出現在清單裡。升級上來的舊品牌至少有一份已確認的草稿，所以看得到、可以改名。
   * 這樣每一筆案子的品牌都一定看得到（有案子就代表有列），品牌頁也不會被「未命名品牌」灌滿。
   */
  private visibleBrandRows(): unknown[] {
    return this.sql()
      .exec(
        `SELECT * FROM brand b
         WHERE b.listed = 1
            OR b.display_name <> ?
            OR EXISTS (SELECT 1 FROM deal d WHERE d.brand_id = b.brand_id)
            OR EXISTS (
              SELECT 1 FROM draft dr
              WHERE dr.brand_id = b.brand_id AND dr.brand_assignment_status = ?
            )
         ORDER BY b.rowid`,
        UNNAMED_BRAND_DISPLAY_NAME,
        DraftAssignmentStatus.CONFIRMED,
      )
      .toArray();
  }

  private loadBrand(brandId: BrandId | null): BrandRow | null {
    if (brandId === null) return null;
    const row = this.sql().exec("SELECT * FROM brand WHERE brand_id = ?", brandId).toArray()[0];
    return row === undefined ? null : this.brandRow(row);
  }

  private brandRow(row: unknown): BrandRow {
    return {
      brandId: BrandId.trust(text(row, "brand_id")),
      displayName: text(row, "display_name"),
      note: text(row, "note"),
      revision: num(row, "revision"),
      createdAt: text(row, "created_at"),
      updatedAt: text(row, "updated_at"),
    };
  }

  private contactRows(): ContactRow[] {
    return this.sql()
      .exec("SELECT * FROM contact WHERE state = ? ORDER BY rowid", ContactState.ACTIVE)
      .toArray()
      .map((row) => this.contactRow(row));
  }

  private contactRow(row: unknown): ContactRow {
    const contactId = ContactId.trust(text(row, "contact_id"));
    return {
      contactId,
      name: text(row, "name"),
      email: text(row, "email"),
      title: text(row, "title"),
      revision: num(row, "revision"),
      state: contactStateFromDb(num(row, "state")),
      createdAt: text(row, "created_at"),
      updatedAt: text(row, "updated_at"),
      deletedAt: maybeText(row, "deleted_at"),
      brandIds: this.sql()
        .exec("SELECT brand_id FROM contact_brand WHERE contact_id = ? ORDER BY brand_id", contactId)
        .toArray()
        .map((entry) => text(entry, "brand_id")),
    };
  }

  /** 這個品牌仍在的聯絡人（contactId → 姓名與 Email）。 */
  private contactsOfBrand(brandId: BrandId): Map<string, { readonly name: string; readonly email: string }> {
    const rows = this.sql()
      .exec(
        `SELECT c.contact_id, c.name, c.email FROM contact c JOIN contact_brand cb ON cb.contact_id = c.contact_id
          WHERE cb.brand_id = ? AND c.state = ?`,
        brandId,
        ContactState.ACTIVE,
      )
      .toArray();
    return new Map(rows.map((row) => [text(row, "contact_id"), { name: text(row, "name"), email: text(row, "email") }]));
  }

  private loadContactRow(contactId: ContactId): ContactRow | null {
    const row = this.sql().exec("SELECT * FROM contact WHERE contact_id = ?", contactId).toArray()[0];
    return row === undefined ? null : this.contactRow(row);
  }

  private contactRowByActiveEmail(emailNorm: string): ContactRow | null {
    const row = this.sql()
      .exec("SELECT * FROM contact WHERE state = ? AND email_norm = ?", ContactState.ACTIVE, emailNorm)
      .toArray()[0];
    return row === undefined ? null : this.contactRow(row);
  }

  private contactMessage(row: ContactRow): Contact {
    return create(ContactSchema, {
      workspaceId: this.#workspaceId,
      contactId: row.contactId,
      brandIds: row.brandIds,
      name: row.name,
      email: row.email,
      title: row.title,
      revision: BigInt(row.revision),
      state: row.state,
      createdAt: timestampFromDate(new Date(row.createdAt)),
      updatedAt: timestampFromDate(new Date(row.updatedAt)),
      ...(row.deletedAt === null ? {} : { deletedAt: timestampFromDate(new Date(row.deletedAt)) }),
    });
  }

  private contactMutationResult(receipt: Receipt, contact: ContactRow | null, existing: ContactRow | null): string {
    return JSON.stringify(
      toJson(
        ContactMutationResultSchema,
        create(ContactMutationResultSchema, {
          receipt,
          ...(contact === null ? {} : { contact: this.contactMessage(contact) }),
          ...(existing === null ? {} : { existingContact: this.contactMessage(existing) }),
        }),
      ),
    );
  }

  private brandMessage(brand: BrandRow): Brand {
    return create(BrandSchema, {
      workspaceId: this.#workspaceId,
      brandId: brand.brandId,
      displayName: brand.displayName,
      note: brand.note,
      revision: BigInt(brand.revision),
      createdAt: timestampFromDate(new Date(brand.createdAt)),
      updatedAt: timestampFromDate(new Date(brand.updatedAt)),
    });
  }

  /** 伺服器發品牌 id；名字由呼叫端先驗過（純函式 normalizeBrandDisplayName）。listed＝明確建立或改名，清單一定列。 */
  private insertBrand(displayName: string, listed: boolean, note = ""): BrandRow {
    const now = new Date().toISOString();
    const brand: BrandRow = { brandId: BrandId.trust(mintId("brand")), displayName, note, revision: 1, createdAt: now, updatedAt: now };
    this.sql().exec(
      `INSERT INTO brand (brand_id, display_name, note, revision, created_at, updated_at, listed) VALUES (?, ?, ?, ?, ?, ?, ?)`,
      brand.brandId,
      brand.displayName,
      brand.note,
      brand.revision,
      brand.createdAt,
      brand.updatedAt,
      listed ? 1 : 0,
    );
    return brand;
  }

  /**
   * 手機帶著它已經知道的品牌時，確保品牌表有這一列（舊資料升級前就存在的手機也照樣用）。
   * 沒有名字可填就叫「未命名品牌」，不猜一個名字；名稱以第一次寫入為準（改名走 renameBrand）。
   */
  private ensureBrand(brandId: BrandId): BrandRow {
    const now = new Date().toISOString();
    this.sql().exec(
      `INSERT OR IGNORE INTO brand (brand_id, display_name, revision, created_at, updated_at) VALUES (?, ?, 1, ?, ?)`,
      brandId,
      UNNAMED_BRAND_DISPLAY_NAME,
      now,
      now,
    );
    const brand = this.loadBrand(brandId);
    if (brand === null) throw new Error("品牌寫入後讀不回來");
    return brand;
  }

  private brandDisplayNameOf(brandId: BrandId): string {
    return this.loadBrand(brandId)?.displayName ?? "";
  }

  private loadDeal(dealId: DealId): DealRow | null {
    const row = this.sql().exec("SELECT * FROM deal WHERE deal_id = ?", dealId).toArray()[0];
    return row === undefined ? null : this.dealRow(row);
  }

  private dealRow(row: unknown): DealRow {
    return {
      dealId: DealId.trust(text(row, "deal_id")),
      brandId: BrandId.trust(text(row, "brand_id")),
      shortName: text(row, "short_name"),
      stage: num(row, "stage"),
      stageHuman: num(row, "stage_human") === 1,
      stageRevision: num(row, "stage_revision"),
      notesRevision: num(row, "notes_revision"),
      revision: num(row, "revision"),
      createdAt: text(row, "created_at"),
      updatedAt: text(row, "updated_at"),
    };
  }

  private dealMessage(deal: DealRow): Deal {
    return create(DealSchema, {
      workspaceId: this.#workspaceId,
      dealId: deal.dealId,
      brandId: deal.brandId,
      shortName: deal.shortName,
      revision: BigInt(deal.revision),
      createdAt: timestampFromDate(new Date(deal.createdAt)),
      updatedAt: timestampFromDate(new Date(deal.updatedAt)),
      // 讀品牌表：改名後下一次讀就是新名字，不必同步寫回每一案。
      brandDisplayName: this.brandDisplayNameOf(deal.brandId),
      stage: deal.stage,
      stageHistory: dealStageHistoryMessages(this.sql(), deal.dealId),
      // 票 #433：來信也是往來。
      lastNoteOn: [lastNoteOn(this.sql(), deal.dealId), lastMailOn(this.sql(), deal.dealId)].sort().at(-1) ?? "",
      notesRevision: BigInt(deal.notesRevision),
    });
  }

  private insertDeal(brandId: BrandId, shortName: string, stage: DealStage = DealStage.PROSPECT, imported = false): DealRow {
    const now = new Date().toISOString();
    const stageHuman = stage !== DealStage.PROSPECT && stage !== DealStage.UNSPECIFIED;
    const deal: DealRow = {
      dealId: mintDealId(),
      brandId,
      shortName,
      stage,
      stageHuman,
      stageRevision: 0, notesRevision: 0,
      revision: 1,
      createdAt: now,
      updatedAt: now,
    };
    this.sql().exec(
      `INSERT INTO deal (deal_id, brand_id, short_name, stage, stage_human, stage_revision, revision, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)`,
      deal.dealId, deal.brandId, deal.shortName, deal.stage, stageHuman ? 1 : 0, 0, deal.revision, deal.createdAt, deal.updatedAt,
    );
    this.sql().exec("INSERT OR IGNORE INTO deal_stage_base (deal_id, stage) VALUES (?, ?)", deal.dealId, deal.stage);
    if (imported) this.sql().exec("INSERT INTO imported_deal (deal_id, imported_at) VALUES (?, ?)", deal.dealId, now);
    return deal;
  }

  /**
   * 會改案子的回應：回執加上這次用到或新開的那一案。
   * 重放時整包（不是只有 Receipt）就不能變：要把同一張回執一字不差回給手機。
   */
  private receiptOf(receiptJson: string): Receipt {
    return fromJson(ReceiptSchema, JSON.parse(receiptJson) as JsonValue);
  }

  private dealMutationResult(receiptJson: string, deal: DealRow | null): string {
    return JSON.stringify(
      toJson(
        DealMutationResultSchema,
        create(DealMutationResultSchema, {
          receipt: this.receiptOf(receiptJson),
          ...(deal === null ? {} : { deal: this.dealMessage(deal) }),
        }),
      ),
    );
  }

  /** 品牌改名與改選的回執：Receipt 對版本，brand 是這次確認或新建的品牌。 */
  private brandMutationResult(receiptJson: string, brand: BrandRow): string {
    return JSON.stringify(
      toJson(
        BrandMutationResultSchema,
        create(BrandMutationResultSchema, {
          receipt: this.receiptOf(receiptJson),
          brand: this.brandMessage(brand),
        }),
      ),
    );
  }

  /** 改選品牌的回執多帶舊值：手機不必自己記著就能送反向動作。 */
  private brandAssignmentResult(
    receiptJson: string,
    brand: BrandRow | null,
    previousBrandId: BrandId,
    previousDealId: string | null,
  ): string {
    return JSON.stringify(
      toJson(
        BrandAssignmentResultSchema,
        create(BrandAssignmentResultSchema, {
          receipt: fromJson(ReceiptSchema, JSON.parse(receiptJson) as JsonValue),
          ...(brand === null ? {} : { brand: this.brandMessage(brand) }),
          previousBrandId,
          ...(previousDealId === null ? {} : { previousDealId }),
        }),
      ),
    );
  }

  private brandFactMessage(row: unknown): BrandFact {
    const dealId = maybeText(row, "deal_id");
    const source = factSourceFrom(maybeText(row, "source_json"));
    const confirmedAt = maybeText(row, "confirmed_at");
    const laterUntil = maybeText(row, "later_until");
    return create(BrandFactSchema, {
      workspaceId: this.#workspaceId,
      brandFactId: text(row, "brand_fact_id"),
      brandId: text(row, "brand_id"),
      text: text(row, "text"),
      pendingId: maybeText(row, "pending_id") ?? "",
      createdAt: timestampFromDate(new Date(text(row, "created_at"))),
      ...(dealId === null ? {} : { dealId }),
      state: factStateOf(row),
      ...(source === null ? {} : { source }),
      ...(confirmedAt === null ? {} : { confirmedAt: timestampFromDate(new Date(confirmedAt)) }),
      ...(laterUntil === null ? {} : { laterUntil: timestampFromDate(new Date(laterUntil)) }),
      revision: BigInt(factRevisionOf(row)),
    });
  }

  /** 動作的回執多帶更新後的那一筆事實：手機不必再拉一次就有確認時間與新版本。 */
  private factMutationResult(receiptJson: string, row: unknown): string {
    return JSON.stringify(
      toJson(
        BrandFactMutationResultSchema,
        create(BrandFactMutationResultSchema, {
          receipt: fromJson(ReceiptSchema, JSON.parse(receiptJson) as JsonValue),
          fact: this.brandFactMessage(row),
        }),
      ),
    );
  }

  private insertTodo(input: InsertTodoInput): void {
    insertTodoRow(this.sql(), input);
  }

  /** 這一案最新的草稿；更新狀況新增待辦掛在它下面，草稿頁與首頁讀同一份。 */
  private latestDraftIdForDeal(dealId: DealId): string | null {
    const row = this.sql()
      .exec("SELECT draft_id FROM draft WHERE deal_id = ? ORDER BY rowid DESC LIMIT 1", dealId)
      .toArray()[0];
    return row === undefined ? null : text(row, "draft_id");
  }

  private todoMessage(row: unknown, draftId: string): TodoCard {
    return todoCardMessage(this.#workspaceId, this.sql(), row, draftId);
  }

  private digestAt(recordingId: string, startMs: number): string {
    const row = this.sql()
      .exec(
        "SELECT local_digest FROM segment WHERE recording_id = ? AND start_ms <= ? AND end_ms > ? ORDER BY idx LIMIT 1",
        recordingId,
        startMs,
        startMs,
      )
      .toArray()[0];
    return row === undefined ? "" : text(row, "local_digest");
  }

  private loadLetter(letterId: LetterId): LetterRow | null {
    const row = this.sql().exec("SELECT * FROM letter WHERE letter_id = ?", letterId).toArray()[0];
    if (row === undefined) return null;
    return {
      letterId,
      draftId: DraftId.trust(text(row, "draft_id")),
      channel: num(row, "channel") as LetterChannel,
      subject: text(row, "subject"),
      revision: num(row, "revision"),
      to: recipientsFrom(text(row, "to_json")),
      cc: recipientsFrom(text(row, "cc_json")),
      bcc: recipientsFrom(text(row, "bcc_json")),
      paragraphs: paragraphsFrom(text(row, "paragraphs_json")),
      attachments: attachmentsFrom(text(row, "attachments_json")),
      ownership: ownershipFrom(text(row, "ownership_json")),
    };
  }

  private saveLetter(letter: LetterRow): void {
    this.sql().exec(
      `UPDATE letter SET subject = ?, revision = ?, to_json = ?, cc_json = ?, bcc_json = ?,
                         paragraphs_json = ?, attachments_json = ?, ownership_json = ?
       WHERE letter_id = ?`,
      letter.subject,
      letter.revision,
      recipientsJson(letter.to),
      recipientsJson(letter.cc),
      recipientsJson(letter.bcc),
      paragraphsJson(letter.paragraphs),
      attachmentsJson(letter.attachments),
      ownershipJson(letter.ownership),
      letter.letterId,
    );
  }

  private loadSuggestion(suggestionId: SuggestionId): SuggestionRow | null {
    const row = this.sql().exec("SELECT * FROM suggestion WHERE suggestion_id = ?", suggestionId).toArray()[0];
    if (row === undefined) return null;
    return {
      suggestionId,
      letterId: LetterId.trust(text(row, "letter_id")),
      field: num(row, "field") as LetterField,
      paragraphIndex: num(row, "paragraph_index"),
      originalText: text(row, "original_text"),
      proposedText: text(row, "proposed_text"),
      proposedAttachments: attachmentsFrom(text(row, "proposed_attachments_json")),
      proposedRecipients: recipientsFrom(text(row, "proposed_recipients_json")),
      state: num(row, "state") as SuggestionState,
      origin: num(row, "origin") as SuggestionOrigin,
      ask: num(row, "ask") as RewriteAsk,
      baseRevision: num(row, "base_revision"),
    };
  }

  private suggestionJson(suggestionId: SuggestionId): JsonValue {
    const suggestion = this.loadSuggestion(suggestionId);
    if (suggestion === null) throw ApiError.notFound("找不到這筆建議");
    return toJson(
      SuggestionSchema,
      create(SuggestionSchema, {
        workspaceId: this.#workspaceId,
        suggestionId: suggestion.suggestionId,
        letterId: suggestion.letterId,
        baseRevision: BigInt(suggestion.baseRevision),
        field: suggestion.field,
        paragraphIndex: suggestion.paragraphIndex,
        originalText: suggestion.originalText,
        proposedText: suggestion.proposedText,
        proposedAttachments: suggestion.proposedAttachments,
        proposedRecipients: suggestion.proposedRecipients,
        state: suggestion.state,
        origin: suggestion.origin,
        ask: suggestion.ask,
      }),
    );
  }

  private readLetterFieldSync(letter: LetterRow, field: LetterField, paragraphIndex: number): string {
    if (field === LetterField.SUBJECT) return letter.subject;
    if (field === LetterField.BODY) {
      return paragraphIndex > 0
        ? (letter.paragraphs[paragraphIndex]?.text ?? "")
        : letterBodyText(letter.paragraphs);
    }
    if (field === LetterField.ATTACHMENTS) return letter.attachments.map((item) => item.fileName).join("\n");
    return "";
  }

  /** 信稿欄位級改寫的唯一路徑：人工編輯、採用 AI 建議、更新狀況調整信稿都走這一份。 */
  private applyLetterFieldChanges(letter: LetterRow, changes: readonly LetterFieldChange[]): LetterRow {
    const revision = letter.revision + 1;
    let next: LetterRow = { ...letter, revision };
    for (const change of changes) {
      next = { ...next, ownership: upsertOwnership(next.ownership, change.field, revision) };
      switch (change.field) {
        case LetterField.SUBJECT:
          next.subject = change.text ?? "";
          break;
        case LetterField.BODY:
          next.paragraphs = applyBodyEdit(next.paragraphs, change.text ?? "", change.paragraphIndex ?? 0);
          break;
        case LetterField.TO:
          next.to = [...(change.recipients ?? [])];
          break;
        case LetterField.CC:
          next.cc = [...(change.recipients ?? [])];
          break;
        case LetterField.BCC:
          next.bcc = [...(change.recipients ?? [])];
          break;
        default:
          throw ApiError.badRequest("未知的信稿欄位");
      }
    }
    return next;
  }

  private applySuggestionToLetter(letter: LetterRow, suggestion: SuggestionRow): LetterRow {
    if (suggestion.field !== LetterField.ATTACHMENTS) {
      return this.applyLetterFieldChanges(letter, [
        {
          field: suggestion.field,
          text: suggestion.proposedText,
          paragraphIndex: suggestion.paragraphIndex,
          recipients: suggestion.proposedRecipients,
        },
      ]);
    }
    const revision = letter.revision + 1;
    const attachments = [...letter.attachments];
    for (const proposed of suggestion.proposedAttachments) {
      const index = attachments.findIndex((item) => item.attachmentId === proposed.attachmentId);
      const existing = index < 0 ? undefined : attachments[index];
      // 被人移除的附件留 tombstone：即使建議裡有，也不會因為「採用」而復活。
      if (existing?.state === AttachmentState.REMOVED_BY_HUMAN) continue;
      if (existing) attachments[index] = proposed;
      else attachments.push(proposed);
    }
    return {
      ...letter,
      revision,
      attachments,
      ownership: upsertOwnership(letter.ownership, suggestion.field, revision),
    };
  }

  private letterMessage(letter: LetterRow): Letter {
    return create(LetterSchema, {
      workspaceId: this.#workspaceId,
      letterId: letter.letterId,
      draftId: letter.draftId,
      channel: letter.channel,
      revision: BigInt(letter.revision),
      to: letter.to,
      cc: letter.cc,
      bcc: letter.bcc,
      subject: letter.subject,
      paragraphs: letter.paragraphs,
      attachments: letter.attachments,
      ownership: letter.ownership,
    });
  }

  private draftJson(draftId: DraftId): string {
    const row = this.sql().exec("SELECT * FROM draft WHERE draft_id = ?", draftId).toArray()[0];
    if (row === undefined) throw ApiError.notFound("找不到這份草稿");
    const summaryRow = this.sql().exec("SELECT conclusion FROM summary WHERE draft_id = ?", draftId).one();
    const points = this.sql()
      .exec("SELECT * FROM summary_point WHERE draft_id = ? ORDER BY idx", draftId)
      .toArray();
    const pendingRows = this.sql().exec("SELECT * FROM pending WHERE draft_id = ? ORDER BY rowid", draftId).toArray();
    const todoRows = this.sql().exec("SELECT * FROM todo WHERE draft_id = ? ORDER BY rowid", draftId).toArray();
    const letterRows = this.sql().exec("SELECT letter_id FROM letter WHERE draft_id = ? ORDER BY rowid", draftId).toArray();
    const evidenceRows = this.sql().exec("SELECT * FROM evidence WHERE draft_id = ? ORDER BY rowid", draftId).toArray();
    const factRows = this.sql().exec("SELECT * FROM brand_fact WHERE draft_id = ? ORDER BY rowid", draftId).toArray();

    const summary = create(SummarySchema, {
      workspaceId: this.#workspaceId,
      conclusion: text(summaryRow, "conclusion"),
      points: points.map((point) => {
        const ref = sourceRefFrom(maybeText(point, "source_ref_json"));
        return create(SummaryPointSchema, {
          text: text(point, "text"),
          pendingId: maybeText(point, "pending_id") ?? "",
          ...(ref ? { sourceRef: ref } : {}),
        });
      }),
    });
    const pending: PendingQuestion[] = pendingRows.map((item) => pendingMessage(item, this.#workspaceId, draftId));
    const todos: TodoCard[] = todoRows.map((item) => this.todoMessage(item, draftId));
    const letters = letterRows.map((item) => {
      const letter = this.loadLetter(LetterId.trust(text(item, "letter_id")));
      if (letter === null) throw new Error("草稿引用了不存在的信稿");
      return this.letterMessage(letter);
    });
    const evidence: FacetEvidence[] = evidenceRows.map((item) => facetEvidenceMessage(item, this.#workspaceId, draftId));
    const readAt = maybeText(row, "read_at");
    const transcriptJson = maybeText(row, "transcript_meta_json");
    const transcript: TranscriptMeta | undefined =
      transcriptJson === null ? undefined : fromJson(TranscriptMetaSchema, JSON.parse(transcriptJson) as JsonValue);
    const frameworkJson = text(row, "framework_json");
    const dealId = maybeText(row, "deal_id");
    const deal = dealId === null ? null : this.loadDeal(DealId.trust(dealId));
    const suggestedName = maybeText(row, "suggested_short_name");
    const brandId = BrandId.trust(text(row, "brand_id"));
    const brand = this.loadBrand(brandId);
    const suggestedBrandName = maybeText(row, "suggested_brand_name");
    const terminologySuggestions = parseStoredTerminologySuggestions(maybeText(row, "terminology_suggestions_json"));
    const counterpartRow = this.sql()
      .exec("SELECT payload_json FROM draft_suggested_counterpart WHERE draft_id = ?", draftId)
      .toArray()[0];
    const suggestedCounterpart: SuggestedCounterpart | undefined =
      counterpartRow === undefined
        ? undefined
        : fromJson(SuggestedCounterpartSchema, JSON.parse(text(counterpartRow, "payload_json")) as JsonValue);

    return JSON.stringify(
      toJson(
        DraftSchema,
        create(DraftSchema, {
          workspaceId: this.#workspaceId,
          draftId,
          recordingId: text(row, "recording_id"),
          revision: BigInt(num(row, "revision")),
          state: num(row, "state") as DraftState,
          ...(readAt === null ? {} : { readAt: timestampFromDate(new Date(readAt)) }),
          occurredAt: timestampFromDate(new Date(maybeText(row, "started_at") ?? text(row, "created_at"))),
          summary,
          pending,
          todos,
          letters,
          framework: fromJson(MeddicFrameworkSchema, JSON.parse(frameworkJson) as JsonValue),
          evidence,
          ...(transcript ? { transcript } : {}),
          items: [
            ...pending.map((item) => ({ kind: DraftItemKind.PENDING, itemId: item.pendingId })),
            ...todos.map((item) => ({ kind: DraftItemKind.TODO, itemId: item.todoId })),
            ...letters.map((item) => ({ kind: DraftItemKind.LETTER, itemId: item.letterId })),
          ],
          brandFacts: factRows.map((item) => this.brandFactMessage(item)),
          ...(dealId === null ? {} : { dealId }),
          assignmentStatus: num(row, "assignment_status") as DraftAssignmentStatus,
          assignmentSource: num(row, "assignment_source") as DraftAssignmentSource,
          autoAssignmentState: draftAutoAssignmentStateMessage(row),
          autoActionsEnabled: num(row, "auto_actions_enabled") === 1,
          ...(suggestedName === null || suggestedName.length === 0 ? {} : { suggestedDealShortName: suggestedName }),
          ...(deal === null ? {} : { dealShortName: deal.shortName }),
          brandId,
          ...(brand === null ? {} : { brandDisplayName: brand.displayName }),
          brandAssignmentStatus: num(row, "brand_assignment_status") as DraftAssignmentStatus,
          brandAssignmentSource: num(row, "brand_assignment_source") as DraftAssignmentSource,
          ...(suggestedBrandName === null || suggestedBrandName.length === 0 ? {} : { suggestedBrandName }),
          ...(terminologySuggestions.length === 0 ? {} : { terminologySuggestions }),
          autoActions: draftAutoActions(this.sql(), draftId),
          ...loadSimilarCandidates(this.sql(), draftId),
          ...(suggestedCounterpart === undefined ? {} : { suggestedCounterpart }),
        }),
      ),
    );
  }
}

/** 整封內文：段落之間空一行。跟 `applyBodyEdit` 互逆，手機端 `LetterBody` 用同一條規則。 */
export function letterBodyText(paragraphs: readonly LetterParagraph[]): string {
  return paragraphs
    .map((paragraph) => paragraph.text)
    .filter((value) => value.trim().length > 0)
    .join("\n\n");
}
/** 把整欄 BODY 的修改換成段落（空行才分段，待查引用跟著段落走）；`paragraphIndex = 0` 代表整欄，> 0 只改那一段並保留它的待查引用。 */
export function applyBodyEdit(paragraphs: readonly LetterParagraph[], textValue: string, paragraphIndex: number): LetterParagraph[] {
  if (paragraphIndex === 0) {
    // 舊資料的空段落不算一段，待查引用才對得到原本那一段。
    const current = paragraphs.filter((item) => item.text.trim().length > 0);
    const texts = textValue.trim().length === 0 ? [] : textValue.trim().split(/\n[ \t]*\n\s*/);
    return texts.map((value, index) => {
      const source = texts.length === current.length ? current[index] : current.find((item) => item.text === value);
      return create(LetterParagraphSchema, { text: value, pendingId: source?.pendingId ?? "" });
    });
  }
  const existing = paragraphs[paragraphIndex];
  if (!existing) throw ApiError.badRequest("paragraph_index 超出範圍");
  if (textValue.length === 0) throw ApiError.badRequest("段落不可清空");
  const next = [...paragraphs];
  next[paragraphIndex] = create(LetterParagraphSchema, { text: textValue, pendingId: existing.pendingId });
  return next;
}
