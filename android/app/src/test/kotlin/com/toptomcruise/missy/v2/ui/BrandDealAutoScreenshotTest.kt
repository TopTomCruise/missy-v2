package com.toptomcruise.missy.v2.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.protobuf.Timestamp
import com.toptomcruise.missy.v2.DraftAutoAction
import com.toptomcruise.missy.v2.DraftAutoActionKind
import com.toptomcruise.missy.v2.DraftAutoState
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissySpacing
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import androidx.compose.foundation.background
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.io.File

/** 票 #510：草稿頁的新建品牌／商機、改名、復原、相近候選 Compose 測試與 100%/130% 截圖。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class BrandDealAutoScreenshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val scale = mutableFloatStateOf(1f)
    private val currentDraft = mutableStateOf(createdDraft())
    private val out = File("build/reports/brand-deal-auto-510").apply { mkdirs() }

    private fun setFontScale(fontScale: Float) {
        scale.floatValue = fontScale
        compose.runOnUiThread {
            val res = compose.activity.resources
            @Suppress("DEPRECATION")
            val config = res.configuration.apply {
                this.fontScale = fontScale
            }
            @Suppress("DEPRECATION")
            res.updateConfiguration(config, res.displayMetrics)
        }
    }

    private fun capture(name: String, includeDialog: Boolean = false) {
        compose.waitForIdle()
        val view = compose.activity.window.decorView
        assertTrue("畫面還沒有尺寸", view.width > 0 && view.height > 0)
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        compose.runOnUiThread {
            val canvas = Canvas(bitmap)
            view.draw(canvas)
            if (includeDialog) {
                ShadowDialog.getLatestDialog()?.takeIf { it.isShowing }?.window?.decorView?.draw(canvas)
            }
        }
        File(out, name).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun baseDraft(): DraftView = catalogUi(T1StateId.S5).draft!!.copy(
        draftId = "draft_510",
        autoActionsEnabled = true,
        autoActions = emptyList(),
        similarBrands = emptyList(),
        similarDeals = emptyList(),
    )

    private fun createdDraft(): DraftView = baseDraft().copy(
        autoActions = listOf(
            DraftAutoAction.newBuilder()
                .setKind(DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_CREATE_BRAND)
                .setDraftId("draft_510")
                .setItemId("brand_star")
                .setOccurredAt(Timestamp.newBuilder().setSeconds(1_797_465_600L))
                .setState(DraftAutoState.DRAFT_AUTO_STATE_APPLIED)
                .setText("星河咖啡")
                .build(),
            DraftAutoAction.newBuilder()
                .setKind(DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_CREATE_DEAL)
                .setDraftId("draft_510")
                .setItemId("brand_star")
                .setDealId("deal_north")
                .setOccurredAt(Timestamp.newBuilder().setSeconds(1_797_465_600L))
                .setState(DraftAutoState.DRAFT_AUTO_STATE_APPLIED)
                .setText("雙北加盟")
                .build(),
        ),
    )

    private fun undoneDraft(): DraftView = baseDraft().copy(
        autoActions = listOf(
            DraftAutoAction.newBuilder()
                .setKind(DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_CREATE_BRAND)
                .setDraftId("draft_510")
                .setItemId("brand_star")
                .setOccurredAt(Timestamp.newBuilder().setSeconds(1_797_465_600L))
                .setState(DraftAutoState.DRAFT_AUTO_STATE_UNDONE)
                .setText("星河咖啡")
                .build(),
            DraftAutoAction.newBuilder()
                .setKind(DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_CREATE_DEAL)
                .setDraftId("draft_510")
                .setItemId("brand_star")
                .setDealId("deal_north")
                .setOccurredAt(Timestamp.newBuilder().setSeconds(1_797_465_600L))
                .setState(DraftAutoState.DRAFT_AUTO_STATE_UNDONE)
                .setText("雙北加盟")
                .build(),
        ),
    )

    private fun similarDraft(): DraftView = baseDraft().copy(
        deal = null,
        todos = emptyList(),
        similarBrands = listOf(
            SimilarCandidateView("brand_lumi", "Lumi Skincare"),
            SimilarCandidateView("brand_shanlan", "山嵐茶業"),
        ),
    )

    @Composable
    private fun Host(actions: T1Actions) {
        val density = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(density.density, scale.floatValue)) {
            MissyTheme {
                key(currentDraft.value.hashCode()) {
                    Column(
                        Modifier
                            .fillMaxSize()
                            .background(MissyColors.canvas)
                            .padding(MissySpacing.x16),
                    ) {
                        DraftMissyAutoSection(
                            draft = currentDraft.value,
                            online = true,
                            busy = false,
                            includeAssignmentCard = false,
                            actions = actions,
                        )
                    }
                }
            }
        }
    }

    @Test
    fun 新建_改名_復原_相近選項_互動與截圖() {
        var renamedBrand: Pair<String, String>? = null
        var undoAllDraftId: String? = null
        var pickedSimilarBrand: Pair<String, String>? = null
        val recorder = object : T1Actions {
            override fun renameDraftBrand(draftId: String, brandId: String, newName: String) {
                renamedBrand = brandId to newName
            }

            override fun undoDraftAutoAll(draftId: String) {
                undoAllDraftId = draftId
            }

            override fun pickSimilarBrand(draftId: String, brandId: String) {
                pickedSimilarBrand = draftId to brandId
            }
        }
        compose.setContent { Host(recorder) }

        // 1. 新建了什麼（100% / 130%）
        currentDraft.value = createdDraft()
        for (fontScale in listOf(1f, 1.3f)) {
            setFontScale(fontScale)
            capture("brand-deal-created-${(fontScale * 100).toInt()}.png")
        }

        // 2. 改名（100% / 130%）＋空白驗證
        setFontScale(1f)
        ShadowDialog.reset()
        compose.onNodeWithTag("draft-auto-created-brand").performClick()
        compose.waitForIdle()
        val renameInput = compose.onNode(
            hasSetTextAction() and hasAnyAncestor(hasTestTag("draft-auto-rename-input")),
            useUnmergedTree = true,
        )
        renameInput.performTextClearance()
        compose.onNodeWithTag("draft-auto-rename-save").assertIsNotEnabled()
        renameInput.performTextInput("星河精品咖啡")
        compose.onNodeWithTag("draft-auto-rename-save").assertIsEnabled()
        for (fontScale in listOf(1f, 1.3f)) {
            setFontScale(fontScale)
            capture("brand-deal-rename-${(fontScale * 100).toInt()}.png", includeDialog = true)
        }
        setFontScale(1f)
        compose.onNodeWithTag("draft-auto-rename-save").performClick()
        compose.waitForIdle()
        assertEquals("brand_star" to "星河精品咖啡", renamedBrand)

        // 3. 復原按鈕＋復原後狀態（100% / 130%）
        compose.onNodeWithTag("draft-auto-summary-undo").performClick()
        compose.waitForIdle()
        assertEquals("draft_510", undoAllDraftId)
        currentDraft.value = undoneDraft()
        for (fontScale in listOf(1f, 1.3f)) {
            setFontScale(fontScale)
            capture("brand-deal-undone-${(fontScale * 100).toInt()}.png")
        }

        // 4. 名稱相近時的選項（100% / 130%）＋點選觸發
        currentDraft.value = similarDraft()
        for (fontScale in listOf(1f, 1.3f)) {
            setFontScale(fontScale)
            capture("brand-deal-similar-${(fontScale * 100).toInt()}.png")
        }
        setFontScale(1f)
        compose.onNodeWithTag("draft-similar-brand:brand_lumi").performClick()
        compose.waitForIdle()
        assertEquals("draft_510" to "brand_lumi", pickedSimilarBrand)
    }
}
