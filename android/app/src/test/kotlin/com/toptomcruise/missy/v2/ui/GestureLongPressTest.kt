package com.toptomcruise.missy.v2.ui

import android.app.Application
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.TodoActionKind
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 票 #78：長按不再做任何事（草稿卡、待辦卡、逐項處理卡都一樣）。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class GestureLongPressTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private class Driver : T1Actions {
        val calls = mutableListOf<String>()
        override fun snoozeDraft(draftId: String) = run { calls += "snoozeDraft:$draftId" }
        override fun notice(message: String) = run { calls += "notice:$message" }
        override fun todo(
            todoId: String,
            kind: TodoActionKind,
            snoozeUntilMs: Long?,
            replyText: String,
            removalReason: com.toptomcruise.missy.v2.SuppressionReason?,
        ): String? = "cm_todo"
    }

    private val driver = Driver()

    private fun normalize(value: String) = value.replace("\u2060", "").replace("\u00A0", " ")

    private fun hasText(text: String) = SemanticsMatcher("文字含 $text") { node ->
        node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { normalize(it.text).contains(text) }
    }

    @Test
    fun longPressOnDraftCardDoesNotOpenMoreSheet() {
        compose.setContent { T1CatalogScreen(catalogUi(T1StateId.D1), actions = driver) }
        compose.waitForIdle()
        compose.onNode(hasContentDescription("展開明細")).performTouchInput { longClick() }
        compose.mainClock.advanceTimeBy(800)
        compose.waitForIdle()
        compose.onAllNodes(hasText("更多動作")).assertCountEquals(0)
        org.junit.Assert.assertTrue(driver.calls.isEmpty())
    }

    @Test
    fun longPressOnTodoCardDoesNotOpenMoreSheet() {
        compose.setContent { T1CatalogScreen(catalogUi(T1StateId.D5), actions = driver) }
        compose.waitForIdle()
        compose.onNodeWithTag("todo-open:t1").performTouchInput { longClick() }
        compose.mainClock.advanceTimeBy(800)
        compose.waitForIdle()
        compose.onAllNodes(hasText("移除這張待辦卡")).assertCountEquals(0)
        compose.onAllNodes(hasText("看原話")).assertCountEquals(0)
        org.junit.Assert.assertTrue(driver.calls.isEmpty())
    }

    @Test
    fun longPressOnPagerCardDoesNotOpenMoreSheetOrFlip() {
        compose.setContent { T1CatalogScreen(catalogUi(T1StateId.FP), actions = driver) }
        compose.waitForIdle()
        compose.onNodeWithTag("pager-card-0").performTouchInput { longClick() }
        compose.mainClock.advanceTimeBy(800)
        compose.waitForIdle()
        compose.onAllNodes(hasText("更多動作")).assertCountEquals(0)
        compose.onNodeWithTag("pager-card-0").assertExists()
        org.junit.Assert.assertTrue(driver.calls.isEmpty())
    }
}
