package com.toptomcruise.missy.v2.data.domain

/**
 * 本機保留期限（ARCHITECTURE 2）：原音 7 天、逐字稿 30 天，由 WorkManager 每日清理。
 * 到期時間在錄音停止時算好並寫進資料庫，之後改常數也不會讓舊場次提前或延後被清。
 */
object Retention {
    const val AUDIO_MS = 7L * 24 * 60 * 60 * 1000
    const val TRANSCRIPT_MS = 30L * 24 * 60 * 60 * 1000

    fun audioExpiresAt(startedAtMs: Long): Long = startedAtMs + AUDIO_MS

    fun transcriptExpiresAt(startedAtMs: Long): Long = startedAtMs + TRANSCRIPT_MS

    /** 到期那一刻就清；「保留到 12月18日」當天仍看得到，隔天零點前後以毫秒判定。 */
    fun isExpired(expiresAtMs: Long, nowMs: Long): Boolean = nowMs >= expiresAtMs
}
