package com.toptomcruise.missy.v2.data.state

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.CallJudgementResponse
import com.toptomcruise.missy.v2.CallJudgementResult
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.DraftState
import com.toptomcruise.missy.v2.LetterChannel
import com.toptomcruise.missy.v2.LetterField
import com.toptomcruise.missy.v2.PendingStatus
import com.toptomcruise.missy.v2.Suggestion
import com.toptomcruise.missy.v2.SuggestionState
import com.toptomcruise.missy.v2.brandFact
import com.toptomcruise.missy.v2.SegmentState
import com.toptomcruise.missy.v2.TodoDueSource
import com.toptomcruise.missy.v2.TodoDueState
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.account.AccountSwitchTestBase
import com.toptomcruise.missy.v2.data.account.TestWorkApp
import com.toptomcruise.missy.v2.data.contact.ContactDraft
import com.toptomcruise.missy.v2.data.domain.DueReminderState
import com.toptomcruise.missy.v2.data.handoff.HandoffFixtures
import com.toptomcruise.missy.v2.data.handoff.HandoffSource
import com.toptomcruise.missy.v2.data.judgement.CallJudgementOutcome
import com.toptomcruise.missy.v2.data.upload.processingWork
import com.toptomcruise.missy.v2.draft
import com.toptomcruise.missy.v2.fieldOwnership
import com.toptomcruise.missy.v2.letter
import com.toptomcruise.missy.v2.letterParagraph
import com.toptomcruise.missy.v2.pendingQuestion
import com.toptomcruise.missy.v2.recordingSegment
import com.toptomcruise.missy.v2.segmentUploadResponse
import com.toptomcruise.missy.v2.summary
import com.toptomcruise.missy.v2.todoCard
import com.toptomcruise.missy.v2.todoDue
import com.toptomcruise.missy.v2.transcriptSegment
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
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
import org.robolectric.annotation.Config

