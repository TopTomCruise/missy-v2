package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.data.draft.LegacyWrite
import com.toptomcruise.missy.v2.data.recording.RecordingService
import com.toptomcruise.missy.v2.data.state.discardShortRecording
import com.toptomcruise.missy.v2.data.undo
import com.toptomcruise.missy.v2.data.todoAction
import com.toptomcruise.missy.v2.data.seedLegacyWrite
import com.toptomcruise.missy.v2.data.editLetterField
import com.toptomcruise.missy.v2.data.discard
import com.toptomcruise.missy.v2.data.answerPending
import com.toptomcruise.missy.v2.data.account.TestDatabaseDirs
import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.performTouchInput
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isNotEnabled
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performCustomAccessibilityActionWithLabel
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.FacetEvidenceStatus
import com.toptomcruise.missy.v2.LetterChannel
import com.toptomcruise.missy.v2.LetterField
import com.toptomcruise.missy.v2.PendingAnswer
import com.toptomcruise.missy.v2.PendingStatus
import com.toptomcruise.missy.v2.SegmentState
import com.toptomcruise.missy.v2.SuppressionReason
import com.toptomcruise.missy.v2.SegmentUploadResponse
import com.toptomcruise.missy.v2.TodoAction
import com.toptomcruise.missy.v2.TodoActionKind
import com.toptomcruise.missy.v2.TodoCard
import com.toptomcruise.missy.v2.TodoDueSource
import com.toptomcruise.missy.v2.TodoDueState
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.TranscriptSegment
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.testVault
import com.toptomcruise.missy.v2.data.auth.AuthRepository
import com.toptomcruise.missy.v2.data.auth.SessionAccess
import com.toptomcruise.missy.v2.data.auth.SessionPair
import com.toptomcruise.missy.v2.data.db.Recording_segment
import com.toptomcruise.missy.v2.data.db.Recording_session
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.draft.DraftEditor
import com.toptomcruise.missy.v2.data.draft.MutationRoute
import com.toptomcruise.missy.v2.data.draft.LegacyWriteStatus
import com.toptomcruise.missy.v2.data.draft.PendingMutation
import com.toptomcruise.missy.v2.data.domain.HomeDraftRules
import com.toptomcruise.missy.v2.data.draft.LegacyWriteDrain
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.ProtoJson
import com.toptomcruise.missy.v2.data.platform.NetworkMonitor
import com.toptomcruise.missy.v2.data.recording.RecorderState
import com.toptomcruise.missy.v2.data.recording.RecordingRecovery
import com.toptomcruise.missy.v2.data.recording.RecordingRuntime
import com.toptomcruise.missy.v2.data.state.MissyRepository
import com.toptomcruise.missy.v2.data.state.TODO_NUDGE_SETTING_PREFIX
import com.toptomcruise.missy.v2.data.upload.ProcessOutcome
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import com.toptomcruise.missy.v2.data.upload.SegmentUploader
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import com.toptomcruise.missy.v2.designsystem.SNACKBAR_TIMER_TAG
import com.toptomcruise.missy.v2.designsystem.noOrphan
import com.toptomcruise.missy.v2.letter
import com.toptomcruise.missy.v2.letterParagraph
import com.toptomcruise.missy.v2.pendingQuestion
import com.toptomcruise.missy.v2.recordingSegment
import com.toptomcruise.missy.v2.todoCard
import com.toptomcruise.missy.v2.todoDue
import com.toptomcruise.missy.v2.segmentUploadResponse
import com.toptomcruise.missy.v2.terminologySuggestion
import com.toptomcruise.missy.v2.transcriptSegment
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
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowMediaPlayer
import org.robolectric.shadows.util.DataSource
import java.io.DataOutputStream
import java.io.File
import java.time.Duration

