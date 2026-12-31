package com.toptomcruise.missy.v2.data.chat

import com.toptomcruise.missy.v2.ChatFileState
import com.toptomcruise.missy.v2.ChatTurnRequest
import com.toptomcruise.missy.v2.ChatTurnResponse
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.data.brand.BrandCatalog
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.data.net.ProtoJson

/** 票 #374：對話需要的東西只有手機上的紀錄和讀取；這裡不放任何寫業務資料的方法。 */
class ChatCloud internal constructor(
    private val vault: Vault,
    workspaceId: String,
    private val api: CloudApi?,
    private val brands: BrandCatalog,
    val files: ChatFiles,
) {
    val log = ChatLog(vault, workspaceId)

    /** 只聽懂：要做什麼回來再走畫面上同一個動作。呼叫端已經把電話換成代號。 */
    suspend fun turn(request: ChatTurnRequest, onFileState: (ChatFileState) -> Unit = {}, onProgress: (String) -> Unit): ChatTurnResponse =
        cloud().chatTurn(request, onProgress, onFileState)

    /** 票 #527：用說的那一段轉成字。 */
    suspend fun voice(wav: ByteArray): String = cloud().chatVoice(wav).text

    private fun cloud(): CloudApi = api ?: throw ApiException("unsupported_action", 400, "現在不能對話")

    /** 剛建好、沒改過名、底下沒有商機、聯絡人、草稿（雲端復原時還會再守一次）。 */
    fun brandUnused(brandId: String): Boolean =
        brands.cached().firstOrNull { it.brandId == brandId }?.revision == 1L &&
            vault.allDeals().none { it.brandId == brandId } &&
            vault.contactsForBrand(brandId).isEmpty() &&
            vault.allDrafts().none { row ->
                runCatching { Draft.newBuilder().also { ProtoJson.parseInto(row.payload_json, it) }.brandId }.getOrNull() == brandId
            }
}
