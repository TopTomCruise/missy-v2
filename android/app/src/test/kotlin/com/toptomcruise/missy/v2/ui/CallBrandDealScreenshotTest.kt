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
 * 票 #546 截圖（Pixel 7：412×915dp）：
 * 品牌未定、選完品牌接著問商機、只差商機、都定了、離線送不出去，各 100% 與 130%。
 * 輸出至 build/reports/call-brand-deal-546/，不進版控。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class CallBrandDealScreenshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val scale = mutableFloatStateOf(1f)
    private val uiState = mutableStateOf(sampleUi("brand-unknown"))
    private val gen = mutableIntStateOf(0)
    private val out by lazy { File("build/reports/call-brand-deal-546").apply { mkdirs() } }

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
        val states = listOf(
            "brand-unknown",
            "brand-picked-ask-deal",
            "deal-only",
            "both-settled",
            "offline-failed",
        )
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
        println("Call brand/deal screenshots: ${out.absolutePath}")
    }

    private companion object {
        val NoOpActions = object : T1Actions {}

        val brandGroups = listOf(
            BrandDealGroupView(
                brandId = "brand_qinghe",
                brandDisplayName = "晴禾選品",
                deals = listOf(
                    DealOptionView("deal_qinghe_five", "五店擴點"),
                    DealOptionView("deal_qinghe_web", "品牌官網改版"),
                ),
            ),
            BrandDealGroupView(
                brandId = "brand_qinghe_life",
                brandDisplayName = "晴禾生活",
                deals = listOf(
                    DealOptionView("deal_life_member", "會員整合"),
                ),
            ),
        )

        val allBrands = listOf(
            CallBrandOptionView("brand_qinghe", "晴禾選品"),
            CallBrandOptionView("brand_qinghe_life", "晴禾生活"),
        )

        fun sampleUi(kind: String): T1Ui {
            val base = catalogUi(T1StateId.CALL_C4)
            val baseDraft = requireNotNull(base.draft)
            val online = kind != "offline-failed"
            val match = when (kind) {
                "brand-unknown" -> CallMatchView(
                    source = CallSource.PHONE_CALL,
                    allBrands = allBrands,
                )
                "brand-picked-ask-deal" -> CallMatchView(
                    source = CallSource.PHONE_CALL,
                    chosenBrandId = "brand_qinghe",
                    chosenBrandName = "晴禾選品",
                    canChangeBrand = true,
                    allBrands = allBrands,
                )
                "deal-only" -> CallMatchView(
                    source = CallSource.PHONE_CALL,
                    contactName = "林彥廷",
                    contactTitle = "採購經理",
                    matched = true,
                    chosenBrandId = "brand_qinghe",
                    chosenBrandName = "晴禾選品",
                    canChangeBrand = true,
                    allBrands = allBrands,
                )
                "both-settled" -> CallMatchView(
                    source = CallSource.PHONE_CALL,
                    contactName = "林彥廷",
                    contactTitle = "採購經理",
                    matched = true,
                    chosenBrandId = "brand_qinghe",
                    chosenBrandName = "晴禾選品",
                    canChangeBrand = true,
                    allBrands = allBrands,
                )
                else -> CallMatchView(
                    source = CallSource.PHONE_CALL,
                    pendingBrandId = "brand_qinghe",
                    pendingBrandName = "晴禾選品",
                    allBrands = allBrands,
                    brandSync = MutationSyncView(
                        state = MutationSyncStateUi.REJECTED,
                        clientMutationId = "cm_546_offline",
                        rejection = MutationRejectionUi.OTHER,
                        onlineAction = true,
                        retryEnabled = false,
                    ),
                )
            }
            val deal = DraftDealView(
                brandId = if (kind == "brand-unknown") "brand_fallback_1" else "brand_qinghe",
                brandDisplayName = if (kind == "brand-unknown") "未命名品牌" else "晴禾選品",
                dealId = if (kind == "both-settled") "deal_qinghe_five" else "",
                shortName = if (kind == "both-settled") "五店擴點" else "",
                status = if (kind == "both-settled") DealAssignmentStateUi.CONFIRMED else DealAssignmentStateUi.UNASSIGNED,
                suggestedShortName = "門市導入",
                choices = if (kind == "both-settled") listOf(DealChoiceView("deal_qinghe_web", "brand_qinghe", "品牌官網改版", 1, 1)) else emptyList(),
                allChoices = listOf(
                    DealChoiceView("deal_qinghe_five", "brand_qinghe", "五店擴點", 2, 1),
                    DealChoiceView("deal_qinghe_web", "brand_qinghe", "品牌官網改版", 1, 1),
                ),
                brandGroups = brandGroups,
                actions = DealAssignmentAvailability(
                    confirm = false,
                    pick = online && kind != "offline-failed",
                    create = online && kind != "offline-failed",
                ),
            )
            return base.copy(
                draft = baseDraft.copy(
                    draftId = "draft_546_$kind",
                    brandMonogram = if (kind == "brand-unknown") "?" else "晴",
                    deal = deal,
                    callMatch = match,
                ),
                sync = base.sync.copy(online = online),
                tab = DraftTab.Summary,
            )
        }
    }
}
