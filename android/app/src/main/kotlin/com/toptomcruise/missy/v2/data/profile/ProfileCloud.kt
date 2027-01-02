package com.toptomcruise.missy.v2.data.profile

import com.toptomcruise.missy.v2.UpdateUserProfileRequest
import com.toptomcruise.missy.v2.UserProfile
import com.toptomcruise.missy.v2.UserProfileAudioResult
import com.toptomcruise.missy.v2.UserProfileChange
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.data.net.ProtoJson
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 四欄合計上限，和雲端 `MAX_PROFILE_CHARS` 同一個數字。 */
const val MAX_PROFILE_CHARS = 2000

/** 寫一次自我介紹的結果。 */
sealed interface ProfileWrite {
    data class Saved(val profile: UserProfile) : ProfileWrite

    /** 別處改過了：這次整批沒寫。 */
    data object Conflict : ProfileWrite

    data class Failed(val message: String) : ProfileWrite
}

/**
 * 票 #495：自我介紹在手機上的那一份（只是快取，正本在雲端）和還沒送完的錄音。
 * 錄音放在帳號自己的資料夾，聽懂並寫好就刪；沒成功留著可重送，到期由 [clearExpired] 清。
 */
class ProfileCloud internal constructor(
    private val vault: Vault,
    private val workspaceId: String,
    private val api: CloudApi?,
    private val filesDir: File,
) {
    private val key get() = "profile:$workspaceId"

    fun cached(): UserProfile = runCatching {
        UserProfile.newBuilder().also { ProtoJson.parseInto(checkNotNull(vault.setting(key)), it) }.build()
    }.getOrDefault(UserProfile.getDefaultInstance())

    /** 雲端回來的那一份（對話帶的、寫完回的）。 */
    fun remember(profile: UserProfile) = vault.setSetting(key, ProtoJson.write(profile))

    suspend fun write(changes: List<UserProfileChange>, mutationId: String): ProfileWrite {
        val cloud = api ?: return ProfileWrite.Failed("現在不能改")
        return try {
            val request = UpdateUserProfileRequest.newBuilder().setClientMutationId(mutationId).addAllChanges(changes).build()
            ProfileWrite.Saved(cloud.updateProfile(request).also(::remember))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: ApiException) {
            if (error.status != 409) return ProfileWrite.Failed(error.message.orEmpty())
            refresh()
            ProfileWrite.Conflict
        } catch (_: Exception) {
            ProfileWrite.Failed("連不上雲端")
        }
    }

    /** 撞到別處的改動：抓最新那一份，卡片和面板才不會一直拿舊值比。抓不到就留著舊的。 */
    private suspend fun refresh() {
        try {
            api?.currentProfile()?.let(::remember)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
        }
    }

    fun recording(recordingId: String): File = File(filesDir, "$DIRECTORY/$workspaceId/$recordingId.wav")

    /** 讀檔和上傳；失敗丟例外，檔案原封不動。 */
    suspend fun listen(recordingId: String, field: String? = null): UserProfileAudioResult {
        val cloud = api ?: throw ApiException("unsupported_action", 400, "現在不能送錄音")
        val wav = withContext(Dispatchers.IO) { recording(recordingId).readBytes() }
        return if (field == null) cloud.profileAudio(wav) else cloud.profileAudio(wav, field)
    }

    companion object {
        private const val DIRECTORY = "profile-audio"

        /** 和其他原音同一個保留期。 */
        fun clearExpired(filesDir: File, nowMs: Long, keepMs: Long) {
            File(filesDir, DIRECTORY).walkBottomUp().filter { it.isFile && it.lastModified() < nowMs - keepMs }.forEach { it.delete() }
        }
    }
}
