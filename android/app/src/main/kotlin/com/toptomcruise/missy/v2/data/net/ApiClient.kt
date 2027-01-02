package com.toptomcruise.missy.v2.data.net

import com.toptomcruise.missy.v2.Brand
import com.toptomcruise.missy.v2.BrandAssignmentResult
import com.toptomcruise.missy.v2.BrandList
import com.toptomcruise.missy.v2.BrandMutationResult
import com.toptomcruise.missy.v2.CallJudgementResponse
import com.toptomcruise.missy.v2.CalendarEventJudgementRequest
import com.toptomcruise.missy.v2.CalendarEventJudgementResponse
import com.toptomcruise.missy.v2.ChatTurnRequest
import com.toptomcruise.missy.v2.ChatTurnResponse
import com.toptomcruise.missy.v2.CreateBrandRequest
import com.toptomcruise.missy.v2.ContactList
import com.toptomcruise.missy.v2.ContactMutationResult
import com.toptomcruise.missy.v2.CreateContact
import com.toptomcruise.missy.v2.DeleteContact
import com.toptomcruise.missy.v2.TodoMutationResult
import com.toptomcruise.missy.v2.UndoCreateDealNoteResult
import com.toptomcruise.missy.v2.UndoCreateTodoResult
import com.toptomcruise.missy.v2.AssignDraftTodoDealResult
import com.toptomcruise.missy.v2.UndoDraftAutoActionsResult
import com.toptomcruise.missy.v2.UpdateContact
import com.toptomcruise.missy.v2.BrandFactMutationResult
import com.toptomcruise.missy.v2.DealList
import com.toptomcruise.missy.v2.DealMutationResult
import com.toptomcruise.missy.v2.DealProgressMutationResult
import com.toptomcruise.missy.v2.ExpectedCloseMutationResult
import com.toptomcruise.missy.v2.DealNoteMutationResult
import com.toptomcruise.missy.v2.ConnectGmailRequest
import com.toptomcruise.missy.v2.DealSnapshot
import com.toptomcruise.missy.v2.DealUpdateApplyResult
import com.toptomcruise.missy.v2.DealUpdateSuggestion
import com.toptomcruise.missy.v2.DealUpdateSuggestionList
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.GmailConnection
import com.toptomcruise.missy.v2.MutationInProgressResponse
import com.toptomcruise.missy.v2.Receipt
import com.toptomcruise.missy.v2.RewriteAsk
import com.toptomcruise.missy.v2.RewriteLetterRequest
import com.toptomcruise.missy.v2.ConfirmTranscriptionResponse
import com.toptomcruise.missy.v2.RegisterPushDeviceRequest
import com.toptomcruise.missy.v2.RegisterPushDeviceResponse
import com.toptomcruise.missy.v2.SegmentUploadResponse
import com.toptomcruise.missy.v2.TranscriptionPullResponse
import com.toptomcruise.missy.v2.Suggestion
import com.toptomcruise.missy.v2.TimeRange
import com.toptomcruise.missy.v2.TranscriptSegment
import com.toptomcruise.missy.v2.TranscriptionJob
import com.toptomcruise.missy.v2.WorkspaceDeals
import com.toptomcruise.missy.v2.data.auth.SESSION_HEADER
import com.toptomcruise.missy.v2.data.auth.SessionWatch
import com.toptomcruise.missy.v2.data.draft.MutationRoute
import com.toptomcruise.missy.v2.data.draft.PendingMutation
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * 手機只透過這裡跟雲端說話；Repository 不碰 OkHttp，畫面也不碰 Repository 的網路細節。
 * 所有請求本文都是契約 proto JSON（ProtoJson），回應也直接解析成契約型別。
 * 抽成介面是為了 JVM 測試能注入假的雲端，不必為每個測試開 MockWebServer。
 */
/**
 * Google 登入回傳的 session：token 給 Authorization，workspaceId 讓 startRecording 知道要錄到哪個租戶。
 * 雲端 `POST /v1/auth/google` 兩者一起回；少存 workspaceId 會讓登入成功卻永遠被當成未登入。
 */
data class GoogleSession(
    val token: String,
    val workspaceId: String,
)

const val OLD_CLOUD_BRAND_NOTE = "這個版本的雲端還不能寫備註"
const val OLD_CLOUD_TODO = "這個版本的雲端還不能新增待辦"

