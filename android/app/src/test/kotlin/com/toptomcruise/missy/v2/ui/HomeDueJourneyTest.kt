package com.toptomcruise.missy.v2.ui

import android.app.Application
import android.Manifest
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.Deal
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.TodoCard
import com.toptomcruise.missy.v2.TodoDueSource
import com.toptomcruise.missy.v2.TodoDueState
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.account.TestDatabaseDirs
import com.toptomcruise.missy.v2.data.auth.AuthRepository
import com.toptomcruise.missy.v2.data.auth.SessionAccess
import com.toptomcruise.missy.v2.data.auth.SessionPair
import com.toptomcruise.missy.v2.data.db.Recording_session
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.draft.DraftEditor
import com.toptomcruise.missy.v2.data.draft.LegacyWriteDrain
import com.toptomcruise.missy.v2.data.draft.LegacyWriteStatus
import com.toptomcruise.missy.v2.data.platform.NetworkMonitor
import com.toptomcruise.missy.v2.data.recording.RecorderState
import com.toptomcruise.missy.v2.data.recording.RecordingRecovery
import com.toptomcruise.missy.v2.data.recording.RecordingRuntime
import com.toptomcruise.missy.v2.data.state.MissyRepository
import com.toptomcruise.missy.v2.data.testDatabase
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import com.toptomcruise.missy.v2.data.upload.SegmentUploader
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import com.toptomcruise.missy.v2.todoCard
import com.toptomcruise.missy.v2.todoDue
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Instant
import java.time.ZoneId

