package com.toptomcruise.missy.v2.data.state

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.CallJudgementResponse
import com.toptomcruise.missy.v2.CallJudgementResult
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.DraftState
import com.toptomcruise.missy.v2.LetterChannel
import com.toptomcruise.missy.v2.PendingStatus
import com.toptomcruise.missy.v2.SegmentState
import com.toptomcruise.missy.v2.TodoDueSource
import com.toptomcruise.missy.v2.TodoDueState
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.account.AccountSwitchTestBase
import com.toptomcruise.missy.v2.data.account.TestWorkApp
import com.toptomcruise.missy.v2.data.contact.ContactDraft
import com.toptomcruise.missy.v2.data.handoff.HandoffFixtures
import com.toptomcruise.missy.v2.data.handoff.HandoffSource
import com.toptomcruise.missy.v2.data.judgement.CallJudgementOutcome
import com.toptomcruise.missy.v2.data.upload.processingWork
import com.toptomcruise.missy.v2.draft
import com.toptomcruise.missy.v2.letter
import com.toptomcruise.missy.v2.pendingQuestion
import com.toptomcruise.missy.v2.recordingSegment
import com.toptomcruise.missy.v2.segmentUploadResponse
import com.toptomcruise.missy.v2.summary
import com.toptomcruise.missy.v2.todoCard
import com.toptomcruise.missy.v2.todoDue
import com.toptomcruise.missy.v2.transcriptSegment
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 票 #233 手機端：判斷結果投影到草稿卡與草稿頁，手動標成私人刪草稿與逐字稿、4 秒內可復原，
 * 結果與手動標記都只留在該帳號的 Vault。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = TestWorkApp::class)
class CallJudgementProjectionTest : AccountSwitchTestBase() {
    override val appClock: com.toptomcruise.missy.v2.data.time.Clock get() = clock

    @Test
    fun `私人結果投影到草稿卡與草稿頁，其他結果不標私人`() = runBlocking {
        val app = launchApp()
        app.signIn(HandoffFixtures.WORKSPACE)
        val account = app.currentAccount()
        val personal = acceptAndProcess(app, account, "personal", CallJudgementResult.CALL_JUDGEMENT_RESULT_PERSONAL)
        val business = acceptAndProcess(app, account, "business", CallJudgementResult.CALL_JUDGEMENT_RESULT_BUSINESS)
        val uncertain = acceptAndProcess(app, account, "uncertain", CallJudgementResult.CALL_JUDGEMENT_RESULT_UNCERTAIN)

        val home = account.repository.home().first { it.drafts.any { d -> d.draftId == personal.draftId } && it.drafts.any { d -> d.draftId == business.draftId } }
        val personalCard = home.drafts.single { it.draftId == personal.draftId }
        assertTrue(personalCard.personalCall)
        assertTrue(personalCard.callDraft)
        val businessCard = home.drafts.single { it.draftId == business.draftId }
        assertFalse(businessCard.personalCall)
        val uncertainCard = home.drafts.single { it.draftId == uncertain.draftId }
        assertFalse(uncertainCard.personalCall)

        val personalDraft = account.repository.draft(personal.draftId).first { it != null }!!
        assertTrue(personalDraft.personalCall)
        assertTrue(personalDraft.callDraft)
        val businessDraft = account.repository.draft(business.draftId).first { it != null }!!
        assertFalse(businessDraft.personalCall)
        val uncertainDraft = account.repository.draft(uncertain.draftId).first { it != null }!!
        assertFalse(uncertainDraft.personalCall)
    }

    @Test
    fun `聯絡人與失敗結果不標私人`() = runBlocking {
        val app = launchApp()
        app.signIn(HandoffFixtures.WORKSPACE)
        val account = app.currentAccount()
        account.vault.createContact(
            ContactDraft(name = "林玉芬", brandIds = listOf("brand_a"), phone = "0912-345-678"),
        )
        val contact = acceptAndProcess(app, account, "contact", verifiedPhone = "0912-345-678")
        assertEquals(CallJudgementOutcome.CONTACT, account.vault.callJudgement(contact.recordingId)?.result)
        assertFalse(account.vault.callJudgement(contact.recordingId)!!.result == CallJudgementOutcome.PERSONAL)

        cloud(HandoffFixtures.WORKSPACE).reference.fallback.judgementResponse = {
            throw com.toptomcruise.missy.v2.data.net.ApiException("upstream_unavailable", 502, "壞了")
        }
        val failed = acceptAndProcess(app, account, "failed")
        assertEquals(CallJudgementOutcome.FAILED, account.vault.callJudgement(failed.recordingId)?.result)
        val home = account.repository.home().first { it.drafts.size == 2 }
        assertTrue(home.drafts.none { it.personalCall })
        assertTrue(home.drafts.all { it.callDraft })
    }

