package com.toptomcruise.missy.v2.ui

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.CallJudgementResponse
import com.toptomcruise.missy.v2.CallJudgementResult
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.DraftState
import com.toptomcruise.missy.v2.SegmentState
import com.toptomcruise.missy.v2.data.account.AccountSwitchTestBase
import com.toptomcruise.missy.v2.data.account.TestWorkApp
import com.toptomcruise.missy.v2.data.handoff.CallHandoffResult
import com.toptomcruise.missy.v2.data.handoff.HandoffFixtures
import com.toptomcruise.missy.v2.data.upload.processingWork
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import com.toptomcruise.missy.v2.recordingSegment
import com.toptomcruise.missy.v2.segmentUploadResponse
import com.toptomcruise.missy.v2.summary
import com.toptomcruise.missy.v2.transcriptSegment
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 票 #339 首頁與草稿頁的畫面旅程：真的收件與處理，只有雲端是假的。
 * 略過 → 清單 → 這是業務通話 → 草稿 → 標成私人＋以後都略過 → 復原 → 再標 → 下一通直接略過 → 取消略過。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = TestWorkApp::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class CallSkipEndToEndTest : AccountSwitchTestBase() {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val presenterScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    override val appClock: com.toptomcruise.missy.v2.data.time.Clock get() = clock

    @After
    fun tearDown() {
        presenterScope.cancel()
    }

    @Test
    fun `略過的通話看得到救得回來，以後都略過可以復原和取消`() {
        val app = launchApp()
        app.signIn(HandoffFixtures.WORKSPACE)
        val account = app.currentAccount()
        val cloud = cloud(HandoffFixtures.WORKSPACE)
        val fallback = cloud.reference.fallback
        fallback.judgementResponse = {
            CallJudgementResponse.newBuilder()
                .setResult(CallJudgementResult.CALL_JUDGEMENT_RESULT_PERSONAL)
                .build()
        }
        fallback.uploadResponse = { call ->
            segmentUploadResponse {
                segment = recordingSegment {
                    workspaceId = HandoffFixtures.WORKSPACE
                    recordingId = call.recordingId
                    index = call.index
                    startMs = call.startMs
                    endMs = call.endMs
                    localDigest = call.digest
                    state = SegmentState.SEGMENT_STATE_TRANSCRIBED
                }
                text = "我們先用POS。"
                segments.add(
                    transcriptSegment {
                        speakerLabel = "講者 1"
                        startMs = 0
                        endMs = 1_200
                        text = "我們先用POS。"
                    },
                )
            }
        }

        fun receive(handoffId: String): String {
            val stored = account.repository.acceptCallHandoff(
                handoff = HandoffFixtures.handoff(handoffId = handoffId, segments = 2),
                open = HandoffFixtures.open(HandoffFixtures.wavBytes(HandoffFixtures.LONG_CALL_BYTES)),
                verifiedCallerName = "陳怡君",
                verifiedPhoneNumber = "0912-345-678",
            ) as CallHandoffResult.Stored
            fallback.draft = Draft.newBuilder()
                .setWorkspaceId(HandoffFixtures.WORKSPACE)
                .setDraftId("draft_$handoffId")
                .setRecordingId(stored.recordingId)
                .setRevision(1)
                .setState(DraftState.DRAFT_STATE_READY)
                .setSummary(summary { conclusion = "想先試兩家門市。" })
                .build()
            process(app, stored.recordingId)
            return stored.recordingId
        }

        val first = receive("hnd_339_first")
        assertTrue("略過的通話一段都不上傳", cloud.uploads.isEmpty())

        val presenter = T1Presenter(app.account?.repository, app.auth, context, presenterScope)
        compose.setContent { MissyTheme { T1AccountHost(app.accounts, presenter) } }
        compose.waitUntilAtLeastOneExists(hasText("略過 1 通私人通話"), 10_000)

        click(hasTestTag("skipped-entry"), scroll = true)
        compose.waitUntilAtLeastOneExists(hasText("略過的私人通話"), 5_000)
        compose.waitUntilAtLeastOneExists(hasText("陳怡君"), 5_000)
        click(hasText("這是業務通話") and hasClickAction())
        awaitIdle { account.vault.callSkips.isRescuing(first) }
        process(app, first)
        awaitIdle { account.vault.draftRow("draft_hnd_339_first") != null }
        compose.waitUntilAtLeastOneExists(hasText("目前沒有略過的私人通話"), 5_000)
        assertEquals("同一通不再判斷", 1, cloud.judgements.size)

        // 草稿頁 → 這是私人通話 → 勾以後都略過 → 4 秒內復原：草稿回來、規則撤掉。
        fun markAlways() {
            presenter.openDraftById("draft_hnd_339_first", DraftTab.Summary)
            compose.waitUntilAtLeastOneExists(hasContentDescription("草稿更多動作"), 10_000)
            click(hasContentDescription("草稿更多動作") and hasClickAction())
            compose.waitUntilAtLeastOneExists(hasText("這是私人通話"), 5_000)
            click(hasText("這是私人通話") and hasClickAction())
            compose.waitUntilAtLeastOneExists(hasTestTag("always-skip"), 5_000)
            click(hasTestTag("always-skip"))
            click(hasText("標成私人") and hasClickAction())
            compose.waitUntilAtLeastOneExists(hasText("已標成私人，以後都略過陳怡君"), 5_000)
        }
        markAlways()
        click(hasText("復原") and hasClickAction())
        awaitIdle { account.vault.draftRow("draft_hnd_339_first") != null }
        assertTrue(account.vault.callSkips.rules().isEmpty())
        assertTrue(account.vault.callSkips.allSkipped().isEmpty())

        markAlways()
        awaitIdle { account.vault.draftRow("draft_hnd_339_first") == null }
        val uploaded = cloud.uploads.size
        val judged = cloud.judgements.size

        val second = receive("hnd_339_second")
        assertEquals(uploaded, cloud.uploads.size)
        assertEquals("以後都略過的直接略過，不問模型", judged, cloud.judgements.size)
        assertTrue(account.vault.callSkips.isHeld(second))

        compose.waitUntilAtLeastOneExists(hasText("略過 2 通私人通話"), 10_000)
        click(hasTestTag("skipped-entry"), scroll = true)
        compose.waitUntilAtLeastOneExists(hasText("取消略過"), 5_000)
        click(hasText("取消略過") and hasClickAction(), scroll = true)
        compose.waitUntilAtLeastOneExists(hasText("已取消以後略過 陳怡君"), 5_000)
        compose.waitUntilAtLeastOneExists(hasText("目前沒有以後都略過的人"), 5_000)
        assertTrue(account.vault.callSkips.rules().isEmpty())
    }

    @Test
    fun `剛收下還沒判斷的通話寫正在判斷，沒有可點進去的鈕`() {
        val app = launchApp()
        app.signIn(HandoffFixtures.WORKSPACE)
        val account = app.currentAccount()
        account.repository.acceptCallHandoff(
            handoff = HandoffFixtures.handoff(handoffId = "hnd_339_waiting", segments = 2),
            open = HandoffFixtures.open(HandoffFixtures.wavBytes(HandoffFixtures.LONG_CALL_BYTES)),
            verifiedCallerName = "陳怡君",
        )

        val presenter = T1Presenter(app.account?.repository, app.auth, context, presenterScope)
        compose.setContent { MissyTheme { T1AccountHost(app.accounts, presenter) } }

        compose.waitUntilAtLeastOneExists(hasText("正在判斷"), 10_000)
        compose.waitUntilAtLeastOneExists(hasText("第 1／2 段"), 5_000)
        compose.onAllNodes(hasText("查看") and hasClickAction()).assertCountEquals(0)
    }

    @Test
    fun `兩個沒名稱的號碼看得出是哪一個，取消只影響那一個`() {
        val unnamed = unnamedNumbers()
        unnamed.markAlwaysSkip("hnd_350_a", "0912-345-678")
        unnamed.markAlwaysSkip("hnd_350_b", "0987-654-321")

        val presenter = T1Presenter(unnamed.app.account?.repository, unnamed.app.auth, context, presenterScope)
        compose.setContent { MissyTheme { T1AccountHost(unnamed.app.accounts, presenter) } }
        compose.waitUntilAtLeastOneExists(hasTestTag("skipped-entry"), 10_000)
        click(hasTestTag("skipped-entry"), scroll = true)
        compose.waitUntilAtLeastOneExists(hasText("0912345678"), 5_000)
        compose.waitUntilAtLeastOneExists(hasText("0987654321"), 5_000)

        click(hasContentDescription("取消以後都略過 0912345678") and hasClickAction(), scroll = true)

        compose.waitUntilAtLeastOneExists(hasText("已取消以後略過 0912345678"), 5_000)
        compose.waitUntilDoesNotExist(hasContentDescription("取消以後都略過 0912345678"), 5_000)
        compose.onNode(hasContentDescription("取消以後都略過 0987654321")).assertExists()
        val cancelled = unnamed.receive("hnd_350_c", "0912-345-678")
        assertTrue("取消的那個照常整理", unnamed.account.vault.draftRow("draft_hnd_350_c") != null)
        assertFalse(unnamed.account.vault.callSkips.isHeld(cancelled))
        val kept = unnamed.receive("hnd_350_d", "0987-654-321")
        assertTrue("另一個照樣略過", unnamed.account.vault.callSkips.isHeld(kept))
    }

    @Test
    fun `沒有可救回的通話時，從設定的通話自動錄音頁仍能取消略過`() {
        val unnamed = unnamedNumbers()
        unnamed.markAlwaysSkip("hnd_350_e", "0912-345-678")
        clock.now += com.toptomcruise.missy.v2.data.domain.Retention.AUDIO_MS + 1

        val presenter = T1Presenter(unnamed.app.account?.repository, unnamed.app.auth, context, presenterScope)
        compose.setContent { MissyTheme { T1AccountHost(unnamed.app.accounts, presenter) } }
        compose.waitUntilAtLeastOneExists(hasContentDescription("設定"), 10_000)
        compose.onAllNodes(hasTestTag("skipped-entry")).assertCountEquals(0)
        click(hasContentDescription("設定") and hasClickAction())
        compose.waitUntilAtLeastOneExists(hasTestTag("settings-call-helper"), 5_000)
        click(hasTestTag("settings-call-helper"), scroll = true)
        compose.waitUntilAtLeastOneExists(hasText("以後都略過"), 5_000)

        click(hasContentDescription("取消以後都略過 0912345678") and hasClickAction(), scroll = true)

        compose.waitUntilAtLeastOneExists(hasText("已取消以後略過 0912345678"), 5_000)
        compose.waitUntilDoesNotExist(hasText("以後都略過"), 5_000)
        val next = unnamed.receive("hnd_350_f", "0912-345-678")
        assertTrue("取消之後來電照常整理", unnamed.account.vault.draftRow("draft_hnd_350_f") != null)
        assertFalse(unnamed.account.vault.callSkips.isHeld(next))
    }

    /** 對方只有號碼、沒有名稱的來電；雲端一律判成業務通話。 */
    private inner class UnnamedNumbers(
        val app: com.toptomcruise.missy.v2.data.AppContainer,
        val account: com.toptomcruise.missy.v2.data.account.AccountData,
        private val cloud: AccountSwitchTestBase.RecordingCloud,
    ) {
        fun receive(handoffId: String, phone: String): String {
            val stored = account.repository.acceptCallHandoff(
                handoff = HandoffFixtures.handoff(handoffId = handoffId, segments = 1)
                    .copy(occurredAtMs = clock.nowMs() - 60_000),
                open = HandoffFixtures.open(HandoffFixtures.wavBytes(HandoffFixtures.LONG_CALL_BYTES)),
                verifiedCallerName = null,
                verifiedPhoneNumber = phone,
            ) as CallHandoffResult.Stored
            cloud.reference.fallback.draft = Draft.newBuilder()
                .setWorkspaceId(HandoffFixtures.WORKSPACE)
                .setDraftId("draft_$handoffId")
                .setRecordingId(stored.recordingId)
                .setRevision(1)
                .setState(DraftState.DRAFT_STATE_READY)
                .setSummary(summary { conclusion = "想先試兩家門市。" })
                .build()
            process(app, stored.recordingId)
            return stored.recordingId
        }

        fun markAlwaysSkip(handoffId: String, phone: String) {
            receive(handoffId, phone)
            assertTrue(account.repository.markPrivateCall("draft_$handoffId", alwaysSkip = true) != null)
        }
    }

    private fun unnamedNumbers(): UnnamedNumbers {
        val app = launchApp()
        app.signIn(HandoffFixtures.WORKSPACE)
        val account = app.currentAccount()
        val cloud = cloud(HandoffFixtures.WORKSPACE)
        cloud.reference.fallback.judgementResponse = {
            CallJudgementResponse.newBuilder()
                .setResult(CallJudgementResult.CALL_JUDGEMENT_RESULT_BUSINESS)
                .build()
        }
        cloud.reference.fallback.uploadResponse = { call ->
            segmentUploadResponse {
                segment = recordingSegment {
                    workspaceId = HandoffFixtures.WORKSPACE
                    recordingId = call.recordingId
                    index = call.index
                    startMs = call.startMs
                    endMs = call.endMs
                    localDigest = call.digest
                    state = SegmentState.SEGMENT_STATE_TRANSCRIBED
                }
                text = "我們先用POS。"
                segments.add(
                    transcriptSegment {
                        speakerLabel = "講者 1"
                        startMs = 0
                        endMs = 1_200
                        text = "我們先用POS。"
                    },
                )
            }
        }
        return UnnamedNumbers(app, account, cloud)
    }

    private fun process(app: com.toptomcruise.missy.v2.data.AppContainer, recordingId: String) {
        runBlocking { processingWork(app.accounts, HandoffFixtures.WORKSPACE, recordingId) }
    }

    private fun click(matcher: SemanticsMatcher, scroll: Boolean = false) {
        compose.waitForIdle()
        val node = compose.onNode(matcher)
        if (scroll) node.performScrollTo()
        node.performClick()
        compose.waitForIdle()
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
