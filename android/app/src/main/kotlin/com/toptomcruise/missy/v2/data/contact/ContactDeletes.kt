package com.toptomcruise.missy.v2.data.contact

import com.toptomcruise.missy.v2.ContactMutationResult
import com.toptomcruise.missy.v2.ContactState
import com.toptomcruise.missy.v2.ReceiptStatus
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.draft.MutationRejection
import com.toptomcruise.missy.v2.data.draft.OnlineActionEngine
import com.toptomcruise.missy.v2.data.draft.OnlineActionPhase
import com.toptomcruise.missy.v2.data.draft.OnlineActionRecord
import com.toptomcruise.missy.v2.data.draft.OnlineSendOutcome
import com.toptomcruise.missy.v2.data.draft.UndoWindow
import com.toptomcruise.missy.v2.data.draft.sendOnlineAction
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.data.time.Clock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class OnlineContactDelete(
    override val clientMutationId: String,
    /** 手機那一列的 id。 */
    override val entityId: String,
    val cloudContactId: String,
    val baseRevision: Long,
    override val phase: OnlineActionPhase = OnlineActionPhase.WAITING_UNDO,
    override val notBefore: Long,
    override val rejection: MutationRejection? = null,
    override val needsRefresh: Boolean = false,
    override val retried: Boolean = false,
) : OnlineActionRecord<OnlineContactDelete> {
    override val draftId: String get() = SCOPE

    override fun patched(
        phase: OnlineActionPhase,
        rejection: MutationRejection?,
        needsRefresh: Boolean,
        retried: Boolean,
        notBefore: Long,
    ) = copy(phase = phase, rejection = rejection, needsRefresh = needsRefresh, retried = retried, notBefore = notBefore)

    companion object {
        /** 引擎按草稿分組；聯絡人不屬於任何草稿，全部放同一組。 */
        const val SCOPE = "contacts"
    }
}

/**
 * 已上雲聯絡人的刪除（票 #292）：4 秒內可以復原，之後才送；雲端收下才移除手機那一列。
 * 只存在記憶體——送出前 App 被關掉，聯絡人還在、什麼都不送。
 */
