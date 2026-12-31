package com.toptomcruise.missy.v2.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.toptomcruise.missy.v2.DraftAutoAction
import com.toptomcruise.missy.v2.DraftAutoActionKind
import com.toptomcruise.missy.v2.DraftAutoState
import com.toptomcruise.missy.v2.data.deal.DealPhase
import com.toptomcruise.missy.v2.data.domain.PROGRESS_ITEMS
import com.toptomcruise.missy.v2.data.domain.ProgressKind
import com.toptomcruise.missy.v2.data.domain.progressTermDisplay
import com.toptomcruise.missy.v2.data.state.DealProgressUi
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissyRadii
import com.toptomcruise.missy.v2.designsystem.MissySpacing
import com.toptomcruise.missy.v2.designsystem.MissyType
import com.toptomcruise.missy.v2.designsystem.SmallPillButton
import com.toptomcruise.missy.v2.designsystem.noOrphan
import java.time.Instant
import java.time.ZoneId

/**
 * 票 #543：階段紀錄面板裡的「以前記過的事」（對應示意稿 `09b-stage-sheet.png`）。
 * 商機頁拿掉推進清單後，過去填過的所有勾選、條件值、備註、Missy 自動記錄與復原入口都留在這裡。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun StageRecordedItems(
    stage: DealPhase,
    progress: DealProgressUi?,
    autoActions: List<DraftAutoAction>,
    online: Boolean,
    busy: Boolean,
    actions: T1Actions,
) {
    var openAutoId by remember(stage) { mutableStateOf<String?>(null) }
    val recorded = remember(stage, progress, autoActions) {
        if (progress == null) return@remember emptyList<StageRecordedRow>()
        PROGRESS_ITEMS
            .filter { it.stage == stage && it.kind != ProgressKind.MEDDIC }
            .mapNotNull { item ->
                val entry = progress.entries[item.id]
                val auto = autoActions
                    .filter {
                        it.kind == DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_PROGRESS &&
                            it.itemId == item.id &&
                            it.state == DraftAutoState.DRAFT_AUTO_STATE_APPLIED
                    }
                    .maxByOrNull { it.occurredAt?.seconds ?: 0L }
                when (item.kind) {
                    ProgressKind.MEETING -> if (item.id in progress.done) {
                        StageRecordedRow(item.id, item.label, "", null, auto)
                    } else null
                    ProgressKind.ACTION -> if (entry?.done == true) {
                        val title = if (entry.note.isNotBlank()) "${item.label}：${entry.note}" else item.label
                        val date = entry.takeIf { it.hasRecordedAt() }?.recordedAt?.let {
                            T1Format.date(Instant.ofEpochSecond(it.seconds).atZone(ZoneId.systemDefault()).toLocalDate())
                        }
                        StageRecordedRow(item.id, title, "", date, auto)
                    } else null
                    ProgressKind.TERM -> if (entry?.hasValue() == true) {
                        val display = progressTermDisplay(entry.value) { T1Format.date(it) }
                        val date = entry.takeIf { it.hasRecordedAt() }?.recordedAt?.let {
                            T1Format.date(Instant.ofEpochSecond(it.seconds).atZone(ZoneId.systemDefault()).toLocalDate())
                        }
                        StageRecordedRow(item.id, "${item.label}：$display", "", date, auto)
                    } else null
                    ProgressKind.MEDDIC -> null
                }
            }
    }
    Column(
        Modifier.fillMaxWidth().testTag("stage-recorded-items"),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
    ) {
        Text("以前記過的事", style = MissyType.label, color = MissyColors.textSecondary)
        if (recorded.isEmpty()) {
            Text(
                "這個階段目前沒有記下的事。",
                style = MissyType.meta,
                color = MissyColors.textSecondary,
                modifier = Modifier.testTag("stage-recorded-empty"),
            )
            return@Column
        }
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(MissyRadii.card))
                .background(MissyColors.raised)
                .border(1.dp, MissyColors.borderSubtle, RoundedCornerShape(MissyRadii.card)),
        ) {
            recorded.forEachIndexed { index, row ->
                if (index > 0) HorizontalDivider(color = MissyColors.borderSubtle)
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(MissySpacing.x16)
                        .testTag("stage-recorded:${row.itemId}"),
                    verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                ) {
                    Text(noOrphan(row.title), style = MissyType.titleRow, color = MissyColors.textPrimary)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                        verticalArrangement = Arrangement.spacedBy(MissySpacing.x4),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
                        row.dateLabel?.let {
                            Text(it, style = MissyType.meta, color = MissyColors.textPrimary)
                        }
                        val auto = row.autoAction
                        if (auto != null) {
                            SmallPillButton(
                                text = "Missy 記的",
                                onClick = { openAutoId = row.itemId.takeIf { openAutoId != row.itemId } },
                                modifier = Modifier.testTag("stage-recorded-auto:${row.itemId}"),
                            )
                        } else {
                            PenChip("已記錄")
                        }
                    }
                    if (openAutoId == row.itemId && row.autoAction != null) {
                        AutoBasisDetail(
                            row.autoAction,
                            online = online,
                            busy = busy,
                            actions = actions,
                            testTag = "stage-recorded:${row.itemId}",
                            openDraft = { actions.openDraftById(it, DraftTab.Summary) },
                        )
                    }
                }
            }
        }
    }
}

private data class StageRecordedRow(
    val itemId: String,
    val title: String,
    val detail: String,
    val dateLabel: String?,
    val autoAction: DraftAutoAction?,
)
