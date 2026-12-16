package com.toptomcruise.missy.v2.data.deal

import com.toptomcruise.missy.v2.DraftAssignmentStatus
import org.json.JSONObject

/**
 * 只屬於手機本機的歸案輔助狀態（不是契約型別；契約的 Deal／AssignDraft／Draft 都用 contract/gen/kotlin 生成碼）：
 * 佇列 preimage 與最近一次 4 秒復原事件。
 */
data class AssignmentState(
    val dealId: String,
    val brandId: String,
    val shortName: String,
    val status: DraftAssignmentStatus,
    val revision: Long,
) {
    fun toJson(): String = JSONObject()
        .put("dealId", dealId)
        .put("brandId", brandId)
        .put("shortName", shortName)
        .put("status", status.name)
        .put("revision", revision.toString())
        .toString()

    companion object {
        fun parse(raw: String): AssignmentState? = runCatching {
            val obj = JSONObject(raw)
            AssignmentState(
                dealId = obj.optString("dealId"),
                brandId = obj.optString("brandId"),
                shortName = obj.optString("shortName"),
                status = runCatching { DraftAssignmentStatus.valueOf(obj.optString("status")) }
                    .getOrDefault(DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNSPECIFIED),
                revision = obj.optString("revision").toLongOrNull() ?: obj.optLong("revision", 0),
            )
        }.getOrNull()
    }
}

/** 最近一次改選：畫面用來顯示「原本猜的案子」與復原入口。 */
data class DealLastEvent(
    val clientMutationId: String,
    val fromDealId: String,
    val fromShortName: String,
    val fromStatus: DraftAssignmentStatus,
    val toDealId: String,
    val toShortName: String,
    val createdAtMs: Long,
    val draftId: String = "",
) {
    fun toJson(): String = JSONObject()
        .put("clientMutationId", clientMutationId)
        .put("draftId", draftId)
        .put("fromDealId", fromDealId)
        .put("fromShortName", fromShortName)
        .put("fromStatus", fromStatus.name)
        .put("toDealId", toDealId)
        .put("toShortName", toShortName)
        .put("createdAt", createdAtMs.toString())
        .toString()

    companion object {
        fun parse(raw: String?): DealLastEvent? = raw?.takeIf { it.isNotEmpty() }?.let {
            runCatching {
                val obj = JSONObject(it)
                DealLastEvent(
                    clientMutationId = obj.optString("clientMutationId"),
                    fromDealId = obj.optString("fromDealId"),
                    fromShortName = obj.optString("fromShortName"),
                    fromStatus = runCatching { DraftAssignmentStatus.valueOf(obj.optString("fromStatus")) }
                        .getOrDefault(DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNSPECIFIED),
                    toDealId = obj.optString("toDealId"),
                    toShortName = obj.optString("toShortName"),
                    createdAtMs = obj.optString("createdAt").toLongOrNull() ?: 0L,
                    draftId = obj.optString("draftId"),
                )
            }.getOrNull()
        }
    }
}
