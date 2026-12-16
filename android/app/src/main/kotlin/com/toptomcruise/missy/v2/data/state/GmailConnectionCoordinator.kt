package com.toptomcruise.missy.v2.data.state

import com.toptomcruise.missy.v2.GmailConnection
import com.toptomcruise.missy.v2.GmailConnectionState
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.CloudApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

/**
 * 票 #60：Gmail 連接狀態的唯一資料入口。狀態只在記憶體，不在本機另存（雲端 GET 是唯一真相）。
 * 一次連接嘗試的 client_mutation_id 與一次性授權碼也只放記憶體；失敗可重試時留著原碼與原 id，
 * 重送不再向 Google 要第二個授權碼。不碰離線佇列、不寫資料庫、不記 log。
 */
internal class GmailConnectionCoordinator(
    private val api: CloudApi,
    private val newId: () -> String = { "cm_" + UUID.randomUUID().toString().replace("-", "") },
) {
    private val lock = Any()
    private val writeMutex = Mutex()
    private val _connection = MutableStateFlow(GmailConnectionUi())
    val connection: StateFlow<GmailConnectionUi> = _connection.asStateFlow()

    /** 只放記憶體：重送同一個 id 與授權碼；成功或明確被拒就丟掉。 */
    private data class PendingConnect(val clientMutationId: String, val serverAuthCode: String)

    private var pending: PendingConnect? = null
    private var inFlight = false
    /** 寫入開始與結束都 +1；比它早開始的 GET 回應一律不套用，不會蓋掉剛完成的連接。 */
    private var mutationEpoch = 0L
    private var refreshSeq = 0L

    fun hasRetry(): Boolean = synchronized(lock) { pending != null }

    fun discardPending() {
        synchronized(lock) {
            if (!inFlight) pending = null
        }
    }

    suspend fun refresh(): Boolean {
        val (epoch, seq) = synchronized(lock) { mutationEpoch to ++refreshSeq }
        val remote = try {
            api.gmailConnection()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return false
        }
        return synchronized(lock) {
            if (epoch != mutationEpoch || seq != refreshSeq) return false
            applyLocked(remote)
            true
        }
    }

    suspend fun connect(serverAuthCode: String): GmailConnectResult = writeMutex.withLock {
        val attempt = synchronized(lock) {
            PendingConnect(newId(), serverAuthCode).also { pending = it }
        }
        send(attempt)
    }

    /** 沒有等重試的嘗試就回 null；有的話用同一個 client_mutation_id 與同一個授權碼重送。 */
    suspend fun retry(): GmailConnectResult? = writeMutex.withLock {
        val attempt = synchronized(lock) { pending } ?: return@withLock null
        send(attempt)
    }

    suspend fun disconnect(): GmailDisconnectResult = writeMutex.withLock {
        synchronized(lock) { mutationEpoch++ }
        val remote = try {
            api.disconnectGmail()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: ApiException) {
            synchronized(lock) { mutationEpoch++ }
            return@withLock GmailDisconnectResult.Failed(
                failure = classifyDisconnect(error),
                retryable = error.retryable && !error.isUnauthorized,
            )
        } catch (_: Exception) {
            synchronized(lock) { mutationEpoch++ }
            return@withLock GmailDisconnectResult.Failed(GmailConnectFailure.OTHER, retryable = false)
        }
        synchronized(lock) {
            mutationEpoch++
            refreshSeq++
            pending = null
            applyLocked(remote)
        }
        GmailDisconnectResult.Disconnected
    }

    private suspend fun send(attempt: PendingConnect): GmailConnectResult {
        synchronized(lock) {
            mutationEpoch++
            inFlight = true
        }
        val remote: GmailConnection = try {
            api.connectGmail(attempt.clientMutationId, attempt.serverAuthCode)
        } catch (cancelled: CancellationException) {
            synchronized(lock) {
                mutationEpoch++
                inFlight = false
            }
            throw cancelled
        } catch (error: ApiException) {
            val failure = classifyConnect(error)
            val retryable = failure == GmailConnectFailure.NETWORK
            synchronized(lock) {
                mutationEpoch++
                inFlight = false
                if (!retryable) pending = null
            }
            return GmailConnectResult.Failed(failure, retryable)
        } catch (_: Exception) {
            synchronized(lock) {
                mutationEpoch++
                inFlight = false
                pending = null
            }
            return GmailConnectResult.Failed(GmailConnectFailure.OTHER, retryable = false)
        }
        return synchronized(lock) {
            mutationEpoch++
            refreshSeq++
            inFlight = false
            applyLocked(remote)
            when (remote.state) {
                GmailConnectionState.GMAIL_CONNECTION_STATE_CONNECTED -> {
                    pending = null
                    GmailConnectResult.Connected(remote.googleAccountEmail)
                }
                // 雲端只有「少了讀信權限」會用 200 回未連接：不當成已連接，也不要留碼自動重送。
                GmailConnectionState.GMAIL_CONNECTION_STATE_NOT_CONNECTED,
                GmailConnectionState.GMAIL_CONNECTION_STATE_UNSPECIFIED,
                -> {
                    pending = null
                    GmailConnectResult.Failed(GmailConnectFailure.MISSING_READ_SCOPE, retryable = false)
                }
                else -> {
                    pending = null
                    GmailConnectResult.Failed(GmailConnectFailure.OTHER, retryable = false)
                }
            }
        }
    }

    private fun applyLocked(remote: GmailConnection) {
        val ui = GmailConnectionUi(
            state = when (remote.state) {
                GmailConnectionState.GMAIL_CONNECTION_STATE_CONNECTED -> GmailConnectionStateUi.CONNECTED
                GmailConnectionState.GMAIL_CONNECTION_STATE_EXPIRED -> GmailConnectionStateUi.EXPIRED
                else -> GmailConnectionStateUi.NOT_CONNECTED
            },
            email = when (remote.state) {
                GmailConnectionState.GMAIL_CONNECTION_STATE_CONNECTED,
                GmailConnectionState.GMAIL_CONNECTION_STATE_EXPIRED,
                -> remote.googleAccountEmail
                else -> ""
            },
        )
        _connection.value = ui
    }

    private fun classifyConnect(error: ApiException): GmailConnectFailure = when {
        error.isUnauthorized -> GmailConnectFailure.UNAUTHORIZED
        error.status == 403 || error.code == "forbidden" -> GmailConnectFailure.WRONG_ACCOUNT
        error.status == 400 || error.code == "bad_request" -> GmailConnectFailure.INVALID_CODE
        error.retryable -> GmailConnectFailure.NETWORK
        else -> GmailConnectFailure.OTHER
    }

    private fun classifyDisconnect(error: ApiException): GmailConnectFailure = when {
        error.isUnauthorized -> GmailConnectFailure.UNAUTHORIZED
        error.retryable -> GmailConnectFailure.NETWORK
        else -> GmailConnectFailure.OTHER
    }
}
