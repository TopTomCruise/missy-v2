package com.toptomcruise.missy.v2.data.brandimport

import android.app.Application
import com.toptomcruise.missy.v2.Deal
import com.toptomcruise.missy.v2.DealStage
import com.toptomcruise.missy.v2.GenerateImportOpportunitiesRequest
import com.toptomcruise.missy.v2.ImportOpportunity
import com.toptomcruise.missy.v2.ImportOpportunityAction
import com.toptomcruise.missy.v2.ImportOpportunityActionKind
import com.toptomcruise.missy.v2.ImportOpportunityList
import com.toptomcruise.missy.v2.Receipt
import com.toptomcruise.missy.v2.ReceiptStatus
import com.toptomcruise.missy.v2.SuppressionReason
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.deal.DealPhase
import com.toptomcruise.missy.v2.data.deal.DealWriteResult
import com.toptomcruise.missy.v2.data.draft.ClientIds
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.data.net.ProtoJson
import com.toptomcruise.missy.v2.data.testVault
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 票 #444：「近期有機會」建議的資料層行為、4 秒復原、與採用走既有動作。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ImportOpportunityCoordinatorTest {
    private val now = Instant.parse("2026-12-25T04:00:00Z")
    private val clock = FixedClock(now.toEpochMilli())
    private val vault = testVault(clock, ZoneId.of("Asia/Taipei"))

    private fun item(
        id: String,
        dealId: String = "deal_$id",
        brandId: String = "brand_$id",
        brandName: String = "品牌$id",
        stage: DealStage = DealStage.DEAL_STAGE_NEGOTIATION,
        expiresAt: String = now.plusSeconds(7 * 86_400L).toString(),
    ) = ImportOpportunity.newBuilder()
        .setOpportunityId(id)
        .setBatchId("batch_1")
        .setDealId(dealId)
        .setBrandId(brandId)
        .setBrandName(brandName)
        .setDealName("商機$id")
        .setCurrentStage(DealStage.DEAL_STAGE_PROSPECT)
        .setSuggestedStage(stage)
        .setNextStep("約陳老闆談價格")
        .setDueDate("2026-12-30")
        .setQuote("報價 80 萬，嫌貴")
        .setExpiresAt(expiresAt)
        .build()

    private class FakeCalls {
        val stageChanges = mutableListOf<Triple<String, DealPhase, String>>()
        val todosAdded = mutableListOf<Triple<String, String, String>>()
        val actions = mutableListOf<ImportOpportunityAction>()
        var failGenerate = false
        var list = ImportOpportunityList.getDefaultInstance()
    }

    private fun coordinator(calls: FakeCalls): ImportOpportunityCoordinator {
        var seq = 0
        val api = object : CloudApi by FakeCloudApi() {
            override suspend fun generateImportOpportunities(request: GenerateImportOpportunitiesRequest): ImportOpportunityList {
                if (calls.failGenerate) throw ApiException.network(IOException("offline"))
                return calls.list
            }

            override suspend fun importOpportunities(): ImportOpportunityList = calls.list

            override suspend fun importOpportunityAction(opportunityId: String, bodyJson: String): Receipt {
                calls.actions += ImportOpportunityAction.newBuilder().also { ProtoJson.parseInto(bodyJson, it) }.build()
                return Receipt.newBuilder().setStatus(ReceiptStatus.RECEIPT_STATUS_APPLIED).build()
            }
        }
        return ImportOpportunityCoordinator(
            vault = vault,
            api = api,
            clock = clock,
            ids = ClientIds { "cm_${++seq}" },
            schedule = {},
            changeStage = { _, dealId, stage, _, mutationId ->
                calls.stageChanges += Triple(dealId, stage, mutationId)
                DealWriteResult.Saved(
                    Deal.newBuilder().setDealId(dealId).setStage(
                        when (stage) {
                            DealPhase.PROSPECT -> DealStage.DEAL_STAGE_PROSPECT
                            DealPhase.PROPOSAL -> DealStage.DEAL_STAGE_PROPOSAL
                            DealPhase.NEGOTIATION -> DealStage.DEAL_STAGE_NEGOTIATION
                            DealPhase.WON -> DealStage.DEAL_STAGE_WON
                            DealPhase.LOST -> DealStage.DEAL_STAGE_LOST
                        },
                    ).setRevision(2).build(),
                )
            },
            addTodo = { _, dealId, text, _, mutationId ->
                calls.todosAdded += Triple(dealId, text, mutationId)
            },
        )
    }

    @Test
    fun `hides expired, closed, brief duplicates, and caps at 5`() = runBlocking {
        vault.saveDeal(Deal.newBuilder().setDealId("deal_closed").setBrandId("brand_closed").setStage(DealStage.DEAL_STAGE_WON).build())
        val calls = FakeCalls().apply {
            list = ImportOpportunityList.newBuilder()
                .setWorkspaceId("ws_1")
                .addItems(item("expired", expiresAt = now.minusSeconds(60).toString()))
                .addItems(item("closed", dealId = "deal_closed", brandId = "brand_closed"))
                .addItems(item("brief_dup", brandId = "brand_in_brief"))
                .addItems(item("1"))
                .addItems(item("2"))
                .addItems(item("3"))
                .addItems(item("4"))
                .addItems(item("5"))
                .addItems(item("6"))
                .build()
        }
        val coord = coordinator(calls)
        coord.refresh()

        val cards = coord.snapshot(briefBrandIds = setOf("brand_in_brief"))
        assertEquals(listOf("1", "2", "3", "4", "5"), cards.map { it.opportunityId })
    }

    @Test
    fun `adopt supports 4s undo and then invokes existing stage and todo actions`() = runBlocking {
        vault.saveDeal(
            Deal.newBuilder().setDealId("deal_1").setBrandId("brand_1")
                .setStage(DealStage.DEAL_STAGE_PROSPECT).setRevision(1).build(),
        )
        val calls = FakeCalls().apply {
            list = ImportOpportunityList.newBuilder().setWorkspaceId("ws_1").addItems(item("1", dealId = "deal_1", brandId = "brand_1")).build()
        }
        val coord = coordinator(calls)
        coord.refresh()

        val undoneId = requireNotNull(coord.start("1", OpportunityActionKind.ADOPT))
        assertTrue(coord.snapshot(emptySet()).isEmpty())
        assertTrue(coord.undo(undoneId))
        assertEquals(listOf("1"), coord.snapshot(emptySet()).map { it.opportunityId })
        clock.now += 5_000
        coord.flush()
        assertTrue(calls.stageChanges.isEmpty())
        assertTrue(calls.todosAdded.isEmpty())

        requireNotNull(coord.start("1", OpportunityActionKind.ADOPT))
        clock.now += 4_000
        coord.flush()
        assertEquals(listOf(Triple("deal_1", DealPhase.NEGOTIATION, "imp_opp_stg:1")), calls.stageChanges)
        assertEquals(listOf(Triple("deal_1", "約陳老闆談價格", "imp_opp_td:1")), calls.todosAdded)
        assertEquals(listOf(ImportOpportunityActionKind.IMPORT_OPPORTUNITY_ACTION_KIND_ADOPT), calls.actions.map { it.kind })
        assertTrue(coord.snapshot(emptySet()).isEmpty())
    }

    @Test
    fun `remove attaches optional reason and generation failure says retry later`() = runBlocking {
        val calls = FakeCalls().apply {
            failGenerate = true
            list = ImportOpportunityList.newBuilder().setWorkspaceId("ws_1").addItems(item("1")).build()
        }
        val coord = coordinator(calls)
        val req = GenerateImportOpportunitiesRequest.newBuilder().setBatchId("batch_1").setToday("2026-12-25").build()

        assertFalse(coord.generate(req))
        assertEquals(OpportunityLoadState.Failed(ImportOpportunityCoordinator.RETRY_LATER), coord.loadState.value)

        calls.failGenerate = false
        assertTrue(coord.retryGenerate())
        assertEquals(OpportunityLoadState.Ready, coord.loadState.value)

        val removeId = requireNotNull(coord.start("1", OpportunityActionKind.REMOVE))
        assertTrue(coord.setRemovalReason(removeId, SuppressionReason.SUPPRESSION_REASON_TOO_EARLY))
        clock.now += 4_000
        coord.flush()
        assertEquals(SuppressionReason.SUPPRESSION_REASON_TOO_EARLY, calls.actions.single().removalReason)
    }
}
