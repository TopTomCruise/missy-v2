package com.toptomcruise.missy.v2.ui

import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.CallJudgementResponse
import com.toptomcruise.missy.v2.CallJudgementResult
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.DraftState
import com.toptomcruise.missy.v2.SegmentState
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.account.AccountSwitchTestBase
import com.toptomcruise.missy.v2.data.account.TestWorkApp
import com.toptomcruise.missy.v2.data.handoff.CallHandoffResult
import com.toptomcruise.missy.v2.data.handoff.HandoffFixtures
import com.toptomcruise.missy.v2.data.handoff.HandoffIntake
import com.toptomcruise.missy.v2.data.handoff.VerifiedCallerName
import com.toptomcruise.missy.v2.data.judgement.CallJudgementOutcome
import com.toptomcruise.missy.v2.data.upload.processingWork
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import com.toptomcruise.missy.v2.recordingSegment
import com.toptomcruise.missy.v2.segmentUploadResponse
import com.toptomcruise.missy.v2.summary
import com.toptomcruise.missy.v2.todoCard
import com.toptomcruise.missy.v2.transcriptSegment
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLog
import java.io.File

/**
 * 票 #233 真的路：助手 payload → 收件／判斷 → 整理 → 草稿卡與草稿頁標記 → 標成私人與 4 秒復原；
 * 雲端用 AccountSwitchTestBase 的假雲端，並檢查日誌只有結果類別、沒有姓名／號碼。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = TestWorkApp::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class CallJudgementEndToEndTest : AccountSwitchTestBase() {
    // 這一組驗的是「判成私人照常整理、只標記」（票 #233）；票 #339 的略過行為在 CallSkipTest。
    override val appCallSkipMode get() = com.toptomcruise.missy.v2.data.judgement.CallSkipMode.MARK_ONLY
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val presenterScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    override val appClock: com.toptomcruise.missy.v2.data.time.Clock get() = clock

    @After
    fun tearDown() {
        presenterScope.cancel()
    }

    @Test
    fun `交來的通話判斷成私人後草稿卡與草稿頁有標記，標成私人刪除並可復原`() {
        val app = launchApp()
        app.signIn(HandoffFixtures.WORKSPACE)
        val account = app.currentAccount()
        val fallback = cloud(HandoffFixtures.WORKSPACE).reference.fallback
        val secretName = "林小雨"
        val secretPhone = "+886 987-654-321"
        val handoffId = "hnd_233_e2e_private"
        val payload = HandoffFixtures.payload(handoffId = handoffId, segments = 1)
            .replace("\"callerName\":null", "\"callerName\":null,\"verifiedCallerName\":\"$secretName\",\"verifiedPhoneNumber\":\"$secretPhone\"")
        val step = HandoffIntake.of(payload) as HandoffIntake.Step.Accept
        val verifiedName = VerifiedCallerName.read(payload, step.handoff)
        val verifiedPhone = VerifiedCallerName.readPhone(payload, step.handoff)

        fallback.judgementResponse = {
            CallJudgementResponse.newBuilder()
                .setResult(CallJudgementResult.CALL_JUDGEMENT_RESULT_PERSONAL)
                .build()
        }
        ShadowLog.clear()
        val stored = account.repository.acceptCallHandoff(
            handoff = step.handoff,
            open = HandoffFixtures.open(HandoffFixtures.wavBytes(HandoffFixtures.LONG_CALL_BYTES)),
            verifiedCallerName = verifiedName,
            verifiedPhoneNumber = verifiedPhone,
        ) as CallHandoffResult.Stored
        val firstBytes = File(account.vault.segments(stored.recordingId).single().file_path).readBytes()
        val draftId = "draft_233_e2e"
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
        fallback.draft = Draft.newBuilder()
            .setWorkspaceId(HandoffFixtures.WORKSPACE)
            .setDraftId(draftId)
            .setRecordingId(stored.recordingId)
            .setRevision(1)
            .setState(DraftState.DRAFT_STATE_READY)
            .setSummary(summary { conclusion = "想先試兩家門市。" })
            .addTodos(
                todoCard {
                    workspaceId = HandoffFixtures.WORKSPACE
                    todoId = "todo_233_e2e"
                    this.draftId = draftId
                    text = "整理欄位"
                    state = TodoState.TODO_STATE_SUGGESTED
                    revision = 1
                },
            )
            .build()

        kotlinx.coroutines.runBlocking {
            processingWork(app.accounts, HandoffFixtures.WORKSPACE, stored.recordingId)
        }

        // 雲端只收到第一段音檔與該帳號的登入憑證；結果只存類別與時間。
        val judgementCall = cloud(HandoffFixtures.WORKSPACE).judgements.single()
        assertEquals(stored.recordingId, judgementCall.recordingId)
        assertEquals("token_${HandoffFixtures.WORKSPACE}", judgementCall.token)
        assertTrue(judgementCall.audio.contentEquals(firstBytes))
        val row = account.vault.callJudgement(stored.recordingId)
        assertEquals(CallJudgementOutcome.PERSONAL, row?.result)
        assertEquals(clock.now, row?.judgedAtMs)
        assertNull(row?.manualPrivateAtMs)
        // 日誌只記結果類別，沒有姓名、號碼或音檔。
        val logs = ShadowLog.getLogs().map { it.tag + " " + it.msg.orEmpty() + " " + it.throwable?.toString().orEmpty() }
        val judgementLogs = ShadowLog.getLogs().filter { it.tag == "MissyCallJudgement" }
        assertEquals(listOf("PERSONAL"), judgementLogs.map { it.msg })
        listOf(secretName, secretPhone, "987-654-321", "0987654321").forEach { secret ->
            assertTrue("日誌不得出現個資 $secret：${logs.joinToString(" | ")}", logs.none { it.contains(secret) })
        }

        val presenter = T1Presenter(app.account?.repository, app.auth, context, presenterScope)
        compose.setContent { MissyTheme { T1AccountHost(app.accounts, presenter) } }
        compose.waitUntilAtLeastOneExists(hasText("可能是私人"), 10_000)
        compose.waitUntilAtLeastOneExists(hasText("通話草稿好了"), 10_000)

        presenter.openDraftById(draftId, DraftTab.Summary)
        compose.waitUntilAtLeastOneExists(hasText("通話草稿"), 10_000)
        compose.waitUntilAtLeastOneExists(hasText("可能是私人"), 10_000)

        val draftBefore = account.vault.draft(draftId)
        val linesBefore = account.vault.transcriptLines(stored.recordingId)
        val labelBefore = account.vault.callLabel(stored.recordingId)

        // 票 #484：草稿詳情頁看得見「刪除」，沒有更多選單或「這是私人通話」；確認面板預設純刪除。
        compose.onAllNodes(hasContentDescription("草稿更多動作")).assertCountEquals(0)
        compose.onAllNodes(hasText("這是私人通話")).assertCountEquals(0)
        compose.onNode(hasText("刪除") and hasClickAction()).performClick()
        compose.waitUntilAtLeastOneExists(hasText("刪除這份草稿？"), 5_000)
        compose.onNode(androidx.compose.ui.test.hasTestTag("draft-delete-confirm")).performClick()
        awaitIdle {
            account.vault.draftRow(draftId) == null &&
                account.vault.transcriptLines(stored.recordingId).isEmpty()
        }
        assertNull(account.vault.callLabel(stored.recordingId))
        assertNull(account.vault.processing(stored.recordingId))
        assertNull(account.vault.callJudgement(stored.recordingId)?.manualPrivateAtMs)
        assertTrue(account.vault.callSkips.allSkipped().isEmpty())
        assertTrue(account.vault.callSkips.rules().isEmpty())
        compose.waitUntilAtLeastOneExists(hasText("已刪除草稿"), 5_000)
        // 首頁草稿清單由 IO Flow 非同步重算；先等清單反映刪除，再斷言畫面已無標記（比照下方復原順序）。
        awaitIdle { presenter.ui.value.home.drafts.isEmpty() && presenter.ui.value.home.processings.isEmpty() }
        compose.onAllNodes(hasText("可能是私人")).assertCountEquals(0)

        // 4 秒內按復原：草稿、逐字稿與標籤回到原樣。
        compose.onNode(hasText("復原") and hasClickAction()).performClick()
        awaitIdle {
            account.vault.draftRow(draftId) != null &&
                account.vault.callJudgement(stored.recordingId)?.manualPrivateAtMs == null
        }
        assertEquals(draftBefore, account.vault.draft(draftId))
        assertEquals(linesBefore, account.vault.transcriptLines(stored.recordingId))
        assertEquals(labelBefore, account.vault.callLabel(stored.recordingId))
        assertNotNull(account.vault.processing(stored.recordingId))
        awaitIdle { presenter.ui.value.home.drafts.any { it.draftId == draftId && it.personalCall } }
        compose.waitUntilAtLeastOneExists(hasText("可能是私人"), 5_000)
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
