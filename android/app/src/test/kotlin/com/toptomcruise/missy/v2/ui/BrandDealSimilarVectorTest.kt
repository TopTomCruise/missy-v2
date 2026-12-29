package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.DraftAssignmentStatus
import com.toptomcruise.missy.v2.DraftSimilarCandidate
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** 票 #510：相近選項什麼時候收掉，雲端與手機讀同一份案例。 */
class BrandDealSimilarVectorTest {
    @Test
    fun 同一組案例_手機收掉的相近選項一樣() {
        val dir = System.getProperty("missy.contractVectors") ?: error("少了 missy.contractVectors")
        val cases = JSONObject(File(dir, "brand-deal-auto.json").readText()).getJSONArray("similarVisibilityCases")
        for (index in 0 until cases.length()) {
            val case = cases.getJSONObject(index)
            val input = case.getJSONObject("input")
            val unassigned = DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED
            val confirmed = DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED
            val draft = Draft.newBuilder()
                .setBrandId(input.getString("brandId"))
                .setBrandAssignmentStatus(if (input.getBoolean("brandUnresolved")) unassigned else confirmed)
                .setAssignmentStatus(if (input.getBoolean("dealUnresolved")) unassigned else confirmed)
                .setDealId(if (input.getBoolean("dealUnresolved")) "" else "deal_picked")
                .addAllSimilarBrands(
                    input.getJSONArray("brandCandidateIds").strings().map {
                        DraftSimilarCandidate.newBuilder().setEntityId(it).build()
                    },
                )
                .addAllSimilarDeals(
                    input.getJSONArray("dealCandidates").let { items ->
                        (0 until items.length()).map(items::getJSONObject).map {
                            DraftSimilarCandidate.newBuilder()
                                .setEntityId(it.getString("dealId"))
                                .setBrandId(it.getString("brandId"))
                                .build()
                        }
                    },
                )
                .build()
            val expected = case.getJSONObject("expect")
            val name = case.getString("name")
            assertEquals(expected.getJSONArray("brandIds").strings(), openSimilarBrands(draft).map { it.entityId }, name)
            assertEquals(expected.getJSONArray("dealIds").strings(), openSimilarDeals(draft).map { it.entityId }, name)
        }
    }

    private fun JSONArray.strings(): List<String> = (0 until length()).map(::getString)
}
