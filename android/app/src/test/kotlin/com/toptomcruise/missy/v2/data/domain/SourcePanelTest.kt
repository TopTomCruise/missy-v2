package com.toptomcruise.missy.v2.data.domain

import com.toptomcruise.missy.v2.SourceAvailability
import com.toptomcruise.missy.v2.localSourceRef
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class SourcePanelTest {
    private val now = 1_700_000_000_000L
    private val ref = localSourceRef {
        deviceId = "device_record_phone"
        recordingId = "rec_1"
        startMs = 0
        endMs = 1000
        localDigest = "sha256:abc"
        excerpt = "總部這邊就能簽"
    }

    @Test
    fun `E1 原音還在就給播放`() {
        val result = SourcePanel.resolve(ref, "device_record_phone", true, true, now + 1000, now + 1000, now)
        assertEquals(SourceAvailability.SOURCE_AVAILABILITY_LOCAL_AUDIO, result.availability)
        assertEquals(now + 1000, result.expiresAtMs)
    }

    @Test
    fun `E2 原音過期但逐字稿還在`() {
        val result = SourcePanel.resolve(ref, "device_record_phone", audioExists = false, transcriptExists = true, audioExpiresAtMs = now - 1, transcriptExpiresAtMs = now + 1000, nowMs = now)
        assertEquals(SourceAvailability.SOURCE_AVAILABILITY_AUDIO_EXPIRED, result.availability)
        assertEquals(now + 1000, result.expiresAtMs)
    }

    @Test
    fun `E3 都過期只剩結構化筆記`() {
        val result = SourcePanel.resolve(ref, "device_record_phone", false, false, now - 1, now - 1, now)
        assertEquals(SourceAvailability.SOURCE_AVAILABILITY_TRANSCRIPT_EXPIRED, result.availability)
        assertEquals("總部這邊就能簽", result.excerpt)
    }

    @Test
    fun `E4 不是原錄音手機`() {
        val result = SourcePanel.resolve(ref, "device_other", true, true, now + 1000, now + 1000, now)
        assertEquals(SourceAvailability.SOURCE_AVAILABILITY_OTHER_DEVICE, result.availability)
        assertEquals(null, result.expiresAtMs)
        assertEquals("總部這邊就能簽", result.excerpt)
    }

    @Test
    fun `原音檔存在但已到期不能播放`() {
        val result = SourcePanel.resolve(ref, "device_record_phone", true, true, now - 1, now + 1000, now)
        assertEquals(SourceAvailability.SOURCE_AVAILABILITY_AUDIO_EXPIRED, result.availability)
    }
}
