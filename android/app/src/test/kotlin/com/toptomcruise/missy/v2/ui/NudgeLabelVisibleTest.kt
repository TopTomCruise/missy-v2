package com.toptomcruise.missy.v2.ui

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.designsystem.LocalMissyReducedMotion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Refs #372：按鈕拿掉後輕推是唯一的提示，停住時露出的那一側要看得到整個動作名稱。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class NudgeLabelVisibleTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private class NudgeActions : T1Actions {
        private val seen = mutableSetOf<String>()
        val calls = mutableListOf<String>()
        override fun promoteFact(factId: String) { calls += "promoteFact:$factId" }
        override fun todoNudgeSeen(key: String): Boolean = key in seen
        override fun markTodoNudgeSeen(key: String) { seen += key }
    }

    private fun node(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode()

    /** 滑動動作區裡、和這張卡同一列的那個字。 */
    private fun trayLabel(text: String, top: Float, bottom: Float) = compose.onAllNodes(
        SemanticsMatcher("動作區的字 $text") { node ->
            // 畫面文字為了不留孤字會插 U+2060，比對前拿掉。
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text.replace("\u2060", "") == text }
        } and hasAnyAncestor(hasTestTag("swipe-tray")),
        useUnmergedTree = true,
    ).fetchSemanticsNodes().single { it.positionInRoot.y + it.size.height / 2f in top..bottom }

    /**
     * 移除動畫時輕推是停住不動的。[edges] 是卡片靜止時的外框，[probe] 是跟著卡片移動的節點。
     * 右側停住時字要落在「卡片外緣（多 4dp 底層邊）～卡片左緣」，左側停住時反過來。
     */
    private fun assertWholeLabelShown(
        ui: T1Ui,
        edges: String,
        right: String?,
        left: String?,
        fontScale: Float,
        probe: String = edges,
    ) {
        RuntimeEnvironment.setFontScale(fontScale)
        compose.activityRule.scenario.recreate()
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(LocalMissyReducedMotion provides true) {
                T1CatalogScreen(ui, actions = NudgeActions())
            }
        }
        repeat(2) { compose.mainClock.advanceTimeByFrame() }
        val restLeft = node(edges).positionInRoot.x
        val restRight = restLeft + node(edges).size.width
        val probeRest = node(probe).positionInRoot.x
        val screen = compose.onRoot().fetchSemanticsNode().size.height
        if (node(probe).positionInRoot.y >= screen * 0.7f) {
            compose.onRoot().performTouchInput { swipeUp(startY = height * 0.8f, endY = height * 0.2f) }
        }
        val overhang = 8f // 4dp 底層邊（xhdpi）
        var sawRight = false
        var sawLeft = false
        repeat(220) {
            compose.mainClock.advanceTimeBy(16)
            val offset = node(probe).positionInRoot.x - probeRest
            val card = node(edges)
            val top = card.positionInRoot.y
            val bottom = top + card.size.height
            if (offset > 1f && !sawRight) {
                val label = trayLabel(requireNotNull(right) { "這張卡沒有右滑，卻往右露出 $offset" }, top, bottom)
                val from = label.positionInRoot.x
                val to = from + label.size.width
                assertTrue(
                    "$fontScale 倍字級往右停住時「$right」要整個看得到：字 $from～$to，露出範圍 ${restLeft - overhang}～${restLeft + offset}",
                    from >= restLeft - overhang && to <= restLeft + offset,
                )
                sawRight = true
            }
            if (offset < -1f && !sawLeft) {
                val label = trayLabel(requireNotNull(left), top, bottom)
                val from = label.positionInRoot.x
                val to = from + label.size.width
                assertTrue(
                    "$fontScale 倍字級往左停住時「$left」要整個看得到：字 $from～$to，露出範圍 ${restRight + offset}～${restRight + overhang}",
                    from >= restRight + offset && to <= restRight + overhang,
                )
                sawLeft = true
            }
        }
        assertEquals("兩側各要停一次（沒有那一側就不露）", (right != null) to (left != null), sawRight to sawLeft)
    }

    private fun hopeCard(fontScale: Float) =
        assertWholeLabelShown(catalogUi(T1StateId.S23), "fact-swipe:fact_wudian_hope", "改成已確認", "稍後", fontScale)

    @Test
    fun 客戶希望卡字最長_一般字級兩側都看得到整個字() = hopeCard(1f)

    @Test
    fun 客戶希望卡字最長_一三零字級兩側都看得到整個字() = hopeCard(1.3f)

    @Test
    fun 歸屬卡_一三零字級() {
        val ui = catalogUi(T1StateId.S1)
        assertWholeLabelShown(ui, "deal-action-swipe:${requireNotNull(ui.draft).draftId}", "確認歸入", "稍後", 1.3f)
    }

    @Test
    fun 建議待辦卡_一三零字級() {
        val ui = catalogUi(T1StateId.D5)
        val id = requireNotNull(ui.draft).todos.first().id
        assertWholeLabelShown(ui, "todo-action-swipe:$id", "加入待辦", "稍後", 1.3f)
    }

    @Test
    fun 已加入的待辦_一三零字級() {
        val ui = catalogUi(T1StateId.S23)
        val id = requireNotNull(ui.dealPage).todos.first().todoId
        assertWholeLabelShown(ui, "todo-action-swipe:$id", "完成", "稍後", 1.3f)
    }

    @Test
    fun 到期待辦卡_一三零字級() {
        val ui = catalogUi(T1StateId.N3)
        assertWholeLabelShown(ui, "due-swipe", "完成", "稍後", 1.3f, probe = "todo-open:${requireNotNull(ui.due).todoId}")
    }

    @Test
    fun 待查卡_一三零字級() =
        assertWholeLabelShown(catalogUi(T1StateId.D13), "pending-action-swipe:q2", "確認無誤", null, 1.3f)

    @Test
    fun 下一步草稿卡_一三零字級() {
        val ui = catalogUi(T1StateId.D1)
        val draft = ui.home.drafts.first()
        assertWholeLabelShown(
            ui.copy(home = ui.home.copy(drafts = listOf(draft))),
            "draft-card:${draft.draftId}", null, "稍後", 1.3f,
        )
    }

    /** 票 #538：事實卡排在待辦和往來下面；用沒有待辦的 S9，希望卡一開頁就在畫面內（輕推看得到才播）。 */
    private fun hopeOnScreen(): T1Ui = catalogUi(T1StateId.S9)

    private fun startAnimated(ui: T1Ui, actions: NudgeActions = NudgeActions()) {
        compose.mainClock.autoAdvance = false
        compose.setContent { T1CatalogScreen(ui, actions = actions) }
        repeat(2) { compose.mainClock.advanceTimeByFrame() }
    }

    /** 正常動畫下逐格取樣：右端、左端「整個字露出來」各累計幾毫秒。 */
    private fun fullyShownMillis(ui: T1Ui, card: String, right: String?, left: String?): Pair<Long, Long> {
        startAnimated(ui)
        val restLeft = node(card).positionInRoot.x
        val restRight = restLeft + node(card).size.width
        var rightMillis = 0L
        var leftMillis = 0L
        repeat(250) {
            compose.mainClock.advanceTimeBy(16)
            val now = node(card)
            val offset = now.positionInRoot.x - restLeft
            val text = if (offset > 1f) right else if (offset < -1f) left else null
            if (text != null) {
                val label = trayLabel(text, now.positionInRoot.y, now.positionInRoot.y + now.size.height)
                val from = label.positionInRoot.x
                val to = from + label.size.width
                if (offset > 0 && from >= restLeft - 8f && to <= restLeft + offset) rightMillis += 16
                if (offset < 0 && from >= restRight + offset && to <= restRight + 8f) leftMillis += 16
            }
        }
        assertEquals("輕推完要回原位", restLeft, node(card).positionInRoot.x, 1f)
        return rightMillis to leftMillis
    }

    @Test
    fun 正常動畫下兩端整個字各停得夠久() {
        val (right, left) = fullyShownMillis(hopeOnScreen(), "fact-swipe:fact_wudian_hope", "改成已確認", "稍後")
        assertTrue("右端整個字要露出至少 500ms（實測 ${right}ms）", right >= 500)
        assertTrue("左端整個字要露出至少 500ms（實測 ${left}ms）", left >= 500)
    }

    @Test
    fun 只有左滑的卡左端整個字也停得夠久() {
        val base = catalogUi(T1StateId.D1)
        val draft = base.home.drafts.first()
        val ui = base.copy(home = base.home.copy(drafts = listOf(draft)))
        val (_, left) = fullyShownMillis(ui, "draft-card:${draft.draftId}", null, "稍後")
        assertTrue("左端整個字要露出至少 500ms（實測 ${left}ms）", left >= 500)
    }

    @Test
    fun 移除動畫時每側靜態停至少六百毫秒() {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(LocalMissyReducedMotion provides true) {
                T1CatalogScreen(hopeOnScreen(), actions = NudgeActions())
            }
        }
        repeat(2) { compose.mainClock.advanceTimeByFrame() }
        val card = "fact-swipe:fact_wudian_hope"
        val rest = node(card).positionInRoot.x
        var right = 0L
        var left = 0L
        repeat(220) {
            compose.mainClock.advanceTimeBy(16)
            val offset = node(card).positionInRoot.x - rest
            if (offset > 1f) right += 16
            if (offset < -1f) left += 16
        }
        assertTrue("右側停 ${right}ms", right >= 584)
        assertTrue("左側停 ${left}ms", left >= 584)
    }

    @Test
    fun 停留中手指一碰卡片就回原位_接著照常滑() {
        val actions = NudgeActions()
        startAnimated(hopeOnScreen(), actions)
        val card = "fact-swipe:fact_wudian_hope"
        val rest = node(card).positionInRoot.x
        // 400ms 延遲、225ms 滑到右端，900ms 時停在右端。
        compose.mainClock.advanceTimeBy(900)
        assertTrue("這時要停在右端：${node(card).positionInRoot.x - rest}", node(card).positionInRoot.x - rest > 88f)

        compose.onNodeWithTag(card).performTouchInput { down(center) }
        compose.mainClock.advanceTimeByFrame()
        assertEquals("一碰就回原位", rest, node(card).positionInRoot.x, 1f)
        compose.mainClock.advanceTimeBy(2_000)
        assertEquals("這次輕推就停了，不會再動", rest, node(card).positionInRoot.x, 1f)

        compose.onNodeWithTag(card).performTouchInput {
            repeat(10) { moveBy(Offset(60f, 0f)) }
            up()
        }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertEquals(listOf("promoteFact:fact_wudian_hope"), actions.calls)
    }
}
