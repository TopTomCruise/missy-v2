package com.toptomcruise.missy.v2.data

import app.cash.sqldelight.Transacter
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement
import com.toptomcruise.missy.v2.data.draft.OnlineActionEngine

/**
 * 票 #322：順序只有一種——先資料庫，後引擎鎖。反過來會跟背景補拉（交易裡要引擎鎖）互等，手機整個卡住。
 *
 * 這條執行緒在 [OnlineActionEngine.locked] 裡、而鎖的**外面**沒有包交易就碰資料庫（含在鎖裡才開交易），
 * 當場失敗並指出是哪一行。只掛在測試的 driver 上。
 * 用呼叫堆疊判斷，不看時機，所以單一執行緒的測試每次都一樣會紅。
 * 失敗一次之後，這個資料庫的每一次存取都重丟同一個錯：被 `runCatching` 吞掉也藏不住。
 */
fun SqlDriver.guardingLockOrder(): SqlDriver = LockOrderGuard(this)

private class LockOrderGuard(private val inner: SqlDriver) : SqlDriver by inner {
    @Volatile
    private var violation: AssertionError? = null

    override fun execute(
        identifier: Int?,
        sql: String,
        parameters: Int,
        binders: (SqlPreparedStatement.() -> Unit)?,
    ): QueryResult<Long> {
        check()
        return inner.execute(identifier, sql, parameters, binders)
    }

    override fun <R> executeQuery(
        identifier: Int?,
        sql: String,
        mapper: (SqlCursor) -> QueryResult<R>,
        parameters: Int,
        binders: (SqlPreparedStatement.() -> Unit)?,
    ): QueryResult<R> {
        check()
        return inner.executeQuery(identifier, sql, mapper, parameters, binders)
    }

    override fun newTransaction(): QueryResult<Transacter.Transaction> {
        check()
        return inner.newTransaction()
    }

    private fun check() {
        violation?.let { throw AssertionError(it.message, it) }
        val stack = Throwable().stackTrace
        // 堆疊由內到外：index 越大越外層。`locked` 放開鎖之後才發通知（直接呼叫 `announceDeferred`），那一段不算拿著鎖。
        val engine = OnlineActionEngine::class.java.name
        val outermostLock = stack.indices.lastOrNull { index ->
            val frame = stack[index]
            frame.className == engine && frame.methodName == "locked" &&
                stack.getOrNull(index - 1)?.methodName != "announceDeferred"
        } ?: return
        val outermostTransaction = stack.indexOfLast {
            it.methodName.startsWith("transaction") && it.className == "app.cash.sqldelight.TransacterImpl"
        }
        if (outermostTransaction > outermostLock) return
        val caller = stack.drop(outermostLock + 1).firstOrNull { it.className.startsWith("com.toptomcruise.") }
        val access = stack.firstOrNull {
            it.className.startsWith("com.toptomcruise.") && !it.className.contains("LockOrderGuard") &&
                !it.className.contains(".data.db.")
        }
        throw AssertionError(
            "鎖的順序反了：拿著引擎鎖、外面沒有交易就碰資料庫。進鎖的地方 $caller，碰資料庫的地方 $access（票 #322）",
        ).also { violation = it }
    }
}
