package com.toptomcruise.missy.v2.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.data.draft.TodoActionAvailability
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
 * 票 #420：挑一家並加好、一次三筆、其中一筆沒寫成、反問是哪一家；360dp 寬、100% 與 130%。
 * 句子與卡片的順序照 ChatJourneyTest／ChatTodoJourneyTest 走出來的樣子。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class ChatActScreenshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val generation = mutableIntStateOf(0)
    private val shown = mutableStateOf(chat())
    private val out = File("build/reports/chat-act-420")

    private val actions = TodoActionAvailability(complete = true, snooze = true, remove = true, editText = true)

    private fun chat(vararg items: ChatItemView): MissyView = MissyView(chat = ChatView(items = items.asList()))

    private fun said(id: String, text: String) = ChatItemView(id, mine = true, text = text)

    private fun missy(id: String, text: String) = ChatItemView(id, mine = false, text = text)

    private fun added(id: String, text: String, due: String, deal: String, said: String = "") = ChatItemView(
        "u:$id",
        mine = false,
        text = said,
        todo = ChatTodoCardView(id, dealName = deal, row = DealTodoView(id, text, due, actions = actions), canUndo = true),
    )

    private val states = listOf(
        "pick-add" to chat(
            said("u", "幫最急的那家加個待辦，週五前回電"),
            missy("u:reply", "山嵐茶行的「寄三份樣品」逾期 3 天最急，加了週五前回電。"),
            added("t1", "回電", "12月25日（五）", "週年慶"),
        ),
        "three" to chat(
            said("u", "山嵐加三件：回電、寄樣品、約拜訪"),
            missy("u:reply", "山嵐茶行這三件都加好了。"),
            added("t1", "回電", "期限待確認", "週年慶"),
            added("t2", "寄樣品", "期限待確認", "週年慶"),
            added("t3", "約拜訪", "期限待確認", "週年慶"),
        ),
        "one-failed" to chat(
            said("u", "山嵐加三件：回電、寄樣品、約拜訪"),
            added("t1", "回電", "期限待確認", "週年慶", said = "加好了。"),
            ChatItemView("u:1", mine = false, text = "「寄樣品」還沒加：現在加不了，請稍後再試", retryLabel = "再試一次"),
            added("t3", "約拜訪", "期限待確認", "週年慶"),
        ),
        "which" to chat(
            said("u1", "山嵐跟青川最近怎樣"),
            missy("u1:reply", "兩家都在提案，山嵐茶行 10 月 25 日、青川木作 10 月 28 日聯絡過。"),
            said("u2", "幫剛剛那家加個待辦回電"),
            missy("u2:reply", "你指山嵐茶行還是青川木作？"),
        ),
    )

    @Test
    fun captureActAt100() = captureAll(1f)

    @Test
    fun captureActAt130() = captureAll(1.3f)

    /** 對話停在最新一則，一般高度看不到前面幾張：拉長畫面（寬度不變）拍整串。 */
    @Test
    fun captureWholeListAt100() = captureWholeList(1f)

    @Test
    fun captureWholeListAt130() = captureWholeList(1.3f)

    private fun captureWholeList(fontScale: Float) {
        RuntimeEnvironment.setQualifiers("w360dp-h2000dp-xhdpi")
        captureAll(fontScale, suffix = "-all")
    }

    private fun captureAll(fontScale: Float, suffix: String = "") {
        // 面板是另一個視窗，只有系統字級它才吃得到。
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
            capture("$name$suffix-$percent")
        }
        println("Chat act screenshots: ${out.absolutePath}")
    }

    /** 最上面那個視窗：有面板就是面板，沒有就是畫面本身。 */
    private fun topWindow(): View? = ShadowDialog.getLatestDialog()?.takeIf { it.isShowing }?.window?.decorView

    private fun capture(name: String) {
        val view = compose.activity.window.decorView
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        compose.runOnUiThread {
            val canvas = Canvas(bitmap)
            view.draw(canvas)
            topWindow()?.draw(canvas)
        }
        File(out, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
