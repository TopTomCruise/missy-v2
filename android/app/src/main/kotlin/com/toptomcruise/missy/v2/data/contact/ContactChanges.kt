package com.toptomcruise.missy.v2.data.contact

import com.toptomcruise.missy.v2.DeleteContact
import com.toptomcruise.missy.v2.MutationRef
import com.toptomcruise.missy.v2.UpdateContact
import java.util.Locale

/** 打開表單時看到的雲端版本（票 #292）：版號是修改的 base，四個欄位用來判斷使用者有沒有動到雲端內容。 */
data class ContactCloudBase(
    val revision: Long,
    val name: String,
    val email: String,
    val title: String,
    val brandIds: List<String>,
) {
    fun sameCloudFields(draft: ContactDraft): Boolean =
        draft.name.trim() == name.trim() &&
            draft.email.orEmpty().trim().equals(email.trim(), ignoreCase = true) &&
            draft.title.orEmpty().trim() == title.trim() &&
            draft.brandIds.toSet() == brandIds.toSet()
}

/** 會上雲的四個欄位；還沒有雲端版本時版號是 0。 */
fun ContactDraft.cloudFields(revision: Long = 0): ContactCloudBase =
    ContactCloudBase(revision, name, email.orEmpty(), title.orEmpty(), brandIds)

/** 本機欄位照手機現值，只把會上雲的四個欄位換成 [fields]。 */
fun Contact.toDraft(fields: ContactCloudBase = ContactCloudBase(cloudRevision, name, email.orEmpty(), title.orEmpty(), brandIds)) =
    ContactDraft(
        name = fields.name, brandIds = fields.brandIds, phone = phone, companyPhone = companyPhone,
        phoneExtension = phoneExtension, lineName = lineName, email = fields.email.ifBlank { null },
        company = company, title = fields.title.ifBlank { null }, taxId = taxId, origin = origin,
        cloudContactId = cloudContactId, cloudRevision = cloudRevision, cloudSyncProblem = cloudSyncProblem,
    )

/** 別的手機先改過（票 #541）：手機動過的欄位照手機，其他照雲端現在的內容；品牌逐個加減，兩邊各自加的都留著。 */
fun ContactCloudBase.rebasedOn(cloud: ContactCloudBase, base: ContactCloudBase): ContactCloudBase = ContactCloudBase(
    revision = cloud.revision,
    name = if (name == base.name) cloud.name else name,
    email = if (email == base.email) cloud.email else email,
    title = if (title == base.title) cloud.title else title,
    brandIds = (cloud.brandIds - (base.brandIds - brandIds.toSet()).toSet() + (brandIds - base.brandIds.toSet()))
        .distinct().sorted().ifEmpty { brandIds },
)

/** 沒有雲端編號就沒有 base：那些聯絡人的修改、刪除只動手機。 */
fun Contact.cloudBase(): ContactCloudBase? = cloudContactId?.let {
    ContactCloudBase(cloudRevision, name, email.orEmpty(), title.orEmpty(), brandIds)
}

/** 沒上雲、也沒有姓名和 Email 的那一位，補上之後要走新增上雲。 */
fun Contact.savesThroughCloud(): Boolean = cloudContactId != null || (name.isBlank() && email.isNullOrBlank())

private fun contactMutation(workspaceId: String, mutationId: String, cloudContactId: String, baseRevision: Long) =
    MutationRef.newBuilder()
        .setWorkspaceId(workspaceId)
        .setClientMutationId(mutationId)
        .setEntityId(cloudContactId)
        .setBaseRevision(baseRevision)

/** 手機唯一產生雲端修改請求的純轉換：跟新增一樣只複製 brandIds、name、email、title。 */
fun Contact.toUpdatePayload(workspaceId: String, clientMutationId: String, baseRevision: Long): UpdateContact =
    UpdateContact.newBuilder()
        .setMutation(contactMutation(workspaceId, clientMutationId, requireNotNull(cloudContactId), baseRevision))
        .addAllBrandIds(brandIds.map(String::trim).filter(String::isNotEmpty).distinct().sorted())
        .setName(name.trim())
        .setEmail(email.orEmpty().trim().lowercase(Locale.ROOT))
        .setTitle(title.orEmpty().trim())
        .build()

fun contactDeletePayload(workspaceId: String, clientMutationId: String, cloudContactId: String, baseRevision: Long): DeleteContact =
    DeleteContact.newBuilder()
        .setMutation(contactMutation(workspaceId, clientMutationId, cloudContactId, baseRevision))
        .build()

fun com.toptomcruise.missy.v2.Contact.toCloudContact(): CloudContact =
    CloudContact(contactId, brandIdsList, name, email, title, revision)

/** 修改一次的結果。[Written] 是手機那一列寫入的結果（含「這個電話／Email 已經有人」）。 */
sealed interface ContactEditResult {
    data class Written(val result: ContactWriteResult) : ContactEditResult

    /** 別的手機先改過：手機已換成雲端現在的內容（[cloud]），使用者的輸入由畫面留著。 */
    data class Stale(val cloud: Contact) : ContactEditResult

    /** 別的手機已經刪掉這一位。 */
    data object Gone : ContactEditResult
    data class Failed(val message: String) : ContactEditResult
}

/**
 * 雲端清單與寫入結果的先後（票 #292）：Pull 發出之後手機寫過雲端結果，那份清單就是舊的，
 * 不能拿來合併（否則剛建立的聯絡人會連電話一起被當成「雲端沒有」而刪掉）。
 */
class ContactWriteGate {
    private var writes = 0L

    @Synchronized
    fun mark(): Long = writes

    @Synchronized
    fun <T> commit(block: () -> T): T {
        writes++
        return block()
    }

    /** 沒有人寫過才執行；寫過回 null，呼叫端重拉。 */
    @Synchronized
    fun <T : Any> unlessWrittenSince(mark: Long, block: () -> T): T? = if (writes == mark) block() else null
}