/**
 * 首頁「今天到期」走真的資料層：Vault／MissyRepository／T1Presenter＋假雲端。
 * 驗收只看畫面與 Vault 的公開結果：完成、復原、被拒、離線、改期限、跨午夜、換帳號、通知權限。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class HomeDueJourneyTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val context: Application = ApplicationProvider.getApplicationContext()
    private val taipei = ZoneId.of("Asia/Taipei")
    private val clock = FixedClock(Instant.parse("2026-12-14T00:00:00Z").toEpochMilli()) // 12月14日 08:00
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val network = FakeNetwork()
    private val cleanup = mutableListOf<() -> Unit>()

    private lateinit var vault: Vault
    private lateinit var api: FakeCloudApi
    private lateinit var authApi: FakeCloudApi
    private lateinit var editor: DraftEditor
    private lateinit var sender: LegacyWriteDrain
    private lateinit var auth: AuthRepository
    private lateinit var repository: MissyRepository
    private lateinit var presenter: T1Presenter
    private var settingsOpened = 0

    @Before
    fun setUp() {
        RecordingRuntime.reset()
        RecorderState.capturing = false
        vault = Vault(testDatabase(), clock, { taipei })
        api = FakeCloudApi()
        authApi = FakeCloudApi()
        auth = AuthRepository(
            api = authApi,
            session = FakeSession("ws_a"),
            googleToken = { _, _ -> "id-token" },
            clientId = "client-id",
        )
        editor = DraftEditor(vault, api, clock, schedule = {})
        sender = LegacyWriteDrain(
            vault = vault,
            api = api,
            clock = clock,
            onReceipt = { mutation, receipt -> editor.applyReceipt(mutation, receipt) },
            onRejected = { mutation, revision -> editor.onMutationRejected(mutation, revision) },
        )
        repository = buildRepository(vault, "ws_a")
        presenter = T1Presenter(repository, auth, context, scope)
    }

    @After
    fun tearDown() {
        scope.cancel()
        cleanup.forEach { it() }
        cleanup.clear()
        RecordingRuntime.reset()
        RecorderState.capturing = false
    }

    @Test
    fun 按完成後返回首頁那一列不見四秒內復原列回來() {
        seedDueDraft("draft_a", todo("todo_a", "整理 POS 欄位對照表"))
        show()
        awaitRow("todo_a")

        openRow("todo_a")
        waitForText("整理 POS 欄位對照表")
        compose.swipeCard(DUE_CARD, right = true)
        waitForText("已完成")

        compose.onNode(hasContentDescription("返回") and hasClickAction()).performClick()
        rowGone("todo_a")

        compose.onNode(hasText("復原") and hasClickAction()).performClick()
        compose.waitUntilAtLeastOneExists(hasTestTag("home-due:todo_a"), 5_000)
        assertEquals(TodoState.TODO_STATE_ADDED, vault.todo("todo_a")?.state)
    }

    @Test
    fun 完成被拒後首頁那一列標沒有送出點進去能再送一次() {
        seedDueDraft("draft_a", todo("todo_a", "完成沒送出"))
        show()
        awaitRow("todo_a")
        openRow("todo_a")
        waitForText("完成沒送出")

        api.conflictEveryThing = true
        compose.swipeCard(DUE_CARD, right = true)
        waitForText("已完成")
        clock.now += 4_000
        runBlocking {
            sender.drain()
            repository.flushOnlineTodoActions()
        }
        // 單件頁回到原本那張，只留重試圖示；首頁那一列照樣標「沒有送出」。
        compose.waitUntilAtLeastOneExists(hasContentDescription("重試"), 5_000)
        assertTrue("連網送出被拒不寫佇列", vault.legacyWritesForEntity("todo_a").isEmpty())

        compose.onNode(hasContentDescription("返回") and hasClickAction()).performClick()
        awaitPresenter { presenter.ui.value.home.dueTodos.singleOrNull()?.todoId == "todo_a" }
        compose.waitUntilAtLeastOneExists(hasTestTag("home-due:todo_a"), 5_000)
        assertFalse("被拒的那一張回到原本樣子，首頁不再標沒有送出", presenter.ui.value.home.dueTodos.single().notSent)

        openRow("todo_a")
        compose.waitUntilAtLeastOneExists(hasContentDescription("重試"), 5_000)
        assertTrue(vault.legacyWritesForEntity("todo_a").isEmpty())
    }

    @Test
    fun 沒有網路時按完成沒有反應列照樣在() {
        seedDueDraft("draft_a", todo("todo_a", "離線完成"))
        show()
        awaitRow("todo_a")
        openRow("todo_a")
        network.setOnline(false)
        compose.waitUntil(5_000) { !presenter.ui.value.sync.online }

        // 票 #120：等畫面真的換成離線那一版再斷言；只等旗標會抓到還沒重組的舊畫面。
        compose.awaitCardAction(DUE_CARD, "完成", available = false)
        compose.assertCardActionUnavailable(DUE_CARD, "完成")
        compose.onAllNodes(hasText("還沒送出")).assertCountEquals(0)

        compose.onNode(hasContentDescription("返回") and hasClickAction()).performClick()
        awaitRow("todo_a")
        assertEquals(TodoState.TODO_STATE_ADDED, vault.todo("todo_a")?.state)
        assertTrue("沒網路不能排任何佇列", vault.legacyWritesForEntity("todo_a").isEmpty())
        assertTrue(api.sentMutations.isEmpty())
    }

    @Test
    fun 還沒歸品牌的待辦首頁照實顯示還沒歸() {
        seedDueDraft("draft_a", todo("todo_a", "整理 POS 欄位對照表"))
        show()
        awaitRow("todo_a")

        compose.onNode(textContains("還沒歸品牌")).assertExists()
        val rowTexts = compose.onNodeWithTag("home-due:todo_a").fetchSemanticsNode()
            .config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
        assertTrue("首頁那一列不能拿「會」冒充品牌：$rowTexts", "會" !in rowTexts)
    }

    @Test
    fun 同品牌兩個商機首頁各列看得到品牌與各自商機() {
        vault.saveDeal(deal("deal_pos", "brand_qinghe", "晴禾選品", "五店擴點"))
        vault.saveDeal(deal("deal_web", "brand_qinghe", "晴禾選品", "品牌官網改版"))
        seedDueDraft(
            "draft_a",
            todo("todo_pos", "整理 POS 欄位對照表", dealId = "deal_pos"),
            todo("todo_web", "確認官網改版報價", dealId = "deal_web"),
        )
        show()
        awaitRow("todo_pos")
        awaitRow("todo_web")

        compose.onAllNodes(textEquals("晴禾選品"), useUnmergedTree = true).assertCountEquals(2)
        compose.onAllNodes(textEquals("五店擴點"), useUnmergedTree = true).assertCountEquals(1)
        compose.onAllNodes(textEquals("品牌官網改版"), useUnmergedTree = true).assertCountEquals(1)
        openRow("todo_web")
        waitForText("確認官網改版報價")
    }

    @Test
    fun 兩個不同品牌首頁各列看得到自己的品牌與商機() {
        vault.saveDeal(deal("deal_pos", "brand_qinghe", "晴禾選品", "五店擴點"))
        vault.saveDeal(deal("deal_anniv", "brand_shanwu", "山霧美業", "週年慶"))
        seedDueDraft(
            "draft_a",
            todo("todo_qinghe", "整理 POS 欄位對照表", dealId = "deal_pos"),
            todo("todo_shanwu", "寄出週年慶提案", dealId = "deal_anniv"),
        )
        show()
        awaitRow("todo_qinghe")
        awaitRow("todo_shanwu")

        compose.onAllNodes(textEquals("晴禾選品"), useUnmergedTree = true).assertCountEquals(1)
        compose.onAllNodes(textEquals("五店擴點"), useUnmergedTree = true).assertCountEquals(1)
        compose.onAllNodes(textEquals("山霧美業"), useUnmergedTree = true).assertCountEquals(1)
        compose.onAllNodes(textEquals("週年慶"), useUnmergedTree = true).assertCountEquals(1)
    }

    @Test
    fun 品牌商機改名與待辦改歸別處首頁那一列跟著換() {
        vault.saveDeal(deal("deal_a", "brand_a", "晴禾選品", "五店擴點"))
        vault.saveDeal(deal("deal_b", "brand_b", "山霧美業", "週年慶"))
        seedDueDraft("draft_a", todo("todo_a", "整理 POS 欄位對照表", dealId = "deal_a"))
        show()
        awaitRow("todo_a")
        compose.onNode(textEquals("晴禾選品"), useUnmergedTree = true).assertExists()
        compose.onNode(textEquals("五店擴點"), useUnmergedTree = true).assertExists()

        vault.applyBrandRenameLocally("brand_a", "晴禾生活選品")
        compose.waitUntilAtLeastOneExists(textEquals("晴禾生活選品"), 10_000)
        compose.onAllNodes(textEquals("晴禾選品"), useUnmergedTree = true).assertCountEquals(0)

        val currentDeal = requireNotNull(vault.deal("deal_a"))
        vault.saveDeal(currentDeal.toBuilder().setShortName("五店擴點第二期").setRevision(2).build())
        compose.waitUntilAtLeastOneExists(textEquals("五店擴點第二期"), 10_000)
        compose.onAllNodes(textEquals("五店擴點"), useUnmergedTree = true).assertCountEquals(0)

        val currentTodo = requireNotNull(vault.todo("todo_a"))
        vault.saveTodo(currentTodo.toBuilder().setDealId("deal_b").setDealShortName("週年慶").build())
        compose.waitUntilAtLeastOneExists(textEquals("山霧美業"), 10_000)
        compose.waitUntilAtLeastOneExists(textEquals("週年慶"), 10_000)
        compose.onAllNodes(textEquals("晴禾生活選品"), useUnmergedTree = true).assertCountEquals(0)
        compose.onAllNodes(textEquals("五店擴點第二期"), useUnmergedTree = true).assertCountEquals(0)
    }

    @Test
    fun 同一場草稿兩件到期各自一列點哪列開哪件() {
        seedDueDraft("draft_a", todo("todo_first", "第一件"), todo("todo_second", "第二件"))
        show()
        awaitRow("todo_first")
        awaitRow("todo_second")

        openRow("todo_second")
        waitForText("第二件")
        compose.onAllNodes(textContains("第一件")).assertCountEquals(0)
    }

    @Test
    fun 首頁件數跟單件頁的還有幾件今天到期同一個來源() {
        seedDueDraft("draft_a", todo("todo_first", "第一件"), todo("todo_second", "第二件"))
        show()
        awaitRow("todo_first")
        awaitRow("todo_second")
        assertEquals(2, presenter.ui.value.home.dueTodos.size)

        openRow("todo_first")
        waitForText("第一件")
        compose.swipeCard(DUE_CARD, right = true)
        waitForText("還有 1 件今天到期")
    }

    @Test
    fun 期限改到以後列不見改回今天或更早就出現() {
        seedDueDraft("draft_a", todo("todo_a", "改期的那件"))
        show()
        awaitRow("todo_a")

        val stored = vault.todo("todo_a")!!
        vault.saveTodo(stored.toBuilder().setDue(stored.due.toBuilder().setDueDate("2026-12-15")).build())
        rowGone("todo_a")

        val later = vault.todo("todo_a")!!
        vault.saveTodo(later.toBuilder().setDue(later.due.toBuilder().setDueDate("2026-12-12")).build())
        compose.waitUntilAtLeastOneExists(hasTestTag("home-due:todo_a"), 10_000)
        compose.onNode(textContains("12月12日（六）")).assertExists()

        val earlier = vault.todo("todo_a")!!
        vault.saveTodo(earlier.toBuilder().setDue(earlier.due.toBuilder().setDueDate("2026-12-14")).build())
        awaitPresenter { presenter.ui.value.home.dueTodos.singleOrNull()?.dateLabel == "今天" }
    }

    @Test
    fun 開著跨過午夜列改成昨天並多出新的一天() {
        seedDueDraft("draft_a", todo("todo_today", "今天的"), todo("todo_tomorrow", "明天的", dueDate = "2026-12-15"))
        show()
        awaitRow("todo_today")
        compose.onAllNodes(hasTestTag("home-due:todo_tomorrow")).assertCountEquals(0)

        clock.now += 24 * 60 * 60_000L
        vault.saveTodo(vault.todo("todo_today")!!)

        compose.waitUntilAtLeastOneExists(hasTestTag("home-due:todo_tomorrow"), 10_000)
        awaitPresenter { presenter.ui.value.home.dueTodos.size == 2 }
        val rows = presenter.ui.value.home.dueTodos
        assertEquals("todo_today", rows[0].todoId)
        assertEquals("昨天到期", rows[0].dateLabel)
        assertEquals("todo_tomorrow", rows[1].todoId)
        assertEquals("今天", rows[1].dateLabel)
    }

    @Test
    fun 逾期最久的排最前今天被收進還有N件也看得出今天幾件() {
        seedDueDraft(
            "draft_a",
            todo("todo_oldest", "逾期最久", dueDate = "2026-12-07"),
            todo("todo_old_2", "逾期第二久", dueDate = "2026-12-08"),
            todo("todo_old_3", "逾期第三天", dueDate = "2026-12-09"),
            todo("todo_old_4", "逾期第四天", dueDate = "2026-12-10"),
            todo("todo_old_5", "逾期第五天", dueDate = "2026-12-11"),
            todo("todo_old_6", "逾期第六天", dueDate = "2026-12-12"),
            todo("todo_old_7", "逾期第七天", dueDate = "2026-12-13"),
            todo("todo_today_1", "今天第一件", dueDate = "2026-12-14"),
            todo("todo_today_2", "今天第二件", dueDate = "2026-12-14"),
        )
        show()
        awaitRow("todo_oldest")

        awaitPresenter { presenter.ui.value.home.dueTodos.size == 9 }
        assertEquals(
            listOf(
                "todo_oldest", "todo_old_2", "todo_old_3", "todo_old_4", "todo_old_5",
                "todo_old_6", "todo_old_7", "todo_today_1", "todo_today_2",
            ),
            presenter.ui.value.home.dueTodos.map { it.todoId },
        )
        val oldestTop = compose.onNodeWithTag("home-due:todo_oldest").fetchSemanticsNode().boundsInRoot.top
        val fifthTop = compose.onNodeWithTag("home-due:todo_old_5").fetchSemanticsNode().boundsInRoot.top
        assertTrue("逾期最久要排最前：$oldestTop／$fifthTop", oldestTop < fifthTop)
        compose.onAllNodes(hasTestTag("home-due:todo_today_1")).assertCountEquals(0)
        compose.onAllNodes(hasTestTag("home-due:todo_today_2")).assertCountEquals(0)
        compose.onNode(textContains("還有 4 件") and hasClickAction()).performScrollTo().assertExists()
        compose.onNode(textContains("今天 2 件")).assertExists()
    }

    @Test
    fun 首頁那句在沒有草稿要處理時寫今天有幾件到期() {
        seedDueDraft("draft_a", todo("todo_a", "第一件"), todo("todo_b", "第二件"))
        markDraftHandled("draft_a")
        show()
        awaitRow("todo_a")

        // 資料分好幾筆寫進已經開著的首頁：看到列不代表那一版已經讀到草稿，要等那一句本身。
        waitForText("今天有 2 件到期。")
    }

    @Test
    fun 通知沒開時顯示小卡從設定開好回來卡片不見() {
        shadowOf(context).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        presenter.refreshNotificationPermission()
        seedDueDraft("draft_a", todo("todo_a", "到期的事"))
        show()
        awaitRow("todo_a")

        compose.onNode(textContains("通知沒開")).assertExists()
        compose.onNode(textContains("去開啟通知") and hasClickAction()).performScrollTo().performClick()
        assertEquals(1, settingsOpened)

        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        presenter.refreshNotificationPermission()
        compose.waitUntil(5_000) {
            compose.onAllNodes(textContains("通知沒開")).fetchSemanticsNodes().isEmpty()
        }
        compose.onNode(hasTestTag("home-due:todo_a")).assertExists()
    }

    @Test
    fun 換到另一個帳號只看得到那個帳號的列() = runBlocking {
        val otherVault = Vault(testDatabase(), clock, { taipei })
        val otherRepository = buildRepository(otherVault, "ws_b")
        seedDueDraft("draft_a", todo("todo_a", "甲的到期"))
        seedDraftIn(otherVault, "draft_b", "ws_b", todo("todo_b", "乙的到期", workspaceId = "ws_b"))
        show()
        awaitRow("todo_a")

        authApi.googleSessionResult = com.toptomcruise.missy.v2.data.net.GoogleSession("tok_b", "ws_b")
        auth.signInWithGoogle { "id-token" }
        presenter.bind(otherRepository)

        compose.waitUntilAtLeastOneExists(hasTestTag("home-due:todo_b"), 10_000)
        compose.onAllNodes(hasTestTag("home-due:todo_a")).assertCountEquals(0)

        presenter.bind(null)
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasTestTag("home-due:todo_b")).fetchSemanticsNodes().isEmpty()
        }
    }

    @Test
    fun 單件待辦頁點標題開編輯看得到原話並送出UPDATE_TEXT_DUE_EDIT() {
        seedDueDraft(
            "draft_a",
            todo("todo_a", "整理 POS 欄位對照表", quote = "週一我請資訊部整理欄位範例。", startMs = 60_000),
        )
        show()
        awaitRow("todo_a")
        openRow("todo_a")
        waitForText("整理 POS 欄位對照表")

        assertEquals(0, compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().size)
        // 點標題開 T1Input，原話就在編輯區裡；按完成送出 UPDATE_TEXT。
        compose.onNodeWithTag("todo-open:todo_a").performClick()
        compose.waitUntilAtLeastOneExists(hasTestTag("todo-edit-done:todo_a"), 5_000)
        compose.waitUntilAtLeastOneExists(hasTestTag("todo-quote"), 5_000)
        compose.onNode(hasSetTextAction()).performTextReplacement("單件頁改好的內容")
        compose.onNodeWithTag("todo-edit-done:todo_a").performClick()
        waitForText("單件頁改好的內容")
        assertTrue("4 秒內不送", api.sentMutations.isEmpty())
        clock.now += 4_000
        runBlocking { repository.flushOnlineTodoActions() }
        compose.waitUntil(10_000) { vault.todo("todo_a")?.text == "單件頁改好的內容" }
        val action = com.toptomcruise.missy.v2.TodoAction.newBuilder()
            .also {
                com.toptomcruise.missy.v2.data.net.ProtoJson.parseInto(api.sentMutations.single().bodyJson, it)
            }
            .build()
        assertEquals(com.toptomcruise.missy.v2.TodoActionKind.TODO_ACTION_KIND_UPDATE_TEXT, action.kind)
        assertEquals("單件頁改好的內容", action.text)
        assertTrue("不進離線佇列", vault.legacyWrites().isEmpty())
    }

    @Test
    fun 單件頁改待辦_打字換行後完成仍整顆在鍵盤上方() {
        seedDueDraft("draft_a", todo("todo_a", "整理欄位表"))
        show()
        awaitRow("todo_a")
        openRow("todo_a")
        waitForText("整理欄位表")
        compose.onNodeWithTag("todo-open:todo_a").performClick()
        compose.waitUntilAtLeastOneExists(hasTestTag("todo-edit-done:todo_a"), 5_000)
        val keyboardPx = (430 * compose.activity.resources.displayMetrics.density).toInt()
        showKeyboard(keyboardPx)
        fun settle() = repeat(8) {
            compose.mainClock.advanceTimeBy(100)
            compose.waitForIdle()
        }
        settle()

        "，另外附上五家門市的導入時程與商品主檔欄位對照表，再跟林經理確認首週遠端協助匯入的時間".repeat(2).chunked(16).forEach {
            compose.onNode(hasSetTextAction()).performTextInput(it)
            settle()
        }

        val screen = compose.onRoot().fetchSemanticsNode().boundsInRoot.height
        val done = compose.onNodeWithTag("todo-edit-done:todo_a").fetchSemanticsNode()
        val visible = done.boundsInRoot
        assertTrue(
            "打字換行後「完成」整顆要在鍵盤上方：可見 $visible，整顆高 ${done.size.height}，鍵盤上緣 ${screen - keyboardPx}",
            visible.height >= done.size.height - 1 && visible.bottom <= screen - keyboardPx,
        )
        compose.onNodeWithTag("todo-edit-done:todo_a").performClick()
        compose.waitForIdle()
        assertEquals("按得到：送出後收起編輯", 0, compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().size)
    }

    private fun showKeyboard(bottomPx: Int) {
        val insets = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, bottomPx))
            .setVisible(WindowInsetsCompat.Type.ime(), true)
            .build()
        fun dispatch(view: View) {
            ViewCompat.dispatchApplyWindowInsets(view, insets)
            if (view is ViewGroup) (0 until view.childCount).forEach { dispatch(view.getChildAt(it)) }
        }
        compose.runOnUiThread { dispatch(compose.activity.window.decorView) }
    }

    @Test
    fun 單件待辦頁清空或沒變按完成不送_DUE_NOOP() {
        seedDueDraft("draft_a", todo("todo_a", "整理 POS 欄位對照表"))
        show()
        awaitRow("todo_a")
        openRow("todo_a")
        waitForText("整理 POS 欄位對照表")

        compose.onNodeWithTag("todo-open:todo_a").performClick()
        compose.waitUntilAtLeastOneExists(hasTestTag("todo-edit-done:todo_a"), 5_000)
        compose.onNodeWithTag("todo-edit-done:todo_a").performClick()
        compose.waitForIdle()
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasTestTag("todo-edit-done:todo_a")).fetchSemanticsNodes().isEmpty()
        }
        assertTrue("沒改不送", api.sentMutations.isEmpty())

        compose.onNodeWithTag("todo-open:todo_a").performClick()
        compose.waitUntilAtLeastOneExists(hasTestTag("todo-edit-done:todo_a"), 5_000)
        compose.onNode(hasSetTextAction()).performTextReplacement("")
        compose.onNodeWithTag("todo-edit-done:todo_a").performClick()
        compose.waitForIdle()
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasTestTag("todo-edit-done:todo_a")).fetchSemanticsNodes().isEmpty()
        }
        waitForText("整理 POS 欄位對照表")
        assertTrue("清空不送", api.sentMutations.isEmpty())
    }

    @Test
    fun 單件待辦頁編輯中左右滑不觸發完成或改期限_DUE_SWIPE_LOCKED() {
        seedDueDraft("draft_a", todo("todo_a", "整理 POS 欄位對照表"))
        show()
        awaitRow("todo_a")
        openRow("todo_a")
        waitForText("整理 POS 欄位對照表")

        compose.onNodeWithTag("todo-open:todo_a").performClick()
        compose.waitUntilAtLeastOneExists(hasTestTag("todo-edit-done:todo_a"), 5_000)
        compose.onNodeWithTag("due-swipe").performTouchInput { swipeRight() }
        compose.onNodeWithTag("due-swipe").performTouchInput { swipeLeft() }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()

        compose.waitUntilAtLeastOneExists(hasTestTag("todo-edit-done:todo_a"), 5_000)
        assertEquals(TodoState.TODO_STATE_ADDED, vault.todo("todo_a")?.state)
        assertFalse("不跳已完成", compose.onAllNodes(textContains("已完成")).fetchSemanticsNodes().isNotEmpty())
        assertFalse("不開改期限", compose.onAllNodes(hasTestTag("due-edit")).fetchSemanticsNodes().isNotEmpty())
        assertTrue("不送任何動作", api.sentMutations.isEmpty())
    }

    @Test
    fun 首頁到期待辦右滑完成可復原_左滑稍後可復原() {
        seedDueDraft("draft_a", todo("todo_a", "整理 POS 欄位對照表"))
        show()
        awaitRow("todo_a")

        compose.swipeCard("home-due-swipe:todo_a", right = true)
        rowGone("todo_a")
        waitForText("已完成「整理 POS 欄位對照表」")
        compose.onNode(hasText("復原") and hasClickAction()).performClick()
        awaitRow("todo_a")
        assertTrue("4 秒內復原不送出", api.sentMutations.isEmpty())

        compose.swipeCard("home-due-swipe:todo_a", right = false)
        rowGone("todo_a")
        waitForText("已移到稍後")
        compose.onNode(hasText("復原") and hasClickAction()).performClick()
        awaitRow("todo_a")
        assertTrue("4 秒內復原不送出", api.sentMutations.isEmpty())
    }

    @Test
    fun 首頁到期待辦離線拉不動_選單項目停用() {
        seedDueDraft("draft_a", todo("todo_a", "整理 POS 欄位對照表"))
        show()
        awaitRow("todo_a")

        network.setOnline(false)
        awaitPresenter { !presenter.ui.value.sync.online }
        compose.awaitCardAction("home-due-swipe:todo_a", "完成", available = false)
        compose.awaitCardAction("home-due-swipe:todo_a", "稍後", available = false)

        compose.swipeCard("home-due-swipe:todo_a", right = true)
        compose.swipeCard("home-due-swipe:todo_a", right = false)
        compose.onNodeWithTag("home-due:todo_a").assertExists()
        assertTrue("離線不送任何東西", api.sentMutations.isEmpty())
        assertEquals(TodoState.TODO_STATE_ADDED, vault.todo("todo_a")?.state)

        compose.longPressCard("home-due-swipe:todo_a")
        compose.onNodeWithTag("card-menu-item:改期限").assertIsNotEnabled()
        compose.onNodeWithTag("card-menu-item:移除").assertIsNotEnabled()
    }

    @Test
    fun 首頁到期待辦送出失敗仍留在首頁點進去能重試() {
        seedDueDraft("draft_a", todo("todo_a", "整理 POS 欄位對照表"))
        show()
        awaitRow("todo_a")

        api.conflictEveryThing = true
        compose.swipeCard("home-due-swipe:todo_a", right = true)
        rowGone("todo_a")
        clock.now += 4_000
        runBlocking { repository.flushOnlineTodoActions() }

        awaitRow("todo_a")
        assertEquals(TodoState.TODO_STATE_ADDED, vault.todo("todo_a")?.state)
        openRow("todo_a")
        compose.waitUntilAtLeastOneExists(hasContentDescription("重試"), 5_000)
    }

    @Test
    fun 單件待辦頁已完成不能編輯_DONE_NO_EDIT() {
        seedDueDraft("draft_a", todo("todo_a", "整理 POS 欄位對照表"))
        show()
        awaitRow("todo_a")
        openRow("todo_a")
        waitForText("整理 POS 欄位對照表")

        compose.swipeCard(DUE_CARD, right = true)
        // 快訊「已完成「…」」按下就出現，卡片要等資料層的快照回來才換：要等完成卡本身，不能等那三個字。
        compose.waitUntilAtLeastOneExists(hasTestTag("due-card-done"), 10_000)
        assertEquals(0, compose.onAllNodes(hasTestTag("todo-open:todo_a")).fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().size)
        // 卡片換掉前就算點得到標題也改不了：按下完成那一刻起資料層不再收改字，只送出完成這一筆。
        assertNull(presenter.editTodoText("todo_a", "多改的字", requireNotNull(vault.todo("todo_a")).revision))
        clock.now += 4_000
        runBlocking { repository.flushOnlineTodoActions() }
        assertEquals(1, api.sentMutations.size)
    }

    @Test
    fun 單件待辦頁打開編輯沒改字時模型更新進來_按完成不可把舊字送回去_DUE_STALE() {
        seedDueDraft("draft_a", todo("todo_a", "整理 POS 欄位對照表"))
        show()
        awaitRow("todo_a")
        openRow("todo_a")
        waitForText("整理 POS 欄位對照表")
        compose.onNodeWithTag("todo-open:todo_a").performClick()
        compose.waitUntilAtLeastOneExists(hasTestTag("todo-edit-done:todo_a"), 5_000)

        // 模型的 update_todo 改好同一件（版號 1→2），手機收到結果。
        val updated = requireNotNull(vault.todo("todo_a")).toBuilder().setText("模型剛改過的內容").setRevision(2).build()
        vault.saveTodo(updated)
        awaitPresenter { presenter.ui.value.due?.text == "模型剛改過的內容" }
        compose.waitForIdle()
        compose.onNodeWithTag("todo-edit-done:todo_a").performClick()
        compose.waitForIdle()
        clock.now += 4_000
        runBlocking { repository.flushOnlineTodoActions() }

        assertEquals("沒改就不送", emptyList<String>(), api.sentMutations.map { it.bodyJson })
        assertEquals("模型剛改過的內容", vault.todo("todo_a")?.text)
    }

    @Test
    fun 單件待辦頁改完文字馬上回首頁_那一列還在而且是新文字_HOME_KEEPS_ROW() {
        seedDueDraft("draft_a", todo("todo_a", "整理 POS 欄位對照表"))
        show()
        awaitRow("todo_a")
        openRow("todo_a")
        waitForText("整理 POS 欄位對照表")
        compose.onNodeWithTag("todo-open:todo_a").performClick()
        compose.waitUntilAtLeastOneExists(hasTestTag("todo-edit-done:todo_a"), 5_000)
        compose.onNode(hasSetTextAction()).performTextReplacement("改好的新內容")
        compose.onNodeWithTag("todo-edit-done:todo_a").performClick()
        awaitPresenter { presenter.ui.value.due?.text == "改好的新內容" }

        // 還在 4 秒復原窗內就回首頁：只改了文字，待辦沒有完成也沒有移走。
        presenter.backHome()
        awaitPresenter { presenter.ui.value.screen == T1Screen.Home }
        compose.waitUntilAtLeastOneExists(hasTestTag("missy-screen:Home"), 10_000)
        repeat(30) {
            shadowOf(android.os.Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
        compose.waitForIdle()
        assertEquals(
            "只改文字，首頁那一列不可消失",
            listOf("todo_a" to "改好的新內容"),
            presenter.ui.value.home.dueTodos.map { it.todoId to it.text },
        )
    }

    /** 票 #307 第 5 點：打到一半的字還沒送，改期限成功後再送出，底版要是自己那一版。 */
    @Test
    fun 單件待辦頁打字到一半改期限成功後接著送出文字_不可被當成衝突_DUE_THEN_TEXT() {
        seedDueDraft("draft_a", todo("todo_a", "整理 POS 欄位對照表"))
        api.draft = vault.draft("draft_a")
        api.replyDue = { "2026-12-30" }
        show()
        awaitRow("todo_a")
        openRow("todo_a")
        waitForText("整理 POS 欄位對照表")
        compose.onNodeWithTag("todo-open:todo_a").performClick()
        compose.waitUntilAtLeastOneExists(hasTestTag("todo-edit-done:todo_a"), 5_000)
        compose.onNode(hasSetTextAction()).performTextReplacement("打到一半的新內容")

        // 沒按完成就回首頁；重進這一件先改期限。
        presenter.backHome()
        compose.waitUntilAtLeastOneExists(hasTestTag("missy-screen:Home"), 10_000)
        compose.waitUntil(10_000) { compose.onAllNodes(hasTestTag("missy-screen:Due")).fetchSemanticsNodes().isEmpty() }
        openRow("todo_a")
        compose.waitUntilAtLeastOneExists(hasTestTag("due-change"), 5_000)
        compose.onNodeWithTag("due-change").performScrollTo().performClick()
        compose.waitUntilAtLeastOneExists(hasTestTag("todo-action:REPLY:due-quick:0"), 5_000)
        compose.onNodeWithTag("todo-action:REPLY:due-quick:0").performScrollTo().performClick()
        compose.waitForIdle()
        clock.now += 4_000
        runBlocking { repository.flushOnlineTodoActions() }
        compose.waitUntil(10_000) { vault.todo("todo_a")?.revision == 2L }
        compose.waitUntilAtLeastOneExists(hasTestTag("due-changed"), 10_000)

        compose.onNodeWithTag("todo-open:todo_a").performClick()
        compose.waitUntilAtLeastOneExists(hasTestTag("todo-edit-done:todo_a"), 5_000)
        compose.awaitEnabled("todo-edit-done:todo_a")
        compose.onNodeWithTag("todo-edit-done:todo_a").performClick()
        compose.waitForIdle()
        clock.now += 4_000
        runBlocking { repository.flushOnlineTodoActions() }

        assertEquals(listOf(1L, 2L), api.sentMutations.map { it.baseRevision })
    }

    // ---------------------------------------------------------------- 旅程駕駛

    private fun buildRepository(vault: Vault, workspaceId: String): MissyRepository {
        val temp = TestDatabaseDirs.newDir("home-due-journey-")
        cleanup += { temp.deleteRecursively() }
        // 每個帳號自己一組資料入口：編輯器也跟著那一份 Vault，不共用。
        val repoEditor = if (vault === this.vault) editor else DraftEditor(vault, FakeCloudApi(), clock, schedule = {})
        return MissyRepository(
            vault = vault,
            editor = repoEditor,
            processor = ProcessingCoordinator(
                vault = vault,
                api = FakeCloudApi(),
                uploader = SegmentUploader(FakeCloudApi()) { emptyList() },
                clock = clock,
                timezone = { taipei.id },
                onDraftReady = {},
            ),
            clock = clock,
            appContext = context,
            connectivity = network,
            workspaceId = workspaceId,
            deviceId = { "dev_test" },
            auth = auth,
            recovery = RecordingRecovery(temp, vault),
            scope = scope,
            zone = { taipei },
        )
    }

    @Test
    fun 更新狀況新增的待辦到期當天出現在首頁只列一次完成後消失() {
        vault.saveDealSnapshot(dealSnapshot())
        // 雲端套用回應與下一次補拉商機各帶一次同一件。
        vault.applyDealUpdateResult(
            "deal_a",
            com.toptomcruise.missy.v2.DealUpdateApplyResult.newBuilder().addTodos(dealTodo("todo_added")).build(),
        )
        vault.saveDealSnapshot(dealSnapshot(dealTodo("todo_added")))
        show()
        awaitRow("todo_added")
        assertEquals(listOf("todo_added"), presenter.ui.value.home.dueTodos.map { it.todoId })

        openRow("todo_added")
        waitForText("寄出新版型錄")
        compose.swipeCard(DUE_CARD, right = true)
        waitForText("已完成")
        compose.onNode(hasContentDescription("返回") and hasClickAction()).performClick()
        rowGone("todo_added")

        clock.now += 4_000
        runBlocking { repository.flushOnlineTodoActions() }
        // 比本機舊的快照晚到：做完的那一件不能回到首頁。
        vault.saveDealSnapshot(dealSnapshot(dealTodo("todo_added")))
        awaitPresenter { presenter.ui.value.home.dueTodos.isEmpty() }
        assertEquals(TodoState.TODO_STATE_DONE, vault.todo("todo_added")?.state)
    }

    @Test
    fun 只從商機快照讀到的沒有草稿待辦也列在首頁() {
        show()
        vault.saveDealSnapshot(dealSnapshot(dealTodo("todo_pulled")))
        awaitRow("todo_pulled")
        // 提醒讀同一張表：換機、重裝後讀回來的也排得到。
        assertEquals(listOf("todo_pulled"), vault.allTodos().map { it.todoId })
    }

    private fun dealTodo(todoId: String): TodoCard = todo(todoId, "寄出新版型錄").toBuilder()
        .clearDraftId()
        .setDealId("deal_a")
        .build()

    private fun dealSnapshot(vararg todos: TodoCard): com.toptomcruise.missy.v2.DealSnapshot =
        com.toptomcruise.missy.v2.DealSnapshot.newBuilder()
            .setWorkspaceId("ws_a")
            .setDeal(
                com.toptomcruise.missy.v2.Deal.newBuilder()
                    .setWorkspaceId("ws_a")
                    .setDealId("deal_a")
                    .setBrandId("brand_a")
                    .setShortName("週年慶")
                    .setRevision(1),
            )
            .addAllTodos(todos.toList())
            .build()

    private fun show() {
        compose.setContent {
            MissyTheme {
                T1App(presenter, onOpenSettings = { settingsOpened++ })
            }
        }
        compose.waitForIdle()
    }

    private fun openRow(todoId: String) {
        compose.onNodeWithTag("home-due:$todoId").performScrollTo().performClick()
        // 單件頁要先讀到那一件才換上來；首頁也會有同一句，等單件頁真的進場再按。
        compose.waitUntilAtLeastOneExists(hasTestTag("missy-screen:Due"), 10_000)
        compose.waitUntil(10_000) {
            compose.onAllNodes(hasTestTag("missy-screen:Home")).fetchSemanticsNodes().isEmpty()
        }
    }

    private fun awaitRow(todoId: String) {
        compose.waitUntilAtLeastOneExists(hasTestTag("home-due:$todoId"), 10_000)
    }

    private fun rowGone(todoId: String) {
        compose.waitUntil(10_000) {
            compose.onAllNodes(hasTestTag("home-due:$todoId")).fetchSemanticsNodes().isEmpty()
        }
    }

    /** presenter 的快照從主執行緒轉過來；這裡明確把主 Looper 推完，條件成立才繼續。 */
    private fun awaitPresenter(timeoutMs: Long = 10_000, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            shadowOf(android.os.Looper.getMainLooper()).idle()
            if (predicate()) return
            Thread.sleep(10)
        }
        assertTrue("逾時未滿足條件", predicate())
    }

    private fun waitForText(text: String) {
        compose.waitUntilAtLeastOneExists(hasText(text), 10_000)
    }

    private fun seedDueDraft(draftId: String, vararg todos: TodoCard) =
        seedDraftIn(vault, draftId, "ws_a", *todos)

    private fun seedDraftIn(vault: Vault, draftId: String, workspaceId: String, vararg todos: TodoCard) {
        val now = clock.nowMs()
        vault.saveSession(
            Recording_session(
                recording_id = "rec_$draftId",
                workspace_id = workspaceId,
                device_id = "dev_test",
                meeting_id = "",
                brand_id = "",
                started_at = now - 60_000,
                ended_at = now,
                duration_ms = 60_000,
                segment_count = 1,
                consent_version = 3,
                audio_expires_at = now + 7L * 86_400_000,
                transcript_expires_at = now + 30L * 86_400_000,
                interrupted_at = null,
            ),
        )
        vault.saveDraft(
            Draft.newBuilder()
                .setWorkspaceId(workspaceId)
                .setDraftId(draftId)
                .setRecordingId("rec_$draftId")
                .setRevision(1)
                .setSummary(com.toptomcruise.missy.v2.summary { conclusion = "這一場的結論" })
                .addAllTodos(todos.toList())
                .build(),
        )
    }

    /** 收據狀態：看過、沒有未答待查；待辦仍是已加入，所以首頁不會多一張草稿卡。 */
    private fun markDraftHandled(draftId: String) {
        vault.markDraftRead(draftId, Instant.ofEpochMilli(clock.nowMs()).toString())
    }

    private fun deal(dealId: String, brandId: String, brandName: String, shortName: String): Deal =
        Deal.newBuilder()
            .setWorkspaceId("ws_a")
            .setDealId(dealId)
            .setBrandId(brandId)
            .setBrandDisplayName(brandName)
            .setShortName(shortName)
            .setRevision(1)
            .build()

    private fun todo(
        todoId: String,
        text: String,
        dueDate: String = "2026-12-14",
        workspaceId: String = "ws_a",
        quote: String = "",
        startMs: Long = 60_000,
        dealId: String = "",
        dealShortName: String = "",
    ): TodoCard = todoCard {
        this.workspaceId = workspaceId
        this.todoId = todoId
        this.draftId = if (workspaceId == "ws_b") "draft_b" else "draft_a"
        this.text = text
        state = TodoState.TODO_STATE_ADDED
        this.dealId = dealId
        this.dealShortName = dealShortName
        revision = 1
        due = todoDue {
            state = TodoDueState.TODO_DUE_STATE_FIXED
            source = TodoDueSource.TODO_DUE_SOURCE_AGENT
            this.dueDate = dueDate
        }
        if (quote.isNotBlank()) {
            sourceRef = com.toptomcruise.missy.v2.LocalSourceRef.newBuilder()
                .setDeviceId("dev_test")
                .setRecordingId("rec_draft_a")
                .setStartMs(startMs)
                .setEndMs(startMs + 6_000)
                .setLocalDigest("digest")
                .setExcerpt(quote)
                .build()
        }
    }

    private fun textContains(needle: String): SemanticsMatcher =
        SemanticsMatcher("文字包含 $needle") { node ->
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().any {
                it.text.replace('\u00A0', ' ').replace("\u2060", "").contains(needle)
            }
        }

    private fun textEquals(value: String): SemanticsMatcher =
        SemanticsMatcher("文字等於 $value") { node ->
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().any {
                it.text.replace('\u00A0', ' ').replace("\u2060", "") == value
            }
        }

    private fun hasText(text: String): SemanticsMatcher = textContains(text)

    private class FakeSession(private val workspaceId: String) : SessionAccess {
        private var current: SessionPair? = SessionPair("tok", workspaceId)
        override fun session(): SessionPair? = current
        override fun deviceId(): String = "dev_test"
        override fun save(session: SessionPair) {
            current = session
        }

        override fun clear() {
            current = null
        }
    }

    private class FakeNetwork : NetworkMonitor {
        private val state = MutableStateFlow(true)
        override val online: Flow<Boolean> = state
        override fun isOnlineNow(): Boolean = state.value
        fun setOnline(value: Boolean) {
            state.value = value
        }
    }
}
