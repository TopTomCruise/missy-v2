package com.toptomcruise.missy.v2.data

import com.toptomcruise.missy.v2.ChangeCompanyInfoStateRequest
import com.toptomcruise.missy.v2.ChangeCompanyInfoStateResult
import com.toptomcruise.missy.v2.CompanyInfoAction
import com.toptomcruise.missy.v2.CompanyInfoItem
import com.toptomcruise.missy.v2.CompanyInfoState
import com.toptomcruise.missy.v2.ListCompanyInfoResponse
import com.toptomcruise.missy.v2.SaveCompanyInfoBatchRequest
import com.toptomcruise.missy.v2.SaveCompanyInfoBatchResult
import com.toptomcruise.missy.v2.SearchCompanyInfoRequest
import com.toptomcruise.missy.v2.UndoCompanyInfoBatchRequest
import com.toptomcruise.missy.v2.UndoCompanyInfoBatchResult
import com.toptomcruise.missy.v2.UpdateCompanyInfoRequest
import com.toptomcruise.missy.v2.UpdateCompanyInfoResult
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.data.net.ProtoJson
import java.io.IOException

/**
 * 票 #463：照雲端規則運作的公司資料替身（走正式 [CloudApi] JSON 組解）：
 * 冪等 clientMutationId、去重、改過不被蓋掉（edited + originalHash）、revision 409、復原 409。
 */
class CompanyInfoFakeCloud(val base: DealFakeCloud = DealFakeCloud()) : CloudApi by base {
    /** [restoreState] 有值＝使用者自己刪的，可以救回（卡片整批復原刪掉的沒有）。 */
    data class Stored(val item: CompanyInfoItem, val originalKey: String, val restoreState: CompanyInfoState? = null)

    val store = mutableListOf<Stored>()
    private val receipts = mutableMapOf<String, String>()
    private var nextSeq = 0
    var loseNextBatchReply = false
    /** 雲端做完了、回覆在路上掉了：下一次停用／刪除／修改。 */
    var loseNextWriteReply = false
    var libraryDown = false
    /** 清單回覆卡在路上：內容是送出當下的，放行後才到手機。 */
    var holdLibrary: kotlinx.coroutines.CompletableDeferred<Unit>? = null
    val stateRequests = mutableListOf<ChangeCompanyInfoStateRequest>()

    private val listed = setOf(
        CompanyInfoState.COMPANY_INFO_STATE_ACTIVE,
        CompanyInfoState.COMPANY_INFO_STATE_DISABLED,
        CompanyInfoState.COMPANY_INFO_STATE_REVIEW,
    )

    fun seed(
        content: String,
        category: String = "價格",
        source: com.toptomcruise.missy.v2.CompanyInfoSource = com.toptomcruise.missy.v2.CompanyInfoSource.getDefaultInstance(),
        state: CompanyInfoState = CompanyInfoState.COMPANY_INFO_STATE_ACTIVE,
        choices: List<com.toptomcruise.missy.v2.CompanyInfoChoice> = emptyList(),
    ): String {
        val id = "cinfo_${++nextSeq}"
        store += Stored(
            CompanyInfoItem.newBuilder().setInfoId(id).setCategory(category).setContent(content).setSource(source)
                .setState(state).setRevision(1L).setUpdatedAt("2026-12-29T02:00:00.000Z").addAllReviewChoices(choices).build(),
            keyOf(content),
        )
        return id
    }

    /** 另一支手機改了同一則。 */
    fun changeElsewhere(infoId: String, content: String) {
        val index = store.indexOfFirst { it.item.infoId == infoId }
        val item = store[index].item
        store[index] = store[index].copy(item = item.toBuilder().setContent(content).setRevision(item.revision + 1).build())
    }

    fun item(infoId: String): CompanyInfoItem = store.single { it.item.infoId == infoId }.item

    /** 回答與草稿真的拿得到的：只有使用中的。 */
    fun usable(): List<CompanyInfoItem> = store.map { it.item }.filter { it.state == CompanyInfoState.COMPANY_INFO_STATE_ACTIVE }

    private fun <T> replyMayBeLost(reply: T): T {
        if (loseNextWriteReply) {
            loseNextWriteReply = false
            throw ApiException.network(IOException("網路中斷"))
        }
        return reply
    }

    override suspend fun listCompanyInfo(): ListCompanyInfoResponse? = super<CloudApi>.listCompanyInfo()

    override suspend fun saveCompanyInfoBatch(request: SaveCompanyInfoBatchRequest): SaveCompanyInfoBatchResult =
        super<CloudApi>.saveCompanyInfoBatch(request)

    override suspend fun updateCompanyInfo(request: UpdateCompanyInfoRequest): UpdateCompanyInfoResult =
        super<CloudApi>.updateCompanyInfo(request)

