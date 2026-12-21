package com.toptomcruise.missy.v2.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.toptomcruise.missy.v2.designsystem.MissyBorders
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissyRadii
import com.toptomcruise.missy.v2.designsystem.MissySpacing
import com.toptomcruise.missy.v2.designsystem.SmallPillButton
import com.toptomcruise.missy.v2.designsystem.concentricRadius

/**
 * 票 #87：完成、稍後、移除是連網送出，不是離線佇列。
 * 送出中只寫一行「送出中」；被拒或斷線回到原狀態，只給 48dp 重試圖示，不加說明文字。
 */
@Composable
fun OnlineTodoSyncRow(
    sync: MutationSyncView?,
    actions: T1Actions,
    modifier: Modifier = Modifier,
) {
    OnlineActionSyncRow(
        sync = sync,
        onRetry = actions::retryPendingTodo,
        modifier = modifier,
    )
}

/**
 * 連網送出的一筆動作在卡片原地顯示（票 #87 待辦、票 #94 跨品牌歸案共用同一套）。
 * 送出中一行字；被拒或斷線回到原狀態，只給 48dp 圖示：重試一定有，
 * [onDiscard] 給了才有「放棄」（跨品牌歸案要能放手，不然被拒的只能一直按重試）。
 */
@Composable
fun OnlineActionSyncRow(
    sync: MutationSyncView?,
    onRetry: (String) -> Unit,
    modifier: Modifier = Modifier,
    onDiscard: ((String) -> Unit)? = null,
    /** 入口列舉用的固定標記；不給就用 `online-retry:<id>`／`online-discard:<id>`。 */
    retryTag: String? = null,
    discardTag: String? = null,
    /** 放棄那顆圖示的無障礙說明；事實卡用「放棄」，歸案沿用「放棄這次歸案」。 */
    discardDescription: String = "放棄這次歸案",
) {
    if (sync?.onlineAction != true) return
    val mutationId = sync.clientMutationId
    when (sync.state) {
        MutationSyncStateUi.WAITING -> Meta("送出中", modifier)
        MutationSyncStateUi.REJECTED -> Row(
            modifier,
            horizontalArrangement = Arrangement.spacedBy(MissySpacing.x4),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            T1IconButton(
                description = "重試",
                onClick = { if (!sync.retrying) mutationId?.let(onRetry) },
                modifier = when {
                    retryTag != null -> Modifier.testTag(retryTag)
                    mutationId != null -> Modifier.testTag("online-retry:$mutationId")
                    else -> Modifier
                },
                // 票 #171：亮著 ⇔ 資料層現在按得下去（斷網時不亮）。
                enabled = sync.retryEnabled && !sync.retrying,
            ) {
                Icon(Icons.Rounded.Refresh, contentDescription = null, tint = MissyColors.textPrimary)
            }
            if (onDiscard != null) {
                T1IconButton(
                    description = discardDescription,
                    onClick = { if (!sync.retrying) mutationId?.let(onDiscard) },
                    modifier = when {
                        discardTag != null -> Modifier.testTag(discardTag)
                        mutationId != null -> Modifier.testTag("online-discard:$mutationId")
                        else -> Modifier
                    },
                    enabled = !sync.retrying,
                ) {
                    Icon(Icons.Rounded.Close, contentDescription = null, tint = MissyColors.textPrimary)
                }
            }
        }
        else -> Unit
    }
}

/** Material 的 cloud_off（material-icons-core 沒有）：沒網路時手勢回彈，閃這一個圖示。 */
private val CloudOff: ImageVector by lazy {
    ImageVector.Builder(
        name = "CloudOff",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).addPath(
        PathParser().parsePathString(
            "M19.35 10.04C18.67 6.59 15.64 4 12 4c-1.48 0-2.85.43-4.01 1.17l1.46 1.46C10.21 6.23 " +
                "11.08 6 12 6c3.04 0 5.5 2.46 5.5 5.5v.5H19c1.66 0 3 1.34 3 3 0 1.13-.64 2.11-1.56 2.62l1.45 " +
                "1.45C23.16 18.16 24 16.68 24 15c0-2.64-2.05-4.78-4.65-4.96zM3 5.27l2.75 2.74C2.56 8.15 0 " +
                "10.77 0 14c0 3.31 2.69 6 6 6h11.73l2 2L21 20.73 4.27 4 3 5.27zM7.73 10l8 8H6c-2.21 0-4-1.79-4-4" +
                "s1.79-4 4-4h1.73z",
        ).toNodes(),
        fill = SolidColor(MissyColors.iconMuted),
    ).build()
}

