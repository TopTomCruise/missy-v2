package com.toptomcruise.missy.v2.data.platform

import com.toptomcruise.missy.v2.data.reminder.ReminderAlarms

/**
 * 這支手機上跟帳號有關的系統表面：通知列與鬧鐘。資料庫才是真相，這裡只知道「現在是誰的」。
 *
 * 只有目前帳號那一組能動它：判斷與貼出在同一個鎖內完成，檢查完到貼出之間換了帳號，
 * 也不會留下前一個人的通知。切換時先全部收掉，接著由新的一組從自己的資料庫重算；
 * 重算幾次結果一樣（同一組 tag 只換不疊，已響過的紀錄不會再響）。
 */
class DeviceSurfaces(
    private val drafts: DraftNotifier,
    private val reminders: ReminderNotifier,
    private val alarms: ReminderAlarms,
) {
    private var current: String? = null
    private var switched = false

    /** 換到這個帳號（null＝沒人）：先收掉全部，連上一次執行留下的也算。 */
    @Synchronized
    fun switchTo(workspaceId: String?) {
        if (switched && current == workspaceId) return
        switched = true
        current = workspaceId
        drafts.cancel()
        // 兩個通知頻道一起收；錄音中不能換帳號，前景的錄音通知不會被誤收。
        reminders.cancelAll()
        alarms.cancel()
    }

    /** 只有目前帳號那一組能做；不是它就不動任何系統狀態（回 false）。 */
    @Synchronized
    fun onlyFor(workspaceId: String, block: () -> Unit): Boolean {
        if (current != workspaceId) return false
        block()
        return true
    }
}
