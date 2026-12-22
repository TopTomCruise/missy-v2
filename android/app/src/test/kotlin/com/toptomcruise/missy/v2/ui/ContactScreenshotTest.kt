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
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import org.junit.Assert.assertEquals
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

    /** 票 #333：品牌名那一列：一個品牌沒有膠囊、兩個品牌、長品牌名，100% 與 130%。 */
    @Test
    fun captureBrandSwitchAt100And130() {
        val page = catalogUi(T1StateId.K3).brandPage!!
        val two = listOf(BrandPickerBrand(page.brandId, page.brandDisplayName), BrandPickerBrand("brand_qinghe_life", "晴禾生活"))
        val longName = "晴禾選品國際生活股份有限公司台灣分公司"
        val pages = listOf(
            "one-brand" to page.copy(allBrands = two.take(1)),
            "two-brands" to page.copy(allBrands = two),
            "long-name" to page.copy(brandDisplayName = longName, allBrands = two),
        )
        val shown = mutableStateOf(pages.first().second)
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, scale.floatValue)) {
                key(shown.value, scale.floatValue) {
                    MissyTheme { BrandScreen(catalogUi(T1StateId.K3).copy(brandPage = shown.value), object : T1Actions {}) }
                }
            }
        }
        val out = File("build/reports/brand-switch-333").apply { mkdirs() }
        for ((name, view) in pages) {
            for (fontScale in listOf(1f, 1.3f)) {
                scale.floatValue = fontScale
                shown.value = view
                compose.waitForIdle()
                val percent = (fontScale * 100).toInt()
                capture(out, "$name-$percent")
                val title = compose.onNodeWithTag("brand-title").fetchSemanticsNode().boundsInRoot
                val pill = compose.onAllNodesWithTag("brand-switch").fetchSemanticsNodes().singleOrNull()?.boundsInRoot
                assertEquals("$name 兩個以上品牌才有膠囊", view.allBrands.size > 1, pill != null)
                if (pill != null) {
                    assertTrue("$name-$percent 膠囊在品牌名右邊，不重疊", pill.left >= title.right)
                    assertTrue("$name-$percent 膠囊沒有跑出畫面", pill.right <= compose.activity.window.decorView.width)
                }
            }
        }
        scale.floatValue = 1f
        shown.value = pages[1].second
        compose.waitForIdle()
        compose.onNodeWithTag("brand-switch").performClick()
        compose.waitForIdle()
        capture(out, "picker-100")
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
