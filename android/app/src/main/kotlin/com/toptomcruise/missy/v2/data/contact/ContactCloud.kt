package com.toptomcruise.missy.v2.data.contact

import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.data.time.Clock
import kotlinx.coroutines.CoroutineScope

/** 聯絡人上雲的唯一入口：Pull、新增、修改、刪除共用同一道寫入順序保護。 */
class ContactCloud(
    vault: Vault,
    api: CloudApi?,
    workspaceId: String,
    clock: Clock,
    scope: CoroutineScope,
    isOnline: () -> Boolean,
    stillOwnsAccount: () -> Boolean,
    heldByRefresh: () -> Set<String>,
) {
    private val gate = ContactWriteGate()

    val fieldDrafts = ContactFieldDrafts(vault)

    val sync: ContactSyncCoordinator = ContactSyncCoordinator(
        vault = vault,
        api = api,
        workspaceId = workspaceId,
        isOnline = isOnline,
        stillOwnsAccount = stillOwnsAccount,
        heldByRefresh = { heldByRefresh() + deletes.heldCloudIds() + edits.unsentCloudIds() },
        ignoredCloudIds = { edits.orphanDeleteCloudIds() + edits.unsentCloudIds() },
        gate = gate,
    )

    val edits: ContactEdits = ContactEdits(vault, api, workspaceId, isOnline, stillOwnsAccount, gate, sync)

    val deletes: ContactDeletes =
        ContactDeletes(vault, api, workspaceId, clock, isOnline, stillOwnsAccount, gate, scope, changed = { sync.changed() })
}

/** 票 #375：聯絡人卡上打到一半、還沒存成的字；跟著這個帳號的手機資料走，App 被關掉再開還在。 */
class ContactFieldDrafts(private val vault: Vault) {
    fun read(): String? = vault.setting(KEY)

    fun write(json: String?) {
        if (json == null) vault.clearSetting(KEY) else vault.setSetting(KEY, json)
    }

    private companion object {
        const val KEY = "contact_field_drafts"
    }
}
