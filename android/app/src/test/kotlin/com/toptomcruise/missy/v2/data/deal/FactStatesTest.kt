package com.toptomcruise.missy.v2.data.deal

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.BrandFact
import com.toptomcruise.missy.v2.BrandFactSource
import com.toptomcruise.missy.v2.BrandFactSourceKind
import com.toptomcruise.missy.v2.BrandFactState
import com.toptomcruise.missy.v2.Deal
import com.toptomcruise.missy.v2.DealSnapshot
import com.toptomcruise.missy.v2.DraftAssignmentStatus
import com.toptomcruise.missy.v2.Letter
import com.toptomcruise.missy.v2.LetterChannel
import com.toptomcruise.missy.v2.PendingQuestion
import com.toptomcruise.missy.v2.PendingStatus
import com.toptomcruise.missy.v2.TodoCard
import com.toptomcruise.missy.v2.TodoDue
import com.toptomcruise.missy.v2.TodoDueState
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.account.TestDatabaseDirs
import com.toptomcruise.missy.v2.data.auth.AuthRepository
import com.toptomcruise.missy.v2.data.auth.SessionAccess
import com.toptomcruise.missy.v2.data.auth.SessionPair
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.draft.ClientIds
import com.toptomcruise.missy.v2.data.draft.DraftEditor
import com.toptomcruise.missy.v2.data.draft.LetterActionKind
import com.toptomcruise.missy.v2.data.draft.PendingCard
import com.toptomcruise.missy.v2.data.draft.LegacyWriteDrain
import com.toptomcruise.missy.v2.data.draft.UndoWindow
import com.toptomcruise.missy.v2.data.draft.timestampFromEpochMillis
import com.toptomcruise.missy.v2.data.draft.toEpochMs
import com.toptomcruise.missy.v2.laterUntilOrNull
import com.toptomcruise.missy.v2.confirmedAtOrNull
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.platform.NetworkMonitor
import com.toptomcruise.missy.v2.data.recording.RecorderState
import com.toptomcruise.missy.v2.data.recording.RecordingRecovery
import com.toptomcruise.missy.v2.data.recording.RecordingRuntime
import com.toptomcruise.missy.v2.data.state.BrandPageUi
import com.toptomcruise.missy.v2.data.state.DealFactState
import com.toptomcruise.missy.v2.data.state.DealFactUi
import com.toptomcruise.missy.v2.data.state.MissyRepository
import com.toptomcruise.missy.v2.data.state.assertAvailabilityMatchesStart
import com.toptomcruise.missy.v2.data.testDatabase
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import com.toptomcruise.missy.v2.data.upload.SegmentUploader
import com.toptomcruise.missy.v2.ui.DealFakeCloud
import com.toptomcruise.missy.v2.ui.dealLabelDraft
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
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
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.ZoneId

