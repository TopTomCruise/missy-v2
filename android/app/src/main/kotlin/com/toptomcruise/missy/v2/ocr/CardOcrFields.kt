package com.toptomcruise.missy.v2.ocr

/** One recognized line, in reading order. The text is a candidate, never a confirmed CRM value. */
data class CardOcrLine(
    val text: String,
    val confidence: Float,
)

/** A field the UI may prefill; [confidence] comes from the OCR line that supplied the value. */
data class CardOcrField(
    val value: String,
    val confidence: Float,
)

/**
 * Candidate contact fields parsed from OCR lines. A missing field is null; no email or phone is
 * invented from a company name or domain.
 */
data class CardOcrFields(
    val name: CardOcrField? = null,
    val title: CardOcrField? = null,
    val company: CardOcrField? = null,
    val email: CardOcrField? = null,
    val phone: CardOcrField? = null,
    val mobile: CardOcrField? = null,
    /** Explicitly marked extension (分機/ext/轉/#), a candidate string: leading zeros are kept. */
    val extension: CardOcrField? = null,
    val lineName: CardOcrField? = null,
    val taxId: CardOcrField? = null,
    val website: CardOcrField? = null,
    val address: CardOcrField? = null,
)

data class CardOcrResult(
    val lines: List<CardOcrLine>,
    val fields: CardOcrFields,
    val elapsedMs: Long,
    val engineLoadMs: Long,
)

enum class CardOcrErrorCode {
    IMAGE_UNREADABLE,
    MODEL_UNAVAILABLE,
    INFERENCE_FAILED,
}

class CardOcrException(
    val code: CardOcrErrorCode,
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)
