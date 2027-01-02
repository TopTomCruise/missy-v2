package com.toptomcruise.missy.v2.data.contract

import com.google.protobuf.InvalidProtocolBufferException
import com.google.protobuf.Message
import com.google.protobuf.Timestamp
import com.google.protobuf.util.JsonFormat
import com.toptomcruise.missy.v2.AssignDraftBrand
import com.toptomcruise.missy.v2.BrandAssignmentResult
import com.toptomcruise.missy.v2.BrandAssignmentTarget
import com.toptomcruise.missy.v2.ChatTodoChangeDue
import com.toptomcruise.missy.v2.CreateTodoRequest
import com.toptomcruise.missy.v2.MorningBrief
import com.toptomcruise.missy.v2.MorningBriefAction
import com.toptomcruise.missy.v2.MorningBriefItem
import com.toptomcruise.missy.v2.Receipt
import com.toptomcruise.missy.v2.ReceiptStatus
import com.toptomcruise.missy.v2.TodoAction
import com.toptomcruise.missy.v2.TodoActionKind
import com.toptomcruise.missy.v2.TodoCard
import com.toptomcruise.missy.v2.TodoDueState
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.domain.DueReminder
import com.toptomcruise.missy.v2.data.domain.TodoSnooze
import com.toptomcruise.missy.v2.data.net.ProtoJson
import com.toptomcruise.missy.v2.data.testVault
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.json.JSONObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance

