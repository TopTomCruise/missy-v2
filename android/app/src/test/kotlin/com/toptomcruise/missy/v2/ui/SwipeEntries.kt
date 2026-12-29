package com.toptomcruise.missy.v2.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import org.junit.Assert.assertFalse

// 票 #372：和滑動同一個動作的按鈕拿掉了，舊旅程改從卡片本身操作。
// 票 #536：移除與刪除收進長按選單與內頁右上角 ⋯。

/** 單件待辦頁的卡。 */
const val DUE_CARD = "due-swipe"

/** 待辦卡與待辦列。 */
fun todoCard(todoId: String): String = "todo-action-swipe:$todoId"

/** 手指真的滑過去。 */
fun ComposeTestRule.swipeCard(tag: String, right: Boolean) {
    onNodeWithTag(tag).performScrollTo().performTouchInput { if (right) swipeRight() else swipeLeft() }
    waitForIdle()
}

/** 票 #536：長按卡片打開 Material 3 選單；外面有捲動容器時才先捲進畫面。 */
fun ComposeTestRule.longPressCard(tag: String) {
    val node = onNodeWithTag(tag)
    if (onAllNodes(hasTestTag(tag) and hasAnyAncestor(hasScrollAction())).fetchSemanticsNodes().isNotEmpty()) {
        node.performScrollTo()
    }
    node.performTouchInput {
        down(center)
        advanceEventTime(viewConfiguration.longPressTimeoutMillis + 150L)
        up()
    }
    waitForIdle()
}

/** 票 #536：點內頁右上角 ⋯ 打開選單。 */
fun ComposeTestRule.openTopBarMenu() {
    onNodeWithTag("topbar-more").performClick()
    waitForIdle()
}

/** 票 #536：點長按或右上角 ⋯ 選單裡的項目。 */
fun ComposeTestRule.clickCardMenuItem(label: String) {
    onNodeWithTag("card-menu-item:$label").performClick()
    waitForIdle()
}

/** 票 #536：關閉打開中的長按或右上角 ⋯ 選單。 */
fun ComposeTestRule.dismissCardMenu() {
    onNodeWithTag("card-menu").performTouchInput {
        // 點選單外左上角關閉 PopupWindow。
        down(androidx.compose.ui.geometry.Offset(-20f, -20f))
        up()
    }
    waitForIdle()
}

/** 這張卡現在給得出哪些滑動／讀屏動作；拉不動的那一邊不列。 */
fun ComposeTestRule.cardActions(tag: String): Set<String> =
    onAllNodes(hasTestTag(tag) or hasAnyAncestor(hasTestTag(tag)), useUnmergedTree = true)
        .fetchSemanticsNodes()
        .flatMap { it.config.getOrNull(SemanticsActions.CustomActions).orEmpty() }
        .map { it.label }
        .toSet()

fun ComposeTestRule.awaitCardAction(tag: String, label: String, available: Boolean) {
    waitUntil(5_000) { (label in cardActions(tag)) == available }
}

fun ComposeTestRule.assertCardActionUnavailable(tag: String, label: String) {
    assertFalse("「$label」現在不該做得到：$tag", label in cardActions(tag))
}

/** 歸屬卡：打開改選面板（有猜到案子是「改選」，沒有是「選品牌或案子」）。 */
fun ComposeTestRule.openDealPicker() {
    waitUntil(10_000) {
        onAllNodes(hasTestTag("deal-change") or hasTestTag("deal-pick")).fetchSemanticsNodes().isNotEmpty()
    }
    onNode(hasTestTag("deal-change") or hasTestTag("deal-pick")).performScrollTo().performClick()
    waitUntil(5_000) { onAllNodes(hasTestTag("brand-picker-new-deal")).fetchSemanticsNodes().isNotEmpty() }
}

/** 「開新案」收進改選面板第一列。 */
fun ComposeTestRule.openNewDealPanel() {
    openDealPicker()
    onNodeWithTag("brand-picker-new-deal").performClick()
    waitForIdle()
}

/** 右滑確認歸屬；先等這張卡真的給得出「確認歸入」。 */
fun ComposeTestRule.confirmDealBySwipe(draftId: String) {
    awaitCardAction("deal-action-swipe:$draftId", "確認歸入", available = true)
    swipeCard("deal-action-swipe:$draftId", right = true)
}
