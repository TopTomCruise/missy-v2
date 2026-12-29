package com.toptomcruise.missy.v2.data.state

import android.net.ConnectivityManager
import androidx.work.ListenableWorker
import com.toptomcruise.missy.v2.CallJudgementResponse
import com.toptomcruise.missy.v2.CallJudgementResult
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.DraftDeletionScope
import com.toptomcruise.missy.v2.DraftState
import com.toptomcruise.missy.v2.LetterChannel
import com.toptomcruise.missy.v2.SegmentState
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.AppContainer
import com.toptomcruise.missy.v2.data.account.AccountData
import com.toptomcruise.missy.v2.data.account.AccountSwitchTestBase
import com.toptomcruise.missy.v2.data.account.TestWorkApp
import com.toptomcruise.missy.v2.data.contact.ContactDraft
import com.toptomcruise.missy.v2.data.db.isShortRecordingDeleted
import com.toptomcruise.missy.v2.data.draft.mutationWork
import com.toptomcruise.missy.v2.data.handoff.CallHandoffResult
import com.toptomcruise.missy.v2.data.handoff.HandoffFixtures
import com.toptomcruise.missy.v2.data.handoff.HandoffSource
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import com.toptomcruise.missy.v2.data.upload.processingWork
import com.toptomcruise.missy.v2.draft
import com.toptomcruise.missy.v2.fieldOwnership
import com.toptomcruise.missy.v2.letter
import com.toptomcruise.missy.v2.letterParagraph
import com.toptomcruise.missy.v2.recordingSegment
import com.toptomcruise.missy.v2.segmentUploadResponse
import com.toptomcruise.missy.v2.summary
import com.toptomcruise.missy.v2.todoCard
import com.toptomcruise.missy.v2.transcriptSegment
import java.io.IOException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities

private const val WORKSPACE = HandoffFixtures.WORKSPACE
private const val OTHER = "ws_other_draft_delete"
private const val UNDO_MS = 4_001L

/**
 * 票 #484：統一草稿刪除（手動錄音與通話）的資料層：4 秒復原、到期本機與雲端同刪、
 * 重開／同步不回補、重送冪等、跨帳號隔離，以及純刪除不建規則、勾選才建規則並一起復原。
 */
@RunWith(androidx.test.ext.junit.runners.AndroidJUnit4::class)
@Config(sdk = [35], application = TestWorkApp::class)
class DraftDeletionTest : AccountSwitchTestBase() {
    override val appClock get() = clock

    private data class Seeded(val recordingId: String, val draftId: String)

    private fun AccountData.contentDraft(draftId: String, recordingId: String): Draft =
        draft {
            workspaceId = this@contentDraft.workspaceId
            this.draftId = draftId
            this.recordingId = recordingId
            brandId = "brand_1"
            revision = 1
            state = DraftState.DRAFT_STATE_READY
            summary = summary { conclusion = "想先試兩家門市。" }
            todos.add(
                todoCard {
                    workspaceId = this@contentDraft.workspaceId
                    todoId = "todo_${draftId.removePrefix("draft_")}_0"
                    this.draftId = draftId
                    text = "週五寄時程"
                    state = TodoState.TODO_STATE_ADDED
                    revision = 1
                },
            )
            letters.add(
                letter {
                    letterId = "letter_${draftId.removePrefix("draft_")}_email"
                    this.draftId = draftId
                    channel = LetterChannel.LETTER_CHANNEL_EMAIL
                    subject = "門市導入時程"
                    revision = 1
                    paragraphs.add(letterParagraph { text = "林經理您好" })
                    ownership.add(fieldOwnership { field = com.toptomcruise.missy.v2.LetterField.LETTER_FIELD_BODY; owner = com.toptomcruise.missy.v2.FieldOwner.FIELD_OWNER_HUMAN })
                },
            )
        }

    private suspend fun AppContainer.manualDraft(key: String): Seeded {
        val account = currentAccount()
        val call = Seeded("rec_manual_$key", "draft_manual_$key")
        account.seedRecording(call.recordingId, localSegments = emptyList(), transcribedSegments = listOf(0))
        val fallback = cloud(account.workspaceId).reference.fallback
        fallback.draft = account.contentDraft(call.draftId, call.recordingId)
        fallback.uploadResponse = uploadResponse(account.workspaceId)
        processingWork(accounts, account.workspaceId, call.recordingId)
        assertNotNull("手動草稿要建立", account.vault.draftForRecording(call.recordingId))
        return call
    }

