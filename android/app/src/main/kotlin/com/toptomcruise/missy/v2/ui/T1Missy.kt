package com.toptomcruise.missy.v2.ui

import androidx.compose.runtime.Composable

/**
 * 按下 Missy 打開的東西（票 #374：對話）。[picking]＝「更新狀況」正在選商機，[brands] 只放有商機的品牌。
 */
data class MissyView(
    val chat: ChatView = ChatView(),
    val picking: Boolean = false,
    val brands: List<BrandPickerBrand> = emptyList(),
)

/** 按下 Missy 打開的東西只畫在這裡；每一頁的入口都只呼叫 [T1Actions.openMissy]。 */
@Composable
internal fun MissySheet(missy: MissyView, actions: T1Actions, notice: @Composable () -> Unit = {}) {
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
            title = "選商機",
            allowAdd = false,
        )
    } else {
        MissyChatSheet(missy.chat, actions, notice)
    }
}
