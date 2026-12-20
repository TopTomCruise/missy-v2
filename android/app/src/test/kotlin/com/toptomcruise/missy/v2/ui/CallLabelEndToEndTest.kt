package com.toptomcruise.missy.v2.ui

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.DraftState
import com.toptomcruise.missy.v2.data.account.AccountSwitchTestBase
import com.toptomcruise.missy.v2.data.account.TestWorkApp
import com.toptomcruise.missy.v2.data.handoff.HandoffFixtures.OTHER_WORKSPACE
import com.toptomcruise.missy.v2.data.handoff.HandoffFixtures.WORKSPACE
import com.toptomcruise.missy.v2.data.handoff.HandoffFixtures.handoff
import com.toptomcruise.missy.v2.data.handoff.HandoffFixtures.open
import com.toptomcruise.missy.v2.data.handoff.HandoffSource
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import com.toptomcruise.missy.v2.draft
import com.toptomcruise.missy.v2.summary
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 票 #182 真的路：本機交接 → Vault call_label → repository 投影 → T1Presenter → T1AccountHost 畫面；
 * 重開同一帳號標籤還在，換帳號看不到別人的標籤。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = TestWorkApp::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class CallLabelEndToEndTest : AccountSwitchTestBase() {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val presenterScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    @After
    fun `tearDown`() {
        presenterScope.cancel()
    }

    @Test
    fun `來電從本機交接一路顯示到處理中草稿與逐字稿，換帳號消失`() {
        val app = launchApp()
        app.signIn(WORKSPACE)
        val account = app.currentAccount()
        val stored = account.repository.acceptCallHandoff(handoff(source = HandoffSource.PHONE_INCOMING), open()) as com.toptomcruise.missy.v2.data.handoff.CallHandoffResult.Stored
        val presenter = T1Presenter(app.account?.repository, app.auth, context, presenterScope)
        compose.setContent { MissyTheme { T1AccountHost(app.accounts, presenter) } }

        compose.waitUntilAtLeastOneExists(hasText("這通通話"), 10_000)
        compose.waitUntilAtLeastOneExists(hasText("來電"), 10_000)
        compose.waitUntilAtLeastOneExists(hasText("正在轉逐字稿"), 10_000)
        awaitIdle { presenter.ui.value.home.processings.any { it.callLabel?.title == "這通通話" } }

        // 草稿同步落地後，首頁草稿卡顯示「通話草稿好了」、方向與「這通通話」。
        account.vault.saveDraft(draft {
            workspaceId = WORKSPACE
            draftId = "draft_call"
            recordingId = stored.recordingId
            revision = 1
            state = DraftState.DRAFT_STATE_READY
            summary = summary { conclusion = "想先試兩家門市。" }
        })
        compose.waitUntilAtLeastOneExists(hasText("通話草稿好了"), 10_000)
        assertEquals("這通通話", presenter.ui.value.home.drafts.single().callLabel?.title)
        assertEquals("來電", presenter.ui.value.home.drafts.single().callLabel?.directionLabel)

        // 草稿頁：頂欄「通話草稿」、頁首「這通通話」＋來電 chip，不再叫會議。
        presenter.openDraftById("draft_call", DraftTab.Summary)
        compose.waitUntilAtLeastOneExists(hasText("通話草稿"), 10_000)
        compose.waitUntilAtLeastOneExists(hasText("這通通話"), 10_000)
        compose.onAllNodes(hasText("會後草稿")).assertCountEquals(0)
        assertTrue(presenter.ui.value.draft?.remoteOnly == false)
        assertTrue(presenter.ui.value.draft?.callLabel != null)

        // 換帳號：乙看不到甲的標籤、場次、草稿與逐字稿。
        app.signIn(OTHER_WORKSPACE)
        awaitIdle {
            presenter.ui.value.home.loaded &&
                presenter.ui.value.home.drafts.isEmpty() &&
                presenter.ui.value.home.processings.isEmpty() &&
                presenter.ui.value.draft == null
        }
        compose.waitForIdle()
        compose.onAllNodes(hasText("這通通話")).assertCountEquals(0)
        compose.onAllNodes(hasText("通話草稿好了")).assertCountEquals(0)
        compose.onAllNodes(hasText("來電")).assertCountEquals(0)
        assertNull(presenter.ui.value.draft)
    }

    @Test
    fun `170 合成 payload 的已核實名字從收件一路顯示到草稿，撤權後補送不會改掉首次成功`() {
        val app = launchApp()
        app.signIn(WORKSPACE)
        val account = app.currentAccount()
        val payload = com.toptomcruise.missy.v2.data.handoff.VerifiedCallerNameTest.VERIFIED_PAYLOAD
        val step = com.toptomcruise.missy.v2.data.handoff.HandoffIntake.of(payload) as com.toptomcruise.missy.v2.data.handoff.HandoffIntake.Step.Accept
        val name = com.toptomcruise.missy.v2.data.handoff.VerifiedCallerName.read(payload, step.handoff)
        val stored = account.repository.acceptCallHandoff(
            step.handoff,
            com.toptomcruise.missy.v2.data.handoff.HandoffFixtures.open(),
            verifiedCallerName = name,
        ) as com.toptomcruise.missy.v2.data.handoff.CallHandoffResult.Stored
        account.vault.saveDraft(draft {
            workspaceId = WORKSPACE
            draftId = "draft_verified_e2e"
            recordingId = stored.recordingId
            revision = 1
            state = DraftState.DRAFT_STATE_READY
            summary = summary { conclusion = "想先試兩家門市。" }
        })
        val presenter = T1Presenter(app.account?.repository, app.auth, context, presenterScope)
        compose.setContent { MissyTheme { T1AccountHost(app.accounts, presenter) } }

        compose.waitUntilAtLeastOneExists(hasText("和林小雨的通話"), 10_000)
        compose.waitUntilAtLeastOneExists(hasText("來電"), 10_000)
        compose.waitUntilAtLeastOneExists(hasText("通話草稿好了"), 10_000)
        assertEquals("和林小雨的通話", presenter.ui.value.home.drafts.single().callLabel?.title)
        assertEquals("來電", presenter.ui.value.home.drafts.single().callLabel?.directionLabel)

        presenter.openDraftById("draft_verified_e2e", DraftTab.Summary)
        compose.waitUntilAtLeastOneExists(hasText("通話草稿"), 10_000)
        compose.waitUntilAtLeastOneExists(hasText("和林小雨的通話"), 10_000)
        compose.onAllNodes(hasText("這通通話")).assertCountEquals(0)
    }

    @Test
    fun `合成姓名夾完整電話從收件到 Vault Presenter Compose 都只顯示這通通話且補送不覆蓋`() {
        val app = launchApp()
        app.signIn(WORKSPACE)
        val account = app.currentAccount()
        val badName = "Office 02-2345-6789"
        val basePayload = com.toptomcruise.missy.v2.data.handoff.VerifiedCallerNameTest.VERIFIED_PAYLOAD
        val mixedPayload = basePayload
            .replace("\"林小雨\"", "\"$badName\"")
            .replace("\"callerName\":null", "\"callerName\":\"未核實鄰居\"")
            .replace("\"phoneNumber\":null", "\"phoneNumber\":\"+15550100000\"")
        val step = com.toptomcruise.missy.v2.data.handoff.HandoffIntake.of(mixedPayload) as com.toptomcruise.missy.v2.data.handoff.HandoffIntake.Step.Accept
        assertNull(
            "解析邊界就要拒用夾帶完整電話的 verifiedCallerName",
            com.toptomcruise.missy.v2.data.handoff.VerifiedCallerName.read(mixedPayload, step.handoff),
        )
        // 即使外部把 badName 當成 verifiedCallerName 直接傳進 repository，V2 也要獨立拒用且照收音檔。
        val stored = account.repository.acceptCallHandoff(
            step.handoff,
            com.toptomcruise.missy.v2.data.handoff.HandoffFixtures.open(),
            verifiedCallerName = badName,
        ) as com.toptomcruise.missy.v2.data.handoff.CallHandoffResult.Stored
        assertFalse(stored.duplicate)
        assertNull(account.vault.callLabel(stored.recordingId)?.counterpart_name)
        assertEquals("INCOMING", account.vault.callLabel(stored.recordingId)?.direction)
        assertTrue(account.vault.session(stored.recordingId) != null)

        // 同一份 handoff 補送帶合法名字：首次成功已收據，不能回填或覆蓋。
        val goodStep = com.toptomcruise.missy.v2.data.handoff.HandoffIntake.of(basePayload) as com.toptomcruise.missy.v2.data.handoff.HandoffIntake.Step.Accept
        val resend = account.repository.acceptCallHandoff(
            goodStep.handoff,
            com.toptomcruise.missy.v2.data.handoff.HandoffFixtures.open(),
            verifiedCallerName = com.toptomcruise.missy.v2.data.handoff.VerifiedCallerName.read(basePayload, goodStep.handoff),
        ) as com.toptomcruise.missy.v2.data.handoff.CallHandoffResult.Stored
        assertTrue(resend.duplicate)
        assertNull(account.vault.callLabel(stored.recordingId)?.counterpart_name)

        account.vault.saveDraft(draft {
            workspaceId = WORKSPACE
            draftId = "draft_mixed_e2e"
            recordingId = stored.recordingId
            revision = 1
            state = DraftState.DRAFT_STATE_READY
            summary = summary { conclusion = "想先試兩家門市。" }
        })
        val presenter = T1Presenter(app.account?.repository, app.auth, context, presenterScope)
        compose.setContent { MissyTheme { T1AccountHost(app.accounts, presenter) } }

        compose.waitUntilAtLeastOneExists(hasText("這通通話"), 10_000)
        compose.waitUntilAtLeastOneExists(hasText("來電"), 10_000)
        compose.waitUntilAtLeastOneExists(hasText("通話草稿好了"), 10_000)
        compose.onAllNodes(hasText(badName)).assertCountEquals(0)
        compose.onAllNodes(hasText("和${badName}的通話")).assertCountEquals(0)
        assertEquals("這通通話", presenter.ui.value.home.drafts.single().callLabel?.title)
        assertEquals("來電", presenter.ui.value.home.drafts.single().callLabel?.directionLabel)

        presenter.openDraftById("draft_mixed_e2e", DraftTab.Summary)
        compose.waitUntilAtLeastOneExists(hasText("通話草稿"), 10_000)
        compose.waitUntilAtLeastOneExists(hasText("這通通話"), 10_000)
        compose.onAllNodes(hasText(badName)).assertCountEquals(0)
        compose.onAllNodes(hasText("和${badName}的通話")).assertCountEquals(0)
        assertEquals("這通通話", presenter.ui.value.draft?.callLabel?.title)
        assertEquals("來電", presenter.ui.value.draft?.callLabel?.directionLabel)

        // 換帳號看不到甲的場次、草稿或壞姓名。
        app.signIn(OTHER_WORKSPACE)
        awaitIdle {
            presenter.ui.value.home.loaded &&
                presenter.ui.value.home.drafts.isEmpty() &&
                presenter.ui.value.home.processings.isEmpty() &&
                presenter.ui.value.draft == null
        }
        compose.waitForIdle()
        compose.onAllNodes(hasText("這通通話")).assertCountEquals(0)
        compose.onAllNodes(hasText(badName)).assertCountEquals(0)
        assertNull(app.currentAccount().vault.callLabel(stored.recordingId))
    }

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
