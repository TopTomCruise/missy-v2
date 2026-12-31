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
import com.toptomcruise.missy.v2.ConfirmTranscriptionResponse
import com.toptomcruise.missy.v2.RegisterPushDeviceResponse
import com.toptomcruise.missy.v2.TranscriptionPullResponse


/** 上傳時一併送出的會議整理上下文（票 #486）：雲端背景完成轉錄後直接用同一份時長／品牌／時區整理草稿。 */
data class UploadDraftContext(
    val startedAtMs: Long,
    val timezone: String,
    val durationMs: Long,
    val segmentCount: Int,
    val brandId: String,
    val dealId: String,
    /** 票 #541：通話來源（phone_call / line_call）；空字串＝會議／未指定。 */
    val source: String = "",
    /** 票 #541：僅在 line_call、非私人且本機比對不到聯絡人時暫時帶上；電話號碼永不放在這裡。 */
    val counterpartLineName: String = "",
)

interface CloudApi : TodoAskApi, ProfileApi, CompanyInfoApi, DealPlanningApi, MorningBriefApi, WaitingMailApi, PendingMailApi, WatchApi, DealNoteApi, MeetingPrepApi, TermJudgeApi, com.toptomcruise.missy.v2.data.brandimport.BrandImportApi {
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
        /** 票 #486：會議整理上下文；null 代表舊路徑只送音檔標頭。 */
        draftContext: UploadDraftContext? = null,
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
        /** 票 #541：通話來源（phone_call / line_call）；空字串＝會議／未指定。 */
        source: String = "",
        /** 票 #541：僅在 line_call、非私人且本機比對不到聯絡人時帶給模型判斷一次；電話號碼永不放在這裡。 */
        counterpartLineName: String = "",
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

    /** 票 #527：[onFileState]＝雲端說這份檔案正在排隊或正在讀。 */
    suspend fun chatTurn(
        request: ChatTurnRequest,
        onProgress: (String) -> Unit,
        onFileState: (com.toptomcruise.missy.v2.ChatFileState) -> Unit,
    ): ChatTurnResponse = chatTurn(request, onProgress)

    /** `POST /v1/chat/voice`：對話裡用說的那一段轉成字；雲端不保存錄音。 */
    suspend fun chatVoice(wav: ByteArray): com.toptomcruise.missy.v2.ChatVoiceResult =
        throw ApiException("unsupported_action", 400, "現在聽不了")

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

    /** 票 #508：復原 Missy 直接做的歸案或自動加入的待辦；舊雲端回 unsupported。 */
    suspend fun undoDraftAutoActions(draftId: String, bodyJson: String): UndoDraftAutoActionsResult =
        throw ApiException("unsupported_action", 400, "這個版本的雲端還不能復原")

    /** 票 #508：回答分不出商機的待辦要歸哪個商機並直接加入。 */
    suspend fun assignDraftTodoDeal(draftId: String, bodyJson: String): AssignDraftTodoDealResult =
        throw ApiException("unsupported_action", 400, "這個版本的雲端還不能加入待辦")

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

    /** 票 #486：手機拉回暫存逐字稿與雲端草稿編號；retry=true 只在手機按「再試一次」時帶，讓雲端重跑一次額度失敗的草稿。 */
    suspend fun pullTranscription(recordingId: String, retry: Boolean = false): TranscriptionPullResponse =
        throw ApiException("unsupported_action", 400, "這個版本的雲端還不能拉回背景轉錄")

    /** 票 #503：略過背景轉錄失敗的那一段，雲端用其餘段落整理並留下缺段；回更新後的轉錄工作。 */
    suspend fun skipSegment(recordingId: String, index: Int): TranscriptionJob =
        throw ApiException("unsupported_action", 400, "這個版本的雲端還不能略過轉錄段落")

    /** 票 #486：手機把逐字稿與草稿落本機後確認，雲端立刻清暫存正文。 */
    suspend fun confirmTranscription(
        recordingId: String,
        draftId: String,
        segmentIndices: List<Int> = emptyList(),
    ): ConfirmTranscriptionResponse =
        throw ApiException("unsupported_action", 400, "這個版本的雲端還不能確認背景轉錄")

    /** 票 #487：登記／輪替這台裝置的 FCM 權杖（同一裝置只留最新一個）。 */
    suspend fun registerPushDevice(token: String): RegisterPushDeviceResponse =
        throw ApiException("unsupported_action", 400, "這個版本的雲端還不能登記推播裝置")

    /** 票 #487：登出／換帳號時立刻註銷這台裝置的推播權杖。 */
    suspend fun unregisterPushDevice(): Unit =
        throw ApiException("unsupported_action", 400, "這個版本的雲端還不能註銷推播裝置")
}
