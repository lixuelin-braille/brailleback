/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 */

package com.linxi.brailleback

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ORG-02 导出面收紧的静态契约：
 * - 仅保留系统/外部打开真正需要的导出组件（主屏、OCR 图片入口、USB 系统授权）；
 * - 兼容别名、内部教程/设置页、USB 唤醒接收器一律不导出；
 * - USB 权限代理加签名级权限，且应用内启动改为显式组件，不再暴露隐式 action。
 */
class ManifestExportSurfaceContractTest {

    private fun projectFile(path: String): File {
        val candidates = listOf(File(path), File("..", path), File("../..", path))
        return candidates.firstOrNull { it.isFile }
            ?: error("找不到 $path（cwd=${System.getProperty("user.dir")}）")
    }

    private val manifest by lazy {
        projectFile("brailleback/src/main/AndroidManifest.xml").readText()
    }

    private fun componentBlock(tag: String, name: String): String {
        val blocks = manifest.split("<$tag").drop(1)
        return blocks.firstOrNull { it.contains("android:name=\"$name\"") }
            ?: error("Manifest 缺少 <$tag> $name")
    }

    @Test
    fun `内部页面全部不导出且不再挂 MAIN 过滤器`() {
        listOf(
            ".SettingsActivity",
            ".KeyBindingsActivity",
            ".IMESetupWizardActivity",
            ".OverlayTutorialActivity",
            ".SearchTutorialActivity",
        ).forEach { name ->
            val block = componentBlock("activity", name)
            assertTrue("$name 必须 exported=false", block.contains("android:exported=\"false\""))
            assertFalse("$name 不应再挂 MAIN intent-filter", block.contains("android.intent.action.MAIN"))
        }
    }

    @Test
    fun `USB 唤醒接收器不导出`() {
        val block = componentBlock("receiver", ".compose.UsbAttachWakeReceiver")
        assertTrue("USB 唤醒接收器必须 exported=false", block.contains("android:exported=\"false\""))
        assertTrue("系统 USB 插入广播仍保留", block.contains("USB_DEVICE_ATTACHED"))
        assertTrue("系统 USB 拔出广播仍保留", block.contains("USB_DEVICE_DETACHED"))
    }

    @Test
    fun `USB 权限代理保留系统入口并加签名权限且移除隐式 action`() {
        val block = componentBlock("activity", ".compose.UsbPermissionProxyActivity")
        assertTrue("USB 系统授权入口仍需导出", block.contains("android:exported=\"true\""))
        assertTrue("USB 权限代理必须要求签名级权限",
            block.contains("android:permission=\"com.linxi.brailleback.permission.USB_PERMISSION_PROXY\""))
        assertTrue("保留系统 USB device_filter 入口", block.contains("USB_DEVICE_ATTACHED"))
        assertFalse("不得再暴露隐式 USB_PERMISSION_PROXY action",
            block.contains("com.linxi.brailleback.action.USB_PERMISSION_PROXY"))

        assertTrue("需声明签名级权限",
            manifest.contains("android:name=\"com.linxi.brailleback.permission.USB_PERMISSION_PROXY\""))
        val permissionStart = manifest.indexOf("android:name=\"com.linxi.brailleback.permission.USB_PERMISSION_PROXY\"")
        val permissionBlock = manifest.substring(permissionStart).substringBefore("/>")
        assertTrue("权限保护级别必须是 signature", permissionBlock.contains("android:protectionLevel=\"signature\""))

        val serviceSource = projectFile(
            "service/src/main/java/com/googlecode/eyesfree/braille/service/display/UsbDisplayConnection.kt"
        ).readText()
        assertTrue("应用内代理启动必须显式指定类名",
            serviceSource.contains("\"com.linxi.brailleback.compose.UsbPermissionProxyActivity\""))
        assertTrue("显式启动仍使用统一 action 常量",
            serviceSource.contains("ACTION_USB_PERMISSION_PROXY"))
    }

    @Test
    fun `真正需要外部打开的入口保持导出`() {
        val home = componentBlock("activity", ".HomeContainerActivity")
        assertTrue("主屏需继续接收外部打开/分享", home.contains("android:exported=\"true\""))
        assertTrue("主屏保留 VIEW", home.contains("android.intent.action.VIEW"))
        assertTrue("主屏保留 SEND", home.contains("android.intent.action.SEND"))

        val ocr = componentBlock("activity", ".ocr.OcrCaptureActivity")
        assertTrue("拍照识字仍需接外部图片", ocr.contains("android:exported=\"true\""))
        assertTrue("图片入口只收 image/*", ocr.contains("android:mimeType=\"image/*\""))
    }

    @Test
    fun `不再声明 Google 原版同名自定义权限`() {
        val legacyPermissions = listOf(
            "com.googlecode.eyesfree.braille.display.PERMISSION_CONNECT",
            "com.googlecode.eyesfree.braille.selfbraille.PERMISSION_WRITE",
        )
        legacyPermissions.forEach { legacy ->
            assertFalse("Manifest 不得再声明/引用 Google 原版权限：$legacy", manifest.contains(legacy))
        }
        listOf(
            "com.linxi.brailleback.permission.DISPLAY_CONNECT",
            "com.linxi.brailleback.permission.SELF_BRAILLE_WRITE",
        ).forEach { name ->
            assertTrue("必须声明自有权限：$name",
                manifest.contains("android:name=\"$name\""))
            val block = manifest.split("<permission").drop(1)
                .firstOrNull { it.contains("android:name=\"$name\"") }
                ?.substringBefore("/>")
                ?: error("缺少 <permission> 声明：$name")
            assertTrue("$name 保护级别必须是 signature",
                block.contains("android:protectionLevel=\"signature\""))
        }

        val clientManifest = projectFile("client/src/main/AndroidManifest.xml").readText()
        assertTrue(
            "client 库需申请自有 SELF_BRAILLE_WRITE 权限",
            clientManifest.contains(
                "android:name=\"com.linxi.brailleback.permission.SELF_BRAILLE_WRITE\""
            )
        )
        assertFalse(
            "client 库不得再引用 Google 原版权限",
            clientManifest.contains("com.googlecode.eyesfree.braille.selfbraille.PERMISSION_WRITE")
        )
    }

    @Test
    fun `release 缺少正式密钥时不再回退 debug 签名`() {
        val buildGradle = projectFile("brailleback/build.gradle").readText()
        assertFalse("release 不得再回退 debug 签名",
            buildGradle.contains("signingConfig = hasReleaseKey ? signingConfigs.release : signingConfigs.debug"))
        assertTrue("必须有 release 签名校验任务", buildGradle.contains("verifyReleaseSigning"))
        assertTrue("preReleaseBuild 必须依赖签名校验",
            buildGradle.contains("tasks.matching { it.name == 'preReleaseBuild' }"))
    }
}