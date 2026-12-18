package com.example.carwithin

import android.app.NotificationManager
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.runtime.staticCompositionLocalOf

/** 极简界面的全局服务引用，供自检页与主页读取当前投屏状态。 */
internal val LocalProjectionService = staticCompositionLocalOf<ProjectionService?> { null }

/** 本版本支持的唯一蓝牙预设：小牛 NX 风速 2025 4.3 寸。 */
internal val NIU_NX_WIND_LABEL: String = NiuPhotoModel.WIND.title

/** 自检项。枚举顺序即界面展示顺序，也是点击「启动本机 CarLife」时的完整性检查顺序。 */
internal enum class SimpleCheckId(val title: String) {
    BLUETOOTH("蓝牙已开启"),
    BLE_PERMISSION("蓝牙与定位权限"),
    NOTIFICATION("通知权限"),
    ACCOUNT("小牛账户与车辆凭据"),
    PRESET("蓝牙预设"),
    CARLIFE("本机 CarLife 组件"),
}

internal enum class SimpleCheckState { PASS, FAIL }

internal data class SimpleCheckResult(
    val id: SimpleCheckId,
    val state: SimpleCheckState,
    val detail: String,
    val fix: (() -> Unit)? = null,
    val fixLabel: String = "去修复",
) {
    val passed: Boolean get() = state == SimpleCheckState.PASS
}

/** 小牛蓝牙链路需要的权限集合。 */
internal fun simpleBluetoothPermissions(): Array<String> =
    if (Build.VERSION.SDK_INT >= 31) {
        arrayOf(
            android.Manifest.permission.BLUETOOTH_SCAN,
            android.Manifest.permission.BLUETOOTH_CONNECT,
        )
    } else {
        arrayOf(
            android.Manifest.permission.BLUETOOTH,
            android.Manifest.permission.BLUETOOTH_ADMIN,
            android.Manifest.permission.ACCESS_FINE_LOCATION,
        )
    }

internal fun simpleNotificationPermissions(): Array<String> =
    if (Build.VERSION.SDK_INT >= 33) arrayOf(android.Manifest.permission.POST_NOTIFICATIONS)
    else emptyArray()

internal fun simpleHasPermissions(context: Context, permissions: Array<String>): Boolean =
    permissions.all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

internal fun simpleBluetoothEnabled(context: Context): Boolean {
    val manager = context.getSystemService(BluetoothManager::class.java) ?: return false
    return runCatching { manager.adapter?.isEnabled == true }.getOrDefault(false)
}

internal fun simpleNotificationEnabled(context: Context): Boolean {
    val manager = context.getSystemService(NotificationManager::class.java) ?: return false
    return runCatching { manager.areNotificationsEnabled() }.getOrDefault(false)
}

internal fun simpleInstalledHosts(context: Context): List<LocalCarLifeHost> =
    LocalCarLifeHost.installed { name ->
        runCatching { context.packageManager.getPackageInfo(name, 0) }.isSuccess
    }

/** 优先 OPPO Car+，其次百度 CarLife+；都不可用时返回 null。 */
internal fun simpleSelectedHost(context: Context): LocalCarLifeHost? {
    val saved = runCatching {
        context.getSharedPreferences("carwithin_host", Context.MODE_PRIVATE)
            .getString("carlife_host", null)
    }.getOrNull()
    val preferred = LocalCarLifeHost.entries.firstOrNull { it.name == saved }
    return LocalCarLifeHost.resolve(preferred, simpleInstalledHosts(context))
}

internal fun simpleCredentialState(context: Context): Pair<Boolean, String> {
    runCatching { NiuKqiCredentialVault.install(context.applicationContext) }
    val credentials = NiuKqiCredentialVault.current() ?: return false to "尚未登录小牛账户"
    val valid = runCatching { credentials.validForStorage() }.getOrDefault(false)
    if (!valid) return false to "车辆凭据不完整，请重新登录并选择车辆"
    return true to "已登录 · " + (credentials.bleName ?: "小牛车辆")
}

