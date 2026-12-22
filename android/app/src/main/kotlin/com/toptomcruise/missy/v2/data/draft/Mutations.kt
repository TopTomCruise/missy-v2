package com.toptomcruise.missy.v2.data.draft

import com.google.protobuf.Timestamp
import com.toptomcruise.missy.v2.AttachmentEditAction
import com.toptomcruise.missy.v2.LetterAttachment
import com.toptomcruise.missy.v2.LetterAttachmentEdit
import com.toptomcruise.missy.v2.LetterEdit
import com.toptomcruise.missy.v2.LetterField
import com.toptomcruise.missy.v2.MutationRef
import com.toptomcruise.missy.v2.PendingAnswer
import com.toptomcruise.missy.v2.PendingAnswerKind
import com.toptomcruise.missy.v2.Recipient
import com.toptomcruise.missy.v2.SuggestionDecision
import com.toptomcruise.missy.v2.SuggestionDecisionKind
import com.toptomcruise.missy.v2.SuppressionReason
import com.toptomcruise.missy.v2.TodoAction
import com.toptomcruise.missy.v2.TodoActionKind
import com.toptomcruise.missy.v2.data.net.ProtoJson

/** 會改伺服器狀態的動作；route 決定要打哪一條路由（cloud/src/app.ts）。不是可以排隊的清單。 */
enum class MutationRoute {
    LETTER_EDIT,
    LETTER_ATTACHMENT,
    PENDING_ANSWER,
    TODO_ACTION,
    SUGGESTION_DECISION,
    DRAFT_ASSIGN,
}

/** 升級前舊列的狀態（票 #112）：佇列已刪，只剩「還沒送出去」與「停住等使用者」。 */
enum class LegacyWriteStatus { PENDING, REJECTED }

/**
 * 被拒絕的可顯示原因類別（B）：畫面依這幾類對文案，不直接顯示伺服器訊息。
 * `VERSION_CONFLICT` 來自版本衝突回執，`QUOTA` 來自 429（例如待辦回覆要呼叫模型），其餘來自 4xx 錯誤碼。
 */
enum class MutationRejection {
    VERSION_CONFLICT,
    INVALID_INPUT,
    NOT_FOUND,
    FORBIDDEN,
    QUOTA,
    OTHER,
    ;

    companion object {
        /** 衝突回執沒有錯誤碼，用這個固定字串與其他原因一起存進 mutation.last_error。 */
        const val CODE_CONFLICT = "conflict"

        fun of(code: String?): MutationRejection = when (code) {
            CODE_CONFLICT -> VERSION_CONFLICT
            "bad_request", "unsupported_action" -> INVALID_INPUT
            "not_found" -> NOT_FOUND
            "workspace_mismatch" -> FORBIDDEN
            "quota_exceeded" -> QUOTA
            else -> OTHER
        }
    }
}

/** 一筆要送給雲端的變更：身分、路由與內容；佇列已刪，這不再是資料庫的一列。 */
data class PendingMutation(
    val clientMutationId: String,
    val entityId: String,
    val route: MutationRoute,
    val bodyJson: String,
    /** 送出那一刻填的已確認版號：跟 body 裡的 mutation.baseRevision 同一個值（冪等對帳用）。 */
    val baseRevision: Long = 0,
)

/** 升級前留在離線佇列的舊列（票 #112）：只讀、送、刪，沒有任何新增入口。 */
data class LegacyWrite(
    val clientMutationId: String,
    val entityId: String,
    val route: MutationRoute,
    val field: String,
    val bodyJson: String,
    val preImageJson: String,
    val status: LegacyWriteStatus,
    val lastError: String?,
    val attempts: Int = 0,
    val createdAt: Long,
)

/** 4 秒復原窗（mutation.proto UndoWindow；雙端共用常數）。 */
object UndoWindow {
    const val WINDOW_MS = 4_000L
}

/**
 * 雲端說「這個動作還在處理」時最短等多久再送（票 #164）。
 * 比一次模型呼叫短很多，所以只是不要空轉；實際等多久以雲端回的 `retryAfterMs` 為準。
 */
const val MIN_RETRY_DELAY_MS = 500L

/**
 * 同一筆「還在處理」最多等幾次（票 #164 退修）：雲端的記號五分鐘會過期，
 * 一直在等的那一筆也要有停損點——不然畫面會永遠停在「送出中」，使用者只能重開 App。
 * 等夠了就當這次失敗，回到已確認的內容，只留「再試一次」給他決定。
 */
const val PROCESSING_RETRY_MAX_ATTEMPTS = 8

/** 同一筆「還在處理」總共最多等這麼久：次數以外再加一層，雲端若回很長的等待也睡得回來。 */
const val PROCESSING_RETRY_MAX_WAIT_MS = 5 * 60_000L

/**
 * 信稿改寫遇到「還在處理」最多等這麼久：一次模型改寫的合理等待（使用者真的坐在螢幕前），
 * 超過就當失敗回 null，畫面照舊說「改寫沒有成功，原文沒有動」。
 */
const val REWRITE_PROCESSING_MAX_WAIT_MS = 30_000L

/** 同一次改寫最多問幾次（雲端一直說「還在處理」時的硬上限）。 */
const val REWRITE_PROCESSING_MAX_ATTEMPTS = 8

object Mutations {
    fun ref(workspaceId: String, clientMutationId: String, entityId: String, baseRevision: Long): MutationRef =
        MutationRef.newBuilder()
            .setWorkspaceId(workspaceId)
            .setClientMutationId(clientMutationId)
            .setEntityId(entityId)
            .setBaseRevision(baseRevision)
            .build()

