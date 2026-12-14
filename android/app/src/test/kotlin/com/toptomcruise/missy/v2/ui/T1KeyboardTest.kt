package com.toptomcruise.missy.v2.ui

import android.app.Application
import android.view.View
import android.view.ViewGroup
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 鍵盤測試：把真正的 ime inset 送進視窗（不是自己畫一條假留白），
 * 斷言游標那一行和它的送出鍵都在鍵盤上方的可見範圍內。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class T1KeyboardTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    @Test
    fun focusedFieldAndSendButtonStayAboveTheKeyboard() {
        val state = mutableStateOf(catalogUi(T1StateId.D3))
        compose.setContent { T1CatalogScreen(state.value) }
        compose.waitForIdle()

        // 打開待查的輸入框，按進欄位讓游標出現。
        compose.onNode(hasTextPart("原話只說「總部這邊就能簽」，沒有提到是誰"))
            .performScrollTo()
            .performClick()
        compose.waitForIdle()
        compose.onNode(hasSetTextAction()).performSemanticsAction(SemanticsActions.RequestFocus)
        compose.waitForIdle()
        compose.onNode(hasSetTextAction()).assertIsFocused()

        val keyboardPx = with(compose.activity.resources.displayMetrics) { 300f * density }.toInt()
        println("KB before scroll ranges: ${scrollRanges()}")
        dispatchIme(keyboardPx)
        compose.mainClock.advanceTimeBy(400)
        compose.waitForIdle()
        println("KB after scroll ranges: ${scrollRanges()}")
        println("KB field bounds: ${compose.onNode(hasSetTextAction()).fetchSemanticsNode().boundsInRoot}")

        val screenHeight = compose.onRoot().fetchSemanticsNode().boundsInRoot.height
        val visibleBottom = screenHeight - keyboardPx
        val field = compose.onNode(hasSetTextAction()).fetchSemanticsNode().boundsInRoot
        val send = compose.onNodeWithTag("pending-fill-send").fetchSemanticsNode().boundsInRoot

        assertTrue("欄位應在畫面內，實際 top=${field.top}", field.top >= -1f)
        assertTrue(
            "游標那一行要在鍵盤上方：field.bottom=${field.bottom}，可見底線=$visibleBottom",
            field.bottom <= visibleBottom + 1f,
        )
        assertTrue("送出鍵應在畫面內，實際 top=${send.top}", send.top >= -1f)
        assertTrue(
            "送出鍵要在鍵盤上方：send.bottom=${send.bottom}，可見底線=$visibleBottom",
            send.bottom <= visibleBottom + 1f,
        )
    }

    @Test
    fun clearingTheKeyboardKeepsTheFieldWhereItIs() {
        val state = mutableStateOf(catalogUi(T1StateId.D3))
        compose.setContent { T1CatalogScreen(state.value) }
        compose.waitForIdle()
        compose.onNode(hasTextPart("原話只說「總部這邊就能簽」，沒有提到是誰"))
            .performScrollTo()
            .performClick()
        compose.waitForIdle()
        compose.onNode(hasSetTextAction()).performSemanticsAction(SemanticsActions.RequestFocus)
        compose.waitForIdle()

        val keyboardPx = with(compose.activity.resources.displayMetrics) { 300f * density }.toInt()
        dispatchIme(keyboardPx)
        compose.mainClock.advanceTimeBy(400)
        compose.waitForIdle()
        dispatchIme(0)
        compose.mainClock.advanceTimeBy(300)
        compose.waitForIdle()

        val field = compose.onNode(hasSetTextAction()).fetchSemanticsNode().boundsInRoot
        assertTrue("收鍵盤後欄位還在畫面內，實際 top=${field.top}", field.top >= -1f)
    }

    /** 用真的視窗 inset 路徑送鍵盤高度，和系統送來的是同一條。 */
    private fun dispatchIme(bottomPx: Int) {
        val insets = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, bottomPx))
            .setVisible(WindowInsetsCompat.Type.ime(), bottomPx > 0)
            .build()
        val root = compose.activity.window.decorView
        compose.runOnUiThread {
            // 整個視窗樹都送一次：Compose 的 inset 監聽掛在實際的 ComposeView 上。
            dispatchToTree(root, insets)
        }
    }

    private fun dispatchToTree(view: View, insets: WindowInsetsCompat) {
        ViewCompat.dispatchApplyWindowInsets(view, insets)
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) dispatchToTree(view.getChildAt(index), insets)
        }
    }

    private fun androidComposeView(): View? {
        val content = compose.activity.window.decorView.findViewById<ViewGroup>(android.R.id.content)
        return findComposeView(content ?: return null)
    }

    private fun findComposeView(view: View): View? {
        if (view.javaClass.name.contains("AndroidComposeView")) return view
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) {
                findComposeView(view.getChildAt(index))?.let { return it }
            }
        }
        return null
    }

    private fun hasTextPart(text: String) = SemanticsMatcher("文字包含 $text") { node ->
        val values = node.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.Text)
            .orEmpty().map { it.text }
        values.any { it.replace("\u2060", "").contains(text) }
    }

    private fun scrollRanges(): List<Float> = compose.onAllNodes(androidx.compose.ui.test.hasScrollAction())
        .fetchSemanticsNodes()
        .mapNotNull {
            it.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange)?.maxValue?.invoke()
        }
}
