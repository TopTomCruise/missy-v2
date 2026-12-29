package com.toptomcruise.missy.v2.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Email
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import com.toptomcruise.missy.v2.data.state.GmailConnectionStateUi
import com.toptomcruise.missy.v2.designsystem.MissyBorders
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissyRadii
import com.toptomcruise.missy.v2.designsystem.MissySizes
import com.toptomcruise.missy.v2.designsystem.MissySpacing
import com.toptomcruise.missy.v2.designsystem.MissyType
import com.toptomcruise.missy.v2.designsystem.PrimaryPillButton
import com.toptomcruise.missy.v2.designsystem.SecondaryPillButton
import com.toptomcruise.missy.v2.designsystem.SmallPillButton
import kotlinx.coroutines.delay

/** 票 #433：連接前後都要看得到 Missy 拿信做什麼（包含交給模型判斷）。 */
internal const val GMAIL_READING_NOTICE = "Missy 會在背景讀你的新信，把信件交給模型判斷是不是客戶來信與重點，記成往來；不留全文，只留寄件人、日期和一句重點。"

/**
 * 票 #60：連接與中斷都是連網動作（沿用 PR #93 的離線按鈕）：
 * 沒網路時按鈕變灰、點一下閃離線圖示；送出中停用；兩者都不進離線佇列。
 */
@Composable
internal fun GmailActionButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    primary: Boolean = true,
    enabled: Boolean = true,
    offline: Boolean = false,
    fill: Boolean = true,
) {
    var offlineFlash by remember { mutableStateOf(false) }
    LaunchedEffect(offlineFlash) {
        if (offlineFlash) {
            delay(700)
            offlineFlash = false
        }
    }
    Box(
        modifier = if (fill) Modifier.fillMaxWidth() else Modifier,
        contentAlignment = Alignment.Center,
    ) {
        val buttonModifier = modifier.then(if (fill) Modifier.fillMaxWidth() else Modifier)
        if (primary) {
            PrimaryPillButton(text, onClick, buttonModifier, enabled = enabled && !offline, fill = fill)
        } else {
            SecondaryPillButton(text, onClick, buttonModifier, enabled = enabled && !offline, fill = fill)
        }
        if (offline && enabled) {
            // 灰掉的按鈕仍接得到點擊：只閃離線圖示，不做任何事。
            Box(Modifier.matchParentSize().clickable(role = Role.Button) { offlineFlash = true })
        }
        AnimatedVisibility(
            visible = offlineFlash,
            modifier = Modifier.align(Alignment.TopEnd),
            enter = fadeIn(),
            exit = fadeOut(),
        ) {
            OfflineFlashIcon(Modifier.testTag("gmail-offline-flash"))
        }
    }
}

/** 小膠囊版的離線按鈕：斷網時變灰、點了閃既有的離線圖示，不讓可按卻不做事。 */
@Composable
private fun GmailSmallActionButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    offline: Boolean = false,
) {
    var offlineFlash by remember { mutableStateOf(false) }
    LaunchedEffect(offlineFlash) {
        if (offlineFlash) {
            delay(1_200)
            offlineFlash = false
        }
    }
    Box(contentAlignment = Alignment.Center) {
        SmallPillButton(text, onClick, modifier, enabled = enabled && !offline)
        if (offline && enabled) {
            // 灰掉的按鈕仍接得到點擊：只閃離線圖示，不做任何事。
            Box(Modifier.matchParentSize().clickable(role = Role.Button) { offlineFlash = true })
        }
        AnimatedVisibility(
            visible = offlineFlash,
            modifier = Modifier.align(Alignment.TopEnd),
            enter = fadeIn(),
            exit = fadeOut(),
        ) {
            OfflineFlashIcon(Modifier.testTag("gmail-offline-flash"))
        }
    }
}

