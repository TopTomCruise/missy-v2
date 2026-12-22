package com.toptomcruise.missy.v2.data

import app.cash.sqldelight.Transacter
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement
import com.toptomcruise.missy.v2.data.deal.DealCoordinator
import com.toptomcruise.missy.v2.data.draft.OnlineActionEngine

/**
 * 票 #322：順序只有一種——先資料庫，後記憶體鎖。反過來會跟背景補拉（交易裡要引擎鎖）互等，手機整個卡住。
 *
 * 這條執行緒拿著 [OnlineActionEngine.locked] 或 [DealCoordinator] 的 `crossLock`、而鎖的**外面**沒有包交易
 * 就碰資料庫（含在鎖裡才開交易），當場失敗並指出是哪一行。只掛在測試的 driver 上。
 * 看的是呼叫堆疊和 JVM 的監視器，不看時機，所以單一執行緒的測試每次都一樣會紅。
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
        listOfNotNull(engineLock(stack), crossLock(stack)).forEach(::requireOuterTransaction)
    }

    /** 拿著的鎖：[stack] 由內到外（index 越大越外層），[index] 是最外層進鎖的那一格。 */
    private class Held(
        val name: String,
        val stack: Array<StackTraceElement>,
        val index: Int,
        val enteredAt: StackTraceElement?,
    )

    /** 引擎鎖看堆疊就知道。`locked` 放開鎖之後才發通知（直接呼叫 `announceDeferred`），那一段不算拿著鎖。 */
    private fun engineLock(stack: Array<StackTraceElement>): Held? {
        val engine = OnlineActionEngine::class.java.name
        val index = stack.indices.lastOrNull { index ->
            val frame = stack[index]
            frame.className == engine && frame.methodName == "locked" &&
                stack.getOrNull(index - 1)?.methodName != "announceDeferred"
        } ?: return null
        return Held("引擎鎖", stack, index, stack.drop(index + 1).firstOrNull { it.className.startsWith("com.toptomcruise.") })
    }

    /** `crossLock` 是寫在方法裡的 `synchronized`，堆疊上看不出來，要問 JVM 監視器是在哪一格進的。 */
    private fun crossLock(stack: Array<StackTraceElement>): Held? {
        if (stack.none { it.isCoordinator() }) return null
        val (trace, entered) = HeldMonitors.ofCurrentThread()
        val index = entered.filter { trace[it].isCoordinator() }.maxOrNull() ?: return null
        return Held("crossLock", trace, index, trace[index])
    }

    private fun StackTraceElement.isCoordinator(): Boolean {
        val coordinator = DealCoordinator::class.java.name
        return className == coordinator || className.startsWith("$coordinator$")
    }

    private fun requireOuterTransaction(held: Held) {
        val outermostTransaction = held.stack.indexOfLast {
            it.methodName.startsWith("transaction") && it.className == "app.cash.sqldelight.TransacterImpl"
        }
        if (outermostTransaction > held.index) return
        val access = held.stack.firstOrNull {
            it.className.startsWith("com.toptomcruise.") && !it.className.contains("LockOrderGuard") &&
                !it.className.contains("HeldMonitors") && !it.className.contains(".data.db.")
        }
        throw AssertionError(
            "鎖的順序反了：拿著${held.name}、外面沒有交易就碰資料庫。" +
                "進鎖的地方 ${held.enteredAt}，碰資料庫的地方 $access（票 #322）",
        ).also { violation = it }
    }
}

/** android.jar 沒有 `java.lang.management`，只能反射用 JVM 的。 */
private object HeldMonitors {
    private val bean: Any = Class.forName("java.lang.management.ManagementFactory").getMethod("getThreadMXBean").invoke(null)
    private val threadInfo = Class.forName("java.lang.management.ThreadMXBean").getMethod(
        "getThreadInfo",
        LongArray::class.java,
        Boolean::class.javaPrimitiveType,
        Boolean::class.javaPrimitiveType,
    )
    private val infoClass = Class.forName("java.lang.management.ThreadInfo")
    private val stackTrace = infoClass.getMethod("getStackTrace")
    private val lockedMonitors = infoClass.getMethod("getLockedMonitors")
    private val lockedDepth = Class.forName("java.lang.management.MonitorInfo").getMethod("getLockedStackDepth")

    /** 目前執行緒的堆疊，以及它手上的監視器各是在堆疊第幾格進的。 */
    fun ofCurrentThread(): Pair<Array<StackTraceElement>, List<Int>> {
        @Suppress("DEPRECATION")
        val id = Thread.currentThread().id
        val info = (threadInfo.invoke(bean, longArrayOf(id), true, false) as Array<*>).single()
        @Suppress("UNCHECKED_CAST")
        val trace = stackTrace.invoke(info) as Array<StackTraceElement>
        val entered = (lockedMonitors.invoke(info) as Array<*>).map { lockedDepth.invoke(it) as Int }
        return trace to entered.filter { it >= 0 }
    }
}
