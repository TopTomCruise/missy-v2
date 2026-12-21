package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.Recipient
import com.toptomcruise.missy.v2.data.contact.ContactMatcher

/**
 * 把一位聯絡人加到收件人名單尾端：原本每一列都留在原位、不動；
 * 名單已有同一個 Email（不分大小寫）就不再加。同名空白列也不動。
 */
internal fun addMailRecipient(existing: List<Recipient>, name: String, email: String): List<Recipient> {
    val wanted = ContactMatcher.normalizeEmail(email) ?: return existing
    if (wanted.isBlank()) return existing
    if (existing.any { ContactMatcher.normalizeEmail(it.email) == wanted }) return existing
    return existing + Recipient.newBuilder().setName(name).setEmail(email).build()
}

/** 用選到的聯絡人補「這一列」；其他列不動。目標 Email 已在其他列時不製造重複。 */
internal fun fillMailRecipientRow(existing: List<Recipient>, index: Int, name: String, email: String): List<Recipient> {
    if (index !in existing.indices) return existing
    val wanted = ContactMatcher.normalizeEmail(email) ?: return existing
    if (existing.withIndex().any { (i, row) -> i != index && ContactMatcher.normalizeEmail(row.email) == wanted }) {
        return existing
    }
    return existing.toMutableList().also {
        it[index] = Recipient.newBuilder().setName(name).setEmail(email).build()
    }
}