/** 連接失敗的一句白話；可原碼重試時給「再試一次」與「放棄」；重試送出中兩顆都停用並寫「連接中」。 */
@Composable
internal fun GmailStatusMessage(
    gmail: GmailView,
    actions: T1Actions,
    online: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val busyLabel = if (gmail.busy) {
        if (gmail.state == GmailConnectionStateUi.EXPIRED) "重新連接中…" else "連接中…"
    } else {
        null
    }
    if (gmail.message == null && !gmail.retryAvailable && busyLabel == null) return
    Column(
        modifier = modifier.fillMaxWidth().testTag("gmail-message"),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
    ) {
        busyLabel?.let { Body(it) }
        gmail.message?.let { message -> Body(message) }
        if (gmail.retryAvailable) {
            Row(horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
                GmailSmallActionButton(
                    "再試一次",
                    onClick = actions::retryGmailConnect,
                    modifier = Modifier.testTag("gmail-retry"),
                    enabled = !gmail.busy,
                    offline = !online,
                )
                GmailSmallActionButton(
                    "放棄",
                    onClick = actions::abandonGmailConnect,
                    modifier = Modifier.testTag("gmail-abandon"),
                    enabled = !gmail.busy,
                    offline = false,
                )
            }
        }
    }
}

@Composable
internal fun GmailMark() {
    Box(
        Modifier
            .size(32.dp)
            .background(MissyColors.raised, CircleShape)
            .border(MissyBorders.emphasis, MissyColors.borderStrong, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        T1Text("G", MissyType.titleRow, MissyColors.textPrimary)
    }
}

@Composable
private fun EmailBadge() {
    Box(
        Modifier.size(36.dp).background(MissyColors.sunken, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.Rounded.Email, contentDescription = null, tint = MissyColors.textPrimary, modifier = Modifier.size(20.dp))
    }
}

/**
 * 票 #538：商機頁不再顯示「客戶來信」卡，只在 Gmail 授權過期時在往來上方提醒並給重新連接入口。
 * 沒連過的從設定頁連；信件照舊出現在往來時間軸。
 */
@Composable
internal fun GmailExpiredReminder(dealId: String, ui: T1Ui, actions: T1Actions) {
    val gmail = ui.gmail
    if (gmail.state != GmailConnectionStateUi.EXPIRED) return
    val online = ui.sync.online
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(MissyRadii.card))
            .background(MissyColors.raised)
            .border(MissyBorders.glass, MissyColors.borderSubtle, RoundedCornerShape(MissyRadii.card))
            .padding(MissySpacing.x16)
            .testTag("deal-email-expired:$dealId"),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MissySpacing.x12),
        ) {
            EmailBadge()
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                T1Text("Gmail 授權已過期", MissyType.label, MissyColors.highlighterText)
                Meta("重新連接後才會繼續記下客戶來信")
            }
        }
        GmailStatusMessage(gmail, actions, online = online)
        if (!gmail.retryAvailable) {
            GmailActionButton(
                text = if (gmail.busy) "重新連接中…" else "重新連接",
                onClick = actions::connectGmail,
                modifier = Modifier.testTag("gmail-reconnect:$dealId"),
                primary = false,
                enabled = !gmail.busy,
                offline = !online,
            )
        }
    }
}

/**
 * 案子頁的「客戶來信」卡（S5 未連接、S7 過期、已連接三態）。
 * 這張只顯示 Gmail 連接狀態與入口，不讀也不顯示任何信件內容（那是 #61）。
 */
@Composable
internal fun CustomerEmailCard(dealId: String, ui: T1Ui, actions: T1Actions) {
    val gmail = ui.gmail
    val online = ui.sync.online
    when (gmail.state) {
        GmailConnectionStateUi.CONNECTED -> Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = MissySizes.rowMinHeight)
                .clip(RoundedCornerShape(MissyRadii.row))
                .clickable(role = Role.Button, onClick = actions::openSettings)
                .testTag("gmail-card-open-settings:$dealId")
                .padding(vertical = MissySpacing.x8),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MissySpacing.x12),
        ) {
            EmailBadge()
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                T1Text("客戶來信", MissyType.label, MissyColors.textSecondary)
                T1Text("Gmail 已連接", MissyType.titleRow)
                if (gmail.email.isNotBlank()) Meta(gmail.email)
            }
            Icon(
                Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = null,
                tint = MissyColors.iconMuted,
            )
        }

        GmailConnectionStateUi.EXPIRED -> Column(
            Modifier.fillMaxWidth().testTag("deal-email-card:$dealId"),
            verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MissySpacing.x12),
            ) {
                EmailBadge()
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    T1Text("客戶來信", MissyType.titleRow)
                    T1Text("Gmail 授權已過期", MissyType.label, MissyColors.highlighterText)
                }
            }
            GmailStatusMessage(gmail, actions, online = online)
            if (!gmail.retryAvailable) {
                GmailActionButton(
                    text = if (gmail.busy) "重新連接中…" else "重新連接",
                    onClick = actions::connectGmail,
                    modifier = Modifier.testTag("gmail-reconnect:$dealId"),
                    primary = true,
                    enabled = !gmail.busy,
                    offline = !online,
                )
            }
        }

        GmailConnectionStateUi.NOT_CONNECTED -> Column(
            Modifier.fillMaxWidth().testTag("deal-email-card:$dealId"),
            verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MissySpacing.x12),
            ) {
                EmailBadge()
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    T1Text("客戶來信", MissyType.titleRow)
                    Meta("Gmail 未連接")
                }
            }
            Meta(GMAIL_READING_NOTICE)
            GmailStatusMessage(gmail, actions, online = online)
            if (!gmail.retryAvailable) {
                GmailActionButton(
                    text = if (gmail.busy) "連接中…" else "連接 Gmail，讓 Missy 讀這家客戶的來信",
                    onClick = actions::connectGmail,
                    modifier = Modifier.testTag("gmail-connect:$dealId"),
                    primary = true,
                    enabled = !gmail.busy,
                    offline = !online,
                )
            }
        }
    }
}

