package com.toptomcruise.missy.v2.data.draft

import com.toptomcruise.missy.v2.Receipt
import com.toptomcruise.missy.v2.ReceiptStatus
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.data.state.assertAvailabilityMatchesStart
import kotlinx.coroutines.runBlocking
import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.constraints.IntRange
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.IOException
import java.time.Instant

/**
 * 票 #113：連網送出的形狀不是待辦專屬。
 *
 * 這裡用一個最小的非待辦動作（把草稿裡的一句話改成新的一句）接上同一套
 * [OnlineActionEngine]、[sendOnlineAction]、[retryOnlineAction] 與 [pendingForDisplay]，
 * 只寫它自己的「送哪一句」「收下後寫回哪裡」。除了那幾行，沒有任何一份是複製待辦的：
 * 4 秒復原、斷線回到原狀、被拒回到原狀、同一個 `client_mutation_id` 重試、
 * 「亮著 ⇔ 會收下」全部走共用的那幾個函式。
 */
class OnlineActionShapeTest {
    private val clock = FixedClock(Instant.parse("2026-12-17T09:00:00Z").toEpochMilli())
    private val cloud = ShapeCloud()
    private val flow = RenameFlow(clock, cloud)
    private var seq = 0

    @Test
    fun `按下改名立刻看到新的那句，四秒內復原就回到原本那句而且什麼都沒送`() {
        flow.seed("line_1", "原本那句")
        val id = flow.start("line_1", RenameKind.RENAME, "新的一句", onlineNow = true)

        assertEquals("新的一句", flow.display("line_1"), "按下就該看到新的那句")
        assertTrue(flow.undo(id!!), "等復原的動作要能收回")
        assertEquals("原本那句", flow.display("line_1"))

        clock.now += UndoWindow.WINDOW_MS + 1
        runBlocking { flow.flush() }
        assertEquals(emptyList<String>(), cloud.sentIds, "收回了就不該送出")
    }

    @Test
    fun `四秒後送出，雲端收下才把新的那句寫回`() {
        flow.seed("line_2", "原本那句")
        flow.start("line_2", RenameKind.RENAME, "新的一句", onlineNow = true)

        clock.now += UndoWindow.WINDOW_MS
        runBlocking { flow.flush() }

        assertEquals(listOf("cm_fake_1"), cloud.appliedIds)
        assertEquals("新的一句", flow.display("line_2"))
        assertNull(flow.online.current("line_2"), "收下之後就不該再有在路上的動作")
    }

    @Test
    fun `斷線時回到原本那句只留重試，重試用同一個 client_mutation_id 雲端只生效一次`() {
        flow.seed("line_3", "原本那句")
        val id = flow.start("line_3", RenameKind.RENAME, "新的一句", onlineNow = true)!!
        clock.now += UndoWindow.WINDOW_MS
        cloud.failure = ApiException.network(IOException("offline"))
        runBlocking { flow.flush() }

        assertEquals("原本那句", flow.display("line_3"), "斷線要回到原本那句")
        assertEquals(OnlineActionPhase.FAILED, flow.online.byId(id)?.phase)
        assertEquals(MutationRejection.OTHER, flow.online.byId(id)?.rejection)

        cloud.failure = null
        assertTrue(runBlocking { flow.retry(id) }, "有網路就能重試")
        assertEquals(listOf(id, id), cloud.sentIds, "同一個 id 重送")
        assertEquals(listOf(id), cloud.appliedIds, "同一個 id 只生效一次")
        assertEquals("新的一句", flow.display("line_3"))
    }

    @Test
    fun `明確拒絕時回到原本那句，重試換一個新的 client_mutation_id 才不會拿回同一張拒絕回執`() {
        flow.seed("line_4", "原本那句")
        val id = flow.start("line_4", RenameKind.RENAME, "新的一句", onlineNow = true)!!
        clock.now += UndoWindow.WINDOW_MS
        cloud.failure = ApiException("bad_request", 400, "看不懂")
        runBlocking { flow.flush() }

        assertEquals("原本那句", flow.display("line_4"))
        assertEquals(MutationRejection.INVALID_INPUT, flow.online.byId(id)?.rejection)

        cloud.failure = null
        assertTrue(runBlocking { flow.retry(id) })
        val retried = cloud.sentIds.last()
        assertFalse(retried == id, "同一個 id 只會拿回同一張拒絕回執")
        assertEquals(listOf(retried), cloud.appliedIds)
        assertEquals("新的一句", flow.display("line_4"))
    }

