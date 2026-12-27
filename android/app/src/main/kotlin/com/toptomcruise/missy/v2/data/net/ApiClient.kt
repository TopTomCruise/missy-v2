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
import com.toptomcruise.missy.v2.SegmentUploadResponse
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

private const val OLD_CLOUD_BRAND_NOTE = "這個版本的雲端還不能寫備註"
private const val OLD_CLOUD_TODO = "這個版本的雲端還不能新增待辦"

interface CloudApi : DealPlanningApi, MorningBriefApi, WaitingMailApi, PendingMailApi, WatchApi, DealNoteApi, MeetingPrepApi, com.toptomcruise.missy.v2.data.brandimport.BrandImportApi {
    suspend fun devSession(workspaceId: String): String
    suspend fun googleSession(idToken: String): GoogleSession
    /** `POST /v1/session/logout-all`：撤銷這個帳號先前發出的所有登入（含這台）；沒有回應本文。 */
    suspend fun logoutAll()
    suspend fun uploadSegment(
        recordingId: String,
        index: Int,
        audio: ByteArray,
        startMs: Long,
        endMs: Long,
        localDigest: String,
        rememberedTermsHeader: String,
    ): SegmentUploadResponse
    suspend fun transcription(recordingId: String): TranscriptionJob
    /** `POST /v1/recordings/{recordingId}/call-judgement`：body 是第一段原始 WAV，只回三種結果之一。 */
    suspend fun judgeCall(recordingId: String, audio: ByteArray): CallJudgementResponse =
        throw ApiException("unsupported_action", 400, "這個版本還不能判斷通話")
    /** `POST /v1/calendar/event-judgements`：只送今天行程標題與起訖時間與最近選擇例子。 */
    suspend fun judgeCalendarEvents(request: CalendarEventJudgementRequest): CalendarEventJudgementResponse =
        throw ApiException("unsupported_action", 400, "這個版本還不能判斷行程")
    suspend fun createDraft(
        recordingId: String,
        brandId: String,
        transcript: List<TranscriptSegment>,
        startedAtMs: Long,
        timezone: String,
        durationMs: Long,
        segmentCount: Int,
        missingRanges: List<TimeRange>,
        /** 手機目前已記住的詞（只帶正確寫法，最近記住的先，最多 200 個）；只在這次請求使用。 */
        rememberedTerms: List<String> = emptyList(),
        /** 票 #415：救回已標私人的通話時，撤銷的是哪一次雲端刪除；沒有就空字串。 */
        revokePrivateDeletionId: String = "",
        /** 票 #435：會議已確認對應的商機；沒有就空字串。 */
        dealId: String = "",
    ): Draft
    /** 票 #415：刪掉雲端這場錄音的草稿與整理出的內容；同一個編號重送結果一樣。 */
    suspend fun deletePrivateDraft(recordingId: String, bodyJson: String): Receipt =
        throw ApiException("unsupported_action", 400, "這個版本的雲端還不能刪私人通話")
    suspend fun deleteDraft(recordingId: String, bodyJson: String): Receipt =
        throw ApiException("unsupported_action", 400, "這個版本的雲端還不能只刪草稿")
    suspend fun getDraft(draftId: String): Draft
    suspend fun sendMutation(mutation: PendingMutation): Receipt
    /**
     * 「請 Missy 改」。[clientMutationId] 是同一次按下的重放身分（票 #164）：
     * 雲端用它擋掉同時抵達的第二筆，重試也用它拿回同一則建議。
     */
    suspend fun rewrite(
        letterId: String,
        field: String,
        paragraphIndex: Int,
        ask: RewriteAsk,
        askName: String,
        clientMutationId: String,
    ): Suggestion

    suspend fun listDeals(brandId: String): DealList = DealList.getDefaultInstance()

    /** `GET /v1/brands`：這個帳號的品牌清單（建立順序），沒有會議的新品牌也在裡面。 */
    suspend fun listBrands(): BrandList = BrandList.getDefaultInstance()

    /** `POST /v1/brands`：單獨建立品牌；同一個 request_id 重送回同一個品牌、不多建。 */
    suspend fun createBrand(requestId: String, displayName: String): Brand =
        throw ApiException("unsupported_action", 400, "這個版本還不能新增品牌")

    /** `POST /v1/brands/:brandId/undo-create`：收回剛建立、還沒被用過的品牌；用過回 409。 */
    suspend fun undoCreateBrand(brandId: String): Unit =
        throw ApiException("unsupported_action", 400, "這個版本還不能復原")

