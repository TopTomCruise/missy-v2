package com.toptomcruise.missy.v2.data.deal

import com.toptomcruise.missy.v2.CreateDealUpdateRequest
import com.toptomcruise.missy.v2.DealUpdateStatus
import com.toptomcruise.missy.v2.DealUpdateSuggestion
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.draft.ClientIds
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.data.net.ProtoJson
import com.toptomcruise.missy.v2.data.time.Clock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import java.security.MessageDigest

/** 更新狀況送出失敗的分類；畫面只翻成白話，不帶原文或建議內容。 */
enum class DealUpdateFailure { NETWORK, TIMEOUT, UPSTREAM, EXPIRED, REJECTED, QUOTA, OTHER }

sealed interface DealUpdateSubmitResult {
    data class Suggested(val suggestion: DealUpdateSuggestion) : DealUpdateSubmitResult
    data object NoSuggestion : DealUpdateSubmitResult
    data class Failed(val failure: DealUpdateFailure) : DealUpdateSubmitResult
}

/**
 * 送出編號綁定那一段文字（票 #224；#61 規則）：同一段重試／回應遺失重送拿到同一個編號，
 * 改字一定換編號；過期或已成功一次之後由畫面把 epoch 加一，同一段文字再送就是新的編號。
 */
internal fun dealUpdateRequestId(workspaceId: String, dealId: String, text: String, epoch: Int = 0): String {
    val digest = MessageDigest.getInstance("SHA-256")
        .digest("$workspaceId\n$dealId\n$text\n$epoch".toByteArray(Charsets.UTF_8))
    val hex = digest.take(16).joinToString("") { byte ->
        (byte.toInt() and 0xFF).toString(16).padStart(2, '0')
    }
    return "cm_su_$hex"
}

/**
 * 更新狀況的資料入口（票 #224）：只存在記憶體、不寫離線佇列，也不先動案情。
 * 建立建議與清單補拉都走雲端；同一段文字的並行送出共用同一個請求與結果。
 */
internal class DealUpdates(
    private val vault: Vault,
    private val api: CloudApi,
    private val clock: Clock,
    private val ids: ClientIds,
    private val onChanged: () -> Unit,
) {
    private val lock = Any()
    private val suggestionsByDeal = LinkedHashMap<String, MutableList<DealUpdateSuggestion>>()
    private val inFlightCreates = HashMap<String, CompletableDeferred<DealUpdateSubmitResult>>()

    fun suggestions(dealId: String): List<DealUpdateSuggestion> =
        synchronized(lock) { suggestionsByDeal[dealId]?.toList().orEmpty() }

    suspend fun submit(dealId: String, text: String, requestId: String): DealUpdateSubmitResult {
        val (pending, owner) = synchronized(lock) {
            val existing = inFlightCreates[requestId]
            if (existing != null) {
                existing to false
            } else {
                CompletableDeferred<DealUpdateSubmitResult>().also { inFlightCreates[requestId] = it } to true
            }
        }
        if (!owner) return pending.await()
        val result = try {
            callCreate(dealId, text, requestId)
        } catch (cancelled: CancellationException) {
            synchronized(lock) { inFlightCreates.remove(requestId) }
            pending.cancel(cancelled)
            throw cancelled
        } catch (_: Throwable) {
            DealUpdateSubmitResult.Failed(DealUpdateFailure.OTHER)
        }
        synchronized(lock) { inFlightCreates.remove(requestId) }
        pending.complete(result)
        return result
    }

    private suspend fun callCreate(dealId: String, text: String, requestId: String): DealUpdateSubmitResult {
        val body = ProtoJson.write(
            CreateDealUpdateRequest.newBuilder()
                .setText(text)
                .setClientMutationId(requestId)
                .build(),
        )
        return try {
            val suggestion = api.createDealUpdate(dealId, body)
            if (suggestion.status == DealUpdateStatus.DEAL_UPDATE_STATUS_PENDING && suggestion.itemsCount > 0) {
                synchronized(lock) {
                    val list = suggestionsByDeal.getOrPut(dealId) { mutableListOf() }
                    list.removeAll { it.suggestionId == suggestion.suggestionId }
                    list.add(0, suggestion)
                }
                onChanged()
                DealUpdateSubmitResult.Suggested(suggestion)
            } else {
                DealUpdateSubmitResult.NoSuggestion
            }
        } catch (error: ApiException) {
            DealUpdateSubmitResult.Failed(failureOf(error))
        }
    }

    private fun failureOf(error: ApiException): DealUpdateFailure = when {
        error.code == "expired" || error.status == 410 -> DealUpdateFailure.EXPIRED
        error.isTimeout -> DealUpdateFailure.TIMEOUT
        error.code == ApiException.CODE_NETWORK || error.status == 0 -> DealUpdateFailure.NETWORK
        error.isQuota -> DealUpdateFailure.QUOTA
        error.status == 400 -> DealUpdateFailure.REJECTED
        error.status >= 500 || error.code == "upstream_unavailable" || error.code == "internal" -> DealUpdateFailure.UPSTREAM
        else -> DealUpdateFailure.OTHER
    }

    suspend fun refresh(dealId: String): Boolean = try {
        val list = api.listDealUpdates(dealId)
        val pending = list.suggestionsList.filter {
            it.status == DealUpdateStatus.DEAL_UPDATE_STATUS_PENDING && it.itemsCount > 0
        }
        synchronized(lock) { suggestionsByDeal[dealId] = pending.toMutableList() }
        onChanged()
        true
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        false
    }
}