/**
 * 票 #58：案情事實分「已確認」與「客戶希望」。
 *
 * 從 [MissyRepository] 的對外介面驗，雲端用 [DealFakeCloud] 替身（照真雲端的規則：以最後要的狀態判斷、
 * 同一個 client_mutation_id 只生效一次）。四秒復原窗只在記憶體、資料庫在回執回來之前不動；
 * 稍後只延後提問，事實一直留在案情裡；舊資料缺 state 一律當已確認。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class FactStatesTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val taipei = ZoneId.of("Asia/Taipei")
    private val clock = FixedClock(Instant.parse("2026-12-14T00:00:00Z").toEpochMilli()) // 台北 12月14日 08:00
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val network = FakeNetwork()
    private val cleanup = mutableListOf<() -> Unit>()
    private var idCounter = 0

    private lateinit var vault: Vault
    private lateinit var api: DealFakeCloud
    private lateinit var notices: MutableSharedFlow<String>
    private lateinit var deals: DealCoordinator
    private lateinit var repository: MissyRepository

    private val brandId = "brand_qinghe"
    private val brandName = "晴禾選品"
    private val dealId = "deal_wudian"
    private val draftId = "draft_mon"
    private val factId = "bfact_hope_1"

    @Before
    fun setUp() {
        RecordingRuntime.reset()
        RecorderState.capturing = false
        vault = Vault(testDatabase(), clock, { taipei })
        api = DealFakeCloud()
        notices = MutableSharedFlow(extraBufferCapacity = 8)
        deals = DealCoordinator(
            vault = vault,
            api = api,
            clock = clock,
            zone = { taipei },
            scheduleFlush = { },
            ids = ClientIds { "cm_fact_${++idCounter}" },
            onNotice = { notices.tryEmit(it) },
        )
        val editor = DraftEditor(
            vault = vault,
            api = api,
            clock = clock,
            schedule = {},
            assignmentInFlight = { deals.hasAssignmentInFlight(it) },
            assignmentWaitingRetry = { deals.hasAssignmentWaitingRetry(it) },
        )
        val sender = LegacyWriteDrain(
            vault = vault,
            api = api,
            clock = clock,
            onReceipt = { mutation, receipt -> editor.applyReceipt(mutation, receipt) },
            onRejected = { mutation, revision -> editor.onMutationRejected(mutation, revision) },
            onDealReceipt = { mutation, result -> deals.applyReceipt(mutation, result) },
            onDealConflict = { mutation, result -> deals.onConflict(mutation, result) },
            onDealRejected = { mutation, revision -> deals.onRejected(mutation, revision) },
        )
        val temp = TestDatabaseDirs.newDir("fact-states-")
        cleanup += { temp.deleteRecursively() }
        val auth = AuthRepository(
            api = FakeCloudApi(),
            session = FakeSession(SessionPair("tok", "ws_test")),
            googleToken = { _, _ -> "id-token" },
            clientId = "client-id",
        )
        repository = MissyRepository(
            vault = vault,
            editor = editor,
            processor = ProcessingCoordinator(
                vault = vault,
                api = api,
                uploader = SegmentUploader(api) { emptyList() },
                clock = clock,
                timezone = { taipei.id },
                onDraftReady = {},
            ),
            clock = clock,
            appContext = context,
            connectivity = network,
            workspaceId = "ws_test",
            deviceId = { "dev_test" },
            auth = auth,
            recovery = RecordingRecovery(temp, vault),
            scope = scope,
            zone = { taipei },
            deals = deals,
            dealNoticesFlow = notices,
        )
    }

    @After
    fun tearDown() {
        scope.cancel()
        cleanup.forEach { it() }
        cleanup.clear()
        RecordingRuntime.reset()
        RecorderState.capturing = false
    }

    // ---------------------------------------------------------------- 情境 1：希望卡帶著來源進案情

    @Test
    fun `hope fact enters deal with source and asks now`() {
        seedDeal(listOf(hopeFact()))

        val facts = awaitFacts()
        assertEquals(1, facts.size)
        val fact = facts.single()
        assertEquals(DealFactState.CUSTOMER_HOPE, fact.state)
        assertEquals("客戶希望五店", fact.text)
        assertEquals(draftId, fact.source?.draftId)
        assertEquals("先開五店，六月再看第六家", fact.source?.quote)
        assertTrue("希望卡現在就要問", fact.asksNow)
        assertEquals(FactActionAvailability(promote = true, snooze = true), repository.factActions(factId))
    }

    // ---------------------------------------------------------------- 情境 2：改成已確認（4 秒後才送）

    @Test
    fun `promote shows confirmed immediately and only sends after undo window`() {
        seedDeal(listOf(hopeFact()))
        awaitFacts()

        val clientMutationId = repository.startFactAction(factId, FactActionKind.PROMOTE)
        assertNotNull(clientMutationId)

        // 復原窗內：畫面已改，資料庫與雲端都沒動。
        assertEquals(DealFactState.CONFIRMED, awaitFacts().single().state)
        assertTrue(api.factCalls.isEmpty())
        assertEquals(BrandFactState.BRAND_FACT_STATE_CUSTOMER_HOPE, storedFact().state)

        clock.now += UndoWindow.WINDOW_MS + 1
        val nextDue = runBlocking { repository.flushOnlineFactActions() }
        assertNull("這一筆已完成，沒有下一次", nextDue)

        assertEquals(1, api.factCalls.size)
        assertEquals(clientMutationId, api.factCalls.single().clientMutationId)
        assertEquals(1L, api.factCalls.single().baseRevision)
        assertEquals(listOf(clientMutationId), api.appliedFacts)

        val stored = storedFact()
        assertEquals(BrandFactState.BRAND_FACT_STATE_CONFIRMED, stored.state)
        assertEquals(2L, stored.revision)
        assertEquals(1_767_000_000_000L, stored.confirmedAtOrNull?.toEpochMs())

        val fact = awaitFacts().single()
        assertEquals(DealFactState.CONFIRMED, fact.state)
        assertFalse("已確認就不用再問", fact.asksNow)
        assertEquals(FactActionAvailability.None, repository.factActions(factId))
        assertFalse(repository.hasPendingFactAction(factId))

        // 再送一次也不會多送。
        runBlocking { repository.flushOnlineFactActions() }
        assertEquals(1, api.factCalls.size)
    }

    // ---------------------------------------------------------------- 情境 3：4 秒內復原，什麼都沒發生

    @Test
    fun `undo within window sends nothing`() {
        seedDeal(listOf(hopeFact()))
        awaitFacts()

        val clientMutationId = repository.startFactAction(factId, FactActionKind.PROMOTE)!!
        assertTrue(repository.undoFactAction(clientMutationId))
        clock.now += UndoWindow.WINDOW_MS + 1
        runBlocking { repository.flushOnlineFactActions() }

        assertTrue(api.factCalls.isEmpty())
        assertTrue(api.appliedFacts.isEmpty())
        val stored = storedFact()
        assertEquals(BrandFactState.BRAND_FACT_STATE_CUSTOMER_HOPE, stored.state)
        assertEquals(1L, stored.revision)
        assertEquals(DealFactState.CUSTOMER_HOPE, awaitFacts().single().state)
        assertFalse(repository.hasOnlineFactAction(clientMutationId))
    }

    // ---------------------------------------------------------------- 情境 4：按了兩次／別台已經改好

    @Test
    fun `promote-idempotent-by-state`() {
        seedDeal(listOf(hopeFact()))
        // 另一台手機先把這一筆改成已確認（版號 3），這一台還是舊的 1／希望。
        api.advanceFactExternally(
            hopeFact().toBuilder()
                .setState(BrandFactState.BRAND_FACT_STATE_CONFIRMED)
                .setConfirmedAt(timestampFromEpochMillis(1_767_000_000_000))
                .setRevision(3)
                .build(),
        )
        repository.startFactAction(factId, FactActionKind.PROMOTE)
        clock.now += UndoWindow.WINDOW_MS + 1
        runBlocking { repository.flushOnlineFactActions() }

        // 雲端已經到了：收下、什麼都不改，版號與確認時間都維持別台寫的那一份。
        assertEquals(1, api.factCalls.size)
        // 送出的 base 還是這一台的舊版（1）：版號不是判斷條件，最後要的狀態才是。
        assertEquals(1L, api.factCalls.single().baseRevision)
        assertTrue("沒有真的改到東西就不算生效", api.appliedFacts.isEmpty())
        assertEquals(DealFactState.CONFIRMED, awaitFacts().single().state)
        assertEquals(3L, storedFact().revision)

        // 已經確認的卡片不再亮，也不會再送。
        assertEquals(FactActionAvailability.None, repository.factActions(factId))
        assertNull(repository.startFactAction(factId, FactActionKind.SNOOZE, laterUntilMs = nextMorning()))
        clock.now += UndoWindow.WINDOW_MS + 1
        runBlocking { repository.flushOnlineFactActions() }
        assertEquals("已確認的事實，稍後不算改動、也不用送", 1, api.factCalls.size)
    }

    // ---------------------------------------------------------------- 情境 5：稍後只延後提問

    @Test
    fun `snooze keeps fact listed and only defers the question`() {
        seedDeal(listOf(hopeFact()))
        awaitFacts()
        val until = nextMorning()

        repository.startFactAction(factId, FactActionKind.SNOOZE, laterUntilMs = until)
        // 復原窗內畫面就以稍後時間顯示，事實還在、層級還是希望。
        val pending = awaitFacts().single()
        assertEquals(DealFactState.CUSTOMER_HOPE, pending.state)
        assertEquals(until, pending.laterUntilMs)
        assertFalse(pending.asksNow)

        clock.now += UndoWindow.WINDOW_MS + 1
        runBlocking { repository.flushOnlineFactActions() }

        assertEquals(1, api.factCalls.size)
        val stored = storedFact()
        assertEquals(BrandFactState.BRAND_FACT_STATE_CUSTOMER_HOPE, stored.state)
        assertEquals(until, stored.laterUntilOrNull?.toEpochMs())
        assertEquals(2L, stored.revision)

        // 到期前：列出來但不問（兩個動作都不亮）。
        val before = awaitFacts().single()
        assertEquals(DealFactState.CUSTOMER_HOPE, before.state)
        assertEquals(until, before.laterUntilMs)
        assertFalse(before.asksNow)
        assertEquals(FactActionAvailability.None, repository.factActions(factId))
        assertNull(repository.startFactAction(factId, FactActionKind.PROMOTE))

        // 到期後（台北隔天 09:00）：列出來而且要問。
        clock.now = until
        val after = awaitFacts().single()
        assertTrue("到點就要再問一次", after.asksNow)
        assertEquals(FactActionAvailability(promote = true, snooze = true), repository.factActions(factId))
    }

    // ---------------------------------------------------------------- 情境 6：舊資料缺 state 當已確認

    @Test
    fun `old fact without state defaults to confirmed`() {
        // 升級前的列：沒有 state、沒有 revision、沒有來源。
        seedDeal(
            listOf(
                BrandFact.newBuilder()
                    .setWorkspaceId("ws_test")
                    .setBrandId(brandId)
                    .setBrandFactId(factId)
                    .setDealId(dealId)
                    .setText("客戶希望五店")
                    .setCreatedAt(timestampFromEpochMillis(1))
                    .build(),
            ),
        )

        val fact = awaitFacts().single()
        assertEquals(DealFactState.CONFIRMED, fact.state)
        assertFalse(fact.asksNow)
        assertEquals(FactActionAvailability.None, repository.factActions(factId))
        assertNull(repository.startFactAction(factId, FactActionKind.PROMOTE))
    }

    // ---------------------------------------------------------------- 情境 7：沒網路就不收

    @Test
    fun `offline does not take the action`() {
        seedDeal(listOf(hopeFact()))
        awaitFacts()
        network.setOnline(false)
        assertEquals(FactActionAvailability.None, repository.factActions(factId))
        assertNull(repository.startFactAction(factId, FactActionKind.PROMOTE))
        assertNull(repository.startFactAction(factId, FactActionKind.SNOOZE, laterUntilMs = nextMorning()))

        network.setOnline(true)
        assertEquals(FactActionAvailability(promote = true, snooze = true), repository.factActions(factId))
    }

    // ---------------------------------------------------------------- 情境 8：斷線重試同一個 id

    @Test
    fun `retry uses same client mutation id and applies once`() {
        seedDeal(listOf(hopeFact()))
        awaitFacts()
        api.factFailures += ApiException("upstream_unavailable", 503, "忙碌中")
        api.factFailures += ApiException("upstream_unavailable", 503, "忙碌中")

        val clientMutationId = repository.startFactAction(factId, FactActionKind.PROMOTE)!!
        clock.now += UndoWindow.WINDOW_MS + 1
        runBlocking { repository.flushOnlineFactActions() }

        assertEquals(FactRetry.STILL_FAILED, runBlocking { repository.retryFactAction(clientMutationId) })
        assertEquals(2, api.factCalls.size)
        assertEquals(clientMutationId, api.factCalls.last().clientMutationId)

        assertEquals(FactRetry.APPLIED, runBlocking { repository.retryFactAction(clientMutationId) })
        assertEquals(3, api.factCalls.size)
        assertEquals(clientMutationId, api.factCalls.last().clientMutationId)
        assertEquals(listOf(clientMutationId), api.appliedFacts)
        assertEquals(BrandFactState.BRAND_FACT_STATE_CONFIRMED, storedFact().state)
        assertEquals(2L, storedFact().revision)
        assertFalse(repository.hasPendingFactAction(factId))
    }

    // ---------------------------------------------------------------- 情境 9：真的要改但 base 過時

    @Test
    fun `stale base conflicts only when a change is needed`() {
        seedDeal(listOf(hopeFact()))
        // 另一台手機先改了這一筆（還是希望，但版號 2）；這一台的快照還停在 1。
        api.advanceFactExternally(hopeFact().toBuilder().setText("客戶希望五店（暫訂）").setRevision(2).build())
        assertEquals(1L, storedFact().revision)

        repository.startFactAction(factId, FactActionKind.PROMOTE)
        clock.now += UndoWindow.WINDOW_MS + 1
        runBlocking { repository.flushOnlineFactActions() }

        assertEquals(1, api.factCalls.size)
        assertEquals(1L, api.factCalls.single().baseRevision)
        assertTrue(api.appliedFacts.isEmpty())
        // 被拒：本機停在那裡等處理，補拉後以雲端為準（版號 2、還是希望）。
        assertEquals(2L, storedFact().revision)
        assertEquals(DealFactState.CUSTOMER_HOPE, awaitFacts().single().state)

        // 放棄那一筆後（資料本來就沒改），用新的 base 再按一次就過。
        val failed = repository.factActions(factId)
        assertEquals(FactActionAvailability.None, failed)
        repository.discardFactAction(deals.onlineFactAction(factId)!!.clientMutationId)
        assertEquals(FactActionAvailability(promote = true, snooze = true), repository.factActions(factId))

        repository.startFactAction(factId, FactActionKind.PROMOTE)
        clock.now += UndoWindow.WINDOW_MS + 1
        runBlocking { repository.flushOnlineFactActions() }
        assertEquals(2, api.factCalls.size)
        assertEquals(2L, api.factCalls.last().baseRevision)
        assertEquals(3L, storedFact().revision)
        assertEquals(BrandFactState.BRAND_FACT_STATE_CONFIRMED, storedFact().state)
    }

    // ---------------------------------------------------------------- 通則：亮著 ⇔ 按下去會收下

    @Test
    fun `availability matches start for every seeded state`() {
        seedDeal(listOf(hopeFact()))
        awaitFacts()
        val kinds = listOf(FactActionKind.PROMOTE, FactActionKind.SNOOZE)
        fun start(kind: FactActionKind): String? = repository.startFactAction(
            factId = factId,
            kind = kind,
            laterUntilMs = if (kind == FactActionKind.SNOOZE) nextMorning() else null,
        )
        fun check(label: String) {
            val availability = repository.factActions(factId)
            assertAvailabilityMatchesStart(
                kinds = kinds,
                allows = { kind -> availability.allows(kind) },
                start = ::start,
                label = { kind -> "state=$label kind=$kind" },
                undo = repository::undoFactAction,
            )
        }

        check("fresh-hope")
        network.setOnline(false)
        check("offline")
        network.setOnline(true)
        clock.now = nextMorning()
        check("snoozed-until-morning")
    }

    @Test
    fun `actions only show after snooze expires and the fact stays listed`() {
        seedDeal(listOf(hopeFact(laterUntilMs = clock.now + 60_000)))
        val fact = awaitFacts().single()
        assertTrue("稍後的事實也要列出來", fact.text == "客戶希望五店")
        assertEquals(DealFactState.CUSTOMER_HOPE, fact.state)
        assertFalse(fact.asksNow)
        assertNull(repository.startFactAction(factId, FactActionKind.PROMOTE))
        clock.now += 60_001
        assertNotNull(repository.startFactAction(factId, FactActionKind.PROMOTE))
    }

    // ---------------------------------------------------------------- 回執只改事實，不動同場其他卡片

    @Test
    fun `letter ack then fact ack keeps the newer letter`() {
        seedDeal(listOf(hopeFact()))
        val letter = letter(subject = "old")
        vault.saveDraft(vault.draft(draftId).toBuilder().addLetters(letter).build())

        // 信稿改字成功，但接著補拉失敗（正常使用會碰到）：草稿 payload 還停在舊主旨。
        val letters = FakeCloudApi().apply {
            draft = vault.draft(draftId)
            getDraftFailure = true
        }
        val editor = DraftEditor(vault = vault, api = letters, clock = clock, schedule = {})
        assertNotNull(editor.startOnlineLetterAction("let_review", LetterActionKind.SUBJECT, text = "new", onlineNow = true))
        assertNotNull(repository.startFactAction(factId, FactActionKind.SNOOZE, laterUntilMs = nextMorning()))
        clock.now += UndoWindow.WINDOW_MS + 1

        runBlocking {
            assertEquals(1, editor.flushOnlineLetterActions().applied.size)
            assertFalse("補拉失敗才走得到這個情境", editor.refreshPendingDrafts())
            assertEquals("new", vault.letter("let_review")!!.subject)
            repository.flushOnlineFactActions()
        }

        // 事實回執寫回時不能整份 saveDraft：信稿仍是剛送達的新版。
        assertEquals(2L, storedFact().revision)
        assertEquals("new", vault.letter("let_review")!!.subject)
    }

    @Test
    fun `fact ack keeps newer letter and todo`() {
        seedDeal(listOf(hopeFact()))
        // 草稿 payload 停在 r1；信稿與待辦各自被補拉成 r2（模擬另一條路徑先寫進來）。
        vault.saveLetter(letter(subject = "new", revision = 2))
        vault.saveTodo(todo(text = "new", revision = 2))

        repository.startFactAction(factId, FactActionKind.PROMOTE)
        clock.now += UndoWindow.WINDOW_MS + 1
        runBlocking { repository.flushOnlineFactActions() }

        assertEquals(2L, storedFact().revision)
        assertEquals("new", vault.letter("let_review")!!.subject)
        assertEquals("new", vault.todo("todo_review")!!.text)
    }

    @Test
    fun `fact ack keeps newer pending answer`() {
        seedDeal(listOf(hopeFact()))
        val pending = PendingQuestion.newBuilder()
            .setWorkspaceId("ws_test")
            .setPendingId("pending_review")
            .setDraftId(draftId)
            .setQuestionKey("budget_owner")
            .setReason("沒說是誰")
            .setStatus(PendingStatus.PENDING_STATUS_OPEN)
            .setRevision(1)
            .build()
        vault.saveDraft(vault.draft(draftId).toBuilder().addPending(pending).build())
        // 補答成功：卡片已是 r2／已回答，草稿 payload 還停在 r1／未回答。
        vault.savePending(
            PendingCard(
                pending.toBuilder()
                    .setStatus(PendingStatus.PENDING_STATUS_ANSWERED)
                    .setRevision(2)
                    .build(),
                "總部營運長",
            ),
        )

        repository.startFactAction(factId, FactActionKind.PROMOTE)
        clock.now += UndoWindow.WINDOW_MS + 1
        runBlocking { repository.flushOnlineFactActions() }

        assertEquals(2L, storedFact().revision)
        val kept = vault.pendingCard("pending_review")!!
        assertEquals(PendingStatus.PENDING_STATUS_ANSWERED, kept.question.status)
        assertEquals(2L, kept.question.revision)
        assertEquals("總部營運長", kept.answer)
    }

    // ---------------------------------------------------------------- 票 #450：比回執早出發的補拉

    @Test
    fun `snapshot fetched before the receipt and arriving after it keeps the confirmed fact`() {
        seedDeal(listOf(hopeFact()))
        val computed = CompletableDeferred<Unit>()
        val reply = CompletableDeferred<Unit>()
        api.onSnapshotComputed = { computed.complete(Unit) }
        api.snapshotReplyGate = reply
        // 背景補拉出發：雲端照「還是希望」算好了，回應卡在路上。
        val refresh = scope.launch(Dispatchers.IO) { deals.refreshBrand(brandId) }
        runBlocking { withTimeout(10_000) { computed.await() } }

        repository.startFactAction(factId, FactActionKind.PROMOTE)
        clock.now += UndoWindow.WINDOW_MS + 1
        runBlocking { repository.flushOnlineFactActions() }
        assertEquals(BrandFactState.BRAND_FACT_STATE_CONFIRMED, storedFact().state)

        reply.complete(Unit)
        runBlocking { refresh.join() }

        assertEquals("舊快照不能把已確認蓋回希望", BrandFactState.BRAND_FACT_STATE_CONFIRMED, storedFact().state)
        assertEquals(2L, storedFact().revision)
        assertEquals(DealFactState.CONFIRMED, awaitFacts().single().state)
        assertEquals(FactActionAvailability.None, repository.factActions(factId))
    }

    @Test
    fun `receipt written while a snapshot is being saved is not lost`() {
        var onRelease: (() -> Unit)? = null
        // 資料庫連線第一次放開就插進回執：存快照的讀與寫之間只要放開過，就插得進去。
        val database = testDatabase { onRelease?.also { onRelease = null }?.invoke() }
        val local = Vault(database, clock, { taipei })
        val stale = DealSnapshot.newBuilder()
            .setWorkspaceId("ws_test")
            .setDeal(Deal.newBuilder().setWorkspaceId("ws_test").setDealId(dealId).setBrandId(brandId))
            .addFacts(hopeFact())
            .build()
        local.saveDealSnapshot(stale)
        val confirmed = hopeFact().toBuilder()
            .setState(BrandFactState.BRAND_FACT_STATE_CONFIRMED)
            .setRevision(2)
            .build()

        onRelease = { local.saveBrandFactEverywhere(confirmed) }
        local.saveDealSnapshot(stale)

        assertNull("回執要真的插進去過", onRelease)
        assertEquals(2L, local.dealSnapshot(dealId)!!.factsList.single().revision)
    }

    // ---------------------------------------------------------------- 駕駛

    private fun letter(subject: String, revision: Long = 1): Letter = Letter.newBuilder()
        .setWorkspaceId("ws_test")
        .setDraftId(draftId)
        .setLetterId("let_review")
        .setRevision(revision)
        .setSubject(subject)
        .setChannel(LetterChannel.LETTER_CHANNEL_EMAIL)
        .build()

    private fun todo(text: String, revision: Long): TodoCard = TodoCard.newBuilder()
        .setWorkspaceId("ws_test")
        .setTodoId("todo_review")
        .setDraftId(draftId)
        .setText(text)
        .setState(TodoState.TODO_STATE_SUGGESTED)
        .setRevision(revision)
        .setDue(TodoDue.newBuilder().setState(TodoDueState.TODO_DUE_STATE_PENDING).build())
        .build()

    private fun nextMorning(): Long = clock.now + 25 * 60 * 60 * 1000L

    private fun hopeFact(laterUntilMs: Long? = null): BrandFact {
        val builder = BrandFact.newBuilder()
            .setWorkspaceId("ws_test")
            .setBrandId(brandId)
            .setBrandFactId(factId)
            .setDealId(dealId)
            .setText("客戶希望五店")
            .setCreatedAt(timestampFromEpochMillis(1))
            .setState(BrandFactState.BRAND_FACT_STATE_CUSTOMER_HOPE)
            .setRevision(1)
            .setSource(
                BrandFactSource.newBuilder()
                    .setKind(BrandFactSourceKind.BRAND_FACT_SOURCE_KIND_MEETING)
                    .setDraftId(draftId)
                    .setQuote("先開五店，六月再看第六家")
                    .setStartMs(12_000)
                    .setOccurredAt(timestampFromEpochMillis(1)),
            )
        if (laterUntilMs != null) builder.setLaterUntil(timestampFromEpochMillis(laterUntilMs))
        return builder.build()
    }

    private fun seedDeal(facts: List<BrandFact>) {
        val deal = Deal.newBuilder()
            .setWorkspaceId("ws_test")
            .setDealId(dealId)
            .setBrandId(brandId)
            .setBrandDisplayName(brandName)
            .setShortName("五店擴點")
            .setRevision(1)
            .setCreatedAt(timestampFromEpochMillis(1))
            .setUpdatedAt(timestampFromEpochMillis(1))
            .build()
        vault.saveDeal(deal)
        api.seedDeal(deal, facts)
        val draft = dealLabelDraft(
            draftId = draftId,
            dealId = dealId,
            dealShortName = "五店擴點",
            status = DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED,
            factList = facts,
            brandId = brandId,
            brandDisplayName = brandName,
        )
        vault.saveDraft(draft)
        api.seedDraft(draft)
        // 先放一份雲端快照：不靠品牌頁的補拉也能算出事實（離線可讀）。
        vault.saveDealSnapshot(
            DealSnapshot.newBuilder()
                .setWorkspaceId("ws_test")
                .setDeal(deal)
                .addAllFacts(facts)
                .addDraftIds(draftId)
                .build(),
        )
    }

    private fun storedFact(): BrandFact =
        vault.dealSnapshot(dealId)?.factsList?.firstOrNull { it.brandFactId == factId }
            ?: error("快照沒有這一筆事實")

    private fun awaitFacts(): List<DealFactUi> = runBlocking {
        withTimeout(10_000) {
            val page: BrandPageUi = repository.brand(brandId).first { it != null }!!
            page.deals.firstOrNull { it.dealId == dealId }?.facts ?: emptyList()
        }
    }

    private class FakeNetwork : NetworkMonitor {
        private val state = MutableStateFlow(true)
        override val online: Flow<Boolean> = state
        override fun isOnlineNow() = state.value
        fun setOnline(value: Boolean) {
            state.value = value
        }
    }

    private class FakeSession(private var current: SessionPair? = SessionPair("tok", "ws_test")) : SessionAccess {
        override fun session() = current
        override fun deviceId() = "dev_test"
        override fun save(session: SessionPair) {
            current = session
        }

        override fun clear() {
            current = null
        }
    }
}
