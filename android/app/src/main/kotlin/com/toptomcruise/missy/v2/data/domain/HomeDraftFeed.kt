package com.toptomcruise.missy.v2.data.domain

import com.toptomcruise.missy.v2.Letter
import com.toptomcruise.missy.v2.LetterChannel
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId

/**
 * 首頁的一份草稿投影。`handled` 不從 draft.state 讀：看過（read）、沒有未答待查、
 * 沒有還沒決定的待辦，就即時推導成處理完，與 DRAFT_STATE_HANDLED 的註解一致。
 */
data class HomeDraft(
    val draftId: String,
    val recordingId: String,
    val startedAtMs: Long,
    val conclusion: String,
    val pendingOpen: Int,
    val todoOpen: Int,
    val letterCount: Int,
    val read: Boolean,
    /** `draft_snooze:<id>` 存在本機設定的喚回時間；null 代表沒稍後。 */
    val snoozedUntilMs: Long?,
)

/** 首頁清單：處理中、稍後、今天收據、更早收據；任何一份草稿只會落在其中一格。 */
data class HomeDraftBuckets(
    val active: List<HomeDraft>,
    val snoozed: List<HomeDraft>,
    val handledToday: List<HomeDraft>,
    val handledEarlier: List<HomeDraft>,
) {
    val allDraftIds: List<String> =
        (active + snoozed + handledToday + handledEarlier).map { it.draftId }
}

/** 首頁錄音槽只有這幾種；載入完成且沒在錄音時，一定有一個能開始錄音的入口。 */
enum class HomeRecordingSlot { Loading, SignedOut, MicrophoneDenied, Recording, Interrupted, Start }

object HomeRecordingRules {
    fun slot(
        loaded: Boolean = true,
        signedIn: Boolean,
        microphoneDenied: Boolean,
        recording: Boolean,
        interrupted: Boolean,
    ): HomeRecordingSlot = when {
        !loaded -> HomeRecordingSlot.Loading
        !signedIn -> HomeRecordingSlot.SignedOut
        microphoneDenied -> HomeRecordingSlot.MicrophoneDenied
        recording -> HomeRecordingSlot.Recording
        interrupted -> HomeRecordingSlot.Interrupted
        else -> HomeRecordingSlot.Start
    }

    fun canStart(slot: HomeRecordingSlot): Boolean = slot == HomeRecordingSlot.Start
}

object HomeDraftRules {
    /** 首頁卡、收據與逐項處理共用的件數：只看未答待查、還沒決定的待辦與 email 信稿。 */
    fun actionableItemCount(pendingOpen: Int, todoOpen: Int, emailLetterCount: Int): Int =
        pendingOpen + todoOpen + emailLetterCount

    /**
     * 真正要寄出的信稿只有 email；LINE 是複製貼上，留在信稿分頁，
     * 不算「N 封信稿」也不進逐項處理，更不會永遠卡在未寄。
     */
    fun isEmail(channel: LetterChannel): Boolean = channel == LetterChannel.LETTER_CHANNEL_EMAIL

    fun emailLetterCount(letters: List<Letter>): Int = letters.count { isEmail(it.channel) }

    /** 處理完＝看過、沒有未答的待查、沒有還沒決定的待辦。信稿不擋處理完。 */
    fun handled(read: Boolean, pendingOpen: Int, todoOpen: Int): Boolean =
        read && pendingOpen == 0 && todoOpen == 0

    fun handled(draft: HomeDraft): Boolean =
        handled(draft.read, draft.pendingOpen, draft.todoOpen)

    /** 到期的稍後就回到待處理；還沒到期才留在稍後那一列。 */
    fun isSnoozed(draft: HomeDraft, nowMs: Long): Boolean =
        !handled(draft) && draft.snoozedUntilMs != null && draft.snoozedUntilMs > nowMs

    fun buckets(drafts: List<HomeDraft>, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): HomeDraftBuckets {
        val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        val sorted = drafts.sortedWith(compareByDescending<HomeDraft> { it.startedAtMs }.thenByDescending { it.draftId })
        val handled = sorted.filter(::handled)
        return HomeDraftBuckets(
            active = sorted.filter { !handled(it) && !isSnoozed(it, nowMs) },
            snoozed = sorted.filter { isSnoozed(it, nowMs) },
            handledToday = handled.filter { Instant.ofEpochMilli(it.startedAtMs).atZone(zone).toLocalDate() == today },
            handledEarlier = handled.filter { Instant.ofEpochMilli(it.startedAtMs).atZone(zone).toLocalDate() != today },
        )
    }

    /** 17:00 前按就今天 17:00 回來；17:00 之後按就隔天 09:00。 */
    fun snoozeUntilMs(nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): Long {
        val now = Instant.ofEpochMilli(nowMs).atZone(zone)
        val todayAt17 = now.toLocalDate().atTime(LocalTime.of(17, 0)).atZone(zone).toInstant().toEpochMilli()
        return if (nowMs < todayAt17) {
            todayAt17
        } else {
            now.toLocalDate().plusDays(1).atTime(LocalTime.of(9, 0)).atZone(zone).toInstant().toEpochMilli()
        }
    }

    fun snoozeKey(draftId: String): String = "draft_snooze:$draftId"

    fun wakeAtMs(settings: Map<String, String>, draftId: String): Long? =
        settings[snoozeKey(draftId)]?.toLongOrNull()
}
