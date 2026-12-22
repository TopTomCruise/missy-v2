package com.toptomcruise.missy.v2.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import com.toptomcruise.missy.v2.designsystem.MissyBottomSheet

/** 票 #342：Missy 面板。[picking] = 正在選要更新狀況的案子，[brands] 只放有案子的品牌。 */
data class MissyMenuView(
    val recording: Boolean = false,
    /** 上一場中斷還沒處理：這時不能開新的一場，第一列改成接著錄。 */
    val interrupted: Boolean = false,
    val canUpdateStatus: Boolean = false,
    val picking: Boolean = false,
    val brands: List<BrandPickerBrand> = emptyList(),
)

/** 按下 Missy 打開的東西只畫在這裡；每一頁的入口都只呼叫 [T1Actions.openMissy]。 */
@Composable
internal fun MissySheet(missy: MissyMenuView, actions: T1Actions) {
    if (missy.picking) {
        BrandPickerSheet(
            brands = missy.brands,
            currentBrandId = "",
            // 只是挑一個案子走過去，沒網路一樣能挑。
            online = true,
            sameBrandEnabled = true,
            onPickBrand = {},
            onPickDeal = actions::missyPickDeal,
            onDismiss = actions::closeMissy,
            title = "選案子",
            allowAdd = false,
        )
    } else {
        MissyBottomSheet(title = "Missy", onDismissRequest = actions::closeMissy) {
            MoreRow(
                when {
                    missy.recording -> "回到錄音"
                    missy.interrupted -> "接著錄上一場"
                    else -> "開始錄音"
                },
                modifier = Modifier.testTag("missy-record"),
                onClick = actions::missyRecord,
            )
            if (missy.canUpdateStatus) {
                MoreRow("更新狀況", modifier = Modifier.testTag("missy-status"), onClick = actions::missyUpdateStatus)
            }
        }
    }
}
