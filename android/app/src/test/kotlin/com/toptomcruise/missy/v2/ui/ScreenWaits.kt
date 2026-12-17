@file:OptIn(ExperimentalTestApi::class)

package com.toptomcruise.missy.v2.ui

import android.os.Looper
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.isNotEnabled
import androidx.compose.ui.test.junit4.ComposeTestRule
import org.robolectric.Shadows.shadowOf

/**
 * 等「畫面」真的反映狀態，不是只等資料層旗標。
 *
 * [ComposeTestRule.waitUntil] 先檢查條件，成立了就直接回傳，那一輪才推進畫格；離線旗標剛好在這一輪翻過去時，
 * 重組還沒跑，接著的斷言就落在舊畫面上（票 #120：CI 偶爾紅）。這裡自己推進畫格，直到語意樹真的變了。
 */
fun ComposeTestRule.awaitScreen(matcher: SemanticsMatcher, timeoutMillis: Long = 5_000) {
    val deadline = System.currentTimeMillis() + timeoutMillis
    while (onAllNodes(matcher).fetchSemanticsNodes().isEmpty()) {
        check(System.currentTimeMillis() < deadline) { "畫面沒有反映：$matcher" }
        mainClock.advanceTimeByFrame()
        shadowOf(Looper.getMainLooper()).idle()
        Thread.sleep(2)
    }
}

/** 那顆按鈕在畫面上真的變成不能按（不是只有離線旗標翻了）。 */
fun ComposeTestRule.awaitDisabled(tag: String) = awaitScreen(hasTestTag(tag) and isNotEnabled())

/** 連回來後那顆按鈕在畫面上真的恢復可按。 */
fun ComposeTestRule.awaitEnabled(tag: String) = awaitScreen(hasTestTag(tag) and isEnabled())

/** 等畫面真的收掉某個節點（例如面板關閉）；逾時回 false，讓呼叫端用原本的斷言訊息報紅。 */
fun ComposeTestRule.awaitScreenGone(matcher: SemanticsMatcher, timeoutMillis: Long = 5_000): Boolean {
    val deadline = System.currentTimeMillis() + timeoutMillis
    while (onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()) {
        if (System.currentTimeMillis() >= deadline) return false
        mainClock.advanceTimeByFrame()
        shadowOf(Looper.getMainLooper()).idle()
        Thread.sleep(2)
    }
    return true
}
