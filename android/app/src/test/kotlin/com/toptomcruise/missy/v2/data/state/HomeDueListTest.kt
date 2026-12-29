package com.toptomcruise.missy.v2.data.state

import com.toptomcruise.missy.v2.data.undo
import com.toptomcruise.missy.v2.data.todoAction
import android.Manifest
import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.Deal
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.TodoActionKind
import com.toptomcruise.missy.v2.TodoCard
import com.toptomcruise.missy.v2.TodoDueSource
import com.toptomcruise.missy.v2.TodoDueState
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.ReferenceCloud
import com.toptomcruise.missy.v2.data.account.TestDatabaseDirs
import com.toptomcruise.missy.v2.data.auth.AuthRepository
import com.toptomcruise.missy.v2.data.auth.SessionAccess
import com.toptomcruise.missy.v2.data.auth.SessionPair
import com.toptomcruise.missy.v2.data.db.Recording_session
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.domain.DueReminder
import com.toptomcruise.missy.v2.data.draft.DraftEditor
import com.toptomcruise.missy.v2.data.draft.MutationRoute
import com.toptomcruise.missy.v2.data.draft.OnlineTodoPhase
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.draft.LegacyWriteDrain
import com.toptomcruise.missy.v2.data.draft.LegacyWriteStatus
import com.toptomcruise.missy.v2.data.draft.UndoWindow
import com.toptomcruise.missy.v2.data.draft.timestampFromEpochMillis
import com.toptomcruise.missy.v2.data.net.ProtoJson
import com.toptomcruise.missy.v2.data.platform.NetworkMonitor
import com.toptomcruise.missy.v2.data.recording.RecorderState
import com.toptomcruise.missy.v2.data.recording.RecordingRecovery
import com.toptomcruise.missy.v2.data.recording.RecordingRuntime
import com.toptomcruise.missy.v2.data.testDatabase
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import com.toptomcruise.missy.v2.data.upload.SegmentUploader
import com.toptomcruise.missy.v2.todoCard
import com.toptomcruise.missy.v2.todoDue
import com.toptomcruise.missy.v2.ui.T1Presenter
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.ZoneId

