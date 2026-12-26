package com.toptomcruise.missy.v2.data.handoff

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.data.time.Clock
import java.security.MessageDigest
import java.util.WeakHashMap

/**
 * 票 #453：把「已存聯絡人＋使用者寄過信的人」送給小 app 當門鈴名單。
 * 名單本身不存手機紀錄檔、不寫 log；本機只記遞增版號與是否曾送出非空名單，中斷 Gmail 時送更高版號的空名單清空。
 */
object GmailDoorbellScope {
    private const val KEY_REVISION = "gmail_doorbell_scope_rev"
    private const val KEY_ACTIVE = "gmail_doorbell_scope_active"
    private val sendLock = Any()
    private val lastDigests = WeakHashMap<Vault, String>()

    fun nextRevision(last: Long, nowMs: Long): Long = maxOf(last + 1L, nowMs, 1L)

    fun hasSynced(vault: Vault): Boolean = vault.setting(KEY_REVISION) != null

    fun isActive(vault: Vault): Boolean = vault.setting(KEY_ACTIVE) == "1"

    suspend fun sync(
        context: Context,
        vault: Vault,
        api: CloudApi,
        clock: Clock,
        shouldSend: () -> Boolean = { true },
        onlyIfChanged: Boolean = false,
        broadcast: (Intent) -> Unit = { runCatching { context.sendBroadcast(it, HandoffProtocol.PERMISSION) } },
    ): Boolean {
        if (!shouldSend()) return false
        val contacts = vault.allContacts()
        val circle = runCatching { api.mailCircle() }.getOrNull()
        val emails = contacts.mapNotNull { it.email?.takeIf(String::isNotBlank) } + circle?.emailsList.orEmpty()
        val names = contacts.mapNotNull { it.name.takeIf(String::isNotBlank) } + circle?.namesList.orEmpty()
        val digest = scopeDigest(emails, names)
        synchronized(sendLock) {
            if (!shouldSend()) return false
            if (onlyIfChanged && lastDigests[vault] == digest && isActive(vault)) return false
            sendLocked(vault, clock, emails, names, active = true, digest = digest, broadcast = broadcast)
            return true
        }
    }

    fun clear(
        context: Context,
        vault: Vault,
        clock: Clock,
        broadcast: (Intent) -> Unit = { runCatching { context.sendBroadcast(it, HandoffProtocol.PERMISSION) } },
    ) {
        synchronized(sendLock) {
            sendLocked(vault, clock, emptyList(), emptyList(), active = false, digest = null, broadcast = broadcast)
        }
    }

    private fun sendLocked(
        vault: Vault,
        clock: Clock,
        emails: Collection<String>,
        names: Collection<String>,
        active: Boolean,
        digest: String?,
        broadcast: (Intent) -> Unit,
    ) {
        val last = vault.setting(KEY_REVISION)?.toLongOrNull() ?: 0L
        val revision = nextRevision(last, clock.nowMs())
        vault.setSetting(KEY_REVISION, revision.toString())
        vault.setSetting(KEY_ACTIVE, if (active) "1" else "0")
        if (digest != null) lastDigests[vault] = digest else lastDigests.remove(vault)
        val payload = HandoffProtocol.intakeScopePayload(revision, emails, names)
        val intent = Intent(HandoffProtocol.ACTION_INTAKE_SCOPE)
            .setComponent(ComponentName(HandoffProtocol.HELPER_PACKAGE, HandoffProtocol.HELPER_RECEIVER))
            .putExtra(HandoffProtocol.EXTRA_PAYLOAD, payload)
        broadcast(intent)
    }

    private fun scopeDigest(emails: Collection<String>, names: Collection<String>): String {
        val canonical = HandoffProtocol.intakeScopePayload(1L, emails, names)
        val hash = MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray(Charsets.UTF_8))
        return hash.joinToString("") { "%02x".format(it) }
    }
}