    fun letterEdit(ref: MutationRef, fieldName: String, text: String, recipients: List<Recipient> = emptyList(), paragraphIndex: Int = 0): LetterEdit =
        LetterEdit.newBuilder()
            .setMutation(ref)
            .setField(LetterField.valueOf(fieldName))
            .setText(text)
            .addAllRecipients(recipients)
            .setParagraphIndex(paragraphIndex)
            .build()

    fun attachmentEdit(ref: MutationRef, attachmentId: String, action: AttachmentEditAction, fileName: String = "", sizeBytes: Long = 0): LetterAttachmentEdit {
        val builder = LetterAttachmentEdit.newBuilder()
            .setMutation(ref)
            .setAttachmentId(attachmentId)
            .setAction(action)
        if (action == AttachmentEditAction.ATTACHMENT_EDIT_ACTION_ADD) {
            builder.attachment = LetterAttachment.newBuilder()
                .setAttachmentId(attachmentId)
                .setFileName(fileName)
                .setSizeBytes(sizeBytes)
                .build()
        }
        return builder.build()
    }

    fun pendingAnswer(ref: MutationRef, pendingId: String, kind: PendingAnswerKind, text: String): PendingAnswer =
        PendingAnswer.newBuilder()
            .setMutation(ref)
            .setPendingId(pendingId)
            .setKind(kind)
            .setText(text)
            .build()

    fun todoAction(
        ref: MutationRef,
        kind: TodoActionKind,
        snoozeUntilEpochMs: Long?,
        replyText: String,
        removalReason: SuppressionReason?,
        repliedAtEpochMs: Long? = null,
        timezone: String = "",
        text: String = "",
    ): TodoAction {
        val builder = TodoAction.newBuilder()
            .setMutation(ref)
            .setKind(kind)
            .setReplyText(replyText)
            .setText(text)
        snoozeUntilEpochMs?.let { builder.snoozeUntil = timestampFromEpochMillis(it) }
        removalReason?.let { builder.removalReason = it }
        // 離線時週五回「這週五前」、週一才送達：期限要以按下的時間與裝置時區算（D5Q）。
        if (kind == TodoActionKind.TODO_ACTION_KIND_REPLY) {
            repliedAtEpochMs?.let { builder.repliedAt = timestampFromEpochMillis(it) }
            builder.timezone = timezone
        }
        return builder.build()
    }

    fun suggestionDecision(ref: MutationRef, suggestionId: String, kind: SuggestionDecisionKind): SuggestionDecision =
        SuggestionDecision.newBuilder()
            .setMutation(ref)
            .setSuggestionId(suggestionId)
            .setKind(kind)
            .build()

    /**
     * 送出前才把 id 與版本寫進內容：舊列只存「要做什麼」，不存預測的版號。
     * 同一個 id 重送靠雲端先查回執，不會生效兩次。
     */
    fun withRef(row: LegacyWrite, baseRevision: Long): String {
        fun MutationRef.filled() = toBuilder()
            .setClientMutationId(row.clientMutationId)
            .setBaseRevision(baseRevision)
            .build()
        return when (row.route) {
            MutationRoute.PENDING_ANSWER -> {
                val body = PendingAnswer.newBuilder().also { ProtoJson.parseInto(row.bodyJson, it) }.build()
                ProtoJson.write(body.toBuilder().setMutation(body.mutation.filled()).build())
            }
            MutationRoute.TODO_ACTION -> {
                val body = TodoAction.newBuilder().also { ProtoJson.parseInto(row.bodyJson, it) }.build()
                ProtoJson.write(body.toBuilder().setMutation(body.mutation.filled()).build())
            }
            MutationRoute.LETTER_EDIT -> {
                val body = LetterEdit.newBuilder().also { ProtoJson.parseInto(row.bodyJson, it) }.build()
                ProtoJson.write(body.toBuilder().setMutation(body.mutation.filled()).build())
            }
            MutationRoute.LETTER_ATTACHMENT -> {
                val body = LetterAttachmentEdit.newBuilder().also { ProtoJson.parseInto(row.bodyJson, it) }.build()
                ProtoJson.write(body.toBuilder().setMutation(body.mutation.filled()).build())
            }
            MutationRoute.SUGGESTION_DECISION -> {
                val body = SuggestionDecision.newBuilder().also { ProtoJson.parseInto(row.bodyJson, it) }.build()
                ProtoJson.write(body.toBuilder().setMutation(body.mutation.filled()).build())
            }
            MutationRoute.DRAFT_ASSIGN -> {
                val body = com.toptomcruise.missy.v2.AssignDraft.newBuilder()
                    .also { ProtoJson.parseInto(row.bodyJson, it) }
                    .build()
                ProtoJson.write(body.toBuilder().setMutation(body.mutation.filled()).build())
            }
        }
    }
}

/** 契約的 int64 一律毫秒；proto 的 Timestamp 要換算，避免秒／毫秒混用。 */
fun timestampFromEpochMillis(ms: Long): Timestamp =
    Timestamp.newBuilder()
        .setSeconds(Math.floorDiv(ms, 1000))
        .setNanos(((Math.floorMod(ms, 1000)) * 1_000_000).toInt())
        .build()

fun Timestamp.toEpochMs(): Long = seconds * 1000 + nanos / 1_000_000
