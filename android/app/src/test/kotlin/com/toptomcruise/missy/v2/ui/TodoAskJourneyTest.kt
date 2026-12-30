package com.toptomcruise.missy.v2.ui

import android.app.Application
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.testing.WorkManagerTestInitHelper
import com.toptomcruise.missy.v2.Brand
import com.toptomcruise.missy.v2.ChatAction
import com.toptomcruise.missy.v2.ChatCardRef
import com.toptomcruise.missy.v2.ChatCardKind
import com.toptomcruise.missy.v2.ChatFileOutcome
import com.toptomcruise.missy.v2.ChatFileReply
import com.toptomcruise.missy.v2.ChatFileUse
import com.toptomcruise.missy.v2.ChatTodoAskAnswer
import com.toptomcruise.missy.v2.ChatTodoAskAnswerKind
import com.toptomcruise.missy.v2.ChatTurnResponse
import com.toptomcruise.missy.v2.Deal
import com.toptomcruise.missy.v2.DealStage
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.TodoActionKind
import com.toptomcruise.missy.v2.TodoAsk
import com.toptomcruise.missy.v2.TodoCard
import com.toptomcruise.missy.v2.TodoCloseSource
import com.toptomcruise.missy.v2.TodoDue
import com.toptomcruise.missy.v2.TodoDueState
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.TodoAskFakeCloud
import com.toptomcruise.missy.v2.data.account.TestDatabaseDirs
import com.toptomcruise.missy.v2.data.auth.AuthRepository
import com.toptomcruise.missy.v2.data.auth.SessionAccess
import com.toptomcruise.missy.v2.data.auth.SessionPair
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.deal.DealCoordinator
import com.toptomcruise.missy.v2.data.draft.DraftEditor
import com.toptomcruise.missy.v2.data.platform.NetworkMonitor
import com.toptomcruise.missy.v2.data.recording.RecordingRecovery
import com.toptomcruise.missy.v2.data.recording.RecordingRuntime
import com.toptomcruise.missy.v2.data.state.MissyRepository
import com.toptomcruise.missy.v2.data.state.refreshTodoAsks
import com.toptomcruise.missy.v2.data.testVault
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import com.toptomcruise.missy.v2.data.upload.SegmentUploader
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import java.time.Duration
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

