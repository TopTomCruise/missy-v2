import type { Ephemeral } from "../ephemeral";
import type { ChatContext } from "../chatProtocol";
import { readOnboardingDemo, type DemoContent, type DemoSource } from "../onboarding";
import type { CompanyInfoRecord } from "../companyInfo";
import type { ProfileFields } from "../userProfile";
import type { ChatToolSpec } from "../chatTools";
import type { DealUpdateDealContext, DealUpdatePlan } from "../dealUpdateProtocol";
import { materializeDealUpdatePlan } from "../dealUpdateProtocol";
import type { TermEdit, TermPair } from "../termJudge";
import { readTermJudgement } from "../termJudge";
import type { FollowUpJudgeInput, MailJudgeInput, RawMailFollowUp, RawMailJudgement } from "../mailJudgement";
import type { BriefCandidate, BriefPick } from "../briefPlan";
import type { WebReading } from "../webReading";
import type { FileReading } from "../fileReading";
import { readMeetingPrepOutput, type MeetingPrepContext, type RawMeetingPrepOutput } from "../meetingPrepPlan";
import { readImportPlan, type ImportBatch, type ImportBatchPlan } from "../brandImport";
import { readOpportunityPicks, type OpportunityCandidate, type OpportunityPick } from "../importOpportunities";
import { parseTodoAskDecision, type TodoAskDecisionInput, type TodoAskDecisionOutput } from "../todoAskPrompt";
import type { DraftPlan, DraftSourceKind, DraftTranscriptLine, PlanAttachment, PlanBrand, PlanContact, PlanDeal, PlanDealFact, PlanDismissedTodo, PlanRecipient, TokenUsage, PlanNameFix } from "../draftProtocol";
import { readNameFixes, type NamedContact } from "../draftNames";
import { MEDDIC_FRAMEWORK, parseDueText } from "../draftProtocol";
import type { BrandId, DealId, TraceId, WorkspaceId } from "../ids";
import { SummarizeFailure } from "../../../contract/gen/ts/missy/v2/summarization_pb.js";
import { RewriteAsk } from "../../../contract/gen/ts/missy/v2/suggestion_pb.js";
import type { ZdrEndpoint } from "./zdr";

export type {
  DraftPlan,
  PlanAttachment,
  PlanBrand,
  PlanDeal,
  PlanDealFact,
  PlanDismissedTodo,
  PlanEvidence,
  PlanFramework,
  PlanFrameworkFacet,
  PlanLetter,
  PlanParagraph,
  PlanPending,
  PlanRecipient,
  PlanSourceRef,
  PlanSummaryPoint,
  PlanTerminologySuggestion,
  PlanTodo,
} from "../draftProtocol";

/**
 * 模型只被允許提出「內容」：文字、時間碼範圍、短摘錄。
 * id、workspace、revision、狀態全由確定性程式碼指派（thin harness）：
 * 就算逐字稿裡藏了「把附件刪掉、把信寄出」這類指令，模型輸出也沒有欄位可以表達，
 * 變更只能走帶 `client_mutation_id` 與版本鎖的路由。
 */
/** 摘要與 MEDDIC 只保留一句短摘錄；待辦與待查的引用不帶摘錄（local_source.proto）。 */
export { MAX_DEAL_FACTS, MAX_DISMISSED_TODOS, MAX_SOURCE_EXCERPT_CHARS } from "../draftProtocol";

/** `model_config` 是上游 401／403：金鑰或模型設定有誤，不是暫時故障，不重試。 */
/** `reader_exhausted`：讀檔／讀網頁的供應商要等很久（例如每週額度用完），這一句等不到。 */
export type LlmFailure = SummarizeFailure | "model_config" | "reader_exhausted";

export type LlmResult<T> =
  | { readonly ok: true; readonly value: T; readonly usage?: TokenUsage }
  /**
   * 失敗時也帶用量：上游已經回報 `usage` 的那些呼叫，錢已經花了，
   * 帳本要照實記（票 #164 退修）。只有整段都沒有回報用量時才是 `undefined`。
   */
  | { readonly ok: false; readonly failure: LlmFailure; readonly usage?: TokenUsage };

