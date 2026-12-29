package com.toptomcruise.missy.v2.data.contact

import com.toptomcruise.missy.v2.ContactState
import com.toptomcruise.missy.v2.ReceiptStatus
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.CloudApi
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException

/**
 * 聯絡人修改（票 #292）：姓名、Email、職稱、品牌等雲端回成功才寫手機；
 * 只改電話等本機欄位、或還沒上雲的聯絡人，直接寫手機。
 */
class ContactEdits(
    private val vault: Vault,
    private val api: CloudApi?,
    private val workspaceId: String,
    private val isOnline: () -> Boolean,
    private val stillOwnsAccount: () -> Boolean,
    private val gate: ContactWriteGate,
    private val sync: ContactSyncCoordinator,
) {
    private val outbox = ContactOutbox(vault)

    /**
     * @param base 使用者打開表單時看到的版本；沒有表單的入口（補姓名、信稿補 Email）傳 null 用手機現值。
     * @param localWrite 寫手機那一列的既有入口。
     */
    suspend fun save(
        contactId: String,
        base: ContactCloudBase?,
        draft: ContactDraft,
        localWrite: (String, ContactDraft) -> ContactWriteResult,
        uploadIfLocal: Boolean = false,
    ): ContactEditResult {
        val current = vault.contact(contactId) ?: return ContactEditResult.Gone
        if (current.cloudContactId == null) {
            val nothingToUpload = draft.name.isBlank() && draft.email.isNullOrBlank()
            if ((!uploadIfLocal && !current.savesThroughCloud()) || nothingToUpload) {
                return ContactEditResult.Written(localWrite(contactId, draft))
            }
            return if (uploadIfLocal) resumableFirstUpload(contactId, draft, localWrite) else firstUpload(contactId, draft, localWrite)
        }
        val seen = base ?: requireNotNull(current.cloudBase())
        if (seen.sameCloudFields(draft)) {
            // 雲端欄位沒動：用手機現值寫回（背景 Pull 可能已帶來更新的版本），只換本機欄位。
            val localOnly = draft.copy(name = current.name, email = current.email, title = current.title, brandIds = current.brandIds)
            return ContactEditResult.Written(localWrite(contactId, localOnly))
        }
        return sendUpdate(current, seen, draft, localWrite, fromOutbox = false)
    }

    /** @param fromOutbox 送的是手機早就改好的內容：路上又改過的那一版要留著，不能被這次的回覆蓋掉。 */
    private suspend fun sendUpdate(
        current: Contact,
        seen: ContactCloudBase,
        draft: ContactDraft,
        localWrite: (String, ContactDraft) -> ContactWriteResult,
        fromOutbox: Boolean,
    ): ContactEditResult {
        val contactId = current.id
        if (draft.name.isBlank() && draft.email.isNullOrBlank()) return ContactEditResult.Failed(IDENTITY_REQUIRED)
        if (!isOnline()) return ContactEditResult.Failed(ContactSyncCoordinator.NO_NETWORK)
        val client = api ?: return ContactEditResult.Failed(ContactSyncCoordinator.UNAVAILABLE)
        val wanted = current.copy(name = draft.name, brandIds = draft.brandIds, email = draft.email, title = draft.title)
        val request = wanted.toUpdatePayload(workspaceId, mutationId("cm_contact_chg_", contactId, seen.revision, draft), seen.revision)
        val result = try {
            client.updateContact(request)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: ApiException) {
            return ContactEditResult.Failed(ContactSyncCoordinator.failureMessage(error))
        } catch (_: Exception) {
            return ContactEditResult.Failed(ContactSyncCoordinator.UNAVAILABLE)
        }
        if (!stillOwnsAccount()) return ContactEditResult.Failed("")
        if (!result.hasReceipt() || !result.hasContact()) return ContactEditResult.Failed(ContactSyncCoordinator.UNAVAILABLE)
        val cloud = result.contact
        return when (result.receipt.status) {
            ReceiptStatus.RECEIPT_STATUS_APPLIED -> {
                val written = gate.commit {
                    // 這次送的是整份內容，先前還沒送到的就不用再送；送出後手機又改過的例外。
                    val later = outbox.unsent(contactId)?.wanted?.takeIf { fromOutbox && !it.sameCloudFields(draft) }
                    outbox.clearUnsent(contactId)
                    vault.mergeCloudContacts(listOf(cloud.toCloudContact()), removeMissing = false)
                    // 雲端欄位以合併後那一列為準（回執重放可能比手機舊），這次只帶本機欄位進去。
                    val merged = vault.contact(contactId) ?: return@commit ContactWriteResult.NotFound
                    if (later != null) return@commit writeUnsent(merged, later)
                    localWrite(contactId, draft.copy(name = merged.name, email = merged.email, title = merged.title, brandIds = merged.brandIds))
                }
                settled(contactId)
                ContactEditResult.Written(written)
            }
            ReceiptStatus.RECEIPT_STATUS_CONFLICT -> {
                // 拒絕回執雲端會存著：下一次要用新的 id。
                settled(contactId)
                if (!fromOutbox) outbox.clearUnsent(contactId)
                when {
                    result.hasExistingContact() && result.receipt.conflictsList.any { it.field == "email" } -> {
                        sync.adopt(result.existingContact)
                            ?.let { ContactEditResult.Written(ContactWriteResult.Existing(it)) }
                            ?: ContactEditResult.Failed(ContactSyncCoordinator.UNAVAILABLE)
                    }
                    cloud.state == ContactState.CONTACT_STATE_DELETED -> {
                        gate.commit { vault.deleteContact(contactId) }
                        sync.changed()
                        ContactEditResult.Gone
                    }
                    else -> sync.adopt(cloud)?.let { ContactEditResult.Stale(it) } ?: ContactEditResult.Gone
                }
            }
            else -> ContactEditResult.Failed(ContactSyncCoordinator.UNAVAILABLE)
        }
    }

    /**
     * 改正品牌（票 #541）：手機立刻換好、同一個交易裡記下改之前的雲端版本，之後由 [sendUnsent] 送上雲；
     * [also] 跟著同一個交易寫。這一位沒掛 [from]、或手機存不進去就什麼都不做，回 null。
     */
    fun replaceBrand(contactId: String, from: String, to: String, also: (before: Contact, after: Contact) -> Unit): Contact? =
        gate.commit {
            vault.transactionResult {
                val before = vault.contact(contactId)?.takeIf { from in it.brandIds } ?: return@transactionResult null
                val draft = before.toDraft().copy(brandIds = (before.brandIds - from + to).distinct().sorted())
                val after = (vault.updateContact(contactId, draft) as? ContactWriteResult.Saved)?.contact
                    ?: return@transactionResult null
                before.cloudBase()?.let { cloud -> keepUnsent(contactId, outbox.unsent(contactId)?.base ?: cloud, after.toDraft().cloudFields()) }
                also(before, after)
                after
            }
        }

    /** 還沒送到的內容寫回手機那一列並記下新的 base；呼叫端已在 [gate] 裡。 */
    private fun writeUnsent(cloudNow: Contact, wanted: ContactCloudBase): ContactWriteResult = vault.transactionResult {
        keepUnsent(cloudNow.id, requireNotNull(cloudNow.cloudBase()), wanted)
        vault.updateContact(cloudNow.id, cloudNow.toDraft(wanted))
    }

    private fun keepUnsent(contactId: String, base: ContactCloudBase, wanted: ContactCloudBase) {
        if (base.sameCloudFields(ContactDraft(wanted.name, wanted.brandIds, email = wanted.email, title = wanted.title))) {
            outbox.clearUnsent(contactId)
        } else {
            outbox.keepUnsent(contactId, ContactOutbox.Unsent(base, wanted))
        }
    }

    /** 送出手機已改好的內容；別的手機先改過就接在它後面再送一次，沒送到的留著下次。 */
    suspend fun sendUnsent(contactId: String) {
        repeat(SEND_ATTEMPTS) {
            val pending = outbox.unsent(contactId) ?: return
            val current = vault.contact(contactId)?.takeIf { it.cloudContactId != null } ?: return outbox.clearUnsent(contactId)
            val sent = sendUpdate(current, pending.base, current.toDraft(pending.wanted), keepLocal, fromOutbox = true)
            when (sent) {
                is ContactEditResult.Stale -> gate.commit {
                    val latest = outbox.unsent(contactId) ?: return@commit
                    val cloud = vault.contact(contactId) ?: return@commit
                    writeUnsent(cloud, latest.wanted.rebasedOn(requireNotNull(cloud.cloudBase()), latest.base))
                }
                ContactEditResult.Gone -> return outbox.clearUnsent(contactId)
                else -> return
            }
        }
    }

    /** 連網時補送：回應遺失的新增先用原本那一次重送（拿回雲端編號），再送還沒送到的修改。 */
    suspend fun flushOutbox() {
        if (!isOnline()) return
        for (contactId in outbox.firstCreateContactIds()) resendFirstCreate(contactId, keepLocal)
        for (contactId in outbox.unsentContactIds()) sendUnsent(contactId)
    }

    /** 雲端那一份比手機舊的聯絡人：Pull 先讓開。 */
    fun unsentCloudIds(): Set<String> = outbox.unsentContactIds().mapNotNullTo(mutableSetOf()) { vault.contact(it)?.cloudContactId }

    private val keepLocal: (String, ContactDraft) -> ContactWriteResult =
        { contactId, _ -> vault.contact(contactId)?.let { ContactWriteResult.Saved(it) } ?: ContactWriteResult.NotFound }

    /** 通話自動建立的聯絡人第一次上雲（票 #541）：送出前先存下內容與 id，回應遺失後改名、改品牌或復原，都接得回同一位。 */
    private suspend fun resumableFirstUpload(
        contactId: String,
        draft: ContactDraft,
        localWrite: (String, ContactDraft) -> ContactWriteResult,
    ): ContactEditResult {
        if (outbox.firstCreate(contactId) == null) {
            val id = mutationId("cm_contact_", contactId, 0, draft)
            outbox.keepFirstCreate(contactId, ContactOutbox.FirstCreate(id, draft.cloudFields()))
        }
        val created = resendFirstCreate(contactId) { id, uploaded -> localWrite(id, draft.copy(cloudContactId = uploaded.cloudContactId, cloudRevision = uploaded.cloudRevision)) }
        sendUnsent(contactId)
        return created
    }

    private suspend fun resendFirstCreate(
        contactId: String,
        localWrite: (String, ContactDraft) -> ContactWriteResult,
    ): ContactEditResult {
        val create = outbox.firstCreate(contactId) ?: return ContactEditResult.Failed(ContactSyncCoordinator.UNAVAILABLE)
        val sent = ContactDraft(create.fields.name, create.fields.brandIds, email = create.fields.email, title = create.fields.title)
        val outcome = sync.createContact(sent, create.mutationId) { uploaded ->
            vault.transactionResult {
                val written = attach(contactId, uploaded, localWrite)
                outbox.clearFirstCreate(contactId)
                // 送出後手機又改過：掛上編號後把差的那一份補送。
                vault.contact(contactId)?.let { keepUnsent(contactId, uploaded.cloudFields(uploaded.cloudRevision), it.toDraft().cloudFields()) }
                written
            }
        }
        if (outcome is ContactCreateOutcome.Existing || (outcome is ContactCreateOutcome.Failed && outcome.rejected)) {
            outbox.clearFirstCreate(contactId)
        }
        return finishFirstUpload(contactId, outcome)
    }

    /** 補上姓名或 Email 的本機聯絡人照 #291 的新增走，成功後雲端編號掛回同一列。 */
    private suspend fun firstUpload(
        contactId: String,
        draft: ContactDraft,
        localWrite: (String, ContactDraft) -> ContactWriteResult,
    ): ContactEditResult {
        val outcome = sync.createContact(draft, mutationId("cm_contact_", contactId, 0, draft)) { uploaded ->
            attach(contactId, uploaded, localWrite)
        }
        return finishFirstUpload(contactId, outcome)
    }

    private suspend fun finishFirstUpload(contactId: String, outcome: ContactCreateOutcome): ContactEditResult =
        when (outcome) {
            is ContactCreateOutcome.Saved -> {
                settled(contactId)
                ContactEditResult.Written(ContactWriteResult.Saved(outcome.contact))
            }
            is ContactCreateOutcome.Existing -> {
                settled(contactId)
                ContactEditResult.Written(ContactWriteResult.Existing(outcome.contact))
            }
            is ContactCreateOutcome.Failed -> {
                flushOrphanDeletes()
                ContactEditResult.Failed(outcome.message)
            }
            ContactCreateOutcome.Abandoned -> ContactEditResult.Failed("")
        }

    private fun attach(
        contactId: String,
        uploaded: ContactDraft,
        localWrite: (String, ContactDraft) -> ContactWriteResult,
    ): ContactWriteResult = vault.queries.transactionWithResult {
        val cloudId = requireNotNull(uploaded.cloudContactId)
        // 傳到一半時使用者已復原刪除本機列（票 #541）：記下雲端孤兒刪除清單，不要讓 Pull 復活沒電話的同名聯絡人。
        if (vault.contact(contactId) == null) {
            recordOrphanDelete(cloudId, uploaded.cloudRevision)
            return@transactionWithResult ContactWriteResult.NotFound
        }
        // 回應遺失後 Pull 可能已經另建一列同一個雲端編號：併回使用者原本那一列。
        vault.contactByCloudId(cloudId)?.takeIf { it.id != contactId }?.let { vault.deleteContact(it.id) }
        vault.queries.attachContactCloudId(cloudId, uploaded.cloudRevision, contactId)
        localWrite(contactId, uploaded)
    }

    /** 傳到一半被刪掉的雲端聯絡人編號（給 Pull 排除，避免刪完之前又被拉回本機）。 */
    fun orphanDeleteCloudIds(): Set<String> = readOrphanDeletes().keys

    /** 把待刪的雲端孤兒聯絡人清掉；成功或已被刪掉就移除紀錄，失敗留待下次連網重試。 */
    suspend fun flushOrphanDeletes() {
        val pending = readOrphanDeletes()
        if (pending.isEmpty()) return
        if (!isOnline()) return
        val client = api ?: return
        val remaining = pending.toMutableMap()
        for ((cloudId, rev) in pending) {
            val req = contactDeletePayload(workspaceId, "cm_orphan_del_$cloudId", cloudId, rev)
            val done = try {
                client.deleteContact(req)
                true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: ApiException) {
                error.status == 404 || error.code == "NOT_FOUND"
            } catch (_: Exception) {
                false
            }
            if (done) remaining.remove(cloudId)
        }
        if (remaining.size != pending.size) writeOrphanDeletes(remaining)
    }

    private fun recordOrphanDelete(cloudId: String, revision: Long) {
        val current = readOrphanDeletes().toMutableMap()
        current[cloudId] = revision
        writeOrphanDeletes(current)
    }

    private fun readOrphanDeletes(): Map<String, Long> =
        vault.setting(ORPHAN_DELETES_KEY)
            .orEmpty()
            .split(",")
            .mapNotNull { entry ->
                val parts = entry.split(":")
                if (parts.size == 2 && parts[0].isNotBlank()) parts[0] to (parts[1].toLongOrNull() ?: 1L) else null
            }
            .toMap()

    private fun writeOrphanDeletes(map: Map<String, Long>) {
        if (map.isEmpty()) vault.clearSetting(ORPHAN_DELETES_KEY)
        else vault.setSetting(ORPHAN_DELETES_KEY, map.entries.joinToString(",") { "${it.key}:${it.value}" })
    }

    /**
     * 同一份內容重送沿用同一個 client_mutation_id（回應遺失、App 重開都一樣，雲端只生效一次）；
     * 內容或 base 不同就是另一個 id。亂數底稿存手機，拿到確定的回執才換。
     */
    private fun mutationId(prefix: String, contactId: String, baseRevision: Long, draft: ContactDraft): String {
        val key = nonceKey(contactId)
        val nonce = vault.setting(key) ?: java.util.UUID.randomUUID().toString().also { vault.setSetting(key, it) }
        val content = listOf(
            nonce,
            baseRevision.toString(),
            draft.name.trim(),
            draft.email.orEmpty().trim().lowercase(),
            draft.title.orEmpty().trim(),
            draft.brandIds.sorted().joinToString(","),
        ).joinToString("\u0000")
        val digest = MessageDigest.getInstance("SHA-256").digest(content.toByteArray(Charsets.UTF_8))
        return prefix + digest.joinToString("") { "%02x".format(it) }.take(32)
    }

    private fun settled(contactId: String) {
        vault.clearSetting(nonceKey(contactId))
        sync.changed()
    }

    private fun nonceKey(contactId: String) = "contact_nonce:$contactId"

    companion object {
        const val IDENTITY_REQUIRED = "姓名或 Email 要留一個"
        private const val ORPHAN_DELETES_KEY = "contact_orphan_deletes"
        private const val SEND_ATTEMPTS = 2
    }
}
