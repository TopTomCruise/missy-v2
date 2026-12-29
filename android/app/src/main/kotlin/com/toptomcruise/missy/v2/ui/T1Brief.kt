package com.toptomcruise.missy.v2.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.toptomcruise.missy.v2.PendingMailActionKind
import com.toptomcruise.missy.v2.PendingMailCandidate
import com.toptomcruise.missy.v2.PendingMailItem
import com.toptomcruise.missy.v2.PendingMailKind
import com.toptomcruise.missy.v2.TodoActionKind
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.brief.BriefActionKind
import com.toptomcruise.missy.v2.data.brief.BriefCardUi
import com.toptomcruise.missy.v2.data.brief.HomeBriefUi
import com.toptomcruise.missy.v2.data.state.MissyRepository
import com.toptomcruise.missy.v2.data.state.MutationSyncUi
import com.toptomcruise.missy.v2.designsystem.LocalMissyReducedMotion
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissyFoldContainer
import com.toptomcruise.missy.v2.designsystem.MissyMotion
import com.toptomcruise.missy.v2.designsystem.MissyRadii
import com.toptomcruise.missy.v2.designsystem.MissySpacing
import com.toptomcruise.missy.v2.designsystem.MissyType
import com.toptomcruise.missy.v2.designsystem.SmallPillButton
import com.toptomcruise.missy.v2.designsystem.missyMillis
import com.toptomcruise.missy.v2.designsystem.numberWithUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.LocalDate

/** 首頁「今天先追」一張卡要畫的東西。[sync] 只有本來就是待辦的卡才有（完成、移除沒送出時重試）。 */
data class BriefCardView(val card: BriefCardUi, val sync: MutationSyncView? = null)

/** 早報裡的來信區：待確認來信（兩品牌／陌生寄件人）、授權過期提醒與可選品牌清單。 */
data class MailBriefView(
    val pendingMails: List<PendingMailItem> = emptyList(),
    val gmailExpiryNotice: String = "",
    val brandChoices: List<PendingMailCandidate> = emptyList(),
    val watchNotices: List<com.toptomcruise.missy.v2.WatchBriefNotice> = emptyList(),
)

internal fun HomeBriefUi.mailBrief(repository: MissyRepository?): MailBriefView =
    MailBriefView(pendingMails, gmailExpiryNotice, repository.pendingMailBrands(), watchNotices)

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

internal fun MissyRepository?.pendingMailBrands(): List<PendingMailCandidate> =
    this?.knownBrands().orEmpty().map {
        PendingMailCandidate.newBuilder().setBrandId(it.id).setBrandName(it.name).build()
    }

internal fun MissyRepository?.actOnPendingMail(
    mailId: String,
    kind: PendingMailActionKind,
    brandId: String,
    brandName: String,
    scope: CoroutineScope,
    notify: (String) -> Unit,
) {
    val brief = this?.deals?.brief ?: return
    scope.launch(Dispatchers.IO) {
        val ok = brief.actOnPendingMail(mailId, kind, brandId, brandName)
        if (ok && kind == PendingMailActionKind.PENDING_MAIL_ACTION_KIND_CREATE_BRAND) {
            runCatching { refreshBrandCatalog() }
        }
        notify(
            when {
                !ok -> "送出失敗，請再試一次"
                kind == PendingMailActionKind.PENDING_MAIL_ACTION_KIND_NOT_CUSTOMER -> "已記住不是客戶"
                kind == PendingMailActionKind.PENDING_MAIL_ACTION_KIND_CREATE_BRAND -> "已新增品牌並歸入"
                else -> "已歸入並記住"
            },
        )
    }
}

internal fun MissyRepository?.ackGmailExpiryNotice(scope: CoroutineScope) {
    val brief = this?.deals?.brief ?: return
    scope.launch(Dispatchers.IO) { brief.ackGmailExpiryNotice() }
}

internal fun HomeBriefUi.toViews(repository: MissyRepository?, toSync: (MutationSyncUi) -> MutationSyncView): List<BriefCardView> =
    cards.map { BriefCardView(it, it.todo?.let { todo -> repository?.todoSync(todo.todoId)?.let(toSync) }) }

private const val SNOOZE_LABEL = "明天再提"

