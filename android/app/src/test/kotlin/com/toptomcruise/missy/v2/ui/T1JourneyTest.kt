package com.toptomcruise.missy.v2.ui

import android.app.Application
import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.SegmentState
import com.toptomcruise.missy.v2.SegmentUploadResponse
import com.toptomcruise.missy.v2.TranscriptSegment
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.testVault
import com.toptomcruise.missy.v2.data.auth.AuthRepository
import com.toptomcruise.missy.v2.data.auth.SessionAccess
import com.toptomcruise.missy.v2.data.auth.SessionIdentity
import com.toptomcruise.missy.v2.data.db.Recording_segment
import com.toptomcruise.missy.v2.data.db.Recording_session
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.draft.DraftEditor
import com.toptomcruise.missy.v2.data.net.ProtoJson
import com.toptomcruise.missy.v2.data.platform.NetworkMonitor
import com.toptomcruise.missy.v2.data.recording.RecorderState
import com.toptomcruise.missy.v2.data.recording.RecordingRecovery
import com.toptomcruise.missy.v2.data.recording.RecordingRuntime
import com.toptomcruise.missy.v2.data.state.MissyRepository
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import com.toptomcruise.missy.v2.data.upload.SegmentUploader
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import com.toptomcruise.missy.v2.recordingSegment
import com.toptomcruise.missy.v2.segmentUploadResponse
import com.toptomcruise.missy.v2.transcriptSegment
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.DataOutputStream
import java.io.File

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

    private val swipeTrayLabels = setOf("確認無誤", "稍後", "加入待辦", "核對寄出", "移除")

    @Before
    fun setUp() {
        RecordingRuntime.reset()
        RecorderState.capturing = false
        journey = Journey()
    }

    @After
    fun tearDown() {
        RecordingRuntime.reset()
        RecorderState.capturing = false
        journey.close()
    }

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
        compose.onNode(hasText("展開明細") and hasClickAction()).performScrollTo().performClick()
        waitForText("看全文")
        compose.onNode(hasText("看全文") and hasClickAction()).performScrollTo().performClick()
        waitForText("客戶痛點明確")
    }

    @Test
    fun readyDraftAppearsOnHomeInsteadOfProcessingCard() {
        journey.seedReadyDraft()
        compose.setContent { MissyTheme { T1App(journey.newPresenter()) } }

        waitForText("會後草稿好了")
        waitForText("客戶痛點明確")
    }

    @Test
    fun notificationPermissionIsAskedWhenRecordingStartsNotAtLaunch() {
        shadowOf(ApplicationProvider.getApplicationContext<Application>())
            .grantPermissions(android.Manifest.permission.RECORD_AUDIO)
        var requested = 0
        val presenter = journey.newPresenter()
        presenter.requestNotifications = { requested++ }

        assertEquals(0, requested)
        presenter.acceptConsent()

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

        openTab("MEDDIC")
        waitForText("12 間門市、8 萬會員")
        openTab("待辦 3")
        waitForText("寄出會員整合方案與報價給林經理")
        openTab("信稿")
        waitForText("會員整合方案與 12/22 會議安排")
        openTab("逐字稿")
        waitForText(journey.lines().first().text)
    }

    @Test
    fun missingRecipientEmailIsExplainedBeforeSend() {
        journey.seedReadyDraft()
        showJourney()
        openSeededDraft(DraftTab.Mail)
        waitForText("會員整合方案與 12/22 會議安排")

        waitForText("收件人還沒有 Email，補上才能寄出")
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
    }

    @Test
    fun pendingAnswerSurvivesPresenterRebuild() {
        journey.seedReadyDraft()
        showJourney()
        openSeededDraft()
        waitForText("客戶痛點明確")

        compose.onAllNodes(hasText("點這裡補") and hasClickAction())[0].performScrollTo().performClick()
        waitForText("確認無誤")
        compose.onAllNodes(hasText("確認無誤") and hasClickAction())[0].performScrollTo().performClick()
        waitForText("你確認這句沒問題")

        rebuildTo(DraftTab.Summary)
        waitForText("你確認這句沒問題")
    }

    @Test
    fun todoAddSnoozeUndoSurvivePresenterRebuild() {
        journey.seedReadyDraft()
        showJourney()
        openSeededDraft(DraftTab.Todo)
        val first = journey.draft.todosList[0]
        val second = journey.draft.todosList[1]
        waitForText(first.text)

        compose.onAllNodes(hasText("加入待辦") and hasClickAction()).let { nodes ->
            nodes[nodes.fetchSemanticsNodes().lastIndex].performScrollTo().performClick()
        }
        waitForText("已加入待辦")
        compose.onAllNodes(hasText("稍後") and hasClickAction()).let { nodes ->
            nodes[nodes.fetchSemanticsNodes().lastIndex].performScrollTo().performClick()
        }
        waitForText("已移到稍後")
        compose.onNode(hasText("復原") and hasClickAction()).performClick()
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
        waitForText("直接改聽錯的字")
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

    // ---------------------------------------------------------------- 旅程駕駛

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

    /** 模擬 App 重開：舊 presenter 的 scope 停掉，新 presenter 從 Vault 重新載入同一份草稿。 */
    private fun rebuildTo(tab: DraftTab) {
        val next = journey.newPresenter()
        next.openDraftById(journey.draft.draftId, tab)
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

        DraftTab.entries.forEach { tab ->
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
        DraftTab.Summary -> "客戶痛點明確"
        DraftTab.Meddic -> "12 間門市、8 萬會員"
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

    private fun waitForText(text: String) {
        compose.waitUntilAtLeastOneExists(hasText(text), 10_000)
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
        var token: String? = "test-token",
        var workspace: String? = "ws_dev_e2e",
    ) : SessionAccess {
        override fun token(): String? = token
        override fun workspaceId(): String? = workspace
        override fun save(token: String, workspaceId: String?) {
            this.token = token
            this.workspace = workspaceId
        }

        override fun clear() {
            token = null
            workspace = null
        }
    }

    private class FakeIdentity(
        private val workspace: String = "ws_dev_e2e",
        private val device: String = "device_e2e",
    ) : SessionIdentity {
        override fun workspaceId(): String = workspace
        override fun deviceId(): String = device
    }

    private class FakeNetwork : NetworkMonitor {
        private val state = MutableStateFlow(true)
        override val online: Flow<Boolean> = state
        override fun isOnlineNow(): Boolean = true
    }

    private inner class Journey {
        val context: Context = ApplicationProvider.getApplicationContext()
        val clock = FixedClock(1_766_000_000_000L)
        val vault: Vault = testVault(clock)
        val api = FakeCloudApi()
        val dir: File = java.nio.file.Files.createTempDirectory("missy-journey").toFile()
        val repositoryScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        private var presenterScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val auth = AuthRepository(
            api = api,
            session = FakeSession(),
            googleToken = { _, _ -> "id-token" },
            clientId = "client-id",
        )
        val editor = DraftEditor(vault, api, clock, schedule = {})
        val uploader = SegmentUploader(api) { vault.rememberedTerms() }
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
            connectivity = FakeNetwork(),
            sessionStore = FakeIdentity(),
            auth = auth,
            recovery = RecordingRecovery(dir, vault),
            scope = repositoryScope,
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

        fun seedReadyDraft(withTranscript: Boolean = true) {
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
            vault.saveDraft(draft)
            vault.putProcessing(draft.recordingId, ProcessingCoordinator.PHASE_READY, draft.draftId)
        }

        fun lines(): List<TranscriptSegment> = buildTranscriptLines(draft)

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
