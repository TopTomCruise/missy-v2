package com.toptomcruise.missy.v2.data.draft

import com.toptomcruise.missy.v2.data.draft.LegacyWrite
import com.toptomcruise.missy.v2.data.todoAction
import com.toptomcruise.missy.v2.data.editLetterField
import com.toptomcruise.missy.v2.data.discard
import com.toptomcruise.missy.v2.data.answerPending
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.LetterField
import com.toptomcruise.missy.v2.PendingAnswerKind
import com.toptomcruise.missy.v2.PendingStatus
import com.toptomcruise.missy.v2.TodoActionKind
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.brandFact
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.testVault
import com.toptomcruise.missy.v2.data.db.MissyDatabase
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.data.net.ProtoJson
import com.toptomcruise.missy.v2.data.time.Clock
import com.toptomcruise.missy.v2.letter
import com.toptomcruise.missy.v2.pendingQuestion
import com.toptomcruise.missy.v2.todoCard
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * 背景補拉和使用者操作同時發生：補拉的網路回來後、存檔前插入一個正常操作。
 * 重現法照 review-24：讓 Vault 存檔讀時鐘（fetchedAt 預設值）時暫停一次，在同一個位置插入操作。
 */
class RefreshRaceTest {
    private val draftId = "draft_race"
    private val pendingId = "q_race"
    private val letterId = "l_race"
    private val todoId = "t_race"
    private var hook: (() -> Unit)? = null
    private val clock = object : Clock {
        override fun nowMs(): Long {
            val once = hook
            hook = null
            once?.invoke()
            return 1_700_000_000_000L
        }
    }
    private val vault = testVault(clock)
    private val api = FakeCloudApi()
    private val editor = DraftEditor(vault, api, clock, {})

    private fun snapshot(
        revision: Long = 1,
        answer: String = "",
        status: PendingStatus = PendingStatus.PENDING_STATUS_OPEN,
        subject: String = "base",
    ): Draft = Draft.newBuilder()
        .setWorkspaceId("ws_test")
        .setDraftId(draftId)
        .setRecordingId("rec_race")
        .setRevision(1)
        .addPending(
            pendingQuestion {
                workspaceId = "ws_test"
                this.draftId = this@RefreshRaceTest.draftId
                this.pendingId = this@RefreshRaceTest.pendingId
                this.revision = revision
                this.status = status
                confirmable = false
            },
        )
        .addLetters(
            letter {
                workspaceId = "ws_test"
                this.draftId = this@RefreshRaceTest.draftId
                this.letterId = this@RefreshRaceTest.letterId
                this.revision = 1
                this.subject = subject
            },
        )
        .addTodos(
            todoCard {
                workspaceId = "ws_test"
                this.draftId = this@RefreshRaceTest.draftId
                todoId = this@RefreshRaceTest.todoId
                text = "整理欄位"
                state = TodoState.TODO_STATE_SUGGESTED
                this.revision = 1
            },
        )
        .apply {
            if (answer.isNotEmpty()) {
                addBrandFacts(
                    brandFact {
                        workspaceId = "ws_test"
                        brandFactId = "bf_race"
                        pendingId = this@RefreshRaceTest.pendingId
                        text = answer
                    },
                )
            }
        }
        .build()

    private fun seed(server: Draft = snapshot()) {
        vault.saveDraft(snapshot())
        api.draft = server
        api.revision = 1
    }

    private fun answer(text: String) =
        editor.answerPending(pendingId, PendingAnswerKind.PENDING_ANSWER_KIND_TEXT, text)!!

    @Test
    fun `補拉存檔前補答，畫面留著剛打的字且只送一次`(): Unit = runBlocking {
        seed()
        val gate = java.util.concurrent.CountDownLatch(1)
        val resume = java.util.concurrent.CountDownLatch(1)
        editor.markRefreshNeeded(draftId)
        hook = {
            gate.countDown()
            check(resume.await(8, java.util.concurrent.TimeUnit.SECONDS))
        }
        val refresh = java.util.concurrent.CompletableFuture.supplyAsync {
            runBlocking { editor.refreshIfMarkedAndIdle(draftId) }
        }
        try {
            assertTrue(gate.await(8, java.util.concurrent.TimeUnit.SECONDS))
            answer("A")
            assertEquals("A", vault.pendingCard(pendingId)!!.answer)
        } finally {
            resume.countDown()
        }
        assertTrue(refresh.get(8, java.util.concurrent.TimeUnit.SECONDS))
        assertEquals("A", vault.pendingCard(pendingId)!!.answer)
        assertEquals(1, vault.legacyWrites().count { it.entityId == pendingId })
        val sent = LegacyWriteDrain(vault, api, clock, editor::applyReceipt, editor::onMutationRejected, editor::onUnknown).drain()
        assertEquals(1, sent.sent)
        assertEquals("A", api.draft!!.brandFactsList.single().text)
        assertEquals("A", vault.pendingCard(pendingId)!!.answer)
    }

    @Test
    fun `補拉存檔前改信稿內文，畫面留著剛改的字`(): Unit = runBlocking {
        seed()
        editor.markRefreshNeeded(draftId)
        hook = { editor.editLetterField(letterId, LetterField.LETTER_FIELD_SUBJECT, "剛剛改的") }
        assertTrue(editor.refreshIfMarkedAndIdle(draftId))
        assertEquals("剛剛改的", vault.letter(letterId)!!.subject)
        assertEquals(1, vault.legacyWrites().count { it.entityId == letterId })
        // 這份草稿還有待送的列：補拉不能把記號清掉，下次開稿要再確認一次。
        assertTrue(editor.needsRefresh(draftId))
    }

