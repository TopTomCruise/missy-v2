package com.toptomcruise.missy.v2.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.LocalDate

/**
 * 首頁「到期」四個驗收狀態的截圖：412dp 寬、字級 100% 與 130%。
 * 同品牌兩個商機、很長的品牌、還沒歸品牌、逾期很多件而今天被收進還有 N 件。
 * 只當畫面自查用；行為另有 HomeDueScreenTest 與 HomeDueJourneyTest。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class HomeDueScreenshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val home = mutableStateOf(HomeView())
    private val scale = mutableFloatStateOf(1f)
    private val generation = mutableIntStateOf(0)

    @Test
    fun captureHomeDueStates() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, scale.floatValue)) {
                MissyTheme {
                    key(generation.intValue) { HomeScreen(T1Ui(home = home.value), NoActions) }
                }
            }
        }
        val out = File("build/reports/home-due").apply { mkdirs() }
        val overdueTexts = listOf(
            "回覆總部上週的匯入問題",
            "確認 POS 欄位對照表",
            "安排首週遠端協助",
            "寄出品牌官網改版報價",
            "整理五店擴點時程",
            "確認教育訓練名單",
            "補齊商品主檔範例",
        )
        val overdue = overdueTexts.mapIndexed { index, text ->
            val day = LocalDate.of(2026, 12, 7 + index)
            val (brand, deal) = if (index % 2 == 0) "晴禾選品" to "五店擴點" else "山霧美業" to "品牌官網改版"
            due("o$index", text, T1Format.date(day), today = false, brandName = brand, dealName = deal)
        }
        val states = listOf(
            Triple(
                "01-same-brand-two-deals",
                HomeView(
                    dueTodos = listOf(
                        due("a", "整理 POS 欄位對照表", brandName = "晴禾選品", dealName = "五店擴點"),
                        due("b", "確認品牌官網改版報價", brandName = "晴禾選品", dealName = "品牌官網改版"),
                    ),
                ),
                null,
            ),
            Triple(
                "02-long-brand",
                HomeView(
                    dueTodos = listOf(
                        due(
                            "long",
                            "整理 POS 欄位對照表與首週導入排程",
                            brandName = "山霧美業國際股份有限公司台北旗艦門市與南部加盟事業處",
                            dealName = "五店擴點與南部加盟導入",
                        ),
                        due(
                            "normal",
                            "寄出週年慶提案",
                            "昨天到期",
                            today = false,
                            brandName = "晴禾選品",
                            dealName = "品牌官網改版",
                        ),
                    ),
                ),
                null,
            ),
            Triple(
                "03-unassigned-brand",
                HomeView(
                    dueTodos = listOf(
                        due("u1", "整理 POS 欄位對照表"),
                        due("u2", "回覆總部上週的匯入問題", "昨天到期", today = false),
                    ),
                ),
                null,
            ),
            Triple(
                "04-overdue-today-folded",
                HomeView(
                    dueTodos = overdue + listOf(
                        due("t1", "確認週會簡報", brandName = "晴禾選品", dealName = "五店擴點"),
                        due("t2", "回覆門市合約問題", brandName = "山霧美業", dealName = "週年慶"),
                    ),
                ),
                "還有 4 件",
            ),
        )
        for ((name, view, scrollTo) in states) {
            generation.intValue++
            home.value = view
            for (fontScale in listOf(1f, 1.3f)) {
                scale.floatValue = fontScale
                compose.waitForIdle()
                if (scrollTo != null) {
                    compose.onNode(textContains(scrollTo)).performScrollTo()
                    compose.waitForIdle()
                }
                compose.waitForIdle()
                capture(out, "$name-${(fontScale * 100).toInt()}")
            }
        }
        println("Home due screenshots: ${out.absolutePath}")
    }

    private fun due(
        id: String,
        text: String,
        label: String = "今天",
        today: Boolean = true,
        notSent: Boolean = false,
        brandName: String = "",
        dealName: String = "",
    ) = HomeDueView(
        todoId = id,
        text = text,
        dateLabel = label,
        today = today,
        notSent = notSent,
        brandName = brandName,
        dealName = dealName,
        actions = com.toptomcruise.missy.v2.data.draft.TodoActionAvailability(
            complete = true,
            snooze = true,
            remove = true,
            add = false,
            reply = true,
            editText = true,
        ),
    )

    private fun textContains(needle: String): SemanticsMatcher =
        SemanticsMatcher("文字包含 $needle") { node ->
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().any {
                it.text.replace('\u00A0', ' ').replace("\u2060", "").contains(needle)
            }
        }

    private fun capture(out: File, name: String) {
        compose.waitForIdle()
        val view = compose.activity.window.decorView
        assertTrue("$name 畫面還沒有尺寸", view.width > 0 && view.height > 0)
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        compose.runOnUiThread { view.draw(Canvas(bitmap)) }
        File(out, "$name.png").outputStream().use { stream ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)
        }
    }
}
