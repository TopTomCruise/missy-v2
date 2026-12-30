package com.toptomcruise.missy.v2.data.state

import com.toptomcruise.missy.v2.TermEditKind
import com.toptomcruise.missy.v2.data.brand.UNNAMED_BRAND_NAME
import com.toptomcruise.missy.v2.data.contact.ContactCloudBase
import com.toptomcruise.missy.v2.data.contact.ContactDraft
import com.toptomcruise.missy.v2.data.contact.ContactEditResult
import com.toptomcruise.missy.v2.data.contact.ContactWriteResult
import com.toptomcruise.missy.v2.data.terms.UserEdit

// 票 #578：使用者改掉 Missy 寫的字、改動生效後，交給 TermLearning 的接點。

internal fun MissyRepository.learnRename(kind: TermEditKind, entityId: String, from: String, to: String, draftId: String?, learn: Boolean) =
    termLearning.edited(UserEdit(kind, entityId, from.takeIf { it != UNNAMED_BRAND_NAME }.orEmpty(), to, draftId, learn))

/** 換品牌與改待辦文字是背景送出的：雲端回執成功才回報到這裡。 */
internal fun MissyRepository.wireTermLearning() {
    editor.onTodoTextApplied = { draftId, todoId, before, after ->
        learnRename(TermEditKind.TERM_EDIT_KIND_TODO_TEXT, "todo:$todoId", before, after, draftId, learn = true)
    }
    deals?.onBrandMoved = { draftId, from, to, learn ->
        learnRename(TermEditKind.TERM_EDIT_KIND_BRAND_ASSIGNMENT, "draft:$draftId", from, to, draftId, learn)
    }
}

/** 改聯絡人的每個入口都走這裡；姓名或單一品牌換掉了，拿去看是不是在改聽錯字。 */
suspend fun MissyRepository.saveContactEdit(
    contactId: String,
    base: ContactCloudBase?,
    draft: ContactDraft,
    localWrite: (String, ContactDraft) -> ContactWriteResult,
    uploadIfLocal: Boolean = false,
    draftId: String? = null,
): ContactEditResult {
    val before = vault.contact(contactId)
    val result = contactCloud.edits.save(contactId, base, draft, localWrite, uploadIfLocal)
    val after = ((result as? ContactEditResult.Written)?.result as? ContactWriteResult.Saved)?.contact
    if (before == null || after == null) return result
    learnRename(TermEditKind.TERM_EDIT_KIND_CONTACT_NAME, "contact:$contactId", before.name, after.name, draftId, learn = true)
    val removed = before.brandIds - after.brandIds.toSet()
    val added = after.brandIds - before.brandIds.toSet()
    if (removed.size == 1 && added.size == 1) {
        val names = knownBrands().associate { it.id to it.name }
        learnRename(
            TermEditKind.TERM_EDIT_KIND_BRAND_ASSIGNMENT, "contact-brand:$contactId",
            names[removed.single()].orEmpty(), names[added.single()].orEmpty(), draftId, learn = true,
        )
    }
    return result
}