/**
 * 真實資料層到畫面的 T1 旅程：
 * Vault／MissyRepository／ProcessingCoordinator／T1Presenter＋假雲端與短 WAV。
 * 測試只從畫面與 Vault 的公開結果驗收，不直接改畫面狀態。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class T1JourneyTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private lateinit var journey: Journey
    private lateinit var presenterState: MutableState<T1Presenter>
    private val presenterGeneration = mutableIntStateOf(0)

    private val swipeTrayLabels = setOf("確認無誤", "稍後", "加入待辦", "移除")

    @Before
    fun setUp() {
        RecordingRuntime.reset()
        RecorderState.capturing = false
        journey = Journey()
        // 同一個帳號登回來：Google 那條路由換回同一個 workspace 與同一組登入。
        journey.api.googleSessionResult = com.toptomcruise.missy.v2.data.net.GoogleSession("test-token", "ws_dev_e2e")
    }

    @After
    fun tearDown() {
        RecordingRuntime.reset()
        RecorderState.capturing = false
        journey.close()
    }

    @Test
    fun draftRequestCarriesNewest200RememberedTerms() {
        journey.seedReadyDraft(saveDraft = false)
        for (index in 0 until 205) {
            journey.clock.now += 1
            journey.vault.rememberTerm("聽錯$index", "詞$index")
        }
        val outcome = runBlocking { journey.coordinator.process(journey.draft.recordingId) }
        assertTrue("process outcome=$outcome", outcome is ProcessOutcome.Ready)
        val call = journey.api.draftCalls.single()
        assertEquals(200, call.rememberedTerms.size)
        assertEquals("詞204", call.rememberedTerms.first())
        assertEquals("詞5", call.rememberedTerms.last())
    }

    @Test
    fun draftTerminologySuggestionRemembersOnlyOnTapWithUndoAndLeavesTranscriptUntouched() {
        journey.seedReadyDraft()
        journey.saveDraft(journey.draft.withTerminologySuggestion())
        val linesBefore = journey.vault.transcriptLines(journey.draft.recordingId).map { it.ordinal to it.text }
        showJourney()
        openSeededDraft()
        waitForText("記住這個詞？")
        waitForText("聽成 青禾選品 → 記成 晴禾選品")
        assertTrue("不按就不動：詞表還是空的", journey.vault.rememberedTerms().isEmpty())

        // 不按就不動，下次開草稿頁仍在。
        rebuildTo(DraftTab.Summary)
        waitForText("記住這個詞？")
        compose.onNodeWithTag("terminology-suggestion-remember:晴禾選品").performScrollTo().performClick()
        compose.waitUntil(5_000) { journey.vault.rememberedTerms().size == 1 }
        val term = journey.vault.rememberedTerms().single()
        assertEquals("青禾選品", term.original)
        assertEquals("晴禾選品", term.replacement)
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("記住這個詞？")).fetchSemanticsNodes().isEmpty() }
        assertEquals("不改這份逐字稿", linesBefore, journey.vault.transcriptLines(journey.draft.recordingId).map { it.ordinal to it.text })

        // 4 秒內可以復原：詞表沒有這個詞，卡片回來。
        compose.onNode(hasText("復原") and hasClickAction()).performClick()
        compose.waitUntil(5_000) { journey.vault.rememberedTerms().isEmpty() }
        waitForText("記住這個詞？")
        assertEquals(linesBefore, journey.vault.transcriptLines(journey.draft.recordingId).map { it.ordinal to it.text })
    }

    @Test
    fun draftTerminologySuggestionRememberedTwiceKeepsOneVocabularyRow() {
        journey.seedReadyDraft()
        journey.saveDraft(journey.draft.withTerminologySuggestion())
        showJourney()
        openSeededDraft()
        waitForText("記住這個詞？")
        compose.onNodeWithTag("terminology-suggestion-remember:晴禾選品").performScrollTo().performClick()
        compose.waitUntil(5_000) { journey.vault.rememberedTerms().size == 1 }

        // 同一個詞再按一次或重送，走同一條人手動新增詞的路徑，詞表仍然只有一筆。
        assertNotNull(journey.repository.rememberTerm("青禾選品", "晴禾選品"))
        assertEquals(1, journey.vault.rememberedTerms().size)
        assertEquals("青禾選品", journey.vault.rememberedTerms().single().original)
    }

    @Test
    fun draftTerminologySuggestionHiddenWhenAlreadyRememberedOrAbsent() {
        journey.seedReadyDraft()
        journey.vault.rememberTerm("青禾選品", "晴禾選品")
        journey.saveDraft(journey.draft.withTerminologySuggestion())
        showJourney()
        openSeededDraft()
        waitForText("客戶痛點明確")
        assertEquals(0, compose.onAllNodes(hasText("記住這個詞？")).fetchSemanticsNodes().size)

        presenterState.value.backHome()
        waitForText("會後草稿好了")
        val noSuggestion = journey.draft.toBuilder().clearTerminologySuggestions().build()
        journey.saveDraft(noSuggestion)
        presenterState.value.openDraftById(noSuggestion.draftId, DraftTab.Summary)
        waitForText("客戶痛點明確")
        assertEquals(0, compose.onAllNodes(hasText("記住這個詞？")).fetchSemanticsNodes().size)
    }

    /** 會後草稿的詞彙建議卡：412dp、100% 與 130% 截圖（只放 build/）。 */
    @Test
    fun captureDraftTerminologySuggestionAt100And130() {
        journey.seedReadyDraft()
        journey.saveDraft(journey.draft.withTerminologySuggestion())
        val waiter = journey.newPresenter()
        presenterState = mutableStateOf(waiter)
        val scale = mutableFloatStateOf(1f)
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, scale.floatValue)) {
                MissyTheme { key(presenterGeneration.intValue) { T1App(presenterState.value) } }
            }
        }
        waiter.openDraftById(journey.draft.draftId, DraftTab.Summary)
        waitForText("記住這個詞？")
        val out = File("build/reports/terminology-304").apply { mkdirs() }
        listOf(1f, 1.3f).forEach { fontScale ->
            scale.floatValue = fontScale
            compose.waitForIdle()
            capture(out, "draft-terminology-suggestion-${(fontScale * 100).toInt()}")
        }
        listOf("100", "130").forEach { size ->
            assertTrue("draft-terminology-suggestion-$size.png 沒有產生", File(out, "draft-terminology-suggestion-$size.png").isFile)
        }
        println("Terminology screenshots: ${out.absolutePath}")
    }

    /** 票 #307 第 1 點：先從處理頁看逐字稿，再開同一場草稿，逐字稿還在；按記住後卡片收起。 */
    @Test
    fun draftOpenedAfterTranscriptPageKeepsTranscriptAndCollapsesRememberedSuggestion() {
        journey.seedReadyDraft()
        journey.saveDraft(journey.draft.withTerminologySuggestion())
        showJourney()
        presenterState.value.openTranscript(journey.draft.recordingId)
        compose.waitUntil(5_000) { presenterState.value.ui.value.transcript != null }
        openSeededDraft()
        waitForText("記住這個詞？")
        compose.waitUntil(5_000) { presenterState.value.ui.value.draft?.transcript != null }
        compose.onNodeWithTag("terminology-suggestion-remember:晴禾選品").performScrollTo().performClick()
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("記住這個詞？")).fetchSemanticsNodes().isEmpty() }
    }

    /** 票 #307 第 1 點：同一條路打開草稿，早就記住的詞不再問。 */
    @Test
    fun draftOpenedAfterTranscriptPageDoesNotAskRememberedWordAgain() {
        journey.seedReadyDraft()
        journey.vault.rememberTerm("青禾選品", "晴禾選品")
        journey.saveDraft(journey.draft.withTerminologySuggestion())
        showJourney()
        presenterState.value.openTranscript(journey.draft.recordingId)
        compose.waitUntil(5_000) { presenterState.value.ui.value.transcript != null }
        openSeededDraft()
        waitForText("客戶痛點明確")
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("記住這個詞？")).fetchSemanticsNodes().isEmpty() }
    }

    /** 票 #307 第 2 點：草稿卡「記住」後復原，同一個聽錯字的舊寫法要回來。 */
    @Test
    fun draftTerminologyRememberUndoRestoresOlderMappingOfSameHeardWord() {
        journey.seedReadyDraft()
        journey.vault.rememberTerm("青禾選品", "青和選品")
        journey.saveDraft(journey.draft.withTerminologySuggestion())
        showJourney()
        openSeededDraft()
        waitForText("記住這個詞？")
        compose.onNodeWithTag("terminology-suggestion-remember:晴禾選品").performScrollTo().performClick()
        compose.waitUntil(5_000) { journey.vault.rememberedTerms().singleOrNull()?.replacement == "晴禾選品" }
        compose.onNode(hasText("復原") and hasClickAction()).performClick()
        compose.waitForIdle()
        assertEquals("青和選品", journey.vault.rememberedTerms().singleOrNull()?.replacement)
    }

    /** 票 #307 第 2 點：逐字稿頁改詞並記住後復原，走同一條路。 */
    @Test
    fun transcriptCorrectionUndoRestoresOlderMappingOfSameHeardWord() {
        journey.seedReadyDraft()
        val heard = journey.lines().first().text.take(2)
        journey.vault.rememberTerm(heard, "舊寫法")
        showJourney()
        openSeededDraft(DraftTab.Transcript)
        waitForText("修正用詞")
        compose.onNode(hasText("修正用詞") and hasClickAction()).performScrollTo().performClick()
        compose.waitUntilAtLeastOneExists(hasSetTextAction(), 5_000)
        compose.onAllNodes(hasSetTextAction())[0].performTextReplacement(heard)
        compose.onAllNodes(hasSetTextAction())[1].performTextReplacement("新寫法")
        compose.onNode(hasText("記住這個詞") and hasClickAction()).performScrollTo().performClick()
        compose.onNode(hasText("套用修正") and hasClickAction()).performClick()
        compose.waitUntil(5_000) { journey.vault.rememberedTerms().singleOrNull()?.replacement == "新寫法" }
        compose.onNode(hasText("復原") and hasClickAction()).performClick()
        compose.waitForIdle()
        assertEquals("舊寫法", journey.vault.rememberedTerms().singleOrNull()?.replacement)
    }

    /** 票 #307 第 2 點：詞表裡把一筆的聽錯字改成另一筆的，復原後兩筆都回原樣。 */
    @Test
    fun vocabEditUndoRestoresTheMappingItOverwrote() {
        journey.seedReadyDraft()
        journey.vault.rememberTerm("甲聽錯", "甲寫法")
        journey.clock.now += 1_000
        journey.vault.rememberTerm("乙聽錯", "乙寫法")
        fun terms() = journey.vault.rememberedTerms().associate { it.original to it.replacement }
        showJourney()
        openSeededDraft(DraftTab.Transcript)
        waitForText("修正用詞")
        compose.onNode(hasText("Missy 記住的詞 2") and hasClickAction()).performScrollTo().performClick()
        waitForText("乙寫法")
        // 最近記住的排最前面：第一顆「修改」是乙。
        compose.onAllNodes(hasText("修改") and hasClickAction())[0].performScrollTo().performClick()
        compose.onNode(hasSetTextAction() and hasText("乙聽錯")).performScrollTo().performTextReplacement("甲聽錯")
        compose.onNode(hasText("儲存") and hasClickAction()).performScrollTo().performClick()
        compose.waitUntil(5_000) { terms() == mapOf("甲聽錯" to "乙寫法") }
        compose.onNode(hasText("復原") and hasClickAction()).performClick()
        compose.waitForIdle()
        assertEquals(mapOf("甲聽錯" to "甲寫法", "乙聽錯" to "乙寫法"), terms())
    }

    /** 票 #552：改錯字只剩右上角 ✕ 能不改就走；打好的新詞與那一句的改動都不寫進逐字稿。 */
    @Test
    fun termEditorCloseIconDiscardsTheCorrection() {
        journey.seedReadyDraft()
        val recordingId = journey.draft.recordingId
        val first = journey.lines().size
        listOf("甲乙門市先導入", "甲乙門市的預算下週定").forEachIndexed { index, text ->
            journey.vault.appendTranscriptLine(
                recordingId = recordingId,
                ordinal = first + index,
                segmentIndex = 0,
                speakerLabel = "講者 1",
                startMs = 90_000L + index * 1_000L,
                endMs = 90_500L + index * 1_000L,
                text = text,
            )
        }
        fun texts() = journey.vault.transcriptLines(recordingId).map { it.text }
        val before = texts()
        showJourney()
        openSeededDraft(DraftTab.Transcript)
        waitForText(noOrphan("甲乙門市先導入"))
        compose.onNode(hasText(noOrphan("甲乙門市先導入"))).performScrollTo().performClick()
        compose.waitUntilAtLeastOneExists(hasSetTextAction(), 5_000)
        compose.onNode(hasSetTextAction()).performTextReplacement("丙丁門市先導入")
        compose.onNode(hasText(noOrphan("完成")) and hasClickAction()).performScrollTo().performClick()
        waitForText(noOrphan("改錯字"))

        compose.onAllNodes(hasText(noOrphan("取消")) and hasClickAction()).assertCountEquals(0)
        compose.onNode(hasContentDescription("不改，關閉") and hasClickAction()).performScrollTo().performClick()
        compose.waitForIdle()

        compose.onAllNodes(hasText(noOrphan("改錯字"))).assertCountEquals(0)
        assertEquals(before, texts())
    }

    private fun Draft.withTerminologySuggestion(
        term: String = "晴禾選品",
        heardAs: String = "青禾選品",
        line: Int = 1,
    ): Draft = toBuilder().addTerminologySuggestions(
        terminologySuggestion { this.term = term; this.heardAs = heardAs; this.line = line },
    ).build()

    @Test
    fun recordingToHomeShowsReadyDraftAndOpensIt() {
        val presenter = journey.startRecordingOnScreen()
        compose.setContent { MissyTheme { T1App(presenter) } }

        waitForText("錄音中")
        stopRecordingFromUi()

        waitForText("正在轉逐字稿")
        journey.finishRecordingAndProcess()

        // 完成後留在處理頁也必須有直接打開這一場草稿的入口。
        waitForText("草稿好了")
        waitForText("已整理好")
        compose.onAllNodes(hasContentDescription("已完成")).assertCountEquals(4)
        waitForText("打開草稿")
        compose.onNode(hasText("打開草稿") and hasClickAction()).performClick()
        waitForText("這場會議的草稿")

        // 回到首頁：完成的那一場要變成草稿卡，而不是永遠停在「正在整理」。
        presenter.backHome()
        waitForText("會後草稿好了")
        compose.onNodeWithTag("draft-card:${journey.draft.draftId}").performScrollTo().performClick()
        waitForText("客戶痛點明確")
    }

    @Test
    fun shortRecordingStopReturnsHomeWithUndoSnackbarAndRestoreWorks() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        androidx.work.testing.WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            androidx.work.Configuration.Builder()
                .setExecutor(androidx.work.testing.SynchronousExecutor())
                .setTaskExecutor(androidx.work.testing.SynchronousExecutor())
                .build(),
        )
        val id = journey.draft.recordingId
        val presenter = journey.startShortRecordingOnScreen(elapsedMs = 1_200L)
        compose.setContent { MissyTheme { T1App(presenter) } }

        waitForText("錄音中")
        stopRecordingFromUi()

        assertEquals("短錄音停止後應直接回首頁，不進處理頁", T1Screen.Home, presenter.ui.value.screen)
        journey.discardShortRecordingAndEnd(id)

        waitForText("不到 65 秒，沒有留下")
        compose.onNode(hasText("復原") and hasClickAction()).assertExists()
        assertEquals("短錄音不得上傳", 0, journey.api.uploads.size)
        assertEquals("短錄音停止後仍在首頁", T1Screen.Home, presenter.ui.value.screen)
        compose.onNode(hasText("復原") and hasClickAction()).performClick()

        waitForText("已復原這筆錄音")
        assertFalse("復原後刪除記號要移除", journey.vault.isRecordingDraftDeleted(id))
    }

    @Test
    fun armedRecordingAfterBackgroundShortDiscardStillEntersRecording() {
        val id = journey.draft.recordingId
        // App 在背景時從通知列停掉短錄音：不先建 presenter，live 已結束、shortDiscarded 留待開 App 接收。
        journey.seedShortRecording(elapsedMs = 1_200L)
        journey.discardShortRecordingAndEnd(id)

        val presenter = journey.newPresenter()
        compose.setContent { MissyTheme { T1App(presenter) } }
        waitForText("不到 65 秒，沒有留下")
        assertEquals(T1Screen.Home, presenter.ui.value.screen)

        // 下一場待錄自動開錄時，畫面應該自動進入錄音頁。
        val nextId = "rec_armed_next"
        RecorderState.capturing = true
        RecordingRuntime.begin(nextId)
        RecordingRuntime.publish(
            RecordingRuntime.Live(
                recordingId = nextId,
                workspaceId = journey.draft.workspaceId,
                startedAtMs = journey.clock.nowMs(),
                elapsedMs = 500L,
                segmentsSaved = 0,
                silencedSinceMs = null,
                levels = listOf(0.2f),
                autoStopAtMs = journey.clock.nowMs() + 60 * 60_000L,
            ),
        )
        compose.waitUntil(timeoutMillis = 5_000) { presenter.ui.value.screen == T1Screen.Recording }
        assertEquals("背景短錄音結束後，下一場待錄開始時應自動進入錄音頁", T1Screen.Recording, presenter.ui.value.screen)
    }

    @Test
    fun homeRecordingCardStopShowsConfirmAndFollowsShortRule() {
        val id = journey.draft.recordingId
        val presenter = journey.startShortRecordingOnScreen(elapsedMs = 1_200L)
        presenter.backHome()
        compose.setContent { MissyTheme { T1App(presenter) } }

        waitForText("正在錄音")
        compose.onNode(hasText("停止") and hasClickAction()).performScrollTo().performClick()
        waitForText("停止錄音？")
        compose.onAllNodes(hasText("停止") and hasClickAction()).let { nodes ->
            nodes[nodes.fetchSemanticsNodes().lastIndex].performClick()
        }

        assertEquals("首頁停止短錄音後應留在首頁，不進處理頁", T1Screen.Home, presenter.ui.value.screen)
        assertNull("確認後面板應關閉", presenter.ui.value.sheet)
        journey.discardShortRecordingAndEnd(id)
        waitForText("不到 65 秒，沒有留下")
        compose.onNode(hasText("復原") and hasClickAction()).assertExists()
    }

    @Test
    fun homeRecordingCardStopReallyStopsRecordingAfterConfirm() {
        val presenter = journey.startShortRecordingOnScreen(1_200L)
        presenter.backHome()
        compose.setContent { MissyTheme { T1App(presenter) } }
        waitForText("正在錄音")
        val shadow = shadowOf(ApplicationProvider.getApplicationContext<Application>())
        while (shadow.nextStartedService != null) Unit
        compose.onNode(hasText("停止") and hasClickAction()).performScrollTo().performClick()
        waitForText("停止錄音？")
        assertNull(shadow.nextStartedService)
        compose.onAllNodes(hasText("停止") and hasClickAction()).let { nodes ->
            nodes[nodes.fetchSemanticsNodes().lastIndex].performClick()
        }
        val intent = shadow.nextStartedService
        assertEquals(RecordingService.ACTION_STOP, intent?.action)
        assertEquals(RecordingService::class.java.name, intent?.component?.className)
        assertNull(shadow.nextStartedService)
    }

    @Test
    fun shortRecordingEndedBeforeEventStillReturnsHomeWithOneUndo() {
        val id = journey.draft.recordingId
        val presenter = journey.startShortRecordingOnScreen(1_200L)
        compose.setContent { MissyTheme { T1App(presenter) } }
        waitForText("錄音中")
        val event = checkNotNull(journey.repository.discardShortRecording(id))
        RecorderState.capturing = false
        RecordingRuntime.end(id)
        compose.waitUntil(5000) { presenter.ui.value.screen != T1Screen.Recording }
        assertEquals(T1Screen.Home, presenter.ui.value.screen)
        compose.onNode(hasText("復原") and hasClickAction()).assertDoesNotExist()
        RecordingRuntime.reportShortDiscarded(event)
        waitForText("不到 65 秒，沒有留下")
        compose.onNode(hasText("復原") and hasClickAction()).assertExists()
        assertEquals(T1Screen.Home, presenter.ui.value.screen)
    }

    /**
     * 從頭到尾：登入 → 錄音並停止 → 改一張待辦 → 雲端開始回 401 → 首頁看得到「用 Google 登入」
     * 而且還能錄 → 同一個帳號登入 → 錄音段與修改都送到假雲端，各只生效一次。
     */
    @Test
    fun expiredHomeShowsGoogleLoginAndSameAccountSignInSendsEverythingOnce() {
        journey.seedReadyDraft()
        val draft = journey.draft
        journey.addPendingSegment()
        showJourney()
        waitForText("會後草稿好了")

        // 改一張待辦：4 秒復原窗內還不會送。
        val todoId = draft.todosList.first().todoId
        val mutationId = requireNotNull(
            journey.repository.todoAction(todoId, TodoActionKind.TODO_ACTION_KIND_COMPLETE),
        ) { "待辦沒有開始送出" }
        journey.clock.now += 4_000
        compose.mainClock.advanceTimeBy(4_200)
        compose.waitForIdle()

        // 雲端開始回 401：修改與錄音段都留在手機上，雲端什麼都沒套用。
        journey.expireSession()
        journey.flushMutationsIgnoringFailure()
        journey.processRecording()
        assertTrue("修改還在等重試", journey.repository.hasOnlineTodoAction(mutationId))
        assertEquals(
            "段還在手機上等補傳",
            ProcessingCoordinator.PHASE_LOCAL,
            journey.vault.segment(draft.recordingId, 1)?.state,
        )
        assertEquals("雲端還沒套用", 0, journey.api.appliedIds.count { it == mutationId })

        // 首頁：最上面一句說清楚，錄音卡上有「用 Google 登入」，而且照樣可以錄。
        waitForText("登入過期了，重新登入就會接著送")
        compose.onNode(hasText("用 Google 登入") and hasClickAction()).performScrollTo().assertExists()
        compose.onNode(hasText("現在錄一場") and hasClickAction()).performScrollTo().assertExists()
        // 過期不是登出：草稿照樣看得到、打得開，改的東西留在手機等著送。
        compose.onNode(hasText("會後草稿好了") and hasClickAction()).performScrollTo().assertExists()
        presenterState.value.openDraftById(draft.draftId, DraftTab.Summary)
        waitForText("這場會議的草稿")
        presenterState.value.backHome()
        waitForText("登入過期了，重新登入就會接著送")

        // 同一個帳號登回來：說明與登入按鈕一起收起來。
        journey.signInSameAccount()
        val cleared = runCatching {
            waitForPresenter { !it.home.expired }
        }.isSuccess
        assertTrue(
            "登回來還是過期：auth=${journey.auth.state.value} home=${presenterState.value.ui.value.home.expired}",
            cleared,
        )
        compose.onAllNodes(hasText("用 Google 登入") and hasClickAction()).assertCountEquals(0)
        compose.onAllNodes(hasText("登入過期了，重新登入就會接著送")).assertCountEquals(0)

        // 沒傳完的段自己接著補傳；連網動作停在記憶體，登回來自己再按一次就送出，各只生效一次。
        journey.resumeAfterSignIn()
        assertEquals(
            1,
            journey.api.uploads.count { it.recordingId == draft.recordingId && it.index == 1 },
        )
        presenterState.value.openDraftById(draft.draftId, DraftTab.Todo)
        compose.waitUntilAtLeastOneExists(hasContentDescription("重試"), 10_000)
        compose.onNode(hasContentDescription("重試")).performScrollTo().performClick()
        compose.waitUntil(8_000) { !journey.repository.hasOnlineTodoAction(mutationId) }
        assertEquals(1, journey.api.appliedIds.count { it == mutationId })
        assertFalse("收尾後不該還停在等重試", journey.repository.hasOnlineTodoAction(mutationId))

        // 再叫一次也不會多送一次。
        journey.flushMutations()
        journey.processRecording()
        assertEquals(1, journey.api.uploads.count { it.recordingId == draft.recordingId && it.index == 1 })
        assertEquals(1, journey.api.appliedIds.count { it == mutationId })
    }

    /** 錄音中過期：錄音不會被打斷，首頁照實說，登回來再補傳。 */
    @Test
    fun expiredDuringRecordingKeepsRecording() {
        val presenter = journey.startRecordingOnScreen()
        showJourney(presenter)
        // 錄音中也可以回首頁看：入口與狀態都在首頁那一張卡上。
        presenterState.value.backHome()
        waitForText("錄音中")

        journey.expireSession()

        waitForText("登入過期了，重新登入就會接著送")
        assertTrue("錄音沒有被打斷", RecorderState.capturing)
        waitForText("錄音中")
        compose.onNode(hasText("回到錄音") and hasClickAction()).performScrollTo().assertExists()
        compose.onNode(hasText("用 Google 登入") and hasClickAction()).performScrollTo().assertExists()
    }

    @Test
    fun nextMeetingBeforeItsStartNeverSaysNow() {
        val startAt = journey.clock.now + 10 * 60_000
        val label = com.toptomcruise.missy.v2.data.calendar.NextEventFormat.countdown(startAt, journey.clock.now)
        val readable = label.replace('\u00A0', ' ').replace("\u2060", "")
        assertTrue("會議還沒開始，不該寫現在：$label", !label.contains("現在"))
        assertTrue("應該寫實際還有多久：$label", readable.contains("10 分鐘"))
    }

    @Test
    fun nextMeetingAtItsStartSaysNow() {
        val startAt = journey.clock.now
        val label = com.toptomcruise.missy.v2.data.calendar.NextEventFormat.countdown(startAt, journey.clock.now)
        val readable = label.replace('\u00A0', ' ').replace("\u2060", "")
        assertTrue("到開始時間要寫現在：$label", readable.contains("現在"))
        assertTrue("到開始時間不該再寫幾分鐘後：$label", !readable.contains("分鐘"))
    }

    @Test
    fun readyDraftAppearsOnHomeInsteadOfProcessingCard() {
        journey.seedReadyDraft()
        compose.setContent { MissyTheme { T1App(journey.newPresenter()) } }

        waitForText("會後草稿好了")
        waitForText("客戶痛點明確")
    }

    @Test
    fun homeItemCountsUseEmailLettersAndMatchThePager() {
        val counted = journey.seedCountedDraft()
        showJourney()
        waitForText("逐項處理（6 項）")

        compose.onNode(hasText("逐項處理（6 項）") and hasClickAction()).performScrollTo().performClick()
        waitForText("逐項處理")
        presenterState.value.backHome()

        journey.markCountedDraftHandled(counted)
        waitForText("還有 1 封信稿沒寄")

        // LINE 不進件數，但仍要在全文的信稿分頁看得到、複製得到。
        presenterState.value.openDraftById(counted.draftId, DraftTab.Mail)
        waitForText("Email")
        compose.onNode(hasTextExact("LINE") and hasClickAction()).performClick()
        waitForText("LINE 訊息留在全文分頁")
    }

    @Test
    fun homeSwipeSnoozeShowsFourSecondUndoSnackbarAndUndoRestoresWholeDraft() {
        journey.seedReadyDraft()
        val draftId = journey.draft.draftId
        showJourney()
        waitForText("今天的草稿（1）")
        compose.swipeCard("draft-swipe:$draftId", right = false)
        // 整場稍後並回首頁，出 4 秒可復原 MissySnackbar（有倒數條與「復原」按鈕）。
        waitForText("已稍後")
        waitForText("稍後 · 1 場")
        compose.waitUntil(5_000) { journey.vault.setting(HomeDraftRules.snoozeKey(draftId)) != null }
        assertEquals("可復原快訊要顯示倒數條", 1, compose.onAllNodes(hasTestTag(SNACKBAR_TIMER_TAG)).fetchSemanticsNodes().size)
        compose.onAllNodes(hasTestTag("draft-card:$draftId")).assertCountEquals(0)

        compose.onNode(hasText("復原") and hasClickAction()).performClick()
        compose.waitForIdle()
        compose.waitUntil(5_000) { journey.vault.setting(HomeDraftRules.snoozeKey(draftId)) == null }
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasTestTag("draft-card:$draftId")).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onAllNodes(hasText("已稍後")).assertCountEquals(0)
    }

    @Test
    fun todoNudgeIsPersistedInLocalSettingAndNotReplayedAfterRebuildingApp() {
        journey.seedReadyDraft()
        val draftId = journey.draft.draftId
        val todoId = journey.draft.todosList.first().todoId
        val key = TODO_NUDGE_KEY
        showJourney()
        presenterState.value.openDraftById(draftId, DraftTab.Todo)
        waitForText(journey.draft.todosList.first().text)
        compose.waitForIdle()

        // 第一次出現真的播過，並把已播過寫進既有的 local_setting（跨重啟持久）。
        assertTrue("第一次輕推要記在本機設定", journey.repository.todoNudgeSeen(key))
        assertEquals("1", journey.vault.setting("$TODO_NUDGE_SETTING_PREFIX$key"))

        // 重建 presenter 與 T1App（key(presenterGeneration) 重新組合），同一個 repository/vault。
        compose.mainClock.autoAdvance = false
        val next = journey.newPresenter()
        next.openDraftById(draftId, DraftTab.Todo)
        presenterGeneration.intValue++
        presenterState.value = next
        compose.waitForIdle()
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeByFrame()
        val rest = compose.onNodeWithTag("todo-open:$todoId").fetchSemanticsNode().boundsInRoot.left
        compose.mainClock.advanceTimeBy(600)
        val mid = compose.onNodeWithTag("todo-open:$todoId").fetchSemanticsNode().boundsInRoot.left
        assertTrue("重新組合 App 後同一個 key 不該再播：rest=$rest mid=$mid", kotlin.math.abs(mid - rest) < 1f)
        compose.mainClock.autoAdvance = true
    }

    /** Refs #372：露出的樣子改了，看過舊版輕推的手機要再播一次新的，之後不再播。 */
    @Test
    fun todoNudgeSeenByTheOldVersionPlaysOnceMoreWithTheNewLook() {
        journey.seedReadyDraft()
        val draftId = journey.draft.draftId
        val todoId = journey.draft.todosList.first().todoId
        // 舊版寫下的記錄。
        journey.vault.setSetting("todo_nudge_seen:$TODO_NUDGE_KEY", "1")
        showJourney()

        fun travelAfterOpening(presenter: T1Presenter): Float {
            compose.mainClock.autoAdvance = false
            presenter.openDraftById(draftId, DraftTab.Todo)
            presenterGeneration.intValue++
            presenterState.value = presenter
            val seen = mutableListOf<Float>()
            repeat(150) {
                compose.mainClock.advanceTimeBy(16)
                compose.onAllNodes(hasTestTag("todo-open:$todoId")).fetchSemanticsNodes()
                    .firstOrNull()?.let { seen += it.positionInRoot.x }
            }
            compose.mainClock.autoAdvance = true
            compose.waitForIdle()
            assertTrue("要量得到待辦卡", seen.isNotEmpty())
            return seen.max() - seen.min()
        }

        val first = travelAfterOpening(journey.newPresenter())
        assertTrue("看過舊版的手機要再輕推一次（實測位移 ${first}px）", first > 40f)
        val second = travelAfterOpening(journey.newPresenter())
        assertTrue("新的只播一次（實測位移 ${second}px）", second < 1f)
    }

    @Test
    fun receiptDoesNotCountLineAsAnUnsentLetter() {
        val lineOnly = journey.seedCountedDraft(includeEmail = false)
        showJourney()
        waitForText("逐項處理（5 項）")

        journey.markCountedDraftHandled(lineOnly)
        waitForText("待查與待辦都處理完了")
        compose.onAllNodes(hasText("沒寄")).assertCountEquals(0)
    }

    @Test
    fun stoppedTodosCountOnHomeAndOpenInThePager() {
        val stopped = journey.seedStoppedTodos()
        showJourney()
        waitForText("逐項處理（4 項）")

        compose.onNode(hasText("逐項處理（4 項）") and hasClickAction()).performScrollTo().performClick()
        waitForText("逐項處理")
        // 停住的卡只留重試與放棄，不給會再排一筆的「跳過這件／加入待辦」。
        compose.onAllNodes(hasText("跳過這件") and hasClickAction()).assertCountEquals(0)
        compose.onAllNodes(hasText("加入待辦") and hasClickAction()).assertCountEquals(0)

        presenterState.value.openDraftById(stopped.draftId, DraftTab.Todo)
        waitForText("待辦 4")
        waitForText("停住的待辦 3")
        compose.onAllNodes(hasText("沒有送出")).assertCountEquals(4)

        // 重試原地把被拒那一筆變回等待中，卡片自己更新，不用重開。
        compose.onAllNodes(hasText("再送一次") and hasClickAction())[1].performScrollTo().performClick()
        // 等那一列真的被換成新 id 的 PENDING，再斷言；不靠 waitForIdle 猜 IO 已完成。
        compose.waitUntil(5_000) {
            journey.vault.legacyWritesForEntity("todo_stopped_added").singleOrNull()?.status == LegacyWriteStatus.PENDING
        }
        assertEquals(
            LegacyWriteStatus.PENDING,
            journey.vault.legacyWritesForEntity("todo_stopped_added").single().status,
        )
        compose.waitUntilAtLeastOneExists(hasText("正在送出"), 5_000)
        compose.onAllNodes(hasText("沒有送出")).assertCountEquals(3)
    }

    @Test
    fun retryStoppedTodoShowsSendingThenKeepsContentWhenPullFails() {
        openStoppedTodos()
        val gate = holdRetryPull()

        compose.onAllNodes(hasText("再送一次") and hasClickAction())[0].performScrollTo().performClick()
        waitForText("正在送出")
        compose.onAllNodes(hasText("沒有送出")).assertCountEquals(3)
        compose.onAllNodes(hasText("再送一次") and hasClickAction()).assertCountEquals(3)

        gate.complete(Unit)
        compose.waitUntilAtLeastOneExists(hasText("現在連不上，內容還在，等一下再送一次"), 10_000)
        waitForText("沒有送出")
        compose.onAllNodes(hasText("再送一次") and hasClickAction()).assertCountEquals(4)
        compose.onAllNodes(hasText("放棄修改") and hasClickAction()).assertCountEquals(4)
    }

    @Test
    fun sendingRetryCannotBeStartedTwice() {
        openStoppedTodos()
        holdRetryPull()

        compose.onAllNodes(hasText("再送一次") and hasClickAction())[0].performScrollTo().performClick()
        waitForText("正在送出")
        // 第一張已沒有第二次可按；其他三張不受影響。
        compose.onAllNodes(hasText("再送一次") and hasClickAction()).assertCountEquals(3)
        // 「正在送出」是同步畫的，補拉是下一個排隊的工作：等它真的出去再一次。
        compose.waitUntil(5_000) { journey.api.getDraftCalls == 1 }
        assertEquals(1, journey.api.getDraftCalls)
    }

    @Test
    fun leavingAndReopeningDuringRetryKeepsTheRealSendingState() {
        val stopped = openStoppedTodos()
        val gate = holdRetryPull()

        compose.onAllNodes(hasText("再送一次") and hasClickAction())[0].performScrollTo().performClick()
        waitForText("正在送出")
        presenterState.value.backHome()
        waitForText("會後草稿好了")
        presenterState.value.openDraftById(stopped.draftId, DraftTab.Todo)
        waitForText("正在送出")

        gate.complete(Unit)
        compose.waitUntilAtLeastOneExists(hasText("現在連不上，內容還在，等一下再送一次"), 10_000)
        waitForText("沒有送出")
        compose.onAllNodes(hasText("再送一次") and hasClickAction()).assertCountEquals(4)
    }

    @Test
    fun reopeningAfterRetryDuringSendingShowsNotSentAgain() {
        val stopped = openStoppedTodos()
        holdRetryPull()

        compose.onAllNodes(hasText("再送一次") and hasClickAction())[0].performScrollTo().performClick()
        waitForText("正在送出")
        rebuildTo(DraftTab.Todo, stopped.draftId)
        waitForText("停住的待辦 0")
        waitForText("沒有送出")
        compose.onAllNodes(hasText("正在送出")).assertCountEquals(0)
        compose.onAllNodes(hasText("再送一次") and hasClickAction()).assertCountEquals(4)
    }

    @Test
    fun retryingOneStoppedTodoDoesNotChangeTheOther() {
        openStoppedTodos()
        val gate = holdRetryPull()

        compose.onAllNodes(hasText("再送一次") and hasClickAction())[0].performScrollTo().performClick()
        waitForText("正在送出")
        compose.onAllNodes(hasText("正在送出")).assertCountEquals(1)
        compose.onAllNodes(hasText("沒有送出")).assertCountEquals(3)
        compose.onAllNodes(hasText("再送一次") and hasClickAction()).assertCountEquals(3)

        gate.complete(Unit)
        compose.waitUntilAtLeastOneExists(hasText("現在連不上，內容還在，等一下再送一次"), 10_000)
        compose.onAllNodes(hasText("再送一次") and hasClickAction()).assertCountEquals(4)
    }

    @Test
    fun switchingToAnotherDraftKeepsTheSameRetryRunning() {
        val stopped = openStoppedTodos()
        val gate = holdRetryPull()
        hitRetry()
        waitForText("正在送出")
        compose.waitUntil(5_000) { journey.api.getDraftCalls == 1 }

        switchToOtherDraft()
        returnToStopped(stopped)
        compose.onAllNodes(hasText("正在送出")).assertCountEquals(1)
        compose.onAllNodes(hasText("再送一次") and hasClickAction()).assertCountEquals(3)
        assertEquals(1, journey.api.getDraftCalls)

        gate.complete(Unit)
        compose.waitUntilAtLeastOneExists(hasText("現在連不上，內容還在，等一下再送一次"), 10_000)
        waitForText("沒有送出")
        compose.onAllNodes(hasText("再送一次") and hasClickAction()).assertCountEquals(4)
    }

    @Test
    fun openingTranscriptKeepsTheSameRetryRunning() {
        val stopped = openStoppedTodos()
        val gate = holdRetryPull()
        hitRetry()
        waitForText("正在送出")
        compose.waitUntil(5_000) { journey.api.getDraftCalls == 1 }

        presenterState.value.openTranscript(stopped.recordingId)
        compose.waitForIdle()
        presenterState.value.openDraftById(stopped.draftId, DraftTab.Todo)
        waitForText("正在送出")
        compose.onAllNodes(hasText("再送一次") and hasClickAction()).assertCountEquals(3)
        assertEquals(1, journey.api.getDraftCalls)

        gate.complete(Unit)
        compose.waitUntilAtLeastOneExists(hasText("現在連不上，內容還在，等一下再送一次"), 10_000)
        waitForText("沒有送出")
    }

    @Test
    fun failureWhileViewingAnotherDraftReturnsToNotSent() {
        val stopped = openStoppedTodos()
        val gate = holdRetryPull()
        hitRetry()
        waitForText("正在送出")
        switchToOtherDraft()

        gate.complete(Unit)
        compose.waitUntilAtLeastOneExists(hasText("現在連不上，內容還在，等一下再送一次"), 10_000)
        returnToStopped(stopped)
        waitForText("沒有送出")
        compose.onAllNodes(hasText("再送一次") and hasClickAction()).assertCountEquals(4)
    }

    @Test
    fun successWhileViewingAnotherDraftDoesNotFlashTheOldRetry() {
        val stopped = openStoppedTodos()
        val gate = holdRetryPull()
        journey.api.getDraftFailure = false
        hitRetry()
        waitForText("正在送出")
        switchToOtherDraft()

        gate.complete(Unit)
        compose.waitUntil(8_000) {
            journey.vault.legacyWritesForEntity("todo_stopped_open").singleOrNull()?.status == LegacyWriteStatus.PENDING
        }
        journey.api.getDraftGate = null
        journey.api.getDraftFailure = false
        journey.flushMutations()
        compose.waitUntil(8_000) {
            journey.vault.legacyWritesForEntity("todo_stopped_open").none { it.status == LegacyWriteStatus.PENDING }
        }
        returnToStopped(stopped)
        waitForText("停住的待辦 0")
        compose.onAllNodes(hasText("正在送出")).assertCountEquals(0)
        compose.onAllNodes(hasText("再送一次") and hasClickAction()).assertCountEquals(3)
    }

    /**
     * 重試還在等補拉時按「稍後」，只是把停住的那一筆暫時蓋掉。
     * 復原後要回到同一張還在送的卡：不能再按，也不會多抓一次資料。
     */
    @Test
    fun snoozeRejectionKeepsTheCardAndRetriesWithTheSameId() {
        val seeded = journey.seedDueTodos()
        val todo = seeded.todosList[0]
        showJourney()
        presenterState.value.openTodoById(todo.todoId)
        waitForDueScreen()
        waitForText(todo.text)

        journey.api.conflictEveryThing = true
        compose.swipeCard(DUE_CARD, right = false)
        waitForText("已移到稍後")
        journey.clock.now += 4_000
        compose.mainClock.advanceTimeBy(4_200)
        journey.flushMutations()

        // 被拒：卡片回到原本那張，只留重試圖示；本機卡片與佇列都沒被動過。
        waitForText(todo.text)
        waitForNoNode(hasTextExact("已移到稍後"))
        compose.waitUntilAtLeastOneExists(hasContentDescription("重試"), 5_000)
        compose.onAllNodes(hasContentDescription("重試")).assertCountEquals(1)
        assertEquals(TodoState.TODO_STATE_ADDED, journey.vault.todo(todo.todoId)?.state)
        assertTrue(journey.vault.legacyWrites().isEmpty())
        val firstId = journey.sentTodoActions().single().mutation.clientMutationId

        // 同一個 id 再送；雲端把同一張拒絕回執存起來，第二次就到這裡，卡片回雲端內容、不再卡重試。
        compose.onNode(hasContentDescription("重試")).performClick()
        waitForNoNode(hasContentDescription("重試"))
        assertEquals(2, journey.sentTodoActions().count { it.mutation.clientMutationId == firstId })
        assertEquals(TodoState.TODO_STATE_ADDED, journey.vault.todo(todo.todoId)?.state)
        assertTrue(journey.vault.legacyWrites().isEmpty())
        waitForText(todo.text)
    }

    /**
     * 重試還在等補拉時換成別的帳號再換回來：前一次的記號不留著，照當下資料顯示，
     * 同一筆停住的修改還是看得到「再送一次」，也按得下去。
     */
    @Test
    fun switchingAccountsDuringRetryLeavesNoSendingStateBehind() {
        val stopped = openStoppedTodos()
        val gate = holdRetryPull()
        hitRetry()
        waitForText("正在送出")
        compose.waitUntil(5_000) { journey.api.getDraftCalls == 1 }

        // 換到別的帳號再換回來：presenter 現有的入口就是 bind，整組重試記號要跟著丟掉。
        presenterState.value.bind(null)
        compose.waitForIdle()
        presenterState.value.bind(journey.repository)
        presenterState.value.openDraftById(stopped.draftId, DraftTab.Todo)
        waitForText("停住的待辦 0")

        compose.onAllNodes(hasText("正在送出")).assertCountEquals(0)
        compose.onAllNodes(hasText("再送一次") and hasClickAction()).assertCountEquals(4)
        assertEquals(LegacyWriteStatus.REJECTED, journey.vault.legacyWrite("cm_stopped_0")!!.status)

        // 同一筆要真的按得下去：再按一次會再補拉一次（第二次也先攔住，才看得到「正在送出」）。
        val second = CompletableDeferred<Unit>()
        journey.api.getDraftGate = second
        hitRetry()
        waitForText("正在送出")
        compose.waitUntil(5_000) { journey.api.getDraftCalls == 2 }
        second.complete(Unit)
        compose.waitUntilAtLeastOneExists(hasText("現在連不上，內容還在，等一下再送一次"), 10_000)
        gate.complete(Unit)
    }

    /**
     * 連網改主旨被拒（版本衝突）：停在原地給「再送一次／放棄修改」，本機稿與佇列都沒被動過；
     * 重試又斷線時留在同一筆，雲端回來再按一次就送出。
     */
    @Test
    fun retryingStoppedLetterKeepsTheSameSendingLifecycle() {
        journey.seedReadyDraft()
        val letter = journey.draft.lettersList.first { it.channel == LetterChannel.LETTER_CHANNEL_EMAIL }
        journey.api.conflictEveryThing = true
        journey.editor.editLetterField(letter.letterId, LetterField.LETTER_FIELD_SUBJECT, "新版主旨")!!
        journey.flushMutations()
        assertTrue("連網改字不寫本機", journey.vault.legacyWrites().isEmpty())

        showJourney()
        openSeededDraft(DraftTab.Mail)
        waitForText("沒有送出")
        waitForText("這裡在別處改過")
        waitForText("再送一次")
        waitForText("放棄修改")
        assertTrue("同一筆還在等重試", journey.editor.onlineLetterAction(letter.letterId) != null)

        // 重試又斷線：同一筆留在原地，不跳成功也不跳丟失。
        journey.api.conflictEveryThing = false
        journey.api.nextSendFailure = ApiException.network(java.io.IOException("斷線"))
        val sendsBefore = journey.api.sentMutations.count { it.route == MutationRoute.LETTER_EDIT }
        hitRetry()
        compose.waitUntil(5_000) {
            shadowOf(Looper.getMainLooper()).idle()
            journey.api.sentMutations.count { it.route == MutationRoute.LETTER_EDIT } == sendsBefore + 1
        }
        waitForText("沒有送出")
        waitForText("再送一次")
        assertTrue("同一筆還在等重試", journey.editor.onlineLetterAction(letter.letterId) != null)
        assertNotEquals("本機主旨沒被改", "新版主旨", journey.vault.letter(letter.letterId)?.subject)
        assertTrue(journey.vault.legacyWrites().isEmpty())

        // 雲端回來：再按一次就送出，重試列收掉。
        hitRetry()
        compose.waitUntil(8_000) { journey.editor.onlineLetterAction(letter.letterId) == null }
        assertEquals("新版主旨", journey.vault.letter(letter.letterId)?.subject)
        assertTrue(journey.vault.legacyWrites().isEmpty())
    }

    /**
     * 待查回答斷線：與信稿同一組生命週期（連網送出、停在原地等重試、重試成功才落地）。
     * 按鈕接線由 T1InteractionTest.rejectedTodoReplyVersionConflictOffersRetryAndDiscard 守，
     * 這裡用畫面按鈕呼叫的那一個資料層入口（MissyRepository.retryRejected）。
     */
    @Test
    fun retryingStoppedPendingKeepsTheSameSendingLifecycle() {
        journey.seedReadyDraft()
        val pending = journey.draft.pendingList.first { it.questionKey == "launch_deadline" }
        journey.api.nextSendFailure = ApiException.network(java.io.IOException("斷線"))
        val id = journey.editor.answerPending(
            pending.pendingId,
            com.toptomcruise.missy.v2.PendingAnswerKind.PENDING_ANSWER_KIND_TEXT,
            "王副總核准",
        )!!
        journey.flushMutations()
        assertTrue("連網回答不寫本機", journey.vault.legacyWrites().isEmpty())

        showJourney()
        openSeededDraft()
        waitForText("沒有送出")
        waitForText("再送一次")
        waitForText("放棄修改")
        assertEquals("王副總核准", journey.editor.onlinePendingAnswerFor(pending.pendingId)?.text)

        // 重試又斷線：同一筆、同一個 id 留在原地，不跳成功也不跳丟失。
        journey.api.nextSendFailure = ApiException.network(java.io.IOException("斷線"))
        runBlocking { journey.repository.retryRejected(id) }
        compose.waitUntil(5_000) {
            shadowOf(Looper.getMainLooper()).idle()
            journey.api.receivedIds.count { it == id } == 2
        }
        waitForText("沒有送出")
        waitForText("再送一次")
        assertEquals("打的字還在", "王副總核准", journey.editor.onlinePendingAnswerFor(pending.pendingId)?.text)
        assertFalse("雲端沒有收下", journey.api.appliedIds.contains(id))

        runBlocking { journey.repository.retryRejected(id) }
        compose.waitUntil(8_000) {
            shadowOf(Looper.getMainLooper()).idle()
            journey.editor.onlinePendingAnswerFor(pending.pendingId) == null
        }
        // 雲端收下那一次（同一個 id 只生效一次），重試列跟著收掉。
        assertEquals(1, journey.api.appliedIds.count { it == id })
        compose.waitUntil(5_000) {
            shadowOf(Looper.getMainLooper()).idle()
            compose.onAllNodes(hasText("再送一次") and hasClickAction()).fetchSemanticsNodes().isEmpty()
        }
        assertTrue(journey.vault.legacyWrites().isEmpty())
    }

    @Test
    fun lineOnlyDraftHasNoZeroItemPagerButton() {
        val lineOnly = journey.seedCountedDraft(includeEmail = false)
            .toBuilder()
            .clearPending()
            .clearTodos()
            .clearItems()
            .build()
        journey.saveDraft(lineOnly)
        showJourney()
        waitForText("會後草稿好了")
        compose.onAllNodes(hasText("逐項處理（0 項）") and hasClickAction()).assertCountEquals(0)
    }

    @Test
    fun todoTabCountIncludesStoppedTodos() {
        val stopped = journey.seedStoppedTodos()
        showJourney()
        presenterState.value.openDraftById(stopped.draftId, DraftTab.Todo)
        waitForText("停住的待辦 3")
        waitForText("待辦 4")
    }

    @Test
    fun notificationPermissionIsAskedWhenRecordingStartsNotAtLaunch() {
        shadowOf(ApplicationProvider.getApplicationContext<Application>())
            .grantPermissions(android.Manifest.permission.RECORD_AUDIO)
        var requested = 0
        val presenter = journey.newPresenter()
        presenter.requestNotifications = { requested++ }

        assertEquals(0, requested)
        presenter.startRecording()

        assertEquals(1, requested)
        assertEquals(T1Screen.Home, presenter.ui.value.screen)
    }

    @Test
    fun openingADraftByIdDoesNotFallBackToLatest() {
        journey.seedReadyDraft()
        val other = journey.draft.toBuilder()
            .setDraftId("draft_other")
            .setRecordingId("rec_other")
            .setSummary(journey.draft.summary.toBuilder().setConclusion("另一份草稿的結論"))
            .clearLetters()
            .clearTodos()
            .clearPending()
            .clearItems()
            .build()
        journey.vault.saveDraft(other)

        showJourney()
        presenterState.value.openDraftById("draft_other", DraftTab.Summary)
        waitForText("另一份草稿的結論")

        presenterState.value.backHome()
        waitForText("客戶痛點明確")
    }

    @Test
    fun allFiveDraftTabsComeFromSeededJson() {
        journey.seedReadyDraft()
        showJourney()
        openSeededDraft()
        waitForText("客戶痛點明確")

        compose.onAllNodes(hasTestTag("draft-tab:Meddic")).assertCountEquals(0)
        openTab("待辦")
        waitForText("寄出會員整合方案與報價給林經理")
        openTab("信稿")
        waitForText("會員整合方案與 12/22 會議安排")
        openTab("逐字稿")
        waitForText(journey.lines().first().text)
    }

    @Test
    fun missingRecipientEmailIsNotRenderedAsBlankAngleBrackets() {
        journey.seedReadyDraft()
        showJourney()
        openSeededDraft(DraftTab.Mail)
        waitForText("會員整合方案與 12/22 會議安排")

        compose.onAllNodes(hasText("林經理 <>")).assertCountEquals(0)
    }

    @Test
    fun mailBodyEditKeepsOneParagraphPerBlock() {
        journey.seedReadyDraft()
        showJourney()
        openSeededDraft(DraftTab.Mail)
        val letter = journey.draft.lettersList.first { it.channel.name == "LETTER_CHANNEL_EMAIL" }
        waitForText(letter.subject)

        // 票 #110：改字是連網送出。按下立刻變，畫面先把一段一個區塊畫出來；
        // 雲端收下才寫回本機，段落切法與原本一致（不把空行拆成另一段）。
        val body = letter.paragraphsList.joinToString("\n\n") { it.text }
        presenterState.value.editLetter(letter.letterId, LetterField.LETTER_FIELD_BODY, body)
        compose.waitForIdle()
        val shown = presenterState.value.ui.value.draft!!.letters.first { it.id == letter.letterId }
        assertEquals("按下就要一段一個區塊", letter.paragraphsCount, shown.paragraphs.size)
        assertTrue(shown.paragraphs.none { it.text.isBlank() })

        journey.clock.now += com.toptomcruise.missy.v2.data.draft.UndoWindow.WINDOW_MS
        runBlocking { journey.repository.flushOnlineLetterActions() }
        val stored = journey.vault.letter(letter.letterId)!!
        assertEquals(letter.paragraphsCount, stored.paragraphsCount)
        assertTrue(stored.paragraphsList.none { it.text.isBlank() })
    }

    @Test
    fun sourceTimecodeOpensTheMatchingTranscriptLine() {
        journey.seedReadyDraft()
        showJourney()
        openSeededDraft()
        waitForText("客戶痛點明確")

        val line = journey.lines().first { it.startMs == 7_230L }.text
        compose.onNode(hasText("00:07") and hasClickAction()).performScrollTo().performClick()
        waitForText(line)
        waitForText("這句是 講者 1 說的")
    }

    @Test
    fun transcriptTimecodeOpensTheSameSourcePanel() {
        journey.seedReadyDraft()
        showJourney()
        openSeededDraft(DraftTab.Transcript)
        val line = journey.lines().first { it.startMs == 7_230L }
        waitForText(line.text)

        compose.onNode(hasText(T1Format.timecode(line.startMs)) and hasClickAction()).performScrollTo().performClick()
        waitForText("這句是 講者 1 說的")
        waitForText("播放")
    }

    @Test
    fun secondSegmentSourcePanelUsesSegmentStartForPlaybackOffset() {
        journey.seedReadyDraft()
        val (lineStart, digest) = journey.addSecondSegment("第二段錄音裡的一句話。")
        showJourney()
        presenterState.value.openDraftById(journey.draft.draftId, DraftTab.Transcript)
        waitForText("第二段錄音裡的一句話。")

        val line = presenterState.value.ui.value.transcript?.lines?.firstOrNull { it.startMs == lineStart }
            ?: error("第二段逐字稿沒有載入")
        val ref = line.sourceRef ?: error("第二段逐字稿沒有來源座標")
        assertEquals(digest, ref.localDigest)
        val source = presenterState.value.source(
            SourceTargetView(
                recordingId = ref.recordingId,
                startMs = ref.startMs,
                endMs = ref.endMs,
                digest = ref.localDigest,
                excerpt = ref.excerpt,
                deviceId = ref.deviceId,
            ),
        ) ?: error("來源面板沒有回傳")
        assertEquals(123_000L, source.audioStartMs)
        assertEquals(150_000L, source.audioEndMs)
        assertTrue(source.audioPath != null)
    }

    @Test
    fun playingSourceChangesButtonToStop() {
        journey.seedReadyDraft()
        showJourney()
        openSeededDraft()
        waitForText("客戶痛點明確")

        val lineRef = presenterState.value.ui.value.transcript?.lines?.first { it.startMs == 7_230L }?.sourceRef
            ?: error("逐字稿沒有來源座標")
        val source = presenterState.value.source(
            SourceTargetView(
                recordingId = lineRef.recordingId,
                startMs = lineRef.startMs,
                endMs = lineRef.endMs,
                digest = lineRef.localDigest,
                excerpt = lineRef.excerpt,
                deviceId = lineRef.deviceId,
            ),
        ) ?: error("來源面板沒有回傳")
        ShadowMediaPlayer.addMediaInfo(
            DataSource.toDataSource(source.audioPath ?: error("沒有音檔")),
            ShadowMediaPlayer.MediaInfo(120_000, 0),
        )

        compose.onNode(hasText("00:07") and hasClickAction()).performScrollTo().performClick()
        waitForText("播放")
        compose.onNode(hasText("播放") and hasClickAction()).performClick()
        compose.waitForIdle()
        waitForText("停止")
        assertTrue("播放狀態沒有進到 presenter", presenterState.value.ui.value.playback?.playing == true)
        val media = presenterState.value.activePlayerForTest() ?: error("沒有播放器")
        shadowOf(media).setCurrentPosition(source.audioStartMs.toInt() + 3_000)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400))
        assertTrue(
            "進度沒有跟著播放位置走：${presenterState.value.ui.value.playback}",
            (presenterState.value.ui.value.playback?.positionMs ?: 0) >= 3_000,
        )

        compose.onNode(hasText("停止") and hasClickAction()).performClick()
        compose.waitForIdle()
        waitForText("播放")
    }

    @Test
    fun todoEditorQuoteTimecodeOpensSourcePanel() {
        journey.seedReadyDraft()
        showJourney()
        openSeededDraft(DraftTab.Todo)
        val first = journey.draft.todosList[0]
        waitForText(first.text)

        compose.onNodeWithTag("todo-open:${first.todoId}").performScrollTo().performClick()
        compose.waitUntilAtLeastOneExists(hasTestTag("todo-quote"), 5_000)
        compose.onNode(hasAnyAncestor(hasTestTag("todo-quote")) and hasClickAction()).performScrollTo().performClick()
        waitForText("播放")
        waitForText("這句是 講者")
    }

    @Test
    fun pendingEditKeepsLastTextOffline() {
        journey.seedReadyDraft()
        showJourney()
        openSeededDraft()
        waitForText("客戶痛點明確")
        journey.network.setOnline(false)
        val pending = journey.draft.pendingList.first { it.questionKey == "launch_deadline" }
        val send = "pending-action:TEXT:${pending.pendingId}"

        compose.onNodeWithTag("pending-open:${pending.pendingId}").performScrollTo().performClick()
        compose.waitUntilAtLeastOneExists(hasSetTextAction(), 5_000)
        compose.onNode(hasSetTextAction()).performTextReplacement("王副總核准")
        // 沒網路：送不出去（按鈕灰的），打的字留著，也不進佇列。
        compose.awaitDisabled(send)
        waitForText("王副總核准")
        assertTrue(journey.vault.legacyWrites().isEmpty())

        // 連回來才亮：同一個入口送出去，畫面立刻換成打的字。
        journey.network.setOnline(true)
        compose.awaitEnabled(send)
        compose.onNodeWithTag(send).performClick()
        waitForText("王副總核准")
        journey.flushMutations()
        compose.waitForIdle()
        assertEquals("王副總核准", journey.sentPendingAnswers().last().text)
        assertEquals("王副總核准", journey.vault.pendingRow(pending.pendingId)?.local_answer)

        // 已補的一句還能改：再開一次輸入框，改成另一句一樣送得出去。
        compose.onNode(hasText("改這筆") and hasClickAction()).performScrollTo().performClick()
        compose.waitUntilAtLeastOneExists(hasSetTextAction(), 5_000)
        compose.onNode(hasSetTextAction()).performTextReplacement("總經理核准")
        compose.awaitEnabled(send)
        // 打了字之後鍵盤還開著，座標點擊會落在鍵盤上：直接叫畫面給出的同一個語意動作。
        compose.onNodeWithTag(send).performSemanticsAction(SemanticsActions.OnClick)
        journey.flushMutations()
        compose.waitForIdle()
        assertEquals("總經理核准", journey.sentPendingAnswers().last().text)
        assertEquals("總經理核准", journey.vault.pendingRow(pending.pendingId)?.local_answer)
    }

    @Test
    fun silentRecordingSaysSoAndOffersNoRetryOrTranscript() {
        val recordingId = journey.seedSilentRecording()
        showJourney()
        presenterState.value.openProcessing(recordingId)

        waitForText("這段錄音沒有聽到說話")
        compose.onAllNodes(hasText("再試一次") and hasClickAction()).assertCountEquals(0)
        compose.onAllNodes(hasText("看逐字稿") and hasClickAction()).assertCountEquals(0)
        compose.onAllNodes(hasText("看已轉好的逐字稿") and hasClickAction()).assertCountEquals(0)
        compose.onAllNodes(hasText("已存好")).assertCountEquals(0)
        compose.onAllNodes(hasText("轉完才開始")).assertCountEquals(0)
        compose.onAllNodes(hasText("等逐字稿")).assertCountEquals(0)
        val waiting = SemanticsMatcher("等待中") { node ->
            node.config.getOrNull(SemanticsProperties.ContentDescription)?.any { it.contains("等待中") } == true
        }
        compose.onAllNodes(waiting).assertCountEquals(0)

        presenterState.value.openTranscript(recordingId)
        waitForText("這段錄音沒有聽到說話")
        compose.onAllNodes(hasText("逐字稿還在轉")).assertCountEquals(0)
    }

    @Test
    fun silentRecordingHomeRowAndInnerDeleteWithUndoAgainstRealData() {
        val recordingId = journey.seedSilentRecording(durationMs = 48 * 60_000L + 12_000L)
        val audio = journey.silentAudioFile()
        showJourney()
        waitForText("沒有聲音的錄音")
        waitForText("48 分 12 秒")
        compose.longPressCard("silent-recording-menu:$recordingId")
        compose.clickCardMenuItem("刪除")
        waitForText("已刪除這筆錄音")
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasTestTag("silent-recording:$recordingId")).fetchSemanticsNodes().isEmpty()
        }
        assertTrue("4 秒內原音還在", audio.isFile)

        compose.onNode(hasText("復原") and hasClickAction()).performClick()
        waitForText("已復原這筆錄音")
        compose.waitUntilAtLeastOneExists(hasTestTag("silent-recording:$recordingId"), 5_000)
        assertTrue("復原後原音還在", audio.isFile)

        compose.onNodeWithTag("silent-recording:$recordingId").performScrollTo().performClick()
        waitForText("這段錄音沒有聽到說話")
        waitForText("48 分 12 秒")
        compose.onAllNodes(hasText("轉完才開始")).assertCountEquals(0)
        compose.onAllNodes(hasText("等逐字稿")).assertCountEquals(0)
        compose.openTopBarMenu()
        compose.clickCardMenuItem("刪除")
        waitForText("已刪除這筆錄音")
        assertEquals(T1Screen.Home, presenterState.value.ui.value.screen)
    }

    /** 票 #323：轉完字、草稿還沒好時還不知道哪些是客戶原話，只留「看逐字稿」入口。 */
    @Test
    fun draftingProcessingPageClaimsNoCustomerQuotesAndStillOpensTheTranscript() {
        journey.seedReadyDraft(saveDraft = false)
        journey.vault.putProcessing(journey.draft.recordingId, ProcessingCoordinator.PHASE_DRAFTING, "")
        showJourney()
        presenterState.value.openProcessing(journey.draft.recordingId)
        waitForPresenter { !it.transcript?.lines.isNullOrEmpty() && it.processing != null }

        compose.onAllNodes(hasText("客戶原話")).assertCountEquals(0)
        compose.onNode(hasText("看逐字稿") and hasClickAction()).performScrollTo().performClick()
        waitForText(journey.lines().first().text)
    }

    @Test
    fun offlineWhileWaitingSaysSoAndUpdatesWhenNetworkReturns() {
        val recordingId = journey.seedWaitingRecording()
        journey.network.setOnline(false)
        showJourney()

        waitForText("等網路中")
        compose.onAllNodes(hasText("看已轉好的逐字稿") and hasClickAction()).assertCountEquals(0)

        journey.network.setOnline(true)
        waitForText("正在轉逐字稿")

        presenterState.value.openProcessing(recordingId)
        waitForText("正在轉逐字稿")
        journey.network.setOnline(false)
        waitForText("等網路中")

        presenterState.value.backHome()
        waitForText("等網路中")
    }

    @Test
    fun pendingAnswerSurvivesPresenterRebuild() {
        journey.seedReadyDraft()
        showJourney()
        openSeededDraft()
        waitForText("客戶痛點明確")

        val pending = journey.draft.pendingList.first { it.questionKey == "launch_deadline" }
        compose.onNodeWithTag("pending-open:${pending.pendingId}").performScrollTo().performClick()
        waitForText("確認無誤")
        compose.onAllNodes(hasText("確認無誤") and hasClickAction())[0].performScrollTo().performClick()
        waitForText("你確認的句子")

        rebuildTo(DraftTab.Summary)
        waitForText("你確認的句子")
    }

    @Test
    fun summaryConfirmShowsAndSendsTheSentenceOnScreen() {
        journey.seedReadyDraft()
        showJourney()
        openSeededDraft()
        waitForText("客戶痛點明確")

        val pending = journey.draft.pendingList.first { it.questionKey == "launch_deadline" }
        val statement = statementFor(pending.pendingId)

        compose.onNodeWithTag("pending-open:${pending.pendingId}").performScrollTo().performClick()
        // 卡片標題就是這一句：確認框不再重複顯示，句子仍在畫面上看得到。
        waitForText(statement)
        compose.onAllNodes(hasText("確認這句")).assertCountEquals(0)
        compose.onAllNodes(hasText("確認無誤") and hasClickAction())[0].performScrollTo().performClick()

        // 資料層還在等同步：不能先出現完成字樣，但要看得到正在送出。
        waitForText("正在送出")
        compose.onAllNodes(hasTextExact("已補")).assertCountEquals(0)

        journey.flushMutations()
        compose.waitForIdle()
        assertEquals("送出的就是畫面上那一句", statement, journey.sentPendingAnswers().last().text)
        waitForText("已補")
    }

    @Test
    fun meddicSwipeConfirmSendsTheSentenceOnScreen() {
        val pending = journey.draft.pendingList.first { it.questionKey == "launch_deadline" }
        val facetPoint = journey.draft.evidenceList.first { it.facetKey == "M" }.point
        val clearedSummary = journey.draft.summary.toBuilder().clearPoints().apply {
            journey.draft.summary.pointsList.forEach {
                addPoints(if (it.pendingId == pending.pendingId) it.toBuilder().clearPendingId().build() else it)
            }
        }
        journey.seedReadyDraft()
        journey.saveDraft(withFacetPending("M", pending.pendingId).toBuilder().setSummary(clearedSummary).build())
        showJourney()
        openSeededDraft(DraftTab.Summary)

        waitForText("12 間門市、8 萬會員")
        // 卡片標題已經寫了同一句，不重複「確認這句」，直接用右滑／自訂動作確認無誤。
        compose.onAllNodes(hasText("確認這句")).assertCountEquals(0)
        compose.onNode(hasCustomAction("確認無誤")).performCustomAccessibilityActionWithLabel("確認無誤")
        waitForText("正在送出")

        journey.flushMutations()
        compose.waitForIdle()
        assertEquals(facetPoint, journey.sentPendingAnswers().last().text)
    }

    @Test
    fun meddicFingerSwipeConfirmSendsTheSentenceOnScreen() {
        val pending = journey.draft.pendingList.first { it.questionKey == "launch_deadline" }
        val facetPoint = journey.draft.evidenceList.first { it.facetKey == "M" }.point
        val clearedSummary = journey.draft.summary.toBuilder().clearPoints().apply {
            journey.draft.summary.pointsList.forEach {
                addPoints(if (it.pendingId == pending.pendingId) it.toBuilder().clearPendingId().build() else it)
            }
        }
        journey.seedReadyDraft()
        journey.saveDraft(withFacetPending("M", pending.pendingId).toBuilder().setSummary(clearedSummary).build())
        showJourney()
        openSeededDraft(DraftTab.Summary)
        waitForText("12 間門市、8 萬會員")

        compose.swipeCard("pending-action-swipe:${pending.pendingId}", right = true)
        waitForText("正在送出")

        journey.flushMutations()
        compose.waitForIdle()
        assertEquals(facetPoint, journey.sentPendingAnswers().last().text)
    }

    @Test
    fun noConfirmableStatementHidesConfirmEverywhere() {
        journey.seedReadyDraft()
        journey.saveDraft(withoutStatements())
        showJourney()
        openSeededDraft()
        val pending = journey.draft.pendingList.first { it.questionKey == "launch_deadline" }

        compose.onNodeWithTag("pending-open:${pending.pendingId}").performScrollTo().performClick()
        compose.waitUntilAtLeastOneExists(hasSetTextAction(), 5_000)
        compose.onAllNodes(hasText("確認無誤") and hasClickAction()).assertCountEquals(0)
        compose.onAllNodes(hasText("補答") and hasClickAction()).assertCountEquals(0)
    }

    @Test
    fun pendingWithoutStatementOffersAnswerInputInsteadOfConfirm() {
        val pending = journey.draft.pendingList.first { it.questionKey == "launch_deadline" }
        val clearedSummary = journey.draft.summary.toBuilder().clearPoints().apply {
            journey.draft.summary.pointsList.forEach {
                addPoints(if (it.pendingId == pending.pendingId) it.toBuilder().clearPendingId().build() else it)
            }
        }
        journey.seedReadyDraft()
        journey.saveDraft(
            withFacetPending("M", pending.pendingId, FacetEvidenceStatus.FACET_EVIDENCE_STATUS_PENDING)
                .toBuilder().setSummary(clearedSummary).build()
                .withoutStatementFor(pending.pendingId),
        )
        showJourney()
        openSeededDraft(DraftTab.Summary)
        compose.waitUntilAtLeastOneExists(hasTestTag("pending-open:${pending.pendingId}"), 5_000)
        compose.onAllNodes(hasText("確認無誤") and hasClickAction()).assertCountEquals(0)

        compose.onNode(hasCustomAction("補答")).performCustomAccessibilityActionWithLabel("補答")
        compose.waitForIdle()
        compose.waitUntilAtLeastOneExists(hasSetTextAction(), 5_000)
        compose.onAllNodes(hasText("確認無誤") and hasClickAction()).assertCountEquals(0)
    }

    @Test
    fun legacyMeddicLinksAndNotificationsLandOnSummary() {
        journey.seedReadyDraft()
        val draftId = journey.draft.draftId
        showJourney()

        // 舊通知連到舊的 MEDDIC 分頁 -> 落在摘要，不顯示 MEDDIC 分頁。
        presenterState.value.openDraftFromNotification(draftId, DraftTab.Meddic)
        waitForText("客戶痛點明確")
        assertEquals(DraftTab.Summary, presenterState.value.ui.value.tab)
        compose.onAllNodes(hasTestTag("draft-tab:Meddic")).assertCountEquals(0)

        // 直接帶舊分頁參數、商機來源、對話出處、openDraftTab/setDraftTab 都落在摘要。
        presenterState.value.openDraftById(draftId, DraftTab.Meddic)
        compose.waitForIdle()
        assertEquals(DraftTab.Summary, presenterState.value.ui.value.tab)

        presenterState.value.openDraftTab(DraftTab.Meddic)
        compose.waitForIdle()
        assertEquals(DraftTab.Summary, presenterState.value.ui.value.tab)

        presenterState.value.setDraftTab(DraftTab.Meddic)
        compose.waitForIdle()
        assertEquals(DraftTab.Summary, presenterState.value.ui.value.tab)

        presenterState.value.openMeddicSource(draftId)
        compose.waitForIdle()
        assertEquals(DraftTab.Summary, presenterState.value.ui.value.tab)

        openChatOrigin(
            com.toptomcruise.missy.v2.ChatSource.newBuilder()
                .setKind(com.toptomcruise.missy.v2.ChatSourceKind.CHAT_SOURCE_KIND_MEDDIC)
                .setDraftId(draftId)
                .build(),
            presenterState.value,
        ) { _, _ -> }
        compose.waitForIdle()
        assertEquals(DraftTab.Summary, presenterState.value.ui.value.tab)
        compose.onAllNodes(hasTestTag("draft-tab:Meddic")).assertCountEquals(0)
    }

    @Test
    fun draftRemovesMeddicTabAndShowsConfirmedLineFromFrameworkData() {
        val quoteText = "我們今年預算抓八十萬左右"
        val sourceRef = com.toptomcruise.missy.v2.LocalSourceRef.newBuilder()
            .setRecordingId(journey.draft.recordingId)
            .setStartMs(258_000L)
            .setEndMs(266_000L)
            .setExcerpt(quoteText)
            .build()
        val customDraft = journey.draft.toBuilder()
            .setFramework(
                com.toptomcruise.missy.v2.MeddicFramework.newBuilder()
                    .setWorkspaceId(journey.draft.workspaceId)
                    .setFrameworkId("bant")
                    .setName("BANT")
                    .setVersion(1)
                    .addFacets(com.toptomcruise.missy.v2.MeddicFacet.newBuilder().setKey("B").setLabel("預算").setOrder(1))
                    .addFacets(com.toptomcruise.missy.v2.MeddicFacet.newBuilder().setKey("A").setLabel("權限").setOrder(2))
                    .addFacets(com.toptomcruise.missy.v2.MeddicFacet.newBuilder().setKey("N").setLabel("需求").setOrder(3))
                    .addFacets(com.toptomcruise.missy.v2.MeddicFacet.newBuilder().setKey("T").setLabel("時程").setOrder(4)),
            )
            .clearEvidence()
            .addEvidence(
                com.toptomcruise.missy.v2.FacetEvidence.newBuilder()
                    .setEvidenceId("ev_b")
                    .setDraftId(journey.draft.draftId)
                    .setFacetKey("B")
                    .setStatus(FacetEvidenceStatus.FACET_EVIDENCE_STATUS_EVIDENCE)
                    .setPoint("今年預算八十萬")
                    .addSourceRefs(sourceRef),
            )
            .addEvidence(
                com.toptomcruise.missy.v2.FacetEvidence.newBuilder()
                    .setEvidenceId("ev_a")
                    .setDraftId(journey.draft.draftId)
                    .setFacetKey("A")
                    .setStatus(FacetEvidenceStatus.FACET_EVIDENCE_STATUS_CONFIRMED)
                    .setPoint("總經理核准即可"),
            )
            .addEvidence(
                com.toptomcruise.missy.v2.FacetEvidence.newBuilder()
                    .setEvidenceId("ev_n")
                    .setDraftId(journey.draft.draftId)
                    .setFacetKey("N")
                    .setStatus(FacetEvidenceStatus.FACET_EVIDENCE_STATUS_UNSPECIFIED),
            )
            .addEvidence(
                com.toptomcruise.missy.v2.FacetEvidence.newBuilder()
                    .setEvidenceId("ev_t")
                    .setDraftId(journey.draft.draftId)
                    .setFacetKey("T")
                    .setStatus(FacetEvidenceStatus.FACET_EVIDENCE_STATUS_PENDING),
            )
            .build()
        journey.seedReadyDraft()
        journey.saveDraft(customDraft)
        showJourney()
        openSeededDraft()

        waitForText("客戶痛點明確")
        compose.onAllNodes(hasTestTag("draft-tab:Meddic")).assertCountEquals(0)
        compose.onAllNodes(hasText("MEDDIC")).assertCountEquals(0)

        // 預設收合，只顯示這場有確認的兩項（不含未談到的「需求」與待確認的「時程」）。
        compose.onNodeWithTag("draft-confirmed-facets").assertExists()
        val lineText = compose.onNodeWithTag("draft-confirmed-facets").fetchSemanticsNode()
            .config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString("") { it.text }.replace("\u2060", "")
        assertEquals("這場確認了：預算、權限", lineText)

        // 點開看架構名稱、內容、原話與時間碼。
        compose.onNodeWithTag("draft-confirmed-facets").performScrollTo().performClick()
        compose.waitForIdle()
        waitForText("BANT")
        waitForText("今年預算八十萬")
        waitForText("「$quoteText」")
        waitForText("04:18")
        waitForText("總經理核准即可")
        waitForText("已確認")

        // 實際點時間碼：來源面板打開並顯示原話（驗證時間碼不只是文字）。
        compose.onNode(
            hasText("04:18") and hasClickAction() and hasAnyAncestor(hasTestTag("draft-confirmed-facet:B")),
        ).performScrollTo().performClick()
        compose.waitForIdle()
        waitForText("來源 · 04:18")
        compose.onNode(hasText("關閉") or hasContentDescription("關閉")).performClick()
        compose.waitForIdle()

        // 再點一次收起。
        compose.onNodeWithTag("draft-confirmed-facets").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onAllNodes(hasText("今年預算八十萬")).assertCountEquals(0)
    }

    @Test
    fun draftWithNoConfirmedFacetsHidesConfirmedLine() {
        val emptyDraft = journey.draft.toBuilder()
            .clearEvidence()
            .addEvidence(
                com.toptomcruise.missy.v2.FacetEvidence.newBuilder()
                    .setEvidenceId("ev_empty")
                    .setDraftId(journey.draft.draftId)
                    .setFacetKey("M")
                    .setStatus(FacetEvidenceStatus.FACET_EVIDENCE_STATUS_UNSPECIFIED),
            )
            // 模型給了怪格式：狀態寫有依據但沒有內容也沒有原話，不應冒充確認了。
            .addEvidence(
                com.toptomcruise.missy.v2.FacetEvidence.newBuilder()
                    .setEvidenceId("ev_blank_ev")
                    .setDraftId(journey.draft.draftId)
                    .setFacetKey("E")
                    .setStatus(FacetEvidenceStatus.FACET_EVIDENCE_STATUS_EVIDENCE),
            )
            .addEvidence(
                com.toptomcruise.missy.v2.FacetEvidence.newBuilder()
                    .setEvidenceId("ev_pending")
                    .setDraftId(journey.draft.draftId)
                    .setFacetKey("C")
                    .setStatus(FacetEvidenceStatus.FACET_EVIDENCE_STATUS_PENDING),
            )
            .build()
        journey.seedReadyDraft()
        journey.saveDraft(emptyDraft)
        showJourney()
        openSeededDraft()

        waitForText("客戶痛點明確")
        compose.onAllNodes(hasTestTag("draft-confirmed-facets")).assertCountEquals(0)
        compose.onAllNodes(hasText("這場確認了")).assertCountEquals(0)
        compose.onAllNodes(hasText("這通確認了")).assertCountEquals(0)
        compose.onAllNodes(hasText("MEDDIC")).assertCountEquals(0)
    }

    @Test
    fun callDraftUsesCallPrefixForConfirmedFacetsLine() {
        val base = catalogUi(T1StateId.D2)
        val draft = base.draft!!
        val ui = base.copy(
            tab = DraftTab.Summary,
            draft = draft.copy(
                callDraft = true,
                callLabel = CallLabelView(title = "林經理", directionLabel = "來電"),
                framework = FrameworkView(
                    name = "SPIN",
                    facets = listOf(
                        FacetView("S", "現況", "現有三家分店", emptyList(), null, FacetEvidenceStatus.FACET_EVIDENCE_STATUS_CONFIRMED),
                        FacetView("P", "難點", "", emptyList(), null, FacetEvidenceStatus.FACET_EVIDENCE_STATUS_UNSPECIFIED),
                    ),
                ),
            ),
        )
        compose.setContent { MissyTheme { DraftScreen(ui, NoActions) } }
        compose.waitForIdle()
        val lineText = compose.onNodeWithTag("draft-confirmed-facets").fetchSemanticsNode()
            .config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString("") { it.text }.replace("\u2060", "")
        assertEquals("這通確認了：現況", lineText)
    }

    @Test
    fun remoteOnlyDraftHidesTranscriptTabAndConfirmedTimecodes() {
        val base = catalogUi(T1StateId.D2)
        val draft = base.draft!!
        val quoteText = "總部這邊只看 POS 匯出格式"
        val ui = base.copy(
            tab = DraftTab.Summary,
            draft = draft.copy(
                remoteOnly = true,
                framework = FrameworkView(
                    name = "MEDDIC",
                    facets = listOf(
                        FacetView(
                            "D1",
                            "決策標準",
                            "要能接現有 POS",
                            listOf("04:18"),
                            null,
                            FacetEvidenceStatus.FACET_EVIDENCE_STATUS_EVIDENCE,
                            sourceRefs = listOf(
                                com.toptomcruise.missy.v2.LocalSourceRef.newBuilder()
                                    .setRecordingId("rec_1")
                                    .setStartMs(258_000L)
                                    .setEndMs(266_000L)
                                    .setExcerpt(quoteText)
                                    .build(),
                            ),
                        ),
                    ),
                ),
            ),
        )
        compose.setContent { MissyTheme { DraftScreen(ui, NoActions) } }
        compose.waitForIdle()
        compose.onAllNodes(hasTestTag("draft-tab:Meddic")).assertCountEquals(0)
        compose.onAllNodes(hasTestTag("draft-tab:Transcript")).assertCountEquals(0)

        compose.onNodeWithTag("draft-confirmed-facets").performScrollTo().performClick()
        compose.waitForIdle()
        waitForText("「$quoteText」")
        compose.onAllNodes(hasText("04:18") and hasClickAction()).assertCountEquals(0)
    }

    @Test
    fun facetOnlyPendingIsStillAnswerableAndConfirmableOnSummary() {
        val pending = journey.draft.pendingList.first { it.questionKey == "launch_deadline" }
        val facetPoint = journey.draft.evidenceList.first { it.facetKey == "M" }.point
        val clearedSummary = journey.draft.summary.toBuilder().clearPoints().apply {
            journey.draft.summary.pointsList.forEach {
                addPoints(if (it.pendingId == pending.pendingId) it.toBuilder().clearPendingId().build() else it)
            }
        }
        val draft = withFacetPending("M", pending.pendingId, FacetEvidenceStatus.FACET_EVIDENCE_STATUS_EVIDENCE)
            .toBuilder()
            .setSummary(clearedSummary)
            .build()
        journey.seedReadyDraft()
        journey.saveDraft(draft)
        showJourney()
        openSeededDraft(DraftTab.Summary)

        // 只綁在診斷格上的待查：拿掉 MEDDIC 分頁後，摘要頁仍看得到、也能補答或右滑確認無誤。
        compose.waitUntilAtLeastOneExists(hasTestTag("pending-action-swipe:${pending.pendingId}"), 5_000)
        waitForText("量化指標")

        // 先試「補答」展開並確認能輸入，再收合。
        compose.onNodeWithTag("pending-open:${pending.pendingId}").performScrollTo().performClick()
        compose.waitUntilAtLeastOneExists(hasSetTextAction(), 5_000)
        compose.onNode(hasText("收合") or hasContentDescription("收合")).performClick()
        compose.waitForIdle()

        // 再用右滑／自訂動作「確認無誤」送出，並原地留著「正在送出」。
        compose.onNode(hasCustomAction("確認無誤")).performCustomAccessibilityActionWithLabel("確認無誤")
        waitForText("正在送出")

        journey.flushMutations()
        compose.waitForIdle()
        assertEquals(facetPoint, journey.sentPendingAnswers().last().text)
    }

    @Test
    fun facetOnlyCanCorrectNotDiscussedAfterCheckingTodo() {
        val id = journey.draft.pendingList.first { it.questionKey == "launch_deadline" }.pendingId
        val summary = journey.draft.summary.toBuilder().clearPoints()
        journey.draft.summary.pointsList.forEach {
            summary.addPoints(if (it.pendingId == id) it.toBuilder().clearPendingId().build() else it)
        }
        journey.seedReadyDraft()
        journey.saveDraft(withFacetPending("M", id).toBuilder().setSummary(summary).build())
        showJourney()
        openSeededDraft()
        waitForText("量化指標")
        compose.onNodeWithTag("pending-open:$id").performScrollTo().performClick()
        compose.onNodeWithTag("pending-action:NOT_DISCUSSED:$id").performScrollTo().performClick()
        waitForText("正在送出")
        journey.flushMutations()
        waitForText("這場沒談到")
        compose.onNode(hasText("改這筆") and hasClickAction()).assertExists()
        openTab("待辦")
        waitForText(journey.draft.todosList.first().text)
        openTab("摘要")
        waitForText("客戶痛點明確")
        if (compose.onAllNodes(hasTestTag("draft-confirmed-facets")).fetchSemanticsNodes().isNotEmpty()) {
            compose.onNodeWithTag("draft-confirmed-facets").performScrollTo().performClick()
            compose.waitForIdle()
        }
        compose.onNode(hasText("改這筆") and hasClickAction()).performScrollTo().performClick()
        compose.onNodeWithTag("pending-action:TEXT:$id").assertExists()

        // 重開同一份草稿後，已選「不用再問」的題目也仍能更正補答，且不會算進確認清單。
        val neverAskDraft = journey.draft.toBuilder()
            .setSummary(summary)
            .clearPending()
            .addAllPending(
                journey.draft.pendingList.map {
                    if (it.pendingId == id) it.toBuilder().setStatus(PendingStatus.PENDING_STATUS_NEVER_ASK_AGAIN).build() else it
                },
            )
            .clearEvidence()
            .addAllEvidence(
                journey.draft.evidenceList.map {
                    if (it.facetKey == "M") it.toBuilder().setPendingId(id).setStatus(FacetEvidenceStatus.FACET_EVIDENCE_STATUS_PENDING).build() else it
                },
            )
            .build()
        journey.saveDraft(neverAskDraft)
        rebuildTo(DraftTab.Summary)
        waitForText("不再問")
        // 已經處理過的不擋在重點前面。
        fun top(text: String) = compose.onNode(hasTextExact(text)).fetchSemanticsNode().positionInRoot.y
        assertTrue("已處理的待查應在重點下面", top("已處理的待查") > top("重點"))
        compose.onNode(hasText("改這筆") and hasClickAction()).performScrollTo().performClick()
        compose.onNodeWithTag("pending-action:TEXT:$id").assertExists()
    }

    @Test
    fun rejectedTodoReplyVersionConflictOnlyOffersRetryAndDiscard() {
        journey.seedReadyDraft()
        showJourney()
        openSeededDraft(DraftTab.Todo)
        val third = journey.draft.todosList[2]
        waitForText(third.text)

        compose.onNode(hasText("今天寄出") and hasClickAction()).performScrollTo().performClick()
        waitForText("等 Missy 確認期限")
        journey.api.conflictEveryThing = true
        journey.flushMutations()
        compose.waitForIdle()

        waitForText("這裡在別處改過")
        compose.onAllNodes(hasText("畫面已換成最新的")).assertCountEquals(0)
        waitForText("放棄就換成最新的")
        waitForText("放棄修改")
        compose.onAllNodes(hasText("再送一次") and hasClickAction()).assertCountEquals(1)
        compose.onAllNodes(hasText("已依你的回覆改期限")).assertCountEquals(0)
        // 版本衝突算停住：輸入框先收起，只能重試或放棄，避免又排一筆送不出去的回覆。
        compose.onAllNodes(hasSetTextAction()).assertCountEquals(0)

        // 停住時資料層再排一筆新回覆：連網版沒有佇列列，新的回覆就是新的一筆，
        // 不會越過停住的那一筆偷跑出去的前提已經不成立（一次只有一筆在路上）。
        assertEquals(1, journey.sentTodoReplies().count { it.replyText == "今天寄出" })
        assertEquals("今天寄出", journey.sentTodoReplies().last().replyText)
        assertEquals(1, journey.sentTodoReplies().size)

        // 重開 App 後仍停住，輸入框仍收起。
        rebuildTo(DraftTab.Todo)
        waitForText("這裡在別處改過")
        compose.onAllNodes(hasSetTextAction()).assertCountEquals(0)

        // 放棄停住的舊回覆，卡片回到最新；之後才能重新回覆新日期。
        compose.onNode(hasText("放棄修改") and hasClickAction()).performScrollTo().performClick()
        compose.waitForIdle()
        compose.waitUntil(10_000) {
            compose.onAllNodes(hasText("再送一次") and hasClickAction()).fetchSemanticsNodes().isEmpty()
        }
        compose.onAllNodes(hasText("再送一次") and hasClickAction()).assertCountEquals(0)
        journey.api.conflictEveryThing = false
        journey.flushMutations()
        compose.waitForIdle()

        journey.editor.todoAction(
            third.todoId,
            com.toptomcruise.missy.v2.TodoActionKind.TODO_ACTION_KIND_REPLY,
            replyText = "下週三前",
        )
        journey.flushMutations()
        compose.waitForIdle()

        assertEquals("下週三前", journey.sentTodoReplies().last().replyText)
        assertEquals(1, journey.sentTodoReplies().count { it.replyText == "今天寄出" })
    }

    @Test
    fun addedTodoRejectedDiscardReturnsToUndecided() {
        journey.seedReadyDraft()
        showJourney()
        openSeededDraft(DraftTab.Todo)
        val first = journey.draft.todosList[0]
        waitForText(first.text)

        compose.onNode(cardActionMatcher(first.text, "加入待辦"))
            .performCustomAccessibilityActionWithLabel("加入待辦")
        waitForText("正在送出")
        journey.api.conflictEveryThing = true
        journey.flushMutations()
        compose.waitForIdle()

        waitForText("這裡在別處改過")
        waitForText("再送一次會用你的內容")
        waitForText("放棄就換成最新的")
        assertEquals(
            TodoState.TODO_STATE_ADDED,
            journey.vault.todo(first.todoId)?.state,
        )

        compose.onNode(hasText("放棄修改") and hasClickAction()).performScrollTo().performClick()
        compose.waitForIdle()

        // 放棄之後要補拉雲端內容才換回未決定；那趟補拉是背景協程（IO），
        // 只等 compose idle 會在慢的機器上搶在補拉前面斷言（CI 曾紅成 ADDED）。
        compose.waitUntil(10_000) {
            journey.vault.todo(first.todoId)?.state == TodoState.TODO_STATE_SUGGESTED
        }
        assertEquals(
            TodoState.TODO_STATE_SUGGESTED,
            journey.vault.todo(first.todoId)?.state,
        )
        waitForText("加入待辦")
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasText("這裡在別處改過")).fetchSemanticsNodes().isEmpty()
        }
        compose.onAllNodes(hasText("這裡在別處改過")).assertCountEquals(0)
    }

    // ---------------------------------------------------------------- 有被拒列的卡片

    /** 被拒絕的改期限只是停下來，不該讓稍後／移除變成按了沒反應的死按鈕。 */
    @Test
    fun rejectedTodoReplyDoesNotBlockSnoozeOrUndoOnTheCard() {
        journey.seedReadyDraft()
        val first = journey.draft.todosList[0]
        journey.api.replyReject = ApiException("bad_request", 400, "看不出回覆裡的期限")
        journey.editor.todoAction(
            first.todoId,
            TodoActionKind.TODO_ACTION_KIND_REPLY,
            replyText = "盡快",
        )
        journey.flushMutations()
        showJourney()
        openSeededDraft(DraftTab.Todo)
        waitForText(first.text)
        waitForText("沒有送出")
        assertTrue("連網送出不寫本機", journey.vault.legacyWritesForEntity(first.todoId).isEmpty())
        assertEquals("只有原本那一次送出", 1, journey.sentTodoReplies().size)

        compose.onAllNodes(hasCustomAction("稍後"))[0].performCustomAccessibilityActionWithLabel("稍後")
        compose.waitUntilAtLeastOneExists(hasText("已移到稍後"), 5_000)
        assertTrue("稍後要真的記在資料層", journey.repository.hasPendingOnlineTodo(first.todoId))
        assertEquals("被拒的回覆還在，但不該多送一筆", 1, journey.sentTodoReplies().size)

        compose.onNode(hasText("復原") and hasClickAction()).performClick()
        waitForText(first.text)
        assertEquals(
            "復原只退回這一步：被拒的那一筆回覆還在",
            TodoActionKind.TODO_ACTION_KIND_REPLY,
            journey.editor.onlineTodoAction(first.todoId)?.kind,
        )
        assertTrue("4 秒內復原就什麼都不送", journey.sentTodoActions().none { it.kind != TodoActionKind.TODO_ACTION_KIND_REPLY })
    }

    @Test
    fun rejectedTodoReplyDoesNotBlockRemoveOnTheCard() {
        journey.seedReadyDraft()
        val first = journey.draft.todosList[0]
        journey.api.replyReject = ApiException("bad_request", 400, "看不出回覆裡的期限")
        journey.editor.todoAction(
            first.todoId,
            TodoActionKind.TODO_ACTION_KIND_REPLY,
            replyText = "盡快",
        )
        journey.flushMutations()
        showJourney()
        openSeededDraft(DraftTab.Todo)
        waitForText(first.text)
        waitForText("沒有送出")

        compose.longPressCard(todoCard(first.todoId))
        compose.clickCardMenuItem("移除")
        waitForText("已移除這張待辦卡")
        assertTrue(
            "畫面說已移除，資料層就要真的有這一筆",
            journey.repository.hasPendingOnlineTodo(first.todoId),
        )
        assertTrue("連網送出不寫本機", journey.vault.legacyWritesForEntity(first.todoId).isEmpty())

        compose.onNode(hasText("復原") and hasClickAction()).performClick()
        waitForText(first.text)
        assertEquals(
            "復原只退回這一步：被拒的那一筆回覆還在",
            TodoActionKind.TODO_ACTION_KIND_REPLY,
            journey.editor.onlineTodoAction(first.todoId)?.kind,
        )
        assertTrue("4 秒內復原就什麼都不送", journey.sentTodoActions().none { it.kind != TodoActionKind.TODO_ACTION_KIND_REPLY })
    }

    @Test
    fun removeWithoutNetworkDoesNotClaimRemoved() {
        journey.seedReadyDraft()
        val first = journey.draft.todosList[0]
        showJourney()
        openSeededDraft(DraftTab.Todo)
        waitForText(first.text)
        journey.network.setOnline(false)
        compose.waitUntil(5_000) { !presenterState.value.ui.value.sync.online }

        compose.longPressCard(todoCard(first.todoId))
        compose.onNodeWithTag("card-menu-item:移除").assertIsNotEnabled().performClick()
        compose.waitForIdle()
        compose.dismissCardMenu()

        compose.onAllNodes(hasText("已移除這張待辦卡")).assertCountEquals(0)
        assertFalse(journey.repository.hasPendingOnlineTodo(first.todoId))
        assertTrue("沒網路不能寫任何佇列", journey.vault.legacyWritesForEntity(first.todoId).isEmpty())
        waitForText(first.text)
    }

    @Test
    fun pendingTodoReplyDisablesTheStateActionsUntilItSettles() {
        journey.seedReadyDraft()
        val first = journey.draft.todosList[0]
        journey.editor.todoAction(
            first.todoId,
            TodoActionKind.TODO_ACTION_KIND_REPLY,
            replyText = "盡快",
        )
        showJourney()
        openSeededDraft(DraftTab.Todo)
        waitForText(first.text)
        waitForText("正在送出")

        // 第一張卡就是有回覆在等的那張：稍後／移除變灰，加入待辦照常。
        compose.assertCardActionUnavailable(todoCard(first.todoId), "稍後")
        compose.assertCardActionUnavailable(todoCard(first.todoId), "移除")
        val second = journey.draft.todosList[1]
        assertTrue("別張卡的加入待辦照舊做得到", "加入待辦" in compose.cardActions(todoCard(second.todoId)))
        assertTrue(journey.sentTodoActions().isEmpty())
    }

    /**
     * PR #93 第二輪：稍後送成功後，那一張卡就照資料層的狀態收起來，
     * 同一顆「稍後」不會還留在畫面上可按（也不會有殘留的同步列）。
     */
    @Test
    fun snoozeAfterRejectedReplyDisablesOnlyTheSnoozeButton() {
        val first = seedRejectedReplyCard()
        pressCardStateAction("稍後", "已移到稍後")
        settleAfterOnlineAction(first.todoId, TodoState.TODO_STATE_SNOOZED)

        compose.waitUntil(5_000) { compose.onAllNodes(hasText(first.text)).fetchSemanticsNodes().isEmpty() }
        assertFalse("收起來就不會再有這一張可以按", journey.repository.hasPendingOnlineTodo(first.todoId))
        assertTrue("送成功後不留任何本機列", journey.vault.legacyWrites().isEmpty())
    }

    /**
     * PR #93 第二輪：同上，移除送成功後「移除」不會還亮著可按；卡片收起來、資料層是移除狀態。
     */
    @Test
    fun removeAfterRejectedReplyDisablesOnlyTheRemoveButton() {
        val first = seedRejectedReplyCard()
        pressCardStateAction("移除", "已移除這張待辦卡")
        settleAfterOnlineAction(first.todoId, TodoState.TODO_STATE_DISMISSED)

        compose.waitUntil(5_000) { compose.onAllNodes(hasText(first.text)).fetchSemanticsNodes().isEmpty() }
        assertFalse("收起來就不會再有這一張可以按", journey.repository.hasPendingOnlineTodo(first.todoId))
        assertTrue("送成功後不留任何本機列", journey.vault.legacyWrites().isEmpty())
    }

    /**
     * 連網回覆被拒（雲端讀不懂那一天）：真的送一次、雲端回 4xx，
     * 卡片停在等重試，打的字還在，不寫本機也不進佇列。
     * 4xx 要改字才送得出去，所以只給「放棄修改」。
     */
    private fun seedRejectedReplyCard(): TodoCard {
        journey.seedReadyDraft()
        val first = journey.draft.todosList[0]
        journey.api.replyReject = ApiException("bad_request", 400, "看不出回覆裡的期限")
        journey.editor.todoAction(
            first.todoId,
            TodoActionKind.TODO_ACTION_KIND_REPLY,
            replyText = "盡快",
        )
        journey.flushMutations()
        showJourney()
        openSeededDraft(DraftTab.Todo)
        waitForText(first.text)
        waitForText("沒有送出")
        assertTrue("連網送出不寫本機", journey.vault.legacyWrites().isEmpty())
        return first
    }

    private fun pressCardStateAction(label: String, toast: String) {
        // 「稍後」是左滑（票 #372）；「移除」收進長按選單（票 #536），都走讀屏動作直接叫。
        compose.onAllNodes(hasCustomAction(label))[0].performCustomAccessibilityActionWithLabel(label)
        waitForText(toast)
    }

    /** 4 秒窗過了、送出成功：卡片停在成功後的狀態，沒有殘留的「正在送出」或「沒有送出」。 */
    private fun settleAfterOnlineAction(todoId: String, state: TodoState) {
        journey.clock.now += 5_000
        compose.mainClock.advanceTimeBy(5_200)
        journey.flushMutations()
        compose.waitUntil(5_000) {
            shadowOf(Looper.getMainLooper()).idle()
            journey.vault.todo(todoId)?.state == state &&
                todoSyncOf(todoId)?.state != MutationSyncStateUi.WAITING
        }
        repeat(10) {
            shadowOf(Looper.getMainLooper()).idle()
            compose.mainClock.advanceTimeBy(500)
            compose.waitForIdle()
            Thread.sleep(30)
        }
    }

    @Test
    fun todoAddWaitingDoesNotClaimReplyDueAndShowsOnlineText() {
        journey.seedReadyDraft()
        showJourney()
        openSeededDraft(DraftTab.Todo)
        val third = journey.draft.todosList[2]
        waitForText(third.text)
        waitForText("期限待確認")

        compose.onNode(cardActionMatcher(third.text, "加入待辦"))
            .performCustomAccessibilityActionWithLabel("加入待辦")
        waitForText("正在送出")
        compose.onAllNodes(hasText("等 Missy 確認期限")).assertCountEquals(0)
        waitForText("期限待確認")

        journey.network.setOnline(false)
        waitForText("還沒送出")
        compose.onAllNodes(hasText("等 Missy 確認期限")).assertCountEquals(0)
    }

    @Test
    fun todoDueOnlyChangesWhenRepositoryGivesTheNewDue() {
        journey.seedReadyDraft()
        showJourney()
        openSeededDraft(DraftTab.Todo)
        val third = journey.draft.todosList[2]
        waitForText(third.text)
        waitForText("期限待確認")

        compose.onNode(hasText("今天寄出") and hasClickAction()).performScrollTo().performClick()
        waitForText("等 Missy 確認期限")
        compose.onAllNodes(hasText("期限待確認")).assertCountEquals(0)

        journey.flushMutations()
        compose.waitForIdle()
        waitForText("期限待確認")

        val stored = journey.vault.todo(third.todoId)!!
        journey.vault.saveTodo(
            stored.toBuilder()
                .setDue(
                    stored.due.toBuilder()
                        .setState(TodoDueState.TODO_DUE_STATE_FIXED)
                        .setSource(TodoDueSource.TODO_DUE_SOURCE_AGENT_FROM_USER_REPLY)
                        .setDueDate("2026-12-18"),
                )
                .build(),
        )
        waitForText("12月18日（五）")
        waitForText("已依你的回覆改期限")
    }

    @Test
    fun snoozedTodoReturnsWhenRepositoryReopensIt() {
        journey.seedReadyDraft()
        showJourney()
        openSeededDraft(DraftTab.Todo)
        val second = journey.draft.todosList[1]
        waitForText(second.text)

        val snoozed = journey.vault.todo(second.todoId)!!.toBuilder()
            .setState(TodoState.TODO_STATE_SNOOZED)
            .setSnoozedUntil(
                com.google.protobuf.Timestamp.newBuilder()
                    .setSeconds((journey.clock.nowMs() / 1_000) + 3_600)
                    .build(),
            )
            .build()
        journey.vault.saveTodo(snoozed)
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasText(second.text)).fetchSemanticsNodes().isEmpty()
        }

        // 喚回時間到了，資料層把它放回待辦：卡片就回來。
        journey.vault.saveTodo(
            snoozed.toBuilder()
                .setState(TodoState.TODO_STATE_ADDED)
                .clearSnoozedUntil()
                .build(),
        )
        waitForText(second.text)
    }

    @Test
    fun todoAddSnoozeUndoSurvivePresenterRebuild() {
        journey.seedReadyDraft()
        showJourney()
        openSeededDraft(DraftTab.Todo)
        val first = journey.draft.todosList[0]
        val second = journey.draft.todosList[1]
        waitForText(first.text)

        compose.onNode(cardActionMatcher(first.text, "加入待辦"))
            .performCustomAccessibilityActionWithLabel("加入待辦")
        waitForText("已加入待辦")
        compose.onNode(cardActionMatcher(second.text, "稍後"))
            .performCustomAccessibilityActionWithLabel("稍後")
        waitForText("已移到稍後")
        compose.onNode(hasText("復原") and hasClickAction()).performClick()
        compose.waitForIdle()
        journey.flushMutations()
        compose.waitForIdle()

        assertTrue(
            "加入待辦沒有留在 Vault",
            journey.vault.todos(journey.draft.draftId).any { it.state == com.toptomcruise.missy.v2.TodoState.TODO_STATE_ADDED },
        )
        assertTrue(
            "復原後還有待辦停在稍後",
            journey.vault.todos(journey.draft.draftId).none { it.state == com.toptomcruise.missy.v2.TodoState.TODO_STATE_SNOOZED },
        )
        assertEquals(
            com.toptomcruise.missy.v2.TodoState.TODO_STATE_SUGGESTED,
            journey.vault.todo(second.todoId)?.state,
        )

        rebuildTo(DraftTab.Todo)
        waitForText("已加入待辦")
        waitForText(second.text)
    }

    @Test
    fun mailEditSurvivesPresenterRebuild() {
        journey.seedReadyDraft()
        showJourney()
        openSeededDraft(DraftTab.Mail)
        val letter = journey.draft.lettersList.first { it.channel.name == "LETTER_CHANNEL_EMAIL" }
        waitForText(letter.subject)

        compose.onAllNodes(hasText(letter.subject) and hasClickAction())[0].performScrollTo().performClick()
        compose.waitUntilAtLeastOneExists(hasSetTextAction(), 5_000)
        compose.onNode(hasSetTextAction()).performTextReplacement("更新後的會議後續")
        compose.onNode(hasText("完成") and hasClickAction()).performScrollTo().performClick()
        waitForText("更新後的會議後續")

        rebuildTo(DraftTab.Mail)
        waitForText("更新後的會議後續")
    }

    @Test
    fun transcriptCorrectionSurvivesPresenterRebuild() {
        journey.seedReadyDraft()
        showJourney()
        openSeededDraft(DraftTab.Transcript)
        val first = journey.lines().first().text
        waitForText(first)

        compose.onNode(hasText(first) and hasClickAction()).performScrollTo().performClick()
        compose.waitUntilAtLeastOneExists(hasSetTextAction(), 5_000)
        compose.onNode(hasSetTextAction()).performTextReplacement("這段逐字稿已經人工修正。")
        compose.onNode(hasText("完成") and hasClickAction()).performScrollTo().performClick()
        waitForText("這段逐字稿已經人工修正。")

        rebuildTo(DraftTab.Transcript)
        waitForText("這段逐字稿已經人工修正。")
    }

    @Test
    fun allFiveTabsHaveNoClippedOrOverlappingTextAt100Percent() {
        assertTabsAt(1f)
    }

    @Test
    fun allFiveTabsHaveNoClippedOrOverlappingTextAt130Percent() {
        assertTabsAt(1.3f)
    }

    // ---------------------------------------------------------------- 通知點进来的那一件待辦

    @Test
    fun notificationOpensOnlyThatTodoWithQuoteAndSource() {
        val seeded = journey.seedDueTodos()
        val first = seeded.todosList[0]
        val second = seeded.todosList[1]
        showJourney()

        presenterState.value.openTodoById(first.todoId)
        waitForDueScreen()
        waitForText("待辦")
        waitForText(first.text)
        compose.onAllNodes(hasText(second.text)).assertCountEquals(0)
        waitForText("今天到期")
        waitForText("原話")

        compose.onNodeWithTag("todo-open:${first.todoId}").performScrollTo().performClick()
        compose.waitUntilAtLeastOneExists(hasText(first.sourceRef.excerpt), 5_000)
        compose.onNode(hasText(T1Format.timecode(first.sourceRef.startMs)) and hasClickAction()).performClick()
        waitForText("播放")
        waitForText("這句是 講者 1 說的")

        compose.onNode(hasContentDescription("返回") and hasClickAction()).performClick()
        waitForText("會後草稿好了")
    }

    @Test
    fun twoNotificationsInARowLandOnTheSecondOne() {
        val seeded = journey.seedDueTodos()
        val first = seeded.todosList[0]
        val second = seeded.todosList[1]
        showJourney()

        presenterState.value.openTodoById(first.todoId)
        presenterState.value.openTodoById(second.todoId)
        waitForDueScreen()
        waitForText(second.text)
        compose.onAllNodes(hasText(first.text)).assertCountEquals(0)
        waitForText("今天到期")
    }

    @Test
    fun completingKeepsTheCardInPlaceAndUndoBringsItBack() {
        val seeded = journey.seedDueTodos()
        val todo = seeded.todosList[0]
        showJourney()
        presenterState.value.openTodoById(todo.todoId)
        waitForText(todo.text)
        waitForDueScreen()

        compose.swipeCard(DUE_CARD, right = true)
        waitForText("已完成")
        waitForText("這件不會再提醒。")
        // 票 #87：4 秒窗內只動畫面；本機卡片、佇列與雲端都還是原樣。
        assertEquals(TodoState.TODO_STATE_ADDED, journey.vault.todo(todo.todoId)?.state)
        assertTrue(journey.vault.legacyWrites().isEmpty())
        assertTrue(journey.sentTodoActions().isEmpty())

        compose.onNode(hasText("復原") and hasClickAction()).performClick()
        waitForText(todo.text)
        // 原地換卡有 120ms 的舊卡淡出：等它收完再數，不然會數到正在淡出的已完成卡。
        waitForNoNode(hasText("已完成"))
        compose.onAllNodes(hasText("已完成")).assertCountEquals(0)
        assertEquals(TodoState.TODO_STATE_ADDED, journey.vault.todo(todo.todoId)?.state)
        assertTrue("4 秒內復原就什麼都不送", journey.vault.legacyWrites().isEmpty())
        assertTrue(journey.sentTodoActions().isEmpty())
    }

    @Test
    fun rightSwipeAlsoCompletes() {
        val seeded = journey.seedDueTodos()
        val todo = seeded.todosList[0]
        showJourney()
        presenterState.value.openTodoById(todo.todoId)
        waitForText(todo.text)
        waitForDueScreen()

        compose.onNode(hasCustomAction("完成")).performCustomAccessibilityActionWithLabel("完成")
        waitForText("已完成")
        // 畫面先變，雲端收下才寫本機。
        assertEquals(TodoState.TODO_STATE_ADDED, journey.vault.todo(todo.todoId)?.state)
        assertTrue(journey.vault.legacyWrites().isEmpty())

        journey.clock.now += 4_000
        compose.mainClock.advanceTimeBy(4_200)
        journey.flushMutations()
        compose.waitUntil(5_000) { journey.vault.todo(todo.todoId)?.state == TodoState.TODO_STATE_DONE }
        assertEquals(1, journey.sentTodoActions().count { it.kind == TodoActionKind.TODO_ACTION_KIND_COMPLETE })
    }

    @Test
    fun afterFourSecondsTheCompletionIsSent() {
        val seeded = journey.seedDueTodos()
        val todo = seeded.todosList[0]
        showJourney()
        presenterState.value.openTodoById(todo.todoId)
        waitForText(todo.text)
        waitForDueScreen()

        compose.swipeCard(DUE_CARD, right = true)
        waitForText("已完成")
        journey.clock.now += 4_000
        compose.mainClock.advanceTimeBy(4_200)
        journey.flushMutations()
        compose.waitUntil(5_000) {
            journey.sentTodoActions().any { it.mutation.entityId == todo.todoId && it.kind == TodoActionKind.TODO_ACTION_KIND_COMPLETE }
        }
        assertEquals(1, journey.sentTodoActions().count { it.kind == TodoActionKind.TODO_ACTION_KIND_COMPLETE })
        waitForText("已完成")
    }

    @Test
    fun completingOfflineIsNotAvailableAndSendsNothing() {
        val seeded = journey.seedDueTodos()
        val todo = seeded.todosList[0]
        showJourney()
        presenterState.value.openTodoById(todo.todoId)
        waitForText(todo.text)
        waitForDueScreen()
        journey.network.setOnline(false)
        compose.waitUntil(5_000) { !presenterState.value.ui.value.sync.online }

        // 票 #120：等畫面真的換成離線那一版再斷言；只等旗標會抓到還沒重組的舊畫面。
        compose.awaitCardAction(DUE_CARD, "完成", available = false)
        compose.awaitCardAction(DUE_CARD, "稍後", available = false)
        compose.awaitCardAction(DUE_CARD, "移除", available = false)

        // 沒網路：滑動與選單動作都停用、沒有說明文字，只有連線後才做得了。
        compose.assertCardActionUnavailable(DUE_CARD, "完成")
        compose.assertCardActionUnavailable(DUE_CARD, "稍後")
        compose.assertCardActionUnavailable(DUE_CARD, "移除")
        compose.onAllNodes(hasCustomAction("完成")).assertCountEquals(0)
        compose.onAllNodes(hasText("還沒送出")).assertCountEquals(0)
        assertEquals(TodoState.TODO_STATE_ADDED, journey.vault.todo(todo.todoId)?.state)
        assertTrue(journey.vault.legacyWrites().isEmpty())
        assertTrue(journey.sentTodoActions().isEmpty())

        journey.network.setOnline(true)
        compose.waitUntil(5_000) { presenterState.value.ui.value.sync.online }
        compose.awaitCardAction(DUE_CARD, "完成", available = true)
        compose.swipeCard(DUE_CARD, right = true)
        waitForText("已完成")
        journey.clock.now += 4_000
        compose.mainClock.advanceTimeBy(4_200)
        journey.flushMutations()
        compose.waitUntil(5_000) { journey.vault.todo(todo.todoId)?.state == TodoState.TODO_STATE_DONE }
    }

    @Test
    fun rejectedCompletionIsNotShownAsDoneAndCanBeRetried() {
        val seeded = journey.seedDueTodos()
        val todo = seeded.todosList[0]
        showJourney()
        presenterState.value.openTodoById(todo.todoId)
        waitForText(todo.text)
        waitForDueScreen()

        journey.api.conflictEveryThing = true
        compose.swipeCard(DUE_CARD, right = true)
        waitForText("已完成")
        journey.clock.now += 4_000
        compose.mainClock.advanceTimeBy(4_200)
        journey.flushMutations()

        // 完成被拒：卡片回到原本那張，只留重試圖示；雲端與本機都沒被改成完成。
        waitForNoNode(hasTextExact("已完成"))
        waitForText(todo.text)
        compose.waitUntilAtLeastOneExists(hasContentDescription("重試"), 5_000)
        assertEquals(TodoState.TODO_STATE_ADDED, journey.vault.todo(todo.todoId)?.state)
        assertTrue(journey.vault.legacyWrites().isEmpty())
        val id = journey.sentTodoActions().single().mutation.clientMutationId

        // 草稿頁的同一張卡也說同一件事：只剩重試圖示。
        presenterState.value.openDraftById(seeded.draftId, DraftTab.Todo)
        compose.waitUntilAtLeastOneExists(hasContentDescription("重試"), 5_000)
        presenterState.value.openTodoById(todo.todoId)
        waitForText(todo.text)

        // 同一個 id 再送仍被雲端拒絕：這次收掉重試圖示，卡片回到雲端內容。
        compose.onNode(hasContentDescription("重試")).performClick()
        waitForNoNode(hasContentDescription("重試"))
        assertEquals(2, journey.sentTodoActions().count { it.mutation.clientMutationId == id })
        assertEquals(TodoState.TODO_STATE_ADDED, journey.vault.todo(todo.todoId)?.state)
        assertTrue(journey.vault.legacyWrites().isEmpty())
    }

    @Test
    fun openingAnAlreadyCompletedTodoShowsTheDoneCard() {
        val seeded = journey.seedDueTodos()
        val todo = seeded.todosList[0]
        journey.vault.saveTodo(todo.toBuilder().setState(TodoState.TODO_STATE_DONE).build())
        showJourney()

        presenterState.value.openTodoById(todo.todoId)
        waitForDueScreen()
        waitForText("已完成")
        waitForText("這件不會再提醒。")
        waitForText(todo.text)
        assertEquals(0, compose.onAllNodes(hasTestTag("todo-open:${todo.todoId}")).fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().size)
    }

    @Test
    fun openingARemovedTodoSaysItWasRemoved() {
        val seeded = journey.seedDueTodos()
        val todo = seeded.todosList[0]
        journey.vault.saveTodo(todo.toBuilder().setState(TodoState.TODO_STATE_DISMISSED).build())
        showJourney()

        presenterState.value.openTodoById(todo.todoId)
        waitForDueScreen()
        waitForText("這件已移除")
    }

    @Test
    fun openingATodoThatMovedToAnotherDayShowsTheNewDate() {
        val seeded = journey.seedDueTodos()
        val todo = seeded.todosList[0]
        val tomorrow = journey.today().plusDays(1)
        journey.vault.saveTodo(
            todo.toBuilder()
                .setDue(todo.due.toBuilder().setDueDate(tomorrow.toString()))
                .build(),
        )
        showJourney()

        presenterState.value.openTodoById(todo.todoId)
        waitForDueScreen()
        waitForText(T1Format.date(tomorrow))
        compose.onAllNodes(hasText("今天到期")).assertCountEquals(0)
    }

    @Test
    fun titleWithoutQuoteCannotGrowAnEmptyPanel() {
        val seeded = journey.seedDueTodos(count = 1)
        val todo = seeded.todosList[0]
        journey.vault.saveTodo(
            todo.toBuilder().setSourceRef(todo.sourceRef.toBuilder().clearExcerpt()).build(),
        )
        showJourney()
        presenterState.value.openTodoById(todo.todoId)
        waitForText(todo.text)
        waitForDueScreen()
        waitForText("原話")

        // 沒有原話時不畫箭頭、不長空白面板；標題仍可點開編輯。
        compose.onAllNodes(hasTestTag("todo-quote-toggle:${todo.todoId}")).assertCountEquals(0)
        compose.onAllNodes(hasTestTag("due-quote")).assertCountEquals(0)
        compose.onNodeWithTag("todo-open:${todo.todoId}").performClick()
        compose.waitUntilAtLeastOneExists(hasSetTextAction(), 5_000)
    }

    @Test
    fun missingTodoFromAnotherDraftGoesBackHomeWithTheMessage() {
        journey.seedDueTodos()
        showJourney()
        presenterState.value.openDraftById(journey.draft.draftId, DraftTab.Summary)
        waitForText("客戶痛點明確")

        presenterState.value.openTodoById("todo_left_behind_by_another_account")
        waitForText("這件待辦暫時打不開")
        assertEquals(T1Screen.Home, presenterState.value.ui.value.screen)
    }

    @Test
    fun openingFromAnotherDraftLandsOnTheDueTodo() {
        val seeded = journey.seedDueTodos()
        val todo = seeded.todosList[0]
        showJourney()
        presenterState.value.openDraftById(journey.draft.draftId, DraftTab.Summary)
        waitForText("客戶痛點明確")

        presenterState.value.openTodoById(todo.todoId)
        waitForText(todo.text)
        waitForDueScreen()
        waitForText("今天到期")
        assertEquals(T1Screen.Due, presenterState.value.ui.value.screen)
    }

    @Test
    fun anotherBrokenTodoDoesNotStopThisOneFromOpening() {
        val seeded = journey.seedDueTodos()
        val todo = seeded.todosList[0]
        journey.vault.queries.insertTodoCard(
            todo_id = "todo_broken_sibling",
            draft_id = seeded.draftId,
            state = TodoState.TODO_STATE_ADDED.name,
            snoozed_until = null,
            revision = 1,
            payload_json = "{ not a todo",
        )
        showJourney()

        presenterState.value.openTodoById(todo.todoId)
        waitForText(todo.text)
        waitForDueScreen()
        waitForText("今天到期")
        assertEquals(T1Screen.Due, presenterState.value.ui.value.screen)
    }

    @Test
    fun missingTodoStaysOnHomeWithTheExistingMessage() {
        showJourney()
        presenterState.value.openTodoById("todo_left_behind_by_another_account")
        waitForText("這件待辦暫時打不開")
        assertEquals(T1Screen.Home, presenterState.value.ui.value.screen)
    }

    @Test
    fun doneCardLeadsToTheNextDueTodo() {
        val seeded = journey.seedDueTodos()
        val first = seeded.todosList[0]
        val second = seeded.todosList[1]
        showJourney()
        presenterState.value.openTodoById(first.todoId)
        waitForDueScreen()
        waitForText(first.text)

        compose.swipeCard(DUE_CARD, right = true)
        waitForText("還有 1 件今天到期")
        compose.onNodeWithTag("due-next").performClick()
        waitForText(second.text)
        compose.onAllNodes(hasTextExact(first.text)).assertCountEquals(0)
        waitForText("今天到期")
    }

    @Test
    fun stayingOnThePagePastMidnightRelabelsItAsYesterday() {
        val seeded = journey.seedDueTodos()
        val todo = seeded.todosList[0]
        showJourney()
        presenterState.value.openTodoById(todo.todoId)
        waitForDueScreen()
        waitForText("今天到期")

        journey.clock.now += 24 * 60 * 60_000L
        // 任何一筆本機待辦變動都會讓這一頁用同一個時鐘重算（正式路徑是 30 秒心跳）。
        journey.vault.saveTodo(todo)

        waitForText("昨天到期")
        compose.onAllNodes(hasText("昨天到期")).assertCountEquals(1)
        compose.onAllNodes(hasText("今天到期")).assertCountEquals(0)
    }

    @Test
    fun completionAndUndoShowBothCardsMidAnimation() {
        val seeded = journey.seedDueTodos()
        val todo = seeded.todosList[0]
        showJourney()
        presenterState.value.openTodoById(todo.todoId)
        waitForText(todo.text)
        waitForDueScreen()

        compose.mainClock.autoAdvance = false
        compose.swipeCard(DUE_CARD, right = true)
        // 等資料層送來新狀態；畫面一出現就停在過場的第一幀，才看得到兩張卡同時在。
        assertTrue("等不到已完成的卡", waitForDueFrame("due-card-done"))
        compose.mainClock.advanceTimeBy(80)
        assertTrue(
            "完成過場中途要看得到原本那張卡",
            compose.onAllNodes(hasTestTag("due-card-open")).fetchSemanticsNodes().isNotEmpty(),
        )
        assertTrue(
            "完成過場中途要看得到已完成那張卡",
            compose.onAllNodes(hasTestTag("due-card-done")).fetchSemanticsNodes().isNotEmpty(),
        )

        compose.mainClock.advanceTimeBy(400)
        compose.waitForIdle()
        compose.onAllNodes(hasTestTag("due-card-open")).assertCountEquals(0)

        // 復原也是原地換回：中途兩張都在，結束只剩原本那張。
        compose.onNode(hasText("復原") and hasClickAction()).performClick()
        assertTrue("等不到原本那張卡", waitForDueFrame("due-card-open"))
        compose.mainClock.advanceTimeBy(80)
        assertTrue(
            "復原過場中途要看得到已完成那張卡",
            compose.onAllNodes(hasTestTag("due-card-done")).fetchSemanticsNodes().isNotEmpty(),
        )
        compose.mainClock.advanceTimeBy(400)
        compose.waitForIdle()
        compose.onAllNodes(hasTestTag("due-card-done")).assertCountEquals(0)
        compose.mainClock.autoAdvance = true
    }

    // ---------------------------------------------------------------- 從提醒改期限

    /** 讓雲端照 [reply] 讀懂待辦回覆；回 null 代表讀不懂（4xx）。 */
    private fun seedDueEdit(reply: (String) -> String? = { journey.today().plusDays(9).toString() }): com.toptomcruise.missy.v2.TodoCard {
        journey.api.replyDue = reply
        return journey.seedDueTodos(count = 1).todosList[0]
    }

    private fun openDueFor(todo: com.toptomcruise.missy.v2.TodoCard) {
        presenterState.value.openTodoById(todo.todoId)
        waitForDueScreen()
        waitForText(todo.text)
        waitForText("今天到期")
    }

    private fun hasTag(tag: String): Boolean =
        compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()

    private fun hasAnyText(text: String): Boolean =
        compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun dueEditorGrowsInPlaceAndTheActionRowFoldsAwayMidAnimation() {
        val todo = seedDueEdit()
        showJourney()
        openDueFor(todo)

        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("due-change").performClick()
        assertTrue("等不到改期限區", waitForDueFrame("due-edit"))
        compose.mainClock.advanceTimeBy(80)
        assertTrue("展開中途要看得到改期限區", hasTag("due-edit"))
        compose.mainClock.advanceTimeBy(400)
        compose.waitForIdle()
        assertTrue("展開後右上角 ⋯ 先收起來", !hasTag("topbar-more"))
        compose.mainClock.autoAdvance = true

        // 星期四：明天就是這週五，只留一次；快捷日期都帶日期。
        waitForText("明天（12月19日）")
        waitForText("下週一（12月22日）")
        waitForText("下週五（12月26日）")
        waitForText("或自己打")
        assertTrue("空白不能送出", journey.vault.legacyWrites().isEmpty())

        // 快捷日期按了就直接送，送出的字就是按鈕上的日期。
        compose.onNode(hasText("明天（12月19日）") and hasClickAction()).performClick()
        waitForText("Missy 正在讀懂你說的期限")
        waitForText("你選的：明天（12月19日）")
    }

    @Test
    fun leftSwipeAlsoOpensTheDueEditor() {
        val todo = seedDueEdit()
        showJourney()
        openDueFor(todo)

        compose.onAllNodes(hasCustomAction("改期限"))[0].performCustomAccessibilityActionWithLabel("改期限")

        waitForText("或自己打")
        waitForText("明天（12月19日）")
    }

    @Test
    fun closingTheEditorFoldsItBackAndBringsTheActionRowBack() {
        val todo = seedDueEdit()
        showJourney()
        openDueFor(todo)
        compose.onNodeWithTag("due-change").performClick()
        waitForText("或自己打")

        compose.mainClock.autoAdvance = false
        compose.onNode(hasContentDescription("關閉") and hasClickAction()).performClick()
        assertTrue("等不到收合過場", waitForDueFrame("topbar-more"))
        compose.mainClock.advanceTimeBy(80)
        assertTrue("收合中途也要看得到改期限區", hasTag("due-edit"))
        compose.mainClock.advanceTimeBy(400)
        compose.waitForIdle()
        assertTrue("改期限區要收起", !hasTag("due-edit"))
        assertTrue("收合後右上角 ⋯ 要回來", hasTag("topbar-more"))
        compose.mainClock.autoAdvance = true
        assertTrue(journey.vault.legacyWrites().isEmpty())
    }

    @Test
    fun waitingHidesCompleteAndBothSwipes() {
        val todo = seedDueEdit()
        showJourney()
        openDueFor(todo)
        compose.onNodeWithTag("due-change").performClick()
        waitForText("或自己打")

        compose.onNode(hasSetTextAction()).performTextReplacement("下週三")
        compose.onNodeWithTag("todo-action:REPLY:due-send").performClick()

        waitForText("Missy 正在讀懂你說的期限")
        waitForText("你打的：下週三")
        // 雲端讀懂前不改本機期限。
        assertEquals(journey.today().toString(), journey.vault.todo(todo.todoId)!!.due.dueDate)
        // 一張卡同一時間只讓一筆改動在路上：等待時看不到完成、改期限，也滑不了。
        compose.onAllNodes(hasTestTag("due-change")).assertCountEquals(0)
        compose.onAllNodes(hasCustomAction("完成")).assertCountEquals(0)
        compose.onAllNodes(hasCustomAction("改期限")).assertCountEquals(0)
        assertNull("等待時不能再排完成", presenterState.value.todo(todo.todoId, TodoActionKind.TODO_ACTION_KIND_COMPLETE))
        // 連網送出（票 #108）：不進佇列，路上就是這一筆。
        assertEquals(
            com.toptomcruise.missy.v2.data.state.DueReplyState.Waiting("下週三"),
            journey.repository.dueReplyState(todo.todoId),
        )
        assertTrue(journey.vault.legacyWritesForEntity(todo.todoId).isEmpty())
    }

    @Test
    fun completionRejectedOnlyOffersToHandleTheCompletion() {
        val todo = seedDueEdit()
        showJourney()
        openDueFor(todo)
        journey.api.conflictEveryThing = true
        compose.swipeCard(DUE_CARD, right = true)
        waitForText("已完成")
        journey.clock.now += 4_000
        compose.mainClock.advanceTimeBy(4_200)
        journey.flushMutations()

        waitForNoNode(hasTextExact("已完成"))
        waitForText(todo.text)
        compose.waitUntilAtLeastOneExists(hasContentDescription("重試"), 5_000)
        // 完成被拒絕時只處理那一筆：不能另外打開改期限，左右滑也收起。
        compose.onAllNodes(hasTestTag("due-change")).assertCountEquals(0)
        compose.onAllNodes(hasCustomAction("改期限")).assertCountEquals(0)
        compose.onAllNodes(hasCustomAction("完成")).assertCountEquals(0)
        presenterState.value.openDueEdit()
        assertNull(presenterState.value.ui.value.dueEdit)
        assertTrue(journey.vault.legacyWrites().isEmpty())
    }

    @Test
    fun waitingSaysItWillSendWhenOnlineAfterLosingNetwork() {
        val todo = seedDueEdit()
        showJourney()
        openDueFor(todo)
        compose.onNodeWithTag("due-change").performClick()
        waitForText("或自己打")
        compose.onNode(hasSetTextAction()).performTextReplacement("下週三")
        compose.onNodeWithTag("todo-action:REPLY:due-send").performClick()
        waitForText("正在送出")

        journey.network.setOnline(false)
        compose.waitUntil(5_000) { !presenterState.value.ui.value.sync.online }

        waitForText("還沒送出")
        waitForText("你打的：下週三")

        journey.network.setOnline(true)
        compose.waitUntil(5_000) { presenterState.value.ui.value.sync.online }
        waitForText("正在送出")
    }

    @Test
    fun quotaRejectionUsesTheExistingWordingWithoutASecondRetry() {
        val todo = seedDueEdit()
        journey.api.replyReject = com.toptomcruise.missy.v2.data.net.ApiException("quota_exceeded", 429, "額度用完")
        showJourney()
        openDueFor(todo)
        compose.onNodeWithTag("due-change").performClick()
        waitForText("或自己打")
        compose.onNode(hasSetTextAction()).performTextReplacement("下週三")
        compose.onNodeWithTag("todo-action:REPLY:due-send").performClick()
        journey.flushMutations()

        waitForText("今天的用量到上限，明天再送。")
        waitForText("下週三")
        compose.onAllNodes(hasText("再送一次") and hasClickAction()).assertCountEquals(0)
        compose.onAllNodes(hasText("放棄修改") and hasClickAction()).assertCountEquals(0)
        assertEquals("期限不變", journey.today().toString(), journey.vault.todo(todo.todoId)!!.due.dueDate)
    }

    @Test
    fun otherRejectionUsesTheExistingWordingWithoutASecondRetry() {
        val todo = seedDueEdit()
        journey.api.replyReject = com.toptomcruise.missy.v2.data.net.ApiException("unexpected_4xx", 400, "其他拒絕")
        showJourney()
        openDueFor(todo)
        compose.onNodeWithTag("due-change").performClick()
        waitForText("或自己打")
        compose.onNode(hasSetTextAction()).performTextReplacement("下週三")
        compose.onNodeWithTag("todo-action:REPLY:due-send").performClick()
        journey.flushMutations()

        waitForText("送出沒有成功，改好後按送出再試一次，或放棄這次修改。")
        compose.onAllNodes(hasText("再送一次") and hasClickAction()).assertCountEquals(0)
        compose.onAllNodes(hasText("放棄修改") and hasClickAction()).assertCountEquals(0)
        assertEquals("期限不變", journey.today().toString(), journey.vault.todo(todo.todoId)!!.due.dueDate)
    }

    @Test
    fun theCloudReadingTheDateShowsChangedWithTheNextReminder() {
        val target = journey.today().plusDays(9)
        val todo = seedDueEdit { target.toString() }
        showJourney()
        openDueFor(todo)
        compose.onNodeWithTag("due-change").performClick()
        waitForText("或自己打")
        compose.onNode(hasSetTextAction()).performTextReplacement("下週三")
        compose.onNodeWithTag("todo-action:REPLY:due-send").performClick()
        waitForText("Missy 正在讀懂你說的期限")

        compose.mainClock.autoAdvance = false
        journey.flushMutations()
        assertTrue("等不到已改好", waitForDueFrame("due-changed"))
        compose.mainClock.advanceTimeBy(80)
        assertTrue("換成已改好中途也要看得到原本的期限", hasAnyText("今天到期"))
        assertTrue("換成已改好中途要看得到已改好", hasAnyText("已改好"))
        compose.mainClock.advanceTimeBy(400)
        compose.waitForIdle()
        compose.onAllNodes(hasText("今天到期")).assertCountEquals(0)
        compose.mainClock.autoAdvance = true

        waitForText("Missy 讀成 ${T1Format.date(target)}")
        waitForText("${T1Format.monthDay(target)}早上再提醒你一次。")
        assertTrue("改期限列與右上角 ⋯ 回來，可以再改一次", hasTag("due-change") && hasTag("topbar-more"))
        assertEquals(target.toString(), journey.vault.todo(todo.todoId)!!.due.dueDate)

        // 已改好後按改期限，是同一個位置重新打開編輯區。
        compose.onNodeWithTag("due-change").performClick()
        waitForText("或自己打")
    }

    @Test
    fun unreadableDateKeepsTheTextAndQuickDatesUntilItWorks() {
        val target = journey.today().plusDays(9)
        var cloudDate: String? = null
        val todo = seedDueEdit { cloudDate }
        showJourney()
        openDueFor(todo)
        compose.onNodeWithTag("due-change").performClick()
        waitForText("或自己打")
        compose.onNode(hasSetTextAction()).performTextReplacement("再看看")
        compose.onNodeWithTag("todo-action:REPLY:due-send").performClick()
        journey.flushMutations()

        waitForText("我還看不出是哪一天")
        waitForText("你打的字先留著，換個說法，或直接選一天。")
        waitForText("明天（12月19日）")
        compose.onAllNodes(hasText("放棄會丟掉")).assertCountEquals(0)
        assertEquals("期限不變", journey.today().toString(), journey.vault.todo(todo.todoId)!!.due.dueDate)

        // 打的字還在，改字再送就會成功。
        compose.onNode(hasSetTextAction()).performTextReplacement("下週五")
        cloudDate = target.toString()
        compose.onNodeWithTag("todo-action:REPLY:due-send").performClick()
        journey.flushMutations()

        waitForText("已改好")
        waitForText("Missy 讀成 ${T1Format.date(target)}")
        assertEquals(target.toString(), journey.vault.todo(todo.todoId)!!.due.dueDate)
    }

    @Test
    fun offlineSubmitKeepsTheTextAndSendsAfterReconnecting() {
        val todo = seedDueEdit()
        showJourney()
        openDueFor(todo)
        compose.onNodeWithTag("due-change").performClick()
        waitForText("或自己打")
        compose.onNode(hasSetTextAction()).performTextReplacement("下週三")
        journey.network.setOnline(false)
        // 等送出鈕自己變灰：它看的是到期卡的投影，比 sync.online 晚到。
        val send = hasTestTag("todo-action:REPLY:due-send")
        compose.waitUntil(5_000) { compose.onAllNodes(send and isNotEnabled()).fetchSemanticsNodes().isNotEmpty() }

        // 票 #108：沒網路時送出鈕變灰、字留在輸入框、不排待送。
        compose.onNodeWithTag("todo-action:REPLY:due-send").assertIsNotEnabled()
        assertEquals("下週三", presenterState.value.ui.value.dueEdit?.text)
        assertTrue("沒網路不排待送", journey.vault.legacyWrites().isEmpty())

        journey.network.setOnline(true)
        compose.waitUntil(5_000) { compose.onAllNodes(send and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("todo-action:REPLY:due-send").performClick()
        waitForText("Missy 正在讀懂你說的期限")
    }

    @Test
    fun leavingWhileWaitingOrRejectedComesBackToTheSameState() {
        val todo = seedDueEdit { null }
        showJourney()
        openDueFor(todo)
        compose.onNodeWithTag("due-change").performClick()
        waitForText("或自己打")
        compose.onNode(hasSetTextAction()).performTextReplacement("再看看")
        compose.onNodeWithTag("todo-action:REPLY:due-send").performClick()
        waitForText("Missy 正在讀懂你說的期限")

        presenterState.value.backHome()
        waitForText("會後草稿好了")
        presenterState.value.openTodoById(todo.todoId)
        waitForDueScreen()
        waitForText("Missy 正在讀懂你說的期限")
        waitForText("你打的：再看看")

        journey.flushMutations()
        waitForText("我還看不出是哪一天")

        presenterState.value.backHome()
        waitForText("會後草稿好了")
        presenterState.value.openTodoById(todo.todoId)
        waitForDueScreen()
        waitForText("我還看不出是哪一天")
        waitForText("再看看")
    }

    @Test
    fun reopeningAfterAChangeShowsTheNormalDueLabelAgain() {
        val target = journey.today().plusDays(9)
        val todo = seedDueEdit { target.toString() }
        showJourney()
        openDueFor(todo)
        compose.onNodeWithTag("due-change").performClick()
        waitForText("或自己打")
        compose.onNode(hasSetTextAction()).performTextReplacement("下週五")
        compose.onNodeWithTag("todo-action:REPLY:due-send").performClick()
        journey.flushMutations()
        waitForText("已改好")

        presenterState.value.backHome()
        waitForText("會後草稿好了")
        presenterState.value.openTodoById(todo.todoId)
        waitForDueScreen()

        waitForText(T1Format.date(target))
        compose.onAllNodes(hasText("已改好")).assertCountEquals(0)
    }

    // ---------------------------------------------------------------- 從提醒稍後與移除

    @Test
    fun snoozeCollapsesTheDueCardAndUndoBringsItBack() {
        val seeded = journey.seedDueTodos()
        val todo = seeded.todosList[0]
        showJourney()
        presenterState.value.openTodoById(todo.todoId)
        waitForDueScreen()
        waitForText(todo.text)
        waitForText("稍後")
        compose.awaitCardAction(DUE_CARD, "移除", available = true)

        compose.swipeCard(DUE_CARD, right = false)
        waitForText("已移到稍後")
        // 畫面立刻變；4 秒內本機卡片、佇列與雲端都還是原樣。
        assertEquals(TodoState.TODO_STATE_ADDED, journey.vault.todo(todo.todoId)?.state)
        assertTrue("票 #87 不再寫離線佇列", journey.vault.legacyWrites().isEmpty())
        assertTrue(journey.sentTodoActions().isEmpty())
        waitForNoNode(hasTestTag("due-card-open"))
        compose.onAllNodes(hasTestTag("due-change")).assertCountEquals(0)
        compose.onAllNodes(hasCustomAction("完成")).assertCountEquals(0)
        compose.onAllNodes(hasCustomAction("改期限")).assertCountEquals(0)

        compose.onNode(hasText("復原") and hasClickAction()).performClick()
        waitForText(todo.text)
        waitForNoNode(hasText("已移到稍後"))
        assertEquals(TodoState.TODO_STATE_ADDED, journey.vault.todo(todo.todoId)?.state)
        assertTrue("4 秒內復原就什麼都不送", journey.vault.legacyWrites().isEmpty())
        assertTrue(journey.sentTodoActions().isEmpty())
    }

    @Test
    fun removeCollapsesTheDueCardAndUndoBringsItBack() {
        val seeded = journey.seedDueTodos()
        val todo = seeded.todosList[0]
        showJourney()
        presenterState.value.openTodoById(todo.todoId)
        waitForDueScreen()
        waitForText(todo.text)

        compose.openTopBarMenu()
        compose.clickCardMenuItem("移除")
        waitForText("這件已移除")
        waitForText("這件不會再提醒。")
        assertEquals(TodoState.TODO_STATE_ADDED, journey.vault.todo(todo.todoId)?.state)
        assertTrue(journey.vault.legacyWrites().isEmpty())
        assertTrue(journey.sentTodoActions().isEmpty())
        waitForNoNode(hasTestTag("due-card-open"))
        compose.onAllNodes(hasTestTag("due-change")).assertCountEquals(0)
        compose.onAllNodes(hasCustomAction("完成")).assertCountEquals(0)
        compose.onAllNodes(hasCustomAction("改期限")).assertCountEquals(0)

        compose.onNode(hasText("復原") and hasClickAction()).performClick()
        waitForText(todo.text)
        waitForNoNode(hasText("這件已移除"))
        assertEquals(TodoState.TODO_STATE_ADDED, journey.vault.todo(todo.todoId)?.state)
        assertTrue("4 秒內復原就什麼都不送", journey.vault.legacyWrites().isEmpty())
        assertTrue(journey.sentTodoActions().isEmpty())
    }

    @Test
    fun choosingReasonAfterRemovingSendsItWithTheDelete() {
        val seeded = journey.seedDueTodos()
        val todo = seeded.todosList[0]
        showJourney()
        presenterState.value.openTodoById(todo.todoId)
        waitForDueScreen()
        waitForText(todo.text)

        compose.openTopBarMenu()
        compose.clickCardMenuItem("移除")
        waitForText("這件已移除")
        waitForText("以後別推這類")
        compose.onNode(hasText("以後別推這類") and hasClickAction()).performClick()
        waitForText("已記下原因：以後別推這類")
        // 點原因後還在 4 秒復原窗內，復原入口要留著。
        waitForText("復原")
        assertTrue(journey.sentTodoActions().isEmpty())
        assertEquals(TodoState.TODO_STATE_ADDED, journey.vault.todo(todo.todoId)?.state)

        journey.clock.now += 4_000
        compose.mainClock.advanceTimeBy(4_200)
        journey.flushMutations()
        compose.waitUntil(5_000) {
            journey.sentTodoActions().any {
                it.mutation.entityId == todo.todoId && it.kind == TodoActionKind.TODO_ACTION_KIND_REMOVE
            }
        }
        val sent = journey.sentTodoActions().single { it.kind == TodoActionKind.TODO_ACTION_KIND_REMOVE }
        assertEquals(SuppressionReason.SUPPRESSION_REASON_DONT_SUGGEST_THIS_KIND, sent.removalReason)
        assertEquals(1, journey.sentTodoActions().count { it.mutation.entityId == todo.todoId })
    }

    @Test
    fun removingWithoutChoosingReasonSendsNoReason() {
        val seeded = journey.seedDueTodos()
        val todo = seeded.todosList[0]
        showJourney()
        presenterState.value.openTodoById(todo.todoId)
        waitForDueScreen()
        waitForText(todo.text)

        compose.openTopBarMenu()
        compose.clickCardMenuItem("移除")
        waitForText("這件已移除")
        journey.clock.now += 4_000
        compose.mainClock.advanceTimeBy(4_200)
        journey.flushMutations()
        compose.waitUntil(5_000) {
            journey.sentTodoActions().any {
                it.mutation.entityId == todo.todoId && it.kind == TodoActionKind.TODO_ACTION_KIND_REMOVE
            }
        }
        val sent = journey.sentTodoActions().single()
        assertEquals(SuppressionReason.SUPPRESSION_REASON_UNSPECIFIED, sent.removalReason)
        assertEquals(1, journey.sentTodoActions().size)
    }

    @Test
    fun choosingReasonFromDraftCardSendsItWithTheDelete() {
        journey.seedReadyDraft()
        val first = journey.draft.todosList[0]
        showJourney()
        openSeededDraft(DraftTab.Todo)
        waitForText(first.text)

        compose.longPressCard(todoCard(first.todoId))
        compose.clickCardMenuItem("移除")
        waitForText("已移除這張待辦卡")
        waitForText("以後別推這類")
        compose.onNode(hasText("以後別推這類") and hasClickAction()).performClick()
        waitForText("已記下原因：以後別推這類")
        waitForText("復原")
        assertTrue(journey.sentTodoActions().isEmpty())

        journey.clock.now += 4_000
        compose.mainClock.advanceTimeBy(4_200)
        journey.flushMutations()
        compose.waitUntil(5_000) {
            journey.sentTodoActions().any {
                it.mutation.entityId == first.todoId && it.kind == TodoActionKind.TODO_ACTION_KIND_REMOVE
            }
        }
        val sent = journey.sentTodoActions().single { it.kind == TodoActionKind.TODO_ACTION_KIND_REMOVE }
        assertEquals(SuppressionReason.SUPPRESSION_REASON_DONT_SUGGEST_THIS_KIND, sent.removalReason)
    }

    @Test
    fun choosingReasonThenUndoingWithinFourSecondsSendsNothing() {
        journey.seedReadyDraft()
        val first = journey.draft.todosList[0]
        val originalState = first.state
        showJourney()
        openSeededDraft(DraftTab.Todo)
        waitForText(first.text)

        compose.longPressCard(todoCard(first.todoId))
        compose.clickCardMenuItem("移除")
        waitForText("以後別推這類")
        compose.onNode(hasText("以後別推這類") and hasClickAction()).performClick()
        waitForText("已記下原因：以後別推這類")
        assertTrue("原因還在等跟刪除一起送", journey.repository.hasPendingOnlineTodo(first.todoId))
        compose.onNode(hasText("復原") and hasClickAction()).performClick()
        waitForText(first.text)
        waitForNoNode(hasText("已移除這張待辦卡"))
        assertFalse("復原後刪除與原因都撤掉", journey.repository.hasPendingOnlineTodo(first.todoId))
        assertEquals(originalState, journey.vault.todo(first.todoId)?.state)
        assertTrue("4 秒內復原就什麼都不送", journey.sentTodoActions().isEmpty())

        journey.clock.now += 4_000
        compose.mainClock.advanceTimeBy(4_200)
        journey.flushMutations()
        assertTrue("撤掉之後也不會補送", journey.sentTodoActions().isEmpty())
    }

    @Test
    fun offlineFailureAfterChoosingReasonRetriesSameDeleteWithReason() {
        val seeded = journey.seedDueTodos()
        val todo = seeded.todosList[0]
        showJourney()
        presenterState.value.openTodoById(todo.todoId)
        waitForDueScreen()
        waitForText(todo.text)

        compose.openTopBarMenu()
        compose.clickCardMenuItem("移除")
        waitForText("這件已移除")
        compose.onNode(hasText("以後別推這類") and hasClickAction()).performClick()
        waitForText("已記下原因：以後別推這類")
        journey.network.setOnline(false)
        compose.waitUntil(5_000) { !presenterState.value.ui.value.sync.online }
        journey.api.nextSendFailure = ApiException.network(java.io.IOException("斷線"))
        journey.clock.now += 4_000
        compose.mainClock.advanceTimeBy(4_200)
        journey.flushMutations()

        compose.waitUntil(5_000) {
            journey.sentTodoActions().any {
                it.mutation.entityId == todo.todoId && it.kind == TodoActionKind.TODO_ACTION_KIND_REMOVE
            }
        }
        val failedAttempt = journey.sentTodoActions().single { it.kind == TodoActionKind.TODO_ACTION_KIND_REMOVE }
        assertEquals(SuppressionReason.SUPPRESSION_REASON_DONT_SUGGEST_THIS_KIND, failedAttempt.removalReason)
        waitForText(todo.text)
        compose.waitUntilAtLeastOneExists(hasContentDescription("重試"), 5_000)
        assertEquals(TodoState.TODO_STATE_ADDED, journey.vault.todo(todo.todoId)?.state)
        assertTrue("斷網不寫離線佇列", journey.vault.legacyWrites().isEmpty())

        journey.network.setOnline(true)
        compose.waitUntil(5_000) { presenterState.value.ui.value.sync.online }
        compose.onNode(hasContentDescription("重試")).performClick()
        compose.waitUntil(5_000) {
            journey.sentTodoActions().count {
                it.kind == TodoActionKind.TODO_ACTION_KIND_REMOVE &&
                    it.mutation.clientMutationId == failedAttempt.mutation.clientMutationId
            } == 2
        }
        val retried = journey.sentTodoActions().last { it.kind == TodoActionKind.TODO_ACTION_KIND_REMOVE }
        assertEquals(failedAttempt.mutation.clientMutationId, retried.mutation.clientMutationId)
        assertEquals(SuppressionReason.SUPPRESSION_REASON_DONT_SUGGEST_THIS_KIND, retried.removalReason)
        compose.waitUntil(5_000) { journey.vault.todo(todo.todoId)?.state == TodoState.TODO_STATE_DISMISSED }
    }

    @Test
    fun whileSnoozeOrRemoveWaitsOtherActionsAndSwipesAreHidden() {
        val seeded = journey.seedDueTodos()
        val todo = seeded.todosList[0]
        showJourney()
        presenterState.value.openTodoById(todo.todoId)
        waitForDueScreen()
        waitForText(todo.text)

        compose.swipeCard(DUE_CARD, right = false)
        waitForText("已移到稍後")
        assertBusyCardOnlyShowsUndo(todo.todoId)
        compose.onNode(hasText("復原") and hasClickAction()).performClick()
        waitForText(todo.text)
        compose.waitUntil(5_000) { hasTag("topbar-more") }

        compose.openTopBarMenu()
        compose.clickCardMenuItem("移除")
        waitForText("這件已移除")
        assertBusyCardOnlyShowsUndo(todo.todoId)
    }

    /** 送出前 4 秒：卡上只剩復原，其他動作與滑動都收起，而且沒有寫任何佇列。 */
    private fun assertBusyCardOnlyShowsUndo(todoId: String) {
        waitForNoNode(hasTestTag("due-change"))
        waitForNoNode(hasCustomAction("稍後"))
        waitForNoNode(hasTestTag("topbar-more"))
        waitForNoNode(hasCustomAction("完成"))
        waitForNoNode(hasCustomAction("改期限"))
        waitForText("復原")
        assertNull("等待送出時不能再排完成", presenterState.value.todo(todoId, TodoActionKind.TODO_ACTION_KIND_COMPLETE))
        presenterState.value.openDueEdit()
        assertNull("等待送出時不能打開改期限區", presenterState.value.ui.value.dueEdit)
        assertTrue("連網送出不寫佇列", journey.vault.legacyWritesForEntity(todoId).isEmpty())
        assertTrue("4 秒還沒到，什麼都還沒送", journey.sentTodoActions().isEmpty())
    }

    /** 被拒：卡片回到原本那張，只剩重試圖示；本機與佇列都沒被動過。 */
    private fun assertBusyCardOnlyOffersRetry(todoId: String) {
        waitForNoNode(hasTestTag("due-change"))
        waitForNoNode(hasCustomAction("稍後"))
        waitForNoNode(hasTestTag("topbar-more"))
        waitForNoNode(hasCustomAction("完成"))
        waitForNoNode(hasCustomAction("改期限"))
        compose.waitUntilAtLeastOneExists(hasContentDescription("重試"), 5_000)
        compose.onAllNodes(hasContentDescription("重試")).assertCountEquals(1)
        assertNull("被拒時不能再排完成", presenterState.value.todo(todoId, TodoActionKind.TODO_ACTION_KIND_COMPLETE))
        presenterState.value.openDueEdit()
        assertNull("被拒時不能打開改期限區", presenterState.value.ui.value.dueEdit)
        assertTrue(journey.vault.legacyWritesForEntity(todoId).isEmpty())
    }

    private fun assertBusyCardOnlyHasQueuedAction(todoId: String) {
        waitForNoNode(hasTestTag("due-change"))
        waitForNoNode(hasCustomAction("稍後"))
        waitForNoNode(hasTestTag("topbar-more"))
        waitForNoNode(hasCustomAction("完成"))
        waitForNoNode(hasCustomAction("改期限"))
        assertNull("等待中不能再排完成", presenterState.value.todo(todoId, TodoActionKind.TODO_ACTION_KIND_COMPLETE))
        presenterState.value.openDueEdit()
        assertNull("等待中不能打開改期限區", presenterState.value.ui.value.dueEdit)
        assertEquals("同一張卡只排一筆", 1, journey.vault.legacyWritesForEntity(todoId).size)
    }

    /** 原地換卡動畫在慢的 CI 會比資料層晚幾幀；等舊卡真的離場再斷言，不靠執行緒運氣。 */
    /** 只找得到這張卡範圍內的那顆按鈕：卡片成功後可能被排到清單下方，不能用全域 [0]。 */
    private fun cardButton(cardText: String, label: String): androidx.compose.ui.semantics.SemanticsNode? {
        val top = compose.onAllNodes(hasText(cardText)).fetchSemanticsNodes().minOf { it.positionInRoot.y }
        val nextTop = journey.draft.todosList.drop(1)
            .flatMap { other -> compose.onAllNodes(hasText(other.text)).fetchSemanticsNodes() }
            .map { it.positionInRoot.y }.filter { it > top }.minOrNull() ?: Float.MAX_VALUE
        return compose.onAllNodes(hasTextExact(label) and hasClickAction()).fetchSemanticsNodes()
            .filter { it.positionInRoot.y > top && it.positionInRoot.y < nextTop }
            .minByOrNull { it.positionInRoot.y }
    }

    private fun waitForNoNode(matcher: SemanticsMatcher) {
        compose.waitUntil(5_000) { compose.onAllNodes(matcher).fetchSemanticsNodes().isEmpty() }
    }

    /** PR #55 審查 repro2：按稍後／移除後、非同步快照更新前按改期限並送出，不能排第二筆也不能破壞 4 秒復原。 */
    @Test
    fun pressingDueEditBeforeSnoozeOrRemoveSnapshotDoesNotQueueSecondOrBreakUndo() {
        val seeded = journey.seedDueTodos()
        val first = seeded.todosList[0]
        val second = seeded.todosList[1]
        showJourney()
        presenterState.value.openTodoById(first.todoId)
        waitForDueScreen()
        waitForText(first.text)

        val snoozeId = presenterState.value.todo(
            first.todoId,
            TodoActionKind.TODO_ACTION_KIND_SNOOZE,
            nextMondayAtNine(),
        )
        assertTrue("第一次稍後要記住", snoozeId != null)
        assertNull(
            "稍後在路上時不能直接再排一筆 REPLY",
            presenterState.value.todo(first.todoId, TodoActionKind.TODO_ACTION_KIND_REPLY, replyText = "明天"),
        )
        presenterState.value.openDueEdit()
        presenterState.value.setDueText("明天")
        presenterState.value.submitDue()
        val queuedAfterSnooze = journey.vault.legacyWritesForEntity(first.todoId).size
        val undoAfterSnooze = journey.repository.undo(snoozeId!!)
        assertTrue(
            "稍後在路上時不能打開改期限並破壞 4 秒復原（dueEdit=${presenterState.value.ui.value.dueEdit}, queued=$queuedAfterSnooze, undo=$undoAfterSnooze）",
            presenterState.value.ui.value.dueEdit == null && queuedAfterSnooze == 0 && undoAfterSnooze,
        )
        assertEquals(TodoState.TODO_STATE_ADDED, journey.vault.todo(first.todoId)?.state)
        assertTrue("連網送出不寫佇列", journey.sentTodoActions().isEmpty())

        presenterState.value.openTodoById(second.todoId)
        waitForDueScreen()
        waitForText(second.text)
        val removeId = presenterState.value.todo(second.todoId, TodoActionKind.TODO_ACTION_KIND_REMOVE)
        assertTrue("第一次移除要記住", removeId != null)
        presenterState.value.openDueEdit()
        presenterState.value.setDueText("明天")
        presenterState.value.submitDue()
        val queuedAfterRemove = journey.vault.legacyWritesForEntity(second.todoId).size
        val undoAfterRemove = journey.repository.undo(removeId!!)
        assertTrue(
            "移除在路上時不能打開改期限並破壞 4 秒復原（dueEdit=${presenterState.value.ui.value.dueEdit}, queued=$queuedAfterRemove, undo=$undoAfterRemove）",
            presenterState.value.ui.value.dueEdit == null && queuedAfterRemove == 0 && undoAfterRemove,
        )
        assertEquals(TodoState.TODO_STATE_ADDED, journey.vault.todo(second.todoId)?.state)
        assertTrue(journey.sentTodoActions().isEmpty())
    }

    @Test
    fun dueScreenMovesRemoveIntoMenuAndKeepsSwipeActions() {
        val seeded = journey.seedDueTodos(count = 1)
        val todo = seeded.todosList[0]
        showJourney()
        presenterState.value.openTodoById(todo.todoId)
        waitForDueScreen()
        waitForText(todo.text)
        compose.onAllNodes(hasTestTag("todo-action:REMOVE:due")).assertCountEquals(0)
        compose.onAllNodes(hasTestTag("todo-action:SNOOZE:due")).assertCountEquals(0)
        compose.onAllNodes(hasTestTag("todo-action:COMPLETE:due")).assertCountEquals(0)
        assertTrue(compose.cardActions(DUE_CARD).containsAll(setOf("完成", "稍後", "改期限", "移除")))
        val more = compose.onNodeWithTag("topbar-more").fetchSemanticsNode().boundsInRoot
        assertTrue("右上角三個點要看得到且夠大", more.width >= 96f && more.height >= 96f)
    }

    @Test
    fun doublePressingSnoozeBeforeSnapshotOnlyStartsOne() {
        val seeded = journey.seedDueTodos(count = 1)
        val todo = seeded.todosList[0]
        showJourney()
        presenterState.value.openTodoById(todo.todoId)
        waitForDueScreen()
        waitForText(todo.text)

        val target = nextMondayAtNine()
        val first = presenterState.value.todo(todo.todoId, TodoActionKind.TODO_ACTION_KIND_SNOOZE, target)
        val second = presenterState.value.todo(todo.todoId, TodoActionKind.TODO_ACTION_KIND_SNOOZE, target)
        assertTrue("第一次稍後要記住", first != null)
        assertNull("連點第二下不能再記一筆", second)
        assertTrue("連網送出不寫佇列", journey.vault.legacyWritesForEntity(todo.todoId).isEmpty())
        assertTrue(journey.sentTodoActions().isEmpty())
    }

    @Test
    fun offlineSnoozeAndRemoveAreDisabledAndSendNothing() {
        val seeded = journey.seedDueTodos()
        val todo = seeded.todosList[0]
        showJourney()
        presenterState.value.openTodoById(todo.todoId)
        waitForDueScreen()
        waitForText(todo.text)
        journey.network.setOnline(false)
        compose.waitUntil(5_000) { !presenterState.value.ui.value.sync.online }

        // 票 #120：等畫面真的換成離線那一版再斷言；只等旗標會抓到還沒重組的舊畫面。
        compose.awaitCardAction(DUE_CARD, "稍後", available = false)
        compose.awaitCardAction(DUE_CARD, "移除", available = false)
        compose.assertCardActionUnavailable(DUE_CARD, "稍後")
        compose.assertCardActionUnavailable(DUE_CARD, "移除")
        compose.onAllNodes(hasText("還沒送出")).assertCountEquals(0)
        assertEquals(TodoState.TODO_STATE_ADDED, journey.vault.todo(todo.todoId)?.state)
        assertTrue(journey.vault.legacyWrites().isEmpty())
        assertTrue(journey.api.sentMutations.isEmpty())

        journey.network.setOnline(true)
        compose.waitUntil(5_000) { presenterState.value.ui.value.sync.online }
        compose.awaitCardAction(DUE_CARD, "移除", available = true)
        compose.openTopBarMenu()
        compose.clickCardMenuItem("移除")
        waitForText("這件已移除")
        journey.clock.now += 4_000
        compose.mainClock.advanceTimeBy(4_200)
        journey.flushMutations()
        compose.waitUntil(5_000) {
            journey.sentTodoActions().any { it.mutation.entityId == todo.todoId && it.kind == TodoActionKind.TODO_ACTION_KIND_REMOVE }
        }
        assertEquals(1, journey.sentTodoActions().count { it.kind == TodoActionKind.TODO_ACTION_KIND_REMOVE })
        assertEquals(TodoState.TODO_STATE_DISMISSED, journey.vault.todo(todo.todoId)?.state)
    }

    @Test
    fun rejectedRemoveReturnsTheCardWithRetryOnly() {
        val seeded = journey.seedDueTodos()
        val todo = seeded.todosList[0]
        showJourney()
        presenterState.value.openTodoById(todo.todoId)
        waitForDueScreen()
        waitForText(todo.text)
        journey.api.conflictEveryThing = true
        compose.openTopBarMenu()
        compose.clickCardMenuItem("移除")
        waitForText("這件已移除")
        journey.clock.now += 4_000
        compose.mainClock.advanceTimeBy(4_200)
        journey.flushMutations()

        waitForNoNode(hasTextExact("這件已移除"))
        waitForText(todo.text)
        assertEquals(TodoState.TODO_STATE_ADDED, journey.vault.todo(todo.todoId)?.state)
        assertBusyCardOnlyOffersRetry(todo.todoId)
        assertTrue(journey.vault.legacyWrites().isEmpty())
    }

    @Test
    fun rejectedSnoozeReturnsTheOpenCardWithRetryIcon() {
        val seeded = journey.seedDueTodos()
        val todo = seeded.todosList[0]
        showJourney()
        presenterState.value.openTodoById(todo.todoId)
        waitForDueScreen()
        waitForText(todo.text)
        journey.api.conflictEveryThing = true
        compose.swipeCard(DUE_CARD, right = false)
        waitForText("已移到稍後")
        journey.clock.now += 4_000
        compose.mainClock.advanceTimeBy(4_200)
        journey.flushMutations()

        waitForNoNode(hasTextExact("已移到稍後"))
        waitForText(todo.text)
        assertEquals(TodoState.TODO_STATE_ADDED, journey.vault.todo(todo.todoId)?.state)
        assertBusyCardOnlyOffersRetry(todo.todoId)
        assertTrue(journey.vault.legacyWrites().isEmpty())
    }

    @Test
    fun otherRejectionOnRemoveAlsoLeavesOnlyRetry() {
        val seeded = journey.seedDueTodos()
        val todo = seeded.todosList[0]
        showJourney()
        presenterState.value.openTodoById(todo.todoId)
        waitForDueScreen()
        waitForText(todo.text)
        journey.api.todoReject = com.toptomcruise.missy.v2.data.net.ApiException("unexpected_4xx", 400, "其他拒絕")
        compose.openTopBarMenu()
        compose.clickCardMenuItem("移除")
        waitForText("這件已移除")
        journey.clock.now += 4_000
        compose.mainClock.advanceTimeBy(4_200)
        journey.flushMutations()

        waitForNoNode(hasTextExact("這件已移除"))
        waitForText(todo.text)
        assertBusyCardOnlyOffersRetry(todo.todoId)

        // 同一個 id 再送仍被拒（同樣的內容錯誤）：收掉重試圖示，卡片回雲端內容。
        journey.api.todoReject = com.toptomcruise.missy.v2.data.net.ApiException("unexpected_4xx", 400, "其他拒絕")
        compose.onNode(hasContentDescription("重試")).performClick()
        waitForNoNode(hasContentDescription("重試"))
        assertEquals(TodoState.TODO_STATE_ADDED, journey.vault.todo(todo.todoId)?.state)
        assertTrue(journey.vault.legacyWrites().isEmpty())
        assertEquals(2, journey.sentTodoActions().count { it.kind == TodoActionKind.TODO_ACTION_KIND_REMOVE })
    }

    /** 時鐘不能自動跑的時候，一幀一幀往前推，直到那個標籤真的畫出來。 */
    private fun waitForDueFrame(tag: String): Boolean {
        repeat(240) {
            compose.mainClock.advanceTimeByFrame()
            shadowOf(Looper.getMainLooper()).idle()
            if (compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()) return true
            Thread.sleep(2)
        }
        return false
    }

    // ---------------------------------------------------------------- 截圖（412dp、100%／130%）

    @Test
    fun captureDueStates() {
        val seeded = journey.seedDueTodos(count = 2)
        val first = seeded.todosList[0]
        val waiter = journey.newPresenter()
        presenterState = mutableStateOf(waiter)
        val scale = mutableFloatStateOf(1f)
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, scale.floatValue)) {
                MissyTheme {
                    key(presenterGeneration.intValue) { T1App(presenterState.value) }
                }
            }
        }
        val out = File("build/reports/due-complete").apply { mkdirs() }
        presenterState.value.openTodoById(first.todoId)
        waitForDueScreen()
        waitForText(first.text)

        listOf(1f, 1.3f).forEach { fontScale ->
            scale.floatValue = fontScale
            compose.waitForIdle()
            capture(out, "01-due-card-${(fontScale * 100).toInt()}")
        }

        // 原話在改文字的編輯區裡（點標題打開）
        scale.floatValue = 1f
        compose.waitForIdle()
        compose.onNodeWithTag("todo-open:${first.todoId}").performClick()
        compose.waitUntilAtLeastOneExists(hasTestTag("todo-quote"), 5_000)
        listOf(1f, 1.3f).forEach { fontScale ->
            scale.floatValue = fontScale
            compose.waitForIdle()
            capture(out, "02-due-quote-${(fontScale * 100).toInt()}")
        }
        scale.floatValue = 1f
        compose.waitForIdle()
        compose.onNodeWithTag("todo-edit-done:${first.todoId}").performScrollTo().performClick()
        compose.waitForIdle()
        // 已完成＋4 秒復原（同一天還有另一件，但這一張先看復原）
        scale.floatValue = 1f
        compose.waitForIdle()
        compose.swipeCard(DUE_CARD, right = true)
        waitForText("已完成")
        listOf(1f, 1.3f).forEach { fontScale ->
            scale.floatValue = fontScale
            compose.waitForIdle()
            capture(out, "03-due-done-undo-${(fontScale * 100).toInt()}")
        }

        // 還有 N 件今天到期（把快訊收掉才看得到那一列）
        presenterState.value.clearNotice()
        listOf(1f, 1.3f).forEach { fontScale ->
            scale.floatValue = fontScale
            compose.waitForIdle()
            capture(out, "04-due-next-${(fontScale * 100).toInt()}")
        }

        // 斷網：按鈕變灰，手勢沒有動作，也不多寫一行待送說明。
        scale.floatValue = 1f
        compose.waitForIdle()
        presenterState.value.openTodoById(seeded.todosList[1].todoId)
        waitForDueScreen()
        waitForText(seeded.todosList[1].text)
        journey.network.setOnline(false)
        compose.waitUntil(5_000) { !presenterState.value.ui.value.sync.online }
        // 票 #120：等畫面真的換成離線那一版再斷言；只等旗標會抓到還沒重組的舊畫面。
        compose.awaitCardAction(DUE_CARD, "完成", available = false)
        compose.assertCardActionUnavailable(DUE_CARD, "完成")
        compose.onAllNodes(hasText("還沒送出")).assertCountEquals(0)
        listOf(1f, 1.3f).forEach { fontScale ->
            scale.floatValue = fontScale
            compose.waitForIdle()
            capture(out, "05-due-offline-${(fontScale * 100).toInt()}")
        }
        println("Due screenshots: ${out.absolutePath}")
    }

    private fun capture(out: File, name: String) {
        compose.waitForIdle()
        val view = compose.activity.window.decorView
        assertTrue("$name 畫面還沒有尺寸", view.width > 0 && view.height > 0)
        val bitmap = android.graphics.Bitmap.createBitmap(view.width, view.height, android.graphics.Bitmap.Config.ARGB_8888)
        compose.runOnUiThread { view.draw(android.graphics.Canvas(bitmap)) }
        File(out, "$name.png").outputStream().use { stream ->
            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, stream)
        }
    }

    /** 改期限六個狀態的截圖：412dp、100%／130%。 */
    @Test
    fun captureDueEditStates() {
        val target = journey.today().plusDays(9)
        journey.api.replyDue = { target.toString() }
        val seeded = journey.seedDueTodos(count = 1)
        val todo = seeded.todosList[0]
        val waiter = journey.newPresenter()
        presenterState = mutableStateOf(waiter)
        val scale = mutableFloatStateOf(1f)
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, scale.floatValue)) {
                MissyTheme {
                    key(presenterGeneration.intValue) { T1App(presenterState.value) }
                }
            }
        }
        val out = File("build/reports/due-edit").apply { mkdirs() }
        fun shots(name: String) {
            listOf(1f, 1.3f).forEach { fontScale ->
                scale.floatValue = fontScale
                compose.waitForIdle()
                capture(out, "$name-${(fontScale * 100).toInt()}")
            }
            scale.floatValue = 1f
            compose.waitForIdle()
        }

        presenterState.value.openTodoById(todo.todoId)
        waitForDueScreen()
        waitForText(todo.text)
        presenterState.value.openDueEdit()
        waitForText("或自己打")
        shots("01-quick")

        presenterState.value.setDueText("下週三")
        compose.waitForIdle()
        shots("02-typing")

        presenterState.value.submitDue()
        waitForText("Missy 正在讀懂你說的期限")
        shots("03-waiting")

        journey.flushMutations()
        waitForText("已改好")
        shots("04-changed")

        // 看不懂：換一個新的回覆，雲端讀不出來。
        presenterState.value.backHome()
        waitForText("會後草稿好了")
        presenterState.value.openTodoById(todo.todoId)
        waitForDueScreen()
        waitForText(T1Format.date(target))
        journey.api.replyDue = { null }
        presenterState.value.openDueEdit()
        waitForText("或自己打")
        presenterState.value.setDueText("再看看")
        presenterState.value.submitDue()
        journey.flushMutations()
        waitForText("我還看不出是哪一天")
        shots("05-rejected")

        // 沒網路：放棄被拒絕的這次，再改一次但先斷網。
        presenterState.value.closeDueEdit()
        compose.waitUntil(10_000) {
            compose.onAllNodes(hasTestTag("due-edit")).fetchSemanticsNodes().isEmpty() &&
                presenterState.value.ui.value.due?.sync?.state == MutationSyncStateUi.SYNCED
        }
        journey.network.setOnline(false)
        compose.waitUntil(5_000) { !presenterState.value.ui.value.sync.online }
        presenterState.value.openDueEdit()
        waitForText("或自己打")
        presenterState.value.setDueText("下週三")
        presenterState.value.submitDue()
        waitForText("現在沒有網路")
        shots("06-offline")

        println("Due edit screenshots: ${out.absolutePath}")
    }

    /** 稍後／移除與復原的單件頁截圖：412dp、100% 與 130%。 */
    @Test
    fun captureDueSnoozeRemoveStates() {
        val seeded = journey.seedDueTodos(count = 1)
        val todo = seeded.todosList[0]
        val waiter = journey.newPresenter()
        presenterState = mutableStateOf(waiter)
        val scale = mutableFloatStateOf(1f)
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, scale.floatValue)) {
                MissyTheme {
                    key(presenterGeneration.intValue) { T1App(presenterState.value) }
                }
            }
        }
        val out = File("build/reports/due-snooze-remove").apply { mkdirs() }
        fun shots(name: String) {
            listOf(1f, 1.3f).forEach { fontScale ->
                scale.floatValue = fontScale
                compose.waitForIdle()
                capture(out, "$name-${(fontScale * 100).toInt()}")
            }
            scale.floatValue = 1f
            compose.waitForIdle()
        }

        presenterState.value.openTodoById(todo.todoId)
        waitForDueScreen()
        waitForText(todo.text)
        shots("00-open")

        compose.swipeCard(DUE_CARD, right = false)
        waitForText("已移到稍後")
        shots("01-after-snooze")

        compose.onNode(hasText("復原") and hasClickAction()).performClick()
        waitForText(todo.text)
        compose.waitUntil(5_000) { hasTag("topbar-more") }
        shots("02-after-undo")

        compose.openTopBarMenu()
        compose.clickCardMenuItem("移除")
        waitForText("這件已移除")
        shots("03-after-remove")

        println("Due snooze/remove screenshots: ${out.absolutePath}")
    }

    // ---------------------------------------------------------------- 旅程駕駛

    private fun statementFor(pendingId: String): String =
        journey.draft.summary.pointsList.first { it.pendingId == pendingId }.text

    private fun withFacetPending(
        facetKey: String,
        pendingId: String,
        status: FacetEvidenceStatus = FacetEvidenceStatus.FACET_EVIDENCE_STATUS_EVIDENCE,
    ): Draft {
        val evidence = journey.draft.evidenceList.map { row ->
            if (row.facetKey == facetKey) row.toBuilder().setPendingId(pendingId).setStatus(status).build() else row
        }
        return journey.draft.toBuilder().clearEvidence().addAllEvidence(evidence).build()
    }

    private fun withoutStatements(): Draft {
        val summary = journey.draft.summary.toBuilder().clearPoints()
        journey.draft.summary.pointsList.forEach { summary.addPoints(it.toBuilder().clearSourceRef().build()) }
        return journey.draft.toBuilder().setSummary(summary).build()
    }

    private fun Draft.withoutStatementFor(pendingId: String): Draft {
        val nextSummary = summary.toBuilder().clearPoints()
        summary.pointsList.forEach {
            nextSummary.addPoints(if (it.pendingId == pendingId) it.toBuilder().clearSourceRef().build() else it)
        }
        return toBuilder().setSummary(nextSummary).build()
    }

    /** 票 #99：離線左滑（稍後）要和右滑（加入）一樣回彈並閃一下離線圖示。 */
    @Test
    fun todoOfflineLeftSwipeFlashesOfflineIconLikeRightSwipe() {
        journey.seedReadyDraft()
        showJourney()
        openSeededDraft(DraftTab.Todo)
        val card = journey.draft.todosList[2]
        waitForText(card.text)
        journey.network.setOnline(false)
        compose.waitUntil(5_000) { !presenterState.value.ui.value.sync.online }
        compose.waitForIdle()
        fun flashes() = compose.onAllNodes(hasContentDescription("沒有網路"), useUnmergedTree = true).fetchSemanticsNodes().size
        val swipe = "todo-action-swipe:${card.todoId}"
        compose.mainClock.autoAdvance = false
        for (direction in listOf<androidx.compose.ui.test.TouchInjectionScope.() -> Unit>({ swipeRight() }, { swipeLeft() })) {
            val before = flashes()
            compose.onNodeWithTag(swipe).performTouchInput(direction)
            compose.mainClock.advanceTimeBy(400)
            assertTrue("離線滑卡要閃離線圖示（$before → ${flashes()}）", flashes() > before)
            compose.mainClock.advanceTimeBy(5_000)
        }
        compose.mainClock.autoAdvance = true
    }

    private fun cardActionMatcher(cardText: String, label: String): SemanticsMatcher {
        val card = compose.onAllNodes(hasText(cardText)).fetchSemanticsNodes().first().boundsInRoot
        return SemanticsMatcher("$label at $cardText") { node ->
            !node.config.isMergingSemanticsOfDescendants &&
                node.config.getOrNull(SemanticsActions.CustomActions)?.any { it.label == label } == true &&
                node.boundsInRoot.top <= card.center.y &&
                node.boundsInRoot.bottom >= card.center.y
        }
    }

    // ---------------------------------------------------------------- 票 #341

    @Test
    fun draftStillShowsMeetingDateAndDurationAfterTheAppRestarts() {
        journey.seedReadyDraft()
        showJourney()

        val reopened = journey.restartApp()
        presenterGeneration.intValue++
        presenterState.value = reopened
        reopened.openDraftById(journey.draft.draftId, DraftTab.Summary)
        awaitPage { reopened.ui.value.draft?.draftId == journey.draft.draftId }

        val date = T1Format.date(journey.vault.session(journey.draft.recordingId)!!.started_at)
        val duration = reopened.ui.value.draft?.durationLabel
        assertTrue("時長還在", !duration.isNullOrBlank())
        compose.waitUntilAtLeastOneExists(hasText(date), 10_000)
        compose.onAllNodes(hasText(date) and hasText(duration!!))[0].assertExists("標題下同一列看得到日期和時長")
    }

    // ---------------------------------------------------------------- 票 #340 系統返回

    @Test
    fun systemBackReturnsToTheExactPreviousPage() {
        seedDealPage()
        showJourney()
        val presenter = presenterState.value
        val draftId = journey.draft.draftId

        presenter.openSettings()
        presenter.openArmedPage()
        pressSystemBack()
        assertEquals("待錄是從設定點進來的", T1Screen.Settings, currentScreen())
        pressSystemBack()
        assertEquals(T1Screen.Home, currentScreen())

        presenter.openDraftById(draftId, DraftTab.Todo)
        presenter.openBrand(BACK_BRAND)
        awaitPage { presenter.ui.value.brandPage?.brandId == BACK_BRAND }
        presenter.openDeal(BACK_DEAL)
        compose.waitForIdle()
        assertEquals(T1Screen.Deal, currentScreen())
        pressSystemBack()
        assertEquals(T1Screen.Brand, currentScreen())
        pressSystemBack()
        assertEquals("品牌頁是從草稿點進來的", T1Screen.Draft, currentScreen())
        assertEquals("分頁也還在", DraftTab.Todo, presenter.ui.value.tab)

        presenter.openTodoById(journey.draft.todosList.first().todoId)
        awaitPage { currentScreen() == T1Screen.Due }
        pressSystemBack()
        assertEquals("單件待辦是從草稿點進來的", T1Screen.Draft, currentScreen())
        assertEquals(draftId, presenter.ui.value.draft?.draftId)

        presenter.openPagerById(draftId)
        compose.waitForIdle()
        pressSystemBack()
        assertEquals("逐項處理回到草稿", T1Screen.Draft, currentScreen())

        presenter.openPagerById(draftId)
        compose.waitForIdle()
        compose.onNode(hasContentDescription("關閉") and hasClickAction()).performClick()
        compose.waitForIdle()
        assertEquals("右上 ✕ 跟返回同一條路", T1Screen.Draft, currentScreen())
        pressSystemBack()
        assertEquals(T1Screen.Home, currentScreen())
    }

    @Test
    fun topLeftBackTakesTheSamePathAsSystemBack() {
        journey.seedReadyDraft()
        showJourney()
        val presenter = presenterState.value
        presenter.openProcessing(journey.draft.recordingId)
        presenter.openTranscript(journey.draft.recordingId)
        compose.waitForIdle()

        tapTopBack()
        assertEquals("逐字稿是從處理進度點進來的", T1Screen.Processing, currentScreen())
        tapTopBack()
        assertEquals(T1Screen.Home, currentScreen())
    }

    @Test
    fun backKeepsTheScrollPosition() {
        journey.seedReadyDraft()
        showJourney()
        openSeededDraft()
        compose.waitForIdle()
        val scroller = { compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))[0] }
        scroller().performTouchInput { swipeUp() }
        compose.waitForIdle()
        fun offset() = scroller().fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()
        val before = offset()
        assertTrue("要先真的捲下去", before > 0f)

        presenterState.value.openSettings()
        compose.waitForIdle()
        pressSystemBack()

        assertEquals(T1Screen.Draft, currentScreen())
        assertEquals("捲動位置還在", before, offset(), 1f)
    }

    @Test
    fun backClosesTheOpenSheetBeforeLeavingThePage() {
        journey.seedReadyDraft()
        showJourney()
        openSeededDraft(DraftTab.Mail)
        waitForText("Email")
        compose.onNode(hasContentDescription("更多動作") and hasClickAction()).performScrollTo().performClick()
        waitForText("複製全文")
        compose.runOnUiThread {
            (org.robolectric.shadows.ShadowDialog.getLatestDialog() as androidx.activity.ComponentDialog)
                .onBackPressedDispatcher.onBackPressed()
        }
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("複製全文")).fetchSemanticsNodes().isEmpty() }
        assertEquals("頁面不動", T1Screen.Draft, currentScreen())
    }

    @Test
    fun backOnAnUnsavedFormStillAsksFirst() {
        seedDealPage()
        showJourney()
        val presenter = presenterState.value
        presenter.openBrands()
        presenter.openBrand(BACK_BRAND)
        awaitPage { presenter.ui.value.brandPage?.brandId == BACK_BRAND }
        presenter.openAddContact(BACK_BRAND)
        compose.waitForIdle()
        compose.onAllNodes(androidx.compose.ui.test.hasSetTextAction())[0].performTextReplacement("還沒存")
        compose.waitForIdle()

        pressSystemBack()

        compose.onNodeWithTag("contact-leave-discard").assertExists()
        assertNotNull(presenter.ui.value.contactEditor)
    }

    @Test
    fun brandTabRootGoesToHomeAndHomeLeavesTheApp() {
        seedDealPage()
        showJourney()
        val presenter = presenterState.value
        presenter.openSettings()
        presenter.closeSettings()
        presenter.openBrands()
        awaitPage { currentScreen() == T1Screen.BrandList }

        pressSystemBack()

        assertEquals(T1Screen.Home, currentScreen())
        assertFalse("首頁按返回交給系統退到桌面", compose.activity.onBackPressedDispatcher.hasEnabledCallbacks())
    }

    @Test
    fun brandTabTappedFromALinkedBrandPageBecomesTheRootAgain() {
        seedDealPage()
        showJourney()
        val presenter = presenterState.value
        openSeededDraft()
        presenter.openBrand(BACK_BRAND)
        awaitPage { presenter.ui.value.brandPage?.brandId == BACK_BRAND }
        compose.onNodeWithTag("nav-brands").performClick()
        compose.waitForIdle()

        pressSystemBack()

        assertEquals(T1Screen.Home, currentScreen())
    }

    @Test
    fun pagesOpenedFromANotificationGoBackToHome() {
        journey.seedReadyDraft()
        showJourney()
        val presenter = presenterState.value
        val todoId = journey.draft.todosList.first().todoId
        val opens = listOf<Pair<T1Screen, () -> Unit>>(
            T1Screen.Draft to { presenter.openDraftFromNotification(journey.draft.draftId, DraftTab.Summary) },
            T1Screen.Due to { presenter.openTodoFromNotification(todoId) },
            T1Screen.Armed to { presenter.openArmedFromNotification() },
        )
        for ((target, open) in opens) {
            presenter.openSettings()
            compose.waitForIdle()
            open()
            awaitPage { currentScreen() == target }

            pressSystemBack()

            assertEquals("$target 從通知打開", T1Screen.Home, currentScreen())
        }
    }

    @Test
    fun backWhileRecordingOnlySwitchesThePage() {
        val presenter = journey.startRecordingOnScreen()
        showJourney(presenter)
        presenter.openRecording()
        compose.waitForIdle()

        pressSystemBack()

        assertEquals(T1Screen.Home, currentScreen())
        assertNotNull("錄音沒有停", presenter.ui.value.home.recording)
        assertTrue(RecorderState.capturing)
    }

    @Test
    fun backGesturePreviewShrinksThePageAndCancellingStays() {
        journey.seedReadyDraft()
        showJourney()
        openSeededDraft()
        compose.waitForIdle()
        fun titleLeft() = compose.onNode(hasText("會後草稿")).fetchSemanticsNode().boundsInRoot.left
        val resting = titleLeft()
        val dispatcher = compose.activity.onBackPressedDispatcher
        fun event(progress: Float) = androidx.activity.BackEventCompat(0f, 400f, progress, androidx.activity.BackEventCompat.EDGE_LEFT)

        compose.runOnUiThread {
            dispatcher.dispatchOnBackStarted(event(0f))
            dispatcher.dispatchOnBackProgressed(event(1f))
        }
        compose.waitForIdle()
        assertTrue("拖到一半目前這頁跟著縮", titleLeft() > resting)

        compose.runOnUiThread { dispatcher.dispatchOnBackCancelled() }
        compose.waitForIdle()

        assertEquals("放棄手勢不換頁", T1Screen.Draft, currentScreen())
        assertEquals("彈回原狀", resting, titleLeft(), 0.5f)
    }

    /** 首頁「還有 N 件」展開後點最下面那件，返回要停在同一個位置、同一件還在眼前。 */
    @Test
    fun backToHomeKeepsTheOpenedGroupAndScrollPosition() {
        journey.seedReadyDraft()
        journey.saveDraft(
            journey.draft.toBuilder().clearTodos().addAllTodos(
                (1..12).map { index ->
                    todoCard {
                        workspaceId = journey.draft.workspaceId
                        todoId = "todo_back_$index"
                        draftId = journey.draft.draftId
                        text = "第 $index 件要回的事"
                        state = TodoState.TODO_STATE_ADDED
                        revision = 1
                        due = todoDue {
                            state = TodoDueState.TODO_DUE_STATE_FIXED
                            source = TodoDueSource.TODO_DUE_SOURCE_AGENT
                            dueDate = journey.today().toString()
                        }
                    }
                },
            ).build(),
        )
        showJourney()
        waitForText("還有 7 件")
        compose.onNode(hasText("還有 7 件") and hasClickAction()).performScrollTo().performClick()
        compose.waitForIdle()
        val lastRow = presenterState.value.ui.value.home.dueTodos.last().todoId
        compose.onNodeWithTag("home-due:$lastRow").performScrollTo()
        compose.waitForIdle()
        fun offset() = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))[0]
            .fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()
        val before = offset()
        assertTrue("要先真的捲下去", before > 0f)

        compose.onNodeWithTag("home-due:$lastRow").performClick()
        waitForDueScreen()
        pressSystemBack()

        assertEquals(T1Screen.Home, currentScreen())
        assertEquals("捲動位置還在", before, offset(), 1f)
        compose.onNodeWithTag("home-due:$lastRow").assertExists("剛才點的那一列要還在")
    }

    @Test
    fun backFromDealReturnsToTheBrandDealList() {
        seedDealPage()
        journey.vault.saveDeal(
            com.toptomcruise.missy.v2.Deal.newBuilder()
                .setWorkspaceId("ws_dev_e2e")
                .setDealId("${BACK_DEAL}_2")
                .setBrandId(BACK_BRAND)
                .setBrandDisplayName("返回測試品牌")
                .setShortName("第二個返回案")
                .setRevision(1)
                .build(),
        )
        showJourney()
        presenterState.value.openBrand(BACK_BRAND)
        compose.waitUntilAtLeastOneExists(hasTestTag("deal-open-card:$BACK_DEAL"), 10_000)
        compose.onNodeWithTag("deal-open-card:${BACK_DEAL}_2").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(T1Screen.Deal, currentScreen())
        pressSystemBack()

        assertEquals(T1Screen.Brand, currentScreen())
        compose.onNodeWithTag("deal-open-card:${BACK_DEAL}_2").assertExists()
        compose.onNodeWithTag("deal-open-card:$BACK_DEAL").assertExists()
    }

    /** 列舉所有頁面：新增一個 T1Screen 沒寫怎麼進去就編不過，進去後按返回不可以離開 App。 */
    @Test
    fun noPageExceptHomeLeavesTheAppOnBack() {
        seedDealPage()
        showJourney()
        val presenter = presenterState.value
        val draftId = journey.draft.draftId
        for (screen in T1Screen.entries) {
            presenter.backHome()
            compose.waitForIdle()
            when (screen) {
                T1Screen.Home -> Unit
                T1Screen.Recording -> presenter.openRecording()
                T1Screen.Processing -> presenter.openProcessing(journey.draft.recordingId)
                T1Screen.Draft -> presenter.openDraftById(draftId, DraftTab.Summary)
                T1Screen.Pager -> presenter.openPagerById(draftId)
                T1Screen.Transcript -> presenter.openTranscript(journey.draft.recordingId)
                T1Screen.Due -> presenter.openTodoById(journey.draft.todosList.first().todoId)
                T1Screen.Settings -> presenter.openSettings()
                T1Screen.Armed -> presenter.openArmedPage()
                T1Screen.BrandList -> presenter.openBrands()
                T1Screen.Brand -> presenter.openBrand(BACK_BRAND)
                T1Screen.Deal -> {
                    presenter.openBrands()
                    presenter.openBrand(BACK_BRAND)
                    awaitPage { presenter.ui.value.brandPage?.brandId == BACK_BRAND }
                    presenter.openDeal(BACK_DEAL)
                }
                T1Screen.CallRecording -> presenter.openCallHelperPage()
                T1Screen.Skipped -> presenter.openSkippedCalls()
                T1Screen.CompanyInfo -> presenter.companyPage.open()
                // 會前準備需要真實行事曆行程，返回路徑在 MeetingPrepJourneyTest 驗證。
                T1Screen.MeetingPrep -> continue
            }
            awaitPage { currentScreen() == screen }
            compose.waitForIdle()
            val leaves = !compose.activity.onBackPressedDispatcher.hasEnabledCallbacks()
            assertEquals("$screen 按返回是否離開 App", screen == T1Screen.Home, leaves)
            if (screen == T1Screen.Home) continue
            pressSystemBack()
            assertNotEquals("$screen 按返回要真的換頁", screen, currentScreen())
        }
        presenter.openSettings()
        presenter.openCalendarSettings()
        compose.waitForIdle()
        pressSystemBack()
        assertEquals("行事曆設定只關掉自己", CalendarPage.NONE, presenter.ui.value.calendarPage)
        assertEquals(T1Screen.Settings, currentScreen())
    }

    /** 票 #339：略過的通話頁按返回回首頁；從它點出去的頁，返回要回到它。 */
    @Test
    fun skippedCallsPageBacksToWhereItCameFrom() {
        seedDealPage()
        showJourney()
        val presenter = presenterState.value

        presenter.openSkippedCalls()
        awaitPage { currentScreen() == T1Screen.Skipped }
        pressSystemBack()
        assertEquals(T1Screen.Home, currentScreen())

        presenter.openSkippedCalls()
        awaitPage { currentScreen() == T1Screen.Skipped }
        presenter.openArmedPage()
        awaitPage { currentScreen() == T1Screen.Armed }
        pressSystemBack()
        assertEquals("待錄是從略過清單點進去的", T1Screen.Skipped, currentScreen())
        tapTopBack()
        assertEquals(T1Screen.Home, currentScreen())
    }

    private fun currentScreen(): T1Screen = presenterState.value.ui.value.screen

    private fun awaitPage(predicate: () -> Boolean) {
        runCatching { compose.waitUntil(10_000) { predicate() } }
        compose.waitForIdle()
        val ui = presenterState.value.ui.value
        assertTrue("頁面沒到：${ui.screen} brand=${ui.brandPage?.brandId} draft=${ui.draft?.draftId} notice=${ui.notice?.message}", predicate())
    }

    private fun pressSystemBack() {
        // 剛換頁：等畫面照新的一頁組好，返回處理才接得上。
        compose.waitForIdle()
        compose.runOnUiThread {
            val dispatcher = compose.activity.onBackPressedDispatcher
            assertTrue("按返回會離開 App（${currentScreen()}）", dispatcher.hasEnabledCallbacks())
            dispatcher.onBackPressed()
        }
        compose.waitForIdle()
    }

    private fun tapTopBack() {
        compose.onNode(hasContentDescription("返回") and hasClickAction()).performClick()
        compose.waitForIdle()
    }

    /** 換訂閱要靠主執行緒跑排隊的工作；只讀狀態值的等待不會讓它跑，每一輪都先讓畫面閒下來。 */
    private fun awaitSettled(predicate: () -> Boolean) {
        compose.waitUntil(10_000) {
            compose.waitForIdle()
            predicate()
        }
    }

    private fun seedDealPage() {
        journey.seedReadyDraft()
        journey.vault.saveDeal(
            com.toptomcruise.missy.v2.Deal.newBuilder()
                .setWorkspaceId("ws_dev_e2e")
                .setDealId(BACK_DEAL)
                .setBrandId(BACK_BRAND)
                .setBrandDisplayName("返回測試品牌")
                .setShortName("返回測試案")
                .setRevision(1)
                .build(),
        )
    }

    private fun stopRecordingFromUi() {
        compose.onNode(hasText("停止") and hasClickAction()).performClick()
        waitForText("停止錄音？")
        compose.onAllNodes(hasText("停止") and hasClickAction()).let { nodes ->
            nodes[nodes.fetchSemanticsNodes().lastIndex].performClick()
        }
    }

    private fun showJourney(presenter: T1Presenter = journey.newPresenter()) {
        presenterState = mutableStateOf(presenter)
        compose.setContent {
            MissyTheme {
                key(presenterGeneration.intValue) { T1App(presenterState.value) }
            }
        }
    }

    private fun openSeededDraft(tab: DraftTab = DraftTab.Summary) {
        presenterState.value.openDraftById(journey.draft.draftId, tab)
    }

    private fun openStoppedTodos(): Draft {
        val stopped = journey.seedStoppedTodos()
        showJourney()
        presenterState.value.openDraftById(stopped.draftId, DraftTab.Todo)
        waitForText("停住的待辦 0")
        return stopped
    }

    /** 讓重試的補拉停在半路，才能看到「正在送出」；完成後以離線失敗收尾。 */
    private fun holdRetryPull(): CompletableDeferred<Unit> {
        val gate = CompletableDeferred<Unit>()
        journey.api.getDraftGate = gate
        journey.api.getDraftFailure = true
        return gate
    }

    private fun hitRetry() {
        compose.onAllNodes(hasText("再送一次") and hasClickAction())[0].performScrollTo().performClick()
    }

    /** 這張卡現在顯示的三態；只用來等畫面跟上資料層，不拿它當結果斷言。 */
    private fun todoSyncOf(todoId: String): MutationSyncView? {
        shadowOf(Looper.getMainLooper()).idle()
        return presenterState.value.ui.value.draft?.todoSync?.get(todoId)
    }

    private fun saveOtherDraft() {
        journey.vault.saveDraft(
            journey.draft.toBuilder()
                .setDraftId("draft_retry_other")
                .setRecordingId("rec_retry_other")
                .clearLetters()
                .clearPending()
                .clearTodos()
                .clearItems()
                .setSummary(journey.draft.summary.toBuilder().setConclusion("另一份草稿的結論"))
                .build(),
        )
    }

    private fun switchToOtherDraft() {
        saveOtherDraft()
        presenterState.value.backHome()
        waitForText("會後草稿好了")
        presenterState.value.openDraftById("draft_retry_other", DraftTab.Summary)
        waitForText("另一份草稿的結論")
    }

    private fun returnToStopped(stopped: Draft) {
        presenterState.value.backHome()
        waitForText("會後草稿好了")
        presenterState.value.openDraftById(stopped.draftId, DraftTab.Todo)
        waitForText("停住的待辦 0")
    }

    /** 模擬 App 重開：舊 presenter 的 scope 停掉，新 presenter 從 Vault 重新載入同一份草稿。 */
    private fun rebuildTo(tab: DraftTab, draftId: String = journey.draft.draftId) {
        val next = journey.newPresenter()
        next.openDraftById(draftId, tab)
        presenterGeneration.intValue++
        presenterState.value = next
        compose.waitForIdle()
    }

    private fun openTab(label: String) {
        compose.onNode(hasTextExact(label) and hasClickAction() and isTab())
            .performScrollTo()
            .performClick()
        compose.waitForIdle()
    }

    private fun isTab(): SemanticsMatcher =
        SemanticsMatcher("Role 是 Tab") { node ->
            node.config.getOrNull(SemanticsProperties.Role) == androidx.compose.ui.semantics.Role.Tab
        }

    private fun assertTabsAt(scale: Float) {
        journey.seedReadyDraft()
        val overflow = mutableStateListOf<String>()
        presenterState = mutableStateOf(journey.newPresenter())
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, scale),
                LocalTextOverflowProbe provides overflow,
            ) {
                MissyTheme {
                    key(presenterGeneration.intValue) { T1App(presenterState.value) }
                }
            }
        }
        presenterState.value.openDraftById(journey.draft.draftId, DraftTab.Summary)
        waitForText("客戶痛點明確")

        visibleDraftTabs(remoteOnly = false).forEach { tab ->
            overflow.clear()
            presenterState.value.setDraftTab(tab)
            compose.waitForIdle()
            waitForText(marker(tab))
            compose.waitForIdle()
            assertTrue("${tab.name} @$scale 有文字被截斷：${overflow.joinToString(" | ")}", overflow.isEmpty())
            assertNoOverlappingText("${tab.name} @$scale")
        }
    }

    private fun marker(tab: DraftTab): String = when (tab) {
        DraftTab.Summary, DraftTab.Meddic -> "客戶痛點明確"
        DraftTab.Todo -> journey.draft.todosList.first().text
        DraftTab.Mail -> journey.draft.lettersList.first { it.channel.name == "LETTER_CHANNEL_EMAIL" }.subject
        DraftTab.Transcript -> journey.lines().first().text
    }

    private fun assertNoOverlappingText(label: String) {
        val nodes = compose.onAllNodes(
            SemanticsMatcher.keyIsDefined(SemanticsProperties.Text),
            useUnmergedTree = true,
        ).fetchSemanticsNodes()
        val texts = nodes.filter { it.children.isEmpty() }
            .mapNotNull { node ->
                val value = node.config.getOrNull(SemanticsProperties.Text).orEmpty()
                    .joinToString("") { it.text }
                    .replace("\u2060", "")
                    .takeIf { it.isNotBlank() }
                    ?: return@mapNotNull null
                value to node.boundsInRoot
            }
            .filter { it.second.width > 0f && it.second.height > 0f }
            // 滑卡的左右托盤文字藏在卡片底下，語意樹仍看得到；它們不是可見文字。
            .filter { it.first !in swipeTrayLabels }
        for (i in texts.indices) {
            for (j in i + 1 until texts.size) {
                val a = texts[i].second
                val b = texts[j].second
                val left = maxOf(a.left, b.left)
                val right = minOf(a.right, b.right)
                val top = maxOf(a.top, b.top)
                val bottom = minOf(a.bottom, b.bottom)
                assertTrue(
                    "$label 文字重疊：${texts[i].first} $a / ${texts[j].first} $b",
                    right - left <= 1f || bottom - top <= 1f,
                )
            }
        }
    }

    private fun hasTextExact(text: String): SemanticsMatcher =
        SemanticsMatcher("文字等於 $text") { node ->
            val values = node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }.toMutableList()
            node.config.getOrNull(SemanticsProperties.EditableText)?.text?.let { values += it }
            values.any { normalize(it) == normalize(text) }
        }

    private fun hasCustomAction(label: String): SemanticsMatcher =
        SemanticsMatcher("有自訂動作 $label") { node ->
            !node.config.isMergingSemanticsOfDescendants &&
                node.config.getOrNull(SemanticsActions.CustomActions)?.any { it.label == label } == true
        }

    /** 等 presenter 的畫面狀態跟上（背景快照是另一條協程，不能只看 compose idle）。 */
    private fun waitForPresenter(condition: (T1Ui) -> Boolean) {
        repeat(500) {
            compose.waitForIdle()
            if (condition(presenterState.value.ui.value)) return
            Thread.sleep(10)
        }
        error("畫面狀態沒有跟上：${presenterState.value.ui.value.home}")
    }

    // 票 #320：看過甲場逐字稿再開乙場，每一步都只看得到乙場。
    @Test
    fun otherRecordingProcessingPageNeverShowsThePreviousTranscript() {
        journey.seedReadyDraft()
        val other = journey.seedOtherRecording("乙場專屬：先做三個月試行")
        showJourney()
        openFirstTranscript()

        presenterState.value.openProcessing(other)
        // 換場當下舊逐字稿就退場，不等新的讀回來。
        assertTrue(presenterState.value.ui.value.transcript?.recordingId != journey.draft.recordingId)
        waitForText("乙場專屬")
        assertOnlyOtherRecording(other)

        // 甲場草稿在背景換版，也不可以把乙場處理頁換回甲場。
        journey.vault.saveDraft(
            journey.draft.toBuilder()
                .setSummary(journey.draft.summary.toBuilder().setConclusion("甲場背景更新"))
                .build(),
        )
        repeat(20) {
            compose.waitForIdle()
            Thread.sleep(10)
        }
        assertOnlyOtherRecording(other)
    }

    @Test
    fun otherRecordingWithoutTranscriptShowsProcessingNotThePreviousTranscript() {
        journey.seedReadyDraft()
        val other = journey.seedOtherRecording(null)
        showJourney()
        openFirstTranscript()

        presenterState.value.openProcessing(other)
        waitForText("正在轉逐字稿")
        assertNoFirstRecording()
        compose.onAllNodes(hasText("已轉好的逐字稿")).assertCountEquals(0)

        presenterState.value.openTranscript(other)
        waitForText("逐字稿還在轉")
        assertNoFirstRecording()
    }

    @Test
    fun otherRecordingTranscriptAndDraftShowOnlyItsOwnLines() {
        journey.seedReadyDraft()
        val other = journey.seedOtherRecording("乙場專屬：先做三個月試行")
        showJourney()
        openFirstTranscript()

        presenterState.value.openProcessing(other)
        waitForText("乙場專屬")
        presenterState.value.openTranscript(other)
        waitForText("乙場專屬")
        assertOnlyOtherRecording(other)

        // 乙場草稿做好了：看過甲場再開乙場草稿。
        journey.vault.saveDraft(
            journey.draft.toBuilder()
                .setDraftId("draft_other")
                .setRecordingId(other)
                .clearLetters()
                .clearPending()
                .clearTodos()
                .clearItems()
                .setSummary(journey.draft.summary.toBuilder().setConclusion("乙場的結論"))
                .build(),
        )
        openFirstTranscript()
        presenterState.value.openDraftById("draft_other", DraftTab.Transcript)
        waitForText("乙場專屬")
        assertOnlyOtherRecording(other)
    }

    private fun openFirstTranscript() {
        presenterState.value.openDraftById(journey.draft.draftId, DraftTab.Transcript)
        waitForText("甲場專屬")
        presenterState.value.backHome()
    }

    private fun assertNoFirstRecording() {
        compose.waitForIdle()
        compose.onAllNodes(hasText("甲場專屬")).assertCountEquals(0)
        assertTrue(presenterState.value.ui.value.transcript?.recordingId != journey.draft.recordingId)
    }

    private fun assertOnlyOtherRecording(other: String) {
        assertNoFirstRecording()
        waitForText("乙場專屬")
        assertEquals(other, presenterState.value.ui.value.transcript?.recordingId)
    }

    private fun waitForText(text: String) {
        compose.waitUntilAtLeastOneExists(hasText(text), 10_000)
    }

    /**
     * 首頁現在也會列出同一件待辦，同一句文字在首頁就找得到；
     * 等單件頁真的換上來、首頁退場，才能按那一頁的動作。
     */
    private fun waitForDueScreen() {
        compose.waitUntilAtLeastOneExists(hasTestTag("missy-screen:Due"), 10_000)
        compose.waitUntil(10_000) {
            compose.onAllNodes(hasTestTag("missy-screen:Home")).fetchSemanticsNodes().isEmpty()
        }
    }

    private fun hasText(text: String): SemanticsMatcher =
        SemanticsMatcher("文字包含 $text") { node ->
            val values = node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }.toMutableList()
            node.config.getOrNull(SemanticsProperties.EditableText)?.text?.let { values += it }
            values.any { normalize(it).contains(normalize(text)) }
        }

    private fun normalize(text: String): String = text.replace("\u2060", "").replace("\u00A0", " ")

    // ---------------------------------------------------------------- 測試替身

    private class FakeSession(
        var saved: SessionPair? = SessionPair(token = "test-token", workspaceId = "ws_dev_e2e"),
    ) : SessionAccess {
        /** 過期記號跟真的 SessionStore 一樣：配著登入存，換了登入就清掉。 */
        private var markedExpired = false

        override fun session(): SessionPair? = saved
        override fun deviceId(): String = "device_e2e"
        override fun save(session: SessionPair) {
            saved = session
            markedExpired = false
        }

        override fun clear() {
            saved = null
            markedExpired = false
        }

        override fun markExpired() {
            markedExpired = true
        }

        override fun expired(): Boolean = markedExpired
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
        const val BACK_BRAND = "brand_back"
        const val BACK_DEAL = "deal_back"
    }

    private inner class Journey {
        val context: Context = ApplicationProvider.getApplicationContext()
        init {
            // 手機開了通知權限：改期限成功後才會說「那天早上再提醒你一次」。
            org.robolectric.Shadows.shadowOf(ApplicationProvider.getApplicationContext<Application>())
                .grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        }
        val clock = FixedClock(1_766_000_000_000L)
        var storageBytes = Long.MAX_VALUE / 4
        val vault: Vault = testVault(clock)
        val api = FakeCloudApi()
        val dir: File = TestDatabaseDirs.newDir("journey-")
        val repositoryScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        private var presenterScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val session = FakeSession()
        val auth = AuthRepository(
            api = api,
            session = session,
            googleToken = { _, _ -> "id-token" },
            clientId = "client-id",
        )
        val editor = DraftEditor(vault, api, clock, schedule = {})
        val uploader = SegmentUploader(api) { vault.rememberedTerms() }
        val network = FakeNetwork()
        val coordinator = ProcessingCoordinator(
            vault = vault,
            api = api,
            uploader = uploader,
            clock = clock,
            timezone = { "Asia/Taipei" },
            onDraftReady = {},
        )
        val repository = MissyRepository(
            vault = vault,
            editor = editor,
            processor = coordinator,
            clock = clock,
            appContext = context,
            connectivity = network,
            workspaceId = "ws_dev_e2e",
            deviceId = { "device_e2e" },
            auth = auth,
            recovery = RecordingRecovery(dir, vault),
            scope = repositoryScope,
            zone = { java.time.ZoneId.of("Asia/Taipei") },
            storageAvailableBytes = { storageBytes },
        )
        val sender = LegacyWriteDrain(
            vault = vault,
            api = api,
            clock = clock,
            onReceipt = { mutation, receipt -> editor.applyReceipt(mutation, receipt) },
            onRejected = { mutation, serverRevision -> editor.onMutationRejected(mutation, serverRevision) },
        )
        val draft: Draft = run {
            val json = jar("e2e-draft.json")
            Draft.newBuilder().also { ProtoJson.parseInto(json, it) }.build()
        }
        private val audio = wav(File(dir, "segment.wav"))

        fun startRecordingOnScreen(): T1Presenter {
            api.draft = draft
            api.uploadResponse = uploadResponse(draft)
            seedRecording()
            RecorderState.capturing = true
            RecordingRuntime.begin(draft.recordingId)
            RecordingRuntime.publish(
                RecordingRuntime.Live(
                    recordingId = draft.recordingId,
                    workspaceId = draft.workspaceId,
                    startedAtMs = clock.nowMs() - 97_610,
                    elapsedMs = 97_610,
                    segmentsSaved = 1,
                    silencedSinceMs = null,
                    levels = listOf(0.2f, 0.5f, 0.8f),
                    autoStopAtMs = clock.nowMs() + 3 * 60 * 60_000,
                ),
            )
            return newPresenter()
        }

        fun seedShortRecording(elapsedMs: Long) {
            api.draft = draft
            api.uploadResponse = uploadResponse(draft)
            vault.saveSession(
                Recording_session(
                    recording_id = draft.recordingId,
                    workspace_id = draft.workspaceId,
                    device_id = "device_e2e",
                    meeting_id = "",
                    brand_id = "",
                    started_at = clock.nowMs() - elapsedMs,
                    ended_at = null,
                    duration_ms = 0L,
                    segment_count = 1L,
                    consent_version = 0L,
                    audio_expires_at = clock.nowMs() + 7L * 24 * 60 * 60_000,
                    transcript_expires_at = clock.nowMs() + 30L * 24 * 60 * 60_000,
                    interrupted_at = null,
                ),
            )
            vault.saveSegment(
                Recording_segment(
                    recording_id = draft.recordingId,
                    idx = 0L,
                    start_ms = 0L,
                    end_ms = elapsedMs,
                    file_path = audio.absolutePath,
                    local_digest = draft.summary.pointsList.first().sourceRef.localDigest,
                    state = ProcessingCoordinator.PHASE_LOCAL,
                    attempts = 0L,
                    failure = null,
                    transcribed_at = null,
                    audio_removed = 0L,
                ),
            )
        }

        fun startShortRecordingOnScreen(elapsedMs: Long): T1Presenter {
            seedShortRecording(elapsedMs)
            RecorderState.capturing = true
            RecordingRuntime.begin(draft.recordingId)
            RecordingRuntime.publish(
                RecordingRuntime.Live(
                    recordingId = draft.recordingId,
                    workspaceId = draft.workspaceId,
                    startedAtMs = clock.nowMs() - elapsedMs,
                    elapsedMs = elapsedMs,
                    segmentsSaved = 1,
                    silencedSinceMs = null,
                    levels = listOf(0.2f, 0.5f, 0.8f),
                    autoStopAtMs = clock.nowMs() + 3 * 60 * 60_000,
                ),
            )
            return newPresenter()
        }

        fun discardShortRecordingAndEnd(recordingId: String) {
            RecorderState.capturing = false
            val discarded = checkNotNull(repository.discardShortRecording(recordingId))
            RecordingRuntime.reportShortDiscarded(discarded)
            RecordingRuntime.end(recordingId)
        }

        fun finishRecordingAndProcess() {
            RecorderState.capturing = false
            RecordingRuntime.end(draft.recordingId)
            vault.finishSession(
                recordingId = draft.recordingId,
                endedAt = clock.nowMs(),
                durationMs = 97_610,
                segmentCount = 1,
                interruptedAt = null,
            )
            val outcome = runBlocking { coordinator.process(draft.recordingId) }
            assertTrue("process outcome=$outcome", outcome is com.toptomcruise.missy.v2.data.upload.ProcessOutcome.Ready)
            assertEquals("READY", vault.processing(draft.recordingId)?.phase)
        }

        fun seedReadyDraft(withTranscript: Boolean = true, saveDraft: Boolean = true) {
            seedRecording()
            vault.updateSegment(
                recordingId = draft.recordingId,
                index = 0,
                state = ProcessingCoordinator.PHASE_TRANSCRIBED,
                attempts = 1,
                failure = null,
                transcribedAt = clock.nowMs(),
                audioRemoved = false,
            )
            vault.finishSession(
                recordingId = draft.recordingId,
                endedAt = clock.nowMs(),
                durationMs = 97_610,
                segmentCount = 1,
                interruptedAt = null,
            )
            if (withTranscript) {
                buildTranscriptLines(draft).forEachIndexed { index, line ->
                    vault.appendTranscriptLine(
                        recordingId = draft.recordingId,
                        ordinal = index,
                        segmentIndex = 0,
                        speakerLabel = line.speakerLabel,
                        startMs = line.startMs,
                        endMs = line.endMs,
                        text = line.text,
                    )
                }
                vault.saveTranscriptMeta(
                    recordingId = draft.recordingId,
                    durationMs = 97_610,
                    segmentCount = 1,
                    missingRanges = "",
                    completedAt = clock.nowMs(),
                )
            }
            api.draft = draft
            // 之後補傳的段也要有逐字稿回應（真的雲端會回）。
            api.uploadResponse = uploadResponse(draft)
            if (!saveDraft) return
            vault.saveDraft(draft)
            vault.putProcessing(draft.recordingId, ProcessingCoordinator.PHASE_READY, draft.draftId)
        }

        /** 1 封 email（可關）、1 則 LINE、2 張待辦、3 題待查：首頁、逐項處理與收據共用件數。 */
        fun seedCountedDraft(includeEmail: Boolean = true): Draft {
            seedRecording()
            vault.finishSession(
                recordingId = draft.recordingId,
                endedAt = clock.nowMs(),
                durationMs = 97_610,
                segmentCount = 1,
                interruptedAt = null,
            )
            val counted = draft.toBuilder()
                .setDraftId("draft_counts")
                .clearPending()
                .clearTodos()
                .clearLetters()
                .addAllPending(
                    (1..3).map { index ->
                        pendingQuestion {
                            workspaceId = draft.workspaceId
                            pendingId = "pending_count_$index"
                            draftId = "draft_counts"
                            questionKey = "count_$index"
                            reason = "第 $index 題待查"
                            status = PendingStatus.PENDING_STATUS_OPEN
                            revision = 1
                        }
                    },
                )
                .addAllTodos(
                    (1..2).map { index ->
                        todoCard {
                            workspaceId = draft.workspaceId
                            todoId = "todo_count_$index"
                            draftId = "draft_counts"
                            text = "第 $index 張待辦"
                            state = TodoState.TODO_STATE_SUGGESTED
                            revision = 1
                        }
                    },
                )
                .apply {
                    if (includeEmail) {
                        addLetters(
                            letter {
                                workspaceId = draft.workspaceId
                                letterId = "letter_count_email"
                                draftId = "draft_counts"
                                channel = LetterChannel.LETTER_CHANNEL_EMAIL
                                revision = 1
                                subject = "唯一一封 email"
                                paragraphs.add(letterParagraph { text = "Email 訊息留在信稿分頁" })
                            },
                        )
                    }
                }
                .addLetters(
                    letter {
                        workspaceId = draft.workspaceId
                        letterId = "letter_count_line"
                        draftId = "draft_counts"
                        channel = LetterChannel.LETTER_CHANNEL_LINE
                        revision = 1
                        paragraphs.add(letterParagraph { text = "LINE 訊息留在全文分頁" })
                    },
                )
                .build()
            vault.saveDraft(counted)
            vault.putProcessing(draft.recordingId, ProcessingCoordinator.PHASE_READY, counted.draftId)
            api.draft = counted
            return counted
        }

        /** 四種本機狀態各一張停住的待辦（版本衝突），首頁與逐項處理都要看得到。 */
        fun seedStoppedTodos(): Draft {
            seedRecording()
            vault.finishSession(
                recordingId = draft.recordingId,
                endedAt = clock.nowMs(),
                durationMs = 97_610,
                segmentCount = 1,
                interruptedAt = null,
            )
            val draftId = "draft_stopped"
            val specs = listOf(
                "todo_stopped_open" to TodoState.TODO_STATE_SUGGESTED,
                "todo_stopped_added" to TodoState.TODO_STATE_ADDED,
                "todo_stopped_snoozed" to TodoState.TODO_STATE_SNOOZED,
                "todo_stopped_removed" to TodoState.TODO_STATE_DISMISSED,
            )
            val saved = draft.toBuilder()
                .setDraftId(draftId)
                .clearPending()
                .clearTodos()
                .clearLetters()
                .addAllTodos(
                    specs.mapIndexed { index, (todoId, state) ->
                        todoCard {
                            workspaceId = draft.workspaceId
                            this.todoId = todoId
                            this.draftId = draftId
                            text = "停住的待辦 $index"
                            this.state = state
                            revision = 1
                        }
                    },
                )
                .build()
            vault.saveDraft(saved)
            vault.putProcessing(draft.recordingId, ProcessingCoordinator.PHASE_READY, saved.draftId)
            saved.todosList.forEachIndexed { index, todo ->
                vault.seedLegacyWrite(
            LegacyWrite(
                        clientMutationId = "cm_stopped_$index",
                        entityId = todo.todoId,
                        route = MutationRoute.TODO_ACTION,
                        field = "state",
                        bodyJson = ProtoJson.write(TodoAction.newBuilder().build()),
                        status = LegacyWriteStatus.REJECTED,
                        attempts = 1,
                        lastError = "conflict",
                        preImageJson = ProtoJson.write(
                            todo.toBuilder().setState(TodoState.TODO_STATE_SUGGESTED).build(),
                        ),
                        createdAt = clock.nowMs() + index,
                    ),
                )
            }
            api.draft = saved
            return saved
        }

        fun markCountedDraftHandled(counted: Draft) {
            vault.markDraftRead(counted.draftId, java.time.Instant.ofEpochMilli(clock.nowMs()).toString())
            counted.pendingList.forEach { pending ->
                val card = vault.pendingCard(pending.pendingId) ?: return@forEach
                vault.updatePending(
                    card.withStatus(PendingStatus.PENDING_STATUS_ANSWERED)
                        .withRevision(card.revision + 1)
                        .withAnswer("ok"),
                )
            }
            counted.todosList.forEach { todo ->
                vault.saveTodo(todo.toBuilder().setState(TodoState.TODO_STATE_ADDED).build())
            }
        }

        fun seedSilentRecording(durationMs: Long = 44_600): String {
            seedRecording()
            vault.finishSession(
                recordingId = draft.recordingId,
                endedAt = clock.nowMs(),
                durationMs = durationMs,
                segmentCount = 1,
                interruptedAt = null,
            )
            vault.putProcessing(
                draft.recordingId,
                ProcessingCoordinator.PHASE_FAILED,
                ProcessingCoordinator.DRAFT_EMPTY_TRANSCRIPT,
            )
            return draft.recordingId
        }

        fun silentAudioFile(): File = audio

        /** 票 #320：乙場錄音（轉寫中）；甲場另加一句只有它有的話，用來抓串場。 */
        fun seedOtherRecording(lineText: String?): String {
            val other = "rec_other"
            val first = draft.recordingId
            vault.appendTranscriptLine(
                recordingId = first,
                ordinal = vault.transcriptLines(first).size,
                segmentIndex = 0,
                speakerLabel = "講者 1",
                startMs = 90_000,
                endMs = 91_000,
                text = "甲場專屬：這句話只屬於第一場",
            )
            vault.saveSession(requireNotNull(vault.session(first)).copy(recording_id = other))
            val done = vault.segments(first).first().copy(recording_id = other)
            vault.saveSegment(done)
            // 還有一段沒轉完：處理頁才會列出已轉好的原話。
            vault.saveSegment(done.copy(idx = 1, state = ProcessingCoordinator.PHASE_LOCAL, transcribed_at = null))
            if (lineText != null) {
                vault.appendTranscriptLine(
                    recordingId = other,
                    ordinal = 0,
                    segmentIndex = 0,
                    speakerLabel = "講者 1",
                    startMs = 1_000,
                    endMs = 2_000,
                    text = lineText,
                )
            }
            vault.putProcessing(other, ProcessingCoordinator.PHASE_UPLOADING, "")
            return other
        }

        fun seedWaitingRecording(): String {
            seedRecording()
            vault.finishSession(
                recordingId = draft.recordingId,
                endedAt = clock.nowMs(),
                durationMs = 44_600,
                segmentCount = 1,
                interruptedAt = null,
            )
            vault.putProcessing(draft.recordingId, ProcessingCoordinator.PHASE_UPLOADING, "")
            return draft.recordingId
        }

        /** 第二段錄音：10 分鐘後才開始，檔內位置要用「來源時間減這段 start_ms」。 */
        fun addSecondSegment(): String {
            val recordingId = draft.recordingId
            vault.saveSegment(
                Recording_segment(
                    recording_id = recordingId,
                    idx = 1,
                    start_ms = 600_000,
                    end_ms = 1_200_000,
                    file_path = audio.absolutePath,
                    local_digest = "digest_second_segment",
                    state = ProcessingCoordinator.PHASE_TRANSCRIBED,
                    attempts = 1,
                    failure = null,
                    transcribed_at = clock.nowMs(),
                    audio_removed = 0,
                ),
            )
            val ordinal = vault.transcriptLines(recordingId).size
            vault.appendTranscriptLine(
                recordingId = recordingId,
                ordinal = ordinal,
                segmentIndex = 1,
                speakerLabel = "s2",
                startMs = 723_000,
                endMs = 750_000,
                text = "第二段錄音裡的第二句",
            )
            vault.saveTranscriptMeta(
                recordingId = recordingId,
                durationMs = 1_200_000,
                segmentCount = 2,
                missingRanges = "",
                completedAt = clock.nowMs(),
            )
            return recordingId
        }

        fun addSecondSegment(lineText: String): Pair<Long, String> {
            val digest = "digest_second_segment"
            vault.saveSegment(
                Recording_segment(
                    recording_id = draft.recordingId,
                    idx = 1,
                    start_ms = 600_000,
                    end_ms = 1_200_000,
                    file_path = audio.absolutePath,
                    local_digest = digest,
                    state = ProcessingCoordinator.PHASE_TRANSCRIBED,
                    attempts = 1,
                    failure = null,
                    transcribed_at = clock.nowMs(),
                    audio_removed = 0,
                ),
            )
            vault.appendTranscriptLine(
                recordingId = draft.recordingId,
                ordinal = 100,
                segmentIndex = 1,
                speakerLabel = "講者 1",
                startMs = 723_000,
                endMs = 750_000,
                text = lineText,
            )
            return 723_000L to digest
        }

        fun flushMutations() {
            // 票 #87／#108：完成、稍後、移除、加入與改期限回覆都是連網送出，按下先放 4 秒復原窗；
            // 窗過了由 Worker 的另一半送。測試照同一個順序跑，時間也一起走過去。
            clock.now += 4_000L
            runBlocking { sender.drain() }
            runBlocking { repository.flushOnlineTodoActions() }
            runBlocking { repository.flushOnlineDecisions() }
            runBlocking { repository.flushOnlineLetterActions() }
        }

        /** 401 會照 LegacyWriteDrain 的規則丟出來；測試要的是「佇列原封不動」。 */
        fun flushMutationsIgnoringFailure() {
            clock.now += 4_000L
            runCatching { runBlocking { sender.drain() } }
            runCatching { runBlocking { repository.flushOnlineTodoActions() } }
            runCatching { runBlocking { repository.flushOnlineDecisions() } }
        }

        /**
         * 雲端開始回 401。真的路徑是 ApiClient 收到 401 後回報給登入那一份（HTTP 那一半由
         * SessionExpiryTest 守）；這裡直接呼叫同一個入口，其餘全是產品程式。
         */
        fun expireSession() {
            api.expiredSession = true
            auth.observed(requireNotNull(session.saved).token, 401, null)
        }

        /** 第二段還沒傳：真的有音檔、真的停在 LOCAL，等登入後補傳。 */
        fun addPendingSegment() {
            vault.saveSegment(
                Recording_segment(
                    recording_id = draft.recordingId,
                    idx = 1,
                    start_ms = 600_000,
                    end_ms = 1_200_000,
                    file_path = audio.absolutePath,
                    local_digest = "digest_pending_segment",
                    state = ProcessingCoordinator.PHASE_LOCAL,
                    attempts = 0,
                    failure = null,
                    transcribed_at = null,
                    audio_removed = 0,
                ),
            )
            vault.putProcessing(draft.recordingId, ProcessingCoordinator.PHASE_UPLOADING, "")
        }

        /** 背景處理工作本體跑一輪；401 會丟出來，測試自己吞掉。 */
        fun processRecording() {
            runCatching { runBlocking { coordinator.process(draft.recordingId) } }
        }

        /** 同一個帳號登回來（真的走 AuthRepository → session）；雲端從此認這個登入。 */
        fun signInSameAccount() {
            api.expiredSession = false
            runBlocking { auth.signInWithGoogle { "sign:ws_dev_e2e" } }
        }

        /**
         * 登回來之後產品會做的事：修改排回送出佇列、沒傳完的場次排回處理。
         * 正式路徑是 Accounts.resync 叫醒這一組（SessionExpiryAccountsTest 守那一段）。
         */
        fun resumeAfterSignIn() {
            clock.now += 4_000L
            runBlocking { sender.drain() }
            runBlocking { repository.flushOnlineTodoActions() }
            runBlocking { coordinator.process(draft.recordingId) }
        }

        fun saveDraft(custom: Draft) {
            vault.saveDraft(custom)
            api.draft = custom
        }

        fun sentPendingAnswers(): List<PendingAnswer> = api.sentMutations
            .filter { it.route == MutationRoute.PENDING_ANSWER }
            .map { PendingAnswer.newBuilder().also { answer -> ProtoJson.parseInto(it.bodyJson, answer) }.build() }

        fun sentTodoReplies(): List<TodoAction> = api.sentMutations
            .filter { it.route == MutationRoute.TODO_ACTION }
            .mapNotNull { row ->
                runCatching { TodoAction.newBuilder().also { action -> ProtoJson.parseInto(row.bodyJson, action) }.build() }.getOrNull()
            }
            .filter { it.kind == TodoActionKind.TODO_ACTION_KIND_REPLY }

        /** 真的送出去的待辦動作（含完成）；body 的 entity 欄位不在 TodoAction 裡，對回佇列那一筆。 */
        fun sentTodoActions(): List<TodoAction> = api.sentMutations
            .filter { it.route == MutationRoute.TODO_ACTION }
            .mapNotNull { row ->
                runCatching {
                    val action = TodoAction.newBuilder().also { builder -> ProtoJson.parseInto(row.bodyJson, builder) }.build()
                    action.toBuilder().setMutation(action.mutation.toBuilder().setEntityId(row.entityId)).build()
                }.getOrNull()
            }

        fun today(): java.time.LocalDate =
            java.time.Instant.ofEpochMilli(clock.now).atZone(java.time.ZoneId.of("Asia/Taipei")).toLocalDate()

        fun seedDueTodos(): Draft {
            return seedDueTodos(2)
        }

        /** [count] 件今天到期、已加入的待辦，各自帶原話座標；照真實通知的形狀給單件頁。 */
        fun seedDueTodos(count: Int): Draft {
            seedReadyDraft()
            val today = today()
            val source = draft.summary.pointsList.first().sourceRef
            val titles = listOf("整理 POS 欄位對照表", "確認 91APP 訂單匯出格式", "安排首週遠端協助")
            val todos = titles.take(count).mapIndexed { index, title ->
                todoCard {
                    workspaceId = draft.workspaceId
                    todoId = "todo_due_$index"
                    draftId = draft.draftId
                    text = title
                    state = TodoState.TODO_STATE_ADDED
                    revision = 1
                    this.sourceRef = source
                    due = todoDue {
                        state = TodoDueState.TODO_DUE_STATE_FIXED
                        this.source = TodoDueSource.TODO_DUE_SOURCE_AGENT
                        dueDate = today.toString()
                    }
                }
            }
            val seeded = draft.toBuilder().clearTodos().addAllTodos(todos).build()
            saveDraft(seeded)
            return seeded
        }

        fun lines(): List<TranscriptSegment> = buildTranscriptLines(draft)

        /** App 整個重開：同一個資料庫，資料層與畫面邏輯全部重建，記憶體裡的東西都不留。 */
        fun restartApp(): T1Presenter {
            presenterScope.cancel()
            repositoryScope.cancel()
            presenterScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
            val reopened = MissyRepository(
                vault = vault,
                editor = DraftEditor(vault, api, clock, schedule = {}),
                processor = ProcessingCoordinator(
                    vault = vault,
                    api = api,
                    uploader = SegmentUploader(api) { vault.rememberedTerms() },
                    clock = clock,
                    timezone = { "Asia/Taipei" },
                    onDraftReady = {},
                ),
                clock = clock,
                appContext = context,
                connectivity = network,
                workspaceId = "ws_dev_e2e",
                deviceId = { "device_e2e" },
                auth = auth,
                recovery = RecordingRecovery(dir, vault),
                scope = presenterScope,
                zone = { java.time.ZoneId.of("Asia/Taipei") },
                storageAvailableBytes = { Long.MAX_VALUE / 4 },
            )
            return T1Presenter(reopened, auth, context, presenterScope)
        }

        fun newPresenter(): T1Presenter {
            presenterScope.cancel()
            presenterScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
            return T1Presenter(repository, auth, context, presenterScope)
        }

        fun close() {
            presenterScope.cancel()
            repositoryScope.cancel()
            dir.deleteRecursively()
        }

        private fun seedRecording() {
            vault.saveSession(
                Recording_session(
                    recording_id = draft.recordingId,
                    workspace_id = draft.workspaceId,
                    device_id = "device_e2e",
                    meeting_id = "",
                    brand_id = "",
                    started_at = clock.nowMs() - 97_610,
                    ended_at = null,
                    duration_ms = 97_610,
                    segment_count = 1,
                    consent_version = 3,
                    audio_expires_at = clock.nowMs() + 7L * 24 * 60 * 60_000,
                    transcript_expires_at = clock.nowMs() + 30L * 24 * 60 * 60_000,
                    interrupted_at = null,
                ),
            )
            vault.saveSegment(
                Recording_segment(
                    recording_id = draft.recordingId,
                    idx = 0,
                    start_ms = 0,
                    end_ms = 97_610,
                    file_path = audio.absolutePath,
                    local_digest = draft.summary.pointsList.first().sourceRef.localDigest,
                    state = ProcessingCoordinator.PHASE_LOCAL,
                    attempts = 0,
                    failure = null,
                    transcribed_at = null,
                    audio_removed = 0,
                ),
            )
        }

        private fun uploadResponse(draft: Draft): (FakeCloudApi.UploadCall) -> SegmentUploadResponse {
            val lines = buildTranscriptLines(draft)
            return { call ->
                segmentUploadResponse {
                    segment = recordingSegment {
                        workspaceId = draft.workspaceId
                        recordingId = call.recordingId
                        index = call.index
                        startMs = call.startMs
                        endMs = call.endMs
                        localDigest = call.digest
                        state = SegmentState.SEGMENT_STATE_TRANSCRIBED
                    }
                    text = lines.joinToString(" ") { it.text }
                    segments.addAll(lines)
                }
            }
        }

        private fun buildTranscriptLines(draft: Draft): List<TranscriptSegment> {
            val refs = buildList {
                addAll(draft.summary.pointsList.map { it.sourceRef })
                addAll(draft.evidenceList.flatMap { it.sourceRefsList })
                addAll(draft.todosList.map { it.sourceRef })
                addAll(draft.pendingList.map { it.nearestSourceRef })
            }
            return refs.filter { it.startMs > 0 }
                .distinctBy { it.startMs }
                .sortedBy { it.startMs }
                .mapIndexed { index, ref ->
                    transcriptSegment {
                        speakerLabel = if (index % 2 == 0) "講者 1" else "講者 2"
                        startMs = ref.startMs
                        endMs = ref.endMs
                        text = ref.excerpt.ifEmpty { "第 ${index + 1} 段" }
                    }
                }
        }

        private fun jar(name: String): String =
            javaClass.classLoader!!.getResourceAsStream(name)!!.bufferedReader().use { it.readText() }
    }

    private fun wav(file: File): File {
        val sampleRate = 16_000
        val frames = 16_000
        DataOutputStream(file.outputStream().buffered()).use { out ->
            out.writeBytes("RIFF")
            out.writeIntLe(36 + frames * 2)
            out.writeBytes("WAVE")
            out.writeBytes("fmt ")
            out.writeIntLe(16)
            out.writeShortLe(1)
            out.writeShortLe(1)
            out.writeIntLe(sampleRate)
            out.writeIntLe(sampleRate * 2)
            out.writeShortLe(2)
            out.writeShortLe(16)
            out.writeBytes("data")
            out.writeIntLe(frames * 2)
            repeat(frames) { out.writeShortLe(0) }
        }
        return file
    }

    private fun DataOutputStream.writeIntLe(value: Int) {
        writeByte(value and 0xff)
        writeByte(value shr 8 and 0xff)
        writeByte(value shr 16 and 0xff)
        writeByte(value shr 24 and 0xff)
    }

    private fun DataOutputStream.writeShortLe(value: Int) {
        writeByte(value and 0xff)
        writeByte(value shr 8 and 0xff)
    }
}