    @Test
    fun `補拉存檔前按稍後，畫面留著稍後狀態`(): Unit = runBlocking {
        seed()
        editor.markRefreshNeeded(draftId)
        hook = { editor.todoAction(todoId, TodoActionKind.TODO_ACTION_KIND_SNOOZE, snoozeUntilMs = clock.nowMs() + 60_000) }
        assertTrue(editor.refreshIfMarkedAndIdle(draftId))
        val todo = vault.todo(todoId)!!
        assertEquals(TodoState.TODO_STATE_SNOOZED, todo.state)
        assertEquals(1, vault.legacyWrites().count { it.entityId == todoId })
        assertTrue(editor.needsRefresh(draftId))
    }

    @Test
    fun `補拉存檔前放棄，留在雲端內容，舊字不會寫回來，之後再補拉`(): Unit = runBlocking {
        vault.saveDraft(snapshot(revision = 2, answer = "A", status = PendingStatus.PENDING_STATUS_ANSWERED))
        api.draft = snapshot(revision = 3, answer = "A", status = PendingStatus.PENDING_STATUS_ANSWERED)
        val key = answer("B")
        vault.rejectLegacyWrite(key, MutationRejection.CODE_CONFLICT)
        editor.markRefreshNeeded(draftId)
        hook = {
            assertEquals(draftId, editor.discard(key))
            assertEquals("A", vault.pendingCard(pendingId)!!.answer)
            assertTrue(editor.needsRefresh(draftId))
        }
        assertTrue(editor.refreshIfMarkedAndIdle(draftId))
        assertTrue(vault.legacyWrites().isEmpty())
        assertEquals("A", vault.pendingCard(pendingId)!!.answer)
        // 放棄排定的下一次補拉：這次的結果若還沒套上，記號會留著；套上了就不再需要。
        if (editor.needsRefresh(draftId)) assertTrue(editor.refreshIfMarkedAndIdle(draftId))
        assertFalse(editor.needsRefresh(draftId))
        assertEquals("A", vault.pendingCard(pendingId)!!.answer)
        assertEquals(3L, vault.pendingCard(pendingId)!!.revision)
    }

    @Test
    fun `較新的送達先到，舊補拉最後存不能蓋回去`(): Unit = runBlocking {
        seed()
        editor.markRefreshNeeded(draftId)
        hook = {
            runBlocking {
                answer("A")
                assertEquals(1, LegacyWriteDrain(vault, api, clock, editor::applyReceipt, editor::onMutationRejected, editor::onUnknown).drain().sent)
            }
        }
        editor.refresh(draftId)
        assertEquals("A", api.draft!!.brandFactsList.single().text)
        assertEquals("A", vault.pendingCard(pendingId)!!.answer)
        assertEquals(2L, vault.pendingCard(pendingId)!!.revision)
        assertTrue(editor.needsRefresh(draftId))
    }

    @Test
    fun `補拉存檔期間回應遺失，字、待送列、記號都留著`(): Unit = runBlocking {
        seed()
        editor.markRefreshNeeded(draftId)
        hook = {
            runBlocking {
                answer("A")
                val lost = object : CloudApi by api {
                    override suspend fun sendMutation(mutation: PendingMutation): com.toptomcruise.missy.v2.Receipt {
                        api.sendMutation(mutation)
                        throw ApiException.network(Exception("回應遺失"))
                    }
                }
                assertTrue(
                    LegacyWriteDrain(vault, lost, clock, editor::applyReceipt, editor::onMutationRejected, editor::onUnknown)
                        .drain().retryWithBackoff,
                )
            }
        }
        editor.refresh(draftId)
        assertEquals("A", vault.pendingCard(pendingId)!!.answer)
        assertEquals(1, vault.legacyWrites().count { it.entityId == pendingId && it.status == LegacyWriteStatus.PENDING })
        assertTrue(editor.needsRefresh(draftId))
    }

    @Test
    fun `別份草稿有待送，這份補拉成功要把這份的記號清掉`(): Unit = runBlocking {
        seed()
        vault.saveDraft(
            Draft.newBuilder()
                .setWorkspaceId("ws_test")
                .setDraftId("draft_other")
                .setRecordingId("rec_other")
                .setRevision(1)
                .addPending(
                    pendingQuestion {
                        workspaceId = "ws_test"
                        draftId = "draft_other"
                        pendingId = "q_other"
                        revision = 1
                        status = PendingStatus.PENDING_STATUS_OPEN
                        confirmable = false
                    },
                )
                .build(),
        )
        editor.answerPending("q_other", PendingAnswerKind.PENDING_ANSWER_KIND_TEXT, "別份")
        editor.markRefreshNeeded(draftId)
        assertTrue(editor.refreshIfMarkedAndIdle(draftId))
        assertFalse(editor.needsRefresh(draftId))
    }

    @Test
    fun `補答寫到一半被關掉，佇列和畫面要嘛都有要嘛都沒有`(): Unit = runBlocking {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        MissyDatabase.Schema.create(driver).value
        val db = Vault(MissyDatabase(driver), clock)
        val local = DraftEditor(db, api, clock, {})
        db.saveDraft(snapshot())
        val before = db.pendingCard(pendingId)!!
        driver.execute(
            null,
            "CREATE TRIGGER fail_answer_screen AFTER UPDATE ON pending_question " +
                "BEGIN SELECT RAISE(ABORT, 'boom'); END;",
            0,
        )
        assertThrows(Exception::class.java) {
            local.answerPending(pendingId, PendingAnswerKind.PENDING_ANSWER_KIND_TEXT, "A")
        }
        assertTrue(db.legacyWrites().isEmpty(), "佇列不能留下半筆")
        assertEquals(before.answer, db.pendingCard(pendingId)!!.answer, "畫面不能先變")
        driver.execute(null, "DROP TRIGGER fail_answer_screen", 0)
        driver.close()
    }
}
