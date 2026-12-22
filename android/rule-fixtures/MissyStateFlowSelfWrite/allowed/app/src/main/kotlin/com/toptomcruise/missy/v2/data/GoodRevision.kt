package com.toptomcruise.missy.v2.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

class Box { var value = 0 }

class GoodRevision {
    private val revision = MutableStateFlow(0L)
    private val other = MutableStateFlow(0L)
    private val box = Box()

    fun atomic() {
        revision.update { it + 1 }
        revision.update { current -> current - 1 }
    }

    fun notDerivedFromItself(next: Long) {
        revision.value = next
        revision.value = next + 1
        revision.value = other.value + 1
    }

    fun notAStateFlow() {
        box.value++
        box.value += 1
        box.value = box.value + 1
        var value = 0
        value += 1
    }

    @Suppress("MissyStateFlowSelfWrite") // 例外要寫原因。
    fun suppressed() {
        revision.value += 1
    }
}
