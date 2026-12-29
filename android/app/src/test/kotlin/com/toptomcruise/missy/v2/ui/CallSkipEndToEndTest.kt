package com.toptomcruise.missy.v2.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.CallJudgementResponse
import com.toptomcruise.missy.v2.CallJudgementResult
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.DraftState
import com.toptomcruise.missy.v2.SegmentState
import com.toptomcruise.missy.v2.data.account.AccountSwitchTestBase
import com.toptomcruise.missy.v2.data.account.AccountData
import com.toptomcruise.missy.v2.data.account.TestWorkApp
import com.toptomcruise.missy.v2.data.AppContainer
import com.toptomcruise.missy.v2.data.contact.ContactDraft
import com.toptomcruise.missy.v2.data.domain.Retention
import com.toptomcruise.missy.v2.data.handoff.CallHandoffResult
import com.toptomcruise.missy.v2.data.handoff.HandoffFixtures
import com.toptomcruise.missy.v2.data.handoff.HandoffSource
import com.toptomcruise.missy.v2.data.judgement.CallJudgementOutcome
import com.toptomcruise.missy.v2.data.state.SkipReason
import com.toptomcruise.missy.v2.data.state.SkipRuleAddOutcome
import com.toptomcruise.missy.v2.data.state.addSkipRuleFromSkippedCall
import com.toptomcruise.missy.v2.data.state.cancelSkipRule
import com.toptomcruise.missy.v2.data.state.undoSkipRule
import com.toptomcruise.missy.v2.data.state.skippedCalls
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.ZoneId