private enum class DoorbellAction { OPEN_HELPER, RECHECK }

/** 票 #453：設定頁顯示 Gmail 即時通知（門鈴）有沒有在運作與怎麼打開。 */
@Composable
internal fun GmailDoorbellStatusSection(helper: CallHelperView, actions: T1Actions) {
    val canOpen = helper.actionKind == CallHelperActionKind.OPEN_PAIR ||
        helper.actionKind == CallHelperActionKind.OPEN_REPAIR ||
        helper.actionKind == CallHelperActionKind.OPEN_APP
    val fallbackAction = if (canOpen) DoorbellAction.OPEN_HELPER else DoorbellAction.RECHECK
    val state: Triple<String, String, DoorbellAction?> = when {
        helper.kind == CallHelperKind.CHECKING -> Triple("正在確認", "正在確認錄音小 app 狀態。", null)
        helper.kind == CallHelperKind.NOT_INSTALLED ->
            Triple("未安裝", "還沒安裝錄音小 app，目前改由每天 06:00、12:00、18:00 固定檢查。", null)
        helper.kind == CallHelperKind.UPDATE_REQUIRED ->
            Triple("需更新", "請更新錄音小 app，目前改由每天 06:00、12:00、18:00 固定檢查。", null)
        helper.kind == CallHelperKind.UNAVAILABLE_UNTRUSTED ->
            Triple("不可用", "無法確認 V2 錄音小 app 來源，目前改由每天 06:00、12:00、18:00 固定檢查。", DoorbellAction.RECHECK)
        helper.kind == CallHelperKind.UNAVAILABLE_READ_FAILURE ->
            Triple("讀不到", "暫時讀不到錄音小 app 狀態，目前改由每天 06:00、12:00、18:00 固定檢查。", DoorbellAction.RECHECK)
        helper.notificationAccessGranted == true ->
            Triple("運作中", "客戶回信時，網路正常約一分鐘內通知。", null)
        helper.notificationAccessGranted == false ->
            Triple("未開通知讀取", "打開錄音小 app 開啟通知讀取權限即可即時通知；沒開會改由每天固定檢查。", fallbackAction)
        else ->
            Triple("需更新", "目前小 app 版本未回報通知讀取狀態，改由每天 06:00、12:00、18:00 固定檢查。", fallbackAction)
    }
    val (label, detail, action) = state
    Column(
        Modifier.fillMaxWidth().testTag("gmail-doorbell-status"),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x4),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
        ) {
            T1Text("即時通知", MissyType.label, modifier = Modifier.weight(1f))
            Chip(label, MissyColors.sunken, MissyColors.textPrimary)
        }
        Meta(detail)
        when (action) {
            DoorbellAction.OPEN_HELPER -> SmallPillButton(
                "開啟錄音小 app",
                onClick = actions::openCallHelperApp,
                modifier = Modifier.testTag("gmail-doorbell-open-helper"),
            )
            DoorbellAction.RECHECK -> SmallPillButton(
                "重新確認",
                onClick = actions::recheckCallHelper,
                modifier = Modifier.testTag("gmail-doorbell-recheck"),
            )
            null -> Unit
        }
    }
}
