package com.toptomcruise.missy.v2.data.handoff

import java.io.File
import java.security.MessageDigest

/**
 * 交接音檔的落地位置（票 #181）：`recordings/<帳號>/<場次>/`。
 *
 * 帳號一定要在路徑裡：兩個帳號共用同一個 filesDir，若只用場次識別，
 * 換帳號後重送的同一份交接會寫進、甚至刪掉另一個帳號的檔案。
 * 帳號字串只用安全字元，避免被拿去跳目錄；不合法時用雜湊代替。
 */
object CallHandoffFiles {
    private const val RECORDINGS = "recordings"

    fun accountToken(workspaceId: String): String {
        val safe = workspaceId.filter { it.isLetterOrDigit() || it == '-' || it == '_' || it == '.' }
        if (safe.isNotEmpty() && safe == workspaceId) return safe
        val digest = MessageDigest.getInstance("SHA-256").digest(workspaceId.toByteArray())
        return "ws_" + digest.joinToString("") { "%02x".format(it) }.take(16)
    }

    fun directory(filesDir: File, workspaceId: String, recordingId: String): File =
        File(File(File(filesDir, RECORDINGS), accountToken(workspaceId)), recordingId)
}
