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
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

/** 票 #530：貼網址的幾個畫面在 360dp、100%／130% 字級各拍一張。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class ChatWebReadScreenshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val generation = mutableIntStateOf(0)
    private val shown = mutableStateOf<Pair<T1Ui, MissyView?>>(catalogUi(T1StateId.K3) to null)
    private val out = File("build/reports/read-url-530")

    private val url = "https://www.qinghe.example/products"
    private val longLabel = "www.qinghe.example/products/outdoor-solar/sl-240-garden-light?lang=zh-TW"

    private val citation = CompanyInfoCitationView("u5:cc:0", "cinfo_1", "價格", "SL-240 禮盒單價 480 元，最低訂購 50 盒。", longLabel, "2026-12-30", "價格・$longLabel")

    private fun chat(vararg items: ChatItemView, waiting: Boolean = false, progress: String? = null): Pair<T1Ui, MissyView?> =
        catalogUi(T1StateId.K3) to MissyView(chat = ChatView(items = items.asList(), waiting = waiting, progress = progress))

    private val askState = chat(
        ChatItemView("u1", mine = true, text = url),
        ChatItemView(
            "u1:reply",
            mine = false,
            text = "這個網址要怎麼用？",
            choices = listOf(
                ChatChoiceView("u1:o0", "整理重點", null, null, open = true, chosen = false),
                ChatChoiceView("u1:o1", "記成公司資料", null, null, open = true, chosen = false),
            ),
        ),
    )

    private val readingState = chat(
        ChatItemView("u2", mine = true, text = "記成公司資料"),
        waiting = true,
        progress = "正在讀網頁",
    )

    private val savedState = chat(
        ChatItemView("u3", mine = true, text = "$url 記成公司資料"),
        ChatItemView(
            "u3:0",
            mine = false,
            text = "",
            companyInfo = ChatCompanyInfoCardView(
                title = "已記成公司資料",
                badge = "2 則",
                // 抬頭只放網域；放不下就一行省略。
                sourceLabel = "www.qinghe-outdoor-solar-lighting.example",
                rows = listOf(
                    ChatCompanyInfoRowView("cinfo_1", "價格", "SL-240 禮盒單價 480 元，最低訂購 50 盒。", clickable = true),
                    ChatCompanyInfoRowView("cinfo_2", "保固", "全系列保固 2 年。", clickable = true),
                ),
                hint = "點任一列可查看或修改",
                note = "有 1 則跟網頁對不上，沒有記。",
                canUndo = true,
            ),
        ),
    )

    private val answerState = chat(
        ChatItemView("u4", mine = true, text = "整理重點"),
        ChatItemView(
            "u4:reply",
            mine = false,
            text = "・SL-240 禮盒單價 480 元\n・最低訂購 50 盒\n・保固 2 年\n出處：www.qinghe.example/products",
        ),
    )

    private val failureState = chat(
        ChatItemView("u5", mine = true, text = "www.qinghe.example/member 記成公司資料"),
        ChatItemView("u5:reply", mine = false, text = "這個網頁要登入才看得到，我讀不到。可以把內容直接貼給我。"),
    )

    private val citationSheetState = catalogUi(T1StateId.K3) to MissyView(
        chat = ChatView(
            items = listOf(
                ChatItemView("u6", mine = true, text = "SL-240 單價是多少？"),
                ChatItemView("u6:reply", mine = false, text = "SL-240 禮盒單價 480 元。", companyCitations = listOf(citation)),
            ),
            companyInfoCitation = citation,
        ),
    )

    private val citedAnswerState = catalogUi(T1StateId.K3) to MissyView(
        chat = ChatView(
            items = listOf(
                ChatItemView("u7", mine = true, text = "SL-240 單價是多少？"),
                ChatItemView("u7:reply", mine = false, text = "SL-240 禮盒單價 480 元。", companyCitations = listOf(citation)),
            ),
        ),
    )

    @Test
    fun captureWebReadAt100() = captureAll(1f)

    @Test
    fun captureWebReadAt130() = captureAll(1.3f)

    private fun captureAll(fontScale: Float) {
        RuntimeEnvironment.setFontScale(fontScale)
        compose.activityRule.scenario.recreate()
        compose.setContent {
            key(generation.intValue) {
                val (ui, missy) = shown.value
                T1CatalogScreen(ui)
                if (missy != null) MissyTheme { MissySheet(missy, object : T1Actions {}) {} }
            }
        }
        out.mkdirs()
        val percent = (fontScale * 100).toInt()
        for ((name, state) in listOf(
            "01-ask" to askState,
            "02-reading" to readingState,
            "03-saved" to savedState,
            "04-answer" to answerState,
            "05-cited" to citedAnswerState,
            "06-citation-sheet" to citationSheetState,
            "07-unreadable" to failureState,
        )) {
            shown.value = state
            generation.intValue++
            compose.waitForIdle()
            capture("$name-$percent")
        }
        println("Web read screenshots: ${out.absolutePath}")
    }

    private fun topWindow(): View? = ShadowDialog.getLatestDialog()?.takeIf { it.isShowing }?.window?.decorView

    private fun capture(name: String) {
        compose.waitForIdle()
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
