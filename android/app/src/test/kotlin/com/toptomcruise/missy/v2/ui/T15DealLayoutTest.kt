package com.toptomcruise.missy.v2.ui

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 130% 字級、412dp 寬：歸案卡與原地展開區（改選、開新案、未歸案、品牌頁）不能擠壓或截字。
 * 用 LocalTextOverflowProbe 抓任何 hasVisualOverflow，再檢查每個動作區塊都在畫面寬度內。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class T15DealLayoutTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val state = mutableStateOf(T1StateId.S1)
    private val overflow = mutableStateListOf<String>()

    @Test
    fun 一百三十百分比字級歸案卡與展開區不擠壓不截字() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, 1.3f),
                LocalTextOverflowProbe provides overflow,
            ) {
                key(state.value) { T1CatalogApp(state.value) }
            }
        }
        compose.waitForIdle()
        waitTag("deal-card")
        assertNoOverflow("S1 歸案卡")
        assertInsideWidth("deal-card", "deal-later", "deal-change", "deal-new", "deal-action:CONFIRM:draft_1")

        clickTag("deal-change")
        waitTag("brand-picker-search")
        assertNoOverflow("S1 改選面板")
        assertInsideWidth("deal-pick-group:brand_qinghe", "deal-action:PICK:deal_wudian", "deal-action:PICK:deal_web")
        clickTag("brand-picker-dismiss")

        clickTag("deal-new")
        waitTag("deal-new-panel")
        assertNoOverflow("S1 開新案展開")
        assertInsideWidth("deal-new-panel", "deal-suggest", "deal-new-input", "deal-new-close", "deal-action:NEW:draft_1")

        state.value = T1StateId.S3
        compose.waitForIdle()
        waitTag("deal-unassigned")
        clickTag("deal-new")
        waitTag("deal-new-panel")
        assertNoOverflow("S3 開新案展開")
        assertInsideWidth("deal-unassigned", "deal-new-panel", "deal-suggest", "deal-new-input", "deal-action:NEW:draft_1")

        state.value = T1StateId.S2
        compose.waitForIdle()
        waitTag("deal-confirmed")
        waitTag("deal-previous")
        assertNoOverflow("S2 已歸到與原本猜的案子")
        assertInsideWidth("deal-confirmed", "deal-open-brand", "deal-previous")

        state.value = T1StateId.S4
        compose.waitForIdle()
        waitTag("deal-card:deal_wudian")
        waitTag("deal-card:deal_web")
        assertNoOverflow("S4 品牌頁兩案")
        assertInsideWidth("deal-card:deal_wudian", "deal-card:deal_web")
    }

    private fun assertNoOverflow(label: String) {
        compose.waitForIdle()
        assertTrue("$label 有文字被截斷或溢位：${overflow.joinToString(" | ")}", overflow.isEmpty())
    }

    private fun assertInsideWidth(vararg tags: String) {
        // 面板開著時是兩個視窗（兩個根節點），寬度相同，拿頁面那個比。
        val root = compose.onAllNodes(androidx.compose.ui.test.isRoot())[0].fetchSemanticsNode().boundsInRoot
        for (tag in tags) {
            val bounds = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot
            assertTrue(
                "$tag 超出畫面寬度（left=${bounds.left}, right=${bounds.right}, root=${root.width}）",
                bounds.left >= root.left - 1f && bounds.right <= root.right + 1f,
            )
        }
    }

    private fun clickTag(tag: String) {
        waitTag(tag)
        compose.onNodeWithTag(tag).performClick()
        compose.waitForIdle()
    }

    private fun waitTag(tag: String) {
        compose.waitUntilAtLeastOneExists(
            SemanticsMatcher("tag $tag") { it.config.getOrNull(SemanticsProperties.TestTag) == tag },
            10_000,
        )
    }
}
