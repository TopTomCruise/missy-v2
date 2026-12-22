import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { dirname, join } from "node:path";
import test from "node:test";
import { fileURLToPath } from "node:url";

import { create, equals, fromJson, toJson, type JsonValue } from "@bufbuild/protobuf";

import {
  ContactListSchema,
  ContactMutationResultSchema,
  ContactSchema,
  ContactState,
  ContactStateSchema,
  CreateContactSchema,
  DeleteContactSchema,
  UpdateContactSchema,
} from "../gen/ts/missy/v2/contact_pb.js";

/**
 * 電話不上雲第一層（契約白名單）：雲端與手機之間看得到的欄位只有這一份。
 * 任何人在 contact.proto 多加一個欄位，這條就會紅，逼人回來審過隱私規格。
 * 2026-12-22 Tom 決定職稱（title）也上雲，其餘本機欄位仍不在白名單裡。
 */
function fieldNames(schema: { fields: readonly { name: string }[] }): string[] {
  return schema.fields.map((field) => field.name).sort();
}

test("聯絡人契約的欄位集合完全等於白名單：沒有電話、LINE、公司、統編或名片", () => {
  assert.deepEqual(fieldNames(ContactSchema), [
    "brand_ids",
    "contact_id",
    "created_at",
    "deleted_at",
    "email",
    "name",
    "revision",
    "state",
    "title",
    "updated_at",
    "workspace_id",
  ]);
  assert.deepEqual(fieldNames(CreateContactSchema), ["brand_ids", "email", "mutation", "name", "title"]);
  assert.deepEqual(fieldNames(UpdateContactSchema), ["brand_ids", "email", "mutation", "name", "title"]);
  assert.deepEqual(fieldNames(DeleteContactSchema), ["mutation"]);
  assert.deepEqual(fieldNames(ContactListSchema), ["contacts", "workspace_id"]);
  assert.deepEqual(fieldNames(ContactMutationResultSchema), ["contact", "existing_contact", "receipt"]);

  const forbidden = ["phone", "company_phone", "phone_extension", "line_name", "company", "tax_id"];
  for (const schema of [ContactSchema, CreateContactSchema, UpdateContactSchema, DeleteContactSchema, ContactListSchema, ContactMutationResultSchema]) {
    const names = fieldNames(schema);
    for (const word of forbidden) assert.equal(names.includes(word), false, `${schema.typeName} 不得有 ${word}`);
  }

  // 原始 proto 欄位宣告也不得偷加（註解提到「電話」不算，只掃欄位宣告行）。
  const root = join(dirname(fileURLToPath(import.meta.url)), "..", "..");
  const proto = readFileSync(join(root, "proto", "missy", "v2", "contact.proto"), "utf8");
  assert.equal(/^\s*(?:repeated\s+)?(?:string|int64|int32|bool|bytes)\s+(?:phone|company_phone|phone_extension|line_name|company|tax_id)\b/m.test(proto), false);
});