    @Test
    fun `雲端說還在處理時不是被拒絕：等雲端說的時間用同一個 id 再送，畫面上的字還在`() {
        flow.seed("line_5", "原本那句")
        val id = flow.start("line_5", RenameKind.RENAME, "新的一句", onlineNow = true)!!
        clock.now += UndoWindow.WINDOW_MS
        cloud.busyOnceMs = 3_000L

        runBlocking { flow.flush() }

        // 不是被拒絕：畫面仍是新的那句，那一筆還在路上等重送（沒有退成「再試一次」）。
        assertEquals("新的一句", flow.display("line_5"))
        val waiting = flow.online.byId(id)!!
        assertEquals(OnlineActionPhase.WAITING_RETRY, waiting.phase)
        assertNull(waiting.rejection, "還在處理不是被拒絕，不該留下拒絕原因")
        assertEquals(3_000L, waiting.notBefore - clock.nowMs())
        assertEquals(listOf(id), cloud.sentIds)

        // 時間還沒到：不打雲端，畫面不變。
        runBlocking { flow.flush() }
        assertEquals(listOf(id), cloud.sentIds)
        assertEquals("新的一句", flow.display("line_5"))

        // 時間到了：用同一個 client_mutation_id 再送，雲端這次收下。
        clock.now += 3_000
        runBlocking { flow.flush() }
        assertEquals(listOf(id, id), cloud.sentIds)
        assertEquals(listOf(id), cloud.appliedIds)
        assertEquals("新的一句", flow.display("line_5"))
        assertNull(flow.online.byId(id), "收下之後就不該再有在路上的動作")
    }

    /**
     * 票 #164 退修：雲端一直說「還在處理」時要有停損點。
     *
     * 沒有上限的話，畫面會永遠停在「送出中」，使用者只能自己重開 App；
     * 等夠多次就當這次失敗、回到已確認的內容，只留「再試一次」給他自己決定。
     */
    @Test
    fun `雲端一直說還在處理：等夠多次就停下來當失敗，不會永遠停在送出中`() {
        flow.seed("line_busy", "原本那句")
        val id = flow.start("line_busy", RenameKind.RENAME, "新的一句", onlineNow = true)!!
        clock.now += UndoWindow.WINDOW_MS

        // 每一輪送出都回「還在處理」：每一輪都等到時間到了再送一次，直到它自己停下來。
        var rounds = 0
        while (flow.online.byId(id)?.phase != OnlineActionPhase.FAILED && rounds < 100) {
            cloud.busyOnceMs = 1_000L
            clock.now += 1_000
            runBlocking { flow.flush() }
            rounds += 1
        }

        val settled = flow.online.byId(id)!!
        assertEquals(OnlineActionPhase.FAILED, settled.phase, "等到上限就當失敗，不要永遠停在送出中")
        assertEquals(MutationRejection.OTHER, settled.rejection, "不是被拒絕，是這一輪等夠了")
        assertEquals("原本那句", flow.display("line_busy"), "沒有結果就回到原本那句")
        assertTrue(rounds <= PROCESSING_RETRY_MAX_ATTEMPTS, "重試次數要有上限（跑了 $rounds 輪）")
    }

    /**
     * 同一個檢查、同一種產生方式：隨機產生「有字／空白」的句子、記憶體動作走到哪裡與網路，
     * 逐一對照 [RenameFlow.allows] 與 [RenameFlow.start]，兩者都從同一個 `plan()` 算出來。
     */
    @Property(tries = 48, seed = "20261217")
    fun `假的非待辦動作也成立畫面亮著與 start 收下同一個答案`(
        @ForAll @IntRange(min = 0, max = 1) textCode: Int,
        @ForAll @IntRange(min = 0, max = 3) memoryCode: Int,
        @ForAll online: Boolean,
    ) {
        val entityId = "line_rule_${seq++}"
        flow.seed(entityId, if (textCode == 0) "原本那句" else "")
        cloud.reset()
        val started = if (memoryCode == 0) null else flow.start(entityId, RenameKind.RENAME, "新的一句", online)
        when {
            // 被拒停住：回到原本那句，只留重試。
            started != null && memoryCode == 2 -> {
                clock.now += UndoWindow.WINDOW_MS
                cloud.failure = ApiException.network(IOException("offline"))
                runBlocking { flow.flush() }
                cloud.failure = null
            }
            // 已經收下：那一筆不在路上了。
            started != null && memoryCode == 3 -> {
                clock.now += UndoWindow.WINDOW_MS
                runBlocking { flow.flush() }
            }
            else -> Unit
        }

        assertAvailabilityMatchesStart(
            kinds = RenameKind.entries,
            allows = { kind -> flow.allows(entityId, kind, online) },
            start = { kind -> flow.start(entityId, kind, "新的一句", online) },
            label = { kind -> "line=$entityId kind=$kind online=$online" },
            undo = flow::undo,
        )
        if (started != null && memoryCode == 1) {
            assertTrue(flow.undo(started), "等復原的那一筆要能收回")
        }
    }

