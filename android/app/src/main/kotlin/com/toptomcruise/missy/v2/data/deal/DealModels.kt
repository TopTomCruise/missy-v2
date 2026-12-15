package com.toptomcruise.missy.v2.data.deal

import com.toptomcruise.missy.v2.BrandFact
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.Receipt
import com.toptomcruise.missy.v2.TodoCard
import com.toptomcruise.missy.v2.data.net.ProtoJson
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant

/**
 * 案子在手機端的最小契約模型。
 *
 * 合約已把 Deal／AssignDraft 放進 deal.proto，但 android 目前這批 contract/gen/kotlin 還是舊的
 * （沒有 Deal 生成碼，Draft 生成碼也還沒有 deal 欄位）。手機只把需要的欄位用 proto JSON
 * 規則獨立解析，等合約生成碼同步後可以無痛換回；送出時仍完全照契約的欄位名稱。
 */
enum class DealAssignmentStatus { UNSPECIFIED, SUGGESTED, CONFIRMED, UNASSIGNED }

enum class DealAssignmentSource { UNSPECIFIED, MODEL }

data class DealWire(
    val workspaceId: String = "",
    val dealId: String,
    val brandId: String,
    val shortName: String,
    val revision: Long = 0,
    val createdAtMs: Long = 0,
    val updatedAtMs: Long = 0,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("workspaceId", workspaceId)
        .put("dealId", dealId)
        .put("brandId", brandId)
        .put("shortName", shortName)
        .put("revision", revision.toString())

    companion object {
        fun parse(obj: JSONObject): DealWire = DealWire(
            workspaceId = obj.optString("workspaceId"),
            dealId = obj.optString("dealId"),
            brandId = obj.optString("brandId"),
            shortName = obj.optString("shortName"),
            revision = obj.optString("revision").toLongOrNull() ?: obj.optLong("revision", 0),
            createdAtMs = parseTimestamp(obj.opt("createdAt")),
            updatedAtMs = parseTimestamp(obj.opt("updatedAt")),
        )

        fun parseJson(raw: String): DealWire = parse(JSONObject(raw))
    }
}

data class DealListWire(
    val workspaceId: String = "",
    val brandId: String = "",
    val deals: List<DealWire> = emptyList(),
) {
    companion object {
        fun parseJson(raw: String): DealListWire {
            val root = JSONObject(raw)
            val array = root.optJSONArray("deals") ?: JSONArray()
            val deals = buildList {
                for (i in 0 until array.length()) {
                    array.optJSONObject(i)?.let { add(DealWire.parse(it)) }
                }
            }
            return DealListWire(root.optString("workspaceId"), root.optString("brandId"), deals)
        }
    }
}

data class DealSnapshotWire(
    val workspaceId: String = "",
    val deal: DealWire,
    val facts: List<BrandFact> = emptyList(),
    val todos: List<TodoCard> = emptyList(),
    val draftIds: List<String> = emptyList(),
) {
    fun toJson(): JSONObject {
        val factsArray = JSONArray()
        for (fact in facts) factsArray.put(JSONObject(ProtoJson.write(fact)))
        val todosArray = JSONArray()
        for (todo in todos) todosArray.put(JSONObject(ProtoJson.write(todo)))
        val draftArray = JSONArray()
        for (id in draftIds) draftArray.put(id)
        return JSONObject()
            .put("workspaceId", workspaceId)
            .put("deal", deal.toJson())
            .put("facts", factsArray)
            .put("todos", todosArray)
            .put("draftIds", draftArray)
    }

    companion object {
        fun parseJson(raw: String): DealSnapshotWire {
            val root = JSONObject(raw)
            val deal = root.optJSONObject("deal")?.let(DealWire::parse) ?: DealWire(dealId = "", brandId = "", shortName = "")
            val facts = buildList {
                val array = root.optJSONArray("facts") ?: JSONArray()
                for (i in 0 until array.length()) {
                    val obj = array.optJSONObject(i) ?: continue
                    add(BrandFact.newBuilder().also { ProtoJson.parseInto(obj.toString(), it) }.build())
                }
            }
            val todos = buildList {
                val array = root.optJSONArray("todos") ?: JSONArray()
                for (i in 0 until array.length()) {
                    val obj = array.optJSONObject(i) ?: continue
                    add(TodoCard.newBuilder().also { ProtoJson.parseInto(obj.toString(), it) }.build())
                }
            }
            val draftIds = buildList {
                val array = root.optJSONArray("draftIds") ?: JSONArray()
                for (i in 0 until array.length()) add(array.optString(i))
            }
            return DealSnapshotWire(root.optString("workspaceId"), deal, facts, todos, draftIds)
        }
    }
}

data class DealMutationResultWire(
    val receipt: Receipt,
    val deal: DealWire? = null,
) {
    companion object {
        fun parseJson(raw: String): DealMutationResultWire {
            val root = JSONObject(raw)
            val receiptObj = root.optJSONObject("receipt") ?: JSONObject()
            val receipt = Receipt.newBuilder().also { ProtoJson.parseInto(receiptObj.toString(), it) }.build()
            val deal = root.optJSONObject("deal")?.let(DealWire::parse)
            return DealMutationResultWire(receipt, deal)
        }
    }
}

