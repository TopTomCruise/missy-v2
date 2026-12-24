package com.toptomcruise.missy.v2.data.deal

import java.io.File
import org.json.JSONObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** 票 #419：查詢講的品牌階段與手機品牌清單，雲端與手機讀同一份案例。 */
class BrandStageVectorTest {
    @Test
    fun 同一組案例_手機品牌清單的階段一樣() {
        val dir = System.getProperty("missy.contractVectors") ?: error("少了 missy.contractVectors")
        val cases = JSONObject(File(dir, "brand-stage.json").readText()).getJSONArray("cases")
            .let { items -> (0 until items.length()).map(items::getJSONObject) }

        val stages = cases.associate { item ->
            val deals = item.getJSONArray("deals").let { list -> (0 until list.length()).map { DealPhase.valueOf(list.getString(it)) } }
            item.getString("brand") to brandStanding(deals).stage.name
        }

        assertEquals(cases.associate { it.getString("brand") to it.getString("expected") }, stages)
    }
}
