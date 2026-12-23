package com.toptomcruise.missy.v2.data.deal

import com.toptomcruise.missy.v2.DealStage

/** 商機走到哪一階（票 #395）。順序就是「走得多前面」。 */
enum class DealPhase { PROSPECT, PROPOSAL, NEGOTIATION, WON, LOST }

/** 沒有值（舊雲端、舊快取）或不認得的值一律當潛在。 */
fun DealStage.toPhase(): DealPhase = when (this) {
    DealStage.DEAL_STAGE_PROPOSAL -> DealPhase.PROPOSAL
    DealStage.DEAL_STAGE_NEGOTIATION -> DealPhase.NEGOTIATION
    DealStage.DEAL_STAGE_WON -> DealPhase.WON
    DealStage.DEAL_STAGE_LOST -> DealPhase.LOST
    DealStage.DEAL_STAGE_PROSPECT, DealStage.DEAL_STAGE_UNSPECIFIED, DealStage.UNRECOGNIZED -> DealPhase.PROSPECT
}

fun DealPhase.toProto(): DealStage = when (this) {
    DealPhase.PROSPECT -> DealStage.DEAL_STAGE_PROSPECT
    DealPhase.PROPOSAL -> DealStage.DEAL_STAGE_PROPOSAL
    DealPhase.NEGOTIATION -> DealStage.DEAL_STAGE_NEGOTIATION
    DealPhase.WON -> DealStage.DEAL_STAGE_WON
    DealPhase.LOST -> DealStage.DEAL_STAGE_LOST
}

/** 品牌清單的三區：進行中、潛在、已結束（收合）。 */
enum class BrandSection { ACTIVE, PROSPECT, ENDED }

/** 一個品牌分在哪一區、長條與列尾寫哪一階。 */
data class BrandStanding(val section: BrandSection, val stage: DealPhase)

private val CLOSED = setOf(DealPhase.WON, DealPhase.LOST)

/**
 * 任一商機在提案或議價＝進行中；全部成交或未成交＝已結束；其他（含沒有商機）＝潛在。
 * 寫哪一階：還沒結束的商機裡走得最前面的那個；都結束了就看有沒有成交過。
 */
fun brandStanding(stages: List<DealPhase>): BrandStanding {
    val open = stages.filterNot { it in CLOSED }.maxByOrNull { it.ordinal }
    val stage = open ?: when {
        stages.isEmpty() -> DealPhase.PROSPECT
        DealPhase.WON in stages -> DealPhase.WON
        else -> DealPhase.LOST
    }
    val section = when {
        stages.any { it == DealPhase.PROPOSAL || it == DealPhase.NEGOTIATION } -> BrandSection.ACTIVE
        stages.isNotEmpty() && open == null -> BrandSection.ENDED
        else -> BrandSection.PROSPECT
    }
    return BrandStanding(section, stage)
}

/** 清單上每個品牌的位置；[deals] 是（品牌、階段）。不在清單上的品牌的商機不算。 */
fun brandStandings(brandIds: List<String>, deals: List<Pair<String, DealPhase>>): Map<String, BrandStanding> {
    val byBrand = deals.groupBy({ it.first }, { it.second })
    return brandIds.associateWith { brandStanding(byBrand[it].orEmpty()) }
}

/** 照階段順序計家數（V0 `brandStageCounts`）。 */
fun brandStageCounts(stages: Collection<DealPhase>): List<Pair<DealPhase, Int>> =
    DealPhase.entries.map { stage -> stage to stages.count { it == stage } }

/** 長條高度（dp）：8 ＋ count/max × 30（V0 `stageBarHeightDp`）。 */
fun stageBarHeightDp(count: Int, max: Int): Float =
    8f + if (max <= 0) 0f else count.toFloat() / max * 30f
