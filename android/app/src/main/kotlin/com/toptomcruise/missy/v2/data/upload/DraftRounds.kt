package com.toptomcruise.missy.v2.data.upload

import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.time.Clock

/**
 * 一場錄音的草稿整理：雲端回了幾次「整理失敗」、什麼時候開始整理（票 #402）。
 * 記在這個帳號的 Vault，App 關掉再開接得回來。
 */
internal class DraftRounds(private val vault: Vault, private val clock: Clock) {
    /** 開始時間只在第一輪寫下；自動重試不重新起算。 */
    fun begin(recordingId: String) {
        if (vault.setting(startedKey(recordingId)) == null) {
            vault.setSetting(startedKey(recordingId), clock.nowMs().toString())
        }
    }

    /** 記一次雲端回覆的失敗；回傳自動重試是不是用完了。 */
    fun countFailure(recordingId: String): Boolean {
        vault.setSetting(countKey(recordingId), (count(recordingId) + 1).toString())
        return exhausted(recordingId)
    }

    fun exhausted(recordingId: String): Boolean = count(recordingId) >= MAX_ROUNDS

    /** 「比平常久一點」：開始整理超過三分鐘。 */
    fun slow(recordingId: String): Boolean =
        vault.setting(startedKey(recordingId))?.toLongOrNull()?.let { clock.nowMs() - it > SLOW_AFTER_MS } == true

    /** 停下來一陣子之後（額度用完）重新計時，次數照舊。 */
    fun restartClock(recordingId: String) {
        vault.clearSetting(startedKey(recordingId))
    }

    /** 整理成功或按「再試一次」：從頭算。 */
    fun reset(recordingId: String) {
        vault.clearSetting(countKey(recordingId))
        restartClock(recordingId)
    }

    private fun count(recordingId: String): Int = vault.setting(countKey(recordingId))?.toIntOrNull() ?: 0

    private fun countKey(recordingId: String) = "draft_rounds:$recordingId"

    private fun startedKey(recordingId: String) = "draft_started:$recordingId"

    private companion object {
        const val MAX_ROUNDS = 3
        const val SLOW_AFTER_MS = 3 * 60_000L
    }
}
