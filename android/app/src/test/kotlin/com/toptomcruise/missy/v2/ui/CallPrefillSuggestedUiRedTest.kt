package com.toptomcruise.missy.v2.ui

import android.app.Application
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.data.contact.CallPrefillState
import com.toptomcruise.missy.v2.data.contact.CallSource
import com.toptomcruise.missy.v2.data.deal.DealAssignmentAvailability
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
class CallPrefillSuggestedUiRedTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val clicked = mutableListOf<String>()

    private fun hasVisibleText(expected: String) = SemanticsMatcher("text=$expected") { node ->
        node.config.getOrNull(SemanticsProperties.Text)
            ?.any { it.text.replace("\u2060", "") == expected } == true
    }

    @Test
    fun `項目4_品牌已確認但商機只是SUGGESTED時_標Missy建議且留著確認鈕`() {
        val match = CallMatchView(
            source = CallSource.PHONE_CALL,
            chosenBrandId = "brand_a",
            chosenBrandName = "晴禾選品",
            suggestedBrandName = null,
            brandAutoPrefilled = true,
            prefillState = CallPrefillState.NONE,
        )
        val deal = DraftDealView(
            brandId = "brand_a",
            brandDisplayName = "晴禾選品",
            dealId = "deal_a1",
            shortName = "五店擴點",
            suggestedShortName = "五店擴點",
            status = DealAssignmentStateUi.SUGGESTED,
            autoAssigned = false,
            choices = emptyList(),
            allChoices = emptyList(),
            actions = DealAssignmentAvailability(confirm = true, pick = true, create = true),
        )
        compose.setContent {
            MissyTheme {
                CallBrandDealCard(
                    draftId = "draft_4",
                    match = match,
                    deal = deal,
                    online = true,
                    autoBusy = false,
                    actions = object : T1Actions {
                        override fun confirmDeal(draftId: String) { clicked += "deal:$draftId" }
                        override fun confirmSuggestedCallBrand(draftId: String) { clicked += "brand:$draftId" }
                    },
                    onOpenBrandPicker = {},
                    onChangeBrandPicker = {},
                )
            }
        }
        compose.waitForIdle()
        assertTrue(
            "商機只是建議時應標 Missy 建議",
            compose.onAllNodes(hasVisibleText("Missy 建議"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty(),
        )
        assertTrue(
            "商機只是建議時應有確認鈕",
            compose.onAllNodesWithTag("deal-action:CONFIRM:draft_4").fetchSemanticsNodes().isNotEmpty(),
        )
        assertTrue(
            "商機只是建議時不應把確認鈕換成復原",
            compose.onAllNodesWithTag("call-prefill-undo").fetchSemanticsNodes().isEmpty(),
        )
        compose.onNodeWithTag("deal-action:CONFIRM:draft_4").performClick()
        assertEquals(listOf("deal:draft_4"), clicked)
    }

    @Test
    fun `項目4b_品牌也只是SUGGESTED時_確認鈕走confirmSuggestedCallBrand`() {
        val match = CallMatchView(
            source = CallSource.PHONE_CALL,
            chosenBrandId = "brand_a",
            chosenBrandName = "晴禾選品",
            suggestedBrandName = "晴禾選品",
            brandAutoPrefilled = true,
            prefillState = CallPrefillState.NONE,
        )
        val deal = DraftDealView(
            brandId = "brand_a",
            brandDisplayName = "晴禾選品",
            dealId = "deal_a1",
            shortName = "五店擴點",
            suggestedShortName = "五店擴點",
            status = DealAssignmentStateUi.SUGGESTED,
            autoAssigned = false,
            choices = emptyList(),
            allChoices = emptyList(),
            actions = DealAssignmentAvailability(confirm = true, pick = true, create = true),
        )
        compose.setContent {
            MissyTheme {
                CallBrandDealCard(
                    draftId = "draft_4b",
                    match = match,
                    deal = deal,
                    online = true,
                    autoBusy = false,
                    actions = object : T1Actions {
                        override fun confirmDeal(draftId: String) { clicked += "deal:$draftId" }
                        override fun confirmSuggestedCallBrand(draftId: String) { clicked += "brand:$draftId" }
                    },
                    onOpenBrandPicker = {},
                    onChangeBrandPicker = {},
                )
            }
        }
        compose.waitForIdle()
        assertTrue(
            "品牌與商機都只是建議時應標 Missy 建議",
            compose.onAllNodes(hasVisibleText("Missy 建議"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty(),
        )
        assertTrue(
            "雲端品牌尚未確認時，確認鈕應走 call-confirm-brand",
            compose.onAllNodesWithTag("call-confirm-brand").fetchSemanticsNodes().isNotEmpty(),
        )
        compose.onNodeWithTag("call-confirm-brand").performClick()
        assertEquals(listOf("brand:draft_4b"), clicked)
    }
}
