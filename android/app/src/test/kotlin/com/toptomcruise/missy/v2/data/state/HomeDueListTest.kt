package com.toptomcruise.missy.v2.data.state

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.TodoAction
import com.toptomcruise.missy.v2.TodoActionKind
import com.toptomcruise.missy.v2.TodoCard
import com.toptomcruise.missy.v2.TodoDueSource
import com.toptomcruise.missy.v2.TodoDueState
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.account.TestDatabaseDirs
import com.toptomcruise.missy.v2.data.auth.AuthRepository
import com.toptomcruise.missy.v2.data.auth.SessionAccess
import com.toptomcruise.missy.v2.data.auth.SessionPair
import com.toptomcruise.missy.v2.data.db.Recording_session
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.draft.DraftEditor
import com.toptomcruise.missy.v2.data.draft.MutationKind
import com.toptomcruise.missy.v2.data.draft.MutationStatus
import com.toptomcruise.missy.v2.data.draft.PendingMutation
import com.toptomcruise.missy.v2.data.draft.timestampFromEpochMillis
import com.toptomcruise.missy.v2.data.net.ProtoJson
import com.toptomcruise.missy.v2.data.platform.NetworkMonitor
import com.toptomcruise.missy.v2.data.recording.RecorderState
import com.toptomcruise.missy.v2.data.testDatabase
import com.toptomcruise.missy.v2.data.recording.RecordingRecovery
import com.toptomcruise.missy.v2.data.recording.RecordingRuntime
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import com.toptomcruise.missy.v2.data.upload.SegmentUploader
import com.toptomcruise.missy.v2.todoCard
import com.toptomcruise.missy.v2.todoDue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.ZoneId

