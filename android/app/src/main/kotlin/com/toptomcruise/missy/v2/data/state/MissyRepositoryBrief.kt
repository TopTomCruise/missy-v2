package com.toptomcruise.missy.v2.data.state

import com.toptomcruise.missy.v2.data.brief.HomeBriefUi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** 首頁「今天先追」這一輪要畫的內容；本機那一份舊了就在背景跟雲端對一次，對到了首頁自己重畫。 */
internal fun MissyRepository.homeBrief(scope: CoroutineScope, online: Boolean): HomeBriefUi {
    val brief = deals?.brief ?: return HomeBriefUi()
    // 先算畫面：手機上看到某張卡的事情變了，算的時候就會要求重讀。
    val ui = brief.snapshot { todoId -> vault.todo(todoId)?.let(editor::displayTodo) }
    if (online && brief.stale()) scope.launch(Dispatchers.IO) { brief.refresh() }
    return ui
}
