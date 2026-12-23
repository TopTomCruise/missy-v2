// 所有跨租戶、跨儲存邊界的識別子都是 Branded Type：字串無法直接冒充 id，
// 只有經過 `parse`（外部輸入）或 `trust`（我們自己寫進 SQLite／token）才能取得。
const brandSymbol: unique symbol = Symbol("missy.id");

export type BrandedId<Kind extends string> = string & { readonly [brandSymbol]: Kind };

export type WorkspaceId = BrandedId<"WorkspaceId">;
export type DeviceId = BrandedId<"DeviceId">;
export type TraceId = BrandedId<"TraceId">;
export type RecordingId = BrandedId<"RecordingId">;
export type DraftId = BrandedId<"DraftId">;
export type LetterId = BrandedId<"LetterId">;
export type PendingId = BrandedId<"PendingId">;
export type TodoId = BrandedId<"TodoId">;
export type SuggestionId = BrandedId<"SuggestionId">;
export type BrandId = BrandedId<"BrandId">;
export type BrandFactId = BrandedId<"BrandFactId">;
export type DealId = BrandedId<"DealId">;
export type EvidenceId = BrandedId<"EvidenceId">;
export type ClientMutationId = BrandedId<"ClientMutationId">;
export type TranscriptId = BrandedId<"TranscriptId">;
export type ContactId = BrandedId<"ContactId">;

export interface IdKind<Kind extends string> {
  readonly prefix: string;
  /** 外部輸入（路徑、請求本文、token）；格式不對就回 null，不猜。 */
  parse(raw: unknown): BrandedId<Kind> | null;
  /** 已經是本系統寫出的值（SQLite 既有欄位）；仍會檢查前綴，避免欄位錯置。 */
  trust(raw: string): BrandedId<Kind>;
}

const MAX_ID_LENGTH = 160;
const SAFE_CHARS = /^[A-Za-z0-9_:-]+$/;

export function isSafeIdPart(raw: string): boolean {
  return raw.length > 0 && raw.length <= MAX_ID_LENGTH && SAFE_CHARS.test(raw);
}

function idKind<Kind extends string>(prefix: string): IdKind<Kind> {
  const pattern = new RegExp(`^${prefix}_[A-Za-z0-9_-]{1,${MAX_ID_LENGTH}}$`);
  return {
    prefix,
    parse(raw: unknown) {
      if (typeof raw !== "string" || raw.length > MAX_ID_LENGTH + prefix.length + 1) return null;
      return pattern.test(raw) ? (raw as BrandedId<Kind>) : null;
    },
    trust(raw: string) {
      if (!pattern.test(raw)) throw new Error(`id 前綴不符：期待 ${prefix}_，收到長度 ${raw.length} 的值`);
      return raw as BrandedId<Kind>;
    },
  };
}

export const WorkspaceId = idKind<"WorkspaceId">("ws");
export const DeviceId = idKind<"DeviceId">("device");
export const TraceId = idKind<"TraceId">("trace");
export const RecordingId = idKind<"RecordingId">("rec");
export const DraftId = idKind<"DraftId">("draft");
export const LetterId = idKind<"LetterId">("letter");
export const PendingId = idKind<"PendingId">("pending");
export const TodoId = idKind<"TodoId">("todo");
export const SuggestionId = idKind<"SuggestionId">("sugg");
export const BrandId = idKind<"BrandId">("brand");
export const BrandFactId = idKind<"BrandFactId">("bfact");
export const DealId = idKind<"DealId">("deal");
export const NoteId = idKind<"NoteId">("note");
export const EvidenceId = idKind<"EvidenceId">("evidence");
export const ClientMutationId = idKind<"ClientMutationId">("cm");
export const TranscriptId = idKind<"TranscriptId">("transcript");
export const ContactId = idKind<"ContactId">("contact");

/**
 * 由 `recordings/<recordingId>` 派生的穩定 id 一律走這裡：重放同一場錄音時，
 * 草稿、待查、信稿的 id 不變，重試才不會生出第二份草稿。
 */
export function draftIdFor(recordingId: RecordingId): DraftId {
  return DraftId.trust(`draft_${recordingId.slice("rec_".length)}`);
}

/**
 * 未指定品牌（brandId 缺欄位或空字串）時，用錄音派生一個穩定品牌鍵。
 * 每場錄音各自一個：suppression 與品牌事實都以 brand_id 為鍵，共用會讓 A 場的
 * 事實與「不用再問」跑到 B 場。這個值只是儲存鍵，不進 LLM prompt，也不當品牌名顯示。
 */
export function brandIdFor(recordingId: RecordingId): BrandId {
  return BrandId.trust(`brand_${recordingId.slice("rec_".length)}`);
}

/**
 * `questionKey` 是模型自己取的字，可能帶人名或電話；編號在路徑上、路徑會進紀錄（票 #401），
 * 所以尾段只放它的摘要。同一場、同一個 key 永遠得到同一個編號。
 * 之前存下的 `pending_<錄音>_<key>` 照舊使用：沒有任何地方從尾段反推 key。
 */
export async function pendingIdFor(draftId: DraftId, questionKey: string): Promise<PendingId> {
  const digest = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(questionKey));
  const tail = Array.from(new Uint8Array(digest).slice(0, 8), (byte) => byte.toString(16).padStart(2, "0")).join("");
  return PendingId.trust(`pending_${draftId.slice("draft_".length)}_${tail}`);
}

export function todoIdFor(draftId: DraftId, index: number): TodoId {
  return TodoId.trust(`todo_${draftId.slice("draft_".length)}_${index}`);
}

export function letterIdFor(draftId: DraftId, channel: "email" | "line"): LetterId {
  return LetterId.trust(`letter_${draftId.slice("draft_".length)}_${channel}`);
}

export function evidenceIdFor(draftId: DraftId, facetKey: string, index: number): EvidenceId {
  return EvidenceId.trust(`evidence_${draftId.slice("draft_".length)}_${facetKey}_${index}`);
}

export function brandFactIdFor(pendingId: PendingId): BrandFactId {
  return BrandFactId.trust(`bfact_${pendingId.slice("pending_".length)}`);
}

/** 同一場草稿的第 i 筆客戶希望：重播同一場時 id 不變，才不會生出第二筆。 */
export function customerHopeFactIdFor(draftId: DraftId, index: number): BrandFactId {
  return BrandFactId.trust(`bfact_${draftId.slice("draft_".length)}_hope_${index}`);
}

export function transcriptIdFor(recordingId: RecordingId): TranscriptId {
  return TranscriptId.trust(`transcript_${recordingId.slice("rec_".length)}`);
}

/** 伺服器生成的識別子；不從客戶端接收，避免猜中別人的 id。 */
export function mintId(prefix: string): string {
  const bytes = crypto.getRandomValues(new Uint8Array(12));
  const hex = Array.from(bytes, (byte) => byte.toString(16).padStart(2, "0")).join("");
  return `${prefix}_${hex}`;
}

export function mintSuggestionId(): SuggestionId {
  return SuggestionId.trust(mintId("sugg"));
}

/** 案子是伺服器發的：手機用回執裡的 deal_id，不自己編。 */
export function mintDealId(): DealId {
  return DealId.trust(mintId("deal"));
}

/** 聯絡人也是伺服器發的：contact_<hex>。 */
export function mintContactId(): ContactId {
  return ContactId.trust(mintId("contact"));
}

export function mintTraceId(): TraceId {
  return TraceId.trust(mintId("trace"));
}
