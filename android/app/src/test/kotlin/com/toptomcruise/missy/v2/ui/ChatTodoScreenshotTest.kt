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
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.data.draft.TodoActionAvailability
import com.toptomcruise.missy.v2.designsystem.MissyNoticeBar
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
 * 票 #375：對話裡的待辦卡、挑商機的鈕與改字，360dp 寬、100% 與 130%。
 * 改字時送進真正的鍵盤 inset，斷言正在改的那一欄和「完成」都在鍵盤上方。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class ChatTodoScreenshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val generation = mutableIntStateOf(0)
    private val shown = mutableStateOf<Pair<T1Ui, MissyView?>>(catalogUi(T1StateId.K3) to null)
    private val undoBar = mutableStateOf(false)
    private val out = File("build/reports/contact-375")

    private val actions = TodoActionAvailability(complete = true, snooze = true, remove = true, editText = true)
    private val quote = DealTodoView("todo_quote", "給他報價", "12月31日（四）", actions = actions, dueDate = "2026-12-31")
    private val sample = DealTodoView("todo_sample", "寄中秋禮盒的包裝樣品給王經理確認顏色", "期限待確認", actions = actions)
    private val unnamed = DealSummaryView("deal_new", "未命名商機", facts = emptyList(), todos = listOf(quote))

    private fun chat(vararg items: ChatItemView): Pair<T1Ui, MissyView?> =
        catalogUi(T1StateId.K3) to MissyView(chat = ChatView(items = items.asList()))

    private val created = arrayOf(
        ChatItemView("u1", mine = true, text = "新增山霧美業，下週四前要給他報價"),
        ChatItemView(
            "u1:0",
            mine = false,
            text = "加好了。",
            card = ChatBrandCardView("brand_a", BrandRowView("brand_a", "山霧美業", dealCount = 1), canUndo = true),
        ),
        ChatItemView(
            "u1:1",
            mine = false,
            text = "先開了一個「未命名商機」。",
            todo = ChatTodoCardView(
                "todo_quote",
                brandId = "brand_a",
                dealName = "未命名商機",
                row = quote,
                deal = ChatDealCardView("deal_new", "brand_a", unnamed),
                canUndo = true,
            ),
        ),
    )

    private val asked = arrayOf(
        ChatItemView("u2", mine = true, text = "山霧美業要寄樣品"),
        ChatItemView(
            "u2:ask",
            mine = false,
            text = "「寄樣品」要掛在哪個商機？",
            choices = listOf(dealChoice("週年慶"), dealChoice("中秋禮盒與冬季包裝改版提案"), ChatChoiceView("u2:ask#2", "開新的", null, null, true, false)),
        ),
    )

    private fun dealChoice(name: String): ChatChoiceView {
        val card = ChatDealCardView(name, "brand_a", DealSummaryView(name, name, facts = emptyList(), todos = emptyList()))
        return ChatChoiceView("u2:ask#$name", "掛在「$name」", name, ChatItemView("u2:ask#$name:card", mine = false, text = "", deal = card), true, false)
    }

    private val dueRow = DealTodoView("todo_due", "寄三份樣品", "12月22日（一）", actions = actions, dueDate = "2025-12-22")
    private val dueOldRow = DealTodoView("todo_due", "寄三份樣品", "12月20日（六）", actions = actions, dueDate = "2025-12-20")

    private val dueChanged = arrayOf(
        ChatItemView("u4", mine = true, text = "把寄三份樣品改到 12/22"),
        ChatItemView(
            "u4:0",
            mine = false,
            text = "",
            todo = ChatTodoCardView(
                "todo_due",
                brandId = "brand_a",
                dealName = "週年慶",
                row = dueRow,
                note = "已從 12月20日（六）\n改到 12月22日（一）",
                canUndo = true,
            ),
        ),
    )

    private val dueUndone = arrayOf(
        ChatItemView("u4", mine = true, text = "把寄三份樣品改到 12/22"),
        ChatItemView(
            "u4:0",
            mine = false,
            text = "",
            todo = ChatTodoCardView(
                "todo_due",
                brandId = "brand_a",
                dealName = "週年慶",
                row = dueOldRow,
                note = "已復原到 12月20日（六）",
            ),
        ),
    )

    private fun dueChoice(todoId: String, text: String, due: String): ChatChoiceView {
        val row = DealTodoView(todoId, text, due, actions = actions)
        return ChatChoiceView(
            "u5:ask#$todoId",
            "就這件",
            text,
            ChatItemView("u5:ask#$todoId:card", mine = false, text = "", todo = ChatTodoCardView(todoId, brandId = "brand_a", dealName = "週年慶", row = row)),
            true,
            false,
        )
    }

    private val duePick = arrayOf(
        ChatItemView("u5", mine = true, text = "寄給林經理的那件改到下週二"),
        ChatItemView(
            "u5:ask",
            mine = false,
            text = "要改哪一件？",
            choices = listOf(
                dueChoice("todo_pick_a", "寄樣品給林經理", "12月20日（六）"),
                dueChoice("todo_pick_b", "寄報價給林經理", "12月21日（日）"),
            ),
        ),
    )

    private val noted = arrayOf(
        ChatItemView(
            "u3:0",
            mine = false,
            text = "加好了。",
            todo = ChatTodoCardView("todo_done", note = "「給他報價」已完成。"),
        ),
        ChatItemView(
            "u3:1",
            mine = false,
            text = "",
            todo = ChatTodoCardView(
                "todo_sample",
                brandId = "brand_a",
                dealName = "中秋禮盒與冬季包裝改版提案",
                row = sample,
                note = "你改過「${sample.text}」了，留著沒收回。",
            ),
        ),
        ChatItemView("u3:2", mine = false, text = "「回電」還沒加：沒有網路，連上後再試", retryLabel = "再試一次"),
    )

    @Test
    fun captureTodoCardsAt100() = captureTodoCards(1f)

    @Test
    fun captureTodoCardsAt130() = captureTodoCards(1.3f)

    private fun captureTodoCards(fontScale: Float) {
        // 面板是另一個視窗，只有系統字級它才吃得到。
        RuntimeEnvironment.setFontScale(fontScale)
        compose.activityRule.scenario.recreate()
        compose.setContent {
            key(generation.intValue) {
                val (ui, missy) = shown.value
                T1CatalogScreen(ui)
                if (missy != null) {
                    MissyTheme {
                        MissySheet(missy, object : T1Actions {}) {
                            if (undoBar.value) MissyNoticeBar(message = "已完成「給他報價」", actionLabel = "復原")
                        }
                    }
                }
            }
        }
        out.mkdirs()
        val percent = (fontScale * 100).toInt()
        for ((name, state) in listOf(
            "todo-created" to chat(*created),
            "todo-pick" to chat(*asked),
            "todo-notes" to chat(*noted),
            "todo-due-changed" to chat(*dueChanged),
            "todo-due-undone" to chat(*dueUndone),
            "todo-due-pick" to chat(*duePick),
        )) {
            show(state)
            capture("$name-$percent", keyboard = 0)
        }
        undoBar.value = true
        show(chat(*created))
        capture("todo-undo-$percent", keyboard = 0)
        undoBar.value = false
        show(chat(*created))
        compose.onNodeWithTag("todo-open:todo_quote").performScrollTo().performClick()
        compose.waitForIdle()
        val keyboard = (300f * compose.activity.resources.displayMetrics.density).toInt()
        dispatchIme(keyboard)
        compose.mainClock.advanceTimeBy(600)
        compose.waitForIdle()
        capture("todo-edit-$percent", keyboard)
        assertAboveKeyboard("todo-edit-$percent", "todo-edit:todo_quote", keyboard)
        assertAboveKeyboard("todo-edit-$percent", "todo-edit-done:todo_quote", keyboard)
        dispatchIme(0)
        println("Chat todo screenshots: ${out.absolutePath}")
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
