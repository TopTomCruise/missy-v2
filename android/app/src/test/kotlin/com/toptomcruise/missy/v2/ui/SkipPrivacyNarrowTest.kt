package com.toptomcruise.missy.v2.ui

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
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

/** 票 #477：360dp 窄螢幕、100%／130% 字級，所有略過狀態與面板無字被截斷。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class SkipPrivacyNarrowTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val state = mutableStateOf(T1StateId.SKIP_B2)
    private val scale = mutableFloatStateOf(1f)
    private val generation = mutableIntStateOf(0)
    private val overflow = mutableStateListOf<String>()

    @Test
    fun `窄螢幕 100 與 130 字級不截字，規則與面板也一樣`() {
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
            T1StateId.SKIP_B2, T1StateId.SKIP_B3, T1StateId.SKIP_B5, T1StateId.SKIP_B9,
            T1StateId.SKIP_B11, T1StateId.SKIP_B12, T1StateId.SKIP_R1, T1StateId.SKIP_R2,
        )
        listOf(1f, 1.3f).forEach { fontScale ->
            scale.floatValue = fontScale
            states.forEach { id ->
                overflow.clear()
                state.value = id
                generation.intValue++
                compose.waitForIdle()
                compose.onNodeWithTag("t1:${id.name}").assertIsDisplayed()
                assertTrue("${id.name} @$fontScale 有截字：${overflow.joinToString(" | ")}", overflow.isEmpty())
            }
        }

        // 同名留稱呼面板與取消確認面板在窄螢幕 130% 也不截字。
        scale.floatValue = 1.3f
        overflow.clear()
        state.value = T1StateId.SKIP_B12
        generation.intValue++
        compose.waitForIdle()
        compose.onNode(hasTestTag("skip-always:c12")).performScrollTo().performClick()
        compose.waitForIdle()
        assertTrue("同名面板 @130% 有截字：${overflow.joinToString(" | ")}", overflow.isEmpty())
    }
}
