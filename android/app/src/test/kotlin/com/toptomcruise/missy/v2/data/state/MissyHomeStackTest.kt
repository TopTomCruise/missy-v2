package com.toptomcruise.missy.v2.data.state

import com.toptomcruise.missy.v2.data.account.TestDatabaseDirs
import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.PendingAnswerKind
import com.toptomcruise.missy.v2.PendingStatus
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.domain.HomeDraftRules
import com.toptomcruise.missy.v2.data.domain.HomeRecordingRules
import com.toptomcruise.missy.v2.data.db.Recording_segment
import com.toptomcruise.missy.v2.data.db.Recording_session
import com.toptomcruise.missy.v2.data.auth.AuthRepository
import com.toptomcruise.missy.v2.data.auth.SessionAccess
import com.toptomcruise.missy.v2.data.auth.SessionPair
import com.toptomcruise.missy.v2.data.draft.DraftEditor
import com.toptomcruise.missy.v2.data.draft.MutationKind
import com.toptomcruise.missy.v2.data.draft.MutationStatus
import com.toptomcruise.missy.v2.data.draft.PendingMutation
import com.toptomcruise.missy.v2.data.draft.timestampFromEpochMillis
import com.toptomcruise.missy.v2.data.platform.NetworkMonitor
import com.toptomcruise.missy.v2.data.recording.RecorderState
import com.toptomcruise.missy.v2.data.recording.RecordingRecovery
import com.toptomcruise.missy.v2.data.recording.RecordingRuntime
import com.toptomcruise.missy.v2.data.recording.RecordingService
import com.toptomcruise.missy.v2.data.time.Clock
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import com.toptomcruise.missy.v2.data.upload.SegmentUploader
import com.toptomcruise.missy.v2.pendingQuestion
import com.toptomcruise.missy.v2.todoCard
import com.toptomcruise.missy.v2.ui.DraftTab
import com.toptomcruise.missy.v2.ui.SheetKind
import com.toptomcruise.missy.v2.ui.T1Presenter
import com.toptomcruise.missy.v2.ui.T1Screen
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 根因回歸：首頁資料不是「最新一份」的互斥 when。
 * 一份草稿、一場還在轉、一場正在錄，三個要同時出現在同一份 HomeUi。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class MissyHomeStackTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val clock = FixedClock(1_766_000_000_000L)
    private val failOnce = java.util.concurrent.atomic.AtomicBoolean(false)
    private val errors = java.util.concurrent.ConcurrentLinkedQueue<Throwable>()

    /** 指定故障注入：只讓第一次「未結束場次」查詢失敗一次，其餘照常。 */
    private val vault = run {
        Class.forName("org.sqlite.JDBC")
        val raw = app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver("jdbc:sqlite:")
        com.toptomcruise.missy.v2.data.db.MissyDatabase.Schema.create(raw).value
        val type = app.cash.sqldelight.db.SqlDriver::class.java
        val proxy = java.lang.reflect.Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, args ->
            if (method.name == "executeQuery" &&
                args?.any { it is String && it.contains("WHERE ended_at IS NULL") } == true &&
                failOnce.compareAndSet(true, false)) {
                throw android.database.sqlite.SQLiteException("one transient interrupted-session query failure")
            }
            method.invoke(raw, *(args ?: emptyArray()))
        } as app.cash.sqldelight.db.SqlDriver
        com.toptomcruise.missy.v2.data.db.Vault(
            com.toptomcruise.missy.v2.data.db.MissyDatabase(proxy),
            clock,
        )
    }

    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.Main.immediate + kotlinx.coroutines.CoroutineExceptionHandler { _, error ->
            errors.add(error)
        },
    )
    private lateinit var repository: MissyRepository
    private lateinit var api: FakeCloudApi
    private lateinit var editor: DraftEditor

    @Before
    fun setUp() {
        RecordingRuntime.reset()
        RecorderState.capturing = false
        api = FakeCloudApi()
        val auth = AuthRepository(
            api = api,
            session = FakeSession(),
            googleToken = { _, _ -> "id-token" },
            clientId = "client-id",
        )
        editor = DraftEditor(vault, api, clock, schedule = {})
        val temp = TestDatabaseDirs.newDir("home-stack-")
        repository = MissyRepository(
            vault = vault,
            editor = editor,
            processor = ProcessingCoordinator(
                vault = vault,
                api = api,
                uploader = SegmentUploader(api) { emptyList() },
                clock = clock,
                timezone = { "Asia/Taipei" },
                onDraftReady = {},
            ),
            clock = clock,
            appContext = context,
            connectivity = FakeNetwork(),
            workspaceId = "ws_test",
            deviceId = { "device_test" },
            auth = auth,
            recovery = RecordingRecovery(temp, vault),
            scope = scope,
        )
        cleanup += { temp.deleteRecursively() }
    }

    @After
    fun tearDown() {
        RecordingService.stop(context)
        RecordingRuntime.reset()
        RecorderState.capturing = false
        scope.cancel()
        cleanup.forEach { it() }
        cleanup.clear()
    }

    private val cleanup = mutableListOf<() -> Unit>()

    @Test
    fun draftProcessingAndRecordingAllAppearOnHomeTogether() = runBlocking {
        seedDraft(recordingId = "rec_draft", draftId = "draft_done_is_not_handled")
        seedProcessing(recordingId = "rec_processing")
        RecordingRuntime.begin("rec_live")
        RecordingRuntime.publish(live("rec_live"))
        RecorderState.capturing = true

        val home = withTimeout(10_000) { repository.home().first { it.drafts.isNotEmpty() } }

        assertEquals(listOf("draft_done_is_not_handled"), home.drafts.map { it.draftId })
        assertEquals(listOf("rec_processing"), home.processings.map { it.recordingId })
        assertEquals("rec_live", home.liveRecording?.recordingId)
        assertTrue("另一場還在轉，不能因此藏掉錄音", home.liveRecording != null)
    }

    @Test
    fun draftDoesNotBlockStartingAnotherRecording() = runBlocking {
        seedDraft(recordingId = "rec_draft", draftId = "draft_existing")
        val home = withTimeout(10_000) { repository.home().first { it.drafts.isNotEmpty() } }
        assertEquals(1, home.drafts.size)

        // 根因是畫面把「開始錄音」和草稿卡做成互斥；資料層本來就能再開一場。
        val recordingId = repository.startRecording()
        assertNotNull("已有草稿時仍要能開始第二場", recordingId)
        RecordingService.stop(context)
    }

    @Test
    fun snoozedDraftComesBackAfterTheClockPassesTheWakeTime() = runBlocking {
        seedDraft(recordingId = "rec_a", draftId = "draft_a")
        val initial = withTimeout(10_000) { repository.home().first { it.drafts.isNotEmpty() } }
        val wakeAt = HomeDraftRules.snoozeUntilMs(clock.nowMs())
        repository.snoozeDraft("draft_a")

        val snoozed = withTimeout(10_000) {
            repository.home().first { it.snoozedDrafts.isNotEmpty() }
        }
        assertEquals(emptyList<String>(), snoozed.drafts.map { it.draftId })
        assertEquals(listOf("draft_a"), snoozed.snoozedDrafts.map { it.draftId })
        assertNotNull("稍後只存本機設定", vault.setting(HomeDraftRules.snoozeKey("draft_a")))

        clock.now = wakeAt + 1
        val returned = withTimeout(10_000) {
            repository.home().first { home -> home.drafts.any { it.draftId == "draft_a" } }
        }
        assertEquals(listOf("draft_a"), returned.drafts.map { it.draftId })
        assertEquals(emptyList<String>(), returned.snoozedDrafts.map { it.draftId })
        assertEquals(null, vault.setting(HomeDraftRules.snoozeKey("draft_a")))
        assertTrue(initial.drafts.isNotEmpty())
    }

    @Test
    fun stoppedTodoKeepsTheHandledCardOnTheHomeList() = runBlocking {
        seedDraft(recordingId = "rec_stopped", draftId = "draft_stopped")
        vault.markDraftRead("draft_stopped", java.time.Instant.ofEpochMilli(clock.nowMs()).toString())
        vault.updatePending(
            vault.pendingCard("q_draft_stopped")!!
                .withStatus(PendingStatus.PENDING_STATUS_ANSWERED)
                .withRevision(2)
                .withAnswer("答了"),
        )
        val todo = vault.todo("t_draft_stopped") ?: error("缺少待辦")
        vault.saveTodo(todo.toBuilder().setState(TodoState.TODO_STATE_DISMISSED).build())
        // 本機看起來已處理完，但佇列還有一筆被拒絕的待辦修改：首頁要留著，才有地方重試或放棄。
        vault.insertMutation(
            PendingMutation(
                clientMutationId = "cm_stopped",
                entityId = "t_draft_stopped",
                kind = MutationKind.TODO_ACTION,
                field = "state",
                baseRevision = 0,
                bodyJson = "{}",
                notBefore = clock.nowMs(),
                status = MutationStatus.REJECTED,
                attempts = 1,
                lastError = "bad_request",
                preImageJson = "{}",
                createdAt = clock.nowMs(),
            ),
        )

        val home = withTimeout(10_000) {
            repository.home().first { home -> home.drafts.any { it.draftId == "draft_stopped" } }
        }
        assertEquals(listOf("draft_stopped"), home.drafts.map { it.draftId })
        assertEquals(1, home.drafts.single().todoOpen)
        assertEquals(emptyList<String>(), home.handledToday.map { it.draftId })
    }

    @Test
    fun snoozedTodoBringsTheHandledCardBackAtItsWakeTime() = runBlocking {
        seedDraft(recordingId = "rec_todo", draftId = "draft_todo")
        vault.markDraftRead("draft_todo", java.time.Instant.ofEpochMilli(clock.nowMs()).toString())
        vault.updatePending(
            vault.pendingCard("q_draft_todo")!!
                .withStatus(PendingStatus.PENDING_STATUS_ANSWERED)
                .withRevision(2)
                .withAnswer("你補的"),
        )
        val wakeAt = clock.nowMs() + 30 * 60_000
        val todo = vault.todo("t_draft_todo") ?: error("缺少待辦")
        vault.saveTodo(
            todo.toBuilder()
                .setState(TodoState.TODO_STATE_SNOOZED)
                .setSnoozedUntil(timestampFromEpochMillis(wakeAt))
                .build(),
        )

        val handled = withTimeout(10_000) {
            repository.home().first { it.handledToday.any { card -> card.draftId == "draft_todo" } }
        }
        assertEquals(emptyList<String>(), handled.drafts.map { it.draftId })

        clock.now = wakeAt + 1
        val returned = withTimeout(10_000) {
            repository.home().first { home -> home.drafts.any { it.draftId == "draft_todo" } }
        }
        assertEquals(listOf("draft_todo"), returned.drafts.map { it.draftId })
        assertEquals(emptyList<String>(), returned.handledToday.map { it.draftId })
    }

    private fun presenter() = T1Presenter(
        repository,
        AuthRepository(FakeCloudApi(), FakeSession(), { _, _ -> "id-token" }, "client-id"),
        context,
        scope,
    )

    private fun awaitReady(condition: () -> Boolean) {
        val main = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
        repeat(300) {
            main.idle()
            if (condition()) return
            Thread.sleep(10)
        }
        error("state did not arrive")
    }

    @Test
    fun receiptDetailUsesTheSameHandledRuleAsHome() {
        seedDraft("r", "a")
        vault.saveDraft(vault.draft("a").toBuilder().clearPending().clearTodos().build())
        val presenter = presenter()
        presenter.openDraftById("a")
        awaitReady { presenter.ui.value.home.handledToday.size == 1 && presenter.ui.value.draft != null }
        assertEquals(true, presenter.ui.value.draft!!.handled)
    }

    @Test
    fun refreshAfterReadKeepsLocalReadAt() = runBlocking {
        seedDraft("r", "a")
        val remote = vault.draft("a").toBuilder().clearPending().clearTodos().build()
        vault.saveDraft(remote)
        repository.markDraftRead("a")
        assertEquals(1, repository.home().first().handledToday.size)
        val api = FakeCloudApi().apply { draft = remote }
        DraftEditor(vault, api, clock, schedule = {}).refresh("a")
        assertEquals(1, repository.home().first().handledToday.size)
    }

    @Test
    fun expiredSnoozeDoesNotDuplicateOnTheSameHomeSubscription() {
        seedDraft("r", "a")
        val presenter = presenter()
        awaitReady { presenter.ui.value.home.drafts.size == 1 }
        presenter.snoozeDraft("a")
        awaitReady { presenter.ui.value.home.snoozedDrafts.size == 1 }
        clock.now = HomeDraftRules.snoozeUntilMs(clock.nowMs()) + 1
        presenter.refreshHome()
        awaitReady { presenter.ui.value.home.drafts.size == 1 }
        val home = presenter.ui.value.home
        assertEquals(listOf("a"), (home.drafts + home.snoozedDrafts).map { it.draftId })
    }

    @Test
    fun coldStartDoesNotStartANewRecordingOverAnInterruptedOne() {
        vault.saveSession(session("original", clock.nowMs() - 60_000, null))
        org.robolectric.Shadows.shadowOf(context).grantPermissions(android.Manifest.permission.RECORD_AUDIO)
        repository.acceptConsent()
        val presenter = presenter()
        awaitReady { presenter.ui.value.home.loaded }
        val initial = presenter.ui.value.home
        assertTrue(
            "signedIn=${initial.signedIn} recording=${initial.recording} mic=${initial.microphoneDenied}",
            initial.signedIn && initial.recording == null && !initial.microphoneDenied,
        )
        assertEquals("original", initial.interrupted?.recordingId)
        var requested = false
        presenter.requestNotifications = { requested = true }
        presenter.startRecording()
        awaitReady { presenter.ui.value.home.interrupted?.recordingId == "original" }
        if (presenter.ui.value.sheet?.kind == SheetKind.Storage) {
            presenter.startRecordingAnyway()
        }
        assertTrue(requested)
        presenter.finishNotificationPermission()
        assertEquals(null, org.robolectric.Shadows.shadowOf(context).nextStartedService?.action)
    }

    @Test
    fun badDraftReadDoesNotKillHomeOrHideTheRecordingSlot() {
        seedDraft("r", "a")
        seedDraft("s", "b")
        corruptDraftPayload("a")
        val errors = java.util.concurrent.ConcurrentLinkedQueue<Throwable>()
        val observed = CoroutineScope(
            scope.coroutineContext + kotlinx.coroutines.CoroutineExceptionHandler { _, error -> errors.add(error) },
        )
        val presenter = T1Presenter(
            repository,
            AuthRepository(FakeCloudApi(), FakeSession(), { _, _ -> "id-token" }, "client-id"),
            context,
            observed,
        )
        awaitReady { errors.isNotEmpty() || presenter.ui.value.home.loaded }
        assertTrue("首頁壞一份草稿也必須載入完成：${errors}", presenter.ui.value.home.loaded && errors.isEmpty())
        assertEquals(listOf("b"), presenter.ui.value.home.drafts.map { it.draftId })
        assertTrue(HomeRecordingRules.canStart(HomeRecordingRules.slot(
            loaded = true,
            signedIn = true,
            microphoneDenied = false,
            recording = presenter.ui.value.home.recording != null,
            interrupted = presenter.ui.value.home.interrupted != null,
        )))

        // 同一份資料修好後，首頁自己會回來，不用重開或手動 refresh。
        vault.saveDraft(
            Draft.newBuilder()
                .setWorkspaceId("ws_test")
                .setDraftId("a")
                .setRecordingId("r")
                .setRevision(1)
                .setSummary(com.toptomcruise.missy.v2.summary { conclusion = "修好的草稿" })
                .build(),
        )
        awaitReady { presenter.ui.value.home.drafts.map { it.draftId } == listOf("b", "a") }
        assertEquals(null, repository.unfinishedRecordingId())
    }

    @Test
    fun unreadableDraftFromNotificationStaysOnHomeWithoutMarkingItRead() {
        seedDraft("r", "a")
        corruptDraftPayload("a")
        val errors = java.util.concurrent.ConcurrentLinkedQueue<Throwable>()
        val observed = CoroutineScope(
            scope.coroutineContext + kotlinx.coroutines.CoroutineExceptionHandler { _, error -> errors.add(error) },
        )
        try {
            val presenter = T1Presenter(
                repository,
                AuthRepository(FakeCloudApi(), FakeSession(), { _, _ -> "id-token" }, "client-id"),
                context,
                observed,
            )
            awaitReady { presenter.ui.value.home.loaded }
            presenter.openDraftById("a", DraftTab.Summary)
            val main = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
            repeat(20) { main.idle(); Thread.sleep(10) }
            assertTrue("壞草稿不能丟未處理例外：$errors", errors.isEmpty())
            assertEquals(T1Screen.Home, presenter.ui.value.screen)
            assertEquals("這份草稿暫時打不開", presenter.ui.value.notice?.message)
            assertEquals(null, vault.draftRow("a")!!.read_at)
            assertEquals("{", vault.draftRow("a")!!.payload_json)
        } finally {
            observed.cancel()
        }
    }

    /** 整份草稿的 payload 換成讀不出來的內容；row 還在，測試修好後能回來。 */
    private fun corruptDraftPayload(draftId: String) {
        val row = vault.draftRow(draftId) ?: return
        vault.queries.insertDraft(
            draft_id = row.draft_id,
            workspace_id = row.workspace_id,
            recording_id = row.recording_id,
            revision = row.revision,
            state = row.state,
            read_at = row.read_at,
            summary_json = row.summary_json,
            framework_json = row.framework_json,
            evidence_json = row.evidence_json,
            transcript_meta_json = row.transcript_meta_json,
            items_json = row.items_json,
            brand_facts_json = row.brand_facts_json,
            payload_json = "{",
            fetched_at = row.fetched_at,
        )
    }

    @Test
    fun segmentStateChangesRefreshHomeWithoutWaitingForTheNextClockTick() {
        seedProcessing("r")
        val first = vault.segments("r").single().copy(state = ProcessingCoordinator.PHASE_LOCAL)
        vault.saveSegment(first)
        vault.saveSegment(first.copy(idx = 1, start_ms = first.end_ms, end_ms = first.end_ms * 2))
        vault.saveSegment(first.copy(idx = 2, start_ms = first.end_ms * 2, end_ms = first.end_ms * 3))
        val presenter = presenter()
        awaitReady { presenter.ui.value.home.processings.singleOrNull()?.segmentsTotal == 3 }

        val main = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
        repeat(100) { main.idle(); Thread.sleep(10) }
        vault.updateSegment("r", 0, ProcessingCoordinator.PHASE_FAILED, 3, "test", null, false)
        vault.replaceSegmentTranscript(
            "r",
            1,
            emptyList(),
            ProcessingCoordinator.PHASE_TRANSCRIBED,
            1,
            null,
            clock.nowMs(),
            false,
        )
        awaitReady { presenter.ui.value.home.processings.single().segmentsDone == 1 }
        assertEquals(
            listOf(
                ProcessingCoordinator.PHASE_FAILED,
                ProcessingCoordinator.PHASE_TRANSCRIBED,
                ProcessingCoordinator.PHASE_LOCAL,
            ),
            presenter.ui.value.home.processings.single().segmentStates,
        )
    }

    @Test
    fun homeBecomesLoadedAfterRefreshWhenTheStartupReadFailedOnce() {
        failOnce.set(true)
        val presenter = presenter()
        awaitReady { !failOnce.get() }
        assertTrue(repository.canStartNewRecording())
        presenter.refreshHome()
        awaitReady { presenter.ui.value.home.loaded }
        assertTrue("冷啟動失敗要能原地恢復：$errors", errors.isEmpty())

        org.robolectric.Shadows.shadowOf(context).grantPermissions(android.Manifest.permission.RECORD_AUDIO)
        repository.acceptConsent()
        presenter.startRecording()
        if (presenter.ui.value.sheet?.kind == SheetKind.Storage) presenter.startRecordingAnyway()
        assertEquals(
            RecordingService.ACTION_START,
            org.robolectric.Shadows.shadowOf(context).nextStartedService?.action,
        )
    }

    @Test
    fun todoWakesDuringOpenDetailUpdatesDetailAndHomeTogether() {
        seedDraft("r", "a")
        vault.updatePending(vault.pendingCard("q_a")!!.withStatus(PendingStatus.PENDING_STATUS_ANSWERED).withRevision(2).withAnswer("ok"))
        val wake = clock.nowMs() + 60_000
        vault.saveTodo(
            vault.todo("t_a")!!.toBuilder()
                .setState(TodoState.TODO_STATE_SNOOZED)
                .setSnoozedUntil(timestampFromEpochMillis(wake))
                .build(),
        )
        val presenter = presenter()
        presenter.openDraftById("a")
        awaitReady { presenter.ui.value.home.handledToday.size == 1 && presenter.ui.value.draft?.handled == true }

        val main = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
        repeat(50) { main.idle(); Thread.sleep(10) }
        clock.now = wake + 1
        Thread.sleep(31_000) // 首頁與詳情共用的 30 秒心跳
        awaitReady { presenter.ui.value.home.drafts.singleOrNull()?.todoOpen == 1 }
        repeat(50) { main.idle(); Thread.sleep(10) }
        assertEquals(false, presenter.ui.value.draft!!.handled)
        assertEquals(1, presenter.ui.value.draft!!.todos.size)
    }

    @Test
    fun fiftyDraftHomeSnapshotTiming() = runBlocking {
        repeat(50) { index ->
            seedDraft(
                recordingId = "rec_perf_$index",
                draftId = "draft_perf_$index",
                startedAt = clock.nowMs() - index * 60_000L,
            )
        }
        val started = System.nanoTime()
        val home = withTimeout(30_000) { repository.home().first { it.drafts.size == 50 } }
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        println("PERF homeSnapshot50=${elapsedMs}ms thread=JUnit (home() flowOn Dispatchers.IO)")
        assertEquals(50, home.drafts.size)
    }

    @Test
    fun twoDraftsAreBothProjectedNewestFirst() = runBlocking {
        seedDraft(recordingId = "rec_old", draftId = "draft_old", startedAt = clock.nowMs() - 2 * 60 * 60_000)
        seedDraft(recordingId = "rec_new", draftId = "draft_new", startedAt = clock.nowMs() - 60_000)

        val home = withTimeout(10_000) {
            repository.home().first { it.drafts.size == 2 }
        }
        assertEquals(listOf("draft_new", "draft_old"), home.drafts.map { it.draftId })
    }

    @Test
    fun undoWithinHeldRefreshPullsWithoutReopeningTheDraft() = runBlocking {
        val draftId = "draft_undo_mark"
        seedDraft("rec_undo_mark", draftId)
        val pendingId = "q_$draftId"
        vault.updatePending(
            vault.pendingCard(pendingId)!!
                .withStatus(PendingStatus.PENDING_STATUS_ANSWERED)
                .withRevision(2)
                .withAnswer("A"),
        )
        api.draft = vault.draft(draftId).toBuilder()
            .setPending(
                0,
                vault.pendingCard(pendingId)!!.question.toBuilder()
                    .setStatus(PendingStatus.PENDING_STATUS_NOT_DISCUSSED)
                    .setRevision(3),
            )
            .build()
        val id = editor.answerPending(pendingId, PendingAnswerKind.PENDING_ANSWER_KIND_NEVER_ASK_AGAIN, "")!!
        editor.refresh(draftId)
        assertTrue("4 秒窗內補拉被擋下時要留記號", editor.needsRefresh(draftId))

        assertTrue(repository.undo(id))
        withTimeout(5_000) {
            while (vault.setting("draft_needs_refresh:$draftId") != null) delay(10)
        }
        assertEquals(PendingStatus.PENDING_STATUS_NOT_DISCUSSED.name, vault.pendingRow(pendingId)!!.status)
        assertEquals(3L, vault.pendingRow(pendingId)!!.revision)
    }

    private fun seedDraft(recordingId: String, draftId: String, startedAt: Long = clock.nowMs() - 60_000) {
        vault.saveSession(session(recordingId, startedAt, endedAt = startedAt + 60_000))
        vault.saveDraft(
            Draft.newBuilder()
                .setWorkspaceId("ws_test")
                .setDraftId(draftId)
                .setRecordingId(recordingId)
                .setRevision(1)
                .setSummary(com.toptomcruise.missy.v2.summary { conclusion = "這一場的結論" })
                .addPending(
                    pendingQuestion {
                        pendingId = "q_$draftId"
                        this.draftId = draftId
                        workspaceId = "ws_test"
                        questionKey = "budget"
                        status = PendingStatus.PENDING_STATUS_OPEN
                        revision = 1
                    },
                )
                .addTodos(
                    todoCard {
                        todoId = "t_$draftId"
                        this.draftId = draftId
                        workspaceId = "ws_test"
                        text = "整理欄位對照表"
                        state = TodoState.TODO_STATE_SUGGESTED
                        revision = 1
                    },
                )
                .build(),
        )
    }

    private fun seedProcessing(recordingId: String) {
        val startedAt = clock.nowMs() - 40 * 60_000
        vault.saveSession(session(recordingId, startedAt, endedAt = startedAt + 30 * 60_000))
        vault.saveSegment(
            Recording_segment(
                recording_id = recordingId,
                idx = 0,
                start_ms = 0,
                end_ms = 30 * 60_000,
                file_path = "/tmp/segment.wav",
                local_digest = "digest",
                state = "UPLOADED",
                attempts = 1,
                failure = null,
                transcribed_at = null,
                audio_removed = 0,
            ),
        )
        vault.putProcessing(recordingId, "UPLOADING", "")
    }

    private fun session(recordingId: String, startedAt: Long, endedAt: Long?) = Recording_session(
        recording_id = recordingId,
        workspace_id = "ws_test",
        device_id = "device_test",
        meeting_id = "",
        brand_id = "",
        started_at = startedAt,
        ended_at = endedAt,
        duration_ms = (endedAt ?: startedAt) - startedAt,
        segment_count = 1,
        consent_version = 3,
        audio_expires_at = startedAt + 7L * 24 * 60 * 60_000,
        transcript_expires_at = startedAt + 30L * 24 * 60 * 60_000,
        interrupted_at = null,
    )

    private fun live(recordingId: String) = RecordingRuntime.Live(
        recordingId = recordingId,
        workspaceId = "ws_test",
        startedAtMs = clock.nowMs() - 12 * 60_000,
        elapsedMs = 12 * 60_000,
        segmentsSaved = 2,
        silencedSinceMs = null,
        levels = listOf(0.2f, 0.6f),
        autoStopAtMs = clock.nowMs() + 60 * 60_000,
    )

    private class FakeNetwork : NetworkMonitor {
        private val state = MutableStateFlow(true)
        override val online: Flow<Boolean> = state
        override fun isOnlineNow(): Boolean = state.value
    }

    private class FakeSession : SessionAccess {
        var saved: SessionPair? = SessionPair(token = "token", workspaceId = "ws_test")

        override fun session(): SessionPair? = saved
        override fun deviceId(): String = "device_test"
        override fun save(session: SessionPair) {
            saved = session
        }

        override fun clear() {
            saved = null
        }
    }
}
