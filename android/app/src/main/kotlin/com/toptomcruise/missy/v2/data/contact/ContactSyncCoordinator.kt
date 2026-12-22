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
    data class Failed(val message: String) : ContactCreateOutcome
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
) {
    private val _revision = MutableStateFlow(0L)
    val revision: StateFlow<Long> = _revision.asStateFlow()

    /** 網路在交易外；雲端清單回來後才在 Vault 的單一交易裡決定並寫入。 */
    suspend fun pullContacts(): Boolean {
        if (!isOnline()) return false
        val client = api ?: return false
        val list = try {
            client.listContacts()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) { return false }
        if (!stillOwnsAccount()) return false
        val clouds = list.contactsList
            .filter { it.state == ContactState.CONTACT_STATE_ACTIVE }
            .map { CloudContact(it.contactId, it.brandIdsList, it.name, it.email, it.title, it.revision) }
        val changed = vault.mergeCloudContacts(clouds, heldByRefresh())
        if (changed) _revision.bumpRevision()
        return true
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
                when {
                    error.code == ApiException.CODE_NETWORK || error.isTimeout -> NO_NETWORK
                    error.code == ApiException.CODE_UNAUTHORIZED -> AUTH_EXPIRED
                    else -> UNAVAILABLE
                },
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
                return when (val local = runCatching { localCreate(localDraft) }.getOrNull()) {
                    is ContactWriteResult.Saved -> ContactCreateOutcome.Saved(local.contact)
                    is ContactWriteResult.Existing -> ContactCreateOutcome.Existing(local.contact)
                    else -> ContactCreateOutcome.Failed(UNAVAILABLE)
                }
            }
            ReceiptStatus.RECEIPT_STATUS_CONFLICT -> {
                if (result.hasExistingContact() && receipt.conflictsList.any { it.field == "email" }) {
                    val existing = result.existingContact
                    vault.mergeCloudContacts(
                        listOf(CloudContact(existing.contactId, existing.brandIdsList, existing.name, existing.email, existing.title, existing.revision)),
                        removeMissing = false,
                    )
                    val local = vault.contactByCloudId(existing.contactId)
                        ?: Contact(id = existing.contactId, name = existing.name, brandIds = existing.brandIdsList, email = existing.email.takeIf { it.isNotBlank() }, title = existing.title.takeIf { it.isNotBlank() }, cloudContactId = existing.contactId, cloudRevision = existing.revision)
                    return ContactCreateOutcome.Existing(local)
                }
                return ContactCreateOutcome.Failed(UNAVAILABLE)
            }
            else -> return ContactCreateOutcome.Failed(UNAVAILABLE)
        }
    }

    companion object {
        const val NO_NETWORK = "沒有網路，連上後再試"
        const val UNAVAILABLE = "沒有存到雲端，請再試一次"
        const val AUTH_EXPIRED = "登入已失效，請重新登入"
    }
}