    /** 假的非待辦動作只有這一種內容改變：改字或清空。 */
    private enum class RenameKind { RENAME, CLEAR }

    /**
     * 一筆假的非待辦動作：只多一個「要送哪一句」。
     * 引擎要的欄位都實作了，其餘都是這個動作自己的事。
     */
    private data class RenameAction(
        override val clientMutationId: String,
        override val entityId: String,
        override val draftId: String,
        val kind: RenameKind,
        val text: String,
        override val phase: OnlineActionPhase,
        override val notBefore: Long,
        override val rejection: MutationRejection? = null,
        override val needsRefresh: Boolean = false,
        override val retried: Boolean = false,
    ) : OnlineActionRecord<RenameAction> {
        override fun patched(
            phase: OnlineActionPhase,
            rejection: MutationRejection?,
            needsRefresh: Boolean,
            retried: Boolean,
            notBefore: Long,
        ): RenameAction = copy(
            phase = phase,
            rejection = rejection,
            needsRefresh = needsRefresh,
            retried = retried,
            notBefore = notBefore,
        )
    }

    /** 畫面上問一次、start 再問一次：同一個 `plan()`，不是兩套。 */
    private data class ShapeAvailability(val rename: Boolean, val clear: Boolean) {
        fun allows(kind: RenameKind): Boolean = when (kind) {
            RenameKind.RENAME -> rename
            RenameKind.CLEAR -> clear
        }
    }

    private class ShapePlan(val draftId: String, val availability: ShapeAvailability)

    /**
     * 一個非待辦動作要接上這套形狀，真的只需要這些：
     * 記下它自己的內容、回答「現在能不能做」、送出去、收下後寫回哪裡。
     */
    private class RenameFlow(private val clock: FixedClock, private val cloud: ShapeCloud) {
        val online = OnlineActionEngine<RenameAction>(
            clock = clock,
            schedule = {},
            onChanged = {},
        )
        private val drafts = mutableMapOf<String, String>()
        private val confirmed = mutableMapOf<String, String>()
        private var nextId = 0

        fun seed(entityId: String, text: String, draftId: String = "draft_shape") {
            drafts[entityId] = draftId
            confirmed[entityId] = text
        }

        /** 同一個規則函式：畫面亮不亮與 start 收不收都從這裡算。 */
        private fun plan(entityId: String, onlineNow: Boolean): ShapePlan? {
            val draftId = drafts[entityId] ?: return null
            if (!onlineNow) return null
            // 等復原或送出中的動作還沒有結果：先不排第二個（被拒的可以蓋過去重來）。
            if (online.busy(entityId)) return null
            return ShapePlan(draftId, ShapeAvailability(rename = true, clear = display(entityId).isNotBlank()))
        }

        fun allows(entityId: String, kind: RenameKind, onlineNow: Boolean): Boolean =
            plan(entityId, onlineNow)?.availability?.allows(kind) ?: false

        fun start(entityId: String, kind: RenameKind, text: String, onlineNow: Boolean): String? {
            val plan = plan(entityId, onlineNow) ?: return null
            if (!plan.availability.allows(kind)) return null
            val action = RenameAction(
                clientMutationId = "cm_fake_${++nextId}",
                entityId = entityId,
                draftId = plan.draftId,
                kind = kind,
                text = if (kind == RenameKind.RENAME) text else "",
                phase = OnlineActionPhase.WAITING_UNDO,
                notBefore = clock.nowMs() + UndoWindow.WINDOW_MS,
            )
            online.locked { online.start(action) }
            return action.clientMutationId
        }