/** 從草稿原始 JSON 取出歸案欄位；舊版草稿沒有這些欄位時全部留空。 */
data class DraftDealFields(
    val dealId: String = "",
    val assignmentStatus: DealAssignmentStatus = DealAssignmentStatus.UNSPECIFIED,
    val assignmentSource: DealAssignmentSource = DealAssignmentSource.UNSPECIFIED,
    val suggestedDealShortName: String = "",
    val dealShortName: String = "",
) {
    companion object {
        val Empty = DraftDealFields()

        fun parse(rawDraftJson: String): DraftDealFields {
            val obj = runCatching { JSONObject(rawDraftJson) }.getOrNull() ?: return Empty
            return DraftDealFields(
                dealId = obj.optString("dealId"),
                assignmentStatus = parseStatus(obj.optString("assignmentStatus")),
                assignmentSource = parseSource(obj.optString("assignmentSource")),
                suggestedDealShortName = obj.optString("suggestedDealShortName"),
                dealShortName = obj.optString("dealShortName"),
            )
        }

        fun isKnown(rawDraftJson: String): Boolean {
            val obj = runCatching { JSONObject(rawDraftJson) }.getOrNull() ?: return false
            return obj.has("dealId") || obj.has("dealShortName") || obj.has("assignmentStatus") ||
                obj.has("suggestedDealShortName")
        }
    }
}

data class DraftWire(
    val draft: Draft,
    val deal: DraftDealFields = DraftDealFields.Empty,
    val dealKnown: Boolean = false,
    val rawJson: String? = null,
)

fun parseStatus(raw: String?): DealAssignmentStatus = when (raw) {
    "DRAFT_ASSIGNMENT_STATUS_SUGGESTED" -> DealAssignmentStatus.SUGGESTED
    "DRAFT_ASSIGNMENT_STATUS_CONFIRMED" -> DealAssignmentStatus.CONFIRMED
    "DRAFT_ASSIGNMENT_STATUS_UNASSIGNED" -> DealAssignmentStatus.UNASSIGNED
    else -> DealAssignmentStatus.UNSPECIFIED
}

fun parseSource(raw: String?): DealAssignmentSource = when (raw) {
    "DRAFT_ASSIGNMENT_SOURCE_MODEL" -> DealAssignmentSource.MODEL
    else -> DealAssignmentSource.UNSPECIFIED
}

fun parseTimestamp(value: Any?): Long = when (value) {
    is JSONObject -> {
        val seconds = value.optString("seconds").toLongOrNull() ?: 0L
        val nanos = value.optString("nanos").toLongOrNull() ?: 0L
        seconds * 1000 + nanos / 1_000_000
    }
    is String -> if (value.isBlank()) 0L else runCatching { Instant.parse(value).toEpochMilli() }.getOrDefault(0L)
    is Number -> value.toLong()
    else -> 0L
}

/** 佇列裡 DRAFT_ASSIGN 的 body（AssignDraft 的 proto JSON，不含送出前才填的 ref 也可）。 */
data class AssignDraftBody(
    val target: String,
    val dealId: String = "",
    val brandId: String = "",
    val shortName: String = "",
) {
    val isNew: Boolean get() = target == TARGET_NEW
    val isExisting: Boolean get() = target == TARGET_EXISTING

    companion object {
        const val TARGET_EXISTING = "DRAFT_ASSIGNMENT_TARGET_EXISTING_DEAL"
        const val TARGET_NEW = "DRAFT_ASSIGNMENT_TARGET_NEW_DEAL"

        fun parse(bodyJson: String): AssignDraftBody? = runCatching {
            val obj = JSONObject(bodyJson)
            AssignDraftBody(
                target = obj.optString("target"),
                dealId = obj.optString("dealId"),
                brandId = obj.optString("brandId"),
                shortName = obj.optString("shortName"),
            )
        }.getOrNull()

        fun write(
            workspaceId: String,
            clientMutationId: String,
            entityId: String,
            baseRevision: Long,
            body: AssignDraftBody,
        ): String {
            val mutation = JSONObject()
                .put("workspaceId", workspaceId)
                .put("clientMutationId", clientMutationId)
                .put("entityId", entityId)
                .put("baseRevision", baseRevision.toString())
            return JSONObject()
                .put("mutation", mutation)
                .put("target", body.target)
                .put("dealId", body.dealId)
                .put("brandId", body.brandId)
                .put("shortName", body.shortName)
                .toString()
        }

        /** 送出前把 queue 的 id／base 版本填進 mutation；其餘目標不變。 */
        fun withRef(bodyJson: String, workspaceId: String, clientMutationId: String, entityId: String, baseRevision: Long): String {
            val current = parse(bodyJson) ?: return bodyJson
            return write(workspaceId, clientMutationId, entityId, baseRevision, current)
        }
    }
}

/** DRAFT_ASSIGN 佇列列的 preimage：送出前已確認的歸屬狀態與草稿版號。 */
data class AssignmentState(
    val dealId: String,
    val brandId: String,
    val shortName: String,
    val status: DealAssignmentStatus,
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
                status = runCatching { DealAssignmentStatus.valueOf(obj.optString("status")) }
                    .getOrDefault(DealAssignmentStatus.UNSPECIFIED),
                revision = obj.optString("revision").toLongOrNull() ?: obj.optLong("revision", 0),
            )
        }.getOrNull()
    }
}

/** 最近一次改選：畫面用來顯示「原本猜的案子」與復原。 */
data class DealLastEvent(
    val clientMutationId: String,
    val fromDealId: String,
    val fromShortName: String,
    val fromStatus: DealAssignmentStatus,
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
                    fromStatus = runCatching { DealAssignmentStatus.valueOf(obj.optString("fromStatus")) }
                        .getOrDefault(DealAssignmentStatus.UNSPECIFIED),
                    toDealId = obj.optString("toDealId"),
                    toShortName = obj.optString("toShortName"),
                    createdAtMs = obj.optString("createdAt").toLongOrNull() ?: 0L,
                    draftId = obj.optString("draftId"),
                )
            }.getOrNull()
        }
    }
}

fun fullDealLabel(brandLabel: String?, shortName: String): String =
    if (brandLabel.isNullOrBlank()) shortName else "$brandLabel・$shortName"
