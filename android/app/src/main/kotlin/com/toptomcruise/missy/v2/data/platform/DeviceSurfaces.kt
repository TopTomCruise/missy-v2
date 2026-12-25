package com.toptomcruise.missy.v2.data.platform

import com.toptomcruise.missy.v2.data.reminder.ReminderAlarms

/**
 * 這支手機上跟帳號有關的系統表面：通知列與鬧鐘。資料庫才是真相，這裡只知道「現在是誰的」。
 *
 * 只有目前帳號那一組能動它：判斷與貼出在同一個鎖內完成，檢查完到貼出之間換了帳號，
 * 也不會留下前一個人的通知。真的換了人才收掉手機上的通知，接著由新的一組從自己的資料庫重算；
 * 重算幾次結果一樣（同一組 tag 只換不疊，已響過的紀錄不會再響）。
 */
class DeviceSurfaces(
    private val drafts: DraftNotifier,
    private val reminders: ReminderNotifier,
    private val alarms: ReminderAlarms,
    private val ownership: SurfaceOwnership,
) {
    private var current: String? = null

    /**
     * 換到這個帳號（null＝沒人）。同一個帳號重新啟動：還在的通知一則都不動（系統常在背景把 App
     * 關掉再叫起來，收掉就等於漏掉那一則），鬧鐘由呼叫端照樣重算。
     * 只有真的換了人、上一次切換做到一半（紀錄停在切換中）、或第一次啟動還沒有紀錄，才收一次。
     * 回 true＝這支手機換了主人（含第一次啟動、上次切到一半）。
     */
    @Synchronized
    fun switchTo(workspaceId: String?): Boolean {
        current = workspaceId
        if (ownership.read() == SurfaceOwnership.keyOf(workspaceId)) return false
        // 先記成切換中：收完才寫新主人，中間被殺掉下一次啟動會再收一次。
        ownership.markSwitching()
        drafts.cancel()
        // 兩個通知頻道一起收；錄音中不能換帳號，前景的錄音通知不會被誤收。
        reminders.cancelAll()
        alarms.cancel()
        alarms.cancelArmed()
        ownership.write(workspaceId)
        return true
    }

    /** 只有目前帳號那一組能做；不是它就不動任何系統狀態（回 false）。 */
    @Synchronized
    fun onlyFor(workspaceId: String, block: () -> Unit): Boolean {
        if (current != workspaceId) return false
        block()
        return true
    }

    @Synchronized
    fun isCurrent(workspaceId: String): Boolean = current == workspaceId

    /** 完成一件待辦：通知列上只講這一件（這一組、這個期限日）的那一則當下就收掉。 */
    @Synchronized
    fun cancelReminder(workspaceId: String, todoId: String, dueDate: String): Boolean =
        onlyFor(workspaceId) { reminders.cancel(todoId, dueDate) }
    fun scheduleArmed(workspaceId: String, epochMs: Long) = onlyFor(workspaceId) { alarms.scheduleArmedAt(epochMs) }
    fun cancelArmed(workspaceId: String) = onlyFor(workspaceId) { alarms.cancelArmed() }
}
