package com.toptomcruise.missy.v2.data.handoff

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.data.time.Clock

/**
 * 票 #453：把「已存聯絡人＋使用者寄過信的人」送給小 app 當門鈴名單。
 * 名單本身不存手機紀錄檔、不寫 log；本機只記遞增版號，中斷 Gmail 時送更高版號的空名單清空。
 */
object GmailDoorbellScope {
    private const val KEY_REVISION = "gmail_doorbell_scope_rev"

    fun nextRevision(last: Long, nowMs: Long): Long = maxOf(last + 1L, nowMs, 1L)

    suspend fun sync(
        context: Context,
        vault: Vault,
        api: CloudApi,
        clock: Clock,
        broadcast: (Intent) -> Unit = { runCatching { context.sendBroadcast(it) } },
    ) {
        val contacts = vault.allContacts()
        val circle = runCatching { api.mailCircle() }.getOrNull()
        val emails = contacts.mapNotNull { it.email?.takeIf(String::isNotBlank) } + circle?.emailsList.orEmpty()
        val names = contacts.mapNotNull { it.name.takeIf(String::isNotBlank) } + circle?.namesList.orEmpty()
        send(vault, clock, emails, names, broadcast)
    }

    fun clear(
        context: Context,
        vault: Vault,
        clock: Clock,
        broadcast: (Intent) -> Unit = { runCatching { context.sendBroadcast(it) } },
    ) {
        send(vault, clock, emptyList(), emptyList(), broadcast)
    }

    private fun send(
        vault: Vault,
        clock: Clock,
        emails: Collection<String>,
        names: Collection<String>,
        broadcast: (Intent) -> Unit,
    ) {
        val last = vault.setting(KEY_REVISION)?.toLongOrNull() ?: 0L
        val revision = nextRevision(last, clock.nowMs())
        vault.setSetting(KEY_REVISION, revision.toString())
        val payload = HandoffProtocol.intakeScopePayload(revision, emails, names)
        val intent = Intent(HandoffProtocol.ACTION_INTAKE_SCOPE)
            .setComponent(ComponentName(HandoffProtocol.HELPER_PACKAGE, HandoffProtocol.HELPER_RECEIVER))
            .putExtra(HandoffProtocol.EXTRA_PAYLOAD, payload)
        broadcast(intent)
    }
}
