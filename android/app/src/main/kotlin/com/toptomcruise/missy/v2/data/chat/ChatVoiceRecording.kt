package com.toptomcruise.missy.v2.data.chat

import com.toptomcruise.missy.v2.data.profile.ProfileRecorder
import com.toptomcruise.missy.v2.data.recording.RecorderState
import java.io.File

/** 票 #527：在對話用說的那一段。收音沿用自我介紹的錄音器。 */
class ChatVoiceRecording private constructor(private val recorder: ProfileRecorder) {
    val file: File get() = recorder.file
    val done: Boolean get() = recorder.done
    val elapsedMs: Long get() = recorder.elapsedMs
    val levels: List<Float> get() = recorder.levels

    /** 停下來並回傳錄了多久。 */
    fun stop(): Long = recorder.stop()

    companion object {
        /** 會議或通話正在錄：麥克風不搶。 */
        fun micBusy(): Boolean = RecorderState.capturing

        /** 打不開麥克風回 null。 */
        fun start(file: File, maxMs: Long): ChatVoiceRecording? = ProfileRecorder.start(file, maxMs)?.let(::ChatVoiceRecording)
    }
}
