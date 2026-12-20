package com.toptomcruise.missy.v2.data.recording

import com.toptomcruise.missy.v2.data.calendar.CalendarStore
import com.toptomcruise.missy.v2.data.calendar.storageString
import com.toptomcruise.missy.v2.data.db.Meeting_label
import com.toptomcruise.missy.v2.data.db.Recording_session
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.domain.MeetingLabels
import com.toptomcruise.missy.v2.data.domain.Retention

internal data class AuthorizedRecordingStart(
    val vault: Vault,
    val session: Recording_session,
)

/**
 * 票 #186：開始錄音的資料層規則，服務與測試共用同一條路。
 * - 新場次：meeting_id 是固定 OccurrenceKey 字串；標題與起訖只從這個帳號的 Vault 行事曆快照查，
 *   查不到或空白就沒有標籤。場次與標籤同一個交易寫入。
 * - 接著錄：沿用既有場次與原標題，不重寫。
 * - 換帳號或登出：開始時的帳號不是現在這個就不寫進任何人的 Vault。
 */
internal object RecordingStart {
    fun beginAuthorized(
        accountWorkspaceId: String?,
        accountVault: Vault?,
        startWorkspaceId: String,
        recordingId: String,
        deviceId: String,
        meetingId: String,
        brandId: String,
        consentVersion: Int,
        nowMs: Long,
    ): AuthorizedRecordingStart? {
        val vault = accountVault?.takeIf { accountWorkspaceId == startWorkspaceId } ?: return null
        return AuthorizedRecordingStart(
            vault = vault,
            session = begin(
                vault = vault,
                recordingId = recordingId,
                workspaceId = startWorkspaceId,
                deviceId = deviceId,
                meetingId = meetingId,
                brandId = brandId,
                consentVersion = consentVersion,
                nowMs = nowMs,
            ),
        )
    }

    fun begin(
        vault: Vault,
        recordingId: String,
        workspaceId: String,
        deviceId: String,
        meetingId: String,
        brandId: String,
        consentVersion: Int,
        nowMs: Long,
    ): Recording_session {
        vault.session(recordingId)?.let { return it }
        val label = meetingLabel(vault, recordingId, meetingId)
        val session = Recording_session(
            recording_id = recordingId,
            workspace_id = workspaceId,
            device_id = deviceId,
            meeting_id = meetingId,
            brand_id = brandId,
            started_at = nowMs,
            ended_at = null,
            duration_ms = 0,
            segment_count = 0,
            consent_version = consentVersion.toLong(),
            audio_expires_at = Retention.audioExpiresAt(nowMs),
            transcript_expires_at = Retention.transcriptExpiresAt(nowMs),
            interrupted_at = null,
        )
        vault.saveSession(session, label)
        return session
    }

    private fun meetingLabel(vault: Vault, recordingId: String, meetingId: String): Meeting_label? {
        val key = meetingId.trim().takeIf { it.isNotEmpty() } ?: return null
        val event = runCatching { CalendarStore(vault).load() }.getOrNull()
            ?.events
            ?.firstOrNull { it.storageString() == key }
            ?: return null
        val title = MeetingLabels.cleanTitle(event.title) ?: return null
        return Meeting_label(
            recording_id = recordingId,
            title = title,
            start_ms = event.startMs,
            end_ms = event.endMs,
        )
    }
}