        /** 畫面上的那一句：等復原與送出中用使用者的，被拒就回已確認的。 */
        fun display(entityId: String): String {
            val shown = pendingForDisplay(online.current(entityId)) ?: return confirmed[entityId].orEmpty()
            return shown.text
        }

        fun undo(clientMutationId: String): Boolean = online.undo(clientMutationId) != null

        suspend fun flush() {
            for (clientMutationId in online.due(clock.nowMs()).map { it.clientMutationId }) {
                val action = online.byId(clientMutationId) ?: continue
                if (!online.beginSend(clientMutationId)) continue
                if (send(action).outcome == OnlineSendOutcome.APPLIED) online.forget(action)
            }
        }

        suspend fun retry(clientMutationId: String): Boolean = retryOnlineAction(
            online = online,
            clientMutationId = clientMutationId,
            // 這個假動作沒有第二份要補拉的內容：補拉記號沒地方用。
            markRefreshNeeded = {},
            refreshIfMarkedAndIdle = {},
            mustRestart = { it.rejection != null && it.rejection != MutationRejection.OTHER },
            resendSameId = { action -> send(action) },
            restart = { action -> restart(action) },
        )

        /** 明確拒絕才換新 id：同一個 id 只會拿回同一張拒絕回執。 */
        private suspend fun restart(action: RenameAction): Boolean {
            val restarted = online.locked {
                if (online.current(action.entityId)?.clientMutationId != action.clientMutationId) {
                    null
                } else {
                    action.copy(
                        clientMutationId = "cm_fake_${++nextId}",
                        phase = OnlineActionPhase.SENDING,
                        rejection = null,
                        notBefore = 0,
                    ).also { online.put(it) }
                }
            } ?: return false
            if (send(restarted).outcome != OnlineSendOutcome.APPLIED) return false
            online.forget(restarted)
            return true
        }

        /** 送出去並在雲端收下時寫回自己那一份內容；失敗的分類已經在共用規則裡。 */
        private suspend fun send(action: RenameAction): OnlineSendResult {
            val sent = sendOnlineAction(action, online) { cloud.sendMutation(outbound(action)) }
            if (sent.outcome == OnlineSendOutcome.APPLIED) confirmed[action.entityId] = action.text
            return sent
        }

        private fun outbound(action: RenameAction): PendingMutation = PendingMutation(
            clientMutationId = action.clientMutationId,
            entityId = action.entityId,
            kind = MutationRoute.LETTER_EDIT,
            field = "text",
            baseRevision = 1,
            bodyJson = """{"text":"${action.text}"}""",
            notBefore = 0,
            status = LegacyWriteStatus.PENDING,
            attempts = 0,
            lastError = null,
            preImageJson = "{}",
            createdAt = clock.nowMs(),
        )
    }

    private class ShapeCloud : CloudApi by FakeCloudApi() {
        val sentIds = mutableListOf<String>()
        val appliedIds = mutableListOf<String>()
        var failure: ApiException? = null
        /** 下一次送出時雲端回「還在處理」的等待毫秒；用過就清掉（票 #164）。 */
        var busyOnceMs: Long? = null
        private val revisions = mutableMapOf<String, Long>()

        fun reset() {
            sentIds.clear()
            appliedIds.clear()
            failure = null
            busyOnceMs = null
        }

        override suspend fun sendMutation(mutation: PendingMutation): Receipt {
            sentIds += mutation.clientMutationId
            failure?.let { throw it }
            busyOnceMs?.let { wait ->
                busyOnceMs = null
                throw ApiException(ApiException.CODE_IN_PROGRESS, 409, "這個動作還在處理", null, wait)
            }
            appliedIds += mutation.clientMutationId
            val next = (revisions[mutation.entityId] ?: mutation.baseRevision) + 1
            revisions[mutation.entityId] = next
            return Receipt.newBuilder().apply {
                workspaceId = mutation.entityId
                this.mutation = com.toptomcruise.missy.v2.mutationRef {
                    workspaceId = mutation.entityId
                    clientMutationId = mutation.clientMutationId
                    entityId = mutation.entityId
                    baseRevision = mutation.baseRevision
                }
                status = ReceiptStatus.RECEIPT_STATUS_APPLIED
                revision = next
            }.build()
        }
    }
}
