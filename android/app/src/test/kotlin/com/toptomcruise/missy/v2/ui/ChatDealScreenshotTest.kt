package com.toptomcruise.missy.v2.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import android.view.ViewGroup
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.data.deal.DealPhase
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.io.File

/**
 * 票 #375：對話裡的商機卡與改名面板，360dp 寬、100% 與 130%。
 * 改名時送進真正的鍵盤 inset，斷言名稱欄和「儲存」都在鍵盤上方。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class ChatDealScreenshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val generation = mutableIntStateOf(0)
    private val shown = mutableStateOf<Pair<T1Ui, MissyView?>>(catalogUi(T1StateId.K3) to null)
    private val out = File("build/reports/contact-375")

    private val spring = DealSummaryView("deal_spring", "週年慶", facts = emptyList(), todos = emptyList())
    private val autumn = DealSummaryView(
        "deal_autumn",
        "中秋禮盒與冬季包裝改版提案",
        facts = emptyList(),
        todos = listOf(DealTodoView("todo_quote", "下週三前把報價寄給王經理", "10月28日")),
        stage = DealPhase.PROPOSAL,
    )

    private fun deal(summary: DealSummaryView, note: String? = null, canUndo: Boolean = true) =
        ChatDealCardView(summary.dealId, "brand_a", summary, note, canUndo)

    private fun chat(vararg items: ChatItemView, renaming: DealNamePanelView? = null): Pair<T1Ui, MissyView?> =
        catalogUi(T1StateId.K3) to MissyView(chat = ChatView(items = items.asList(), renamingDeal = renaming))

    private val created = arrayOf(
        ChatItemView("u1", mine = true, text = "新增山霧美業，開一個週年慶的商機"),
        ChatItemView(
            "u1:0",
            mine = false,
            text = "加好了。",
            card = ChatBrandCardView("brand_a", BrandRowView("brand_a", "山霧美業", dealCount = 1), canUndo = true),
        ),
        ChatItemView("u1:1", mine = false, text = "", deal = deal(spring)),
    )

    private val asked = arrayOf(
        ChatItemView("u2", mine = true, text = "山霧美業再開一個週年慶"),
        ChatItemView(
            "u2:0",
            mine = false,
            text = "「山霧美業」已經有「週年慶」了。要另外開一個嗎？",
            retryLabel = "另外開一個",
            deal = deal(spring, canUndo = false),
        ),
    )

    private val kept = arrayOf(
        ChatItemView("u3:0", mine = false, text = "加好了。", deal = deal(autumn, "你改過「${autumn.shortName}」了，留著沒收回。", canUndo = false)),
        ChatItemView("u3:1", mine = false, text = "「冬季包裝」還沒加：沒有網路，連上後再試", retryLabel = "再試一次"),
    )

    @Test
    fun captureDealCardsAt100() = captureDealCards(1f)

    @Test
    fun captureDealCardsAt130() = captureDealCards(1.3f)

    private fun captureDealCards(fontScale: Float) {
        // 面板是另一個視窗，只有系統字級它才吃得到。
        RuntimeEnvironment.setFontScale(fontScale)
        compose.activityRule.scenario.recreate()
        compose.setContent {
            key(generation.intValue) {
                val (ui, missy) = shown.value
                T1CatalogScreen(ui)
                if (missy != null) MissyTheme { MissySheet(missy, object : T1Actions {}) }
            }
        }
        out.mkdirs()
        val percent = (fontScale * 100).toInt()
        for ((name, state) in listOf("deal-created" to chat(*created), "deal-same" to chat(*asked), "deal-kept" to chat(*kept))) {
            show(state)
            capture("$name-$percent", keyboard = 0)
        }
        val panel = DealNamePanelView(1, "brand_a", "山霧美業", spring.dealId, spring.shortName, emptyList(), online = true, fromChat = true)
        show(chat(*created, renaming = panel))
        val keyboard = (300f * compose.activity.resources.displayMetrics.density).toInt()
        dispatchIme(keyboard)
        compose.mainClock.advanceTimeBy(600)
        compose.waitForIdle()
        capture("deal-rename-$percent", keyboard)
        assertAboveKeyboard("deal-rename-$percent", "deal-name-input", keyboard)
        assertAboveKeyboard("deal-rename-$percent", "deal-name-submit", keyboard)
        dispatchIme(0)
        println("Chat deal screenshots: ${out.absolutePath}")
    }

    private fun show(state: Pair<T1Ui, MissyView?>) {
        shown.value = state
        generation.intValue++
        compose.waitForIdle()
    }

    /** 最上面那個視窗：有面板就是面板，沒有就是畫面本身。 */
    private fun topWindow(): View? = ShadowDialog.getLatestDialog()?.takeIf { it.isShowing }?.window?.decorView

    private fun assertAboveKeyboard(name: String, tag: String, keyboard: Int) {
        val matcher = SemanticsMatcher.expectValue(SemanticsProperties.TestTag, tag)
        val node: SemanticsNode = compose.onNode(matcher, useUnmergedTree = true).fetchSemanticsNode()
        val window = (topWindow() ?: compose.activity.window.decorView).height
        val bottom = node.positionInWindow.y + node.size.height
        val visible = node.boundsInRoot.height
        assertTrue("$name：$tag 要整個看得到（露出 $visible／${node.size.height}）", visible >= node.size.height - 1)
        assertTrue("$name：$tag 要在鍵盤上方（底 $bottom，鍵盤頂 ${window - keyboard}；捲動 ${scrollRanges()}）", bottom <= window - keyboard + 1)
    }

    private fun scrollRanges(): String = compose
        .onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
        .fetchSemanticsNodes()
        .joinToString { node ->
            val range = node.config[SemanticsProperties.VerticalScrollAxisRange]
            "${range.value()}／${range.maxValue()}@${node.boundsInRoot}"
        }

    private fun dispatchIme(bottom: Int) {
        val insets = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, bottom))
            .setVisible(WindowInsetsCompat.Type.ime(), bottom > 0)
            .build()
        compose.runOnUiThread {
            dispatch(compose.activity.window.decorView, insets)
            topWindow()?.let { dispatch(it, insets) }
        }
    }

    private fun dispatch(view: View, insets: WindowInsetsCompat) {
        ViewCompat.dispatchApplyWindowInsets(view, insets)
        if (view is ViewGroup) (0 until view.childCount).forEach { dispatch(view.getChildAt(it), insets) }
    }

    /** 鍵盤那一塊塗灰，看圖時才知道下面被蓋住多少。 */
    private fun capture(name: String, keyboard: Int) {
        compose.waitForIdle()
        val view = compose.activity.window.decorView
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        compose.runOnUiThread {
            val canvas = Canvas(bitmap)
            view.draw(canvas)
            topWindow()?.draw(canvas)
            if (keyboard > 0) {
                val gray = Paint().apply { color = 0xFFB8BBBE.toInt() }
                canvas.drawRect(0f, (view.height - keyboard).toFloat(), view.width.toFloat(), view.height.toFloat(), gray)
            }
        }
        File(out, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
