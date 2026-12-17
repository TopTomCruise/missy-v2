package com.toptomcruise.missy.v2.data.state

import com.toptomcruise.missy.v2.data.seedLegacyWrite
import com.toptomcruise.missy.v2.data.draft.MutationRoute
import com.toptomcruise.missy.v2.data.draft.Mutations
import com.toptomcruise.missy.v2.data.undo
import com.toptomcruise.missy.v2.data.editLetterField
import com.toptomcruise.missy.v2.data.editAttachment
import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.Letter
import com.toptomcruise.missy.v2.LetterEdit
import com.toptomcruise.missy.v2.LetterField
import com.toptomcruise.missy.v2.Receipt
import com.toptomcruise.missy.v2.ReceiptStatus
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.account.TestDatabaseDirs
import com.toptomcruise.missy.v2.data.auth.AuthRepository
import com.toptomcruise.missy.v2.data.auth.SessionAccess
import com.toptomcruise.missy.v2.data.auth.SessionPair
import com.toptomcruise.missy.v2.data.db.Recording_session
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.draft.DraftEditor
import com.toptomcruise.missy.v2.data.draft.LetterActionKind
import com.toptomcruise.missy.v2.data.draft.MutationRejection
import com.toptomcruise.missy.v2.data.draft.LegacyWriteDrain
import com.toptomcruise.missy.v2.data.draft.LegacyWriteStatus
import com.toptomcruise.missy.v2.data.draft.OnlineActionPhase
import com.toptomcruise.missy.v2.data.draft.PendingMutation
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
import com.toptomcruise.missy.v2.letterAttachment
import com.toptomcruise.missy.v2.letterParagraph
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.IOException
import java.time.Instant
import java.time.ZoneId

