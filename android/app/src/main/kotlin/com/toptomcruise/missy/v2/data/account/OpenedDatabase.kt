package com.toptomcruise.missy.v2.data.account

import com.toptomcruise.missy.v2.data.db.MissyDatabase

/**
 * 開著的一個資料庫檔。目前那一組的連線留著用；只有清理自己開的那一個要關，
 * 不然每天清一次就漏一條連線。
 */
class OpenedDatabase(val database: MissyDatabase, private val closeDriver: () -> Unit) {
    fun close() = closeDriver()
}
