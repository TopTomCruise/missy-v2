package com.toptomcruise.missy.v2.ocr

/**
 * Pure Kotlin parser for OCR lines. It only proposes candidates; the caller must let the user edit
 * every field. Missing email/phone/website stays null instead of being inferred from another field.
 */
internal object CardFieldParser {
    private val nameLabels = listOf("姓名", "名字", "name")
    private val titleLabels = listOf("職稱", "職位", "title", "position")
    private val companyLabels = listOf("公司名稱", "公司", "company", "organization", "org")
    private val emailLabels = listOf("電子郵件", "電子信箱", "e-mail", "email", "信箱")
    private val phoneLabels = listOf("電話號碼", "電話", "手機", "行動電話", "tel", "phone", "mobile", "cell", "fax")
    private val mobileLabels = listOf("手機", "行動電話", "mobile", "cell")
    private val landlineLabels = listOf("電話", "電話號碼", "tel", "phone")
    private val faxLabels = listOf("傳真", "fax")
    private val extensionRegex = Regex("(?i)(?:分機|ext(?:ension)?\\.?|轉|#)\\s*[:：]?\\s*(\\d+)")
    private val websiteLabels = listOf("網站", "網址", "website", "web", "url")
    private val addressLabels = listOf("地址", "住址", "address")
    private val lineLabels = listOf("LINE 名稱", "LINE名稱", "LINE ID", "line name", "line id", "LINE")
    private val taxIdRegex = Regex("(?i)(?:統一編號|營利事業統一編號|統編|tax\\s*id|ban)\\s*[:：]?\\s*(\\d{8})(?!\\d)")

