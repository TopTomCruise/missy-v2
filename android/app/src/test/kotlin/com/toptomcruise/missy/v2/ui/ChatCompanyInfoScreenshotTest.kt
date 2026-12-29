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

/** 票 #463：公司資料對話卡、出處膠囊、修改面板在 360dp、100%／130% 字級各拍一張。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class ChatCompanyInfoScreenshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val generation = mutableIntStateOf(0)
    private val shown = mutableStateOf<Pair<T1Ui, MissyView?>>(catalogUi(T1StateId.K3) to null)
    private val out = File("build/reports/company-info-463")

    private val sampleRows = listOf(
        ChatCompanyInfoRowView("cinfo_1", "價格", "SL-240 崁燈單價 1,450 元；SL-510 軌道燈單價 2,800 元，附電源驅動器，安裝費另計。", clickable = true),
        ChatCompanyInfoRowView("cinfo_2", "年約", "年約滿 50 盞享 85 折；滿 150 盞另議專案價。", clickable = true),
        ChatCompanyInfoRowView("cinfo_3", "交期", "常備款下單後 14 天出貨，特殊色溫需提前 21 天下單。", clickable = true),
    )

    private val sampleCitations = listOf(
        CompanyInfoCitationView("u2:cc:0", "cinfo_1", "價格", "SL-240 崁燈單價 1,450 元，附電源驅動器，安裝費另計。", "貼上的文字", "2026-12-29", "價格・貼上的文字"),
        CompanyInfoCitationView("u2:cc:1", "cinfo_3", "交期", "常備款下單後 14 天出貨，特殊色溫需提前 21 天下單。", "貼上的文字", "2026-12-29", "交期・貼上的文字"),
    )

    private fun chat(vararg items: ChatItemView): Pair<T1Ui, MissyView?> =
        catalogUi(T1StateId.K3) to MissyView(chat = ChatView(items = items.asList()))

    private val savedState = chat(
        ChatItemView("u1", mine = true, text = "SL-240 崁燈單價 1,450 元；SL-510 軌道燈單價 2,800 元，附電源驅動器，安裝費另計。年約滿 50 盞享 85 折。常備款下單後 14 天出貨。"),
        ChatItemView(
            "u1:0",
            mine = false,
            text = "",
            companyInfo = ChatCompanyInfoCardView(
                title = "已記成公司資料",
                badge = "3 則",
                sourceLabel = "貼上的文字",
                rows = sampleRows,
                hint = "點任一列可查看或修改",
                canUndo = true,
            ),
        ),
    )

    private val citedAnswerState = chat(
        ChatItemView("u2", mine = true, text = "SL-240 單價跟交期是多少？"),
        ChatItemView(
            "u2:reply",
            mine = false,
            text = "SL-240 崁燈單價 1,450 元（附電源驅動器，安裝費另計）；常備款下單後 14 天出貨。",
            companyCitations = sampleCitations,
        ),
    )

    private val citationSheetState = catalogUi(T1StateId.K3) to MissyView(
        chat = ChatView(
            items = listOf(
                ChatItemView("u2", mine = true, text = "SL-240 單價是多少？"),
                ChatItemView("u2:reply", mine = false, text = "SL-240 崁燈單價 1,450 元。", companyCitations = sampleCitations.take(1)),
            ),
            companyInfoCitation = sampleCitations.first(),
        ),
    )

    private val editSheetState = catalogUi(T1StateId.K3) to MissyView(
        chat = ChatView(
            companyInfoEditor = CompanyInfoEditorView(
                token = 1,
                entryId = "u1:0",
                infoId = "cinfo_1",
                baseRevision = 1L,
                category = "價格",
                content = "SL-240 崁燈單價 1,450 元；SL-510 軌道燈單價 2,800 元，附電源驅動器，安裝費另計。",
                online = true,
            ),
        ),
    )

    private val undoneState = chat(
        ChatItemView("u3", mine = true, text = "SL-240 單價 1,450 元。"),
        ChatItemView(
            "u3:0",
            mine = false,
            text = "",
            companyInfo = ChatCompanyInfoCardView(
                title = "已復原公司資料",
                badge = null,
                sourceLabel = "貼上的文字",
                rows = emptyList(),
                note = "已復原",
                canUndo = false,
            ),
        ),
    )

    private val conflictState = chat(
        ChatItemView("u4", mine = true, text = "SL-240 單價 1,450 元。"),
        ChatItemView(
            "u4:0",
            mine = false,
            text = "",
            companyInfo = ChatCompanyInfoCardView(
                title = "已記成公司資料",
                badge = null,
                sourceLabel = "貼上的文字",
                rows = sampleRows.take(1).map { it.copy(clickable = false) },
                note = "沒有復原：這則資料後面已經改過。",
                canUndo = false,
            ),
        ),
    )

    @Test
    fun captureCompanyInfoAt100() = captureAll(1f)

    @Test
    fun captureCompanyInfoAt130() = captureAll(1.3f)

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
            "01-saved" to savedState,
            "02-answer-cited" to citedAnswerState,
            "03-citation-sheet" to citationSheetState,
            "04-edit-sheet" to editSheetState,
            "05-undone" to undoneState,
            "06-conflict" to conflictState,
        )) {
            shown.value = state
            generation.intValue++
            compose.waitForIdle()
            capture("$name-$percent")
        }
        println("Company info screenshots: ${out.absolutePath}")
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
