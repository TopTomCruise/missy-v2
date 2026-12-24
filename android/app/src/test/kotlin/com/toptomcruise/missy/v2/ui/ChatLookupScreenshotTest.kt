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
import com.toptomcruise.missy.v2.data.deal.DealPhase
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
import java.time.LocalDate

/** 票 #419：查詢中、5 張卡、查不到、已刪除、品牌商機聯絡人卡，360dp 寬、100% 與 130%。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class ChatLookupScreenshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val generation = mutableIntStateOf(0)
    private val shown = mutableStateOf(chat())
    private val out = File("build/reports/chat-lookup-419")

    private val actions = TodoActionAvailability(complete = true, snooze = true, remove = true, editText = true)

    private fun chat(vararg items: ChatItemView, waiting: Boolean = false, progress: String? = null): MissyView =
        MissyView(chat = ChatView(items = items.asList(), waiting = waiting, progress = progress, busy = waiting))

    private fun said(id: String, text: String) = ChatItemView(id, mine = true, text = text)

    private fun missy(id: String, text: String) = ChatItemView(id, mine = false, text = text)

    private fun found(id: String, text: String, due: String, deal: String) = ChatItemView(
        "u:card$id",
        mine = false,
        text = "",
        todo = ChatTodoCardView(id, dealName = deal, row = DealTodoView(id, text, due, actions = actions)),
    )

    private fun card(id: String, brand: ChatBrandCardView? = null, deal: ChatDealCardView? = null, contact: ChatContactCardView? = null) =
        ChatItemView("u:card$id", mine = false, text = "", card = brand, deal = deal, contact = contact)

    private val brandRow = BrandRowView(
        "b1", "山嵐茶行有限公司台中門市", dealCount = 2, stage = DealPhase.NEGOTIATION, lastContact = LocalDate.parse("2026-10-25"),
    )

    private val dealRow = DealSummaryView("d1", "中秋禮盒與冬季包裝改版提案", facts = emptyList(), todos = emptyList(), stage = DealPhase.PROPOSAL)

    private val contactCard = ContactCardState(
        "c1",
        values = mapOf(
            ContactField.NAME to "林曉晴",
            ContactField.TITLE to "採購經理",
            ContactField.EMAIL to "xiaoqing.lin@example.com",
            ContactField.PHONE to "0900-000-000",
        ),
        brandIds = listOf("b1"),
        knownBrands = listOf(KnownBrandView("b1", "山嵐茶行")),
    )

    private val states = listOf(
        "querying" to chat(said("u", "這週有哪些待辦"), waiting = true, progress = "正在查待辦"),
        "five-cards" to chat(
            said("u", "我手上還有哪些事沒做"),
            missy("u:reply", "還有 7 件沒做，最近的是明天寄三份樣品。"),
            found("t1", "寄三份樣品", "12月25日（五）", "週年慶"),
            found("t2", "寄中秋禮盒的包裝樣品給王經理確認顏色", "12月29日（二）", "中秋禮盒與冬季包裝改版提案"),
            found("t3", "給最終報價", "12月30日（三）", "週年慶"),
            found("t4", "確認到貨數量", "12月31日（四）", "春季補貨"),
            found("t5", "約下次拜訪", "期限待確認", "春季補貨"),
            missy("u:total", "一共 7\u00A0件，這裡列 5\u00A0件。"),
        ),
        "not-found" to chat(said("u", "青川木作有什麼待辦"), missy("u:reply", "青川木作目前沒有待辦。")),
        "deleted" to chat(
            said("u", "山嵐茶行有什麼要做的"),
            missy("u:reply", "還有 3 件。"),
            ChatItemView("u:card0", mine = false, text = "", todo = ChatTodoCardView("t1", note = "已刪除")),
            ChatItemView("u:card1", mine = false, text = "", todo = ChatTodoCardView("t2", note = "正在讀取")),
            ChatItemView(
                "u:card2",
                mine = false,
                text = "",
                retryLabel = "再試一次",
                todo = ChatTodoCardView("t3", note = "現在讀不到"),
            ),
        ),
        "kinds" to chat(
            said("u", "山嵐最久沒聯絡的是哪家、案子跟窗口呢"),
            missy("u:reply", "山嵐茶行 10 月 25 日之後沒聯絡，有一案在提案，窗口是林曉晴。"),
            card("0", brand = ChatBrandCardView("b1", brandRow)),
            card("1", deal = ChatDealCardView("d1", "b1", dealRow)),
            card("2", contact = ChatContactCardView("c1", contactCard)),
            card("3", deal = ChatDealCardView("d2", "", null, note = "還在送出")),
            missy("u:total", "一共 6\u00A0筆，這裡列 4\u00A0筆。"),
        ),
    )

    @Test
    fun captureLookupAt100() = captureAll(1f)

    @Test
    fun captureLookupAt130() = captureAll(1.3f)

    /** 對話停在最新一則，一般高度看不到前面幾張：拉長畫面（寬度不變）拍整串。 */
    @Test
    fun captureWholeListAt100() = captureWholeList(1f)

    @Test
    fun captureWholeListAt130() = captureWholeList(1.3f)

    private fun captureWholeList(fontScale: Float) {
        RuntimeEnvironment.setQualifiers("w360dp-h2000dp-xhdpi")
        captureAll(fontScale, states.filter { it.first == "five-cards" || it.first == "kinds" }, suffix = "-all")
    }

    private fun captureAll(fontScale: Float, wanted: List<Pair<String, MissyView>> = states, suffix: String = "") {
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
        for ((name, state) in wanted) {
            shown.value = state
            generation.intValue++
            compose.waitForIdle()
            capture("$name$suffix-$percent")
        }
        println("Chat lookup screenshots: ${out.absolutePath}")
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
