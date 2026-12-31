package com.toptomcruise.missy.v2.ui

import android.app.Application
import android.view.View
import android.view.ViewGroup
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.performTouchInput
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.compose.ui.semantics.SemanticsNode
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.ChatAction
import com.toptomcruise.missy.v2.ChatBrandCreate
import com.toptomcruise.missy.v2.ChatCardKind
import com.toptomcruise.missy.v2.ContactState
import com.toptomcruise.missy.v2.Contact
import com.toptomcruise.missy.v2.ChatCardRef
import com.toptomcruise.missy.v2.ChatContactCreate
import com.toptomcruise.missy.v2.ChatDealCreate
import com.toptomcruise.missy.v2.ChatFileOutcome
import com.toptomcruise.missy.v2.ChatFilePoint
import com.toptomcruise.missy.v2.ChatFileReply
import com.toptomcruise.missy.v2.ChatFileUnclear
import com.toptomcruise.missy.v2.ChatFileUse
import com.toptomcruise.missy.v2.ChatOption
import com.toptomcruise.missy.v2.ChatTodoAdd
import com.toptomcruise.missy.v2.ChatTodoChangeDue
import com.toptomcruise.missy.v2.ChatTurnRequest
import com.toptomcruise.missy.v2.Deal
import com.toptomcruise.missy.v2.DealStage
import com.toptomcruise.missy.v2.DraftAssignmentStatus
import com.toptomcruise.missy.v2.TodoCard
import com.toptomcruise.missy.v2.TodoDue
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.ChatTurnResponse
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.account.TestDatabaseDirs
import com.toptomcruise.missy.v2.data.auth.AuthRepository
import com.toptomcruise.missy.v2.data.chat.ChatFiles
import com.toptomcruise.missy.v2.data.auth.SessionAccess
import com.toptomcruise.missy.v2.data.auth.SessionPair
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.deal.DealCoordinator
import com.toptomcruise.missy.v2.data.draft.DraftEditor
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.platform.NetworkMonitor
import com.toptomcruise.missy.v2.data.recording.RecorderState
import com.toptomcruise.missy.v2.data.recording.RecordingRecovery
import com.toptomcruise.missy.v2.data.recording.RecordingRuntime
import com.toptomcruise.missy.v2.data.state.MissyRepository
import com.toptomcruise.missy.v2.data.testVault
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import com.toptomcruise.missy.v2.data.upload.SegmentUploader
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import kotlinx.coroutines.CompletableDeferred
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
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