    private suspend fun AppContainer.callDraft(
        key: String,
        phone: String? = "0912-345-678",
        name: String? = "陳怡君",
        source: HandoffSource = HandoffSource.PHONE_INCOMING,
        appName: String? = null,
    ): Seeded {
        val account = currentAccount()
        val fallback = cloud(account.workspaceId).reference.fallback
        fallback.judgementResponse = {
            CallJudgementResponse.newBuilder()
                .setResult(CallJudgementResult.CALL_JUDGEMENT_RESULT_BUSINESS)
                .build()
        }
        val handoffId = "hnd_draft_delete_$key"
        val stored = account.repository.acceptCallHandoff(
            handoff = HandoffFixtures.handoff(
                handoffId = handoffId,
                source = source,
                segments = 1,
                segmentMs = 70_000L,
            ).copy(occurredAtMs = this@DraftDeletionTest.clock.now - 60_000, durationMs = 70_000L),
            open = HandoffFixtures.open(HandoffFixtures.wavBytes(HandoffFixtures.LONG_CALL_BYTES)),
            verifiedCallerName = if (source == HandoffSource.PHONE_INCOMING || source == HandoffSource.PHONE_OUTGOING) name else null,
            verifiedPhoneNumber = if (source == HandoffSource.PHONE_INCOMING || source == HandoffSource.PHONE_OUTGOING) phone else null,
            verifiedLineName = if (source == HandoffSource.LINE_CALL) name else null,
            appCallerName = appName,
        ) as CallHandoffResult.Stored
        val draftId = "draft_$handoffId"
        fallback.draft = account.contentDraft(draftId, stored.recordingId)
        fallback.uploadResponse = uploadResponse(account.workspaceId)
        processingWork(accounts, account.workspaceId, stored.recordingId)
        assertNotNull("通話草稿要建立", account.vault.draftForRecording(stored.recordingId))
        return Seeded(stored.recordingId, draftId)
    }

    private fun uploadResponse(workspaceId: String): (com.toptomcruise.missy.v2.data.FakeCloudApi.UploadCall) -> com.toptomcruise.missy.v2.SegmentUploadResponse = { upload ->
        segmentUploadResponse {
            segment = recordingSegment {
                this.workspaceId = workspaceId
                recordingId = upload.recordingId
                index = upload.index
                startMs = upload.startMs
                endMs = upload.endMs
                localDigest = upload.digest
                state = SegmentState.SEGMENT_STATE_TRANSCRIBED
            }
            text = "我們先用POS。"
            segments.add(
                transcriptSegment {
                    speakerLabel = "講者 1"
                    startMs = upload.startMs
                    endMs = upload.startMs + 1_200
                    text = "我們先用POS。"
                },
            )
        }
    }

    private fun AppContainer.signedInApp(): AppContainer = also { it.signIn(WORKSPACE) }

    private fun AppContainer.silentRecording(key: String, durationMs: Long = 44_600): String {
        val account = currentAccount()
        val recordingId = "rec_silent_$key"
        account.seedRecording(recordingId, localSegments = listOf(0))
        account.vault.updateSegment(
            recordingId,
            0,
            ProcessingCoordinator.PHASE_TRANSCRIBED,
            1,
            null,
            clock.nowMs(),
            false,
        )
        account.vault.finishSession(recordingId, clock.nowMs(), durationMs, 1, null)
        account.vault.putProcessing(recordingId, ProcessingCoordinator.PHASE_FAILED, ProcessingCoordinator.DRAFT_EMPTY_TRANSCRIPT)
        return recordingId
    }

    private fun AppContainer.waitingRecording(key: String): String {
        val account = currentAccount()
        val recordingId = "rec_wait_$key"
        account.seedRecording(recordingId, localSegments = listOf(0))
        account.vault.finishSession(recordingId, clock.nowMs(), 44_600, 1, null)
        account.vault.putProcessing(recordingId, ProcessingCoordinator.PHASE_UPLOADING, "")
        return recordingId
    }

    private suspend fun AppContainer.wake(): ListenableWorker.Result = mutationWork(context, currentAccount())

    private fun deviceOffline() {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        shadowOf(manager).setNetworkCapabilities(manager.activeNetwork, ShadowNetworkCapabilities.newInstance())
    }

    private fun deletions(workspace: String = WORKSPACE) = cloud(workspace).deletions

