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
    online: Boolean,
    modifier: Modifier = Modifier,
    invalidInputText: String = "雲端看不懂這次修改，換個寫法再送一次。",
    /** 這張卡剛才做了什麼；只有被拒絕時顯示，例如「你移除了這件待辦，還沒送出。」 */
    activity: String? = null,
    /** 放棄前先講清楚會丟掉什麼；只有被拒絕時顯示。 */
    discardWarning: String? = null,
    onDiscard: (() -> Unit)? = null,
) {
    if (sync?.retrying == true) {
        Meta("正在送出", modifier)
        return
    }
    when (sync?.state) {
        null, MutationSyncStateUi.SYNCED -> Unit
        MutationSyncStateUi.WAITING -> Meta(if (online) "正在送出" else "已記在手機，連上網就送出", modifier)
        MutationSyncStateUi.REJECTED -> {
            val mutationId = sync.clientMutationId
            // 待辦回覆的原文放回輸入框時，4xx 仍要請使用者改文字；只有版本衝突直接給「再送一次」。
            val canRetry = sync.replyText == null || sync.rejection == MutationRejectionUi.VERSION_CONFLICT
            Column(
                modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(MissyRadii.compactMin))
                    .background(MissyColors.highlighterTint)
                    .padding(MissySpacing.x12),
                verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
            ) {
                Chip("沒有送出", MissyColors.raised, MissyColors.highlighterText)
                activity?.let { Body(it, color = MissyColors.textPrimary) }
                Body(rejectionMessage(sync.rejection, invalidInputText, canRetry), color = MissyColors.textPrimary)
                discardWarning?.let { Meta(it) }
                Row(horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
                    if (canRetry) {
                        SmallPillButton(
                            "再送一次",
                            onClick = { mutationId?.let(actions::retryRejected) },
                            enabled = mutationId != null,
                        )
                    }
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
    canRetry: Boolean = true,
): String = when (rejection) {
    MutationRejectionUi.VERSION_CONFLICT ->
        if (canRetry) {
            "這裡在別處改過。再送一次會用你的內容，放棄就換成最新的。"
        } else {
            "這裡在別處改過。改好後按送出會用你的內容，放棄就換成最新的。"
        }
    MutationRejectionUi.INVALID_INPUT -> invalidInputText
    MutationRejectionUi.NOT_FOUND -> "雲端找不到這筆資料，可能已經被收掉；可以放棄這次修改。"
    MutationRejectionUi.FORBIDDEN -> "這個工作區沒有權限改這筆，可以放棄這次修改。"
    MutationRejectionUi.QUOTA -> "今天的用量到上限，明天再送。"
    else ->
        if (canRetry) {
            "送出沒有成功，可以再送一次或放棄這次修改。"
        } else {
            "送出沒有成功，改好後按送出再試一次，或放棄這次修改。"
        }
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
