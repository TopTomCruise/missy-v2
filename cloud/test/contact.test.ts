import { env, runInDurableObject } from "cloudflare:test";
import { describe, expect, it, vi } from "vitest";

import {
  BRAND_OTHER,
  BRAND_QINGHE,
  call,
  callRaw,
  makeApp,
  seedFixtureBrand,
  tokenFor,
  uniqueWorkspace,
  workspaceRows,
  type ReceiptJson,
} from "./support";

type App = ReturnType<typeof makeApp>;

interface ContactJson {
  workspaceId: string;
  contactId: string;
  brandIds: string[];
  name: string;
  email: string;
  title?: string;
  revision: string;
  state: string;
  createdAt?: string;
  updatedAt?: string;
  deletedAt?: string;
}

interface ContactMutationResultJson {
  receipt: ReceiptJson;
  contact?: ContactJson;
  existingContact?: ContactJson;
}

interface ContactListJson {
  workspaceId: string;
  contacts?: ContactJson[];
}

const vectors = import.meta.glob("../../contract/vectors/contact-create.json", { eager: true, import: "default" }) as Record<
  string,
  Record<string, unknown>
>;

function vector(): Record<string, unknown> {
  const found = Object.values(vectors)[0];
  if (found === undefined) throw new Error("找不到 contact-create.json 向量");
  return found;
}

const FORBIDDEN_FIELDS = ["phone", "companyPhone", "phoneExtension", "lineName", "company", "taxId"] as const;

function createBody(
  workspace: string,
  clientMutationId: string,
  extra: { readonly brandIds?: readonly string[]; readonly name?: string; readonly email?: string; readonly title?: string } = {},
): Record<string, unknown> {
  return {
    mutation: {
      workspace_id: workspace,
      client_mutation_id: clientMutationId,
      entity_id: workspace,
      base_revision: "0",
    },
    brand_ids: extra.brandIds ?? [BRAND_QINGHE],
    name: extra.name ?? "林玉芬",
    email: extra.email ?? "yufen@example.com",
    title: extra.title ?? "業務經理",
  };
}

async function create(
  app: App,
  token: string,
  workspace: string,
  clientMutationId: string,
  extra: { readonly brandIds?: readonly string[]; readonly name?: string; readonly email?: string; readonly title?: string } = {},
): Promise<{ status: number; body: ContactMutationResultJson }> {
  const result = await call<ContactMutationResultJson>(app, "POST", "/v1/contacts", {
    token,
    json: createBody(workspace, clientMutationId, extra),
  });
  return result;
}

async function list(app: App, token: string): Promise<ContactJson[]> {
  const result = await call<ContactListJson>(app, "GET", "/v1/contacts", { token });
  expect(result.status).toBe(200);
  return result.body.contacts ?? [];
}

