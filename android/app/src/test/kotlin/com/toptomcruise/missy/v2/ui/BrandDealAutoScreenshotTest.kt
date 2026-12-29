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
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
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
import com.toptomcruise.missy.v2.designsystem.noOrphan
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

    /** [keepState]：草稿更新時沿用同一份畫面狀態（正式畫面的行為），不整段重建。 */
    @Composable
    private fun Host(actions: T1Actions, keepState: Boolean = false) {
        val density = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(density.density, scale.floatValue)) {
            MissyTheme {
                key(if (keepState) 0 else currentDraft.value.hashCode()) {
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
        compose.onNodeWithTag("draft-auto-rename-cancel").performClick()
        compose.waitForIdle()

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
    @Test
    fun reviewFailedRename() {
        var attempted = false
        compose.setContent { Host(object : T1Actions {
            override fun renameDraftBrand(draftId: String, brandId: String, newName: String) {
                attempted = true // 模擬寫入失敗，草稿維持原值
            }
        }) }
        compose.onNodeWithTag("draft-auto-created-brand").performClick()
        val input = compose.onNode(hasSetTextAction() and
            hasAnyAncestor(hasTestTag("draft-auto-rename-input")), useUnmergedTree = true)
        input.performTextClearance()
        input.performTextInput("星河精品咖啡")
        compose.onNodeWithTag("draft-auto-rename-save").performClick()
        compose.waitForIdle()
        assertTrue(attempted)
        if (compose.onAllNodes(hasTestTag("draft-auto-rename-input")).fetchSemanticsNodes().isEmpty()) {
            compose.onNodeWithTag("draft-auto-created-brand").performClick()
        }
        assertEquals("星河精品咖啡", input.fetchSemanticsNode().config[
            androidx.compose.ui.semantics.SemanticsProperties.EditableText].text)
    }

    private fun typeBrandName(name: String) {
        val input = compose.onNode(
            hasSetTextAction() and hasAnyAncestor(hasTestTag("draft-auto-rename-input")),
            useUnmergedTree = true,
        )
        input.performTextClearance()
        input.performTextInput(name)
        compose.onNodeWithTag("draft-auto-rename-save").performClick()
        compose.waitForIdle()
    }

    @Test
    fun 改名沒成功面板留著並說原因_成功才關() {
        var sent = 0
        compose.setContent {
            Host(
                object : T1Actions {
                    override fun renameDraftBrand(draftId: String, brandId: String, newName: String) {
                        sent += 1
                    }
                },
                keepState = true,
            )
        }
        compose.onNodeWithTag("draft-auto-created-brand").performClick()
        typeBrandName("星河精品咖啡")

        currentDraft.value = createdDraft().copy(
            autoRename = DraftAutoRenameStatus("brand_star", attempt = 1, error = "沒有網路，連上後再試"),
        )
        compose.waitForIdle()
        compose.onNodeWithTag("draft-auto-rename-failure", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("draft-auto-rename-save").assertIsEnabled().performClick()
        compose.waitForIdle()
        assertEquals("同一個面板可以再按", 2, sent)

        currentDraft.value = createdDraft().copy(autoRename = DraftAutoRenameStatus("brand_star", attempt = 2, saved = true))
        compose.waitForIdle()
        compose.onNodeWithTag("draft-auto-rename-input").assertDoesNotExist()

        // 再開一次：上一次的結果不能讓新面板自己關掉。
        compose.onNodeWithTag("draft-auto-created-brand").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("draft-auto-rename-input").assertExists()
    }

    @Test
    fun 只有新建項目時_全部復原只有一顆_沒有看細節() {
        currentDraft.value = createdDraft().copy(todos = emptyList())
        compose.setContent { Host(object : T1Actions {}) }

        compose.onAllNodes(hasText(noOrphan("全部復原"))).assertCountEquals(1)
        compose.onNodeWithTag("draft-auto-expand").assertDoesNotExist()
    }

    @Test
    fun 已經不能改名的項目不顯示編輯圖示() {
        val base = createdDraft()
        currentDraft.value = base.copy(
            autoActions = base.autoActions.map {
                it.toBuilder().setState(DraftAutoState.DRAFT_AUTO_STATE_SUPERSEDED).build()
            },
        )
        compose.setContent { Host(object : T1Actions {}) }

        compose.onNodeWithContentDescription("改品牌名稱", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithContentDescription("改商機名稱", useUnmergedTree = true).assertDoesNotExist()
    }
}
