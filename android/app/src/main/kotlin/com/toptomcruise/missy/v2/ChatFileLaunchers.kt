package com.toptomcruise.missy.v2

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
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
 * 票 #527：對話裡「拍照」「選照片」「用說的」要用到的系統畫面與權限。
 * 要在 Activity 開始前建好（當成欄位）；[connect] 每次重建畫面都接一次。
 */
internal class ChatFileLaunchers(
    private val activity: ComponentActivity,
    private val files: () -> ChatFileController,
) {
    private val cameraPermission = activity.registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) openCamera() else files().cameraDenied()
    }
    private val camera = activity.registerForActivityResult(ActivityResultContracts.TakePicture()) { taken ->
        val photo = ChatFiles.cameraPhoto(activity.cacheDir, files().pendingPhoto)
        files().pendingPhoto = null
        if (taken && photo != null && photo.length() > 0) {
            files().take("照片.jpg", photo.length(), { photo.inputStream() }) { photo.delete() }
        } else {
            photo?.delete()
        }
    }
    private val picker = activity.registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> uri?.let(::picked) }
    private val microphone = activity.registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) files().recordVoice() else files().microphoneDenied()
    }

    fun connect() {
        files().camera = {
            if (activity.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                openCamera()
            } else {
                cameraPermission.launch(Manifest.permission.CAMERA)
            }
        }
        files().photos = {
            runCatching { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
        }
        files().microphone = { microphone.launch(Manifest.permission.RECORD_AUDIO) }
    }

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
        var name = "照片"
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
}
