package com.toptomcruise.missy.v2.ui

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.ListenableWorker
import com.toptomcruise.missy.v2.data.account.AccountSwitchTestBase
import com.toptomcruise.missy.v2.data.account.TestWorkApp
import com.toptomcruise.missy.v2.data.db.Recording_segment
import com.toptomcruise.missy.v2.data.db.Recording_session
import com.toptomcruise.missy.v2.data.db.TranscriptLineInput
import com.toptomcruise.missy.v2.data.domain.Retention
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import com.toptomcruise.missy.v2.data.upload.processingWork
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 票 #402：處理進度畫面走真的資料層：三輪失敗後有「再試一次」，「比平常久一點」從開始整理算。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = TestWorkApp::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class DraftRetryUiTest : AccountSwitchTestBase() {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val presenterScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    override val appClock: com.toptomcruise.missy.v2.data.time.Clock get() = clock

    private val workspace = "ws_retry"
    private val recordingId = "rec_retry"
    private val cloudFailure = ApiException("upstream_unavailable", 502, "摘要服務暫時不可用")

    @After
    fun tearDown() {
        presenterScope.cancel()
    }

    /** 一場一小時、逐字稿已經轉好、等著整理的會議。 */
    private fun meetingReadyToDraft(app: com.toptomcruise.missy.v2.data.AppContainer) {
        val vault = app.currentAccount().vault
        val started = clock.now - 3_600_000
        vault.saveSession(
            Recording_session(
                recording_id = recordingId,
                workspace_id = workspace,
                device_id = "device_test",
                meeting_id = "meeting_retry",
                brand_id = "",
                started_at = started,
                ended_at = clock.now,
                duration_ms = 3_600_000,
                segment_count = 1,
                consent_version = 3,
                audio_expires_at = Retention.audioExpiresAt(started),
                transcript_expires_at = Retention.transcriptExpiresAt(started),
                interrupted_at = null,
            ),
        )
        vault.saveSegment(
            Recording_segment(
                recording_id = recordingId,
                idx = 0,
                start_ms = 0,
                end_ms = 3_600_000,
                file_path = "unused",
                local_digest = "sha256:retry",
                state = ProcessingCoordinator.PHASE_LOCAL,
                attempts = 0,
                failure = null,
                transcribed_at = null,
                audio_removed = 0,
            ),
        )
        vault.replaceSegmentTranscript(
            recordingId = recordingId,
            segmentIndex = 0,
            lines = listOf(TranscriptLineInput(speakerLabel = "講者 1", startMs = 0, endMs = 1_200, text = "我們先用POS。")),
            state = ProcessingCoordinator.PHASE_TRANSCRIBED,
            attempts = 1,
            failure = null,
            transcribedAt = clock.now,
            audioRemoved = false,
        )
    }

    private fun run(app: com.toptomcruise.missy.v2.data.AppContainer): ListenableWorker.Result =
        runBlocking { processingWork(app.accounts, workspace, recordingId) }

    private fun show(app: com.toptomcruise.missy.v2.data.AppContainer): T1Presenter {
        val presenter = T1Presenter(app.account?.repository, app.auth, context, presenterScope)
        compose.setContent { MissyTheme { T1AccountHost(app.accounts, presenter) } }
        presenter.openProcessing(recordingId)
        return presenter
    }

    /** 畫面為了不留孤字會插 U+2060，比對前拿掉。 */
    private fun says(text: String) = SemanticsMatcher("畫面寫著 $text") { node ->
        node.config.getOrNull(SemanticsProperties.Text).orEmpty()
            .any { it.text.replace("\u2060", "").replace('\u00A0', ' ') == text }
    }

    @Test
    fun `整理失敗三輪後出現再試一次與看逐字稿，App 重開次數照舊，按下重新計算`() {
        var app = launchApp()
        app.signIn(workspace)
        meetingReadyToDraft(app)
        cloud(workspace).draftFailure = cloudFailure

        assertEquals(ListenableWorker.Result.retry(), run(app))
        assertEquals(ListenableWorker.Result.retry(), run(app))
        // App 被關掉再開：第三輪就是最後一輪。
        app = launchApp()
        app.currentAccount()
        cloud(workspace).draftFailure = cloudFailure
        assertEquals(ListenableWorker.Result.success(), run(app))
        assertEquals(3, cloud(workspace).drafts.size)

        show(app)
        compose.waitUntilAtLeastOneExists(says("摘要還沒整理出來"), 10_000)
        compose.waitUntilAtLeastOneExists(says("看逐字稿") and hasClickAction(), 10_000)
        compose.onNode(says("再試一次") and hasClickAction()).performClick()
        compose.waitForIdle()

        // 次數歸零：這一輪失敗又回到自動重試。
        assertEquals(ListenableWorker.Result.retry(), run(app))
        compose.waitUntilAtLeastOneExists(says("逐字稿好了，正在整理"), 10_000)
    }

    /** 票 #552：略過一段之後整理失敗，逐字稿沒有「全部轉完」，上下曾經各出一顆看逐字稿。 */
    @Test
    fun `略過一段後整理失敗，看逐字稿只有一顆而且打得開`() {
        val app = launchApp()
        app.signIn(workspace)
        meetingReadyToDraft(app)
        app.currentAccount().vault.saveSegment(
            Recording_segment(
                recording_id = recordingId,
                idx = 1,
                start_ms = 3_600_000,
                end_ms = 3_700_000,
                file_path = "unused",
                local_digest = "sha256:skipped",
                state = ProcessingCoordinator.PHASE_SKIPPED,
                attempts = 3,
                failure = null,
                transcribed_at = null,
                audio_removed = 0,
            ),
        )
        cloud(workspace).draftFailure = cloudFailure
        repeat(3) { run(app) }

        show(app)
        compose.waitUntilAtLeastOneExists(says("摘要還沒整理出來"), 10_000)
        compose.waitUntilAtLeastOneExists(says("看逐字稿") and hasClickAction(), 10_000)
        compose.onAllNodes(says("看已轉好的逐字稿") and hasClickAction()).assertCountEquals(0)
        compose.onAllNodes(says("看逐字稿") and hasClickAction()).assertCountEquals(1)
        compose.onNode(says("看逐字稿") and hasClickAction()).performClick()
        compose.waitUntilAtLeastOneExists(says("我們先用POS。"), 10_000)
    }

    @Test
    fun `一小時的會議剛開始整理不說比平常久，整理超過三分鐘才說`() {
        val app = launchApp()
        app.signIn(workspace)
        meetingReadyToDraft(app)
        cloud(workspace).draftFailure = cloudFailure
        run(app)

        show(app)
        compose.waitUntilAtLeastOneExists(says("逐字稿好了，正在整理"), 10_000)

        clock.now += 3 * 60_000 + 1
        // 停在畫面上，下一個心跳就換字。
        app.currentAccount().repository.refreshHome()
        compose.waitUntilAtLeastOneExists(says("比平常久一點，還在整理"), 10_000)
    }
}