    @Test
    fun `手動草稿刪除_4秒復原完整恢復_到期本機雲端同刪且重開同步不回補`() = runBlocking {
        val app = launchApp().signedInApp()
        val account = app.currentAccount()
        val draft = app.manualDraft("manual")
        val draftBefore = account.vault.draft(draft.draftId)
        val linesBefore = account.vault.transcriptLines(draft.recordingId)
        val todoBefore = account.vault.todos(draft.draftId)
        val letterBefore = account.vault.letters(draft.draftId)

        val prompt = account.repository.deleteDraftPrompt(draft.draftId)!!
        assertFalse(prompt.isCall)
        assertFalse(prompt.canAlwaysSkip)

        val token = account.repository.deleteDraft(draft.draftId)!!
        assertTrue(token.startsWith(DRAFT_DELETE_UNDO_PREFIX))
        assertNull(account.vault.draftRow(draft.draftId))
        assertTrue(account.vault.transcriptLines(draft.recordingId).isEmpty())
        assertTrue(account.vault.todos(draft.draftId).isEmpty())
        assertTrue(account.vault.letters(draft.draftId).isEmpty())
        assertTrue(account.vault.isDraftDeleted(draft.draftId))
        assertTrue(account.vault.callSkips.rules().isEmpty())
        assertTrue(account.vault.callSkips.allSkipped().isEmpty())
        app.wake()
        assertTrue("4 秒內不送雲端", deletions().isEmpty())
        withTimeout(5_000) {
            account.repository.home().first { home ->
                home.drafts.none { it.draftId == draft.draftId } &&
                    home.processings.none { it.recordingId == draft.recordingId }
            }
        }

        clock.now += 3_999
        assertTrue(account.repository.restoreDraftDeletion(token))
        assertFalse(account.vault.isDraftDeleted(draft.draftId))
        assertEquals(draftBefore, account.vault.draft(draft.draftId))
        assertEquals(linesBefore, account.vault.transcriptLines(draft.recordingId))
        assertEquals(todoBefore, account.vault.todos(draft.draftId))
        assertEquals(letterBefore, account.vault.letters(draft.draftId))
        assertNotNull(account.vault.processing(draft.recordingId))
        clock.now += 10_000
        app.wake()
        assertTrue("復原後不能補刪雲端", deletions().isEmpty())

        val secondToken = account.repository.deleteDraft(draft.draftId)!!
        clock.now += UNDO_MS
        assertFalse(account.repository.restoreDraftDeletion(secondToken))
        assertNull(account.vault.draftRow(draft.draftId))
        assertTrue(account.vault.isDraftDeleted(draft.draftId))
        app.wake()
        app.wake()
        val sent = deletions().single()
        assertEquals(draft.recordingId, sent.recordingId)
        assertEquals(draft.recordingId, sent.entityId)
        assertEquals(WORKSPACE, sent.workspaceId)
        assertEquals("token_$WORKSPACE", sent.token)
        assertEquals(DraftDeletionScope.DRAFT_DELETION_SCOPE_DRAFT_ONLY, sent.scope)
        assertEquals("/v1/recordings/${draft.recordingId}/draft-deletion", sent.path)
        assertTrue(sent.deletionId.startsWith("privdel_"))

        val again = launchApp()
        again.awaitAccount(WORKSPACE)
        val reopened = again.currentAccount()
        assertNull(reopened.vault.draftRow(draft.draftId))
        assertTrue(reopened.vault.transcriptLines(draft.recordingId).isEmpty())
        assertTrue(reopened.vault.isDraftDeleted(draft.draftId))
        withTimeout(5_000) {
            reopened.repository.home().first { home ->
                home.drafts.none { it.draftId == draft.draftId } &&
                    home.processings.none { it.recordingId == draft.recordingId }
            }
        }
        // 晚到的同步寫回不能讓草稿復活。
        reopened.vault.saveDraft(draftBefore)
        assertNull(reopened.vault.draftRow(draft.draftId))
        reopened.draftEditor.markRefreshNeeded(draft.draftId)
        assertTrue(reopened.draftEditor.refreshPendingDrafts())
        assertNull(reopened.vault.draftRow(draft.draftId))
    }

    @Test
    fun `通話草稿不勾以後都略過只純刪不建規則不改略過清單_復原全部回來`() = runBlocking {
        val app = launchApp().signedInApp()
        val account = app.currentAccount()
        val draft = app.callDraft("pure")
        val draftBefore = account.vault.draft(draft.draftId)
        val linesBefore = account.vault.transcriptLines(draft.recordingId)
        val labelBefore = account.vault.callLabel(draft.recordingId)
        assertNotNull(account.vault.callSkips.identity(draft.recordingId))

        val prompt = account.repository.deleteDraftPrompt(draft.draftId)!!
        assertTrue(prompt.isCall)
        assertFalse(prompt.savedContact)
        assertTrue(prompt.canAlwaysSkip)

        val token = account.repository.deleteDraft(draft.draftId, alwaysSkip = false)!!
        assertNull(account.vault.draftRow(draft.draftId))
        assertTrue(account.vault.transcriptLines(draft.recordingId).isEmpty())
        assertTrue(account.vault.todos(draft.draftId).isEmpty())
        assertTrue(account.vault.letters(draft.draftId).isEmpty())
        assertTrue(account.vault.callSkips.rules().isEmpty())
        assertTrue(account.vault.callSkips.allSkipped().isEmpty())
        assertNull(account.vault.callSkips.skipped(draft.recordingId))
        assertNull(account.vault.callJudgement(draft.recordingId)?.manualPrivateAtMs)
        assertNull(account.vault.callSkips.identity(draft.recordingId))

        clock.now += 3_999
        assertTrue(account.repository.restoreDraftDeletion(token))
        assertEquals(draftBefore, account.vault.draft(draft.draftId))
        assertEquals(linesBefore, account.vault.transcriptLines(draft.recordingId))
        assertEquals(labelBefore, account.vault.callLabel(draft.recordingId))
        assertNotNull(account.vault.callSkips.identity(draft.recordingId))
        assertTrue(account.vault.callSkips.rules().isEmpty())
        assertTrue(account.vault.callSkips.allSkipped().isEmpty())
        clock.now += 10_000
        app.wake()
        assertTrue(deletions().isEmpty())
    }

    @Test
    fun `通話草稿勾以後都略過才建本機規則_復原一起退回_到期規則留著且只叫雲端刪一次`() = runBlocking {
        val app = launchApp().signedInApp()
        val account = app.currentAccount()
        val draft = app.callDraft("always", phone = "0912-000-111", name = "林美玲")

        val first = account.repository.deleteDraft(draft.draftId, alwaysSkip = true)!!
        assertEquals(listOf("林美玲"), account.vault.callSkips.rules().map { it.displayLabel })
        assertNull("純刪除不進略過清單", account.vault.callSkips.skipped(draft.recordingId))
        assertTrue(account.repository.restoreDraftDeletion(first))
        assertNotNull(account.vault.draftRow(draft.draftId))
        assertTrue(account.vault.callSkips.rules().isEmpty())

        val second = account.repository.deleteDraft(draft.draftId, alwaysSkip = true)!!
        clock.now += UNDO_MS
        assertFalse(account.repository.restoreDraftDeletion(second))
        assertEquals(listOf("林美玲"), account.vault.callSkips.rules().map { it.displayLabel })
        app.wake()
        app.wake()
        val sent = deletions().single()
        assertEquals(WORKSPACE, sent.workspaceId)
        assertEquals(draft.recordingId, sent.entityId)
        assertEquals(1, account.vault.callSkips.rules().size)
        assertEquals(0, account.vault.callSkips.allSkipped().size)
    }