/** 示意稿 design/morning-brief-mock：最多 3 家；沒有要追的整段不出現。 */
@Composable
internal fun HomeBriefSection(
    cards: List<BriefCardView>,
    online: Boolean,
    actions: T1Actions,
    pendingMails: List<PendingMailItem> = emptyList(),
    gmailExpiryNotice: String = "",
    brandChoices: List<PendingMailCandidate> = emptyList(),
    watchNotices: List<com.toptomcruise.missy.v2.WatchBriefNotice> = emptyList(),
) {
    if (gmailExpiryNotice.isNotBlank()) GmailExpiryNoticeCard(gmailExpiryNotice, actions)
    if (watchNotices.isNotEmpty()) WatchBriefNoticesCard(watchNotices)
    if (pendingMails.isNotEmpty()) PendingMailSection(pendingMails, brandChoices, online, actions)
    if (cards.isEmpty()) return
    HomeSection(title = "今天先追", meta = numberWithUnit(cards.size, "家"))
    cards.forEach { view ->
        key("brief:${view.card.itemId}") { BriefCard(view, online, actions) }
    }
}

@Composable
private fun GmailExpiryNoticeCard(message: String, actions: T1Actions) {
    LaunchedEffect(message) { actions.ackGmailExpiryNotice() }
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(MissyRadii.card))
            .background(MissyColors.raised)
            .testTag("gmail-expiry-notice")
            .padding(MissySpacing.x16),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x4),
    ) {
        T1Text("Gmail 提醒", MissyType.micro)
        T1Text(message, MissyType.meta)
    }
}

@Composable
private fun WatchBriefNoticesCard(notices: List<com.toptomcruise.missy.v2.WatchBriefNotice>) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(MissyRadii.card))
            .background(MissyColors.raised)
            .testTag("watch-brief-notices")
            .padding(MissySpacing.x16),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x4),
    ) {
        T1Text("幫我盯著", MissyType.micro)
        notices.forEach { notice -> T1Text(notice.message, MissyType.meta) }
    }
}

@Composable
internal fun PendingMailSection(
    mails: List<PendingMailItem>,
    brandChoices: List<PendingMailCandidate>,
    online: Boolean,
    actions: T1Actions,
) {
    HomeSection(title = "確認來信", meta = numberWithUnit(mails.size, "封"))
    mails.forEach { mail ->
        key("pending-mail:${mail.mailId}") { PendingMailCard(mail, brandChoices, online, actions) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PendingMailCard(
    mail: PendingMailItem,
    brandChoices: List<PendingMailCandidate>,
    online: Boolean,
    actions: T1Actions,
) {
    var pickingBrand by remember(mail.mailId) { mutableStateOf(false) }
    val senderLabel = mail.senderName.ifBlank { mail.senderEmail }
    val unknown = mail.kind == PendingMailKind.PENDING_MAIL_KIND_UNKNOWN
    val candidateIds = mail.candidatesList.map { it.brandId }.toSet()
    val otherBrands = brandChoices.filterNot { it.brandId in candidateIds }
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(MissyRadii.card))
            .background(MissyColors.raised)
            .testTag("pending-mail:${mail.mailId}")
            .padding(MissySpacing.x16),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(MissySpacing.x4)) {
            val dateLabel = runCatching { T1Format.date(LocalDate.parse(mail.receivedOn)) }.getOrDefault("")
            if (dateLabel.isNotEmpty()) Meta(dateLabel)
            T1Text(senderLabel, MissyType.titleRow)
            if (mail.excerpt.isNotEmpty()) MailSnippetText(mail.excerpt, mail.excerptIsSummary)
            T1Text(if (unknown) "看起來是客戶，要怎麼處理？" else "這個信箱屬於兩家品牌，要歸給哪一家？", MissyType.meta)
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
            verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
        ) {
            mail.candidatesList.forEach { candidate ->
                SmallPillButton(
                    "歸到${candidate.brandName}",
                    onClick = { actions.actOnPendingMail(mail.mailId, PendingMailActionKind.PENDING_MAIL_ACTION_KIND_ASSIGN_BRAND, candidate.brandId) },
                    enabled = online,
                    modifier = Modifier.testTag("pending-mail-assign:${mail.mailId}:${candidate.brandId}"),
                )
            }
            if (unknown && otherBrands.isNotEmpty()) {
                SmallPillButton(
                    "歸到品牌",
                    onClick = { pickingBrand = !pickingBrand },
                    enabled = online,
                    modifier = Modifier.testTag("pending-mail-pick:${mail.mailId}"),
                )
            }
            if (unknown) {
                SmallPillButton(
                    "新增品牌",
                    onClick = { actions.actOnPendingMail(mail.mailId, PendingMailActionKind.PENDING_MAIL_ACTION_KIND_CREATE_BRAND, "", senderLabel) },
                    enabled = online,
                    modifier = Modifier.testTag("pending-mail-create:${mail.mailId}"),
                )
            }
            SmallPillButton(
                "不是客戶",
                onClick = { actions.actOnPendingMail(mail.mailId, PendingMailActionKind.PENDING_MAIL_ACTION_KIND_NOT_CUSTOMER) },
                enabled = online,
                modifier = Modifier.testTag("pending-mail-dismiss:${mail.mailId}"),
            )
        }
        if (pickingBrand && otherBrands.isNotEmpty()) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
            ) {
                otherBrands.forEach { brand ->
                    SmallPillButton(
                        brand.brandName,
                        onClick = { actions.actOnPendingMail(mail.mailId, PendingMailActionKind.PENDING_MAIL_ACTION_KIND_ASSIGN_BRAND, brand.brandId) },
                        enabled = online,
                        modifier = Modifier.testTag("pending-mail-brand:${mail.mailId}:${brand.brandId}"),
                    )
                }
            }
        }
    }
}

