package com.toptomcruise.missy.v2.data.contract

import com.toptomcruise.missy.v2.data.net.readChatEvents
import okio.Buffer
import org.junit.jupiter.api.Assertions.assertThrows
import com.toptomcruise.missy.v2.data.draft.LegacyWrite
import com.toptomcruise.missy.v2.data.undo
import com.toptomcruise.missy.v2.data.seedLegacyWrite
import com.google.protobuf.Message
import com.toptomcruise.missy.v2.AttachmentState
import com.toptomcruise.missy.v2.AssignDraftTodoDeal
import com.toptomcruise.missy.v2.AssignDraftTodoDealResult
import com.toptomcruise.missy.v2.Brand
import com.toptomcruise.missy.v2.BrandFactState
import com.toptomcruise.missy.v2.CallJudgementResponse
import com.toptomcruise.missy.v2.CallJudgementResult
import com.toptomcruise.missy.v2.CreateBrandRequest
import com.toptomcruise.missy.v2.CreateDraftRequest
import com.toptomcruise.missy.v2.DealUpdateApplyResult
import com.toptomcruise.missy.v2.DealUpdateApplySkipReason
import com.toptomcruise.missy.v2.DealUpdateItem
import com.toptomcruise.missy.v2.DealUpdateSuggestion
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.DealProgressCandidateState
import com.toptomcruise.missy.v2.DraftAutoUndoScope
import com.toptomcruise.missy.v2.DealSnapshot
import com.toptomcruise.missy.v2.DraftAutoActionKind
import com.toptomcruise.missy.v2.DraftAutoState
import com.toptomcruise.missy.v2.UndoDraftAutoActions
import com.toptomcruise.missy.v2.UndoDraftAutoActionsResult
import com.toptomcruise.missy.v2.FieldOwner
import com.toptomcruise.missy.v2.Letter
import com.toptomcruise.missy.v2.LetterEdit
import com.toptomcruise.missy.v2.LetterField
import com.toptomcruise.missy.v2.MutationInProgressResponse
import com.toptomcruise.missy.v2.RewriteLetterRequest
import com.toptomcruise.missy.v2.LocalSourceRef
import com.toptomcruise.missy.v2.PendingAnswer
import com.toptomcruise.missy.v2.PendingStatus
import com.toptomcruise.missy.v2.Receipt
import com.toptomcruise.missy.v2.ReceiptStatus
import com.toptomcruise.missy.v2.RecordingSegment
import com.toptomcruise.missy.v2.SegmentState
import com.toptomcruise.missy.v2.SegmentUploadResponse
import com.toptomcruise.missy.v2.SourceAvailability
import com.toptomcruise.missy.v2.Suggestion
import com.toptomcruise.missy.v2.SuggestionState
import com.toptomcruise.missy.v2.Summary
import com.toptomcruise.missy.v2.TodoAction
import com.toptomcruise.missy.v2.TodoActionKind
import com.toptomcruise.missy.v2.TodoAutoState
import com.toptomcruise.missy.v2.TodoCard
import com.toptomcruise.missy.v2.TodoDueSource
import com.toptomcruise.missy.v2.TodoDueState
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.TranscriptSegment
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.db.Recording_segment
import com.toptomcruise.missy.v2.data.db.Recording_session
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.domain.LetterMerge
import com.toptomcruise.missy.v2.data.domain.Retention
import com.toptomcruise.missy.v2.data.domain.SourcePanel
import com.toptomcruise.missy.v2.data.draft.DraftEditor
import com.toptomcruise.missy.v2.data.draft.MutationRoute
import com.toptomcruise.missy.v2.data.draft.LegacyWriteDrain
import com.toptomcruise.missy.v2.data.draft.LegacyWriteStatus
import com.toptomcruise.missy.v2.data.draft.PendingMutation
import com.toptomcruise.missy.v2.data.draft.UndoWindow
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.ProtoJson
import com.toptomcruise.missy.v2.data.terms.RememberedTermsCodec
import com.toptomcruise.missy.v2.data.testVault
import com.toptomcruise.missy.v2.data.tempDir
import com.toptomcruise.missy.v2.data.upload.ProcessOutcome
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import com.toptomcruise.missy.v2.data.upload.SegmentUploader
import com.toptomcruise.missy.v2.letter
import com.toptomcruise.missy.v2.recordingSegment
import com.toptomcruise.missy.v2.segmentUploadResponse
import com.toptomcruise.missy.v2.todoCard
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import java.io.File