    @Test
    fun `已存聯絡人與無法核實對象不提供以後都略過_強制勾選也不建規則`() = runBlocking {
        val app = launchApp().signedInApp()
        val account = app.currentAccount()
        val contactCall = app.callDraft("contact", phone = "0912-345-678", name = "陳怡君")
        account.vault.createContact(ContactDraft(name = "陳怡君", brandIds = listOf("brand_1"), phone = "0912345678"))
        val contactPrompt = account.repository.deleteDraftPrompt(contactCall.draftId)!!
        assertTrue(contactPrompt.savedContact)
        assertFalse(contactPrompt.canAlwaysSkip)
        assertNotNull(account.repository.deleteDraft(contactCall.draftId, alwaysSkip = true))
        assertTrue(account.vault.callSkips.rules().isEmpty())

        val unverified = app.callDraft("pbx", source = HandoffSource.CLOUD_PBX, appName = "王經理")
        val pbxPrompt = account.repository.deleteDraftPrompt(unverified.draftId)!!
        assertFalse(pbxPrompt.canBeRule)
        assertFalse(pbxPrompt.canAlwaysSkip)
        assertNotNull(account.repository.deleteDraft(unverified.draftId, alwaysSkip = true))
        assertTrue(account.vault.callSkips.rules().isEmpty())

        val meet = app.callDraft("meet", source = HandoffSource.GOOGLE_MEET)
        val meetPrompt = account.repository.deleteDraftPrompt(meet.draftId)!!
        assertFalse(meetPrompt.canBeRule)
        assertFalse(meetPrompt.canAlwaysSkip)
        assertNotNull(account.repository.deleteDraft(meet.draftId, alwaysSkip = true))
        assertTrue(account.vault.callSkips.rules().isEmpty())
    }

    @Test
    fun `離線刪除恢復連線只送一次同編號_回應遺失重送仍同編號`() = runBlocking {
        val app = launchApp().signedInApp()
        val account = app.currentAccount()
        val draft = app.manualDraft("offline")

        deviceOffline()
        val token = account.repository.deleteDraft(draft.draftId)!!
        clock.now += UNDO_MS
        account.vault.forceExpirePrivateDeletion(token)
        assertEquals(ListenableWorker.Result.retry(), app.wake())
        assertTrue(deletions().isEmpty())

        networkOnline()
        cloud(WORKSPACE).deletionFailure = ApiException.network(IOException("回應不見了"))
        assertEquals(ListenableWorker.Result.retry(), app.wake())
        cloud(WORKSPACE).deletionFailure = null
        app.wake()
        app.wake()
        val sent = deletions()
        assertEquals(2, sent.size)
        assertEquals(1, sent.map { it.deletionId }.distinct().size)
        assertEquals(WORKSPACE, sent.first().workspaceId)
        assertEquals(draft.recordingId, sent.first().entityId)
    }

    @Test
    fun `換帳號期間不把原帳號刪除記號送到新帳號_換回原帳號才送`() = runBlocking {
        val app = launchApp().signedInApp()
        val account = app.currentAccount()
        val draft = app.callDraft("switch")
        offline = true
        val token = account.repository.deleteDraft(draft.draftId)!!
        account.vault.forceExpirePrivateDeletion(token)
        app.wake()

        app.signedOut()
        app.signIn(OTHER)
        offline = false
        app.wake()
        assertTrue("不能送到新帳號：${deletions(OTHER)}", deletions(OTHER).isEmpty())
        assertTrue(deletions().isEmpty())

        app.signedOut()
        app.signIn(WORKSPACE)
        app.wake()
        assertEquals("token_$WORKSPACE", deletions().single().token)
        assertEquals(WORKSPACE, deletions().single().workspaceId)
        assertTrue(deletions(OTHER).isEmpty())
    }

    @Test
    fun `舊雲端沒有草稿刪除獨立路由_保留待送不退回整場刪_支援後同編號完成`() = runBlocking {
        val app = launchApp().signedInApp()
        val account = app.currentAccount()
        val draft = app.manualDraft("old_cloud_draft")
        cloud(WORKSPACE).deletionFailure = ApiException("unsupported_action", 400, "這個版本的雲端還不能只刪草稿")

        val token = account.repository.deleteDraft(draft.draftId)!!
        clock.now += UNDO_MS
        assertFalse(account.repository.restoreDraftDeletion(token))
        app.wake()
        val first = deletions().single()
        assertEquals("/v1/recordings/${draft.recordingId}/draft-deletion", first.path)
        assertEquals(DraftDeletionScope.DRAFT_DELETION_SCOPE_DRAFT_ONLY, first.scope)
        assertEquals(listOf(draft.draftId), account.vault.cloudDeletions.pending().map { it.draftId })
        assertTrue(account.vault.isDraftDeleted(draft.draftId))

        cloud(WORKSPACE).deletionFailure = null
        app.wake()
        assertTrue(account.vault.cloudDeletions.pending().isEmpty())
        assertEquals(2, deletions().size)
        assertEquals(setOf("/v1/recordings/${draft.recordingId}/draft-deletion"), deletions().map { it.path }.toSet())
        assertEquals(setOf(first.deletionId), deletions().map { it.deletionId }.toSet())
    }