/**
 * 票 #375 第 3 個 PR：跟 Missy 說一句就加好待辦。走真的資料層（Vault／MissyRepository／T1Presenter），
 * 雲端只用案子替身 [DealFakeCloud]；模型「聽懂什麼」由每一條測試自己決定。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class ChatTodoJourneyTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val context: Application = ApplicationProvider.getApplicationContext()
    private val clock = FixedClock(1_766_000_000_000L)
    private val api = DealFakeCloud()
    private val network = FakeNetwork()
    private val dir = TestDatabaseDirs.newDir("chat-todo-")
    private val repositoryScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var presenterScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var vault: Vault
    private lateinit var auth: AuthRepository
    private lateinit var repository: MissyRepository
    private lateinit var presenter: MutableState<T1Presenter>

    @Before
    fun setUp() {
        RecordingRuntime.reset()
        RecorderState.capturing = false
        vault = testVault(clock)
        auth = AuthRepository(api, FakeSession(), { _, _ -> "id-token" }, "client-id")
        repository = buildRepository(vault, WORKSPACE)
    }

    @After
    fun tearDown() {
        presenterScope.cancel()
        repositoryScope.cancel()
        dir.deleteRecursively()
        RecordingRuntime.reset()
        RecorderState.capturing = false
    }

    // ---------------------------------------------------------------- 掛哪個商機

    @Test
    fun 只有一個進行中商機_直接掛上去_卡片是原本的待辦列() {
        val (brand, deal) = brandWithDeal("週年慶")
        api.fallback.chatModel = { plan(todo("給他報價", brand, due = "2025-12-24")) }
        show()
        openChat()

        say("山霧美業下週三前要給他報價")
        val todoId = createdTodo()

        assertEquals(listOf(DealFakeCloud.TodoCreateCall(deal, api.todoCreateCalls.single().clientMutationId, "給他報價", "2025-12-24")), api.todoCreateCalls)
        assertSays("加好了。")
        assertSays("商機：週年慶")
        compose.onNodeWithTag("todo-row:$todoId").assertExists()
        compose.awaitCardAction("todo-action-swipe:$todoId", "移除", available = true)
        assertSays("12月24日")
        assertEquals(deal, vault.todo(todoId)?.dealId)
        assertEquals(1, api.serverDeals.size)
    }

    @Test
    fun 一句建品牌聯絡人待辦_三段依序_沒有商機就先開一個() {
        api.fallback.chatModel = { plan(create("山霧美業"), contactInNewBrand("林經理", 0), todoInNewBrand("給他報價", 0, "2025-12-24")) }
        show()
        openChat()

        say("新增山霧美業，窗口林經理，下週三前要給他報價")
        val todoId = createdTodo()

        val brandId = api.brands.values.single().brandId
        val deal = api.serverDeals.values.single()
        assertEquals("未命名商機", deal.shortName)
        assertEquals(brandId, deal.brandId)
        assertSays("先開了一個「未命名商機」")
        val items = ui().missy!!.chat.items
        val brandAt = items.indexOfFirst { it.card?.brandId == brandId }
        val contactAt = items.indexOfFirst { it.contact != null }
        val todoAt = items.indexOfFirst { it.todo?.todoId == todoId }
        assertTrue("品牌、聯絡人、待辦依序：$brandAt $contactAt $todoAt", brandAt in 0 until contactAt && contactAt < todoAt)
        compose.onNodeWithTag("chat-deal:${deal.dealId}").assertExists()
    }

    @Test
    fun 多個進行中商機_列出來讓他點_點了才建() {
        val (brand, first) = brandWithDeal("週年慶")
        val second = seedDeal(brand, "中秋禮盒")
        api.fallback.chatModel = { plan(todo("給他報價", brand)) }
        show()
        openChat()

        say("山霧美業要給他報價")
        settle { count("要掛在哪個商機？") > 0 }
        assertEquals(0, api.todoCreateCalls.size)
        compose.onNodeWithTag("chat-deal:$first").assertExists()

        compose.onNodeWithTag("chat-deal:$second").performScrollTo().performClick()
        createdTodo()

        assertEquals(second, api.todoCreateCalls.single().dealId)
        compose.waitForIdle()
        compose.onAllNodes(hasTag("chat-retry:")).assertCountEquals(0)
        assertEquals(2, api.serverDeals.size)
        assertTrue(api.todosOf(first).isEmpty())
    }

    @Test
    fun 只有成交和未成交的舊商機_列出來並可以開新的_不自動開() {
        val (brand, won) = brandWithDeal("舊案", DealStage.DEAL_STAGE_WON)
        api.fallback.chatModel = { plan(todo("給他報價", brand)) }
        show()
        openChat()

        say("山霧美業要給他報價")
        settle { count("要掛在哪個商機？") > 0 }
        compose.onNodeWithTag("chat-deal:$won").assertExists()
        assertEquals(1, api.serverDeals.size)

        compose.onNode(button("開新的")).performScrollTo().performClick()
        createdTodo()

        assertEquals(2, api.serverDeals.size)
        val opened = api.serverDeals.keys.single { it != won }
        assertEquals("未命名商機", api.serverDeals.getValue(opened).shortName)
        assertEquals(opened, api.todoCreateCalls.single().dealId)
    }

    @Test
    fun 指名商機_就掛那一個() {
        val (brand, _) = brandWithDeal("週年慶")
        val wanted = seedDeal(brand, "中秋禮盒")
        api.fallback.chatModel = { plan(todo("寄樣品", brand, dealName = "中秋禮盒")) }
        show()
        openChat()

        say("山霧美業中秋禮盒那案要寄樣品")
        createdTodo()

        assertEquals(wanted, api.todoCreateCalls.single().dealId)
    }

    @Test
    fun 同一句開商機又記待辦_掛在那一個_不另開() {
        val brand = knownBrand("山霧美業")
        api.fallback.chatModel = { plan(deal("週年慶", brand), todo("給報價", brand, dealIndex = 0)) }
        show()
        openChat()

        say("山霧美業開商機週年慶，要給報價")
        createdTodo()

        val opened = api.serverDeals.values.single()
        assertEquals("週年慶", opened.shortName)
        assertEquals(opened.dealId, api.todoCreateCalls.single().dealId)
    }

    // ---------------------------------------------------------------- 沒做成、重送

    @Test
    fun 待辦沒建成_照實說_再試一次只有一件_順手開的商機只有一個() {
        val brand = knownBrand("山霧美業")
        api.fallback.chatModel = { plan(todo("給他報價", brand)) }
        api.todoCreateGate = CompletableDeferred<Unit>().apply { completeExceptionally(ApiException("upstream_unavailable", 503, "暫時連不上")) }
        show()
        openChat()
        say("山霧美業要給他報價")
        settle { count("「給他報價」還沒加：") > 0 }

        api.todoCreateGate = null
        compose.onNode(hasTag("chat-retry:")).performScrollTo().performClick()
        val todoId = createdTodo()

        assertEquals(1, api.serverDeals.size)
        assertEquals(1, api.todoCreateCalls.map { it.clientMutationId }.distinct().size)
        compose.onNode(undoFor(todoId)).performScrollTo().performClick()
        settle { count("已復原") > 0 }
        assertTrue("順手開的商機跟著收掉", api.serverDeals.isEmpty())
    }

    @Test
    fun 回應遺失_再試_只有一件() {
        val (brand, deal) = brandWithDeal("週年慶")
        api.fallback.chatModel = { plan(todo("給他報價", brand)) }
        api.dropNextTodoResponse = true
        show()
        openChat()
        say("山霧美業要給他報價")
        settle { count("「給他報價」還沒加：") > 0 }

        compose.onNode(hasTag("chat-retry:")).performScrollTo().performClick()
        createdTodo()

        assertEquals(1, api.todosOf(deal).size)
    }

    @Test
    fun 送出中被關掉_重開再送只有一件_順手開的商機仍然認得() {
        val brand = knownBrand("山霧美業")
        api.fallback.chatModel = { plan(todo("給他報價", brand)) }
        api.todoCreateGate = CompletableDeferred()
        show()
        openChat()
        say("山霧美業要給他報價")
        settle { api.todoCreateCalls.size == 1 }
        api.todoCreateGate = null

        rebuildPresenter()
        openChat()
        compose.onNode(hasTag("chat-retry:")).performScrollTo().performClick()
        val todoId = createdTodo()

        assertEquals(1, api.serverDeals.size)
        assertEquals(1, api.todosOf(api.serverDeals.keys.single()).size)
        compose.onNode(undoFor(todoId)).performScrollTo().performClick()
        settle { count("已復原") > 0 }
        assertTrue(api.serverDeals.isEmpty())
    }

    @Test
    fun 加待辦途中換帳號_不寫進新帳號() {
        val (brand, _) = brandWithDeal("週年慶")
        api.fallback.chatModel = { plan(todo("給他報價", brand)) }
        val gate = CompletableDeferred<Unit>()
        api.todoCreateGate = gate
        show()
        openChat()
        say("山霧美業要給他報價")
        settle { api.todoCreateCalls.size == 1 }

        val otherVault = testVault(clock)
        val other = buildRepository(otherVault, "ws_other")
        compose.runOnUiThread { presenter.value.bind(other) }
        api.todoCreateGate = null
        gate.complete(Unit)
        compose.waitForIdle()

        assertEquals(emptyList<Any>(), other.chat.log.entries())
        assertEquals(emptyList<Any>(), otherVault.allTodos())
        assertNull(ui().notice)
    }

    // ---------------------------------------------------------------- 原本的待辦列

    @Test
    fun 在對話裡點文字改_商機頁一起變_右滑完成卡片照實寫() {
        val (brand, deal) = brandWithDeal("週年慶")
        api.fallback.chatModel = { plan(todo("給他報價", brand)) }
        show()
        openChat()
        say("山霧美業要給他報價")
        val todoId = createdTodo()

        compose.onNodeWithTag("todo-open:$todoId").performScrollTo().performClick()
        settle { exists("todo-edit-done:$todoId") }
        compose.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag("todo-edit:$todoId"))).performTextReplacement("給他新版報價")
        compose.onNodeWithTag("todo-edit-done:$todoId").performScrollTo().performClick()
        settle { count("給他新版報價") > 0 }
        // 4 秒復原窗過了才真的送出。
        clock.now += 4_000
        runBlocking { repository.flushOnlineTodoActions() }
        settle { vault.todo(todoId)?.text == "給他新版報價" }

        closeChat()
        compose.runOnUiThread { presenter.value.openDealOf(brand, deal) }
        settle { exists("deal-title") }
        assertSays("給他新版報價")

        openChat()
        // 商機頁還在底下，滑的是對話裡那一張。
        compose.onNode(hasTestTag("todo-action-swipe:$todoId") and hasAnyAncestor(hasTestTag("chat-todo:$todoId")))
            .performScrollTo().performTouchInput { swipeRight() }
        settle { count("「給他新版報價」已完成。") > 0 }
    }

    @Test
    fun 重開App_待辦卡還在() {
        val (brand, _) = brandWithDeal("週年慶")
        api.fallback.chatModel = { plan(todo("給他報價", brand)) }
        show()
        openChat()
        say("山霧美業要給他報價")
        val todoId = createdTodo()

        rebuildPresenter()
        openChat()

        compose.onNodeWithTag("chat-todo:$todoId").assertExists()
    }

    @Test
    fun 在對話裡滑完成_面板裡看得到復原_按了就回來() {
        val (brand, _) = brandWithDeal("週年慶")
        api.fallback.chatModel = { plan(todo("給他報價", brand)) }
        show()
        openChat()
        say("山霧美業要給他報價")
        val todoId = createdTodo()

        compose.onNodeWithTag("todo-action-swipe:$todoId").performScrollTo().performTouchInput { swipeRight() }
        settle { count("「給他報價」已完成。") > 0 }
        // 提示列裡那一顆（排版用的不斷行字元不算）。
        val undo = SemanticsMatcher("復原") { it.text() == "復原" }
        compose.onNode(undo and hasAnyAncestor(hasTestTag("chat-panel"))).performClick()
        settle { exists("todo-row:$todoId") && count("「給他報價」已完成。") == 0 }

        assertEquals(TodoState.TODO_STATE_ADDED, vault.todo(todoId)?.state)
    }

    // ---------------------------------------------------------------- 復原

    @Test
    fun 復原只收回那一件_原本的商機留著() {
        val (brand, deal) = brandWithDeal("週年慶")
        api.fallback.chatModel = { plan(todo("給他報價", brand)) }
        show()
        openChat()
        say("山霧美業要給他報價")
        val todoId = createdTodo()

        compose.onNode(undoFor(todoId)).performScrollTo().performClick()
        settle { count("已復原") > 0 }

        assertEquals(listOf(todoId to false), api.todoUndoCalls)
        assertEquals(TodoState.TODO_STATE_DISMISSED, vault.todo(todoId)?.state)
        assertTrue(deal in api.serverDeals)
        assertEquals(1, vault.allDeals().size)
    }

    @Test
    fun 改過內容的待辦按復原_不收回並寫明() {
        val (brand, _) = brandWithDeal("週年慶")
        api.fallback.chatModel = { plan(todo("給他報價", brand)) }
        show()
        openChat()
        say("山霧美業要給他報價")
        val todoId = createdTodo()
        compose.onNodeWithTag("todo-open:$todoId").performScrollTo().performClick()
        settle { exists("todo-edit-done:$todoId") }
        compose.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag("todo-edit:$todoId"))).performTextReplacement("給他新版報價")
        compose.onNodeWithTag("todo-edit-done:$todoId").performScrollTo().performClick()
        settle { count("給他新版報價") > 0 }

        compose.onNode(undoFor(todoId)).performScrollTo().performClick()
        settle { count("你改過「給他新版報價」了，留著沒收回。") > 0 }

        assertTrue(api.todoUndoCalls.isEmpty())
    }

    @Test
    fun 順手開的商機改過名再復原_只收待辦_寫明商機留著() {
        val brand = knownBrand("山霧美業")
        api.fallback.chatModel = { plan(todo("給他報價", brand)) }
        show()
        openChat()
        say("山霧美業要給他報價")
        val todoId = createdTodo()
        val dealId = api.serverDeals.keys.single()
        compose.onNodeWithTag("chat-deal-name:$dealId", useUnmergedTree = true).performScrollTo().performClick()
        settle { exists("deal-name-input") }
        renameTo("週年慶")
        settle { api.serverDeals.getValue(dealId).shortName == "週年慶" && !exists("deal-name-input") }

        compose.onNode(undoFor(todoId)).performScrollTo().performClick()
        settle { count("待辦收回了；「週年慶」還留著。") > 0 }

        assertEquals(1, api.serverDeals.size)
        assertEquals(TodoState.TODO_STATE_DISMISSED, vault.todo(todoId)?.state)
    }

    @Test
    fun 斷網按復原_說沒有復原_連上再按才收回() {
        val (brand, _) = brandWithDeal("週年慶")
        api.fallback.chatModel = { plan(todo("給他報價", brand)) }
        show()
        openChat()
        say("山霧美業要給他報價")
        val todoId = createdTodo()
        api.offline = true
        compose.onNode(undoFor(todoId)).performScrollTo().performClick()
        settle { count("沒有復原，請連上網路後再按一次。") > 0 }
        assertEquals(TodoState.TODO_STATE_ADDED, vault.todo(todoId)?.state)

        api.offline = false
        compose.onNode(undoFor(todoId)).performScrollTo().performClick()
        settle { count("已復原") > 0 }
    }

    @Test
    fun 一句兩件_沒有商機只開一個_兩件都復原後一起收掉() {
        val brand = knownBrand("山霧美業")
        api.fallback.chatModel = { plan(todo("給他報價", brand), todo("寄樣品", brand)) }
        show()
        openChat()
        say("山霧美業要給他報價，還要寄樣品")
        settle { api.serverDeals.keys.singleOrNull()?.let { api.todosOf(it).size == 2 } == true && !ui().missy!!.chat.busy }
        val dealId = api.serverDeals.keys.single()
        val (first, second) = api.todosOf(dealId).map { it.todoId }

        compose.onNode(undoFor(first)).performScrollTo().performClick()
        settle { count("待辦收回了；「未命名商機」還留著。") > 0 }
        compose.onNode(undoFor(second)).performScrollTo().performClick()
        settle { api.serverDeals.isEmpty() }
    }

    // ---------------------------------------------------------------- 之後再開商機

    @Test
    fun 之後說新增商機_改順手開的那一個的名字_復原改回去() {
        val brand = knownBrand("山霧美業")
        api.fallback.chatModel = { plan(todo("給他報價", brand)) }
        show()
        openChat()
        say("山霧美業要給他報價")
        createdTodo()
        val dealId = api.serverDeals.keys.single()

        api.fallback.chatModel = { plan(deal("週年慶", brand)) }
        say("山霧美業新增一個商機：週年慶")
        settle { count("把「未命名商機」改名成「週年慶」了。") > 0 }
        assertEquals(setOf(dealId), api.serverDeals.keys)

        val renamed = ui().missy!!.chat.items.last { it.deal != null }.id
        compose.onNodeWithTag("chat-undo:$renamed").performScrollTo().performClick()
        settle { api.serverDeals.getValue(dealId).shortName == "未命名商機" }
        assertEquals(1, api.serverDeals.size)
    }

    @Test
    fun 說另外開一個_就是兩個() {
        val brand = knownBrand("山霧美業")
        api.fallback.chatModel = { plan(todo("給他報價", brand)) }
        show()
        openChat()
        say("山霧美業要給他報價")
        createdTodo()

        api.fallback.chatModel = { plan(deal("週年慶", brand, separate = true)) }
        say("山霧美業另外開一個商機：週年慶")
        settle { api.serverDeals.size == 2 }

        assertEquals(setOf("未命名商機", "週年慶"), api.serverDeals.values.map { it.shortName }.toSet())
    }

    @Test
    fun 對話加的待辦到期當天點進單件頁改期限_換成新日期() {
        val (brand, _) = brandWithDeal("週年慶")
        api.fallback.chatModel = { plan(todo("給他報價", brand, due = "2025-12-18")) }
        api.replyDueDate = "2025-12-19"
        show()
        openChat()
        say("山霧美業今天要給他報價")
        val todoId = createdTodo()
        closeChat()
        settle { exists("home-due:$todoId") }
        compose.onNodeWithTag("home-due:$todoId").performScrollTo().performClick()
        settle { exists("due-change") }
        compose.onNodeWithTag("due-change").performScrollTo().performClick()
        settle { exists("todo-action:REPLY:due-quick:0") }
        compose.onNodeWithTag("todo-action:REPLY:due-quick:0").performScrollTo().performClick()
        compose.waitForIdle()
        clock.now += 4_000
        runBlocking { repository.flushOnlineTodoActions() }
        compose.waitForIdle()

        assertEquals("雲端已經改了", "2025-12-19", api.todosOf(api.serverDeals.keys.single()).single().due.dueDate)
        assertEquals("手機跟著換", "2025-12-19", vault.todo(todoId)?.due?.dueDate)
    }

    @Test
    fun 一句兩件_開商機時連不上_各自再試_只開一個商機() {
        val brand = knownBrand("山霧美業")
        api.fallback.chatModel = { plan(todo("給他報價", brand), todo("寄樣品", brand)) }
        api.dealCreateGate = CompletableDeferred<Unit>().apply { completeExceptionally(ApiException("upstream_unavailable", 503, "暫時連不上")) }
        show()
        openChat()
        say("山霧美業要給他報價，還要寄樣品")
        settle { count("「給他報價」還沒加：") > 0 && count("「寄樣品」還沒加：") > 0 && !ui().missy!!.chat.busy }

        api.dealCreateGate = null
        repeat(2) { done ->
            compose.onAllNodes(hasTag("chat-retry:"))[0].performScrollTo().performClick()
            settle { api.serverDeals.keys.sumOf { api.todosOf(it).size } == done + 1 && !ui().missy!!.chat.busy }
        }

        assertEquals(listOf("未命名商機"), api.serverDeals.values.map { it.shortName })
    }

    @Test
    fun 待辦裡有電話_號碼不送上雲端() {
        val (brand, _) = brandWithDeal("週年慶")
        api.fallback.chatModel = { request ->
            val code = Regex("〔電話\\d+〕").find(request.messagesList.last().text)!!.value
            plan(todo("打${code}給林經理", brand))
        }
        show()
        openChat()
        say("山霧美業明天要打0912345678給林經理")
        createdTodo()

        assertFalse("送出的內容有號碼", "0912345678" in api.todoCreateCalls.single().text)
    }

    @Test
    fun 待辦裡的號碼換成電話兩個字_回話說沒存進待辦() {
        val (brand, _) = brandWithDeal("週年慶")
        api.fallback.chatModel = { request -> plan(todo("打${phoneCode(request)}給林經理", brand)) }
        show()
        openChat()
        say("山霧美業明天要打0912345678給林經理")
        createdTodo()

        assertEquals("打電話給林經理", api.todoCreateCalls.single().text)
        assertSays(PHONE_NOT_KEPT)
    }

    @Test
    fun 同一句把號碼加進聯絡人_不用再說號碼沒存() {
        val (brand, _) = brandWithDeal("週年慶")
        api.fallback.chatModel = { request ->
            val code = phoneCode(request)
            plan(contact("林經理", brand, code), todo("打電話${code}給林經理", brand))
        }
        show()
        openChat()
        say("山霧美業的窗口林經理電話0912345678，明天要打給他")
        createdTodo()

        assertEquals("打電話給林經理", api.todoCreateCalls.single().text)
        assertEquals("不說號碼沒存", 0, count(PHONE_NOT_KEPT))
    }

    @Test
    fun 只剩舊案_兩件各按開新的_只開一個() {
        val (brand, _) = brandWithDeal("舊案", DealStage.DEAL_STAGE_WON)
        api.fallback.chatModel = { plan(todo("給他報價", brand), todo("寄樣品", brand)) }
        show()
        openChat()
        say("山霧美業要給他報價，還要寄樣品")
        settle { compose.onAllNodes(button("開新的")).fetchSemanticsNodes().isNotEmpty() && !ui().missy!!.chat.busy }

        repeat(2) { done ->
            compose.onAllNodes(button("開新的"))[0].performScrollTo().performClick()
            settle { api.serverDeals.keys.sumOf { api.todosOf(it).size } == done + 1 && !ui().missy!!.chat.busy }
        }

        assertEquals(listOf("舊案", "未命名商機"), api.serverDeals.values.map { it.shortName })
    }

    @Test
    fun 讀不到這家的商機_不當成沒有就自動開_再試一次() {
        val brand = knownBrand("山霧美業")
        api.fallback.chatModel = { plan(todo("給他報價", brand)) }
        api.dealListFails = true
        show()
        openChat()
        say("山霧美業要給他報價")
        settle { count("「給他報價」還沒加：現在讀不到這家的商機") > 0 && !ui().missy!!.chat.busy }
        assertTrue("不自動開", api.dealCreateCalls.isEmpty())
        assertTrue(api.todoCreateCalls.isEmpty())

        api.dealListFails = false
        compose.onAllNodes(hasTag("chat-retry:"))[0].performScrollTo().performClick()
        createdTodo()
        assertEquals(listOf("未命名商機"), api.serverDeals.values.map { it.shortName })
    }

    // ---------------------------------------------------------------- 查詢拿出的卡片（票 #419）

    @Test
    fun 問出來的待辦手機還沒有_先寫正在讀取_讀回來就是原本的待辦列() {
        val (_, deal) = brandWithDeal("週年慶")
        show()
        openChat()
        onlyInCloud(deal, serverTodo("todo_far", deal, "寄報價", "2025-12-24"))
        api.fallback.chatModel = { found("還有 1 件待辦。", ref("todo_far", deal)) }
        val gate = CompletableDeferred<Unit>()
        api.snapshotGate = gate

        say("山霧美業還有什麼沒做")
        settle { exists("chat-todo:todo_far") }
        assertSays("正在讀取")
        compose.onNodeWithTag("todo-row:todo_far").assertDoesNotExist()

        api.snapshotGate = null
        gate.complete(Unit)
        settle { exists("todo-row:todo_far") }
        assertSays("還有 1 件待辦。")
        assertSays("寄報價")
        assertSays("商機：週年慶")
        assertSays("12月24日")
        assertEquals("查詢拿出的卡片沒有「復原」", 0, compose.onAllNodes(hasTag("chat-undo:")).fetchSemanticsNodes().size)
        assertTrue("只讀", api.todoCreateCalls.isEmpty())
    }

    @Test
    fun 讀不到那一筆_不說已刪除_再試一次就讀到() {
        val (_, deal) = brandWithDeal("週年慶")
        show()
        openChat()
        onlyInCloud(deal, serverTodo("todo_far", deal, "寄報價"))
        api.fallback.chatModel = { found("還有 1 件待辦。", ref("todo_far", deal)) }
        api.snapshotGate = CompletableDeferred<Unit>().apply { completeExceptionally(ApiException("upstream_unavailable", 503, "暫時連不上")) }

        say("山霧美業還有什麼沒做")
        settle { count("現在讀不到") > 0 && !ui().missy!!.chat.busy }
        assertEquals(0, count("已刪除"))

        api.snapshotGate = null
        compose.onNode(hasTag("chat-retry:")).performScrollTo().performClick()
        settle { exists("todo-row:todo_far") }
    }

    @Test
    fun 雲端已經沒有那一筆或那一案_寫已刪除() {
        val (_, deal) = brandWithDeal("週年慶")
        api.fallback.chatModel = { found("有 2 件。", ref("todo_gone", deal), ref("todo_gone_deal", "deal_gone")) }
        show()
        openChat()

        say("有什麼待辦")

        settle { count("已刪除") == 2 }
        assertEquals(0, count("現在讀不到"))
    }

    @Test
    fun 查到的比拿出的多_寫一共幾件() {
        val (_, deal) = brandWithDeal("週年慶")
        show()
        openChat()
        onlyInCloud(deal, serverTodo("todo_1", deal, "寄報價"), serverTodo("todo_2", deal, "寄樣品"))
        api.fallback.chatModel = {
            found("先看最近的。", ref("todo_1", deal), ref("todo_2", deal)).toBuilder().setTotal(7).build()
        }

        say("有什麼待辦")

        settle { exists("todo-row:todo_2") }
        assertSays("一共 7 件，這裡列 2 件。")
    }

    @Test
    fun 查詢拿出的待辦_右滑完成照原本的_重開對話卡片還在() {
        val (_, deal) = brandWithDeal("週年慶")
        show()
        openChat()
        onlyInCloud(deal, serverTodo("todo_far", deal, "寄報價"))
        api.fallback.chatModel = { found("還有 1 件待辦。", ref("todo_far", deal)) }
        say("有什麼待辦")
        settle { exists("todo-row:todo_far") }

        rebuildPresenter()
        openChat()
        settle { exists("todo-row:todo_far") }

        compose.onNodeWithTag("todo-action-swipe:todo_far").performScrollTo().performTouchInput { swipeRight() }
        settle { count("「寄報價」已完成。") > 0 }
    }

    @Test
    fun 草稿帶出的待辦沒有商機_用草稿讀回來() {
        show()
        openChat()
        api.seedDraft(
            dealLabelDraft(
                "draft_far", dealId = "", dealShortName = "",
                status = DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED,
                todoList = listOf(serverTodo("todo_loose", "", "整理報價", draftId = "draft_far")),
            ),
        )
        api.fallback.chatModel = { found("有 1 件。", ref("todo_loose", "", "draft_far")) }

        say("有什麼待辦")

        settle { exists("todo-row:todo_loose") }
        assertEquals(0, count("商機："))
    }

    @Test
    fun 正在查什麼照雲端給的字顯示_回完就收掉() {
        api.fallback.chatProgress = listOf("正在查待辦")
        val gate = CompletableDeferred<Unit>()
        api.fallback.chatGate = gate
        api.fallback.chatModel = { ChatTurnResponse.newBuilder().setReply("沒有待辦。").build() }
        show()
        openChat()

        say("有什麼待辦")
        settle { count("正在查待辦") > 0 }

        gate.complete(Unit)
        settle { count("沒有待辦。") > 0 }
        assertEquals(0, count("正在查待辦"))
    }

    // ---------------------------------------------------------------- 查品牌、商機、聯絡人（票 #419）

    @Test
    fun 查到品牌商機聯絡人_手機沒有就補讀_畫的是原本那一列() {
        val brand = knownBrand("山霧美業")
        show()
        openChat()
        compose.waitForIdle()
        val farBrand = runBlocking { api.createBrand("seed_far", "山嵐茶行").brandId }
        val dealId = seedDeal(brand, "門市導入", DealStage.DEAL_STAGE_NEGOTIATION)
        cloudContact("contact_far", "林曉晴", brand)
        api.fallback.chatModel = {
            found(
                "在這裡。",
                card(ChatCardKind.CHAT_CARD_KIND_BRAND, farBrand),
                card(ChatCardKind.CHAT_CARD_KIND_DEAL, dealId),
                card(ChatCardKind.CHAT_CARD_KIND_CONTACT, "contact_far"),
            )
        }

        say("山嵐、山霧的案子跟窗口")

        settle { exists("chat-brand:$farBrand") && exists("chat-deal:$dealId") && count("林曉晴") > 0 }
        assertSays("門市導入")
        assertEquals(0, count("已刪除"))
        assertEquals(0, count("正在讀取"))
        compose.onAllNodes(hasTag("chat-undo:")).assertCountEquals(0)
    }

    @Test
    fun 查到的品牌商機聯絡人雲端也沒有_寫已刪除() {
        show()
        openChat()
        api.fallback.chatModel = {
            found(
                "有 3 筆。",
                card(ChatCardKind.CHAT_CARD_KIND_BRAND, "brand_gone"),
                card(ChatCardKind.CHAT_CARD_KIND_DEAL, "deal_gone"),
                card(ChatCardKind.CHAT_CARD_KIND_CONTACT, "contact_gone"),
            )
        }

        say("列出來")

        settle { count("已刪除") == 3 }
        assertEquals(0, count("現在讀不到"))
    }

    @Test
    fun 總數照種類寫量詞_混著拿寫筆() {
        val brand = knownBrand("山霧美業")
        val other = knownBrand("山嵐茶行")
        val deal = seedDeal(brand, "週年慶")
        show()
        openChat()
        api.fallback.chatModel = {
            found("先看兩家。", card(ChatCardKind.CHAT_CARD_KIND_BRAND, brand), card(ChatCardKind.CHAT_CARD_KIND_BRAND, other))
                .toBuilder().setTotal(7).build()
        }
        say("有哪些品牌最久沒聯絡")
        settle { count("一共 7 家，這裡列 2 家。") > 0 }

        api.fallback.chatModel = {
            found("先看兩個。", card(ChatCardKind.CHAT_CARD_KIND_BRAND, brand), card(ChatCardKind.CHAT_CARD_KIND_DEAL, deal))
                .toBuilder().setTotal(6).build()
        }
        say("品牌跟案子")

        settle { count("一共 6 筆，這裡列 2 筆。") > 0 }
    }

    @Test
    fun 商機還在送出_查到它的待辦不寫已刪除() {
        show()
        openChat()
        val brand = knownBrand("山霧美業")
        vault.saveDeal(
            Deal.newBuilder().setWorkspaceId(WORKSPACE).setDealId("deal_sending").setBrandId(brand).setShortName("送出中").build(),
            pending = true,
        )
        api.fallback.chatModel = { found("有 1 件。", ref("todo_far", "deal_sending")) }

        say("有什麼待辦")

        settle { count("還在送出") > 0 && !ui().missy!!.chat.busy }
        assertEquals(0, count("已刪除"))
    }

    // ---------------------------------------------------------------- 查完直接做、指著卡片說（票 #420）

    @Test
    fun 寫成功才顯示模型那句_手機的加好了不再重複() {
        val (brand, _) = brandWithDeal("週年慶")
        val gate = CompletableDeferred<Unit>()
        api.todoCreateGate = gate
        api.fallback.chatModel = { done("山霧最急。", "山霧最急，幫它加好了。", todo("回電", brand)) }
        show()
        openChat()

        say("幫最急的那家加個待辦回電")
        settle { api.todoCreateCalls.size == 1 }

        assertEquals(0, count("山霧最急"))
        assertTrue(ui().missy!!.chat.waiting)

        gate.complete(Unit)
        createdTodo()
        settle { count("山霧最急，幫它加好了。") > 0 }
        assertEquals(1, count("加好了。"))
    }

    @Test
    fun 五筆裡第三筆沒寫成_不顯示模型那句_看得出哪一筆_其他各自可復原() {
        val (brand, deal) = brandWithDeal("週年慶")
        api.rejectTodoText = "第三件"
        val words = listOf("第一件", "第二件", "第三件", "第四件", "第五件")
        api.fallback.chatModel = {
            done("", "五件都加好了。", *words.map { todo(it, brand) }.toTypedArray(), notes = "「下下週」我不確定是哪一天，期限先沒填。")
        }
        show()
        openChat()

        say("山霧美業要做第一件到第五件，下下週")
        settle { count("「第三件」還沒加") > 0 && !ui().missy!!.chat.busy }

        // 清單只畫看得到的那幾則，看整段對話的字。
        val told = ui().missy!!.chat.items.map { it.text }
        assertFalse(told.toString(), told.any { "五件都加好了" in it })
        assertEquals("「下下週」我不確定是哪一天，期限先沒填。", told[1])
        assertEquals(listOf("第一件", "第二件", "第四件", "第五件"), api.todosOf(deal).map { it.text })
        val undoable = ui().missy!!.chat.items.mapNotNull { item -> item.todo?.takeIf { it.canUndo } }
        assertEquals(4, undoable.size)

        compose.onNode(hasScrollToNodeAction() and hasAnyAncestor(hasTestTag("chat-panel")))
            .performScrollToNode(undoFor(undoable.first().todoId))
        compose.onNode(undoFor(undoable.first().todoId)).performClick()
        settle { api.todosOf(deal).first().state == TodoState.TODO_STATE_DISMISSED }
        assertEquals(3, api.todosOf(deal).count { it.state == TodoState.TODO_STATE_ADDED })
    }

    @Test
    fun 寫到一半被關掉再送_不重複新增_做完那句照樣出現() {
        val (brand, deal) = brandWithDeal("週年慶")
        api.todoCreateGate = CompletableDeferred()
        api.fallback.chatModel = { done("", "幫山霧加好了。", todo("回電", brand)) }
        show()
        openChat()
        say("幫山霧加個待辦回電")
        settle { api.todoCreateCalls.size == 1 }

        rebuildPresenter()
        api.todoCreateGate = null
        openChat()
        compose.onNode(hasTag("chat-retry:")).performClick()
        createdTodo()
        settle { count("幫山霧加好了。") > 0 }

        assertEquals(1, api.todosOf(deal).size)
        assertEquals(1, api.todoCreateCalls.map { it.clientMutationId }.distinct().size)
    }

    @Test
    fun 下一句帶上剛剛的卡片_照畫面順序_聯絡人給雲端編號() {
        val (brand, deal) = brandWithDeal("週年慶")
        api.fallback.chatModel = { plan(contact("林經理", brand, "0912345678"), todo("回電", brand)) }
        show()
        openChat()
        say("山霧美業加窗口林經理 0912345678，要回電")
        val todoId = createdTodo()
        settle { api.fallback.contacts.size == 1 && !ui().missy!!.chat.busy }
        val contactId = api.fallback.contacts.keys.single()

        api.fallback.chatModel = { found("在這裡。", card(ChatCardKind.CHAT_CARD_KIND_BRAND, brand), card(ChatCardKind.CHAT_CARD_KIND_DEAL, deal)) }
        say("山霧美業跟週年慶")
        settle { exists("chat-deal:$deal") && !ui().missy!!.chat.busy }

        var sent: ChatTurnRequest? = null
        api.fallback.chatModel = { request ->
            sent = request
            ChatTurnResponse.newBuilder().setReply("好。").build()
        }
        say("剛剛那家")
        settle { sent != null }

        assertEquals(
            listOf(
                Triple(ChatCardKind.CHAT_CARD_KIND_BRAND, brand, 1),
                Triple(ChatCardKind.CHAT_CARD_KIND_DEAL, deal, 1),
                Triple(ChatCardKind.CHAT_CARD_KIND_CONTACT, contactId, 2),
                Triple(ChatCardKind.CHAT_CARD_KIND_TODO, todoId, 2),
            ),
            sent!!.recentCardsList.map { Triple(it.kind, it.id, it.turnsAgo) },
        )
    }

    @Test
    fun 同一家兩個商機各加一件同樣的字_第一件沒寫成_再試一次還在() {
        val (brand, first) = brandWithDeal("週年慶")
        val second = seedDeal(brand, "中秋禮盒")
        api.dropNextTodoResponse = true
        api.fallback.chatModel = { done("", "兩個都加好了。", onDeal("回電", brand, first), onDeal("回電", brand, second)) }
        show()
        openChat()

        say("這兩個商機都加個待辦：回電")
        settle { count("「回電」還沒加") > 0 && !ui().missy!!.chat.busy }

        val failed = ui().missy!!.chat.items.single { "「回電」還沒加" in it.text }
        assertEquals("再試一次", failed.retryLabel)
    }

    @Test
    fun 同一家兩位聯絡人各加一件同樣的字_點了第一件的商機_第二件還能點() {
        val (brand, _) = brandWithDeal("週年慶")
        seedDeal(brand, "中秋禮盒")
        api.fallback.chatModel = { done("", "兩件都加好了。", todo("回電", brand), todo("回電", brand)) }
        show()
        openChat()

        say("這兩位都加個待辦：回電")
        settle { ui().missy!!.chat.items.count { "要掛在哪個商機" in it.text } == 2 && !ui().missy!!.chat.busy }
        val (first, second) = ui().missy!!.chat.items.filter { it.choices.isNotEmpty() }
        compose.runOnUiThread { presenter.value.retryChat(first.choices.first().id) }
        createdTodo()
        settle { !ui().missy!!.chat.busy }

        val left = ui().missy!!.chat.items.single { it.id == second.id }
        assertTrue(left.toString(), left.choices.isNotEmpty() && left.choices.all { it.open })
    }

    // ---------------------------------------------------------------- 照讀檔回覆建待辦（票 #527）

    @Test
    fun 傳照片後說第二點建成待辦_字跟畫面那一點一字不差() {
        val brand = readPhoto(items = listOf("SL-240 單價 1,450 元。", "交期 14 天（下單後起算）。"))
        askFileTodo(brand, 2)

        assertEquals("交期 14 天（下單後起算）。", todoText(createdTodo()))
    }

    @Test
    fun 說整則記成待辦_把畫面上的幾點接起來() {
        val brand = readPhoto(items = listOf("保固 3 年。", "年約 85 折", "交期 14 天。"))
        askFileTodo(brand, 0)

        // 每一點一字不改；沒有標點的那一點後面才補分號。
        assertEquals("保固 3 年。年約 85 折；交期 14 天。", todoText(createdTodo()))
    }

    @Test
    fun 指不到那一點_照實說_不建() {
        val brand = readPhoto(items = listOf("保固 3 年。"))
        askFileTodo(brand, 5)

        refused("上一則讀檔回覆沒有第 5 點，沒有記。")
    }

    @Test
    fun 那一則已經到期_照實說_不建() {
        val brand = readPhoto(items = listOf("保固 3 年。"))
        clock.now += ChatFiles.KEEP_MS + 1000
        askFileTodo(brand, 1)

        refused("那份檔案一天後已經清掉了，沒有記。")
    }

    @Test
    fun 那一點太長_照實說_不建() {
        val brand = readPhoto(items = listOf("很長的一點".repeat(30)))
        askFileTodo(brand, 1)

        refused("那一點超過 120 字，一件待辦放不下，沒有記。")
    }

    @Test
    fun 那一欄還看不清楚不建_確認後才照確認的字建() {
        val brand = readPhoto(unclear = listOf("金額" to "128,000"))
        askFileTodo(brand, 1)
        refused("那幾個字還看不清楚，先在卡片上確認，再叫我記。")

        compose.onNodeWithTag("chat-unclear-row:0").performScrollTo().performClick()
        settle { exists("chat-unclear-sheet") }
        compose.onNodeWithTag("chat-unclear-confirm").performClick()
        settle { count("已全部確認") > 0 }
        askFileTodo(brand, 1)

        assertEquals("金額：128,000", todoText(createdTodo()))
    }

    @Test
    fun 第二張還沒讀_不跨回去抄第一張() {
        val brand = readPhoto(items = listOf("舊報價單交期 14 天。"))
        takePhoto("另一份.png", android.graphics.Color.BLUE)
        compose.onNodeWithTag("chat-send").performClick()
        settle { count("收到這份了。要記成公司資料，還是只看這次？") > 0 }
        askFileTodo(brand, 0)

        refused("上一則讀檔回覆沒有可以記的內容，沒有記。")
    }

    @Test
    fun 第二張太大沒收下_不跨回去抄第一張() {
        val brand = readPhoto(items = listOf("舊報價單交期 14 天。"))
        compose.runOnUiThread {
            presenter.value.chatFilePlatform.take("大檔.png", ChatFiles.MAX_BYTES + 1, { null })
        }
        settle { count("超過 50") > 0 }
        askFileTodo(brand, 1)

        refused("上一則讀檔回覆沒有可以記的內容，沒有記。")
    }

    @Test
    fun 整張讀不出來_提示句不會變成待辦() {
        val brand = readPhoto(said = "這張看不清楚，我讀不出內容。換一張清楚一點的好嗎？")
        askFileTodo(brand, 0)

        refused("上一則讀檔回覆沒有可以記的內容，沒有記。")
    }

    @Test
    fun 只有一句回答也能整則記成待辦() {
        val brand = readPhoto(said = "全系列保固 3 年。", answered = true)
        askFileTodo(brand, 0)

        assertEquals("全系列保固 3 年。", todoText(createdTodo()))
    }

    @Test
    fun PDF的第二點建成待辦_照抄第二句重點() {
        java.io.File(context.filesDir, "chat-files").deleteRecursively()
        androidx.work.testing.WorkManagerTestInitHelper.initializeTestWorkManager(context)
        val (brand, _) = brandWithDeal("週年慶")
        api.fallback.chatModel = {
            val reply = ChatFileReply.newBuilder().setOutcome(ChatFileOutcome.CHAT_FILE_OUTCOME_READ).setUse(ChatFileUse.CHAT_FILE_USE_ANSWER)
                .addPoints(ChatFilePoint.newBuilder().setText("舊報價交期 14 天。").setPage(1))
                .addPoints(ChatFilePoint.newBuilder().setText("SL-240 單價 1,450 元。").setPage(2))
                // PDF 的待確認欄位和重點同時在畫面上：點數照重點算。
                .addUnclear(ChatFileUnclear.newBuilder().setLabel("聯絡人").setValue("王小明").setPage(2))
            ChatTurnResponse.newBuilder().setFile(reply).build()
        }
        show()
        repository.chat.files.pdf = FakePdf(2)
        openChat()
        val bytes = "%PDF-1.7".toByteArray()
        compose.runOnUiThread { presenter.value.chatFilePlatform.take("型錄.pdf", bytes.size.toLong(), { java.io.ByteArrayInputStream(bytes) }) }
        settle { exists("chat-attached") }
        compose.onNodeWithTag("chat-quick-answer").performClick()
        settle { count("SL-240 單價 1,450 元。") > 0 }

        askFileTodo(brand, 2)
        assertEquals("SL-240 單價 1,450 元。", todoText(createdTodo()))
    }

    /** 選一張照片、按「整理重點」，雲端回這幾點（或幾欄看不清楚）。[answered]＝[said] 是讀出來的回答。 */
    private fun readPhoto(
        items: List<String> = emptyList(),
        unclear: List<Pair<String, String>> = emptyList(),
        said: String = "幫你整理好重點了。",
        answered: Boolean = false,
    ): String {
        java.io.File(context.filesDir, "chat-files").deleteRecursively()
        androidx.work.testing.WorkManagerTestInitHelper.initializeTestWorkManager(context)
        val (brand, _) = brandWithDeal("週年慶")
        api.fallback.chatModel = {
            val reply = ChatFileReply.newBuilder().setOutcome(ChatFileOutcome.CHAT_FILE_OUTCOME_READ)
                .setUse(ChatFileUse.CHAT_FILE_USE_ANSWER)
                .setHasAnswer(answered)
                .addAllPoints(items.map { ChatFilePoint.newBuilder().setText(it).build() })
                .addAllUnclear(unclear.map { (label, value) -> ChatFileUnclear.newBuilder().setLabel(label).setValue(value).build() })
            ChatTurnResponse.newBuilder().setReply(said).setFile(reply).build()
        }
        show()
        openChat()
        takePhoto("報價單.png", android.graphics.Color.WHITE)
        compose.onNodeWithTag("chat-quick-answer").performClick()
        settle { count(said) > 0 }
        return brand
    }

    private fun takePhoto(name: String, color: Int) {
        val bitmap = android.graphics.Bitmap.createBitmap(600, 400, android.graphics.Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(color)
        val png = java.io.ByteArrayOutputStream().also { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        compose.runOnUiThread {
            presenter.value.chatFilePlatform.take(name, png.size.toLong(), { java.io.ByteArrayInputStream(png) })
        }
        settle { exists("chat-attached") }
    }

    /** 下一句：對話模型只指出第幾點。 */
    private fun askFileTodo(brand: String, item: Int) {
        api.fallback.chatModel = {
            val wanted = ChatTodoAdd.newBuilder().setBrandId(brand).setFileItem(item)
            done("", "記好了。", ChatAction.newBuilder().setAction("todo.add").setTodoAdd(wanted).build())
        }
        say("建成待辦 $item")
    }

    private fun todoText(todoId: String): String =
        api.serverDeals.keys.flatMap(api::todosOf).single { it.todoId == todoId }.text

    private fun refused(why: String) {
        settle { count(why) > 0 && !ui().missy!!.chat.busy }
        assertTrue(count(why) > 0)
        assertEquals(0, count("記好了。"))
        assertTrue(api.serverDeals.keys.flatMap(api::todosOf).isEmpty())
    }

    private fun onDeal(text: String, brandId: String, dealId: String): ChatAction = ChatAction.newBuilder()
        .setAction("todo.add")
        .setTodoAdd(ChatTodoAdd.newBuilder().setText(text).setBrandId(brandId).setDealId(dealId))
        .build()

    private fun done(reply: String, doneReply: String, vararg actions: ChatAction, notes: String = ""): ChatTurnResponse =
        plan(*actions).toBuilder().setReply(reply).setDoneReply(doneReply).setNotes(notes).build()

    private fun card(kind: ChatCardKind, id: String): ChatCardRef = ChatCardRef.newBuilder().setKind(kind).setId(id).build()

    private fun cloudContact(id: String, name: String, brandId: String) {
        api.fallback.contacts[id] = Contact.newBuilder().setWorkspaceId(WORKSPACE).setContactId(id).setName(name)
            .addBrandIds(brandId).setRevision(1).setState(ContactState.CONTACT_STATE_ACTIVE).build()
    }

    private fun serverTodo(id: String, dealId: String, text: String, due: String = "", draftId: String = ""): TodoCard =
        TodoCard.newBuilder().setWorkspaceId(WORKSPACE).setTodoId(id).setDealId(dealId).setDraftId(draftId).setText(text)
            .setState(TodoState.TODO_STATE_ADDED).setRevision(1)
            .setDue(TodoDue.newBuilder().setDueDate(due))
            .build()

    /** 打開對話之後才在雲端多出來的待辦：手機上一定還沒有。 */
    private fun onlyInCloud(dealId: String, vararg todos: TodoCard) {
        compose.waitForIdle()
        api.seedDeal(api.serverDeals.getValue(dealId), todos = todos.asList())
    }

    private fun ref(todoId: String, dealId: String, draftId: String = ""): ChatCardRef =
        ChatCardRef.newBuilder().setKind(ChatCardKind.CHAT_CARD_KIND_TODO).setId(todoId).setDealId(dealId).setDraftId(draftId).build()

    private fun found(reply: String, vararg cards: ChatCardRef): ChatTurnResponse =
        ChatTurnResponse.newBuilder().setReply(reply).addAllCards(cards.asList()).setTotal(cards.size).build()

    // ---------------------------------------------------------------- 票 #436：問句下面的選項

    @Test
    fun 模型問哪一家_問句下面是那幾家的卡片_按了等於說了那句_帶著那一筆接著做完() {
        val (shop, house) = twoLan()
        api.fallback.chatModel = { request ->
            if (request.hasPicked()) {
                plan(todo("回電", request.picked.id))
            } else {
                asking("「回電」要記在哪一家？", brandOption(shop), brandOption(house))
            }
        }
        show()
        openChat()

        say("幫山嵐加個待辦：回電")
        settle { compose.onAllNodes(hasTag("chat-brand:")).fetchSemanticsNodes().size == 2 }
        assertSays("「回電」要記在哪一家？")
        compose.onNodeWithTag("chat-brand:$shop").assertExists()
        compose.onNodeWithTag("chat-brand:$house").assertExists()
        // 卡片本身就是選項，下面不再多一顆重複的按鈕。
        compose.onAllNodes(hasTag("chat-retry:")).assertCountEquals(0)

        compose.onNodeWithTag("chat-brand:$house").performScrollTo().performClick()
        createdTodo()

        val sent = api.fallback.chatCalls.last()
        assertEquals("山嵐茶坊", sent.messagesList.last().text)
        assertEquals(ChatCardKind.CHAT_CARD_KIND_BRAND to house, sent.picked.kind to sent.picked.id)
        assertEquals("「回電」要記在哪一家？", sent.messagesList[sent.messagesList.size - 2].text)
        assertEquals(house, api.serverDeals.values.single().brandId)
        // 看得出選了哪個，其他不能再按。
        compose.onAllNodes(hasTag("chat-retry:")).assertCountEquals(0)
        compose.onNode(hasContentDescription("已選：就這家：山嵐茶坊")).assertExists()
        compose.onAllNodes(hasTag("chat-option-off:")).assertCountEquals(0)
    }

    @Test
    fun 日期和要不要是按鈕_按下去送出那幾個字_不帶某一筆() {
        api.fallback.chatModel = { request ->
            if (request.messagesList.size == 1) asking("要排哪一天？", label("週五"), label("下週一")) else ChatTurnResponse.newBuilder().setReply("好。").build()
        }
        show()
        openChat()

        say("幫我約拜訪")
        settle { options("週五").size == 1 }
        compose.onNode(option("下週一")).performScrollTo().performClick()
        settle { count("好。") > 0 }

        val sent = api.fallback.chatCalls.last()
        assertEquals("下週一", sent.messagesList.last().text)
        assertFalse(sent.hasPicked())
        compose.onNode(hasContentDescription("已選：下週一")).assertExists()
        compose.onAllNodes(hasTag("chat-retry:")).assertCountEquals(0)
    }

    @Test
    fun 連點兩下只送一次() {
        api.fallback.chatModel = { asking("要排哪一天？", label("週五"), label("下週一")) }
        show()
        openChat()
        say("幫我約拜訪")
        settle { options("週五").size == 1 }
        val first = optionId("週五")
        val other = optionId("下週一")
        val gate = CompletableDeferred<Unit>()
        api.fallback.chatGate = gate

        compose.runOnUiThread {
            presenter.value.retryChat(first)
            presenter.value.retryChat(first)
            presenter.value.retryChat(other)
        }
        compose.waitForIdle()
        gate.complete(Unit)
        settle { !ui().missy!!.chat.busy }

        assertEquals(2, api.fallback.chatCalls.size)
        assertEquals("週五", api.fallback.chatCalls.last().messagesList.last().text)
    }

    @Test
    fun 沒按直接講別的事_舊選項不能再按() {
        api.fallback.chatModel = { request ->
            if (request.messagesList.size == 1) asking("要排哪一天？", label("週五"), label("下週一")) else ChatTurnResponse.newBuilder().setReply("好。").build()
        }
        show()
        openChat()
        say("幫我約拜訪")
        settle { options("週五").size == 1 }
        val old = optionId("週五")

        say("算了")
        settle { count("好。") > 0 }
        compose.runOnUiThread { presenter.value.retryChat(old) }
        compose.waitForIdle()

        compose.onAllNodes(hasTag("chat-retry:")).assertCountEquals(0)
        compose.onAllNodes(hasTag("chat-option-off:")).assertCountEquals(2)
        assertEquals(2, api.fallback.chatCalls.size)
    }

    @Test
    fun 離開再回來_選項還在_仍可按() {
        api.fallback.chatModel = { asking("要排哪一天？", label("週五"), label("下週一")) }
        show()
        openChat()
        say("幫我約拜訪")
        settle { options("週五").size == 1 }

        rebuildPresenter()
        openChat()
        settle { options("週五").size == 1 }
        compose.onNode(option("週五")).performScrollTo().performClick()
        settle { api.fallback.chatCalls.size == 2 && !ui().missy!!.chat.busy }
    }

    @Test
    fun 斷網_選項不能按_顯示離線提示() {
        api.fallback.chatModel = { asking("要排哪一天？", label("週五"), label("下週一")) }
        show()
        openChat()
        say("幫我約拜訪")
        settle { options("週五").size == 1 }

        compose.runOnUiThread { network.setOnline(false) }
        settle { !ui().missy!!.chat.online }

        compose.onNode(option("週五")).assertIsNotEnabled()
        assertSays("沒有網路，連上後再試")
    }

    @Test
    fun 按了沒送成功_再送一次還是那一筆() {
        val (shop, house) = twoLan()
        api.fallback.chatModel = { request ->
            if (request.hasPicked()) plan(todo("回電", request.picked.id)) else asking("哪一家？", brandOption(shop), brandOption(house))
        }
        show()
        openChat()
        say("幫山嵐加個待辦：回電")
        settle { compose.onAllNodes(hasTag("chat-brand:")).fetchSemanticsNodes().size == 2 }
        api.fallback.chatFailure = ApiException("upstream_unavailable", 503, "暫時連不上")

        compose.onNodeWithTag("chat-brand:$shop").performScrollTo().performClick()
        settle { count("沒送成功") > 0 && !ui().missy!!.chat.busy }
        compose.onNode(button("再送一次")).performScrollTo().performClick()
        createdTodo()

        assertEquals(shop, api.fallback.chatCalls.last().picked.id)
        assertEquals(shop, api.serverDeals.values.single().brandId)
    }

    @Test
    fun 掛哪個商機也是同一套_選了看得出來_其他不能再按() {
        val (brand, first) = brandWithDeal("週年慶")
        val second = seedDeal(brand, "中秋禮盒")
        api.fallback.chatModel = { plan(todo("給他報價", brand)) }
        show()
        openChat()
        say("山霧美業要給他報價")
        settle { count("要掛在哪個商機？") > 0 }
        compose.onNodeWithTag("chat-deal:$first").assertExists()
        compose.onNodeWithTag("chat-deal:$second").assertExists()
        compose.onAllNodes(hasTag("chat-retry:")).assertCountEquals(0)

        compose.onNodeWithTag("chat-deal:$second").performScrollTo().performClick()
        createdTodo()

        compose.onNode(hasContentDescription("已選：掛在「中秋禮盒」：中秋禮盒")).assertExists()
        compose.onAllNodes(hasTag("chat-option-off:")).assertCountEquals(0)
        assertEquals(second, api.todoCreateCalls.single().dealId)
    }

    @Test
    fun 掛哪個商機沒按就講別的_舊選項不能再按_也沒加() {
        val (brand, _) = brandWithDeal("週年慶")
        seedDeal(brand, "中秋禮盒")
        api.fallback.chatModel = { request ->
            if (request.messagesList.size == 1) plan(todo("給他報價", brand)) else ChatTurnResponse.newBuilder().setReply("好，先不加。").build()
        }
        show()
        openChat()
        say("山霧美業要給他報價")
        settle { count("要掛在哪個商機？") > 0 }

        say("先不用")
        settle { count("好，先不加。") > 0 }

        compose.onAllNodes(hasTag("chat-retry:")).assertCountEquals(0)
        assertEquals(0, api.todoCreateCalls.size)
    }

    @Test
    fun 第二個指的是選項卡片照畫面順序() {
        val (shop, house) = twoLan()
        api.fallback.chatModel = { request ->
            if (request.messagesList.size == 1) asking("你是問哪一家？", brandOption(house), brandOption(shop)) else ChatTurnResponse.newBuilder().setReply("好。").build()
        }
        show()
        openChat()
        say("山嵐的案子到哪了")
        settle { compose.onAllNodes(hasTag("chat-brand:")).fetchSemanticsNodes().size == 2 }

        say("第二個")
        settle { count("好。") > 0 }

        assertEquals(listOf(house, shop), api.fallback.chatCalls.last().recentCardsList.map { it.id })
    }

    @Test
    fun 已經有同名品牌_要不要另外建是按鈕() {
        knownBrand("山霧美業")
        api.fallback.chatModel = { request ->
            if (request.messagesList.size == 1) plan(create("山霧美業")) else ChatTurnResponse.newBuilder().setReply("好，不建了。").build()
        }
        show()
        openChat()
        say("新增山霧美業")
        settle { options("另外建一個").size == 1 }

        compose.onNode(option("不用了")).performScrollTo().performClick()
        settle { count("好，不建了。") > 0 }

        assertEquals("不用了", api.fallback.chatCalls.last().messagesList.last().text)
    }

    // ---------------------------------------------------------------- 票 #514：問選擇題時卡片本身就是選項

    @Test
    fun 問哪一家_點品牌卡片就是選它_不改名也不離開對話() {
        val (shop, house) = twoLan()
        api.fallback.chatModel = { request ->
            if (request.hasPicked()) ChatTurnResponse.newBuilder().setReply("好。").build()
            else asking("要選哪一家？", brandOption(shop), brandOption(house))
        }
        show()
        openChat()
        say("山嵐的案子")

        settle { compose.onAllNodes(hasTag("chat-brand:")).fetchSemanticsNodes().size == 2 }
        compose.onAllNodes(hasTag("chat-retry:")).assertCountEquals(0)
        compose.onNodeWithTag("chat-brand:$house").performScrollTo().performClick()
        settle { count("好。") > 0 && !ui().missy!!.chat.busy }

        val sent = api.fallback.chatCalls.last()
        assertEquals("山嵐茶坊", sent.messagesList.last().text)
        assertEquals(ChatCardKind.CHAT_CARD_KIND_BRAND to house, sent.picked.kind to sent.picked.id)
        assertTrue("沒有離開對話", exists("chat-panel"))
        assertFalse("沒有打開改名", exists("brand-name-input"))
    }

    @Test
    fun 問哪個商機_點商機卡片就是選它_不改名也不離開對話() {
        val (brand, first) = brandWithDeal("週年慶")
        val second = seedDeal(brand, "中秋禮盒")
        api.fallback.chatModel = { plan(todo("給他報價", brand)) }
        show()
        openChat()
        say("山霧美業要給他報價")

        settle { count("要掛在哪個商機？") > 0 }
        compose.onAllNodes(hasTag("chat-retry:")).assertCountEquals(0)
        compose.onNodeWithTag("chat-deal:$second").performScrollTo().performClick()
        createdTodo()

        assertEquals(second, api.todoCreateCalls.single().dealId)
        assertTrue("第一個商機沒有被選到", api.todosOf(first).isEmpty())
        assertTrue("沒有離開對話", exists("chat-panel"))
        assertFalse("沒有打開改名", exists("deal-name-input"))
    }

    @Test
    fun 問哪位聯絡人_點聯絡人卡片就是選它_不改聯絡人也不離開對話() {
        val brand = knownBrand("山霧美業")
        cloudContact("contact_pick", "林曉晴", brand)
        cloudContact("contact_other", "陳彥廷", brand)
        api.fallback.chatModel = { request ->
            if (request.hasPicked()) ChatTurnResponse.newBuilder().setReply("好。").build()
            else asking(
                "要選哪位聯絡人？",
                ChatOption.newBuilder().setCard(card(ChatCardKind.CHAT_CARD_KIND_CONTACT, "contact_pick")).build(),
                ChatOption.newBuilder().setCard(card(ChatCardKind.CHAT_CARD_KIND_CONTACT, "contact_other")).build(),
            )
        }
        show()
        openChat()
        say("山霧美業的窗口")

        settle {
            exists("chat-contact:contact_pick") && exists("chat-contact:contact_other") &&
                count("林曉晴") > 0 && count("陳彥廷") > 0
        }
        compose.onAllNodes(hasTag("chat-retry:")).assertCountEquals(0)
        compose.onNodeWithTag("chat-contact:contact_pick").performScrollTo().performClick()
        settle { count("好。") > 0 && !ui().missy!!.chat.busy }

        val sent = api.fallback.chatCalls.last()
        assertEquals("林曉晴", sent.messagesList.last().text)
        assertEquals(ChatCardKind.CHAT_CARD_KIND_CONTACT to "contact_pick", sent.picked.kind to sent.picked.id)
        assertTrue("沒有離開對話", exists("chat-panel"))
        assertFalse("沒有打開改聯絡人", exists("contact-input:contact_pick:NAME"))
    }

    @Test
    fun 問哪件待辦_點待辦卡片就是選它_不改待辦也不離開對話() {
        val (_, deal) = brandWithDeal("週年慶")
        show()
        openChat()
        onlyInCloud(deal, serverTodo("todo_pick", deal, "寄報價"), serverTodo("todo_other", deal, "寄樣品"))
        api.fallback.chatModel = { request ->
            if (request.hasPicked()) ChatTurnResponse.newBuilder().setReply("好。").build()
            else asking(
                "要選哪一件？",
                ChatOption.newBuilder().setCard(ref("todo_pick", deal)).build(),
                ChatOption.newBuilder().setCard(ref("todo_other", deal)).build(),
            )
        }
        say("哪一件待辦")

        settle { exists("chat-todo:todo_pick") && exists("chat-todo:todo_other") && count("寄報價") > 0 && count("寄樣品") > 0 }
        compose.onAllNodes(hasTag("chat-retry:")).assertCountEquals(0)
        compose.onNodeWithTag("chat-todo:todo_pick").performScrollTo().performClick()
        settle { count("好。") > 0 && !ui().missy!!.chat.busy }

        val sent = api.fallback.chatCalls.last()
        assertEquals("寄報價", sent.messagesList.last().text)
        assertEquals(ChatCardKind.CHAT_CARD_KIND_TODO to "todo_pick", sent.picked.kind to sent.picked.id)
        assertTrue("沒有離開對話", exists("chat-panel"))
        assertFalse("沒有打開改待辦", exists("todo-edit:todo_pick"))
    }

    @Test
    fun 選過之後點卡片回到原本的行為_不再送一次() {
        val (brand, _) = brandWithDeal("週年慶")
        val second = seedDeal(brand, "中秋禮盒")
        api.fallback.chatModel = { plan(todo("給他報價", brand)) }
        show()
        openChat()
        say("山霧美業要給他報價")
        settle { count("要掛在哪個商機？") > 0 }

        compose.onNodeWithTag("chat-deal:$second").performScrollTo().performClick()
        createdTodo()
        compose.waitForIdle()
        val calls = api.fallback.chatCalls.size
        val todos = api.fallback.createdTodos.size
        // 選過就沒有重複的選項按鈕；卡片回到原本：點名稱打開改名。
        compose.onAllNodes(hasTag("chat-option-off:")).assertCountEquals(0)
        compose.onNodeWithTag("chat-deal-name:$second", useUnmergedTree = true).performScrollTo().performClick()
        settle { exists("deal-name-input") }
        assertEquals(calls, api.fallback.chatCalls.size)
        assertEquals(todos, api.fallback.createdTodos.size)
    }

    @Test
    fun 問題過期之後點卡片回到原本的行為_不再送一次() {
        val (brand, _) = brandWithDeal("週年慶")
        val second = seedDeal(brand, "中秋禮盒")
        api.fallback.chatModel = { request ->
            if (request.messagesList.size == 1) plan(todo("給他報價", brand))
            else ChatTurnResponse.newBuilder().setReply("好，先不用。").build()
        }
        show()
        openChat()
        say("山霧美業要給他報價")
        settle { count("要掛在哪個商機？") > 0 }
        say("先不用")
        settle { count("好，先不用。") > 0 }
        val calls = api.fallback.chatCalls.size

        compose.onAllNodes(hasTag("chat-option-off:")).assertCountEquals(0)
        compose.onNodeWithTag("chat-deal:$second").performScrollTo().performClick()
        settle { ui().screen == T1Screen.Deal && ui().dealPage?.dealId == second }
        assertEquals(calls, api.fallback.chatCalls.size)
        assertTrue(api.todoCreateCalls.isEmpty())
    }

    @Test
    fun 連點兩下同一張商機卡片只送一次() {
        val (brand, first) = brandWithDeal("週年慶")
        val second = seedDeal(brand, "中秋禮盒")
        api.fallback.chatModel = { plan(todo("給他報價", brand)) }
        val gate = CompletableDeferred<Unit>()
        api.todoCreateGate = gate
        show()
        openChat()
        say("山霧美業要給他報價")
        settle { count("要掛在哪個商機？") > 0 }

        compose.onNodeWithTag("chat-deal:$second").performScrollTo().performTouchInput { doubleClick() }
        compose.waitForIdle()
        gate.complete(Unit)
        settle { api.todoCreateCalls.isNotEmpty() && ui().missy?.chat?.busy != true }

        assertEquals(1, api.todoCreateCalls.size)
        assertEquals(1, api.todosOf(second).size)
        assertTrue(api.todosOf(first).isEmpty())
    }

    // ---------------------------------------------------------------- 票 #516：鍵盤開著時看得到回覆開頭

    @Test
    fun 鍵盤開著_回覆一句話加兩張卡_先看得到回答開頭() {
        val (brand, deal) = brandWithDeal("週年慶")
        api.fallback.chatModel = { done("", "兩件都加好了。", todo("寄報價", brand), todo("寄樣品", brand)) }
        show()
        openChat()
        val keyboard = (360f * compose.activity.resources.displayMetrics.density).toInt()
        dispatchIme(keyboard)
        compose.mainClock.advanceTimeBy(400)
        compose.waitForIdle()

        say("山霧美業兩件待辦")
        settle {
            val chat = ui().missy?.chat
            chat != null && !chat.busy && chat.items.any { it.text == "兩件都加好了。" } &&
                chat.items.count { it.todo?.row?.text in setOf("寄報價", "寄樣品") } == 2
        }
        compose.mainClock.advanceTimeBy(1000)
        compose.waitForIdle()

        val firstId = api.todosOf(deal).first { it.text == "寄報價" }.todoId
        val window = (topWindow() ?: compose.activity.window.decorView).height
        val visibleBottom = window - keyboard
        val reply = textNode("兩件都加好了。")
        val firstCard = compose.onAllNodes(hasTestTag("chat-todo:$firstId"), useUnmergedTree = true)
            .fetchSemanticsNodes().firstOrNull()
        val detail = "window=$window keyboard=$keyboard visibleBottom=$visibleBottom " +
            "reply=${describeNode(reply)} first=${describeNode(firstCard)} scroll=${scrollRanges()}"
        assertTrue("回答開頭要完整看得到：$detail", isFullyVisible(reply, visibleBottom))
        assertTrue("第一張卡要完整看得到：$detail", isFullyVisible(firstCard, visibleBottom))
    }

    @Test
    fun 鍵盤開著_短回覆看得到整句() {
        api.fallback.chatModel = { ChatTurnResponse.newBuilder().setReply("好，記住了。").build() }
        show()
        openChat()
        val keyboard = (360f * compose.activity.resources.displayMetrics.density).toInt()
        dispatchIme(keyboard)
        compose.mainClock.advanceTimeBy(400)
        compose.waitForIdle()

        say("山霧美業記得回電")
        settle {
            val chat = ui().missy?.chat
            chat != null && !chat.busy && chat.items.any { it.text == "好，記住了。" }
        }
        compose.mainClock.advanceTimeBy(1000)
        compose.waitForIdle()

        val reply = textNode("好，記住了。")
        val visibleBottom = (topWindow() ?: compose.activity.window.decorView).height - keyboard
        assertTrue("短回覆要完整看得到：${describeNode(reply)}", isFullyVisible(reply, visibleBottom))
    }

    @Test
    fun 鍵盤開著_長回覆從開頭往下看() {
        val longReply = "第一句先說結論：這次先寄報價給山霧美業。\n" +
            (1..10).joinToString("") { "接下來第${it}點要把新店開幕檔期、中秋禮盒包裝與付款條件逐項確認清楚。" }
        api.fallback.chatModel = { ChatTurnResponse.newBuilder().setReply(longReply).build() }
        show()
        openChat()
        val keyboard = (360f * compose.activity.resources.displayMetrics.density).toInt()
        dispatchIme(keyboard)
        compose.mainClock.advanceTimeBy(400)
        compose.waitForIdle()

        say("山霧美業這次要談什麼")
        settle {
            val chat = ui().missy?.chat
            chat != null && !chat.busy && chat.items.any { it.text == longReply }
        }
        compose.mainClock.advanceTimeBy(1000)
        compose.waitForIdle()

        val reply = textNode("第一句先說結論")
        val list = compose.onNodeWithTag("chat-list").fetchSemanticsNode()
        val visibleBottom = (topWindow() ?: compose.activity.window.decorView).height - keyboard
        val detail = "list=${list.positionInWindow.y}..${list.positionInWindow.y + list.size.height} " +
            "reply=${describeNode(reply)} visibleBottom=$visibleBottom"
        assertTrue("長回覆的開頭要對到上面：$detail", reply != null && reply.positionInWindow.y >= list.positionInWindow.y - 1f &&
            reply.positionInWindow.y <= list.positionInWindow.y + 32f)
        assertTrue("長回覆要從上面開始看得到：$detail", reply != null && reply.boundsInRoot.height > 0 && reply.size.height > list.size.height)
        assertTrue("長回覆下面會超出畫面：$detail", reply != null && reply.positionInWindow.y + reply.size.height > list.positionInWindow.y + list.size.height)
    }

    @Test
    fun 鍵盤開著_連續兩則回覆都從開頭看() {
        val (brand, deal) = brandWithDeal("週年慶")
        var turn = 0
        api.fallback.chatModel = {
            turn++
            if (turn == 1) {
                done("", "第一則回答。", todo("第一件", brand), todo("第二件", brand))
            } else {
                done("", "第二則回答。", todo("第三件", brand), todo("第四件", brand))
            }
        }
        show()
        openChat()
        val keyboard = (360f * compose.activity.resources.displayMetrics.density).toInt()
        dispatchIme(keyboard)
        compose.mainClock.advanceTimeBy(400)
        compose.waitForIdle()

        say("第一題")
        settle {
            val chat = ui().missy?.chat
            chat != null && !chat.busy && chat.items.any { it.text == "第一則回答。" } && api.todosOf(deal).size == 2
        }
        compose.mainClock.advanceTimeBy(1000)
        compose.waitForIdle()
        val first = textNode("第一則回答。")
        val visibleBottom = (topWindow() ?: compose.activity.window.decorView).height - keyboard
        assertTrue("第一則開頭要看得到：${describeNode(first)}", isFullyVisible(first, visibleBottom))

        say("第二題")
        settle {
            val chat = ui().missy?.chat
            chat != null && !chat.busy && chat.items.any { it.text == "第二則回答。" } && api.todosOf(deal).size == 4
        }
        compose.mainClock.advanceTimeBy(1000)
        compose.waitForIdle()
        val second = textNode("第二則回答。")
        val third = api.todosOf(deal).first { it.text == "第三件" }.todoId
        val thirdCard = compose.onAllNodes(hasTestTag("chat-todo:$third"), useUnmergedTree = true).fetchSemanticsNodes().firstOrNull()
        assertTrue("第二則開頭要看得到：${describeNode(second)} scroll=${scrollRanges()} list=${describeNode(compose.onNodeWithTag("chat-list").fetchSemanticsNode())}", isFullyVisible(second, visibleBottom))
        assertTrue("第二則第一張卡要看得到：${describeNode(thirdCard)}", isFullyVisible(thirdCard, visibleBottom))
    }

    @Test
    fun 鍵盤開著_正在看舊訊息時新回覆不拉走畫面() {
        val oldReply = "舊回覆。" + (1..8).joinToString("") { "第${it}句先把這件事的來龍去脈交代清楚。" }
        api.fallback.chatModel = { ChatTurnResponse.newBuilder().setReply(oldReply).build() }
        show()
        openChat()
        val keyboard = (360f * compose.activity.resources.displayMetrics.density).toInt()
        dispatchIme(keyboard)
        compose.mainClock.advanceTimeBy(400)
        compose.waitForIdle()

        say("舊問題")
        settle {
            val chat = ui().missy?.chat
            chat != null && !chat.busy && chat.items.any { it.text == oldReply }
        }
        compose.mainClock.advanceTimeBy(1000)
        compose.waitForIdle()

        val gate = CompletableDeferred<Unit>()
        api.fallback.chatGate = gate
        api.fallback.chatModel = { ChatTurnResponse.newBuilder().setReply("新回覆。").build() }
        say("新問題")
        settle { ui().missy?.chat?.waiting == true }
        compose.waitForIdle()
        // 等待回覆時往上滑看舊訊息。
        val oldMatcher = SemanticsMatcher("舊問題") { node ->
            node.config.getOrNull(SemanticsProperties.Text).orEmpty()
                .any { it.text.replace("\u2060", "").contains("舊問題") }
        }
        compose.onNodeWithTag("chat-list").performScrollToNode(oldMatcher)
        compose.waitForIdle()
        val visibleBottom = (topWindow() ?: compose.activity.window.decorView).height - keyboard
        val oldNodes = oldNodes("舊問題")
        val old = oldNodes.firstOrNull { it.positionInWindow.y >= 0f && it.positionInWindow.y < visibleBottom && it.boundsInRoot.height > 0 }
        val oldY = old?.positionInWindow?.y
        assertTrue("往上滑後要看得到舊訊息：old=${oldNodes.map(::describeNode)} scroll=${scrollRanges()} chat=${exists("chat-panel")}", old != null)

        gate.complete(Unit)
        settle {
            val chat = ui().missy?.chat
            chat != null && !chat.busy && chat.items.any { it.text == "新回覆。" }
        }
        compose.mainClock.advanceTimeBy(1000)
        compose.waitForIdle()
        val after = oldNodes("舊問題").firstOrNull { it.boundsInRoot.height > 0 }
        assertTrue(
            "新回覆不該把舊訊息拉走：before=$oldY after=${describeNode(after)}",
            after != null && oldY != null && after.positionInWindow?.y != null &&
                kotlin.math.abs(after.positionInWindow.y - oldY) <= 2f,
        )
    }

    private fun oldNodes(text: String): List<SemanticsNode> = compose.onAllNodes(
        SemanticsMatcher("舊訊息含 $text") { node ->
            node.config.getOrNull(SemanticsProperties.Text).orEmpty()
                .any { it.text.replace("\u2060", "").contains(text) }
        },
        useUnmergedTree = true,
    ).fetchSemanticsNodes()

    @Test
    fun 鍵盤開著_看完舊訊息捲回最新後要看到回答開頭() {
        val oldReply = "舊回覆。" + "來龍去脈交代清楚。".repeat(35)
        api.fallback.chatModel = { ChatTurnResponse.newBuilder().setReply(oldReply).build() }
        show()
        openChat()
        val keyboard = (360f * compose.activity.resources.displayMetrics.density).toInt()
        dispatchIme(keyboard)
        compose.waitForIdle()
        say("舊問題")
        settle { ui().missy?.chat?.items?.any { it.text == oldReply } == true && ui().missy?.chat?.busy == false }
        val gate = CompletableDeferred<Unit>()
        api.fallback.chatGate = gate
        val answer = "新回覆開頭。" + "請確認後續細節。".repeat(45)
        api.fallback.chatModel = { ChatTurnResponse.newBuilder().setReply(answer).build() }
        say("新問題")
        settle { ui().missy?.chat?.waiting == true }
        val list = compose.onNodeWithTag("chat-list")
        list.performScrollToNode(SemanticsMatcher("舊問題") { node ->
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text.replace("\u2060", "").contains("舊問題") }
        })
        compose.waitForIdle()
        val bottom = (topWindow() ?: compose.activity.window.decorView).height - keyboard
        assertTrue(isFullyVisible(textNode("舊問題"), bottom))
        list.performTouchInput { swipeUp() }
        compose.waitForIdle()
        assertTrue(isFullyVisible(textNode("新問題"), bottom))
        gate.complete(Unit)
        settle { ui().missy?.chat?.items?.any { it.text == answer } == true && ui().missy?.chat?.busy == false }
        compose.mainClock.advanceTimeBy(1000)
        compose.waitForIdle()
        val top = list.fetchSemanticsNode().positionInWindow.y
        val reply = textNode("新回覆開頭")
        assertTrue("listTop=$top reply=${describeNode(reply)}", reply != null && reply.positionInWindow.y >= top - 1f)
    }

    private fun topWindow(): View? = ShadowDialog.getLatestDialog()?.takeIf { it.isShowing }?.window?.decorView

    private fun isFullyVisible(node: SemanticsNode?, visibleBottom: Int): Boolean {
        if (node == null) return false
        val top = node.positionInWindow.y
        val bottom = top + node.size.height
        return top >= 0f && bottom <= visibleBottom + 1f && node.boundsInRoot.height >= node.size.height - 1
    }

    private fun describeNode(node: SemanticsNode?): String =
        node?.let { "${it.positionInWindow.y}..${it.positionInWindow.y + it.size.height} h=${it.size.height} visible=${it.boundsInRoot}" } ?: "null"

    private fun textNode(text: String): SemanticsNode? = compose.onAllNodes(
        SemanticsMatcher("含 $text") { node ->
            node.config.getOrNull(SemanticsProperties.Text).orEmpty()
                .any { it.text.replace("\u2060", "").replace("\u00A0", " ").contains(text) }
        },
        useUnmergedTree = true,
    ).fetchSemanticsNodes().firstOrNull()

    private fun scrollRanges(): String = compose
        .onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
        .fetchSemanticsNodes()
        .joinToString { node ->
            val range = node.config[SemanticsProperties.VerticalScrollAxisRange]
            "${range.value()}\uff0f${range.maxValue()}@${node.boundsInRoot}"
        }

    private fun dispatchIme(bottom: Int) {
        val insets = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, bottom))
            .setVisible(WindowInsetsCompat.Type.ime(), bottom > 0)
            .build()
        compose.runOnUiThread {
            dispatch(compose.activity.window.decorView, insets)
            topWindow()?.let { dispatch(it, insets) }
        }
    }

    private fun dispatch(view: View, insets: WindowInsetsCompat) {
        ViewCompat.dispatchApplyWindowInsets(view, insets)
        if (view is ViewGroup) (0 until view.childCount).forEach { dispatch(view.getChildAt(it), insets) }
    }

    private fun twoLan(): Pair<String, String> = knownBrand("山嵐茶行") to knownBrand("山嵐茶坊")

    private fun brandOption(id: String): ChatOption =
        ChatOption.newBuilder().setCard(card(ChatCardKind.CHAT_CARD_KIND_BRAND, id)).build()

    private fun label(text: String): ChatOption = ChatOption.newBuilder().setLabel(text).build()

    private fun asking(reply: String, vararg options: ChatOption): ChatTurnResponse =
        ChatTurnResponse.newBuilder().setReply(reply).addAllOptions(options.asList()).build()

    /** 還能按的那一顆按鈕選項（文字選項）。 */
    private fun option(spoken: String) = SemanticsMatcher("可按的選項 $spoken") { node ->
        node.config.getOrNull(SemanticsProperties.TestTag).orEmpty().startsWith("chat-retry:") && spoken in node.spoken()
    }

    private fun options(label: String) = compose.onAllNodes(button(label)).fetchSemanticsNodes()

    private fun optionId(label: String): String =
        options(label).single().config[SemanticsProperties.TestTag].removePrefix("chat-retry:")

    private fun androidx.compose.ui.semantics.SemanticsNode.spoken(): List<String> =
        config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() + text()

    // ---------------------------------------------------------------- 小工具

    /** 列出可掛的案子那幾顆鈕（排版用的不斷行字元不算）。 */
    private fun button(label: String) = SemanticsMatcher("chat-retry 寫著 $label") { node ->
        node.config.getOrNull(SemanticsProperties.TestTag).orEmpty().startsWith("chat-retry:") && node.text().contains(label)
    }

    private fun undoFor(todoId: String) = hasTag("chat-undo:") and hasAnyAncestor(hasTestTag("chat-todo:$todoId"))

    /** 票 #421：「上次跟山霧談到哪？順便記得下週三前給他報價」。雲端回空的 reply、一句重點、一個待辦。 */
    @Test
    fun 一句又問又交代做事_重點和出處也看得到() {
        val (brand, deal) = brandWithDeal("週年慶")
        val source = com.toptomcruise.missy.v2.ChatSource.newBuilder()
            .setKind(com.toptomcruise.missy.v2.ChatSourceKind.CHAT_SOURCE_KIND_NOTE)
            .setId("note_quote").setDate("2025-12-10").setDealId(deal).setBrandId(brand)
        val point = com.toptomcruise.missy.v2.ChatPoint.newBuilder().setText("吳店長希望壓到 390 元").addSources(source)
        api.fallback.chatModel = { plan(todo("給他報價", brand, due = "2025-12-24")).toBuilder().addPoints(point).build() }
        show()
        openChat()

        say("上次跟山霧談到哪？順便記得下週三前給他報價")
        createdTodo()

        assertSays("吳店長希望壓到 390 元")
        assertSays("看出處（1 筆）")
        compose.onNode(hasTag("chat-sources-toggle:")).performScrollTo().performClick()
        compose.waitForIdle()
        assertSays("12月10日（三） 往來紀錄")
    }

    /** 等到雲端建好、待辦卡畫出來。 */
    private fun createdTodo(): String {
        fun made() = api.serverDeals.keys.flatMap(api::todosOf).firstOrNull()?.todoId
        settle { made()?.let { exists("chat-todo:$it") } == true }
        return checkNotNull(made())
    }

    @Test
    fun 按之前那一案被刪了_說找不到_不掛到別案() {
        val (brand, first) = brandWithDeal("週年慶")
        val second = seedDeal(brand, "中秋禮盒")
        api.fallback.chatModel = { plan(todo("給他報價", brand)) }
        show()
        openChat()
        say("山霧美業要給他報價")
        settle { count("要掛在哪個商機？") > 0 }

        api.serverDeals.remove(second)
        compose.onNodeWithTag("chat-deal:$second").performScrollTo().performClick()

        settle { count("找不到這個商機") > 0 && !ui().missy!!.chat.busy }
        assertEquals(listOf(second), api.todoCreateCalls.map { it.dealId }.distinct())
        assertTrue(api.todosOf(first).isEmpty())
    }

    // ---------------------------------------------------------------- 票 #521：說改期就改原本那件

    @Test
    fun 說改期_改原本那件_看得到從哪天改到哪天_可復原() {
        val (_, deal) = brandWithDeal("週年慶")
        val todoId = "todo_reschedule"
        api.seedDeal(api.serverDeals.getValue(deal), todos = listOf(serverTodo(todoId, deal, "寄三份樣品", "2025-12-20")))
        api.fallback.chatModel = { plan(changeDue(todoId, "寄三份樣品", "2025-12-22", "2025-12-20", 1, deal)) }
        show()
        openChat()

        say("把寄三份樣品改到 12/22")
        settle { exists("chat-todo:$todoId") && count("已從") > 0 && !ui().missy!!.chat.busy }

        assertSays("12月20日（六）")
        assertSays("12月22日（一）")
        assertTrue("沒有多新增一件", api.todoCreateCalls.isEmpty())
        assertEquals(1, api.todosOf(deal).size)
        assertEquals("2025-12-22", api.todosOf(deal).single().due.dueDate)
        assertEquals("2025-12-22", vault.todo(todoId)?.due?.dueDate)

        compose.onNode(undoFor(todoId)).performScrollTo().performClick()
        settle { count("已復原到") > 0 && !ui().missy!!.chat.busy }

        assertSays("12月20日（六）")
        assertEquals("2025-12-20", api.todosOf(deal).single().due.dueDate)
        assertEquals("2025-12-20", vault.todo(todoId)?.due?.dueDate)
        assertEquals(1, api.todosOf(deal).size)
        assertEquals(0, compose.onAllNodes(hasTag("chat-undo:")).fetchSemanticsNodes().size)
    }

    @Test
    fun 改期回應遺失_再試一次只生效一次() {
        val (_, deal) = brandWithDeal("週年慶")
        val todoId = "todo_lost"
        api.seedDeal(api.serverDeals.getValue(deal), todos = listOf(serverTodo(todoId, deal, "寄三份樣品", "2025-12-20")))
        api.fallback.chatModel = { plan(changeDue(todoId, "寄三份樣品", "2025-12-22", "2025-12-20", 1, deal)) }
        api.dropNextDueResponse = true
        show()
        openChat()

        say("把寄三份樣品改到 12/22")
        settle { count("沒有改成") > 0 && !ui().missy!!.chat.busy }

        assertSays("把寄三份樣品改到 12/22")
        assertEquals("雲端已生效", "2025-12-22", api.todosOf(deal).single().due.dueDate)
        assertNull("失敗時不先改本機", vault.todo(todoId))

        compose.onNode(hasTag("chat-retry:")).performScrollTo().performClick()
        settle { exists("chat-todo:$todoId") && count("已從") > 0 && !ui().missy!!.chat.busy }

        assertEquals("2025-12-22", api.todosOf(deal).single().due.dueDate)
        assertEquals("2025-12-22", vault.todo(todoId)?.due?.dueDate)
        assertEquals("2", api.todosOf(deal).single().revision.toString())
        assertEquals(1, api.todosOf(deal).size)
        assertEquals(1, api.dueChangeCalls.map { it.first }.distinct().size)
    }

    @Test
    fun 改期再試一次連點兩下_只送一次() {
        val (_, deal) = brandWithDeal("週年慶")
        val todoId = "todo_double"
        api.seedDeal(api.serverDeals.getValue(deal), todos = listOf(serverTodo(todoId, deal, "寄三份樣品", "2025-12-20")))
        api.fallback.chatModel = { plan(changeDue(todoId, "寄三份樣品", "2025-12-22", "2025-12-20", 1, deal)) }
        api.dropNextDueResponse = true
        show()
        openChat()
        say("把寄三份樣品改到 12/22")
        settle { count("沒有改成") > 0 && !ui().missy!!.chat.busy }

        val gate = CompletableDeferred<Unit>()
        api.dueChangeGate = gate
        val retryId = ui().missy!!.chat.items.single { it.retryLabel != null }.id
        compose.runOnUiThread {
            presenter.value.retryChat(retryId)
            presenter.value.retryChat(retryId)
        }
        settle { api.dueChangeCalls.size == 2 && ui().missy!!.chat.busy }
        gate.complete(Unit)
        settle { exists("chat-todo:$todoId") && count("已從") > 0 && !ui().missy!!.chat.busy }

        assertEquals(2, api.dueChangeCalls.size)
        assertEquals(1, api.dueChangeCalls.map { it.first }.distinct().size)
        assertEquals(1, api.todosOf(deal).size)
        assertEquals("2025-12-22", api.todosOf(deal).single().due.dueDate)
    }

    @Test
    fun 別台先改過或完成_不蓋掉_照實說() {
        val (_, deal) = brandWithDeal("週年慶")
        val doneTodo = "todo_done_elsewhere"
        val movedTodo = "todo_moved_elsewhere"
        api.seedDeal(
            api.serverDeals.getValue(deal),
            todos = listOf(
                serverTodo(doneTodo, deal, "寄合約", "2025-12-20"),
                serverTodo(movedTodo, deal, "寄報價", "2025-12-20"),
            ),
        )
        api.fallback.chatModel = { request ->
            val said = request.messagesList.last().text
            if ("寄合約" in said) {
                api.advanceTodoExternally(doneTodo) { it.state = TodoState.TODO_STATE_DONE }
                plan(changeDue(doneTodo, "寄合約", "2025-12-22", "2025-12-20", 1, deal))
            } else {
                api.advanceTodoExternally(movedTodo) { it.due = it.due.toBuilder().setDueDate("2025-12-23").build() }
                plan(changeDue(movedTodo, "寄報價", "2025-12-22", "2025-12-20", 1, deal))
            }
        }
        show()
        openChat()

        say("把寄合約改到 12/22")
        settle { count("已完成，沒有改期限") > 0 && !ui().missy!!.chat.busy }
        assertEquals(TodoState.TODO_STATE_DONE, api.todosOf(deal).first { it.todoId == doneTodo }.state)
        assertEquals("2025-12-20", api.todosOf(deal).first { it.todoId == doneTodo }.due.dueDate)
        assertEquals(0, compose.onAllNodes(hasTag("chat-undo:")).fetchSemanticsNodes().size)

        say("把寄報價改到 12/22")
        settle { count("剛在別處改過，沒有改期限") > 0 && !ui().missy!!.chat.busy }
        assertEquals("2025-12-23", api.todosOf(deal).first { it.todoId == movedTodo }.due.dueDate)
        assertEquals("2025-12-23", vault.todo(movedTodo)?.due?.dueDate)
        assertEquals(2, api.todosOf(deal).size)
        assertTrue(api.todoCreateCalls.isEmpty())
    }

    @Test
    fun 改期斷網_留住那句話_可以再試() {
        val (_, deal) = brandWithDeal("週年慶")
        val todoId = "todo_offline"
        api.seedDeal(api.serverDeals.getValue(deal), todos = listOf(serverTodo(todoId, deal, "寄三份樣品", "2025-12-20")))
        api.fallback.chatModel = { plan(changeDue(todoId, "寄三份樣品", "2025-12-22", "2025-12-20", 1, deal)) }
        api.offline = true
        show()
        openChat()

        say("把寄三份樣品改到 12/22")
        settle { count("沒有改成") > 0 && !ui().missy!!.chat.busy }
        assertSays("把寄三份樣品改到 12/22")
        assertEquals("2025-12-20", api.todosOf(deal).single().due.dueDate)

        api.offline = false
        compose.onNode(hasTag("chat-retry:")).performScrollTo().performClick()
        settle { exists("chat-todo:$todoId") && count("已從") > 0 && !ui().missy!!.chat.busy }
        assertEquals("2025-12-22", api.todosOf(deal).single().due.dueDate)
    }

    @Test
    fun 改期失敗_看得到想改到哪天_不能說成已改好() {
        val (_, deal) = brandWithDeal("週年慶")
        val todoId = "todo_failed_note"
        api.seedDeal(api.serverDeals.getValue(deal), todos = listOf(serverTodo(todoId, deal, "寄三份樣品", "2025-12-20")))
        api.fallback.chatModel = { plan(changeDue(todoId, "寄三份樣品", "2025-12-22", "2025-12-20", 1, deal)) }
        api.offline = true
        show()
        openChat()

        say("把寄三份樣品改到 12/22")
        settle { count("沒有改成") > 0 && !ui().missy!!.chat.busy }

        assertSays("想從 12月20日（六）")
        assertSays("改到 12月22日（一）")
        assertEquals(0, count("已從"))
        assertEquals(0, count("已改到"))
    }

    @Test
    fun 改期送出中被關掉_重開再送只有一次() {
        val (_, deal) = brandWithDeal("週年慶")
        val todoId = "todo_killed"
        api.seedDeal(api.serverDeals.getValue(deal), todos = listOf(serverTodo(todoId, deal, "寄三份樣品", "2025-12-20")))
        api.fallback.chatModel = { plan(changeDue(todoId, "寄三份樣品", "2025-12-22", "2025-12-20", 1, deal)) }
        api.dueChangeGate = CompletableDeferred()
        show()
        openChat()
        say("把寄三份樣品改到 12/22")
        settle { api.dueChangeCalls.size == 1 }
        api.dueChangeGate = null

        rebuildPresenter()
        openChat()
        settle { count("沒送成功") > 0 }
        compose.onNode(hasTag("chat-retry:")).performScrollTo().performClick()
        settle { exists("chat-todo:$todoId") && count("已從") > 0 && !ui().missy!!.chat.busy }

        assertEquals(1, api.todosOf(deal).size)
        assertEquals("2025-12-22", api.todosOf(deal).single().due.dueDate)
        assertEquals(2, api.dueChangeCalls.size)
        assertEquals(1, api.dueChangeCalls.map { it.first }.distinct().size)
    }

    @Test
    fun 分不出哪一件_列出待辦卡片_點哪件就改那件() {
        val (_, deal) = brandWithDeal("週年慶")
        val first = "todo_pick_a"
        val second = "todo_pick_b"
        api.seedDeal(
            api.serverDeals.getValue(deal),
            todos = listOf(
                serverTodo(first, deal, "寄樣品給林經理", "2025-12-20"),
                serverTodo(second, deal, "寄報價給林經理", "2025-12-21"),
            ),
        )
        api.fallback.chatModel = { request ->
            if (request.hasPicked()) {
                plan(changeDue(second, "寄報價給林經理", "2025-12-23", "2025-12-21", 1, deal))
            } else {
                asking(
                    "要改哪一件？",
                    ChatOption.newBuilder().setCard(ref(first, deal)).build(),
                    ChatOption.newBuilder().setCard(ref(second, deal)).build(),
                )
            }
        }
        show()
        openChat()

        say("寄給林經理的那件改到下週二")
        settle { exists("chat-todo:$first") && exists("chat-todo:$second") && count("要改哪一件？") > 0 }
        compose.onNodeWithTag("chat-todo:$second").performScrollTo().performClick()
        settle { exists("chat-todo:$second") && count("已從") > 0 && !ui().missy!!.chat.busy }

        assertEquals(second, api.fallback.chatCalls.last().picked.id)
        assertEquals("2025-12-23", api.todosOf(deal).first { it.todoId == second }.due.dueDate)
        assertEquals("2025-12-20", api.todosOf(deal).first { it.todoId == first }.due.dueDate)
        assertEquals(2, api.todosOf(deal).size)
        assertTrue(api.todoCreateCalls.isEmpty())
    }

    @Test
    fun 一句改兩件_復原只退回那一件() {
        val (_, deal) = brandWithDeal("週年慶")
        val first = "todo_two_a"
        val second = "todo_two_b"
        api.seedDeal(
            api.serverDeals.getValue(deal),
            todos = listOf(
                serverTodo(first, deal, "寄樣品", "2025-12-20"),
                serverTodo(second, deal, "寄報價", "2025-12-20"),
            ),
        )
        api.fallback.chatModel = {
            plan(
                changeDue(first, "寄樣品", "2025-12-22", "2025-12-20", 1, deal),
                changeDue(second, "寄報價", "2025-12-22", "2025-12-20", 1, deal),
            )
        }
        show()
        openChat()

        say("寄樣品跟寄報價都改到 12/22")
        settle { ui().missy!!.chat.items.count { it.todo?.canUndo == true } == 2 && !ui().missy!!.chat.busy }
        val undoId = ui().missy!!.chat.items.first { it.todo?.canUndo == true }.id
        compose.onNode(hasTestTag("chat-undo:$undoId")).performScrollTo().performClick()
        settle { count("已復原到") > 0 && !ui().missy!!.chat.busy }

        assertEquals("2025-12-20", api.todosOf(deal).first { it.todoId == first }.due.dueDate)
        assertEquals("2025-12-22", api.todosOf(deal).first { it.todoId == second }.due.dueDate)
        assertEquals(1, ui().missy!!.chat.items.count { it.todo?.canUndo == true })
    }

    private fun changeDue(
        todoId: String,
        text: String,
        dueDate: String,
        previousDueDate: String,
        baseRevision: Long,
        dealId: String,
        draftId: String = "",
    ): ChatAction = ChatAction.newBuilder()
        .setAction("todo.changeDue")
        .setTodoChangeDue(
            ChatTodoChangeDue.newBuilder()
                .setTodoId(todoId)
                .setText(text)
                .setDueDate(dueDate)
                .setPreviousDueDate(previousDueDate)
                .setBaseRevision(baseRevision)
                .setDealId(dealId)
                .setDraftId(draftId),
        )
        .build()

    private fun brandWithDeal(name: String, stage: DealStage = DealStage.DEAL_STAGE_PROSPECT): Pair<String, String> {
        val brand = knownBrand("山霧美業")
        return brand to seedDeal(brand, name, stage)
    }

    private fun seedDeal(brandId: String, name: String, stage: DealStage = DealStage.DEAL_STAGE_PROSPECT): String {
        val dealId = "deal_seed_${api.serverDeals.size + 1}"
        api.seedDeal(
            Deal.newBuilder().setWorkspaceId(WORKSPACE).setDealId(dealId).setBrandId(brandId)
                .setShortName(name).setStage(stage).setRevision(1).build(),
        )
        return dealId
    }

    private fun todo(text: String, brandId: String, due: String = "", dealName: String = "", dealIndex: Int? = null): ChatAction {
        val fields = ChatTodoAdd.newBuilder().setText(text).setBrandId(brandId).setDueDate(due).setDealName(dealName)
        if (dealIndex != null) fields.dealActionIndex = dealIndex
        return ChatAction.newBuilder().setAction("todo.add").setTodoAdd(fields).build()
    }

    private fun todoInNewBrand(text: String, index: Int, due: String): ChatAction = ChatAction.newBuilder()
        .setAction("todo.add")
        .setTodoAdd(ChatTodoAdd.newBuilder().setText(text).setBrandActionIndex(index).setDueDate(due))
        .build()

    private fun contactInNewBrand(name: String, index: Int): ChatAction = ChatAction.newBuilder()
        .setAction("contact.create")
        .setContactCreate(ChatContactCreate.newBuilder().setName(name).setBrandActionIndex(index))
        .build()

    private fun knownBrand(name: String): String = runBlocking {
        val brandId = api.createBrand("seed_$name", name).brandId
        repository.refreshBrandCatalog()
        brandId
    }

    private fun renameTo(name: String) {
        compose.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag("deal-name-input"))).performTextReplacement(name)
        compose.waitForIdle()
        compose.onNodeWithTag("deal-name-submit").performClick()
        compose.waitForIdle()
    }

    private fun plan(vararg actions: ChatAction): ChatTurnResponse =
        ChatTurnResponse.newBuilder().addAllActions(actions.asList()).build()

    private fun contact(name: String, brandId: String, phone: String): ChatAction = ChatAction.newBuilder()
        .setAction("contact.create")
        .setContactCreate(ChatContactCreate.newBuilder().setName(name).setBrandId(brandId).addPhones(phone))
        .build()

    /** 送到雲端的是代號；替身照模型看到的那個代號回。 */
    private fun phoneCode(request: ChatTurnRequest): String =
        checkNotNull(Regex("〔電話\\d+〕").find(request.messagesList.last().text)) { "沒遮號碼" }.value

    private fun create(name: String): ChatAction = ChatAction.newBuilder()
        .setAction("brand.create")
        .setBrandCreate(ChatBrandCreate.newBuilder().setDisplayName(name))
        .build()

    private fun deal(name: String, brandId: String, separate: Boolean = false): ChatAction = ChatAction.newBuilder()
        .setAction("deal.create")
        .setDealCreate(ChatDealCreate.newBuilder().setShortName(name).setBrandId(brandId).setSeparate(separate))
        .build()

    private fun show() {
        presenter = mutableStateOf(newPresenter())
        compose.setContent {
            MissyTheme { androidx.compose.runtime.key(presenter.value) { T1App(presenter.value) } }
        }
        compose.waitForIdle()
    }

    /** App 被關掉再開：同一份本機資料，換一個全新的畫面狀態。 */
    private fun rebuildPresenter() {
        val next = newPresenter()
        compose.runOnUiThread { presenter.value = next }
        compose.waitForIdle()
    }

    private fun ui() = presenter.value.ui.value

    private fun settle(predicate: () -> Boolean) {
        runCatching {
            compose.waitUntil(10_000) {
                compose.waitForIdle()
                predicate()
            }
        }
        compose.waitForIdle()
        assertTrue("沒等到：screen=${ui().screen} chat=${ui().missy?.chat} notice=${ui().notice?.message}", predicate())
    }

    private fun openChat() {
        compose.runOnUiThread { presenter.value.openMissy() }
        settle { exists("chat-panel") }
    }

    private fun closeChat() {
        compose.onNodeWithTag("chat-close").performClick()
        settle { !exists("chat-panel") }
    }

    private fun say(text: String) {
        compose.onNodeWithTag("chat-input").performTextInput(text)
        compose.onNodeWithTag("chat-send").performClick()
        compose.waitForIdle()
    }

    private fun exists(tag: String) = compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()

    private fun hasTag(prefix: String) = SemanticsMatcher("testTag 開頭 $prefix") { node ->
        node.config.getOrNull(SemanticsProperties.TestTag)?.startsWith(prefix) == true
    }

    private fun androidx.compose.ui.semantics.SemanticsNode.text(): String =
        config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString("") { it.text }.replace("\u2060", "")

    /** 畫面上（含輸入框）看得到幾處這段字；排版用的不斷行字元不算。 */
    private fun count(text: String): Int = compose.onAllNodes(
        SemanticsMatcher("含 $text") { node ->
            val shown = node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } +
                listOfNotNull(node.config.getOrNull(SemanticsProperties.EditableText)?.text)
            shown.any { it.replace("\u2060", "").replace("\u00A0", " ").contains(text) }
        },
        useUnmergedTree = true,
    ).fetchSemanticsNodes().size

    private fun assertSays(text: String) = assertTrue("畫面沒有：$text", count(text) > 0)


    private fun buildRepository(target: Vault, workspaceId: String) = MissyRepository(
        vault = target,
        editor = DraftEditor(target, api, clock, schedule = {}),
        processor = ProcessingCoordinator(
            vault = target,
            api = api,
            uploader = SegmentUploader(api) { emptyList() },
            clock = clock,
            timezone = { "Asia/Taipei" },
            onDraftReady = {},
        ),
        clock = clock,
        appContext = context,
        connectivity = network,
        workspaceId = workspaceId,
        deviceId = { "dev_test" },
        auth = auth,
        recovery = RecordingRecovery(dir, target),
        scope = repositoryScope,
        zone = { java.time.ZoneId.of("Asia/Taipei") },
        storageAvailableBytes = { Long.MAX_VALUE / 4 },
        cloudApi = api,
        deals = DealCoordinator(vault = target, api = api, clock = clock),
    )

    private fun newPresenter(): T1Presenter {
        presenterScope.cancel()
        presenterScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        return T1Presenter(repository, auth, context, presenterScope, clock = clock)
    }

    private class FakeSession : SessionAccess {
        private var current: SessionPair? = SessionPair("tok", WORKSPACE)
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

    private companion object {
        /** 案子替身回的商機都寫這個帳號。 */
        const val WORKSPACE = "ws_test"
        const val PHONE_NOT_KEPT = "號碼沒有存進待辦，要留的話跟我說加到誰的聯絡人。"
    }
}
