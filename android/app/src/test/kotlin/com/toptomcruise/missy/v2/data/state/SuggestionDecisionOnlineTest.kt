package com.toptomcruise.missy.v2.data.state

import com.toptomcruise.missy.v2.data.seedLegacyWrite
import com.toptomcruise.missy.v2.data.net.ProtoJson
import com.toptomcruise.missy.v2.data.draft.PendingMutation
import com.toptomcruise.missy.v2.data.draft.MutationRoute
import com.toptomcruise.missy.v2.data.draft.Mutations
import com.toptomcruise.missy.v2.data.undo
import com.toptomcruise.missy.v2.data.decideSuggestion
import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.LetterChannel
import com.toptomcruise.missy.v2.LetterField
import com.toptomcruise.missy.v2.SuggestionDecisionKind
import com.toptomcruise.missy.v2.SuggestionState
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.account.TestDatabaseDirs
import com.toptomcruise.missy.v2.data.auth.AuthRepository
import com.toptomcruise.missy.v2.data.auth.SessionAccess
import com.toptomcruise.missy.v2.data.auth.SessionPair
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.draft.DraftEditor
import com.toptomcruise.missy.v2.data.draft.MutationRejection
import com.toptomcruise.missy.v2.data.draft.LegacyWriteDrain
import com.toptomcruise.missy.v2.data.draft.OnlineActionPhase
import com.toptomcruise.missy.v2.data.draft.UndoWindow
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.data.platform.NetworkMonitor
import com.toptomcruise.missy.v2.data.recording.RecorderState
import com.toptomcruise.missy.v2.data.recording.RecordingRecovery
import com.toptomcruise.missy.v2.data.recording.RecordingRuntime
import com.toptomcruise.missy.v2.data.testVault
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import com.toptomcruise.missy.v2.data.upload.SegmentUploader
import com.toptomcruise.missy.v2.letter
import com.toptomcruise.missy.v2.letterParagraph
import com.toptomcruise.missy.v2.summary
import com.toptomcruise.missy.v2.suggestion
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
 * 票 #109：信稿的「採用這段改寫」與「保留原文」改成連網送出。
 *
 * 只走 `MissyRepository`／`DraftEditor` 的對外函式、Vault 讀回來的信稿與建議、假雲端真的收到的請求。
 * 按下立刻變、4 秒復原只在記憶體、到期用同一個 client_mutation_id 送出；被拒或斷線回原狀只留重試。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class SuggestionDecisionOnlineTest {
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

    private val workspace = "ws_sugg"
    private val draftId = "draft_sugg"
    private val letterId = "letter_sugg"
    private val suggestionId = "sugg_1"
    private val secondLetterId = "letter_sugg2"
    private val secondSuggestionId = "sugg_2"
    private val original = "原本的主旨"
    private val secondOriginal = "第二封原本的主旨"
    private val proposed = "Missy 改寫的主旨"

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
    fun `按下採用立刻看到改寫後的主旨，4 秒內復原回到原文，什麼都沒送`() = runBlocking {
        seed()
        val id = requireNotNull(
            repository.suggestionDecisionOnline(suggestionId, SuggestionDecisionKind.SUGGESTION_DECISION_KIND_ACCEPT),
        )
        val ui = draftUi()
        assertEquals("畫面立刻換成改寫後的句子", proposed, ui.letters.single().subject)
        assertEquals("建議卡立刻收起", SuggestionState.SUGGESTION_STATE_ACCEPTED, ui.suggestions.single().state)
        assertEquals("不先寫本機信稿", original, vault.letter(letterId)!!.subject)
        assertEquals("本機建議還是等決定", SuggestionState.SUGGESTION_STATE_PENDING, vault.suggestion(suggestionId)!!.state)
        assertTrue("不進離線佇列", vault.legacyWrites().isEmpty())

        assertTrue(repository.undo(id))
        assertEquals(original, draftUi().letters.single().subject)
        assertEquals(SuggestionState.SUGGESTION_STATE_PENDING, draftUi().suggestions.single().state)
        clock.now += UndoWindow.WINDOW_MS
        assertNull(repository.flushOnlineDecisions())
        assertTrue("復原等於沒按過", cloud.sentIds.isEmpty())
        assertTrue(vault.legacyWrites().isEmpty())
    }

    // ------------------------------------------------------------ 送出成功

    @Test
    fun `四秒後送出成功，信稿換成雲端版號，建議狀態是已採用`() = runBlocking {
        seed()
        val id = requireNotNull(
            repository.suggestionDecisionOnline(suggestionId, SuggestionDecisionKind.SUGGESTION_DECISION_KIND_ACCEPT),
        )
        clock.now += UndoWindow.WINDOW_MS

        assertNull("沒有還要等的復原窗", repository.flushOnlineDecisions())
        assertEquals(listOf(id), cloud.sentIds)
        assertEquals(listOf(id), cloud.appliedIds)
        assertEquals(id, cloud.attempts.single().clientMutationId)
        assertEquals("採用送的 base 是建議產生時那一版", 2L, cloud.attempts.single().baseRevision)
        assertEquals(proposed, vault.letter(letterId)!!.subject)
        assertEquals("版號照雲端回執前進", 3L, vault.letter(letterId)!!.revision)
        assertEquals(SuggestionState.SUGGESTION_STATE_ACCEPTED, vault.suggestion(suggestionId)!!.state)
        assertEquals(MutationSyncState.SYNCED, draftUi().letterSync.getValue(letterId).state)
        assertTrue(vault.legacyWrites().isEmpty())
    }

    @Test
    fun `保留原文立刻收起建議，送出成功後雲端記成保留原文，信稿版號不動`() = runBlocking {
        seed()
        val id = requireNotNull(
            repository.suggestionDecisionOnline(suggestionId, SuggestionDecisionKind.SUGGESTION_DECISION_KIND_KEEP_ORIGINAL),
        )
        assertEquals("主旨不動", original, draftUi().letters.single().subject)
        assertEquals(SuggestionState.SUGGESTION_STATE_KEPT_ORIGINAL, draftUi().suggestions.single().state)
        assertEquals(SuggestionState.SUGGESTION_STATE_PENDING, vault.suggestion(suggestionId)!!.state)
        assertTrue(vault.legacyWrites().isEmpty())

        clock.now += UndoWindow.WINDOW_MS
        repository.flushOnlineDecisions()
        assertEquals(listOf(id), cloud.appliedIds)
        assertEquals(original, vault.letter(letterId)!!.subject)
        assertEquals("保留原文不換信稿版號", 2L, vault.letter(letterId)!!.revision)
        assertEquals(SuggestionState.SUGGESTION_STATE_KEPT_ORIGINAL, vault.suggestion(suggestionId)!!.state)
        assertTrue(vault.legacyWrites().isEmpty())
    }

    // ------------------------------------------------------------ 失敗與重試

    @Test
    fun `斷線時回到原狀，建議還在，重試同一個 id 雲端只生效一次`() = runBlocking {
        seed()
        val id = requireNotNull(
            repository.suggestionDecisionOnline(suggestionId, SuggestionDecisionKind.SUGGESTION_DECISION_KIND_ACCEPT),
        )
        clock.now += UndoWindow.WINDOW_MS
        // 回應遺失：雲端已套用，手機只看到斷線。
        cloud.loseNextResponse = true
        repository.flushOnlineDecisions()

        assertEquals(listOf(id), cloud.appliedIds)
        val failed = draftUi()
        assertEquals("斷線要回到原文", original, failed.letters.single().subject)
        assertEquals("建議還在", SuggestionState.SUGGESTION_STATE_PENDING, failed.suggestions.single().state)
        assertEquals(MutationSyncState.REJECTED, failed.letterSync.getValue(letterId).state)
        assertEquals(MutationRejection.OTHER, failed.letterSync.getValue(letterId).rejection)
        assertEquals(OnlineActionPhase.FAILED, editor.onlineSuggestionDecisionFor(letterId)?.phase)
        // 斷線是「留在原地等重試」：不能留補拉記號，否則下次開稿的補拉會把這一筆靜默成雲端那一版。
        assertFalse("斷線不能留補拉記號", editor.needsRefresh(draftId))
        val reopenedView = draftUi()
        assertEquals("重新訂閱也還是原文", original, reopenedView.letters.single().subject)
        assertEquals(SuggestionState.SUGGESTION_STATE_PENDING, reopenedView.suggestions.single().state)

        assertTrue(repository.retryRejected(id) is RetryOutcome.Retried)
        assertEquals("同一個 id 重送", listOf(id, id), cloud.sentIds)
        assertEquals("同一個 id 只生效一次", listOf(id), cloud.appliedIds)
        assertNull(editor.onlineSuggestionDecisionFor(letterId))
        assertEquals(proposed, draftUi().letters.single().subject)
        assertEquals(SuggestionState.SUGGESTION_STATE_ACCEPTED, draftUi().suggestions.single().state)
        assertTrue(vault.legacyWrites().isEmpty())
    }

    @Test
    fun `別台先改了信稿，採用被拒後回到原文並補拉雲端內容，同一個 id 不再留重試`() = runBlocking {
        seed()
        val id = requireNotNull(
            repository.suggestionDecisionOnline(suggestionId, SuggestionDecisionKind.SUGGESTION_DECISION_KIND_ACCEPT),
        )
        clock.now += UndoWindow.WINDOW_MS
        cloud.changeLetterElsewhere(letterId, subject = "別台改過的主旨")
        repository.flushOnlineDecisions()

        val rejected = draftUi()
        assertEquals("回到原文後以雲端最新內容為準", "別台改過的主旨", rejected.letters.single().subject)
        assertEquals(MutationSyncState.REJECTED, rejected.letterSync.getValue(letterId).state)
        assertEquals(MutationRejection.VERSION_CONFLICT, rejected.letterSync.getValue(letterId).rejection)
        assertTrue(vault.legacyWrites().isEmpty())

        // 同一個 id 重送只會拿到同一張衝突回執：不再留重試圖示，停在雲端那一版。
        repository.retryRejected(id)
        assertEquals(listOf(id, id), cloud.sentIds)
        assertEquals(emptyList<String>(), cloud.appliedIds)
        assertNull(editor.onlineSuggestionDecisionFor(letterId))
        assertEquals("別台改過的主旨", draftUi().letters.single().subject)
        assertEquals(MutationSyncState.SYNCED, draftUi().letterSync.getValue(letterId).state)
    }

    @Test
    fun `明確拒絕回到原文，重試同一筆沒有成功才算結束`() = runBlocking {
        seed()
        val id = requireNotNull(
            repository.suggestionDecisionOnline(suggestionId, SuggestionDecisionKind.SUGGESTION_DECISION_KIND_ACCEPT),
        )
        clock.now += UndoWindow.WINDOW_MS
        cloud.failNext = ApiException("bad_request", 400, "看不懂")
        repository.flushOnlineDecisions()

        assertEquals(MutationRejection.INVALID_INPUT, draftUi().letterSync.getValue(letterId).rejection)
        assertEquals(original, draftUi().letters.single().subject)
        assertTrue(repository.retryRejected(id) is RetryOutcome.Retried)
        assertEquals(listOf(id, id), cloud.sentIds)
        assertEquals(listOf(id), cloud.appliedIds)
        assertEquals(proposed, draftUi().letters.single().subject)
    }

    // ------------------------------------------------------------ 沒網路、版號不對

    @Test
    fun `沒網路兩個入口都按不下去，不進佇列也不動信稿`() = runBlocking {
        seed()
        network.setOnline(false)
        val availability = repository.suggestionActions(suggestionId)
        assertFalse(availability.accept)
        assertFalse(availability.keepOriginal)
        assertNull(repository.suggestionDecisionOnline(suggestionId, SuggestionDecisionKind.SUGGESTION_DECISION_KIND_ACCEPT))
        assertNull(repository.suggestionDecisionOnline(suggestionId, SuggestionDecisionKind.SUGGESTION_DECISION_KIND_KEEP_ORIGINAL))
        assertEquals(original, draftUi().letters.single().subject)
        assertEquals(SuggestionState.SUGGESTION_STATE_PENDING, vault.suggestion(suggestionId)!!.state)
        assertTrue(vault.legacyWrites().isEmpty())
        clock.now += UndoWindow.WINDOW_MS
        assertNull(repository.flushOnlineDecisions())
        assertTrue(cloud.sentIds.isEmpty())
    }

    @Test
    fun `採用只在信稿還停在建議那一版時才按得下去，保留原文照樣可以`() = runBlocking {
        seed()
        // 別台先把信稿改了一版：採用會撞版本，畫面就不該亮。
        cloud.changeLetterElsewhere(letterId, subject = "別台改過的主旨")
        repository.refreshDraft(draftId)
        val availability = repository.suggestionActions(suggestionId)
        assertFalse("版號對不上就不能採用", availability.accept)
        assertTrue("保留原文只改建議狀態，還是可以按", availability.keepOriginal)
        assertNull(repository.suggestionDecisionOnline(suggestionId, SuggestionDecisionKind.SUGGESTION_DECISION_KIND_ACCEPT))
        assertTrue(vault.legacyWrites().isEmpty())
    }

    @Test
    fun `同一封信同時只有一個決定在路上`() = runBlocking {
        seed()
        requireNotNull(repository.suggestionDecisionOnline(suggestionId, SuggestionDecisionKind.SUGGESTION_DECISION_KIND_ACCEPT))
        val availability = repository.suggestionActions(suggestionId)
        assertFalse(availability.accept)
        assertFalse(availability.keepOriginal)
        assertNull(repository.suggestionDecisionOnline(suggestionId, SuggestionDecisionKind.SUGGESTION_DECISION_KIND_KEEP_ORIGINAL))
    }

    // ------------------------------------------------------------ 背景補拉碰到送出中

    @Test
    fun `背景補拉剛好拉到舊內容，信稿以採用中的動作為準，回覆後換成雲端內容`() = runBlocking {
        seed()
        val id = requireNotNull(
            repository.suggestionDecisionOnline(suggestionId, SuggestionDecisionKind.SUGGESTION_DECISION_KIND_ACCEPT),
        )
        clock.now += UndoWindow.WINDOW_MS
        cloud.gate = CompletableDeferred()
        val job = async(Dispatchers.IO) { repository.flushOnlineDecisions() }
        waitUntil { editor.onlineSuggestionDecisionFor(letterId)?.phase == OnlineActionPhase.SENDING }

        // 同時背景補拉：雲端這一刻還是原本主旨，畫面仍以使用者的動作為準。
        repository.refreshDraft(draftId)
        assertEquals(proposed, draftUi().letters.single().subject)

        cloud.gate?.complete(Unit)
        job.await()
        assertEquals(proposed, draftUi().letters.single().subject)
        assertEquals(3L, draftUi().letters.single().revision)
        assertEquals(listOf(id), cloud.appliedIds)
    }

    // ------------------------------------------------------------ 換帳號

    @Test
    fun `做到一半換帳號，回覆晚到不寫進新帳號`() = runBlocking {
        seed()
        val id = requireNotNull(
            repository.suggestionDecisionOnline(suggestionId, SuggestionDecisionKind.SUGGESTION_DECISION_KIND_ACCEPT),
        )
        clock.now += UndoWindow.WINDOW_MS
        cloud.gate = CompletableDeferred()
        val job = async(Dispatchers.IO) { repository.flushOnlineDecisions() }
        waitUntil { editor.onlineSuggestionDecisionFor(letterId)?.phase == OnlineActionPhase.SENDING }

        val vaultB = testVault(clock, taipei)
        val cloudB = DecisionCloud()
        val editorB = DraftEditor(vaultB, cloudB, clock, schedule = {})
        val repositoryB = buildRepository(vaultB, cloudB, editorB, workspaceB = "ws_b", draftB = "draft_b")
        val draftB = seeded("ws_b", "draft_b", "letter_b", "乙的主旨")
        vaultB.saveDraft(draftB)
        vaultB.saveSuggestion(
            suggestion {
                workspaceId = "ws_b"
                letterId = "letter_b"
                suggestionId = "sugg_b"
                field = LetterField.LETTER_FIELD_SUBJECT
                baseRevision = 2
                originalText = "乙的主旨"
                proposedText = "乙的建議"
                state = SuggestionState.SUGGESTION_STATE_PENDING
            },
        )
        cloudB.seed(
            draftB,
            DecisionCloud.CloudSuggestion(
                suggestionId = "sugg_b",
                letterId = "letter_b",
                field = LetterField.LETTER_FIELD_SUBJECT,
                paragraphIndex = 0,
                baseRevision = 2,
                proposedText = "乙的建議",
            ),
        )

        cloud.gate?.complete(Unit)
        job.await()
        assertEquals(proposed, vault.letter(letterId)!!.subject)
        // 新帳號什麼都沒變、也沒收到舊帳號的決定。
        assertEquals("乙的主旨", vaultB.letter("letter_b")!!.subject)
        assertEquals(SuggestionState.SUGGESTION_STATE_PENDING, vaultB.suggestion("sugg_b")!!.state)
        assertEquals("乙的主旨", repositoryB.draft("draft_b").first()!!.letters.single().subject)
        assertTrue(cloudB.sentIds.isEmpty())
        assertEquals(listOf(id), cloud.appliedIds)
    }

    // ------------------------------------------------------------ 同一份草稿連做兩個決定

    @Test
    fun `同一份草稿連做兩個決定，第二個的補拉不能把第一個靜默成已採用`() = runBlocking {
        seedTwoLetters()
        // 第一封：採用。雲端收下了，回應在路上遺失（網路仍在線）。
        val first = requireNotNull(
            repository.suggestionDecisionOnline(suggestionId, SuggestionDecisionKind.SUGGESTION_DECISION_KIND_ACCEPT),
        )
        clock.now += UndoWindow.WINDOW_MS
        cloud.loseNextResponse = true
        repository.flushOnlineDecisions()
        assertEquals(listOf(first), cloud.appliedIds)
        assertEquals("第一封回到原文", original, draftUi().letters.single { it.letterId == letterId }.subject)
        assertFalse("斷線不留補拉記號", editor.needsRefresh(draftId))

        // 第二封保留原文、雲端收下：成功後補拉整份草稿一次。
        val second = requireNotNull(
            repository.suggestionDecisionOnline(secondSuggestionId, SuggestionDecisionKind.SUGGESTION_DECISION_KIND_KEEP_ORIGINAL),
        )
        clock.now += UndoWindow.WINDOW_MS
        repository.flushOnlineDecisions()
        assertEquals(listOf(first, second), cloud.appliedIds)

        val after = draftUi()
        assertEquals(
            "第一封要停在原文，不能被第二個決定的補拉套成已採用",
            original,
            after.letters.single { it.letterId == letterId }.subject,
        )
        assertEquals("失敗列還是指向第一個決定", first, after.letterSync.getValue(letterId).clientMutationId)
        assertEquals(MutationSyncState.REJECTED, after.letterSync.getValue(letterId).state)

        // 用原本的 client_mutation_id 重送，拿到回執才換成採用的內容。
        assertTrue(repository.retryRejected(first) is RetryOutcome.Retried)
        assertEquals("同一個 id 重送", listOf(first, second, first), cloud.sentIds)
        assertEquals("雲端只生效一次", listOf(first, second), cloud.appliedIds)
        assertEquals(proposed, draftUi().letters.single { it.letterId == letterId }.subject)
        assertEquals(MutationSyncState.SYNCED, draftUi().letterSync.getValue(letterId).state)
    }

    // ------------------------------------------------------------ 送出被取消

    @Test
    fun `送出被取消不能卡在送出中，回到原狀可以重試同一筆`() = runBlocking {
        seed()
        val id = requireNotNull(
            repository.suggestionDecisionOnline(suggestionId, SuggestionDecisionKind.SUGGESTION_DECISION_KIND_ACCEPT),
        )
        clock.now += UndoWindow.WINDOW_MS
        cloud.gate = CompletableDeferred()
        val job = async(Dispatchers.IO) { repository.flushOnlineDecisions() }
        waitUntil { editor.onlineSuggestionDecisionFor(letterId)?.phase == OnlineActionPhase.SENDING }
        job.cancel()
        job.join()
        cloud.gate = null

        assertEquals("取消不能停在送出中", OnlineActionPhase.FAILED, editor.onlineSuggestionDecisionFor(letterId)?.phase)
        val afterCancel = draftUi()
        assertEquals("回到原文", original, afterCancel.letters.single().subject)
        assertEquals(MutationSyncState.REJECTED, afterCancel.letterSync.getValue(letterId).state)
        assertFalse("是等重試，不是等補拉", editor.needsRefresh(draftId))

        assertTrue("取消之後還按得下去", repository.retryRejected(id) is RetryOutcome.Retried)
        assertEquals(listOf(id), cloud.appliedIds)
        assertEquals(proposed, draftUi().letters.single().subject)
    }

    // ------------------------------------------------------------ 升級前的舊列

    @Test
    fun `升級前留在佇列的建議決定照舊送完，不丟`() = runBlocking {
        seed()
        // 升級前留在資料庫裡的舊列；正式程式沒有新增入口，只有測試會直接寫這一張表（票 #112）。
        val id = legacyDecisionRow(SuggestionDecisionKind.SUGGESTION_DECISION_KIND_ACCEPT)
        clock.now += UndoWindow.WINDOW_MS

        val flushed = sender.drain()
        assertEquals(1, flushed.sent)
        assertEquals(listOf(id), cloud.appliedIds)
        assertTrue("舊列送完就離開佇列", vault.legacyWrites().isEmpty())
        assertEquals(proposed, vault.letter(letterId)!!.subject)
        assertEquals(SuggestionState.SUGGESTION_STATE_ACCEPTED, vault.suggestion(suggestionId)!!.state)
        // 舊列送完、建議已經有結果：兩個入口都不再亮。
        assertFalse(repository.suggestionActions(suggestionId).accept)
    }

    // ---------------------------------------------------- 重開後不自動補送（退修第 2 輪）

    /**
     * 第一次送出 503、雲端沒有生效（本機也沒有佇列）。重開後只跑啟動補拉、使用者沒有按重試，
     * 就必須零 POST：建議決定在雲端是另一個物件、`GET /draft` 看不到它，重開時沒有唯讀的
     * 「問結果」可用，自動補送等於把沒生效的決定送出去（離線佇列從後門回來）。
     * 要送就等使用者自己按「再送一次」。
     */
    @Test
    fun reviewNoAutomaticFirstApply() = runBlocking {
        seed()
        val id = requireNotNull(
            repository.suggestionDecisionOnline(suggestionId, SuggestionDecisionKind.SUGGESTION_DECISION_KIND_ACCEPT),
        )
        clock.now += UndoWindow.WINDOW_MS
        cloud.failNext = ApiException("upstream_unavailable", 503, "忙碌中")
        repository.flushOnlineDecisions()
        assertEquals("第一次 503：本機記下被拒，沒有生效", listOf(id), cloud.sentIds)
        assertTrue(cloud.appliedIds.isEmpty())
        assertEquals(original, vault.letter(letterId)!!.subject)
        assertTrue("連不上不排隊", vault.legacyWrites().isEmpty())

        restart()
        editor.refreshPendingDrafts()
        editor.refreshPendingDrafts()

        assertEquals(
            "重開沒按重試：POST 次數、生效次數、信稿主旨都不能變",
            listOf(1, 0, original),
            listOf(cloud.sentIds.size, cloud.appliedIds.size, vault.letter(letterId)!!.subject),
        )
        assertEquals(SuggestionState.SUGGESTION_STATE_PENDING, draftUi().suggestions.single().state)
    }

    // ------------------------------------------------------------ 測試資料

    private fun draftUi() = runBlocking { repository.draft(draftId).first()!! }

    /** 程序被殺再開：同一個資料庫，新的編輯器、送出器與資料入口。 */
    private fun restart() {
        editor = DraftEditor(vault, cloud, clock, schedule = {})
        sender = LegacyWriteDrain(
            vault = vault,
            api = cloud,
            clock = clock,
            onReceipt = { mutation, receipt -> editor.applyReceipt(mutation, receipt) },
            onRejected = { mutation, revision -> editor.onMutationRejected(mutation, revision) },
        )
        repository = reopen()
    }

    private fun reopen(): MissyRepository {
        val reopenedEditor = DraftEditor(vault, cloud, clock, schedule = {})
        return buildRepository(vault, cloud, reopenedEditor)
    }

    /** 升級前那一筆建議決定：preimage 是當時那封信（送出的版本照它）。 */
    private fun legacyDecisionRow(kind: SuggestionDecisionKind): String {
        val id = "cm_legacy_$suggestionId"
        val letter = requireNotNull(vault.letter(letterId))
        val body = Mutations.suggestionDecision(Mutations.ref(workspace, id, suggestionId, 0), suggestionId, kind)
        vault.seedLegacyWrite(
            PendingMutation(id, suggestionId, MutationRoute.SUGGESTION_DECISION, ProtoJson.write(body)),
            preImageJson = ProtoJson.write(letter),
            field = "suggestion",
        )
        return id
    }

    private fun seed() {
        val seeded = seeded(workspace, draftId, letterId, original)
        vault.saveDraft(seeded)
        vault.saveSuggestion(localSuggestion(workspace, letterId, suggestionId))
        cloud.seed(seeded, cloudSuggestion(letterId, suggestionId))
    }

    /** 同一份草稿有兩封各有一個建議：連做兩個決定是日常路徑，不是競態。 */
    private fun seedTwoLetters() {
        val one = seeded(workspace, draftId, letterId, original)
        val both = one.toBuilder()
            .addLetters(
                letter {
                    this.workspaceId = this@SuggestionDecisionOnlineTest.workspace
                    this.draftId = this@SuggestionDecisionOnlineTest.draftId
                    this.letterId = secondLetterId
                    channel = LetterChannel.LETTER_CHANNEL_EMAIL
                    subject = secondOriginal
                    revision = 2
                    paragraphs.add(letterParagraph { text = "第二段" })
                },
            )
            .build()
        vault.saveDraft(both)
        vault.saveSuggestion(localSuggestion(workspace, letterId, suggestionId))
        vault.saveSuggestion(localSuggestion(workspace, secondLetterId, secondSuggestionId))
        cloud.seed(both, cloudSuggestion(letterId, suggestionId))
        cloud.suggestions[secondSuggestionId] = cloudSuggestion(secondLetterId, secondSuggestionId)
    }

    private fun localSuggestion(workspaceId: String, letterId: String, suggestionId: String) =
        suggestion {
            this.workspaceId = workspaceId
            this.letterId = letterId
            this.suggestionId = suggestionId
            field = LetterField.LETTER_FIELD_SUBJECT
            baseRevision = 2
            originalText = original
            proposedText = proposed
            state = SuggestionState.SUGGESTION_STATE_PENDING
        }

    private fun cloudSuggestion(
        letterId: String,
        suggestionId: String,
        proposedText: String = proposed,
    ) = DecisionCloud.CloudSuggestion(
        suggestionId = suggestionId,
        letterId = letterId,
        field = LetterField.LETTER_FIELD_SUBJECT,
        paragraphIndex = 0,
        baseRevision = 2,
        proposedText = proposedText,
    )

    private fun seeded(
        workspaceId: String,
        draftId: String,
        letterId: String,
        subject: String,
    ): Draft = Draft.newBuilder()
        .setWorkspaceId(workspaceId)
        .setDraftId(draftId)
        .setRecordingId("rec_$draftId")
        .setRevision(1)
        .setSummary(summary { conclusion = "客戶有興趣" })
        .addLetters(
            letter {
                this.workspaceId = workspaceId
                this.draftId = draftId
                this.letterId = letterId
                channel = LetterChannel.LETTER_CHANNEL_EMAIL
                this.subject = subject
                revision = 2
                paragraphs.add(letterParagraph { text = "第一段" })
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
        val dir = TestDatabaseDirs.newDir("suggestion-online-")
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