/**
 * 首頁「今天到期」清單的資料來源：只列已加入、今天或更早到期、喚回時間已到的；
 * 今天的在前，過期的由近到遠。畫面只照這一份排。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class HomeDueListTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val taipei = ZoneId.of("Asia/Taipei")
    private val clock = FixedClock(Instant.parse("2026-12-14T00:00:00Z").toEpochMilli()) // 12月14日 08:00
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val cleanup = mutableListOf<() -> Unit>()

    private lateinit var vault: Vault
    private lateinit var api: FakeCloudApi
    private lateinit var repository: MissyRepository

    @Before
    fun setUp() {
        RecordingRuntime.reset()
        RecorderState.capturing = false
        vault = Vault(testDatabase(), clock, { taipei })
        api = FakeCloudApi()
        repository = buildRepository(vault, "ws_test")
    }

    @After
    fun tearDown() {
        scope.cancel()
        cleanup.forEach { it() }
        cleanup.clear()
        RecordingRuntime.reset()
        RecorderState.capturing = false
    }

    @Test
    fun `已加入且今天到期的待辦出現在首頁`() = runBlocking {
        seedDraft(
            "draft_today",
            todo("todo_today", "draft_today", "整理 POS 欄位對照表", dueDate = "2026-12-14"),
        )

        val home = withTimeout(10_000) { repository.home().first { it.dueTodos.isNotEmpty() } }

        assertEquals(listOf("todo_today"), home.dueTodos.map { it.todoId })
        assertEquals("2026-12-14", home.dueTodos.single().dueDate)
        assertEquals("2026-12-14", home.todayIso)
        assertFalse("沒有送出過的完成不標沒送出", home.dueTodos.single().notSent)
    }

    @Test
    fun `今天的在前過期的由近到遠其他狀態不列`() = runBlocking {
        seedDraft(
            "draft_mix",
            todo("todo_old", "draft_mix", "三天前到期", dueDate = "2026-12-11"),
            todo("todo_today", "draft_mix", "今天到期", dueDate = "2026-12-14"),
            todo("todo_yesterday", "draft_mix", "昨天到期", dueDate = "2026-12-13"),
            todo("todo_future", "draft_mix", "明天到期", dueDate = "2026-12-15"),
            todo("todo_suggested", "draft_mix", "還沒加入", dueDate = "2026-12-14", state = TodoState.TODO_STATE_SUGGESTED),
            todo("todo_done", "draft_mix", "已完成", dueDate = "2026-12-14", state = TodoState.TODO_STATE_DONE),
            todo("todo_dismissed", "draft_mix", "已移除", dueDate = "2026-12-14", state = TodoState.TODO_STATE_DISMISSED),
            todo("todo_no_due", "draft_mix", "沒有期限", dueDate = null),
            todo("todo_bad_due", "draft_mix", "期限讀不懂", dueDate = "看不出是哪一天"),
        )

        val home = withTimeout(10_000) { repository.home().first { it.dueTodos.isNotEmpty() } }

        assertEquals(
            "今天最前面，過期由近到遠；沒加入、完成、移除、未來與沒有期限的都不列",
            listOf("todo_today", "todo_yesterday", "todo_old"),
            home.dueTodos.map { it.todoId },
        )
    }

    @Test
    fun `只有時刻的待辦跟提醒用同一個時區換成日期`() = runBlocking {
        seedDraft(
            "draft_due_at",
            // 台北 12月14日 09:30，跟 DueReminder.dueDateOf 同一套換算。
            todo("todo_at_today", "draft_due_at", "今天早上九點半", dueAtMs = Instant.parse("2026-12-14T01:30:00Z").toEpochMilli()),
            // 台北 12月15日 08:30：明天，先不列。
            todo("todo_at_tomorrow", "draft_due_at", "明天早上八點半", dueAtMs = Instant.parse("2026-12-15T00:30:00Z").toEpochMilli()),
        )

        val home = withTimeout(10_000) { repository.home().first { it.dueTodos.isNotEmpty() } }

        assertEquals(listOf("todo_at_today"), home.dueTodos.map { it.todoId })
        assertEquals("2026-12-14", home.dueTodos.single().dueDate)
    }

    @Test
    fun `喚回時間還沒到的先不列時間到就出現`() = runBlocking {
        val wakeAt = clock.nowMs() + 30 * 60_000
        seedDraft(
            "draft_snoozed",
            todo(
                "todo_snoozed",
                "draft_snoozed",
                "今天到期但先收起來",
                dueDate = "2026-12-14",
                snoozedUntilMs = wakeAt,
            ),
        )

        val before = withTimeout(10_000) { repository.home().first { it.drafts.isNotEmpty() } }
        assertTrue("喚回時間還沒到不列：${before.dueTodos.map { it.todoId }}", before.dueTodos.isEmpty())

        clock.now = wakeAt + 1
        // 正式路徑是首頁的 30 秒心跳；這裡用同一份待辦的變動觸發下一次快照，時鐘是同一個。
        vault.saveTodo(vault.todo("todo_snoozed")!!)

        val after = withTimeout(10_000) { repository.home().first { it.dueTodos.isNotEmpty() } }
        assertEquals(listOf("todo_snoozed"), after.dueTodos.map { it.todoId })
    }

    @Test
    fun `草稿收進稍後到期的待辦照樣列出`() = runBlocking {
        seedDraft(
            "draft_snoozed",
            todo("todo_still_due", "draft_snoozed", "草稿收起來了但待辦還在", dueDate = "2026-12-14"),
        )
        repository.snoozeDraft("draft_snoozed")

        val home = withTimeout(10_000) { repository.home().first { it.snoozedDrafts.isNotEmpty() } }

        assertTrue("草稿本體收進稍後：${home.snoozedDrafts.map { it.draftId }}", home.drafts.isEmpty())
        assertEquals(listOf("todo_still_due"), home.dueTodos.map { it.todoId })
    }

    @Test
    fun `一筆待辦資料壞掉其他照常列出`() = runBlocking {
        seedDraft(
            "draft_broken",
            todo("todo_good_a", "draft_broken", "好的第一件", dueDate = "2026-12-14"),
            todo("todo_good_b", "draft_broken", "好的第二件", dueDate = "2026-12-13"),
        )
        vault.queries.insertTodoCard(
            todo_id = "todo_broken",
            draft_id = "draft_broken",
            state = TodoState.TODO_STATE_ADDED.name,
            snoozed_until = null,
            revision = 1,
            payload_json = "{ not a todo",
        )

        val home = withTimeout(10_000) { repository.home().first { it.dueTodos.isNotEmpty() } }

        assertEquals(
            "壞掉那一筆跳過，其他照常列出",
            listOf("todo_good_a", "todo_good_b"),
            home.dueTodos.map { it.todoId },
        )
    }

    @Test
    fun `開著跨過午夜今天的變成昨天新的一天出現`() = runBlocking {
        seedDraft(
            "draft_midnight",
            todo("todo_today", "draft_midnight", "今天到期", dueDate = "2026-12-14"),
            todo("todo_tomorrow", "draft_midnight", "明天到期", dueDate = "2026-12-15"),
        )

        val before = withTimeout(10_000) { repository.home().first { it.dueTodos.isNotEmpty() } }
        assertEquals(listOf("todo_today"), before.dueTodos.map { it.todoId })

        clock.now += 24 * 60 * 60_000L
        vault.saveTodo(vault.todo("todo_today")!!)

        val after = withTimeout(10_000) { repository.home().first { it.dueTodos.size == 2 } }
        assertEquals(
            "新的一天在最前，昨天到期退到後面",
            listOf("todo_tomorrow", "todo_today"),
            after.dueTodos.map { it.todoId },
        )
        assertEquals("2026-12-15", after.todayIso)
    }

    @Test
    fun `完成被拒絕時列留在首頁並標沒有送出`() = runBlocking {
        seedDraft(
            "draft_rejected",
            todo("todo_rejected", "draft_rejected", "完成沒送出", dueDate = "2026-12-14"),
        )
        vault.insertMutation(
            PendingMutation(
                clientMutationId = "cm_rejected",
                entityId = "todo_rejected",
                kind = MutationKind.TODO_ACTION,
                field = "state",
                baseRevision = 1,
                bodyJson = ProtoJson.write(TodoAction.newBuilder().setKind(TodoActionKind.TODO_ACTION_KIND_COMPLETE).build()),
                notBefore = clock.nowMs(),
                status = MutationStatus.REJECTED,
                attempts = 1,
                lastError = "conflict",
                preImageJson = ProtoJson.write(vault.todo("todo_rejected")!!),
                createdAt = clock.nowMs(),
            ),
        )

        val home = withTimeout(10_000) { repository.home().first { it.dueTodos.isNotEmpty() } }

        assertEquals(listOf("todo_rejected"), home.dueTodos.map { it.todoId })
        assertTrue("完成被拒那一列要看得到沒送出", home.dueTodos.single().notSent)
    }

    @Test
    fun `每一組只看得到自己帳號的待辦`() = runBlocking {
        val otherVault = Vault(testDatabase(), clock, { taipei })
        val otherRepository = buildRepository(otherVault, "ws_other")
        seedDraft(
            "draft_a",
            todo("todo_a", "draft_a", "甲的今天到期", dueDate = "2026-12-14"),
        )
        seedDraftIn(
            otherVault,
            "draft_b",
            todo("todo_b", "draft_b", "乙的今天到期", dueDate = "2026-12-14", workspaceId = "ws_other"),
            workspaceId = "ws_other",
        )

        val mine = withTimeout(10_000) { repository.home().first { it.dueTodos.isNotEmpty() } }
        val theirs = withTimeout(10_000) { otherRepository.home().first { it.dueTodos.isNotEmpty() } }

        assertEquals(listOf("todo_a"), mine.dueTodos.map { it.todoId })
        assertEquals(listOf("todo_b"), theirs.dueTodos.map { it.todoId })
    }

    // ---------------------------------------------------------------- 測試資料

    private fun buildRepository(vault: Vault, workspaceId: String): MissyRepository {
        val engine = FakeCloudApi()
        val editor = DraftEditor(vault, engine, clock, schedule = {})
        val auth = AuthRepository(
            api = engine,
            session = FakeSession(workspaceId),
            googleToken = { _, _ -> "id-token" },
            clientId = "client-id",
        )
        val temp = TestDatabaseDirs.newDir("home-due-")
        cleanup += { temp.deleteRecursively() }
        return MissyRepository(
            vault = vault,
            editor = editor,
            processor = ProcessingCoordinator(
                vault = vault,
                api = engine,
                uploader = SegmentUploader(engine) { emptyList() },
                clock = clock,
                timezone = { taipei.id },
                onDraftReady = {},
            ),
            clock = clock,
            appContext = context,
            connectivity = AlwaysOnline,
            workspaceId = workspaceId,
            deviceId = { "dev_test" },
            auth = auth,
            recovery = RecordingRecovery(temp, vault),
            scope = scope,
            zone = { taipei },
        )
    }

    private fun seedDraft(draftId: String, vararg todos: TodoCard) =
        seedDraftIn(vault, draftId, *todos, workspaceId = "ws_test")

    private fun seedDraftIn(vault: Vault, draftId: String, vararg todos: TodoCard, workspaceId: String) {
        val recordingId = "rec_$draftId"
        val now = clock.nowMs()
        vault.saveSession(
            Recording_session(
                recording_id = recordingId,
                workspace_id = workspaceId,
                device_id = "dev_test",
                meeting_id = "",
                brand_id = "",
                started_at = now - 60_000,
                ended_at = now,
                duration_ms = 60_000,
                segment_count = 1,
                consent_version = 3,
                audio_expires_at = now + 7L * 86_400_000,
                transcript_expires_at = now + 30L * 86_400_000,
                interrupted_at = null,
            ),
        )
        vault.saveDraft(
            Draft.newBuilder()
                .setWorkspaceId(workspaceId)
                .setDraftId(draftId)
                .setRecordingId(recordingId)
                .setRevision(1)
                .setSummary(com.toptomcruise.missy.v2.summary { conclusion = "這一場的結論" })
                .addAllTodos(todos.toList())
                .build(),
        )
    }

    private fun todo(
        todoId: String,
        draftId: String,
        text: String,
        dueDate: String? = null,
        state: TodoState = TodoState.TODO_STATE_ADDED,
        snoozedUntilMs: Long? = null,
        dueAtMs: Long? = null,
        workspaceId: String = "ws_test",
    ): TodoCard = todoCard {
        this.workspaceId = workspaceId
        this.todoId = todoId
        this.draftId = draftId
        this.text = text
        this.state = state
        revision = 1
        if (snoozedUntilMs != null) snoozedUntil = timestampFromEpochMillis(snoozedUntilMs)
        due = todoDue {
            this.state = TodoDueState.TODO_DUE_STATE_FIXED
            this.source = TodoDueSource.TODO_DUE_SOURCE_AGENT
            if (dueDate != null) this.dueDate = dueDate
            if (dueAtMs != null) dueAt = timestampFromEpochMillis(dueAtMs)
        }
    }

    private class FakeSession(private val workspaceId: String) : SessionAccess {
        private var current: SessionPair? = SessionPair("tok", workspaceId)
        override fun session(): SessionPair? = current
        override fun deviceId(): String = "dev_test"
        override fun save(session: SessionPair) {
            current = session
        }

        override fun clear() {
            current = null
        }
    }

    private object AlwaysOnline : NetworkMonitor {
        override val online: Flow<Boolean> = MutableStateFlow(true)
        override fun isOnlineNow(): Boolean = true
    }
}
