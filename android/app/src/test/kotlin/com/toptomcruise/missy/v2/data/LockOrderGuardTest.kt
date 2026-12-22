package com.toptomcruise.missy.v2.data

import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.DealUpdateStatus
import com.toptomcruise.missy.v2.DealUpdateSuggestionList
import com.toptomcruise.missy.v2.DraftAssignmentStatus
import com.toptomcruise.missy.v2.PendingAnswerKind
import com.toptomcruise.missy.v2.PendingStatus
import com.toptomcruise.missy.v2.SuggestionDecisionKind
import com.toptomcruise.missy.v2.TodoActionKind
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.deal.DealAssignKind
import com.toptomcruise.missy.v2.data.deal.DealCoordinator
import com.toptomcruise.missy.v2.data.deal.FactActionKind
import com.toptomcruise.missy.v2.data.deal.NewBrandStart
import com.toptomcruise.missy.v2.data.draft.DraftEditor
import com.toptomcruise.missy.v2.data.draft.LetterActionKind
import com.toptomcruise.missy.v2.data.draft.OnlineActionEngine
import com.toptomcruise.missy.v2.data.draft.OnlineActionPhase
import com.toptomcruise.missy.v2.data.draft.OnlinePendingAnswer
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.dealUpdateSuggestion
import com.toptomcruise.missy.v2.pendingQuestion
import com.toptomcruise.missy.v2.summary
import com.toptomcruise.missy.v2.ui.dealLabelDraft
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import kotlin.concurrent.thread

/** 票 #322：引擎鎖與資料庫的順序。檢查本身（[guardingLockOrder]）與每一個進鎖的入口。 */
class LockOrderGuardTest {
    private val clock = FixedClock()
    private val database = testDatabase()
    private val vault = Vault(database, clock, { ZoneId.of("Asia/Taipei") })
    private val engine = OnlineActionEngine<OnlinePendingAnswer>(clock, schedule = {}, onChanged = {})

    @Test
    fun `拿著引擎鎖又沒有交易就碰資料庫，當場失敗並指出是哪一行`() {
        val error = assertThrows(AssertionError::class.java) { engine.locked { vault.setting("x") } }

        assertTrue(error.message, error.message.orEmpty().contains("LockOrderGuardTest.kt:"))
    }

    @Test
    fun `進了引擎鎖才開交易，一樣是反順序`() {
        assertThrows(AssertionError::class.java) { engine.locked { vault.transaction { } } }
    }

    @Test
    fun `先交易再進引擎鎖可以讀寫，鎖裡再開巢狀交易也可以`() {
        vault.transaction {
            engine.locked {
                vault.setSetting("x", "1")
                vault.transaction { vault.setSetting("y", "2") }
            }
        }

        assertEquals("1", vault.setting("x"))
        assertEquals("2", vault.setting("y"))
    }

    /** 通知會當場叫畫面重讀資料庫（主執行緒訂閱草稿頁就是這樣），所以要等放開鎖才發。 */
    @Test
    fun `鎖裡收下或改掉動作，通知等放開鎖才發`() {
        var notified = 0
        val engine = OnlineActionEngine<OnlinePendingAnswer>(
            clock,
            schedule = {},
            onChanged = {
                notified++
                vault.setting("畫面重讀")
            },
        )
        val action = OnlinePendingAnswer(
            clientMutationId = "cm_1",
            pendingId = "pending_a",
            draftId = "draft_a",
            kind = PendingAnswerKind.PENDING_ANSWER_KIND_NOT_DISCUSSED,
            text = "",
            answer = "",
            phase = OnlineActionPhase.WAITING_UNDO,
            notBefore = 0,
        )

        engine.locked {
            engine.locked { engine.start(action) }
            engine.put(action)
            assertEquals("鎖還拿著，不能通知", 0, notified)
        }

        assertEquals(1, notified)
    }

    @Test
    fun `失敗被 runCatching 吞掉，下一次碰資料庫還是紅`() {
        runCatching { engine.locked { vault.setting("x") } }

        assertThrows(AssertionError::class.java) { vault.setting("x") }
    }