class ContactDeletes(
    private val vault: Vault,
    private val api: CloudApi?,
    private val workspaceId: String,
    private val clock: Clock,
    private val isOnline: () -> Boolean,
    private val stillOwnsAccount: () -> Boolean,
    private val gate: ContactWriteGate,
    private val scope: CoroutineScope,
    private val changed: () -> Unit,
) {
    private val engine = OnlineActionEngine<OnlineContactDelete>(
        clock = clock,
        schedule = { delayMs -> scope.launch { sendWhenDue(delayMs) } },
        onChanged = changed,
    )
    private val _notices = MutableSharedFlow<String>(extraBufferCapacity = 4)

    /** 刪除沒有生效、卡片已回到清單時要讓使用者知道的一句話。 */
    val notices: SharedFlow<String> = _notices.asSharedFlow()

    /** 回傳復原用的 id；沒網路或這一位沒上雲回 null（什麼都沒做）。 */
    fun start(contact: Contact, baseRevision: Long): String? {
        val cloudId = contact.cloudContactId ?: return null
        if (!isOnline() || api == null) return null
        val id = MUTATION_PREFIX + java.util.UUID.randomUUID().toString().replace("-", "")
        engine.start(
            OnlineContactDelete(id, contact.id, cloudId, baseRevision, notBefore = clock.nowMs() + UndoWindow.WINDOW_MS),
        )
        return id
    }

    fun undo(clientMutationId: String): Boolean = engine.undo(clientMutationId) != null

    /** 對話裡的「復原」本身就是反悔（票 #375）：不再等 4 秒，立刻送；回傳有沒有刪掉。 */
    suspend fun now(contact: Contact): Boolean {
        val id = start(contact, contact.cloudRevision) ?: return false
        engine.expireUndoWindows(id)
        flush()
        val gone = vault.contact(contact.id) == null
        // 沒刪成就當沒按過：卡片留著，使用者可以再按一次。
        if (!gone) dismiss(contact.id)
        return gone
    }

    /** 離開 App（票 #364）：還在復原窗的刪除立刻到期；送出走 [flush]。 */
    fun expireUndoWindows(): List<String> = engine.expireUndoWindows()

    /** 等復原或送出中：清單先收起來。 */
    fun hides(contactId: String): Boolean =
        engine.current(contactId)?.let { it.phase != OnlineActionPhase.FAILED } == true

    fun failed(contactId: String): Boolean = engine.current(contactId)?.phase == OnlineActionPhase.FAILED

    /** 背景 Pull 要先讓開：雲端可能已經刪了只是回應遺失，只有同一個 id 的重送能收尾。 */
    fun heldCloudIds(): Set<String> = engine.all(OnlineContactDelete.SCOPE).mapTo(mutableSetOf()) { it.cloudContactId }

    private suspend fun sendWhenDue(firstDelayMs: Long) {
        var wait = firstDelayMs
        while (true) {
            delay(wait.coerceAtLeast(MIN_TICK_MS))
            flush()
            // 計時器比牆上時鐘早一點醒來時那一筆還沒到期：再睡一下，不能就此沒人送。
            wait = engine.earliestDueInMs() ?: return
        }
    }

    /** 送出復原窗已過的刪除。 */
    suspend fun flush() {
        engine.due(clock.nowMs()).forEach { send(it) }
    }

    suspend fun retry(contactId: String) {
        val action = engine.current(contactId)?.takeIf { it.phase == OnlineActionPhase.FAILED } ?: return
        send(action.copy(retried = true))
    }

    fun dismiss(contactId: String) {
        engine.current(contactId)?.let { engine.discard(it.clientMutationId) }
    }

    private suspend fun send(action: OnlineContactDelete): Unit = withContext(Dispatchers.IO) {
        if (!engine.beginSend(action.clientMutationId, action.retried)) return@withContext
        val client = api
        // 等復原期間可能已經登出或換帳號：不能拿別人的登入狀態送上一個帳號的刪除。
        if (client == null || !isOnline() || !stillOwnsAccount()) {
            engine.fail(action.clientMutationId, MutationRejection.OTHER, needsRefresh = false)
            return@withContext
        }
        var result: ContactMutationResult? = null
        val sent = try {
            sendOnlineAction(action, engine) {
                client.deleteContact(contactDeletePayload(workspaceId, action.clientMutationId, action.cloudContactId, action.baseRevision))
                    .also { result = it }
                    .receipt
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // 登入失效：引擎已把這一筆停在失敗，卡片留著重試。
            return@withContext
        }
        if (!stillOwnsAccount()) return@withContext
        val reply = result
        if (reply?.receipt?.status == ReceiptStatus.RECEIPT_STATUS_CONFLICT) {
            // 別的手機先改過：不刪，換成雲端現在的內容讓使用者再決定。
            if (reply.contact.state == ContactState.CONTACT_STATE_ACTIVE) {
                gate.commit { vault.mergeCloudContacts(listOf(reply.contact.toCloudContact()), removeMissing = false) }
            }
            engine.forget(action.clientMutationId)
            _notices.tryEmit(CHANGED_ELSEWHERE)
            changed()
            return@withContext
        }
        when (sent.outcome) {
            OnlineSendOutcome.APPLIED -> {
                gate.commit { vault.deleteContact(action.entityId) }
                engine.forget(action.clientMutationId)
                changed()
            }
            OnlineSendOutcome.FINALIZED -> _notices.tryEmit(NOT_DELETED)
            OnlineSendOutcome.FAILED, OnlineSendOutcome.RETRY_LATER -> Unit
        }
    }

    companion object {
        private const val MIN_TICK_MS = 50L
        const val MUTATION_PREFIX = "cm_contact_del_"
        const val CHANGED_ELSEWHERE = "這筆聯絡人已在其他裝置更新，沒有刪除"
        const val NOT_DELETED = "沒有刪除"
    }
}
