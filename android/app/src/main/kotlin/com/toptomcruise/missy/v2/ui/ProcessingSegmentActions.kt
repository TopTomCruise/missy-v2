package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.data.state.MissyRepository
import com.toptomcruise.missy.v2.data.upload.SegmentActionOutcome
import kotlinx.coroutines.CancellationException

/** 票 #503：處理頁失敗段的「重試這段／略過這段繼續」；等雲端受理才改本機，沒送出就留在原卡片可再按。 */
internal class ProcessingSegmentActions(
    private val repository: () -> MissyRepository?,
    private val launch: (suspend () -> Unit) -> Unit,
    private val rebuild: () -> Unit,
    private val notify: (String) -> Unit,
) {
    fun retry(recordingId: String, index: Int) = run(recordingId, index, retry = true)

    fun skip(recordingId: String, index: Int) = run(recordingId, index, retry = false)

    private fun run(recordingId: String, index: Int, retry: Boolean) {
        val data = repository() ?: return
        launch {
            val outcome = try {
                if (retry) data.retrySegment(recordingId, index) else data.skipSegment(recordingId, index)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                SegmentActionOutcome.Failed
            }
            when (outcome) {
                SegmentActionOutcome.Accepted -> Unit
                SegmentActionOutcome.Offline -> notify("現在沒有網路，還沒有送出，請再試一次")
                SegmentActionOutcome.Failed -> notify("沒有送出，請再試一次")
            }
            rebuild()
        }
    }
}