/**
 * 「要列出的到期待辦」唯一來源的正式測試：
 * 只列已加入（今天或更早、喚回時間已到）或完成被拒停住的；草稿列不在、從未加入、移除／稍後被拒、
 * 改期限被拒但完成已送到的都不列。首頁與單件頁「還有 N 件今天到期」共用同一份。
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
    private lateinit var editor: DraftEditor
    private lateinit var sender: LegacyWriteDrain
    private lateinit var auth: AuthRepository
    private lateinit var repository: MissyRepository

    @Before
    fun setUp() {
        RecordingRuntime.reset()
        RecorderState.capturing = false
        vault = Vault(testDatabase(), clock, { taipei })
        api = FakeCloudApi()
        auth = AuthRepository(
            api = api,
            session = FakeSession("ws_test"),
            googleToken = { _, _ -> "id-token" },
            clientId = "client-id",
        )
        editor = DraftEditor(vault, api, clock, schedule = {})
        sender = LegacyWriteDrain(
            vault = vault,
            api = api,
            clock = clock,
            onReceipt = { mutation, receipt -> editor.applyReceipt(mutation, receipt) },
            onRejected = { mutation, revision -> editor.onMutationRejected(mutation, revision) },
        )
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
    fun `逾期最久的在前今天的在後其他狀態不列`() = runBlocking {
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
            "逾期最久的在最先，今天在最後；沒加入、完成、移除、未來與沒有期限的都不列",
            listOf("todo_old", "todo_yesterday", "todo_today"),
            home.dueTodos.map { it.todoId },
        )
    }

    @Test
    fun `同品牌兩個商機的待辦各自帶品牌與商機名稱`() = runBlocking {
        vault.saveDeal(deal("deal_pos", "brand_qinghe", "晴禾選品", "五店擴點"))
        vault.saveDeal(deal("deal_web", "brand_qinghe", "晴禾選品", "品牌官網改版"))
        seedDraft(
            "draft_same_brand",
            todo("todo_pos", "draft_same_brand", "整理 POS 欄位對照表", dueDate = "2026-12-14", dealId = "deal_pos"),
            todo("todo_web", "draft_same_brand", "確認官網改版報價", dueDate = "2026-12-14", dealId = "deal_web"),
        )

        val home = withTimeout(10_000) { repository.home().first { it.dueTodos.size == 2 } }
        val rows = home.dueTodos.associateBy { it.todoId }

        assertEquals("晴禾選品", rows.getValue("todo_pos").brandName)
        assertEquals("五店擴點", rows.getValue("todo_pos").dealName)
        assertEquals("晴禾選品", rows.getValue("todo_web").brandName)
        assertEquals("品牌官網改版", rows.getValue("todo_web").dealName)
    }

    @Test
    fun `兩個不同品牌的待辦各自顯示自己的品牌`() = runBlocking {
        vault.saveDeal(deal("deal_pos", "brand_qinghe", "晴禾選品", "五店擴點"))
        vault.saveDeal(deal("deal_anniv", "brand_shanwu", "山霧美業", "週年慶"))
        seedDraft(
            "draft_two_brands",
            todo("todo_qinghe", "draft_two_brands", "整理 POS 欄位對照表", dueDate = "2026-12-14", dealId = "deal_pos"),
            todo("todo_shanwu", "draft_two_brands", "寄出週年慶提案", dueDate = "2026-12-14", dealId = "deal_anniv"),
        )

        val home = withTimeout(10_000) { repository.home().first { it.dueTodos.size == 2 } }
        val rows = home.dueTodos.associateBy { it.todoId }

        assertEquals("晴禾選品", rows.getValue("todo_qinghe").brandName)
        assertEquals("五店擴點", rows.getValue("todo_qinghe").dealName)
        assertEquals("山霧美業", rows.getValue("todo_shanwu").brandName)
        assertEquals("週年慶", rows.getValue("todo_shanwu").dealName)
    }

    @Test
    fun `品牌商機改名與待辦改歸別處首頁跟著變`() = runBlocking {
        vault.saveDeal(deal("deal_a", "brand_a", "晴禾選品", "五店擴點"))
        vault.saveDeal(deal("deal_b", "brand_b", "山霧美業", "週年慶"))
        seedDraft(
            "draft_move",
            todo("todo_move", "draft_move", "整理 POS 欄位對照表", dueDate = "2026-12-14", dealId = "deal_a"),
        )
        val before = withTimeout(10_000) { repository.home().first { it.dueTodos.isNotEmpty() } }
        assertEquals("晴禾選品", before.dueTodos.single().brandName)
        assertEquals("五店擴點", before.dueTodos.single().dealName)

        vault.applyBrandRenameLocally("brand_a", "晴禾生活選品")
        val renamedBrand = withTimeout(10_000) {
            repository.home().first { it.dueTodos.singleOrNull()?.brandName == "晴禾生活選品" }
        }
        assertEquals("晴禾生活選品", renamedBrand.dueTodos.single().brandName)
        assertEquals("五店擴點", renamedBrand.dueTodos.single().dealName)

        val currentDeal = requireNotNull(vault.deal("deal_a"))
        vault.saveDeal(currentDeal.toBuilder().setShortName("五店擴點第二期").setRevision(2).build())
        val renamedDeal = withTimeout(10_000) {
            repository.home().first { it.dueTodos.singleOrNull()?.dealName == "五店擴點第二期" }
        }
        assertEquals("晴禾生活選品", renamedDeal.dueTodos.single().brandName)
        assertEquals("五店擴點第二期", renamedDeal.dueTodos.single().dealName)

        val currentTodo = requireNotNull(vault.todo("todo_move"))
        vault.saveTodo(currentTodo.toBuilder().setDealId("deal_b").setDealShortName("週年慶").build())
        val moved = withTimeout(10_000) {
            repository.home().first { it.dueTodos.singleOrNull()?.brandName == "山霧美業" }
        }
        assertEquals("山霧美業", moved.dueTodos.single().brandName)
        assertEquals("週年慶", moved.dueTodos.single().dealName)
    }

    @Test
    fun `草稿列不在的待辦不列首頁`() = runBlocking {
        seedDraft(
            "draft_here",
            todo("todo_here", "draft_here", "草稿還在的", dueDate = "2026-12-14"),
        )
        // 換帳號遺留或雲端收掉：todo_card 還在，但 draft 列已經不在。
        val orphan = todo("todo_orphan", "draft_missing", "草稿不在的", dueDate = "2026-12-14")
        vault.queries.insertTodoCard(
            todo_id = "todo_orphan",
            draft_id = "draft_missing",
            state = TodoState.TODO_STATE_ADDED.name,
            snoozed_until = null,
            revision = 1,
            payload_json = ProtoJson.write(orphan),
        )

        val home = withTimeout(10_000) { repository.home().first { it.dueTodos.isNotEmpty() } }

        assertEquals("草稿列不在的那一筆不列，其他的照列", listOf("todo_here"), home.dueTodos.map { it.todoId })
        assertNull("跟單件頁打不開同一個條件", repository.dueTarget("todo_orphan"))
    }

    @Test
    fun `只有時刻的待辦跟提醒用同一個時區換成日期`() = runBlocking {
        seedDraft(
            "draft_due_at",
            // 台北 12月14日 09:30，跟 DueReminder.dueDateOf 同一套換算。
            todo("todo_at_today", "draft_due_at", "今天早上九點半", dueAtMs = Instant.parse("2026-12-14T01:30:00Z").toEpochMilli()),
            // 台北 12月15日 08:30：明天，先不列。
            todo("todo_at_tomorrow", "draft_due_at", "明天早上八點半", dueAtMs = Instant.parse("2026-12-15T00:30:00Z").toEpochMilli()),
            // 台北 12月14日 00:30（UTC 還是 12月13日）：跨 UTC 午夜，仍是今天。
            todo("todo_at_midnight", "draft_due_at", "台北今天凌晨", dueAtMs = Instant.parse("2026-12-13T16:30:00Z").toEpochMilli()),
        )

        val home = withTimeout(10_000) { repository.home().first { it.dueTodos.isNotEmpty() } }

        assertEquals(listOf("todo_at_midnight", "todo_at_today"), home.dueTodos.map { it.todoId })
        assertTrue(home.dueTodos.all { it.dueDate == "2026-12-14" })
    }

    @Test
    fun `跨UTC午夜只有due_at的待辦用台北日期換算`() = runBlocking {
        // UTC 2026-12-13 17:00 = 台北 2026-12-14 01:00
        clock.now = Instant.parse("2026-12-13T17:00:00Z").toEpochMilli()
        val taipeiTodayAt = Instant.parse("2026-12-13T16:30:00Z").toEpochMilli() // 台北 12/14 00:30（UTC 仍是 12/13）
        val taipeiTomorrowAt = Instant.parse("2026-12-14T16:30:00Z").toEpochMilli() // 台北 12/15 00:30（UTC 是 12/14）
        val t1 = todo("todo_tz_today", "draft_tz", "台北今天凌晨", dueAtMs = taipeiTodayAt)
        val t2 = todo("todo_tz_tomorrow", "draft_tz", "台北明天凌晨", dueAtMs = taipeiTomorrowAt)
        seedDraft("draft_tz", t1, t2)

        assertEquals("2026-12-14", DueReminder.dueDateOf(t1, taipei).toString())
        assertEquals("2026-12-15", DueReminder.dueDateOf(t2, taipei).toString())

        val home = withTimeout(5_000) { repository.home().first { it.dueTodos.isNotEmpty() } }
        assertEquals("2026-12-14", home.todayIso)
        assertEquals(listOf("todo_tz_today"), home.dueTodos.map { it.todoId })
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
            "壞掉那一筆跳過，其他照常列出（逾期最久的在前）",
            listOf("todo_good_b", "todo_good_a"),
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
            "昨天到期變逾期在前，新的一天在最後",
            listOf("todo_today", "todo_tomorrow"),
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
        // 連網送出斷線：停在等重試，本機卡片不動、也不寫任何本機列。
        api.nextSendFailure = ApiException.network(java.io.IOException("斷線"))
        repository.completeTodo("todo_rejected")
        clock.now += UndoWindow.WINDOW_MS
        repository.flushOnlineTodoActions()

        assertEquals(
            "連網動作還沒被收下，本機仍是原本那張",
            TodoState.TODO_STATE_ADDED,
            vault.todo("todo_rejected")?.state,
        )
        assertEquals(
            "完成那一筆停在等重試",
            OnlineTodoPhase.FAILED,
            editor.onlineTodoAction("todo_rejected")?.phase,
        )
        assertTrue("連網動作不進本機", vault.legacyWrites().isEmpty())

        val home = withTimeout(10_000) { repository.home().first { it.dueTodos.isNotEmpty() } }

        assertEquals(listOf("todo_rejected"), home.dueTodos.map { it.todoId })
        // 連網動作被拒不寫本機：首頁那一列就是原本那張（沒送出的提示在卡片與單件頁上，
        // 由 HomeDueJourneyTest.完成被拒後首頁那一列標沒有送出點進去能再送一次 守）。
        assertFalse("回到原本那張就不標沒送出", home.dueTodos.single().notSent)
    }

    @Test
    fun `草稿頁從未加入的待辦移除稍後回覆被拒不列首頁`() = runBlocking {
        seedDraft(
            "draft_suggested",
            todo("todo_sug_remove", "draft_suggested", "未加入但移除被拒", dueDate = "2026-12-14", state = TodoState.TODO_STATE_SUGGESTED),
            todo("todo_sug_snooze", "draft_suggested", "未加入但稍後被拒", dueDate = "2026-12-14", state = TodoState.TODO_STATE_SUGGESTED),
            todo("todo_sug_reply", "draft_suggested", "未加入但回覆被拒", dueDate = "2026-12-14", state = TodoState.TODO_STATE_SUGGESTED),
        )
        // 三筆都被拒（斷線）：連網動作停在記憶體等重試，本機卡片不動。
        api.nextSendFailure = ApiException.network(java.io.IOException("斷線"))
        editor.todoAction("todo_sug_remove", TodoActionKind.TODO_ACTION_KIND_REMOVE)
        clock.now += UndoWindow.WINDOW_MS
        editor.flushOnlineTodoActions()
        api.nextSendFailure = ApiException.network(java.io.IOException("斷線"))
        editor.todoAction("todo_sug_snooze", TodoActionKind.TODO_ACTION_KIND_SNOOZE, snoozeUntilMs = clock.nowMs() + 3_600_000)
        clock.now += UndoWindow.WINDOW_MS
        editor.flushOnlineTodoActions()
        api.nextSendFailure = ApiException.network(java.io.IOException("斷線"))
        editor.todoAction("todo_sug_reply", TodoActionKind.TODO_ACTION_KIND_REPLY, replyText = "下週三")
        clock.now += UndoWindow.WINDOW_MS
        editor.flushOnlineTodoActions()

        assertEquals(OnlineTodoPhase.FAILED, editor.onlineTodoAction("todo_sug_remove")?.phase)
        assertEquals(OnlineTodoPhase.FAILED, editor.onlineTodoAction("todo_sug_snooze")?.phase)
        assertEquals(OnlineTodoPhase.FAILED, editor.onlineTodoAction("todo_sug_reply")?.phase)
        assertTrue("連網動作不進本機", vault.legacyWrites().isEmpty())

        val home = withTimeout(5_000) { repository.home().first { it.drafts.isNotEmpty() } }
        assertTrue(
            "從未加入（SUGGESTED）的待辦在草稿頁移除／稍後／回覆被拒，不該衝進首頁今天到期：實際=${home.dueTodos.map { it.todoId }}",
            home.dueTodos.isEmpty(),
        )
    }

    @Test
    fun `已完成並送到雲端的待辦殘留舊改期拒絕不列首頁`() = runBlocking {
        // 用 ReferenceCloud：REPLY("再看看") 回 400，COMPLETE 走 fallback 回 APPLIED 並把本機/preImage 推成 TODO_STATE_DONE。
        val refCloud = ReferenceCloud().apply {
            todoId = "todo_done_with_old_reply"
            todoState = TodoState.TODO_STATE_ADDED
            todoDueDate = "2026-12-14"
            todoRevision = 3
            replyDueDate = null
        }
        val refEditor = DraftEditor(vault, refCloud, clock, schedule = {})
        val refSender = LegacyWriteDrain(
            vault = vault,
            api = refCloud,
            clock = clock,
            onReceipt = { mutation, receipt -> refEditor.applyReceipt(mutation, receipt) },
            onRejected = { mutation, revision -> refEditor.onMutationRejected(mutation, revision) },
        )
        vault.saveDraft(refCloud.serverDraft())

        // t=0：連網回覆被雲端回 400 INVALID_INPUT，停在等重試（不寫本機）。
        refEditor.startOnlineTodoAction(
            "todo_done_with_old_reply",
            TodoActionKind.TODO_ACTION_KIND_REPLY,
            replyText = "再看看",
            onlineNow = true,
        )
        clock.now += UndoWindow.WINDOW_MS
        refEditor.flushOnlineTodoActions()
        assertEquals(
            OnlineTodoPhase.FAILED,
            refEditor.onlineTodoAction("todo_done_with_old_reply")?.phase,
        )
        // t=4s：完成送到雲端成功，雲端與本機都已是 TODO_STATE_DONE；被拒的那一筆回覆被完成蓋掉。
        refEditor.startOnlineTodoAction(
            "todo_done_with_old_reply",
            TodoActionKind.TODO_ACTION_KIND_COMPLETE,
            onlineNow = true,
        )
        clock.now += UndoWindow.WINDOW_MS
        refEditor.flushOnlineTodoActions()
        assertEquals(TodoState.TODO_STATE_DONE, vault.todo("todo_done_with_old_reply")?.state)
        assertNull("完成送達後不再留著被拒的回覆", refEditor.onlineTodoAction("todo_done_with_old_reply"))

        val home = withTimeout(5_000) { repository.home().first() }
        assertTrue(
            "已經送出並確認完成的待辦，不該因殘留舊改期拒絕被列回首頁今天到期：實際=${home.dueTodos}",
            home.dueTodos.none { it.todoId == "todo_done_with_old_reply" },
        )
    }

    @Test
    fun `改期限等待中照列完成四秒窗內先隱藏復原回來`() = runBlocking {
        seedDraft(
            "draft_wait",
            todo("todo_reply_wait", "draft_wait", "改期限等待中", dueDate = "2026-12-14"),
        )
        api.replyDue = { "2026-12-20" }
        editor.todoAction("todo_reply_wait", TodoActionKind.TODO_ACTION_KIND_REPLY, replyText = "下週三")
        val waiting = withTimeout(5_000) { repository.home().first { it.dueTodos.isNotEmpty() } }
        assertEquals(listOf("todo_reply_wait"), waiting.dueTodos.map { it.todoId })
        assertFalse("改期限等待中不該標沒送出", waiting.dueTodos.single().notSent)

        // 一次只有一筆在路上：回覆還在 4 秒窗內時，完成按不下去，畫面也不會動。
        assertNull("回覆還沒送出前不能再排完成", repository.completeTodo("todo_reply_wait"))
        assertEquals(
            listOf("todo_reply_wait"),
            withTimeout(5_000) { repository.home().first { it.dueTodos.isNotEmpty() } }.dueTodos.map { it.todoId },
        )

        // 4 秒窗過了、回覆送出成功後才能完成：4 秒窗內先從首頁隱藏，復原回來。
        clock.now += UndoWindow.WINDOW_MS
        repository.flushOnlineTodoActions()
        val completeId = requireNotNull(repository.completeTodo("todo_reply_wait"))
        val duringUndo = withTimeout(5_000) { repository.home().first { it.dueTodos.isEmpty() } }
        assertTrue(duringUndo.dueTodos.isEmpty())

        assertTrue(repository.undo(completeId))
        val afterUndo = withTimeout(5_000) { repository.home().first { it.dueTodos.isNotEmpty() } }
        assertEquals(listOf("todo_reply_wait"), afterUndo.dueTodos.map { it.todoId })
    }

    @Test
    fun `喚回時間未到的今天到期待辦首頁與單件頁還有N件件數一致`() = runBlocking {
        val wakeLater = clock.nowMs() + 30 * 60_000
        seedDraft(
            "draft_snooze_sync",
            todo("todo_open", "draft_snooze_sync", "今天要做的第一件", dueDate = "2026-12-14"),
            todo("todo_snoozed", "draft_snooze_sync", "今天但喚回時間未到", dueDate = "2026-12-14", snoozedUntilMs = wakeLater),
        )

        val homeBefore = withTimeout(5_000) { repository.home().first { it.dueTodos.isNotEmpty() } }
        assertEquals("首頁只列喚回時間已到的這 1 件", listOf("todo_open"), homeBefore.dueTodos.map { it.todoId })

        repository.completeTodo("todo_open")
        val homeAfter = withTimeout(5_000) { repository.home().first { it.dueTodos.isEmpty() } }
        val dueAfter = withTimeout(5_000) { repository.due("todo_open").first { it?.state == TodoState.TODO_STATE_DONE } }!!

        assertEquals(
            "首頁剩下 0 件今天到期，單件頁還有 N 件今天到期也不能把喚回時間未到的算進來（others=${dueAfter.othersDueToday}）",
            homeAfter.dueTodos.count { it.dueDate == homeAfter.todayIso },
            dueAfter.othersDueToday.size,
        )
    }

    @Test
    fun `完成被拒的今天到期待辦首頁與單件頁還有N件件數一致`() = runBlocking {
        seedDraft(
            "draft_rejected_sync",
            todo("todo_first", "draft_rejected_sync", "今天第一件", dueDate = "2026-12-14"),
            todo("todo_second_rejected", "draft_rejected_sync", "今天第二件完成被拒", dueDate = "2026-12-14"),
        )
        api.nextSendFailure = ApiException.network(java.io.IOException("斷線"))
        repository.completeTodo("todo_second_rejected")
        clock.now += UndoWindow.WINDOW_MS
        repository.flushOnlineTodoActions()
        assertEquals(
            OnlineTodoPhase.FAILED,
            editor.onlineTodoAction("todo_second_rejected")?.phase,
        )
        assertTrue(vault.legacyWrites().isEmpty())

        val homeBefore = withTimeout(5_000) { repository.home().first { it.dueTodos.size == 2 } }
        assertEquals(2, homeBefore.dueTodos.count { it.dueDate == homeBefore.todayIso })

        // 完成第一件後，首頁還留著 1 件今天到期（todo_second_rejected，沒送出）。
        api.conflictEveryThing = false
        repository.completeTodo("todo_first")
        val homeAfter = withTimeout(5_000) { repository.home().first { it.dueTodos.size == 1 } }
        val dueAfter = withTimeout(5_000) { repository.due("todo_first").first { it?.state == TodoState.TODO_STATE_DONE } }!!

        assertEquals(
            "首頁還留著 1 件今天到期（完成被拒），單件頁還有 N 件今天到期也要算 1 件（others=${dueAfter.othersDueToday}）",
            homeAfter.dueTodos.count { it.dueDate == homeAfter.todayIso },
            dueAfter.othersDueToday.size,
        )
        assertEquals(listOf("todo_second_rejected"), dueAfter.othersDueToday)
    }

    @Test
    fun `通知權限在別處被關掉與從設定開回來提示跟著更新`() {
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val presenterScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        try {
            val presenter = T1Presenter(repository, auth, context, presenterScope)
            assertFalse(presenter.ui.value.home.notificationDenied)

            // 權限在系統設定被關掉，回到前景 MainActivity.onResume() 呼叫 refreshNotificationPermission()
            shadowOf(context).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
            presenter.refreshNotificationPermission()
            assertTrue("權限在別處被關掉後，回前景要顯示通知沒開", presenter.ui.value.home.notificationDenied)

            // 從系統設定開好回來
            shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
            presenter.refreshNotificationPermission()
            assertFalse("從設定開好回來後，通知沒開要收掉", presenter.ui.value.home.notificationDenied)
        } finally {
            presenterScope.cancel()
        }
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
        val own = vault === this.vault
        val engine = if (own) api else FakeCloudApi()
        val repoEditor = if (own) editor else DraftEditor(vault, engine, clock, schedule = {})
        val repoAuth = if (own) {
            auth
        } else {
            AuthRepository(engine, FakeSession(workspaceId), { _, _ -> "id-token" }, "client-id")
        }
        val temp = TestDatabaseDirs.newDir("home-due-")
        cleanup += { temp.deleteRecursively() }
        return MissyRepository(
            vault = vault,
            editor = repoEditor,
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
            auth = repoAuth,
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

    private fun deal(dealId: String, brandId: String, brandName: String, shortName: String): Deal =
        Deal.newBuilder()
            .setWorkspaceId("ws_test")
            .setDealId(dealId)
            .setBrandId(brandId)
            .setBrandDisplayName(brandName)
            .setShortName(shortName)
            .setRevision(1)
            .build()

    private fun todo(
        todoId: String,
        draftId: String,
        text: String,
        dueDate: String? = null,
        state: TodoState = TodoState.TODO_STATE_ADDED,
        snoozedUntilMs: Long? = null,
        dueAtMs: Long? = null,
        workspaceId: String = "ws_test",
        dealId: String = "",
        dealShortName: String = "",
    ): TodoCard = todoCard {
        this.workspaceId = workspaceId
        this.todoId = todoId
        this.draftId = draftId
        this.text = text
        this.state = state
        this.dealId = dealId
        this.dealShortName = dealShortName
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
