package com.toptomcruise.missy.v2.ui

import android.app.Application
import android.view.View
import android.view.ViewGroup
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.designsystem.SHEET_ACTIONS_TAG
import com.toptomcruise.missy.v2.designsystem.SHEET_BODY_TAG
import com.toptomcruise.missy.v2.designsystem.SHEET_HANDLE_TAG
import kotlin.math.abs
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

/**
 * 鍵盤與系統列測試：把真正的 ime／狀態列／導覽列 inset 送進視窗（不是自己畫一條假留白），
 * 斷言游標那一行和它的送出鍵都在鍵盤上方的可見範圍內。
 * 面板是另一個視窗，鍵盤、狀態列、導覽列各只讓一次，量的是面板自己那個視窗。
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
        val send = compose.onNodeWithTag("pending-action:TEXT:q1").fetchSemanticsNode().boundsInRoot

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

    /**
     * 「修正用詞」：點「正確的詞」打字，那一行看得到，固定在底部的「套用修正」也在鍵盤上方。
     * 開的是真正的 MissyBottomSheet（另一個視窗），不是只擺 MissySheetLayout。
     */
    @Test
    fun vocabSheetKeepsTypingLineAndApplyButtonAboveTheKeyboard() {
        openSheet(T1StateId.D11V)
        dispatchInsets(ime = 0.dp)
        settle()
        focusFieldInSheet(1)
        dispatchInsets(ime = KEYBOARD)
        settle()

        val visibleBottom = screenHeight() - px(KEYBOARD)
        val field = focusedFieldInSheet()
        println("KB 修正用詞 field=$field body=${sheetBody()} sheet=${sheetBounds()} 可見底線=$visibleBottom")

        assertTrue("打字那一行不能被狀態列蓋住：$field", field.top >= px(STATUS_BAR) - 1f)
        assertTrue("打字那一行要在鍵盤上方：$field 可見底線=$visibleBottom", field.bottom <= visibleBottom + 1f)
        assertClose("面板底邊要貼在鍵盤上，不能另外留一段空白", visibleBottom, sheetBounds().bottom)
        assertClose("動作列要固定在面板底邊", sheetBounds().bottom, sheetActions().bottom)
        assertBodyMeetsActions()

        val apply = nodeInSheet(hasTextPart("套用修正")).boundsInRoot
        println("KB 修正用詞 套用修正=$apply")
        assertTrue("套用修正要完整露在鍵盤上方：$apply 可見底線=$visibleBottom", apply.bottom <= visibleBottom + 1f)
        assertTrue("套用修正不能被切掉：$apply", apply.height > px(24.dp))
    }

    /** 「講者改名」：打字那一行看得到，固定在底部的「改好」也在鍵盤上方。 */
    @Test
    fun speakerRenameSheetKeepsTypingLineAndRenameButtonAboveTheKeyboard() {
        openSheet(T1StateId.D11N)
        dispatchInsets(ime = 0.dp)
        settle()
        dispatchInsets(ime = KEYBOARD)
        settle()

        val visibleBottom = screenHeight() - px(KEYBOARD)
        val field = focusedFieldInSheet()
        println("KB 講者改名 field=$field body=${sheetBody()} sheet=${sheetBounds()} 可見底線=$visibleBottom")

        assertTrue("打字那一行不能被狀態列蓋住：$field", field.top >= px(STATUS_BAR) - 1f)
        assertTrue("打字那一行要在鍵盤上方：$field 可見底線=$visibleBottom", field.bottom <= visibleBottom + 1f)
        assertBodyMeetsActions()

        val rename = nodeInSheet(hasTextPart("改好")).boundsInRoot
        println("KB 講者改名 改好=$rename")
        assertTrue("改好要完整露在鍵盤上方：$rename 可見底線=$visibleBottom", rename.bottom <= visibleBottom + 1f)
        assertTrue("改好不能被切掉：$rename", rename.height > px(24.dp))
    }

    /** 內容很短的面板：不拉滿、貼齊底部，最後一列不被導覽列蓋住，把手上方只讓一次狀態列。 */
    @Test
    fun shortSheetKeepsItsHeightAndClearsTheNavigationBar() {
        openSheet(T1StateId.D2M)
        dispatchInsets(ime = 0.dp)
        settle()

        val screen = screenHeight()
        val sheet = sheetBounds()
        val handleTop = handleBounds().top
        val lastRow = nodeInSheet(hasTextPart("以後都略過這個對象")).boundsInRoot
        println("KB 更多動作 sheet=$sheet handleTop=$handleTop lastRow=$lastRow 導覽列線=${screen - px(NAV_BAR)}")

        assertClose("短面板要貼齊底部", screen, sheet.bottom)
        assertTrue("短面板不該被拉滿整個畫面：$sheet", sheet.height < screen - px(200.dp))
        // 把手上緣 = 面板上緣 + 一份狀態列 + 把手自己的 8dp；多讓一次就會再多一份狀態列。
        assertClose(
            "把手上方只能有一份狀態列：handleTop=$handleTop sheetTop=${sheet.top}",
            sheet.top + px(STATUS_BAR) + px(8.dp),
            handleTop,
        )
        assertTrue(
            "最後一列要在導覽列上方：lastRow=$lastRow 導覽列線=${screen - px(NAV_BAR)}",
            lastRow.bottom <= screen - px(NAV_BAR) + 1f,
        )
    }

    /** 很高的面板：把手上方只讓一次狀態列，標題與關閉鈕都不被狀態列蓋住。 */
    @Test
    fun tallSheetKeepsTitleAndCloseBelowTheStatusBar() {
        openSheet(T1StateId.D11V)
        dispatchInsets(ime = 0.dp)
        settle()

        val status = px(STATUS_BAR)
        val sheet = sheetBounds()
        val handleTop = handleBounds().top
        val title = nodeInSheet(hasTextPart("修正用詞")).boundsInRoot
        val close = nodeInSheet(hasContentDescription("關閉")).boundsInRoot
        println("KB 高面板 sheet=$sheet handleTop=$handleTop title=$title close=$close")

        assertTrue("高面板要頂到最上面：$sheet", sheet.height >= screenHeight() - status - 1f)
        assertClose(
            "把手上方只能有一份狀態列：handleTop=$handleTop sheetTop=${sheet.top}",
            sheet.top + status + px(8.dp),
            handleTop,
        )
        assertTrue("標題不能被狀態列蓋住：$title", title.top >= status)
        assertTrue("關閉鈕不能被狀態列蓋住：$close", close.top >= status)
    }

    /** 鍵盤收起：面板回到原本高度，捲動區再填滿面板。 */
    @Test
    fun closingTheKeyboardRestoresTheSheetHeight() {
        openSheet(T1StateId.D11V)
        dispatchInsets(ime = 0.dp)
        settle()
        val before = sheetBounds()

        dispatchInsets(ime = KEYBOARD)
        settle()
        val open = sheetBounds()
        println("KB 收放 before=$before open=$open")

        assertTrue("開鍵盤後面板要變矮：before=$before open=$open", open.height < before.height - px(100.dp))
        assertClose("開鍵盤後面板底邊貼在鍵盤上", screenHeight() - px(KEYBOARD), open.bottom)

        dispatchInsets(ime = 0.dp)
        settle()
        val after = sheetBounds()
        println("KB 收放 after=$after bodyAfter=${sheetBody()}")
        assertClose("收鍵盤後面板要回到原本高度：before=$before after=$after", before.height, after.height)
        assertClose("收鍵盤後動作列要停在導覽列上方", after.bottom - px(NAV_BAR), sheetActions().bottom)
        assertBodyMeetsActions()
    }

    // ---- 面板幾何：面板是另一個視窗，節點要在面板自己的子樹裡找 ----

    private val density: Float get() = compose.activity.resources.displayMetrics.density

    private fun px(value: Dp): Float = value.value * density

    private fun openSheet(state: T1StateId) {
        compose.setContent { T1CatalogScreen(catalogUi(state)) }
        compose.waitForIdle()
        settle()
    }

    private fun settle() {
        compose.mainClock.advanceTimeBy(600)
        compose.waitForIdle()
    }

    private fun sheetNode(): SemanticsNode = compose
        .onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.PaneTitle))
        .fetchSemanticsNode()

    private fun sheetBounds(): Rect = sheetNode().boundsInRoot

    private fun sheetBody(): Rect = nodeInSheet(hasTag(SHEET_BODY_TAG)).boundsInRoot

    private fun sheetActions(): Rect = nodeInSheet(hasTag(SHEET_ACTIONS_TAG)).boundsInRoot

    private fun assertBodyMeetsActions() {
        assertClose("捲動區要接到動作列上緣，不能被固定的留白壓扁", sheetActions().top - px(1.dp), sheetBody().bottom)
    }

    private fun handleBounds(): Rect = nodeInSheet(hasTag(SHEET_HANDLE_TAG)).boundsInRoot

    /** 鍵盤上方的可見底線：面板視窗自己的 root 高度減掉鍵盤。 */
    private fun screenHeight(): Float {
        var node = sheetNode()
        while (true) node = node.parent ?: break
        return node.size.height.toFloat()
    }

    private fun sheetNodes(): List<SemanticsNode> {
        val found = mutableListOf<SemanticsNode>()
        fun walk(node: SemanticsNode) {
            found += node
            node.children.forEach(::walk)
        }
        walk(sheetNode())
        return found
    }

    private fun nodeInSheet(matcher: SemanticsMatcher): SemanticsNode =
        sheetNodes().first { matcher.matches(it) }

    private fun nodesInSheet(matcher: SemanticsMatcher): List<SemanticsNode> = sheetNodes().filter { matcher.matches(it) }

    private fun focusedFieldInSheet(): Rect = nodesInSheet(hasSetTextAction())
        .first { it.config.getOrNull(SemanticsProperties.Focused) == true }
        .boundsInRoot

    private fun focusFieldInSheet(index: Int) {
        val field = compose.onAllNodes(hasSetTextAction())[index]
        field.performClick()
        compose.waitForIdle()
        field.performSemanticsAction(SemanticsActions.RequestFocus)
        compose.waitForIdle()
    }

    private fun hasTag(tag: String) = SemanticsMatcher.expectValue(SemanticsProperties.TestTag, tag)

    private fun assertClose(what: String, expected: Float, actual: Float) {
        assertTrue("$what：expected=$expected actual=$actual", abs(expected - actual) <= 1f)
    }

    private val STATUS_BAR = 30.dp
    private val NAV_BAR = 24.dp
    private val KEYBOARD = 300.dp

    /** 用真的視窗 inset 路徑送系統列與鍵盤；活動與面板各一個視窗，兩個都送。 */
    private fun dispatchInsets(status: Dp = STATUS_BAR, nav: Dp = NAV_BAR, ime: Dp = 0.dp) {
        val insets = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.systemBars(), Insets.of(0, px(status).toInt(), 0, px(nav).toInt()))
            .setVisible(WindowInsetsCompat.Type.systemBars(), true)
            .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, px(ime).toInt()))
            .setVisible(WindowInsetsCompat.Type.ime(), ime > 0.dp)
            .build()
        compose.runOnUiThread {
            dispatchToTree(compose.activity.window.decorView, insets)
            ShadowDialog.getShownDialogs().forEach { dialog ->
                dialog.window?.decorView?.let { dispatchToTree(it, insets) }
            }
        }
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
        val values = node.config.getOrNull(SemanticsProperties.Text)
            .orEmpty().map { it.text }
        values.any { it.replace("\u2060", "").contains(text) }
    }

    private fun scrollRanges(): List<Float> = compose.onAllNodes(androidx.compose.ui.test.hasScrollAction())
        .fetchSemanticsNodes()
        .mapNotNull {
            it.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange)?.maxValue?.invoke()
        }
}
