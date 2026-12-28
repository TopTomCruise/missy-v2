package com.toptomcruise.missy.v2.ui

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.SegmentState
import com.toptomcruise.missy.v2.TranscriptionFailure
import com.toptomcruise.missy.v2.TranscriptionJob
import com.toptomcruise.missy.v2.data.account.AccountSwitchTestBase
import com.toptomcruise.missy.v2.data.account.TestWorkApp
import com.toptomcruise.missy.v2.data.db.Recording_segment
import com.toptomcruise.missy.v2.data.db.Recording_session
import com.toptomcruise.missy.v2.data.domain.Retention
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import com.toptomcruise.missy.v2.recordingSegment
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.IOException

/** 票 #503：真的 Vault／Repository／ProcessingCoordinator／T1Presenter 一路到卡片上的兩顆按鈕。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = TestWorkApp::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class SegmentRetrySkipUiTest : AccountSwitchTestBase() {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val presenterScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    override val appClock: com.toptomcruise.missy.v2.data.time.Clock get() = clock

    private val workspace = "ws_503_ui"
    private val recordingId = "rec_503_ui"

    @After
    fun tearDown() {
        presenterScope.cancel()
    }

    private fun seedFailedSecondSegment(app: com.toptomcruise.missy.v2.data.AppContainer) {
        val vault = app.currentAccount().vault
        val started = clock.now - 1_800_000
        val audio = File(databaseDir, "seg1.wav").apply { writeBytes(ByteArray(16)) }
        vault.saveSession(
            Recording_session(
                recording_id = recordingId,
                workspace_id = workspace,
                device_id = "device_test",
                meeting_id = "",
                brand_id = "",
                started_at = started,
                ended_at = clock.now,
                duration_ms = 1_800_000,
                segment_count = 3,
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
                end_ms = 600_000,
                file_path = audio.absolutePath,
                local_digest = "sha256:ui:0",
                state = ProcessingCoordinator.PHASE_TRANSCRIBED,
                attempts = 1,
                failure = null,
                transcribed_at = clock.now,
                audio_removed = 0,
            ),
        )
        vault.appendTranscriptLine(recordingId, 0, 0, "講者 1", 0, 1_000, "第一段有轉到")
        vault.saveSegment(
            Recording_segment(
                recording_id = recordingId,
                idx = 1,
                start_ms = 600_000,
                end_ms = 1_200_000,
                file_path = audio.absolutePath,
                local_digest = "sha256:ui:1",
                state = ProcessingCoordinator.PHASE_FAILED,
                attempts = 3,
                failure = TranscriptionFailure.TRANSCRIPTION_FAILURE_UPSTREAM_UNAVAILABLE.name,
                transcribed_at = null,
                audio_removed = 0,
            ),
        )
        vault.saveSegment(
            Recording_segment(
                recording_id = recordingId,
                idx = 2,
                start_ms = 1_200_000,
                end_ms = 1_800_000,
                file_path = audio.absolutePath,
                local_digest = "sha256:ui:2",
                state = ProcessingCoordinator.PHASE_TRANSCRIBED,
                attempts = 1,
                failure = null,
                transcribed_at = clock.now,
                audio_removed = 0,
            ),
        )
        vault.appendTranscriptLine(recordingId, 1, 2, "講者 1", 1_200_000, 1_201_000, "第三段有轉到")
        vault.putProcessing(recordingId, ProcessingCoordinator.PHASE_FAILED, ProcessingCoordinator.SEGMENT_FAILED)
    }

    private fun show(app: com.toptomcruise.missy.v2.data.AppContainer): T1Presenter {
        val presenter = T1Presenter(app.account?.repository, app.auth, context, presenterScope)
        compose.setContent { MissyTheme { T1AccountHost(app.accounts, presenter) } }
        presenter.openProcessing(recordingId)
        return presenter
    }

    private fun says(text: String) = SemanticsMatcher("畫面寫著 $text") { node ->
        node.config.getOrNull(SemanticsProperties.Text).orEmpty()
            .any { it.text.replace("\u2060", "").replace('\u00A0', ' ') == text }
    }

    @Test
    fun `失敗卡片按重試或略過時斷網都照實說並可再按，連網按略過才生效`() {
        val app = launchApp()
        app.signIn(workspace)
        seedFailedSecondSegment(app)
        val fallback = cloud(workspace).reference.fallback
        fallback.uploadResponse = { throw ApiException.network(IOException("重試時斷網")) }
        fallback.skipFailure = ApiException.network(IOException("略過時斷網"))

        show(app)
        compose.waitUntilAtLeastOneExists(says("第 2 段轉不出來"), 10_000)
        compose.waitUntilAtLeastOneExists(says("第 2／3 段 · 有一段失敗"), 10_000)
        compose.waitUntilAtLeastOneExists(says("重試這段") and hasClickAction(), 10_000)
        compose.waitUntilAtLeastOneExists(says("略過這段繼續") and hasClickAction(), 10_000)

        compose.onNode(says("重試這段") and hasClickAction()).performScrollTo().performClick()
        compose.waitUntilAtLeastOneExists(says("現在沒有網路，還沒有送出，請再試一次"), 10_000)
        assertEquals(ProcessingCoordinator.PHASE_FAILED, app.currentAccount().vault.segment(recordingId, 1)!!.state)
        compose.onNode(says("略過這段繼續") and hasClickAction()).performScrollTo().assertExists()

        compose.onNode(says("略過這段繼續") and hasClickAction()).performScrollTo().performClick()
        compose.waitUntil(10_000) { fallback.skipCalls.size == 1 }
        compose.waitUntilAtLeastOneExists(says("現在沒有網路，還沒有送出，請再試一次"), 10_000)
        assertEquals(ProcessingCoordinator.PHASE_FAILED, app.currentAccount().vault.segment(recordingId, 1)!!.state)
        assertEquals(listOf(recordingId to 1), fallback.skipCalls)

        fallback.skipFailure = null
        fallback.skipResponse = { _, index ->
            TranscriptionJob.newBuilder()
                .setWorkspaceId(workspace)
                .setRecordingId(recordingId)
                .addSegments(
                    recordingSegment {
                        workspaceId = workspace
                        recordingId = this@SegmentRetrySkipUiTest.recordingId
                        this.index = index
                        startMs = 600_000
                        endMs = 1_200_000
                        localDigest = "sha256:ui:1"
                        state = SegmentState.SEGMENT_STATE_SKIPPED
                    },
                )
                .build()
        }
        compose.onNode(says("略過這段繼續") and hasClickAction()).performScrollTo().performClick()
        compose.waitUntil(10_000) {
            app.currentAccount().vault.segment(recordingId, 1)!!.state == ProcessingCoordinator.PHASE_SKIPPED
        }
        assertEquals(2, fallback.skipCalls.size)
        assertEquals(ProcessingCoordinator.PHASE_SKIPPED, app.currentAccount().vault.segment(recordingId, 1)!!.state)
        compose.waitUntilAtLeastOneExists(says("正在轉逐字稿"), 10_000)
        compose.onAllNodes(says("重試這段") and hasClickAction()).assertCountEquals(0)
        assertEquals(ProcessingCoordinator.PHASE_SKIPPED, app.currentAccount().vault.segment(recordingId, 1)!!.state)
    }
}