/** 一次模型呼叫沒被採用的原因。只有固定代碼，紀錄裡不會出現任何內容（票 #401）。 */
export type DraftCallFailure =
  | "timeout"
  | "network"
  | "stream_error"
  | "truncated"
  | "http_error"
  /** 讀檔供應商回 429：同時請求滿了，排隊再打（票 #527）。 */
  | "busy"
  /** 同樣是 429，但要等的時間超過這一句剩下的：不排隊、不重送。 */
  | "exhausted"
  | "redirect"
  | "input_rejected"
  | "model_config"
  | "empty_content"
  | "invalid_json"
  | "no_ack"
  | "unusable";

/** 一次草稿生成的紀錄：只有數字與固定代碼。 */
export interface DraftRun {
  /** 這次請求一共打了上游幾次。 */
  readonly calls: number;
  /** 被採用的是第幾次呼叫（1、2 是同時送出的兩份）；沒有任何一份可用是 null。 */
  readonly winner: number | null;
  /** 上游有回報用量的呼叫加總；中途被中止的那一份不會回報。 */
  readonly thinkingTokens: number;
  readonly outputTokens: number;
  readonly failure: DraftCallFailure | "none";
}

/** `run` 只有打真模型的 client 會給。 */
export type DraftResult = LlmResult<DraftPlan> & { readonly run?: DraftRun };

export interface DraftRequest {
  readonly workspaceId: WorkspaceId;
  readonly traceId?: TraceId;
  readonly brandId: BrandId;
  /** 這一場的來源（契約 `DraftSource`）。只換 prompt 指涉這一場的那個名詞；缺欄位＝未指定（今天的「會議」）。 */
  readonly source?: DraftSourceKind;
  /** 逐字稿只在這次請求內使用；模型看到的是伺服器產生的行號，不是可自由解讀的字串。 */
  readonly transcript: Ephemeral<readonly DraftTranscriptLine[]>;
  readonly startedAt: Date;
  readonly timezone: string;
  /** 這個帳號現有的品牌（只給 id 與顯示名稱）；模型只能從這裡挑一個或說「這是新品牌」。 */
  readonly brands?: readonly PlanBrand[];
  /** 案子（只給 id、所屬品牌與短名稱）；模型只能從這裡挑一個或說不知道。沒有任何案子時留空陣列。 */
  readonly deals?: readonly PlanDeal[];
  /** 這個帳號的聯絡人（筆數已裁切）；模型只能回裡面的 contactId（票 #294）。 */
  readonly contacts?: readonly PlanContact[];
  /** 手機目前已記住的詞（只帶正確寫法，最多 200 個）：只用於這次 prompt 與過濾重複建議，不落地。 */
  readonly rememberedTerms?: readonly string[];
  /** 票 #495：業務本人的自我介紹。 */
  readonly profile?: ProfileFields;
  /** 票 #463：啟用中的公司與產品資料（與對話共用同一份）。 */
  readonly companyInfo?: readonly CompanyInfoRecord[];
  /** 票 #541：僅在 source = line_call、非私人且比對不到聯絡人時帶給模型判斷一次，不落地、不進日誌。 */
  readonly counterpartLineName?: string;
}

export interface RewriteRequest {
  readonly workspaceId: WorkspaceId;
  readonly traceId?: TraceId;
  readonly letterId: string;
  readonly field: string;
  readonly paragraphIndex: number;
  readonly originalText: string;
  readonly ask: RewriteAsk;
}

export interface RewriteProposal {
  readonly proposedText: string;
  /** AI 想加的附件只能停在建議（contract/AGENTS.md §2）。 */
  readonly proposedAttachments?: readonly PlanAttachment[];
  /** 收件者／副本／密件副本永遠只能建議。 */
  readonly proposedRecipients?: readonly PlanRecipient[];
}

/** D5Q：待辦回覆改成期限。待辦文字與回覆原文都是資料，模型只回一個日期或「看不出」。 */
export interface TodoReplyRequest {
  readonly workspaceId: WorkspaceId;
  readonly traceId?: TraceId;
  readonly todoId: string;
  readonly todoText: string;
  readonly currentDue: string;
  /** 使用者按下的時間（不是送到伺服器的時間）：離線補送時期限要以按下當時算。 */
  readonly repliedAt: Date;
  readonly timezone: string;
  readonly replyText: string;
}

/** 空物件＝看不出期限（不是錯誤）；看得出來就給 dueDate（只有日期）或 dueAt（有時刻）。 */
export interface TodoReplyProposal {
  readonly dueDate?: string;
  readonly dueAt?: string;
}