/**
 * 票 #543：Missy 要拿出來問的事就是一件待辦。從畫面走：對話框看到、三顆鈕走既有待辦動作、
 * 首頁與商機頁是同一份、過很久也能復原、Missy 自己收掉的看得到依據。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class TodoAskJourneyTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val context: Application = ApplicationProvider.getApplicationContext()
    /** 2026-12-30 10:00（台北）。 */
    private val clock = FixedClock(1_798_596_000_000L)
    private val api = TodoAskFakeCloud()
    private val network = FakeOnlineNetwork()
    private val dir = TestDatabaseDirs.newDir("todo-ask-")
    private val repositoryScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var presenterScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val scale = androidx.compose.runtime.mutableFloatStateOf(1f)
    private lateinit var vault: Vault
    private lateinit var repository: MissyRepository
    private lateinit var presenter: androidx.compose.runtime.MutableState<T1Presenter>

    @Before
    fun setUp() {
        RecordingRuntime.reset()
        vault = testVault(clock)
        api.base.base.brands[BRAND] = Brand.newBuilder().setBrandId(BRAND).setDisplayName("晴禾選品").setRevision(1).build()
        api.base.deals[DEAL] = Deal.newBuilder().setWorkspaceId(WORKSPACE).setDealId(DEAL).setBrandId(BRAND)
            .setBrandDisplayName("晴禾選品").setShortName("五店擴點").setStage(DealStage.DEAL_STAGE_PROPOSAL).setRevision(1).build()
        vault.saveDeal(api.base.deals[DEAL]!!, pending = false)
        repository = buildRepository()
    }

    @After
    fun tearDown() {
        presenterScope.cancel()
        repositoryScope.cancel()
        dir.deleteRecursively()
    }

    private fun ask(quote: String = "下週一預算要送審", over: TodoAsk.Builder.() -> Unit = {}): TodoAsk =
        TodoAsk.newBuilder()
            .setReason("下週一預算送審，報價還沒確認送出。")
            .setDoneLabel("送了").setNotYetLabel("還沒").setSkipLabel("不用送")
            .setSurfacedDate("2026-12-30")
            .setQuote(quote).setQuoteDraftId(DRAFT)
            .setQuoteOccurredAt(com.google.protobuf.Timestamp.newBuilder().setSeconds(1_798_509_600L))
            .apply(over)
            .build()

    private fun todo(id: String = TODO, text: String = "寄報價給林經理", dueDate: String = "2026-12-30", ask: TodoAsk? = ask()): TodoCard =
        TodoCard.newBuilder()
            .setTodoId(id).setDraftId(DRAFT).setDealId(DEAL).setDealShortName("五店擴點")
            .setText(text).setState(TodoState.TODO_STATE_ADDED).setRevision(1)
            .apply {
                if (dueDate.isNotEmpty()) setDue(TodoDue.newBuilder().setState(TodoDueState.TODO_DUE_STATE_FIXED).setDueDate(dueDate))
                if (ask != null) setAsk(ask)
            }
            .build()

    /** 這場會議整理好的草稿（帶那件待辦）已經在手機上，逐字稿有客戶那句話。 */
    private fun arrive(vararg todos: TodoCard) {
        val draft = Draft.newBuilder().setWorkspaceId(WORKSPACE).setDraftId(DRAFT).setRecordingId("rec_1")
            .setBrandId(BRAND).setDealId(DEAL).setRevision(1).addAllTodos(todos.toList()).build()
        api.base.base.draft = draft
        vault.saveDraft(draft)
        vault.appendTranscriptLine("rec_1", 0, 0, "A", 0, 900L, "下週一預算要送審，")
    }

    @Test
    fun 對話框看到那件待辦_原話只有本機逐字稿找得到才標() {
        arrive(todo(), todo("todo_other", "寄導入時程", ask = ask(quote = "客戶沒有講過這句")))
        show()
        openChat()
        settle { exists("todo-ask:$TODO") && exists("todo-ask:todo_other") && label(TODO).endsWith("原話") }
        assertTrue("今天到期直寫", count("今天到期") > 0)
        assertEquals("看會議", label("todo_other"))
        listOf("晴禾選品・五店擴點", "寄報價給林經理", "下週一預算送審", "送了", "還沒", "不用送").forEach {
            assertTrue("畫面沒有：$it", count(it) > 0)
        }
        assertEquals("頭像已經看得出是誰說的", 0, count("Missy 問你"))
    }

    @Test
    fun 送了_首頁立刻收掉_窗內復原什麼都不送_送出後過很久仍可復原() {
        arrive(todo())
        show()
        settle { homeDue() == listOf(TODO) }
        openChat()
        settle { exists("todo-ask-done:$TODO") }

        click("todo-ask-done:$TODO")
        settle { exists("todo-ask-undo:$TODO") && homeDue().isEmpty() }
        click("todo-ask-undo:$TODO")
        settle { exists("todo-ask-done:$TODO") && homeDue() == listOf(TODO) }
        flush()
        assertEquals("窗內復原什麼都不該送", 0, api.base.base.sentMutations.size)

        click("todo-ask-done:$TODO")
        settle { exists("todo-ask-undo:$TODO") }
        assertEquals("同畫面只能有卡片上那一顆復原", 1, count("復原"))
        flush()
        settle { count("階段從「提案／報價」改為「議價」") > 0 }
        assertEquals(1, count("復原"))
        assertEquals(TodoState.TODO_STATE_DONE, api.todo(TODO).state)

        clock.now += 3_600_000L
        click("todo-ask-undo:$TODO")
        flush()
        settle { exists("todo-ask-done:$TODO") && count("已復原") > 0 }
        assertEquals(TodoState.TODO_STATE_ADDED, api.todo(TODO).state)
        assertEquals(TodoState.TODO_STATE_ADDED, vault.todo(TODO)!!.state)
    }

    @Test
    fun 還沒_說好改天就直接改日期_復原把日期改回去() {
        arrive(todo(ask = ask { notYetDueDate = "2027-01-03" }))
        show()
        openChat()
        settle { exists("todo-ask-not_yet:$TODO") }

        click("todo-ask-not_yet:$TODO")
        settle { vault.todo(TODO)!!.due.dueDate == "2027-01-03" && exists("todo-ask-result:$TODO") && count("改天再拿出來") > 0 }
        assertTrue(homeDue().isEmpty())

        click("todo-ask-undo:$TODO")
        flush()
        settle { exists("todo-ask-not_yet:$TODO") }
        assertEquals("2026-12-30", api.todo(TODO).due.dueDate)
        assertEquals(listOf(TODO), homeDue())
    }

    @Test
    fun 還沒_沒有說哪天就稍後到明天() {
        arrive(todo())
        show()
        openChat()
        settle { exists("todo-ask-not_yet:$TODO") }
        click("todo-ask-not_yet:$TODO")
        flush()
        settle { exists("todo-ask-result:$TODO") && count("再拿出來") > 0 }
        // 2026-12-31 09:00（台北）。
        assertEquals(1_798_678_800L, api.todo(TODO).snoozedUntil.seconds)
        assertTrue(homeDue().isEmpty())
    }

    @Test
    fun 首頁剛完成就打開對話框_也只有卡片上那一顆復原() {
        arrive(todo())
        show()
        settle { homeDue() == listOf(TODO) }
        openChat()
        settle { exists("todo-ask-done:$TODO") }
        compose.runOnUiThread { presenter.value.closeMissy() }
        compose.runOnUiThread { presenter.value.todo(TODO, TodoActionKind.TODO_ACTION_KIND_COMPLETE) }
        settle { count("已完成「寄報價給林經理」") > 0 }
        openChat()
        settle { exists("todo-ask-undo:$TODO") }
        assertEquals(1, count("復原"))
        assertEquals("他在首頁完成的，沒按卡片上的鈕，不能出現按鈕的字", 0, count("送了"))
    }

    @Test
    fun 按過又復原_之後在首頁完成_不冒出按鈕泡泡() {
        arrive(todo())
        show()
        openChat()
        click("todo-ask-done:$TODO")
        click("todo-ask-undo:$TODO")
        flush()
        settle { exists("todo-ask-done:$TODO") }
        compose.runOnUiThread { presenter.value.closeMissy() }
        compose.runOnUiThread { presenter.value.todo(TODO, TodoActionKind.TODO_ACTION_KIND_COMPLETE) }
        flush()
        openChat()
        settle { exists("todo-ask-undo:$TODO") }
        assertEquals(0, count("送了"))
    }

    @Test
    fun 稍後時間到了還沒輪到名額_對話框不再問() {
        arrive(todo())
        show()
        openChat()
        settle { exists("todo-ask-done:$TODO") }
        compose.runOnUiThread { presenter.value.closeMissy() }
        api.put(waiting())

        openChat()
        settle { count("好，改天再拿出來。") > 0 }
        assertFalse(exists("todo-ask-done:$TODO"))
    }

    @Test
    fun 還在等名額而對話裡沒出現過的_不排進對話框() {
        arrive(waiting())
        show()
        openChat()
        settle { api.listCalls > 0 }
        assertFalse(exists("todo-ask:$TODO"))
    }

    /** 回過「還沒」、稍後時間已過、雲端還沒給名額的那一張。 */
    private fun waiting(): TodoCard = todo(ask = ask { setSurfacedDate(""); setAwaitingTurn(true) }).toBuilder()
        .setSnoozedUntil(com.google.protobuf.Timestamp.newBuilder().setSeconds(1_798_590_000L))
        .setRevision(2)
        .build()

    @Test
    fun 不用送_移除_復原回到待辦() {
        arrive(todo())
        show()
        openChat()
        settle { exists("todo-ask-skip:$TODO") }
        click("todo-ask-skip:$TODO")
        flush()
        settle { count("以後不再拿出這件事") > 0 }
        assertEquals(TodoState.TODO_STATE_DISMISSED, api.todo(TODO).state)
        click("todo-ask-undo:$TODO")
        flush()
        settle { exists("todo-ask-skip:$TODO") }
        assertEquals(TodoState.TODO_STATE_ADDED, api.todo(TODO).state)
    }

    @Test
    fun 會到成交時先問_按了才改階段() {
        api.completeResult = "要標成成交嗎？我還沒幫你改。"
        api.completeNeedsWon = true
        arrive(todo())
        show()
        openChat()
        settle { exists("todo-ask-done:$TODO") }
        click("todo-ask-done:$TODO")
        flush()
        settle { exists("todo-ask-won:$TODO") }
        assertEquals(DealStage.DEAL_STAGE_PROPOSAL, api.base.deals[DEAL]!!.stage)
        click("todo-ask-won:$TODO")
        settle { api.base.deals[DEAL]!!.stage == DealStage.DEAL_STAGE_WON }
    }

    @Test
    fun 還沒到期的不上首頁也不問() {
        arrive(todo(dueDate = "2027-01-05", ask = ask { surfacedDate = "" }))
        show()
        openChat()
        settle { api.listCalls > 0 }
        assertFalse(exists("todo-ask:$TODO"))
        assertTrue(homeDue().isEmpty())
    }

    @Test
    fun Missy改寫提問待辦_按卡片回答_都不拿去學詞() {
        // 票 #578 只學使用者自己改的字；Missy 寫入、更新待辦和卡片上的回答都不算。
        api.base.base.judged = { listOf(it.before to it.after) }
        arrive(todo())
        show()
        api.put(todo(text = "寄報價給王經理").toBuilder().setRevision(2).build())
        runBlocking { repository.refreshTodoAsks() }
        assertEquals("寄報價給王經理", vault.todo(TODO)!!.text)
        openChat()
        click("todo-ask-done:$TODO")
        flush()
        settle { api.todo(TODO).state == TodoState.TODO_STATE_DONE }
        // 判斷在背景執行緒送出：留時間給它，沒送才算數。
        Thread.sleep(500)
        compose.waitForIdle()

        assertTrue("不該送去判斷：${api.base.base.judgeCalls}", api.base.base.judgeCalls.isEmpty())
        assertTrue("詞表不該多東西：${vault.rememberedTerms()}", vault.rememberedTerms().isEmpty())
    }

    @Test
    fun Missy收掉舊會議那件_回到前景首頁不再列_商機頁帶依據可復原() {
        arrive(todo(ask = null))
        show()
        settle { homeDue() == listOf(TODO) }
        api.put(
            todo(ask = null).toBuilder().setState(TodoState.TODO_STATE_DONE).setRevision(2)
                .setCloseSource(TodoCloseSource.newBuilder().setSuggestionId("missy:draft_new").setQuote("報價昨天寄了"))
                .build(),
        )
        compose.runOnUiThread { presenter.value.setForeground(true) }
        settle { homeDue().isEmpty() }

        compose.runOnUiThread { presenter.value.openBrand(BRAND) }
        settle { presenter.value.ui.value.brandPage?.brandId == BRAND }
        compose.runOnUiThread { presenter.value.openDeal(DEAL) }
        settle { exists("todo-reopen:$TODO") && count("依據：報價昨天寄了") > 0 }
        click("todo-reopen:$TODO")
        flush()
        settle { !exists("todo-receipt:$TODO") }
        assertEquals(TodoState.TODO_STATE_ADDED, api.todo(TODO).state)
        settle { homeDue() == listOf(TODO) }
    }

    @Test
    fun 沒有草稿的待辦被收掉再復原_稍後時間跟雲端一樣() {
        val until = com.google.protobuf.Timestamp.newBuilder().setSeconds(clock.nowMs() / 1000 + 86_400).build()
        val closed = todo(ask = null).toBuilder().setDraftId("").setState(TodoState.TODO_STATE_DONE).setRevision(3)
            .setCloseSource(TodoCloseSource.newBuilder().setSuggestionId("missy:draft_new").setQuote("報價昨天寄了"))
            .build()
        vault.saveTodo(closed)
        api.base.todos[TODO] = closed
        api.restoredSnooze = until
        repository.todoActionOnline(TODO, TodoActionKind.TODO_ACTION_KIND_ADD)!!
        flush()
        assertEquals(until, vault.todo(TODO)!!.snoozedUntil)
        assertEquals(TodoState.TODO_STATE_ADDED, vault.todo(TODO)!!.state)
    }

    @Test
    fun 舊版雲端沒有這個端點_對話照常() {
        api.oldCloud = true
        arrive(todo(ask = null))
        show()
        openChat()
        settle { api.listCalls > 0 }
        assertFalse(exists("todo-ask:$TODO"))
    }

    @Test
    fun 打字說寄出去了_卡片留在原位_他那句就是回答_下面接結果卡_重開也一樣() {
        arrive(todo())
        show()
        openChat()
        settle { exists("todo-ask-done:$TODO") }
        api.base.base.chatModel = { answer(ChatTodoAskAnswerKind.CHAT_TODO_ASK_ANSWER_KIND_DONE, "好，記下了。") }

        type("寄出去了")
        settle { exists("todo-ask-undo:$TODO") }
        assertTrue("手機要告訴雲端自己能照打字回答", api.base.base.chatCalls.last().acceptsTodoAnswers)
        assertTypedAnswer("寄出去了")
        flush()
        assertEquals(TodoState.TODO_STATE_DONE, api.todo(TODO).state)
        settle { count("階段從「提案／報價」改為「議價」") > 0 }
        assertTrue(homeDue().isEmpty())

        restart()
        settle { exists("todo-ask-undo:$TODO") && count("階段從「提案／報價」改為「議價」") > 0 }
        assertTypedAnswer("寄出去了")

        click("todo-ask-undo:$TODO")
        flush()
        settle { exists("todo-ask-done:$TODO") }
        assertEquals(TodoState.TODO_STATE_ADDED, api.todo(TODO).state)
    }

    /** 卡片在上、他的話在中、結果卡在下；沒有替他補的泡泡，也沒有 Missy 另外回一句。 */
    private fun assertTypedAnswer(said: String) {
        assertEquals("他打的話只出現一次", 1, count(said))
        assertEquals("他沒按按鈕，不能出現按鈕的字", 0, count("送了"))
        assertEquals("結果卡就是回應，不另外回一句", 0, count("好，記下了。"))
        assertEquals(1, count("復原"))
        assertTrue("提問卡要留在原本的位置", top("todo-ask:$TODO") < textTop(said))
        assertTrue("結果卡接在他那句話下面", textTop(said) < top("todo-ask-result:$TODO"))
    }

    @Test
    fun 按鈕回答過_之後聊了別的_重開後順序和內容不變() {
        arrive(todo())
        show()
        openChat()
        click("todo-ask-skip:$TODO")
        flush()
        settle { count("以後不再拿出這件事") > 0 }
        api.base.base.chatModel = { ChatTurnResponse.newBuilder().setReply("今天沒有下雨。").build() }
        type("今天天氣好嗎")
        settle { count("今天沒有下雨。") > 0 }

        restart()
        settle { exists("todo-ask:$TODO") && count("今天沒有下雨。") > 0 }
        assertEquals("他按過「不用送」，泡泡照舊只有一顆", 1, count("不用送"))
        assertTrue(top("todo-ask:$TODO") < textTop("不用送"))
        assertTrue(textTop("不用送") < textTop("今天天氣好嗎"))
        assertEquals(1, count("復原"))
    }

    @Test
    fun 沒有網路時重開_提問卡和打字回答的結果照舊在原位() {
        arrive(todo())
        show()
        openChat()
        settle { exists("todo-ask-done:$TODO") }
        api.base.base.chatModel = { answer(ChatTodoAskAnswerKind.CHAT_TODO_ASK_ANSWER_KIND_DONE, "好，記下了。") }
        type("寄出去了")
        flush()
        settle { count("階段從「提案／報價」改為「議價」") > 0 }

        compose.runOnUiThread { network.flow.value = false }
        restart()
        settle { exists("todo-ask:$TODO") && exists("todo-ask-result:$TODO") }
        assertTypedAnswer("寄出去了")
        settle { count("原話") > 0 }
    }

    private fun restart() {
        compose.runOnUiThread { presenter.value.closeMissy() }
        repository = buildRepository()
        compose.runOnUiThread { presenter.value = newPresenter() }
        compose.waitForIdle()
        openChat()
    }

    @Test
    fun 打字說還沒並講了哪一天_改到那天_只有一顆復原() {
        arrive(todo())
        show()
        openChat()
        settle { exists("todo-ask-not_yet:$TODO") }
        api.base.base.chatModel = {
            answer(ChatTodoAskAnswerKind.CHAT_TODO_ASK_ANSWER_KIND_NOT_YET, "", dueDate = "2027-01-06")
        }

        type("還沒，下週三寄")
        settle { vault.todo(TODO)!!.due.dueDate == "2027-01-06" && count("改天再拿出來") > 0 }
        assertEquals(1, count("復原"))
        assertEquals("2027-01-06", api.todo(TODO).due.dueDate)
        assertTrue(homeDue().isEmpty())
    }

    @Test
    fun 打字回答已經在別處處理掉的那件_照實說_不說記下了() {
        arrive(todo())
        show()
        openChat()
        settle { exists("todo-ask-done:$TODO") }
        compose.runOnUiThread { presenter.value.todo(TODO, TodoActionKind.TODO_ACTION_KIND_REMOVE) }
        flush()
        api.base.base.chatModel = { answer(ChatTodoAskAnswerKind.CHAT_TODO_ASK_ANSWER_KIND_DONE, "好，記下了。") }

        type("寄出去了")
        settle { count("這件待辦已經處理過了") > 0 }
        assertEquals(0, count("好，記下了。"))
        assertEquals(TodoState.TODO_STATE_DISMISSED, api.todo(TODO).state)
    }

    @Test
    fun 打別的話_回覆接在提問卡下面() {
        arrive(todo())
        show()
        openChat()
        settle { exists("todo-ask-done:$TODO") }
        api.base.base.chatModel = { ChatTurnResponse.newBuilder().setReply("今天沒有下雨。").build() }

        type("今天天氣好嗎")
        settle { count("今天沒有下雨。") > 0 }
        assertTrue("新的話要接在提問卡下面", textTop("今天天氣好嗎") > top("todo-ask:$TODO"))
        assertTrue(textTop("今天沒有下雨。") > textTop("今天天氣好嗎"))

        restart()
        settle { exists("todo-ask-done:$TODO") && count("今天沒有下雨。") > 0 }
        assertTrue("還沒回答的卡重開後不能搬到最下面", textTop("今天天氣好嗎") > top("todo-ask:$TODO"))
    }

    @Test
    fun 提問卡只是位置紀錄_不佔剛剛拿出的卡片() {
        show()
        openChat()
        api.base.base.chatModel = {
            ChatTurnResponse.newBuilder().setReply("在這裡。")
                .addCards(ChatCardRef.newBuilder().setKind(ChatCardKind.CHAT_CARD_KIND_BRAND).setId(BRAND)).setTotal(1).build()
        }
        type("晴禾那家")
        settle { count("在這裡。") > 0 }
        compose.runOnUiThread { presenter.value.closeMissy() }
        arrive(todo())
        openChat()
        settle { exists("todo-ask-done:$TODO") }
        api.base.base.chatModel = { ChatTurnResponse.newBuilder().setReply("好。").build() }

        type("剛剛那家")
        settle { count("好。") > 0 }
        assertEquals(listOf(BRAND to 1), api.base.base.chatCalls.last().recentCardsList.map { it.id to it.turnsAgo })
    }

    private fun answer(kind: ChatTodoAskAnswerKind, done: String, dueDate: String = "", todoId: String = TODO): ChatTurnResponse =
        ChatTurnResponse.newBuilder()
            .setDoneReply(done)
            .addActions(
                ChatAction.newBuilder().setAction("todoAsk.answer").setTodoAskAnswer(
                    ChatTodoAskAnswer.newBuilder().setTodoId(todoId).setKind(kind).setDueDate(dueDate).setText("寄報價給林經理"),
                ),
            )
            .build()

    private fun type(text: String) {
        compose.onNodeWithTag("chat-input").performTextInput(text)
        compose.onNodeWithTag("chat-send").performClick()
        compose.waitForIdle()
    }

    private fun top(tag: String): Float = compose.onNodeWithTag(tag).fetchSemanticsNode().positionInRoot.y

    private fun textTop(text: String): Float = compose.onAllNodes(
        SemanticsMatcher("含 $text") { node ->
            node.config.getOrNull(SemanticsProperties.Text).orEmpty()
                .any { it.text.replace("\u2060", "").replace("\u00A0", " ").contains(text) }
        },
        useUnmergedTree = true,
    ).fetchSemanticsNodes().last().positionInRoot.y

    /** 對話框、首頁、商機頁的畫面（送審前給協調者看）：build/reports/todo-ask-543/。 */
    @Test
    fun 三處畫面截圖() {
        val second = todo("todo_plan", "寄導入時程給林經理", ask = ask(quote = "") { reason = "快進議價，導入時程還沒給。" })
        val closed = todo("todo_old", "補寄規格表", ask = null).toBuilder().setState(TodoState.TODO_STATE_DONE)
            .setCloseSource(TodoCloseSource.newBuilder().setSuggestionId("missy:$DRAFT").setQuote("林經理說規格表已經收到"))
            .build()
        arrive(todo(), second, closed)
        show()
        settle { homeDue().isNotEmpty() }
        capture("home")
        openChat()
        settle { exists("todo-ask:$TODO") && label(TODO).endsWith("原話") }
        capture("chat-asked")
        click("todo-ask-done:$TODO")
        flush()
        settle { count("階段從「提案／報價」改為「議價」") > 0 }
        capture("chat-done")
        compose.runOnUiThread { presenter.value.closeMissy() }
        compose.runOnUiThread { presenter.value.openBrand(BRAND) }
        settle { presenter.value.ui.value.brandPage?.brandId == BRAND }
        compose.runOnUiThread { presenter.value.openDeal(DEAL) }
        settle { exists("todo-reopen:todo_old") }
        compose.onNodeWithTag("todo-reopen:todo_old").performScrollTo()
        capture("deal")
    }

    /** 打字回答前後與重開後（給協調者看）。 */
    @Test
    fun 打字回答截圖() {
        arrive(todo())
        show()
        openChat()
        settle { exists("todo-ask:$TODO") && label(TODO).endsWith("原話") }
        api.base.base.chatModel = { answer(ChatTodoAskAnswerKind.CHAT_TODO_ASK_ANSWER_KIND_DONE, "好，記下了。") }
        type("寄出去了")
        settle { exists("todo-ask-undo:$TODO") }
        flush()
        settle { count("階段從「提案／報價」改為「議價」") > 0 }
        capture("typed")
        restart()
        settle { exists("todo-ask-undo:$TODO") && label(TODO).endsWith("原話") }
        capture("typed-restart")
    }

    private fun capture(name: String) {
        val out = java.io.File("build/reports/todo-ask-543").apply { mkdirs() }
        val sizes = mutableListOf<Long>()
        for (fontScale in listOf(1f, 1.3f)) {
            setFontScale(fontScale)
            val view = ShadowDialog.getLatestDialog()?.takeIf { it.isShowing }?.window?.decorView
                ?: compose.activity.window.decorView
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            compose.runOnUiThread { view.draw(Canvas(bitmap)) }
            val file = java.io.File(out, "$name-${(fontScale * 100).toInt()}.png")
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            sizes += file.length()
        }
        assertTrue("$name 的 130% 沒有放大", sizes[0] != sizes[1])
        setFontScale(1f)
    }

    /** 底部面板是另一個視窗：只換 LocalDensity 影響不到它，要連系統字級一起換。 */
    @Suppress("DEPRECATION")
    private fun setFontScale(fontScale: Float) {
        scale.floatValue = fontScale
        compose.runOnUiThread {
            val resources = listOfNotNull(
                compose.activity.resources,
                ShadowDialog.getLatestDialog()?.context?.resources,
            )
            resources.forEach { target ->
                val config = Configuration(target.configuration).also { it.fontScale = fontScale }
                target.updateConfiguration(config, target.displayMetrics)
            }
        }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        compose.waitForIdle()
    }

    @Test
    fun 正在問的時候附檔案再接著問_檔案照常回答_那件沒被回答也沒不見() {
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        java.io.File(context.filesDir, "chat-files").deleteRecursively()
        arrive(todo())
        api.base.base.chatModel = { request ->
            val reply = ChatFileReply.newBuilder().setUse(ChatFileUse.CHAT_FILE_USE_ANSWER)
            if (request.hasFile()) {
                val said = if (request.messagesList.last().text.contains("交期")) "交期 14 天。" else "保固 3 年。"
                ChatTurnResponse.newBuilder().setReply(said).setFile(reply.setOutcome(ChatFileOutcome.CHAT_FILE_OUTCOME_READ)).build()
            } else {
                ChatTurnResponse.newBuilder().setFile(reply.setOutcome(ChatFileOutcome.CHAT_FILE_OUTCOME_NEEDED)).build()
            }
        }
        show()
        openChat()
        settle { exists("todo-ask:$TODO") }
        val image = ByteArrayOutputStream().also {
            Bitmap.createBitmap(600, 400, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it)
        }.toByteArray()
        val files = presenter.value.chatFilePlatform
        files.photos = { files.take("型錄.png", image.size.toLong(), { ByteArrayInputStream(image) }) }
        compose.onNodeWithTag("chat-attach").performClick()
        settle { exists("chat-pick-photo") }
        compose.onNodeWithTag("chat-pick-photo").performClick()
        settle { exists("chat-attached") }

        type("保固幾年？")
        settle { count("保固 3 年。") > 0 }
        type("那交期呢？")
        settle { count("交期 14 天。") > 0 }
        flush()

        listOf("todo-ask:$TODO", "todo-ask-done:$TODO", "todo-ask-not_yet:$TODO", "todo-ask-skip:$TODO")
            .forEach { assertTrue("提問卡少了：$it", exists(it)) }
        assertEquals(TodoState.TODO_STATE_ADDED, vault.todo(TODO)!!.state)
        assertEquals(0, api.base.base.sentMutations.size)
        assertTrue(api.base.base.chatCalls.all { it.acceptsTodoAnswers })
    }

    private fun show() {
        presenter = mutableStateOf(newPresenter())
        compose.setContent {
            val density = androidx.compose.ui.platform.LocalDensity.current
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.compose.ui.platform.LocalDensity provides
                    androidx.compose.ui.unit.Density(density.density, scale.floatValue),
            ) { MissyTheme { T1App(presenter.value) } }
        }
        compose.waitForIdle()
    }

    private fun openChat() {
        compose.runOnUiThread { presenter.value.openMissy() }
        settle { exists("chat-panel") }
    }

    private fun click(tag: String) {
        settle { exists(tag) }
        compose.onNodeWithTag(tag).performScrollTo().performClick()
        compose.waitForIdle()
    }

    /** 4 秒窗過了才送。 */
    private fun flush() {
        clock.now += 5_000L
        runBlocking { repository.flushOnlineTodoActions() }
        compose.waitForIdle()
    }

    private fun settle(predicate: () -> Boolean) {
        runCatching {
            compose.waitUntil(10_000) {
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
                compose.waitForIdle()
                predicate()
            }
        }
        compose.waitForIdle()
        assertTrue(
            "沒等到：asks=${presenter.value.ui.value.missy?.chat?.todoAsks} home=${homeDue()} " +
                "notice=${presenter.value.ui.value.missy?.chat?.notice}",
            predicate(),
        )
    }

    private fun homeDue(): List<String> = presenter.value.ui.value.home.dueTodos.map { it.todoId }

    private fun exists(tag: String) = compose
        .onAllNodes(SemanticsMatcher(tag) { it.config.getOrNull(SemanticsProperties.TestTag) == tag })
        .fetchSemanticsNodes().isNotEmpty()

    private fun label(todoId: String): String = compose
        .onAllNodes(SemanticsMatcher("source") { it.config.getOrNull(SemanticsProperties.TestTag) == "todo-ask-source:$todoId" })
        .fetchSemanticsNodes().firstOrNull()
        ?.config?.getOrNull(SemanticsProperties.ContentDescription).orEmpty().joinToString().removePrefix("查看來源：")

    private fun count(text: String): Int = compose.onAllNodes(
        SemanticsMatcher("含 $text") { node ->
            node.config.getOrNull(SemanticsProperties.Text).orEmpty()
                .any { it.text.replace("\u2060", "").replace("\u00A0", " ").contains(text) }
        },
        useUnmergedTree = true,
    ).fetchSemanticsNodes().size

    private fun buildRepository() = MissyRepository(
        vault = vault,
        editor = DraftEditor(vault, api, clock, schedule = {}),
        processor = ProcessingCoordinator(
            vault = vault,
            api = api,
            uploader = SegmentUploader(api) { emptyList() },
            clock = clock,
            timezone = { "Asia/Taipei" },
            onDraftReady = {},
        ),
        clock = clock,
        appContext = context,
        connectivity = network,
        workspaceId = WORKSPACE,
        deviceId = { "dev_test" },
        auth = AuthRepository(api, FakeAuthSession(), { _, _ -> "id-token" }, "client-id"),
        recovery = RecordingRecovery(dir, vault),
        scope = repositoryScope,
        zone = { java.time.ZoneId.of("Asia/Taipei") },
        storageAvailableBytes = { Long.MAX_VALUE / 4 },
        cloudApi = api,
        deals = DealCoordinator(vault = vault, api = api, clock = clock),
    )

    private fun newPresenter(): T1Presenter {
        presenterScope.cancel()
        presenterScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        return T1Presenter(
            repository,
            AuthRepository(api, FakeAuthSession(), { _, _ -> "id-token" }, "client-id"),
            context,
            presenterScope,
            clock = clock,
        )
    }

    private class FakeOnlineNetwork : NetworkMonitor {
        val flow = MutableStateFlow(true)
        override val online: Flow<Boolean> = flow
        override fun isOnlineNow(): Boolean = flow.value
    }

    private class FakeAuthSession : SessionAccess {
        private var current: SessionPair? = SessionPair("tok", WORKSPACE)
        override fun session(): SessionPair? = current
        override fun deviceId(): String = "dev_test"
        override fun save(pair: SessionPair) { current = pair }
        override fun clear() { current = null }
    }

    private companion object {
        const val WORKSPACE = "ws_test"
        const val BRAND = "brand_qinghe"
        const val DEAL = "deal_wudian"
        const val DRAFT = "draft_rec_1"
        const val TODO = "todo_quote"
    }
}