/**
 * 票 #233 手機端：判斷結果投影到草稿卡與草稿頁，手動標成私人刪草稿與逐字稿、4 秒內可復原，
 * 結果與手動標記都只留在該帳號的 Vault。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = TestWorkApp::class)
class CallJudgementProjectionTest : AccountSwitchTestBase() {
    // 這一組驗的是「判成私人照常整理、只標記」（票 #233）；票 #339 的略過行為在 CallSkipTest。
    override val appCallSkipMode get() = com.toptomcruise.missy.v2.data.judgement.CallSkipMode.MARK_ONLY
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
        val letterId = draftBefore.lettersList.first().letterId
        account.vault.renameSpeaker(processed.recordingId, "講者 1", "還原講者")
        account.draftEditor.setLetterDraftText(letterId, LetterField.LETTER_FIELD_BODY, "還原信稿")
        account.vault.setSetting("draft_snooze:${processed.draftId}", "9999999999999")
        account.vault.setSetting("deal_new_name:${processed.draftId}", "還原案名")
        assertTrue(linesBefore.isNotEmpty())

        val token = account.repository.markPrivateCall(processed.draftId)
        assertNotNull(token)
        assertNull(account.vault.draftRow(processed.draftId))
        assertTrue(account.vault.isDraftDeleted(processed.draftId))
        assertTrue(account.vault.transcriptLines(processed.recordingId).isEmpty())
        assertNull(account.vault.callLabel(processed.recordingId))
        assertNull(account.vault.processing(processed.recordingId))
        assertEquals(clock.now, account.vault.callJudgement(processed.recordingId)?.manualPrivateAtMs)
        assertEquals(CallJudgementOutcome.PERSONAL, account.vault.callJudgement(processed.recordingId)?.result)
        assertEquals(1, account.vault.allCallJudgements().size)

        clock.now += 3_999
        assertTrue(account.repository.restorePrivateCall(token!!))
        assertFalse("復原要清掉已刪除記號", account.vault.isDraftDeleted(processed.draftId))
        assertEquals(draftBefore, account.vault.draft(processed.draftId))
        assertEquals(linesBefore, account.vault.transcriptLines(processed.recordingId))
        assertEquals(metaBefore, account.vault.missingRanges(processed.recordingId))
        assertEquals(labelBefore, account.vault.callLabel(processed.recordingId))
        assertEquals("還原講者", account.vault.speakerNames(processed.recordingId)["講者 1"])
        assertEquals("還原信稿", account.draftEditor.letterDraftText(letterId, LetterField.LETTER_FIELD_BODY))
        assertEquals("9999999999999", account.vault.setting("draft_snooze:${processed.draftId}"))
        assertEquals("還原案名", account.vault.setting("deal_new_name:${processed.draftId}"))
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

    @Test
    fun `審查重現：標私人過四秒後補拉不會把草稿建回來，快照已釋放`() = runBlocking {
        val app = launchApp()
        app.signIn(HandoffFixtures.WORKSPACE)
        val account = app.currentAccount()
        val processed = acceptAndProcess(app, account, "refresh", CallJudgementResult.CALL_JUDGEMENT_RESULT_PERSONAL)
        account.draftEditor.markRefreshNeeded(processed.draftId)
        val token = account.repository.markPrivateCall(processed.draftId)!!
        assertNull(account.vault.draftRow(processed.draftId))
        assertTrue(account.vault.isDraftDeleted(processed.draftId))
        clock.now += 4_001
        assertTrue(account.draftEditor.refreshPendingDrafts())
        assertNull("補拉不得把私人草稿建回來", account.vault.draftRow(processed.draftId))
        assertTrue("已刪除記號要留著擋後續寫回", account.vault.isDraftDeleted(processed.draftId))
        assertNull(account.repository.draft(processed.draftId).first())
        assertTrue("逾時後草稿刷新記號也要清掉", account.vault.pendingRefreshDraftIds().isEmpty())
        assertNull(account.vault.setting("draft_needs_refresh:${processed.draftId}"))
        assertEquals("逾時後快照要釋放", 0, account.vault.pendingPrivateDeletionCountForTest())
        assertFalse("逾時後不能再復原", account.repository.restorePrivateCall(token))
    }

    @Test
    fun `四秒到期計時器自動釋放快照，不用等下一次操作`() = runBlocking {
        val app = launchApp()
        app.signIn(HandoffFixtures.WORKSPACE)
        val account = app.currentAccount()
        val processed = acceptAndProcess(app, account, "timer_release", CallJudgementResult.CALL_JUDGEMENT_RESULT_PERSONAL)
        val token = account.repository.markPrivateCall(processed.draftId)!!
        // 不推進假時鐘、也不呼叫其他 Vault 方法：只能靠 4 秒計時器自己釋放。
        val deadline = System.currentTimeMillis() + 6_000
        while (System.currentTimeMillis() < deadline && account.vault.pendingPrivateDeletionCountForTest() > 0) {
            Thread.sleep(50)
        }
        assertEquals(0, account.vault.pendingPrivateDeletionCountForTest())
        assertFalse("計時器到期後不能再復原", account.repository.restorePrivateCall(token))
    }

    @Test
    fun `審查：講者與信稿內文及其他以這一場為鍵的資料標私人過四秒後都查不到`() = runBlocking {
        val app = launchApp()
        app.signIn(HandoffFixtures.WORKSPACE)
        val account = app.currentAccount()
        val processed = acceptAndProcess(app, account, "remnants", CallJudgementResult.CALL_JUDGEMENT_RESULT_PERSONAL)
        val vault = account.vault
        val draftId = processed.draftId
        val recordingId = processed.recordingId
        val draft = vault.draft(draftId)
        val letterId = draft.lettersList.first().letterId
        val todoId = draft.todosList.first().todoId
        val pendingId = draft.pendingList.first().pendingId
        val suggestionId = "suggestion_$draftId"
        val factId = "fact_$draftId"
        vault.saveSuggestion(
            Suggestion.newBuilder()
                .setWorkspaceId(HandoffFixtures.WORKSPACE)
                .setSuggestionId(suggestionId)
                .setLetterId(letterId)
                .setBaseRevision(1)
                .setField(LetterField.LETTER_FIELD_BODY)
                .setOriginalText("原文")
                .setProposedText("提議")
                .setState(SuggestionState.SUGGESTION_STATE_PENDING)
                .build(),
        )
        vault.saveBrandFact(
            brandFact {
                workspaceId = HandoffFixtures.WORKSPACE
                brandFactId = factId
                brandId = "brand_a"
                this.pendingId = pendingId
                text = "private fact"
            },
        )
        vault.renameSpeaker(recordingId, "講者 1", "private-speaker")
        vault.insertMeetingLabelIfAbsent(recordingId, "private-meeting", 1, 2)
        account.draftEditor.setLetterDraftText(letterId, LetterField.LETTER_FIELD_BODY, "private-body")
        val keys = listOf(
            "letter_draft:$letterId:${LetterField.LETTER_FIELD_BODY.name}" to "private-body",
            "letter_draft_owner:$letterId:${LetterField.LETTER_FIELD_BODY.name}" to "cm_private",
            "draft_snooze:$draftId" to "9999999999999",
            "deal_snooze:$draftId" to "9999999999999",
            "deal_new_name:$draftId" to "private-deal",
            "deal_new_name_owner:$draftId" to "cm_private",
            "deal_last:$draftId" to """{"draftId":"$draftId"}""",
            "draft_needs_refresh:$draftId" to "1",
            "custom_$draftId" to "private custom",
        )
        keys.forEach { (key, value) -> vault.setSetting(key, value) }
        assertEquals("private-speaker", vault.speakerNames(recordingId)["講者 1"])
        assertEquals("private-body", account.draftEditor.letterDraftText(letterId, LetterField.LETTER_FIELD_BODY))

        assertNotNull(account.repository.markPrivateCall(draftId))
        assertTrue(vault.isDraftDeleted(draftId))
        clock.now += 4_001
        // 任何讀取都會先釋放到期快照，並再掃一次殘留。
        assertEquals(0, vault.pendingPrivateDeletionCountForTest())
        assertNull(account.draftEditor.refreshPendingDrafts().let { vault.draftRow(draftId) })

        val checks: List<Pair<String, Any?>> = listOf(
            "draftRow" to vault.draftRow(draftId),
            "draftForRecording" to vault.draftForRecording(recordingId),
            "letters" to vault.letters(draftId),
            "suggestions" to vault.suggestions(draftId),
            "todos" to vault.todos(draftId),
            "pendings" to vault.pendingCards(draftId),
            "brandFacts" to vault.brandFacts(draftId),
            "transcriptLines" to vault.transcriptLines(recordingId),
            "transcriptMeta" to vault.missingRanges(recordingId),
            "speakerNames" to vault.speakerNames(recordingId),
            "callLabel" to vault.callLabel(recordingId),
            "meetingLabel" to vault.meetingLabel(recordingId),
            "processing" to vault.processing(recordingId),
            "dueReminders" to vault.dueReminders().filter { it.todoId == todoId },
            "letterDraftText" to account.draftEditor.letterDraftText(letterId, LetterField.LETTER_FIELD_BODY),
            "settings" to vault.settings().filterKeys { key ->
                listOf(draftId, recordingId, letterId, todoId, pendingId, suggestionId, factId).any { key.contains(it) }
            },
        )
        checks.forEach { (name, value) ->
            val empty = when (value) {
                null -> true
                is Collection<*> -> value.isEmpty()
                is Map<*, *> -> value.isEmpty()
                is String -> value.isEmpty()
                else -> false
            }
            assertTrue("$name 還留有私人資料：$value", empty)
        }
    }

    @Test
    fun `審查：在途補拉晚到不建回草稿，所有寫回路徑看到記號都丟掉`() = runBlocking {
        val app = launchApp()
        app.signIn(HandoffFixtures.WORKSPACE)
        val account = app.currentAccount()
        val processed = acceptAndProcess(app, account, "inflight", CallJudgementResult.CALL_JUDGEMENT_RESULT_PERSONAL)
        val vault = account.vault
        val draft = vault.draft(processed.draftId)
        val fallback = cloud(HandoffFixtures.WORKSPACE).reference.fallback
        val gate = CompletableDeferred<Unit>()
        fallback.getDraftGate = gate
        val callsBefore = fallback.getDraftCalls
        val late = async(Dispatchers.Default) { account.draftEditor.refresh(processed.draftId) }
        withTimeout(5_000) {
            while (fallback.getDraftCalls == callsBefore) kotlinx.coroutines.delay(10)
        }
        assertNotNull(account.repository.markPrivateCall(processed.draftId))
        gate.complete(Unit)
        withTimeout(5_000) { late.await() }
        assertNull("在途回應晚到也不得建回草稿", vault.draftRow(processed.draftId))

        // 直接走各種 DraftEditor/Vault 寫回入口：記號還在就全部丟掉。
        vault.saveDraft(draft)
        vault.saveLetter(draft.lettersList.first())
        vault.saveTodo(draft.todosList.first())
        vault.savePending(vault.pendingCards(processed.draftId).firstOrNull() ?: com.toptomcruise.missy.v2.data.draft.PendingCard(draft.pendingList.first(), ""))
        vault.saveSuggestion(
            Suggestion.newBuilder()
                .setSuggestionId("late_suggestion")
                .setLetterId(draft.lettersList.first().letterId)
                .setState(SuggestionState.SUGGESTION_STATE_PENDING)
                .build(),
        )
        vault.appendTranscriptLine(processed.recordingId, 0, 0, "講者 1", 0, 1, "遲到的逐字稿")
        vault.saveTranscriptMeta(processed.recordingId, 1, 1, "", 1)
        vault.renameSpeaker(processed.recordingId, "講者 1", "遲到的講者")
        vault.insertCallLabelIfAbsent(processed.recordingId, "INCOMING", "遲到標籤")
        vault.insertMeetingLabelIfAbsent(processed.recordingId, "遲到行程", 1, 2)
        vault.putProcessing(processed.recordingId, "UPLOADING", "")
        vault.setSetting("draft_snooze:${processed.draftId}", "9999999999999")
        vault.setSetting("letter_draft:${draft.lettersList.first().letterId}:BODY", "遲到的信稿")
        // 審查重現：DueReminderCoordinator 先算好計畫，標私人 4 秒到期後才晚到寫入提醒，也必須丟掉。
        clock.now += 4_001
        vault.expirePrivateDeletions(clock.now)
        val todoId = draft.todosList.first().todoId
        assertTrue(vault.isDraftDeleted(processed.draftId))
        assertNull(vault.draftRow(processed.draftId))
        assertTrue(vault.todos(processed.draftId).isEmpty())
        assertTrue("到期後私人待辦的提醒應已清空：${vault.dueReminders()}", vault.dueReminders().none { it.todoId == todoId })
        vault.putDueReminder(todoId, "2026-12-23", DueReminderState.PENDING)
        vault.setDueReminderState(todoId, "2026-12-23", DueReminderState.SKIPPED)
        account.draftEditor.markRefreshNeeded(processed.draftId)
        assertNull(vault.draftRow(processed.draftId))
        assertTrue(vault.letters(processed.draftId).isEmpty())
        assertTrue(vault.todos(processed.draftId).isEmpty())
        assertTrue(vault.transcriptLines(processed.recordingId).isEmpty())
        assertTrue(vault.speakerNames(processed.recordingId).isEmpty())
        assertNull(vault.callLabel(processed.recordingId))
        assertNull(vault.meetingLabel(processed.recordingId))
        assertNull(vault.processing(processed.recordingId))
        assertTrue("私人待辦的提醒不得被晚到寫入建回：${vault.dueReminders()}", vault.dueReminders().none { it.todoId == todoId })
        assertTrue(vault.settings().keys.none { it.contains(processed.draftId) || it.contains(draft.lettersList.first().letterId) })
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
            open = HandoffFixtures.open(HandoffFixtures.wavBytes(HandoffFixtures.LONG_CALL_BYTES)),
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
