package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.data.undo
import com.toptomcruise.missy.v2.data.confirmPending
import com.toptomcruise.missy.v2.data.answerPending
import android.app.Application
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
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

        override fun editTranscriptLine(recordingId: String, ordinal: Int, text: String) {
            edits += Triple(recordingId, ordinal, text)
        }

        override fun rememberTerm(original: String, replacement: String): (() -> Unit)? {
            remembered++
            return {}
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
        // 看不懂的期限不算停住：一般待辦動作照原樣留著（移除在長按選單與 TalkBack 自訂動作）。
        assertTrue("移除" in compose.cardActions(todoCard("t2")))
        assertTrue("稍後" in compose.cardActions(todoCard("t2")))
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
    fun todoAddSwipeCallsRepository() {
        val actions = Recorder()
        compose.setContent { DraftScreen(catalogUi(T1StateId.D5), actions) }
        compose.waitForIdle()
        val todo = requireNotNull(catalogUi(T1StateId.D5).draft).todos.last()
        compose.swipeCard(todoCard(todo.id), right = true)
        compose.waitForIdle()
        assertTrue(actions.todos.any { it.second == TodoActionKind.TODO_ACTION_KIND_ADD })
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

    /** 票 #552：處理頁每個狀態最多一顆看逐字稿；有逐字稿時至少有它或「打開草稿」。 */
    @Test
    fun processingPageKeepsExactlyOneTranscriptEntryInEveryState() {
        val base = catalogUi(T1StateId.C6)
        val transcript = requireNotNull(catalogUi(T1StateId.D11).transcript)
        val phases = listOf(
            ProcessingPhases.Judging,
            ProcessingPhases.Uploading,
            ProcessingPhases.Drafting,
            ProcessingPhases.Ready,
            ProcessingPhases.Quota,
            ProcessingPhases.Failed,
        )
        val states = phases.flatMap { phase ->
            listOf(null, "draft_1").flatMap { draftId ->
                listOf(1, 2).flatMap { done ->
                    listOf(emptyList(), listOf(1)).map { failed ->
                        requireNotNull(base.processing).copy(
                            phase = phase,
                            draftId = draftId,
                            segmentsTotal = 2,
                            segmentsDone = done,
                            failedSegments = failed,
                        )
                    }
                }
            }
        }
        val current = mutableStateOf(states.first())
        compose.setContent { ProcessingScreen(base.copy(processing = current.value, transcript = transcript), Recorder()) }

        states.forEach { state ->
            current.value = state
            compose.waitForIdle()
            val entries = listOf("看逐字稿", "看已轉好的逐字稿").sumOf {
                compose.onAllNodes(hasNormalized(it) and hasClickAction()).fetchSemanticsNodes().size
            }
            val draftButtons = compose.onAllNodes(hasNormalized("打開草稿") and hasClickAction())
                .fetchSemanticsNodes().size
            val label = "phase=${state.phase} draftId=${state.draftId} done=${state.segmentsDone} failed=${state.failedSegments}"
            assertEquals(label, if (draftButtons == 0) 1 else 0, entries)
        }
    }

    @Test
    fun snoozeShowsUndoAndRestores() {
        val actions = Recorder()
        compose.setContent { DraftScreen(catalogUi(T1StateId.D5), actions) }
        compose.waitForIdle()
        val todo = requireNotNull(catalogUi(T1StateId.D5).draft).todos.last()
        compose.swipeCard(todoCard(todo.id), right = false)
        compose.waitForIdle()
        assertTrue(actions.todos.any { it.second == TodoActionKind.TODO_ACTION_KIND_SNOOZE })
        compose.waitUntilAtLeastOneExists(hasNormalized("復原") and hasClickAction(), 5_000)
        compose.onNode(hasNormalized("復原") and hasClickAction()).performClick()
        compose.waitForIdle()
        assertTrue(actions.undos.contains("cm_todo"))
    }
}
