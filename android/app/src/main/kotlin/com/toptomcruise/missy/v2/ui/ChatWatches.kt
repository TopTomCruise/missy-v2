package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.ChatWatchCreate
import com.toptomcruise.missy.v2.CreateWatchRequest
import com.toptomcruise.missy.v2.data.chat.ChatCard
import com.toptomcruise.missy.v2.data.chat.ChatEntry
import com.toptomcruise.missy.v2.data.chat.ChatKind
import com.toptomcruise.missy.v2.data.chat.ChatState
import com.toptomcruise.missy.v2.data.state.MissyRepository

/** 票 #434：對話裡建立與復原「幫我盯著」，走與商機頁同一個 [WatchController]。 */
internal object ChatWatches {
    suspend fun create(data: MissyRepository, watches: WatchController, userId: String, index: Int, wc: ChatWatchCreate, nowMs: Long) {
        val brandId = if (wc.hasBrandId()) wc.brandId else data.chat.log.entry("$userId:${wc.brandActionIndex}")?.card?.id.orEmpty()
        val slot = "$userId:$index"
        if (brandId.isBlank()) {
            data.chat.log.add(ChatEntry(slot, ChatKind.MISSY, "還沒有這家品牌，沒辦法開始盯。", ChatState.WATCH_FAILED, createdAtMs = nowMs))
            return
        }
        val req = CreateWatchRequest.newBuilder()
            .setClientMutationId("cm_watch_${userId}_$index")
            .setBrandId(brandId)
            .setDealId(wc.dealId)
            .setKind(wc.kind)
            .setQuietDays(wc.quietDays)
            .setTargetDate(wc.targetDate)
            .setTimeOfDay(wc.timeOfDay)
            .setContactLabel(wc.contactLabel)
            .setReminderText(wc.reminderText)
            .setExpiresOn(wc.expiresOn)
            .setFallbackFromMail(wc.fallbackFromMail)
            .setMovedToMorning(wc.movedToMorning)
            .build()
        watches.create(req)
            .onSuccess { res ->
                val msg = res.note.ifBlank { if (res.merged) "更新成你剛說的條件了。" else "好，開始盯了。" }
                data.chat.log.add(
                    ChatEntry(slot, ChatKind.CARD, msg, ChatState.WATCH_CREATED, ChatCard(ChatCard.WATCH, res.watch.watchId), createdAtMs = nowMs),
                )
            }
            .onFailure { err ->
                data.chat.log.add(
                    ChatEntry(slot, ChatKind.MISSY, err.message ?: "開始盯失敗，請稍後再試。", ChatState.WATCH_FAILED, createdAtMs = nowMs),
                )
            }
    }

    suspend fun undo(data: MissyRepository, watches: WatchController, entry: ChatEntry, watchId: String): String? {
        var failure: String? = null
        watches.undoCreate(watchId)
            .onSuccess { data.chat.log.update(entry.copy(state = ChatState.WATCH_UNDONE)) }
            .onFailure { failure = it.message ?: "復原失敗，請稍後再試" }
        return failure
    }
}
