package com.toptomcruise.missy.v2.ui

import android.app.Application
import android.os.Looper
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import com.toptomcruise.missy.v2.BrandFact
import com.toptomcruise.missy.v2.BrandFactState
import com.toptomcruise.missy.v2.ContainerOwner
import com.toptomcruise.missy.v2.Deal
import com.toptomcruise.missy.v2.DealSnapshot
import com.toptomcruise.missy.v2.MainActivity
import com.toptomcruise.missy.v2.PendingAnswerKind
import com.toptomcruise.missy.v2.TodoActionKind
import com.toptomcruise.missy.v2.TodoCard
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.AppContainer
import com.toptomcruise.missy.v2.data.account.AccountSwitchTestBase
import com.toptomcruise.missy.v2.data.draft.LetterActionKind
import com.toptomcruise.missy.v2.data.draft.timestampFromEpochMillis
import com.toptomcruise.missy.v2.todoCard
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 真的 [MainActivity] 用的 Application：container 換成接假雲端的那一個。 */
class LeaveTestApp : Application(), ContainerOwner {
    override lateinit var container: AppContainer
}

/**
 * 票 #364：離開 App 時還在 4 秒復原窗的動作立刻送出；重建 Activity（切深淺色）停在原頁、打到一半的字還在。
 * 走真的 MainActivity、AppContainer 與帳號那一組，只換雲端、session 與資料庫驅動。
 * 時鐘固定不動：沒有離開 App 的話，復原窗永遠不到期。
 */
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = LeaveTestApp::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class LeaveAppActivityTest : AccountSwitchTestBase() {
    @get:Rule
    val compose = createEmptyComposeRule()

    override val appClock get() = clock
    private var scenario: ActivityScenario<MainActivity>? = null

    @After
    fun closeActivity() {
        scenario?.close()
    }

    @Test
    fun 按下完成類動作後馬上離開App_雲端立刻各收到一次_回來不重送() {
        val app = startApp()
        val account = app.currentAccount()
        seedServerDraft(account)
        launchActivity()
        val repository = account.repository
        val ids = listOf(
            repository.todoActionOnline("todo_reference", TodoActionKind.TODO_ACTION_KIND_REPLY, replyText = "這週五前"),
            repository.pendingAnswerOnline("pending_ws_jia", PendingAnswerKind.PENDING_ANSWER_KIND_NOT_DISCUSSED),
            repository.letterActionOnline("letter_ws_jia", LetterActionKind.SUBJECT, text = "新的主旨"),
        ).map { requireNotNull(it) { "沒有收下這個動作" } }
        assertEquals("沒離開之前照舊等 4 秒", emptyList<String>(), sent())

        leave()
        await({ "離開後沒有送：${sent()}" }) { sent().size >= ids.size }
        comeBack()
        clock.now += 4_000
        runBlocking { repository.flushOnlineActions() }
        leave()
        settle()

        assertEquals(ids.sorted(), sent().sorted())
    }

    @Test
    fun 信稿打到一半就離開App_那一版立刻送出一次() {
        startMail()
        open("letter-open:SUBJECT:letter_ws_jia")
        type("離開前打的主旨")

        leave()
        await({ "離開後沒有送：${sent()}" }) { sent().isNotEmpty() }
        settle()

        assertEquals(1, sent().size)
    }

    @Test
    fun 排在上一筆後面的改字_離開App時也一起送出() {
        startMail()
        open("letter-open:SUBJECT:letter_ws_jia")
        type("新的主旨")
        open("letter-open:BODY:letter_ws_jia")
        type("新的內文")

        leave()
        await({ "兩欄都要送出：${sent()}" }) { sent().size >= 2 }
        settle()

        assertEquals(2, sent().toSet().size)
        assertEquals(2, sent().size)
    }

    @Test
    fun 更新狀況按完成後馬上離開App_立刻套用一次_回來沒有復原可按() {
        startDeal()
        openStatusCompose()
        type("客戶說先暫緩")
        compose.onNodeWithTag("status-submit").performClick()
        waitTag("deal-update-card:sugg_1")
        compose.onNodeWithTag("deal-update-open:sugg_1").performScrollTo().performClick()
        waitTag("status-pager-seg:1")
        compose.onNodeWithTag("status-pager-seg:1").performClick()
        waitTag("status-pager-complete")
        compose.onNodeWithTag("status-pager-complete").performClick()
        compose.waitUntilAtLeastOneExists(hasText("復原") and hasClickAction(), 10_000)
        val api = cloud(WORKSPACE).reference.fallback
        assertEquals("沒離開之前照舊等 4 秒", 0, api.updateApplyCalls.size)

        leave()
        await({ "離開後沒有套用" }) { api.updateApplyCalls.isNotEmpty() }
        comeBack()
        compose.waitForIdle()

        assertEquals(1, api.updateApplyCalls.size)
        assertEquals(0, compose.onAllNodes(hasText("復原") and hasClickAction()).fetchSemanticsNodes().size)
    }

    @Test
    fun 切換深淺色重建後停在原頁_更新狀況打到一半的字還在_也不算離開App() {
        val app = startDeal()
        openStatusCompose()
        type("打到一半的狀況")
        seedServerDraft(app.currentAccount())
        assertNotNull(
            app.currentAccount().repository
                .todoActionOnline("todo_reference", TodoActionKind.TODO_ACTION_KIND_REPLY, replyText = "這週五前"),
        )

        requireNotNull(scenario).recreate()
        compose.waitForIdle()
        settle()

        waitTag("missy-screen:Deal")
        compose.waitUntilAtLeastOneExists(hasTestTag("status-input"), 10_000)
        val input = compose.onNodeWithTag("status-input").fetchSemanticsNode()
        assertEquals("打到一半的狀況", input.config.getOrNull(SemanticsProperties.EditableText)?.text)
        assertEquals("重建畫面不是離開 App", emptyList<String>(), sent())
    }

    @Test
    fun 品牌清單重建後停在原頁_搜尋與新增品牌打到一半的字還在() {
        startDeal()
        onScreen { openBrands() }
        waitTag("brand-search")
        typeIn("brand-search", "晴")
        compose.onNodeWithTag("brand-add").performClick()
        waitTag("brand-name-input")
        typeIn("brand-name-input", "打到一半的品牌")

        recreate()

        waitTag("missy-screen:BrandList")
        waitTag("brand-name-input")
        assertEquals("打到一半的品牌", textIn("brand-name-input"))
        assertEquals("晴", textIn("brand-search"))
    }

    @Test
    fun 改品牌名稱打到一半_重建後停在品牌頁_字還在() {
        startDeal()
        onScreen { openBrand(BRAND) }
        waitTag("brand-title")
        compose.onNodeWithTag("brand-title").performClick()
        waitTag("brand-name-input")
        typeIn("brand-name-input", "晴禾選品二")

        recreate()

        waitTag("missy-screen:Brand")
        waitTag("brand-name-input")
        assertEquals("晴禾選品二", textIn("brand-name-input"))
    }

    @Test
    fun 信稿打到一半滑掉App_送出途中畫面收掉_雲端只收到一次() {
        startMail()
        open("letter-open:SUBJECT:letter_ws_jia")
        type("離開前打的主旨")
        val gate = CompletableDeferred<Unit>()
        cloud(WORKSPACE).gate = gate

        leave()
        await({ "離開後沒有送" }) { sent().isNotEmpty() }
        requireNotNull(scenario).moveToState(Lifecycle.State.DESTROYED)
        settle()
        gate.complete(Unit)
        settle()
        flushLater()

        assertEquals(1, sent().size)
    }

    @Test
    fun 信稿打到一半切深淺色_雲端只收到一次() {
        startMail()
        open("letter-open:SUBJECT:letter_ws_jia")
        type("切換前打的主旨")

        requireNotNull(scenario).recreate()
        compose.waitForIdle()
        flushLater()

        assertEquals(1, sent().size)
    }

    @Test
    fun 信稿打到一半切深淺色後按復原_什麼都不送() {
        startMail()
        open("letter-open:SUBJECT:letter_ws_jia")
        type("切換前打的主旨")

        requireNotNull(scenario).recreate()
        compose.waitUntilAtLeastOneExists(hasText("復原") and hasClickAction(), 10_000)
        compose.onNode(hasText("復原") and hasClickAction()).performClick()
        compose.waitForIdle()
        flushLater()

        assertEquals(emptyList<String>(), sent())
    }

    /** 復原窗與之後排隊的都給它機會送出去。 */
    private fun flushLater() {
        repeat(3) {
            clock.now += 60_000
            runBlocking { (context as LeaveTestApp).container.currentAccount().repository.flushOnlineActions() }
        }
        settle()
    }

    // ---------------------------------------------------------------- 操作

    private fun startApp(): AppContainer {
        val app = launchApp()
        (context as LeaveTestApp).container = app
        app.signIn(WORKSPACE)
        return app
    }

    private fun launchActivity() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        compose.waitForIdle()
    }

    /** 回桌面／鎖螢幕／滑掉：Activity 走到 onStop。 */
    private fun leave() {
        requireNotNull(scenario).moveToState(Lifecycle.State.CREATED)
    }

    private fun comeBack() {
        requireNotNull(scenario).moveToState(Lifecycle.State.RESUMED)
        compose.waitForIdle()
    }

    private fun presenter(): T1Presenter {
        var found: T1Presenter? = null
        requireNotNull(scenario).onActivity { activity ->
            found = MainActivity::class.java.getDeclaredField("presenter")
                .apply { isAccessible = true }
                .get(activity) as T1Presenter
        }
        return requireNotNull(found)
    }

    private fun onScreen(block: T1Presenter.() -> Unit) {
        val presenter = presenter()
        requireNotNull(scenario).onActivity { presenter.block() }
        compose.waitForIdle()
    }

    private fun startMail() {
        val app = startApp()
        val draft = seedServerDraft(app.currentAccount())
        launchActivity()
        onScreen { openDraftById(draft.draftId, DraftTab.Mail) }
        waitTag("letter-open:SUBJECT:letter_ws_jia")
    }

    private fun startDeal(): AppContainer {
        val app = startApp()
        seedDeal(app)
        launchActivity()
        onScreen { openBrand(BRAND) }
        await({ "品牌頁沒有商機" }) { presenter().ui.value.brandPage?.deals?.any { it.dealId == DEAL } == true }
        onScreen { openDeal(DEAL) }
        waitTag("missy-screen:Deal")
        return app
    }

    private fun openStatusCompose() {
        waitTag("status-update-open")
        compose.onNodeWithTag("status-update-open").performScrollTo().performClick()
        waitTag("status-input")
    }

    private fun open(tag: String) {
        waitTag(tag)
        compose.onNodeWithTag(tag).performScrollTo().performClick()
        compose.waitUntilAtLeastOneExists(hasSetTextAction(), 10_000)
        compose.waitForIdle()
    }

    private fun type(text: String) {
        compose.onNode(hasSetTextAction()).performTextReplacement(text)
        compose.waitForIdle()
    }

    private fun recreate() {
        requireNotNull(scenario).recreate()
        compose.waitForIdle()
        settle()
    }

    private fun inputIn(tag: String): SemanticsMatcher = hasSetTextAction() and hasAnyAncestor(hasTestTag(tag))

    private fun typeIn(tag: String, text: String) {
        compose.onNode(inputIn(tag)).performTextReplacement(text)
        compose.waitForIdle()
    }

    private fun textIn(tag: String): String? =
        compose.onNode(inputIn(tag)).fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text

    private fun waitTag(tag: String) {
        compose.waitUntilAtLeastOneExists(hasTestTag(tag), 10_000)
        compose.waitForIdle()
    }

    private fun sent(): List<String> = cloud(WORKSPACE).received.toList().map { it.clientMutationId }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun await(message: () -> String, condition: () -> Boolean) {
        repeat(300) {
            idle()
            if (condition()) return
            Thread.sleep(10)
        }
        error(message())
    }

    /** 多給背景一點時間：要驗「沒有多送」不能在送到第一筆就斷言。 */
    private fun settle() = repeat(30) {
        idle()
        Thread.sleep(10)
    }

    private fun hasText(text: String): SemanticsMatcher =
        SemanticsMatcher("文字是 $text") { node ->
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text.replace("\u2060", "") == text }
        }

    private fun seedDeal(app: AppContainer) {
        val vault = app.currentAccount().vault
        val api = cloud(WORKSPACE).reference.fallback
        api.updateNowMs = { clock.nowMs() }
        api.updateModel = { _, text ->
            listOf(
                com.toptomcruise.missy.v2.dealUpdateItem {
                    addFact = com.toptomcruise.missy.v2.dealUpdateAddFact {
                        this.text = "暫緩"
                        quote = text
                    }
                },
            )
        }
        val deal = Deal.newBuilder()
            .setWorkspaceId(WORKSPACE)
            .setDealId(DEAL)
            .setBrandId(BRAND)
            .setBrandDisplayName("晴禾選品")
            .setShortName("五店擴點")
            .setRevision(1)
            .setCreatedAt(timestampFromEpochMillis(1))
            .setUpdatedAt(timestampFromEpochMillis(1))
            .build()
        val facts = listOf(
            BrandFact.newBuilder()
                .setWorkspaceId(WORKSPACE)
                .setBrandId(BRAND)
                .setDealId(DEAL)
                .setBrandFactId("bfact_0")
                .setText("五店同月上線")
                .setState(BrandFactState.BRAND_FACT_STATE_CONFIRMED)
                .setRevision(1)
                .setCreatedAt(timestampFromEpochMillis(1))
                .build(),
        )
        val todos: List<TodoCard> = listOf(
            todoCard {
                workspaceId = WORKSPACE
                todoId = "todo_fri"
                dealId = DEAL
                text = "週五寄五店導入時程給林經理"
                state = TodoState.TODO_STATE_ADDED
                revision = 1
            },
        )
        vault.saveDeal(deal)
        vault.saveDealSnapshot(
            DealSnapshot.newBuilder()
                .setWorkspaceId(WORKSPACE)
                .setDeal(deal)
                .addAllFacts(facts)
                .addAllTodos(todos)
                .build(),
        )
        api.seedUpdateDeal(DEAL, BRAND, WORKSPACE, facts, todos, emptyList(), letters = emptyList())
    }

    private companion object {
        const val WORKSPACE = "ws_jia"
        const val BRAND = "brand_qinghe"
        const val DEAL = "deal_wudian"
    }
}
