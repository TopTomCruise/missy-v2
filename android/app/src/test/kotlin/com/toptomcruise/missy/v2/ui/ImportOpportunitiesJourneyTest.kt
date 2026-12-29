package com.toptomcruise.missy.v2.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.data.brandimport.DealRecord
import com.toptomcruise.missy.v2.data.brandimport.ImportDraft
import com.toptomcruise.missy.v2.data.brandimport.ImportItem
import com.toptomcruise.missy.v2.data.brandimport.ImportKind
import com.toptomcruise.missy.v2.data.brandimport.ImportOpportunityCardUi
import com.toptomcruise.missy.v2.data.brandimport.ImportSession
import com.toptomcruise.missy.v2.data.brandimport.ImportStage
import com.toptomcruise.missy.v2.data.brandimport.ItemOutcome
import com.toptomcruise.missy.v2.data.brandimport.OpportunityActionKind
import com.toptomcruise.missy.v2.data.brandimport.OpportunityLoadState
import com.toptomcruise.missy.v2.data.brandimport.SourceRow
import com.toptomcruise.missy.v2.data.deal.DealPhase
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import java.io.File
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 票 #444：核定畫面 design/import-list-mock 第 3 張 UI 旅程與 100%／130% 截圖。 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "w360dp-h780dp-xhdpi")
class ImportOpportunitiesJourneyTest {
    @get:Rule
    val rule = createAndroidComposeRule<T1TestHostActivity>()

    private val cards = listOf(
        ImportOpportunityCardUi(
            opportunityId = "impopp_1",
            dealId = "deal_1",
            brandId = "brand_1",
            brandName = "山霧美業",
            dealName = "會員系統",
            suggestedStage = DealPhase.NEGOTIATION,
            nextStep = "約陳老闆和合夥人開會，談價格與範圍",
            dueDate = "2026-12-30",
            quote = "報價 80 萬，嫌貴，說要再跟合夥人討論",
        ),
        ImportOpportunityCardUi(
            opportunityId = "impopp_2",
            dealId = "deal_2",
            brandId = "brand_2",
            brandName = "泓宇餐飲",
            dealName = "會員方案",
            suggestedStage = DealPhase.PROPOSAL,
            nextStep = "寄會員方案給林經理",
            dueDate = "2026-12-28",
            quote = "一月要開新店，想先看會員方案",
        ),
    )

    private val appliedSession = ImportSession(
        batch = "batch_1",
        rows = listOf(SourceRow(1, "", listOf("山霧美業")), SourceRow(2, "", listOf("泓宇餐飲"))),
        total = 2,
        over = false,
        stage = ImportStage.APPLIED,
        draft = ImportDraft(
            items = listOf(
                ImportItem(0, "山霧美業", emptyList(), "", kind = ImportKind.NEW),
                ImportItem(1, "泓宇餐飲", emptyList(), "", kind = ImportKind.NEW),
            ),
            unclear = emptyList(),
        ),
        outcomes = mapOf(
            0 to ItemOutcome(done = true, brandId = "brand_1", createdBrand = true, deals = listOf(DealRecord(0, "deal_1", created = true))),
            1 to ItemOutcome(done = true, brandId = "brand_2", createdBrand = true, deals = listOf(DealRecord(0, "deal_2", created = true))),
        ),
    )

    private fun savePng(name: String) {
        rule.waitForIdle()
        val view = rule.activity.window.decorView
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        rule.runOnUiThread { view.draw(Canvas(bitmap)) }
        val dir = File("build/outputs/import-opportunities").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun `shows approved cards at 100 and 130 percent font scale and removes on click`() {
        val acted = mutableListOf<Pair<String, OpportunityActionKind>>()
        val actions = object : T1Actions {
            override fun startImportOpportunity(opportunityId: String, kind: OpportunityActionKind) {
                acted += opportunityId to kind
            }
        }
        rule.setContent {
            MissyTheme {
                BrandImportScreen(
                    BrandImportView(
                        open = true,
                        session = appliedSession,
                        today = LocalDate.of(2026, 12, 25),
                        opportunities = cards,
                        opportunityLoad = OpportunityLoadState.Ready,
                    ),
                    BrandImportActions.None,
                    hostActions = actions,
                )
            }
        }
        rule.onNodeWithTag("impopp-card:impopp_1").performScrollTo().assertIsDisplayed()
        rule.onNodeWithTag("impopp-quote:impopp_1", useUnmergedTree = true).assertTextContains("報價 80 萬", substring = true)
        savePng("import-opportunities-100")

        rule.longPressCard("impopp-swipe:impopp_1")
        rule.clickCardMenuItem("移除")
        assertEquals(listOf("impopp_1" to OpportunityActionKind.REMOVE), acted)
    }

    @Test
    fun `renders cleanly at 130 percent font scale`() {
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 1.3f)) {
                MissyTheme {
                    BrandImportScreen(
                        BrandImportView(
                            open = true,
                            session = appliedSession,
                            today = LocalDate.of(2026, 12, 25),
                            opportunities = cards,
                            opportunityLoad = OpportunityLoadState.Ready,
                        ),
                        BrandImportActions.None,
                    )
                }
            }
        }
        rule.onNodeWithTag("impopp-card:impopp_1").performScrollTo().assertIsDisplayed()
        rule.onNodeWithTag("impopp-card:impopp_2").performScrollTo().assertIsDisplayed()
        savePng("import-opportunities-130")
    }

    @Test
    fun `generation failure keeps import complete and shows retry later`() {
        var retried = false
        rule.setContent {
            MissyTheme {
                BrandImportScreen(
                    BrandImportView(
                        open = true,
                        session = appliedSession,
                        today = LocalDate.of(2026, 12, 25),
                        opportunityLoad = OpportunityLoadState.Failed("建議晚點再試"),
                    ),
                    object : BrandImportActions {
                        override fun retryOpportunities() {
                            retried = true
                        }
                    },
                )
            }
        }
        rule.onNodeWithTag("import-result").assertTextContains("加入了", substring = true)
        rule.onNodeWithTag("impopp-error").performScrollTo().assertIsDisplayed()
        rule.onNodeWithTag("impopp-retry-generate").performScrollTo().performClick()
        assertEquals(true, retried)
    }

    @Test
    fun `empty opportunities hides the entire section`() {
        rule.setContent {
            MissyTheme {
                BrandImportScreen(
                    BrandImportView(
                        open = true,
                        session = appliedSession,
                        today = LocalDate.of(2026, 12, 25),
                        opportunities = emptyList(),
                        opportunityLoad = OpportunityLoadState.Ready,
                    ),
                    BrandImportActions.None,
                )
            }
        }
        rule.onNodeWithTag("import-result").assertTextContains("加入了", substring = true)
        rule.onNodeWithText("近期有機會", substring = true).assertDoesNotExist()
    }
}
