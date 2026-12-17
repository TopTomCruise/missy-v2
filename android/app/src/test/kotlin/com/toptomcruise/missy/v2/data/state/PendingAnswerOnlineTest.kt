package com.toptomcruise.missy.v2.data.state

import com.toptomcruise.missy.v2.data.undo
import com.toptomcruise.missy.v2.data.answerPending
import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.PendingAnswerKind
import com.toptomcruise.missy.v2.PendingStatus
import com.toptomcruise.missy.v2.SuggestionDecisionKind
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.account.TestDatabaseDirs
import com.toptomcruise.missy.v2.data.auth.AuthRepository
import com.toptomcruise.missy.v2.data.auth.SessionAccess
import com.toptomcruise.missy.v2.data.auth.SessionPair
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.draft.DraftEditor
import com.toptomcruise.missy.v2.data.draft.MutationRejection
import com.toptomcruise.missy.v2.data.seedLegacyWrite
import com.toptomcruise.missy.v2.data.draft.PendingMutation
import com.toptomcruise.missy.v2.data.draft.MutationRoute
import com.toptomcruise.missy.v2.data.draft.Mutations
import com.toptomcruise.missy.v2.data.draft.LegacyWriteStatus
import com.toptomcruise.missy.v2.data.draft.LegacyWrite
import com.toptomcruise.missy.v2.data.draft.LegacyWriteDrain
import com.toptomcruise.missy.v2.data.draft.OnlineActionPhase
import com.toptomcruise.missy.v2.data.draft.UndoWindow
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.data.net.ProtoJson
import com.toptomcruise.missy.v2.data.platform.NetworkMonitor
import com.toptomcruise.missy.v2.data.recording.RecorderState
import com.toptomcruise.missy.v2.data.recording.RecordingRecovery
import com.toptomcruise.missy.v2.data.recording.RecordingRuntime
import com.toptomcruise.missy.v2.data.testVault
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import com.toptomcruise.missy.v2.data.upload.SegmentUploader
import com.toptomcruise.missy.v2.localSourceRef
import com.toptomcruise.missy.v2.pendingQuestion
import com.toptomcruise.missy.v2.summary
import com.toptomcruise.missy.v2.summaryPoint
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.ZoneId

