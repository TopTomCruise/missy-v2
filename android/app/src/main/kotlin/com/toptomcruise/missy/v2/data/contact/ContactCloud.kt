package com.toptomcruise.missy.v2.data.contact

import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.data.time.Clock
import kotlinx.coroutines.CoroutineScope

/** 聯絡人上雲的唯一入口：Pull、新增、修改共用同一道寫入順序保護。 */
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

    val sync: ContactSyncCoordinator = ContactSyncCoordinator(
        vault = vault,
        api = api,
        workspaceId = workspaceId,
        isOnline = isOnline,
        stillOwnsAccount = stillOwnsAccount,
        heldByRefresh = heldByRefresh,
        gate = gate,
    )

    val edits: ContactEdits = ContactEdits(vault, api, workspaceId, isOnline, stillOwnsAccount, gate, sync)
}