    override suspend fun undoCompanyInfoBatch(request: UndoCompanyInfoBatchRequest): UndoCompanyInfoBatchResult =
        super<CloudApi>.undoCompanyInfoBatch(request)

    override suspend fun companyInfoLibrary(): ListCompanyInfoResponse = super<CloudApi>.companyInfoLibrary()

    override suspend fun searchCompanyInfo(request: SearchCompanyInfoRequest): ListCompanyInfoResponse =
        super<CloudApi>.searchCompanyInfo(request)

    override suspend fun changeCompanyInfoState(request: ChangeCompanyInfoStateRequest): ChangeCompanyInfoStateResult =
        super<CloudApi>.changeCompanyInfoState(request)

    private fun keyOf(text: String): String =
        text.lowercase()
            .replace(Regex("(?<=\\d)\\.(?=\\d)"), "\u0001")
            .replace(Regex("(?<=\\d)%"), "\u0002")
            .replace(Regex("[\\s\\p{P}]"), "")
            .replace("\u0001", ".")
            .replace("\u0002", "%")
            .replace("臺", "台")

    override suspend fun cloudCall(path: String, bodyJson: String?): String? = when (path) {
        "/v1/company-info" -> {
            val active = store.map { it.item }.filter { it.state == CompanyInfoState.COMPANY_INFO_STATE_ACTIVE }
            ProtoJson.write(ListCompanyInfoResponse.newBuilder().addAllItems(active).setTotal(active.size))
        }
        "/v1/company-info/library" -> {
            if (libraryDown) throw ApiException.network(IOException("讀不到"))
            val items = store.map { it.item }.filter { it.state in listed }
            val deleted = store.filter { it.item.state == CompanyInfoState.COMPANY_INFO_STATE_DELETED && it.restoreState != null }
                .map { it.item }.sortedByDescending { it.deletedAt }
            val reply = ProtoJson.write(ListCompanyInfoResponse.newBuilder().addAllItems(items).setTotal(items.size).addAllDeleted(deleted))
            holdLibrary?.also { holdLibrary = null }?.await()
            reply
        }
        "/v1/company-info/search" -> {
            val req = SearchCompanyInfoRequest.newBuilder().also { ProtoJson.parseInto(checkNotNull(bodyJson), it) }.build()
            val wanted = keyOf(req.query)
            val hits = store.map { it.item }.filter { item ->
                item.state in listed && wanted in keyOf(item.category + item.content + item.source.label + item.source.ref)
            }
            ProtoJson.write(ListCompanyInfoResponse.newBuilder().addAllItems(hits).setTotal(hits.size))
        }
        "/v1/company-info/state" -> {
            val req = ChangeCompanyInfoStateRequest.newBuilder().also { ProtoJson.parseInto(checkNotNull(bodyJson), it) }.build()
            stateRequests += req
            replyMayBeLost(receipts.getOrPut(req.clientMutationId) { changeState(req) })
        }
        "/v1/company-info/batch" -> {
            val req = SaveCompanyInfoBatchRequest.newBuilder().also { ProtoJson.parseInto(checkNotNull(bodyJson), it) }.build()
            val response = receipts.getOrPut(req.clientMutationId) {
                val saved = mutableListOf<CompanyInfoItem>()
                var skippedDup = 0
                var skippedEdited = 0
                val batchKeys = mutableSetOf<String>()
                for (draft in req.itemsList) {
                    val key = keyOf(draft.content)
                    if (key.isEmpty() || !batchKeys.add(key)) {
                        skippedDup++
                        continue
                    }
                    val hit = store.firstOrNull {
                        it.item.state != CompanyInfoState.COMPANY_INFO_STATE_DELETED &&
                            (keyOf(it.item.content) == key || it.originalKey == key)
                    }
                    if (hit != null) {
                        if (hit.item.edited || hit.item.state == CompanyInfoState.COMPANY_INFO_STATE_DISABLED) skippedEdited++
                        else skippedDup++
                        continue
                    }
                    val item = CompanyInfoItem.newBuilder()
                        .setInfoId("cinfo_${++nextSeq}")
                        .setCategory(draft.category.ifBlank { "其他" })
                        .setContent(draft.content.trim())
                        .setSource(draft.source)
                        .setState(if (draft.needsReview) CompanyInfoState.COMPANY_INFO_STATE_REVIEW else CompanyInfoState.COMPANY_INFO_STATE_ACTIVE)
                        .addAllReviewChoices(draft.reviewChoicesList)
                        .setEdited(false)
                        .setRevision(1L)
                        .setUpdatedAt("2026-12-29T02:00:00.000Z")
                        .build()
                    store += Stored(item, key)
                    saved += item
                }
                ProtoJson.write(
                    SaveCompanyInfoBatchResult.newBuilder()
                        .addAllSaved(saved)
                        .setSkippedDuplicate(skippedDup)
                        .setSkippedEdited(skippedEdited),
                )
            }
            if (loseNextBatchReply) {
                loseNextBatchReply = false
                throw ApiException.network(IOException("網路中斷"))
            }
            response
        }
        "/v1/company-info/update" -> {
            val req = UpdateCompanyInfoRequest.newBuilder().also { ProtoJson.parseInto(checkNotNull(bodyJson), it) }.build()
            replyMayBeLost(receipts.getOrPut(req.clientMutationId) {
                val index = store.indexOfFirst { it.item.infoId == req.infoId && it.item.state != CompanyInfoState.COMPANY_INFO_STATE_DELETED }
                if (index < 0) throw ApiException("not_found", 404, "找不到這則公司資料")
                val existing = store[index]
                if (existing.item.revision != req.baseRevision) {
                    throw ApiException("conflict", 409, "這則公司資料剛在別處改過，沒有改。")
                }
                val updated = existing.item.toBuilder()
                    .setCategory(req.category.ifBlank { "其他" })
                    .setContent(req.content.trim())
                    .setEdited(true)
                    .setRevision(existing.item.revision + 1L)
                    .apply {
                        if (state == CompanyInfoState.COMPANY_INFO_STATE_REVIEW) setState(CompanyInfoState.COMPANY_INFO_STATE_ACTIVE)
                    }
                    .clearReviewChoices()
                    .build()
                store[index] = existing.copy(item = updated)
                ProtoJson.write(
                    UpdateCompanyInfoResult.newBuilder()
                        .setItem(updated)
                        .setPreviousCategory(existing.item.category)
                        .setPreviousContent(existing.item.content),
                )
            })
        }
        "/v1/company-info/undo" -> {
            val req = UndoCompanyInfoBatchRequest.newBuilder().also { ProtoJson.parseInto(checkNotNull(bodyJson), it) }.build()
            receipts.getOrPut(req.clientMutationId) {
                req.itemsList.forEach { target ->
                    val hit = store.firstOrNull { it.item.infoId == target.infoId && it.item.state != CompanyInfoState.COMPANY_INFO_STATE_DELETED }
                        ?: throw ApiException("not_found", 404, "找不到這則公司資料")
                    if (hit.item.revision != target.baseRevision) {
                        throw ApiException("conflict", 409, "這則資料後面已經改過。")
                    }
                }
                val deleted = mutableListOf<String>()
                req.itemsList.forEach { target ->
                    val index = store.indexOfFirst { it.item.infoId == target.infoId }
                    val existing = store[index]
                    store[index] = existing.copy(
                        item = existing.item.toBuilder()
                            .setState(CompanyInfoState.COMPANY_INFO_STATE_DELETED)
                            .setRevision(existing.item.revision + 1L)
                            .build(),
                    )
                    deleted += target.infoId
                }
                ProtoJson.write(UndoCompanyInfoBatchResult.newBuilder().addAllDeletedIds(deleted))
            }
        }
        else -> base.cloudCall(path, bodyJson)
    }