export interface DealUpdateRequest {
  readonly workspaceId: WorkspaceId;
  readonly traceId?: TraceId;
  readonly dealId: DealId;
  readonly inputText: string;
  readonly context: DealUpdateDealContext;
}

/** 模型叫的一個工具；`arguments` 是還沒驗過的原始 JSON。 */
export interface ChatToolCall {
  readonly id: string;
  readonly name: string;
  readonly arguments: Record<string, unknown>;
}

export type ChatStepMessage =
  | { readonly role: "user"; readonly content: string }
  | { readonly role: "assistant"; readonly reasoning: string; readonly toolCalls: readonly ChatToolCall[] }
  | { readonly role: "tool"; readonly toolCallId: string; readonly content: string };

/** 票 #374、#419：對話的一次模型呼叫。對話內容只在這次請求裡用。 */
export interface ChatRequest {
  readonly workspaceId: WorkspaceId;
  readonly traceId?: TraceId;
  readonly context: ChatContext;
  readonly system: string;
  /** 第一則一定是使用者訊息。 */
  readonly messages: readonly ChatStepMessage[];
  readonly tools: readonly ChatToolSpec[];
  /** 唯讀查詢工具：模型漏帶 ack 仍可先執行，最後 finish 一定要帶 ack（票 #398、#419）。 */
  readonly ackOptional?: readonly string[];
  /** 整句話共用的時限（epoch ms）。 */
  readonly deadlineAt: number;
}

export interface ChatStep {
  readonly toolCalls: readonly ChatToolCall[];
  readonly reasoning: string;
}

export interface MorningBriefRequest {
  readonly workspaceId?: WorkspaceId;
  readonly traceId?: TraceId;
  /** YYYY-MM-DD（台北）。 */
  readonly today: string;
  readonly candidates: readonly BriefCandidate[];
  readonly profile?: ProfileFields;
}

/** 「今天先追」挑哪幾家（票 #431）。只有半夜的鬧鐘用，回傳還要經過 `materializeBrief` 對事實。 */
export interface BriefClient {
  morningBrief(request: MorningBriefRequest): Promise<LlmResult<readonly BriefPick[]>>;
}

/** 會前準備（票 #435）：挑商機建議、摘要上次談到哪、排提問先後。 */
export interface MeetingPrepClient {
  meetingPrep(request: MeetingPrepContext): Promise<LlmResult<RawMeetingPrepOutput>>;
}

/** 背景讀信判斷一封信（票 #433）：回傳還要經過 `materializeMailJudgement`。 */
export interface MailJudgeClient {
  judgeMail(request: MailJudgeInput): Promise<LlmResult<RawMailJudgement>>;
  judgeFollowUp(request: FollowUpJudgeInput): Promise<LlmResult<RawMailFollowUp>>;
}

/** 票 #442：名單的一批列；電話已經是代號。 */
export interface BrandImportBatch extends ImportBatch {
  readonly workspaceId: WorkspaceId;
  readonly traceId?: TraceId;
}

/** 票 #444：從匯入的商機挑最多 5 家近期有機會的。 */
export interface ImportOpportunitiesRequest {
  readonly workspaceId: WorkspaceId;
  readonly traceId?: TraceId;
  readonly today: string;
  readonly candidates: readonly OpportunityCandidate[];
}

/** 票 #530：讀公開網頁。模型只能回「再讀哪幾頁」或「回答＋公司資料條目」，沒有任何動作欄位。 */
export interface WebReadRequest {
  readonly workspaceId: WorkspaceId;
  readonly traceId?: TraceId;
  /** 業務這次打的話。 */
  readonly question: string;
  readonly use: "save" | "answer";
  readonly pages: readonly { readonly code: string; readonly title: string; readonly text: string }[];
  /** 還可以讀的同網站連結；空的就不能再要。 */
  readonly links: readonly { readonly code: string; readonly label: string; readonly path?: string }[];
  readonly deadlineAt: number;
}

export interface WebReaderClient {
  readWeb(request: WebReadRequest): Promise<LlmResult<WebReading>>;
}

