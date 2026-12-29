package com.toptomcruise.missy.v2.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.TodoCard
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.brief.BriefCardUi
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** 票 #431／#537：首頁「今天先追」3 家收合、展開一張、送出失敗收合、1 家、沒有要追的，100%／130%（虛構客戶）。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w360dp-h1100dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HomeBriefScreenshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val out = File("build/reports/ui431-screenshots")
    private val generation = mutableIntStateOf(0)
    private val shown = mutableStateOf(emptyList<BriefCardView>())

    private fun card(
        key: String,
        brand: String,
        deal: String,
        reason: String,
        next: String,
        todo: TodoCard? = null,
        failedId: String? = null,
    ) = BriefCardView(BriefCardUi("brief_$key", "deal_$key", "brand_$key", brand, deal, reason, next, todo, failedId))

    private val three = listOf(
        card("a", "山霧美業", "會員系統", "報價 12/19 寄出，6 天沒有新往來", "打給林經理，問報價看得怎麼樣"),
        card(
            "b", "晨光髮藝", "線上預約", "「寄兩個同規模的案例給陳店長」逾期 2 天", "寄兩個同規模的案例給陳店長",
            TodoCard.newBuilder().setTodoId("todo_b").setState(TodoState.TODO_STATE_ADDED).build(),
        ),
        card("c", "小島餐飲", "POS 導入", "談到議價，但沒有下一步", "約下週和老闆談價格與上線日"),
    )

    private val failed = listOf(
        card(
            "a", "山霧美業", "會員系統", "報價 12/19 寄出，6 天沒有新往來", "打給林經理，問報價看得怎麼樣",
            failedId = "brief-snooze:brief_a",
        ),
        three[1],
        three[2],
    )

    @Test
    fun captureAt100() = captureAll(1f)

    @Test
    fun captureAt130() = captureAll(1.3f)

    private fun captureAll(fontScale: Float) {
        RuntimeEnvironment.setFontScale(fontScale)
        compose.activityRule.scenario.recreate()
        compose.setContent {
            key(generation.intValue) {
                val base = catalogUi(T1StateId.A0)
                T1CatalogScreen(base.copy(home = base.home.copy(brief = shown.value)))
            }
        }
        out.mkdirs()
        val percent = (fontScale * 100).toInt()
        for ((name, cards) in listOf("three" to three, "failed" to failed, "one" to three.take(1), "none" to emptyList())) {
            shown.value = cards
            generation.intValue++
            compose.waitForIdle()
            cards.forEach { compose.onNodeWithTag("brief-card:${it.card.itemId}").assertExists() }
            capture("$name-$percent")
            if (name == "three") {
                compose.onNodeWithTag("brief-card:brief_a").performClick()
                compose.waitUntil(5_000) {
                    compose.onAllNodes(hasTestTag("brief-open-deal:brief_a")).fetchSemanticsNodes().isNotEmpty()
                }
                compose.waitForIdle()
                capture("expanded-$percent")
            }
        }
        println("Home brief screenshots: ${out.absolutePath}")
    }

    private fun capture(name: String) {
        val view = compose.activity.window.decorView
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        compose.runOnUiThread { view.draw(Canvas(bitmap)) }
        File(out, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