internal fun simpleOpenAppSettings(context: Context) {
    runCatching {
        context.startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", context.packageName, null))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}

internal fun simpleOpenBluetoothSettings(context: Context) {
    runCatching {
        context.startActivity(
            Intent(Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}

internal fun simpleOpenNotificationSettings(context: Context) {
    runCatching {
        context.startActivity(
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}

/** 打开指定 CarLife 宿主应用。 */
internal fun simpleLaunchHost(context: Context, host: LocalCarLifeHost): Boolean {
    val intent = context.packageManager.getLaunchIntentForPackage(host.packageName)
        ?: return false
    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    return runCatching { context.startActivity(intent) }.isSuccess
}

/**
 * 执行一轮自检，不阻塞界面，也不做任何异步等待。
 * 未通过的项自带修复回调：权限类走系统弹窗，其余跳设置页。
 */
internal fun simpleRunChecks(
    context: Context,
    requestPermissions: (Array<String>) -> Unit,
    openAccount: () -> Unit,
    openPreset: () -> Unit,
): List<SimpleCheckResult> {
    val results = mutableListOf<SimpleCheckResult>()

    val bluetoothOn = simpleBluetoothEnabled(context)
    results += SimpleCheckResult(
        id = SimpleCheckId.BLUETOOTH,
        state = if (bluetoothOn) SimpleCheckState.PASS else SimpleCheckState.FAIL,
        detail = if (bluetoothOn) "蓝牙已开启" else "蓝牙未开启，打开系统蓝牙后会自动重新检查",
        fix = if (bluetoothOn) null else { { simpleOpenBluetoothSettings(context) } },
        fixLabel = "打开蓝牙设置",
    )

    val blePermissions = simpleBluetoothPermissions()
    val bleGranted = simpleHasPermissions(context, blePermissions)
    val locationGranted = context.checkSelfPermission(
        android.Manifest.permission.ACCESS_FINE_LOCATION,
    ) == PackageManager.PERMISSION_GRANTED
    val permissionOk = bleGranted && (Build.VERSION.SDK_INT >= 31 || locationGranted)
    results += SimpleCheckResult(
        id = SimpleCheckId.BLE_PERMISSION,
        state = if (permissionOk) SimpleCheckState.PASS else SimpleCheckState.FAIL,
        detail = when {
            permissionOk -> "蓝牙与定位权限已授予"
            !bleGranted -> "缺少蓝牙扫描/连接权限"
            else -> "缺少定位权限"
        },
        fix = if (permissionOk) null else {
            {
                requestPermissions(
                    if (!bleGranted) blePermissions
                    else arrayOf(android.Manifest.permission.ACCESS_FINE_LOCATION),
                )
            }
        },
        fixLabel = "允许权限",
    )

    val notifyPermissions = simpleNotificationPermissions()
    val notifyGranted = simpleNotificationEnabled(context) &&
        simpleHasPermissions(context, notifyPermissions)
    results += SimpleCheckResult(
        id = SimpleCheckId.NOTIFICATION,
        state = if (notifyGranted) SimpleCheckState.PASS else SimpleCheckState.FAIL,
        detail = if (notifyGranted) "通知权限已授予" else "通知权限未授予，后台保活与进度提示无法显示",
        fix = if (notifyGranted) null else {
            {
                if (notifyPermissions.isNotEmpty() &&
                    !simpleHasPermissions(context, notifyPermissions)) {
                    requestPermissions(notifyPermissions)
                } else {
                    simpleOpenNotificationSettings(context)
                }
            }
        },
        fixLabel = "允许通知",
    )

    val (credentialOk, credentialText) = simpleCredentialState(context)
    results += SimpleCheckResult(
        id = SimpleCheckId.ACCOUNT,
        state = if (credentialOk) SimpleCheckState.PASS else SimpleCheckState.FAIL,
        detail = credentialText,
        fix = if (credentialOk) null else { openAccount },
        fixLabel = "去登录",
    )

    val preset = NiuBlePresets.selected(context)
    results += SimpleCheckResult(
        id = SimpleCheckId.PRESET,
        state = if (preset != null) SimpleCheckState.PASS else SimpleCheckState.FAIL,
        detail = preset?.name ?: "尚未选择蓝牙预设（默认：$NIU_NX_WIND_LABEL）",
        fix = if (preset != null) null else { openPreset },
        fixLabel = "选择预设",
    )

    val host = simpleSelectedHost(context)
    val hosts = simpleInstalledHosts(context)
    results += SimpleCheckResult(
        id = SimpleCheckId.CARLIFE,
        state = if (host != null) SimpleCheckState.PASS else SimpleCheckState.FAIL,
        detail = when {
            host != null -> host.title + " 可用"
            hosts.isEmpty() -> "未找到 OPPO Car+ 或百度 CarLife+"
            else -> "未解析到可用组件"
        },
        fix = if (host != null) null else {
            {
                val fallback = hosts.firstOrNull()
                if (fallback != null) simpleLaunchHost(context, fallback) else simpleOpenAppSettings(context)
            }
        },
        fixLabel = "打开组件",
    )

    return results
}
