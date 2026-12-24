package com.toptomcruise.missy.v2.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import com.toptomcruise.missy.v2.TodoActionKind
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.brief.BriefActionKind
import com.toptomcruise.missy.v2.data.brief.BriefCardUi
import com.toptomcruise.missy.v2.data.state.MissyRepository
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissyRadii
import com.toptomcruise.missy.v2.designsystem.MissySpacing
import com.toptomcruise.missy.v2.designsystem.MissyType
import com.toptomcruise.missy.v2.designsystem.SmallPillButton
import com.toptomcruise.missy.v2.designsystem.numberWithUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** 首頁「今天先追」一張卡要畫的東西。[sync] 只有本來就是待辦的卡才有（完成、移除沒送出時重試）。 */
data class BriefCardView(val card: BriefCardUi, val sync: MutationSyncView? = null)

/** 右滑加入、左滑明天再提、移除；完成、加入既有待辦、移除既有待辦照走 [T1Actions.todo]。[notify] 掛 4 秒復原。 */
internal fun MissyRepository?.startBrief(
    itemId: String,
    kind: BriefActionKind,
    notify: (message: String, clientMutationId: String, reasons: List<String>) -> Unit,
) {
    val id = this?.deals?.brief?.start(itemId, kind) ?: return
    when (kind) {
        BriefActionKind.ADD -> notify("已加入今天的待辦", id, emptyList())
        BriefActionKind.SNOOZE -> notify("明天早上再提", id, emptyList())
        BriefActionKind.REMOVE -> notify("移除了", id, TODO_REMOVAL_REASON_LABELS)
    }
}

internal fun MissyRepository?.retryBrief(clientMutationId: String, scope: CoroutineScope) {
    val brief = this?.deals?.brief ?: return
    scope.launch(Dispatchers.IO) { brief.retry(clientMutationId) }
}

private const val SNOOZE_LABEL = "明天再提"

/** 示意稿 design/morning-brief-mock：最多 3 家；沒有要追的整段不出現。 */
@Composable
internal fun HomeBriefSection(cards: List<BriefCardView>, online: Boolean, actions: T1Actions) {
    if (cards.isEmpty()) return
    HomeSection(title = "今天先追", meta = numberWithUnit(cards.size, "家"))
    cards.forEach { view ->
        key("brief:${view.card.itemId}") { BriefCard(view, online, actions) }
    }
}

@Composable
private fun BriefCard(view: BriefCardView, online: Boolean, actions: T1Actions) {
    val card = view.card
    val todo = card.todo
    val added = todo?.state == TodoState.TODO_STATE_ADDED
    val onRight = {
        when {
            todo == null -> actions.startBrief(card.itemId, BriefActionKind.ADD)
            added -> actions.todo(todo.todoId, TodoActionKind.TODO_ACTION_KIND_COMPLETE)
            else -> actions.todo(todo.todoId, TodoActionKind.TODO_ACTION_KIND_ADD)
        }
        Unit
    }
    val remove = {
        if (todo == null) {
            actions.startBrief(card.itemId, BriefActionKind.REMOVE)
        } else {
            actions.todo(todo.todoId, TodoActionKind.TODO_ACTION_KIND_REMOVE)
        }
        Unit
    }
    var offlineFlash by remember { mutableStateOf(false) }
    LaunchedEffect(offlineFlash) {
        if (offlineFlash) {
            delay(700)
            offlineFlash = false
        }
    }
    Box {
        SwipeCard(
            rightLabel = if (added) "完成" else "加入待辦",
            onRight = onRight,
            leftLabel = SNOOZE_LABEL,
            onLeft = { actions.startBrief(card.itemId, BriefActionKind.SNOOZE) },
            rightBlocked = !online,
            leftBlocked = !online,
            onGestureBlocked = { offlineFlash = true },
            corner = MissyRadii.card,
            nudge = actions.swipeNudge("brief"),
            tag = "brief-swipe:${card.itemId}",
            extraActions = if (online) listOf(CustomAccessibilityAction("移除") { remove(); true }) else emptyList(),
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(MissyRadii.card))
                    .background(MissyColors.raised)
                    .clickable(role = Role.Button, onClickLabel = "看這個商機") {
                        actions.openDealOf(card.brandId, card.dealId)
                    }
                    .swipeCardActions()
                    .testTag("brief-card:${card.itemId}")
                    .padding(MissySpacing.x16),
                verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(MissySpacing.x12)) {
                    BrandMonogram(card.brandName.take(1), 40)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(MissySpacing.x4)) {
                        Meta("${card.brandName}・${card.dealName}")
                        T1Text(card.reason, MissyType.titleRow)
                    }
                }
                T1Text(card.nextStep, MissyType.titleSection)
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    card.failedId?.let { failed ->
                        OnlineActionSyncRow(
                            sync = MutationSyncView(
                                state = MutationSyncStateUi.REJECTED,
                                clientMutationId = failed,
                                onlineAction = true,
                                retryEnabled = online,
                            ),
                            onRetry = actions::retryBrief,
                        )
                    }
                    OnlineTodoSyncRow(view.sync, actions)
                    SmallPillButton(
                        "移除",
                        onClick = remove,
                        enabled = online,
                        modifier = Modifier.testTag("brief-remove:${card.itemId}"),
                    )
                }
            }
        }
        // 沒網路時試著滑：只閃一下圖示，不加說明文字。
        AnimatedVisibility(
            visible = offlineFlash,
            modifier = Modifier.align(Alignment.TopEnd).padding(MissySpacing.x8),
            enter = fadeIn(),
            exit = fadeOut(),
        ) {
            OfflineFlashIcon()
        }
    }
}