    private class World(cloud: CloudApi) {
        private val clock = FixedClock()
        val vault = Vault(testDatabase(), clock, { ZoneId.of("Asia/Taipei") })
        val editor = DraftEditor(vault, cloud, clock, schedule = {})
        val deals = DealCoordinator(vault, cloud, clock)
    }

    /**
     * 每個入口各用一個乾淨的資料庫：任一個改回「先進鎖、再讀資料庫」，清單上就多它那一行。
     * 給不存在的 id 就夠：判斷一定先讀資料庫。
     */
    @Test
    fun `每一個在引擎鎖裡做判斷或查詢的入口都照先資料庫後鎖的順序`() {
        val suggestion = dealUpdateSuggestion {
            suggestionId = "sug_a"
            dealId = "deal_a"
            status = DealUpdateStatus.DEAL_UPDATE_STATUS_PENDING
            items.add(com.toptomcruise.missy.v2.dealUpdateItem { })
        }
        val cloud = object : CloudApi by FakeCloudApi() {
            override suspend fun listDealUpdates(dealId: String): DealUpdateSuggestionList =
                DealUpdateSuggestionList.newBuilder().addSuggestions(suggestion).build()
        }
        val entries: Map<String, World.() -> Unit> = mapOf(
            "todoActionAvailability" to { editor.todoActionAvailability("none", onlineNow = true) },
            "startOnlineTodoAction" to {
                editor.startOnlineTodoAction("none", TodoActionKind.TODO_ACTION_KIND_COMPLETE, onlineNow = true)
            },
            "pendingAnswerAvailability" to { editor.pendingAnswerAvailability("none", onlineNow = true) },
            "startOnlinePendingAnswer" to {
                editor.startOnlinePendingAnswer(
                    "none",
                    PendingAnswerKind.PENDING_ANSWER_KIND_NOT_DISCUSSED,
                    onlineNow = true,
                )
            },
            "letterActionAvailability" to { editor.letterActionAvailability("none", onlineNow = true) },
            "startOnlineLetterAction" to {
                editor.startOnlineLetterAction("none", LetterActionKind.SUBJECT, text = "主旨", onlineNow = true)
            },
            "suggestionDecisionAvailability" to { editor.suggestionDecisionAvailability("none", onlineNow = true) },
            "startOnlineSuggestionDecision" to {
                editor.startOnlineSuggestionDecision(
                    "none",
                    SuggestionDecisionKind.SUGGESTION_DECISION_KIND_KEEP_ORIGINAL,
                    onlineNow = true,
                )
            },
            "assignmentAvailability" to { deals.assignmentAvailability("none", onlineNow = true) },
            "startOnlineAssignment" to {
                deals.startOnlineAssignment("none", DealAssignKind.CONFIRM, onlineNow = true)
            },
            "factAvailability" to { deals.factAvailability("none", onlineNow = true) },
            "startOnlineFactAction" to {
                deals.startOnlineFactAction("none", FactActionKind.PROMOTE, onlineNow = true)
            },
            "startOnlineStatusApply" to {
                runBlocking { deals.refreshDealUpdates("deal_a") }
                assertNotNull("套用要真的走到鎖裡", deals.startOnlineStatusApply("sug_a", onlineNow = true))
            },
        )

        assertNoViolations(entries, cloud)
    }

    private fun assertNoViolations(
        entries: Map<String, World.() -> Unit>,
        cloud: CloudApi,
        seed: World.() -> Unit = {},
    ) {
        val violations = entries.mapNotNull { (name, call) ->
            val world = World(cloud)
            runCatching {
                world.seed()
                world.call()
                // 違規被入口裡面的 runCatching 吞掉的話，這一次存取會紅。
                world.vault.setting("lock-order-probe")
            }.exceptionOrNull()?.let { "$name：${it.message}" }
        }

        assertEquals("", violations.joinToString("\n"))
    }

