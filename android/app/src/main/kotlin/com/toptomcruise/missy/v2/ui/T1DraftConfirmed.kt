package com.toptomcruise.missy.v2.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import com.toptomcruise.missy.v2.LocalSourceRef
import com.toptomcruise.missy.v2.PendingAnswerKind
import com.toptomcruise.missy.v2.PendingStatus
import com.toptomcruise.missy.v2.data.domain.MeddicState
import com.toptomcruise.missy.v2.data.domain.facetState
import com.toptomcruise.missy.v2.data.draft.PendingAnswerAvailability
import com.toptomcruise.missy.v2.designsystem.MissyBorders
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissyFoldContainer
import com.toptomcruise.missy.v2.designsystem.MissyRadii
import com.toptomcruise.missy.v2.designsystem.MissySizes
import com.toptomcruise.missy.v2.designsystem.MissySpacing
import com.toptomcruise.missy.v2.designsystem.MissyType
import kotlinx.coroutines.delay

/*
 * 票 #542：草稿不再固定列滿六格，只在摘要顯示這一場（這通）真的有確認的項目。
 * 判斷架構名稱與面向名稱皆取自資料，不寫死 MEDDIC。
 */

internal data class ConfirmedFacetItem(
    val key: String,
    val label: String,
    val state: MeddicState,
    val point: String,
    val quotes: List<String>,
    val timecodes: List<Pair<String, LocalSourceRef?>>,
    val answer: String,
    val pending: PendingView?,
)

private val MeddicState.isConfirmedInDraft: Boolean
    get() = this == MeddicState.CONFIRMED || this == MeddicState.EVIDENCE || this == MeddicState.MANUAL

internal fun isCallDraft(draft: DraftView): Boolean =
    draft.callLabel != null || draft.callDraft || draft.callMatch != null

internal fun confirmedFacetsOf(draft: DraftView): List<ConfirmedFacetItem> =
    draft.framework.facets.mapNotNull { facet ->
        val label = facet.label.trim().ifEmpty { facet.key.trim() }
        if (label.isEmpty()) return@mapNotNull null
        val pending = facet.pendingId?.let { id -> draft.pending.firstOrNull { it.id == id } }
        val state = facetState(
            status = facet.status,
            hasPending = facet.pendingId != null,
            pendingStatus = pending?.status,
            note = facet.note,
            answeredWith = pending?.answeredWith,
        )
        if (!state.isConfirmedInDraft) return@mapNotNull null
        val quotes = facet.sourceRefs.mapNotNull { ref -> ref.excerpt.trim().takeIf { it.isNotEmpty() } }
        val timecodes = facet.timecodes.mapIndexed { index, stamp -> stamp to facet.sourceRefs.getOrNull(index) }
        val answeredConfirm = pending?.status == PendingStatus.PENDING_STATUS_ANSWERED &&
            pending.answeredWith == PendingAnswerKind.PENDING_ANSWER_KIND_CONFIRM
        val answer = when {
            pending?.status == PendingStatus.PENDING_STATUS_ANSWERED && pending.localAnswer.isNotBlank() ->
                pending.localAnswer.trim()
            facet.note.isNotBlank() -> facet.note.trim()
            else -> ""
        }
        val point = facet.point.trim().ifEmpty {
            if (answeredConfirm) draft.confirmableStatements[pending?.id].orEmpty().trim() else ""
        }
        val hasContent = point.isNotEmpty() || quotes.isNotEmpty() || timecodes.isNotEmpty() || answer.isNotEmpty() || answeredConfirm
        if (!hasContent) return@mapNotNull null
        ConfirmedFacetItem(
            key = facet.key,
            label = label,
            state = state,
            point = point,
            quotes = quotes,
            timecodes = timecodes,
            answer = answer,
            pending = pending,
        )
    }

internal fun confirmedLineText(isCall: Boolean, items: List<ConfirmedFacetItem>): String {
    val prefix = if (isCall) "這通確認了：" else "這場確認了："
    return "${keepWord(prefix)}${items.joinToString("、") { keepWord(it.label) }}"
}

