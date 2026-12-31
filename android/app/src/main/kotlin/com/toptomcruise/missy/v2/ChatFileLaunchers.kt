package com.toptomcruise.missy.v2

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import com.toptomcruise.missy.v2.data.chat.ChatFiles
import com.toptomcruise.missy.v2.ocr.CardOcrFiles
import com.toptomcruise.missy.v2.ui.ChatFileController
import java.io.File
import java.util.UUID

/**
 * 票 #527：對話裡「拍照」「選照片」「選檔案」「用說的」要用到的系統畫面與權限。
 * 要在 Activity 開始前建好（當成欄位）；[connect] 每次重建畫面都接一次。
 */
internal class ChatFileLaunchers(
    private val activity: ComponentActivity,
    private val files: () -> ChatFileController,
) {
    /** 開系統相機、選照片、要權限那一刻登入的是誰；回來時換了帳號就不收。 */
    private var owner: String? = null

    init {
        activity.savedStateRegistry.registerSavedStateProvider(STATE) { Bundle().apply { putString(OWNER, owner) } }
        // 畫面重建（系統回收）後，結果回來前先把「是誰開的」讀回來。
        activity.addOnContextAvailableListener {
            owner = activity.savedStateRegistry.consumeRestoredStateForKey(STATE)?.getString(OWNER)
        }
    }

    private val cameraPermission = activity.registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!sameOwner()) return@registerForActivityResult
        if (granted) openCamera() else files().cameraDenied()
    }
    private val camera = activity.registerForActivityResult(ActivityResultContracts.TakePicture()) { taken ->
        val photo = ChatFiles.cameraPhoto(activity.cacheDir, files().pendingPhoto)
        files().pendingPhoto = null
        if (sameOwner() && taken && photo != null && photo.length() > 0) {
            files().take("照片.jpg", photo.length(), { photo.inputStream() }) { photo.delete() }
        } else {
            photo?.delete()
        }
    }
    private val picker = activity.registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (sameOwner()) uri?.let(::picked)
    }
    private val document = activity.registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (sameOwner()) uri?.let(::picked)
    }
    private val microphone = activity.registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!sameOwner()) return@registerForActivityResult
        if (granted) files().recordVoice() else files().microphoneDenied()
    }

    fun connect() {
        files().camera = {
            owner = files().owner()
            if (activity.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                openCamera()
            } else {
                cameraPermission.launch(Manifest.permission.CAMERA)
            }
        }
        files().photos = {
            owner = files().owner()
            runCatching { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
        }
        files().documents = {
            owner = files().owner()
            // 只列真的讀得了的格式。
            runCatching { document.launch(arrayOf("application/pdf", "image/*")) }
        }
        files().microphone = {
            owner = files().owner()
            microphone.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    private fun sameOwner() = owner != null && owner == files().owner()

    private fun openCamera() {
        val directory = ChatFiles.cameraDirectory(activity.cacheDir).apply { mkdirs() }
        // 上次相機開著時 App 被關掉留下的。
        directory.listFiles()?.forEach { it.delete() }
        val photo = File(directory, "${UUID.randomUUID()}.jpg")
        files().pendingPhoto = photo
        runCatching { camera.launch(CardOcrFiles.uriFor(activity, photo)) }
            .onFailure {
                files().pendingPhoto = null
                files().cameraUnavailable()
            }
    }

    private fun picked(uri: Uri) {
        var name = "檔案"
        var bytes: Long? = null
        runCatching {
            activity.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use {
                if (it.moveToFirst()) {
                    it.getString(0)?.takeIf(String::isNotBlank)?.let { found -> name = found }
                    if (!it.isNull(1)) bytes = it.getLong(1)
                }
            }
        }
        files().take(name, bytes, { activity.contentResolver.openInputStream(uri) })
    }

    private companion object {
        const val STATE = "chat_file_launch"
        const val OWNER = "owner"
    }
}