/**
 * contract 的 vectors JSON 在 Android 端重放：與 cloud（Vitest）讀同一份檔案，
 * 逐位元組一致才算跨端契約成立（contract/AGENTS.md §4）。
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ContractVectorReplayTest {
    private lateinit var vectorDir: File
    private lateinit var clock: FixedClock
    private lateinit var vault: Vault
    private lateinit var api: FakeCloudApi
    private lateinit var editor: DraftEditor
    private lateinit var sender: LegacyWriteDrain

    @BeforeAll
    fun setUp() {
        vectorDir = File(System.getProperty("missy.contractVectors") ?: error("少了 missy.contractVectors"))
        assertTrue(vectorDir.isDirectory, "向量目錄不存在：$vectorDir")
        clock = FixedClock()
        vault = testVault(clock)
        api = FakeCloudApi()
        editor = DraftEditor(vault, api, clock, {})
        sender = LegacyWriteDrain(vault, api, clock, onReceipt = { m, r -> editor.applyReceipt(m, r) })
    }

    @Test
    fun `draft-request-transcript-lines：空 brand_id 與結構化逐字稿行跨端一致`() {
        val vector = vector("draft-request-transcript-lines.json")
        val request = parseOf<CreateDraftRequest>(vector.getJSONObject("request"))
        val expect = vector.getJSONObject("expect")

        assertEquals("", request.brandId)
        assertEquals(expect.getInt("line_count"), request.transcriptCount)
        assertEquals(expect.getString("first_speaker"), request.getTranscript(0).speakerLabel)
        assertEquals(expect.getString("first_start_ms").toLong(), request.getTranscript(0).startMs)
        assertEquals(expect.getString("timezone"), request.timezone)
        assertEquals(expect.getString("duration_ms").toLong(), request.durationMs)
        assertEquals(expect.getInt("segment_count"), request.segmentCount)
        assertEquals(expect.getInt("missing_range_count"), request.missingRangesCount)
        assertTrue(request.brandId.isEmpty() && expect.getBoolean("brand_id_empty_means_derived"))
    }

    @Test
    fun `chat-turn-events：進度照順序、回應讀得出卡片，失敗與沒收完都不算成功`() {
        val vector = vector("chat-turn-events.json")
        val success = vector.getJSONObject("success")
        val expect = success.getJSONObject("expect")
        val progress = mutableListOf<String>()

        val response = readChatEvents(Buffer().writeUtf8(success.getString("body")), progress::add)

        assertEquals(listOf(expect.getJSONArray("progress").getString(0)), progress)
        assertEquals(expect.getString("reply"), response.reply)
        assertEquals(expect.getJSONArray("card_ids").getString(0), response.getCards(0).id)
        assertEquals(expect.getInt("total"), response.total)

        val failed = vector.getJSONObject("failure")
        val error = assertThrows(ApiException::class.java) { readChatEvents(Buffer().writeUtf8(failed.getString("body"))) {} }
        assertEquals(failed.getJSONObject("expect").getString("code"), error.code)
        assertEquals(failed.getJSONObject("expect").getInt("status"), error.status)

        val cut = assertThrows(ApiException::class.java) {
            readChatEvents(Buffer().writeUtf8(vector.getJSONObject("cut_off").getString("body"))) {}
        }
        assertEquals(ApiException.CODE_NETWORK, cut.code)
    }

    @Test
    fun `mutation-replay：同一個 client_mutation_id 回同一張回執`() {
        val vector = vector("mutation-replay.json")
        val edit = parseOf<LetterEdit>(vector.getJSONObject("letter_edit"))
        assertEquals("cm_20261211_0001", edit.mutation.clientMutationId)
        assertEquals(4, edit.mutation.baseRevision)
        assertEquals(LetterField.LETTER_FIELD_SUBJECT, edit.field)

        val first = parseOf<Receipt>(vector.getJSONObject("first_receipt"))
        val replayed = parseOf<Receipt>(vector.getJSONObject("replayed_receipt"))
        assertEquals(first, replayed)
        assertEquals(5, first.revision)

        vault.insertReceipt("cm_20261211_0001", ProtoJson.write(first), first.status.name, first.revision, 0)
        vault.insertReceipt("cm_20261211_0001", ProtoJson.write(replayed), replayed.status.name, replayed.revision, 0)
        assertEquals(5, vault.receipt("cm_20261211_0001")!!.revision)
    }

    @Test
    fun `subject-human-wins：AI 新版只是建議，主旨留人的版本`() {
        val vector = vector("subject-human-wins.json")
        val local = parseOf<Letter>(vector.getJSONObject("letter"))
        val suggestion = parseOf<Suggestion>(vector.getJSONObject("ai_suggestion"))
        assertTrue(local.ownershipList.any { it.field == LetterField.LETTER_FIELD_SUBJECT && it.owner == FieldOwner.FIELD_OWNER_HUMAN })

        // 雲端誤把 AI 版寫進信件時的極端情況：合併仍以人改的版本為準。
        val aiLetter = local.toBuilder().setSubject(suggestion.proposedText).clearOwnership().build()
        val merged = LetterMerge.merge(local, aiLetter)
        assertEquals("今日門市導入訪談重點（我改的）", merged.subject)
        assertEquals(FieldOwner.FIELD_OWNER_HUMAN, merged.ownershipList.single { it.field == LetterField.LETTER_FIELD_SUBJECT }.owner)
        assertEquals(SuggestionState.SUGGESTION_STATE_PENDING, suggestion.state)
    }

    @Test
    fun `attachments-no-resurrection：人移除的附件不復活，AI 新附件只停在建議`() {
        val vector = vector("attachments-no-resurrection.json")
        val letter = parseOf<Letter>(vector.getJSONObject("letter"))
        val proposal = parseOf<Suggestion>(vector.getJSONObject("ai_proposal"))
        val removed = letter.attachmentsList.single { it.attachmentId == "att_old_quote" }
        assertEquals(AttachmentState.ATTACHMENT_STATE_REMOVED_BY_HUMAN, removed.state)

        // 就算伺服器/AI 把舊報價單寫回 PRESENT，合併後 tombstone 仍然優先。
        val resurrected = letter.toBuilder().apply {
            val index = attachmentsList.indexOfFirst { it.attachmentId == "att_old_quote" }
            setAttachments(index, getAttachments(index).toBuilder().setState(AttachmentState.ATTACHMENT_STATE_PRESENT).build())
        }.build()
        val merged = LetterMerge.merge(letter, resurrected)
        assertEquals(
            AttachmentState.ATTACHMENT_STATE_REMOVED_BY_HUMAN,
            merged.attachmentsList.single { it.attachmentId == "att_old_quote" }.state,
        )
        assertFalse(letter.attachmentsList.any { it.attachmentId == "att_case_study" })
        assertEquals(2, proposal.proposedAttachmentsCount)
        assertEquals(LetterField.LETTER_FIELD_ATTACHMENTS, proposal.field)
        assertEquals(vector.getJSONObject("expect").getBoolean("no_mutation"), true)
    }

    @Test
    fun `undo-window：4 秒內按復原，雲端什麼都收不到`() = runBlocking {
        val vector = vector("undo-window.json")
        assertEquals(UndoWindow.WINDOW_MS, vector.getJSONObject("undo_window").getLong("window_ms"))
        val action = vector.getJSONObject("action")
        val todo = todoCard {
            workspaceId = "ws_qinghe"
            todoId = "todo_qinghe_2"
            draftId = "draft_qinghe_20261211"
            text = "整理 POS 欄位對照表"
            state = TodoState.TODO_STATE_SUGGESTED
            revision = 3
        }
        val draft = Draft.newBuilder()
            .setWorkspaceId("ws_qinghe")
            .setDraftId("draft_qinghe_20261211")
            .setRecordingId("rec_qinghe_20261211")
            .setRevision(1)
            .addTodos(todo)
            .build()
        vault.saveDraft(draft)
        // 按下那一刻先記在記憶體，雲端什麼都還沒收到（票 #87／#108 之後所有待辦動作都走連網）。
        val id = requireNotNull(
            editor.startOnlineTodoAction("todo_qinghe_2", TodoActionKind.TODO_ACTION_KIND_REMOVE, onlineNow = true),
        )
        assertEquals(0, api.sentMutations.size)
        clock.now += vector.getLong("undone_after_ms")
        // 4 秒內按復原：整件事沒發生過，連送出都不會發生。
        assertTrue(editor.undo(id))
        assertEquals(0, sender.drain().sent)
        assertEquals(0, api.sentMutations.size)
        assertEquals(TodoState.TODO_STATE_SUGGESTED, vault.todo("todo_qinghe_2")!!.state)
    }

    @Test
    fun `remembered-terms：只隨上傳帶出，編碼後不超過 8 KB`() {
        val vector = vector("remembered-terms-context.json")
        val terms = parseTerms(vector)
        val header = RememberedTermsCodec.encode(terms)
        assertTrue(header.toByteArray().size <= vector.getJSONObject("header").getLong("max_bytes"))
        val replacements = RememberedTermsCodec.decode(header).map { it.replacement }
        val expected = vector.getJSONObject("stt_request").getJSONObject("context").getJSONArray("terms")
        assertEquals((0 until expected.length()).map { expected.getString(it) }, replacements)
        assertFalse(vector.getJSONObject("expect").getBoolean("cloud_stores_terms"))
    }

    @Test
    fun `transcript-speaker-segments：時間碼換成整場毫秒，只回手機`() = runBlocking {
        val vector = vector("transcript-speaker-segments.json")
        val offset = vector.getLong("segment_offset_ms")
        val expected = vector.getJSONArray("expected_segments")
        val lines = (0 until expected.length()).map { index ->
            val item = expected.getJSONObject(index)
            TranscriptSegment.newBuilder()
                .setSpeakerLabel(item.getString("speaker_label"))
                .setStartMs(item.getLong("start_ms"))
                .setEndMs(item.getLong("end_ms"))
                .setText(item.getString("text"))
                .build()
        }
        val session = Recording_session(
            recording_id = "rec_speakers",
            workspace_id = "ws_qinghe",
            device_id = "device_record_phone",
            meeting_id = "meeting_1",
            brand_id = "brand_qinghe",
            started_at = clock.now,
            ended_at = clock.now + 1_200_000,
            duration_ms = 1_200_000,
            segment_count = 1,
            consent_version = 3,
            audio_expires_at = Retention.audioExpiresAt(clock.now),
            transcript_expires_at = Retention.transcriptExpiresAt(clock.now),
            interrupted_at = null,
        )
        vault.saveSession(session)
        val wav = File(tempDir(), "00001.wav").apply { writeBytes(ByteArray(64)) }
        vault.saveSegment(
            Recording_segment(
                recording_id = "rec_speakers",
                idx = 1,
                start_ms = offset,
                end_ms = offset + 600_000,
                file_path = wav.absolutePath,
                local_digest = "sha256:speakers",
                state = "SEGMENT_STATE_LOCAL",
                attempts = 0,
                failure = null,
                transcribed_at = null,
                audio_removed = 0,
            ),
        )
        val response = segmentUploadResponse {
            segment = recordingSegment {
                workspaceId = "ws_qinghe"
                recordingId = "rec_speakers"
                index = 1
                startMs = offset
                endMs = offset + 600_000
                localDigest = "sha256:speakers"
                state = SegmentState.SEGMENT_STATE_TRANSCRIBED
            }
            text = lines.joinToString("") { it.text }
            segments.addAll(lines)
        }
        api.uploadResponse = { response }
        api.draft = Draft.newBuilder()
            .setWorkspaceId("ws_qinghe")
            .setDraftId("draft_speakers")
            .setRecordingId("rec_speakers")
            .setRevision(1)
            .build()
        val coordinator = ProcessingCoordinator(vault, api, SegmentUploader(api, { emptyList() }), clock)
        assertTrue(coordinator.process("rec_speakers") is ProcessOutcome.Ready)

        val stored = vault.transcriptLines("rec_speakers")
        assertEquals(lines.map { it.speakerLabel }, stored.map { it.speaker_label })
        assertEquals(lines.map { it.startMs }, stored.map { it.start_ms })
        assertEquals(lines.map { it.endMs }, stored.map { it.end_ms })
        // 雲端只收到音訊與標頭；逐字稿與講者分段留在手機。
        assertEquals(1, api.uploads.size)
        assertEquals(offset + 1_200, stored.first().end_ms)
    }

    @Test
    fun `pending-answer-one-source：一筆待查一筆品牌事實，三處共用 pending_id`() {
        val vector = vector("pending-answer-one-source.json")
        val answer = parseOf<PendingAnswer>(vector.getJSONObject("answer"))
        val fact = vector.getJSONObject("brand_fact")
        val summary = vector.getJSONObject("summary_point")
        val evidence = vector.getJSONObject("facet_evidence")
        val paragraph = vector.getJSONObject("letter_paragraph")
        assertEquals(answer.text, fact.getString("text"))
        assertEquals(answer.pendingId, fact.getString("pending_id"))
        assertEquals(answer.pendingId, evidence.getString("pending_id"))
        assertEquals(answer.pendingId, summary.getString("pending_id"))
        assertEquals(answer.pendingId, paragraph.getString("pending_id"))
        assertTrue(vector.getJSONObject("expect").getBoolean("all_surfaces_share_pending"))
    }

    @Test
    fun `todo-date-only：只有日期不冒出時刻`() {
        val vector = vector("todo-date-only.json")
        val todo = parseOf<TodoCard>(vector.getJSONObject("todo"))
        assertEquals(TodoDueState.TODO_DUE_STATE_FIXED, todo.due.state)
        assertEquals("2026-12-14", todo.due.dueDate)
        assertFalse(todo.due.hasDueAt())
        assertEquals(TodoDueSource.TODO_DUE_SOURCE_AGENT, todo.due.source)
        assertFalse(vector.getJSONObject("expect").getBoolean("has_due_at"))
    }

    @Test
    fun `todo-reminder-title：新欄位可讀、不認得的欄位被忽略，COMPLETE 是新的動作`() {
        val vector = vector("todo-reminder-title.json")
        val todo = parseOf<TodoCard>(vector.getJSONObject("todo"))
        assertEquals("整理 POS 欄位對照表", todo.reminderTitle)
        assertEquals(TodoState.TODO_STATE_ADDED, todo.state)
        assertEquals(5, TodoActionKind.TODO_ACTION_KIND_COMPLETE.number)
        assertEquals(6, TodoActionKind.TODO_ACTION_KIND_UPDATE_TEXT.number)
        val textAction = parseOf<TodoAction>(
            JSONObject()
                .put(
                    "mutation",
                    JSONObject()
                        .put("workspace_id", "ws_qinghe")
                        .put("client_mutation_id", "cm_text")
                        .put("entity_id", "todo_qinghe_2")
                        .put("base_revision", "2"),
                )
                .put("kind", "TODO_ACTION_KIND_UPDATE_TEXT")
                .put("text", "整理 POS 欄位對照表寄給林經理與倉管主管"),
        )
        assertEquals(TodoActionKind.TODO_ACTION_KIND_UPDATE_TEXT, textAction.kind)
        assertEquals("整理 POS 欄位對照表寄給林經理與倉管主管", textAction.text)
        assertTrue(vector.getJSONObject("expect").getBoolean("unknown_field_ignored"))

        // 舊版 App 收到不認得的新欄位：忽略而不是整包失敗。
        val withUnknown = JSONObject(vector.getJSONObject("todo").toString()).put("future_additive_field", "x")
        val parsed = parseOf<TodoCard>(withUnknown)
        assertEquals(todo, parsed)
    }

    @Test
    fun `other-device-excerpt：換手機保留摘錄但不假裝能播放`() {
        val vector = vector("other-device-excerpt.json")
        val ref = parseOf<LocalSourceRef>(vector.getJSONObject("source_ref"))
        val resolved = SourcePanel.resolve(
            ref = ref,
            currentDeviceId = "device_other_phone",
            audioExists = false,
            transcriptExists = false,
            audioExpiresAtMs = null,
            transcriptExpiresAtMs = null,
            nowMs = clock.now,
        )
        assertEquals(SourceAvailability.SOURCE_AVAILABILITY_OTHER_DEVICE, resolved.availability)
        assertEquals("總部這邊就能簽", resolved.excerpt)
        assertFalse(vector.getJSONObject("expect").getBoolean("audio_playable"))
        assertFalse(vector.getJSONObject("expect").getBoolean("full_transcript_available"))
    }

    @Test
    fun `never-ask-again：狀態改為不再問，不建負面事實`() {
        val vector = vector("never-ask-again.json")
        val answered = vector.getJSONObject("answered_question")
        assertEquals(PendingStatus.PENDING_STATUS_NEVER_ASK_AGAIN.name, answered.getString("status"))
        val suppression = vector.getJSONObject("suppression")
        assertEquals("brand_qinghe", suppression.getString("brand_id"))
        assertEquals("budget_owner", suppression.getString("question_key"))
        assertFalse(vector.getJSONObject("expect").getBoolean("negative_brand_fact"))
        val next = vector.getJSONObject("next_meeting_same_brand").getJSONArray("pending")
        assertEquals("quant_target", next.getJSONObject(0).getString("question_key"))
    }

    /**
     * 票 #164 退修：409「還在處理」與改寫請求是新的線路格式（contract/proto/missy/v2/http.proto），
     * 兩端讀同一份黃金本文。手機送出的改寫本文要解析得回同一筆，409 的信封也要讀得到同一個等待時間。
     */
    @Test
    fun `mutation-in-progress：409 信封與改寫請求跨端讀同一份`() {
        val vector = vector("mutation-in-progress.json")
        assertEquals(409, vector.getInt("status"))

        val inProgress = parseOf<MutationInProgressResponse>(vector.getJSONObject("body"))
        assertEquals(ApiException.CODE_IN_PROGRESS, inProgress.error.code)
        assertEquals(1000L, inProgress.error.retryAfterMs.toLong())

        val golden = parseOf<RewriteLetterRequest>(vector.getJSONObject("rewriteRequest"))
        assertEquals("cm_vector_rewrite", golden.clientMutationId)
        // 手機是照契約組請求本文（ApiClient.rewrite）：寫出去再讀回來要等於黃金本文那一筆。
        val written = RewriteLetterRequest.newBuilder()
            .setField("subject")
            .setParagraphIndex(1)
            .setAsk("shorter")
            .setClientMutationId("cm_vector_rewrite")
            .build()
        assertEquals(golden, parseOf<RewriteLetterRequest>(JSONObject(ProtoJson.write(written))))
    }

    /**
     * 票 #233／#239：通話判斷端點與回應只有 result 一個欄位；三種結果與契約向量一致。
     */
    @Test
    fun `call-judgement-result：端點與回應只有 result，三種結果跨端一致`() {
        val vector = vector("call-judgement.json")
        val endpoint = vector.getJSONObject("endpoint")
        assertEquals("POST", endpoint.getString("method"))
        assertEquals("/v1/recordings/:recordingId/call-judgement", endpoint.getString("path"))
        assertEquals("bearer_session", endpoint.getString("auth"))
        val expect = vector.getJSONObject("expect")
        val cases = vector.getJSONArray("cases")
        val seen = mutableListOf<CallJudgementResult>()
        for (index in 0 until cases.length()) {
            val wire = cases.getJSONObject(index).getString("result")
            val response = parseOf<CallJudgementResponse>(JSONObject().put("result", wire))
            seen += response.result
            val json = JSONObject(ProtoJson.write(response))
            assertEquals(listOf("result"), json.keys().asSequence().toList())
            assertEquals(wire, json.getString("result"))
        }
        assertEquals(
            setOf(
                CallJudgementResult.CALL_JUDGEMENT_RESULT_BUSINESS,
                CallJudgementResult.CALL_JUDGEMENT_RESULT_PERSONAL,
                CallJudgementResult.CALL_JUDGEMENT_RESULT_UNCERTAIN,
            ),
            seen.toSet(),
        )
        assertEquals(3, expect.getInt("result_count"))
        assertFalse(expect.getBoolean("has_probabilities"))
        assertFalse(expect.getBoolean("has_reason"))
    }

    /**
     * 票 #246：單獨建立品牌的請求與回應沿用既有 Brand，兩端讀同一份向量。
     */
    @Test
    fun `brand-create：request_id 與 display_name 跨端一致，回應是既有 Brand`() {
        val vector = vector("brand-create.json")
        val endpoint = vector.getJSONObject("endpoint")
        assertEquals("POST", endpoint.getString("method"))
        assertEquals("/v1/brands", endpoint.getString("path"))
        assertEquals(201, endpoint.getInt("success_status"))

        val request = parseOf<CreateBrandRequest>(vector.getJSONObject("request"))
        assertEquals("brand_req_20261221", request.requestId)
        assertEquals(" 山霧設計 ", request.displayName)
        val written = CreateBrandRequest.newBuilder()
            .setRequestId("brand_req_20261221")
            .setDisplayName(" 山霧設計 ")
            .build()
        assertEquals(request, parseOf<CreateBrandRequest>(JSONObject(ProtoJson.write(written))))

        val brand = parseOf<Brand>(vector.getJSONObject("brand"))
        assertEquals("brand_shanwu_new", brand.brandId)
        assertEquals("山霧設計", brand.displayName)
        assertEquals(1L, brand.revision)
        val brandJson = JSONObject(ProtoJson.write(brand))
        assertEquals(
            setOf("brandId", "createdAt", "displayName", "revision", "updatedAt", "workspaceId"),
            brandJson.keys().asSequence().toSet(),
        )
    }


    /**
     * 票 #275／#285／#286：更新狀況新增待辦、改既有待辦與回答待查的向量跨端重放；
     * 舊版不認得新 oneof 時只忽略該欄位，不閃退。
     */
    @Test
    fun `deal-update-suggestion：add_todo、update_todo（改內容與期限）與 answer_pending 向量跨端一致，舊版忽略未知 oneof 不閃退`() {
        val vector = vector("deal-update-suggestion.json")
        val suggestion = parseOf<DealUpdateSuggestion>(vector.getJSONObject("suggestion"))
        assertEquals(8, suggestion.itemsCount)
        assertEquals(DealUpdateItem.ItemCase.ADD_TODO, suggestion.getItems(3).itemCase)
        val addTodo = suggestion.getItems(3).addTodo
        assertEquals("寄出新版型錄", addTodo.text)
        assertEquals("2026-12-30", addTodo.dueDate)
        assertEquals("12 月 30 日前寄出新版型錄", addTodo.quote)
        assertEquals(DealUpdateItem.ItemCase.UPDATE_TODO, suggestion.getItems(4).itemCase)
        val updateTodo = suggestion.getItems(4).updateTodo
        assertEquals("todo_quote", updateTodo.todoId)
        assertEquals("寄出第一階段正式報價單給陳協理", updateTodo.text)
        assertEquals("2026-12-28", updateTodo.dueDate)
        assertEquals("報價單改到 12 月 28 日前寄給陳協理", updateTodo.quote)
        assertEquals(5, DealUpdateItem.ItemCase.UPDATE_TODO.number)
        assertEquals(DealUpdateItem.ItemCase.ANSWER_PENDING, suggestion.getItems(5).itemCase)
        val answerPending = suggestion.getItems(5).answerPending
        assertEquals("pending_qinghe_budget_owner", answerPending.pendingId)
        assertEquals("預算上限 48 萬元，由總部陳協理核准", answerPending.answer)
        assertEquals("預算上限 48 萬元，由陳協理核准", answerPending.quote)
        assertEquals(6, DealUpdateItem.ItemCase.ANSWER_PENDING.number)
        assertEquals(DealUpdateItem.ItemCase.REVISE_LETTER, suggestion.getItems(6).itemCase)
        val revise = suggestion.getItems(6).reviseLetter
        assertEquals("letter_qinghe_1_email", revise.letterId)
        assertEquals("本季先暫緩，先改信稿說明", revise.reason)
        assertEquals("門市導入先暫緩，待確認後重啟", revise.subject)
        assertEquals("林經理您好：\n\n本季先暫緩，等確認後再重啟導入。\n\n下週三再一起對匯入欄位。", revise.body)
        assertEquals("林經理說本季先暫緩", revise.quote)
        assertEquals(7, DealUpdateItem.ItemCase.REVISE_LETTER.number)
        assertEquals(DealUpdateItem.ItemCase.RENAME_BRAND, suggestion.getItems(7).itemCase)
        val rename = suggestion.getItems(7).renameBrand
        assertEquals("brand_qinghe", rename.brandId)
        assertEquals("晴禾生活選品", rename.newName)
        assertEquals("品牌正式改為晴禾生活選品", rename.quote)
        assertEquals(8, DealUpdateItem.ItemCase.RENAME_BRAND.number)
        val suggestionJson = JSONObject(ProtoJson.write(suggestion))
        val itemJson = suggestionJson.getJSONArray("items").getJSONObject(3).getJSONObject("addTodo")
        assertEquals("寄出新版型錄", itemJson.getString("text"))
        assertEquals("2026-12-30", itemJson.getString("dueDate"))
        assertEquals("12 月 30 日前寄出新版型錄", itemJson.getString("quote"))
        val dueJson = suggestionJson.getJSONArray("items").getJSONObject(4).getJSONObject("updateTodo")
        assertEquals(setOf("todoId", "text", "dueDate", "quote"), dueJson.keys().asSequence().toSet())
        assertEquals("todo_quote", dueJson.getString("todoId"))
        assertEquals("寄出第一階段正式報價單給陳協理", dueJson.getString("text"))
        assertEquals("2026-12-28", dueJson.getString("dueDate"))
        assertEquals("報價單改到 12 月 28 日前寄給陳協理", dueJson.getString("quote"))
        val answerPendingJson = suggestionJson.getJSONArray("items").getJSONObject(5).getJSONObject("answerPending")
        assertEquals("pending_qinghe_budget_owner", answerPendingJson.getString("pendingId"))
        assertEquals("預算上限 48 萬元，由總部陳協理核准", answerPendingJson.getString("answer"))
        assertEquals("預算上限 48 萬元，由陳協理核准", answerPendingJson.getString("quote"))
        val reviseJson = suggestionJson.getJSONArray("items").getJSONObject(6).getJSONObject("reviseLetter")
        assertEquals("letter_qinghe_1_email", reviseJson.getString("letterId"))
        assertEquals("本季先暫緩，先改信稿說明", reviseJson.getString("reason"))
        val renameJson = suggestionJson.getJSONArray("items").getJSONObject(7).getJSONObject("renameBrand")
        assertEquals(setOf("brandId", "newName", "quote"), renameJson.keys().asSequence().toSet())
        assertEquals("brand_qinghe", renameJson.getString("brandId"))
        assertEquals("晴禾生活選品", renameJson.getString("newName"))
        assertEquals("品牌正式改為晴禾生活選品", renameJson.getString("quote"))

        val applied = parseOf<DealUpdateApplyResult>(vector.getJSONObject("applyResult"))
        assertEquals(8, applied.itemsCount)
        assertEquals(DealUpdateItem.ItemCase.ADD_TODO, applied.getItems(3).item.itemCase)
        assertEquals(true, applied.getItems(3).applied)
        assertEquals(DealUpdateItem.ItemCase.UPDATE_TODO, applied.getItems(4).item.itemCase)
        assertEquals(true, applied.getItems(4).applied)
        assertEquals(DealUpdateItem.ItemCase.ANSWER_PENDING, applied.getItems(5).item.itemCase)
        assertEquals(true, applied.getItems(5).applied)
        assertEquals(DealUpdateItem.ItemCase.REVISE_LETTER, applied.getItems(6).item.itemCase)
        assertEquals(true, applied.getItems(6).applied)
        assertEquals(DealUpdateItem.ItemCase.RENAME_BRAND, applied.getItems(7).item.itemCase)
        assertEquals(true, applied.getItems(7).applied)
        assertEquals("晴禾生活選品", applied.getItems(7).item.renameBrand.newName)
        val revised = applied.lettersList.single { it.letterId == "letter_qinghe_1_email" }
        assertEquals("門市導入先暫緩，待確認後重啟", revised.subject)
        assertEquals(3L, revised.revision)
        assertEquals(
            "林經理您好：\n\n本季先暫緩，等確認後再重啟導入。\n\n下週三再一起對匯入欄位。",
            revised.paragraphsList.joinToString("\n\n") { it.text },
        )
        assertEquals(2, revised.ownershipList.size)
        val answeredFact = applied.factsList.first { it.pendingId == "pending_qinghe_budget_owner" }
        assertEquals("bfact_qinghe_budget_owner", answeredFact.brandFactId)
        assertEquals("預算上限 48 萬元，由總部陳協理核准", answeredFact.text)
        assertEquals(BrandFactState.BRAND_FACT_STATE_CONFIRMED, answeredFact.state)
        assertFalse(answeredFact.hasSource())
        assertEquals(3, DealUpdateApplySkipReason.DEAL_UPDATE_APPLY_SKIP_REASON_PENDING_ALREADY_ANSWERED_VALUE)
        assertEquals(4, DealUpdateApplySkipReason.DEAL_UPDATE_APPLY_SKIP_REASON_LETTER_UNAVAILABLE_VALUE)
        assertEquals(5, DealUpdateApplySkipReason.DEAL_UPDATE_APPLY_SKIP_REASON_BRAND_NAME_TAKEN_VALUE)
        val created = applied.todosList.first { it.todoId == "todo_update_1" }
        assertEquals("寄出新版型錄", created.text)
        assertEquals("2026-12-30", created.due.dueDate)
        assertEquals(TodoState.TODO_STATE_ADDED, created.state)
        assertEquals(TodoDueState.TODO_DUE_STATE_FIXED, created.due.state)
        assertEquals(TodoDueSource.TODO_DUE_SOURCE_AGENT, created.due.source)
        val updated = applied.todosList.first { it.todoId == "todo_quote" }
        assertEquals("寄出第一階段正式報價單給陳協理", updated.text)
        assertEquals("2026-12-28", updated.due.dueDate)
        assertEquals(TodoState.TODO_STATE_ADDED, updated.state)
        assertEquals(TodoDueState.TODO_DUE_STATE_FIXED, updated.due.state)
        assertEquals(TodoDueSource.TODO_DUE_SOURCE_AGENT_FROM_USER_REPLY, updated.due.source)
        assertEquals(2L, updated.revision)

        // 舊版 App 的 ProtoJson 用 ignoringUnknownFields：不認得的新 oneof 被忽略成 ITEM_NOT_SET，不拋例外。
        val legacyItem = parseOf<DealUpdateItem>(
            JSONObject().put("futureDropEverything", JSONObject().put("text", "x").put("quote", "y")),
        )
        assertEquals(DealUpdateItem.ItemCase.ITEM_NOT_SET, legacyItem.itemCase)
        // 舊版認得的欄位照常解析。
        val oldClose = parseOf<DealUpdateItem>(
            JSONObject().put(
                "closeTodo",
                JSONObject().put("todoId", "todo_followup").put("quote", "本季先暫緩").put("baseRevision", "2"),
            ),
        )
        assertEquals(DealUpdateItem.ItemCase.CLOSE_TODO, oldClose.itemCase)
        assertEquals("todo_followup", oldClose.closeTodo.todoId)
    }

    /**
     * 票 #304：會後草稿的已記住詞與詞彙建議跨端重放。
     * 舊手機 707feea 用同一個 ProtoJson（JsonFormat ignoringUnknownFields）：不認得 terminologySuggestions 時忽略、不閃退。
     */
    @Test
    fun `terminology-suggestions：已記住的詞隨請求帶上，建議跨端一致，舊版忽略新欄位不閃退`() {
        val vector = vector("terminology-suggestions.json")
        val expectRequest = vector.getJSONObject("expect_request")
        val request = parseOf<CreateDraftRequest>(vector.getJSONObject("request"))
        assertEquals(expectRequest.getInt("remembered_terms_count"), request.rememberedTermsCount)
        assertEquals("晴禾選品", request.getRememberedTerms(0))
        assertEquals("果嶺會員卡", request.getRememberedTerms(1))
        val termsJson = JSONObject(ProtoJson.write(request)).getJSONArray("rememberedTerms")
        assertEquals(listOf("晴禾選品", "果嶺會員卡"), (0 until termsJson.length()).map { termsJson.getString(it) })
        val legacyRequest = parseOf<CreateDraftRequest>(vector.getJSONObject("legacy_request"))
        assertEquals(0, legacyRequest.rememberedTermsCount)
        assertEquals(
            expectRequest.getBoolean("legacy_json_has_remembered_terms"),
            JSONObject(ProtoJson.write(legacyRequest)).has("rememberedTerms"),
        )

        val expectResponse = vector.getJSONObject("expect_response")
        val response = parseOf<Draft>(vector.getJSONObject("response"))
        assertEquals(expectResponse.getInt("suggestion_count"), response.terminologySuggestionsCount)
        val suggestion = response.getTerminologySuggestions(0)
        assertEquals(expectResponse.getString("first_term"), suggestion.term)
        assertEquals(expectResponse.getString("first_heard_as"), suggestion.heardAs)
        assertEquals(expectResponse.getInt("first_line"), suggestion.line)
        val written = JSONObject(ProtoJson.write(response)).getJSONArray("terminologySuggestions").getJSONObject(0)
        assertEquals("晴禾選品", written.getString("term"))
        assertEquals("青禾選品", written.getString("heardAs"))
        assertEquals(1, written.getInt("line"))
        val legacyResponse = parseOf<Draft>(vector.getJSONObject("legacy_response"))
        assertEquals(0, legacyResponse.terminologySuggestionsCount)
        assertEquals(
            expectResponse.getBoolean("legacy_json_has_terminology_suggestions"),
            JSONObject(ProtoJson.write(legacyResponse)).has("terminologySuggestions"),
        )
        // 舊版 707feea 的 Draft 沒有這個欄位，走同一個 ProtoJson（ignoringUnknownFields）只忽略、不閃退。
        assertEquals("舊版照常讀到", parseOf<Summary>(vector.getJSONObject("legacy_unknown_field")).conclusion)
    }

    private fun parseTerms(vector: JSONObject): List<com.toptomcruise.missy.v2.RememberedTerm> {
        val terms = vector.getJSONArray("terms")
        return (0 until terms.length()).map { index ->
            val item = terms.getJSONObject(index)
            com.toptomcruise.missy.v2.rememberedTerm {
                original = item.getString("original")
                replacement = item.getString("replacement")
            }
        }
    }

    private fun vector(name: String): JSONObject = JSONObject(File(vectorDir, name).readText())

    private inline fun <reified T : Message> parseOf(json: JSONObject): T {
        val builder = T::class.java.getMethod("newBuilder").invoke(null) as Message.Builder
        ProtoJson.parseInto(json.toString(), builder)
        return builder.build() as T
    }

    @Test
    fun `draft-auto-actions-and-undo：回答分不出商機的待辦與可復原的新狀態跨端一致`() {
        val vector = vector("draft-auto-actions.json")
        val request = AssignDraftTodoDeal.newBuilder().also {
            ProtoJson.parseInto(vector.getJSONObject("assign_request").toString(), it)
        }.build()
        assertEquals("todo_qinghe_20261211_1", request.todoId)
        assertEquals("deal_qinghe_web", request.dealId)
        val result = AssignDraftTodoDealResult.newBuilder().also {
            ProtoJson.parseInto(vector.getJSONObject("assign_result").toString(), it)
        }.build()
        assertEquals(ReceiptStatus.RECEIPT_STATUS_APPLIED, result.receipt.status)
        assertEquals(TodoAutoState.TODO_AUTO_STATE_ANSWERED, result.draft.todosList[0].autoState)
        assertEquals("品牌官網改版", result.draft.todosList[0].dealShortName)
    }

    @Test
    fun `deal-direct-record-and-undo：直接記推進階段成交日後可復原，舊版仍看得到`() {
        val vector = vector("deal-direct-record.json")
        val draft = parseOf<Draft>(vector.getJSONObject("draft"))
        assertTrue(draft.autoActionsEnabled)
        assertEquals(
            listOf(DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_PROGRESS, DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_STAGE, DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_EXPECTED_CLOSE),
            draft.autoActionsList.map { it.kind },
        )
        assertEquals(DraftAutoState.DRAFT_AUTO_STATE_APPLIED, draft.autoActionsList[0].state)
        assertEquals("signing_date", draft.autoActionsList[0].itemId)
        assertEquals(DealSnapshot.getDefaultInstance().autoActionsCount, 0)
        val snapshot = parseOf<DealSnapshot>(vector.getJSONObject("snapshot"))
        assertEquals(3, snapshot.autoActionsCount)
        assertEquals(DealProgressCandidateState.DEAL_PROGRESS_CANDIDATE_STATE_CONFIRMED, snapshot.progress.candidatesList[0].state)
        assertEquals(DraftAutoState.DRAFT_AUTO_STATE_APPLIED, snapshot.progress.candidatesList[0].autoState)
        val legacy = parseOf<Draft>(vector.getJSONObject("legacy_draft"))
        assertFalse(legacy.autoActionsEnabled)
        assertEquals(0, legacy.autoActionsCount)
        val request = parseOf<UndoDraftAutoActions>(vector.getJSONObject("undo_request"))
        assertEquals(DraftAutoUndoScope.DRAFT_AUTO_UNDO_SCOPE_PROGRESS, request.scope)
        assertEquals("signing_date", request.itemId)
        val result = parseOf<UndoDraftAutoActionsResult>(vector.getJSONObject("undo_result"))
        assertEquals(ReceiptStatus.RECEIPT_STATUS_APPLIED, result.receipt.status)
        assertEquals(DraftAutoState.DRAFT_AUTO_STATE_UNDONE, result.draft.autoActionsList[0].state)
        assertEquals(DraftAutoState.DRAFT_AUTO_STATE_UNDONE, result.progress.candidatesList[0].autoState)
    }
}