    private fun changeState(req: ChangeCompanyInfoStateRequest): String {
        val index = store.indexOfFirst { it.item.infoId == req.infoId }
        if (index < 0) throw ApiException("not_found", 404, "找不到這則公司資料")
        val existing = store[index]
        val restoring = req.action == CompanyInfoAction.COMPANY_INFO_ACTION_RESTORE
        val deleted = existing.item.state == CompanyInfoState.COMPANY_INFO_STATE_DELETED
        if (restoring != deleted || (restoring && existing.restoreState == null)) throw ApiException("not_found", 404, "找不到這則公司資料")
        if (existing.item.revision != req.baseRevision) throw ApiException("conflict", 409, "這則公司資料剛在別處改過，沒有改。")
        val next = existing.item.toBuilder().setRevision(existing.item.revision + 1L).clearDeletedAt()
        var restoreState: CompanyInfoState? = null
        when (req.action) {
            CompanyInfoAction.COMPANY_INFO_ACTION_DISABLE -> next.setState(CompanyInfoState.COMPANY_INFO_STATE_DISABLED)
            CompanyInfoAction.COMPANY_INFO_ACTION_ENABLE -> next.setState(
                if (existing.item.reviewChoicesCount > 0) CompanyInfoState.COMPANY_INFO_STATE_REVIEW else CompanyInfoState.COMPANY_INFO_STATE_ACTIVE,
            )
            CompanyInfoAction.COMPANY_INFO_ACTION_DELETE -> {
                restoreState = existing.item.state
                next.setState(CompanyInfoState.COMPANY_INFO_STATE_DELETED).setDeletedAt("2026-12-30T0${stateRequests.size % 10}:00:00.000Z")
            }
            else -> next.setState(checkNotNull(existing.restoreState))
        }
        val item = next.build()
        store[index] = existing.copy(item = item, restoreState = restoreState)
        return ProtoJson.write(ChangeCompanyInfoStateResult.newBuilder().setItem(item))
    }
}
