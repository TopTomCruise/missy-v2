import type { ContactState } from "../../contract/gen/ts/missy/v2/contact_pb.js";
import type { PlanContact } from "./draftProtocol";

/** 聯絡人純決策：只收品牌、稱呼、Email、職稱；資料庫與租戶留在 WorkspaceDO。 */
export const MAX_CONTACT_NAME_CHARS = 80;
export const MAX_CONTACT_TITLE_CHARS = 40;
export const MAX_CONTACT_BRANDS = 50;
export interface ContactWriteInput {
  readonly brandIds: readonly string[];
  readonly name: string;
  readonly email: string;
  readonly title: string;
}
/** 給會後草稿模型（#294）挑收件人的候選形狀；型別測試守著它永遠不含本機欄位。 */
export type ContactCandidate = PlanContact;
export type ContactInputProblem =
  | "name_or_email_required"
  | "name_too_long"
  | "name_control_chars"
  | "title_too_long"
  | "title_control_chars"
  | "email_invalid"
  | "brand_count";

export type ContactInputResult =
  | { readonly ok: true; readonly value: ContactWriteInput }
  | { readonly ok: false; readonly problem: ContactInputProblem };
const EMAIL_PATTERN = /^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}$/;
const CONTROL_CHARS = /[\u0000-\u001f\u007f]/;
function validEmail(email: string): boolean {
  if (!EMAIL_PATTERN.test(email)) return false;
  const domain = email.slice(email.indexOf("@") + 1);
  return domain.length > 0 && !domain.startsWith(".") && !domain.endsWith(".") && !domain.includes("..");
}

/** 去頭尾空白、Email 小寫、brand_ids 排序去重；name 與 email 至少一欄非空，不合法整筆拒絕。 */
export function normalizeContactInput(input: ContactWriteInput): ContactInputResult {
  const name = input.name.trim();
  if ([...name].length > MAX_CONTACT_NAME_CHARS) return { ok: false, problem: "name_too_long" };
  if (CONTROL_CHARS.test(name)) return { ok: false, problem: "name_control_chars" };
  const title = input.title.trim();
  if ([...title].length > MAX_CONTACT_TITLE_CHARS) return { ok: false, problem: "title_too_long" };
  if (CONTROL_CHARS.test(title)) return { ok: false, problem: "title_control_chars" };
  const email = input.email.trim().toLowerCase();
  if (email.length > 0 && !validEmail(email)) return { ok: false, problem: "email_invalid" };
  if (name.length === 0 && email.length === 0) return { ok: false, problem: "name_or_email_required" };
  if (input.brandIds.length > MAX_CONTACT_BRANDS) return { ok: false, problem: "brand_count" };
  const brandIds = [...new Set(input.brandIds.map((id) => id.trim()).filter((id) => id.length > 0))].sort();
  if (brandIds.length === 0 || brandIds.length > MAX_CONTACT_BRANDS) return { ok: false, problem: "brand_count" };
  return { ok: true, value: { brandIds, name, email, title } };
}

export interface ContactIdentity {
  readonly contactId: string;
  readonly revision: number;
}
export type ContactCreateDecision =
  | { readonly kind: "create" }
  | { readonly kind: "duplicate_email"; readonly existing: ContactIdentity };

/** 活躍 Email 同帳號唯一（不分大小寫）；同名或無 Email 各自獨立，空信箱不進唯一鍵。 */
export function decideContactCreate(input: {
  readonly normalized: ContactWriteInput;
  readonly activeEmailOwner: ContactIdentity | null;
}): ContactCreateDecision {
  if (input.normalized.email.length === 0 || input.activeEmailOwner === null) return { kind: "create" };
  return { kind: "duplicate_email", existing: input.activeEmailOwner };
}

export interface ContactVersion extends ContactIdentity {
  readonly state: ContactState;
}
export type ContactUpdateDecision =
  | { readonly kind: "update"; readonly revision: number }
  | { readonly kind: "stale"; readonly field: "state" | "revision" }
  | { readonly kind: "duplicate_email"; readonly existing: ContactIdentity };

/**
 * 修改（票 #292）：刪掉的永遠不復活；看的版本要等於雲端目前版本（不蓋掉別台手機）；
 * 最後才看 Email 是否被另一位活躍聯絡人用著。
 */
export function decideContactUpdate(input: {
  readonly current: ContactVersion;
  readonly baseRevision: bigint;
  readonly normalized: ContactWriteInput;
  readonly activeEmailOwner: ContactIdentity | null;
}): ContactUpdateDecision {
  if (input.current.state === CONTACT_STATE_DELETED) return { kind: "stale", field: "state" };
  if (input.baseRevision !== BigInt(input.current.revision)) return { kind: "stale", field: "revision" };
  const owner = input.activeEmailOwner;
  if (input.normalized.email.length > 0 && owner !== null && owner.contactId !== input.current.contactId) {
    return { kind: "duplicate_email", existing: owner };
  }
  return { kind: "update", revision: input.current.revision + 1 };
}

export type ContactDeleteDecision =
  | { readonly kind: "delete"; readonly revision: number }
  | { readonly kind: "already_deleted" }
  | { readonly kind: "stale" };

/** 刪除：已刪除視為目標已成立（冪等）；版本過舊不刪，讓使用者看過雲端內容再決定。 */
export function decideContactDelete(input: {
  readonly current: ContactVersion;
  readonly baseRevision: bigint;
}): ContactDeleteDecision {
  if (input.current.state === CONTACT_STATE_DELETED) return { kind: "already_deleted" };
  if (input.baseRevision !== BigInt(input.current.revision)) return { kind: "stale" };
  return { kind: "delete", revision: input.current.revision + 1 };
}

/** 資料庫的 state 欄位與契約列舉數字一致（V17 使用）。 */
export const CONTACT_STATE_ACTIVE: ContactState = 1;
export const CONTACT_STATE_DELETED: ContactState = 2;
