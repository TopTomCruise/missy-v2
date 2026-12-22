/**
 * 會後草稿的聯絡人（票 #294）：挑哪些人給模型，以及模型回來的收件人怎麼查表。
 * 只有型別 import：`draftEval.mjs` 直接引用這份程式，和正式路徑是同一份。
 */
import type { PlanContact, PlanRecipient } from "./draftProtocol";

/** 指定品牌時最多帶幾位。 */
export const MAX_DRAFT_CONTACTS_ONE_BRAND = 20;
/** 沒指定品牌時：每個品牌最多幾位、總共最多幾位。 */
export const MAX_DRAFT_CONTACTS_PER_BRAND = 5;
export const MAX_DRAFT_CONTACTS_TOTAL = 50;

/**
 * `ordered` 已經排好優先序（有 Email 優先、再新到舊），這裡只照上限往下挑。
 * 跨品牌的同一位只出現一次，列出的品牌是它實際佔到名額的那幾個。
 */
export function selectDraftContacts(
  ordered: readonly PlanContact[],
  requestedBrandId: string | null,
  visibleBrandIds: readonly string[],
): PlanContact[] {
  const brands = new Set(requestedBrandId === null ? visibleBrandIds : [requestedBrandId]);
  const perBrand = requestedBrandId === null ? MAX_DRAFT_CONTACTS_PER_BRAND : MAX_DRAFT_CONTACTS_ONE_BRAND;
  const total = requestedBrandId === null ? MAX_DRAFT_CONTACTS_TOTAL : MAX_DRAFT_CONTACTS_ONE_BRAND;
  const used = new Map<string, number>();
  const selected: PlanContact[] = [];
  for (const contact of ordered) {
    if (selected.length >= total) break;
    const brandIds = contact.brandIds.filter((brandId) => brands.has(brandId) && (used.get(brandId) ?? 0) < perBrand);
    if (brandIds.length === 0) continue;
    for (const brandId of brandIds) used.set(brandId, (used.get(brandId) ?? 0) + 1);
    selected.push({ contactId: contact.contactId, brandIds, name: contact.name, email: contact.email, title: contact.title });
  }
  return selected;
}

/**
 * 收件人查表。`brandContacts` 只能放「這個帳號、這份草稿的品牌、仍在」的聯絡人：
 * 查得到就整組用表上的姓名與 Email（沒 Email 就空著）；查不到就丟掉 contactId，
 * 有姓名留姓名、Email 空著。不用姓名去比對人。
 * 同一位聯絡人在一欄只留第一項；表上沒姓名就用模型聽到的稱呼（票 #314）。
 */
export function resolveDraftRecipients(
  recipients: readonly PlanRecipient[],
  brandContacts: ReadonlyMap<string, { readonly name: string; readonly email: string }>,
): { readonly name: string; readonly email: string }[] {
  const listed = new Set<string>();
  return recipients.flatMap((recipient) => {
    const contactId = recipient.contactId ?? "";
    const contact = brandContacts.get(contactId);
    if (contact !== undefined) {
      if (listed.has(contactId)) return [];
      listed.add(contactId);
      return [{ name: contact.name || recipient.name, email: contact.email }];
    }
    return recipient.name.length === 0 ? [] : [{ name: recipient.name, email: "" }];
  });
}
