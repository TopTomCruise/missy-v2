package com.toptomcruise.missy.v2.data.contact

import com.toptomcruise.missy.v2.data.dropDealStageColumns
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.google.protobuf.Message
import com.toptomcruise.missy.v2.ContactList
import com.toptomcruise.missy.v2.ContactMutationResult
import com.toptomcruise.missy.v2.ContactState
import com.toptomcruise.missy.v2.CreateContact
import com.toptomcruise.missy.v2.DeleteContact
import com.toptomcruise.missy.v2.Receipt
import com.toptomcruise.missy.v2.ReceiptStatus
import com.toptomcruise.missy.v2.UpdateContact
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.db.MissyDatabase
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.draft.timestampFromEpochMillis
import com.toptomcruise.missy.v2.data.net.ApiClient
import com.toptomcruise.missy.v2.data.net.DeviceIdProvider
import com.toptomcruise.missy.v2.data.net.ProtoJson
import com.toptomcruise.missy.v2.data.net.TokenProvider
import com.toptomcruise.missy.v2.data.testDatabase
import com.toptomcruise.missy.v2.data.testVault
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.time.ZoneId

/**
 * 電話不上雲第三層（手機 Wire Bytes 哨兵）＋手機 migration＋契約向量重放。
 * 哨兵值故意不是合法電話格式，任何漏進請求本文的字串都會被原始位元組掃到。
 */
class ContactCloudPrivacyTest {
    private val forbiddenSentinels = listOf(
        "PHONE_SENTINEL_0912345678",
        "COMPANY_PHONE_SENTINEL_0287654321",
        "EXT_SENTINEL_888",
        "LINE_SENTINEL_ALPHA",
        "COMPANY_SENTINEL_BETA",
        "TAX_SENTINEL_12345678",
    )

    private fun sentinelContact(): Contact = Contact(
        id = "ct_sentinel",
        name = "林玉芬",
        brandIds = listOf("brand_shanwu", "brand_qinghe"),
        phone = "PHONE_SENTINEL_0912345678",
        companyPhone = "COMPANY_PHONE_SENTINEL_0287654321",
        phoneExtension = "EXT_SENTINEL_888",
        lineName = "LINE_SENTINEL_ALPHA",
        email = "YuFen@Example.com",
        company = "COMPANY_SENTINEL_BETA",
        title = " 業務經理 ",
        taxId = "TAX_SENTINEL_12345678",
    )