    @Test
    fun `標成私人刪掉草稿與逐字稿，四秒內復原全部回到原樣`() = runBlocking {
        val app = launchApp()
        app.signIn(HandoffFixtures.WORKSPACE)
        val account = app.currentAccount()
        val processed = acceptAndProcess(app, account, "private_undo", CallJudgementResult.CALL_JUDGEMENT_RESULT_PERSONAL)
        val draftBefore = account.vault.draft(processed.draftId)
        val linesBefore = account.vault.transcriptLines(processed.recordingId)
        val metaBefore = account.vault.missingRanges(processed.recordingId)
        val labelBefore = account.vault.callLabel(processed.recordingId)
        assertTrue(linesBefore.isNotEmpty())

        val token = account.repository.markPrivateCall(processed.draftId)
        assertNotNull(token)
        assertNull(account.vault.draftRow(processed.draftId))
        assertTrue(account.vault.transcriptLines(processed.recordingId).isEmpty())
        assertNull(account.vault.callLabel(processed.recordingId))
        assertNull(account.vault.processing(processed.recordingId))
        assertEquals(clock.now, account.vault.callJudgement(processed.recordingId)?.manualPrivateAtMs)
        assertEquals(CallJudgementOutcome.PERSONAL, account.vault.callJudgement(processed.recordingId)?.result)
        assertEquals(1, account.vault.allCallJudgements().size)

        clock.now += 3_999
        assertTrue(account.repository.restorePrivateCall(token!!))
        assertEquals(draftBefore, account.vault.draft(processed.draftId))
        assertEquals(linesBefore, account.vault.transcriptLines(processed.recordingId))
        assertEquals(metaBefore, account.vault.missingRanges(processed.recordingId))
        assertEquals(labelBefore, account.vault.callLabel(processed.recordingId))
        assertNotNull(account.vault.processing(processed.recordingId))
        assertNull(account.vault.callJudgement(processed.recordingId)?.manualPrivateAtMs)
        assertEquals(CallJudgementOutcome.PERSONAL, account.vault.callJudgement(processed.recordingId)?.result)

        // 超過 4 秒就不能再復原，草稿與逐字稿維持刪除，手動標記仍留著。
        val secondToken = account.repository.markPrivateCall(processed.draftId)
        assertNotNull(secondToken)
        val secondMarkedAt = clock.now
        clock.now += 4_001
        assertFalse(account.repository.restorePrivateCall(secondToken!!))
        assertNull(account.vault.draftRow(processed.draftId))
        assertTrue(account.vault.transcriptLines(processed.recordingId).isEmpty())
        assertEquals(secondMarkedAt, account.vault.callJudgement(processed.recordingId)?.manualPrivateAtMs)
    }

    @Test
    fun `標成私人後首頁不再顯示草稿或處理中，復原後首頁草稿回來`() = runBlocking {
        val app = launchApp()
        app.signIn(HandoffFixtures.WORKSPACE)
        val account = app.currentAccount()
        val processed = acceptAndProcess(app, account, "home_private", CallJudgementResult.CALL_JUDGEMENT_RESULT_PERSONAL)
        account.repository.home().first { it.drafts.any { d -> d.draftId == processed.draftId } }

        val token = account.repository.markPrivateCall(processed.draftId)!!
        val after = account.repository.home().first { home ->
            home.drafts.none { it.draftId == processed.draftId } &&
                home.processings.none { it.recordingId == processed.recordingId }
        }
        assertTrue(after.drafts.isEmpty())
        assertTrue(after.processings.isEmpty())

        assertTrue(account.repository.restorePrivateCall(token))
        val restored = account.repository.home().first { home -> home.drafts.any { it.draftId == processed.draftId } }
        assertTrue(restored.drafts.single().personalCall)
    }

    @Test
    fun `結果與手動標記跟著帳號 Vault，換帳號與登出都不跨帳號`() = runBlocking {
        val app = launchApp()
        app.signIn(HandoffFixtures.WORKSPACE)
        val jia = app.currentAccount()
        val processed = acceptAndProcess(app, jia, "account_scope", CallJudgementResult.CALL_JUDGEMENT_RESULT_PERSONAL)
        val token = jia.repository.markPrivateCall(processed.draftId)!!
        assertNotNull(jia.vault.callJudgement(processed.recordingId)?.manualPrivateAtMs)

        app.signIn(HandoffFixtures.OTHER_WORKSPACE)
        val yi = app.currentAccount()
        assertNull(yi.vault.callJudgement(processed.recordingId))
        assertTrue(yi.vault.allCallJudgements().isEmpty())
        assertFalse(yi.repository.restorePrivateCall(token))
        val yiHome = yi.repository.home().first()
        assertTrue(yiHome.drafts.isEmpty() && yiHome.processings.isEmpty())

        app.signedOut()
        app.signIn(HandoffFixtures.WORKSPACE)
        val jiaAgain = app.currentAccount()
        val row = jiaAgain.vault.callJudgement(processed.recordingId)
        assertEquals(CallJudgementOutcome.PERSONAL, row?.result)
        assertNotNull(row?.judgedAtMs)
        assertNotNull(row?.manualPrivateAtMs)
    }

