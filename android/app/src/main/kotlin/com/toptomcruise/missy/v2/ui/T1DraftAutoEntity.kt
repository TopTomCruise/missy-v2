package com.toptomcruise.missy.v2.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.toptomcruise.missy.v2.DraftAutoAction
import com.toptomcruise.missy.v2.DraftAutoActionKind
import com.toptomcruise.missy.v2.DraftAutoState
import com.toptomcruise.missy.v2.data.deal.BrandNameResult
import com.toptomcruise.missy.v2.data.deal.BrandNameRules
import com.toptomcruise.missy.v2.data.deal.DealShortNameRules
import com.toptomcruise.missy.v2.designsystem.MissyBorders
import com.toptomcruise.missy.v2.designsystem.MissyBottomSheet
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissyRadii
import com.toptomcruise.missy.v2.designsystem.MissySizes
import com.toptomcruise.missy.v2.designsystem.MissySpacing
import com.toptomcruise.missy.v2.designsystem.MissyType
import com.toptomcruise.missy.v2.designsystem.SmallPillButton

/** 票 #510：名稱相近、簡稱或中英文可能同家的既有品牌／商機候選。 */
data class SimilarCandidateView(
    val entityId: String,
    val displayName: String,
    val brandId: String = "",
    val brandDisplayName: String = "",
)

internal enum class DraftAutoRenameKind { BRAND, DEAL }

/** 一次改名送出的狀態：[attempt] 每送一次加一；[saved] 前面板不關，[error] 是沒改成的原因。 */
data class DraftAutoRenameStatus(
    val entityId: String,
    val attempt: Int,
    val saved: Boolean = false,
    val error: String? = null,
)

internal data class DraftAutoRenameTarget(
    val kind: DraftAutoRenameKind,
    val entityId: String,
    val initialName: String,
)

/**
 * 票 #510：在草稿摘要中列出 Missy 新建的品牌與商機；每一列 ≥48dp，點了就能開改名面板。
 */
