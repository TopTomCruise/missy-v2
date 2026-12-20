package com.toptomcruise.missy.v2.data.handoff

import android.app.Application
import android.content.ComponentName
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.ProviderInfo
import android.content.pm.Signature
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver

/**
 * 助手查詢公開邊界（票 #183）：真的 PackageManager／ContentResolver 邊界，
 * 不只看版本或包名：同包名錯版、錯簽章、provider 權限／所屬套件不符、V2 沒有讀取權限、
 * 查詢被拒、空回應、壞 JSON 與成功回報都要分開；驗不過不查、不開、不補送。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class AndroidRecorderHelperGatewayTest {
    private lateinit var app: Application
    private lateinit var gateway: AndroidRecorderHelperGateway
    private var queries = 0
    private var lastProjection: List<String>? = null
    private var providerResponse: () -> String? = { readyJson() }

    private val ownSigner = byteArrayOf(1, 2, 3, 4)

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        gateway = AndroidRecorderHelperGateway(app)
        val pm = app.packageManager
        shadowOf(pm).getInternalMutablePackageInfo(app.packageName).signatures =
            arrayOf(Signature(ownSigner))
        shadowOf(app).grantPermissions(HandoffProtocol.PERMISSION)
    }

    @After
    fun tearDown() {
        shadowOf(app.packageManager).removePackage(HandoffProtocol.HELPER_PACKAGE)
    }

    @Test
    fun `查無套件是未安裝，不查 provider 也不開 App`() = runBlocking {
        // 套件不存在時手機上也不會有它的 provider；不能為了測試硬掛一個 provider 假裝它存在。
        assertEquals(RecorderHelperReading.NotInstalled, gateway.lookup())
        assertEquals(0, queries)
        assertFalse(gateway.openHelper())
        assertEquals(0, queries)
        assertEquals(null, shadowOf(app).nextStartedActivity)
    }

    @Test
    fun `簽章不符是不可信，不查 provider 也不開 App`() = runBlocking {
        installHelper(signer = byteArrayOf(9, 9, 9))
        registerProvider()

        assertEquals(RecorderHelperReading.Untrusted, gateway.lookup())
        assertEquals(0, queries)
        assertFalse(gateway.openHelper())
        assertEquals(null, shadowOf(app).nextStartedActivity)
    }

    @Test
    fun `簽章可確認且版本較舊才是要更新`() = runBlocking {
        installHelper(versionCode = HandoffProtocol.MIN_HELPER_VERSION_CODE - 1)
        registerProvider()

        assertEquals(RecorderHelperReading.UpdateRequired, gateway.lookup())
        assertEquals(0, queries)
        assertFalse(gateway.openHelper())
        assertEquals(null, shadowOf(app).nextStartedActivity)
    }

    @Test
    fun `同包名錯版 provider 要求的不是 V2 權限時讀不到，不查也不開`() = runBlocking {
        installHelper()
        registerProvider(permission = "com.example.permission.OTHER_STATUS")

        assertEquals(RecorderHelperReading.Unreadable, gateway.lookup())
        assertEquals(0, queries)
        assertFalse(gateway.openHelper())
        assertEquals(null, shadowOf(app).nextStartedActivity)
    }

    @Test
    fun `provider 屬於別的套件時讀不到，不查也不開`() = runBlocking {
        installHelper()
        registerProvider(packageName = "com.example.other")

        assertEquals(RecorderHelperReading.Unreadable, gateway.lookup())
        assertEquals(0, queries)
        assertFalse(gateway.openHelper())
        assertEquals(null, shadowOf(app).nextStartedActivity)
    }

    @Test
    fun `V2 沒有讀取權限時不查也不開`() = runBlocking {
        installHelper()
        registerProvider()
        shadowOf(app).denyPermissions(HandoffProtocol.PERMISSION)

        assertEquals(RecorderHelperReading.Unreadable, gateway.lookup())
        assertEquals(0, queries)
        assertFalse(gateway.openHelper())
        assertEquals(null, shadowOf(app).nextStartedActivity)
    }

    @Test
    fun `查詢被拒是讀不到，不是未安裝`() = runBlocking {
        installHelper()
        providerResponse = { throw SecurityException("denied") }
        registerProvider()

        assertEquals(RecorderHelperReading.Unreadable, gateway.lookup())
        assertFalse(gateway.openHelper())
        assertEquals(null, shadowOf(app).nextStartedActivity)
    }

    @Test
    fun `空回應與壞 JSON 都是讀不到`() = runBlocking {
        installHelper()
        registerProvider()

        providerResponse = { null }
        assertEquals(RecorderHelperReading.Unreadable, gateway.lookup())

        providerResponse = { "" }
        assertEquals(RecorderHelperReading.Unreadable, gateway.lookup())

        providerResponse = { "{" }
        assertEquals(RecorderHelperReading.Unreadable, gateway.lookup())

        providerResponse = { readyJson().replace("\"pendingHandoffs\":0,", "") }
        assertEquals(RecorderHelperReading.Unreadable, gateway.lookup())
    }

    @Test
    fun `成功回報走 status provider 的 json 欄位並解析`() = runBlocking {
        installHelper()
        registerProvider()

        val reading = gateway.lookup()

        assertTrue(reading is RecorderHelperReading.Report)
        val report = (reading as RecorderHelperReading.Report).report
        assertEquals(RecorderHelperState.READY, report.state)
        assertEquals(0, report.pendingHandoffs)
        assertEquals(listOf("json"), lastProjection)
        assertEquals(1, queries)
    }

    @Test
    fun `開啟助手用顯式元件且不觸發補送`() = runBlocking {
        installHelper()
        registerProvider()

        assertTrue(gateway.openHelper())

        val started = shadowOf(app).nextStartedActivity
        assertEquals(ComponentName(HandoffProtocol.HELPER_PACKAGE, HandoffProtocol.HELPER_ACTIVITY), started.component)
        assertEquals(Intent.ACTION_MAIN, started.action)
        assertTrue(started.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        assertTrue(shadowOf(app).broadcastIntents.none { it.action == HandoffProtocol.ACTION_RESEND })
    }

    private fun installHelper(
        versionCode: Long = HandoffProtocol.MIN_HELPER_VERSION_CODE,
        signer: ByteArray = ownSigner,
    ) {
        val pm = app.packageManager
        val info = PackageInfo().apply {
            packageName = HandoffProtocol.HELPER_PACKAGE
            longVersionCode = versionCode
            signatures = arrayOf(Signature(signer))
            applicationInfo = ApplicationInfo().apply {
                packageName = HandoffProtocol.HELPER_PACKAGE
            }
        }
        shadowOf(pm).installPackage(info)
        val activity = ActivityInfo().apply {
            name = HandoffProtocol.HELPER_ACTIVITY
            packageName = HandoffProtocol.HELPER_PACKAGE
            applicationInfo = ApplicationInfo().apply { packageName = HandoffProtocol.HELPER_PACKAGE }
            exported = true
        }
        shadowOf(pm).addOrUpdateActivity(activity)
    }

    private fun registerProvider(
        permission: String = HandoffProtocol.PERMISSION,
        packageName: String = HandoffProtocol.HELPER_PACKAGE,
    ) {
        val pm = app.packageManager
        val info = ProviderInfo().apply {
            authority = HandoffProtocol.STATUS_AUTHORITY
            name = "$packageName.handoff.HelperStatusProvider"
            this.packageName = packageName
            applicationInfo = ApplicationInfo().apply { this.packageName = packageName }
            exported = true
            readPermission = permission
            writePermission = permission
        }
        shadowOf(pm).addOrUpdateProvider(info)
        val provider = object : ContentProvider() {
            override fun onCreate(): Boolean = true
            override fun query(
                uri: Uri,
                projection: Array<out String>?,
                selection: String?,
                selectionArgs: Array<out String>?,
                sortOrder: String?,
            ): Cursor {
                queries++
                lastProjection = projection?.toList()
                val value = providerResponse()
                val cursor = MatrixCursor(arrayOf("json"))
                if (value != null) cursor.addRow(arrayOf<Any?>(value))
                return cursor
            }

            override fun getType(uri: Uri): String? = "application/json"
            override fun insert(uri: Uri, values: ContentValues?): Uri? = null
            override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
            override fun update(
                uri: Uri,
                values: ContentValues?,
                selection: String?,
                selectionArgs: Array<out String>?,
            ): Int = 0
        }
        ShadowContentResolver.registerProviderInternal(HandoffProtocol.STATUS_AUTHORITY, provider)
    }

    private fun readyJson(): String = """
        {"schemaVersion":1,"protocol":1,"state":"READY","problem":null,
         "pendingHandoffs":0,"oldestPendingAt":null,
         "sources":[
           {"kind":"PHONE_INCOMING","enabled":true},
           {"kind":"CLOUD_PBX","enabled":false},
           {"kind":"LINE_CALL","enabled":true},
           {"kind":"GOOGLE_MEET","enabled":false}
         ]}
    """.trimIndent()
}
