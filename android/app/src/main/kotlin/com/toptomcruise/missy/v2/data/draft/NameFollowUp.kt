package com.toptomcruise.missy.v2.data.draft

import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 票 #575：歸品牌後雲端還在把信稿等內文換成聯絡人的寫法，手機隔一下自己再抓。
 * 不擋任何操作；抓不到照舊顯示原字，補抓記號留著，下次開稿再抓。
 */
internal class NameFollowUp(
    private val scope: CoroutineScope,
    private val editor: DraftEditor,
    /** 這份資料的帳號還是目前登入的那一個。 */
    private val active: () -> Boolean,
) {
    private val watching: MutableSet<String> = ConcurrentHashMap.newKeySet()

    fun watch(draftId: String) {
        if (!watching.add(draftId)) return
        scope.launch(Dispatchers.IO) {
            try {
                for (wait in DELAYS_MS) {
                    delay(wait)
                    if (!active()) break
                    editor.refreshIfMarkedAndIdle(draftId)
                    // 雲端說換完（或放棄）了，那次補拉就會收掉記號。
                    if (!editor.needsRefresh(draftId)) break
                }
            } finally {
                watching.remove(draftId)
            }
        }
    }

    private companion object {
        /** 加起來比雲端的上限（排隊 120 秒＋執行 90 秒）長一點。 */
        val DELAYS_MS = listOf(2_000L, 4_000L, 8_000L, 16_000L, 32_000L, 64_000L, 90_000L)
    }
}
