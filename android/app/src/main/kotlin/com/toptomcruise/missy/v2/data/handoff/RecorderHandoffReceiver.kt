package com.toptomcruise.missy.v2.data.handoff

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import com.toptomcruise.missy.v2.ContainerOwner
import com.toptomcruise.missy.v2.data.account.AccountData
import com.toptomcruise.missy.v2.data.recording.RecorderState
import com.toptomcruise.missy.v2.data.state.GmailConnectionStateUi
import java.time.Instant
import kotlinx.coroutines.runBlocking

/**
 * 助手（小 app）交接的唯一入口：簽章權限 + 顯式廣播（manifest 上 android:permission）。
 * 廣播進來時 App 可能完全沒開著，所以接收器自己把 bytes 複製完、寫進金庫、才回 ACK；
 * 沒登入就先拒絕，助手保留那一份，之後重送（重開 App 會主動叫它補送）。
 *
 * 這一條路不動麥克風：V2 的收音只有使用者自己按的那一個 Service，通話期間不會長出錄音畫面。
 */
class RecorderHandoffReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != HandoffProtocol.ACTION_HANDOFF &&
            action != HandoffProtocol.ACTION_CALL_STARTED &&
            action != HandoffProtocol.ACTION_NOTIFICATION_HANDOFF
        ) return
        val payload = intent.getStringExtra(HandoffProtocol.EXTRA_PAYLOAD)
        val appContext = context.applicationContext
        val pending = goAsync()
        Thread({
            try {
                when (action) {
                    HandoffProtocol.ACTION_HANDOFF -> handleHandoff(appContext, payload)
                    HandoffProtocol.ACTION_CALL_STARTED -> handleCallStart(appContext, payload)
                    HandoffProtocol.ACTION_NOTIFICATION_HANDOFF -> handleDoorbell(container(appContext)?.account, payload)
                }
            } catch (failure: Exception) {
                Log.w(TAG, "handoff: ${failure.javaClass.simpleName}")
            } finally {
                pending.finish()
            }
        }, "missy-handoff").start()
    }

    internal fun handleHandoff(context: Context, payload: String?) {
        // 助手重送與第一次可能同時到：檢查收據、複製、寫入不能交錯。
        synchronized(RecorderHandoffReceiver::class.java) {
            when (val step = HandoffIntake.of(payload)) {
                is HandoffIntake.Step.Bad -> {
                    // 壞掉的也回一句，否則助手會一直重送同一份。
                    step.handoffId?.let { ack(context, it, HandoffProtocol.STATUS_REJECTED, HandoffAck.BAD_PAYLOAD) }
                }
                is HandoffIntake.Step.Oversized -> {
                    // 第二十五段不是一般壞 payload：要留下 TOO_MANY_SEGMENTS 的收據，
                    // 助手才知道為什麼不收，也不會刪掉唯一的完整原檔。
                    val account = container(context)?.account
                    if (account == null) {
                        ack(context, step.handoffId, HandoffProtocol.STATUS_REJECTED, HandoffAck.NOT_SIGNED_IN)
                        return
                    }
                    val (status, problem) = HandoffAck.of(account.repository.rejectCallHandoff(step.handoffId))
                    ack(context, step.handoffId, status, problem)
                }
                is HandoffIntake.Step.Accept -> {
                    val account = container(context)?.account
                    if (account == null) {
                        // 沒登入不是壞掉：助手保留那一份，等下一次重送。
                        ack(context, step.handoff.handoffId, HandoffProtocol.STATUS_REJECTED, HandoffAck.NOT_SIGNED_IN)
                        return
                    }
                    val verifiedName = VerifiedCallerName.read(payload, step.handoff)
                    val verifiedPhone = VerifiedCallerName.readPhone(payload, step.handoff)
                    val verifiedLine = VerifiedCallerName.readLineName(payload, step.handoff)
                    val appName = VerifiedCallerName.readAppName(payload, step.handoff)
                    val result = account.repository.acceptCallHandoff(
                        step.handoff,
                        open = { uri -> runCatching { context.contentResolver.openInputStream(Uri.parse(uri)) }.getOrNull() },
                        verifiedCallerName = verifiedName,
                        verifiedPhoneNumber = verifiedPhone,
                        verifiedLineName = verifiedLine,
                        appCallerName = appName,
                    )
                    val (status, problem) = HandoffAck.of(result)
                    ack(context, step.handoff.handoffId, status, problem)
                }
            }
        }
    }

    /** 票 #453：門鈴只代表「去查一下」；真正是誰與要不要響交給既有讀信與 MailNotice。不記信件線索到 log。 */
    internal fun handleDoorbell(account: AccountData?, payload: String?) {
        val hint = HandoffProtocol.parseGmailHint(payload) ?: return
        val active = account ?: return
        val connected =
            active.repository.gmailConnection.value.state == GmailConnectionStateUi.CONNECTED ||
                runCatching { active.vault.setting("gmail_connected_hint") }.getOrNull() == "1"
        if (!connected) return
        runBlocking {
            val checked = runCatching { active.api.checkMailDoorbell(hint.email, hint.name, hint.stacked) }.getOrNull()
                ?: return@runBlocking
            if (!checked.checked && checked.read <= 0) return@runBlocking
            val waiting = runCatching { active.api.waitingMails().mailsList }.getOrNull() ?: return@runBlocking
            active.rescheduleNow(waiting, active.mailReplies?.nextCheckAtMs())
        }
    }

    /**
     * S-152 屏障：助手在開始錄音前問 V2「你那邊有在錄嗎」。
     * V2 只有使用者自己按的會議錄音；沒有在錄就回 NO_MEETING（助手可以錄這通電話），
     * 正在錄就回 RECORDING（助手這通不錄，避免兩邊搶同一路音訊）。
     */
    private fun handleCallStart(context: Context, payload: String?) {
        val parsed = HandoffProtocol.parseCallStart(payload)
        if (parsed is HandoffProtocol.Parsed.Invalid) return
        val call = (parsed as HandoffProtocol.Parsed.Ok).value
        if (call.remainingMillis(Instant.now()) == 0L) return
        val status = if (RecorderState.capturing) HandoffProtocol.CALL_START_RECORDING else HandoffProtocol.CALL_START_IDLE
        send(context, HandoffProtocol.ACTION_CALL_START_ACK, HandoffProtocol.callStartAck(call.handoffId, status))
    }

    private fun ack(context: Context, handoffId: String, status: String, problem: String?) {
        send(context, HandoffProtocol.ACTION_HANDOFF_ACK, HandoffProtocol.ack(handoffId, status, problem))
    }

    private fun send(context: Context, action: String, payload: String) {
        val intent = Intent(action)
            .setComponent(ComponentName(HandoffProtocol.HELPER_PACKAGE, HandoffProtocol.HELPER_RECEIVER))
            .putExtra(HandoffProtocol.EXTRA_PAYLOAD, payload)
        // 小 app 的接收器自己宣告簽章權限，這裡只送；不是它簽章的就收不到。
        runCatching { context.sendBroadcast(intent) }
            .onFailure { Log.w(TAG, "handoff: 回覆送不出去（${it.javaClass.simpleName}）") }
    }

    private fun container(context: Context) = (context.applicationContext as? ContainerOwner)?.container

    private companion object {
        const val TAG = "MissyHandoff"
    }
}