test("聯絡人新增向量：只送三個雲端欄位，未知的本機欄位被忽略且不進輸出", () => {
  const root = join(dirname(fileURLToPath(import.meta.url)), "..", "..");
  const vector = JSON.parse(
    readFileSync(join(root, "vectors", "contact-create.json"), "utf8"),
  ) as Record<string, Record<string, unknown> | unknown[] | string>;
  const expect = vector["expect"] as Record<string, unknown>;
  const requestJson = vector["request"] as Record<string, unknown>;

  const request = fromJson(CreateContactSchema, requestJson as JsonValue);
  assert.deepEqual(
    Object.keys(toJson(CreateContactSchema, request) as Record<string, unknown>).sort(),
    (expect["request_fields"] as string[]).slice().sort(),
  );
  assert.equal(request.name, " 林玉芬 ");
  assert.equal(request.email, "YuFen@Example.com");
  assert.equal(request.mutation?.workspaceId, "ws_qinghe");
  assert.equal(request.mutation?.entityId, "ws_qinghe");
  assert.equal(request.mutation?.baseRevision, 0n);

  // 舊/惡意手機多帶 phone 等本機欄位：parse 時被忽略，來回序列化也不會冒出來。
  const withLocal = {
    ...requestJson,
    phone: "0912345678",
    companyPhone: "0287654321",
    phoneExtension: "888",
    lineName: "PRIVATE_LINE",
    company: "PRIVATE_COMPANY",
    taxId: "12345678",
  };
  const parsed = fromJson(CreateContactSchema, withLocal as JsonValue, { ignoreUnknownFields: true });
  assert.ok(equals(CreateContactSchema, request, parsed));
  const written = JSON.stringify(toJson(CreateContactSchema, parsed));
  for (const field of expect["forbidden_fields"] as string[]) {
    assert.equal(written.includes(field), false, `CreateContact 序列化不得帶 ${field}`);
  }

  const result = fromJson(ContactMutationResultSchema, vector["result"] as JsonValue);
  const contact = result.contact;
  assert.ok(contact);
  assert.equal(result.receipt?.status, 1);
  assert.equal(result.receipt?.revision, 1n);
  assert.equal(contact.workspaceId, "ws_qinghe");
  assert.match(contact.contactId, /^contact_[A-Za-z0-9_-]+$/);
  assert.deepEqual(contact.brandIds, ["brand_qinghe", "brand_shanwu"]);
  assert.equal(contact.name, expect["name_trimmed"]);
  assert.equal(contact.email, expect["email_lowercased"]);
  assert.equal(contact.title, expect["title_trimmed"]);
  assert.equal(contact.revision, 1n);
  assert.equal(contact.state, ContactState.ACTIVE);
  assert.deepEqual(
    Object.keys(toJson(ContactSchema, contact) as Record<string, unknown>).sort(),
    (expect["contact_fields"] as string[]).slice().sort(),
  );

  const conflict = fromJson(ContactMutationResultSchema, vector["duplicate_email_result"] as JsonValue);
  assert.equal(conflict.receipt?.status, 2);
  assert.equal(conflict.receipt?.conflicts[0]?.field, expect["duplicate_email_conflict_field"]);
  assert.equal(conflict.contact, undefined);
  assert.equal(conflict.existingContact?.contactId, contact.contactId);

  const list = fromJson(ContactListSchema, vector["contact_list"] as JsonValue);
  assert.equal(list.contacts.length, 1);
  assert.equal(list.contacts[0]?.email, "yufen@example.com");

  assert.equal(ContactState.ACTIVE, expect["contact_state_active"]);
  assert.equal(ContactState.DELETED, expect["contact_state_deleted"]);
  assert.deepEqual(
    ContactStateSchema.values.filter((value) => value.number !== 0).map((value) => value.name).sort(),
    ["CONTACT_STATE_ACTIVE", "CONTACT_STATE_DELETED"],
  );
  // 空 Contact 序列化也不帶任何本機欄位（白名單外的東西不存在）。
  assert.deepEqual(Object.keys(toJson(ContactSchema, create(ContactSchema, {})) as Record<string, unknown>), []);
});

test("聯絡人修改與刪除向量：請求只有雲端欄位，衝突回雲端目前內容", () => {
  const root = join(dirname(fileURLToPath(import.meta.url)), "..", "..");
  const vector = JSON.parse(readFileSync(join(root, "vectors", "contact-sync-conflict.json"), "utf8")) as Record<string, unknown>;
  const expect = vector["expect"] as Record<string, string[]>;

  const update = fromJson(UpdateContactSchema, vector["update_request"] as JsonValue);
  assert.deepEqual(Object.keys(toJson(UpdateContactSchema, update) as Record<string, unknown>).sort(), expect["update_request_fields"]);
  assert.equal(update.mutation?.baseRevision, 1n);
  const remove = fromJson(DeleteContactSchema, vector["delete_request"] as JsonValue);
  assert.deepEqual(Object.keys(toJson(DeleteContactSchema, remove) as Record<string, unknown>).sort(), expect["delete_request_fields"]);

  const applied = fromJson(ContactMutationResultSchema, vector["update_result"] as JsonValue);
  const stale = fromJson(ContactMutationResultSchema, vector["stale_result"] as JsonValue);
  assert.equal(stale.receipt?.conflicts[0]?.field, "revision");
  assert.equal(stale.contact?.revision, applied.contact?.revision);
  const gone = fromJson(ContactMutationResultSchema, vector["deleted_result"] as JsonValue);
  assert.equal(gone.receipt?.conflicts[0]?.field, "state");
  assert.equal(gone.contact?.state, ContactState.DELETED);
  assert.ok(fromJson(ContactMutationResultSchema, vector["delete_result"] as JsonValue).contact?.deletedAt);
});
