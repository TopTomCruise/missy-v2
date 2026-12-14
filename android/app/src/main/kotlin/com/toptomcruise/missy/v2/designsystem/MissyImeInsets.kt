package com.toptomcruise.missy.v2.designsystem

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * 軟體鍵盤（IME）目前佔掉的高度與「是否開著」。
 *
 * 由共用骨架 [com.toptomcruise.missy.v2.ui.T1InsetsFrame] 提供，頁面與面板都讀同一份：
 * 有游標的欄位靠這兩個值把自己和它的送出鍵捲進可見範圍，翻頁與手勢也靠它停手。
 */
val LocalMissyImeBottom = compositionLocalOf { 0.dp }

val LocalMissyImeVisible = compositionLocalOf { false }

/**
 * 可捲動畫面在鍵盤開著時的底部留白：**放在 `verticalScroll` 外側**，
 * 把捲動視窗縮到鍵盤上方。游標那一行與它的送出鍵才捲得到，
 * `bringIntoView` 也以鍵盤上方當可見底線；放在內側只會多一段空白，游標仍會被鍵盤蓋住。
 */
@Composable
fun Modifier.missyImeRoom(): Modifier = padding(bottom = LocalMissyImeBottom.current)