@Composable
internal fun DraftConfirmedFacetsSection(
    ui: T1Ui,
    draft: DraftView,
    items: List<ConfirmedFacetItem>,
    session: DraftSession,
    actions: T1Actions,
    shownPendingIds: Set<String> = emptySet(),
) {
    if (items.isEmpty()) return
    var expanded by rememberSaveable(draft.draftId) { mutableStateOf(false) }
    val shape = RoundedCornerShape(MissyRadii.card)
    Column(Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("draft-confirmed-facets")
                .heightIn(min = MissySizes.rowMinHeight)
                .clip(shape)
                .clickable(role = Role.Button, onClickLabel = if (expanded) "收起" else "展開") {
                    expanded = !expanded
                }
                .semantics { stateDescription = if (expanded) "已展開" else "已收合" }
                .border(MissyBorders.glass, MissyColors.borderSubtle, shape)
                .background(MissyColors.raised)
                .padding(horizontal = MissySpacing.x16, vertical = MissySpacing.x12),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MissySpacing.x12),
        ) {
            T1Text(
                confirmedLineText(isCallDraft(draft), items),
                MissyType.body,
                MissyColors.textPrimary,
                Modifier.weight(1f),
            )
            Icon(
                if (expanded) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                contentDescription = null,
                tint = MissyColors.iconMuted,
            )
        }
        MissyFoldContainer(expanded) {
            Column(
                Modifier.fillMaxWidth().padding(top = MissySpacing.x8),
                verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
            ) {
                if (draft.framework.name.isNotBlank()) {
                    T1Text(draft.framework.name, MissyType.micro, MissyColors.textSecondary)
                }
                items.forEach { item ->
                    ConfirmedFacetCard(item, ui, draft, session, actions, shownPendingIds)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ConfirmedFacetCard(
    item: ConfirmedFacetItem,
    ui: T1Ui,
    draft: DraftView,
    session: DraftSession,
    actions: T1Actions,
    shownPendingIds: Set<String>,
) {
    val shape = RoundedCornerShape(MissyRadii.card)
    val (chipBg, chipFg) = when (item.state) {
        MeddicState.CONFIRMED -> MissyColors.doneTint to MissyColors.done
        MeddicState.EVIDENCE -> MissyColors.penTint to MissyColors.pen
        else -> MissyColors.textPrimary to MissyColors.textInverse
    }
    Column(
        Modifier
            .fillMaxWidth()
            .testTag("draft-confirmed-facet:${item.key}")
            .clip(shape)
            .background(MissyColors.raised)
            .border(MissyBorders.glass, MissyColors.borderSubtle, shape)
            .padding(MissySpacing.x16),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
        ) {
            T1Text(item.label, MissyType.titleRow, modifier = Modifier.weight(1f))
            Chip(item.state.label(), chipBg, chipFg)
        }
        val editablePending = item.pending?.takeIf {
            it.id !in shownPendingIds && it.status != PendingStatus.PENDING_STATUS_OPEN
        }
        ProvenanceCardBody(
            statement = item.point,
            quotes = item.quotes,
            answer = if (editablePending != null) "" else item.answer,
            state = item.state,
            showAnswerLabel = false,
        )
        if (!draft.remoteOnly && item.timecodes.isNotEmpty()) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                verticalArrangement = Arrangement.spacedBy(MissySpacing.x4),
            ) {
                item.timecodes.forEach { (stamp, ref) ->
                    TimecodeChip(stamp) {
                        openSource(ref, stamp, ref?.excerpt?.ifBlank { item.point } ?: item.point, draft, session, actions)
                    }
                }
            }
        }
        if (editablePending != null) {
            PendingBlock(editablePending, item.point, ui, session, actions)
        }
    }
}

