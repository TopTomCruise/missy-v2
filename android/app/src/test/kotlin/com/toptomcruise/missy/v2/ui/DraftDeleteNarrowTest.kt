package com.toptomcruise.missy.v2.ui

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 票 #484：360dp、100%／130% 字級下草稿卡、詳情頁與刪除面板不裁切、不溢出，可點仍 ≥48dp。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class DraftDeleteNarrowTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val state = mutableStateOf(T1StateId.D1)
    private val scale = mutableFloatStateOf(1f)
    private val generation = mutableIntStateOf(0)
    private val overflow = mutableStateListOf<String>()

    @Test
    fun `360dp 100% 與 130% 字級草稿刪除畫面都不溢出且可點範圍至少 48dp`() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, scale.floatValue),
                LocalTextOverflowProbe provides overflow,
            ) {
                key(state.value, generation.intValue) { T1CatalogApp(state.value) }
            }
        }
        val states = listOf(
            T1StateId.D1, T1StateId.D1B, T1StateId.D2, T1StateId.D2B,
            T1StateId.D2D, T1StateId.D2M, T1StateId.SKIP_D2, T1StateId.SKIP_D3,
            T1StateId.SKIP_D4, T1StateId.SKIP_D5, T1StateId.SKIP_D8,
        )
        val density = compose.activity.resources.displayMetrics.density
        val min = 48f * density - 0.5f
        listOf(1f, 1.3f).forEach { fontScale ->
            scale.floatValue = fontScale
            states.forEach { id ->
                overflow.clear()
                state.value = id
                generation.intValue++
                compose.waitForIdle()
                compose.onNodeWithTag("t1:${id.name}").assertIsDisplayed()
                val nodes = compose.onAllNodes(hasClickAction(), useUnmergedTree = true).fetchSemanticsNodes().filter { node ->
                    val tag = node.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.TestTag).orEmpty()
                    tag in setOf("topbar-more", "draft-delete-confirm", "draft-delete-cancel", "always-skip")
                }
                if (id !in setOf(T1StateId.D1, T1StateId.D1B, T1StateId.SKIP_D4, T1StateId.SKIP_D5)) {
                    assertTrue("${id.name} 找不到新增刪除入口", nodes.isNotEmpty())
                }
                nodes.forEach { node ->
                    assertTrue(
                        "${id.name} @$fontScale 可點範圍太小：${node.size.width}x${node.size.height}（${node.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.TestTag)}）",
                        node.size.width >= min && node.size.height >= min,
                    )
                }
                assertTrue("${id.name} @$fontScale 文字溢出：${overflow.joinToString(" | ")}", overflow.isEmpty())
            }
        }

        // 130% 實際勾選並確認面板也不溢出。
        scale.floatValue = 1.3f
        overflow.clear()
        state.value = T1StateId.SKIP_D2
        generation.intValue++
        compose.waitForIdle()
        compose.onNodeWithTag("always-skip").performScrollTo().performClick()
        compose.waitForIdle()
        assertTrue("勾選 @130% 文字溢出：${overflow.joinToString(" | ")}", overflow.isEmpty())
    }
}
