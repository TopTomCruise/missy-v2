package com.toptomcruise.missy.v2.data

import kotlinx.coroutines.flow.MutableStateFlow

class Holder { val revision = MutableStateFlow(0L) }

class BadRevision {
    private val revision = MutableStateFlow(0L)
    private val count = MutableStateFlow(0)
    private val holder = Holder()

    fun assignFromItself(step: Long) {
        revision.value = revision.value + 1 // expect: MissyStateFlowSelfWrite
        revision.value = 1 + revision.value // expect: MissyStateFlowSelfWrite
        revision.value = this.revision.value - step // expect: MissyStateFlowSelfWrite
        revision.value = (revision.value + step + 1) // expect: MissyStateFlowSelfWrite
        revision.value = revision.value.inc() // expect: MissyStateFlowSelfWrite
        holder.revision.value = holder.revision.value.plus(1) // expect: MissyStateFlowSelfWrite
    }

    fun incrementInPlace() {
        revision.value++ // expect: MissyStateFlowSelfWrite
        ++revision.value // expect: MissyStateFlowSelfWrite
        count.value-- // expect: MissyStateFlowSelfWrite
        revision.value += 1 // expect: MissyStateFlowSelfWrite
        holder.revision.value -= 1 // expect: MissyStateFlowSelfWrite
    }

    fun implicitReceiver() {
        with(revision) { value += 1 } // expect: MissyStateFlowSelfWrite
        count.apply { value++ } // expect: MissyStateFlowSelfWrite
    }
}

fun MutableStateFlow<Long>.oldBump() {
    value = value + 1 // expect: MissyStateFlowSelfWrite
}