    /** `crossLock` 在歸案裡是「交易 → 引擎鎖 → crossLock」，所以拿著它也不能在交易外讀資料庫。 */
    @Test
    fun `跨品牌選案和開新品牌拿著 crossLock 時，不在交易外讀資料庫`() {
        // 草稿沒帶工作區、品牌名沒快取：兩個入口都要回頭讀資料庫。
        val draft = dealLabelDraft(
            draftId = "draft_a",
            dealId = "",
            dealShortName = "",
            status = DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNSPECIFIED,
            brandId = "brand_a",
            brandDisplayName = "山嵐",
        ).toBuilder().setWorkspaceId("").build()
        val entries: Map<String, World.() -> Unit> = mapOf(
            "startNewBrand" to {
                assertTrue("要真的走到鎖裡", deals.startNewBrand("draft_a", "新品牌") is NewBrandStart.Started)
            },
            "startCrossBrand" to {
                assertNotNull("要真的走到鎖裡", deals.startCrossBrand("draft_a", "brand_b", ""))
            },
        )

        assertNoViolations(entries, FakeCloudApi()) { vault.saveDraft(draft) }
    }

    /**
     * 判斷（這一題還開著嗎）和登記（記成在路上）要是拆成兩段，中間一定會放開一次資料庫。
     * 所以按下回答的路上每放開一次就試一次：第 1、2、3… 次放開時讓背景補拉帶著「已回答」進來，
     * 直到沒有下一次。收下了，這一題就得還開著；補拉搶先套用了，就不能收。時序是指定的，不靠碰運氣。
     */
    @Test
    fun `回答待查的判斷和登記之間，背景補拉插不進來`() {
        var turn = 1
        do {
            val releases = answerWithRefreshAtRelease(turn)
            turn++
        } while (turn <= releases)
    }

    /** 按下回答，第 [turn] 次放開資料庫時讓背景補拉跑完。回傳按下回答這一路總共放開幾次。 */
    private fun answerWithRefreshAtRelease(turn: Int): Int {
        val open = questionDraft(PendingStatus.PENDING_STATUS_OPEN, revision = 2, conclusion = "原本的結論")
        val cloud = object : CloudApi by FakeCloudApi() {
            override suspend fun getDraft(draftId: String): Draft =
                questionDraft(PendingStatus.PENDING_STATUS_ANSWERED, revision = 3, conclusion = "雲端的新結論")
        }
        var onRelease: () -> Unit = {}
        val vault = Vault(testDatabase { onRelease() }, clock, { ZoneId.of("Asia/Taipei") })
        val editor = DraftEditor(vault, cloud, clock, schedule = {})
        vault.saveDraft(open)
        val pressing = Thread.currentThread()
        var releases = 0
        var background: Thread? = null
        onRelease = {
            if (Thread.currentThread() === pressing && ++releases == turn) {
                background = thread { runBlocking { editor.refresh("draft_a") } }.also { it.join(10_000) }
            }
        }

        val accepted = editor.startOnlinePendingAnswer(
            "pending_a",
            PendingAnswerKind.PENDING_ANSWER_KIND_NOT_DISCUSSED,
            onlineNow = true,
        )
        onRelease = {}

        val refresh = requireNotNull(background) { "按下回答的路上沒有放開過資料庫" }
        refresh.join(10_000)
        assertEquals("補拉要真的套用過", "雲端的新結論", vault.draft("draft_a")?.summary?.conclusion)
        if (accepted != null) {
            assertEquals(
                "第 $turn 次放開資料庫時補拉插了進來，卻還是收下回答",
                PendingStatus.PENDING_STATUS_OPEN,
                vault.pendingCard("pending_a")?.status,
            )
        }
        return releases
    }

    private fun questionDraft(status: PendingStatus, revision: Long, conclusion: String): Draft =
        dealLabelDraft(
            draftId = "draft_a",
            dealId = "",
            dealShortName = "",
            status = DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNSPECIFIED,
        ).toBuilder()
            .setSummary(summary { this.conclusion = conclusion })
            .addPending(
                pendingQuestion {
                    workspaceId = "ws_test"
                    pendingId = "pending_a"
                    draftId = "draft_a"
                    reason = "原話沒有提到是誰核准"
                    this.status = status
                    this.revision = revision
                },
            )
            .build()
}
