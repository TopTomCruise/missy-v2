package com.toptomcruise.missy.v2.data.contact

import com.toptomcruise.missy.v2.ContactState
import com.toptomcruise.missy.v2.ReceiptStatus
import com.toptomcruise.missy.v2.data.bumpRevision
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.CloudApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

sealed interface ContactCreateOutcome {
    data class Saved(val contact: Contact) : ContactCreateOutcome
    data class Existing(val contact: Contact) : ContactCreateOutcome

    /** @param rejected 雲端明確不收（不是斷線、逾時或暫時失敗）：同一份內容重送也不會成功。 */
    data class Failed(val message: String, val rejected: Boolean = false) : ContactCreateOutcome
    data object Abandoned : ContactCreateOutcome
}

/** 聯絡人上雲（#291）：Pull 合併保留本機欄位；有姓名或 Email 的新增等雲端 APPLIED 才寫本機。 */
class ContactSyncCoordinator(
    private val vault: Vault,
    private val api: CloudApi?,
    private val workspaceId: String,
    private val isOnline: () -> Boolean,
    private val stillOwnsAccount: () -> Boolean = { true },
    private val heldByRefresh: () -> Set<String> = { emptySet() },
    private val ignoredCloudIds: () -> Set<String> = { emptySet() },
    private val gate: ContactWriteGate = ContactWriteGate(),
) {
    private val _revision = MutableStateFlow(0L)
    val revision: StateFlow<Long> = _revision.asStateFlow()

    /** 手機的聯絡人資料或待送狀態換過：通知畫面重畫。 */
    fun changed() {
        _revision.bumpRevision()
    }

    /** 雲端回覆帶來的一筆（衝突時的現值）併進手機，回手機那一列。 */
    fun adopt(cloud: com.toptomcruise.missy.v2.Contact): Contact? {
        gate.commit { vault.mergeCloudContacts(listOf(cloud.toCloudContact()), removeMissing = false) }
        changed()
        return vault.contactByCloudId(cloud.contactId)
    }

    /**
     * 網路在交易外；雲端清單回來後才在 Vault 的單一交易裡決定並寫入。
     * 清單路上手機寫過雲端結果就重拉，舊清單不能蓋掉或刪掉剛寫的那一筆（票 #292）。
     */
    suspend fun pullContacts(): Boolean {
        if (!isOnline()) return false
        val client = api ?: return false
        repeat(PULL_ATTEMPTS) {
            val mark = gate.mark()
            val list = try {
                client.listContacts()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) { return false }
            if (!stillOwnsAccount()) return false
            val merged = gate.unlessWrittenSince(mark) {
                // 在同一道寫入順序裡才看哪些要讓開：清單路上剛改好的那一位也算（票 #541）。
                val ignored = ignoredCloudIds()
                val clouds = list.contactsList
                    .filter { it.state == ContactState.CONTACT_STATE_ACTIVE && it.contactId !in ignored }
                    .map { it.toCloudContact() }
                vault.mergeCloudContacts(clouds, heldByRefresh())
            }
            if (merged != null) {
                if (merged) changed()
                return true
            }
        }
        return false
    }

    /**
     * 新增一位有姓名或 Email 的聯絡人：等雲端回 APPLIED 才呼叫 localCreate 寫手機。
     * 沒網路、失敗或衝突都不寫本機；Existing 只回既有那一位（不覆蓋不合併）。
     */
    suspend fun createContact(
        draft: ContactDraft,
        clientMutationId: String,
        localCreate: (ContactDraft) -> ContactWriteResult,
    ): ContactCreateOutcome {
        if (draft.name.isBlank() && draft.email.isNullOrBlank()) {
            return when (val local = localCreate(draft)) {
                is ContactWriteResult.Saved -> ContactCreateOutcome.Saved(local.contact)
                is ContactWriteResult.Existing -> ContactCreateOutcome.Existing(local.contact)
                else -> ContactCreateOutcome.Failed(UNAVAILABLE)
            }
        }
        if (!isOnline()) return ContactCreateOutcome.Failed(NO_NETWORK)
        val client = api ?: return ContactCreateOutcome.Failed(UNAVAILABLE)
        val contact = Contact(id = "", name = draft.name, brandIds = draft.brandIds, email = draft.email, title = draft.title)
        val request = contact.toCloudPayload(workspaceId, clientMutationId)
        val result = try {
            client.createContact(request)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: ApiException) {
            return ContactCreateOutcome.Failed(
                failureMessage(error),
                rejected = error.status in 400..499 && !error.retryable && !error.isUnauthorized && !error.isQuota,
            )
        } catch (_: Exception) { return ContactCreateOutcome.Failed(UNAVAILABLE) }
        if (!stillOwnsAccount()) return ContactCreateOutcome.Abandoned
        if (!result.hasReceipt()) return ContactCreateOutcome.Failed(UNAVAILABLE)
        val receipt = result.receipt
        when (receipt.status) {
            ReceiptStatus.RECEIPT_STATUS_APPLIED -> {
                if (!result.hasContact()) return ContactCreateOutcome.Failed(UNAVAILABLE)
                val cloud = result.contact
                val localDraft = draft.copy(
                    name = cloud.name,
                    brandIds = cloud.brandIdsList.toList().sorted(),
                    email = cloud.email.takeIf { it.isNotBlank() },
                    title = cloud.title.takeIf { it.isNotBlank() },
                    cloudContactId = cloud.contactId,
                    cloudRevision = cloud.revision,
                    cloudSyncProblem = null,
                )
                return when (val local = runCatching { gate.commit { localCreate(localDraft) } }.getOrNull()) {
                    is ContactWriteResult.Saved -> {
                        changed()
                        ContactCreateOutcome.Saved(local.contact)
                    }
                    is ContactWriteResult.Existing -> ContactCreateOutcome.Existing(local.contact)
                    else -> ContactCreateOutcome.Failed(UNAVAILABLE)
                }
            }
            ReceiptStatus.RECEIPT_STATUS_CONFLICT -> {
                if (result.hasExistingContact() && receipt.conflictsList.any { it.field == "email" }) {
                    val existing = result.existingContact
                    val local = adopt(existing)
                        ?: Contact(id = existing.contactId, name = existing.name, brandIds = existing.brandIdsList, email = existing.email.takeIf { it.isNotBlank() }, title = existing.title.takeIf { it.isNotBlank() }, cloudContactId = existing.contactId, cloudRevision = existing.revision)
                    return ContactCreateOutcome.Existing(local)
                }
                return ContactCreateOutcome.Failed(UNAVAILABLE, rejected = true)
            }
            else -> return ContactCreateOutcome.Failed(UNAVAILABLE)
        }
    }

    companion object {
        private const val PULL_ATTEMPTS = 3
        const val NO_NETWORK = "沒有網路，連上後再試"
        const val UNAVAILABLE = "沒有存到雲端，請再試一次"
        const val AUTH_EXPIRED = "登入已失效，請重新登入"

        fun failureMessage(error: ApiException): String = when {
            error.code == ApiException.CODE_NETWORK || error.isTimeout -> NO_NETWORK
            error.code == ApiException.CODE_UNAUTHORIZED -> AUTH_EXPIRED
            else -> UNAVAILABLE
        }
    }
}