    /** `POST /v1/deals/:dealId/undo-create`：收回剛建立、還沒被用過的商機；用過回 409。 */
    suspend fun undoCreateDeal(dealId: String): Unit =
        throw ApiException("unsupported_action", 400, "這個版本還不能復原")

    /** `POST /v1/deals/:dealId/todos`：對話加一件待辦（票 #375）；同一個編號重送拿回同一件。 */
    suspend fun createTodo(dealId: String, bodyJson: String): TodoMutationResult =
        throw ApiException("unsupported_action", 400, "這個版本還不能新增待辦")

    /** `POST /v1/todos/:todoId/undo-create`：收回剛建、沒人動過的待辦；動過回 409。 */
    suspend fun undoCreateTodo(todoId: String, bodyJson: String): UndoCreateTodoResult =
        throw ApiException("unsupported_action", 400, "這個版本還不能復原")

    /** `POST /v1/chat/turns`：只聽懂，不寫資料。電話要在呼叫前換成代號。 */
    suspend fun chatTurn(request: ChatTurnRequest): ChatTurnResponse =
        throw ApiException("unsupported_action", 400, "這個版本還不能對話")

    /** 票 #419：同一件事，雲端查資料時先回報正在查什麼。 */
    suspend fun chatTurn(request: ChatTurnRequest, onProgress: (String) -> Unit): ChatTurnResponse = chatTurn(request)

    /** `POST /v1/brands/:brandId/renames`：只改顯示名稱；版本對不上回 CONFLICT 與目前的品牌。 */
    suspend fun renameBrand(brandId: String, bodyJson: String): BrandMutationResult =
        throw ApiException("unsupported_action", 400, "這個版本還不能改品牌名稱")

    /** 票 #396：品牌備註。 */
    suspend fun setBrandNote(brandId: String, bodyJson: String): BrandMutationResult =
        throw ApiException("unsupported_action", 400, OLD_CLOUD_BRAND_NOTE)

    /** `GET /v1/contacts`：這個帳號的活躍聯絡人（只含品牌、稱呼、Email、職稱）。 */
    suspend fun listContacts(): ContactList = ContactList.getDefaultInstance()

    /** `POST /v1/contacts`：新增可上雲聯絡人；同一個 client_mutation_id 重送回同一份結果。 */
    suspend fun createContact(request: CreateContact): ContactMutationResult =
        throw ApiException("unsupported_action", 400, "這個版本還不能新增聯絡人")

    /** `POST /v1/contacts/:id/edits`：base_revision 樂觀鎖；衝突回 200＋CONFLICT 回執。 */
    suspend fun updateContact(request: UpdateContact): ContactMutationResult =
        throw ApiException("unsupported_action", 400, "這個版本還不能修改聯絡人")

    /** `POST /v1/contacts/:id/delete`：雲端軟刪除。 */
    suspend fun deleteContact(request: DeleteContact): ContactMutationResult =
        throw ApiException("unsupported_action", 400, "這個版本還不能刪除聯絡人")

    suspend fun dealSnapshot(dealId: String): DealSnapshot =
        throw ApiException("not_found", 404, "找不到這個商機")

    suspend fun assignDraft(draftId: String, bodyJson: String): DealMutationResult =
        throw ApiException("unsupported_action", 400, "這個版本還不能歸入商機")

    /** `POST /v1/brands/:brandId/deals`：品牌頁手動新增商機；同一個 client_mutation_id 重送拿回同一案。 */
    suspend fun createDeal(brandId: String, bodyJson: String): DealMutationResult =
        throw ApiException("unsupported_action", 400, "這個版本的雲端不能建立商機")

    /** `POST /v1/deals/:dealId/renames`：只改短名稱；版本對不上回 CONFLICT 與目前的商機。 */
    suspend fun renameDeal(dealId: String, bodyJson: String): DealMutationResult =
        throw ApiException("unsupported_action", 400, "這個版本的雲端不能改商機名稱")

    /** `POST /v1/deals/:dealId/stage`：只改階段；版本對不上回 CONFLICT 與目前的商機。 */
    suspend fun changeDealStage(dealId: String, bodyJson: String): DealMutationResult =
        throw ApiException("unsupported_action", 400, "這個版本的雲端還不能改階段")

    /** `GET /v1/deals`：這個帳號所有品牌的案子（歸案清單分組用）。 */
    suspend fun workspaceDeals(): WorkspaceDeals = WorkspaceDeals.getDefaultInstance()

