package com.toptomcruise.missy.v2.data.account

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
import com.toptomcruise.missy.v2.data.draft.MutationStatus
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import com.toptomcruise.missy.v2.ui.T1AccountHost
import com.toptomcruise.missy.v2.ui.T1Presenter
import com.toptomcruise.missy.v2.ui.T1TestHostActivity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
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
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val presenterScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    @After
    fun tearDown() {
        presenterScope.cancel()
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
        compose.waitUntilAtLeastOneExists(hasText("用 Google 登入") and hasClickAction(), 10_000)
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
        compose.waitUntilAtLeastOneExists(hasText("用 Google 登入") and hasClickAction(), 10_000)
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
        val id = jia.repository.answerPending(pendingId, PendingAnswerKind.PENDING_ANSWER_KIND_TEXT, "補一下")!!
        cloud("ws_jia").revokeAllSessions()
        assertTrue(runCatching { runBlocking { jia.mutationSender.flush() } }.isFailure)
        compose.waitUntilAtLeastOneExists(hasText("登入過期了，重新登入就會接著送"), 10_000)
        compose.onNode(hasText("用 Google 登入") and hasClickAction()).assertExists()
        assertTrue(app.auth.state.value.expired && app.auth.state.value.signedIn)
        assertEquals(MutationStatus.PENDING, jia.vault.mutation(id)?.status)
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
        val id = jia.repository.answerPending(pendingId, PendingAnswerKind.PENDING_ANSWER_KIND_TEXT, "之後補")!!
        assertEquals(MutationStatus.PENDING, jia.vault.mutation(id)?.status)
        openSettings()
        confirmLogoutAll()
        awaitIdle { !app.auth.state.value.signedIn && session.saved == null }
        compose.waitUntilAtLeastOneExists(hasText("用 Google 登入") and hasClickAction(), 10_000)
        assertEquals("登出沒有刪掉待同步修改", MutationStatus.PENDING, jia.vault.mutation(id)?.status)
        assertTrue(cloud("ws_jia").applied.isEmpty())

        compose.onNode(hasText("用 Google 登入") and hasClickAction()).performClick()
        awaitIdle { app.auth.state.value.signedIn && app.account?.workspaceId == "ws_jia" }
        assertEquals(MutationStatus.PENDING, app.currentAccount().vault.mutation(id)?.status)
        val flushed = runBlocking { app.currentAccount().mutationSender.flush() }
        assertEquals(1, flushed.sent)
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
        val id = jia.repository.answerPending(pendingId, PendingAnswerKind.PENDING_ANSWER_KIND_TEXT, "還在本機")!!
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
        runCatching { runBlocking { reopened.currentAccount().mutationSender.flush() } }
        assertTrue("下一次請求 401 走既有過期流程", reopened.auth.state.value.expired)
        assertTrue(reopened.auth.state.value.signedIn)
        assertEquals(MutationStatus.PENDING, reopened.currentAccount().vault.mutation(id)?.status)
        assertTrue(reopened.currentAccount().vault.draftRow(draft.draftId) != null)
    }

    private fun awaitCondition(condition: () -> Boolean) {
        repeat(500) {
            if (condition()) return
            Thread.sleep(20)
        }
        error("雲端沒有收到請求")
    }
    private fun launchUi(workspace: String = "ws_jia", seed: AccountData.() -> Unit = {}): AppContainer {
        val app = launchApp()
        app.signIn(workspace)
        app.currentAccount().seed()
        val presenter = T1Presenter(app.account?.repository, app.auth, context, presenterScope)
        presenter.requestGoogleSignIn = {
            presenter.finishGoogleSignIn(runBlocking { app.auth.signInWithGoogle { "sign:$workspace" } })
        }
        compose.setContent { MissyTheme { T1AccountHost(app.accounts, presenter) } }
        compose.waitForIdle()
        return app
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

    private fun hasText(text: String): SemanticsMatcher =
        SemanticsMatcher("文字包含 $text") { node ->
            val values = node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } +
                listOfNotNull(node.config.getOrNull(SemanticsProperties.EditableText)?.text)
            values.any { it.replace("\u2060", "").replace("\u00A0", " ").contains(text) }
        }
}
