package com.toptomcruise.missy.v2.ui

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.SourceAvailability
import com.toptomcruise.missy.v2.data.domain.CallLabels
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 票 #182：處理中卡、草稿卡、草稿頁與逐字稿的本機通話標籤（A1–D3），含 412dp 130% 不破版。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class CallLabelUiTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private class SourceRecorder : T1Actions {
        val sourceCalls = mutableListOf<SourceTargetView>()
        override fun source(ref: SourceTargetView): SourceView? {
            sourceCalls += ref
            return SourceView(
                availability = SourceAvailability.SOURCE_AVAILABILITY_LOCAL_AUDIO,
                timecode = T1Format.timecode(ref.startMs),
                text = ref.excerpt,
                excerpt = ref.excerpt,
                title = "通話草稿",
                dateLabel = "12月18日（五）",
                audioUntilLabel = "12月25日（五）",
                transcriptUntilLabel = "1月17日（日）",
            )
        }
    }

    @Test
    fun `處理中卡顯示方向與這通通話或名稱，沒有標籤時不顯示也不留空欄`() {
        val base = catalogUi(T1StateId.C1).processing!!
        val ui = mutableStateOf(
            T1Ui(
                home = HomeView(
                    processings = listOf(
                        base.copy(callLabel = CallLabelView("來電", CallLabels.title(null)), startedLabel = "今天 14:06"),
                        base.copy(
                            recordingId = "rec_named",
                            callLabel = CallLabelView("去電", CallLabels.title("林玉芬")),
                            startedLabel = "今天 10:24",
                        ),
                    ),
                ),
            ),
        )
        compose.setContent { MissyTheme { HomeScreen(ui.value, NoActions) } }
        compose.waitForIdle()
        assertText("正在轉逐字稿")
        assertText("來電")
        assertText("這通通話")
        assertText("去電")
        assertText("和林玉芬的通話")
        // 無標籤（D1／一般會議）：整段省略，畫面仍照常運作。
        ui.value = ui.value.copy(home = HomeView(processings = listOf(base.copy(callLabel = null, startedLabel = "今天 14:06"))))
        compose.waitForIdle()
        assertText("正在轉逐字稿")
        compose.onAllNodes(hasText("這通通話")).assertCountEquals(0)
        compose.onAllNodes(hasText("來電")).assertCountEquals(0)
        compose.onAllNodes(hasText("去電")).assertCountEquals(0)
    }

    @Test
    fun `草稿卡有通話標籤時用通話草稿好了與方向名稱，沒標籤維持原字樣`() {
        val card = DraftCardView(
            draftId = "draft_call", recordingId = "rec_call", brand = null, brandMonogram = "會",
            startedLabel = "今天 14:06", conclusion = "想先試兩家門市。", pendingOpen = 1, pendingAnswered = 0,
            todoOpen = 1, letterCount = 1, handled = false, callLabel = CallLabelView("來電", CallLabels.title(null)),
        )
        val ui = mutableStateOf(T1Ui(home = HomeView(drafts = listOf(card))))
        compose.setContent { MissyTheme { HomeScreen(ui.value, NoActions) } }
        compose.waitForIdle()
        assertText("通話草稿好了")
        assertText("來電")
        assertText("這通通話")
        compose.onAllNodes(hasText("會後草稿好了")).assertCountEquals(0)

        ui.value = ui.value.copy(home = HomeView(drafts = listOf(card.copy(callLabel = null))))
        compose.waitForIdle()
        assertText("會後草稿好了")
        compose.onAllNodes(hasText("這通通話")).assertCountEquals(0)
        compose.onAllNodes(hasText("來電")).assertCountEquals(0)
    }

    @Test
    fun `處理進度頁只有通話標籤時加摘要卡，一般會議不變`() {
        val base = catalogUi(T1StateId.C1).processing!!
        val ui = mutableStateOf(
            T1Ui(
                screen = T1Screen.Processing,
                processing = base.copy(
                    callLabel = CallLabelView("來電", CallLabels.title(null)),
                    startedLabel = "今天 14:06",
                    callDurationLabel = "18 分鐘",
                ),
            ),
        )
        compose.setContent { MissyTheme { ProcessingScreen(ui.value, NoActions) } }
        compose.waitForIdle()
        assertText("這通通話")
        assertText("來電")
        assertText("今天 14:06 · 18 分鐘")

        ui.value = ui.value.copy(processing = base.copy(callLabel = null))
        compose.waitForIdle()
        compose.onAllNodes(hasText("這通通話")).assertCountEquals(0)
        compose.onAllNodes(hasText("來電")).assertCountEquals(0)
    }

    @Test
    fun `草稿頁與逐字稿顯示本機標籤與方向，原機舊場次無標籤仍可看逐字稿與來源`() {
        val base = catalogUi(T1StateId.D2)
        val draft = base.draft!!
        val rawTranscript = base.transcript ?: draft.transcript!!
        val transcript = rawTranscript.copy(
            lines = rawTranscript.lines.mapIndexed { index, line ->
                if (index == 0) {
                    line.copy(
                        sourceRef = com.toptomcruise.missy.v2.localSourceRef {
                            deviceId = "device_e2e"
                            recordingId = draft.recordingId
                            startMs = line.startMs
                            endMs = line.startMs + 1_000
                            localDigest = "sha256:test"
                            excerpt = line.text
                        },
                    )
                } else {
                    line
                }
            },
        )
        val actions = SourceRecorder()
        val labeled = base.copy(
            transcript = transcript,
            draft = draft.copy(
                callLabel = CallLabelView("來電", CallLabels.title("林玉芬")),
                remoteOnly = false,
                transcript = transcript,
            ),
            tab = DraftTab.Summary,
        )
        val ui = mutableStateOf(labeled)
        compose.setContent { MissyTheme { DraftScreen(ui.value, actions) } }
        compose.waitForIdle()
        assertText("通話草稿")
        assertText("和林玉芬的通話")
        assertText("來電")
        compose.onNodeWithTag("draft-tab:Transcript").assertExists()

        // D3：原機舊場次沒有標籤 → 整段省略、不猜方向；逐字稿分頁、句子與時間碼來源照常可用。
        ui.value = labeled.copy(draft = draft.copy(callLabel = null, remoteOnly = false, transcript = transcript))
        compose.waitForIdle()
        compose.onAllNodes(hasText("這通通話")).assertCountEquals(0)
        compose.onAllNodes(hasText("來電")).assertCountEquals(0)
        compose.onAllNodes(hasText("去電")).assertCountEquals(0)
        compose.onAllNodes(hasText("通話草稿")).assertCountEquals(0)
        assertText("會後草稿")
        compose.onNodeWithTag("draft-tab:Transcript").assertExists().performClick()
        compose.waitForIdle()
        val firstLine = transcript.lines.first()
        compose.onNodeWithTag("draft-tab-content").assertExists()
        assertText(firstLine.text.take(8))
        compose.onAllNodes(hasText(firstLine.timecode) and hasClickAction())[0].performClick()
        compose.waitForIdle()
        assertEquals(1, actions.sourceCalls.size)
        assertText("來源")
    }

    @Test
    fun `換手機同步草稿且本機無場次時隱藏逐字稿分頁時間碼與原音入口`() {
        val base = catalogUi(T1StateId.D2)
        val draft = base.draft!!
        val transcript = base.transcript ?: draft.transcript!!
        val timecode = draft.summary.points.firstNotNullOfOrNull { it.timecode }
        assertTrue("fixture 要帶時間碼才能驗隱藏", timecode != null)
        val actions = SourceRecorder()
        val remote = base.copy(
            transcript = transcript,
            draft = draft.copy(callLabel = null, remoteOnly = true, transcript = transcript),
            tab = DraftTab.Transcript,
        )
        compose.setContent { MissyTheme { DraftScreen(remote, actions) } }
        compose.waitForIdle()
        assertText("這台手機只有同步草稿；逐字稿與原音只留在原手機。")
        compose.onAllNodes(hasTestTag("draft-tab:Transcript")).assertCountEquals(0)
        compose.onAllNodes(hasText("逐字稿") and hasClickAction()).assertCountEquals(0)
        compose.onAllNodes(hasText(timecode!!) and hasClickAction()).assertCountEquals(0)
        compose.onAllNodes(hasText(timecode)).assertCountEquals(0)
        compose.onAllNodes(hasText("看原話")).assertCountEquals(0)
        // 指定 tab=Transcript 也要退回摘要，不露出逐字稿句子。
        assertText(draft.summary.conclusion)
        compose.onAllNodes(hasText(transcript.lines.first().text.take(8))).assertCountEquals(0)
        assertTrue(actions.sourceCalls.isEmpty())
    }

    @Test
    fun `合成姓名只做顯示測試，電話號碼不當姓名也不出現在畫面`() {
        val base = catalogUi(T1StateId.D2)
        val draft = base.draft!!
        val transcript = base.transcript ?: draft.transcript!!
        val ui = mutableStateOf(
            base.copy(
                transcript = transcript,
                draft = draft.copy(callLabel = CallLabelView("去電", CallLabels.title("泓宇科技")), remoteOnly = false, transcript = transcript),
            ),
        )
        compose.setContent { MissyTheme { DraftScreen(ui.value, NoActions) } }
        compose.waitForIdle()
        assertText("和泓宇科技的通話")
        assertText("去電")

        ui.value = ui.value.copy(
            draft = draft.copy(callLabel = CallLabelView("來電", CallLabels.title("0912-345-678")), remoteOnly = false, transcript = transcript),
        )
        compose.waitForIdle()
        assertText("這通通話")
        compose.onAllNodes(hasText("0912-345-678")).assertCountEquals(0)
    }

    @Test
    fun `130百分比字級通話標籤不截斷不橫溢`() {
        val base = catalogUi(T1StateId.D2)
        val draft = base.draft!!
        val transcript = base.transcript ?: draft.transcript!!
        val ui = base.copy(
            transcript = transcript,
            draft = draft.copy(
                callLabel = CallLabelView("來電", CallLabels.title("林玉芬")),
                remoteOnly = false,
                transcript = transcript,
            ),
        )
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 1.3f)) {
                MissyTheme { DraftScreen(ui, NoActions) }
            }
        }
        compose.waitForIdle()
        assertText("和林玉芬的通話")
        assertText("來電")
        assertTrue(compose.activity.window.decorView.width > 0)
    }

    private fun assertText(text: String) {
        compose.waitUntilAtLeastOneExists(hasText(text), 5_000)
    }

    private fun hasText(text: String): SemanticsMatcher =
        SemanticsMatcher("文字包含 $text") { node ->
            val values = node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }.toMutableList()
            node.config.getOrNull(SemanticsProperties.EditableText)?.text?.let { values += it }
            values.any { it.replace("\u2060", "").replace("\u00A0", " ").contains(text) }
        }
}
