package com.toptomcruise.missy.v2.data

import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.concurrent.CyclicBarrier
import kotlin.concurrent.thread

class RevisionsTest {
    @Test
    fun 多條執行緒同時加版號_一次都不少() {
        val revision = MutableStateFlow(0L)
        val threads = 8
        val perThread = 50_000
        // 全部到齊才開跑，才撞得在一起。
        val start = CyclicBarrier(threads)

        List(threads) {
            thread {
                start.await()
                repeat(perThread) { revision.bumpRevision() }
            }
        }.forEach { it.join() }

        assertEquals((threads * perThread).toLong(), revision.value)
    }
}
