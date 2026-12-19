package com.toptomcruise.missy.v2.data.handoff

/**
 * 廣播進來的那一份 payload 要先做什麼（票 #181）：收下、記下超限、或只是壞掉。
 * 接收器只負責取帳號與真的呼叫，這個判斷本身不碰 Android，才有單元測試。
 */
object HandoffIntake {
    sealed interface Step {
        data class Accept(val handoff: Handoff) : Step

        /** 第二十五段：不是一般壞 payload，要在 Store 留下 TOO_MANY_SEGMENTS 的永久收據。 */
        data class Oversized(val handoffId: String) : Step

        data class Bad(val handoffId: String?) : Step
    }

    fun of(payload: String?): Step = when (val parsed = HandoffProtocol.parse(payload)) {
        is HandoffProtocol.Parsed.Ok -> Step.Accept(parsed.value)
        is HandoffProtocol.Parsed.Invalid -> {
            val handoffId = HandoffProtocol.handoffId(payload)
            if (parsed.reason == REASON_TOO_MANY_SEGMENTS && handoffId != null) {
                Step.Oversized(handoffId)
            } else {
                Step.Bad(handoffId)
            }
        }
    }

    const val REASON_TOO_MANY_SEGMENTS = "tooManySegments"
}
