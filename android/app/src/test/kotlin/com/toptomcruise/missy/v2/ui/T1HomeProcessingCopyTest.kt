package com.toptomcruise.missy.v2.ui

import android.app.Application
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.junit.Assert.assertEquals

/** C8 首頁工作卡：每個階段都要說不同的話，失敗要看得出來能處理。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class T1HomeProcessingCopyTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    @Test
    fun uploadingSaysTranscribingAndNeverExceedsTotal() {
        render(phase = ProcessingPhases.Uploading, done = 5, total = 5)
        assertText("正在轉逐字稿")
        assertText("第 5／5 段")
        compose.onAllNodes(hasText("6／5")).assertCountEquals(0)
    }

    @Test
    fun draftingSaysOrganizingNotTranscribing() {
        render(phase = ProcessingPhases.Drafting)
        assertText("正在整理摘要與待辦")
        compose.onAllNodes(hasText("正在轉逐字稿")).assertCountEquals(0)
    }

    @Test
    fun offlineSaysWaitingForNetwork() {
        render(phase = ProcessingPhases.Uploading, online = false)
        assertText("等網路中")
        compose.onAllNodes(hasText("正在轉逐字稿")).assertCountEquals(0)
    }

    @Test
    fun cloudFailureIsActionable() {
        render(phase = ProcessingPhases.Failed)
        assertText("摘要還沒整理出來")
        assertText("逐字稿已存好")
        compose.onNode(hasText("處理") and hasClickAction()).assertExists()
    }

    @Test
    fun segmentFailureIsActionable() {
        render(phase = ProcessingPhases.Uploading, failed = listOf(2))
        assertText("有一段轉不出來")
        assertText("第 3 段")
        compose.onNode(hasText("處理") and hasClickAction()).assertExists()
    }

    @Test
    fun quotaSaysResetInsteadOfGenericFailure() {
        render(phase = ProcessingPhases.Quota)
        assertText("今天的整理次數用完了")
        assertText("明天 00:00 後會自動整理")
    }

    @Test
    fun processingPageDraftingSaysCloudOrganizingWithoutRetentionClaim() {
        compose.setContent { ProcessingScreen(catalogUi(T1StateId.C4), NoActions) }
        compose.waitForIdle()
        compose.waitUntilAtLeastOneExists(hasExactText("雲端整理中"), 5_000)
        assertText("轉完不留")
        compose.onAllNodes(hasText("整理完不留")).assertCountEquals(0)
    }

    @Test
    fun silentInnerPageSaysTheResultWithDurationAndDeleteWithoutWaitingSteps() {
        var deleted = ""
        val actions = object : T1Actions {
            override fun deleteSilentRecording(recordingId: String) { deleted = recordingId }
        }
        compose.setContent { ProcessingScreen(catalogUi(T1StateId.C9), actions) }
        compose.waitForIdle()
        assertText("這段錄音沒有聽到說話")
        assertText("48 分 12 秒")
        compose.onAllNodes(hasText("轉完才開始")).assertCountEquals(0)
        compose.onAllNodes(hasText("等逐字稿")).assertCountEquals(0)
        val waiting = SemanticsMatcher("等待中") { node ->
            node.config.getOrNull(SemanticsProperties.ContentDescription)?.any { it.contains("等待中") } == true
        }
        compose.onAllNodes(waiting).assertCountEquals(0)
        compose.onNode(hasText("刪除這筆") and hasClickAction()).performClick()
        assertEquals("rec_1", deleted)
    }

    private fun render(
        phase: String,
        online: Boolean = true,
        failed: List<Int> = emptyList(),
        done: Int = 2,
        total: Int = 5,
    ) {
        compose.setContent {
            HomeScreen(
                ui = T1Ui(
                    home = HomeView(
                        online = online,
                        processings = listOf(ProcessingView(
                            recordingId = "rec_copy",
                            phase = phase,
                            headline = "",
                            subline = "",
                            segmentsTotal = total,
                            segmentsDone = done,
                            segmentsSaved = total,
                            failedSegments = failed,
                            skippedSegments = emptyList(),
                            missingRanges = emptyList(),
                            draftId = null,
                            quotaLabel = null,
                            detail = "",
                            durationLabel = null,
                            transcriptUntilLabel = null,
                        )),
                    ),
                ),
                actions = NoActions,
            )
        }
        compose.waitForIdle()
    }

    private fun assertText(text: String) {
        compose.waitUntilAtLeastOneExists(hasText(text), 5_000)
    }

    private fun hasText(text: String): SemanticsMatcher =
        SemanticsMatcher("文字包含 $text") { node ->
            val values = node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }.toMutableList()
            node.config.getOrNull(SemanticsProperties.EditableText)?.text?.let { values += it }
            values.any { normalize(it).contains(normalize(text)) }
        }

    private fun hasExactText(text: String): SemanticsMatcher =
        SemanticsMatcher("文字等於 $text") { node ->
            val values = node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }.toMutableList()
            node.config.getOrNull(SemanticsProperties.EditableText)?.text?.let { values += it }
            values.any { normalize(it) == normalize(text) }
        }

    private fun normalize(text: String): String = text.replace("\u2060", "").replace("\u00A0", " ")
}
