package com.toptomcruise.missy.v2.data.state

import com.toptomcruise.missy.v2.data.brandimport.ImportOpportunityCardUi
import com.toptomcruise.missy.v2.data.brief.HomeBriefUi
import com.toptomcruise.missy.v2.data.calendar.CalendarStore
import com.toptomcruise.missy.v2.data.calendar.meetingEndsAt
import com.toptomcruise.missy.v2.data.reminder.MorningBriefSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** 首頁「今天先追」這一輪要畫的內容；本機那一份舊了就在背景跟雲端對一次，對到了首頁自己重畫。 */
internal fun MissyRepository.homeBrief(scope: CoroutineScope, online: Boolean): HomeBriefUi {
    val brief = deals?.brief ?: return HomeBriefUi()
    // 先算畫面：手機上看到某張卡的事情變了，算的時候就會要求重讀。
    val ui = briefNow()
    if (online && brief.stale()) scope.launch(Dispatchers.IO) { brief.refresh() }
    return ui
}

/** 票 #444：首頁的「近期有機會」建議；已在今天先追的品牌不重複列。 */
internal fun MissyRepository.homeOpportunities(
    scope: CoroutineScope,
    online: Boolean,
    briefBrandIds: Set<String>,
): List<ImportOpportunityCardUi> {
    val opportunities = deals?.opportunities ?: return emptyList()
    if (online && opportunities.stale()) scope.launch(Dispatchers.IO) { opportunities.refresh() }
    return opportunities.snapshot(briefBrandIds)
}

private fun MissyRepository.briefNow(): HomeBriefUi =
    deals?.brief?.snapshot { todoId -> vault.todo(todoId)?.let(editor::displayTodo) } ?: HomeBriefUi()

/** 早上那一則看的「今天先追」：跟首頁同一份（票 #432）。 */
internal fun MissyRepository.morningBriefSource(): MorningBriefSource? {
    val brief = deals?.brief ?: return null
    return object : MorningBriefSource {
        override fun available() = brief.available()

        override fun fetchedSince(atMs: Long) = brief.answeredSince(atMs)

        override fun snapshot() = briefNow()
    }
}

internal suspend fun MissyRepository.refreshBriefSince(sinceMs: Long) {
    deals?.brief?.refreshSince(sinceMs)
}

/** 使用者勾選的行事曆上，現在開著的會到幾點；沒權限或讀不到＝當成沒在開會。 */
internal fun MissyRepository.meetingEndsAt(nowMs: Long): Long? = runCatching {
    if (!calendarPermission()) return null
    meetingEndsAt(calendarSource, CalendarStore(vault).load().selected.keys, nowMs)
}.getOrNull()
