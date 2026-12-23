package com.toptomcruise.missy.v2.data.contact

class ContactDraft(val name: String, val email: String)

object ContactRules {
    fun emailValid(raw: String) = true
}
