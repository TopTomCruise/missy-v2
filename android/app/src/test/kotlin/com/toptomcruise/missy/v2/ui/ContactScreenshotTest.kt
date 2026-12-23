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
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.io.File

/** 票 #230：每個新畫面 412dp 寬、100% 與 130% 截圖，供逐張對示意稿。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class ContactScreenshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val current = mutableStateOf(T1StateId.K1)
    private val scale = mutableFloatStateOf(1f)
    private val generation = mutableIntStateOf(0)

    @Test
    fun captureAllContactStatesAt100And130() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, scale.floatValue)) {
                key(current.value, generation.intValue) { T1CatalogApp(current.value) }
            }
        }
        val out = File("build/reports/contacts-230").apply { mkdirs() }
        val states = listOf(
            T1StateId.K1, T1StateId.K2, T1StateId.K3, T1StateId.K4, T1StateId.K5, T1StateId.K6,
            T1StateId.K7, T1StateId.K8, T1StateId.K9, T1StateId.K10, T1StateId.K11,
            T1StateId.K12, T1StateId.K13, T1StateId.K14, T1StateId.K15, T1StateId.K16,
            T1StateId.K17, T1StateId.K18,
            T1StateId.K28, T1StateId.K29, T1StateId.K30, T1StateId.K31, T1StateId.CALL_C7,
            T1StateId.K32, T1StateId.CALL_C7X,
        )
        for (id in states) {
            for (fontScale in listOf(1f, 1.3f)) {
                scale.floatValue = fontScale
                current.value = id
                generation.intValue++
                compose.waitForIdle()
                capture(out, "${id.name}-${(fontScale * 100).toInt()}")
            }
        }
        println("Contact screenshots: ${out.absolutePath}")
    }

    /** 票 #366：品牌清單 0／1／多個、長名稱、品牌頁與新增／改名面板，100% 與 130%。 */
    @Test
    fun captureBrandListAt100And130() {
        val longName = "晴禾選品國際生活股份有限公司台灣分公司"
        val rows = listOf(
            BrandRowView("brand_qinghe", "晴禾選品", 2),
            BrandRowView("brand_hongyu", "泓宇餐飲", 0),
            BrandRowView("brand_unnamed", "未命名品牌", 1),
        )
        val base = catalogUi(T1StateId.K3)
        fun list(vararg shownRows: BrandRowView) =
            base.copy(screen = T1Screen.BrandList, brandPage = null, brandList = BrandListView(shownRows.toList(), ready = true, loading = false))
        fun panel(brandId: String?, name: String, online: Boolean = true) =
            BrandNamePanelView(1, brandId, name, rows, online)
        val page = base.brandPage!!
        val states = listOf(
            "list-0" to list(),
            "list-1" to list(rows.first()),
            "list-many" to list(*rows.toTypedArray()),
            "list-long-name" to list(BrandRowView("brand_long", longName, 12), rows[1]),
            "page-long-name" to base.copy(screen = T1Screen.Brand, brandPage = page.copy(brandDisplayName = longName)),
            "sheet-add-same-name" to list(*rows.toTypedArray()).copy(brandNamePanel = panel(null, "晴禾選品")),
            "sheet-rename-offline" to base.copy(screen = T1Screen.Brand, brandNamePanel = panel(page.brandId, "晴禾生活館", online = false)),
        )
        val shown = mutableStateOf(states.first().second)
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, scale.floatValue)) {
                key(generation.intValue) {
                    MissyTheme {
                        val ui = shown.value
                        if (ui.screen == T1Screen.BrandList) BrandListScreen(ui, object : T1Actions {}) else BrandScreen(ui, object : T1Actions {})
                    }
                }
            }
        }
        val out = File("build/reports/brand-list-366").apply { mkdirs() }
        for ((name, ui) in states) {
            for (fontScale in listOf(1f, 1.3f)) {
                scale.floatValue = fontScale
                shown.value = ui
                generation.intValue++
                compose.waitForIdle()
                capture(out, "$name-${(fontScale * 100).toInt()}")
            }
        }
    }

    private fun capture(out: File, name: String) {
        compose.waitForIdle()
        val view = compose.activity.window.decorView
        assertTrue("$name 畫面寬高要大於 0", view.width > 0 && view.height > 0)
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        compose.runOnUiThread { view.draw(Canvas(bitmap)) }
        File(out, "$name.png").outputStream().use { stream -> bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream) }
        val dialog = ShadowDialog.getLatestDialog()?.takeIf { it.isShowing }?.window?.decorView
        if (dialog != null && dialog.width > 0 && dialog.height > 0) {
            val sheet = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            compose.runOnUiThread {
                val canvas = Canvas(sheet)
                view.draw(canvas)
                dialog.draw(canvas)
            }
            File(out, "$name-sheet.png").outputStream().use { stream -> sheet.compress(Bitmap.CompressFormat.PNG, 100, stream) }
        }
    }
}