/** 收下結果 → 回覆助手的狀態；助手只認 STORED／DUPLICATE／REJECTED。 */
object HandoffAck {
    const val NOT_SIGNED_IN = "NOT_SIGNED_IN"
    const val BAD_PAYLOAD = "BAD_PAYLOAD"
    const val OTHER_ACCOUNT = "OTHER_ACCOUNT"

    fun of(result: CallHandoffResult): Pair<String, String?> = when (result) {
        is CallHandoffResult.Stored -> HandoffProtocol.STATUS_STORED to null
        // 沒有音訊可整理：助手可以收掉那一份，V2 沒有要多一場空的。
        CallHandoffResult.NoAudio -> HandoffProtocol.STATUS_STORED to null
        is CallHandoffResult.Rejected -> HandoffProtocol.STATUS_REJECTED to result.reason
        // 換了帳號：這一份還在這裡等原帳號，助手留著原檔，換回去重送就能收下。
        CallHandoffResult.OtherAccount -> HandoffProtocol.STATUS_REJECTED to HandoffAck.OTHER_ACCOUNT
    }
}

/**
 * 重開 App 時把還沒交接完的段補收回來：叫助手立刻把它手上還留著的交接再送一次。
 * 沒有安裝助手就什麼都不做（V2 沒有通話錄音來源）。
 */
object HandoffResend {
    /**
     * 不先查安裝狀態：兩邊 targetSdk 都是 36，沒有 `<queries>` 宣告時
     * `getPackageInfo` 對已安裝的小 app 也會回查無；補送因此漏掉，助手手上的原音就沒人收。
     * 顯式廣播只有同簽章且宣告了這個接收器的小 app 收得到，送給沒安裝的元件由系統直接丟棄。
     */
    fun requestPending(context: Context) {
        val intent = Intent(HandoffProtocol.ACTION_RESEND)
            .setComponent(ComponentName(HandoffProtocol.HELPER_PACKAGE, HandoffProtocol.HELPER_RECEIVER))
        runCatching { context.sendBroadcast(intent) }
    }
}