@Composable
internal fun MailSnippetText(text: String, isSummary: Boolean) {
    if (isSummary) {
        Meta("Missy 整理：$text")
    } else {
        T1Text("「$text」", MissyType.meta, MissyColors.pen)
    }
}

private fun MutationSyncView?.hasOnlineSyncIndicator(): Boolean =
    this?.onlineAction == true && (state == MutationSyncStateUi.WAITING || state == MutationSyncStateUi.REJECTED)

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
    var expanded by rememberSaveable(card.itemId) { mutableStateOf(false) }
    var offlineFlash by remember { mutableStateOf(false) }
    LaunchedEffect(offlineFlash) {
        if (offlineFlash) {
            delay(700)
            offlineFlash = false
        }
    }
    val reduced = LocalMissyReducedMotion.current
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded && !reduced) 180f else 0f,
        animationSpec = tween(
            durationMillis = missyMillis(
                if (expanded) MissyMotion.EXPAND_MILLIS else MissyMotion.FOLD_EXIT_MILLIS,
                reduced,
            ),
            easing = MissyMotion.Easing,
        ),
        label = "briefChevron",
    )
    val showSync = card.failedId != null || view.sync.hasOnlineSyncIndicator()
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
            menuItems = listOf(
                CardMenuItem(
                    label = "移除",
                    enabled = online,
                    disabledHint = offlineDisabledHint(online),
                    onClick = remove,
                ),
            ),
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(MissyRadii.card))
                    .background(MissyColors.raised)
                    .clickable(
                        role = Role.Button,
                        onClickLabel = if (expanded) "收合" else "展開看理由",
                    ) { expanded = !expanded }
                    .semantics { stateDescription = if (expanded) "已展開" else "已收合" }
                    .swipeCardActions()
                    .testTag("brief-card:${card.itemId}")
                    .padding(horizontal = MissySpacing.x16, vertical = MissySpacing.x12),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                    verticalAlignment = Alignment.Top,
                ) {
                    BrandMonogram(card.brandName.take(1), 40)
                    Column(
                        Modifier.weight(1f).padding(start = MissySpacing.x4),
                        verticalArrangement = Arrangement.spacedBy(MissySpacing.x4),
                    ) {
                        T1Text(
                            "${card.brandName}・${card.dealName}",
                            MissyType.meta,
                            MissyColors.textSecondary,
                            maxLines = if (expanded) Int.MAX_VALUE else 1,
                            overflow = if (expanded) TextOverflow.Clip else TextOverflow.Ellipsis,
                        )
                        T1Text(
                            card.nextStep,
                            MissyType.titleRow,
                            MissyColors.textPrimary,
                            maxLines = if (expanded) Int.MAX_VALUE else 1,
                            overflow = if (expanded) TextOverflow.Clip else TextOverflow.Ellipsis,
                        )
                    }
                    if (showSync) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(MissySpacing.x4),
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
                        }
                    }
                    Icon(
                        Icons.Rounded.KeyboardArrowDown,
                        contentDescription = null,
                        tint = MissyColors.iconMuted,
                        modifier = Modifier
                            .padding(top = MissySpacing.x12)
                            .size(20.dp)
                            .graphicsLayer { rotationZ = chevronRotation },
                    )
                }
                MissyFoldContainer(expanded = expanded) {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .padding(top = MissySpacing.x12)
                            .testTag("brief-details:${card.itemId}"),
                        verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
                    ) {
                        T1Text(card.reason, MissyType.body, MissyColors.textSecondary)
                        SmallPillButton(
                            "看這個商機",
                            onClick = { actions.openDealOf(card.brandId, card.dealId) },
                            modifier = Modifier.testTag("brief-open-deal:${card.itemId}"),
                        )
                    }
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
