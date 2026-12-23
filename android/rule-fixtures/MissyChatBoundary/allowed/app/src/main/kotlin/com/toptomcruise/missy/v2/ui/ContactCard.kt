package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.data.contact.ContactDraft
import com.toptomcruise.missy.v2.data.contact.ContactRules

/** 讀得到值、做得到檢查，寫入交給控制器。 */
fun ContactCardRow(draft: ContactDraft, controller: ContactCards) {
    if (ContactRules.emailValid(draft.email)) controller.save(draft.name)
}

class ContactCards {
    fun save(name: String) = Unit
}
