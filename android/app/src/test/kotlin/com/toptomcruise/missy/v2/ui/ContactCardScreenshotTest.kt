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
 * 票 #375：聯絡人卡在對話和聯絡人頁，360dp 寬、100% 與 130%。
 * 改欄位時送進真正的鍵盤 inset，斷言那一欄和「完成」都在鍵盤上方。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class ContactCardScreenshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val generation = mutableIntStateOf(0)
    private val shown = mutableStateOf<Pair<T1Ui, MissyView?>>(catalogUi(T1StateId.K3) to null)
    private val out = File("build/reports/contact-375")

    private fun card(
        edits: Map<ContactField, ContactFieldEditView> = emptyMap(),
        expanded: Boolean = false,
    ) = ContactCardState(
        contactId = CONTACT,
        values = mapOf(
            ContactField.NAME to "林經理",
            ContactField.PHONE to "0912-345-678",
            ContactField.EMAIL to "lin@shanwu.example",
        ),
        edits = edits,
        brandIds = listOf("brand_a"),
        knownBrands = listOf(KnownBrandView("brand_a", "山霧美業")),
        expanded = expanded,
    )

    private fun chat(card: ContactCardState): Pair<T1Ui, MissyView?> = catalogUi(T1StateId.K3) to MissyView(
        chat = ChatView(
            items = listOf(
                ChatItemView("u1", mine = true, text = "山霧美業的窗口是林經理，0912-345-678，lin@shanwu.example"),
                ChatItemView("u1:0", mine = false, text = "加好了。", contact = ChatContactCardView(CONTACT, card, canUndo = true)),
            ),
        ),
    )

    private fun page(card: ContactCardState): Pair<T1Ui, MissyView?> =
        catalogUi(T1StateId.K10).copy(contactCard = card) to null

    @Test
    fun captureContactCardsAt100() = captureContactCards(1f)

    @Test
    fun captureContactCardsAt130() = captureContactCards(1.3f)

    private fun captureContactCards(fontScale: Float) {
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
        val states = listOf(
            "chat" to chat(card()),
            "chat-more" to chat(card(expanded = true)),
            "page" to page(card()),
        )
        val typing = listOf(
            Triple("page-typing-taxid", ContactField.TAX_ID) { edit: Map<ContactField, ContactFieldEditView> -> page(card(edit, expanded = true)) },
            Triple("chat-typing-email", ContactField.EMAIL) { edit: Map<ContactField, ContactFieldEditView> -> chat(card(edit)) },
            Triple("chat-typing-taxid", ContactField.TAX_ID) { edit: Map<ContactField, ContactFieldEditView> -> chat(card(edit, expanded = true)) },
        )
        val percent = (fontScale * 100).toInt()
        for ((name, state) in states) {
            show(state)
            capture("$name-$percent", keyboard = 0)
        }
        for ((name, field, state) in typing) {
            val text = if (field == ContactField.EMAIL) "lin@shanwu.example" else "24567891"
            show(state(mapOf(field to ContactFieldEditView(text, focus = true))))
            val keyboard = (300f * compose.activity.resources.displayMetrics.density).toInt()
            compose.onNode(
                SemanticsMatcher.expectValue(SemanticsProperties.Focused, true),
                useUnmergedTree = true,
            ).assertExists("$name-$percent：游標要在那一欄")
            dispatchIme(keyboard)
            compose.mainClock.advanceTimeBy(600)
            compose.waitForIdle()
            capture("$name-$percent", keyboard)
            assertAboveKeyboard("$name-$percent", "contact-input:$CONTACT:${field.name}", keyboard)
            assertAboveKeyboard("$name-$percent", "contact-field-done:$CONTACT:${field.name}", keyboard)
            dispatchIme(0)
        }
        println("Contact card screenshots: ${out.absolutePath}")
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

    private companion object {
        const val CONTACT = "contact_lin"
    }
}