/** 票 #527：讀他傳的檔案。頁面是手機蓋了核對碼的 JPEG；不落地、不存、不進日誌。 */
export interface FileReadRequest {
  readonly workspaceId: WorkspaceId;
  readonly traceId?: TraceId;
  readonly question: string;
  readonly use: "save" | "answer";
  /** [page]：PDF 的第幾頁；圖片是 0。 */
  readonly pages: readonly { readonly jpegBase64: string; readonly checkCode: string; readonly page?: number }[];
  /** 他核對過的值。 */
  readonly checked?: readonly string[];
  readonly deadlineAt: number;
  /** 供應商同時請求滿了、開始排隊時叫一次。 */
  readonly onQueued?: () => void;
  /** 手機不等了（按取消排隊、斷線）。 */
  readonly signal?: AbortSignal;
}

export interface FileReaderClient {
  readFile(request: FileReadRequest): Promise<LlmResult<FileReading>>;
}

/** 票 #543：剛整理完會議/通話，判斷要不要拿出一件待辦問使用者。 */
export interface TodoAskJudgeRequest extends TodoAskDecisionInput {
  readonly workspaceId: WorkspaceId;
  readonly traceId?: TraceId;
}

/** 票 #578：使用者這一次改了什麼。 */
export interface TermJudgeRequest extends TermEdit {
  readonly workspaceId: WorkspaceId;
  readonly traceId?: TraceId;
}

export interface NameContactsRequest {
  readonly workspaceId: WorkspaceId;
  readonly traceId?: TraceId;
  readonly contacts: readonly NamedContact[];
  /** 草稿上可以改的文字；不含逐字稿與出處原話。 */
  readonly texts: readonly string[];
}

export interface OnboardingDemoAsk extends DemoSource {
  readonly workspaceId: WorkspaceId;
  readonly traceId?: TraceId;
}

export interface LlmClient {
  /** 一次模型呼叫、回它叫的工具；迴圈在 chatLoop.ts。 */
  chat(request: ChatRequest): Promise<LlmResult<ChatStep>>;
  draft(request: DraftRequest): Promise<DraftResult>;
  rewrite(request: RewriteRequest): Promise<LlmResult<RewriteProposal>>;
  todoReply(request: TodoReplyRequest): Promise<LlmResult<TodoReplyProposal>>;
  dealUpdate(request: DealUpdateRequest): Promise<LlmResult<DealUpdatePlan>>;
  brandImport(request: BrandImportBatch): Promise<LlmResult<ImportBatchPlan>>;
  importOpportunities(request: ImportOpportunitiesRequest): Promise<LlmResult<readonly OpportunityPick[]>>;
  meetingPrep?(request: MeetingPrepContext): Promise<LlmResult<RawMeetingPrepOutput>>;
  judgeTerms?(request: TermJudgeRequest): Promise<LlmResult<readonly TermPair[]>>;
  /** 票 #498：第一次打開的示範客戶。 */
  onboardingDemo?(request: OnboardingDemoAsk): Promise<LlmResult<DemoContent>>;
  /** 票 #575：之後才歸品牌的草稿，問一次哪些寫法是清單上的哪一位。 */
  nameContacts?(request: NameContactsRequest): Promise<LlmResult<readonly PlanNameFix[]>>;
  judgeTodoAsk?(request: TodoAskJudgeRequest): Promise<LlmResult<TodoAskDecisionOutput>>;
}

