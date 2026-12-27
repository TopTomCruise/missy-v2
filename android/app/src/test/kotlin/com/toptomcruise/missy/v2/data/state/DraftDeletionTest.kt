package com.toptomcruise.missy.v2.data.state

import android.net.ConnectivityManager
import androidx.work.ListenableWorker
import com.toptomcruise.missy.v2.BrandFactState
import com.toptomcruise.missy.v2.BrandFactSourceKind
import com.toptomcruise.missy.v2.CallJudgementResponse
import com.toptomcruise.missy.v2.CallJudgementResult
import com.toptomcruise.missy.v2.Deal
import com.toptomcruise.missy.v2.DealSnapshot
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.DraftDeletionScope
import com.toptomcruise.missy.v2.DraftState
import com.toptomcruise.missy.v2.LetterChannel
import com.toptomcruise.missy.v2.PendingStatus
import com.toptomcruise.missy.v2.SegmentState
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.brandFact
import com.toptomcruise.missy.v2.brandFactSource
import com.toptomcruise.missy.v2.data.AppContainer
import com.toptomcruise.missy.v2.data.account.AccountData
import com.toptomcruise.missy.v2.data.account.AccountSwitchTestBase
import com.toptomcruise.missy.v2.data.account.TestWorkApp
import com.toptomcruise.missy.v2.data.contact.ContactDraft
import com.toptomcruise.missy.v2.data.db.beginDraftDeletion
import com.toptomcruise.missy.v2.data.domain.DueReminderState
import com.toptomcruise.missy.v2.data.draft.mutationWork
import com.toptomcruise.missy.v2.data.handoff.CallHandoffResult
import com.toptomcruise.missy.v2.data.handoff.HandoffFixtures
import com.toptomcruise.missy.v2.data.handoff.HandoffSource
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.upload.processingWork
import com.toptomcruise.missy.v2.designsystem.MissySnackbarTiming
import com.toptomcruise.missy.v2.draft
import com.toptomcruise.missy.v2.fieldOwnership
import com.toptomcruise.missy.v2.letter
import com.toptomcruise.missy.v2.letterParagraph
import com.toptomcruise.missy.v2.pendingQuestion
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
    fun `一般草稿刪除保留已處理待辦提醒與已確認案情_只刪未確認內容`() = runBlocking {
        val app = launchApp().signedInApp()
        val account = app.currentAccount()
        val vault = account.vault
        val draft = app.manualDraft("keep")
        val addedId = "todo_${draft.draftId.removePrefix("draft_")}_0"
        val suggestedId = "todo_extra_suggested"
        val doneId = "todo_extra_done"
        val dealKey = "deal_keep"
        val pendingId = "pending_keep_fact"
        val factKeepId = "bfact_keep"
        val hopeId = "bfact_hope"
        val pending = pendingQuestion {
            workspaceId = WORKSPACE
            this.pendingId = pendingId
            this.draftId = draft.draftId
            questionKey = "budget_owner"
            reason = "誰付預算"
            status = PendingStatus.PENDING_STATUS_ANSWERED
            brandFactId = factKeepId
            revision = 1
        }
        val factKeep = brandFact {
            workspaceId = WORKSPACE
            brandFactId = factKeepId
            brandId = "brand_1"
            this.pendingId = pendingId
            this.dealId = dealKey
            text = "老闆確認預算足夠"
            state = BrandFactState.BRAND_FACT_STATE_CONFIRMED
            revision = 1
            source = brandFactSource {
                kind = BrandFactSourceKind.BRAND_FACT_SOURCE_KIND_MEETING
                draftId = draft.draftId
                quote = "逐字稿原話"
            }
        }
        val factHope = brandFact {
            workspaceId = WORKSPACE
            brandFactId = hopeId
            brandId = "brand_1"
            this.dealId = dealKey
            text = "客戶希望先試用"
            state = BrandFactState.BRAND_FACT_STATE_CUSTOMER_HOPE
            revision = 1
            source = brandFactSource {
                kind = BrandFactSourceKind.BRAND_FACT_SOURCE_KIND_MEETING
                draftId = draft.draftId
                quote = "希望先試用"
            }
        }
        val suggested = todoCard {
            workspaceId = WORKSPACE
            todoId = suggestedId
            draftId = draft.draftId
            this.dealId = dealKey
            text = "未確認待辦"
            state = TodoState.TODO_STATE_SUGGESTED
            revision = 1
        }
        val done = todoCard {
            workspaceId = WORKSPACE
            todoId = doneId
            draftId = draft.draftId
            this.dealId = dealKey
            text = "已完成待辦"
            state = TodoState.TODO_STATE_DONE
            revision = 1
        }
        val updated = vault.draft(draft.draftId).toBuilder()
            .setDealId(dealKey)
            .addPending(pending)
            .addBrandFacts(factKeep)
            .addBrandFacts(factHope)
            .addTodos(suggested)
            .addTodos(done)
            .build()
        vault.saveDraft(updated)
        vault.putDueReminder(addedId, "2027-01-02", DueReminderState.PENDING)
        vault.putDueReminder(suggestedId, "2027-01-03", DueReminderState.PENDING)
        val addedTodo = requireNotNull(vault.todo(addedId)).toBuilder().setDealId(dealKey).build()
        val deal = Deal.newBuilder()
            .setWorkspaceId(WORKSPACE).setDealId(dealKey).setBrandId("brand_1")
            .setShortName("保留商機").setRevision(1).build()
        vault.saveDeal(deal)
        vault.saveDealSnapshot(
            DealSnapshot.newBuilder()
                .setWorkspaceId(WORKSPACE).setDeal(deal)
                .addFacts(factKeep).addFacts(factHope)
                .addTodos(addedTodo).addTodos(done.toBuilder().setDealId(dealKey).build())
                .addTodos(suggested.toBuilder().setDealId(dealKey).build())
                .addDraftIds(draft.draftId).build(),
        )

        val token = "draft-delete:keep-test"
        assertTrue(vault.beginDraftDeletion(draft.draftId, token, clock.nowMs(), clock.nowMs() + MissySnackbarTiming.UNDOABLE_MILLIS))
        assertNull(vault.draftRow(draft.draftId))
        assertTrue(vault.transcriptLines(draft.recordingId).isEmpty())
        assertTrue(vault.letters(draft.draftId).isEmpty())
        assertTrue(vault.pendingCards(draft.draftId).isEmpty())
        assertNull(vault.todo(suggestedId))
        assertEquals("", vault.todo(addedId)?.draftId)
        assertNotNull(vault.todo(doneId))
        assertEquals(listOf(addedId), vault.dueReminders().map { it.todoId })
        val snapshot = requireNotNull(vault.dealSnapshot(dealKey))
        assertEquals(listOf(factKeepId), snapshot.factsList.map { it.brandFactId })
        assertEquals("", snapshot.factsList.single().pendingId)
        assertFalse(snapshot.factsList.single().hasSource())
        assertEquals(listOf(addedId, doneId), snapshot.todosList.map { it.todoId })
        assertTrue(snapshot.todosList.all { it.draftId.isEmpty() })

        vault.saveTodo(vault.todo(addedId)!!.toBuilder().setText("改過的待辦").setRevision(2).build())
        assertEquals("改過的待辦", vault.todo(addedId)?.text)
        vault.saveBrandFactEverywhere(factKeep.toBuilder().setText("改過的案情").setRevision(2).build())
        assertEquals("改過的案情", vault.dealSnapshot(dealKey)?.factsList?.single()?.text)

        clock.now += 3_999
        assertTrue(vault.restorePrivateDeletion(token, clock.nowMs()))
        assertNotNull(vault.draftRow(draft.draftId))
        assertEquals(draft.draftId, vault.todo(addedId)?.draftId)
        assertNotNull(vault.todo(suggestedId))
        assertTrue(vault.letters(draft.draftId).isNotEmpty())
        assertTrue(vault.transcriptLines(draft.recordingId).isNotEmpty())
        assertTrue(vault.pendingCards(draft.draftId).any { it.pendingId == pendingId })

        val second = "draft-delete:keep-test-2"
        assertTrue(vault.beginDraftDeletion(draft.draftId, second, clock.nowMs(), clock.nowMs() + MissySnackbarTiming.UNDOABLE_MILLIS))
        clock.now += UNDO_MS
        assertFalse(vault.restorePrivateDeletion(second, clock.nowMs()))
        app.wake()
        app.wake()
        assertEquals(DraftDeletionScope.DRAFT_DELETION_SCOPE_DRAFT_ONLY, deletions().single().scope)
        assertNull(vault.todo(suggestedId))
        assertEquals("", vault.todo(addedId)?.draftId)
        assertNotNull(vault.todo(doneId))
        assertEquals(listOf(addedId), vault.dueReminders().map { it.todoId })
        assertEquals(listOf(factKeepId), vault.dealSnapshot(dealKey)?.factsList?.map { it.brandFactId })
    }
}
