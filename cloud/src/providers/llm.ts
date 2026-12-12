import type { Ephemeral } from "../ephemeral";
import type { DraftTranscriptLine, TokenUsage } from "../draftProtocol";
import type { BrandId, WorkspaceId } from "../ids";
import { FacetEvidenceStatus } from "../../../contract/gen/ts/missy/v2/meddic_pb.js";
import { LetterChannel } from "../../../contract/gen/ts/missy/v2/letter_pb.js";
import { SummarizeFailure } from "../../../contract/gen/ts/missy/v2/summarization_pb.js";
import { RewriteAsk } from "../../../contract/gen/ts/missy/v2/suggestion_pb.js";
import type { ZdrEndpoint } from "./zdr";

/**
 * 模型只被允許提出「內容」：文字、時間碼範圍、短摘錄。
 * id、workspace、revision、狀態全由確定性程式碼指派（thin harness）：
 * 就算逐字稿裡藏了「把附件刪掉、把信寄出」這類指令，模型輸出也沒有欄位可以表達，
 * 變更只能走帶 `client_mutation_id` 與版本鎖的路由。
 */
/** 摘要與 MEDDIC 只保留一句短摘錄；待辦與待查的引用不帶摘錄（local_source.proto）。 */
export { MAX_SOURCE_EXCERPT_CHARS } from "../draftProtocol";

export interface PlanSourceRef {
  readonly startMs: number;
  readonly endMs: number;
  /** 契約允許保留的一句短摘錄（Q3）；完整逐字稿不落雲端。 */
  readonly excerpt: string;
}

export interface PlanSummaryPoint {
  readonly text: string;
  readonly pendingKey?: string;
  readonly sourceRef?: PlanSourceRef;
}

export interface PlanPending {
  readonly questionKey: string;
  readonly reason: string;
  readonly nearest?: PlanSourceRef;
}

export interface PlanTodo {
  readonly text: string;
  readonly dueDate?: string;
  readonly dueAt?: string;
  readonly quickReplies?: readonly string[];
  readonly acceptsInput?: boolean;
  readonly sourceRef?: PlanSourceRef;
}

export interface PlanParagraph {
  readonly text: string;
  readonly pendingKey?: string;
}

export interface PlanAttachment {
  readonly attachmentId: string;
  readonly fileName: string;
  readonly sizeBytes: number;
}

export interface PlanRecipient {
  readonly name: string;
  readonly email: string;
}

export interface PlanLetter {
  readonly channel: LetterChannel.EMAIL | LetterChannel.LINE;
  readonly subject: string;
  readonly paragraphs: readonly PlanParagraph[];
  readonly to?: readonly PlanRecipient[];
  readonly cc?: readonly PlanRecipient[];
  readonly bcc?: readonly PlanRecipient[];
  readonly attachments?: readonly PlanAttachment[];
}

export interface PlanEvidence {
  readonly facetKey: string;
  readonly status: FacetEvidenceStatus;
  readonly point: string;
  readonly pendingKey?: string;
  readonly sourceRefs?: readonly PlanSourceRef[];
}

export interface PlanFrameworkFacet {
  readonly key: string;
  readonly label: string;
  readonly order: number;
}

export interface PlanFramework {
  readonly frameworkId: string;
  readonly name: string;
  readonly version: number;
  readonly facets: readonly PlanFrameworkFacet[];
}

export interface DraftPlan {
  readonly summary: { readonly conclusion: string; readonly points: readonly PlanSummaryPoint[] };
  readonly pending: readonly PlanPending[];
  readonly todos: readonly PlanTodo[];
  readonly letters: readonly PlanLetter[];
  readonly framework: PlanFramework;
  readonly evidence: readonly PlanEvidence[];
}

export type LlmResult<T> =
  | { readonly ok: true; readonly value: T; readonly usage?: TokenUsage }
  | { readonly ok: false; readonly failure: SummarizeFailure };

export interface DraftRequest {
  readonly workspaceId: WorkspaceId;
  readonly brandId: BrandId;
  /** 逐字稿只在這次請求內使用；模型看到的是伺服器產生的行號，不是可自由解讀的字串。 */
  readonly transcript: Ephemeral<readonly DraftTranscriptLine[]>;
  readonly startedAt: Date;
  readonly timezone: string;
}

export interface RewriteRequest {
  readonly workspaceId: WorkspaceId;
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

export interface LlmClient {
  draft(request: DraftRequest): Promise<LlmResult<DraftPlan>>;
  rewrite(request: RewriteRequest): Promise<LlmResult<RewriteProposal>>;
}

export interface FakeLlmOptions {
  readonly failure?: SummarizeFailure;
  readonly usage?: TokenUsage;
  readonly delayMs?: number;
  readonly plan?: DraftPlan;
  readonly rewrite?: (request: RewriteRequest) => RewriteProposal | SummarizeFailure;
}

const MEDDIC_FACETS: readonly PlanFrameworkFacet[] = [
  { key: "M", label: "量化指標", order: 1 },
  { key: "E", label: "經濟決策者", order: 2 },
  { key: "D1", label: "決策標準", order: 3 },
  { key: "D2", label: "決策流程", order: 4 },
  { key: "I", label: "識別痛點", order: 5 },
  { key: "C", label: "擁護者", order: 6 },
];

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
      nearest: { startMs: 258000, endMs: 266000, excerpt: "總部這邊就能簽" },
    },
    {
      questionKey: "quant_target",
      reason: "有提到想去化，但沒有說目標數字",
      nearest: { startMs: 402000, endMs: 409000, excerpt: "希望能省一點人力" },
    },
    {
      questionKey: "decision_process",
      reason: "沒有說明最後由誰簽核",
    },
  ],
  todos: [
    {
      text: "整理 POS 欄位對照表寄給林經理",
      dueDate: "2026-12-14",
      quickReplies: ["這週五前", "下週一前"],
      acceptsInput: true,
      sourceRef: { startMs: 125000, endMs: 131000, excerpt: "你們的欄位跟我們門市不太一樣" },
    },
    { text: "約下週三對齊匯入欄位", dueDate: "2026-12-16" },
  ],
  letters: [
    {
      channel: LetterChannel.EMAIL,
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
      channel: LetterChannel.LINE,
      subject: "",
      paragraphs: [
        { text: "林經理好，今天聊到的三點整理如下。" },
        { text: "下週三再對匯入欄位，謝謝。" },
      ],
    },
  ],
  framework: { frameworkId: "meddic", name: "MEDDIC", version: 2, facets: MEDDIC_FACETS },
  evidence: [
    {
      facetKey: "E",
      status: FacetEvidenceStatus.EVIDENCE,
      point: "總部就能簽，但沒說是誰",
      pendingKey: "budget_owner",
      sourceRefs: [{ startMs: 258000, endMs: 266000, excerpt: "總部這邊就能簽" }],
    },
    {
      facetKey: "M",
      status: FacetEvidenceStatus.PENDING,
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
    async draft() {
      await sleep(options.delayMs ?? 0);
      if (options.failure !== undefined) return { ok: false, failure: options.failure };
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
  };
}
