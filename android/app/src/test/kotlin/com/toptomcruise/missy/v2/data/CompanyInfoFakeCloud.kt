package com.toptomcruise.missy.v2.data

import com.toptomcruise.missy.v2.CompanyInfoItem
import com.toptomcruise.missy.v2.CompanyInfoState
import com.toptomcruise.missy.v2.ListCompanyInfoResponse
import com.toptomcruise.missy.v2.SaveCompanyInfoBatchRequest
import com.toptomcruise.missy.v2.SaveCompanyInfoBatchResult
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
    data class Stored(val item: CompanyInfoItem, val originalKey: String)

    val store = mutableListOf<Stored>()
    private val receipts = mutableMapOf<String, String>()
    private var nextSeq = 0
    var loseNextBatchReply = false

    override suspend fun listCompanyInfo(): ListCompanyInfoResponse? = super<CloudApi>.listCompanyInfo()

    override suspend fun saveCompanyInfoBatch(request: SaveCompanyInfoBatchRequest): SaveCompanyInfoBatchResult =
        super<CloudApi>.saveCompanyInfoBatch(request)

    override suspend fun updateCompanyInfo(request: UpdateCompanyInfoRequest): UpdateCompanyInfoResult =
        super<CloudApi>.updateCompanyInfo(request)

    override suspend fun undoCompanyInfoBatch(request: UndoCompanyInfoBatchRequest): UndoCompanyInfoBatchResult =
        super<CloudApi>.undoCompanyInfoBatch(request)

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
                        .setState(CompanyInfoState.COMPANY_INFO_STATE_ACTIVE)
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
            receipts.getOrPut(req.clientMutationId) {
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
                    .build()
                store[index] = existing.copy(item = updated)
                ProtoJson.write(
                    UpdateCompanyInfoResult.newBuilder()
                        .setItem(updated)
                        .setPreviousCategory(existing.item.category)
                        .setPreviousContent(existing.item.content),
                )
            }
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
}
