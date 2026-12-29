package com.toptomcruise.missy.v2.ui

import android.app.Application
import com.toptomcruise.missy.v2.PendingStatus
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.SuppressionReason
import com.toptomcruise.missy.v2.TodoActionKind
import com.toptomcruise.missy.v2.data.deal.DealAssignmentAvailability
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 票 #372：每張卡從畫面操作——滑動真的做到、只剩表上的按鈕、拿掉的入口不在。
 * 畫面用示意狀態，動作用記錄器接住。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class FewerButtonsCardTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private class Recorder : T1Actions {
        val calls = mutableListOf<String>()
        override fun openDraftById(draftId: String, tab: DraftTab) { calls += "open:$draftId:${tab.name}" }
        override fun openPagerById(draftId: String) { calls += "pager:$draftId" }
        override fun snoozeDraft(draftId: String) { calls += "snoozeDraft:$draftId" }
        override fun askDeleteDraft(draftId: String) { calls += "askDeleteDraft:$draftId" }
        override fun openDraftDealPicker(draftId: String) { calls += "openDealPicker:$draftId" }
        override fun openDueEditForTodo(todoId: String) { calls += "dueEdit:$todoId" }
        override fun todo(
            todoId: String,
            kind: TodoActionKind,
            snoozeUntilMs: Long?,
            replyText: String,
            removalReason: SuppressionReason?,
        ): String {
            calls += "todo:${kind.name.removePrefix("TODO_ACTION_KIND_")}:$todoId"
            return "cm_record"
        }

        override fun openDueEdit() { calls += "dueEdit" }
        override fun confirmDeal(draftId: String) { calls += "confirmDeal" }
        override fun snoozeDeal(draftId: String) { calls += "snoozeDeal" }
        override fun promoteFact(factId: String) { calls += "promoteFact:$factId" }
        override fun snoozeFact(factId: String) { calls += "snoozeFact:$factId" }
        override fun confirmPending(pendingId: String): String { calls += "confirmPending:$pendingId"; return "cm_record" }
        override fun openPagerAt(index: Int) { calls += "pagerAt:$index" }
        override fun nextPager() { calls += "nextPager" }
    }

    private val actions = Recorder()

    private fun show(ui: T1Ui) {
        compose.setContent { T1CatalogScreen(ui, actions = actions) }
        compose.waitForIdle()
    }

    private fun count(tag: String): Int = compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().size

    private fun buttons(text: String): Int =
        compose.onAllNodes(hasText(text) and hasClickAction()).fetchSemanticsNodes().size

    private fun described(text: String): Int =
        compose.onAllNodes(hasContentDescription(text)).fetchSemanticsNodes().size

    private fun SemanticsNodeInteraction.swipe(right: Boolean) {
        performTouchInput { if (right) swipeRight() else swipeLeft() }
        compose.waitForIdle()
    }

    private fun customActions(tag: String): List<String> =
        compose.onNodeWithTag(tag).fetchSemanticsNode().config
            .getOrNull(SemanticsActions.CustomActions).orEmpty().map { it.label }

    @Test
    fun 草稿卡逐項處理_點卡看全文_左滑稍後_刪除與改歸商機在長按選單() {
        val ui = catalogUi(T1StateId.D1)
        val draft = ui.home.drafts.first()
        show(ui.copy(home = ui.home.copy(drafts = listOf(draft))))

        assertEquals("「稍後」按鈕拿掉", 0, buttons("稍後"))
        assertEquals("⋯ 拿掉", 0, described("草稿卡更多動作"))
        assertEquals("展開箭頭拿掉", 0, count("draft-expand-arrow"))
        assertEquals("看全文列拿掉", 0, buttons("看全文"))
        assertEquals("卡上刪除鈕收進長按選單", 0, count("draft-card-delete:${draft.draftId}"))
        assertEquals("逐項處理保留", 1, compose.onAllNodes(hasClickAction()).fetchSemanticsNodes().count { node ->
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text.startsWith("逐項處理") }
        })

        compose.longPressCard("draft-swipe:${draft.draftId}")
        compose.clickCardMenuItem("刪除")
        assertEquals(listOf("askDeleteDraft:${draft.draftId}"), actions.calls)

        actions.calls.clear()
        compose.longPressCard("draft-swipe:${draft.draftId}")
        compose.clickCardMenuItem("改歸到別的商機")
        assertEquals(listOf("openDealPicker:${draft.draftId}"), actions.calls)

        actions.calls.clear()
        compose.onNodeWithTag("draft-card:${draft.draftId}").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(listOf("open:${draft.draftId}:Summary"), actions.calls)

        actions.calls.clear()
        compose.onNodeWithTag("draft-swipe:${draft.draftId}").performScrollTo().swipe(right = false)
        assertEquals(listOf("snoozeDraft:${draft.draftId}"), actions.calls)
    }

    @Test
    fun 建議待辦卡移除收進長按選單_點文字就看得到原話_滑動加入與稍後() {
        val ui = catalogUi(T1StateId.D5)
        val draft = requireNotNull(ui.draft)
        val todo = draft.todos.first()
        show(ui.copy(draft = draft.copy(todos = listOf(todo), todoSync = emptyMap())))
        val id = todo.id

        assertEquals("「稍後」按鈕拿掉", 0, count("todo-action:SNOOZE:$id:card"))
        assertEquals("「加入待辦」按鈕拿掉", 0, count("todo-action:ADD:$id:card"))
        assertEquals("展開箭頭拿掉", 0, count("todo-quote-toggle:$id"))
        assertEquals("⋯ 拿掉", 0, described("更多動作"))
        assertEquals("卡上移除鈕收進長按選單", 0, count("todo-action:REMOVE:$id:card"))

        compose.longPressCard("todo-action-swipe:$id")
        compose.clickCardMenuItem("移除")
        compose.onNodeWithTag("todo-action-swipe:$id").performScrollTo().swipe(right = true)
        compose.onNodeWithTag("todo-action-swipe:$id").swipe(right = false)
        assertEquals(listOf("todo:REMOVE:$id", "todo:ADD:$id", "todo:SNOOZE:$id"), actions.calls)

        compose.onNodeWithTag("todo-open:$id").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("todo-edit-done:$id").assertExists()
        compose.onNodeWithTag("todo-quote").performScrollTo().assertIsDisplayed()
        // 畫面文字為了不留孤字會插 U+2060，比對前拿掉。
        val shown = compose.onAllNodes(SemanticsMatcher("任何文字") { true }, useUnmergedTree = true)
            .fetchSemanticsNodes()
            .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }
            .joinToString("|") { it.text.replace("\u2060", "") }
        assertTrue("編輯區打開就看得到原話：$shown", "「${todo.quote}」" in shown)
    }

    @Test
    fun 已加入的待辦移除收進長按選單_滑動完成與稍後() {
        val ui = catalogUi(T1StateId.S23)
        val id = requireNotNull(ui.dealPage).todos.first().todoId
        show(ui)

        assertEquals("左側方框拿掉", 0, count("todo-action:COMPLETE:$id:check"))
        assertEquals("「稍後」按鈕拿掉", 0, count("todo-action:SNOOZE:$id"))
        assertEquals("卡上移除鈕收進長按選單", 0, count("todo-action:REMOVE:$id"))
        compose.longPressCard("todo-action-swipe:$id")
        compose.clickCardMenuItem("移除")
        compose.onNodeWithTag("todo-action-swipe:$id").performScrollTo().swipe(right = true)
        compose.onNodeWithTag("todo-action-swipe:$id").swipe(right = false)
        assertEquals(listOf("todo:REMOVE:$id", "todo:COMPLETE:$id", "todo:SNOOZE:$id"), actions.calls)
    }

    @Test
    fun 到期待辦移除收進右上角三個點與長按選單_點日期改期限_左滑稍後() {
        val ui = catalogUi(T1StateId.N3)
        val due = requireNotNull(ui.due)
        show(ui)
        val id = due.todoId

        assertEquals("「改期限」按鈕拿掉", 0, buttons("改期限"))
        assertEquals("「稍後」按鈕拿掉", 0, count("todo-action:SNOOZE:due"))
        assertEquals("「完成」按鈕拿掉", 0, count("todo-action:COMPLETE:due"))
        assertEquals("展開箭頭拿掉", 0, count("todo-quote-toggle:$id"))
        assertEquals("卡上移除鈕收進選單", 0, count("todo-action:REMOVE:due"))

        compose.onNodeWithTag("due-change").performScrollTo().performClick()
        compose.openTopBarMenu()
        compose.clickCardMenuItem("移除")
        compose.onNodeWithTag("due-swipe").performScrollTo().swipe(right = true)
        compose.onNodeWithTag("due-swipe").swipe(right = false)
        assertEquals(listOf("dueEdit", "todo:REMOVE:$id", "todo:COMPLETE:$id", "todo:SNOOZE:$id"), actions.calls)

        compose.onNodeWithTag("todo-open:$id").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("todo-quote").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun 歸屬卡只剩改選_開新案在改選面板裡一打開就看得到() {
        val ui = catalogUi(T1StateId.S1)
        show(ui)
        val draftId = requireNotNull(ui.draft).draftId

        assertEquals("「稍後」按鈕拿掉", 0, count("deal-later"))
        assertEquals("「確認」按鈕拿掉", 0, count("deal-action:CONFIRM:$draftId"))
        assertEquals("「新增商機」按鈕拿掉", 0, count("deal-new"))
        compose.onNodeWithTag("deal-action-swipe:$draftId").performScrollTo().swipe(right = true)
        compose.onNodeWithTag("deal-action-swipe:$draftId").swipe(right = false)
        assertEquals(listOf("confirmDeal", "snoozeDeal"), actions.calls)

        compose.onNodeWithTag("deal-change").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("brand-picker-new-deal").assertIsDisplayed().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("deal-new-panel").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun 未歸屬卡只剩一顆_沒有任何品牌也能從面板開新案() {
        val ui = catalogUi(T1StateId.S3)
        val draft = requireNotNull(ui.draft)
        val deal = requireNotNull(draft.deal).copy(
            choices = emptyList(),
            allChoices = emptyList(),
            brandGroups = emptyList(),
            actions = DealAssignmentAvailability(confirm = false, pick = true, create = true),
        )
        show(ui.copy(draft = draft.copy(deal = deal)))

        assertEquals("「新增商機」按鈕拿掉", 0, count("deal-new"))
        compose.onNodeWithTag("deal-pick").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("brand-picker-new-deal").assertIsDisplayed().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("deal-new-panel").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun 客戶希望卡只留滑動() {
        val ui = catalogUi(T1StateId.S23)
        show(ui)
        val id = "fact_wudian_hope"

        assertEquals(0, count("fact-action:PROMOTE:$id"))
        assertEquals(0, count("fact-action:SNOOZE:$id"))
        assertEquals(listOf("改成已確認", "稍後"), customActions("fact-swipe:$id"))
        compose.onNodeWithTag("fact-swipe:$id").performScrollTo().swipe(right = true)
        compose.onNodeWithTag("fact-swipe:$id").swipe(right = false)
        assertEquals(listOf("promoteFact:$id", "snoozeFact:$id"), actions.calls)
    }

    @Test
    fun 待查卡_確認無誤只靠右滑_補答靠點待查列() {
        val ui = catalogUi(T1StateId.D13)
        show(ui)

        assertEquals("待查卡的 ⋯ 拿掉", 0, described("更多動作"))
        assertEquals(listOf("確認無誤", "補答"), customActions("pending-action-swipe:q2"))

        compose.onNodeWithTag("pending-action-swipe:q2").performScrollTo().swipe(right = true)
        assertEquals(listOf("confirmPending:q2"), actions.calls)

        compose.onNodeWithTag("pending-open:q2").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("pending-fill").assertExists()
        assertEquals("展開後也沒有「確認無誤」按鈕", 0, count("pending-action:CONFIRM:q2"))
    }

    @Test
    fun 沒有可確認句子的待查卡_右滑不做事_補答只給TalkBack() {
        val base = catalogUi(T1StateId.D13N)
        val draft = base.draft!!.copy(confirmableStatements = base.draft!!.confirmableStatements - "q2")
        show(base.copy(draft = draft))

        assertEquals(listOf("補答"), customActions("pending-action-swipe:q2"))
        compose.onNodeWithTag("pending-action-swipe:q2").performScrollTo().swipe(right = true)
        assertEquals(emptyList<String>(), actions.calls)
        assertEquals("右滑也不打開補答框", 0, count("pending-fill"))
    }

    @Test
    fun 逐項處理只翻頁_待辦件有移除與加入() {
        val ui = catalogUi(T1StateId.FP)
        val draft = requireNotNull(ui.draft)
        val items = pagerItems(draft)
        val index = items.indexOfFirst { it.kind == PagerKind.Todo }
        assertTrue("示意資料要有待辦件", index >= 0 && index < items.lastIndex)
        show(ui.copy(pagerIndex = index))
        val id = items[index].id

        assertEquals(0, buttons("上一件"))
        assertEquals(0, buttons("下一件"))
        assertEquals(0, buttons("跳過這件"))
        assertEquals(0, described("更多動作"))
        assertEquals(0, buttons("結束"))
        compose.onNodeWithTag("todo-action:ADD:pager").assertExists()
        compose.onNodeWithTag("todo-action:REMOVE:pager").performScrollTo().performClick()
        compose.waitForIdle()
        assertTrue("移除後往下一件：${actions.calls}", actions.calls == listOf("todo:REMOVE:$id", "pagerAt:${index + 1}"))
    }

    @Test
    fun 逐項處理最後一件有清楚的結束鈕() {
        val ui = catalogUi(T1StateId.FP)
        val items = pagerItems(ui.draft)
        show(ui.copy(pagerIndex = items.lastIndex))

        compose.onNodeWithTag("pager-finish-filled").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(listOf("nextPager"), actions.calls)
    }

    @Test
    fun 最後一件是沒回答的待查_結束用外框_答完才實心() {
        val ui = catalogUi(T1StateId.FP)
        val draft = requireNotNull(ui.draft).copy(todos = emptyList(), letters = emptyList())
        val items = pagerItems(draft)
        assertTrue("示意資料要有待查件", items.isNotEmpty() && items.last().kind == PagerKind.Pending)
        val state = mutableStateOf(ui.copy(draft = draft, pagerIndex = items.lastIndex))
        compose.setContent { T1CatalogScreen(state.value, actions = actions) }
        compose.waitForIdle()

        // 翻頁器同時畫著前一頁，只看目前這一頁的鈕。
        fun finish(style: String): Int = compose.onAllNodes(
            hasTestTag("pager-finish-$style") and hasAnyAncestor(hasTestTag("pager-card-${items.lastIndex}")),
            useUnmergedTree = true,
        ).fetchSemanticsNodes().size

        // 同一畫面的實心主按鈕留給「送出」（DESIGN §1 第 5 條）。
        assertEquals(1, finish("outline"))
        assertEquals(0, finish("filled"))

        val answered = draft.pending.map {
            if (it.id == items.last().id) it.copy(status = PendingStatus.PENDING_STATUS_ANSWERED) else it
        }
        state.value = state.value.copy(draft = draft.copy(pending = answered))
        compose.waitForIdle()
        assertEquals(1, finish("filled"))
        assertEquals(0, finish("outline"))
    }
}
