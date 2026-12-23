package com.toptomcruise.missy.v2.data.deal

import net.jqwik.api.Arbitraries
import net.jqwik.api.Arbitrary
import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.Provide
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** 票 #395：品牌分在哪一區、算在哪一條長條。範例照票上的話寫死，通則用固定種子隨機轟炸。 */
class BrandStageRulesTest {
    private fun standing(vararg stages: DealPhase) = brandStanding(stages.toList())

    @Test
    fun `品牌還沒有商機算潛在`() {
        assertEquals(BrandStanding(BrandSection.PROSPECT, DealPhase.PROSPECT), standing())
    }

    @Test
    fun `任一商機在提案或議價就是進行中_取走得最前面的那一個`() {
        assertEquals(BrandStanding(BrandSection.ACTIVE, DealPhase.PROPOSAL), standing(DealPhase.PROSPECT, DealPhase.PROPOSAL))
        assertEquals(
            BrandStanding(BrandSection.ACTIVE, DealPhase.NEGOTIATION),
            standing(DealPhase.NEGOTIATION, DealPhase.PROPOSAL, DealPhase.WON),
        )
    }

    @Test
    fun `全部成交或未成交就是已結束_有成交算成交_沒有算未成交`() {
        assertEquals(BrandStanding(BrandSection.ENDED, DealPhase.WON), standing(DealPhase.LOST, DealPhase.WON))
        assertEquals(BrandStanding(BrandSection.ENDED, DealPhase.LOST), standing(DealPhase.LOST, DealPhase.LOST))
    }

    @Test
    fun `成交過又開了新的潛在商機_算潛在`() {
        assertEquals(BrandStanding(BrandSection.PROSPECT, DealPhase.PROSPECT), standing(DealPhase.WON, DealPhase.PROSPECT))
    }

    @Provide
    fun boards(): Arbitrary<List<List<DealPhase>>> =
        Arbitraries.of(DealPhase.entries).list().ofMaxSize(4).list().ofMinSize(1).ofMaxSize(8)

    private fun board(brands: List<List<DealPhase>>): Map<String, BrandStanding> = brandStandings(
        brandIds = brands.indices.map { "brand_$it" },
        deals = brands.flatMapIndexed { index, stages -> stages.map { "brand_$index" to it } },
    )

    @Property(seed = "395001", tries = 500)
    fun `每個品牌只落在一區_長條總數等於品牌數`(@ForAll("boards") brands: List<List<DealPhase>>) {
        val standings = board(brands)
        val sections = BrandSection.entries.map { section -> standings.filterValues { it.section == section }.keys }
        assertEquals(brands.size, sections.sumOf { it.size })
        assertEquals(brands.indices.map { "brand_$it" }.toSet(), sections.flatten().toSet())

        val bars = brandStageCounts(standings.values.map { it.stage })
        assertEquals(DealPhase.entries.toList(), bars.map { it.first })
        // 有商機的品牌數＋沒有商機的潛在品牌數。
        val withDeals = brands.count { it.isNotEmpty() }
        val emptyProspects = brands.indices.count { brands[it].isEmpty() && standings.getValue("brand_$it").stage == DealPhase.PROSPECT }
        assertEquals(withDeals + emptyProspects, bars.sumOf { it.second })
        assertEquals(brands.size, bars.sumOf { it.second })
    }

    @Property(seed = "395002", tries = 500)
    fun `改一個商機的階段最多只移動一個品牌`(
        @ForAll("boards") brands: List<List<DealPhase>>,
        @ForAll next: DealPhase,
        @ForAll pick: Int,
    ) {
        val slots = brands.flatMapIndexed { brand, stages -> stages.indices.map { brand to it } }
        if (slots.isEmpty()) return
        val (brand, deal) = slots[Math.floorMod(pick, slots.size)]
        val changed = brands.mapIndexed { b, stages ->
            if (b != brand) stages else stages.mapIndexed { d, stage -> if (d == deal) next else stage }
        }
        val before = board(brands)
        val after = board(changed)
        assertTrue(before.keys.all { it == "brand_$brand" || before[it] == after[it] })
    }

    @Test
    fun `長條高度照 V0_空的留底 8`() {
        assertEquals(8f, stageBarHeightDp(0, 2))
        assertEquals(38f, stageBarHeightDp(2, 2))
        assertEquals(8f, stageBarHeightDp(0, 0))
    }
}