    private val emailRegex = Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}")
    private val websiteRegex = Regex("(?i)(?:https?://)?(?:www\\.)?[A-Za-z0-9-]+(?:\\.[A-Za-z0-9-]+)+")
    private val phoneRegex = Regex("(?<!\\d)(\\+?\\d[\\d\\s().-]{5,}\\d)(?!\\d)")
    private val dateRegex = Regex("\\d{4}[-/.]\\d{1,2}[-/.]\\d{1,2}")
    private val standaloneChineseNameRegex = Regex("[\\u4e00-\\u9fff]{2,4}")
    private val bilingualNameRegex = Regex(
        "([\\u4e00-\\u9fff]{2,4})\\s+[A-Za-z][A-Za-z.'-]*(?:\\s+[A-Za-z][A-Za-z.'-]*){1,3}",
    )
    private val englishNameRegex = Regex("[A-Za-z][A-Za-z.'-]*(?:\\s+[A-Za-z][A-Za-z.'-]*){1,3}")

    private val companyKeywords = listOf("公司", "科技", "股份", "有限", "集團", "inc", "ltd", "corp", "llc", "co.")
    private val titleKeywords = listOf("經理", "總監", "董事", "執行長", "副總", "業務", "sales", "manager", "director", "ceo", "cto", "founder", "engineer", "顧問")
    private val addressKeywords = listOf("地址", "address", "市", "區", "路", "街", "號", "樓")

    fun parse(lines: List<CardOcrLine>): CardOcrFields {
        val (phone, mobile) = findPhone(lines)
        return CardOcrFields(
            name = findName(lines),
            title = findLabeledOrKeyword(lines, titleLabels, titleKeywords),
            company = findCompany(lines),
            email = findEmail(lines),
            phone = phone,
            mobile = mobile,
            extension = findExtension(lines),
            lineName = findLabeledOrKeyword(lines, lineLabels, emptyList()),
            taxId = findTaxId(lines),
            website = findWebsite(lines),
            address = findAddress(lines),
        )
    }

    private fun findEmail(lines: List<CardOcrLine>): CardOcrField? {
        for (line in lines) {
            val value = emailRegex.find(line.text)?.value
                ?.trim()
                ?.trim('.', ',', ';', ':', '，', '。', '；', '：', ')', '（')
                ?: continue
            if (value.contains('@')) return CardOcrField(value, line.confidence)
        }
        return null
    }

    /**
     * Returns (non-mobile, mobile) candidates in deterministic first-match order. A number takes the
     * label that precedes it in the same segment: a fax-labelled number is not a company phone, and a
     * number with no label keeps the previous shape-only heuristic.
     */
    private fun findPhone(lines: List<CardOcrLine>): Pair<CardOcrField?, CardOcrField?> {
        var landline: CardOcrField? = null
        var mobile: CardOcrField? = null
        for (line in lines) {
            if (line.text.contains('@')) continue
            for (segment in line.text.split('/', '|', '、', ';', '；')) {
                for (match in phoneRegex.findAll(segment)) {
                    val label = labelBefore(segment, match.range.first)
                    if (label == PhoneLabel.FAX) continue
                    val raw = cleanPhone(match.value)
                    val digits = raw.filter(Char::isDigit)
                    if (digits.length !in 8..15) continue
                    if (dateRegex.matches(raw)) continue
                    if (label == null && !raw.contains('+') && raw.none { it in " -()." }) continue
                    val isMobile = label == PhoneLabel.MOBILE ||
                        (label == null && digits.length == 10 && digits.startsWith("09"))
                    if (isMobile && mobile == null) mobile = CardOcrField(raw, line.confidence)
                    if (!isMobile && landline == null) landline = CardOcrField(raw, line.confidence)
                }
            }
        }
        return landline to mobile
    }

    private enum class PhoneLabel { MOBILE, LANDLINE, FAX }

    /**
     * The nearest label before [index] in [segment]; null when the number carries no label. Labels
     * rank by where they end, then by length, so a longer label that contains a shorter one of a
     * different kind (行動電話 vs 電話) still decides the field.
     */
    private fun labelBefore(segment: String, index: Int): PhoneLabel? {
        val before = segment.substring(0, index).lowercase()
        var bestEnd = -1
        var bestLength = -1
        var best: PhoneLabel? = null
        for ((labels, kind) in listOf(
            mobileLabels to PhoneLabel.MOBILE,
            landlineLabels to PhoneLabel.LANDLINE,
            faxLabels to PhoneLabel.FAX,
        )) {
            for (label in labels) {
                val at = before.lastIndexOf(label)
                if (at < 0) continue
                val end = at + label.length
                if (end > bestEnd || (end == bestEnd && label.length > bestLength)) {
                    bestEnd = end
                    bestLength = label.length
                    best = kind
                }
            }
        }
        return best
    }

    /** Only an explicit marker yields an extension; the digits are never inferred from a number's tail. */
    private fun findExtension(lines: List<CardOcrLine>): CardOcrField? {
        for (line in lines) {
            val value = extensionRegex.find(line.text)?.groupValues?.get(1)?.trim() ?: continue
            if (value.isNotEmpty()) return CardOcrField(value, line.confidence)
        }
        return null
    }

    private fun findTaxId(lines: List<CardOcrLine>): CardOcrField? {
        for (line in lines) {
            val value = taxIdRegex.find(line.text)?.groupValues?.get(1) ?: continue
            return CardOcrField(value, line.confidence)
        }
        return null
    }

    private fun findWebsite(lines: List<CardOcrLine>): CardOcrField? {
        for (line in lines) {
            if (line.text.contains('@')) continue
            val value = websiteRegex.find(line.text)?.value
                ?.trim()
                ?.trim('.', ',', ';', ':', '，', '。', '；', '：', ')', '（')
                ?: continue
            if (value.contains('.')) return CardOcrField(value, line.confidence)
        }
        return null
    }

    private fun findName(lines: List<CardOcrLine>): CardOcrField? {
        for (line in lines) {
            val value = labeledValue(line.text, nameLabels) ?: continue
            return CardOcrField(value, line.confidence)
        }
        var englishFallback: CardOcrField? = null
        for (line in lines) {
            val text = line.text.trim()
            if (text.isEmpty() || text.contains('@') || isCompanyLine(text) || isTitleLine(text) || isAddressLine(text)) continue
            val chinese = standaloneOrBilingualName(text)
            if (chinese != null) return CardOcrField(chinese, line.confidence)
            if (englishFallback == null && englishNameRegex.matchEntire(text) != null) {
                englishFallback = CardOcrField(text, line.confidence)
            }
        }
        return englishFallback
    }

    /** Accepts a whole short Chinese name or a Chinese name followed by an English name. */
    private fun standaloneOrBilingualName(text: String): String? {
        standaloneChineseNameRegex.matchEntire(text)?.let { return it.value }
        return bilingualNameRegex.matchEntire(text)?.groupValues?.get(1)
    }

    private fun findCompany(lines: List<CardOcrLine>): CardOcrField? {
        for (line in lines) {
            val value = labeledValue(line.text, companyLabels) ?: continue
            return CardOcrField(value, line.confidence)
        }
        for (line in lines) {
            if (isAddressLine(line.text) || line.text.contains('@') || isTitleLine(line.text)) continue
            if (containsAny(line.text.lowercase(), companyKeywords)) {
                return CardOcrField(clean(line.text), line.confidence)
            }
        }
        return null
    }

    private fun findAddress(lines: List<CardOcrLine>): CardOcrField? {
        for (line in lines) {
            val value = labeledValue(line.text, addressLabels) ?: continue
            return CardOcrField(value, line.confidence)
        }
        for (line in lines) {
            if (line.text.contains('@') || isCompanyLine(line.text)) continue
            if (containsAny(line.text.lowercase(), addressKeywords)) {
                return CardOcrField(clean(line.text), line.confidence)
            }
        }
        return null
    }

    private fun findLabeledOrKeyword(
        lines: List<CardOcrLine>,
        labels: List<String>,
        keywords: List<String>,
    ): CardOcrField? {
        for (line in lines) {
            val value = labeledValue(line.text, labels) ?: continue
            return CardOcrField(value, line.confidence)
        }
        for (line in lines) {
            if (line.text.contains('@')) continue
            if (containsAny(line.text.lowercase(), keywords)) {
                return CardOcrField(clean(line.text), line.confidence)
            }
        }
        return null
    }

    private fun labeledValue(text: String, labels: List<String>): String? {
        val pattern = labels.sortedByDescending { it.length }.joinToString("|") { Regex.escape(it) }
        val match = Regex("^\\s*(?:$pattern)\\s*[:：]?\\s*(.+?)\\s*$", RegexOption.IGNORE_CASE).find(text)
            ?: return null
        val value = clean(match.groupValues[1])
        return value.ifBlank { null }
    }

    private fun isCompanyLine(text: String): Boolean = containsAny(text.lowercase(), companyKeywords)
    private fun isTitleLine(text: String): Boolean = containsAny(text.lowercase(), titleKeywords)
    private fun isAddressLine(text: String): Boolean = containsAny(text.lowercase(), addressKeywords)

    private fun containsAny(text: String, values: List<String>): Boolean =
        values.any { text.contains(it) }

    private fun clean(value: String): String =
        value.trim().trim('：', ':', '-', '–', '|').trim()

    private fun cleanPhone(value: String): String =
        value.trim().trim('.', ',', ';', ':', '，', '。', '；', '：', '(', ')', '（', '）').trim()
}
