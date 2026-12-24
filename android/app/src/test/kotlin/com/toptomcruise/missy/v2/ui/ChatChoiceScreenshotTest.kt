package com.toptomcruise.missy.v2.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.io.File

/**
 * 票 #436：問句下面的選項——選哪一家（卡片）、要不要／哪一天（按鈕）、按過之後；
 * 360dp 寬、100% 與 130%。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class ChatChoiceScreenshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val generation = mutableIntStateOf(0)
    private val shown = mutableStateOf(chat())
    private val out = File("build/reports/chat-choices-436")

    private fun chat(vararg items: ChatItemView): MissyView = MissyView(chat = ChatView(items = items.asList()))

    private fun said(id: String, text: String) = ChatItemView(id, mine = true, text = text)

    private fun shop(label: String, name: String, open: Boolean = true, chosen: Boolean = false) = ChatChoiceView(
        id = "q#$name",
        label = label,
        name = name,
        card = ChatItemView(
            "q#$name:card",
            mine = false,
            text = "",
            card = ChatBrandCardView(name, BrandRowView(name, name, dealCount = 1)),
        ),
        open = open,
        chosen = chosen,
    )

    private fun word(label: String, open: Boolean = true, chosen: Boolean = false) =
        ChatChoiceView(id = "q#$label", label = label, name = null, card = null, open = open, chosen = chosen)

    private fun asked(text: String, vararg choices: ChatChoiceView) =
        ChatItemView("q", mine = false, text = text, choices = choices.asList())

    private val states = listOf(
        "which-shop" to chat(
            said("u", "幫山嵐加個待辦：回電"),
            asked("「回電」要加在哪一家？", shop("就這家", "山嵐茶行"), shop("就這家", "山嵐茶坊")),
        ),
        "yes-no" to chat(
            said("u", "新增山霧美業"),
            asked("已經有「山霧美業」了，要另外建一個嗎？", word("另外建一個"), word("不用了")),
        ),
        "which-day" to chat(
            said("u", "幫週年慶加個待辦：回訪"),
            asked("回訪要排哪一天？", word("今天"), word("明天"), word("下週一"), word("12月31日")),
        ),
        "chosen-shop" to chat(
            said("u", "幫山嵐加個待辦：回電"),
            asked(
                "「回電」要加在哪一家？",
                shop("就這家", "山嵐茶行", open = false, chosen = true),
                shop("就這家", "山嵐茶坊", open = false),
            ),
            said("u2", "就這家：山嵐茶行"),
        ),
        "chosen-word" to chat(
            said("u", "幫週年慶加個待辦：回訪"),
            asked("回訪要排哪一天？", word("今天", open = false), word("明天", open = false, chosen = true), word("下週一", open = false)),
            said("u2", "明天"),
        ),
    )

    @Test
    fun captureAt100() = captureAll(1f)

    @Test
    fun captureAt130() = captureAll(1.3f)

    private fun captureAll(fontScale: Float) {
        // 拉長畫面（寬度不變）拍整串。
        RuntimeEnvironment.setQualifiers("w360dp-h1200dp-xhdpi")
        RuntimeEnvironment.setFontScale(fontScale)
        compose.activityRule.scenario.recreate()
        compose.setContent {
            key(generation.intValue) {
                T1CatalogScreen(catalogUi(T1StateId.K3))
                MissyTheme { MissySheet(shown.value, object : T1Actions {}) {} }
            }
        }
        out.mkdirs()
        val percent = (fontScale * 100).toInt()
        for ((name, state) in states) {
            shown.value = state
            generation.intValue++
            compose.waitForIdle()
            capture("$name-$percent")
        }
        println("Chat choice screenshots: ${out.absolutePath}")
    }

    private fun capture(name: String) {
        val view = compose.activity.window.decorView
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        compose.runOnUiThread {
            val canvas = Canvas(bitmap)
            view.draw(canvas)
            ShadowDialog.getLatestDialog()?.takeIf { it.isShowing }?.window?.decorView?.draw(canvas)
        }
        File(out, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
