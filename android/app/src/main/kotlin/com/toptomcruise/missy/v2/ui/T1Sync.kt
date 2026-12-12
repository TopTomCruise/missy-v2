package com.toptomcruise.missy.v2.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import com.toptomcruise.missy.v2.designsystem.MissyBorders
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissyRadii
import com.toptomcruise.missy.v2.designsystem.MissySpacing
import com.toptomcruise.missy.v2.designsystem.SmallPillButton

/**
 * 每一筆變更在卡片原地顯示的三態。
 * SYNCED 不佔位置；WAITING 只有一行；REJECTED 說明白話並給重送／放棄。
 */
@Composable
fun MutationSyncBlock(
    sync: MutationSyncView?,
    actions: T1Actions,
    modifier: Modifier = Modifier,
    waitingText: String = "已記在手機，連上網就送出",
    invalidInputText: String = "雲端看不懂這次修改，換個寫法再送一次。",
    onRetry: (() -> Unit)? = null,
    onDiscard: (() -> Unit)? = null,
) {
    when (sync?.state) {
        null, MutationSyncStateUi.SYNCED -> Unit
        MutationSyncStateUi.WAITING -> Meta(waitingText, modifier)
        MutationSyncStateUi.REJECTED -> {
            val mutationId = sync.clientMutationId
            Column(
                modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(MissyRadii.compactMin))
                    .background(MissyColors.highlighterTint)
                    .padding(MissySpacing.x12),
                verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
            ) {
                Chip("沒有送出", MissyColors.raised, MissyColors.highlighterText)
                Body(rejectionMessage(sync.rejection, invalidInputText), color = MissyColors.textPrimary)
                Row(horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
                    SmallPillButton(
                        "再送一次",
                        onClick = {
                            if (mutationId != null && actions.retryRejected(mutationId) != null) onRetry?.invoke()
                        },
                        enabled = mutationId != null,
                    )
                    SmallPillButton(
                        "放棄修改",
                        onClick = {
                            if (mutationId != null && actions.discardRejected(mutationId)) onDiscard?.invoke()
                        },
                        enabled = mutationId != null,
                    )
                }
            }
        }
    }
}

fun rejectionMessage(
    rejection: MutationRejectionUi?,
    invalidInputText: String = "雲端看不懂這次修改，換個寫法再送一次。",
): String = when (rejection) {
    MutationRejectionUi.VERSION_CONFLICT -> "這裡在別處改過，畫面已換成最新的；再送一次會用你現在的內容。"
    MutationRejectionUi.INVALID_INPUT -> invalidInputText
    MutationRejectionUi.NOT_FOUND -> "雲端找不到這筆資料，可能已經被收掉；可以放棄這次修改。"
    MutationRejectionUi.FORBIDDEN -> "這個工作區沒有權限改這筆，可以放棄這次修改。"
    MutationRejectionUi.QUOTA -> "今天的用量到上限，明天再送。"
    else -> "送出沒有成功，可以再送一次或放棄這次修改。"
}

/** 確認無誤前先看到要確認的那一句；沒有這句話就不出現確認動作。 */
@Composable
fun ConfirmSentenceBlock(statement: String, modifier: Modifier = Modifier) {
    Column(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(MissyRadii.compactMin))
            .border(MissyBorders.glass, MissyColors.borderSubtle, RoundedCornerShape(MissyRadii.compactMin))
            .background(MissyColors.sunken)
            .padding(MissySpacing.x12),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x4),
    ) {
        Meta("確認這句", color = MissyColors.textSecondary)
        Body(statement)
    }
}
