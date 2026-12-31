package com.toptomcruise.missy.v2.ui

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.data.onboarding.DemoPage
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 票 #498 驗收「不拆詞」：第一次打開那幾塊在各種寬度下，換行只落在詞和詞之間。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OnboardingWordBreakTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val words = listOf("租賃", "怎麼", "示範", "客戶", "待辦", "記住", "通知", "提醒", "品牌", "下週", "聯絡", "商機", "規格", "新創")

    @Test
    fun 中文只在詞和詞之間換行() {
        val demo = onboardingStates.first { it.first == "示範首頁" }.second
        val home = demo.second!!.copy(summary = "Missy 記住：你在霽雲算力，做 GPU 伺服器租賃，最適合你們的是做 AI 模型的新創。")
        val width = mutableIntStateOf(360)
        compose.setContent {
            MissyTheme {
                Box(Modifier.width(width.intValue.dp)) {
                    OnboardingPage(demo.first!!, home, noOnboardingActions, object : T1Actions {}) {}
                }
            }
        }
        val split = mutableSetOf<String>()
        for (next in 220..360 step 4) {
            width.intValue = next
            compose.waitForIdle()
            split += brokenWords()
        }
        assertEquals(emptySet<String>(), split)
    }

    private fun brokenWords(): List<String> {
        val nodes = compose.onAllNodes(
            SemanticsMatcher("有版面") { it.config.getOrNull(SemanticsActions.GetTextLayoutResult) != null },
            useUnmergedTree = true,
        ).fetchSemanticsNodes()
        return nodes.flatMap { node ->
            val results = mutableListOf<TextLayoutResult>()
            compose.runOnUiThread { node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(results) }
            results.flatMap { layout ->
                val text = layout.layoutInput.text.text
                val lines = (0 until layout.lineCount).map {
                    text.substring(layout.getLineStart(it), layout.getLineEnd(it)).replace("\u2060", "")
                }
                lines.zipWithNext().flatMap { (above, below) ->
                    words.filter { word ->
                        (1 until word.length).any { above.trimEnd().endsWith(word.take(it)) && below.startsWith(word.drop(it)) }
                    }
                }
            }
        }
    }
}
