package com.toptomcruise.missy.v2.ui

import android.app.Application
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class T1EmulatorRegressionTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    @Test
    fun homeDoesNotShowTodoSkeletonWithoutData() {
        compose.setContent { HomeScreen(catalogUi(T1StateId.A1), NoActions) }
        compose.waitForIdle()
        compose.onAllNodes(hasContentDescription("其他待辦")).assertCountEquals(0)
    }

    @Test
    fun transcriptOnlyScreenShowsItsOwnRecording() {
        val base = catalogUi(T1StateId.D11)
        val transcript = base.transcript!!
        val bTranscript = transcript.copy(
            lines = transcript.lines.map { it.copy(text = "B 場逐字稿") },
        )
        val aDraft = catalogUi(T1StateId.D7).draft
        val ui = base.copy(screen = T1Screen.Transcript, draft = aDraft, transcript = bTranscript)
        compose.setContent { TranscriptOnlyScreen(ui, NoActions) }
        compose.waitForIdle()
        compose.waitUntilAtLeastOneExists(hasNormalized("B 場逐字稿"), 5_000)
    }

    private fun hasNormalized(text: String): SemanticsMatcher =
        SemanticsMatcher("文字包含 $text") { node ->
            val values = node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }.toMutableList()
            node.config.getOrNull(SemanticsProperties.EditableText)?.text?.let { values += it }
            values.any { it.replace("\u2060", "").replace("\u00A0", " ").contains(text) }
        }

    @Test
    fun allStatesKeepClickTargetsAndHeadingsOutOfSystemBars() {
        var id by mutableStateOf(T1StateId.A0)
        var topDp by mutableIntStateOf(24)
        var bottomDp by mutableIntStateOf(24)
        var fontScale by mutableFloatStateOf(1f)
        compose.setContent {
            val density = LocalDensity.current
            val insets = WindowInsets(
                left = 0,
                top = with(density) { topDp.dp.roundToPx() },
                right = 0,
                bottom = with(density) { bottomDp.dp.roundToPx() },
            )
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                T1CatalogApp(id, insets)
            }
        }

        val configs = listOf(24 to 24, 52 to 48)
        T1StateId.entries.forEach { state ->
            configs.forEach { (top, bottom) ->
                listOf(1f, 1.3f).forEach { scale ->
                    id = state
                    topDp = top
                    bottomDp = bottom
                    fontScale = scale
                    compose.waitForIdle()
                    assertSafeBars(state, top, bottom, scale)
                }
            }
        }
    }

    private fun assertSafeBars(id: T1StateId, topDp: Int, bottomDp: Int, fontScale: Float) {
        val root = compose.onNodeWithTag("t1:${id.name}").fetchSemanticsNode()
        val height = root.boundsInRoot.height
        val density = compose.activity.resources.displayMetrics.density
        val topPx = topDp * density
        val bottomPx = bottomDp * density
        val targets = compose.onAllNodes(
            hasClickAction() or SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading),
        ).fetchSemanticsNodes()
        targets.forEach { node ->
            val bounds = node.boundsInRoot
            if (bounds.width <= 0f || bounds.height <= 0f) return@forEach
            val role = node.config.getOrNull(SemanticsProperties.Role)
            val heading = node.config.getOrNull(SemanticsProperties.Heading)
            // 模態遮罩本身可點但沒有 Role；只驗真正的控制項與標題。
            if (role == null && heading == null) return@forEach
            assertTrue(
                bounds.top >= topPx - 1f,
                "${id.name} @$fontScale clickable/heading enters status bar: $bounds (top $topPx)",
            )
            assertTrue(
                bounds.bottom <= height - bottomPx + 1f,
                "${id.name} @$fontScale clickable/heading enters nav bar: $bounds (bottom ${height - bottomPx})",
            )
        }
    }
}
