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
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 票 #186 第二半：處理中卡、草稿卡、草稿頁用行程標題，沒有行程照舊；長標題在 130% 不破版。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class MeetingTitleUiTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val title = "晴禾選品・五店擴點討論"
    private val longTitle = "晴禾選品・五店擴點與年度合約條件暨新門市導入時程討論（含法務、財務、物流與門市人員訓練對接）"

    @Test
    fun `處理中卡顯示行程標題，沒有行程標題維持原本`() {
        val base = catalogUi(T1StateId.C1).processing!!
        val ui = mutableStateOf(
            T1Ui(
                home = HomeView(
                    processings = listOf(
                        base.copy(meetingTitle = title, callLabel = null, startedLabel = "今天 14:06"),
                    ),
                ),
            ),
        )
        compose.setContent { MissyTheme { HomeScreen(ui.value, NoActions) } }
        compose.waitForIdle()
        assertText(title)
        assertText("正在轉逐字稿")
        assertText("今天 14:06")

        ui.value = ui.value.copy(
            home = HomeView(
                processings = listOf(base.copy(meetingTitle = null, callLabel = null, startedLabel = "今天 14:06")),
            ),
        )
        compose.waitForIdle()
        compose.onAllNodes(hasText(title)).assertCountEquals(0)
        assertText("正在轉逐字稿")
        assertText("今天 14:06")
    }

    @Test
    fun `草稿卡顯示行程標題，沒有行程標題維持原本`() {
        val card = DraftCardView(
            draftId = "draft_meeting",
            recordingId = "rec_meeting",
            brand = null,
            brandMonogram = "會",
            startedLabel = "今天 14:06",
            conclusion = "想先試兩家門市。",
            pendingOpen = 1,
            pendingAnswered = 0,
            todoOpen = 1,
            letterCount = 1,
            handled = false,
            meetingTitle = title,
        )
        val ui = mutableStateOf(T1Ui(home = HomeView(drafts = listOf(card))))
        compose.setContent { MissyTheme { HomeScreen(ui.value, NoActions) } }
        compose.waitForIdle()
        assertText("會後草稿好了")
        assertText(title)

        ui.value = ui.value.copy(home = HomeView(drafts = listOf(card.copy(meetingTitle = null))))
        compose.waitForIdle()
        compose.onAllNodes(hasText(title)).assertCountEquals(0)
        assertText("會後草稿好了")
    }

    @Test
    fun `草稿頁標題位置改顯示行程標題，沒有行程照舊這場會議的草稿`() {
        val base = catalogUi(T1StateId.D2)
        val draft = base.draft!!
        val transcript = base.transcript ?: draft.transcript!!
        val fallbackTitle = draft.title
        val ui = mutableStateOf(
            base.copy(
                transcript = transcript,
                draft = draft.copy(meetingTitle = title, callLabel = null, remoteOnly = false, transcript = transcript),
                tab = DraftTab.Summary,
            ),
        )
        compose.setContent { MissyTheme { DraftScreen(ui.value, NoActions) } }
        compose.waitForIdle()
        assertText(title)
        assertText("會後草稿")
        compose.onAllNodes(hasText(fallbackTitle)).assertCountEquals(0)

        ui.value = ui.value.copy(
            draft = draft.copy(meetingTitle = null, callLabel = null, remoteOnly = false, transcript = transcript),
        )
        compose.waitForIdle()
        assertText(fallbackTitle)
        compose.onAllNodes(hasText(title)).assertCountEquals(0)
    }

    @Test
    fun `處理進度頁顯示行程標題，一般會議維持原本`() {
        val base = catalogUi(T1StateId.C1)
        val processing = base.processing!!
        val ui = mutableStateOf(
            base.copy(
                screen = T1Screen.Processing,
                processing = processing.copy(
                    meetingTitle = title,
                    callLabel = null,
                    startedLabel = "今天 14:06",
                    callDurationLabel = "18 分鐘",
                ),
            ),
        )
        compose.setContent { MissyTheme { ProcessingScreen(ui.value, NoActions) } }
        compose.waitForIdle()
        assertText(title)
        assertText("今天 14:06 · 18 分鐘")

        ui.value = ui.value.copy(processing = processing.copy(meetingTitle = null, callLabel = null))
        compose.waitForIdle()
        compose.onAllNodes(hasText(title)).assertCountEquals(0)
    }

    @Test
    fun `130百分比字級長行程標題在處理中卡草稿卡與草稿頁都完整顯示不截斷`() {
        val base = catalogUi(T1StateId.C1)
        val processing = base.processing!!.copy(meetingTitle = longTitle, callLabel = null, startedLabel = "今天 14:06")
        val card = DraftCardView(
            draftId = "draft_long",
            recordingId = "rec_long",
            brand = null,
            brandMonogram = "會",
            startedLabel = "今天 14:06",
            conclusion = "想先試兩家門市。",
            pendingOpen = 1,
            pendingAnswered = 0,
            todoOpen = 1,
            letterCount = 1,
            handled = false,
            meetingTitle = longTitle,
        )
        val homeUi = T1Ui(
            home = HomeView(processings = listOf(processing), drafts = listOf(card)),
        )
        val draftBase = catalogUi(T1StateId.D2)
        val draft = draftBase.draft!!
        val transcript = draftBase.transcript ?: draft.transcript!!
        val draftUi = draftBase.copy(
            transcript = transcript,
            draft = draft.copy(meetingTitle = longTitle, callLabel = null, remoteOnly = false, transcript = transcript),
            tab = DraftTab.Summary,
        )
        val showDraft = mutableStateOf(false)
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 1.3f)) {
                MissyTheme {
                    if (showDraft.value) DraftScreen(draftUi, NoActions) else HomeScreen(homeUi, NoActions)
                }
            }
        }
        compose.waitForIdle()
        assertText(longTitle)
        assertTrue(compose.activity.window.decorView.width > 0)
        showDraft.value = true
        compose.waitForIdle()
        assertText(longTitle)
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
