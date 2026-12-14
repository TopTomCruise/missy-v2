package com.toptomcruise.missy.v2.ui

import android.app.Application
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.LetterField
import com.toptomcruise.missy.v2.PendingAnswerKind
import com.toptomcruise.missy.v2.TodoActionKind
import com.toptomcruise.missy.v2.TodoDueState
import com.toptomcruise.missy.v2.TodoState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class T1InteractionTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private class Recorder : T1Actions {
        val answers = mutableListOf<Triple<String, PendingAnswerKind, String>>()
        val confirmations = mutableListOf<String>()
        val retried = mutableListOf<String>()
        val discarded = mutableListOf<String>()
        val todos = mutableListOf<Pair<String, TodoActionKind>>()
        var sends = 0
        var consents = 0
        var edits = mutableListOf<Triple<String, Int, String>>()
        var remembered = 0
        var undos = mutableListOf<String>()
        var signIns = 0

        override fun answerPending(pendingId: String, kind: PendingAnswerKind, text: String): String? {
            answers += Triple(pendingId, kind, text)
            return "cm_answer"
        }

        override fun confirmPending(pendingId: String): String? {
            confirmations += pendingId
            return "cm_confirm"
        }

        override fun retryRejected(clientMutationId: String): String? {
            retried += clientMutationId
            return "cm_retry"
        }

        override fun discardRejected(clientMutationId: String): Boolean {
            discarded += clientMutationId
            return true
        }

        override fun todo(
            todoId: String,
            kind: TodoActionKind,
            snoozeUntilMs: Long?,
            replyText: String,
            removalReason: com.toptomcruise.missy.v2.SuppressionReason?,
        ): String? {
            todos += todoId to kind
            return "cm_todo"
        }

        override fun confirmSend() {
            sends++
        }

        override fun acceptConsent() {
            consents++
        }

        override fun editTranscriptLine(recordingId: String, ordinal: Int, text: String) {
            edits += Triple(recordingId, ordinal, text)
        }

        override fun rememberTerm(original: String, replacement: String): Boolean {
            remembered++
            return true
        }

        override fun undo(clientMutationId: String) {
            undos += clientMutationId
        }

        override fun signInWithGoogle() {
            signIns++
        }
    }

    private fun hasNormalized(text: String): SemanticsMatcher =
        SemanticsMatcher("文字等於 $text") { node ->
            val values = node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }.toMutableList()
            node.config.getOrNull(SemanticsProperties.EditableText)?.text?.let { values += it }
            values.any { it.replace("\u2060", "").replace("\u00A0", " ") == text }
        }

    @Test
    fun loginButtonCallsGoogleSignIn() {
        val actions = Recorder()
        compose.setContent { HomeScreen(catalogUi(T1StateId.A0), actions) }
        compose.waitForIdle()
        compose.onNode(hasNormalized("用 Google 登入") and hasClickAction()).performClick()
        compose.waitForIdle()
        assertEquals(1, actions.signIns)
    }

    @Test
    fun loginButtonShowsLoadingAndIsDisabled() {
        val actions = Recorder()
        val ui = catalogUi(T1StateId.A0).copy(login = LoginView(signingIn = true))
        compose.setContent { HomeScreen(ui, actions) }
        compose.waitForIdle()
        compose.onNode(hasNormalized("登入中…") and hasClickAction()).assertIsNotEnabled()
    }

    @Test
    fun loginButtonShowsMissingClientId() {
        val actions = Recorder()
        val ui = catalogUi(T1StateId.A0).copy(login = LoginView(canSignIn = false))
        compose.setContent { HomeScreen(ui, actions) }
        compose.waitForIdle()
        compose.onNode(hasNormalized("用 Google 登入") and hasClickAction()).assertIsNotEnabled()
        compose.waitUntilAtLeastOneExists(hasNormalized("這個版本還沒設定 Google 登入"), 5_000)
    }

    @Test
    fun loginEntryExistsWithoutMeeting() {
        val actions = Recorder()
        val ui = catalogUi(T1StateId.A0).copy(home = HomeView(signedIn = false))
        compose.setContent { HomeScreen(ui, actions) }
        compose.waitForIdle()
        compose.waitUntilAtLeastOneExists(hasNormalized("先登入才能開始錄音"), 5_000)
        compose.onNode(hasNormalized("用 Google 登入") and hasClickAction()).performClick()
        compose.waitForIdle()
        assertEquals(1, actions.signIns)
    }

    @Test
    fun pendingQuickOptionCallsRepository() {
        val actions = Recorder()
        compose.setContent { DraftScreen(catalogUi(T1StateId.D3), actions) }
        compose.waitForIdle()
        compose.onNode(hasNormalized("確認無誤") and hasClickAction()).performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(listOf("q1"), actions.confirmations)
    }

    @Test
    fun pendingWithoutConfirmableStatementHasNoConfirmAction() {
        val actions = Recorder()
        val ui = catalogUi(T1StateId.D3)
        val draft = ui.draft ?: error("D3 需要草稿")
        compose.setContent {
            DraftScreen(ui.copy(draft = draft.copy(confirmableStatements = emptyMap())), actions)
        }
        compose.waitForIdle()
        compose.onAllNodes(hasNormalized("確認無誤") and hasClickAction()).assertCountEquals(0)
        assertTrue(actions.confirmations.isEmpty())
    }

    @Test
    fun rejectedTodoReplyVersionConflictOffersRetryAndDiscard() {
        val actions = Recorder()
        compose.setContent { DraftScreen(catalogUi(T1StateId.D5R), actions) }
        compose.waitForIdle()
        compose.onNode(hasNormalized("再送一次") and hasClickAction()).performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(listOf("cm_demo_reject"), actions.retried)
        compose.onNode(hasNormalized("放棄修改") and hasClickAction()).performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(listOf("cm_demo_reject"), actions.discarded)
    }

    @Test
    fun invalidTodoReplyStillAsksForEditedTextInsteadOfRetryingOldText() {
        val actions = Recorder()
        val base = catalogUi(T1StateId.D5R)
        val draft = base.draft ?: error("D5R 需要草稿")
        val invalid = draft.copy(
            todoSync = mapOf(
                "t2" to MutationSyncView(
                    MutationSyncStateUi.REJECTED,
                    "cm_demo_reject",
                    MutationRejectionUi.INVALID_INPUT,
                    replyText = "下週五前",
                ),
            ),
        )
        compose.setContent { DraftScreen(base.copy(draft = invalid), actions) }
        compose.waitForIdle()
        compose.onAllNodes(hasNormalized("再送一次") and hasClickAction()).assertCountEquals(0)
        compose.waitUntilAtLeastOneExists(hasNormalized("看不出是哪一天，換個說法再送。"), 5_000)
        assertTrue(actions.retried.isEmpty())
        // 看不懂的期限不算停住：一般待辦動作與更多選單照原樣留著。
        assertTrue(compose.onAllNodes(hasNormalized("移除") and hasClickAction()).fetchSemanticsNodes().isNotEmpty())
        assertTrue(compose.onAllNodes(hasContentDescription("更多動作") and hasClickAction()).fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun stoppedTodosInEveryLocalStateStayVisibleWithTheirOwnRetryAndDiscard() {
        val actions = Recorder()
        val base = catalogUi(T1StateId.D5)
        val draft = base.draft ?: error("D5 需要草稿")
        val todos = listOf(
            stoppedTodo("todo_stopped_open", "還沒決定的停住", TodoState.TODO_STATE_SUGGESTED),
            stoppedTodo("todo_stopped_added", "已加入的停住", TodoState.TODO_STATE_ADDED),
            stoppedTodo("todo_stopped_snoozed", "稍後的停住", TodoState.TODO_STATE_SNOOZED),
            stoppedTodo("todo_stopped_removed", "移除的停住", TodoState.TODO_STATE_DISMISSED),
        )
        val sync = todos.associate {
            it.id to MutationSyncView(
                MutationSyncStateUi.REJECTED,
                "cm_${it.id}",
                MutationRejectionUi.VERSION_CONFLICT,
            )
        }
        compose.setContent { DraftScreen(base.copy(draft = draft.copy(todos = todos, todoSync = sync)), actions) }
        compose.waitForIdle()

        todos.forEach { compose.onNode(hasNormalized(it.text)).performScrollTo().assertIsDisplayed() }
        compose.onAllNodes(hasNormalized("沒有送出")).assertCountEquals(4)
        compose.onAllNodes(hasNormalized("再送一次") and hasClickAction()).assertCountEquals(4)
        compose.onAllNodes(hasNormalized("放棄修改") and hasClickAction()).assertCountEquals(4)
        compose.onAllNodes(hasNormalized("放棄會丟掉這張待辦所有還沒送出的修改。")).assertCountEquals(4)
        compose.onAllNodes(hasNormalized("你移除了這件待辦，還沒送出。")).assertCountEquals(1)
        compose.onAllNodes(hasNormalized("你把這件待辦改成稍後，還沒送出。")).assertCountEquals(1)
        compose.onAllNodes(hasNormalized("你加入了這件待辦，還沒送出。")).assertCountEquals(1)
        compose.onAllNodes(hasNormalized("你改了這件待辦的期限，還沒送出。")).assertCountEquals(1)

        // 停住的卡只留重試與放棄：下面那排與右上更多選單都先收起。
        compose.onAllNodes(hasNormalized("稍後") and hasClickAction()).assertCountEquals(0)
        compose.onAllNodes(hasNormalized("移除") and hasClickAction()).assertCountEquals(0)
        compose.onAllNodes(hasNormalized("加入待辦") and hasClickAction()).assertCountEquals(0)
        compose.onAllNodes(hasContentDescription("更多動作") and hasClickAction()).assertCountEquals(0)

        // 卡片順序＝上面的四種狀態；點「已加入」的重試、「稍後」的放棄，確認各帶自己的 id。
        compose.onAllNodes(hasNormalized("再送一次") and hasClickAction())[1].performScrollTo().performClick()
        assertEquals(listOf("cm_todo_stopped_added"), actions.retried)
        compose.onAllNodes(hasNormalized("放棄修改") and hasClickAction())[2].performScrollTo().performClick()
        assertEquals(listOf("cm_todo_stopped_snoozed"), actions.discarded)
    }

    private fun stoppedTodo(id: String, text: String, state: TodoState) = TodoView(
        id = id,
        text = text,
        dueLabel = "期限待確認",
        dueState = TodoDueState.TODO_DUE_STATE_PENDING,
        timecode = null,
        quote = "",
        state = state,
        snoozedUntil = null,
        acceptsInput = false,
        quickReplies = emptyList(),
    )


    @Test
    fun rejectedAddedTodoCanRetryWithRealActions() {
        val actions = Recorder()
        compose.setContent { DraftScreen(catalogUi(T1StateId.D5A), actions) }
        compose.waitForIdle()
        compose.onNode(hasNormalized("再送一次") and hasClickAction()).performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(listOf("cm_demo_add_reject"), actions.retried)
    }

    @Test
    fun rejectionMessagesArePlainAndQuotaSaysTomorrow() {
        assertEquals("今天的用量到上限，明天再送。", rejectionMessage(MutationRejectionUi.QUOTA))
        assertEquals(
            "看不出是哪一天，換個說法再送。",
            rejectionMessage(MutationRejectionUi.INVALID_INPUT, "看不出是哪一天，換個說法再送。"),
        )
        assertTrue(rejectionMessage(MutationRejectionUi.VERSION_CONFLICT).contains("這裡在別處改過"))
        assertTrue(
            rejectionMessage(MutationRejectionUi.VERSION_CONFLICT, canRetry = true)
                .contains("再送一次會用你的內容"),
        )
        assertTrue(
            rejectionMessage(MutationRejectionUi.VERSION_CONFLICT, canRetry = false)
                .contains("按送出會用你的內容"),
        )
        assertTrue(
            listOf(
                MutationRejectionUi.VERSION_CONFLICT,
                MutationRejectionUi.INVALID_INPUT,
                MutationRejectionUi.NOT_FOUND,
                MutationRejectionUi.FORBIDDEN,
                MutationRejectionUi.QUOTA,
                MutationRejectionUi.OTHER,
            ).map(::rejectionMessage).none { it.contains("_") || it.contains("HTTP") },
        )
    }

    @Test
    fun todoAddButtonCallsRepository() {
        val actions = Recorder()
        compose.setContent { DraftScreen(catalogUi(T1StateId.D5), actions) }
        compose.waitForIdle()
        compose.onAllNodes(hasNormalized("加入待辦") and hasClickAction()).let { nodes ->
            nodes[nodes.fetchSemanticsNodes().size - 1].performScrollTo().performClick()
        }
        compose.waitForIdle()
        assertTrue(actions.todos.any { it.second == TodoActionKind.TODO_ACTION_KIND_ADD })
    }

    @Test
    fun reviewConfirmCallsSend() {
        val actions = Recorder()
        compose.setContent { DraftScreen(catalogUi(T1StateId.D14), actions) }
        compose.waitForIdle()
        compose.waitUntilAtLeastOneExists(hasNormalized("確認寄出") and hasClickAction(), 5_000)
        compose.onNode(hasNormalized("確認寄出") and hasClickAction())
            .performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
        assertEquals(1, actions.sends)
    }

    @Test
    fun mailSendButtonIsEnabledAndOpensReview() {
        val session = DraftSession(catalogUi(T1StateId.D7))
        assertTrue("to=${session.toDraft}", validRecipients(session.toDraft))
        val actions = Recorder()
        compose.setContent { DraftScreen(catalogUi(T1StateId.D7), actions) }
        compose.waitForIdle()
        compose.onNode(hasNormalized("寄出") and hasClickAction()).performScrollTo().assertIsEnabled().performClick()
        compose.mainClock.advanceTimeBy(1_500)
        compose.waitForIdle()
        compose.waitUntilAtLeastOneExists(hasNormalized("確認寄出") and hasClickAction(), 5_000)
    }

    @Test
    fun termSuggestionAppliesCorrection() {
        val actions = Recorder()
        compose.setContent { DraftScreen(catalogUi(T1StateId.D11W), actions) }
        compose.waitForIdle()
        compose.onNode(hasNormalized("91APP") and hasClickAction()).performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNode(hasNormalized("改好") and hasClickAction()).performScrollTo().performClick()
        compose.waitForIdle()
        assertTrue("edits=${actions.edits}", actions.edits.isNotEmpty())
        assertTrue("edits=${actions.edits}", actions.edits.any { it.third.contains("91APP") })
    }

    @Test
    fun consentSheetStartsWithConsent() {
        val actions = Recorder()
        compose.setContent { HomeScreen(catalogUi(T1StateId.A2), actions) }
        compose.waitForIdle()
        compose.onAllNodes(hasNormalized("開始錄音") and hasClickAction()).let { nodes ->
            nodes[nodes.fetchSemanticsNodes().size - 1].performClick()
        }
        compose.waitForIdle()
        assertEquals(1, actions.consents)
    }

    @Test
    fun snoozeShowsUndoAndRestores() {
        val actions = Recorder()
        compose.setContent { DraftScreen(catalogUi(T1StateId.D5), actions) }
        compose.waitForIdle()
        compose.onAllNodes(hasNormalized("稍後") and hasClickAction()).let { nodes ->
            nodes[nodes.fetchSemanticsNodes().size - 1].performScrollTo().performClick()
        }
        compose.waitForIdle()
        assertTrue(actions.todos.any { it.second == TodoActionKind.TODO_ACTION_KIND_SNOOZE })
        compose.waitUntilAtLeastOneExists(hasNormalized("復原") and hasClickAction(), 5_000)
        compose.onNode(hasNormalized("復原") and hasClickAction()).performClick()
        compose.waitForIdle()
        assertTrue(actions.undos.contains("cm_todo"))
    }
}
