package com.toptomcruise.missy.v2.data.brandimport

import com.toptomcruise.missy.v2.BrandImportCompany
import com.toptomcruise.missy.v2.BrandImportDeal
import com.toptomcruise.missy.v2.BrandImportEntry
import com.toptomcruise.missy.v2.BrandImportResponse
import com.toptomcruise.missy.v2.DealStage
import com.toptomcruise.missy.v2.GenerateImportOpportunitiesRequest
import com.toptomcruise.missy.v2.ImportOpportunity
import com.toptomcruise.missy.v2.ImportOpportunityList
import com.toptomcruise.missy.v2.data.DealFakeCloud
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.brand.BrandCatalog
import com.toptomcruise.missy.v2.data.contact.ContactCloud
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.deal.DealCoordinator
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.data.testDatabase
import com.toptomcruise.missy.v2.data.timeline.TimelineWrites
import java.time.LocalDate
import java.time.ZoneId
import kotlin.test.assertEquals
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test

class Review456Test {
    private val clock = FixedClock(1_798_000_000_000)
    private val vault = Vault(testDatabase(), clock, { ZoneId.of("Asia/Taipei") })
    private val cloud = DealFakeCloud()
    private var quoteFrom: (String) -> String = { "想看報價" }
    private val api = object : CloudApi by cloud {
        override suspend fun generateImportOpportunities(request: GenerateImportOpportunitiesRequest): ImportOpportunityList =
            ImportOpportunityList.newBuilder().setWorkspaceId("ws_test").addAllItems(
                request.candidatesList.map {
                    ImportOpportunity.newBuilder().setOpportunityId("opp_${it.dealId}").setDealId(it.dealId).setBrandId(it.brandId)
                        .setBrandName("山霧美業").setSuggestedStage(DealStage.DEAL_STAGE_NEGOTIATION).setNextStep("約陳老闆談價格").setQuote(quoteFrom(it.getSourceLines(0))).build()
                },
            ).build()
    }
    private val catalog = BrandCatalog(vault, api)
    private val contacts = ContactCloud(vault, api, "ws_test", clock, CoroutineScope(Dispatchers.Unconfined), { true }, { true }, { emptySet() })
    private val deals = DealCoordinator(vault, api, clock)
    private val run = BrandImportRun(
        vault, api, catalog, TimelineWrites(vault, api, catalog, "ws_test") { true }, contacts, deals, { LocalDate.of(2026, 12, 25) },
    ) { true }

    private fun imported(count: Int): ImportSession = runBlocking {
        cloud.base.importAnswer = {
            BrandImportResponse.newBuilder().addAllCompanies(
                (1..count).map { row ->
                    BrandImportCompany.newBuilder().setName("客戶甲$row").addRows(row).addDeals(
                        BrandImportDeal.newBuilder().setName("會員案$row").addNotes(BrandImportEntry.newBuilder().setRow(row).setText("想看報價")),
                    ).build()
                },
            ).build()
        }
        val rows = (1..count).map { SourceRow(it, "", listOf("客戶甲$it", "會員案$it", "想看報價")) }
        val started = ImportSession("batch", rows, count, false).also(run::save)
        val preview = (run.analyze(started) as ImportAnalyzed.Ready).session
        val items = preview.draft.items.map { it.copy(kind = ImportKind.NEW, unsure = false, targets = emptyList()) }
        run.apply(preview.copy(draft = preview.draft.copy(items = items)))
    }

    @Test
    fun `undoing the whole import takes its opportunity cards away too`() = runBlocking {
        val done = imported(1)
        deals.opportunities.generate(requireNotNull(run.opportunityRequest(done)))
        assertEquals(1, deals.opportunities.snapshot(emptySet()).size)

        val undone = run.undo(done)

        assertEquals(emptyList<String>() to emptyList(), undone.kept to undone.failed)
        assertEquals(0, cloud.deals.size)
        assertEquals(emptyList(), deals.opportunities.snapshot(emptySet()).map { it.opportunityId })
    }

    @Test
    fun `the quote on an opportunity card is really in the file when the row has an amount`() = runBlocking {
        val line = "報價 1,200,000，嫌貴"
        cloud.base.importAnswer = {
            BrandImportResponse.newBuilder().addCompanies(
                BrandImportCompany.newBuilder().setName("山霧美業").addRows(1).addDeals(BrandImportDeal.newBuilder().setName("會員案")),
            ).build()
        }
        val started = ImportSession("batch", listOf(SourceRow(1, "", listOf("山霧美業", "會員案", line))), 1, false).also(run::save)
        val done = run.apply((run.analyze(started) as ImportAnalyzed.Ready).session)
        quoteFrom = { sent -> sent.substring(sent.indexOf("報價")) }

        deals.opportunities.generate(requireNotNull(run.opportunityRequest(done)))

        assertEquals(emptyList(), deals.opportunities.snapshot(emptySet()).map { it.quote }.filterNot { it in line })
    }
}