    @Test
    fun `沒聽到說話的錄音不進正在處理_4秒復原原樣_到期清原音並只送既有草稿刪除清雲端`() = runBlocking {
        val app = launchApp().signedInApp()
        val account = app.currentAccount()
        val silent = app.silentRecording("quiet", durationMs = 48 * 60_000L + 12_000L)
        val active = app.waitingRecording("active")
        val audio = account.audioFileOf(silent, 0)
        assertTrue("測試音檔要存在", audio.isFile)

        val before = withTimeout(5_000) {
            account.repository.home().first { home ->
                home.processings.any { it.recordingId == active } && home.silentRecordings.any { it.recordingId == silent }
            }
        }
        assertEquals("正在處理只留真的在跑的", listOf(active), before.processings.map { it.recordingId })
        assertEquals("沒聲音的收進自己的清單", listOf(silent), before.silentRecordings.map { it.recordingId })
        assertEquals(48 * 60_000L + 12_000L, before.silentRecordings.single().durationMs)

        val token = account.repository.deleteSilentRecording(silent)!!
        assertTrue(token.startsWith(SILENT_RECORDING_DELETE_UNDO_PREFIX))
        withTimeout(5_000) {
            account.repository.home().first { home -> home.silentRecordings.none { it.recordingId == silent } }
        }
        assertTrue("4 秒內原音先留著", audio.isFile)
        assertNotNull("4 秒內資料列也留著好復原", account.vault.processing(silent))
        app.wake()
        assertTrue("4 秒內不送雲端", deletions().isEmpty())

        clock.now += 3_999
        assertTrue(account.repository.restoreSilentRecordingDeletion(token))
        withTimeout(5_000) {
            account.repository.home().first { home -> home.silentRecordings.any { it.recordingId == silent } }
        }
        assertTrue("復原後原音還在", audio.isFile)
        assertNotNull(account.vault.processing(silent))
        clock.now += 10_000
        app.wake()
        assertTrue("復原後不能補刪雲端", deletions().isEmpty())

        val second = account.repository.deleteSilentRecording(silent)!!
        clock.now += UNDO_MS
        assertFalse(account.repository.restoreSilentRecordingDeletion(second))
        assertFalse("4 秒後才清手機原音", audio.exists())
        assertNull(account.vault.session(silent))
        assertTrue(account.vault.segments(silent).isEmpty())
        assertNull(account.vault.processing(silent))
        app.wake()
        app.wake()
        val sent = deletions().single()
        assertEquals(silent, sent.recordingId)
        assertEquals(WORKSPACE, sent.workspaceId)
        assertEquals("/v1/recordings/$silent/draft-deletion", sent.path)
        assertEquals(DraftDeletionScope.DRAFT_DELETION_SCOPE_DRAFT_ONLY, sent.scope)
        assertTrue(sent.deletionId.startsWith("privdel_"))

        val uploadsBefore = cloud(WORKSPACE).uploads.size
        val again = launchApp()
        again.awaitAccount(WORKSPACE)
        val reopened = again.currentAccount()
        withTimeout(5_000) {
            reopened.repository.home().first { home ->
                home.processings.none { it.recordingId == silent } &&
                    home.silentRecordings.none { it.recordingId == silent }
            }
        }
        processingWork(again.accounts, WORKSPACE, silent)
        assertEquals("刪掉後重開也不能重新上傳", uploadsBefore, cloud(WORKSPACE).uploads.size)
        assertTrue(reopened.vault.isRecordingDraftDeleted(silent))
    }

    @Test
    fun `有草稿_還在轉錄_轉錄失敗與段落失敗都不能走沒聲音刪除`() = runBlocking {
        val app = launchApp().signedInApp()
        val account = app.currentAccount()
        val draft = app.manualDraft("silent_guard")
        val draftAudio = account.audioFileOf(draft.recordingId, 0)
        assertNull(account.repository.deleteSilentRecording(draft.recordingId))
        assertNotNull(account.vault.draftRow(draft.draftId))
        assertTrue(draftAudio.isFile)
        account.vault.putProcessing(draft.recordingId, ProcessingCoordinator.PHASE_FAILED, ProcessingCoordinator.DRAFT_EMPTY_TRANSCRIPT)
        assertNull("有草稿就不能當成沒聲音的錄音刪", account.repository.deleteSilentRecording(draft.recordingId))
        assertNotNull(account.vault.draftRow(draft.draftId))

        val active = app.waitingRecording("guard")
        val activeAudio = account.audioFileOf(active, 0)
        assertNull(account.repository.deleteSilentRecording(active))
        assertNotNull(account.vault.session(active))
        assertTrue(activeAudio.isFile)

        val failedId = "rec_guard_failed"
        account.seedRecording(failedId, localSegments = listOf(0))
        account.vault.finishSession(failedId, clock.nowMs(), 44_600, 1, null)
        account.vault.putProcessing(failedId, ProcessingCoordinator.PHASE_FAILED, "upstream_unavailable")
        val failedAudio = account.audioFileOf(failedId, 0)
        assertNull("轉錄失敗照舊", account.repository.deleteSilentRecording(failedId))
        assertNotNull(account.vault.session(failedId))
        assertTrue(failedAudio.isFile)

        val segmentFailed = "rec_guard_segment"
        account.seedRecording(segmentFailed, localSegments = listOf(0))
        account.vault.updateSegment(segmentFailed, 0, ProcessingCoordinator.PHASE_FAILED, 3, "upstream", null, false)
        account.vault.finishSession(segmentFailed, clock.nowMs(), 44_600, 1, null)
        account.vault.putProcessing(segmentFailed, ProcessingCoordinator.PHASE_FAILED, ProcessingCoordinator.DRAFT_EMPTY_TRANSCRIPT)
        assertNull("有一段轉不出來不是沒聲音", account.repository.deleteSilentRecording(segmentFailed))
        assertNotNull(account.vault.session(segmentFailed))

        assertTrue(account.vault.deletedRecordingIds().isEmpty())
        assertTrue(account.vault.cloudDeletions.pending().isEmpty())
    }

