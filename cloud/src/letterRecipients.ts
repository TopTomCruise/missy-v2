import { create } from "@bufbuild/protobuf";

import { FieldOwner, LetterField, RecipientSchema, type FieldOwnership, type Recipient } from "../../contract/gen/ts/missy/v2/letter_pb.js";

interface AddressedLetter {
  readonly revision: number;
  readonly to: Recipient[];
  readonly cc: Recipient[];
  readonly bcc: Recipient[];
  readonly ownership: readonly FieldOwnership[];
}

/**
 * 改選品牌後重算自動填的收件人（票 #314）：Email 不屬於新品牌聯絡人的清掉、留姓名。
 * 人改過的欄位整欄不動。沒有要改的回 null，版號就不必前進。
 */
export function refitRecipients<T extends AddressedLetter>(letter: T, brandEmails: ReadonlySet<string>): T | null {
  const human = new Set(letter.ownership.filter((entry) => entry.owner === FieldOwner.HUMAN).map((entry) => entry.field));
  let changed = false;
  const refit = (field: LetterField, recipients: Recipient[]): Recipient[] => {
    if (human.has(field)) return recipients;
    return recipients.flatMap((recipient) => {
      if (recipient.email === "" || brandEmails.has(recipient.email)) return [recipient];
      changed = true;
      return recipient.name === "" ? [] : [create(RecipientSchema, { name: recipient.name })];
    });
  };
  const next = {
    ...letter,
    to: refit(LetterField.TO, letter.to),
    cc: refit(LetterField.CC, letter.cc),
    bcc: refit(LetterField.BCC, letter.bcc),
  };
  return changed ? { ...next, revision: letter.revision + 1 } : null;
}
