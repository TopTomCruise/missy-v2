package com.toptomcruise.missy.v2.data.contact

import java.text.Normalizer
import java.util.Locale

/** 聯絡人比對規則（票 #191）：電話整碼、LINE 去頭尾空白、Email 不分大小寫；只回答品牌候選。 */
object ContactMatcher {
    /** 只留數字；電話低於 8 碼算不完整，不拿來比對。 */
    private fun digitsOf(text: String): String {
        val out = StringBuilder()
        var index = 0
        while (index < text.length) {
            val codePoint = text.codePointAt(index)
            val digit = Character.digit(codePoint, 10)
            if (digit >= 0) out.append(('0'.code + digit).toChar())
            index += Character.charCount(codePoint)
        }
        return out.toString()
    }

    /** +886 與 0 開頭的台灣號碼收斂成 0 開頭；其他 + 號保留國碼，不比末幾碼。 */
    fun normalizePhone(raw: String?): String? {
        val text = raw?.let { Normalizer.normalize(it, Normalizer.Form.NFKC) }?.trim().orEmpty()
        if (text.isEmpty()) return null
        val hasPlus = text.startsWith("+")
        val digits = digitsOf(text)
        if (digits.length < 8) return null
        val canonical = when {
            hasPlus && digits.startsWith("886") -> {
                val rest = digits.removePrefix("886").removePrefix("0")
                if (rest.isEmpty()) return null
                "0$rest"
            }
            hasPlus -> "+$digits"
            else -> digits
        }
        return canonical.takeIf { digitsOf(it).length >= 8 }
    }

    fun normalizeExtension(raw: String?): String? {
        val text = raw?.let { Normalizer.normalize(it, Normalizer.Form.NFKC) }?.trim().orEmpty()
        if (text.isEmpty()) return null
        val digits = digitsOf(text)
        return if (digits.isNotEmpty()) digits else text.lowercase(Locale.ROOT)
    }

    fun normalizeEmail(raw: String?): String? =
        raw?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }

    fun normalizeLine(raw: String?): String? =
        raw?.trim()?.takeIf { it.isNotEmpty() }

    fun matchPhone(
        contacts: List<Contact>,
        phone: String,
        extension: String? = null,
        liveBrandIds: Set<String>,
    ): ContactBrandMatch {
        val wanted = normalizePhone(phone) ?: return ContactBrandMatch.NotFound
        val wantedExtension = normalizeExtension(extension)
        val matched = contacts.filter { contact ->
            val mobileMatches = wantedExtension == null && normalizePhone(contact.phone) == wanted
            val companyMatches = normalizePhone(contact.companyPhone) == wanted &&
                (wantedExtension == null || normalizeExtension(contact.phoneExtension) == wantedExtension)
            mobileMatches || companyMatches
        }
        return resolveBrands(matched, liveBrandIds)
    }

    /** 票 #233：對方號碼是否已存在本機聯絡人（手機或公司電話，沿用同一套 normalizePhone）。 */
    fun anyMatchesSavedPhone(contacts: List<Contact>, phone: String?): Boolean {
        val wanted = normalizePhone(phone) ?: return false
        return contacts.any {
            normalizePhone(it.phone) == wanted || normalizePhone(it.companyPhone) == wanted
        }
    }

    fun matchLine(contacts: List<Contact>, lineName: String, liveBrandIds: Set<String>): ContactBrandMatch {
        val wanted = normalizeLine(lineName) ?: return ContactBrandMatch.NotFound
        val matched = contacts.filter { normalizeLine(it.lineName) == wanted }
        return resolveBrands(matched, liveBrandIds)
    }

    fun matchEmail(contacts: List<Contact>, email: String, liveBrandIds: Set<String>): ContactBrandMatch {
        val wanted = normalizeEmail(email) ?: return ContactBrandMatch.NotFound
        val matched = contacts.filter { normalizeEmail(it.email) == wanted }
        return resolveBrands(matched, liveBrandIds)
    }

    private fun resolveBrands(contacts: List<Contact>, liveBrandIds: Set<String>): ContactBrandMatch {
        val brands = contacts.asSequence()
            .flatMap { it.brandIds.asSequence() }
            .filter { it in liveBrandIds }
            .toSortedSet()
        return when (brands.size) {
            0 -> ContactBrandMatch.NotFound
            1 -> ContactBrandMatch.Single(brands.first())
            else -> ContactBrandMatch.Multiple(brands.toList())
        }
    }

    /** 只有手機與完整 Email 是存檔時的身分；公司電話（含任何分機）不算同一個人。 */
    internal fun identityKeys(phone: String?, email: String?): Set<String> {
        val keys = mutableSetOf<String>()
        normalizePhone(phone)?.let { keys += "phone:$it" }
        normalizeEmail(email)?.let { keys += "email:$it" }
        return keys
    }
}