    @Test
    fun `刪除後4秒內重開App_記號仍擋住且孤兒原音照清`() = runBlocking {
        val app = launchApp().signedInApp()
        val account = app.currentAccount()
        val silent = app.silentRecording("restart_quiet")
        val audio = account.audioFileOf(silent, 0)
        val token = account.repository.deleteSilentRecording(silent)!!
        assertTrue(audio.isFile)

        val again = launchApp()
        again.awaitAccount(WORKSPACE)
        val reopened = again.currentAccount()
        withTimeout(5_000) {
            reopened.repository.home().first { home ->
                home.processings.none { it.recordingId == silent } &&
                    home.silentRecordings.none { it.recordingId == silent }
            }
        }
        assertFalse("重開後原音不能留著", audio.exists())
        assertNull(reopened.vault.session(silent))
        assertFalse("新的 process 沒有舊 token 可復原", reopened.repository.restoreSilentRecordingDeletion(token))
        assertTrue(reopened.vault.isRecordingDraftDeleted(silent))
    }

    @Test
    fun `短錄音65_0秒丟掉不上傳_復原後才送假雲端且只整理一次_到期清原音零雲端請求`() = runBlocking {
        val app = launchApp().signedInApp()
        val account = app.currentAccount()
        val recordingId = "rec_short_65"
        account.vault.saveSession(
            com.toptomcruise.missy.v2.data.db.Recording_session(
                recording_id = recordingId,
                workspace_id = WORKSPACE,
                device_id = "dev_test",
                meeting_id = "",
                brand_id = "",
                started_at = clock.nowMs() - 65_000L,
                ended_at = null,
                duration_ms = 0L,
                segment_count = 1L,
                consent_version = 0L,
                audio_expires_at = clock.nowMs() + 86_400_000L,
                transcript_expires_at = clock.nowMs() + 86_400_000L,
                interrupted_at = null,
            ),
        )
        val audio = java.io.File(com.toptomcruise.missy.v2.data.recording.SegmentRecorder.directoryFor(context.filesDir, recordingId), "00000.wav")
        audio.parentFile?.mkdirs()
        audio.writeBytes(HandoffFixtures.wavBytes(32_000))
        account.vault.saveSegment(
            com.toptomcruise.missy.v2.data.db.Recording_segment(
                recording_id = recordingId,
                idx = 0L,
                start_ms = 0L,
                end_ms = 65_000L,
                file_path = audio.absolutePath,
                local_digest = "sha256:short65",
                state = ProcessingCoordinator.PHASE_LOCAL,
                attempts = 0L,
                failure = null,
                transcribed_at = null,
                audio_removed = 0L,
            ),
        )
        val fallback = cloud(WORKSPACE).reference.fallback
        fallback.draft = account.contentDraft("draft_short_65", recordingId)
        fallback.uploadResponse = uploadResponse(WORKSPACE)

        val discarded = account.repository.discardShortRecording(recordingId)!!
        assertTrue(discarded.token.startsWith(SHORT_RECORDING_DELETE_UNDO_PREFIX))
        assertTrue(account.vault.isShortRecordingDeleted(recordingId))
        assertTrue("4 秒內原音留著好復原", audio.isFile)
        withTimeout(5_000) {
            account.repository.home().first { home ->
                home.processings.none { it.recordingId == recordingId } &&
                    home.silentRecordings.none { it.recordingId == recordingId } &&
                    home.interrupted == null
            }
        }
        // 4 秒內即使喚醒背景處理與刪除同步，假雲端也不能收到任何請求。
        account.repository.resumePendingProcessing(com.toptomcruise.missy.v2.data.account.SyncWake.Startup)
        processingWork(app.accounts, WORKSPACE, recordingId)
        app.wake()
        assertTrue("4 秒內不可上傳", cloud(WORKSPACE).uploads.isEmpty())
        assertTrue("4 秒內不可送刪除", deletions().isEmpty())

        // 復原後才送雲端，連續按兩次復原只生效一次。
        clock.now += 3_999
        assertTrue(account.repository.restoreShortRecordingDeletion(discarded.token))
        assertFalse("第二次復原不可再生效", account.repository.restoreShortRecordingDeletion(discarded.token))
        assertFalse(account.vault.isShortRecordingDeleted(recordingId))
        processingWork(app.accounts, WORKSPACE, recordingId)
        processingWork(app.accounts, WORKSPACE, recordingId)
        assertEquals("復原後只上傳一次", 1, cloud(WORKSPACE).uploads.size)
        assertEquals("復原後只整理一次", 1, cloud(WORKSPACE).drafts.size)
        assertTrue("不可送雲端刪除", deletions().isEmpty())
        assertNotNull(account.vault.draftForRecording(recordingId))

        // 再測一次到期：原音與資料列清掉，假雲端零刪除請求。
        val expId = "rec_short_expire"
        account.vault.saveSession(
            com.toptomcruise.missy.v2.data.db.Recording_session(
                recording_id = expId,
                workspace_id = WORKSPACE,
                device_id = "dev_test",
                meeting_id = "",
                brand_id = "",
                started_at = clock.nowMs() - 10_000L,
                ended_at = null,
                duration_ms = 0L,
                segment_count = 1L,
                consent_version = 0L,
                audio_expires_at = clock.nowMs() + 86_400_000L,
                transcript_expires_at = clock.nowMs() + 86_400_000L,
                interrupted_at = null,
            ),
        )
        val expAudio = java.io.File(com.toptomcruise.missy.v2.data.recording.SegmentRecorder.directoryFor(context.filesDir, expId), "00000.wav")
        expAudio.parentFile?.mkdirs()
        expAudio.writeBytes(HandoffFixtures.wavBytes(32_000))
        account.vault.saveSegment(
            com.toptomcruise.missy.v2.data.db.Recording_segment(
                recording_id = expId,
                idx = 0L,
                start_ms = 0L,
                end_ms = 10_000L,
                file_path = expAudio.absolutePath,
                local_digest = "sha256:shortexp",
                state = ProcessingCoordinator.PHASE_LOCAL,
                attempts = 0L,
                failure = null,
                transcribed_at = null,
                audio_removed = 0L,
            ),
        )
        val expDiscarded = account.repository.discardShortRecording(expId)!!
        clock.now += UNDO_MS
        assertFalse(account.repository.restoreShortRecordingDeletion(expDiscarded.token))
        assertFalse("4 秒後原音清掉", expAudio.exists())
        assertNull(account.vault.session(expId))
        assertTrue(account.vault.segments(expId).isEmpty())
        app.wake()
        assertTrue("未曾上傳的短錄音不得送雲端刪除", deletions().isEmpty())
    }