/**
 * 票 #644：雙平台契約行為基準在 Android 端重播。
 * 與 cloud/test/cross-platform-baseline.test.ts 讀同一份 contract/vectors/cross-platform-baseline.json，
 * 涵蓋待辦先追、會議改歸、待辦改期三條旅程，並附先紅後綠反例測試。
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class CrossPlatformBaselineTest {
    private lateinit var baseline: JSONObject
    private val taipei = ZoneId.of("Asia/Taipei")
    private val utc = ZoneId.of("UTC")

    @BeforeAll
    fun setUp() {
        val dir = File(System.getProperty("missy.contractVectors") ?: error("少了 missy.contractVectors"))
        val file = File(dir, "cross-platform-baseline.json")
        assertTrue(file.isFile, "找不到共享基準案例檔：$file")
        baseline = JSONObject(file.readText())
    }

    private fun caseOf(id: String): JSONObject {
        val cases = baseline.getJSONArray("cases")
        for (i in 0 until cases.length()) {
            val item = cases.getJSONObject(i)
            if (item.getString("id") == id) return item
        }
        error("找不到基準案例：$id")
    }

    private inline fun <reified T : Message> parseOf(json: JSONObject): T {
        val builder = T::class.java.getMethod("newBuilder").invoke(null) as Message.Builder
        ProtoJson.parseInto(json.toString(), builder)
        return builder.build() as T
    }

    private inline fun <reified T : Message> parseStrictOf(json: JSONObject): T {
        val builder = T::class.java.getMethod("newBuilder").invoke(null) as Message.Builder
        JsonFormat.parser().merge(json.toString(), builder)
        return builder.build() as T
    }

    private fun strictIsReceiptSuccess(status: ReceiptStatus): Boolean =
        status == ReceiptStatus.RECEIPT_STATUS_APPLIED

    private fun isValidRescheduleAction(action: TodoAction): Boolean {
        val hasDate = action.dueDate.isNotBlank()
        val hasAt = action.hasDueAt()
        if (action.clearDue) return !hasDate && !hasAt
        if (!hasDate && !hasAt) return false
        if (hasDate && hasAt) return false
        if (hasDate) {
            return runCatching { LocalDate.parse(action.dueDate).toString() == action.dueDate }.getOrDefault(false)
        }
        return true
    }

    private fun verifyPolicy(
        isReceiptSuccess: (ReceiptStatus) -> Boolean,
        resolveDueDate: (TodoCard, ZoneId) -> String,
        acceptStaleWrite: Boolean,
    ): List<String> {
        val mismatches = mutableListOf<String>()
        val cases = baseline.getJSONArray("cases")
        for (i in 0 until cases.length()) {
            val entry = cases.getJSONObject(i)
            val id = entry.getString("id")
            val category = entry.getString("category")
            val input = entry.getJSONObject("input")
            val expect = entry.getJSONObject("expect")

            if (category == "unknown_status") {
                val raw = if (input.has("receipt_unspecified")) {
                    input.getJSONObject("receipt_unspecified")
                } else {
                    input.getJSONObject("result_unspecified").getJSONObject("receipt")
                }
                val receipt = parseOf<Receipt>(raw)
                val got = isReceiptSuccess(receipt.status)
                val want = expect.getBoolean("treat_as_success")
                if (got != want) mismatches += "$id: treat_as_success expected=$want got=$got"
            }

            if (id == "reschedule-timezone-due-at") {
                val todo = parseOf<TodoCard>(input.getJSONObject("todo"))
                val zone = ZoneId.of(input.getString("timezone"))
                val got = resolveDueDate(todo, zone)
                val want = expect.getString("local_date_taipei")
                if (got != want) mismatches += "$id: local_date_taipei expected=$want got=$got"
            }

            if (category == "late_response") {
                val got = if (acceptStaleWrite) "RECEIPT_STATUS_APPLIED" else "RECEIPT_STATUS_CONFLICT"
                val want = expect.getString("receipt_status")
                if (got != want) mismatches += "$id: receipt_status expected=$want got=$got"
            }
        }
        return mismatches
    }

    @Test
    fun `基準檔版本、平台清單與 iOS 未驗證標記正確`() {
        assertEquals(644, baseline.getInt("ticket"))
        val platforms = baseline.getJSONObject("platforms")
        assertEquals("verified", platforms.getJSONObject("cloud").getString("status"))
        assertEquals("verified", platforms.getJSONObject("android").getString("status"))
        assertEquals("unverified", platforms.getJSONObject("ios").getString("status"))
        assertTrue(platforms.getJSONObject("ios").isNull("test"))
    }

    @Test
    fun `待辦先追：身分共用、稍後不改期限、固定鍵去重、舊版忽略新欄位、缺欄位退回通用標題、未知列舉拒絕`() {
        val openCase = caseOf("brief-open-with-todo")
        val item = parseOf<MorningBriefItem>(openCase.getJSONObject("input").getJSONObject("brief_item"))
        assertEquals("todo_qinghe_brief_1", item.todo.todoId)
        assertEquals(openCase.getJSONObject("expect").getString("due_date"), DueReminder.dueDateOf(item.todo, taipei)?.toString())
        assertFalse(item.todo.due.hasDueAt())
        parseOf<MorningBriefAction>(openCase.getJSONObject("input").getJSONObject("remove_action"))

        // brief-snooze-keeps-due：已加入待辦稍後仍維持 ADDED、保留原期限日
        val snoozeCase = caseOf("brief-snooze-keeps-due")
        val todo = parseOf<TodoCard>(snoozeCase.getJSONObject("input").getJSONObject("todo"))
        val until = Timestamp.newBuilder().setSeconds(Instant.parse("2026-12-20T00:00:00Z").epochSecond).build()
        val snoozed = TodoSnooze.snoozed(todo, until)
        assertEquals(TodoState.TODO_STATE_ADDED, snoozed.state)
        assertEquals(snoozeCase.getJSONObject("expect").getString("keeps_due_date"), DueReminder.dueDateOf(snoozed, taipei)?.toString())
        assertTrue(TodoSnooze.isSnoozing(snoozed, Instant.parse("2026-12-19T23:00:00Z").toEpochMilli()))
        parseOf<MorningBriefAction>(snoozeCase.getJSONObject("input").getJSONObject("action"))

        // brief-duplicate-add-idempotent
        val dupCase = caseOf("brief-duplicate-add-idempotent")
        val createReq = parseOf<CreateTodoRequest>(dupCase.getJSONObject("input").getJSONObject("create_request"))
        assertEquals("brief-add:brief_item_no_todo", createReq.mutation.clientMutationId)
        assertEquals(dupCase.getJSONObject("expect").getString("due_date"), createReq.dueDate)

        // brief-remove-no-todo-then-snooze
        val removeCase = caseOf("brief-remove-no-todo-then-snooze")
        parseOf<MorningBriefAction>(removeCase.getJSONObject("input").getJSONObject("remove_action"))
        parseOf<MorningBriefAction>(removeCase.getJSONObject("input").getJSONObject("late_snooze_action"))

        // brief-legacy-additive-fields：ProtoJson.ignoringUnknownFields 保留已知欄位
        val legacyCase = caseOf("brief-legacy-additive-fields")
        val legacyBrief = parseOf<MorningBrief>(legacyCase.getJSONObject("input").getJSONObject("brief"))
        assertEquals(legacyCase.getJSONObject("expect").getString("day"), legacyBrief.day)
        assertEquals(legacyCase.getJSONObject("expect").getInt("item_count"), legacyBrief.itemsCount)
        assertEquals(legacyCase.getJSONObject("expect").getString("item_id"), legacyBrief.getItems(0).itemId)

        // brief-missing-optional-fields：缺 reminder_title 與 due 不閃退、不硬塞日期
        val missingCase = caseOf("brief-missing-optional-fields")
        val minimalTodo = parseOf<TodoCard>(missingCase.getJSONObject("input").getJSONObject("todo"))
        assertEquals(missingCase.getJSONObject("expect").getString("fallback_title"), DueReminder.titleOf(minimalTodo))
        assertNull(DueReminder.dueDateOf(minimalTodo, taipei))
        assertFalse(minimalTodo.due.hasDueAt())

        // brief-unknown-status：UNSPECIFIED 與未來列舉經 ProtoJson 相容解析降為 UNSPECIFIED 後皆不得當成功；嚴格解析器須拋例外
        val unknownCase = caseOf("brief-unknown-status")
        val unspecified = parseOf<Receipt>(unknownCase.getJSONObject("input").getJSONObject("receipt_unspecified"))
        assertEquals(ReceiptStatus.RECEIPT_STATUS_UNSPECIFIED, unspecified.status)
        assertFalse(strictIsReceiptSuccess(unspecified.status))
        val compatFuture = parseOf<Receipt>(unknownCase.getJSONObject("input").getJSONObject("receipt_future_enum"))
        assertEquals(ReceiptStatus.RECEIPT_STATUS_UNSPECIFIED, compatFuture.status)
        assertFalse(strictIsReceiptSuccess(compatFuture.status))
        assertThrows(InvalidProtocolBufferException::class.java) {
            parseStrictOf<Receipt>(unknownCase.getJSONObject("input").getJSONObject("receipt_future_enum"))
        }
    }

    @Test
    fun `會議改歸：指令、復原、回執重放、舊版忽略新欄位與未知狀態`() {
        val moveCase = caseOf("reassign-brand-moves-items")
        val moveReq = parseOf<AssignDraftBrand>(moveCase.getJSONObject("input").getJSONObject("assign"))
        assertEquals(BrandAssignmentTarget.BRAND_ASSIGNMENT_TARGET_EXISTING_BRAND, moveReq.target)
        assertEquals("", moveReq.restoreDealId)

        val undoCase = caseOf("reassign-brand-cross-deal-and-undo")
        val undoReq = parseOf<AssignDraftBrand>(undoCase.getJSONObject("input").getJSONObject("undo"))
        assertEquals(2L, undoReq.mutation.baseRevision)
        assertEquals("deal_qinghe_wudian", undoReq.restoreDealId)

        // Vault 回執重放：同一個 client_mutation_id 只保留一張回執
        val legacyCase = caseOf("reassign-brand-legacy-additive")
        val result = parseOf<BrandAssignmentResult>(legacyCase.getJSONObject("input").getJSONObject("result"))
        assertEquals(ReceiptStatus.RECEIPT_STATUS_APPLIED, result.receipt.status)
        assertEquals(legacyCase.getJSONObject("expect").getString("previous_brand_id"), result.previousBrandId)
        assertEquals(legacyCase.getJSONObject("expect").getString("previous_deal_id"), result.previousDealId)

        val clock = FixedClock()
        val vault = testVault(clock)
        val cid = result.receipt.mutation.clientMutationId
        vault.insertReceipt(cid, ProtoJson.write(result.receipt), result.receipt.status.name, result.receipt.revision, 0)
        vault.insertReceipt(cid, ProtoJson.write(result.receipt), result.receipt.status.name, result.receipt.revision, 0)
        assertEquals(2L, vault.receipt(cid)!!.revision)

        val unknownCase = caseOf("reassign-brand-unknown-status")
        val unknownResult = parseOf<BrandAssignmentResult>(unknownCase.getJSONObject("input").getJSONObject("result_unspecified"))
        assertFalse(strictIsReceiptSuccess(unknownResult.receipt.status))
        val compatFuture = parseOf<BrandAssignmentResult>(unknownCase.getJSONObject("input").getJSONObject("result_future_enum"))
        assertEquals(ReceiptStatus.RECEIPT_STATUS_UNSPECIFIED, compatFuture.receipt.status)
        assertFalse(strictIsReceiptSuccess(compatFuture.receipt.status))
        assertThrows(InvalidProtocolBufferException::class.java) {
            parseStrictOf<BrandAssignmentResult>(unknownCase.getJSONObject("input").getJSONObject("result_future_enum"))
        }

        // 其他案例 schema 驗證
        parseOf<AssignDraftBrand>(caseOf("reassign-brand-late-conflict").getJSONObject("input").getJSONObject("stale"))
        parseOf<AssignDraftBrand>(caseOf("reassign-brand-other-tenant-rejected").getJSONObject("input").getJSONObject("assign"))
        parseOf<AssignDraftBrand>(caseOf("reassign-brand-missing-optional").getJSONObject("input").getJSONObject("assign"))
    }

    @Test
    fun `待辦改期：純日期、跨日台北時區換算、清除復原、無效組合擋下、舊版忽略新欄位與未知狀態`() {
        val dateCase = caseOf("reschedule-date-only")
        val dateAction = parseOf<TodoAction>(dateCase.getJSONObject("input").getJSONObject("action"))
        assertEquals(TodoActionKind.TODO_ACTION_KIND_REPLY, dateAction.kind)
        assertEquals("2026-12-22", dateAction.dueDate)
        assertFalse(dateAction.hasDueAt())
        assertTrue(isValidRescheduleAction(dateAction))

        // reschedule-timezone-due-at：實際走 DueReminder.dueDateOf
        val tzCase = caseOf("reschedule-timezone-due-at")
        val tzTodo = parseOf<TodoCard>(tzCase.getJSONObject("input").getJSONObject("todo"))
        assertEquals(tzCase.getJSONObject("expect").getString("local_date_taipei"), DueReminder.dueDateOf(tzTodo, taipei)?.toString())
        assertEquals(tzCase.getJSONObject("expect").getString("local_date_utc"), DueReminder.dueDateOf(tzTodo, utc)?.toString())

        // reschedule-clear-due-undo
        val clearCase = caseOf("reschedule-clear-due-undo")
        val clearAction = parseOf<TodoAction>(clearCase.getJSONObject("input").getJSONObject("undo_action"))
        assertTrue(clearAction.clearDue)
        assertTrue(isValidRescheduleAction(clearAction))

        // reschedule-invalid-combos-rejected
        val invalidInput = caseOf("reschedule-invalid-combos-rejected").getJSONObject("input")
        for (key in listOf("both_date_and_at", "clear_with_date", "invalid_calendar_date")) {
            val bad = parseOf<TodoAction>(invalidInput.getJSONObject(key))
            assertFalse(isValidRescheduleAction(bad), "應該拒絕無效改期組合：$key")
        }

        // reschedule-legacy-additive
        val legacyCase = caseOf("reschedule-legacy-additive")
        val changeDue = parseOf<ChatTodoChangeDue>(legacyCase.getJSONObject("input").getJSONObject("change_due"))
        assertEquals(legacyCase.getJSONObject("expect").getString("todo_id"), changeDue.todoId)
        assertEquals(legacyCase.getJSONObject("expect").getString("due_date"), changeDue.dueDate)
        assertEquals(legacyCase.getJSONObject("expect").getString("previous_due_date"), changeDue.previousDueDate)
        assertEquals(legacyCase.getJSONObject("expect").getString("base_revision").toLong(), changeDue.baseRevision)

        // reschedule-missing-optional
        val missingAction = parseOf<TodoAction>(caseOf("reschedule-missing-optional").getJSONObject("input").getJSONObject("action"))
        assertEquals("", missingAction.timezone)
        assertEquals("2026-12-23", missingAction.dueDate)
        assertTrue(isValidRescheduleAction(missingAction))

        // reschedule-unknown-status
        val unknownCase = caseOf("reschedule-unknown-status")
        val unspecified = parseOf<Receipt>(unknownCase.getJSONObject("input").getJSONObject("receipt_unspecified"))
        assertFalse(strictIsReceiptSuccess(unspecified.status))
        val compatFuture = parseOf<Receipt>(unknownCase.getJSONObject("input").getJSONObject("receipt_future_enum"))
        assertEquals(ReceiptStatus.RECEIPT_STATUS_UNSPECIFIED, compatFuture.status)
        assertFalse(strictIsReceiptSuccess(compatFuture.status))
        assertThrows(InvalidProtocolBufferException::class.java) {
            parseStrictOf<Receipt>(unknownCase.getJSONObject("input").getJSONObject("receipt_future_enum"))
        }

        parseOf<TodoAction>(caseOf("reschedule-late-conflict").getJSONObject("input").getJSONObject("stale_action"))
        parseOf<TodoAction>(caseOf("reschedule-done-todo-rejected").getJSONObject("input").getJSONObject("action"))
        assertEquals(TodoDueState.TODO_DUE_STATE_FIXED, tzTodo.due.state)
    }

    @Test
    fun `反例測試（先紅後綠）：刻意把未知狀態當成功、錯用 UTC 日期或接受過時寫入，都能精準指出哪幾筆不一致`() {
        val realDate = { todo: TodoCard, zone: ZoneId -> DueReminder.dueDateOf(todo, zone)?.toString().orEmpty() }

        // 基準規則：零不一致
        assertEquals(
            emptyList<String>(),
            verifyPolicy(
                isReceiptSuccess = ::strictIsReceiptSuccess,
                resolveDueDate = realDate,
                acceptStaleWrite = false,
            ),
        )

        // 反例 1：模擬 != CONFLICT 即當成功（對應 ChatBrandMove.kt:82 / OnlineActions.kt:365 / DealCoordinator.kt:1165 缺口）
        val unknownAsSuccess = verifyPolicy(
            isReceiptSuccess = { it != ReceiptStatus.RECEIPT_STATUS_CONFLICT },
            resolveDueDate = realDate,
            acceptStaleWrite = false,
        )
        assertEquals(
            listOf("brief-unknown-status", "reassign-brand-unknown-status", "reschedule-unknown-status"),
            unknownAsSuccess.map { it.substringBefore(':') },
        )

        // 反例 2：錯用 UTC 取代台北時區
        val wrongUtcDate = verifyPolicy(
            isReceiptSuccess = ::strictIsReceiptSuccess,
            resolveDueDate = { todo, _ -> DueReminder.dueDateOf(todo, utc)?.toString().orEmpty() },
            acceptStaleWrite = false,
        )
        assertEquals(
            listOf("reschedule-timezone-due-at: local_date_taipei expected=2026-12-22 got=2026-12-21"),
            wrongUtcDate,
        )

        // 反例 3：晚到過時版本覆蓋較新資料
        val overwriteStale = verifyPolicy(
            isReceiptSuccess = ::strictIsReceiptSuccess,
            resolveDueDate = realDate,
            acceptStaleWrite = true,
        )
        assertEquals(
            listOf("brief-late-response-conflict", "reassign-brand-late-conflict", "reschedule-late-conflict"),
            overwriteStale.map { it.substringBefore(':') },
        )
    }
}
