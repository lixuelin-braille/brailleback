@file:Suppress("TooGenericExceptionCaught", "SwallowedException")

/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 「设备与稳定性自检」—— 合并后的唯一入口页。
 *
 * 合并口径（2026-12-14）：
 * - 原「设备与权限自检」（无障碍、USB、自启动、电池与厂商独有步骤）与
 *   「稳定性与省电」（电池优化、厂商后台限制与权限）并成这一页；
 * - 内容一项不少，按三组呈现：「无障碍与连接」「自启动与后台」「省电」；
 * - 电池优化与权限合并成**一行**（唯一入口），通知 / 蓝牙权限也并进那一行，不再各占一处；
 * - 每行一个焦点，读「项名 → 当前状态 → 怎么修」；状态只有 已开启 / 未开启 / 需手动；
 * - 能跳系统页的点上去直接跳（沿用 SelfCheckRoutes / 厂商候选），跳不掉的（厂商独有步骤）
 *   在修法里写清路径文字，不给空按钮。
 */

package com.linxi.brailleback.compose

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.linxi.brailleback.BrailleBackService
import com.linxi.brailleback.OemVendor
import com.linxi.brailleback.R
import com.linxi.brailleback.oemVendor
import com.linxi.brailleback.onboarding.OemProfile
import com.linxi.brailleback.onboarding.SelfCheckCandidate
import com.linxi.brailleback.onboarding.SelfCheckEngine
import com.linxi.brailleback.onboarding.SelfCheckRoutes
import com.linxi.brailleback.onboarding.SelfCheckTarget
import com.linxi.brailleback.onboarding.ServiceState
import com.linxi.brailleback.onboarding.resolveProfile

@OptIn(ExperimentalMaterial3Api::class)
class DeviceSelfCheckComposeActivity : AppCompatActivity() {

    private val profile: OemProfile by lazy { resolveProfile(Build.MANUFACTURER, Build.BRAND) }
    private var groups by mutableStateOf(emptyList<DeviceCheckGroup>())

    /** 本次四因分类给出的服务候选步骤，供「无障碍服务」行点开时复用。 */
    private var serviceCandidates: List<SelfCheckCandidate> = emptyList()

