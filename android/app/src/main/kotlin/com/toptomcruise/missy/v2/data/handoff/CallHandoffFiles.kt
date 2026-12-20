package com.toptomcruise.missy.v2.data.handoff

import java.io.File
import java.security.MessageDigest

/**
 * 交接音檔的落地位置（票 #181）：`recordings/<帳號>/<場次>/`。
 *
 * 帳號一定要在路徑裡：兩個帳號共用同一個 filesDir，若只用場次識別，
 * 換帳號後重送的同一份交接會寫進、甚至刪掉另一個帳號的檔案。
 * 帳號字串是雲端簽發的值，V2 只把它當一段目錄名：本來就是一段可用目錄名（英數、`-`、`_`、`.`、
 * 有英數、長度在檔名上限內）時原樣沿用，既有交接檔的位置不變、保留期照樣清得到；
 * 其他（`.`、`..`、含分隔符、空字串、超長）一律換成雜湊，所以寫檔與清理不會跑到 `recordings/` 外、
 * 不會用到共同目錄，也不會因為洗掉非法字元而變成另一個帳號。雜湊前綴的 `~` 不在可用字元裡，
 * 因此雜湊出來的名字不可能等於任何一個沿用原樣（真實）的帳號。
 */
object CallHandoffFiles {
    private const val RECORDINGS = "recordings"

    /** 一段目錄名的上限：Android 的檔名上限是 255 bytes，留給 `<帳號>/<場次>/incoming` 的餘裕。 */
    private const val MAX_TOKEN_BYTES = 64

    fun accountToken(workspaceId: String): String {
        val safe = workspaceId.filter { it.isLetterOrDigit() || it == '-' || it == '_' || it == '.' }
        if (safe == workspaceId && isDirectoryName(safe)) return safe
        val digest = MessageDigest.getInstance("SHA-256").digest(workspaceId.toByteArray())
        return "ws~" + digest.joinToString("") { "%02x".format(it) }.take(32)
    }

    fun directory(filesDir: File, workspaceId: String, recordingId: String): File =
        File(File(File(filesDir, RECORDINGS), accountToken(workspaceId)), recordingId)

    /**
     * `.` 與 `..` 會被解析成路徑本身，空字串與超長值建不出目錄，都不是一段可用的目錄名。
     * 要求至少一個英數，順帶擋掉 `.`、`..`、`...`、`-` 這些看起來像、其實不是帳號的值。
     */
    private fun isDirectoryName(value: String): Boolean =
        value.toByteArray().size <= MAX_TOKEN_BYTES && value.any { it.isLetterOrDigit() }
}
