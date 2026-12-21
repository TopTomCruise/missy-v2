package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.Recipient
import com.toptomcruise.missy.v2.data.contact.ContactMatcher

/**
 * 把一位聯絡人加到收件人名單：永遠保留原本所有人，只往後加；
 * 名單裡已有同一個 Email（不分大小寫）就不再加，也不動其他人。
 */
internal fun addMailRecipient(existing: List<Recipient>, name: String, email: String): List<Recipient> {
    val wanted = ContactMatcher.normalizeEmail(email) ?: return existing
    if (wanted.isBlank()) return existing
    if (existing.any { ContactMatcher.normalizeEmail(it.email) == wanted }) return existing
    return existing + Recipient.newBuilder().setName(name).setEmail(email).build()
}
