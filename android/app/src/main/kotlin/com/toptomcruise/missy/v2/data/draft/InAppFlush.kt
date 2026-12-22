package com.toptomcruise.missy.v2.data.draft

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 復原窗到期時在 App 內直接試送（票 #98、#106）。系統排程要「有網路」才醒，只靠它的話斷網時沒有人送，
 * 畫面停在像做好了的樣子，連回網路又自己補送。這裡到點就試，斷網就照共用規則回原狀、留重試。
 * 系統排程照舊排著（App 退到背景時由它叫醒）；兩邊走同一個 [flush]，同一筆只送一次。
 */
internal class InAppFlush(
    private val scope: CoroutineScope,
    private val isCurrentAccount: () -> Boolean,
    private val flush: suspend () -> Long?,
) {
    fun schedule(delayMs: Long) {
        scope.launch(Dispatchers.IO) {
            var wait = delayMs
            while (true) {
                delay(wait.coerceAtLeast(MIN_TICK_MS))
                // 已經登出或換帳號：不拿現在的登入狀態送上一個帳號的動作。
                if (!isCurrentAccount()) return@launch
                wait = try {
                    // 計時器比牆上時鐘早醒時那一筆還沒到期：照回傳的時間再睡，不能就此沒人送。
                    flush() ?: return@launch
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // 登入失效之類：那一筆已由各自的送出路徑停在失敗，這裡不重打。
                    return@launch
                }
            }
        }
    }

    private companion object {
        const val MIN_TICK_MS = 100L
    }
}