/** 待辦左滑「稍後」動作區的時鐘圖示（Material Symbols rounded schedule 的 24dp 路徑）。 */
internal val TodoClockIcon: ImageVector by lazy {
    ImageVector.Builder(
        name = "TodoClock",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).addPath(
        PathParser().parsePathString(
            "M11.99 2C6.47 2 2 6.48 2 12s4.47 10 9.99 10C17.52 22 22 17.52 22 12S17.52 2 11.99 2z" +
                "M12 20c-4.42 0-8-3.58-8-8s3.58-8 8-8 8 3.58 8 8-3.58 8-8 8z" +
                "M12.5 7H11v6l5.25 3.15.75-1.23-4.5-2.67z",
        ).toNodes(),
        fill = SolidColor(MissyColors.textPrimary),
    ).build()
}

/** 沒網路時試著按或滑：只閃一下圖示，不新增說明文字。 */
@Composable
fun OfflineFlashIcon(modifier: Modifier = Modifier) {
    Icon(CloudOff, contentDescription = "沒有網路", tint = MissyColors.iconMuted, modifier = modifier.size(24.dp))
}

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
    /** 卡片內的區塊用同心圓角；獨立區塊或面板維持預設。 */
    corner: Dp = concentricRadius(MissyRadii.card, MissySpacing.cardPadding),
    /** 信稿卡內的兩顆按鈕要能從卡片列舉時認出來（票 #110 退修）；其他卡片留空。 */
    retryTag: String = "",
    discardTag: String = "",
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
                    .clip(RoundedCornerShape(corner))
                    .background(MissyColors.highlighterTint)
                    .padding(MissySpacing.x12),
                verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
            ) {
                Chip("沒有送出", MissyColors.raised, MissyColors.highlighterText)
                activity?.let { Body(it, color = MissyColors.textPrimary) }
                Body(rejectionMessage(sync.rejection, invalidInputText, canRetry), color = MissyColors.textPrimary)
                if (sync.pendingAttachmentNames.isNotEmpty()) {
                    // 整批附件停在中途：點名哪幾個還沒送成，使用者才知道重試會補哪些。
                    Meta("還沒送成：" + sync.pendingAttachmentNames.joinToString("、"))
                }
                discardWarning?.let { Meta(it) }
                Row(horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
                    if (canRetry) {
                        SmallPillButton(
                            "再送一次",
                            onClick = { mutationId?.let(actions::retryRejected) },
                            // 亮著 ⇔ 資料層現在收得下（斷網時連網動作直接回 Failed）。
                            enabled = mutationId != null && sync.retryEnabled,
                            modifier = if (retryTag.isEmpty()) Modifier else Modifier.testTag(retryTag),
                        )
                    }
                    SmallPillButton(
                        "放棄修改",
                        onClick = {
                            if (mutationId != null && actions.discardRejected(mutationId)) onDiscard?.invoke()
                        },
                        enabled = mutationId != null,
                        modifier = if (discardTag.isEmpty()) Modifier else Modifier.testTag(discardTag),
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
fun ConfirmSentenceBlock(
    statement: String,
    modifier: Modifier = Modifier,
    corner: Dp = concentricRadius(MissyRadii.card, MissySpacing.cardPadding),
) {
    Column(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(corner))
            .border(MissyBorders.glass, MissyColors.borderSubtle, RoundedCornerShape(corner))
            .background(MissyColors.sunken)
            .padding(MissySpacing.x12),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x4),
    ) {
        Meta("確認這句", color = MissyColors.textSecondary)
        Body(statement)
    }
}