/**
 * 票 #110：信稿改字（LETTER_EDIT）與附件（LETTER_ATTACHMENT）改成連網送出。
 *
 * 只走 MissyRepository／DraftEditor 的對外函式與 Vault／假雲端的公開結果，不碰內部佇列表。
 * 畫面上「可按 ⇔ 會收下」那一條由 `LetterActionRulePropertyTest` 用同一個檢查驗；
 * 畫面的每一個入口由 `LetterActionEntryPointRuleTest` 列舉。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class LetterOnlineActionTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val taipei = ZoneId.of("Asia/Taipei")
    private val clock = FixedClock(Instant.parse("2026-12-14T00:00:00Z").toEpochMilli()) // 12月14日 08:00
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val tempDirs = mutableListOf<java.io.File>()
    private val network = FakeNetwork()

    private lateinit var vault: Vault
    private lateinit var cloud: LetterCloud
    private lateinit var editor: DraftEditor
    private lateinit var sender: LegacyWriteDrain
    private lateinit var repository: MissyRepository

    private val workspace = "ws_letters"
    private val draftId = "draft_letters"
    private val letterId = "letter_email"
    private val lineId = "letter_line"

    @Before
    fun setUp() {
        RecordingRuntime.reset()
        RecorderState.capturing = false
        vault = testVault(clock, taipei)
        cloud = LetterCloud()
        editor = DraftEditor(vault, cloud, clock, schedule = {})
        sender = LegacyWriteDrain(
            vault = vault,
            api = cloud,
            clock = clock,
            onReceipt = { mutation, receipt -> editor.applyReceipt(mutation, receipt) },
            onRejected = { mutation, revision -> editor.onMutationRejected(mutation, revision) },
        )
        repository = buildRepository(vault, cloud, editor, workspace, draftId)
    }

    @After
    fun tearDown() {
        scope.cancel()
        tempDirs.forEach { it.deleteRecursively() }
        RecordingRuntime.reset()
        RecorderState.capturing = false
    }

    // ------------------------------------------------------------ 行為 1：按下立刻變、4 秒內復原

    @Test
    fun `有網路改主旨立刻看到新的那句，4 秒內復原什麼都不送也不進佇列`() = runBlocking {
        seed()
        assertEquals("原本的主旨", shownDraft().letters.single().subject)

        val id = requireNotNull(repository.letterActionOnline(letterId, LetterActionKind.SUBJECT, text = "新的主旨"))

        // 畫面：信稿就是新的主旨；資料庫：一個字都沒動；佇列：沒有這一筆。
        assertEquals("新的主旨", shownDraft().letters.single().subject)
        assertEquals("不先寫本機信稿", "原本的主旨", storedLetter().subject)
        assertTrue("不進離線佇列", vault.legacyWrites().isEmpty())

        assertTrue(repository.undo(id))
        assertEquals("原本的主旨", shownDraft().letters.single().subject)
        // 過了 4 秒也不會送：復原等於沒有按過。
        clock.now += UndoWindow.WINDOW_MS
        assertNull(repository.flushOnlineLetterActions())
        assertTrue(cloud.sentIds.isEmpty())
        assertTrue(vault.legacyWrites().isEmpty())
    }

    @Test
    fun `4 秒後送出成功，本機信稿換成雲端版號與新內容，佇列不起變化`() = runBlocking {
        seed()
        val id = requireNotNull(repository.letterActionOnline(letterId, LetterActionKind.SUBJECT, text = "新的主旨"))
        clock.now += UndoWindow.WINDOW_MS

        val flush = repository.flushOnlineLetterActions()
        assertNull("沒有還要等的復原窗", flush)
        assertEquals(listOf(id), cloud.sentIds)
        assertEquals(listOf(id), cloud.appliedIds)
        assertEquals("雲端送出的就是同一筆 client_mutation_id", id, cloud.attempts.single().clientMutationId)
        assertEquals("新的主旨", storedLetter().subject)
        assertEquals("版號照雲端回執前進", 2L, storedLetter().revision)
        assertTrue("不進離線佇列", vault.legacyWrites().isEmpty())
        val shown = shownDraft().letters.single()
        assertEquals("新的主旨", shown.subject)
        assertEquals(MutationSyncState.SYNCED, shownDraft().letterSync.getValue(letterId).state)
    }

    // ------------------------------------------------------------ 行為 2：沒網路

    @Test
    fun `沒網路時按不下去，不進佇列也不動信稿`() = runBlocking {
        seed()
        network.setOnline(false)
        assertNull(repository.letterActionOnline(letterId, LetterActionKind.SUBJECT, text = "新的主旨"))
        assertNull(repository.letterActionOnline(letterId, LetterActionKind.BODY, text = "新的內文"))
        assertNull(repository.letterActionOnline(letterId, LetterActionKind.ATTACHMENT_ADD, attachmentId = "att_new", fileName = "新檔.pdf", sizeBytes = 10))
        assertEquals("原本的主旨", shownDraft().letters.single().subject)
        assertTrue(vault.legacyWrites().isEmpty())
        clock.now += UndoWindow.WINDOW_MS
        assertNull(repository.flushOnlineLetterActions())
        assertTrue(cloud.sentIds.isEmpty())
    }

    // ------------------------------------------------------------ 行為 3：斷線與重試

    @Test
    fun `斷線送出回到原內容留重試，重試同一個 id 雲端只生效一次`() = runBlocking {
        seed()
        val id = requireNotNull(repository.letterActionOnline(letterId, LetterActionKind.SUBJECT, text = "新的主旨"))
        clock.now += UndoWindow.WINDOW_MS

        // 回應遺失：雲端已套用，手機只看到斷線。
        cloud.loseNextResponse = true
        repository.flushOnlineLetterActions()
        assertEquals(listOf(id), cloud.appliedIds)
        // 失敗不寫本機：本機還是原本的主旨（之後的補拉是另一回事，雲端其實已經套用了）。
        assertEquals("要回到原本的主旨", "原本的主旨", storedLetter().subject)
        assertEquals("斷線要回到原本的主旨", "原本的主旨", shownDraft().letters.single().subject)
        val failed = shownDraft().letterSync.getValue(letterId)
        assertEquals(MutationSyncState.REJECTED, failed.state)
        assertTrue("信稿卡上只給重試", failed.onlineAction)
        assertEquals(MutationRejection.OTHER, failed.rejection)

        // 重試用同一個 id：雲端只生效一次，信稿最後是新的主旨。
        assertTrue(repository.retryOnlineLetterNow(id))
        assertEquals(listOf(id, id), cloud.sentIds)
        assertEquals("同一個 id 只生效一次", listOf(id), cloud.appliedIds)
        assertEquals("新的主旨", shownDraft().letters.single().subject)
        assertEquals(MutationSyncState.SYNCED, shownDraft().letterSync.getValue(letterId).state)
        assertTrue("沒有進離線佇列", vault.legacyWrites().isEmpty())
    }

    @Test
    fun `被拒回到雲端最新內容，重試換新 id 並用最新 base 送，兩台改的兩欄都留下`() = runBlocking {
        seed()
        val id = requireNotNull(repository.letterActionOnline(letterId, LetterActionKind.SUBJECT, text = "甲改的主旨"))
        clock.now += UndoWindow.WINDOW_MS
        // 別台先改了同一封的內文：版號前進到 2，手機手上還是第 1 版。
        cloud.editExternally(LetterField.LETTER_FIELD_BODY, "乙改的內文")
        repository.flushOnlineLetterActions()

        val rejected = shownDraft()
        assertEquals("被拒要先回到雲端內容", "原本的主旨", rejected.letters.single().subject)
        assertEquals("別台的內文要留下", "乙改的內文", rejected.letters.single().paragraphsList.single().text)
        assertEquals("補拉後的版號", 2L, rejected.letters.single().revision)
        assertEquals(MutationRejection.VERSION_CONFLICT, rejected.letterSync.getValue(letterId).rejection)
        assertTrue("沒有進離線佇列", vault.legacyWrites().isEmpty())

        assertTrue(repository.retryOnlineLetterNow(id))
        val retried = cloud.sentIds.last()
        assertFalse("版本衝突換新 id，不然只會拿回同一張拒絕回執", retried == id)
        assertEquals(listOf(retried), cloud.appliedIds)
        val applied = shownDraft().letters.single()
        assertEquals("甲改的主旨", applied.subject)
        assertEquals("乙改的內文", applied.paragraphsList.single().text)
        assertEquals(3L, applied.revision)
        val onCloud = cloud.draft!!.lettersList.single()
        assertEquals("甲改的主旨", onCloud.subject)
        assertEquals("乙改的內文", onCloud.paragraphsList.single().text)
    }

    // ------------------------------------------------------------ 行為 4：送出中、App 被殺

    @Test
    fun `送出中 App 被關，重開後信稿以雲端為準，不會只做一半`() = runBlocking {
        seed()
        val id = requireNotNull(repository.letterActionOnline(letterId, LetterActionKind.SUBJECT, text = "新的主旨"))
        clock.now += UndoWindow.WINDOW_MS
        val gate = CompletableDeferred<Unit>()
        cloud.gate = gate
        cloud.dropResponseFor = id
        // 雲端套用完了、回應還沒回來，這個程序被關掉。
        val job = async(Dispatchers.IO) { runCatching { repository.flushOnlineLetterActions() } }
        waitUntil { editor.onlineLetterAction(letterId)?.phase == OnlineActionPhase.SENDING }
        gate.complete(Unit)
        job.await()
        assertTrue(cloud.appliedIds.contains(id))

        // 等同程序被殺：新的編輯器只看資料庫；待補拉記號讓開稿時再補一次。
        val reopened = reopen()
        assertEquals("本機沒有留下半套狀態", "原本的主旨", reopened.draft(draftId).first()!!.letters.single().subject)
        reopened.refreshDraft(draftId)
        assertEquals("重開後信稿是雲端的內容", "新的主旨", reopened.draft(draftId).first()!!.letters.single().subject)
        job.cancel()
    }

    @Test
    fun `打字中途斷網 App 被殺再開，打的字還在，連回來才送得出去`() = runBlocking {
        seed()
        network.setOnline(false)
        repository.setLetterDraftText(letterId, LetterField.LETTER_FIELD_BODY, "打到一半的內文")
        assertFalse("沒網路不能送", repository.letterActions(letterId).allows(LetterActionKind.BODY))

        // App 被殺：同一個資料庫、全新的資料入口與編輯器。
        val reopened = reopen()
        assertEquals("打的字要留在本機", "打到一半的內文", reopened.letterDraftText(letterId, LetterField.LETTER_FIELD_BODY))
        assertFalse("還是沒網路", reopened.letterActions(letterId).allows(LetterActionKind.BODY))

        // 連回來：內容原封不動，按下才真的送出去。
        network.setOnline(true)
        assertTrue(reopened.letterActions(letterId).allows(LetterActionKind.BODY))
        val id = requireNotNull(
            reopened.letterActionOnline(
                letterId,
                LetterActionKind.BODY,
                text = reopened.letterDraftText(letterId, LetterField.LETTER_FIELD_BODY).orEmpty(),
            ),
        )
        clock.now += UndoWindow.WINDOW_MS
        reopened.flushOnlineLetterActions()
        assertEquals(listOf(id), cloud.appliedIds)
        assertEquals("打到一半的內文", cloud.draft!!.lettersList.single().paragraphsList.single().text)
    }

    // ------------------------------------------------------------ 行為 5：附件

    @Test
    fun `加附件與移除附件也是按下立刻變、四秒內復原什麼都不送`() = runBlocking {
        seed(withAttachment = true)
        val add = requireNotNull(
            repository.letterActionOnline(
                letterId,
                LetterActionKind.ATTACHMENT_ADD,
                attachmentId = "att_new",
                fileName = "新檔.pdf",
                sizeBytes = 20,
            ),
        )
        assertEquals("按下就要看到新附件", listOf("舊檔.pdf", "新檔.pdf"), attachmentNames())
        assertTrue(repository.undo(add))
        assertEquals("復原後只剩舊附件", listOf("舊檔.pdf"), attachmentNames())

        val remove = requireNotNull(
            repository.letterActionOnline(letterId, LetterActionKind.ATTACHMENT_REMOVE, attachmentId = "att_old"),
        )
        assertEquals("按下就要看不到", emptyList<String>(), attachmentNames())
        assertTrue(repository.undo(remove))
        assertEquals(listOf("舊檔.pdf"), attachmentNames())

        clock.now += UndoWindow.WINDOW_MS
        assertNull(repository.flushOnlineLetterActions())
        assertTrue("收回的都不送", cloud.sentIds.isEmpty())
        assertTrue(vault.legacyWrites().isEmpty())
    }

    @Test
    fun `附件送出成功才寫回本機，移除留 tombstone`() = runBlocking {
        seed(withAttachment = true)
        val remove = requireNotNull(
            repository.letterActionOnline(letterId, LetterActionKind.ATTACHMENT_REMOVE, attachmentId = "att_old"),
        )
        clock.now += UndoWindow.WINDOW_MS
        repository.flushOnlineLetterActions()
        assertEquals(listOf(remove), cloud.appliedIds)
        assertEquals(
            "人移除的附件留 tombstone",
            com.toptomcruise.missy.v2.AttachmentState.ATTACHMENT_STATE_REMOVED_BY_HUMAN,
            storedLetter().attachmentsList.single().state,
        )
        assertEquals(listOf("舊檔.pdf"), cloud.draft!!.lettersList.single().attachmentsList.map { it.fileName })
        assertEquals(2L, storedLetter().revision)
    }

    @Test
    fun `同一封信同時只能有一筆在路上，復原後才能排下一個`() = runBlocking {
        seed()
        val id = requireNotNull(repository.letterActionOnline(letterId, LetterActionKind.SUBJECT, text = "新的主旨"))
        assertNull(
            "等待復原時不能再排第二個動作",
            repository.letterActionOnline(letterId, LetterActionKind.BODY, text = "新的內文"),
        )
        assertTrue(repository.undo(id))
        assertNotNull(
            "復原後就能排另一個動作",
            repository.letterActionOnline(letterId, LetterActionKind.BODY, text = "新的內文"),
        )
    }

    // ------------------------------------------------------------ 多選附件：整批送出、重試只生效一次

    @Test
    fun `一次選多個附件整批送出，中途回應遺失重試時每個檔案只生效一次`() = runBlocking {
        seed()
        val first = requireNotNull(
            repository.letterActionOnline(
                letterId, LetterActionKind.ATTACHMENT_ADD,
                attachmentId = "att_a", fileName = "a.pdf", sizeBytes = 10,
            ),
        )
        val second = requireNotNull(
            repository.letterActionOnline(
                letterId, LetterActionKind.ATTACHMENT_ADD,
                attachmentId = "att_b", fileName = "b.pdf", sizeBytes = 20,
            ),
        )
        assertEquals("同一次選的檔案併進同一批", first, second)
        assertEquals(
            "按下就要都看到",
            listOf("a.pdf", "b.pdf"),
            shownDraft().letters.single().attachmentsList.map { it.fileName },
        )

        clock.now += UndoWindow.WINDOW_MS
        // 第二個檔案雲端收下了，回應在途中遺失。
        cloud.dropResponseFor = "$first-1"
        repository.flushOnlineLetterActions()
        assertEquals("兩個檔案都套用了", setOf(first, "$first-1"), cloud.appliedIds.toSet())
        assertEquals("回應遺失不先寫本機", emptyList<String>(), storedLetter().attachmentsList.map { it.fileName })
        assertEquals(MutationSyncState.REJECTED, shownDraft().letterSync.getValue(letterId).state)

        // 同一個 id 重試：前面的拿回同一張回執，雲端每個檔案只生效一次。
        cloud.dropResponseFor = null
        assertTrue(repository.retryOnlineLetterNow(first))
        // a 已經拿到回執：重試只補送回應遺失的那一個（同一個 id，雲端拿回同一張回執）。
        assertEquals(listOf(first, "$first-1", "$first-1"), cloud.sentIds)
        assertEquals("每個檔案只生效一次", setOf(first, "$first-1"), cloud.appliedIds.toSet())
        assertEquals(
            listOf("a.pdf", "b.pdf"),
            storedLetter().attachmentsList.map { it.fileName },
        )
        assertEquals(MutationSyncState.SYNCED, shownDraft().letterSync.getValue(letterId).state)
    }

    // ------------------------------------------------------------ 退修第 2 輪：整批附件中途被拒

    @Test
    fun `中途被拒後重試只送剩下的檔案，已成功的檔案不再送一次`() = runBlocking {
        seed()
        val id = requireNotNull(
            repository.letterActionOnline(
                letterId, LetterActionKind.ATTACHMENT_ADD,
                attachmentId = "att_a", fileName = "a.pdf", sizeBytes = 10,
            ),
        )
        listOf("b" to 20L, "c" to 30L).forEach { (name, size) ->
            assertEquals(
                "同一次選的檔案併進同一批",
                id,
                repository.letterActionOnline(
                    letterId, LetterActionKind.ATTACHMENT_ADD,
                    attachmentId = "att_$name", fileName = "$name.pdf", sizeBytes = size,
                ),
            )
        }

        clock.now += UndoWindow.WINDOW_MS
        // 第二個檔案被明確拒絕（額度用完）：雲端不套用，第三個也還沒送。
        cloud.rejectAt = 2
        repository.flushOnlineLetterActions()
        assertEquals("只有第一個成功", listOf(id), cloud.appliedIds)
        assertEquals("補拉只看到第一個", listOf("a.pdf"), storedLetter().attachmentsList.map { it.fileName })
        val rejected = shownDraft().letterSync.getValue(letterId)
        assertEquals(MutationSyncState.REJECTED, rejected.state)
        assertEquals("b 被拒、c 還沒送：畫面要知道還沒送成的是這兩個", listOf("b.pdf", "c.pdf"), rejected.pendingAttachmentNames)

        // 額度回來後按重試：先補拉，再只送還沒成功的兩個（換新 id），已經收下的 a 不再送一次。
        assertTrue(repository.retryOnlineLetterNow(id))
        assertEquals(
            "每個檔案在雲端只生效一次",
            listOf("a.pdf", "b.pdf", "c.pdf"),
            cloud.appliedFileNames(),
        )
        assertEquals(
            listOf("a.pdf", "b.pdf", "c.pdf"),
            storedLetter().attachmentsList.map { it.fileName },
        )
        assertEquals(MutationSyncState.SYNCED, shownDraft().letterSync.getValue(letterId).state)
    }

    @Test
    fun `離線時再選附件不會併進等復原的那一批`() {
        seed()
        val id = requireNotNull(
            repository.letterActionOnline(
                letterId, LetterActionKind.ATTACHMENT_ADD,
                attachmentId = "att_a", fileName = "a.pdf", sizeBytes = 10,
            ),
        )
        network.setOnline(false)
        assertFalse(
            "畫面判斷不能新增",
            repository.letterActions(letterId).allows(LetterActionKind.ATTACHMENT_ADD),
        )
        assertNull(
            "start 也要回 null，不能把離線時回呼選的檔案塞進等復原的那一批",
            repository.letterActionOnline(
                letterId, LetterActionKind.ATTACHMENT_ADD,
                attachmentId = "att_b", fileName = "b.pdf", sizeBytes = 20,
            ),
        )
        assertTrue("原本那一批還在", repository.hasOnlineLetterAction(id))
    }

    @Test
    fun `補拉確認信已刪掉之後，失敗的信稿動作收掉但本機稿留著`() = runBlocking {
        seed()
        val subject = LetterField.LETTER_FIELD_SUBJECT
        repository.setLetterDraftText(letterId, subject, "還沒送出的字")
        val id = requireNotNull(repository.letterActionOnline(letterId, LetterActionKind.SUBJECT, text = "還沒送出的字"))
        // 別台把這封信刪掉了：補拉回來沒有這封。
        cloud.draft = cloud.draft!!.toBuilder().clearLetters().build()
        repository.refreshDraft(draftId)

        clock.now += UndoWindow.WINDOW_MS
        repository.flushOnlineLetterActions()
        repository.refreshDraft(draftId)

        assertTrue(repository.draft(draftId).first()!!.letterSync.isEmpty())
        assertFalse("信被刪掉之後不該留著沒有入口的動作", repository.hasOnlineLetterAction(id))
        assertEquals("還沒確認成功的本機稿要留著", "還沒送出的字", repository.letterDraftText(letterId, subject))
    }

    // ------------------------------------------------------------ 退修第 1 輪：本機稿只清屬於那一筆的版本

    @Test
    fun `放棄舊的那一筆不會清掉之後同欄打的新字`() = runBlocking {
        seed()
        // 先有這一版本機稿，才會由這次送出擁有它（拿掉「打新字解除舊歸屬」就會清掉下面的 second）。
        repository.setLetterDraftText(letterId, LetterField.LETTER_FIELD_SUBJECT, "first")
        val id = requireNotNull(repository.letterActionOnline(letterId, LetterActionKind.SUBJECT, text = "first"))
        cloud.failure = ApiException.network(IOException("failed"))
        clock.now += UndoWindow.WINDOW_MS
        repository.flushOnlineLetterActions()
        cloud.failure = null

        // 被拒之後使用者仍可在同一欄繼續打：這一版不屬於剛才那一筆。
        repository.setLetterDraftText(letterId, LetterField.LETTER_FIELD_SUBJECT, "second")
        assertTrue(repository.discardRejected(id))
        assertEquals(
            "放棄舊的那一筆只清它自己的版本，之後打的新字要留著",
            "second",
            repository.letterDraftText(letterId, LetterField.LETTER_FIELD_SUBJECT),
        )
    }

    // ------------------------------------------------------------ 背景補拉不能蓋掉失敗等重試的那一筆

    @Test
    fun `連改兩個欄位，第二筆送完的補拉不能把第一筆靜默成已完成`() = runBlocking {
        seed(withLine = true)
        // 第一封的主旨：雲端收下了，回應在路上遺失（網路仍在線）。
        val first = requireNotNull(repository.letterActionOnline(letterId, LetterActionKind.SUBJECT, text = "新的主旨"))
        clock.now += UndoWindow.WINDOW_MS
        cloud.loseNextResponse = true
        repository.flushOnlineLetterActions()
        assertEquals(listOf(first), cloud.appliedIds)
        assertEquals("第一筆回到原狀", "原本的主旨", shownDraft().letters.first { it.letterId == letterId }.subject)
        assertEquals(MutationSyncState.REJECTED, shownDraft().letterSync.getValue(letterId).state)
        assertFalse("斷線是等重試，不是等補拉", editor.needsRefresh(draftId))

        // 第二封（LINE）的內文正常送出、雲端收下：成功後會補拉整份草稿一次。
        val second = requireNotNull(repository.letterActionOnline(lineId, LetterActionKind.BODY, text = "新的 LINE 內文"))
        clock.now += UndoWindow.WINDOW_MS
        repository.flushOnlineLetterActions()
        assertEquals(listOf(first, second), cloud.appliedIds)

        val after = shownDraft()
        assertEquals(
            "第一筆要維持原狀，不能被第二筆的補拉套成已完成",
            "原本的主旨",
            after.letters.first { it.letterId == letterId }.subject,
        )
        assertEquals("失敗列還是指向第一筆", first, after.letterSync.getValue(letterId).clientMutationId)
        assertEquals(MutationSyncState.REJECTED, after.letterSync.getValue(letterId).state)
        assertEquals(
            "第二筆以雲端為準",
            "新的 LINE 內文",
            after.letters.first { it.letterId == lineId }.paragraphsList.single().text,
        )

        // 等背景補拉把那一封寫回來再重試：補拉在同一條連線上刪掉再寫回，
        // 讀的這一刻可能剛好在中間；這裡等它回來，不是放寬斷言（逾時就紅）。
        storedLetter()
        // 用原本的 client_mutation_id 重送，拿到回執才算結束；雲端只生效一次。
        assertEquals(RetryOutcome.Retried(first, null), repository.retryRejected(first))
        assertEquals("同一個 id 重送", listOf(first, second, first), cloud.sentIds)
        assertEquals("雲端只生效一次", listOf(first, second), cloud.appliedIds)
        assertEquals("新的主旨", shownDraft().letters.first { it.letterId == letterId }.subject)
        assertEquals(MutationSyncState.SYNCED, shownDraft().letterSync.getValue(letterId).state)
    }

    // ------------------------------------------------------------ 送出被取消

    @Test
    fun `送出被取消後回到原狀，可以重試同一筆，雲端只生效一次`() = runBlocking {
        seed()
        val id = requireNotNull(repository.letterActionOnline(letterId, LetterActionKind.SUBJECT, text = "新的主旨"))
        clock.now += UndoWindow.WINDOW_MS
        cloud.gate = CompletableDeferred()
        val job = async(Dispatchers.IO) { repository.flushOnlineLetterActions() }
        waitUntil { editor.onlineLetterAction(letterId)?.phase == OnlineActionPhase.SENDING }
        // 排程被換掉（WorkManager 的 REPLACE）或換帳號：送出中的協程被取消。
        job.cancel()
        job.join()
        cloud.gate = null

        assertEquals("取消不能停在送出中", OnlineActionPhase.FAILED, editor.onlineLetterAction(letterId)?.phase)
        assertEquals("回到原狀", "原本的主旨", shownDraft().letters.single().subject)
        assertEquals(MutationSyncState.REJECTED, shownDraft().letterSync.getValue(letterId).state)
        assertFalse("是等重試，不是等補拉", editor.needsRefresh(draftId))

        assertEquals("取消之後還按得下去", RetryOutcome.Retried(id, null), repository.retryRejected(id))
        assertEquals(listOf(id), cloud.appliedIds)
        assertEquals("新的主旨", shownDraft().letters.single().subject)
        assertEquals(MutationSyncState.SYNCED, shownDraft().letterSync.getValue(letterId).state)
    }

    // ------------------------------------------------------------ 行為 6：升級前的舊列

    @Test
    fun `升級前留在佇列的改字與附件照舊送完`() = runBlocking {
        seed()
        // 升級前留在資料庫裡的舊筆；正式程式沒有新增入口，只有測試會直接寫這一張表（票 #112）。
        val subject = legacyLetterEdit("舊列主旨")
        val attachment = legacyAttachmentAdd("att_old", "舊列附件.pdf", 30)
        assertEquals(2, vault.legacyWrites().count { it.status == LegacyWriteStatus.PENDING })
        clock.now += UndoWindow.WINDOW_MS

        val flushed = sender.drain()
        assertEquals(2, flushed.sent)
        assertEquals(setOf(subject, attachment), cloud.appliedIds.toSet())
        assertTrue("舊筆送完就離開佇列", vault.legacyWrites().isEmpty())
        assertEquals("舊列主旨", storedLetter().subject)
        assertEquals(listOf("舊列附件.pdf"), storedLetter().attachmentsList.map { it.fileName })
    }

    // ------------------------------------------------------------ 行為 7：換帳號

    @Test
    fun `做到一半換帳號，回覆晚到不寫進新帳號`() = runBlocking {
        seed()
        val id = requireNotNull(repository.letterActionOnline(letterId, LetterActionKind.SUBJECT, text = "新的主旨"))
        clock.now += UndoWindow.WINDOW_MS
        val gate = CompletableDeferred<Unit>()
        cloud.gate = gate
        val job = async(Dispatchers.IO) { repository.flushOnlineLetterActions() }
        waitUntil { editor.onlineLetterAction(letterId)?.phase == OnlineActionPhase.SENDING }

        // 另一組帳號：自己的資料庫、自己的資料入口與雲端。
        val vaultB = testVault(clock, taipei)
        val apiB = LetterCloud()
        val editorB = DraftEditor(vaultB, apiB, clock, schedule = {})
        val repositoryB = buildRepository(vaultB, apiB, editorB, "ws_b", "draft_b")
        val letterB = Letter.newBuilder()
            .setWorkspaceId("ws_b")
            .setDraftId("draft_b")
            .setLetterId("letter_b")
            .setChannel(com.toptomcruise.missy.v2.LetterChannel.LETTER_CHANNEL_EMAIL)
            .setSubject("乙的主旨")
            .setRevision(1)
            .addParagraphs(letterParagraph { text = "乙的內文" })
            .build()
        val draftB = Draft.newBuilder()
            .setWorkspaceId("ws_b")
            .setDraftId("draft_b")
            .setRecordingId("rec_b")
            .setRevision(1)
            .setSummary(com.toptomcruise.missy.v2.summary { conclusion = "乙的結論" })
            .addLetters(letterB)
            .build()
        vaultB.saveDraft(draftB)
        apiB.seed(draftB)

        gate.complete(Unit)
        job.await()
        assertEquals("新的主旨", storedLetter().subject)
        // 新帳號什麼都沒變、也沒收到舊帳號的回覆。
        assertEquals("乙的主旨", vaultB.letter("letter_b")!!.subject)
        assertEquals(MutationSyncState.SYNCED, repositoryB.draft("draft_b").first()!!.letterSync.getValue("letter_b").state)
        assertTrue(apiB.sentIds.isEmpty())
        assertEquals(listOf(id), cloud.appliedIds)
    }

    // ------------------------------------------------------------ 通則：亮著 ⇔ 會收下

    @Test
    fun `信稿的每一個入口亮著時 start 一定收下，收下的都收得回來`() {
        for (online in listOf(true, false)) {
            for (memory in listOf(0, 1, 2, 3)) {
                seed(withAttachment = true)
                network.setOnline(online)
                cloud.resetForLoop()
                val started = when (memory) {
                    // 等復原中的一筆。
                    1 -> repository.letterActionOnline(letterId, LetterActionKind.SUBJECT, text = "先改主旨")
                    // 被拒停住的一筆。
                    2 -> {
                        val id = repository.letterActionOnline(letterId, LetterActionKind.SUBJECT, text = "先改主旨")
                        if (id != null) {
                            clock.now += UndoWindow.WINDOW_MS
                            cloud.failure = ApiException.network(IOException("offline"))
                            runBlocking { repository.flushOnlineLetterActions() }
                            cloud.failure = null
                        }
                        id
                    }
                    // 已經送完的一筆（不在路上了）。
                    3 -> {
                        val id = repository.letterActionOnline(letterId, LetterActionKind.SUBJECT, text = "先改主旨")
                        if (id != null) {
                            clock.now += UndoWindow.WINDOW_MS
                            runBlocking { repository.flushOnlineLetterActions() }
                        }
                        id
                    }
                    else -> null
                }
                val availability = repository.letterActions(letterId)
                assertAvailabilityMatchesStart(
                    kinds = LetterActionKind.entries,
                    allows = { kind -> availability.allows(kind, "att_old") },
                    start = { kind -> startKind(kind) },
                    label = { kind -> "letter=$letterId kind=$kind online=$online memory=$memory" },
                    undo = { id ->
                        repository.undo(id) || repository.discardRejected(id)
                    },
                )
                if (started != null && memory == 1) assertTrue(repository.undo(started))
            }
        }
    }

    private fun startKind(kind: LetterActionKind): String? = repository.letterActionOnline(
        letterId = letterId,
        kind = kind,
        text = "新內容",
        recipients = emptyList(),
        attachmentId = if (kind.isAttachment) "att_old" else "",
        fileName = "新檔.pdf",
        sizeBytes = 10,
    )

    private fun attachmentNames(): List<String> = runBlocking {
        shownDraft()
            .letters.single().attachmentsList
            .filter { it.state != com.toptomcruise.missy.v2.AttachmentState.ATTACHMENT_STATE_REMOVED_BY_HUMAN }
            .map { it.fileName }
    }

    /**
     * 一份完整的草案畫面。背景補拉在同一條連線上刪掉再寫回，訂閱的這一刻可能剛好在中間；
     * 這裡等到這一封真的在畫面上，不是放寬斷言（逾時就紅）。
     */
    private suspend fun shownDraft(): DraftUi {
        val deadline = System.currentTimeMillis() + 5_000
        while (true) {
            val ui = repository.draft(draftId).first()!!
            if (ui.letters.any { it.letterId == letterId } && ui.letterSync.containsKey(letterId)) return ui
            if (System.currentTimeMillis() >= deadline) return ui
            kotlinx.coroutines.delay(5)
        }
    }

    /**
     * 本機那一封。背景補拉在同一條連線上刪掉再寫回，讀的這一刻可能剛好在中間；
     * 這裡等它寫回來，不是放寬斷言（逾時就紅）。
     */
    private fun storedLetter(): Letter {
        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline) {
            vault.letter(letterId)?.let { return it }
            Thread.sleep(5)
        }
        return requireNotNull(vault.letter(letterId)) { "本機信稿不見了" }
    }

    private fun waitUntil(timeoutMs: Long = 5_000, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            Thread.sleep(5)
        }
        assertTrue("逾時未滿足條件", predicate())
    }

    // ------------------------------------------------------------ 測試資料

    /** 升級前那一筆改字：preimage 是當時那封信（送出的版本照它）。 */
    private fun legacyLetterEdit(text: String): String {
        val id = "cm_legacy_letter_edit"
        val letter = requireNotNull(vault.letter(letterId))
        val body = Mutations.letterEdit(
            Mutations.ref(workspace, id, letterId, 0),
            com.toptomcruise.missy.v2.LetterField.LETTER_FIELD_SUBJECT.name,
            text,
        )
        vault.seedLegacyWrite(
            PendingMutation(id, letterId, MutationRoute.LETTER_EDIT, ProtoJson.write(body)),
            preImageJson = ProtoJson.write(letter),
            field = "subject",
        )
        return id
    }

    /** 升級前那一筆附件：同一個附件的下一個動作才算取代，不同附件各自留著。 */
    private fun legacyAttachmentAdd(attachmentId: String, fileName: String, sizeBytes: Long): String {
        val id = "cm_legacy_$attachmentId"
        val letter = requireNotNull(vault.letter(letterId))
        val body = com.toptomcruise.missy.v2.LetterAttachmentEdit.newBuilder()
            .setMutation(Mutations.ref(workspace, id, letterId, 0))
            .setAttachmentId(attachmentId)
            .setAction(com.toptomcruise.missy.v2.AttachmentEditAction.ATTACHMENT_EDIT_ACTION_ADD)
            .setAttachment(
                com.toptomcruise.missy.v2.LetterAttachment.newBuilder()
                    .setFileName(fileName)
                    .setSizeBytes(sizeBytes),
            )
            .build()
        vault.seedLegacyWrite(
            PendingMutation(id, letterId, MutationRoute.LETTER_ATTACHMENT, ProtoJson.write(body)),
            preImageJson = ProtoJson.write(letter),
            field = "attachments",
        )
        return id
    }

    private fun seed(withAttachment: Boolean = false, withLine: Boolean = false) {
        val now = clock.nowMs()
        vault.saveSession(
            Recording_session(
                recording_id = "rec_$draftId",
                workspace_id = workspace,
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
        val card = Letter.newBuilder()
            .setWorkspaceId(workspace)
            .setLetterId(letterId)
            .setDraftId(draftId)
            .setChannel(com.toptomcruise.missy.v2.LetterChannel.LETTER_CHANNEL_EMAIL)
            .setSubject("原本的主旨")
            .setRevision(1)
            .addParagraphs(letterParagraph { text = "原本的內文" })
            .apply {
                if (withAttachment) {
                    addAttachments(
                        letterAttachment {
                            attachmentId = "att_old"
                            fileName = "舊檔.pdf"
                            sizeBytes = 10
                            state = com.toptomcruise.missy.v2.AttachmentState.ATTACHMENT_STATE_PRESENT
                        },
                    )
                }
            }
            .build()
        val draft = Draft.newBuilder().apply {
            workspaceId = this@LetterOnlineActionTest.workspace
            draftId = this@LetterOnlineActionTest.draftId
            recordingId = "rec_$draftId"
            revision = 1
            summary = com.toptomcruise.missy.v2.summary { conclusion = "這一場的結論" }
            addLetters(card)
            if (withLine) {
                addLetters(
                    Letter.newBuilder()
                        .setWorkspaceId(workspace)
                        .setLetterId(lineId)
                        .setDraftId(draftId)
                        .setChannel(com.toptomcruise.missy.v2.LetterChannel.LETTER_CHANNEL_LINE)
                        .setSubject("LINE 主旨")
                        .setRevision(1)
                        .addParagraphs(letterParagraph { text = "原本的 LINE 內文" })
                        .build(),
                )
            }
        }.build()
        vault.saveDraft(draft)
        cloud.seed(draft)
    }

    /** 模擬 App 重開：同一個資料庫、全新的編輯器與資料入口（記憶體裡的連網動作不存在）。 */
    private fun reopen(): MissyRepository {
        val reopenedEditor = DraftEditor(vault, cloud, clock, schedule = {})
        return buildRepository(vault, cloud, reopenedEditor, workspace, draftId)
    }

    private fun buildRepository(
        vault: Vault,
        cloud: CloudApi,
        editor: DraftEditor,
        workspaceId: String,
        draftId: String,
    ): MissyRepository {
        val dir = TestDatabaseDirs.newDir("letter-online-")
        tempDirs += dir
        val auth = AuthRepository(cloud, FakeSession(workspaceId), { _, _ -> "id-token" }, "client-id")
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
            workspaceId = workspaceId,
            deviceId = { "dev_test" },
            auth = auth,
            recovery = RecordingRecovery(dir, vault),
            scope = scope,
            zone = { taipei },
        )
    }

    /**
     * 假雲端：一封信一個版號、同一個 client_mutation_id 回同一張回執（只生效一次），
     * 可指定下一次先套用再把回應丟掉、先卡住送出、或讓別台先改另一欄。
     */
    private class LetterCloud : CloudApi by FakeCloudApi() {
        var draft: Draft? = null
        val revisions = mutableMapOf<String, Long>()
        val receipts = mutableMapOf<String, Receipt>()
        val sentIds = mutableListOf<String>()
        val appliedIds = mutableListOf<String>()
        val attempts = mutableListOf<PendingMutation>()
        var gate: CompletableDeferred<Unit>? = null
        var loseNextResponse = false
        var dropResponseFor: String? = null
        var failure: ApiException? = null
        /** 送出的第幾筆要回 429（1 起算）：額度用完這種明確拒絕，雲端不套用。 */
        var rejectAt = -1

        /** 真的在雲端套用過的附件檔名（依套用順序）；重送回同一張回執不算。 */
        fun appliedFileNames(): List<String> = attempts.filter { it.clientMutationId in appliedIds }.map { row ->
            com.toptomcruise.missy.v2.LetterAttachmentEdit.newBuilder()
                .also { ProtoJson.parseInto(row.bodyJson, it) }
                .build()
                .attachment
                .fileName
        }

        fun seed(source: Draft) {
            draft = source
            source.lettersList.forEach { revisions[it.letterId] = it.revision }
        }

        /** 同一個測試裡跑很多輪：重設回條與計數，版號與草稿留著。 */
        fun resetForLoop() {
            receipts.clear()
            sentIds.clear()
            appliedIds.clear()
            attempts.clear()
            gate = null
            loseNextResponse = false
            dropResponseFor = null
            failure = null
        }

        /** 別台先改了同一封的另一欄：版號前進，內容換成那一欄。 */
        fun editExternally(field: LetterField, text: String) {
            val current = draft ?: return
            val index = current.lettersList.indexOfFirst { it.letterId == current.lettersList.first().letterId }
            if (index < 0) return
            val before = current.getLetters(index)
            val revision = (revisions[before.letterId] ?: before.revision) + 1
            revisions[before.letterId] = revision
            val after = before.toBuilder().apply {
                when (field) {
                    LetterField.LETTER_FIELD_SUBJECT -> subject = text
                    LetterField.LETTER_FIELD_BODY -> {
                        clearParagraphs()
                        addParagraphs(letterParagraph { this.text = text })
                    }
                    else -> Unit
                }
            }.setRevision(revision).build()
            draft = current.toBuilder().setLetters(index, after).build()
        }

        override suspend fun sendMutation(mutation: PendingMutation): Receipt {
            attempts += mutation
            if (attempts.size == rejectAt) throw ApiException("quota_exceeded", 429, "quota")
            sentIds += mutation.clientMutationId
            gate?.await()
            failure?.let { throw it }
            receipts[mutation.clientMutationId]?.let {
                if (dropResponseFor == mutation.clientMutationId) throw ApiException.network(IOException("回應遺失"))
                return it
            }
            val revision = revisions[mutation.entityId] ?: mutation.baseRevision
            if (mutation.baseRevision != revision) {
                val conflict = receipt(mutation, ReceiptStatus.RECEIPT_STATUS_CONFLICT, revision)
                receipts[mutation.clientMutationId] = conflict
                return conflict
            }
            apply(mutation)
            revisions[mutation.entityId] = revision + 1
            // 真雲端的補拉會拿到剛套用的那一版：假雲端要一起前進，重試才不會先停在舊版。
            val letterIndex = draft!!.lettersList.indexOfFirst { it.letterId == mutation.entityId }
            if (letterIndex >= 0) {
                draft = draft!!.toBuilder()
                    .setLetters(letterIndex, draft!!.getLetters(letterIndex).toBuilder().setRevision(revision + 1).build())
                    .build()
            }
            appliedIds += mutation.clientMutationId
            val applied = receipt(mutation, ReceiptStatus.RECEIPT_STATUS_APPLIED, revision + 1)
            receipts[mutation.clientMutationId] = applied
            if (loseNextResponse) {
                loseNextResponse = false
                throw ApiException.network(IOException("回應在網路途中遺失"))
            }
            if (dropResponseFor == mutation.clientMutationId) throw ApiException.network(IOException("回應遺失"))
            return applied
        }

        override suspend fun getDraft(draftId: String): Draft = draft ?: error("沒有設定草稿")

        private fun apply(mutation: PendingMutation) {
            val current = draft ?: return
            val index = current.lettersList.indexOfFirst { it.letterId == mutation.entityId }
            if (index < 0) return
            val before = current.getLetters(index)
            val after = if (mutation.route == com.toptomcruise.missy.v2.data.draft.MutationRoute.LETTER_EDIT) {
                val edit = LetterEdit.newBuilder().also { ProtoJson.parseInto(mutation.bodyJson, it) }.build()
                before.toBuilder().apply {
                    when (edit.field) {
                        LetterField.LETTER_FIELD_SUBJECT -> subject = edit.text
                        LetterField.LETTER_FIELD_BODY -> {
                            clearParagraphs()
                            addParagraphs(letterParagraph { text = edit.text })
                        }
                        else -> Unit
                    }
                }.build()
            } else {
                val edit = com.toptomcruise.missy.v2.LetterAttachmentEdit.newBuilder()
                    .also { ProtoJson.parseInto(mutation.bodyJson, it) }
                    .build()
                before.toBuilder().apply {
                    val at = attachmentsList.indexOfFirst { it.attachmentId == edit.attachmentId }
                    if (edit.action == com.toptomcruise.missy.v2.AttachmentEditAction.ATTACHMENT_EDIT_ACTION_ADD) {
                        if (at >= 0) setAttachments(at, edit.attachment) else addAttachments(edit.attachment)
                    } else if (at >= 0) {
                        // 跟真雲端一樣：人移除的附件留 tombstone，不整筆刪掉。
                        setAttachments(
                            at,
                            getAttachments(at).toBuilder()
                                .setState(com.toptomcruise.missy.v2.AttachmentState.ATTACHMENT_STATE_REMOVED_BY_HUMAN)
                                .build(),
                        )
                    }
                }.build()
            }
            draft = current.toBuilder().setLetters(index, after).build()
        }

        private fun receipt(mutation: PendingMutation, status: ReceiptStatus, revision: Long): Receipt =
            Receipt.newBuilder().apply {
                workspaceId = mutation.entityId
                this.mutation = com.toptomcruise.missy.v2.mutationRef {
                    workspaceId = mutation.entityId
                    clientMutationId = mutation.clientMutationId
                    entityId = mutation.entityId
                    baseRevision = mutation.baseRevision
                }
                this.status = status
                this.revision = revision
            }.build()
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
