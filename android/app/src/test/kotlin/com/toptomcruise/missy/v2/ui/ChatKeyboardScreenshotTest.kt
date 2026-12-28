package com.toptomcruise.missy.v2.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import android.view.ViewGroup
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
import com.toptomcruise.missy.v2.data.draft.TodoActionAvailability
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
 * 票 #516：鍵盤開著時回覆一句話加兩張待辦卡，從回答開頭看得到；360dp 寬、100% 與 130%，
 * 鍵盤開著與收起各一張。內容全虛構。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class ChatKeyboardScreenshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val shown = mutableStateOf(chat(saidOnly()))
    private val out = File("build/reports/chat-keyboard-516")
    private val actions = TodoActionAvailability(complete = true, snooze = true, remove = true, editText = true)

    private fun chat(vararg items: ChatItemView) = MissyView(chat = ChatView(items = items.asList()))

    private fun saidOnly() = ChatItemView("u1", mine = true, text = "山霧美業要寄報價跟樣品")

    private fun replied(vararg items: ChatItemView): MissyView =
        MissyView(chat = ChatView(items = listOf(saidOnly()) + items.asList()))

    private fun todo(id: String, text: String, due: String) =
        ChatItemView(
            "u1:$id",
            mine = false,
            text = "",
            todo = ChatTodoCardView(
                todoId = id,
                brandId = "brand_a",
                dealName = "週年慶",
                row = DealTodoView(id, text, due, actions = actions, dueDate = "2026-12-31"),
                canUndo = true,
            ),
        )

    private val reply = replied(
        ChatItemView("u1:reply", mine = false, text = "加好了。兩件都記在山霧美業的週年慶商機。"),
        todo("todo_quote", "下週三前把報價寄給王經理", "12月31日（四）"),
        todo("todo_sample", "寄中秋禮盒的包裝樣品給林經理確認顏色", "12月31日（四）"),
    )

    @Test
    fun captureAt100() = capture(1f)

    @Test
    fun captureAt130() = capture(1.3f)

    private fun capture(fontScale: Float) {
        RuntimeEnvironment.setFontScale(fontScale)
        compose.activityRule.scenario.recreate()
        shown.value = chat(saidOnly())
        compose.setContent {
            T1CatalogScreen(catalogUi(T1StateId.K3))
            MissyTheme { MissySheet(shown.value, object : T1Actions {}) {} }
        }
        compose.waitForIdle()
        val percent = (fontScale * 100).toInt()
        val keyboard = (300f * compose.activity.resources.displayMetrics.density).toInt()
        dispatchIme(keyboard)
        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()

        // 回覆送達（一句話加兩張卡）而鍵盤還開著。
        shown.value = reply
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(1200)
        compose.waitForIdle()
        out.mkdirs()
        capture("reply-keyboard-open-$percent", keyboard)
        val top = textNode("加好了。")
        assertTrue("回覆開頭要在畫面裡：$percent ${describe(top)}", top != null && top.boundsInRoot.height > 0)

        dispatchIme(0)
        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()
        capture("reply-keyboard-closed-$percent", 0)
        println("Chat keyboard screenshots: ${out.absolutePath}")
    }

    private fun textNode(text: String): SemanticsNode? = compose.onAllNodes(
        SemanticsMatcher("含 $text") { node ->
            node.config.getOrNull(SemanticsProperties.Text).orEmpty()
                .any { it.text.replace("\u2060", "").contains(text) }
        },
        useUnmergedTree = true,
    ).fetchSemanticsNodes().firstOrNull()

    private fun describe(node: SemanticsNode?): String =
        node?.let { "${it.positionInWindow.y}..${it.positionInWindow.y + it.size.height} visible=${it.boundsInRoot}" } ?: "null"

    private fun capture(name: String, keyboard: Int) {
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

    private fun topWindow(): View? = ShadowDialog.getLatestDialog()?.takeIf { it.isShowing }?.window?.decorView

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
}
