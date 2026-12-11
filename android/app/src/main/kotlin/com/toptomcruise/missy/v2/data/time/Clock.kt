package com.toptomcruise.missy.v2.data.time

/** 時間只有一個入口，測試才能把「4 秒後才送」「7 天到期」釘在固定時鐘上。 */
fun interface Clock {
    fun nowMs(): Long

    companion object {
        val System = Clock { java.lang.System.currentTimeMillis() }
    }
}
