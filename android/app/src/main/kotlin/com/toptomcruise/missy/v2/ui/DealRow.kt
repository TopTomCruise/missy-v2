package com.toptomcruise.missy.v2.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.toptomcruise.missy.v2.data.deal.DealPhase
import com.toptomcruise.missy.v2.data.state.DealDataState
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissySizes
import com.toptomcruise.missy.v2.designsystem.MissySpacing
import com.toptomcruise.missy.v2.designsystem.MissyType

/** 商機那一列（名稱＋下一步）；品牌頁和對話卡片（票 #375）畫的是同一個。[stage] 只有對話裡帶。 */
@Composable
internal fun DealRow(
    deal: DealSummaryView,
    tag: String,
    nameModifier: Modifier = Modifier,
    stage: DealPhase? = null,
    onName: (() -> Unit)? = null,
    enabled: Boolean = true,
    onClickLabel: String? = null,
    onClick: () -> Unit,
) {
    val next = deal.todos.filter { !it.done && !it.closedByUpdate }.minByOrNull { it.dueDate ?: "9999" }
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = MissySizes.rowMinHeight)
            .clickable(enabled = enabled, role = Role.Button, onClickLabel = onClickLabel, onClick = onClick)
            .testTag(tag)
            // 名稱可點時，上方留白算進名稱的點擊區（48dp）。
            .padding(
                start = MissySpacing.x16,
                end = MissySpacing.x16,
                top = if (onName == null) MissySpacing.x12 else 0.dp,
                bottom = MissySpacing.x12,
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(if (onName == null) MissySpacing.x4 else 0.dp)) {
            T1Text(
                deal.shortName,
                MissyType.titleRow,
                modifier = if (onName == null) {
                    nameModifier
                } else {
                    nameModifier
                        .testTag("chat-deal-name:${deal.dealId}")
                        .clickable(role = Role.Button, onClickLabel = "改商機名稱", onClick = onName)
                        .widthIn(min = MissySizes.minTouch)
                        .padding(vertical = MissySpacing.x12)
                },
            )
            Meta(
                when {
                    next != null -> "下一步：${next.text}"
                    deal.data == DealDataState.READY -> "還沒有下一步"
                    deal.data == DealDataState.LOADING -> "正在讀取下一步…"
                    else -> "還沒讀到下一步"
                },
            )
        }
        stage?.let { BrandStageDots(it, Modifier.testTag("deal-stage-dots:${deal.dealId}")) }
        Icon(Icons.Rounded.KeyboardArrowRight, contentDescription = null, tint = MissyColors.iconMuted)
    }
}
