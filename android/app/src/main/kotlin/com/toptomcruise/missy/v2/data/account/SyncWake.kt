package com.toptomcruise.missy.v2.data.account

/**
 * 叫醒背景同步的原因（票 #152）。由 [Accounts] 依登入序號算出來，不是呼叫端傳旗標進來猜：
 * 「重開」與「重新登入」對背景工作是兩件事，原因只有一個，保留或重排就由這一個值決定。
 */
enum class SyncWake {
    /** App 剛啟動：排著的工作接回來，已經排著的不再疊一個（離線時每開一次不重排一次）。 */
    Startup,

    /** 同一個帳號重新登入（登入過期後登回來、登出後又登回同一個）：工作還在記憶體，直接叫醒。 */
    SwitchBack,

    /** 換了帳號（含先登出再登入另一個）：整組換掉，送出與處理都重新排。 */
    AccountSwitched;

    /**
     * 保留排著的那一個，還是重排一個新的。啟動用保留；切回與換帳號一定重排，
     * 不能讓另一個帳號排著的工作把自己那一次吃掉。
     */
    internal val keepQueued: Boolean get() = this == Startup
}
