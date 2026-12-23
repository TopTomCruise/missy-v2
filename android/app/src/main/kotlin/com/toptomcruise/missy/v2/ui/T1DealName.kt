package com.toptomcruise.missy.v2.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import com.toptomcruise.missy.v2.data.deal.BrandNameRules
import com.toptomcruise.missy.v2.designsystem.MissyBottomSheet
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissySizes
import com.toptomcruise.missy.v2.designsystem.MissySpacing
import com.toptomcruise.missy.v2.designsystem.MissyType
import com.toptomcruise.missy.v2.designsystem.PrimaryPillButton
import com.toptomcruise.missy.v2.designsystem.noOrphan

/** 票 #367：新增商機只要名稱，現在的狀況選填；改名同一張面板。同名先列出來，仍可照用。 */
@Composable
internal fun DealNameSheet(panel: DealNamePanelView, actions: T1Actions) {
    val creating = panel.dealId == null
    var name by rememberSaveable(panel.token) { mutableStateOf(panel.initialName) }
    var status by rememberSaveable(panel.token) { mutableStateOf("") }
    val same = panel.others.filter { BrandNameRules.sameName(it.shortName, name) }
    MissyBottomSheet(
        title = if (creating) "新增商機" else "改商機名稱",
        onDismissRequest = actions::dismissDealName,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
            Meta(panel.brandName)
            Meta("商機名稱")
            T1Input(
                value = name,
                onValueChange = { name = it },
                placeholder = "輸入商機名稱",
                singleLine = true,
                autoFocus = true,
                readOnly = panel.busy,
                modifier = Modifier.fillMaxWidth().testTag("deal-name-input"),
            )
            if (same.isNotEmpty()) {
                Meta("這個品牌已經有同名的商機")
                BrandCard {
                    same.forEach { deal ->
                        val open = if (creating && !panel.busy) {
                            Modifier.clickable(role = Role.Button) { actions.openDeal(deal.dealId) }
                        } else {
                            Modifier
                        }
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = MissySizes.rowMinHeight)
                                .then(open)
                                .testTag("deal-name-same:${deal.dealId}")
                                .padding(horizontal = MissySpacing.x16, vertical = MissySpacing.x12),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                        ) {
                            T1Text(deal.shortName, MissyType.titleRow, modifier = Modifier.weight(1f))
                            if (creating) {
                                Icon(Icons.Rounded.KeyboardArrowRight, contentDescription = null, tint = MissyColors.iconMuted)
                            }
                        }
                    }
                }
            }
            if (creating) {
                Meta("現在的狀況（選填）")
                T1Input(
                    value = status,
                    onValueChange = { status = it },
                    placeholder = noOrphan("例如：剛通完電話，週五前要給報價"),
                    maxLines = 4,
                    readOnly = panel.busy,
                    modifier = Modifier.fillMaxWidth().testTag("deal-status-input"),
                )
            }
            panel.conflictName?.let {
                Body("這個商機剛在別處改成「$it」。", modifier = Modifier.testTag("deal-name-conflict"))
            }
            panel.error?.let { Body(it, modifier = Modifier.testTag("deal-name-error")) }
            if (!panel.online) Meta("沒有網路，連上後再試", modifier = Modifier.testTag("deal-name-offline"))
            PrimaryPillButton(
                when {
                    creating && panel.busy -> "建立中…"
                    creating -> if (same.isEmpty()) "建立" else "還是建立"
                    panel.busy -> "儲存中…"
                    same.isNotEmpty() -> "還是用這個名稱"
                    else -> "儲存"
                },
                onClick = { actions.submitDealName(name, status) },
                modifier = Modifier.fillMaxWidth().testTag("deal-name-submit"),
                enabled = panel.online && !panel.busy && name.isNotBlank(),
                fill = true,
            )
        }
    }
}
