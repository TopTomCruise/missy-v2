package com.toptomcruise.missy.v2.ui

import java.io.File
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** App 圖示與啟動畫面必須是 designsystem 的 Missy 圖形，不是 Android 預設機器人。 */
class AppIconResourcesTest {
    private val main: File = sequenceOf(File("src/main"), File("app/src/main"))
        .firstOrNull { it.isDirectory } ?: File("src/main")

    @Test
    fun manifestPointsAtMissyAdaptiveIcon() {
        val manifest = File(main, "AndroidManifest.xml").readText()
        assertTrue(manifest.contains("android:icon=\"@mipmap/ic_launcher\""), "manifest 沒有 launcher icon")
        assertTrue(manifest.contains("android:roundIcon=\"@mipmap/ic_launcher_round\""), "manifest 沒有 round icon")
    }

    @Test
    fun adaptiveIconHasForegroundBackgroundAndMonochrome() {
        val icon = File(main, "res/mipmap-anydpi-v26/ic_launcher.xml")
        assertTrue(icon.isFile, "缺少 adaptive launcher icon")
        val xml = icon.readText()
        assertTrue(xml.contains("<foreground"), "adaptive icon 缺 foreground")
        assertTrue(xml.contains("<background"), "adaptive icon 缺 background")
        assertTrue(xml.contains("<monochrome"), "adaptive icon 缺 monochrome")
    }

    @Test
    fun foregroundUsesExistingMissyGraphicColours() {
        val foreground = File(main, "res/drawable/ic_launcher_foreground.xml")
        assertTrue(foreground.isFile, "缺少 Missy 前景圖")
        val xml = foreground.readText()
        assertTrue(xml.contains("#A39DBC"), "前景不是 Missy 身體色 #A39DBC")
        assertTrue(xml.contains("#E9E6F0"), "前景不是 Missy 陰影色 #E9E6F0")
        assertTrue(xml.contains("#F4B9C1"), "前景沒有 Missy 腮紅 #F4B9C1")
        assertTrue(xml.contains("M11.5,56.5"), "前景不是既有 Missy 路徑")
    }

    @Test
    fun themeSetsSplashIconAndBackground() {
        val theme = File(main, "res/values/themes.xml")
        assertTrue(theme.isFile, "缺少 Theme.Missy")
        val xml = theme.readText()
        assertTrue(xml.contains("windowSplashScreenAnimatedIcon"), "啟動畫面沒有 Missy 圖示")
        assertTrue(xml.contains("windowSplashScreenBackground"), "啟動畫面沒有底色")
    }
}
