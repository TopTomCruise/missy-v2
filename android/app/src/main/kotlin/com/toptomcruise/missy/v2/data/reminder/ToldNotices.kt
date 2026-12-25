package com.toptomcruise.missy.v2.data.reminder

import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.domain.NoticeRule

/**
 * 所有主動通知共用的「響過了沒」（`notice:<哪一件事>` → `種類|時刻`）。
 * 存在每個帳號自己的 Vault 裡，重開、換帳號都不重講；給 #433、#434、#435 共用。
 */
class ToldNotices(private val vault: Vault) {
    fun has(key: String): Boolean = vault.setting(storageKey(key)) != null

    fun mark(key: String, kind: NoticeRule.Kind, atMs: Long) {
        vault.setSetting(storageKey(key), "${kind.name}|$atMs")
    }

    fun all(): List<NoticeRule.Told> = vault.settings().mapNotNull { (key, value) ->
        if (!key.startsWith(PREFIX)) return@mapNotNull null
        val kind = NoticeRule.Kind.entries.firstOrNull { it.name == value.substringBefore('|') } ?: return@mapNotNull null
        val atMs = value.substringAfter('|').toLongOrNull() ?: return@mapNotNull null
        NoticeRule.Told(key.removePrefix(PREFIX), kind, atMs)
    }

    companion object {
        const val PREFIX = "notice:"

        fun storageKey(key: String): String = PREFIX + key
    }
}
