package com.toptomcruise.missy.v2.data.state

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.DraftAssignmentStatus
import com.toptomcruise.missy.v2.LetterChannel
import com.toptomcruise.missy.v2.LetterField
import com.toptomcruise.missy.v2.PendingAnswerKind
import com.toptomcruise.missy.v2.PendingStatus
import com.toptomcruise.missy.v2.SuggestionDecisionKind
import com.toptomcruise.missy.v2.SuggestionState
import com.toptomcruise.missy.v2.SuppressionReason
import com.toptomcruise.missy.v2.TodoActionKind
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.db.MissyDatabase
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.deal.DealAssignKind
import com.toptomcruise.missy.v2.data.deal.DealCoordinator
import com.toptomcruise.missy.v2.data.draft.ClientIds
import com.toptomcruise.missy.v2.data.draft.DraftEditor
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.letter
import com.toptomcruise.missy.v2.letterParagraph
import com.toptomcruise.missy.v2.pendingQuestion
import com.toptomcruise.missy.v2.suggestion
import com.toptomcruise.missy.v2.summary
import com.toptomcruise.missy.v2.todoCard
import com.toptomcruise.missy.v2.ui.dealLabelDraft
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.ZoneId
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/**
 * 票 #322：用手機的資料庫驅動（一次只有一個交易拿得到連線）重現「背景補拉和畫面操作互相等」，
 * 以及剛按下去的回答、歸案、信稿決定在補拉同時進來時不會被蓋掉。
 *
 * 背景那一邊走正式的 [DraftEditor.refresh]：它在交易裡問歸案在不在路上（`assignmentInFlight`），
 * 測試就停在那裡，讓畫面這一邊在交易開著的時候進來。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PhoneLockOrderTest {
    private val clock = FixedClock()
    private val driver = AndroidSqliteDriver(
        MissyDatabase.Schema,
        ApplicationProvider.getApplicationContext<Application>(),
        "lock-order.db",
    )
    private val database = MissyDatabase(driver)
    private val vault = Vault(database, clock, { ZoneId.of("Asia/Taipei") })
    private var server: Draft = seeded(summaryText = "原本的結論")
    private val cloud = object : CloudApi by FakeCloudApi() {
        override suspend fun getDraft(draftId: String): Draft = server
    }

    /** 背景補拉走到交易裡要做的事；預設什麼都不做。 */
    private var insideRefreshTransaction: () -> Unit = {}

    /** 收下動作時（判斷完、登記前，鎖裡）要做的事；只做第一次。 */
    private val whileAccepting = AtomicReference<(() -> Unit)?>(null)
    private val ids = ClientIds {
        whileAccepting.getAndSet(null)?.invoke()
        ClientIds.Uuid.nextClientMutationId()
    }
    private val deals = DealCoordinator(vault, cloud, clock, ids = ids)
    private val editor = DraftEditor(
        vault,
        cloud,
        clock,
        ids = ids,
        schedule = {},
        assignmentInFlight = { draftId ->
            insideRefreshTransaction()
            deals.hasAssignmentInFlight(draftId)
        },
        assignmentWaitingRetry = deals::hasAssignmentWaitingRetry,
    )
    private val stuck = AtomicBoolean(false)

    init {
        vault.saveDraft(server)
        vault.saveSuggestion(
            suggestion {
                workspaceId = "ws_test"
                letterId = "letter_a"
                suggestionId = "sug_a"
                field = LetterField.LETTER_FIELD_SUBJECT
                baseRevision = 2
                originalText = "原主旨"
                proposedText = "建議主旨"
                state = SuggestionState.SUGGESTION_STATE_PENDING
            },
        )
    }

    @After
    fun tearDown() {
        // 互等時兩條執行緒永遠握著連線，關資料庫會跟著卡住；那種情況這一條已經紅了。
        if (!stuck.get()) driver.close()
    }

    @Test
    fun `背景補拉進行中，畫面問能不能回答，兩邊都走得完`() =
        screenDuringRefresh { editor.pendingAnswerAvailability("pending_a", onlineNow = true) }

    @Test
    fun `背景補拉進行中按下回答，兩邊都走得完`() = screenDuringRefresh {
        assertNotNull(
            editor.startOnlinePendingAnswer("pending_a", PendingAnswerKind.PENDING_ANSWER_KIND_NOT_DISCUSSED, onlineNow = true),
        )
    }

    @Test
    fun `背景補拉進行中畫面問歸案卡並按下開新案，兩邊都走得完`() = screenDuringRefresh {
        deals.assignmentAvailability(DRAFT, onlineNow = true)
        assertNotNull(deals.startOnlineAssignment(DRAFT, DealAssignKind.NEW, shortName = "新案", onlineNow = true))
    }

    /**
     * 主執行緒訂閱草稿頁（`Main.immediate`）時，引擎一通知就當場重讀資料庫。
     * 點移除原因只改記憶體，但通知若在鎖裡發出，一樣會跟背景補拉互等。
     */
    @Test
    fun `背景補拉進行中點了移除原因，畫面當場重讀，兩邊都走得完`() {
        val id = requireNotNull(
            editor.startOnlineTodoAction("todo_a", TodoActionKind.TODO_ACTION_KIND_REMOVE, onlineNow = true),
        )
        screenDuringRefresh {
            val screen = CoroutineScope(Dispatchers.Unconfined)
            screen.launch { editor.onlineRevision.drop(1).collect { vault.draft(DRAFT) } }
            assertTrue(editor.setOnlineTodoRemovalReason(id, SuppressionReason.SUPPRESSION_REASON_ALREADY_HANDLED))
            screen.cancel()
        }
    }

    /** 跨品牌選案以前拿著自己的記憶體鎖讀資料庫；歸案改成先交易後，兩者會互相等。 */
    @Test
    fun `選別的品牌跟歸案同時按，兩邊都走得完`() {
        val choosingBrand = CountDownLatch(1)
        val assigningInTransaction = CountDownLatch(1)
        whileAccepting.set {
            choosingBrand.countDown()
            assigningInTransaction.await(5, TimeUnit.SECONDS)
        }
        val brand = run("跨品牌選案") { deals.startCrossBrand(DRAFT, "brand_b", "") }
        val assign = run("歸案") {
            assertTrue(choosingBrand.await(5, TimeUnit.SECONDS))
            database.transaction {
                assigningInTransaction.countDown()
                deals.startOnlineAssignment(DRAFT, DealAssignKind.NEW, shortName = "新案", onlineNow = true)
            }
        }

        assertBothFinish(brand, assign)
    }

    @Test
    fun `正在收下回答的那一刻補拉進來，蓋不掉它`() {
        val id = acceptDuringRefresh(
            serverChanges = {
                setPending(0, getPending(0).toBuilder().setStatus(PendingStatus.PENDING_STATUS_ANSWERED).setRevision(3))
            },
        ) {
            editor.startOnlinePendingAnswer("pending_a", PendingAnswerKind.PENDING_ANSWER_KIND_NOT_DISCUSSED, onlineNow = true)
        }

        assertEquals(id, editor.onlinePendingAnswerFor("pending_a")?.clientMutationId)
        assertEquals(PendingStatus.PENDING_STATUS_OPEN, vault.pendingCard("pending_a")?.status)
    }

    @Test
    fun `正在收下歸案的那一刻補拉進來，蓋不掉它`() {
        val id = acceptDuringRefresh(
            serverChanges = {
                setDealId("deal_other").setDealShortName("別台的案").setRevision(2)
                    .setAssignmentStatus(DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED)
            },
        ) {
            deals.startOnlineAssignment(DRAFT, DealAssignKind.NEW, shortName = "新案", onlineNow = true)
        }

        assertEquals(id, deals.onlineAssignment(DRAFT)?.clientMutationId)
        assertEquals("", vault.draft(DRAFT)?.dealId)
    }

    @Test
    fun `正在收下信稿決定的那一刻補拉進來，蓋不掉它`() {
        val id = acceptDuringRefresh(
            serverChanges = { setLetters(0, getLetters(0).toBuilder().setSubject("別台的主旨").setRevision(3)) },
        ) {
            editor.startOnlineSuggestionDecision(
                "sug_a",
                SuggestionDecisionKind.SUGGESTION_DECISION_KIND_ACCEPT,
                onlineNow = true,
            )
        }

        assertEquals(id, editor.onlineSuggestionDecisionFor("letter_a")?.clientMutationId)
        assertEquals("原主旨", vault.letter("letter_a")?.subject)
    }

    /** 補拉開著交易停住，畫面在這時候進來做 [screen]，然後補拉繼續往下要引擎鎖。 */
    private fun screenDuringRefresh(screen: () -> Unit) {
        val inTransaction = CountDownLatch(1)
        insideRefreshTransaction = {
            inTransaction.countDown()
            Thread.sleep(PAUSE_MS)
        }
        val background = run("背景補拉") { runBlocking { editor.refresh(DRAFT) } }
        val foreground = run("畫面") {
            assertTrue(inTransaction.await(5, TimeUnit.SECONDS))
            screen()
        }

        assertBothFinish(background, foreground)
    }

    /**
     * 畫面按下動作，判斷完、還沒登記時補拉帶著 [serverChanges] 進來。
     * 補拉要等這一筆登記完才看得到資料庫，所以一定把它算進「還在路上」。
     */
    private fun acceptDuringRefresh(serverChanges: Draft.Builder.() -> Unit, start: () -> String?): String {
        server = seeded(summaryText = "雲端的新結論").toBuilder().apply(serverChanges).build()
        val background = AtomicReference<Task>()
        whileAccepting.set {
            background.set(run("背景補拉") { runBlocking { editor.refresh(DRAFT) } })
            Thread.sleep(PAUSE_MS)
        }
        val id = AtomicReference<String?>()
        val foreground = run("畫面") { id.set(start()) }
        foreground.thread.join(JOIN_MS)
        assertBothFinish(foreground, checkNotNull(background.get()) { "動作沒有被收下" })
        assertEquals("補拉要真的套用過", "雲端的新結論", vault.draft(DRAFT)?.summary?.conclusion)
        return requireNotNull(id.get())
    }

    private class Task(val thread: Thread, val failure: AtomicReference<Throwable?>)

    private fun run(name: String, block: () -> Unit): Task {
        val failure = AtomicReference<Throwable?>()
        return Task(
            thread(name = name, isDaemon = true) { runCatching(block).onFailure(failure::set) },
            failure,
        )
    }

    private fun assertBothFinish(vararg tasks: Task) {
        tasks.forEach { it.thread.join(JOIN_MS) }
        val waiting = tasks.filter { it.thread.isAlive }
        stuck.set(waiting.isNotEmpty())
        assertTrue(
            "互相等住了：" + waiting.joinToString("；") { task ->
                task.thread.name + " " + task.thread.state + " " + task.thread.stackTrace.take(12).joinToString(" ← ")
            },
            waiting.isEmpty(),
        )
        tasks.forEach { task -> task.failure.get()?.let { throw AssertionError("${task.thread.name} 失敗", it) } }
    }

    private fun seeded(summaryText: String): Draft =
        dealLabelDraft(
            draftId = DRAFT,
            dealId = "",
            dealShortName = "",
            status = DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNSPECIFIED,
            brandId = "brand_a",
            brandDisplayName = "山嵐",
            todoList = listOf(
                todoCard {
                    workspaceId = "ws_test"
                    todoId = "todo_a"
                    draftId = DRAFT
                    text = "寄報價"
                    state = TodoState.TODO_STATE_SUGGESTED
                    revision = 1
                },
            ),
        ).toBuilder()
            .setSummary(summary { conclusion = summaryText })
            .addPending(
                pendingQuestion {
                    workspaceId = "ws_test"
                    pendingId = "pending_a"
                    draftId = DRAFT
                    reason = "原話沒有提到是誰核准"
                    status = PendingStatus.PENDING_STATUS_OPEN
                    revision = 2
                },
            )
            .addLetters(
                letter {
                    workspaceId = "ws_test"
                    draftId = DRAFT
                    letterId = "letter_a"
                    channel = LetterChannel.LETTER_CHANNEL_EMAIL
                    subject = "原主旨"
                    revision = 2
                    paragraphs.add(letterParagraph { text = "第一段" })
                },
            )
            .build()

    private companion object {
        const val DRAFT = "draft_a"
        const val PAUSE_MS = 700L
        const val JOIN_MS = 10_000L
    }
}
