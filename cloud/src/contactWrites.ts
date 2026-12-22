import type { ContactState } from "../../contract/gen/ts/missy/v2/contact_pb.js";
import type { MutationRef, Receipt } from "../../contract/gen/ts/missy/v2/mutation_pb.js";
import {
  CONTACT_STATE_ACTIVE,
  CONTACT_STATE_DELETED,
  decideContactDelete,
  decideContactUpdate,
  type ContactWriteInput,
} from "./contacts";
import { ApiError } from "./errors";
import type { ContactId } from "./ids";
import type { SqlExecutor } from "./migrations";

export interface ContactRow {
  contactId: ContactId;
  name: string;
  email: string;
  title: string;
  revision: number;
  state: ContactState;
  createdAt: string;
  updatedAt: string;
  deletedAt: string | null;
  brandIds: string[];
}

/**
 * WorkspaceDO 借給修改與刪除的最小介面（票 #292）：租戶邊界、讀列與回執格式留在 DO，
 * 這裡只決定寫什麼。呼叫端必須在同一個交易裡執行並存回執。
 */
export interface ContactWritePort {
  readonly sql: SqlExecutor;
  load(contactId: ContactId): ContactRow | null;
  activeByEmail(emailNorm: string): ContactRow | null;
  applied(mutation: MutationRef, revision: number): Receipt;
  conflict(mutation: MutationRef, field: string, serverRevision: number): Receipt;
  result(receipt: Receipt, contact: ContactRow | null, existing: ContactRow | null): string;
}

function existingRow(port: ContactWritePort, contactId: ContactId): ContactRow {
  const row = port.load(contactId);
  if (row === null) throw ApiError.notFound("找不到這個聯絡人");
  return row;
}

export function writeContactUpdate(
  port: ContactWritePort,
  contactId: ContactId,
  mutation: MutationRef,
  value: ContactWriteInput,
): string {
  const current = existingRow(port, contactId);
  const owner = value.email.length === 0 ? null : port.activeByEmail(value.email);
  const decision = decideContactUpdate({ current, baseRevision: mutation.baseRevision, normalized: value, activeEmailOwner: owner });
  if (decision.kind === "stale") {
    return port.result(port.conflict(mutation, decision.field, current.revision), current, null);
  }
  if (decision.kind === "duplicate_email") {
    return port.result(port.conflict(mutation, "email", decision.existing.revision), current, owner);
  }
  port.sql.exec(
    "UPDATE contact SET name = ?, email = ?, email_norm = ?, title = ?, revision = ?, updated_at = ? WHERE contact_id = ?",
    value.name,
    value.email,
    value.email,
    value.title,
    decision.revision,
    new Date().toISOString(),
    contactId,
  );
  port.sql.exec("DELETE FROM contact_brand WHERE contact_id = ?", contactId);
  for (const brandId of value.brandIds) {
    port.sql.exec("INSERT INTO contact_brand (contact_id, brand_id) VALUES (?, ?)", contactId, brandId);
  }
  return port.result(port.applied(mutation, decision.revision), existingRow(port, contactId), null);
}

/** 軟刪除：留 tombstone 擋住晚到的舊修改；active email 部分唯一索引只看 ACTIVE，所以 Email 同時釋放。 */
export function writeContactDelete(port: ContactWritePort, contactId: ContactId, mutation: MutationRef): string {
  const current = existingRow(port, contactId);
  const decision = decideContactDelete({ current, baseRevision: mutation.baseRevision });
  if (decision.kind === "stale") {
    return port.result(port.conflict(mutation, "revision", current.revision), current, null);
  }
  if (decision.kind === "already_deleted") {
    return port.result(port.applied(mutation, current.revision), current, null);
  }
  const now = new Date().toISOString();
  port.sql.exec(
    "UPDATE contact SET state = ?, revision = ?, updated_at = ?, deleted_at = ? WHERE contact_id = ? AND state = ?",
    CONTACT_STATE_DELETED,
    decision.revision,
    now,
    now,
    contactId,
    CONTACT_STATE_ACTIVE,
  );
  return port.result(port.applied(mutation, decision.revision), existingRow(port, contactId), null);
}