    @Test
    fun `短錄音65_1秒不丟_長度讀不到不丟_更新前已存在的短錄音不自動刪`() = runBlocking {
        val app = launchApp().signedInApp()
        val account = app.currentAccount()

        fun seedOpen(id: String, startMs: Long, endMs: Long, withSegment: Boolean = true): java.io.File {
            account.vault.saveSession(
                com.toptomcruise.missy.v2.data.db.Recording_session(
                    recording_id = id,
                    workspace_id = WORKSPACE,
                    device_id = "dev_test",
                    meeting_id = "",
                    brand_id = "",
                    started_at = clock.nowMs() - 70_000L,
                    ended_at = null,
                    duration_ms = 0L,
                    segment_count = if (withSegment) 1L else 0L,
                    consent_version = 0L,
                    audio_expires_at = clock.nowMs() + 86_400_000L,
                    transcript_expires_at = clock.nowMs() + 86_400_000L,
                    interrupted_at = null,
                ),
            )
            val file = java.io.File(com.toptomcruise.missy.v2.data.recording.SegmentRecorder.directoryFor(context.filesDir, id), "00000.wav")
            if (withSegment) {
                file.parentFile?.mkdirs()
                file.writeBytes(HandoffFixtures.wavBytes(32_000))
                account.vault.saveSegment(
                    com.toptomcruise.missy.v2.data.db.Recording_segment(
                        recording_id = id,
                        idx = 0L,
                        start_ms = startMs,
                        end_ms = endMs,
                        file_path = file.absolutePath,
                        local_digest = "sha256:$id",
                        state = ProcessingCoordinator.PHASE_LOCAL,
                        attempts = 0L,
                        failure = null,
                        transcribed_at = null,
                        audio_removed = 0L,
                    ),
                )
            }
            return file
        }

        // 65.1 秒不算短
        val overFile = seedOpen("rec_over_65_1", 0L, 65_100L)
        assertNull(account.repository.discardShortRecording("rec_over_65_1"))
        assertTrue(overFile.isFile)
        assertNotNull(account.vault.session("rec_over_65_1"))

        // 0 段（讀不到長度）不算短
        seedOpen("rec_no_seg", 0L, 0L, withSegment = false)
        assertNull(account.repository.discardShortRecording("rec_no_seg"))
        assertNotNull(account.vault.session("rec_no_seg"))

        // end_ms <= start_ms（長度異常／讀不到）不算短
        val corruptFile = seedOpen("rec_bad_len", 5_000L, 5_000L)
        assertNull(account.repository.discardShortRecording("rec_bad_len"))
        assertTrue(corruptFile.isFile)

        // 更新前已結束的短錄音（沒有刪除記號）不會被自動刪
        val legacyFile = seedOpen("rec_legacy_short", 0L, 1_500L)
        account.vault.finishSession("rec_legacy_short", clock.nowMs() - 60_000L, 1_500L, 1, null)
        assertNull(account.repository.discardShortRecording("rec_legacy_short"))
        val again = launchApp()
        again.awaitAccount(WORKSPACE)
        val reopened = again.currentAccount()
        assertNotNull("更新前已存在的短錄音不可自動刪", reopened.vault.session("rec_legacy_short"))
        assertTrue("更新前已存在的短錄音原音不可刪", legacyFile.isFile)

        // 65 秒以上沒聽到說話的錄音照 #535
        val silentLong = again.silentRecording("long_quiet", durationMs = 65_100L)
        assertNull("沒聽到說話的錄音不能走短錄音", reopened.repository.discardShortRecording(silentLong))
        val home = withTimeout(5_000) {
            reopened.repository.home().first { it.silentRecordings.any { s -> s.recordingId == silentLong } }
        }
        assertTrue(home.silentRecordings.any { it.recordingId == silentLong })
    }