describe("聯絡人上雲：建立與查詢（票 #291）", () => {
  it("新增只收品牌、稱呼、Email、職稱：去空白、Email 小寫、品牌排序去重，清單看得到且表沒有本機欄位", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const app = makeApp();
    await seedFixtureBrand(workspace, BRAND_QINGHE);
    await seedFixtureBrand(workspace, BRAND_OTHER);

    const created = await create(app, token, workspace, "cm_contact_basic", {
      brandIds: [BRAND_OTHER, BRAND_QINGHE, BRAND_OTHER],
      name: " 林玉芬 ",
      email: "YuFen@Example.com",
      title: " 業務經理 ",
    });
    expect(created.status).toBe(201);
    expect(created.body.receipt.status).toBe("RECEIPT_STATUS_APPLIED");
    expect(created.body.receipt.revision).toBe("1");
    expect(created.body.receipt.mutation.clientMutationId).toBe("cm_contact_basic");
    const contact = created.body.contact;
    expect(contact).toBeDefined();
    expect(contact?.workspaceId).toBe(workspace);
    expect(contact?.contactId).toMatch(/^contact_[A-Za-z0-9_-]+$/);
    expect(contact?.brandIds).toEqual([BRAND_OTHER, BRAND_QINGHE]);
    expect(contact?.name).toBe("林玉芬");
    expect(contact?.email).toBe("yufen@example.com");
    expect(contact?.title).toBe("業務經理");
    expect(contact?.revision).toBe("1");
    expect(contact?.state).toBe("CONTACT_STATE_ACTIVE");
    expect(contact?.createdAt).toBeDefined();
    expect(contact?.updatedAt).toBe(contact?.createdAt);
    expect(contact?.deletedAt).toBeUndefined();
    expect(Object.keys(contact ?? {}).sort()).toEqual([
      "brandIds",
      "contactId",
      "createdAt",
      "email",
      "name",
      "revision",
      "state",
      "title",
      "updatedAt",
      "workspaceId",
    ]);
    for (const field of FORBIDDEN_FIELDS) expect(JSON.stringify(created.body)).not.toContain(`"${field}"`);

    const listed = await list(app, token);
    expect(listed).toEqual([contact]);

    // 遷移 V17 的實際欄位白名單：DO SQLite 沒有電話、LINE、公司、統編欄位。
    const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(workspace));
    const schema = await runInDurableObject(stub, (_instance, state) => {
      const columns = (state.storage.sql
        .exec("SELECT name FROM pragma_table_info(?) ORDER BY cid", "contact")
        .toArray() as { name: string }[]).map((row) => row.name);
      const brandColumns = (state.storage.sql
        .exec("SELECT name FROM pragma_table_info(?) ORDER BY cid", "contact_brand")
        .toArray() as { name: string }[]).map((row) => row.name);
      const indexes = (state.storage.sql
        .exec("SELECT name, sql FROM sqlite_master WHERE type = 'index' AND tbl_name = 'contact'")
        .toArray() as { name: string; sql: string | null }[]);
      return { columns, brandColumns, indexes };
    });
    expect(schema.columns.sort()).toEqual([
      "contact_id",
      "created_at",
      "deleted_at",
      "email",
      "email_norm",
      "name",
      "revision",
      "state",
      "title",
      "updated_at",
    ]);
    expect(schema.brandColumns.sort()).toEqual(["brand_id", "contact_id"]);
    const activeEmailIndex = schema.indexes.find((index) => index.name === "contact_active_email");
    expect(activeEmailIndex?.sql).toContain("UNIQUE");
    expect(activeEmailIndex?.sql).toContain("WHERE state = 1 AND email_norm <> ''");
  });

  it("同名不同 Email 或皆無 Email 都可各自建立，互不覆蓋；標題可空", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const app = makeApp();
    await seedFixtureBrand(workspace, BRAND_QINGHE);

    const a = await create(app, token, workspace, "cm_same_name_a", { name: "王小明", email: "ming.a@example.com", title: "" });
    const b = await create(app, token, workspace, "cm_same_name_b", { name: "王小明", email: "ming.b@example.com", title: "" });
    const c = await create(app, token, workspace, "cm_same_name_c", { name: "王小明", email: "", title: "" });
    const d = await create(app, token, workspace, "cm_same_name_d", { name: "王小明", email: "", title: "" });
    expect([a.status, b.status, c.status, d.status]).toEqual([201, 201, 201, 201]);
    const ids = [a, b, c, d].map((result) => result.body.contact?.contactId);
    expect(new Set(ids).size).toBe(4);
    expect(a.body.contact?.email).toBe("ming.a@example.com");
    expect(b.body.contact?.email).toBe("ming.b@example.com");
    expect(c.body.contact?.email ?? "").toBe("");
    expect(d.body.contact?.email ?? "").toBe("");
    expect((await list(app, token)).map((contact) => contact.contactId)).toEqual(ids);
  });

  it("空白、過長、控制字元、Email 格式、品牌範圍與版本契約都擋下，資料庫不寫入", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const app = makeApp();
    await seedFixtureBrand(workspace, BRAND_QINGHE);
    const before = await workspaceRows(workspace);

    const cases: readonly { readonly label: string; readonly body: Record<string, unknown>; readonly status: number }[] = [
      { label: "name 與 email 都空（只有 title）", body: createBody(workspace, "cm_bad_1", { name: " ", email: "", title: "經理" }), status: 400 },
      { label: "name 超過 80 字", body: createBody(workspace, "cm_bad_2", { name: "林".repeat(81) }), status: 400 },
      { label: "name 控制字元", body: createBody(workspace, "cm_bad_3", { name: "林\n玉芬" }), status: 400 },
      { label: "title 超過 40 字", body: createBody(workspace, "cm_bad_4", { title: "經".repeat(41) }), status: 400 },
      { label: "title 控制字元", body: createBody(workspace, "cm_bad_5", { title: "業務\t經理" }), status: 400 },
      { label: "Email 格式不對", body: createBody(workspace, "cm_bad_6", { email: "a@bad" }), status: 400 },
      { label: "Email 網域連續點", body: createBody(workspace, "cm_bad_7", { email: "a@example..com" }), status: 400 },
      { label: "沒有品牌", body: createBody(workspace, "cm_bad_8", { brandIds: [] }), status: 400 },
      { label: "品牌超過 50 個", body: createBody(workspace, "cm_bad_9", { brandIds: Array.from({ length: 51 }, (_, i) => `brand_x_${i}`) }), status: 400 },
      { label: "base_revision 不是 0", body: { ...createBody(workspace, "cm_bad_10"), mutation: { ...(createBody(workspace, "cm_bad_10").mutation as Record<string, unknown>), base_revision: "1" } }, status: 400 },
      { label: "entity_id 不是 workspace", body: { ...createBody(workspace, "cm_bad_11"), mutation: { ...(createBody(workspace, "cm_bad_11").mutation as Record<string, unknown>), entity_id: "ws_other" } }, status: 400 },
    ];
    for (const entry of cases) {
      const result = await call<{ error?: { code?: string } }>(app, "POST", "/v1/contacts", { token, json: entry.body });
      expect(result.status, entry.label).toBe(entry.status);
    }
    expect(await workspaceRows(workspace)).toBe(before);
    expect(await list(app, token)).toEqual([]);
  });

  it("未知或別帳號的品牌回 404，不透露存在也不憑空建品牌；另一帳號看不到別人的聯絡人", async () => {
    const workspaceA = uniqueWorkspace("ws_contact_a");
    const workspaceB = uniqueWorkspace("ws_contact_b");
    const tokenA = await tokenFor(workspaceA);
    const tokenB = await tokenFor(workspaceB);
    const app = makeApp();
    await seedFixtureBrand(workspaceA, BRAND_QINGHE);
    await seedFixtureBrand(workspaceB, BRAND_OTHER);

    const ghost = await create(app, tokenA, workspaceA, "cm_ghost_brand", { brandIds: ["brand_ghost"] });
    expect(ghost.status).toBe(404);
    expect(ghost.body).toMatchObject({ error: { code: "not_found" } });

    // B 用 A 的品牌 id：在 B 自己的 DO 裡找不到，回 404。
    const foreign = await create(app, tokenB, workspaceB, "cm_foreign_brand", { brandIds: [BRAND_QINGHE] });
    expect(foreign.status).toBe(404);
    expect(await list(app, tokenA)).toEqual([]);
    expect(await list(app, tokenB)).toEqual([]);

    const a = await create(app, tokenA, workspaceA, "cm_a_contact", { email: "same@example.com" });
    const b = await create(app, tokenB, workspaceB, "cm_b_contact", { brandIds: [BRAND_OTHER], email: "same@example.com" });
    expect(a.status).toBe(201);
    expect(b.status).toBe(201);
    expect(b.body.contact?.brandIds).toEqual([BRAND_OTHER]);
    expect((await list(app, tokenA)).map((contact) => contact.contactId)).toEqual([a.body.contact?.contactId]);
    expect((await list(app, tokenB)).map((contact) => contact.contactId)).toEqual([b.body.contact?.contactId]);
  });

  it("同一個 client_mutation_id 重送回原封不動的結果：201 只有第一次，版本只加一次、不建第二筆", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const app = makeApp();
    await seedFixtureBrand(workspace, BRAND_QINGHE);
    const body = createBody(workspace, "cm_contact_replay");

    const first = await call<ContactMutationResultJson>(app, "POST", "/v1/contacts", { token, json: body });
    const replay = await call<ContactMutationResultJson>(app, "POST", "/v1/contacts", { token, json: body });
    expect(first.status).toBe(201);
    expect(replay.status).toBe(200);
    expect(replay.body).toEqual(first.body);
    expect((await list(app, token)).length).toBe(1);

    // 同一個 id 換內容重送：仍回原本那一筆，不偷偷套用新內容。
    const changed = await call<ContactMutationResultJson>(app, "POST", "/v1/contacts", {
      token,
      json: createBody(workspace, "cm_contact_replay", { name: "改過的名字", email: "changed@example.com" }),
    });
    expect(changed.status).toBe(200);
    expect(changed.body).toEqual(first.body);
    expect((await list(app, token)).map((contact) => contact.name)).toEqual(["林玉芬"]);
  });

  it("同一個 client_mutation_id 跨端點重用回 409，兩邊資料都不動", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const app = makeApp();
    await seedFixtureBrand(workspace, BRAND_QINGHE);
    const created = await call<ContactMutationResultJson>(app, "POST", "/v1/contacts", {
      token,
      json: createBody(workspace, "cm_shared_id"),
    });
    expect(created.status).toBe(201);
    const before = await workspaceRows(workspace);

    const crossEndpoint = await call<{ error?: { code?: string } }>(app, "POST", "/v1/brands", {
      token,
      json: { request_id: "cm_shared_id", display_name: "偷用同一個 id" },
    });
    expect(crossEndpoint.status).toBe(409);
    expect(crossEndpoint.body.error?.code).toBe("conflict");
    expect(await workspaceRows(workspace)).toBe(before);

    // 反過來：品牌先用的 request_id 也不能拿來當聯絡人的 client_mutation_id。
    const brand = await call<{ brandId: string }>(app, "POST", "/v1/brands", { token, json: { request_id: "brand_req_shared", display_name: "晴禾" } });
    expect(brand.status).toBe(201);
    const contactReuse = await call<{ error?: { code?: string } }>(app, "POST", "/v1/contacts", {
      token,
      json: createBody(workspace, "brand_req_shared"),
    });
    expect(contactReuse.status).toBe(409);
    expect((await list(app, token)).map((contact) => contact.contactId)).toEqual([created.body.contact?.contactId]);
  });

  it("同一個活躍 Email 不分大小寫重複回 CONFLICT(email) 附 existing_contact：不覆蓋、不合併、不建第二筆", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const app = makeApp();
    await seedFixtureBrand(workspace, BRAND_QINGHE);
    await seedFixtureBrand(workspace, BRAND_OTHER);
    const first = await create(app, token, workspace, "cm_email_owner", {
      brandIds: [BRAND_QINGHE],
      name: "林玉芬",
      email: "owner@example.com",
      title: "業務經理",
    });
    expect(first.status).toBe(201);
    const duplicateBody = createBody(workspace, "cm_email_dup", {
      brandIds: [BRAND_OTHER],
      name: "另一位",
      email: "OWNER@Example.COM",
      title: "經理",
    });
    const duplicate = await call<ContactMutationResultJson>(app, "POST", "/v1/contacts", { token, json: duplicateBody });
    expect(duplicate.status).toBe(200);
    expect(duplicate.body.receipt.status).toBe("RECEIPT_STATUS_CONFLICT");
    expect(duplicate.body.receipt.conflicts[0]?.field).toBe("email");
    expect(duplicate.body.receipt.conflicts[0]?.serverRevision).toBe("1");
    expect(duplicate.body.contact).toBeUndefined();
    expect(duplicate.body.existingContact).toEqual(first.body.contact);
    expect(await list(app, token)).toEqual([first.body.contact]);

    // 同一個衝突請求重送：回原封不動的衝突結果，不重新判斷、不建第二筆。
    const replay = await call<ContactMutationResultJson>(app, "POST", "/v1/contacts", { token, json: duplicateBody });
    expect(replay.status).toBe(200);
    expect(replay.body).toEqual(duplicate.body);
    expect(await list(app, token)).toHaveLength(1);
  });

  it("原始 JSON 夾帶電話、LINE、公司、統編：回應、清單、DO SQLite 與日誌都零出現", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const app = makeApp();
    await seedFixtureBrand(workspace, BRAND_QINGHE);
    const sentinels = {
      phone: "PHONE_SENTINEL_0912345678",
      companyPhone: "PHONE_SENTINEL_0287654321",
      phoneExtension: "PHONE_SENTINEL_888",
      lineName: "LINE_SENTINEL_PRIVATE",
      company: "COMPANY_SENTINEL_PRIVATE",
      taxId: "TAX_SENTINEL_12345678",
    };
    const logs: string[] = [];
    const spy = vi.spyOn(console, "log").mockImplementation((...args: unknown[]) => {
      logs.push(args.map((arg) => String(arg)).join(" "));
    });
    try {
      const response = await callRaw(app, "POST", "/v1/contacts", {
        token,
        json: { ...createBody(workspace, "cm_contact_abuse"), ...sentinels },
      });
      expect(response.status).toBe(201);
      const listRaw = await callRaw(app, "GET", "/v1/contacts", { token });
      expect(listRaw.status).toBe(200);
      const rows = await workspaceRows(workspace);
      const allLogs = logs.join("\n");
      for (const value of Object.values(sentinels)) {
        expect(response.text).not.toContain(value);
        expect(listRaw.text).not.toContain(value);
        expect(rows).not.toContain(value);
        expect(allLogs).not.toContain(value);
      }
      // 日誌也不記姓名、Email、職稱。
      for (const value of ["林玉芬", "yufen@example.com", "業務經理"]) {
        expect(allLogs).not.toContain(value);
      }
    } finally {
      spy.mockRestore();
    }
  });

  it("已撤銷的登入打新端點 401，不寫入任何一列", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const app = makeApp();
    expect((await call(app, "POST", "/v1/session/logout-all", { token })).status).toBe(204);
    const before = await workspaceRows(workspace);
    const post = await call(app, "POST", "/v1/contacts", { token, json: createBody(workspace, "cm_revoked") });
    const get = await call(app, "GET", "/v1/contacts", { token });
    expect(post.status).toBe(401);
    expect(get.status).toBe(401);
    expect(await workspaceRows(workspace)).toBe(before);
  });

  it("contract 向量雙端重放：新增、重放、Email 重複衝突與清單一致", async () => {
    const data = vector();
    const expectData = data["expect"] as Record<string, unknown>;
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const app = makeApp();
    await seedFixtureBrand(workspace, BRAND_QINGHE);
    await seedFixtureBrand(workspace, BRAND_OTHER);
    const request = data["request"] as Record<string, unknown>;
    const mutation = request["mutation"] as Record<string, unknown>;
    const payload = {
      ...request,
      mutation: { ...mutation, workspace_id: workspace, entity_id: workspace },
      brand_ids: [BRAND_OTHER, BRAND_QINGHE, BRAND_OTHER],
    };
    const first = await call<ContactMutationResultJson>(app, "POST", "/v1/contacts", { token, json: payload });
    expect(first.status).toBe(201);
    expect(first.body.receipt.status).toBe("RECEIPT_STATUS_APPLIED");
    expect(first.body.receipt.revision).toBe("1");
    expect(first.body.contact?.name).toBe(expectData["name_trimmed"]);
    expect(first.body.contact?.email).toBe(expectData["email_lowercased"]);
    expect(first.body.contact?.title).toBe(expectData["title_trimmed"]);
    expect(first.body.contact?.brandIds).toEqual([BRAND_OTHER, BRAND_QINGHE]);
    expect(Object.keys(first.body.contact ?? {}).sort()).toEqual((expectData["contact_fields"] as string[]).slice().sort());

    const replay = await call<ContactMutationResultJson>(app, "POST", "/v1/contacts", { token, json: payload });
    expect(replay.status).toBe(200);
    expect(replay.body).toEqual(first.body);

    const duplicate = data["duplicate_email_request"] as Record<string, unknown>;
    const dupPayload = {
      ...duplicate,
      mutation: { ...(duplicate["mutation"] as Record<string, unknown>), workspace_id: workspace, entity_id: workspace },
      brand_ids: [BRAND_QINGHE],
    };
    const conflict = await call<ContactMutationResultJson>(app, "POST", "/v1/contacts", { token, json: dupPayload });
    expect(conflict.status).toBe(200);
    expect(conflict.body.receipt.status).toBe("RECEIPT_STATUS_CONFLICT");
    expect(conflict.body.receipt.conflicts[0]?.field).toBe(expectData["duplicate_email_conflict_field"]);
    expect(conflict.body.contact).toBeUndefined();
    expect(conflict.body.existingContact).toEqual(first.body.contact);

    const listed = await call<ContactListJson>(app, "GET", "/v1/contacts", { token });
    expect(listed.body.workspaceId).toBe(workspace);
    expect(listed.body.contacts).toEqual([first.body.contact]);
    for (const field of expectData["forbidden_fields"] as string[]) {
      expect(JSON.stringify(listed.body)).not.toContain(`"${field}"`);
    }
  });

  it("GET 清單只含活躍聯絡人，已軟刪除的 tombstone 不出現", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const app = makeApp();
    await seedFixtureBrand(workspace, BRAND_QINGHE);
    const first = await create(app, token, workspace, "cm_keep_active", { email: "active@example.com" });
    const second = await create(app, token, workspace, "cm_tombstone", { email: "gone@example.com" });
    expect(second.status).toBe(201);
    const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(workspace));
    await runInDurableObject(stub, (_instance, state) => {
      state.storage.sql.exec(
        "UPDATE contact SET state = 2, deleted_at = ? WHERE contact_id = ?",
        new Date().toISOString(),
        second.body.contact?.contactId ?? "",
      );
    });
    const listed = await list(app, token);
    expect(listed.map((contact) => contact.contactId)).toEqual([first.body.contact?.contactId]);
  });
});
