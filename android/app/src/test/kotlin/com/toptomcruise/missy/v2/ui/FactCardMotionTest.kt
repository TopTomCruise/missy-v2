package com.toptomcruise.missy.v2.ui

import android.app.Application
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performCustomAccessibilityActionWithLabel
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.data.deal.FactActionAvailability
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 票 #58 畫面那一半的動效與手勢：
 * - 希望卡在原地換成已確認時有 200ms 過場（暫停時鐘抓中途一幀，拿掉過場這條會紅）。
 * - 左右滑一半停住露出 128dp 動作區；沒過門檻放開回彈（中途也抓一幀）。xhdpi：1dp = 2px。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class FactCardMotionTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val hopeId = "fact_wudian_hope"

    private fun tagMatcher(tag: String): SemanticsMatcher =
        SemanticsMatcher("tag $tag") { node ->
            node.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.TestTag) == tag
        }

    private fun waitTag(tag: String) {
        compose.waitUntilAtLeastOneExists(tagMatcher(tag), 10_000)
    }

    private fun height(tag: String): Float =
        compose.onNodeWithTag(tag).getUnclippedBoundsInRoot().let { (it.bottom - it.top).value }

    private fun cardLeft(): Float =
        compose.onNodeWithTag("fact-card:$hopeId").getUnclippedBoundsInRoot().left.value

    @Test
    fun 希望卡改成已確認的原地過場中途一幀介於起訖高度之間() {
        val ui = mutableStateOf(catalogUi(T1StateId.S9))
        val actions = object : T1Actions {
            override fun promoteFact(factId: String) {
                val page = ui.value.dealPage ?: return
                ui.value = ui.value.copy(
                    dealPage = page.copy(
                        facts = page.facts.map { fact ->
                            if (fact.factId == factId) {
                                fact.copy(
                                    state = DealFactStateUi.CONFIRMED,
                                    asksNow = false,
                                    actions = FactActionAvailability.None,
                                )
                            } else {
                                fact
                            }
                        },
                    ),
                )
            }
        }
        compose.setContent { T1CatalogScreen(ui.value, actions = actions) }
        compose.waitForIdle()
        waitTag("fact-swipe:$hopeId")
        waitTag("fact-slot:$hopeId")
        // 票 #538：原句預設收起；先點開，確認後原句拿掉才看得出高度過場。
        compose.onNodeWithTag("fact-toggle:$hopeId").performScrollTo().performClick()
        compose.waitForIdle()
        val start = height("fact-slot:$hopeId")

        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("fact-swipe:$hopeId").performCustomAccessibilityActionWithLabel("改成已確認")
        compose.waitForIdle()
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeBy(100)
        val mid = height("fact-slot:$hopeId")
        compose.mainClock.advanceTimeBy(400)
        val end = height("fact-slot:$hopeId")
        compose.waitForIdle()
        compose.mainClock.autoAdvance = true

        assertTrue("已確認比希望矮（原句拿掉）：start=$start end=$end", start > end + 20f)
        assertTrue(
            "200ms 過場中途高度要介於起訖之間：start=$start mid=$mid end=$end",
            mid > end + 1f && mid < start - 1f,
        )
        assertTrue(
            "動畫結束後原地變成已確認",
            compose.onAllNodes(tagMatcher("fact-confirmed:$hopeId")).fetchSemanticsNodes().isNotEmpty(),
        )
    }

    private fun dragHalfAndRelease(dx: Float) {
        compose.onNodeWithTag("fact-swipe:$hopeId").performTouchInput {
            down(center)
            moveBy(androidx.compose.ui.geometry.Offset(dx, 0f))
            advanceEventTime(250)
            moveBy(androidx.compose.ui.geometry.Offset.Zero)
            advanceEventTime(250)
            up()
        }
        compose.waitForIdle()
    }

    @Test
    fun 希望卡右滑一半停住露出128dp動作區() {
        compose.setContent { T1CatalogScreen(catalogUi(T1StateId.S9)) }
        compose.waitForIdle()
        waitTag("fact-swipe:$hopeId")
        val rest = cardLeft()
        val trayWidths = compose.onAllNodesWithTag("swipe-tray", useUnmergedTree = true)
            .fetchSemanticsNodes().map { it.boundsInRoot.width }.distinct()
        assertTrue("動作區固定寬 128dp（xhdpi 256px）：$trayWidths", trayWidths.any { kotlin.math.abs(it - 256f) < 1f })

        // 右滑過 48dp 但未過 40% 門檻：停在 128dp。
        dragHalfAndRelease(200f)
        val rightHalf = cardLeft() - rest
        assertEquals("右滑一半要停在 128dp", 128f, rightHalf, 2f)
    }

    @Test
    fun 希望卡左滑一半停住露出128dp動作區() {
        compose.setContent { T1CatalogScreen(catalogUi(T1StateId.S9)) }
        compose.waitForIdle()
        waitTag("fact-swipe:$hopeId")
        val rest = cardLeft()
        dragHalfAndRelease(-200f)
        val leftHalf = cardLeft() - rest
        assertEquals("左滑一半要停在 -128dp", -128f, leftHalf, 2f)
    }

    @Test
    fun 希望卡沒過門檻放開會回彈且中途一幀還在回彈路上() {
        compose.setContent { T1CatalogScreen(catalogUi(T1StateId.S9)) }
        compose.waitForIdle()
        waitTag("fact-swipe:$hopeId")
        val rest = cardLeft()

        compose.mainClock.autoAdvance = false
        // 只拖 30dp（60px）小於 48dp（96px）門檻，放開要彈回原位。
        compose.onNodeWithTag("fact-swipe:$hopeId").performTouchInput {
            down(center)
            moveBy(androidx.compose.ui.geometry.Offset(60f, 0f))
            advanceEventTime(250)
            moveBy(androidx.compose.ui.geometry.Offset.Zero)
            advanceEventTime(250)
            up()
        }
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeBy(80)
        val mid = cardLeft() - rest
        compose.mainClock.advanceTimeBy(400)
        val end = cardLeft() - rest
        compose.mainClock.autoAdvance = true

        assertTrue("沒過門檻放開後要在回彈路上，實際 offset=$mid", mid > 0.5f && mid < 30f)
        assertEquals("回彈結束要回原位", 0f, end, 0.5f)
    }
}