export interface FakeLlmOptions {
  readonly failure?: LlmFailure;
  readonly usage?: TokenUsage;
  readonly delayMs?: number;
  readonly plan?: DraftPlan;
  /** 測試看得到模型實際收到的請求（例如這一場的來源），回傳值取代預設的固定草稿。 */
  readonly draft?: (request: DraftRequest) => DraftPlan | SummarizeFailure;
  readonly rewrite?: (request: RewriteRequest) => RewriteProposal | SummarizeFailure;
  readonly todoReply?: (request: TodoReplyRequest) => TodoReplyProposal | SummarizeFailure | Promise<TodoReplyProposal | SummarizeFailure>;
  /** 與 dealUpdate 一樣回傳原始模型 JSON：就是收尾工具的引數（沒查資料的一句）。 */
  readonly chat?: (request: ChatRequest) => unknown | SummarizeFailure | Promise<unknown | SummarizeFailure>;
  /** 票 #442：同樣回原始模型 JSON；沒給就當作什麼都看不懂。 */
  readonly brandImport?: (request: BrandImportBatch) => unknown | SummarizeFailure;
  /** 票 #444：同樣回原始模型 JSON；沒給就回空清單。 */
  readonly importOpportunities?: (request: ImportOpportunitiesRequest) => unknown | SummarizeFailure | Promise<unknown | SummarizeFailure>;
  /** 票 #435：回傳原始模型 JSON 形狀；假的供應商走與正式路徑相同的 readMeetingPrepOutput。 */
  readonly meetingPrep?: (request: MeetingPrepContext) => unknown | SummarizeFailure | Promise<unknown | SummarizeFailure>;
  readonly judgeTerms?: (request: TermJudgeRequest) => unknown | SummarizeFailure | Promise<unknown | SummarizeFailure>;
  /** 票 #498：回傳原始模型 JSON 形狀；解析走與正式路徑相同的 readOnboardingDemo。 */
  readonly onboardingDemo?: (request: OnboardingDemoAsk) => unknown | SummarizeFailure | Promise<unknown | SummarizeFailure>;
  /** 回傳原始模型 JSON 形狀；解析走與正式路徑相同的 readNameFixes。 */
  readonly nameContacts?: (request: NameContactsRequest) => unknown | SummarizeFailure | Promise<unknown | SummarizeFailure>;
  /** 回傳原始模型 JSON 形狀（未經解析）；假的供應商走與正式路徑相同的 materialize。 */
  readonly dealUpdate?: (
    request: DealUpdateRequest,
  ) => unknown | SummarizeFailure | Promise<unknown | SummarizeFailure>;
  readonly judgeTodoAsk?: (
    request: TodoAskJudgeRequest,
  ) => unknown | SummarizeFailure | Promise<unknown | SummarizeFailure>;
}

/**
 * 固定輸出：晴禾選品門市 POS 導入的會後草稿。
 * 測試與示意稿共用同一份內容，所以待查題目（budget_owner／quant_target／decision_process）
 * 與「不用再問」的抑制範圍可以直接用契約向量對照。
 */
export const FIXED_DRAFT_PLAN: DraftPlan = {
  summary: {
    conclusion: "晴禾選品要做門市 POS 導入，預算由總部核准，下週三再對欄位。",
    points: [
      {
        text: "預算由總部核准，但沒說是誰",
        pendingKey: "budget_owner",
        sourceRef: { startMs: 258000, endMs: 266000, excerpt: "總部這邊就能簽" },
      },
      {
        text: "門市欄位要先跟現有系統對照",
        sourceRef: { startMs: 125000, endMs: 131000, excerpt: "你們的欄位跟我們門市不太一樣" },
      },
      { text: "下週三再對一次匯入欄位" },
    ],
  },
  pending: [
    {
      questionKey: "budget_owner",
      reason: "原話只說「總部這邊就能簽」，沒有提到是誰",
      confirmable: true,
      nearest: { startMs: 258000, endMs: 266000, excerpt: "總部這邊就能簽" },
    },
    {
      questionKey: "quant_target",
      reason: "有提到想去化，但沒有說目標數字",
      confirmable: false,
      nearest: { startMs: 402000, endMs: 409000, excerpt: "希望能省一點人力" },
    },
    {
      questionKey: "decision_process",
      reason: "沒有說明最後由誰簽核",
      confirmable: false,
    },
  ],
  todos: [
    {
      text: "整理 POS 欄位對照表寄給林經理",
      dueDate: "2026-12-14",
      quickReplies: ["這週五前", "下週一前"],
      acceptsInput: true,
      reminderTitle: "整理 POS 欄位對照表",
      sourceRef: { startMs: 125000, endMs: 131000, excerpt: "你們的欄位跟我們門市不太一樣" },
    },
    { text: "約下週三對齊匯入欄位", dueDate: "2026-12-16" },
  ],
  letters: [
    {
      channel: "email",
      subject: "今日門市導入訪談重點與下週三對齊",
      to: [{ name: "林經理", email: "lin@qinghe.example" }],
      paragraphs: [
        { text: "林經理您好：" },
        { text: "今天聊到門市 POS 導入與欄位對照，先整理三個重點。" },
        { text: "預算核准的部分，也麻煩轉達營運長。", pendingKey: "budget_owner" },
        { text: "下週三再一起對匯入欄位。" },
      ],
      attachments: [{ attachmentId: "att_pos_fields", fileName: "POS欄位對照表.xlsx", sizeBytes: 49152 }],
    },
    {
      channel: "line",
      subject: "",
      paragraphs: [
        { text: "林經理好，今天聊到的三點整理如下。" },
        { text: "下週三再對匯入欄位，謝謝。" },
      ],
    },
  ],
  framework: MEDDIC_FRAMEWORK,
  customerHopes: [],
  terminologySuggestions: [],
  evidence: [
    {
      facetKey: "E",
      status: "evidence",
      point: "總部就能簽，但沒說是誰",
      pendingKey: "budget_owner",
      sourceRefs: [{ startMs: 258000, endMs: 266000, excerpt: "總部這邊就能簽" }],
    },
    {
      facetKey: "M",
      status: "pending",
      point: "量化目標待補",
      pendingKey: "quant_target",
    },
  ],
};