class ApiClient(
    baseUrl: String,
    private val tokens: TokenProvider,
    private val deviceId: DeviceIdProvider,
    private val http: OkHttpClient = defaultHttp(),
    /** 帶登入的請求回來時回報（延長或 401）；沒接就不管，例如登入用的那條連線。 */
    private val sessions: SessionWatch? = null,
    /** 行程判斷請求總期限；正式路徑固定 20 秒，測試注入較短期限驗整份回應逾時。 */
    private val judgementDeadlineMs: Long = CALENDAR_EVENT_JUDGEMENT_DEADLINE_MS,
    /** 通話判斷請求總期限；涵蓋雲端兩次嘗試（60 秒×2＋250ms 退避）與傳輸。 */
    private val callJudgementDeadlineMs: Long = JUDGEMENT_DEADLINE_MS,
) : CloudApi {
    private val base = baseUrl.trimEnd('/')
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()
    private val audioMedia = "application/octet-stream".toMediaType()
    /** 草稿與改寫要等模型串流整場會議；其他請求維持原本的 180 秒。 */
    private val longReadHttp = http.newBuilder().readTimeout(300, TimeUnit.SECONDS).build()
    private fun judgementHttpClient(deadlineMs: Long): OkHttpClient = http.newBuilder()
        .callTimeout(deadlineMs, TimeUnit.MILLISECONDS).followRedirects(false).followSslRedirects(false).build()
    /** 行程 20 秒；通話涵蓋雲端重試最壞情況與傳輸（票 #483 退修）。 */
    private val judgementHttp = judgementHttpClient(judgementDeadlineMs)
    private val callJudgementHttp = judgementHttpClient(callJudgementDeadlineMs)
    /** 外呼不跟隨轉址（共同守則）：更新狀況只連自家端點，被轉址也不把內容帶去別台。 */
    private val noRedirectHttp = http.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build()
    /** 對話帶檔案：要傳圖、可能排隊，讀得久；一樣不跟隨轉址（票 #527）。 */
    private val longReadNoRedirectHttp = noRedirectHttp.newBuilder().readTimeout(300, TimeUnit.SECONDS).build()
    override suspend fun devSession(workspaceId: String): String = withContext(Dispatchers.IO) {
        val body = JSONObject().put("workspaceId", workspaceId).put("deviceId", deviceId.deviceId())
        val response = execute(unauthenticated("/v1/dev/session").post(body.toString().toRequestBody(jsonMedia)))
        JSONObject(response).getString("token")
    }

    override suspend fun googleSession(idToken: String): GoogleSession = withContext(Dispatchers.IO) {
        val body = JSONObject().put("idToken", idToken).put("deviceId", deviceId.deviceId())
        val response = execute(unauthenticated("/v1/auth/google").post(body.toString().toRequestBody(jsonMedia)))
        val json = JSONObject(response)
        GoogleSession(
            token = json.getString("token"),
            workspaceId = json.getString("workspaceId"),
        )
    }

    override suspend fun logoutAll(): Unit = withContext(Dispatchers.IO) {
        execute(request("/v1/session/logout-all").post(ByteArray(0).toRequestBody(null)))
        Unit
    }

    override suspend fun uploadSegment(
        recordingId: String,
        index: Int,
        audio: ByteArray,
        startMs: Long,
        endMs: Long,
        localDigest: String,
        rememberedTermsHeader: String,
        draftContext: UploadDraftContext?,
    ): SegmentUploadResponse = withContext(Dispatchers.IO) {
        val builder = request("/v1/recordings/$recordingId/segments/$index")
            .put(audio.toRequestBody(audioMedia))
            .header("x-local-digest", localDigest)
            .header("x-segment-start-ms", startMs.toString())
            .header("x-segment-end-ms", endMs.toString())
        if (rememberedTermsHeader.isNotEmpty()) builder.header("x-remembered-terms", rememberedTermsHeader)
        if (draftContext != null) {
            builder.header("x-recording-started-at", draftContext.startedAtMs.toString())
                .header("x-timezone", draftContext.timezone)
                .header("x-duration-ms", draftContext.durationMs.toString())
                .header("x-segment-count", draftContext.segmentCount.toString())
                .header("x-brand-id", draftContext.brandId)
            if (draftContext.dealId.isNotEmpty()) builder.header("x-deal-id", draftContext.dealId)
            if (draftContext.source.isNotEmpty()) builder.header("x-recording-source", draftContext.source)
            // 票 #541：LINE 顯示名稱只在 line_call 以 base64url UTF-8 暫送，電話號碼永不送出。
            if (draftContext.source == "line_call" && draftContext.counterpartLineName.isNotEmpty()) {
                val encoded = java.util.Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(draftContext.counterpartLineName.toByteArray(Charsets.UTF_8))
                if (encoded.length <= 256) builder.header("x-line-name", encoded)
            }
        }
        val response = execute(builder)
        SegmentUploadResponse.newBuilder().also { ProtoJson.parseInto(response, it) }.build()
    }

    override suspend fun transcription(recordingId: String): TranscriptionJob = withContext(Dispatchers.IO) {
        val response = execute(request("/v1/recordings/$recordingId/transcription").get())
        TranscriptionJob.newBuilder().also { ProtoJson.parseInto(response, it) }.build()
    }

    override suspend fun pullTranscription(recordingId: String, retry: Boolean): TranscriptionPullResponse = withContext(Dispatchers.IO) {
        val builder = request("/v1/recordings/$recordingId/transcription/pull").get()
        if (retry) builder.header("x-retry-transcription", "1")
        val response = execute(builder)
        TranscriptionPullResponse.newBuilder().also { ProtoJson.parseInto(response, it) }.build()
    }

    override suspend fun skipSegment(recordingId: String, index: Int): TranscriptionJob = withContext(Dispatchers.IO) {
        val response = execute(
            request("/v1/recordings/$recordingId/segments/$index/skip")
                .post(ByteArray(0).toRequestBody(null)),
        )
        TranscriptionJob.newBuilder().also { ProtoJson.parseInto(response, it) }.build()
    }

    override suspend fun confirmTranscription(
        recordingId: String,
        draftId: String,
        segmentIndices: List<Int>,
    ): ConfirmTranscriptionResponse = withContext(Dispatchers.IO) {
        val body = JSONObject().put("draftId", draftId)
        if (segmentIndices.isNotEmpty()) {
            val indices = JSONArray()
            for (index in segmentIndices) indices.put(index)
            body.put("segmentIndices", indices)
        }
        val response = execute(
            request("/v1/recordings/$recordingId/transcription/confirm")
                .post(body.toString().toRequestBody(jsonMedia)),
        )
        ConfirmTranscriptionResponse.newBuilder().also { ProtoJson.parseInto(response, it) }.build()
    }

    override suspend fun registerPushDevice(token: String): RegisterPushDeviceResponse = withContext(Dispatchers.IO) {
        val body = ProtoJson.write(RegisterPushDeviceRequest.newBuilder().setToken(token).build())
        val response = execute(request("/v1/push/devices").put(body.toRequestBody(jsonMedia)))
        RegisterPushDeviceResponse.newBuilder().also { ProtoJson.parseInto(response, it) }.build()
    }

    override suspend fun unregisterPushDevice(): Unit = withContext(Dispatchers.IO) {
        execute(request("/v1/push/devices").delete())
        Unit
    }

    override suspend fun judgeCall(recordingId: String, audio: ByteArray): CallJudgementResponse = withContext(Dispatchers.IO) {
        // 只帶第一段開頭的音檔（票 #385：最多 3 分鐘）與既有登入憑證；不帶姓名、號碼、聯絡人或時間範圍標頭。
        val response = executeJudgement(
            request("/v1/recordings/$recordingId/call-judgement").post(audio.toRequestBody(audioMedia)),
            callJudgementHttp,
            callJudgementDeadlineMs,
        )
        CallJudgementResponse.newBuilder().also { ProtoJson.parseInto(response, it) }.build()
    }

    override suspend fun judgeCalendarEvents(request: CalendarEventJudgementRequest): CalendarEventJudgementResponse =
        withContext(Dispatchers.IO) {
            // 請求本文是契約 proto JSON：只有 events（occurrenceKey、title、startMs、endMs）與 examples（title、record）。
            val response = executeJudgement(
                request("/v1/calendar/event-judgements").post(ProtoJson.write(request).toRequestBody(jsonMedia)),
                judgementHttp,
                judgementDeadlineMs,
            )
            CalendarEventJudgementResponse.newBuilder().also { ProtoJson.parseInto(response, it) }.build()
        }

    /** 判斷請求共用不跟隨轉址；可隨 coroutine 取消 OkHttp call，到期限一律算逾時。 */
    private suspend fun executeJudgement(builder: Request.Builder, client: OkHttpClient, deadlineMs: Long): String {
        val request = builder.build(); val sent = signedToken(request); val startedAtNs = System.nanoTime(); val call = client.newCall(request)
        return try {
            suspendCancellableCoroutine { continuation ->
                continuation.invokeOnCancellation { call.cancel() }
                call.enqueue(object : Callback {
                    override fun onFailure(call: Call, e: IOException) {
                        if (!continuation.isCancelled) continuation.resumeWithException(ioFailure(e))
                    }
                    override fun onResponse(call: Call, response: Response) {
                        if (continuation.isCancelled) { response.close(); return }
                        try {
                            val text = readResponse(response, sent)
                            if (continuation.isActive) continuation.resume(text)
                        } catch (failure: Throwable) {
                            if (continuation.isActive) continuation.resumeWithException(failure)
                        }
                    }
                })
            }
        } catch (failure: ApiException) {
            if (!failure.isTimeout && failure.code == ApiException.CODE_NETWORK &&
                System.nanoTime() - startedAtNs >= deadlineMs * 1_000_000L - 250_000_000L
            ) {
                throw ApiException.timeout(failure)
            }
            throw failure
        }
    }

    override suspend fun createDraft(
        recordingId: String,
        brandId: String,
        transcript: List<TranscriptSegment>,
        startedAtMs: Long,
        timezone: String,
        durationMs: Long,
        segmentCount: Int,
        missingRanges: List<TimeRange>,
        rememberedTerms: List<String>,
        revokePrivateDeletionId: String,
        dealId: String,
        source: String,
        counterpartLineName: String,
    ): Draft = withContext(Dispatchers.IO) {
        val ranges = JSONArray()
        for (range in missingRanges) ranges.put(JSONObject().put("startMs", range.startMs).put("endMs", range.endMs))
        val lines = JSONArray()
        for (line in transcript) {
            lines.put(
                JSONObject()
                    .put("speakerLabel", line.speakerLabel)
                    .put("startMs", line.startMs)
                    .put("endMs", line.endMs)
                    .put("text", line.text),
            )
        }
        val body = JSONObject()
            .put("brandId", brandId)
            .put("transcript", lines)
            .put("startedAt", java.time.Instant.ofEpochMilli(startedAtMs).toString())
            .put("timezone", timezone)
            .put("durationMs", durationMs)
            .put("segmentCount", segmentCount)
            .put("missingRanges", ranges)
        if (rememberedTerms.isNotEmpty()) {
            val terms = JSONArray()
            for (term in rememberedTerms) terms.put(term)
            body.put("rememberedTerms", terms)
        }
        if (revokePrivateDeletionId.isNotEmpty()) body.put("revokePrivateDeletionId", revokePrivateDeletionId)
        if (dealId.isNotEmpty()) body.put("dealId", dealId)
        when (source) {
            "phone_call" -> body.put("source", "DRAFT_SOURCE_PHONE_CALL")
            "line_call" -> {
                body.put("source", "DRAFT_SOURCE_LINE_CALL")
                if (counterpartLineName.isNotEmpty()) body.put("counterpartLineName", counterpartLineName)
            }
        }
        val response = execute(
            request("/v1/recordings/$recordingId/draft").post(body.toString().toRequestBody(jsonMedia)),
            longReadHttp,
        )
        Draft.newBuilder().also { ProtoJson.parseInto(response, it) }.build()
    }
    override suspend fun deletePrivateDraft(recordingId: String, bodyJson: String): Receipt =
        withContext(Dispatchers.IO) { Receipt.newBuilder().also { ProtoJson.parseInto(postNew("/v1/recordings/$recordingId/private-deletion", bodyJson, "這個版本的雲端還不能刪私人通話"), it) }.build() }
    override suspend fun deleteDraft(recordingId: String, bodyJson: String): Receipt =
        withContext(Dispatchers.IO) { Receipt.newBuilder().also { ProtoJson.parseInto(postNew("/v1/recordings/$recordingId/draft-deletion", bodyJson, "這個版本的雲端還不能只刪草稿"), it) }.build() }
    override suspend fun getDraft(draftId: String): Draft = withContext(Dispatchers.IO) {
        val response = execute(request("/v1/drafts/$draftId").get())
        Draft.newBuilder().also { ProtoJson.parseInto(response, it) }.build()
    }

    override suspend fun listDeals(brandId: String): DealList = withContext(Dispatchers.IO) {
        val response = execute(request("/v1/brands/$brandId/deals").get())
        DealList.newBuilder().also { ProtoJson.parseInto(response, it) }.build()
    }

    override suspend fun createDeal(brandId: String, bodyJson: String): DealMutationResult = withContext(Dispatchers.IO) {
        val response = execute(request("/v1/brands/$brandId/deals").post(bodyJson.toRequestBody(jsonMedia)))
        DealMutationResult.newBuilder().also { ProtoJson.parseInto(response, it) }.build()
    }

    override suspend fun renameDeal(dealId: String, bodyJson: String): DealMutationResult = withContext(Dispatchers.IO) {
        val response = execute(request("/v1/deals/$dealId/renames").post(bodyJson.toRequestBody(jsonMedia)))
        DealMutationResult.newBuilder().also { ProtoJson.parseInto(response, it) }.build()
    }

    override suspend fun changeDealStage(dealId: String, bodyJson: String): DealMutationResult = withContext(Dispatchers.IO) {
        val response = try {
            execute(request("/v1/deals/$dealId/stage").post(bodyJson.toRequestBody(jsonMedia)))
        } catch (failure: ApiException) {
            // 舊雲端沒有這個端點：404 不帶錯誤信封，跟「找不到這個商機」分得出來。
            if (failure.status == 404 && failure.code != "not_found") {
                throw ApiException("unsupported_action", 400, "這個版本的雲端還不能改階段")
            }
            throw failure
        }
        DealMutationResult.newBuilder().also { ProtoJson.parseInto(response, it) }.build()
    }

    override suspend fun setExpectedClose(dealId: String, bodyJson: String): ExpectedCloseMutationResult =
        postExpectedClose("/v1/deals/$dealId/expected-close", bodyJson)

    override suspend fun undoExpectedClose(dealId: String, bodyJson: String): ExpectedCloseMutationResult =
        postExpectedClose("/v1/deals/$dealId/expected-close/undo", bodyJson)

    override suspend fun decideExpectedClose(dealId: String, bodyJson: String): ExpectedCloseMutationResult =
        postExpectedClose("/v1/deals/$dealId/expected-close/suggestion", bodyJson)

    override suspend fun setDealProgress(dealId: String, bodyJson: String): DealProgressMutationResult =
        postDealProgress("/v1/deals/$dealId/progress", bodyJson)

    override suspend fun dismissDealStageSuggestion(dealId: String, bodyJson: String): DealProgressMutationResult =
        postDealProgress("/v1/deals/$dealId/progress/dismiss-suggestion", bodyJson)

    override suspend fun decideDealProgressCandidate(dealId: String, bodyJson: String): DealProgressMutationResult =
        postDealProgress("/v1/deals/$dealId/progress/candidates", bodyJson)

    /** 舊雲端沒有這個端點時照 [unsupported] 說（同改階段）。 */
    private suspend fun <B : com.google.protobuf.Message.Builder> postNewer(path: String, bodyJson: String, unsupported: String, into: B): B =
        withContext(Dispatchers.IO) {
            val response = try {
                execute(request(path).post(bodyJson.toRequestBody(jsonMedia)))
            } catch (failure: ApiException) {
                if (failure.status == 404 && failure.code != "not_found") throw ApiException("unsupported_action", 400, unsupported)
                throw failure
            }
            into.also { ProtoJson.parseInto(response, it) }
        }

    private suspend fun postExpectedClose(path: String, bodyJson: String): ExpectedCloseMutationResult =
        postNewer(path, bodyJson, EXPECTED_CLOSE_UNSUPPORTED, ExpectedCloseMutationResult.newBuilder()).build()

    private suspend fun postDealProgress(path: String, bodyJson: String): DealProgressMutationResult =
        postNewer(path, bodyJson, PROGRESS_UNSUPPORTED, DealProgressMutationResult.newBuilder()).build()

    override suspend fun listBrands(): BrandList = withContext(Dispatchers.IO) {
        val response = execute(request("/v1/brands").get())
        BrandList.newBuilder().also { ProtoJson.parseInto(response, it) }.build()
    }

    override suspend fun createBrand(requestId: String, displayName: String): Brand = withContext(Dispatchers.IO) {
        val body = ProtoJson.write(
            CreateBrandRequest.newBuilder()
                .setRequestId(requestId)
                .setDisplayName(displayName)
                .build(),
        )
        val response = execute(request("/v1/brands").post(body.toRequestBody(jsonMedia)))
        Brand.newBuilder().also { ProtoJson.parseInto(response, it) }.build()
    }

    override suspend fun undoCreateBrand(brandId: String): Unit = withContext(Dispatchers.IO) {
        execute(request("/v1/brands/$brandId/undo-create").post("".toRequestBody(jsonMedia)))
        Unit
    }

    override suspend fun undoCreateDeal(dealId: String): Unit = withContext(Dispatchers.IO) {
        execute(request("/v1/deals/$dealId/undo-create").post("".toRequestBody(jsonMedia)))
        Unit
    }

    override suspend fun createTodo(dealId: String, bodyJson: String): TodoMutationResult = withContext(Dispatchers.IO) {
        val response = postNew("/v1/deals/$dealId/todos", bodyJson, OLD_CLOUD_TODO)
        TodoMutationResult.newBuilder().also { ProtoJson.parseInto(response, it) }.build()
    }

    override suspend fun undoCreateTodo(todoId: String, bodyJson: String): UndoCreateTodoResult = withContext(Dispatchers.IO) {
        val response = execute(request("/v1/todos/$todoId/undo-create").post(bodyJson.toRequestBody(jsonMedia)))
        UndoCreateTodoResult.newBuilder().also { ProtoJson.parseInto(response, it) }.build()
    }

    override suspend fun chatTurn(request: ChatTurnRequest): ChatTurnResponse = chatTurn(request) {}

    override suspend fun chatTurn(request: ChatTurnRequest, onProgress: (String) -> Unit): ChatTurnResponse =
        chatTurn(request, onProgress) {}

    override suspend fun chatTurn(
        request: ChatTurnRequest,
        onProgress: (String) -> Unit,
        onFileState: (com.toptomcruise.missy.v2.ChatFileState) -> Unit,
    ): ChatTurnResponse = withContext(Dispatchers.IO) {
        val built = request("/v1/chat/turns").header("accept", EVENT_STREAM)
            .post(ProtoJson.write(request).toRequestBody(jsonMedia)).build()
        // 帶檔案的那一次要傳圖、可能排隊，等久一點；他按取消就真的斷線，雲端跟著不讀。
        val call = (if (request.hasFile()) longReadNoRedirectHttp else noRedirectHttp).newCall(built)
        val cancelling = launch { try { awaitCancellation() } finally { call.cancel() } }
        try {
            val response = try { call.execute() } catch (failure: IOException) { throw ioFailure(failure) }
            // 舊雲端、以及開串流之前就被擋下的（額度、登入）照舊是一份 JSON。
            if (response.body?.contentType()?.subtype != "event-stream") {
                val text = readResponse(response, signedToken(built))
                return@withContext ChatTurnResponse.newBuilder().also { ProtoJson.parseInto(text, it) }.build()
            }
            try {
                response.use {
                    signedToken(built)?.let { token -> sessions?.observed(token, it.code, it.header(SESSION_HEADER)) }
                    readChatEvents(checkNotNull(it.body).source(), onProgress, onFileState)
                }
            } catch (failure: IOException) {
                throw ioFailure(failure)
            }
        } finally {
            cancelling.cancel()
        }
    }

    override suspend fun chatVoice(wav: ByteArray): com.toptomcruise.missy.v2.ChatVoiceResult = withContext(Dispatchers.IO) {
        val response = execute(request("/v1/chat/voice").post(wav.toRequestBody("audio/wav".toMediaType())), noRedirectHttp)
        com.toptomcruise.missy.v2.ChatVoiceResult.newBuilder().also { ProtoJson.parseInto(response, it) }.build()
    }

    override suspend fun renameBrand(brandId: String, bodyJson: String): BrandMutationResult = withContext(Dispatchers.IO) {
        val response = execute(request("/v1/brands/$brandId/renames").post(bodyJson.toRequestBody(jsonMedia)))
        BrandMutationResult.newBuilder().also { ProtoJson.parseInto(response, it) }.build()
    }

    override suspend fun setBrandNote(brandId: String, bodyJson: String): BrandMutationResult = withContext(Dispatchers.IO) {
        val response = postNew("/v1/brands/$brandId/note", bodyJson, OLD_CLOUD_BRAND_NOTE)
        BrandMutationResult.newBuilder().also { ProtoJson.parseInto(response, it) }.build()
    }

    override suspend fun createDealNote(dealId: String, bodyJson: String) = noteResult("/v1/deals/$dealId/notes", bodyJson)

    override suspend fun undoCreateDealNote(noteId: String): UndoCreateDealNoteResult = withContext(Dispatchers.IO) {
        val response = execute(request("/v1/notes/$noteId/undo-create").post("".toRequestBody(jsonMedia)))
        UndoCreateDealNoteResult.newBuilder().also { ProtoJson.parseInto(response, it) }.build()
    }

    override suspend fun editDealNote(noteId: String, bodyJson: String) = noteResult("/v1/notes/$noteId/edits", bodyJson)

    override suspend fun deleteDealNote(noteId: String, bodyJson: String) = noteResult("/v1/notes/$noteId/delete", bodyJson)

    private suspend fun noteResult(path: String, bodyJson: String): DealNoteMutationResult = withContext(Dispatchers.IO) {
        val response = postNew(path, bodyJson, OLD_CLOUD_DEAL_NOTE)
        DealNoteMutationResult.newBuilder().also { ProtoJson.parseInto(response, it) }.build()
    }

    /** 舊雲端沒有這個端點：404 不帶錯誤信封，跟「找不到這一筆」分得出來。 */
    private fun postNew(path: String, bodyJson: String, unsupported: String): String = try {
        execute(request(path).post(bodyJson.toRequestBody(jsonMedia)))
    } catch (failure: ApiException) {
        if (failure.status == 404 && failure.code != "not_found") throw ApiException("unsupported_action", 400, unsupported)
        throw failure
    }

    override suspend fun listContacts(): ContactList = withContext(Dispatchers.IO) {
        val response = execute(request("/v1/contacts").get())
        ContactList.newBuilder().also { ProtoJson.parseInto(response, it) }.build()
    }

    override suspend fun createContact(request: CreateContact): ContactMutationResult = withContext(Dispatchers.IO) {
        val response = execute(
            request("/v1/contacts").post(ProtoJson.write(request).toRequestBody(jsonMedia)),
        )
        ContactMutationResult.newBuilder().also { ProtoJson.parseInto(response, it) }.build()
    }

    override suspend fun updateContact(request: UpdateContact): ContactMutationResult = withContext(Dispatchers.IO) {
        val response = execute(
            request("/v1/contacts/${request.mutation.entityId}/edits").post(ProtoJson.write(request).toRequestBody(jsonMedia)),
        )
        ContactMutationResult.newBuilder().also { ProtoJson.parseInto(response, it) }.build()
    }

    override suspend fun deleteContact(request: DeleteContact): ContactMutationResult = withContext(Dispatchers.IO) {
        val response = execute(
            request("/v1/contacts/${request.mutation.entityId}/delete").post(ProtoJson.write(request).toRequestBody(jsonMedia)),
        )
        ContactMutationResult.newBuilder().also { ProtoJson.parseInto(response, it) }.build()
    }

    override suspend fun dealSnapshot(dealId: String): DealSnapshot = withContext(Dispatchers.IO) {
        val response = execute(request("/v1/deals/$dealId").get())
        DealSnapshot.newBuilder().also { ProtoJson.parseInto(response, it) }.build()
    }

    override suspend fun assignDraft(draftId: String, bodyJson: String): DealMutationResult = withContext(Dispatchers.IO) {
        val response = execute(
            request("/v1/drafts/$draftId/assignments").post(bodyJson.toRequestBody(jsonMedia)),
        )
        DealMutationResult.newBuilder().also { ProtoJson.parseInto(response, it) }.build()
    }

    override suspend fun undoDraftAutoActions(draftId: String, bodyJson: String): UndoDraftAutoActionsResult =
        postNewer("/v1/drafts/$draftId/auto-actions/undo", bodyJson, "這個版本的雲端還不能復原", UndoDraftAutoActionsResult.newBuilder()).build()

    override suspend fun assignDraftTodoDeal(draftId: String, bodyJson: String): AssignDraftTodoDealResult =
        postNewer("/v1/drafts/$draftId/auto-actions/assign", bodyJson, "這個版本的雲端還不能加入待辦", AssignDraftTodoDealResult.newBuilder()).build()

    override suspend fun workspaceDeals(): WorkspaceDeals = withContext(Dispatchers.IO) {
        val response = execute(request("/v1/deals").get())
        WorkspaceDeals.newBuilder().also { ProtoJson.parseInto(response, it) }.build()
    }

    override suspend fun assignDraftBrand(draftId: String, bodyJson: String): BrandAssignmentResult = withContext(Dispatchers.IO) {
        val response = execute(
            request("/v1/drafts/$draftId/brand-assignments").post(bodyJson.toRequestBody(jsonMedia)),
        )
        BrandAssignmentResult.newBuilder().also { ProtoJson.parseInto(response, it) }.build()
    }

    override suspend fun factAction(brandFactId: String, bodyJson: String): BrandFactMutationResult = withContext(Dispatchers.IO) {
        val response = execute(
            request("/v1/facts/$brandFactId/actions").post(bodyJson.toRequestBody(jsonMedia)),
        )
        BrandFactMutationResult.newBuilder().also { ProtoJson.parseInto(response, it) }.build()
    }

    override suspend fun createDealUpdate(dealId: String, bodyJson: String): DealUpdateSuggestion =
        withContext(Dispatchers.IO) {
            val response = execute(
                request("/v1/deals/$dealId/update-suggestions").post(bodyJson.toRequestBody(jsonMedia)),
                noRedirectHttp,
            )
            DealUpdateSuggestion.newBuilder().also { ProtoJson.parseInto(response, it) }.build()
        }

    override suspend fun listDealUpdates(dealId: String): DealUpdateSuggestionList =
        withContext(Dispatchers.IO) {
            val response = execute(request("/v1/deals/$dealId/update-suggestions").get(), noRedirectHttp)
            DealUpdateSuggestionList.newBuilder().also { ProtoJson.parseInto(response, it) }.build()
        }

    override suspend fun applyDealUpdate(dealId: String, suggestionId: String, bodyJson: String): DealUpdateApplyResult =
        withContext(Dispatchers.IO) {
            val response = execute(
                request("/v1/deals/$dealId/update-suggestions/$suggestionId/apply").post(bodyJson.toRequestBody(jsonMedia)),
                noRedirectHttp,
            )
            DealUpdateApplyResult.newBuilder().also { ProtoJson.parseInto(response, it) }.build()
        }

    override suspend fun gmailConnection(): GmailConnection = withContext(Dispatchers.IO) {
        val response = execute(request("/v1/gmail/connection").get())
        GmailConnection.newBuilder().also { ProtoJson.parseInto(response, it) }.build()
    }

    override suspend fun connectGmail(clientMutationId: String, serverAuthCode: String): GmailConnection =
        withContext(Dispatchers.IO) {
            val request = ConnectGmailRequest.newBuilder()
                .setClientMutationId(clientMutationId)
                .setServerAuthCode(serverAuthCode)
                .build()
            val response = execute(
                request("/v1/gmail/connection").post(ProtoJson.write(request).toRequestBody(jsonMedia)),
            )
            GmailConnection.newBuilder().also { ProtoJson.parseInto(response, it) }.build()
        }

    override suspend fun disconnectGmail(): GmailConnection = withContext(Dispatchers.IO) {
        val response = execute(request("/v1/gmail/connection").delete())
        GmailConnection.newBuilder().also { ProtoJson.parseInto(response, it) }.build()
    }

    override suspend fun sendMutation(mutation: PendingMutation): Receipt = withContext(Dispatchers.IO) {
        val path = when (mutation.route) {
            MutationRoute.LETTER_EDIT -> "/v1/letters/${mutation.entityId}/edits"
            MutationRoute.LETTER_ATTACHMENT -> "/v1/letters/${mutation.entityId}/attachments"
            MutationRoute.PENDING_ANSWER -> "/v1/pending/${mutation.entityId}/answers"
            MutationRoute.TODO_ACTION -> "/v1/todos/${mutation.entityId}/actions"
            MutationRoute.SUGGESTION_DECISION -> "/v1/suggestions/${mutation.entityId}/decisions"
            MutationRoute.DRAFT_ASSIGN -> throw ApiException("unsupported_action", 400, "歸入商機走指派端點")
        }
        val response = execute(request(path).post(mutation.bodyJson.toRequestBody(jsonMedia)))
        Receipt.newBuilder().also { ProtoJson.parseInto(response, it) }.build()
    }

    override suspend fun rewrite(
        letterId: String,
        field: String,
        paragraphIndex: Int,
        ask: RewriteAsk,
        askName: String,
        clientMutationId: String,
    ): Suggestion = withContext(Dispatchers.IO) {
        // 請求本文是契約的（RewriteLetterRequest）：欄位名只有那一份，兩端不各手寫一次。
        val body = ProtoJson.write(
            RewriteLetterRequest.newBuilder()
                .setField(field)
                .setParagraphIndex(paragraphIndex)
                .setAsk(askName)
                .setClientMutationId(clientMutationId)
                .build(),
        )
        val response = execute(
            request("/v1/letters/$letterId/rewrite").post(body.toRequestBody(jsonMedia)),
            longReadHttp,
        )
        Suggestion.newBuilder().also { ProtoJson.parseInto(response, it) }.build()
    }

    override suspend fun profileAudio(wav: ByteArray): com.toptomcruise.missy.v2.UserProfileAudioResult = sendProfileAudio(wav, null)
    override suspend fun profileAudio(wav: ByteArray, field: String): com.toptomcruise.missy.v2.UserProfileAudioResult = sendProfileAudio(wav, field)
    private suspend fun sendProfileAudio(wav: ByteArray, field: String?): com.toptomcruise.missy.v2.UserProfileAudioResult = withContext(Dispatchers.IO) {
        val response = execute(request("/v1/profile/audio").apply { field?.let { header("x-profile-field", it) } }.post(wav.toRequestBody("audio/wav".toMediaType())), noRedirectHttp)
        com.toptomcruise.missy.v2.UserProfileAudioResult.newBuilder().also { ProtoJson.parseInto(response, it) }.build()
    }
    override suspend fun cloudCall(path: String, bodyJson: String?): String = withContext(Dispatchers.IO) { execute(request(path).apply { bodyJson?.let { post(it.toRequestBody(jsonMedia)) } }) }
    override suspend fun cloudCallOnce(path: String, bodyJson: String): String = withContext(Dispatchers.IO) { execute(request(path).post(bodyJson.toRequestBody(jsonMedia).sendOnce()), noRedirectHttp) }
    private fun request(path: String): Request.Builder {
        // 規則：拿不到這一組的 token 就不送。帶音檔或草稿的請求不能以「沒帶身分」的
        // 形式出去（雲端只會 401，但內容已在路上了）。
        val token = tokens.sessionToken() ?: throw ApiException(ApiException.CODE_UNAUTHORIZED, 401, "目前不是這個帳號")
        return unauthenticated(path).header("authorization", "Bearer $token")
    }

    /** 登入用的兩條路由（/v1/auth/google、/v1/dev/session）還沒有身分可帶。 */
    private fun unauthenticated(path: String): Request.Builder =
        Request.Builder().url(base + path).header("accept", "application/json")

    private fun signedToken(request: Request): String? = request.header("authorization")
        ?.takeIf { it.startsWith(BEARER) }?.removePrefix(BEARER)?.takeIf { it.isNotEmpty() }

    private fun readResponse(response: Response, sent: String?): String = try {
        response.use {
            val text = it.body?.string().orEmpty()
            // 延長或過期都在這個邊界決定；斷網與登入失敗不會走到這裡。
            sent?.let { token -> sessions?.observed(token, it.code, it.header(SESSION_HEADER)) }
            if (!it.isSuccessful) throw parseError(it.code, text)
            text
        }
    } catch (failure: IOException) {
        // 總期限可能在讀回應本文時到點（判斷請求期限涵蓋整份回應）；一樣記成逾時。
        throw ioFailure(failure)
    }

    private fun execute(builder: Request.Builder, client: OkHttpClient = http): String {
        val request = builder.build()
        val response = try { client.newCall(request).execute() } catch (failure: IOException) { throw ioFailure(failure) }
        return readResponse(response, signedToken(request))
    }

    private fun ioFailure(failure: IOException): ApiException =
        if (failure is java.net.SocketTimeoutException || failure is java.io.InterruptedIOException) {
            ApiException.timeout(failure)
        } else {
            ApiException.network(failure)
        }

    private fun parseError(status: Int, text: String): ApiException {
        val error = runCatching { JSONObject(text).getJSONObject("error") }.getOrNull()
        val code = error?.optString("code")?.takeIf { it.isNotEmpty() } ?: if (status >= 500) "internal" else "bad_request"
        val message = error?.optString("message")?.takeIf { it.isNotEmpty() } ?: "請求失敗"
        val resetsAt = error?.optJSONObject("details")?.optString("resetsAt")?.takeIf { it.isNotEmpty() }
        // 「還在處理」時雲端說多久之後可以重送同一個 id（票 #164）；其他錯誤沒這個欄位。
        // 這個信封是契約的（contract/proto/missy/v2/http.proto）：欄位名與單位不在這裡手寫第二份。
        val retryAfterMs = if (code == ApiException.CODE_IN_PROGRESS) inProgressRetryAfterMs(text) else ApiException.DEFAULT_PROCESSING_RETRY_MS
        return ApiException(code, status, message, resetsAt, retryAfterMs)
    }

    /** 409 的本文照契約讀；讀不出來（舊雲端、壞掉的閘道）就用預設等待時間，不要因此丢掉整個錯誤。 */
    private fun inProgressRetryAfterMs(text: String): Long = runCatching {
        MutationInProgressResponse.newBuilder()
            .also { ProtoJson.parseInto(text, it) }
            .build()
            .error
            .retryAfterMs
            .toLong()
    }.getOrDefault(ApiException.DEFAULT_PROCESSING_RETRY_MS)
        .takeIf { it > 0 }
        ?: ApiException.DEFAULT_PROCESSING_RETRY_MS

    companion object {
        /** 通話判斷總期限：雲端 60s×2＋250ms 退避＝120.25s，再留約 30s 傳輸（票 #483 退修）。 */
        const val JUDGEMENT_DEADLINE_MS = 150_000L
        /** 行程判斷總期限：連線到讀完整份回應（維持原 20 秒）。 */
        const val CALENDAR_EVENT_JUDGEMENT_DEADLINE_MS = 20_000L
        private const val BEARER = "Bearer "

        /** 分段上傳可能等上游 STT；讀取逾時放寬，連線仍要快速失敗。 */
        fun defaultHttp(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(180, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .build()
    }
}
