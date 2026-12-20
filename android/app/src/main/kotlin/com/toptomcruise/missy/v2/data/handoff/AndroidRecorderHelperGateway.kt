package com.toptomcruise.missy.v2.data.handoff

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * V2 對通話錄音助手的唯一系統邊界（票 #183）。
 *
 * V0 助手與 V2 助手同包名（#205），所以不能只看版本或包名：
 * 1. 查安裝與簽章必須和 V2 同一把 key（signature 權限比的是憑證）。
 * 2. 只有簽章可確認且 versionCode 低於門檻才算「要更新」；不確定的套件不查、不開。
 * 3. 查詢與開啟前都驗 status provider 屬於助手套件、要求的是 V2 簽章權限、且 V2 真的持有讀取權限。
 * 4. 查詢被拒、空回應、壞 JSON 都回 Unreadable，不當成未安裝，也不推測停止或重開機。
 */
class AndroidRecorderHelperGateway(context: Context) : RecorderHelperGateway {
    private val appContext: Context = context.applicationContext

    override suspend fun lookup(): RecorderHelperReading = withContext(Dispatchers.IO) { lookupNow() }

    override suspend fun openHelper(): Boolean = withContext(Dispatchers.IO) { openNow() }

    internal fun lookupNow(): RecorderHelperReading {
        when (val check = checkPackage()) {
            PackageCheck.Missing -> return RecorderHelperReading.NotInstalled
            PackageCheck.Error -> return RecorderHelperReading.Unreadable
            PackageCheck.Untrusted -> return RecorderHelperReading.Untrusted
            is PackageCheck.Verified -> {
                if (check.versionCode < HandoffProtocol.MIN_HELPER_VERSION_CODE) {
                    return RecorderHelperReading.UpdateRequired
                }
            }
        }
        if (!providerVerified(appContext.packageManager)) return RecorderHelperReading.Unreadable
        val raw = runCatching {
            appContext.contentResolver.query(
                Uri.parse(HandoffProtocol.STATUS_URI),
                arrayOf(STATUS_COLUMN),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst() && cursor.columnCount > 0) cursor.getString(0) else null
            }
        }.getOrNull() ?: return RecorderHelperReading.Unreadable
        val report = RecorderHelperStatus.parse(raw) ?: return RecorderHelperReading.Unreadable
        return RecorderHelperReading.Report(report)
    }

    internal fun openNow(): Boolean {
        // 開啟前同樣要驗完簽章、provider 所屬套件、V2 讀取權限與可讀狀態；任何一項驗不過就不開。
        if (lookupNow() !is RecorderHelperReading.Report) return false
        val intent = Intent(Intent.ACTION_MAIN)
            .setComponent(ComponentName(HandoffProtocol.HELPER_PACKAGE, HandoffProtocol.HELPER_ACTIVITY))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching {
            appContext.startActivity(intent)
            true
        }.getOrDefault(false)
    }

    private sealed interface PackageCheck {
        data object Missing : PackageCheck
        data object Error : PackageCheck
        data object Untrusted : PackageCheck
        data class Verified(val versionCode: Long) : PackageCheck
    }

    private fun checkPackage(): PackageCheck {
        val pm = appContext.packageManager
        val info = try {
            pm.getPackageInfo(HandoffProtocol.HELPER_PACKAGE, PackageManager.GET_SIGNING_CERTIFICATES)
        } catch (_: PackageManager.NameNotFoundException) {
            return PackageCheck.Missing
        } catch (_: Exception) {
            return PackageCheck.Error
        }
        // 套件確實不存在才是未安裝；查詢錯誤（丟例外）或空結果都不當成未安裝。
        if (info == null) return PackageCheck.Missing
        if (!signatureMatches(pm)) return PackageCheck.Untrusted
        return PackageCheck.Verified(info.longVersionCode)
    }

    @Suppress("DEPRECATION")
    private fun signatureMatches(pm: PackageManager): Boolean = runCatching {
        pm.checkSignatures(appContext.packageName, HandoffProtocol.HELPER_PACKAGE) == PackageManager.SIGNATURE_MATCH
    }.getOrDefault(false)

    private fun providerVerified(pm: PackageManager): Boolean {
        val provider = runCatching { pm.resolveContentProvider(HandoffProtocol.STATUS_AUTHORITY, 0) }.getOrNull()
            ?: return false
        if (provider.packageName != HandoffProtocol.HELPER_PACKAGE) return false
        if (provider.applicationInfo?.packageName != HandoffProtocol.HELPER_PACKAGE) return false
        if (!provider.exported) return false
        // manifest 的 android:permission 會同時寫進 readPermission 與 writePermission；兩者都必須是 V2 簽章權限。
        if (provider.readPermission != HandoffProtocol.PERMISSION) return false
        if (provider.writePermission != HandoffProtocol.PERMISSION) return false
        val granted = runCatching { appContext.checkSelfPermission(HandoffProtocol.PERMISSION) }
            .getOrDefault(PackageManager.PERMISSION_DENIED)
        return granted == PackageManager.PERMISSION_GRANTED
    }

    private companion object {
        const val STATUS_COLUMN = "json"
    }
}
