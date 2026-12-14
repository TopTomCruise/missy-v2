package com.toptomcruise.missy.v2.data.account

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import com.toptomcruise.missy.v2.ui.DraftTab
import com.toptomcruise.missy.v2.ui.T1AccountHost
import com.toptomcruise.missy.v2.ui.T1Presenter
import com.toptomcruise.missy.v2.ui.T1Screen
import com.toptomcruise.missy.v2.ui.T1TestHostActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 情境表的畫面兩列＋登入那一步：真的 AppContainer、真的 T1AccountHost 與 presenter，
 * 只把 session、雲端與 SQLite 驅動換成測試替身。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class AccountComposeTest : AccountSwitchTestBase() {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val presenterScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    @After
    fun tearDown() {
        presenterScope.cancel()
    }

    /** 從登入畫面按下去，首頁就是甲的資料。 */
    @Test
    fun 從登入畫面登入後首頁是甲的資料() {
        val app = launchApp()
        app.signIn("ws_jia")
        val draft = cloud("ws_jia").reference.serverDraft()
        app.currentAccount().vault.saveDraft(draft)
        app.signedOut()

        val presenter = T1Presenter(app.account?.repository, app.auth, context, presenterScope)
        presenter.requestGoogleSignIn = {
            presenter.finishGoogleSignIn(runBlocking { app.auth.signInWithGoogle { "sign:ws_jia" } })
        }
        compose.setContent { MissyTheme { T1AccountHost(app.accounts, presenter) } }

        compose.waitUntilAtLeastOneExists(hasText("用 Google 登入"), 10_000)
        compose.onNode(hasText("用 Google 登入") and hasClickAction()).performClick()
        awaitIdle { presenter.ui.value.home.drafts.map { it.draftId } == listOf(draft.draftId) }
        compose.waitUntilAtLeastOneExists(hasText("這一場只有一題待查"), 10_000)
        assertEquals(listOf(draft.draftId), presenter.ui.value.home.drafts.map { it.draftId })
    }

    /** 2. 甲正開著草稿、打到一半，乙登入：畫面回首頁，打到一半的字不留。 */
    @Test
    fun 甲開著草稿打到一半乙登入後畫面回首頁且打的字不留() {
        val app = launchApp()
        app.signIn("ws_jia")
        val draft = cloud("ws_jia").reference.serverDraft()
        app.currentAccount().vault.saveDraft(draft)
        val presenter = T1Presenter(app.account?.repository, app.auth, context, presenterScope)
        compose.setContent { MissyTheme { T1AccountHost(app.accounts, presenter) } }

        compose.waitUntilAtLeastOneExists(hasText("這一場只有一題待查"), 10_000)
        presenter.openDraftById(draft.draftId, DraftTab.Mail)
        compose.waitUntilAtLeastOneExists(hasText("原本的主旨") and hasClickAction(), 10_000)
        compose.onNode(hasText("原本的主旨") and hasClickAction()).performClick()
        compose.waitUntilAtLeastOneExists(hasSetTextAction(), 10_000)
        compose.onNode(hasSetTextAction()).performTextReplacement("打到一半的主旨")
        // 打到一半：編輯框還開著（字在裡面），還沒按完成。
        compose.onAllNodes(hasSetTextAction()).assertCountEquals(1)

        // 乙登入：畫面回首頁，甲的畫面與打到一半的字都不留。
        app.signIn("ws_yi")
        awaitIdle {
            app.account?.workspaceId == "ws_yi" &&
                presenter.ui.value.screen == T1Screen.Home &&
                presenter.ui.value.home.loaded &&
                presenter.ui.value.home.drafts.isEmpty()
        }
        compose.onAllNodes(hasText("打到一半的主旨")).assertCountEquals(0)
        compose.onAllNodes(hasSetTextAction()).assertCountEquals(0)
        compose.onAllNodes(hasText("會後草稿")).assertCountEquals(0)
        assertEquals(null, presenter.ui.value.draft)
    }

    /** 6. 點了甲的舊通知，現在是乙：開首頁，不顯示甲的內容，不閃退。 */
    @Test
    fun 點到甲的舊通知時現在是乙只留在首頁() {
        val app = launchApp()
        app.signIn("ws_jia")
        val draft = cloud("ws_jia").reference.serverDraft()
        app.currentAccount().vault.saveDraft(draft)
        val presenter = T1Presenter(app.account?.repository, app.auth, context, presenterScope)
        compose.setContent { MissyTheme { T1AccountHost(app.accounts, presenter) } }
        compose.waitUntilAtLeastOneExists(hasText("這一場只有一題待查"), 10_000)

        app.signIn("ws_yi")
        awaitIdle { presenter.ui.value.home.loaded && presenter.ui.value.home.drafts.isEmpty() }

        // MainActivity 收到甲的舊通知時就是這一條路。
        presenter.openDraftById(draft.draftId, DraftTab.Summary)
        compose.waitForIdle()

        assertEquals(T1Screen.Home, presenter.ui.value.screen)
        assertEquals("這份草稿暫時打不開", presenter.ui.value.notice?.message)
        compose.onAllNodes(hasText("會後草稿")).assertCountEquals(0)
        assertTrue(presenter.ui.value.home.drafts.isEmpty())
    }

    /** 背景執行緒送來的畫面狀態：每次重畫一次主執行緒再檢查，不靠 waitUntil 的時鐘。 */
    private fun awaitIdle(condition: () -> Boolean) {
        repeat(500) {
            compose.waitForIdle()
            if (condition()) return
            Thread.sleep(20)
        }
        error("畫面狀態沒有到")
    }

    private fun hasText(text: String): SemanticsMatcher =
        SemanticsMatcher("文字包含 $text") { node ->
            val values = node.config.getOrNull(SemanticsProperties.Text)
                .orEmpty()
                .map { it.text } +
                listOfNotNull(node.config.getOrNull(SemanticsProperties.EditableText)?.text)
            values.any { it.replace("\u2060", "").replace("\u00A0", " ").contains(text) }
        }
}