    /** 上一轮是否从无障碍设置返回；回来后下一次采集要把这个信号喂给引擎。 */
    private var returnedFromA11y = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        supportActionBar?.hide()
        setContent {
            Scaffold(
                topBar = {
                    TopAppBar(
                        title = { Text(getString(R.string.device_selfcheck_title), maxLines = 1) },
                        navigationIcon = {
                            IconButton(onClick = { finish() }) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = getString(R.string.compose_settings_back),
                                )
                            }
                        },
                    )
                },
            ) { padding ->
                DeviceSelfCheckScreen(
                    groups = groups,
                    refreshLabel = getString(R.string.device_selfcheck_refresh),
                    onRefresh = { refresh() },
                    keypadTestLabel = getString(R.string.keypad_test_entry),
                    onKeypadTest = {
                        startActivity(Intent(this, KeypadTestComposeActivity::class.java))
                    },
                    openHint = getString(R.string.device_selfcheck_open_hint),
                    onOpen = { id -> open(id) },
                    modifier = Modifier.padding(padding),
                )
            }
        }
        refresh()
    }

    // 07-02：从系统设置页返回 / 切回前台时重新采集，不能只靠进页面那一次。
    override fun onResume() {
        super.onResume()
        refresh()
    }

    // ------------------------------------------------------------------ 采集

    private fun refresh() {
        val serviceEnabled = readServiceEnabled()
        val serviceState = serviceState(serviceEnabled)
        val serviceCause = SelfCheckEngine.decideServiceCause(serviceState)
        val serviceResult = SelfCheckEngine.evaluate(profile, serviceState, emptyMap())
            .first { it.target == SelfCheckTarget.SERVICE }
        val serviceStatus = DeviceSelfCheckModel.mapEngineStatus(serviceResult.status)
        val serviceFix = serviceFixText(DeviceSelfCheckModel.serviceFixTag(serviceCause))
        serviceCandidates = serviceResult.candidates
        val battery = if (isIgnoringBatteryOptimizations()) DeviceCheckStatus.ON else DeviceCheckStatus.OFF
        val permissions = if (notificationsEnabled() && bluetoothGranted()) {
            DeviceCheckStatus.ON
        } else {
            DeviceCheckStatus.OFF
        }
        groups = DeviceSelfCheckModel.groups(
            listOf(
                row(
                    DeviceCheckId.ACCESSIBILITY,
                    getString(R.string.device_selfcheck_item_accessibility),
                    serviceFix,
                    serviceStatus,
                ),
                row(
                    DeviceCheckId.USB_LINK,
                    R.string.device_selfcheck_item_usb,
                    R.string.device_selfcheck_fix_usb,
                    usbStatus(),
                ),
                row(
                    DeviceCheckId.AUTO_START,
                    R.string.device_selfcheck_item_autostart,
                    R.string.device_selfcheck_fix_autostart,
                    backgroundStatus(),
                ),
                row(
                    DeviceCheckId.VENDOR_BACKGROUND,
                    R.string.device_selfcheck_item_vendor_background,
                    R.string.device_selfcheck_fix_vendor_background,
                    backgroundStatus(),
                ),
                row(
                    DeviceCheckId.VENDOR_STEPS,
                    R.string.device_selfcheck_item_vendor_steps,
                    R.string.device_selfcheck_fix_vendor_steps,
                    // 厂商独有步骤没有系统页可跳，只能是「需手动」；路径文字附在后面。
                    DeviceCheckStatus.MANUAL,
                    vendorStepsText(),
                ),
                row(
                    DeviceCheckId.BATTERY_PERMISSION,
                    R.string.device_selfcheck_item_battery,
                    R.string.device_selfcheck_fix_battery,
                    DeviceSelfCheckModel.worst(battery, permissions),
                ),
            ),
        )
    }

    private fun row(
        id: DeviceCheckId,
        nameRes: Int,
        fixRes: Int,
        status: DeviceCheckStatus,
        extra: String? = null,
    ): DeviceCheckRow {
        val fix = getString(fixRes) + if (extra.isNullOrBlank()) "" else " $extra"
        return DeviceCheckRow(id = id, name = getString(nameRes), status = status, fix = fix)
    }

    private fun row(
        id: DeviceCheckId,
        name: String,
        fix: String,
        status: DeviceCheckStatus,
    ): DeviceCheckRow = DeviceCheckRow(id = id, name = name, status = status, fix = fix)

    /** 组装引擎要的服务状态：曾经启用过、是否从无障碍设置返回、API 档位、受限失败计数。 */
    private fun serviceState(enabled: Boolean): ServiceState {
        val prefs = getSharedPreferences(SELFCHECK_PREFS, Context.MODE_PRIVATE)
        val everEnabled = prefs.getBoolean(PREF_EVER_ENABLED, false)
        if (enabled) prefs.edit().putBoolean(PREF_EVER_ENABLED, true).apply()
        val returning = returnedFromA11y
        returnedFromA11y = false
        return ServiceState(
            isEnabled = enabled,
            everEnabled = everEnabled,
            returnedFromAccessibility = returning,
            apiLevel = Build.VERSION.SDK_INT,
            restrictedFailures = 0,
        )
    }

    private fun serviceFixText(tag: ServiceFixTag): String = when (tag) {
        ServiceFixTag.DEFAULT ->
            getString(R.string.device_selfcheck_fix_accessibility)
        ServiceFixTag.RESTRICTED ->
            getString(R.string.device_selfcheck_fix_restricted)
        ServiceFixTag.CLEANED ->
            getString(R.string.device_selfcheck_fix_cleaned)
        ServiceFixTag.UNKNOWN ->
            getString(R.string.device_selfcheck_fix_unknown)
    }

    /** 07-11：优先用 AccessibilityManager 的已启用服务枚举口径；个别定制 ROM 枚举不全时，再回落到 Settings.Secure。 */
    private fun readServiceEnabled(): Boolean {
        val expected = ComponentName(this, BrailleBackService::class.java)
        val manager = getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
        if (manager != null) {
            try {
                val listed = manager.getEnabledAccessibilityServiceList(
                    AccessibilityServiceInfo.FEEDBACK_ALL_MASK
                ).any { info ->
                    val serviceInfo = info.resolveInfo?.serviceInfo
                    serviceInfo != null &&
                        ComponentName(serviceInfo.packageName, serviceInfo.name) == expected
                }
                if (listed) return true
            } catch (e: Exception) {
                // 枚举失败不直接判否，继续走 Secure 兜底。
            }
        }
        return try {
            val listening = Settings.Secure.getString(
                contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            ) ?: return false
            listening.split(':')
                .mapNotNull { ComponentName.unflattenFromString(it) }
                .any {
                    it.packageName == packageName &&
                        it.className == BrailleBackService::class.java.name
                }
        } catch (e: SecurityException) {
            false
        }
    }

    /** 没插设备或读不到就算「需手动」：不把未知说成本已开启。 */
    private fun usbStatus(): DeviceCheckStatus {
        val um = getSystemService(Context.USB_SERVICE) as? android.hardware.usb.UsbManager
            ?: return DeviceCheckStatus.MANUAL
        val devices = um.deviceList ?: return DeviceCheckStatus.MANUAL
        if (devices.isEmpty()) return DeviceCheckStatus.MANUAL
        return if (devices.values.any { um.hasPermission(it) }) {
            DeviceCheckStatus.ON
        } else {
            DeviceCheckStatus.OFF
        }
    }

    private fun backgroundStatus(): DeviceCheckStatus = try {
        val am = getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager
        when {
            am == null -> DeviceCheckStatus.MANUAL
            am.isBackgroundRestricted -> DeviceCheckStatus.OFF
            else -> DeviceCheckStatus.ON
        }
    } catch (e: Exception) {
        DeviceCheckStatus.MANUAL
    }

    private fun isIgnoringBatteryOptimizations(): Boolean = try {
        val pm = getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
        pm?.isIgnoringBatteryOptimizations(packageName) ?: false
    } catch (e: Exception) {
        false
    }

    private fun notificationsEnabled(): Boolean = try {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? android.app.NotificationManager
        nm?.areNotificationsEnabled() ?: false
    } catch (e: Exception) {
        false
    }

    private fun bluetoothGranted(): Boolean =
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            true
        } else {
            checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
        }

    /** 厂商独有步骤：直接复用既有文案数组，并按当前 ROM 切片（不把九家厂商的路径全念一遍）。 */
    private fun vendorStepsText(): String {
        val all = resources.getStringArray(R.array.stability_vendor_steps).toList()
        val (start, end) = when (oemVendor(Build.MANUFACTURER, Build.BRAND)) {
            OemVendor.XIAOMI -> 0 to 3
            OemVendor.HUAWEI, OemVendor.HONOR -> 3 to 5
            OemVendor.OPPO, OemVendor.ONEPLUS -> 5 to 7
            OemVendor.VIVO -> 7 to 9
            OemVendor.SAMSUNG, OemVendor.MEIZU, OemVendor.GENERIC -> 9 to all.size
        }
        return all.subList(start, minOf(end, all.size)).joinToString("；")
    }

    // ------------------------------------------------------------------ 跳转

    private fun open(id: DeviceCheckId) {
        when (id) {
            DeviceCheckId.ACCESSIBILITY -> {
                // 跳转无障碍设置；回来后下一轮采集要把「返回过」这个信号喂给引擎。
                returnedFromA11y = true
                openCandidates(serviceCandidates, SelfCheckTarget.SERVICE)
            }
            DeviceCheckId.USB_LINK, DeviceCheckId.VENDOR_BACKGROUND -> startSafely(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                    .setData(Uri.fromParts("package", packageName, null)),
            )
            DeviceCheckId.AUTO_START -> openCandidates(profile.candidates[SelfCheckTarget.AUTO_START].orEmpty(), SelfCheckTarget.AUTO_START)
            DeviceCheckId.BATTERY_PERMISSION -> openCandidates(profile.candidates[SelfCheckTarget.BATTERY].orEmpty(), SelfCheckTarget.BATTERY)
            // 厂商独有步骤只有文字路径，没有可跳转的系统页。
            DeviceCheckId.VENDOR_STEPS -> Unit
        }
    }

    private fun openCandidates(candidates: List<SelfCheckCandidate>, target: SelfCheckTarget) {
        for (candidate in candidates) {
            if (startSafely(intentOf(candidate))) return
        }
        // 厂商页都打不开时退回公开设置页，至少让用户能自己找到入口。
        startSafely(
            when (target) {
                SelfCheckTarget.SERVICE -> Intent(SelfCheckRoutes.ACCESSIBILITY_SETTINGS)
                SelfCheckTarget.BATTERY -> Intent(SelfCheckRoutes.IGNORE_BATTERY_SETTINGS)
                else -> Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                    .setData(Uri.fromParts("package", packageName, null))
            },
        )
    }

    private fun intentOf(candidate: SelfCheckCandidate): Intent? = when {
        candidate.action != null -> Intent(candidate.action).apply {
            if (candidate.dataPackage) setData(Uri.fromParts("package", packageName, null))
        }
        candidate.component != null -> {
            val (pkg, cls) = parseComponent(candidate.component) ?: return null
            Intent().setComponent(ComponentName(pkg, cls))
        }
        else -> null
    }

    private fun parseComponent(value: String): Pair<String, String>? {
        val parts = value.split('/')
        if (parts.size != 2) return null
        val cls = if (parts[1].startsWith(".")) parts[0] + parts[1] else parts[1]
        return parts[0] to cls
    }

    private fun startSafely(intent: Intent?): Boolean {
        if (intent == null) return false
        return try {
            startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        } catch (e: Exception) {
            false
        }
    }

    private companion object {
        const val SELFCHECK_PREFS = "braille_selfcheck"
        const val PREF_EVER_ENABLED = "selfcheck_ever_enabled"
    }
}

