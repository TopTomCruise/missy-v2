package com.toptomcruise.missy.v2.ui

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.designsystem.LocalMissyReducedMotion
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

/** 票 #73：分頁不跳寬、卡片原地展開有高度動畫、移除動畫時不做高度位移。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class T73UiConsistencyTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val tabTags = DraftTab.entries.map { "draft-tab:${it.name}" }

    private fun tabWidths(): Map<String, Float> =
        tabTags.associateWith { compose.onNodeWithTag(it).fetchSemanticsNode().boundsInRoot.width }

    private fun normalize(text: String): String = text.replace("\u2060", "").replace("\u00A0", " ")

    private fun tabText(tag: String): String =
        normalize(
            compose.onNodeWithTag(tag).fetchSemanticsNode().config
                .getOrNull(SemanticsProperties.Text).orEmpty().joinToString("") { it.text },
        )

    private fun measureHeight(tag: String): Float =
        compose.onNodeWithTag(tag).getUnclippedBoundsInRoot().let { (it.bottom - it.top).value }

    /** 暫停測試時鐘，逐幀量 40 幀（約 640ms，超過 150ms 淡入淡出）。 */
    private fun recordHeights(tag: String, frames: Int = 40): List<Float> {
        val heights = mutableListOf<Float>()
        repeat(frames) {
            compose.mainClock.advanceTimeByFrame()
            heights += measureHeight(tag)
        }
        return heights
    }

    private fun assertPeakWithinEndpoints(label: String, start: Float, heights: List<Float>) {
        val end = heights.last()
        val peak = heights.maxOrNull() ?: start
        assertTrue(
            "$label 不應超過起訖高度：start=$start end=$end peak=$peak heights=$heights",
            peak <= maxOf(start, end) + 1f,
        )
    }

    @Test
    fun draftTabWidthsStayEqualAcrossSelectionAndCountChanges() {
        var ui by mutableStateOf(catalogUi(T1StateId.D2))
        compose.setContent { MissyTheme { DraftScreen(ui, NoActions) } }
        compose.waitForIdle()

        val initial = tabWidths()
        assertEquals("分頁列應有五個分頁", 5, initial.size)
        assertFalse("分頁標籤不應帶數量：${tabText("draft-tab:Todo")}", tabText("draft-tab:Todo").any { it.isDigit() })

        // 切換選中：每個分頁的寬度都要和原本一模一樣。
        DraftTab.entries.forEach { tab ->
            compose.onNodeWithTag("draft-tab:${tab.name}").performClick()
            compose.waitForIdle()
            val now = tabWidths()
            tabTags.forEach { tag ->
                assertEquals(
                    "選中 ${tab.name} 後 $tag 寬度應不變（前 ${initial[tag]}，後 ${now[tag]}）",
                    initial.getValue(tag),
                    now.getValue(tag),
                    0.5f,
                )
            }
        }

        // 數量變化：待辦件數改了，分頁標籤不能跟著變寬變窄；數量改放在內容標題。
        val base = ui.draft ?: error("D2 需要草稿")
        val fewer = base.copy(todos = base.todos.take(1))
        assertEquals("測試前提：原本至少三張待辦", 3, base.openTodoIds().size)
        ui = ui.copy(draft = fewer, tab = DraftTab.Todo)
        compose.waitForIdle()
        val afterCount = tabWidths()
        tabTags.forEach { tag ->
            assertEquals(
                "待辦數量變化後 $tag 寬度應不變（前 ${initial[tag]}，後 ${afterCount[tag]}）",
                initial.getValue(tag),
                afterCount.getValue(tag),
                0.5f,
            )
        }
        compose.onNodeWithTag("draft-tab:Todo").performClick()
        compose.waitForIdle()
        val heading = normalize(
            compose.onNodeWithTag("todo-count").fetchSemanticsNode().config
                .getOrNull(SemanticsProperties.Text).orEmpty().joinToString("") { it.text },
        )
        assertEquals("數量要放在內容標題", "待辦 ${fewer.openTodoIds().size}", heading)
    }

    @Test
    fun expandedCardAnimatesHeightMidFrameAndMovesElementsBelow() {
        compose.setContent { MissyTheme { DraftScreen(catalogUi(T1StateId.S1), NoActions) } }
        compose.waitForIdle()
        val startHeight = compose.onNodeWithTag("deal-card").getUnclippedBoundsInRoot().let { it.bottom - it.top }.value
        val startBelow = compose.onNodeWithTag("draft-tab:Summary").getUnclippedBoundsInRoot().top.value

        compose.openDealPicker()
        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("brand-picker-new-deal").performClick()
        compose.waitForIdle()
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeBy(100)
        val midHeight = compose.onNodeWithTag("deal-card").getUnclippedBoundsInRoot().let { it.bottom - it.top }.value
        val midBelow = compose.onNodeWithTag("draft-tab:Summary").getUnclippedBoundsInRoot().top.value
        compose.mainClock.advanceTimeBy(400)
        val endHeight = compose.onNodeWithTag("deal-card").getUnclippedBoundsInRoot().let { it.bottom - it.top }.value
        val endBelow = compose.onNodeWithTag("draft-tab:Summary").getUnclippedBoundsInRoot().top.value

        assertTrue("卡片展開後要變高：start=$startHeight end=$endHeight", endHeight > startHeight + 20f)
        assertTrue(
            "動畫中途高度要介於起訖之間：start=$startHeight mid=$midHeight end=$endHeight",
            midHeight > startHeight + 1f && midHeight < endHeight - 1f,
        )
        assertTrue("卡片展開後下方元素要被推下去：start=$startBelow end=$endBelow", endBelow > startBelow + 20f)
        assertTrue(
            "動畫中途下方元素要跟著移動：start=$startBelow mid=$midBelow end=$endBelow",
            midBelow > startBelow + 1f && midBelow < endBelow - 1f,
        )
        compose.mainClock.autoAdvance = true
    }

    @Test
    fun reducedMotionExpandsCardWithoutHeightSlide() {
        compose.setContent {
            CompositionLocalProvider(LocalMissyReducedMotion provides true) {
                MissyTheme { DraftScreen(catalogUi(T1StateId.S1), NoActions) }
            }
        }
        compose.waitForIdle()
        val startHeight = compose.onNodeWithTag("deal-card").getUnclippedBoundsInRoot().let { it.bottom - it.top }.value

        compose.openDealPicker()
        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("brand-picker-new-deal").performClick()
        compose.waitForIdle()
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeBy(75)
        val midHeight = compose.onNodeWithTag("deal-card").getUnclippedBoundsInRoot().let { it.bottom - it.top }.value
        compose.mainClock.advanceTimeBy(200)
        val endHeight = compose.onNodeWithTag("deal-card").getUnclippedBoundsInRoot().let { it.bottom - it.top }.value

        assertTrue("移除動畫仍要顯示展開內容：start=$startHeight end=$endHeight", endHeight > startHeight + 20f)
        assertEquals("移除動畫時只淡入淡出，不應有高度位移", endHeight, midHeight, 1f)
        compose.mainClock.autoAdvance = true
    }

    @Test
    fun reducedMotionBrandCardCollapseDoesNotExceedEndpoints() {
        compose.setContent {
            CompositionLocalProvider(LocalMissyReducedMotion provides true) {
                MissyTheme { BrandScreen(catalogUi(T1StateId.S4), NoActions) }
            }
        }
        compose.waitForIdle()
        val tag = "deal-card:deal_wudian"
        val start = measureHeight(tag)

        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("deal-card-head:deal_wudian").performClick()
        val heights = recordHeights(tag)
        compose.mainClock.autoAdvance = true

        val end = heights.last()
        assertTrue("品牌頁案卡收合後應變矮：start=$start end=$end", end < start - 20f)
        assertPeakWithinEndpoints("移除動畫收合品牌頁案卡", start, heights)
    }

    @Test
    fun reducedMotionBrandCardExpandDoesNotExceedEndpoints() {
        compose.setContent {
            CompositionLocalProvider(LocalMissyReducedMotion provides true) {
                MissyTheme { BrandScreen(catalogUi(T1StateId.S4), NoActions) }
            }
        }
        compose.waitForIdle()
        val tag = "deal-card:deal_wudian"
        // 品牌頁一開始全部展開，先收起作為展開測試的起點。
        compose.onNodeWithTag("deal-card-head:deal_wudian").performClick()
        compose.waitForIdle()
        val start = measureHeight(tag)

        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("deal-card-head:deal_wudian").performClick()
        val heights = recordHeights(tag)
        compose.mainClock.autoAdvance = true

        val end = heights.last()
        assertTrue("品牌頁案卡展開後應變高：start=$start end=$end", end > start + 20f)
        assertPeakWithinEndpoints("移除動畫展開品牌頁案卡", start, heights)
    }

    @Test
    fun reducedMotionDealCardCollapseDoesNotExceedEndpoints() {
        compose.setContent {
            CompositionLocalProvider(LocalMissyReducedMotion provides true) {
                MissyTheme { DraftScreen(catalogUi(T1StateId.S1), NoActions) }
            }
        }
        compose.waitForIdle()
        compose.openNewDealPanel()
        val tag = "deal-card"
        val start = measureHeight(tag)

        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("deal-new-close").performClick()
        val heights = recordHeights(tag)
        compose.mainClock.autoAdvance = true

        val end = heights.last()
        assertTrue("收起開新案後高度應改變：start=$start end=$end", abs(end - start) > 20f)
        assertPeakWithinEndpoints("移除動畫收起歸案卡面板", start, heights)
    }
}
