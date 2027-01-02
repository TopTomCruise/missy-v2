package com.toptomcruise.missy.v2.ui

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.data.onboarding.DemoPage
import com.toptomcruise.missy.v2.designsystem.MissySpacing
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 票 #498 驗收「不拆詞」：第一次打開的每個畫面，在兩種尺寸與字級下換行只落在詞和詞之間。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OnboardingWordBreakTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    /** 日期時間的說法、畫面上的詞、示範和例句裡的名稱。 */
    private val words = listOf(
        "下週三", "下週二", "這週五", "下個月", "下週", "明早", "昨天", "早上九點",
        "租賃", "怎麼", "示範", "客戶", "待辦", "記住", "通知", "提醒", "品牌", "聯絡", "商機", "規格", "新創", "公司", "資料",
        "打字", "錄音", "官網", "網址", "檔案", "接下來", "開始", "麥克風", "生成",
        "青嵐智造", "陳經理", "禾日商行", "周經理", "青禾工作室", "李小姐", "青杉智能",
    )

    private val shown = mutableStateOf(onboardingStates.first())
    private val width = mutableIntStateOf(0)

    @Test
    @Config(qualifiers = "w412dp-h915dp-xhdpi", fontScale = 1f)
    fun 寬412_字級100() = everyState()

    @Test
    @Config(qualifiers = "w412dp-h915dp-xhdpi", fontScale = 1.3f)
    fun 寬412_字級130() = everyState()

    @Test
    @Config(qualifiers = "w360dp-h740dp-xhdpi", fontScale = 1f)
    fun 寬360_字級100() = everyState()

    @Test
    @Config(qualifiers = "w360dp-h740dp-xhdpi", fontScale = 1.3f)
    fun 寬360_字級130() = everyState()

    /** 日期會落在哪一行尾看寬度：有日期的內容再逐寬度掃一遍。 */
    @Test
    @Config(qualifiers = "w412dp-h915dp-xhdpi")
    fun 日期的說法在各種寬度都不拆() {
        val demo = onboardingStates.first { it.first == "示範首頁" }.second
        val dated = (demo.first as OnboardingView.Demo).let { view ->
            view.copy(content = view.content!!.copy(nextStep = "這週五前寄規格表，下週三回覆，下週二面談，下個月看測試機，明早提醒我早上九點打給陳經理"))
        }
        val home = demo.second!!.copy(summary = "Missy 記住：你在霽雲算力，賣 GPU 伺服器租賃，最適合你們的客戶是做 AI 模型的新創。")
        show("日期" to (dated to home))
        sweep()
        show("日期商機頁" to (dated.copy(page = DemoPage.DEAL) to home))
        sweep()
    }

    private fun sweep() {
        val split = mutableSetOf<String>()
        for (next in 220..380 step 4) {
            width.intValue = next
            compose.waitForIdle()
            split += brokenWords()
        }
        assertEquals(emptySet<String>(), split)
    }

    private fun everyState() {
        val broken = onboardingStates.flatMap { state ->
            show(state)
            brokenWords().map { "${state.first}:$it" }
        }
        assertEquals(emptyList<String>(), broken)
    }

    private fun show(state: Pair<String, Pair<OnboardingView?, OnboardingHome?>>) {
        shown.value = state
        compose.waitForIdle()
    }

    @Before
    fun render() {
        val app = object : T1Actions {}
        compose.setContent {
            key(shown.value.first) {
                val (view, home) = shown.value.second
                val size = width.intValue.takeIf { it > 0 }?.let { Modifier.width(it.dp) } ?: Modifier.fillMaxSize()
                MissyTheme {
                    Box(size) {
                        if (view != null) {
                            OnboardingPage(view, home, noOnboardingActions, app) {}
                        } else if (home != null) {
                            // 真首頁上多出來的幾塊和它的面板。
                            Column(Modifier.padding(horizontal = MissySpacing.pageGutter)) {
                                OnboardingHomeBlocks(home, true, noOnboardingActions, app)
                            }
                            OnboardingHomeOverlays(home, noOnboardingActions) {}
                        }
                    }
                }
            }
        }
    }

    private fun brokenWords(): List<String> {
        val nodes = compose.onAllNodes(
            SemanticsMatcher("有版面") { it.config.getOrNull(SemanticsActions.GetTextLayoutResult) != null },
            useUnmergedTree = true,
        ).fetchSemanticsNodes()
        check(nodes.isNotEmpty()) { "${shown.value.first} 沒有取得文字版面" }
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
