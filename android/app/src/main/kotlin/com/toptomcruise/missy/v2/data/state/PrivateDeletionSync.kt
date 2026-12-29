package com.toptomcruise.missy.v2.data.state

import com.toptomcruise.missy.v2.DeletePrivateDraft
import com.toptomcruise.missy.v2.DraftDeletionScope
import com.toptomcruise.missy.v2.MutationRef
import com.toptomcruise.missy.v2.data.db.DELETION_KIND_DRAFT
import com.toptomcruise.missy.v2.data.db.DELETION_KIND_SILENT
import com.toptomcruise.missy.v2.data.db.PrivateCloudDeletion
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.draft.MutationSyncNext
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.data.net.ProtoJson
import com.toptomcruise.missy.v2.data.platform.NetworkMonitor
import com.toptomcruise.missy.v2.designsystem.MissySnackbarTiming
import java.util.concurrent.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 票 #415：叫雲端刪掉私人通話那份草稿，以及從它整理出的內容。
 *
 * 這是「結果不明不自動重送」的例外（任務指定）：刪的是私人資料、使用者已經確認過，雲端用同一個
 * 刪除編號認出重送，所以沒收到回覆就照原編號再送，直到雲端回覆刪好為止。
 */
class PrivateDeletionSync(
    private val vault: Vault,
    private val api: CloudApi?,
    private val workspaceId: String,
    private val connectivity: NetworkMonitor,
    private val stillOwnsAccount: () -> Boolean,
) {
    private val running = Mutex()

    suspend fun run(): MutationSyncNext = running.withLock {
        var next: MutationSyncNext =
            if (vault.cloudDeletions.hasUndoable()) {
                MutationSyncNext.Schedule(MissySnackbarTiming.UNDOABLE_MILLIS)
            } else {
                MutationSyncNext.Done
            }
        val cloud = api ?: return@withLock next
        for (deletion in vault.cloudDeletions.pending()) {
            // 換了帳號就停：這一份記號只能用原帳號的登入送。
            if (!stillOwnsAccount()) break
            if (!connectivity.isOnlineNow()) return@withLock MutationSyncNext.Backoff
            if (!vault.cloudDeletions.markSending(deletion)) continue
            try {
                if (deletion.deletionKind == DELETION_KIND_DRAFT || deletion.deletionKind == DELETION_KIND_SILENT) {
                    cloud.deleteDraft(deletion.recordingId, body(deletion))
                } else {
                    cloud.deletePrivateDraft(deletion.recordingId, body(deletion))
                }
                vault.cloudDeletions.markConfirmed(deletion)
            } catch (failure: ApiException) {
                // 舊雲端沒有這個端點：記號留著，下次喚醒再送。
                if (failure.code == "unsupported_action" && !deletion.sentBefore) {
                    vault.cloudDeletions.markNotSent(deletion)
                }
                if (failure.retryable) next = MutationSyncNext.Backoff
            } catch (failure: CancellationException) {
                throw failure
            } catch (_: Exception) {
                // 讀不懂的回覆（例如公共 Wi-Fi 的登入頁）＝結果不明，之後照原編號再送。
                next = MutationSyncNext.Backoff
            }
        }
        next
    }

    private fun body(deletion: PrivateCloudDeletion): String {
        val request = DeletePrivateDraft.newBuilder()
            .setMutation(
                MutationRef.newBuilder()
                    .setWorkspaceId(workspaceId)
                    .setClientMutationId(deletion.deletionId)
                    .setEntityId(deletion.recordingId)
                    .setBaseRevision(0),
            )
        if (deletion.deletionKind == DELETION_KIND_DRAFT || deletion.deletionKind == DELETION_KIND_SILENT) {
            request.setScope(DraftDeletionScope.DRAFT_DELETION_SCOPE_DRAFT_ONLY)
        }
        return ProtoJson.write(request.build())
    }
}