/**
 * 摘要頁的「待查」區：把沒有掛在任何摘要重點上的待查（例如只綁在診斷格上的那一題）
 * 留在摘要頁，使用者仍可點列補答或右滑確認無誤。本次開啟期間作答過的題目會先留著顯示送出狀態與結果。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DraftUnlinkedPendingSection(
    ui: T1Ui,
    draft: DraftView,
    session: DraftSession,
    actions: T1Actions,
    pendingList: List<PendingView>,
) {
    if (pendingList.isEmpty()) return
    var offlineFlash by remember { mutableStateOf(false) }
    LaunchedEffect(offlineFlash) {
        if (offlineFlash) {
            delay(700)
            offlineFlash = false
        }
    }
    val hasActive = pendingList.any { pending ->
        pending.status == PendingStatus.PENDING_STATUS_OPEN ||
            pending.id in session.seenOpenPendingIds ||
            draft.pendingSync[pending.id]?.state?.let { it != MutationSyncStateUi.SYNCED } == true
    }
    SectionLabel(if (hasActive) "待查" else "已處理的待查")
    pendingList.forEach { pending ->
        val facet = draft.framework.facets.firstOrNull { it.pendingId == pending.id }
        val titleLabel = facet?.label?.trim()?.ifEmpty { null }
            ?: pending.label?.trim()?.ifEmpty { null }
            ?: "待查"
        val titleSentence = facet?.point?.trim()?.ifEmpty { null } ?: pending.sentence
        val canAnswer = pending.status == PendingStatus.PENDING_STATUS_OPEN
        val statement = if (canAnswer) draft.confirmableStatements[pending.id] else null
        val confirm = draft.pendingActions[pending.id] ?: PendingAnswerAvailability.None
        val shape = RoundedCornerShape(MissyRadii.row)
        val cardContent: @Composable () -> Unit = {
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(shape)
                    .background(MissyColors.raised)
                    .border(MissyBorders.glass, MissyColors.borderSubtle, shape)
                    .padding(MissySpacing.x12),
                verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                ) {
                    T1Text(
                        titleLabel,
                        MissyType.label,
                        modifier = Modifier.weight(1f).then(if (canAnswer) Modifier.swipeCardActions() else Modifier),
                    )
                }
                if (titleSentence.isNotBlank()) Body(titleSentence)
                if (!draft.remoteOnly && facet != null && facet.timecodes.isNotEmpty()) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                        verticalArrangement = Arrangement.spacedBy(MissySpacing.x4),
                    ) {
                        facet.timecodes.forEachIndexed { index, stamp ->
                            TimecodeChip(stamp) {
                                openSource(facet.sourceRefs.getOrNull(index), stamp, facet.point, draft, session, actions)
                            }
                        }
                    }
                }
                if (statement != null && statement.trim() != titleSentence.trim() && session.fillOpen != pending.id) {
                    ConfirmSentenceBlock(statement)
                }
                PendingBlock(pending, titleSentence, ui, session, actions, confirmBySwipe = statement != null)
            }
        }
        if (!canAnswer) {
            Box(Modifier.padding(bottom = MissySpacing.x12)) {
                cardContent()
            }
        } else {
            val onRight: (() -> Unit)? = if (statement != null) {
                {
                    actions.confirmPending(pending.id)
                    session.fillOpen = null
                }
            } else {
                null
            }
            val answer: List<CustomAccessibilityAction> = listOf(
                CustomAccessibilityAction("補答") {
                    session.fillOpen = pending.id
                    true
                },
            )
            Box {
                SwipeCard(
                    rightLabel = if (onRight != null) "確認無誤" else null,
                    onRight = onRight,
                    extraActions = answer,
                    nudge = actions.swipeNudge("facet"),
                    rightBlocked = statement != null && !confirm.confirm,
                    onGestureBlocked = { offlineFlash = true },
                    tag = "pending-action-swipe:${pending.id}",
                    modifier = Modifier.padding(bottom = MissySpacing.x12),
                    corner = MissyRadii.row,
                ) {
                    cardContent()
                }
                androidx.compose.animation.AnimatedVisibility(
                    visible = offlineFlash,
                    modifier = Modifier.align(Alignment.TopEnd).padding(MissySpacing.x8),
                    enter = androidx.compose.animation.fadeIn(),
                    exit = androidx.compose.animation.fadeOut(),
                ) {
                    OfflineFlashIcon()
                }
            }
        }
    }
}