    /** `POST /v1/drafts/{draftId}/brand-assignments`：跨品牌選案與復原都走這一條。 */
    suspend fun assignDraftBrand(draftId: String, bodyJson: String): BrandAssignmentResult =
        throw ApiException("unsupported_action", 400, "這個版本還不能跨品牌歸入商機")

    /** `POST /v1/facts/{brandFactId}/actions`：改成已確認、稍後；回執帶更新後的那一筆事實。 */
    suspend fun factAction(brandFactId: String, bodyJson: String): BrandFactMutationResult =
        throw ApiException("unsupported_action", 400, "這個版本還不能改事實")

    /** `POST /v1/deals/{dealId}/update-suggestions`：更新狀況產生案情更新建議（票 #222）。 */
    suspend fun createDealUpdate(dealId: String, bodyJson: String): DealUpdateSuggestion =
        throw ApiException("unsupported_action", 400, "這個版本還不能更新狀況")

    /** `GET /v1/deals/{dealId}/update-suggestions`：重開 App 拿回未處理的建議。 */
    suspend fun listDealUpdates(dealId: String): DealUpdateSuggestionList = DealUpdateSuggestionList.getDefaultInstance()

    /** `POST /v1/deals/{dealId}/update-suggestions/{suggestionId}/apply`：按完成整份套用（票 #223）。 */
    suspend fun applyDealUpdate(dealId: String, suggestionId: String, bodyJson: String): DealUpdateApplyResult =
        throw ApiException("unsupported_action", 400, "這個版本還不能套用更新")

    /** `GET /v1/gmail/connection`：Gmail 連接狀態（三態，永遠不帶 token／授權碼）。 */
    suspend fun gmailConnection(): GmailConnection =
        throw ApiException("unsupported_action", 400, "這個版本還不能連接 Gmail")

    /** `POST /v1/gmail/connection`：一次性授權碼交給雲端；同一個 client_mutation_id 冪等。 */
    suspend fun connectGmail(clientMutationId: String, serverAuthCode: String): GmailConnection =
        throw ApiException("unsupported_action", 400, "這個版本還不能連接 Gmail")

    /** `DELETE /v1/gmail/connection`：只斷開雲端的 Gmail 連接，不動 Google 登入授權。 */
    suspend fun disconnectGmail(): GmailConnection =
        throw ApiException("unsupported_action", 400, "這個版本還不能中斷 Gmail")
}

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
    ): SegmentUploadResponse = withContext(Dispatchers.IO) {
        val builder = request("/v1/recordings/$recordingId/segments/$index")
            .put(audio.toRequestBody(audioMedia))
            .header("x-local-digest", localDigest)
            .header("x-segment-start-ms", startMs.toString())
            .header("x-segment-end-ms", endMs.toString())
        if (rememberedTermsHeader.isNotEmpty()) builder.header("x-remembered-terms", rememberedTermsHeader)
        val response = execute(builder)
        SegmentUploadResponse.newBuilder().also { ProtoJson.parseInto(response, it) }.build()
    }

    override suspend fun transcription(recordingId: String): TranscriptionJob = withContext(Dispatchers.IO) {
        val response = execute(request("/v1/recordings/$recordingId/transcription").get())
        TranscriptionJob.newBuilder().also { ProtoJson.parseInto(response, it) }.build()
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
        withContext(Dispatchers.IO) {
            val built = request("/v1/chat/turns").header("accept", EVENT_STREAM)
                .post(ProtoJson.write(request).toRequestBody(jsonMedia)).build()
            val response = try { http.newCall(built).execute() } catch (failure: IOException) { throw ioFailure(failure) }
            // 舊雲端、以及開串流之前就被擋下的（額度、登入）照舊是一份 JSON。
            if (response.body?.contentType()?.subtype != "event-stream") {
                val text = readResponse(response, signedToken(built))
                return@withContext ChatTurnResponse.newBuilder().also { ProtoJson.parseInto(text, it) }.build()
            }
            try {
                response.use {
                    signedToken(built)?.let { token -> sessions?.observed(token, it.code, it.header(SESSION_HEADER)) }
                    readChatEvents(checkNotNull(it.body).source(), onProgress)
                }
            } catch (failure: IOException) {
                throw ioFailure(failure)
            }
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

    override suspend fun cloudCall(path: String, bodyJson: String?): String = withContext(Dispatchers.IO) { execute(request(path).apply { bodyJson?.let { post(it.toRequestBody(jsonMedia)) } }) }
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