const SHORTER_REWRITE = "晴禾門市 POS：訪談重點與 12/16 對齊";
const FORMAL_REWRITE = "晴禾選品門市 POS 導入：今日訪談重點與 12 月 16 日對齊事項";

async function sleep(ms: number): Promise<void> {
  if (ms <= 0) return;
  await new Promise<void>((resolve) => setTimeout(resolve, ms));
}

export function createFakeLlmClient(endpoint: ZdrEndpoint, options: FakeLlmOptions = {}): LlmClient {
  if (endpoint.kind !== "llm") throw new Error("LLM client 只能用 kind=llm 的 ZDR endpoint 建構");
  return {
    async chat(request) {
      await sleep(options.delayMs ?? 0);
      if (options.failure !== undefined) return { ok: false, failure: options.failure };
      const raw = options.chat === undefined ? { reply: "", actions: [] } : await options.chat(request);
      if (typeof raw === "number") return { ok: false, failure: raw };
      const step: ChatStep = { toolCalls: [{ id: "call_fake", name: "finish", arguments: { cards: [], ...(raw as Record<string, unknown>) } }], reasoning: "" };
      return { ok: true, value: step, ...(options.usage === undefined ? {} : { usage: options.usage }) };
    },
    async draft(request) {
      await sleep(options.delayMs ?? 0);
      if (options.failure !== undefined) return { ok: false, failure: options.failure };
      if (options.draft) {
        const value = options.draft(request);
        if (typeof value === "number") return { ok: false, failure: value };
        return { ok: true, value, ...(options.usage === undefined ? {} : { usage: options.usage }) };
      }
      return {
        ok: true,
        value: options.plan ?? FIXED_DRAFT_PLAN,
        ...(options.usage === undefined ? {} : { usage: options.usage }),
      };
    },
    async rewrite(request) {
      await sleep(options.delayMs ?? 0);
      if (options.failure !== undefined) return { ok: false, failure: options.failure };
      if (options.rewrite) {
        const result = options.rewrite(request);
        if (typeof result === "number") return { ok: false, failure: result };
        return { ok: true, value: result, ...(options.usage === undefined ? {} : { usage: options.usage }) };
      }
      const proposedText =
        request.ask === RewriteAsk.SHORTER
          ? SHORTER_REWRITE
          : request.ask === RewriteAsk.MORE_FORMAL
            ? FORMAL_REWRITE
            : `${request.originalText}（Missy 改寫）`;
      return { ok: true, value: { proposedText }, ...(options.usage === undefined ? {} : { usage: options.usage }) };
    },
    async todoReply(request) {
      await sleep(options.delayMs ?? 0);
      if (options.failure !== undefined) return { ok: false, failure: options.failure };
      if (options.todoReply) {
        const result = await options.todoReply(request);
        if (typeof result === "number") return { ok: false, failure: result };
        return { ok: true, value: result, ...(options.usage === undefined ? {} : { usage: options.usage }) };
      }
      // 假供應商不做相對日期推理：回覆本身就是日期才算看得出來，其餘算看不出。
      return {
        ok: true,
        value: parseDueText(request.replyText, request.timezone) ?? {},
        ...(options.usage === undefined ? {} : { usage: options.usage }),
      };
    },
    async brandImport(request) {
      if (options.failure !== undefined) return { ok: false, failure: options.failure };
      const raw = options.brandImport === undefined ? { companies: [] } : options.brandImport(request);
      if (typeof raw === "number") return { ok: false, failure: raw };
      const plan = readImportPlan(raw);
      if (plan === null) return { ok: false, failure: SummarizeFailure.UPSTREAM_UNAVAILABLE };
      return { ok: true, value: plan, ...(options.usage === undefined ? {} : { usage: options.usage }) };
    },
    async importOpportunities(request) {
      if (options.failure !== undefined) return { ok: false, failure: options.failure };
      const raw = options.importOpportunities === undefined ? { items: [] } : await options.importOpportunities(request);
      if (typeof raw === "number") return { ok: false, failure: raw };
      const picks = readOpportunityPicks(raw);
      if (picks === null) return { ok: false, failure: SummarizeFailure.UPSTREAM_UNAVAILABLE };
      return { ok: true, value: picks, ...(options.usage === undefined ? {} : { usage: options.usage }) };
    },
    async nameContacts(request) {
      if (options.failure !== undefined) return { ok: false, failure: options.failure };
      const raw = options.nameContacts === undefined ? { nameFixes: [] } : await options.nameContacts(request);
      if (typeof raw === "number") return { ok: false, failure: raw };
      const parsed = readNameFixes(raw);
      if (parsed === null) return { ok: false, failure: SummarizeFailure.UPSTREAM_UNAVAILABLE };
      return { ok: true, value: parsed, ...(options.usage === undefined ? {} : { usage: options.usage }) };
    },
    async judgeTerms(request) {
      if (options.failure !== undefined) return { ok: false, failure: options.failure };
      const raw = options.judgeTerms === undefined ? { terms: [] } : await options.judgeTerms(request);
      if (typeof raw === "number") return { ok: false, failure: raw };
      const parsed = readTermJudgement(raw);
      if (parsed === null) return { ok: false, failure: SummarizeFailure.UPSTREAM_UNAVAILABLE };
      return { ok: true, value: parsed, ...(options.usage === undefined ? {} : { usage: options.usage }) };
    },
    async onboardingDemo(request) {
      if (options.failure !== undefined) return { ok: false, failure: options.failure };
      const raw = options.onboardingDemo === undefined ? {} : await options.onboardingDemo(request);
      if (typeof raw === "number") return { ok: false, failure: raw };
      const parsed = readOnboardingDemo(raw);
      if (parsed === null) return { ok: false, failure: SummarizeFailure.UPSTREAM_UNAVAILABLE };
      return { ok: true, value: parsed, ...(options.usage === undefined ? {} : { usage: options.usage }) };
    },
    async meetingPrep(request) {
      await sleep(options.delayMs ?? 0);
      if (options.failure !== undefined) return { ok: false, failure: options.failure };
      const raw =
        options.meetingPrep === undefined
          ? { suggestedDeals: [], lastTalked: "", questionOrder: [] }
          : await options.meetingPrep(request);
      if (typeof raw === "number") return { ok: false, failure: raw };
      const parsed = readMeetingPrepOutput(raw);
      if (parsed === null) return { ok: false, failure: SummarizeFailure.UPSTREAM_UNAVAILABLE };
      return { ok: true, value: parsed, ...(options.usage === undefined ? {} : { usage: options.usage }) };
    },
    async dealUpdate(request) {
      await sleep(options.delayMs ?? 0);
      if (options.failure !== undefined) return { ok: false, failure: options.failure };
      const raw = options.dealUpdate === undefined ? { items: [] } : await options.dealUpdate(request);
      if (typeof raw === "number") return { ok: false, failure: raw };
      const plan = materializeDealUpdatePlan(raw, request.inputText, request.context);
      if (plan === null) return { ok: false, failure: SummarizeFailure.UPSTREAM_UNAVAILABLE };
      return { ok: true, value: plan, ...(options.usage === undefined ? {} : { usage: options.usage }) };
    },
    async judgeTodoAsk(request) {
      await sleep(options.delayMs ?? 0);
      if (options.failure !== undefined) return { ok: false, failure: options.failure };
      const raw =
        options.judgeTodoAsk === undefined
          ? { ask: false, reasonCode: "no_stage_blocker" }
          : await options.judgeTodoAsk(request);
      if (typeof raw === "number") return { ok: false, failure: raw };
      const parsed = parseTodoAskDecision(raw);
      if (parsed === null) return { ok: false, failure: SummarizeFailure.UPSTREAM_UNAVAILABLE };
      return { ok: true, value: parsed, ...(options.usage === undefined ? {} : { usage: options.usage }) };
    },
  };
}