    @Test
    fun `Contact toCloudPayload 只帶品牌姓名Email職稱，原始 HTTP 位元組零電話哨兵`() {
        val contact = sentinelContact()
        val request = contact.toCloudPayload("ws_test", "cm_contact_wire")
        val written = ProtoJson.write(request)
        val json = JSONObject(written)
        assertEquals(
            setOf("mutation", "brandIds", "name", "email", "title"),
            json.keys().asSequence().toSet(),
        )
        assertEquals(listOf("brand_qinghe", "brand_shanwu"), (0 until json.getJSONArray("brandIds").length()).map { json.getJSONArray("brandIds").getString(it) })
        assertEquals("林玉芬", json.getString("name"))
        assertEquals("yufen@example.com", json.getString("email"))
        assertEquals("業務經理", json.getString("title"))
        assertEquals("ws_test", json.getJSONObject("mutation").getString("workspaceId"))
        assertEquals("ws_test", json.getJSONObject("mutation").getString("entityId"))
        assertEquals("cm_contact_wire", json.getJSONObject("mutation").getString("clientMutationId"))
        assertEquals(0L, json.getJSONObject("mutation").optLong("baseRevision", 0L))
        for (sentinel in forbiddenSentinels) {
            assertFalse(written.contains(sentinel), "轉換後的請求本文不得出現 $sentinel")
        }
        for (field in listOf("phone", "companyPhone", "phoneExtension", "lineName", "company", "taxId")) {
            assertFalse(json.keys().asSequence().toSet().contains(field), "請求不得有 $field")
        }

        val server = MockWebServer()
        server.start()
        try {
            val cloudContact = com.toptomcruise.missy.v2.Contact.newBuilder()
                .setWorkspaceId("ws_test")
                .setContactId("contact_wire_1")
                .addAllBrandIds(listOf("brand_qinghe", "brand_shanwu"))
                .setName("林玉芬")
                .setEmail("yufen@example.com")
                .setTitle("業務經理")
                .setRevision(1)
                .setState(ContactState.CONTACT_STATE_ACTIVE)
                .setCreatedAt(timestampFromEpochMillis(1))
                .setUpdatedAt(timestampFromEpochMillis(1))
                .build()
            val result = ContactMutationResult.newBuilder()
                .setReceipt(
                    Receipt.newBuilder()
                        .setWorkspaceId("ws_test")
                        .setMutation(request.mutation)
                        .setStatus(ReceiptStatus.RECEIPT_STATUS_APPLIED)
                        .setRevision(1)
                        .setAppliedAt(timestampFromEpochMillis(1)),
                )
                .setContact(cloudContact)
                .build()
            server.enqueue(MockResponse().setResponseCode(201).setBody(ProtoJson.write(result)).setHeader("content-type", "application/json"))
            val api = ApiClient(
                baseUrl = server.url("/").toString(),
                tokens = TokenProvider { "token_wire" },
                deviceId = DeviceIdProvider { "device_wire" },
            )
            val response = runBlocking { api.createContact(request) }
            assertEquals("contact_wire_1", response.contact.contactId)
            val recorded = server.takeRequest()
            assertEquals("POST", recorded.method)
            assertEquals("/v1/contacts", recorded.path)
            assertEquals("Bearer token_wire", recorded.getHeader("authorization"))
            val rawBody = recorded.body.readUtf8()
            val rawJson = JSONObject(rawBody)
            assertEquals(setOf("mutation", "brandIds", "name", "email", "title"), rawJson.keys().asSequence().toSet())
            for (sentinel in forbiddenSentinels) {
                assertFalse(rawBody.contains(sentinel), "HTTP request body 原始位元組不得出現 $sentinel")
            }
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `修改與刪除的請求只帶雲端欄位與 mutation，原始 HTTP 位元組零電話哨兵`() {
        val contact = sentinelContact().copy(cloudContactId = "contact_wire_1", cloudRevision = 3)
        val server = MockWebServer()
        server.start()
        try {
            repeat(2) { server.enqueue(MockResponse().setResponseCode(200).setBody("{}").setHeader("content-type", "application/json")) }
            val api = ApiClient(
                baseUrl = server.url("/").toString(),
                tokens = TokenProvider { "token_wire" },
                deviceId = DeviceIdProvider { "device_wire" },
            )
            runBlocking {
                api.updateContact(contact.toUpdatePayload("ws_test", "cm_contact_chg_wire", 3))
                api.deleteContact(contactDeletePayload("ws_test", "cm_contact_del_wire", "contact_wire_1", 3))
            }
            val edit = server.takeRequest()
            val delete = server.takeRequest()
            assertEquals("/v1/contacts/contact_wire_1/edits", edit.path)
            assertEquals("/v1/contacts/contact_wire_1/delete", delete.path)
            val editBody = edit.body.readUtf8()
            val deleteBody = delete.body.readUtf8()
            assertEquals(setOf("mutation", "brandIds", "name", "email", "title"), JSONObject(editBody).keys().asSequence().toSet())
            assertEquals(setOf("mutation"), JSONObject(deleteBody).keys().asSequence().toSet())
            for (sentinel in forbiddenSentinels) {
                assertFalse(editBody.contains(sentinel), "修改本文不得出現 $sentinel")
                assertFalse(deleteBody.contains(sentinel), "刪除本文不得出現 $sentinel")
            }
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `contract 向量雙端重放：修改刪除的欄位白名單與版本衝突回應手機解得開`() {
        val dir = File(System.getProperty("missy.contractVectors") ?: error("少了 missy.contractVectors"))
        val vector = JSONObject(File(dir, "contact-sync-conflict.json").readText())
        val update = parseOf<UpdateContact>(vector.getJSONObject("update_request"))
        assertEquals(setOf("mutation", "brandIds", "name", "email", "title"), JSONObject(ProtoJson.write(update)).keys().asSequence().toSet())
        val delete = parseOf<DeleteContact>(vector.getJSONObject("delete_request"))
        assertEquals(setOf("mutation"), JSONObject(ProtoJson.write(delete)).keys().asSequence().toSet())

        val stale = parseOf<ContactMutationResult>(vector.getJSONObject("stale_result"))
        assertEquals(ReceiptStatus.RECEIPT_STATUS_CONFLICT, stale.receipt.status)
        assertEquals("revision", stale.receipt.conflictsList.single().field)
        assertEquals(ContactState.CONTACT_STATE_ACTIVE, stale.contact.state)
        val gone = parseOf<ContactMutationResult>(vector.getJSONObject("deleted_result"))
        assertEquals("state", gone.receipt.conflictsList.single().field)
        assertEquals(ContactState.CONTACT_STATE_DELETED, gone.contact.state)
        assertEquals(ReceiptStatus.RECEIPT_STATUS_APPLIED, parseOf<ContactMutationResult>(vector.getJSONObject("delete_result")).receipt.status)
    }

    @Test
    fun `只有電話沒有姓名與 Email 的聯絡人直接寫本機，0 次雲端請求`() {
        val vault = testVault()
        val api = FakeCloudApi()
        val coordinator = ContactSyncCoordinator(vault, api, "ws_test", { true })
        val draft = ContactDraft(
            name = "",
            brandIds = listOf("brand_a"),
            phone = "PHONE_SENTINEL_0912345678",
            lineName = "LINE_SENTINEL_ALPHA",
            origin = ContactOrigin.PHONE_REMEMBER,
        )
        val outcome = runBlocking { coordinator.createContact(draft, "cm_local_only", vault::createContact) }
        assertTrue(outcome is ContactCreateOutcome.Saved, "純本機聯絡人應直接存好：$outcome")
        val saved = vault.allContacts().single()
        assertNull(saved.cloudContactId, "沒有上雲就沒有 cloud_contact_id")
        assertEquals("PHONE_SENTINEL_0912345678", saved.phone)
        assertTrue(api.contactCreateCalls.isEmpty(), "不上雲就不打任何聯絡人端點")
        assertEquals(0, api.contactListCalls)
    }

    @Test
    fun `第 12 版手機資料庫升級到第 13 版只補三欄與唯一索引，舊聯絡人電話不動`() {
        Class.forName("org.sqlite.JDBC")
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            MissyDatabase.Schema.create(driver).value
            // 倒回第 12 版：contact 沒有三個雲端欄位與雲端 id 唯一索引。
            driver.execute(null, "DROP INDEX contact_cloud_contact_id", 0)
            driver.execute(null, "DROP TABLE contact", 0)
            driver.execute(
                null,
                """CREATE TABLE contact (
                  contact_id TEXT NOT NULL PRIMARY KEY,
                  name TEXT NOT NULL,
                  phone TEXT,
                  company_phone TEXT,
                  phone_extension TEXT,
                  line_name TEXT,
                  email TEXT,
                  company TEXT,
                  title TEXT,
                  tax_id TEXT
                )""",
                0,
            )
            driver.execute(
                null,
                """INSERT INTO contact(contact_id, name, phone, company_phone, phone_extension, line_name, email, company, title, tax_id)
                   VALUES ('ct_old', '舊聯絡人', '0912-345-678', '02-2345-6789', '101', 'old-line', 'old@example.com',
                           '山霧設計', '經理', '12345678')""",
                0,
            )
            driver.dropDealStageColumns()
            driver.execute(null, "PRAGMA user_version = 12", 0)
            MissyDatabase.Schema.migrate(driver, 12, MissyDatabase.Schema.version).value

            val columns = driver.executeQuery(
                identifier = null,
                sql = "SELECT name FROM pragma_table_info(?) ORDER BY cid",
                mapper = { cursor -> QueryResult.Value(buildList { while (cursor.next().value) add(cursor.getString(0)!!) }) },
                parameters = 1,
                binders = { bindString(0, "contact") },
            ).value
            assertTrue(columns.containsAll(listOf("cloud_contact_id", "cloud_revision", "cloud_sync_problem")))
            val index = driver.executeQuery(
                identifier = null,
                sql = "SELECT COUNT(*) FROM sqlite_master WHERE type = 'index' AND name = 'contact_cloud_contact_id'",
                mapper = { cursor -> QueryResult.Value(if (cursor.next().value) cursor.getLong(0) else 0L) },
                parameters = 0,
            ).value
            assertEquals(1L, index)

            val upgraded = Vault(MissyDatabase(driver), FixedClock(), { ZoneId.of("Asia/Taipei") })
            val old = upgraded.contact("ct_old")
            assertNotNull(old)
            assertEquals("舊聯絡人", old!!.name)
            assertEquals("0912-345-678", old.phone)
            assertEquals("02-2345-6789", old.companyPhone)
            assertEquals("101", old.phoneExtension)
            assertEquals("old-line", old.lineName)
            assertEquals("山霧設計", old.company)
            assertEquals("12345678", old.taxId)
            assertNull(old.cloudContactId)
            assertEquals(0L, old.cloudRevision)
            assertNull(old.cloudSyncProblem)
        } finally {
            driver.close()
        }
    }

    @Test
    fun `contract 向量雙端重放：新增請求與回應欄位白名單一致，夾帶本機欄位不進輸出`() {
        val dir = File(System.getProperty("missy.contractVectors") ?: error("少了 missy.contractVectors"))
        val vector = JSONObject(File(dir, "contact-create.json").readText())
        val request = parseOf<CreateContact>(vector.getJSONObject("request"))
        val requestJson = JSONObject(ProtoJson.write(request))
        assertEquals(setOf("mutation", "brandIds", "name", "email", "title"), requestJson.keys().asSequence().toSet())
        assertEquals(" 林玉芬 ", request.name)
        assertEquals("YuFen@Example.com", request.email)
        assertEquals(" 業務經理 ", request.title)

        val dirty = JSONObject(vector.getJSONObject("request").toString())
            .put("phone", "PHONE_SENTINEL_0912345678")
            .put("companyPhone", "COMPANY_PHONE_SENTINEL_0287654321")
            .put("lineName", "LINE_SENTINEL_ALPHA")
            .put("taxId", "TAX_SENTINEL_12345678")
        val parsedDirty = parseOf<CreateContact>(dirty)
        assertEquals(request, parsedDirty)
        val dirtyWritten = ProtoJson.write(parsedDirty)
        for (sentinel in forbiddenSentinels) assertFalse(dirtyWritten.contains(sentinel))

        val result = parseOf<ContactMutationResult>(vector.getJSONObject("result"))
        assertEquals(ReceiptStatus.RECEIPT_STATUS_APPLIED, result.receipt.status)
        assertEquals(1L, result.contact.revision)
        assertEquals(ContactState.CONTACT_STATE_ACTIVE, result.contact.state)
        assertEquals("林玉芬", result.contact.name)
        assertEquals("yufen@example.com", result.contact.email)
        assertEquals("業務經理", result.contact.title)
        assertEquals(listOf("brand_qinghe", "brand_shanwu"), result.contact.brandIdsList)
        val contactJson = JSONObject(ProtoJson.write(result.contact))
        assertEquals(
            setOf("workspaceId", "contactId", "brandIds", "name", "email", "title", "revision", "state", "createdAt", "updatedAt"),
            contactJson.keys().asSequence().toSet(),
        )

        val conflict = parseOf<ContactMutationResult>(vector.getJSONObject("duplicate_email_result"))
        assertEquals(ReceiptStatus.RECEIPT_STATUS_CONFLICT, conflict.receipt.status)
        assertEquals("email", conflict.receipt.conflictsList.single().field)
        assertFalse(conflict.hasContact())
        assertEquals(result.contact.contactId, conflict.existingContact.contactId)

        val list = parseOf<ContactList>(vector.getJSONObject("contact_list"))
        assertEquals(1, list.contactsCount)
        assertEquals(result.contact, list.contactsList.single())

        val forbidden = vector.getJSONObject("expect").getJSONArray("forbidden_fields")
        val serialized = ProtoJson.write(list)
        for (index in 0 until forbidden.length()) {
            assertFalse(serialized.contains("\"${forbidden.getString(index)}\""))
        }
    }

    private inline fun <reified T : Message> parseOf(json: JSONObject): T {
        val builder = T::class.java.getMethod("newBuilder").invoke(null) as Message.Builder
        ProtoJson.parseInto(json.toString(), builder)
        return builder.build() as T
    }
}