@Composable
internal fun DraftAutoCreatedEntities(
    actions: List<DraftAutoAction>,
    online: Boolean,
    busy: Boolean,
    onRename: (DraftAutoRenameTarget) -> Unit,
) {
    if (actions.isEmpty()) return
    Column(
        Modifier.fillMaxWidth().testTag("draft-auto-created-entities"),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
    ) {
        actions.forEach { action ->
            val isBrand = action.kind == DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_CREATE_BRAND
            val entityId = if (isBrand) action.itemId else action.dealId
            val name = action.text
            val renamable = (action.state == DraftAutoState.DRAFT_AUTO_STATE_APPLIED ||
                action.state == DraftAutoState.DRAFT_AUTO_STATE_KEPT) && entityId.isNotBlank()
            val canRename = renamable && online && !busy
            val chipLabel = when (action.state) {
                DraftAutoState.DRAFT_AUTO_STATE_UNDONE -> if (isBrand) "品牌已復原" else "商機已復原"
                DraftAutoState.DRAFT_AUTO_STATE_KEPT -> if (isBrand) "品牌已留下" else "商機已留下"
                else -> if (isBrand) "新建品牌" else "新建商機"
            }
            val chipBg = when (action.state) {
                DraftAutoState.DRAFT_AUTO_STATE_UNDONE -> MissyColors.raised
                else -> MissyColors.doneTint
            }
            val chipFg = when (action.state) {
                DraftAutoState.DRAFT_AUTO_STATE_UNDONE -> MissyColors.textSecondary
                else -> MissyColors.done
            }
            val tag = if (isBrand) "draft-auto-created-brand" else "draft-auto-created-deal"
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = MissySizes.rowMinHeight)
                    .clip(RoundedCornerShape(MissyRadii.row))
                    .background(MissyColors.sunken)
                    .then(
                        if (canRename) {
                            Modifier.tapWithoutDrag(role = Role.Button) {
                                onRename(
                                    DraftAutoRenameTarget(
                                        kind = if (isBrand) DraftAutoRenameKind.BRAND else DraftAutoRenameKind.DEAL,
                                        entityId = entityId,
                                        initialName = name,
                                    ),
                                )
                            }
                        } else {
                            Modifier
                        },
                    )
                    .padding(horizontal = MissySpacing.x12, vertical = MissySpacing.x8)
                    .testTag(tag),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(MissySpacing.x4)) {
                    Chip(chipLabel, chipBg, chipFg)
                    T1Text(
                        name.ifBlank { if (isBrand) "新品牌" else "新商機" },
                        MissyType.titleRow,
                        color = if (action.state == DraftAutoState.DRAFT_AUTO_STATE_UNDONE) {
                            MissyColors.textSecondary
                        } else {
                            MissyColors.textPrimary
                        },
                    )
                }
                if (renamable) {
                    Icon(
                        Icons.Rounded.Edit,
                        contentDescription = if (isBrand) "改品牌名稱" else "改商機名稱",
                        tint = MissyColors.iconMuted,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
    }
}

/**
 * 票 #510：點新建品牌或商機名稱後開啟的改名底部面板（沿用 BrandNameRules / DealShortNameRules）。
 */
@Composable
internal fun DraftAutoRenameSheet(
    target: DraftAutoRenameTarget,
    online: Boolean,
    busy: Boolean,
    /** 上一次送出沒改成的原因。 */
    failure: String?,
    onDismiss: () -> Unit,
    onSubmit: (String) -> Unit,
) {
    var name by remember(target) { mutableStateOf(target.initialName) }
    val isBrand = target.kind == DraftAutoRenameKind.BRAND
    val error = if (isBrand) {
        when (val checked = BrandNameRules.normalize(name)) {
            is BrandNameResult.Ok -> null
            is BrandNameResult.Invalid -> if (name.isEmpty()) null else BrandNameRules.errorMessage(checked.problem)
        }
    } else {
        when {
            name.isEmpty() || DealShortNameRules.isValid(name) -> null
            DealShortNameRules.normalized(name).isEmpty() -> "商機名稱不可空白"
            DealShortNameRules.normalized(name).codePointCount(0, DealShortNameRules.normalized(name).length) > DealShortNameRules.MAX_CHARS ->
                "商機名稱最多 ${DealShortNameRules.MAX_CHARS} 字"
            else -> "商機名稱不可含換行或其他控制字元"
        }
    }
    val valid = if (isBrand) {
        BrandNameRules.normalize(name) is BrandNameResult.Ok
    } else {
        DealShortNameRules.isValid(name)
    }
    MissyBottomSheet(
        title = if (isBrand) "改品牌名稱" else "改商機名稱",
        onDismissRequest = onDismiss,
        actions = {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SmallPillButton("先不要", onClick = onDismiss, modifier = Modifier.testTag("draft-auto-rename-cancel"))
                SmallPillButton(
                    "儲存",
                    onClick = { if (valid && online && !busy) onSubmit(name.trim()) },
                    filled = true,
                    enabled = valid && online && !busy,
                    fill = true,
                    modifier = Modifier.weight(1f).testTag("draft-auto-rename-save"),
                )
            }
        },
    ) {
        T1Input(
            value = name,
            onValueChange = { name = it },
            singleLine = true,
            placeholder = if (isBrand) "品牌名稱" else "商機名稱",
            error = error != null,
            autoFocus = true,
            readOnly = busy,
            modifier = Modifier.fillMaxWidth().testTag("draft-auto-rename-input"),
        )
        if (error != null) {
            Spacer(Modifier.height(MissySpacing.x4))
            Meta(error, color = MissyColors.highlighterText, modifier = Modifier.testTag("draft-auto-rename-error"))
        }
        if (!online) {
            Spacer(Modifier.height(MissySpacing.x8))
            Meta("沒有網路，連上後才能改名")
        } else if (failure != null) {
            Spacer(Modifier.height(MissySpacing.x8))
            Meta(failure, color = MissyColors.highlighterText, modifier = Modifier.testTag("draft-auto-rename-failure"))
        }
    }
}

/**
 * 票 #510：名稱相近、簡稱或中英文可能同家時不自動建立，直接在草稿頁列出可按的選項。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DraftSimilarCandidatesCard(
    draft: DraftView,
    online: Boolean,
    busy: Boolean,
    actions: T1Actions,
    onOpenPicker: () -> Unit,
) {
    val isBrandMode = draft.similarBrands.isNotEmpty()
    val candidates = if (isBrandMode) draft.similarBrands else draft.similarDeals
    if (candidates.isEmpty()) return
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(MissyRadii.card))
            .background(MissyColors.raised)
            .border(MissyBorders.glass, MissyColors.borderSubtle, RoundedCornerShape(MissyRadii.card))
            .padding(MissySpacing.x16)
            .testTag("draft-similar-candidates"),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
    ) {
        Chip("沒有自動新建", MissyColors.highlighterTint, MissyColors.highlighterText)
        T1Text(
            if (isBrandMode) "可能是同一個品牌？" else "可能是同一個商機？",
            MissyType.titleRow,
        )
        Meta("點一下直接歸入，或另外選其他")
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
            verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
        ) {
            candidates.forEach { candidate ->
                SmallPillButton(
                    candidate.displayName,
                    onClick = {
                        if (isBrandMode) actions.pickSimilarBrand(draft.draftId, candidate.entityId)
                        else actions.pickSimilarDeal(draft.draftId, candidate.brandId, candidate.entityId)
                    },
                    enabled = online && !busy,
                    modifier = Modifier.testTag(
                        if (isBrandMode) "draft-similar-brand:${candidate.entityId}"
                        else "draft-similar-deal:${candidate.entityId}",
                    ),
                )
            }
            SmallPillButton(
                "選其他",
                onClick = onOpenPicker,
                enabled = online && !busy,
                modifier = Modifier.testTag("draft-similar-other"),
            )
        }
        if (!online) Meta("沒有網路，連上後才能選")
    }
}
