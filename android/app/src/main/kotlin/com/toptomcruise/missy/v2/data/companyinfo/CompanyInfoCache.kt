package com.toptomcruise.missy.v2.data.companyinfo

import com.toptomcruise.missy.v2.CompanyInfoItem
import com.toptomcruise.missy.v2.ListCompanyInfoResponse
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.net.ProtoJson
import org.json.JSONObject

/** 還沒存到雲端的那段修改：沒網路或送出失敗時，打的字留在手機。 */
data class PendingCompanyInfoEdit(val infoId: String, val baseRevision: Long, val content: String)

/** 票 #526：公司資料清單的手機副本（沒網路只能看）與還沒存到的修改。正本在雲端。 */
class CompanyInfoCache(private val vault: Vault, workspaceId: String) {
    private val libraryKey = "company_info_library:$workspaceId"
    private val editKey = "company_info_pending_edit:$workspaceId"

    /** 清單每改一次加一（對話裡寫的也算）：開著的頁面靠它重讀，路上的舊回覆靠它作廢。 */
    var version = 0
        private set

    /** null＝這支手機還沒讀到過清單（不能拿來說「還沒有」）。 */
    fun library(): ListCompanyInfoResponse? = runCatching {
        ListCompanyInfoResponse.newBuilder().also { ProtoJson.parseInto(checkNotNull(vault.setting(libraryKey)), it) }.build()
    }.getOrNull()

    fun save(library: ListCompanyInfoResponse) {
        vault.setSetting(libraryKey, ProtoJson.write(library))
        version++
    }

    /** 雲端回來的新版本蓋進副本：刪掉的搬到最近刪除，其他的放回清單。還沒讀到過清單就不動。 */
    fun put(item: CompanyInfoItem, restorable: Boolean) {
        version++
        val current = library() ?: return
        val items = current.itemsList.filter { it.infoId != item.infoId }.toMutableList()
        val deleted = current.deletedList.filter { it.infoId != item.infoId }.toMutableList()
        if (item.deletedAt.isEmpty()) {
            val at = current.itemsList.indexOfFirst { it.infoId == item.infoId }
            items.add(if (at < 0) 0 else at, item)
        } else if (restorable) {
            deleted.add(0, item)
        }
        save(current.toBuilder().clearItems().addAllItems(items).setTotal(items.size).clearDeleted().addAllDeleted(deleted).build())
    }

    /** 對話卡整批復原掉的那幾則：清單拿掉，也不進最近刪除。 */
    fun drop(infoId: String) {
        version++
        val current = library() ?: return
        val items = current.itemsList.filter { it.infoId != infoId }
        save(current.toBuilder().clearItems().addAllItems(items).setTotal(items.size).build())
    }

    fun pendingEdit(): PendingCompanyInfoEdit? = runCatching {
        val raw = JSONObject(checkNotNull(vault.setting(editKey)))
        PendingCompanyInfoEdit(raw.getString("infoId"), raw.getLong("baseRevision"), raw.getString("content"))
    }.getOrNull()

    fun keepEdit(edit: PendingCompanyInfoEdit?) = vault.setSetting(
        editKey,
        edit?.let { JSONObject().put("infoId", it.infoId).put("baseRevision", it.baseRevision).put("content", it.content).toString() }.orEmpty(),
    )
}