/**
 * 票 #339／#350／#385／#477：真的收件與處理，只有雲端是假的。
 * 略過卡 → 實際分秒與原因 → 直接以後都略過 → 復原／取消確認 → 首頁與設定隱私。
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

    private inner class Harness(
        val app: AppContainer,
        val account: AccountData,
        val cloud: AccountSwitchTestBase.RecordingCloud,
    ) {
        fun receive(
            handoffId: String,
            phone: String? = null,
            name: String? = null,
            source: HandoffSource = HandoffSource.PHONE_INCOMING,
            seconds: Int = 70,
            occurredAtMs: Long = clock.nowMs() - 60_000,
        ): String {
            val stored = account.repository.acceptCallHandoff(
                handoff = HandoffFixtures.handoff(
                    handoffId = handoffId,
                    source = source,
                    segments = 1,
                    segmentMs = seconds * 1_000L,
                ).copy(occurredAtMs = occurredAtMs, durationMs = seconds * 1_000L),
                open = HandoffFixtures.open(HandoffFixtures.wavBytes(seconds * 32_000)),
                verifiedCallerName = if (source == HandoffSource.PHONE_INCOMING || source == HandoffSource.PHONE_OUTGOING) name else null,
                verifiedPhoneNumber = if (source == HandoffSource.PHONE_INCOMING || source == HandoffSource.PHONE_OUTGOING) phone else null,
                verifiedLineName = if (source == HandoffSource.LINE_CALL) name else null,
            ) as CallHandoffResult.Stored
            cloud.reference.fallback.draft = Draft.newBuilder()
                .setWorkspaceId(HandoffFixtures.WORKSPACE)
                .setDraftId("draft_$handoffId")
                .setRecordingId(stored.recordingId)
                .setRevision(1)
                .setState(DraftState.DRAFT_STATE_READY)
                .setSummary(summary { conclusion = "想先試兩家門市。" })
                .build()
            runBlocking { processingWork(app.accounts, HandoffFixtures.WORKSPACE, stored.recordingId) }
            return stored.recordingId
        }
    }

    private fun harness(judgement: CallJudgementResult = CallJudgementResult.CALL_JUDGEMENT_RESULT_BUSINESS): Harness {
        val app = launchApp()
        app.signIn(HandoffFixtures.WORKSPACE)
        val account = app.currentAccount()
        val cloud = cloud(HandoffFixtures.WORKSPACE)
        cloud.reference.fallback.judgementResponse = {
            CallJudgementResponse.newBuilder().setResult(judgement).build()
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
        return Harness(app, account, cloud)
    }

    @Test
    fun `一般略過卡顯示實際分秒與原因，救回後可再標私人與以後都略過，復原和取消都生效`() {
        val h = harness(CallJudgementResult.CALL_JUDGEMENT_RESULT_PERSONAL)
        val first = h.receive("hnd_477_first", phone = "0912-345-678", name = "陳怡君")
        assertTrue("略過的通話一段都不上傳", h.cloud.uploads.isEmpty())
        assertEquals(1, h.cloud.judgements.size)

        val presenter = T1Presenter(h.app.account?.repository, h.app.auth, context, presenterScope)
        compose.setContent { MissyTheme { T1AccountHost(h.app.accounts, presenter) } }
        compose.waitUntilAtLeastOneExists(hasText("略過 1 通未整理的通話"), 10_000)

        click(hasTestTag("skipped-entry"), scroll = true)
        compose.waitUntilAtLeastOneExists(hasText("陳怡君"), 5_000)
        compose.waitUntilAtLeastOneExists(hasText("1 分 10 秒"), 5_000)
        compose.waitUntilAtLeastOneExists(hasText("超過 65 秒，開頭 3 分鐘由模型判斷是私人通話"), 5_000)
        click(hasText("這是業務通話") and hasClickAction())
        awaitIdle { h.account.vault.callSkips.isRescuing(first) }
        runBlocking { processingWork(h.app.accounts, HandoffFixtures.WORKSPACE, first) }
        awaitIdle { h.account.vault.draftRow("draft_hnd_477_first") != null }
        compose.waitUntilAtLeastOneExists(hasText("目前沒有略過的通話"), 5_000)
        assertEquals("同一通不再判斷", 1, h.cloud.judgements.size)

        fun markAlways() {
            presenter.openDraftById("draft_hnd_477_first", DraftTab.Summary)
            compose.waitUntilAtLeastOneExists(hasTestTag("topbar-more"), 10_000)
            compose.openTopBarMenu()
            compose.clickCardMenuItem("刪除")
            compose.waitUntilAtLeastOneExists(hasTestTag("always-skip"), 5_000)
            click(hasTestTag("always-skip"))
            click(hasTestTag("draft-delete-confirm"))
            compose.waitUntilAtLeastOneExists(hasText("已刪除草稿，以後都略過陳怡君"), 5_000)
        }
        markAlways()
        click(hasText("復原") and hasClickAction())
        awaitIdle { h.account.vault.draftRow("draft_hnd_477_first") != null }
        assertTrue(h.account.vault.callSkips.rules().isEmpty())
        assertTrue(h.account.vault.callSkips.allSkipped().isEmpty())

        markAlways()
        awaitIdle { h.account.vault.draftRow("draft_hnd_477_first") == null }
        val uploaded = h.cloud.uploads.size
        val judged = h.cloud.judgements.size

        val second = h.receive("hnd_477_second", phone = "0912-345-678", name = "不同名字")
        assertEquals(uploaded, h.cloud.uploads.size)
        assertEquals("以後都略過的直接略過，不問模型", judged, h.cloud.judgements.size)
        assertTrue(h.account.vault.callSkips.isHeld(second))

        // 固定略過不進首頁計數，只有固定略過時首頁沒有那條入口。
        compose.waitUntilAtLeastOneExists(hasContentDescription("設定"), 5_000)
        compose.onAllNodes(hasTestTag("skipped-entry")).assertCountEquals(0)
        click(hasContentDescription("設定") and hasClickAction())
        compose.waitUntilAtLeastOneExists(hasTestTag("settings-call-helper"), 5_000)
        click(hasTestTag("settings-call-helper"), scroll = true)
        compose.waitUntilAtLeastOneExists(hasText("以後都略過"), 5_000)
        compose.waitUntilAtLeastOneExists(hasContentDescription("取消以後都略過 陳怡君"), 5_000)
        click(hasContentDescription("取消以後都略過 陳怡君") and hasClickAction(), scroll = true)
        compose.waitUntilAtLeastOneExists(hasText("取消以後都略過？"), 5_000)
        click(hasText("先不要") and hasClickAction())
        assertEquals(1, h.account.vault.callSkips.rules().size)
        click(hasContentDescription("取消以後都略過 陳怡君") and hasClickAction(), scroll = true)
        compose.waitUntilAtLeastOneExists(hasText("取消以後都略過？"), 5_000)
        click(hasTestTag("skip-cancel-confirm"))
        compose.waitUntilAtLeastOneExists(hasText("已取消以後都略過 陳怡君"), 5_000)
        awaitIdle { h.account.vault.callSkips.rules().isEmpty() }
        compose.waitUntilDoesNotExist(hasContentDescription("取消以後都略過 陳怡君"), 5_000)
        // 取消後舊卡回來，可再從清單設定；也可 4 秒內復原取消。
        click(hasText("復原") and hasClickAction())
        awaitIdle { h.account.vault.callSkips.rules().size == 1 }
        assertEquals("陳怡君", h.account.vault.callSkips.rules().single().displayLabel)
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
    fun `兩個未命名號碼從設定前就分得出，直接設定可復原，取消只影響選中的並可復原`() {
        val h = harness()
        val first = h.receive("hnd_unnamed_a", phone = "0912-000-101", seconds = 65)
        val second = h.receive("hnd_unnamed_b", phone = "0912-000-102", seconds = 41)
        assertEquals(CallJudgementOutcome.TOO_SHORT, h.account.vault.callJudgement(first)?.result)
        assertEquals(SkipReason.SHORT, skippedCalls(h.account.vault, clock.nowMs(), ZoneId.systemDefault(), true).calls.single { it.recordingId == first }.reason)

        val presenter = T1Presenter(h.app.account?.repository, h.app.auth, context, presenterScope)
        compose.setContent { MissyTheme { T1AccountHost(h.app.accounts, presenter) } }
        compose.waitUntilAtLeastOneExists(hasContentDescription("設定"), 10_000)
        compose.onAllNodes(hasTestTag("skipped-entry")).assertCountEquals(0)
        click(hasContentDescription("設定") and hasClickAction())
        compose.waitUntilAtLeastOneExists(hasTestTag("settings-call-helper"), 5_000)
        click(hasTestTag("settings-call-helper"), scroll = true)
        compose.waitUntilAtLeastOneExists(hasTestTag("call-helper-skipped"), 5_000)
        click(hasTestTag("call-helper-skipped"), scroll = true)

        // 設定前：兩個未命名號碼用本機電話號碼分得出，65 秒整是短通話且顯示 1 分 05 秒。
        compose.waitUntilAtLeastOneExists(hasText("0912000101"), 5_000)
        compose.waitUntilAtLeastOneExists(hasText("0912000102"), 5_000)
        compose.waitUntilAtLeastOneExists(hasText("1 分 05 秒"), 5_000)
        compose.waitUntilAtLeastOneExists(hasText("41 秒"), 5_000)
        compose.waitUntilAtLeastOneExists(hasText("因短通話略過（65 秒以內）"), 5_000)
        assertTrue("短通話沒有送模型", h.cloud.judgements.isEmpty())
        assertTrue("短通話沒有上傳", h.cloud.uploads.isEmpty())

        val uploadsBefore = h.cloud.uploads.size
        val judgementsBefore = h.cloud.judgements.size
        // 離線也能直接在本機設定，不救回、不上傳、不等雲端。
        offline = true
        click(hasTestTag("skip-always:$first"), scroll = true)
        compose.waitUntilAtLeastOneExists(hasText("已設定以後都略過 0912000101"), 5_000)
        awaitIdle { h.account.vault.callSkips.rules().size == 1 }
        offline = false
        assertEquals(uploadsBefore, h.cloud.uploads.size)
        assertEquals(judgementsBefore, h.cloud.judgements.size)
        assertTrue("沒有救回", h.account.vault.callSkips.skipped(first)?.rescueRequestedAtMs == null)
        assertNotNull("隱藏不刪略過紀錄", h.account.vault.callSkips.skipped(first))
        assertNotNull("隱藏不刪場次", h.account.vault.session(first))
        assertTrue("隱藏不刪錄音", File(h.account.vault.segments(first).single().file_path).isFile)
        awaitIdle { presenter.ui.value.skipped.calls.map { it.recordingId } == listOf(second) }
        compose.onNode(hasTestTag("skip-rule:${h.account.vault.callSkips.rules().single().ruleId}")).assertExists()

        // 重複設定不新增重複規則。
        presenter.addSkipRuleFromSkippedCall(first)
        assertEquals(1, h.account.vault.callSkips.rules().size)

        // 4 秒內復原：規則移除、原卡回來。再次設定後把第二個號碼也設定固定略過。
        click(hasText("復原") and hasClickAction())
        awaitIdle { h.account.vault.callSkips.rules().isEmpty() }
        compose.waitUntilAtLeastOneExists(hasTestTag("skip-always:$first"), 5_000)
        click(hasTestTag("skip-always:$first"), scroll = true)
        awaitIdle { h.account.vault.callSkips.rules().size == 1 }
        click(hasTestTag("skip-always:$second"), scroll = true)
        awaitIdle { h.account.vault.callSkips.rules().size == 2 }
        compose.waitUntilAtLeastOneExists(hasText("目前沒有略過的通話"), 5_000)

        // 取消第一個：確認面板只提選中的號碼，另一個號碼不受影響。
        val firstRule = h.account.vault.callSkips.rules().single { it.phoneNorm == "0912000101" }
        click(hasContentDescription("取消以後都略過 0912000101") and hasClickAction(), scroll = true)
        compose.waitUntilAtLeastOneExists(hasText("取消以後都略過？"), 5_000)
        compose.waitUntilAtLeastOneExists(hasText("0912000102 不受影響。"), 5_000)
        click(hasText("先不要") and hasClickAction())
        awaitIdle { h.account.vault.callSkips.rules().size == 2 }
        click(hasContentDescription("取消以後都略過 0912000101") and hasClickAction(), scroll = true)
        compose.waitUntilAtLeastOneExists(hasText("取消以後都略過？"), 5_000)
        click(hasTestTag("skip-cancel-confirm"))
        compose.waitUntilAtLeastOneExists(hasText("已取消以後都略過 0912000101"), 5_000)
        awaitIdle { h.account.vault.callSkips.rules().size == 1 }
        assertFalse(h.account.vault.callSkips.rules().any { it.ruleId == firstRule.ruleId })
        assertTrue(h.account.vault.callSkips.rules().single().phoneNorm == "0912000102")
        compose.waitUntilAtLeastOneExists(hasTestTag("skipped-card:$first"), 5_000)
        compose.waitUntilAtLeastOneExists(hasText("0912000101"), 5_000)
        compose.onNode(hasContentDescription("取消以後都略過 0912000102")).assertExists()
        compose.onNode(hasContentDescription("取消以後都略過 0912000101")).assertDoesNotExist()

        // 取消生效時：第一個號碼的新通話照常整理，另一個仍被固定略過。
        h.cloud.reference.fallback.judgementResponse = {
            CallJudgementResponse.newBuilder().setResult(CallJudgementResult.CALL_JUDGEMENT_RESULT_BUSINESS).build()
        }
        val back = h.receive("hnd_unnamed_back", phone = "0912-000-101")
        assertFalse(h.account.vault.callSkips.isHeld(back))
        assertNotNull(h.account.vault.draftRow("draft_hnd_unnamed_back"))
        val still = h.receive("hnd_unnamed_still", phone = "0912-000-102")
        assertTrue(h.account.vault.callSkips.isHeld(still))

        // 復原取消：只還原第一條，第二條仍隱藏。
        click(hasText("復原") and hasClickAction())
        awaitIdle { h.account.vault.callSkips.rules().size == 2 }
        awaitIdle { presenter.ui.value.skipped.calls.isEmpty() }
    }

    @Test
    fun `同名對象先留本機稱呼才設定，取消只取消選中的那一條`() {
        val h = harness(CallJudgementResult.CALL_JUDGEMENT_RESULT_PERSONAL)
        val phoneCall = h.receive("hnd_chen_phone", phone = "0912-345-678", name = "陳怡君")
        val lineCall = h.receive("hnd_chen_line", name = "陳怡君", source = HandoffSource.LINE_CALL)
        val presenter = T1Presenter(h.app.account?.repository, h.app.auth, context, presenterScope)
        compose.setContent { MissyTheme { T1AccountHost(h.app.accounts, presenter) } }
        compose.waitUntilAtLeastOneExists(hasText("略過 2 通未整理的通話"), 10_000)
        click(hasTestTag("skipped-entry"), scroll = true)

        // 第一次直接設定電話的陳怡君。
        click(hasTestTag("skip-always:$phoneCall"), scroll = true)
        awaitIdle { h.account.vault.callSkips.rules().size == 1 }
        awaitIdle { presenter.ui.value.skipped.rules.size == 1 }
        assertEquals("陳怡君", h.account.vault.callSkips.rules().single().displayLabel)

        // 第二個同名（LINE）要先留只有本機看得到的稱呼；未輸入前主鈕停用。
        compose.waitUntilAtLeastOneExists(hasTestTag("skip-always:$lineCall"), 5_000)
        click(hasTestTag("skip-always:$lineCall"), scroll = true)
        compose.waitUntilAtLeastOneExists(hasText("已經有一個「陳怡君」"), 5_000)
        compose.onNode(hasTestTag("skip-label-confirm")).assertIsNotEnabled()
        click(hasTestTag("skip-label-suggest:工作"))
        compose.waitUntilAtLeastOneExists(hasText("只有你看得到的稱呼"), 5_000)
        click(hasTestTag("skip-label-confirm"))
        compose.waitUntilAtLeastOneExists(hasText("已設定以後都略過 陳怡君（工作）"), 5_000)
        awaitIdle { h.account.vault.callSkips.rules().size == 2 }
        val stored = h.account.vault.callSkips.rules().single { it.name == "陳怡君" && it.source.name == "LINE" }
        assertEquals("工作", stored.localAlias)
        awaitIdle { presenter.ui.value.skipped.calls.isEmpty() }
        compose.waitUntilAtLeastOneExists(hasContentDescription("取消以後都略過 陳怡君（工作）"), 5_000)

        // 同名規則在清單只顯示稱呼與取消鍵，取消面板明說另一個同名對象不受影響。
        click(hasContentDescription("取消以後都略過 陳怡君（工作）") and hasClickAction(), scroll = true)
        compose.waitUntilAtLeastOneExists(hasText("取消以後都略過？"), 5_000)
        compose.waitUntilAtLeastOneExists(hasText("同名對象「陳怡君」不受影響。"), 5_000)
        click(hasTestTag("skip-cancel-confirm"))
        compose.waitUntilAtLeastOneExists(hasText("已取消以後都略過 陳怡君（工作）"), 5_000)
        awaitIdle { h.account.vault.callSkips.rules().size == 1 }
        awaitIdle { presenter.ui.value.skipped.calls.map { it.recordingId } == listOf(lineCall) }
        assertNotNull(h.account.vault.callSkips.skipped(phoneCall))

        // 復原取消：工作這條與隱藏狀態回來，廠商電話那條全程不變。
        click(hasText("復原") and hasClickAction())
        awaitIdle { h.account.vault.callSkips.rules().size == 2 }
        awaitIdle { presenter.ui.value.skipped.calls.isEmpty() }
        assertTrue(h.account.vault.callSkips.rules().any { it.localAlias == "工作" })
    }

    @Test
    fun `固定略過後首頁清單設定與無障礙不洩漏細節，重開仍在且原音資料保留`() {
        val h = harness(CallJudgementResult.CALL_JUDGEMENT_RESULT_PERSONAL)
        val hiddenCall = h.receive(
            "hnd_hidden_477",
            phone = "0900-111-222",
            name = "許雅婷",
            seconds = 70,
            occurredAtMs = clock.nowMs() - 2 * 86_400_000L,
        )
        val visibleCall = h.receive("hnd_visible_477", phone = "0900-333-444", name = "王淑芬", seconds = 41)
        val before = skippedCalls(h.account.vault, clock.nowMs(), ZoneId.systemDefault(), online = true)
        val hiddenView = before.toView().calls.single { it.recordingId == hiddenCall }
        assertTrue(hiddenView.timeLabel, plain(hiddenView.timeLabel).contains("1 分 10 秒"))
        assertEquals("超過 65 秒，開頭 3 分鐘由模型判斷是私人通話", plain(hiddenView.reasonLabel))
        val leakTokens = listOf(
            hiddenView.timeLabel,
            hiddenView.retentionLabel,
            hiddenView.reasonLabel,
            "1 分 10 秒",
            "0900111222",
            "0900-111-222",
        ).map(::plain)

        var hostApp by mutableStateOf(h.app)
        var hostPresenter by mutableStateOf(T1Presenter(h.app.account?.repository, h.app.auth, context, presenterScope))
        var hosting by mutableStateOf(true)
        compose.setContent {
            val app = hostApp
            val presenter = hostPresenter
            if (hosting) MissyTheme { T1AccountHost(app.accounts, presenter) }
        }
        compose.waitUntilAtLeastOneExists(hasText("略過 1 通未整理的通話"), 10_000)
        click(hasTestTag("skipped-entry"), scroll = true)
        click(hasTestTag("skip-always:$hiddenCall"), scroll = true)
        compose.waitUntilAtLeastOneExists(hasText("已設定以後都略過 許雅婷"), 5_000)
        awaitIdle { h.account.vault.callSkips.rules().size == 1 }
        // 設定後新來的短通話也由同一條規則隱藏，不新增規則、不進首頁計數。
        val newShort = h.receive("hnd_hidden_new_short", phone = "0900-111-222", name = "許雅婷", seconds = 30)
        assertTrue(h.account.vault.callSkips.isHeld(newShort))
        assertEquals(1, h.account.vault.callSkips.rules().size)
        assertEquals(0, h.cloud.judgements.count { it.recordingId == newShort })
        assertEquals(
            listOf(visibleCall),
            skippedCalls(h.account.vault, clock.nowMs(), ZoneId.systemDefault(), true).calls.map { it.recordingId },
        )

        // 清單：裡頭只剩可見一般卡，固定略過列只顯示名稱與取消鍵，不能展開。
        awaitIdle { hostPresenter.ui.value.skipped.calls.map { it.recordingId } == listOf(visibleCall) }
        val rule = h.account.vault.callSkips.rules().single()
        compose.waitUntilAtLeastOneExists(hasTestTag("skip-rule:${rule.ruleId}"), 5_000)
        assertTrue(allUiText().none { text -> leakTokens.any { token -> token.isNotEmpty() && text.contains(token) } })
        assertEquals(1, clickableWithinTag("skip-rule:${rule.ruleId}"))
        compose.onNode(hasText("許雅婷") and hasAnyAncestor(hasTestTag("skip-rule:${rule.ruleId}"))).assertExists()
        compose.onNode(hasContentDescription("取消以後都略過 許雅婷")).assertExists()
        // 標題與按鈕以外沒有任何規則列的來源／時間／原因文字。
        assertFalse(allUiText().any { it.contains("LINE 通話") })

        // 回首頁：只剩短通話，不進首頁計數，整列不出現。
        click(hasContentDescription("返回") and hasClickAction())
        compose.waitUntilAtLeastOneExists(hasContentDescription("設定"), 5_000)
        compose.onAllNodes(hasTestTag("skipped-entry")).assertCountEquals(0)
        assertTrue(allUiText().none { text -> leakTokens.any { token -> token.isNotEmpty() && text.contains(token) } })

        // 設定 › 通話自動錄音：同一份規則列，只留身分，無個別明細。
        click(hasContentDescription("設定") and hasClickAction())
        compose.waitUntilAtLeastOneExists(hasTestTag("settings-call-helper"), 5_000)
        click(hasTestTag("settings-call-helper"), scroll = true)
        compose.waitUntilAtLeastOneExists(hasContentDescription("取消以後都略過 許雅婷"), 5_000)
        assertTrue(allUiText().none { text -> leakTokens.any { token -> token.isNotEmpty() && text.contains(token) } })

        // 重開 App：規則與隱藏狀態都在，原略過紀錄、場次與錄音仍保留在手機。
        // 重開 App＝舊畫面與舊 presenter 已經結束；先卸載並解綁，避免 launchApp() 關掉舊連線後仍讀到舊 Vault。
        compose.runOnUiThread {
            hosting = false
            hostPresenter.bind(null)
        }
        compose.waitForIdle()
        val restarted = launchApp()
        restarted.awaitAccount(HandoffFixtures.WORKSPACE)
        assertTrue(restarted.account!!.vault.callSkips.rules().any { it.displayLabel == "許雅婷" })
        val restartedProjection = skippedCalls(
            restarted.account!!.vault,
            clock.nowMs(),
            ZoneId.systemDefault(),
            online = true,
        )
        assertEquals(listOf(visibleCall), restartedProjection.calls.map { it.recordingId })
        assertEquals(1, restartedProjection.rules.size)
        assertNotNull(restarted.account!!.vault.callSkips.skipped(hiddenCall))
        assertNotNull(restarted.account!!.vault.session(hiddenCall))
        assertTrue(File(restarted.account!!.vault.segments(hiddenCall).single().file_path).isFile)

        val newPresenter = T1Presenter(restarted.account?.repository, restarted.auth, context, presenterScope)
        compose.runOnUiThread {
            hostApp = restarted
            hostPresenter = newPresenter
            hosting = true
        }
        compose.waitUntilAtLeastOneExists(hasContentDescription("設定"), 10_000)
        compose.onAllNodes(hasTestTag("skipped-entry")).assertCountEquals(0)
        assertTrue(allUiText().none { text -> leakTokens.any { token -> token.isNotEmpty() && text.contains(token) } })
        click(hasContentDescription("設定") and hasClickAction())
        compose.waitUntilAtLeastOneExists(hasTestTag("settings-call-helper"), 5_000)
        click(hasTestTag("settings-call-helper"), scroll = true)
        compose.waitUntilAtLeastOneExists(hasContentDescription("取消以後都略過 許雅婷"), 5_000)
    }

    @Test
    fun `沒有可救回的通話時，從設定的通話自動錄音頁仍能取消略過`() {
        val h = harness()
        val call = h.receive("hnd_350_e", phone = "0912-345-678", seconds = 41)
        assertTrue(h.account.repository.addSkipRuleFromSkippedCall(call) is SkipRuleAddOutcome.Added)
        clock.now += Retention.AUDIO_MS + 1

        val presenter = T1Presenter(h.app.account?.repository, h.app.auth, context, presenterScope)
        compose.setContent { MissyTheme { T1AccountHost(h.app.accounts, presenter) } }
        compose.waitUntilAtLeastOneExists(hasContentDescription("設定"), 10_000)
        compose.onAllNodes(hasTestTag("skipped-entry")).assertCountEquals(0)
        click(hasContentDescription("設定") and hasClickAction())
        compose.waitUntilAtLeastOneExists(hasTestTag("settings-call-helper"), 5_000)
        click(hasTestTag("settings-call-helper"), scroll = true)
        compose.waitUntilAtLeastOneExists(hasText("以後都略過"), 5_000)

        click(hasContentDescription("取消以後都略過 0912345678") and hasClickAction(), scroll = true)
        compose.waitUntilAtLeastOneExists(hasText("取消以後都略過？"), 5_000)
        click(hasTestTag("skip-cancel-confirm"))
        compose.waitUntilAtLeastOneExists(hasText("已取消以後都略過 0912345678"), 5_000)
        awaitIdle { h.account.vault.callSkips.rules().isEmpty() }
        compose.waitUntilDoesNotExist(hasContentDescription("取消以後都略過 0912345678"), 5_000)
        h.cloud.reference.fallback.judgementResponse = {
            CallJudgementResponse.newBuilder().setResult(CallJudgementResult.CALL_JUDGEMENT_RESULT_BUSINESS).build()
        }
        val next = h.receive("hnd_350_f", phone = "0912-345-678")
        assertTrue("取消之後來電照常整理", h.account.vault.draftRow("draft_hnd_350_f") != null)
        assertFalse(h.account.vault.callSkips.isHeld(next))
    }

    @Test
    fun `已存聯絡人與不能核實身分的來源不能設定固定略過，直接呼叫也不收`() {
        val h = harness(CallJudgementResult.CALL_JUDGEMENT_RESULT_PERSONAL)
        h.account.vault.createContact(ContactDraft(name = "林玉芬", brandIds = listOf("brand_a"), phone = "0912-345-678"))
        val saved = h.receive("hnd_saved_contact", phone = "0912-345-678", name = "林玉芬", seconds = 52)
        val meet = h.receive("hnd_meet_unknown", source = HandoffSource.GOOGLE_MEET, seconds = 70)
        val projection = skippedCalls(h.account.vault, clock.nowMs(), ZoneId.systemDefault(), true)
        val byId = projection.calls.associateBy { it.recordingId }
        assertTrue(byId.getValue(saved).savedContact)
        assertTrue(byId.getValue(saved).canBeRule)
        assertFalse(byId.getValue(meet).savedContact)
        assertFalse(byId.getValue(meet).canBeRule)
        assertTrue(h.account.repository.addSkipRuleFromSkippedCall(saved) is SkipRuleAddOutcome.Ineligible)
        assertTrue(h.account.repository.addSkipRuleFromSkippedCall(meet) is SkipRuleAddOutcome.Ineligible)
        assertTrue(h.account.vault.callSkips.rules().isEmpty())

        val presenter = T1Presenter(h.app.account?.repository, h.app.auth, context, presenterScope)
        compose.setContent { MissyTheme { T1AccountHost(h.app.accounts, presenter) } }
        compose.waitUntilAtLeastOneExists(hasText("略過 1 通未整理的通話"), 10_000)
        click(hasTestTag("skipped-entry"), scroll = true)
        compose.waitUntilAtLeastOneExists(hasText("已存成聯絡人，不會略過"), 5_000)
        compose.waitUntilAtLeastOneExists(hasText("這個來源不能核實身分，只能單次略過"), 5_000)
        compose.onNode(hasTestTag("skip-always:$saved")).assertDoesNotExist()
        compose.onNode(hasTestTag("skip-always:$meet")).assertDoesNotExist()
        compose.onNode(hasTestTag("skip-rescue:$saved")).assertExists()
        compose.onNode(hasTestTag("skip-rescue:$meet")).assertExists()
    }

    @Test
    fun `另一個帳號看不到規則也不能復原前一帳號的取消`() {
        val h = harness()
        val call = h.receive("hnd_scope_a", phone = "0912-345-678", seconds = 41)
        val added = h.account.repository.addSkipRuleFromSkippedCall(call)
        assertTrue(added is SkipRuleAddOutcome.Added)
        val addedRule = added as SkipRuleAddOutcome.Added
        val cancelled = h.account.repository.cancelSkipRule(addedRule.ruleId)
        assertNotNull(cancelled)
        val token = cancelled!!.token

        h.app.signIn(HandoffFixtures.OTHER_WORKSPACE)
        val other = h.app.currentAccount()
        assertTrue(other.vault.callSkips.rules().isEmpty())
        assertTrue(other.vault.callSkips.allSkipped().isEmpty())
        assertFalse("不同帳號的金庫不能復原前一帳號的規則", other.repository.undoSkipRule(token))
        assertTrue(other.vault.callSkips.rules().isEmpty())

        h.app.signIn(HandoffFixtures.WORKSPACE)
        assertTrue(h.app.currentAccount().repository.undoSkipRule(token))
        assertEquals(1, h.account.vault.callSkips.rules().size)
    }

    @Test
    fun `首頁排除短通話：只有短通話不出現，加上模型略過後只計模型略過`() {
        val h = harness(CallJudgementResult.CALL_JUDGEMENT_RESULT_PERSONAL)
        h.receive("hnd_548_home_short", phone = "0912-000-201", name = "王淑芬", seconds = 52)
        val presenter = T1Presenter(h.app.account?.repository, h.app.auth, context, presenterScope)
        compose.setContent { MissyTheme { T1AccountHost(h.app.accounts, presenter) } }
        compose.waitUntilAtLeastOneExists(hasContentDescription("設定"), 10_000)
        compose.waitForIdle()
        assertEquals(0, presenter.ui.value.home.skippedCount)
        compose.onAllNodes(hasTestTag("skipped-entry")).assertCountEquals(0)

        h.receive("hnd_548_home_model", phone = "0912-000-202", name = "陳怡君", seconds = 70)
        compose.waitUntilAtLeastOneExists(hasText("略過 1 通未整理的通話"), 10_000)
        assertEquals(1, presenter.ui.value.home.skippedCount)
    }

    @Test
    fun `只有模型略過時首頁照舊顯示一通`() {
        val h = harness(CallJudgementResult.CALL_JUDGEMENT_RESULT_PERSONAL)
        h.receive("hnd_548_model_only", phone = "0912-000-203", name = "陳怡君", seconds = 70)
        val presenter = T1Presenter(h.app.account?.repository, h.app.auth, context, presenterScope)
        compose.setContent { MissyTheme { T1AccountHost(h.app.accounts, presenter) } }
        compose.waitUntilAtLeastOneExists(hasText("略過 1 通未整理的通話"), 10_000)
        assertEquals(1, presenter.ui.value.home.skippedCount)
    }

    @Test
    fun `從設定的通話自動錄音進略過清單：空的也打得開，救回短通話照常整理並返回設定`() {
        val h = harness(CallJudgementResult.CALL_JUDGEMENT_RESULT_PERSONAL)
        val presenter = T1Presenter(h.app.account?.repository, h.app.auth, context, presenterScope)
        compose.setContent { MissyTheme { T1AccountHost(h.app.accounts, presenter) } }
        compose.waitUntilAtLeastOneExists(hasContentDescription("設定"), 10_000)
        compose.onAllNodes(hasTestTag("skipped-entry")).assertCountEquals(0)

        // 空狀態也打得開，返回回到設定的「通話自動錄音」頁。
        click(hasContentDescription("設定") and hasClickAction())
        compose.waitUntilAtLeastOneExists(hasTestTag("settings-call-helper"), 5_000)
        click(hasTestTag("settings-call-helper"), scroll = true)
        compose.waitUntilAtLeastOneExists(hasTestTag("call-helper-skipped"), 5_000)
        click(hasTestTag("call-helper-skipped"), scroll = true)
        compose.waitUntilAtLeastOneExists(hasText("目前沒有略過的通話"), 5_000)
        click(hasContentDescription("返回") and hasClickAction())
        compose.waitUntilAtLeastOneExists(hasTestTag("call-helper-status-card"), 5_000)

        // 收下一通短通話：首頁整列不出現，但從設定進略過清單找得到且可救回。
        val short = h.receive("hnd_548_rescue_short", phone = "0912-000-204", name = "王淑芬", seconds = 52)
        assertTrue("短通話沒有送模型", h.cloud.judgements.isEmpty())
        assertTrue("短通話沒有上傳", h.cloud.uploads.isEmpty())
        click(hasContentDescription("返回") and hasClickAction())
        compose.waitUntilAtLeastOneExists(hasTestTag("settings-call-helper"), 5_000)
        click(hasContentDescription("返回") and hasClickAction())
        compose.waitUntilAtLeastOneExists(hasContentDescription("設定"), 5_000)
        compose.onAllNodes(hasTestTag("skipped-entry")).assertCountEquals(0)

        click(hasContentDescription("設定") and hasClickAction())
        compose.waitUntilAtLeastOneExists(hasTestTag("settings-call-helper"), 5_000)
        click(hasTestTag("settings-call-helper"), scroll = true)
        compose.waitUntilAtLeastOneExists(hasTestTag("call-helper-skipped"), 5_000)
        click(hasTestTag("call-helper-skipped"), scroll = true)
        compose.waitUntilAtLeastOneExists(hasText("王淑芬"), 5_000)
        compose.waitUntilAtLeastOneExists(hasText("52 秒"), 5_000)
        compose.waitUntilAtLeastOneExists(hasText("因短通話略過（65 秒以內）"), 5_000)

        click(hasTestTag("skip-rescue:$short"), scroll = true)
        awaitIdle { h.account.vault.callSkips.isRescuing(short) }
        runBlocking { processingWork(h.app.accounts, HandoffFixtures.WORKSPACE, short) }
        awaitIdle { h.account.vault.draftRow("draft_hnd_548_rescue_short") != null }
        assertTrue("救回短通話照常上傳", h.cloud.uploads.isNotEmpty())
        assertTrue("救回短通話不送模型判斷", h.cloud.judgements.isEmpty())
        compose.waitUntilAtLeastOneExists(hasText("目前沒有略過的通話"), 5_000)

        click(hasContentDescription("返回") and hasClickAction())
        compose.waitUntilAtLeastOneExists(hasTestTag("call-helper-status-card"), 5_000)
        assertEquals(T1Screen.CallRecording, presenter.ui.value.screen)
        click(hasContentDescription("返回") and hasClickAction())
        compose.waitUntilAtLeastOneExists(hasTestTag("settings-call-helper"), 5_000)
        assertEquals(T1Screen.Settings, presenter.ui.value.screen)
    }

    private fun plain(text: String) = text.replace('\u00A0', ' ').replace("\u2060", "")

    private fun allUiText(): List<String> =
        compose.onAllNodes(SemanticsMatcher("所有節點") { true }, useUnmergedTree = true).fetchSemanticsNodes().flatMap { node ->
            val out = mutableListOf<String>()
            node.config.getOrNull(SemanticsProperties.Text)?.forEach { out += plain(it.text) }
            node.config.getOrNull(SemanticsProperties.EditableText)?.let { out += plain(it.text) }
            node.config.getOrNull(SemanticsProperties.ContentDescription)?.forEach { out += plain(it) }
            out
        }

    private fun clickableWithinTag(tag: String): Int {
        val row = compose.onNodeWithTag(tag).fetchSemanticsNode()
        val all = compose.onAllNodes(SemanticsMatcher("所有節點") { true }, useUnmergedTree = true).fetchSemanticsNodes()
        return all.count { node ->
            node.config.getOrNull(SemanticsActions.OnClick) != null &&
                node.boundsInRoot.left >= row.boundsInRoot.left &&
                node.boundsInRoot.right <= row.boundsInRoot.right &&
                node.boundsInRoot.top >= row.boundsInRoot.top &&
                node.boundsInRoot.bottom <= row.boundsInRoot.bottom
        }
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
            values.any { plain(it).contains(plain(text)) }
        }
}
