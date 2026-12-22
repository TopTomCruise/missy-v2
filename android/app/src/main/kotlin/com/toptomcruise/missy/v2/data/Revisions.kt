package com.toptomcruise.missy.v2.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/** 畫面失效版號的唯一加法入口（票 #317）：多條執行緒同時加，一次都不能少，少了畫面就漏掉一次重畫。 */
internal fun MutableStateFlow<Long>.bumpRevision() = update { it + 1 }
