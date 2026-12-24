package com.toptomcruise.missy.v2.data.draft

import com.toptomcruise.missy.v2.PendingAnswerKind
import com.toptomcruise.missy.v2.PendingQuestion
import com.toptomcruise.missy.v2.PendingStatus
import com.toptomcruise.missy.v2.data.net.ProtoJson

/**
 * 待查卡：問題（含狀態、版號）與使用者打的字綁成一張，畫面、佇列快照、補拉都整張換。
 * 契約不改：答案仍存本機 local_answer 欄；佇列 preimage 用 {"question":…,"answer":"…"}。
 */
data class PendingCard(val question: PendingQuestion, val answer: String) {
    val pendingId: String get() = question.pendingId
    val status: PendingStatus get() = question.status
    val revision: Long get() = question.revision

    fun withStatus(status: PendingStatus): PendingCard =
        copy(question = question.toBuilder().setStatus(status).build())

    fun withAnswer(answer: String): PendingCard = copy(answer = answer)

    /** 答好：記下是確認還是打字（票 #412），畫面才分得出「已確認」與「你補的」。 */
    fun answeredBy(kind: PendingAnswerKind, answer: String): PendingCard = copy(
        question = question.toBuilder().setStatus(PendingStatus.PENDING_STATUS_ANSWERED).setAnsweredWith(kind).build(),
        answer = answer,
    )

    fun withRevision(revision: Long): PendingCard =
        copy(question = question.toBuilder().setRevision(revision).build())

    fun preImageJson(): String = "{\"question\":${ProtoJson.write(question)},\"answer\":${quote(answer)}}"

    companion object {
        private const val PREFIX = "{\"question\":"
        private const val SEPARATOR = ",\"answer\":\""

        /** 舊格式（直接是 PendingQuestion）回 null 的答案，呼叫端照「只有 answerFromFact 能換卡」補。 */
        fun fromPreImage(json: String): Pair<PendingQuestion, String?>? {
            val text = json.trim()
            if (!text.startsWith(PREFIX) || !text.endsWith("\"}")) {
                return parseQuestion(json)?.let { it to null }
            }
            val end = text.lastIndexOf(SEPARATOR)
            if (end <= PREFIX.length) return parseQuestion(json)?.let { it to null }
            val question = parseQuestion(text.substring(PREFIX.length, end)) ?: return null
            return question to unquote(text.substring(end + SEPARATOR.length, text.length - 2))
        }

        fun questionOf(json: String): PendingQuestion? = fromPreImage(json)?.first

        private fun parseQuestion(json: String): PendingQuestion? =
            runCatching { PendingQuestion.newBuilder().also { ProtoJson.parseInto(json, it) }.build() }.getOrNull()

        private fun quote(value: String): String = buildString {
            append('"')
            for (c in value) when {
                c == '"' -> append("\\\"")
                c == '\\' -> append("\\\\")
                c == '\n' -> append("\\n")
                c == '\r' -> append("\\r")
                c == '\t' -> append("\\t")
                c < ' ' -> append("\\u").append(c.code.toString(16).padStart(4, '0'))
                else -> append(c)
            }
            append('"')
        }

        private fun unquote(raw: String): String = buildString {
            var i = 0
            while (i < raw.length) {
                val c = raw[i]
                if (c != '\\' || i + 1 >= raw.length) {
                    append(c)
                    i += 1
                    continue
                }
                when (val next = raw[i + 1]) {
                    '"', '\\', '/' -> append(next)
                    'n' -> append('\n')
                    'r' -> append('\r')
                    't' -> append('\t')
                    'b' -> append('\b')
                    'f' -> append('\u000C')
                    'u' -> {
                        val hex = raw.substring(i + 2, minOf(i + 6, raw.length))
                        val code = hex.toIntOrNull(16)
                        if (code != null && hex.length == 4) {
                            append(code.toChar())
                            i += 6
                            continue
                        }
                        append(next)
                    }
                    else -> append(next)
                }
                i += 2
            }
        }
    }
}

/** 「更新狀況」按完成答的待查算你確認的（答案是 Missy 整理的）；別台先答好的不改它的記錄。 */
internal fun PendingQuestion.Builder.confirmedByUpdate(applied: Boolean): PendingQuestion.Builder =
    if (applied) setAnsweredWith(PendingAnswerKind.PENDING_ANSWER_KIND_CONFIRM) else this
