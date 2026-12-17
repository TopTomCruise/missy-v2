package com.toptomcruise.missy.v2.data.state

import com.toptomcruise.missy.v2.data.undo
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue

/**
 * 通則（票 #113）：畫面上「亮著 ⇔ 按下去會收下」。
 *
 * 待辦與任何接上同一套連網送出的動作（待查、信稿、歸案…）都用這一個檢查，
 * 不是每一種動作各寫一份：畫面的答案與 start 的答案要一模一樣，而且剛亮起的要能立刻收回。
 * 紅燈訊息保留呼叫端的中文情境，方便直接看出是哪一張卡、哪一種動作。
 */
fun <K> assertAvailabilityMatchesStart(
    kinds: List<K>,
    allows: (K) -> Boolean,
    start: (K) -> String?,
    label: (K) -> String,
    undo: (String) -> Boolean,
    undoMessage: (K) -> String = { "剛亮起的動作要能立刻收回：$it" },
) {
    for (kind in kinds) {
        val expected = allows(kind)
        val started = start(kind)
        assertEquals(
            expected,
            started != null,
            "亮著=$expected 但 start=${started != null}（${label(kind)}）",
        )
        if (started != null) {
            assertTrue(undo(started), undoMessage(kind))
        }
    }
}
