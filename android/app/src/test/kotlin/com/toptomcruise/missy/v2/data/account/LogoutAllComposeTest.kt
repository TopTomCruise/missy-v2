package com.toptomcruise.missy.v2.data.account

import com.toptomcruise.missy.v2.data.answerPending
import android.app.Application
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.PendingAnswerKind
import com.toptomcruise.missy.v2.data.AppContainer
import com.toptomcruise.missy.v2.data.draft.LegacyWriteStatus
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import com.toptomcruise.missy.v2.ui.T1AccountHost
import com.toptomcruise.missy.v2.ui.T1Presenter
import com.toptomcruise.missy.v2.ui.T1Screen
import com.toptomcruise.missy.v2.ui.T1TestHostActivity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 登出所有裝置（票 #62）：真的 AppContainer、Accounts、Vault 與 T1Presenter，只換 session、雲端與 SQLite 驅動。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class LogoutAllComposeTest : AccountSwitchTestBase() {
    /** 4 秒復原窗要能用手上的固定時鐘走過去（連網動作只在窗過了才送）。 */
    override val appClock: com.toptomcruise.missy.v2.data.time.Clock get() = clock
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val presenterScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var presenter: T1Presenter

    @After
    fun tearDown() {
        presenterScope.cancel()
        val job = presenterScope.coroutineContext[Job]
        val deadline = System.currentTimeMillis() + 5_000
        while (job?.isCompleted != true && System.currentTimeMillis() < deadline) {
            compose.waitForIdle()
            Thread.sleep(10)
        }
        assertTrue("presenter scope 未在時限內結束", job?.isCompleted == true)
    }

    @Test
    fun settingsAccountSectionHasLogoutAllRowWithoutDeviceCount() {
        launchUi()
        openSettings()
        compose.onNode(hasText("帳號與裝置")).assertExists()
        compose.onNode(hasText("登出所有裝置") and hasClickAction()).assertExists()
        compose.onAllNodes(hasText("台")).assertCountEquals(0)
    }

    @Test
    fun logoutAllRowOpensS12ConfirmSheetAndCancelClosesIt() {
        launchUi()
        openSettings()
        compose.onNodeWithTag("settings-logout-all").performClick()
        val inSheet = hasAnyAncestor(isDialog())
        compose.waitUntilAtLeastOneExists(hasText("登出所有裝置？") and inSheet, 10_000)
        compose.onNode(hasText("所有登入過的裝置（包含這台）都會登出，下次要重新登入，無法復原。") and inSheet).assertExists()
        compose.onNode(hasText("取消") and hasClickAction() and inSheet).assertExists()
        compose.onNode(hasText("登出所有裝置") and hasClickAction() and inSheet).assertExists()
        compose.onNode(hasText("取消") and hasClickAction() and inSheet).performClick()
        awaitIdle { compose.onAllNodes(hasText("登出所有裝置？")).fetchSemanticsNodes().isEmpty() }
        compose.onNode(hasText("帳號與裝置")).assertExists()
    }

    @Test
    fun confirm204ClearsLocalLoginAndReturnsToLoginScreen() {
        val app = launchUi()
        openSettings()
        confirmLogoutAll()
        awaitIdle { !app.auth.state.value.signedIn && session.saved == null }
        compose.waitUntilAtLeastOneExists(hasText("已登出所有裝置"), 10_000)
        compose.onNode(hasText("用 Google 登入") and hasClickAction()).assertExists()
        compose.onNode(hasText("已登出所有裝置")).assertExists()
        compose.onAllNodes(hasText("帳號與裝置")).assertCountEquals(0)
        assertEquals(1, cloud("ws_jia").logoutAllCalls)
        assertTrue("伺服器已撤銷所有登入", cloud("ws_jia").expiredSession)
    }

    @Test
    fun confirm401AlsoCountsAsLoggedOut() {
        val app = launchUi()
        cloud("ws_jia").logoutAllUnauthorized = true
        openSettings()
        confirmLogoutAll()
        awaitIdle { !app.auth.state.value.signedIn && session.saved == null }
        compose.waitUntilAtLeastOneExists(hasText("已登出所有裝置"), 10_000)
        compose.onNode(hasText("用 Google 登入") and hasClickAction()).assertExists()
        compose.onNode(hasText("已登出所有裝置")).assertExists()
        assertEquals(1, cloud("ws_jia").logoutAllCalls)
    }

    @Test
    fun networkOr5xxFailureKeepsLoginOnSettingsAndAllowsRetry() {
        val app = launchUi()
        cloud("ws_jia").logoutAllFailure = ApiException("upstream_unavailable", 502, "上游失敗")
        openSettings()
        confirmLogoutAll()
        compose.waitUntilAtLeastOneExists(hasText("登出失敗，請檢查網路後再試一次。") and inSheet, 10_000)
        assertTrue("5xx 不清本機登入", app.auth.state.value.signedIn && session.saved != null)
        compose.onNode(hasText("帳號與裝置")).assertExists()

        offline = true
        compose.onNode(hasText("再試一次") and hasClickAction() and inSheet).performClick()
        awaitIdle {
            cloud("ws_jia").logoutAllCalls == 2 &&
                compose.onAllNodes(hasText("再試一次") and hasClickAction() and inSheet).fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue("斷網不清本機登入", app.auth.state.value.signedIn && session.saved != null)
        compose.onNode(hasText("登出失敗，請檢查網路後再試一次。") and inSheet).assertExists()

        offline = false
        cloud("ws_jia").logoutAllFailure = null
        compose.onNode(hasText("再試一次") and hasClickAction() and inSheet).performClick()
        awaitIdle { !app.auth.state.value.signedIn && session.saved == null }
        compose.waitUntilAtLeastOneExists(hasText("用 Google 登入") and hasClickAction(), 10_000)
        assertEquals(3, cloud("ws_jia").logoutAllCalls)
    }

    @Test
    fun rapidDoubleTapConfirmSendsOnlyOneLogoutAllRequest() {
        val app = launchUi()
        val gate = CompletableDeferred<Unit>()
        cloud("ws_jia").logoutAllGate = gate
        openSettings()
        compose.onNodeWithTag("settings-logout-all").performClick()
        compose.waitUntilAtLeastOneExists(hasText("登出所有裝置？") and inSheet, 10_000)
        compose.onNode(hasText("登出所有裝置") and hasClickAction() and inSheet).performTouchInput {
            click()
            click()
        }
        awaitIdle { cloud("ws_jia").logoutAllCalls >= 1 }
        gate.complete(Unit)
        awaitIdle { !app.auth.state.value.signedIn && session.saved == null }
        compose.waitUntilAtLeastOneExists(hasText("用 Google 登入") and hasClickAction(), 10_000)
        assertEquals("連點兩次只送一次", 1, cloud("ws_jia").logoutAllCalls)
    }

    @Test
    fun anotherDeviceRevocation401UsesExistingExpiredLoginFlow() {
        var seeded: Draft? = null
        val app = launchUi { seeded = seedServerDraft(this) }
        val draft = requireNotNull(seeded)
        val jia = app.currentAccount()
        val pendingId = draft.pendingList.first().pendingId
        val id = jia.draftEditor.startOnlinePendingAnswer(
            pendingId,
            PendingAnswerKind.PENDING_ANSWER_KIND_TEXT,
            "補一下",
            onlineNow = true,
        )!!
        cloud("ws_jia").revokeAllSessions()
        advanceWindow()
        assertTrue(runCatching { runBlocking { jia.flushEdits() } }.isFailure)
        compose.waitUntilAtLeastOneExists(hasText("登入過期了，重新登入就會接著送"), 10_000)
        compose.onNode(hasText("用 Google 登入") and hasClickAction()).assertExists()
        assertTrue(app.auth.state.value.expired && app.auth.state.value.signedIn)
        // 連網動作只在記憶體：過期不會在資料庫留下佇列列，本機草稿原封不動。
        assertTrue("過期沒有佇列列", jia.vault.legacyWrites().isEmpty())
        assertEquals(1, jia.heldForRetry(listOf(id)).size)
        assertEquals(draft.draftId, jia.vault.draftRow(draft.draftId)?.draft_id)
    }

    @Test
    fun reLoginAfterLogoutAllKeepsLocalData() {
        var draftId = ""
        val app = launchUi {
            draftId = seedServerDraft(this).draftId
            vault.setSetting("local_note", "keep me")
        }
        compose.waitUntilAtLeastOneExists(hasText("這一場只有一題待查"), 10_000)
        openSettings()
        confirmLogoutAll()
        awaitIdle { !app.auth.state.value.signedIn && session.saved == null }
        compose.waitUntilAtLeastOneExists(hasText("用 Google 登入") and hasClickAction(), 10_000)

        compose.onNode(hasText("用 Google 登入") and hasClickAction()).performClick()
        awaitIdle { app.auth.state.value.signedIn && app.account?.workspaceId == "ws_jia" }
        compose.waitUntilAtLeastOneExists(hasText("這一場只有一題待查"), 10_000)
        val vault = app.currentAccount().vault
        assertEquals(draftId, vault.draftRow(draftId)?.draft_id)
        assertEquals("這一場只有一題待查", vault.draft(draftId).summary.conclusion)
        assertEquals("keep me", vault.setting("local_note"))
    }

    @Test
    fun pendingLocalMutationSurvivesLogoutAndSyncsAfterReLogin() {
        var seeded: Draft? = null
        val app = launchUi { seeded = seedServerDraft(this) }
        val draft = requireNotNull(seeded)
        val jia = app.currentAccount()
        val pendingId = draft.pendingList.first().pendingId
        val id = jia.draftEditor.startOnlinePendingAnswer(
            pendingId,
            PendingAnswerKind.PENDING_ANSWER_KIND_TEXT,
            "之後補",
            onlineNow = true,
        )!!
        // 送過一次就斷線：停在等重試，雲端沒有套用。
        offline = true
        advanceWindow()
        runBlocking { jia.flushEdits() }
        offline = false
        assertEquals(1, jia.heldForRetry(listOf(id)).size)
        openSettings()
        confirmLogoutAll()
        awaitIdle { !app.auth.state.value.signedIn && session.saved == null }
        compose.waitUntilAtLeastOneExists(hasText("用 Google 登入") and hasClickAction(), 10_000)
        assertEquals("登出沒有刪掉等重試的修改", 1, jia.heldForRetry(listOf(id)).size)
        assertTrue(cloud("ws_jia").applied.isEmpty())
        assertTrue("連網動作不進資料庫", jia.vault.legacyWrites().isEmpty())

        compose.onNode(hasText("用 Google 登入") and hasClickAction()).performClick()
        awaitIdle { app.auth.state.value.signedIn && app.account?.workspaceId == "ws_jia" }
        val back = app.currentAccount()
        assertEquals(1, back.heldForRetry(listOf(id)).size)
        assertTrue("重新登入後按重試送出去", runBlocking { back.retryHeld(id) })
        assertEquals(listOf(id), cloud("ws_jia").applied)
        assertEquals("之後補", cloud("ws_jia").reference.facts[pendingId])
    }

    @Test
    fun killedWhileLoggingOutReopenedAppFirst401UsesExpiredFlow() {
        val app = launchApp()
        app.signIn("ws_jia")
        val draft = seedServerDraft(app.currentAccount())
        val jia = app.currentAccount()
        val pendingId = draft.pendingList.first().pendingId
        val id = jia.draftEditor.startOnlinePendingAnswer(
            pendingId,
            PendingAnswerKind.PENDING_ANSWER_KIND_TEXT,
            "還在本機",
            onlineNow = true,
        )!!
        advanceWindow()
        offline = true
        runCatching { runBlocking { jia.flushEdits() } }
        offline = false
        val gate = CompletableDeferred<Unit>()
        cloud("ws_jia").logoutAllGate = gate
        val inFlight = CoroutineScope(Dispatchers.Default).launch { runCatching { app.auth.logoutAll() } }
        awaitCondition { cloud("ws_jia").logoutAllCalls == 1 }
        // 雲端已撤銷，但回應還沒回到手機就被關掉：本機登入還在。
        cloud("ws_jia").revokeAllSessions()
        assertTrue(session.saved != null)
        inFlight.cancel()
        val reopened = launchApp()
        assertTrue(reopened.auth.state.value.signedIn)
        // 重開後不會自動重送（等使用者按重試）：下一個真的送出的動作才會撞到 401。
        val woke = reopened.currentAccount()
        requireNotNull(
            woke.draftEditor.startOnlineTodoAction(
                draft.todosList.first().todoId,
                com.toptomcruise.missy.v2.TodoActionKind.TODO_ACTION_KIND_SNOOZE,
                snoozeUntilMs = clock.nowMs() + 60_000,
                onlineNow = true,
            ),
        )
        advanceWindow()
        runCatching { runBlocking { woke.flushEdits() } }
        assertTrue("下一次請求 401 走既有過期流程", reopened.auth.state.value.expired)
        assertTrue(reopened.auth.state.value.signedIn)
        // 連網動作只在記憶體：重開後那一筆不會復活（使用者得重新打），但本機草稿與雲端都在，沒有佇列列。
        assertEquals(0, reopened.currentAccount().heldForRetry(listOf(id)).size)
        assertTrue(reopened.currentAccount().vault.legacyWrites().isEmpty())
        assertTrue(reopened.currentAccount().vault.draftRow(draft.draftId) != null)
    }

    @Test
    fun accountSwitchWhileLogoutAllInFlightAnd204ReturnsDoesNotKickNewAccountOffDraft() {
        switchToYiWhileLogoutAllInFlight()
        assertEquals("甲晚到的 204 不該把乙從草稿頁踢回首頁", T1Screen.Draft, presenter.ui.value.screen)
    }

    @Test
    fun accountSwitchWhileLogoutAllInFlightDoesNotPolluteNewAccountUi() {
        switchToYiWhileLogoutAllInFlight(ApiException("upstream_unavailable", 502, "上游失敗"))
        assertNull("甲的登出失敗不該污染乙的設定頁錯誤狀態", presenter.ui.value.settings.logoutAllError)
        assertEquals(T1Screen.Draft, presenter.ui.value.screen)
    }

    @Test
    fun logoutAllThenSignInAnotherAccountDoesNotSendFirstAccountPendingMutations() {
        var nextLoginWorkspace = "ws_jia"
        var draftA: Draft? = null
        val app = launchUi(googleAccount = { nextLoginWorkspace }) { draftA = seedServerDraft(this) }
        val jia = app.currentAccount()
        val draft = requireNotNull(draftA)
        val ids = editThreeThings(
            jia,
            draft.pendingList.first().pendingId,
            draft.todosList.first().todoId,
            draft.lettersList.first().letterId,
        )
        offline = true
        advanceWindow()
        runBlocking { jia.flushEdits() }
        offline = false
        assertEquals(3, jia.heldForRetry(ids).size)

        openSettings()
        confirmLogoutAll()
        awaitIdle { !app.auth.state.value.signedIn && session.saved == null }
        compose.waitUntilAtLeastOneExists(hasText("用 Google 登入") and hasClickAction(), 10_000)
        assertEquals(3, jia.heldForRetry(ids).size)
        assertTrue(cloud("ws_jia").received.isEmpty())

        nextLoginWorkspace = "ws_yi"
        compose.onNode(hasText("用 Google 登入") and hasClickAction()).performClick()
        awaitIdle { app.auth.state.value.signedIn && app.account?.workspaceId == "ws_yi" }
        val yi = app.currentAccount()
        assertEquals(0, runBlocking { yi.legacyDrain.drain() }.sent)
        assertEquals(0, yi.heldForRetry(ids).size)
        runCatching { runBlocking { jia.flushEdits() } }
        assertTrue("乙的雲端不能收到甲的修改", cloud("ws_yi").received.isEmpty())
        assertTrue("甲的雲端不能在乙登入時收到修改", cloud("ws_jia").received.isEmpty())
        assertNull("乙看不到甲的草稿", yi.vault.draftRow(draft.draftId))
        assertEquals(3, jia.heldForRetry(ids).size)

        openSettings()
        confirmLogoutAll()
        awaitIdle { !app.auth.state.value.signedIn && session.saved == null }
        compose.waitUntilAtLeastOneExists(hasText("用 Google 登入") and hasClickAction(), 10_000)
        val wakeBefore = wakeRequests.size
        nextLoginWorkspace = "ws_jia"
        compose.onNode(hasText("用 Google 登入") and hasClickAction()).performClick()
        awaitIdle { app.auth.state.value.signedIn && app.account?.workspaceId == "ws_jia" }
        awaitWake(wakeBefore)
        val back = app.currentAccount()
        assertEquals(3, back.heldForRetry(ids).size)
        ids.forEach { id ->
            assertTrue("重新登入甲後按重試送出去：$id", runBlocking { back.retryHeld(id) })
        }
        assertEquals(ids.toSet(), cloud("ws_jia").received.map { it.clientMutationId }.toSet())
        assertOnlyOwnIdentity(app.currentAccount())
        assertTrue("乙的雲端始終沒收到甲的修改", cloud("ws_yi").received.isEmpty())
    }

    private fun switchToYiWhileLogoutAllInFlight(failure: ApiException? = null) {
        val app = launchApp()
        app.signIn("ws_jia")
        val draftYi = seedServerDraft(app.also { it.signIn("ws_yi") }.currentAccount())
        app.signIn("ws_jia")
        val gate = CompletableDeferred<Unit>()
        cloud("ws_jia").logoutAllGate = gate
        cloud("ws_jia").logoutAllFailure = failure
        attachUi(app) { "ws_jia" }
        openSettings()
        confirmLogoutAll()
        awaitIdle { cloud("ws_jia").logoutAllCalls == 1 && presenter.ui.value.settings.loggingOutAll }

        app.signIn("ws_yi")
        awaitIdle { app.account?.workspaceId == "ws_yi" && presenter.boundWorkspace.value == "ws_yi" }
        presenter.openDraftById(draftYi.draftId)
        awaitIdle { presenter.ui.value.screen == T1Screen.Draft }

        gate.complete(Unit)
        Thread.sleep(200)
        compose.waitForIdle()
        assertTrue("乙的登入不能被甲清掉", app.auth.state.value.signedIn && app.account?.workspaceId == "ws_yi")
    }

    private fun awaitCondition(condition: () -> Boolean) {
        repeat(500) {
            if (condition()) return
            Thread.sleep(20)
        }
        error("雲端沒有收到請求")
    }

    private fun launchUi(
        workspace: String = "ws_jia",
        googleAccount: () -> String = { workspace },
        seed: AccountData.() -> Unit = {},
    ): AppContainer {
        val app = launchApp()
        app.signIn(workspace)
        app.currentAccount().seed()
        attachUi(app, googleAccount)
        return app
    }

    private fun attachUi(app: AppContainer, googleAccount: () -> String) {
        presenter = T1Presenter(app.account?.repository, app.auth, context, presenterScope)
        presenter.requestGoogleSignIn = {
            presenter.finishGoogleSignIn(runBlocking { app.auth.signInWithGoogle { "sign:${googleAccount()}" } })
        }
        compose.setContent { MissyTheme { T1AccountHost(app.accounts, presenter) } }
        compose.waitForIdle()
    }

    private fun openSettings() {
        compose.waitUntilAtLeastOneExists(hasContentDescription("設定") and hasClickAction(), 10_000)
        compose.onNode(hasContentDescription("設定") and hasClickAction()).performClick()
        compose.waitUntilAtLeastOneExists(hasText("帳號與裝置"), 10_000)
    }

    private val inSheet: SemanticsMatcher get() = hasAnyAncestor(isDialog())

    private fun confirmLogoutAll() {
        compose.onNodeWithTag("settings-logout-all").performClick()
        compose.waitUntilAtLeastOneExists(hasText("登出所有裝置？") and inSheet, 10_000)
        compose.onNode(hasText("登出所有裝置") and hasClickAction() and inSheet).performClick()
    }

    private fun awaitIdle(condition: () -> Boolean) {
        repeat(500) {
            compose.waitForIdle()
            if (condition()) return
            Thread.sleep(20)
        }
        error("條件沒有到")
    }

    /**
     * 等背景真的排了同步（不是剛好畫面先看到）：原本這裡看「有沒有叫一次 0 秒的送出」，#128 就是
     * 偶爾等到畫面換了、背景還沒排到；現在等到叫醒為止，並確認不是「啟動」那一種。
     */
    private fun awaitWake(since: Int) {
        repeat(500) {
            compose.waitForIdle()
            val woke = wakeRequests.drop(since)
            if (woke.isNotEmpty()) {
                assertTrue(
                    "重新登入甲應該重排同步（切回或換帳號）：$woke",
                    woke.first() == SyncWake.SwitchBack || woke.first() == SyncWake.AccountSwitched,
                )
                return
            }
            Thread.sleep(20)
        }
        error("重新登入甲後應排程自動同步（叫醒的原因 ${wakeRequests.drop(since)}）")
    }

    private fun hasText(text: String): SemanticsMatcher =
        SemanticsMatcher("文字包含 $text") { node ->
            val values = node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } +
                listOfNotNull(node.config.getOrNull(SemanticsProperties.EditableText)?.text)
            values.any { it.replace("\u2060", "").replace("\u00A0", " ").contains(text) }
        }
}
