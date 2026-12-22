import type { ContactState } from "../../contract/gen/ts/missy/v2/contact_pb.js";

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
/** 給日後模型（#294）挑收件人用的候選形狀；這裡先守著它永遠不含本機欄位。 */
export interface ContactCandidate {
  readonly contactId: string;
  readonly brandIds: readonly string[];
  readonly name: string;
  readonly email: string;
  readonly title: string;
}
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

/** 資料庫的 state 欄位與契約列舉數字一致（V15 使用）。 */
export const CONTACT_STATE_ACTIVE: ContactState = 1;
export const CONTACT_STATE_DELETED: ContactState = 2;