    private data class Processed(val recordingId: String, val draftId: String)

    private suspend fun acceptAndProcess(
        app: com.toptomcruise.missy.v2.data.AppContainer,
        account: com.toptomcruise.missy.v2.data.account.AccountData,
        key: String,
        result: CallJudgementResult? = null,
        verifiedPhone: String? = null,
    ): Processed {
        val fallback = cloud(HandoffFixtures.WORKSPACE).reference.fallback
        if (result != null) {
            fallback.judgementResponse = { CallJudgementResponse.newBuilder().setResult(result).build() }
        }
        val stored = account.repository.acceptCallHandoff(
            handoff = HandoffFixtures.handoff(
                handoffId = "hnd_judgement_$key",
                source = HandoffSource.PHONE_INCOMING,
                segments = 1,
            ),
            open = HandoffFixtures.open(HandoffFixtures.wavBytes(32_000)),
            verifiedCallerName = "林小雨",
            verifiedPhoneNumber = verifiedPhone,
        ) as com.toptomcruise.missy.v2.data.handoff.CallHandoffResult.Stored
        val draftId = "draft_judgement_$key"
        fallback.uploadResponse = { call ->
            segmentUploadResponse {
                segment = recordingSegment {
                    workspaceId = HandoffFixtures.WORKSPACE
                    recordingId = call.recordingId
                    index = call.index
                    startMs = call.startMs
                    endMs = call.endMs
                    localDigest = call.digest
                    state = SegmentState.SEGMENT_STATE_TRANSCRIBED
                }
                text = "我們先用POS。"
                segments.add(
                    transcriptSegment {
                        speakerLabel = "講者 1"
                        startMs = 0
                        endMs = 1_200
                        text = "我們先用POS。"
                    },
                )
            }
        }
        fallback.draft = richDraft(HandoffFixtures.WORKSPACE, draftId, stored.recordingId)
        processingWork(app.accounts, account.workspaceId, stored.recordingId)
        assertNotNull("預期整理出草稿 $draftId", account.vault.draftForRecording(stored.recordingId))
        // 等待快照收到草稿與逐字稿。
        account.repository.draft(draftId).first { it != null }
        return Processed(stored.recordingId, draftId)
    }

    private fun richDraft(workspaceId: String, draftId: String, recordingId: String): Draft =
        Draft.newBuilder()
            .setWorkspaceId(workspaceId)
            .setDraftId(draftId)
            .setRecordingId(recordingId)
            .setRevision(2)
            .setState(DraftState.DRAFT_STATE_READY)
            .setSummary(summary { conclusion = "想先試兩家門市。" })
            .addLetters(
                letter {
                    letterId = "letter_$draftId"
                    this.draftId = draftId
                    channel = LetterChannel.LETTER_CHANNEL_EMAIL
                    revision = 1
                    paragraphs.add(com.toptomcruise.missy.v2.letterParagraph { text = "您好" })
                    ownership.add(com.toptomcruise.missy.v2.fieldOwnership { field = com.toptomcruise.missy.v2.LetterField.LETTER_FIELD_BODY; owner = com.toptomcruise.missy.v2.FieldOwner.FIELD_OWNER_HUMAN })
                },
            )
            .addTodos(
                todoCard {
                    this.workspaceId = workspaceId
                    todoId = "todo_$draftId"
                    this.draftId = draftId
                    text = "整理欄位"
                    state = TodoState.TODO_STATE_ADDED
                    revision = 1
                    due = todoDue {
                        state = TodoDueState.TODO_DUE_STATE_FIXED
                        source = TodoDueSource.TODO_DUE_SOURCE_AGENT
                        dueDate = "2026-12-24"
                    }
                },
            )
            .addPending(
                pendingQuestion {
                    this.workspaceId = workspaceId
                    pendingId = "pending_$draftId"
                    this.draftId = draftId
                    questionKey = "budget_owner"
                    reason = "原話沒說"
                    status = PendingStatus.PENDING_STATUS_OPEN
                    revision = 1
                },
            )
            .build()
}