/**
 * 票 #109：待查的「確認無誤」「這場沒談到」「不用再問」與「送出你打的字」改成連網送出。
 *
 * 只走 `MissyRepository`／`DraftEditor` 的對外函式、Vault 讀回來的卡片與假雲端真的收到的請求，
 * 不碰內部的佇列列。行為跟票 #93／#143 的待辦同一套：按下立刻變、4 秒復原只在記憶體、
 * 到期用同一個 client_mutation_id 送出；被拒或斷線回原狀只留重試。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class PendingAnswerOnlineTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val taipei = ZoneId.of("Asia/Taipei")
    private val clock = FixedClock(Instant.parse("2026-12-14T00:00:00Z").toEpochMilli())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val tempDirs = mutableListOf<java.io.File>()
    private val network = FakeNetwork()

    private lateinit var vault: Vault
    private lateinit var cloud: DecisionCloud
    private lateinit var editor: DraftEditor
    private lateinit var sender: LegacyWriteDrain
    private lateinit var repository: MissyRepository

    private val workspace = "ws_pending"
    private val draftId = "draft_pending"
    private val pendingId = "pending_budget"
    private val secondPendingId = "pending_owner"
    private val statement = "預算由總部財務長核准"

    @Before
    fun setUp() {
        RecordingRuntime.reset()
        RecorderState.capturing = false
        vault = testVault(clock, taipei)
        cloud = DecisionCloud()
        editor = DraftEditor(vault, cloud, clock, schedule = {})
        sender = LegacyWriteDrain(
            vault = vault,
            api = cloud,
            clock = clock,
            onReceipt = { mutation, receipt -> editor.applyReceipt(mutation, receipt) },
            onRejected = { mutation, revision -> editor.onMutationRejected(mutation, revision) },
        )
        repository = buildRepository(vault, cloud, editor)
    }

    @After
    fun tearDown() {
        scope.cancel()
        tempDirs.forEach { it.deleteRecursively() }
        RecordingRuntime.reset()
        RecorderState.capturing = false
    }

    // ------------------------------------------------------------ 按下立刻變、4 秒復原

    @Test
    fun `按下這場沒談到卡片立刻結束這一題，4 秒內復原什麼都不送也不進佇列`() = runBlocking {
        seed()
        assertEquals(PendingStatus.PENDING_STATUS_OPEN, shown().status)

        val id = requireNotNull(repository.pendingAnswerOnline(pendingId, PendingAnswerKind.PENDING_ANSWER_KIND_NOT_DISCUSSED))
        assertEquals("按下就結束這一題", PendingStatus.PENDING_STATUS_NOT_DISCUSSED, shown().status)
        assertEquals("不先寫本機卡片", PendingStatus.PENDING_STATUS_OPEN.name, vault.pendingRow(pendingId)!!.status)
        assertTrue("不進離線佇列", vault.legacyWrites().isEmpty())

        assertTrue(repository.undo(id))
        assertEquals(PendingStatus.PENDING_STATUS_OPEN, shown().status)
        clock.now += UndoWindow.WINDOW_MS
        assertNull(repository.flushOnlineDecisions())
        assertTrue("復原等於沒按過", cloud.sentIds.isEmpty())
        assertTrue(vault.legacyWrites().isEmpty())
    }

    @Test
    fun `送出打的字立刻變成已回答，答案不是可確認那句就一起留著`() = runBlocking {
        seed()
        val id = requireNotNull(
            repository.pendingAnswerOnline(pendingId, PendingAnswerKind.PENDING_ANSWER_KIND_TEXT, "改成總部營運長核准"),
        )
        val card = shown()
        assertEquals(PendingStatus.PENDING_STATUS_ANSWERED, card.status)
        assertEquals("改成總部營運長核准", draftUi().localAnswers[pendingId])
        assertEquals("本機卡片沒動", PendingStatus.PENDING_STATUS_OPEN.name, vault.pendingRow(pendingId)!!.status)
        assertTrue(vault.legacyWrites().isEmpty())
        assertTrue(repository.undo(id))
        assertEquals(PendingStatus.PENDING_STATUS_OPEN, shown().status)
    }

    // ------------------------------------------------------------ 送出成功

    @Test
    fun `四秒後送出成功，卡片換成雲端版號，佇列不起變化`() = runBlocking {
        seed()
        val id = requireNotNull(repository.pendingAnswerOnline(pendingId, PendingAnswerKind.PENDING_ANSWER_KIND_CONFIRM))
        clock.now += UndoWindow.WINDOW_MS

        assertNull("沒有還要等的復原窗", repository.flushOnlineDecisions())
        assertEquals(listOf(id), cloud.sentIds)
        assertEquals(listOf(id), cloud.appliedIds)
        assertEquals("雲端收到的就是同一筆 client_mutation_id", id, cloud.attempts.single().clientMutationId)
        assertEquals("送出的是可確認的那一句", statement, sentAnswer().text)
        val row = vault.pendingRow(pendingId)!!
        assertEquals(PendingStatus.PENDING_STATUS_ANSWERED.name, row.status)
        assertEquals("版號照雲端回執前進", 3, row.revision)
        assertEquals("確認無誤沒有自己打的字", "", row.local_answer)
        assertTrue("沒有進離線佇列", vault.legacyWrites().isEmpty())
        assertEquals(MutationSyncState.SYNCED, draftUi().pendingSync.getValue(pendingId).state)
    }

    // ------------------------------------------------------------ 失敗與重試

    @Test
    fun `斷線時回到原狀只留重試，打的字還在，重試同一個 id 雲端只生效一次`() = runBlocking {
        seed()
        val id = requireNotNull(
            repository.pendingAnswerOnline(pendingId, PendingAnswerKind.PENDING_ANSWER_KIND_TEXT, "總部營運長"),
        )
        clock.now += UndoWindow.WINDOW_MS
        // 回應遺失：雲端已套用，手機只看到斷線。
        cloud.loseNextResponse = true
        repository.flushOnlineDecisions()

        assertEquals(listOf(id), cloud.appliedIds)
        val failed = draftUi()
        assertEquals("斷線要回到原狀", PendingStatus.PENDING_STATUS_OPEN, failed.pending.single().status)
        assertEquals("打的字要還在", "總部營運長", failed.localAnswers[pendingId])
        assertEquals(MutationSyncState.REJECTED, failed.pendingSync.getValue(pendingId).state)
        assertEquals(MutationRejection.OTHER, failed.pendingSync.getValue(pendingId).rejection)
        assertEquals(OnlineActionPhase.FAILED, editor.onlinePendingAnswerFor(pendingId)?.phase)
        // 斷線是「留在原地等重試」：不能留補拉記號，否則下次開稿的補拉會把這一題靜默成已回答。
        assertFalse("斷線不能留補拉記號", editor.needsRefresh(draftId))
        assertEquals("重新訂閱也還是待查", PendingStatus.PENDING_STATUS_OPEN, draftUi().pending.single().status)

        assertTrue("有網路就能重試", repository.retryRejected(id) is RetryOutcome.Retried)
        assertEquals("同一個 id 重送", listOf(id, id), cloud.sentIds)
        assertEquals("同一個 id 只生效一次", listOf(id), cloud.appliedIds)
        assertNull("收下之後就不在路上", editor.onlinePendingAnswerFor(pendingId))
        assertEquals(PendingStatus.PENDING_STATUS_ANSWERED, shown().status)
        assertTrue(vault.legacyWrites().isEmpty())
    }

    @Test
    fun `明確拒絕回到原狀，重試同一筆沒有成功才換新的答案`() = runBlocking {
        seed()
        val id = requireNotNull(
            repository.pendingAnswerOnline(pendingId, PendingAnswerKind.PENDING_ANSWER_KIND_TEXT, "總部財務長"),
        )
        clock.now += UndoWindow.WINDOW_MS
        cloud.failNext = ApiException("bad_request", 400, "看不懂")
        repository.flushOnlineDecisions()

        val failed = draftUi()
        assertEquals("被拒要回到原狀", PendingStatus.PENDING_STATUS_OPEN, failed.pending.single().status)
        assertEquals(MutationRejection.INVALID_INPUT, failed.pendingSync.getValue(pendingId).rejection)
        assertEquals("打的字要還在", "總部財務長", failed.localAnswers[pendingId])
        assertTrue("沒有進離線佇列", vault.legacyWrites().isEmpty())

        // 同一句、同一個 id 再送一次：這次雲端收下。
        assertTrue(repository.retryRejected(id) is RetryOutcome.Retried)
        assertEquals(listOf(id, id), cloud.sentIds)
        assertEquals(listOf(id), cloud.appliedIds)
        assertEquals(PendingStatus.PENDING_STATUS_ANSWERED, shown().status)
    }

    @Test
    fun `別台先回答了，這一筆被拒後補拉以雲端為準，同一個 id 不再留重試`() = runBlocking {
        seed()
        val id = requireNotNull(repository.pendingAnswerOnline(pendingId, PendingAnswerKind.PENDING_ANSWER_KIND_NOT_DISCUSSED))
        clock.now += UndoWindow.WINDOW_MS
        // 另一台先按了「確認無誤」：雲端版號已經前進，這一筆會撞版本。
        cloud.answerElsewhere(pendingId)
        repository.flushOnlineDecisions()

        val rejected = draftUi()
        assertEquals("以雲端內容為準", PendingStatus.PENDING_STATUS_ANSWERED, rejected.pending.single().status)
        assertEquals(3, rejected.pending.single().revision)
        assertEquals(MutationSyncState.REJECTED, rejected.pendingSync.getValue(pendingId).state)
        assertEquals(MutationRejection.VERSION_CONFLICT, rejected.pendingSync.getValue(pendingId).rejection)
        assertTrue(vault.legacyWrites().isEmpty())

        // 同一個 id 重送只會拿到同一張衝突回執：不再留重試圖示，停在雲端那一版。
        repository.retryRejected(id)
        assertEquals(listOf(id, id), cloud.sentIds)
        assertEquals(emptyList<String>(), cloud.appliedIds)
        assertNull(editor.onlinePendingAnswerFor(pendingId))
        assertEquals(PendingStatus.PENDING_STATUS_ANSWERED, shown().status)
        assertEquals(MutationSyncState.SYNCED, draftUi().pendingSync.getValue(pendingId).state)
    }

    // ------------------------------------------------------------ 沒網路

    @Test
    fun `沒網路四種答案都按不下去，不進佇列也不動卡片`() = runBlocking {
        seed()
        network.setOnline(false)
        assertTrue(repository.pendingActions(pendingId).let { a ->
            !a.confirm && !a.text && !a.notDiscussed && !a.neverAskAgain
        })
        assertNull(repository.confirmPendingOnline(pendingId))
        assertNull(repository.pendingAnswerOnline(pendingId, PendingAnswerKind.PENDING_ANSWER_KIND_TEXT, "總部營運長"))
        assertNull(repository.pendingAnswerOnline(pendingId, PendingAnswerKind.PENDING_ANSWER_KIND_NOT_DISCUSSED))
        assertNull(repository.pendingAnswerOnline(pendingId, PendingAnswerKind.PENDING_ANSWER_KIND_NEVER_ASK_AGAIN))
        assertEquals(PendingStatus.PENDING_STATUS_OPEN, shown().status)
        assertTrue(vault.legacyWrites().isEmpty())
        clock.now += UndoWindow.WINDOW_MS
        assertNull(repository.flushOnlineDecisions())
        assertTrue(cloud.sentIds.isEmpty())
    }

    @Test
    fun `打的字空白時送不出去，連回來才亮`() = runBlocking {
        seed()
        assertFalse(repository.pendingActions(pendingId).allows(PendingAnswerKind.PENDING_ANSWER_KIND_TEXT, "   "))
        assertNull(repository.pendingAnswerOnline(pendingId, PendingAnswerKind.PENDING_ANSWER_KIND_TEXT, "   "))
        assertTrue(repository.pendingActions(pendingId).allows(PendingAnswerKind.PENDING_ANSWER_KIND_TEXT, "總部營運長"))
    }

    // ------------------------------------------------------------ 做到一半被關掉

    @Test
    fun `4 秒內 App 被關，這次回答不算數，重開也不送`() = runBlocking {
        seed()
        requireNotNull(repository.pendingAnswerOnline(pendingId, PendingAnswerKind.PENDING_ANSWER_KIND_NOT_DISCUSSED))
        clock.now += UndoWindow.WINDOW_MS
        // 重開：同一個資料庫、全新的編輯器與資料入口（記憶體裡的動作不存在）。
        val reopened = reopen()
        assertEquals(PendingStatus.PENDING_STATUS_OPEN, reopened.draft(draftId).first()!!.pending.single().status)
        assertNull(reopened.flushOnlineDecisions())
        assertTrue(cloud.sentIds.isEmpty())
        assertTrue(vault.legacyWrites().isEmpty())
    }

    // ------------------------------------------------------------ 背景補拉碰到送出中

    @Test
    fun `背景補拉剛好拉到舊內容，卡片以送出中的動作為準，回覆後換成雲端內容`() = runBlocking {
        seed()
        val id = requireNotNull(
            repository.pendingAnswerOnline(pendingId, PendingAnswerKind.PENDING_ANSWER_KIND_TEXT, "總部營運長"),
        )
        clock.now += UndoWindow.WINDOW_MS
        cloud.gate = CompletableDeferred()
        val job = async(Dispatchers.IO) { repository.flushOnlineDecisions() }
        waitUntil { editor.onlinePendingAnswerFor(pendingId)?.phase == OnlineActionPhase.SENDING }

        // 同時背景補拉：雲端這一刻還是原本狀態，畫面仍以使用者的動作為準。
        repository.refreshDraft(draftId)
        val during = draftUi()
        assertEquals("送出中照使用者的動作", PendingStatus.PENDING_STATUS_ANSWERED, during.pending.single().status)
        assertEquals("總部營運長", during.localAnswers[pendingId])
        assertEquals(MutationSyncState.WAITING, during.pendingSync.getValue(pendingId).state)

        cloud.gate?.complete(Unit)
        job.await()
        assertEquals(PendingStatus.PENDING_STATUS_ANSWERED, shown().status)
        assertEquals(3, shown().revision)
        assertEquals(listOf(id), cloud.appliedIds)
    }

    // ------------------------------------------------------------ 換帳號

    @Test
    fun `做到一半換帳號，回覆晚到不寫進新帳號`() = runBlocking {
        seed()
        val id = requireNotNull(repository.pendingAnswerOnline(pendingId, PendingAnswerKind.PENDING_ANSWER_KIND_NOT_DISCUSSED))
        clock.now += UndoWindow.WINDOW_MS
        cloud.gate = CompletableDeferred()
        val job = async(Dispatchers.IO) { repository.flushOnlineDecisions() }
        waitUntil { editor.onlinePendingAnswerFor(pendingId)?.phase == OnlineActionPhase.SENDING }

        // 另一組帳號：自己的資料庫、自己的資料入口與雲端。
        val vaultB = testVault(clock, taipei)
        val cloudB = DecisionCloud()
        val editorB = DraftEditor(vaultB, cloudB, clock, schedule = {})
        val repositoryB = buildRepository(vaultB, cloudB, editorB, workspaceB = "ws_b", draftB = "draft_b")
        val draftB = draft("ws_b", "draft_b", "pending_b", "乙的那一題", "乙的句子")
        vaultB.saveDraft(draftB)
        cloudB.seed(draftB)

        cloud.gate?.complete(Unit)
        job.await()
        assertEquals(PendingStatus.PENDING_STATUS_NOT_DISCUSSED.name, vault.pendingRow(pendingId)!!.status)
        // 新帳號什麼都沒變、也沒收到舊帳號的回覆。
        assertEquals(PendingStatus.PENDING_STATUS_OPEN.name, vaultB.pendingRow("pending_b")!!.status)
        assertEquals(PendingStatus.PENDING_STATUS_OPEN, repositoryB.draft("draft_b").first()!!.pending.single().status)
        assertTrue(cloudB.sentIds.isEmpty())
        assertEquals(listOf(id), cloud.appliedIds)
    }

    // ------------------------------------------------------------ 同一份草稿連答兩題

    @Test
    fun `同一份草稿連答兩題，第二題的補拉不能把第一題靜默成已回答`() = runBlocking {
        seedTwoPendings()
        // 第一題：雲端收下了，回應在路上遺失（網路仍在線）。
        val first = requireNotNull(
            repository.pendingAnswerOnline(pendingId, PendingAnswerKind.PENDING_ANSWER_KIND_TEXT, "總部營運長"),
        )
        clock.now += UndoWindow.WINDOW_MS
        cloud.loseNextResponse = true
        repository.flushOnlineDecisions()
        assertEquals(listOf(first), cloud.appliedIds)
        assertEquals("第一題回到原狀", PendingStatus.PENDING_STATUS_OPEN, shown(pendingId).status)
        assertFalse("斷線不留補拉記號", editor.needsRefresh(draftId))

        // 第二題正常送出、雲端收下：成功後會補拉整份草稿一次。
        val second = requireNotNull(
            repository.pendingAnswerOnline(secondPendingId, PendingAnswerKind.PENDING_ANSWER_KIND_NOT_DISCUSSED),
        )
        clock.now += UndoWindow.WINDOW_MS
        repository.flushOnlineDecisions()
        assertEquals(listOf(first, second), cloud.appliedIds)

        val after = draftUi()
        assertEquals(
            "第一題要維持原狀，不能被第二題的補拉套成已回答",
            PendingStatus.PENDING_STATUS_OPEN,
            after.pending.single { it.pendingId == pendingId }.status,
        )
        assertEquals("失敗列還是指向第一題那一筆", first, after.pendingSync.getValue(pendingId).clientMutationId)
        assertEquals(MutationSyncState.REJECTED, after.pendingSync.getValue(pendingId).state)
        assertEquals(
            "第二題以雲端為準",
            PendingStatus.PENDING_STATUS_NOT_DISCUSSED,
            after.pending.single { it.pendingId == secondPendingId }.status,
        )

        // 用原本的 client_mutation_id 重送，拿到回執才算結束。
        assertTrue(repository.retryRejected(first) is RetryOutcome.Retried)
        assertEquals("同一個 id 重送", listOf(first, second, first), cloud.sentIds)
        assertEquals("雲端只生效一次", listOf(first, second), cloud.appliedIds)
        assertEquals(PendingStatus.PENDING_STATUS_ANSWERED, shown(pendingId).status)
        assertEquals(MutationSyncState.SYNCED, draftUi().pendingSync.getValue(pendingId).state)
    }

    // ------------------------------------------------------------ 送出被取消

    @Test
    fun `送出被取消不能卡在送出中，回到原狀可以重試同一筆`() = runBlocking {
        seed()
        val id = requireNotNull(
            repository.pendingAnswerOnline(pendingId, PendingAnswerKind.PENDING_ANSWER_KIND_TEXT, "總部營運長"),
        )
        clock.now += UndoWindow.WINDOW_MS
        cloud.gate = CompletableDeferred()
        val job = async(Dispatchers.IO) { repository.flushOnlineDecisions() }
        waitUntil { editor.onlinePendingAnswerFor(pendingId)?.phase == OnlineActionPhase.SENDING }
        // 排程被換掉（WorkManager 的 REPLACE）或換帳號：送出中的協程被取消。
        job.cancel()
        job.join()
        cloud.gate = null

        assertEquals("取消不能停在送出中", OnlineActionPhase.FAILED, editor.onlinePendingAnswerFor(pendingId)?.phase)
        val afterCancel = draftUi()
        assertEquals("回到原狀", PendingStatus.PENDING_STATUS_OPEN, afterCancel.pending.single().status)
        assertEquals(MutationSyncState.REJECTED, afterCancel.pendingSync.getValue(pendingId).state)
        assertFalse("是等重試，不是等補拉", editor.needsRefresh(draftId))

        assertTrue("取消之後還按得下去", repository.retryRejected(id) is RetryOutcome.Retried)
        assertEquals(listOf(id), cloud.appliedIds)
        assertEquals(PendingStatus.PENDING_STATUS_ANSWERED, shown().status)
    }

    // ------------------------------------------------------------ 升級前的舊列

    @Test
    fun `升級前留在佇列的待查回答照舊送完，不丟`() = runBlocking {
        seed()
        // 升級前舊版把意圖寫進佇列；現在只剩資料庫裡的舊列會這樣進來，沒有新增入口。
        val id = legacyAnswerRow("舊版寫的回答")
        clock.now += UndoWindow.WINDOW_MS

        val flushed = sender.drain()
        assertEquals(1, flushed.sent)
        assertEquals(listOf(id), cloud.appliedIds)
        assertTrue("舊列送完就離開佇列", vault.legacyWrites().isEmpty())
        assertEquals(PendingStatus.PENDING_STATUS_ANSWERED.name, vault.pendingRow(pendingId)!!.status)
        assertEquals("舊版寫的回答", vault.pendingRow(pendingId)!!.local_answer)
        // 舊列送完、卡片已經是雲端那一版：要改這一題還是可以再送一個新的答案。
        assertTrue(repository.pendingActions(pendingId).text)
    }

    /** 升級前的離線佇列舊列：只寫進資料庫，正式程式沒有這個入口（票 #112）。 */
    private fun legacyAnswerRow(text: String): String {
        val id = "cm_legacy_answer"
        val body = Mutations.pendingAnswer(
            Mutations.ref(workspace, id, pendingId, vault.pendingRow(pendingId)!!.revision),
            pendingId,
            PendingAnswerKind.PENDING_ANSWER_KIND_TEXT,
            text,
        )
        // 升級前那一列帶著當時的卡片快照；送出的版本由快照決定，不是現在猜一個。
        val card = requireNotNull(vault.pendingCard(pendingId))
        vault.seedLegacyWrite(
            LegacyWrite(
                clientMutationId = id,
                entityId = pendingId,
                route = MutationRoute.PENDING_ANSWER,
                field = "status",
                bodyJson = ProtoJson.write(body),
                preImageJson = card.preImageJson(),
                status = LegacyWriteStatus.PENDING,
                lastError = null,
                attempts = 0,
                createdAt = 0,
            ),
        )
        return id
    }

    // ------------------------------------------------------------ 測試資料

    private fun shown() = draftUi().pending.single()

    private fun shown(pendingId: String) = draftUi().pending.single { it.pendingId == pendingId }

    private fun draftUi() = runBlocking { repository.draft(draftId).first()!! }

    private fun sentAnswer(): com.toptomcruise.missy.v2.PendingAnswer =
        com.toptomcruise.missy.v2.PendingAnswer.newBuilder()
            .also { ProtoJson.parseInto(cloud.attempts.last().bodyJson, it) }
            .build()

    private fun reopen(): MissyRepository {
        val reopenedEditor = DraftEditor(vault, cloud, clock, schedule = {})
        return buildRepository(vault, cloud, reopenedEditor)
    }

    private fun seed() {
        val seeded = draft(workspace, draftId, pendingId, "原話沒有提到是誰核准", statement)
        vault.saveDraft(seeded)
        cloud.seed(seeded)
    }

    /** 同一份會後稿剩兩題待查：連答兩題是日常路徑，不是競態。 */
    private fun seedTwoPendings() {
        val one = draft(workspace, draftId, pendingId, "原話沒有提到是誰核准", statement)
        val both = one.toBuilder()
            .addPending(
                pendingQuestion {
                    this.workspaceId = this@PendingAnswerOnlineTest.workspace
                    this.pendingId = secondPendingId
                    this.draftId = this@PendingAnswerOnlineTest.draftId
                    reason = "原話沒有提到下一步"
                    status = PendingStatus.PENDING_STATUS_OPEN
                    revision = 2
                    questionKey = "next_step"
                    confirmable = false
                },
            )
            .build()
        vault.saveDraft(both)
        cloud.seed(both)
    }

    private fun draft(
        workspaceId: String,
        draftId: String,
        pendingId: String,
        reason: String,
        statement: String,
    ): Draft = Draft.newBuilder()
        .setWorkspaceId(workspaceId)
        .setDraftId(draftId)
        .setRecordingId("rec_$draftId")
        .setRevision(1)
        .setSummary(
            summary {
                conclusion = "客戶有興趣"
                points.add(
                    summaryPoint {
                        text = statement
                        this.pendingId = pendingId
                        sourceRef = localSourceRef {
                            deviceId = "dev_test"
                            recordingId = "rec_$draftId"
                            startMs = 1_000
                            endMs = 2_000
                            localDigest = "digest"
                            excerpt = statement
                        }
                    },
                )
            },
        )
        .addPending(
            pendingQuestion {
                this.workspaceId = workspaceId
                this.pendingId = pendingId
                this.draftId = draftId
                this.reason = reason
                status = PendingStatus.PENDING_STATUS_OPEN
                revision = 2
                questionKey = "budget_owner"
                confirmable = true
            },
        )
        .build()

    private fun buildRepository(
        vault: Vault,
        cloud: CloudApi,
        editor: DraftEditor,
        workspaceB: String = workspace,
        draftB: String = draftId,
    ): MissyRepository {
        val dir = TestDatabaseDirs.newDir("pending-online-")
        tempDirs += dir
        val auth = AuthRepository(cloud, FakeSession(workspaceB), { _, _ -> "id-token" }, "client-id")
        return MissyRepository(
            vault = vault,
            editor = editor,
            processor = ProcessingCoordinator(
                vault = vault,
                api = cloud,
                uploader = SegmentUploader(cloud) { emptyList() },
                clock = clock,
                timezone = { taipei.id },
                onDraftReady = {},
            ),
            clock = clock,
            appContext = context,
            connectivity = network,
            workspaceId = workspaceB,
            deviceId = { "dev_test" },
            auth = auth,
            recovery = RecordingRecovery(dir, vault),
            scope = scope,
            zone = { taipei },
        )
    }

    private fun waitUntil(timeoutMs: Long = 5_000, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            Thread.sleep(5)
        }
        assertTrue("逾時未滿足條件", predicate())
    }

    private class FakeNetwork : NetworkMonitor {
        private val state = MutableStateFlow(true)
        override val online: Flow<Boolean> = state
        override fun isOnlineNow(): Boolean = state.value
        fun setOnline(value: Boolean) {
            state.value = value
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
}
