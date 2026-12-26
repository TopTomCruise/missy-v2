package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.ChatWatchCreate
import com.toptomcruise.missy.v2.CreateWatchRequest
import com.toptomcruise.missy.v2.UpdateWatchRequest
import com.toptomcruise.missy.v2.WatchKind
import com.toptomcruise.missy.v2.data.chat.ChatCard
import com.toptomcruise.missy.v2.data.chat.ChatEntry
import com.toptomcruise.missy.v2.data.chat.ChatKind
import com.toptomcruise.missy.v2.data.chat.ChatState
import com.toptomcruise.missy.v2.data.state.MissyRepository
import org.json.JSONObject

/** 票 #434：對話裡建立與復原「幫我盯著」，走與商機頁同一個 [WatchController]。 */
internal object ChatWatches {
    data class ContactPick(val watchId: String, val contactId: String, val label: String)

    fun parsePick(raw: String): ContactPick? = runCatching {
        val json = JSONObject(raw)
        val watchId = json.optString("watchId")
        val contactId = json.optString("contactId")
        if (watchId.isBlank() || contactId.isBlank()) null else ContactPick(watchId, contactId, json.optString("label"))
    }.getOrNull()

    suspend fun pickContact(data: MissyRepository, watches: WatchController, slot: String, pick: ContactPick, nowMs: Long) {
        val current = watches.find(pick.watchId) ?: return
        val req = UpdateWatchRequest.newBuilder()
            .setBaseRevision(current.revision)
            .setKind(WatchKind.WATCH_KIND_MAIL_REPLY)
            .setContactId(pick.contactId)
            .setContactLabel(pick.label)
            .setExpiresOn(current.expiresOn)
            .build()
        watches.update(pick.watchId, req)
            .onSuccess {
                data.chat.log.add(ChatEntry("$slot:picked", ChatKind.MISSY, "好，改盯${pick.label}了。", ChatState.DONE, createdAtMs = nowMs))
            }
            .onFailure { err ->
                data.chat.log.add(ChatEntry("$slot:picked", ChatKind.MISSY, err.message ?: "更新失敗，請稍後再試。", ChatState.WATCH_FAILED, createdAtMs = nowMs))
            }
    }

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
                if (res.contactCandidatesList.size >= 2) {
                    val choices = res.contactCandidatesList.take(ChatChoices.MAX).map { c ->
                        val label = "${c.name}回信"
                        val pending = JSONObject().put("watchId", res.watch.watchId).put("contactId", c.contactId).put("label", label).toString()
                        ChatChoice("只盯${c.name}", pending = pending)
                    }
                    data.chat.log.add(ChatEntry("$slot:ask-contact", ChatKind.MISSY, "這家有幾位都對得上，要改盯哪一位？", ChatState.ASKED, actions = ChatChoices.write(choices), createdAtMs = nowMs))
                }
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
            .onSuccess { updated ->
                if (updated.state == com.toptomcruise.missy.v2.WatchState.WATCH_STATE_UNDONE) {
                    data.chat.log.update(entry.copy(state = ChatState.WATCH_UNDONE))
                } else {
                    data.chat.log.update(entry.copy(text = "已退回上一步。", state = ChatState.WATCH_CREATED))
                }
            }
            .onFailure { failure = it.message ?: "復原失敗，請稍後再試" }
        return failure
    }
}
