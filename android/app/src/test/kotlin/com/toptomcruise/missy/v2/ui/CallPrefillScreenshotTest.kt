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
import com.toptomcruise.missy.v2.data.contact.CallPrefillState
import com.toptomcruise.missy.v2.data.contact.CallSource
import com.toptomcruise.missy.v2.data.deal.DealAssignmentAvailability
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 票 #541 截圖（Pixel 7：412×915dp）：
 * Missy 填好品牌商機與對方姓名、同名問是不是這一位、矛盾留空給選項，各 100% 與 130%。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class CallPrefillScreenshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val scale = mutableFloatStateOf(1f)
    private val uiState = mutableStateOf(sampleUi("auto-prefilled"))
    private val gen = mutableIntStateOf(0)
    private val out by lazy { File("build/reports/call-prefill-541").apply { mkdirs() } }

    @Test
    fun captureAllStatesAt100And130() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, scale.floatValue)) {
                MissyTheme {
                    key(gen.intValue) {
                        DraftScreen(uiState.value, NoOpActions)
                    }
                }
            }
        }
        val states = listOf("auto-prefilled", "same-name-disambiguate", "contradiction-options")
        for (name in states) {
            for (fontScale in listOf(1f, 1.3f)) {
                scale.floatValue = fontScale
                uiState.value = sampleUi(name)
                gen.intValue++
                compose.waitForIdle()
                val view = compose.activity.window.decorView
                assertTrue("$name view has size", view.width > 0 && view.height > 0)
                val bmp = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
                compose.runOnUiThread { view.draw(Canvas(bmp)) }
                val pct = (fontScale * 100).toInt()
                File(out, "$name-$pct.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
        }
        println("Call prefill screenshots: ${out.absolutePath}")
    }

    private companion object {
        val NoOpActions = object : T1Actions {}

        val allBrands = listOf(
            CallBrandOptionView("brand_qinghe", "晴禾選品"),
            CallBrandOptionView("brand_shanwu", "山霧美業"),
        )

        fun sampleUi(kind: String): T1Ui {
            val base = catalogUi(T1StateId.CALL_C4)
            val baseDraft = requireNotNull(base.draft)
            val match = when (kind) {
                "auto-prefilled" -> CallMatchView(
                    source = CallSource.LINE_CALL,
                    lineName = "晴禾-陳怡君",
                    contactName = "陳怡君",
                    remembered = true,
                    chosenBrandId = "brand_qinghe",
                    chosenBrandName = "晴禾選品",
                    canChangeBrand = true,
                    allBrands = allBrands,
                    prefillState = CallPrefillState.AUTO_CREATED,
                    brandAutoPrefilled = true,
                )
                "same-name-disambiguate" -> CallMatchView(
                    source = CallSource.PHONE_CALL,
                    chosenBrandId = "brand_qinghe",
                    chosenBrandName = "晴禾選品",
                    canChangeBrand = true,
                    allBrands = allBrands,
                    prefillState = CallPrefillState.AUTO_DISAMBIGUATE,
                    brandAutoPrefilled = true,
                    disambiguationContacts = listOf(
                        CallContactOptionView("ct_1", "林經理", "採購"),
                        CallContactOptionView("ct_2", "林經理", "營運"),
                    ),
                )
                else -> CallMatchView(
                    source = CallSource.LINE_CALL,
                    lineName = "王大明",
                    chosenBrandId = "brand_qinghe",
                    chosenBrandName = "晴禾選品",
                    canChangeBrand = true,
                    allBrands = allBrands,
                    brandAutoPrefilled = true,
                    suggestedOptions = listOf("陳怡君", "王大明"),
                )
            }
            val deal = DraftDealView(
                brandId = "brand_qinghe",
                brandDisplayName = "晴禾選品",
                dealId = "deal_qinghe_five",
                shortName = "五店擴點",
                status = DealAssignmentStateUi.CONFIRMED,
                suggestedShortName = "五店擴點",
                choices = emptyList(),
                allChoices = listOf(DealChoiceView("deal_qinghe_five", "brand_qinghe", "五店擴點", 2, 1)),
                autoAssigned = true,
                brandGroups = listOf(
                    BrandDealGroupView(
                        brandId = "brand_qinghe",
                        brandDisplayName = "晴禾選品",
                        deals = listOf(DealOptionView("deal_qinghe_five", "五店擴點")),
                    ),
                ),
                actions = DealAssignmentAvailability(
                    confirm = false,
                    pick = true,
                    create = true,
                ),
            )
            return base.copy(
                draft = baseDraft.copy(
                    draftId = "draft_541_$kind",
                    brandMonogram = "晴",
                    callMatch = match,
                    deal = deal,
                ),
                sync = base.sync.copy(online = true),
                tab = DraftTab.Summary,
            )
        }
    }
}