/** 三组自检列表：分组标题 + 逐行可聚焦（能跳转的行才可点）。 */
@Composable
internal fun DeviceSelfCheckScreen(
    groups: List<DeviceCheckGroup>,
    refreshLabel: String,
    onRefresh: () -> Unit,
    keypadTestLabel: String,
    onKeypadTest: () -> Unit,
    openHint: String,
    onOpen: (DeviceCheckId) -> Unit,
    modifier: Modifier = Modifier,
) {
    val keypadTestDescription = stringResource(R.string.keypad_test_purpose)
    LazyColumn(modifier = modifier.fillMaxWidth()) {
        item(key = "refresh") {
            Button(
                onClick = onRefresh,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            ) { Text(refreshLabel) }
        }
        item(key = "keypad_test") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
            ) {
                OutlinedButton(
                    onClick = onKeypadTest,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(keypadTestLabel) }
                Text(
                    text = keypadTestDescription,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(start = 4.dp, top = 4.dp, end = 4.dp),
                )
            }
        }
        groups.forEach { group ->
            settingsSectionHeader(group.label)
            items(group.rows.size, key = { index -> "${group.label}#$index" }) { index ->
                val row = group.rows[index]
                val openable = row.id != DeviceCheckId.VENDOR_STEPS
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp)
                        .then(
                            if (openable) {
                                Modifier.clickable(onClickLabel = openHint) { onOpen(row.id) }
                            } else {
                                Modifier.focusable()
                            },
                        )
                        .semantics(mergeDescendants = true) {
                            contentDescription = row.readText
                        }
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                ) {
                    Text(
                        text = row.readText,
                        modifier = Modifier.clearAndSetSemantics {},
                        style = MaterialTheme.typography.bodyLarge,
                    )
                }
            }
        }
    }
}