    @Test
    fun `短錄音4秒內重開App清完原音且不再出現_零雲端請求`() = runBlocking {
        val app = launchApp().signedInApp()
        val account = app.currentAccount()
        val id = "rec_short_restart"
        account.vault.saveSession(
            com.toptomcruise.missy.v2.data.db.Recording_session(
                recording_id = id,
                workspace_id = WORKSPACE,
                device_id = "dev_test",
                meeting_id = "",
                brand_id = "",
                started_at = clock.nowMs() - 5_000L,
                ended_at = null,
                duration_ms = 0L,
                segment_count = 1L,
                consent_version = 0L,
                audio_expires_at = clock.nowMs() + 86_400_000L,
                transcript_expires_at = clock.nowMs() + 86_400_000L,
                interrupted_at = null,
            ),
        )
        val audio = java.io.File(com.toptomcruise.missy.v2.data.recording.SegmentRecorder.directoryFor(context.filesDir, id), "00000.wav")
        audio.parentFile?.mkdirs()
        audio.writeBytes(HandoffFixtures.wavBytes(32_000))
        account.vault.saveSegment(
            com.toptomcruise.missy.v2.data.db.Recording_segment(
                recording_id = id,
                idx = 0L,
                start_ms = 0L,
                end_ms = 1_000L,
                file_path = audio.absolutePath,
                local_digest = "sha256:shortrestart",
                state = ProcessingCoordinator.PHASE_LOCAL,
                attempts = 0L,
                failure = null,
                transcribed_at = null,
                audio_removed = 0L,
            ),
        )
        val discarded = account.repository.discardShortRecording(id)!!
        assertTrue(audio.isFile)

        val again = launchApp()
        again.awaitAccount(WORKSPACE)
        val reopened = again.currentAccount()
        withTimeout(5_000) {
            reopened.repository.home().first { home ->
                home.processings.none { it.recordingId == id } &&
                    home.silentRecordings.none { it.recordingId == id } &&
                    home.interrupted == null
            }
        }
        assertFalse("重開後短錄音原音要清完", audio.exists())
        assertNull(reopened.vault.session(id))
        assertFalse("新 process 沒有舊復原 token", reopened.repository.restoreShortRecordingDeletion(discarded.token))
        reopened.repository.resumePendingProcessing(com.toptomcruise.missy.v2.data.account.SyncWake.Startup)
        processingWork(again.accounts, WORKSPACE, id)
        again.wake()
        assertTrue("重開後不可上傳", cloud(WORKSPACE).uploads.isEmpty())
        assertTrue("重開後不可送雲端刪除", deletions().isEmpty())
    }

    @Test
    fun `中斷後選用這段整理_不到65秒也照常整理不刪`() = runBlocking {
        val app = launchApp().signedInApp()
        val account = app.currentAccount()
        val id = "rec_interrupted_short_use"
        account.vault.saveSession(
            com.toptomcruise.missy.v2.data.db.Recording_session(
                recording_id = id,
                workspace_id = WORKSPACE,
                device_id = "dev_test",
                meeting_id = "",
                brand_id = "",
                started_at = clock.nowMs() - 10_000L,
                ended_at = null,
                duration_ms = 0L,
                segment_count = 1L,
                consent_version = 0L,
                audio_expires_at = clock.nowMs() + 86_400_000L,
                transcript_expires_at = clock.nowMs() + 86_400_000L,
                interrupted_at = clock.nowMs() - 5_000L,
            ),
        )
        val audio = java.io.File(com.toptomcruise.missy.v2.data.recording.SegmentRecorder.directoryFor(context.filesDir, id), "00000.wav")
        audio.parentFile?.mkdirs()
        audio.writeBytes(HandoffFixtures.wavBytes(32_000))
        account.vault.saveSegment(
            com.toptomcruise.missy.v2.data.db.Recording_segment(
                recording_id = id,
                idx = 0L,
                start_ms = 0L,
                end_ms = 10_000L,
                file_path = audio.absolutePath,
                local_digest = "sha256:intshort",
                state = ProcessingCoordinator.PHASE_LOCAL,
                attempts = 0L,
                failure = null,
                transcribed_at = null,
                audio_removed = 0L,
            ),
        )
        val fallback = cloud(WORKSPACE).reference.fallback
        fallback.draft = account.contentDraft("draft_int_short", id)
        fallback.uploadResponse = uploadResponse(WORKSPACE)

        account.repository.finishInterrupted(id)
        assertFalse("選用這段整理不可寫刪除記號", account.vault.isShortRecordingDeleted(id))
        assertNotNull(account.vault.session(id)?.ended_at)
        assertTrue(audio.isFile)
        processingWork(app.accounts, WORKSPACE, id)
        assertEquals("照使用者選的整理", 1, cloud(WORKSPACE).uploads.size)
        assertNotNull(account.vault.draftForRecording(id))
    }
}
