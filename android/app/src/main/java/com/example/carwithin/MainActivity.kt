package com.example.carwithin

import android.Manifest
import androidx.compose.material3.OutlinedButton
import android.app.Activity
import android.app.ActivityManager
import android.app.ActivityOptions
import android.app.PictureInPictureParams
import android.content.res.Configuration
import android.util.Rational
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.ViewConfiguration
import kotlin.math.abs
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.view.MotionEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.runtime.remember
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.example.carwithin.ui.theme.CarWithinTheme
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.automirrored.outlined.List
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DateRange
import androidx.compose.material.icons.outlined.Email
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color as UiColor
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.platform.LocalDensity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// Keep supported brands and their presets in the order used by the iOS output menu.
// 本版本只保留小牛品牌；其余车型入口、预设与设置项的界面完全不再出现。
private val instrumentBrands = listOf(
    "小牛" to listOf(InstrumentModel.NIU_BLE),
)

internal fun loadPhotoOptions(prefs: android.content.SharedPreferences, model: NiuPhotoModel): NiuPhotoOptions {
    val prefix = model.name + "."
    val values = NiuPhotoField.entries.associateWith { field ->
        val fallback = if (model == NiuPhotoModel.WIND && field == NiuPhotoField.INTERVAL &&
            prefs.getBoolean("fast", false)) 300 else model.initial(field)
        prefs.getInt(prefix + field.name, fallback)
    }
    return NiuPhotoOptions(model, values, prefs.getBoolean(prefix + "skipSame", model != NiuPhotoModel.PLAY),
        prefs.getBoolean(prefix + "adaptive", false),
        prefs.getBoolean(prefix + "adaptiveTransfer", false),
        prefs.getBoolean(prefix + "autoReconnect", false))
}

class MainActivity : ComponentActivity() {
    private var projection by mutableStateOf<ProjectionService?>(null)
    private var wifiPermissionDenied by mutableStateOf(false)
    private var inspectOnly = false
    private var bound = false
    private var resumed by mutableStateOf(false)
    private var floatingPreview by mutableStateOf(false)
    private var widgetOpenRequest by mutableStateOf<Any?>(null)
    private var widgetSurface: java.lang.ref.WeakReference<PreviewView>? = null
    private var captureNumber = 0
    private var honorAdapterNeedsHost by mutableStateOf(false)
    private val navigationPreferences by lazy { getSharedPreferences("android_navigation", MODE_PRIVATE) }
    private var fullAmapEnabled by mutableStateOf(false)
    private var unrestricted by mutableStateOf(true)

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        floatingPreview = isInPictureInPictureMode
    }
    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            projection = (binder as ProjectionService.LocalBinder).service
            if (resumed) {
                projection?.resumeAntBattery()
                projection?.requestAutoMatchNiuCurrentWifi(projection?.state?.value?.model ?: InstrumentModel.BROWSER)
            }
            runCarLifeShortcut()
        }

        override fun onServiceDisconnected(name: ComponentName) {
            projection = null
        }
    }
    private val initialNetworkAccess = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        wifiPermissionDenied = !hasWifiPermission()
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            android.widget.Toast.makeText(this, "未开启精确位置，可手动连接 Wi-Fi，或稍后到系统设置授权。", android.widget.Toast.LENGTH_LONG).show()
        }
    }

    private fun requestInitialNetworkAccess() {
        val key = "niu.initialNetworkAccess.v1"
        if (hostPreferences.getBoolean(key, false)) return
        val missing = mutableListOf<String>()
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            missing += Manifest.permission.ACCESS_COARSE_LOCATION
            missing += Manifest.permission.ACCESS_FINE_LOCATION
        }
        if (Build.VERSION.SDK_INT >= 33 && !hasWifiPermission()) missing += Manifest.permission.NEARBY_WIFI_DEVICES
        hostPreferences.edit().putBoolean(key, true).apply()
        if (missing.isNotEmpty()) {
            initialNetworkAccess.launch(missing.toTypedArray())
        }
    }

    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (hasWifiPermission()) {
            wifiPermissionDenied = false
            if (inspectOnly) projection?.inspectConnections() else projection?.scan()
        } else {
            projection?.record("请授予附近 Wi-Fi 设备或精确位置权限，然后重新扫描")
            wifiPermissionDenied = true
        }
    }
    private val instrumentHotspotPermission = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED &&
            projection?.state?.value?.model?.usesNamedAp == true) {
            projection?.inspectConnections()
        }
    }
    private val thinkerRidePermissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (ThinkerRideBle.hasPermissions(this, scan = true)) projection?.scanThinkerRide()
        else android.widget.Toast.makeText(this, "请允许仪表蓝牙扫描权限", android.widget.Toast.LENGTH_SHORT).show()
    }

    private fun scanThinkerRide() {
        val missing = ThinkerRideBle.permissions(scan = true).filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) projection?.scanThinkerRide() else thinkerRidePermissions.launch(missing.toTypedArray())
    }
    private var pendingEasyConnBleConnect: EasyConnBleLink.Device? = null
    private var pendingEasyConnBleShowAll = false
    private val easyConnBlePermissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val connectTarget = pendingEasyConnBleConnect
        val showAll = pendingEasyConnBleShowAll
        pendingEasyConnBleConnect = null
        pendingEasyConnBleShowAll = false
        if (connectTarget != null) {
            if (EasyConnBleLink.hasPermissions(this, scan = false)) projection?.connectEasyConnBle(connectTarget)
            else android.widget.Toast.makeText(this, "请允许蓝牙与附近 Wi-Fi 设备权限", android.widget.Toast.LENGTH_SHORT).show()
        } else {
            if (EasyConnBleLink.hasPermissions(this, scan = true)) projection?.scanEasyConnBle(showAll)
            else android.widget.Toast.makeText(this, "请允许蓝牙与附近 Wi-Fi 设备权限", android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    private fun scanEasyConnBle(showAll: Boolean = false) {
        val missing = EasyConnBleLink.permissions(scan = true).filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) projection?.scanEasyConnBle(showAll) else {
            pendingEasyConnBleConnect = null
            pendingEasyConnBleShowAll = showAll
            easyConnBlePermissions.launch(missing.toTypedArray())
        }
    }

    private fun connectEasyConnBle(device: EasyConnBleLink.Device) {
        val missing = EasyConnBleLink.permissions(scan = false).filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) projection?.connectEasyConnBle(device) else {
            pendingEasyConnBleConnect = device
            pendingEasyConnBleShowAll = false
            easyConnBlePermissions.launch(missing.toTypedArray())
        }
    }
    private var pendingVehicleScan = false
    private var restoreBatteryAfterPermission = false
    private fun performBatteryScan() {
        val service = projection ?: return
        if (!restoreBatteryAfterPermission || !service.resumeRememberedBattery()) service.findBatteryDevices()
    }
    private val batteryPermissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (NinebotVehicleBle.permissions(true).all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED })
            performBatteryScan()
    }

    private var backgroundLocationNotice by mutableStateOf<String?>(null)
    private val backgroundLocationPermissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (NiuRideTracker.hasPermission(this)) {
            projection?.setBackgroundLocationKeepAlive(true)
            backgroundLocationNotice = NIU_BACKGROUND_KEEPALIVE_ACTIVE_NOTICE
        } else {
            projection?.setBackgroundLocationKeepAlive(false)
            backgroundLocationNotice = NIU_BACKGROUND_KEEPALIVE_DENIED_NOTICE
        }
    }

    private fun requestBatteryScan(restore: Boolean = false) {
        restoreBatteryAfterPermission = restore
        val missing = NinebotVehicleBle.permissions(true).filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) performBatteryScan() else batteryPermissions.launch(missing.toTypedArray())
    }
    private var pendingVehiclePair: NinebotVehicle? = null
    private val vehiclePermissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val scan = pendingVehicleScan
        val pair = pendingVehiclePair
        pendingVehicleScan = false
        pendingVehiclePair = null
        if (NinebotVehicleBle.permissions(scan).all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) {
            if (scan) projection?.vehicleBle?.scan()
            else if (pair != null) projection?.vehicleBle?.pair(pair)
        } else {
            projection?.record("请在应用权限中允许九号车辆蓝牙访问")
            android.widget.Toast.makeText(this, "请允许九号车辆蓝牙权限", android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    private fun requestVehicleAccess(vehicle: NinebotVehicle? = null) {
        val scan = vehicle == null
        val missing = NinebotVehicleBle.permissions(scan).filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) {
            if (vehicle == null) projection?.vehicleBle?.scan() else projection?.vehicleBle?.pair(vehicle)
        } else {
            pendingVehicleScan = scan
            pendingVehiclePair = vehicle
            vehiclePermissions.launch(missing.toTypedArray())
        }
    }

    private val hostPreferences by lazy { getPreferences(MODE_PRIVATE) }
    private var preferredHost by mutableStateOf<LocalCarLifeHost?>(null)
    private var installedHosts by mutableStateOf(emptyList<LocalCarLifeHost>())
    private val selectedHost: LocalCarLifeHost?
        get() = LocalCarLifeHost.resolve(preferredHost, installedHosts)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        fullAmapEnabled = Build.VERSION.SDK_INT >= 29 && navigationPreferences.getBoolean("full_amap", false)
        enableEdgeToEdge()
        val savedHost = hostPreferences.getString("carlife_host", null)
        preferredHost = LocalCarLifeHost.entries.firstOrNull { it.name == savedHost }
        bound = bindService(Intent(this, ProjectionService::class.java), connection, Context.BIND_AUTO_CREATE)
        setContent { CarWithinTheme { SimpleRoot() } }
        CarLifeShortcut.publish(this)
        // 小牛蓝牙链路不再需要 Wi-Fi 权限，冷启动只刷新自检结果。
        refreshSimpleChecks()
    }

    override fun onResume() {
        super.onResume()
        NiuKqiCredentialVault.refreshBoundVehicle(applicationContext)
        refreshSimpleChecks()
        NiuMapSpeed.foreground(true)
        resumed = true
        projection?.record("应用回到前台")
        projection?.resumeAntBattery()
        projection?.syncBackgroundLocationKeepAlive()
        projection?.let { service ->
            service.requestAutoMatchNiuCurrentWifi(service.state.value.model)
        }
        unrestricted = isUnrestricted()
        installedHosts = LocalCarLifeHost.installed(this)
        honorAdapterNeedsHost = LocalCarLifeHost.honorAdapterNeedsSeparateHost { name ->
            runCatching { packageManager.getPackageInfo(name, 0) }.isSuccess
        }
        runCarLifeShortcut()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        runCarLifeShortcut()
    }

    private fun runCarLifeShortcut() {
        val service = projection ?: return
        if (!resumed) return
        val request = CarLifeShortcut.consume(intent) ?: return
        when (request.command) {
            CarLifeShortcut.START -> {
                if (!request.widget) startLocalCarLife(service)
                else {
                    if (!service.state.value.carLifeRunning) startLocalCarLife(service, withInstrument = false)
                    if (service.state.value.carLifeRunning) {
                        val token = Any()
                        service.widgetSession = token
                        widgetOpenRequest = token
                    }
                }
            }
            CarLifeShortcut.STOP -> service.stopCarLife()
        }
    }

    private fun startLocalCarLife(
        service: ProjectionService,
        withInstrument: Boolean = true,
        resumeExisting: Boolean = false,
        allowNiuAutoProvision: Boolean = true,
        hostOverride: LocalCarLifeHost? = null,
    ): Boolean {
        val host = hostOverride ?: simpleSelectedHost(applicationContext) ?: selectedHost
        if (resumeExisting && withInstrument && service.state.value.carLifeRunning) {
            if (!service.attachInstrumentToRunningCarLife(canReconnect = hasWifiPermission())) return false
            service.setFullAmapPending(fullAmapEnabled)
            if (fullAmapEnabled && !unrestricted) service.record("省电策略未设为无限制，锁屏后 CarLife 会断流")
            if (host == LocalCarLifeHost.XIAOMI && fullAmapEnabled) warmUpAmapForXiaomi()
            return true
        }
        if (allowNiuAutoProvision && withInstrument &&
            service.requestNiuPhoneAutoProvisionForCarLife(withInstrument, host)) return true
        if (!service.startCarLife(withInstrument = withInstrument, canReconnect = hasWifiPermission(), host = host)) return false
        service.setFullAmapPending(fullAmapEnabled)
        if (fullAmapEnabled && !unrestricted) service.record("省电策略未设为无限制，锁屏后 CarLife 会断流")
        if (host == LocalCarLifeHost.XIAOMI && fullAmapEnabled) warmUpAmapForXiaomi()
        if (host == null) service.record("请手动打开系统车联组件或独立百度 CarLife+")
        else host.launch(this, service::record)
        return true
    }

    private fun captureWidgetPicture(service: ProjectionService) {
        val session = service.widgetSession ?: return
        val surface = widgetSurface?.get() ?: return
        if (!surface.isShown || !surface.holder.surface.isValid || surface.width <= 0 || surface.height <= 0) return
        val scale = minOf(1f, 480f / maxOf(surface.width, surface.height))
        val number = ++captureNumber
        // Copy only the video surface. Never capture overlays, account screens or other app content.
        runCatching {
            val picture = android.graphics.Bitmap.createBitmap(
                (surface.width * scale).toInt().coerceAtLeast(1), (surface.height * scale).toInt().coerceAtLeast(1),
                android.graphics.Bitmap.Config.ARGB_8888)
            android.view.PixelCopy.request(surface, picture, { result ->
                if (result == android.view.PixelCopy.SUCCESS && number == captureNumber &&
                    service.widgetSession === session && service.state.value.pictureReady) {
                    runCatching { CarLifeWidget.display(service, picture) }
                }
            }, android.os.Handler(mainLooper))
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        val service = projection ?: return
        val state = service.state.value
        if (service.widgetSession == null || !state.pictureReady || isInPictureInPictureMode ||
            widgetSurface?.get()?.isShown != true) return
        captureWidgetPicture(service)
    }

    override fun onPause() {
        projection?.record("应用离开前台")
        resumed = false
        NiuMapSpeed.foreground(false)
        super.onPause()
    }


    // ===== 极简化主界面：只保留启动按钮、状态一行、仪表预览、设置入口 =====
    private val simplePage = mutableStateOf(0) // 0=主页 1=设置 2=账户 3=预设 4=日志
    private val simpleChecks = mutableStateOf<List<SimpleCheckResult>>(emptyList())
    private val simpleFlow = mutableStateOf(SimpleFlow())
    private val simpleFailure = mutableStateOf<String?>(null)
    private var simpleFlowTicket = 0
    private var simpleStoppedByUser = false

    private val simplePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        refreshSimpleChecks()
    }

    private fun refreshSimpleChecks() {
        val context = applicationContext
        simpleChecks.value = simpleRunChecks(
            context = context,
            requestPermissions = { permissions ->
                if (permissions.isNotEmpty()) simplePermissionLauncher.launch(permissions)
            },
            openAccount = { simplePage.value = 2 },
            openPreset = { simplePage.value = 3 },
        )
    }

    private fun simpleLaunch() {
        val context = applicationContext
        refreshSimpleChecks()
        val missing = simpleChecks.value.firstOrNull { !it.passed }
        if (missing != null) {
            simpleFailure.value = "请先完成「${missing.id.title}」：${missing.detail}"
            simpleFlow.value = SimpleFlow()
            simpleStoppedByUser = false
            return
        }
        val service = projection
        if (service == null) {
            simpleFailure.value = "正在连接后台服务，请稍后再试"
            return
        }
        if (simpleFlow.value.running || service.state.value.carLifeRunning || service.state.value.outputRunning) {
            simpleFailure.value = "已经在启动或投屏中"
            return
        }
        val preset = NiuBlePresets.selected(context)
        if (preset == null) {
            simpleFailure.value = "未选择蓝牙预设"
            return
        }
        val host = simpleSelectedHost(context)
        if (host == null) {
            simpleFailure.value = "未找到 OPPO Car+ 或百度 CarLife+"
            return
        }
        simpleFailure.value = null
        simpleStoppedByUser = false
        val ticket = ++simpleFlowTicket
        val steps = listOf(
            SimpleFlowStep("启动本机 CarLife", SimpleFlowState.PENDING),
            SimpleFlowStep("扫描并连接预设仪表", SimpleFlowState.PENDING),
            SimpleFlowStep("开启车辆通知监听", SimpleFlowState.PENDING),
            SimpleFlowStep("建立车辆授权会话", SimpleFlowState.PENDING),
            SimpleFlowStep("绑定蓝牙图片通道并开始发送画面", SimpleFlowState.PENDING),
        )
        simpleFlow.value = SimpleFlow(running = true, steps = steps)
        // CarLife 首帧就绪后，需要 NiuBleSection 的自动链路接管扫描、通知、授权与连续发送，
        // 因此先把页面切到蓝牙链路（=3），它的 homeDismiss 回调再切回主页不会中断链路。
        simplePage.value = 3
        lifecycleScope.launch {
            // 1. 强制切到小牛蓝牙投屏链路并写入预设，保证后面的连接与授权走同一条路。
            runCatching { service.selectModel(InstrumentModel.NIU_BLE) }
            val photoPrefs = service.getSharedPreferences("niu_photo", MODE_PRIVATE)
            photoPrefs.edit().putString("model", NiuPhotoModel.WIND.name).apply()
            if (ticket != simpleFlowTicket) return@launch
            // 2. 启动 CarLife 并启动投屏服务（前台保活）。
            simpleFlow.value = simpleFlow.value.copy(steps = simpleFlowWith(simpleFlow.value.steps, 0, SimpleFlowState.RUNNING))
            delay(300)
            val started = startLocalCarLife(service, withInstrument = true, hostOverride = host)
            if (!started) {
                simpleFailure.value = "启动本机 CarLife 失败，请确认组件已安装并已授权"
                simpleFlow.value = simpleFlow.value.copy(
                    running = false,
                    steps = simpleFlowWith(simpleFlow.value.steps, 0, SimpleFlowState.FAILED, "启动失败"),
                )
                return@launch
            }
            simpleFlow.value = simpleFlow.value.copy(steps = simpleFlowWith(simpleFlow.value.steps, 0, SimpleFlowState.DONE, host.title))
            if (ticket != simpleFlowTicket) return@launch
            // 3. CarLife 首帧就绪后，蓝牙连接、通知、授权、连续发送由 NiuBleSection 自动链路完成。
            //    这里只负责把每一步的进度映射到界面上，并在等待超时后停止。
            var waited = 0
            while (waited < 90_000) {
                if (ticket != simpleFlowTicket) return@launch
                val state = service.state.value
                val ble = NiuBleDiagnosticLog.shared()
                if (!state.carLifeRunning) {
                    simpleFailure.value = state.output.takeIf { it.isNotBlank() } ?: "CarLife 已停止"
                    simpleFlow.value = simpleFlow.value.copy(running = false)
                    return@launch
                }
                val connected = ble.snapshot().vehicle.any { it.contains("已连接仪表") } || state.connected
                simpleFlow.value = simpleFlow.value.copy(
                    steps = simpleFlowWith(
                        simpleFlow.value.steps, 1,
                        if (connected) SimpleFlowState.DONE else SimpleFlowState.RUNNING,
                        if (connected) "已连接" else "正在扫描…",
                    ),
                )
                if (connected) {
                    simpleFlow.value = simpleFlow.value.copy(
                        steps = simpleFlowWith(simpleFlow.value.steps, 2, SimpleFlowState.DONE, "通知监听已开启"),
                    )
                    simpleFlow.value = simpleFlow.value.copy(
                        steps = simpleFlowWith(simpleFlow.value.steps, 3, SimpleFlowState.RUNNING, "等待车辆授权应答"),
                    )
                }
                if (state.pictureReady) {
                    simpleFlow.value = simpleFlow.value.copy(
                        steps = simpleFlowWith(simpleFlow.value.steps, 3, SimpleFlowState.DONE, "已授权"),
                    )
                    simpleFlow.value = simpleFlow.value.copy(
                        steps = simpleFlowWith(simpleFlow.value.steps, 4, SimpleFlowState.DONE, "正在发送画面"),
                    )
                    simpleFlow.value = simpleFlow.value.copy(running = false, finished = true)
                    simplePage.value = 0 // 全自动链路已跑通，回到主页展示状态与预览；投屏不中断。
                    return@launch
                }
                delay(500)
                waited += 500
            }
            if (ticket == simpleFlowTicket) {
                simpleFailure.value = "等待车辆授权或画面超时，请靠近车辆后重试"
                simpleFlow.value = simpleFlow.value.copy(running = false)
            }
        }
    }

    private fun simpleStop() {
        simpleStoppedByUser = true
        simpleFlowTicket++
        simpleFlow.value = SimpleFlow()
        simpleFailure.value = null
        val service = projection
        service?.stopCarLife()
        service?.let { runCatching { it.stopIndependentNiuSource() } }
        // 停止后立刻释放蓝牙与授权会话，避免残留连接占用仪表。
        service?.let { runCatching { it.niuWifiOwner.stop() } }
        // 同时停掉可能残留的截屏前台服务。
        runCatching { stopService(Intent(this, NiuScreenCaptureService::class.java)) }
        runCatching { stopService(Intent(this, NiuWifiProjectionService::class.java)) }
        simplePage.value = 0
    }

    @Composable
    private fun Interface() {
        val context = androidx.compose.ui.platform.LocalContext.current
        val service = projection
        val state = service?.state?.collectAsState()?.value ?: ProjectionState()
        LaunchedEffect(service) {
            while (true) {
                delay(500)
                if (simplePage.value == 0) refreshSimpleChecks()
            }
        }
        LaunchedEffect(Unit) { refreshSimpleChecks() }
        val showBleSection = simplePage.value == 3
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
            when (simplePage.value) {
                1 -> SimpleSettingsPage(
                    onOpenAccount = { simplePage.value = 2 },
                    onOpenPreset = { simplePage.value = 3 },
                    onExportLog = { simplePage.value = 4 },
                    onBack = { simplePage.value = 0 },
                )
                2 -> {
                    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                        TextButton(onClick = { refreshSimpleChecks(); simplePage.value = 0 }) { Text("返回") }
                        Column(Modifier.weight(1f)) {
                            NiuKqiCredentialDialog(
                                standalone = true,
                                onApplyRecommendation = { service?.applyNiuRecommendation(it) == true },
                                onDismiss = { refreshSimpleChecks(); simplePage.value = 0 },
                                onLoaded = { refreshSimpleChecks() },
                            )
                        }
                    }
                }
                3 -> {
                    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                        if (!simpleFlow.value.running) {
                            TextButton(onClick = { simplePage.value = 0 }) { Text("返回") }
                        }
                        if (service != null) NiuBleSection(
                            diagnostics = service.niuBleLog,
                            onLog = service::record,
                            homeDismiss = { simplePage.value = 0 },
                        )
                    }
                }
                4 -> {
                    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                        TextButton(onClick = { simplePage.value = 1 }) { Text("返回") }
                        NiuDiagnosticLogActions(
                            logs = state.logs,
                            clearRecent = { service?.clearRecentLogs() },
                            appVersion = BuildConfig.VERSION_NAME,
                            bluetooth = NiuBleDiagnosticLog.shared(),
                            settingsSummary = service?.let { current ->
                                if (state.model.usesNiu) niuDiagnosticSettingsSummary(
                                    current.niuSettings(state.model),
                                    current.effectiveProfile(state.model),
                                ) else null
                            },
                        )
                    }
                }
                else -> {
                    Column(
                        modifier = Modifier.fillMaxSize().safeDrawingPadding()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("小牛蓝牙投屏", style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                            TextButton(onClick = { simplePage.value = 1 }) { Text("设置") }
                        }
                        val (status, detail) = simpleStatusOf(
                            flow = simpleFlow.value,
                            carLifeRunning = state.carLifeRunning,
                            pictureReady = state.pictureReady,
                            authorized = state.pictureReady && state.carLifeRunning,
                            connectedToDashboard = state.connected,
                            failure = simpleFailure.value,
                        )
                        SimpleStatusLine(status, detail)
                        Button(
                            onClick = { if (simpleFlow.value.running) simpleStop() else simpleLaunch() },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp),
                            shape = RoundedCornerShape(16.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (simpleFlow.value.running) Color(0xFFC62828) else Color(0xFF1565C0),
                                contentColor = Color.White,
                            ),
                        ) {
                            Text(
                                text = if (simpleFlow.value.running) "停止投屏" else "启动本机 CarLife",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                        SimplePreview(snapshot = { service?.currentPreviewFrame() }, active = state.carLifeRunning)
                        if (simpleFlow.value.steps.isNotEmpty()) SimpleFlowList(simpleFlow.value)
                        SimpleCheckList(simpleChecks.value)
                        if (simpleFailure.value != null) {
                            Text(simpleFailure.value ?: "", color = Color(0xFFC62828),
                                style = MaterialTheme.typography.bodySmall)
                        }
                        Spacer(Modifier.height(8.dp))
                    }
                }
            }
            if (showBleSection && service == null) Text("后台服务启动中…", Modifier.align(Alignment.Center))
        }
    }

    @Composable
    private fun SimpleRoot() = Interface()

    private data class UpdateResult(
        val title: String,
        val message: String,
    )


    private fun currentPhotoOptions(service: ProjectionService): NiuPhotoOptions {
        val prefs = service.getSharedPreferences("niu_photo", MODE_PRIVATE)
        return loadPhotoOptions(prefs, selectedPhotoModel(prefs))
    }

    private val niuWifiPresetModels = instrumentBrands.first { it.first == "小牛" }.second.filter { it.usesNiu }

    private var photoSelection by mutableStateOf<NiuPhotoModel?>(null)

    private fun niuPresetPreferences(service: ProjectionService) =
        service.getSharedPreferences("niu_presets", MODE_PRIVATE)

    private fun savedNiuWifiModel(service: ProjectionService): InstrumentModel {
        val saved = niuPresetPreferences(service).getString("wifi_model", null)
        niuWifiPresetModels.firstOrNull { it.name == saved }?.let { return it }
        val legacy = service.getSharedPreferences("projection", MODE_PRIVATE).getString("model", null)
        return niuWifiPresetModels.firstOrNull { it.name == legacy } ?: InstrumentModel.NIU_NXT_HYPER
    }

    private fun saveNiuWifiModel(service: ProjectionService, model: InstrumentModel) {
        if (model in niuWifiPresetModels) {
            niuPresetPreferences(service).edit().putString("wifi_model", model.name).apply()
        }
    }

    private fun selectedPhotoModel(prefs: android.content.SharedPreferences) =
        photoSelection ?: NiuPhotoModel.entries.find { it.name == prefs.getString("model", null) } ?: NiuPhotoModel.WIND

    private fun selectPhotoModel(prefs: android.content.SharedPreferences, model: NiuPhotoModel) {
        prefs.edit().putString("model", model.name).apply()
        photoSelection = model
    }


    private fun open(url: String, action: String = Intent.ACTION_VIEW) {
        runCatching { startActivity(Intent(action).apply { if (url.isNotEmpty()) data = android.net.Uri.parse(url) }) }
            .onFailure { android.widget.Toast.makeText(this, "找不到可打开此链接的应用", android.widget.Toast.LENGTH_SHORT).show() }
    }


    private fun hasWifiPermission(): Boolean {
        val permission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.NEARBY_WIFI_DEVICES
        else Manifest.permission.ACCESS_FINE_LOCATION
        return checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
    }

    private fun scan() = requestWifiAccess(checkOnly = false)

    private fun requestWifiAccess(checkOnly: Boolean) {
        inspectOnly = checkOnly
        if (hasWifiPermission()) {
            wifiPermissionDenied = false
            if (checkOnly) projection?.inspectConnections() else projection?.scan()
        } else permissions.launch(
            if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.NEARBY_WIFI_DEVICES)
            else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
        )
    }

    private fun previewView(
        context: Context,
        service: ProjectionService,
        onTouchObserved: () -> Unit = {},
    ) = PreviewView(context, service, { fullAmapEnabled }, onTouchObserved) {
        if (!service.state.value.fullAmapPending) {
            val state = service.state.value
            lifecycleScope.launch { openFullAmap(service, state.width, state.height, resumeExisting = true) }
        }
    }.also { widgetSurface = java.lang.ref.WeakReference(it) }

    // HyperOS may block a cold launch onto the CarWith display. Keep the current
    // navigation task intact and return to the existing CarWithin activity.
    private fun warmUpAmapForXiaomi() {
        val amap = packageManager.getLaunchIntentForPackage("com.autonavi.minimap")
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED or Intent.FLAG_ACTIVITY_NO_ANIMATION)
            ?: return
        val self = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NO_ANIMATION)
        runCatching { startActivities(arrayOf(amap, self)) }
    }

    private suspend fun openFullAmap(service: ProjectionService, width: Int, height: Int, resumeExisting: Boolean = false) {
        if (Build.VERSION.SDK_INT < 29 || !fullAmapEnabled) return
        val amap = if (resumeExisting || selectedHost == LocalCarLifeHost.XIAOMI) {
            // The regular launcher brings the map task forward without ending current guidance.
            packageManager.getLaunchIntentForPackage("com.autonavi.minimap")
                ?.addFlags(Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED) ?: return
        } else {
            Intent(Intent.ACTION_VIEW, Uri.parse("androidamap://rootmap?sourceApplication=CarWithin"))
                .setPackage("com.autonavi.minimap").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (amap.resolveActivity(packageManager) == null) return
        val displays = getSystemService(DisplayManager::class.java)
        val tasks = getSystemService(ActivityManager::class.java)
        repeat(8) {
            if (!fullAmapEnabled || !service.state.value.pictureReady) return
            // OPPO Car+ names its display Mirage_car_display. Xiaomi CarWith uses com.miui.carlink for the
            // CarLife picture and com.xiaomi.ucar.minimap for a smaller card, which the size check excludes.
            val target = displays.displays.singleOrNull {
                it.name in CAR_DISPLAYS && it.mode.physicalWidth == width && it.mode.physicalHeight == height
            }
            if (target != null) {
                val id = target.displayId
                val opened = runCatching {
                    check(tasks.isActivityStartAllowedOnDisplay(this, id, amap))
                    startActivity(amap, ActivityOptions.makeBasic().setLaunchDisplayId(id).toBundle())
                }.isSuccess
                service.record(when {
                    !opened -> "系统暂未允许在车机显示屏打开高德手机版"
                    resumeExisting -> "已在车机画面打开高德手机版"
                    else -> "已打开高德手机版 · 搜索目的地后选骑行 → 电动车，或摩托车"
                })
                return
            }
            delay(250)
        }
        service.record("未识别到与 CarLife 画面匹配的车机显示屏")
    }

    /** HyperOS freezes apps a few seconds after screen off unless their battery policy is unrestricted. */
    private fun isUnrestricted() =
        getSystemService(android.os.PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)

    private fun openAppDetails() {
        runCatching {
            startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", packageName, null)))
        }
    }

    override fun onDestroy() {
        if (bound) unbindService(connection)
        super.onDestroy()
    }


}


private val Blue = UiColor(0xFF317BE6)
private val Indigo = UiColor(0xFF584CE2)
private val CAR_DISPLAYS = setOf("Mirage_car_display", "com.miui.carlink")
private val Orange = UiColor(0xFFB9500D)
private val Red = UiColor(0xFFBA3650)
private val Purple = UiColor(0xFF9E33B7)
private val Green = UiColor(0xFF357E46)
private val Gray = UiColor(0xFF686870)

    @Composable
private fun NavigationButton(
    icon: ImageVector, label: String, modifier: Modifier = Modifier, primary: Boolean = false,
    enabled: Boolean = true, onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    IconButton(onClick, modifier.size(48.dp), enabled = enabled, colors = IconButtonDefaults.iconButtonColors(
        containerColor = if (primary) colors.primary else colors.surface,
        contentColor = if (primary) colors.onPrimary else colors.onSurface,
    )) { Icon(icon, label) }
}

    @Composable
internal fun Group(
    title: String? = null,
    titleStyle: androidx.compose.ui.text.TextStyle = MaterialTheme.typography.titleSmall,
    headerIcon: Int? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
        if (title != null) Row(Modifier.padding(horizontal = 18.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (headerIcon != null) Icon(painterResource(headerIcon), null, Modifier.size(27.dp, 18.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(title, style = titleStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Surface(shape = RoundedCornerShape(25.dp), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxWidth(), content = content)
        }
    }
}

    @Composable
internal fun Rule() = HorizontalDivider(Modifier.padding(start = 65.dp, end = 18.dp),
    color = MaterialTheme.colorScheme.outlineVariant)

    @Composable
internal fun Setting(
    icon: ImageVector, accent: UiColor, label: String, detail: String? = null,
    enabled: Boolean = true, external: Boolean = false, trailing: (@Composable () -> Unit)? = null,
    selector: Boolean = false, chevron: Boolean = true, subtitle: String? = null, onClick: (() -> Unit)? = null,
) {
    val action = if (onClick == null) Modifier else Modifier.clickable(enabled = enabled, onClick = onClick)
    val colors = MaterialTheme.colorScheme
    val detailBelow = LocalDensity.current.fontScale >= 1.3f
    BoxWithConstraints(Modifier.fillMaxWidth().then(action).heightIn(min = 56.dp)
        .padding(horizontal = 18.dp, vertical = 10.dp)) {
        val inlineDetail = !detailBelow && maxWidth >= 255.dp
        val detailWidth = maxWidth * 0.42f
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(29.dp).background(if (enabled) accent else colors.surfaceVariant, RoundedCornerShape(7.dp)),
                contentAlignment = Alignment.Center) {
                Icon(icon, contentDescription = null, tint = if (enabled) UiColor.White else colors.onSurfaceVariant,
                    modifier = Modifier.size(18.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(label, style = MaterialTheme.typography.bodyLarge,
                    color = if (enabled) colors.onSurface else colors.onSurfaceVariant)
                if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                if (detail != null && !inlineDetail) Text(detail, style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant)
            }
            if (detail != null && inlineDetail) Text(detail, Modifier.widthIn(max = detailWidth),
                textAlign = TextAlign.End, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            if (trailing != null) trailing()
            else if (onClick != null && enabled && chevron) Icon(
                when {
                    external -> ImageVector.vectorResource(R.drawable.ic_external_link)
                    selector -> Icons.Outlined.KeyboardArrowDown
                    else -> Icons.AutoMirrored.Outlined.KeyboardArrowRight
                },
                contentDescription = null, tint = colors.onSurfaceVariant, modifier = Modifier.size(17.dp),
            )
        }
    }
}

private class PreviewView(
    context: Context,
    private val service: ProjectionService,
    private val fullAmapEnabled: () -> Boolean,
    private val onTouchObserved: () -> Unit = {},
    private val openAmap: () -> Unit,
) :
    SurfaceView(context), SurfaceHolder.Callback {
    private var surface: android.view.Surface? = null
    private var dragging = false
    private var lastX = 0f
    private var lastY = 0f
    private var dockDown: Pair<Float, Float>? = null
    private var gesture = 0
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val ui = Handler(Looper.getMainLooper())

    init {
        holder.addCallback(this)
        contentDescription = "CarLife 画面与触控区域"
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        surface = holder.surface
        service.attachPreview(holder.surface)
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        gesture++
        cancelTouch()
        surface?.let(service::detachPreview)
        surface = null
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        // Observe touches without consuming or reordering the original forwarding path.
        onTouchObserved()
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                gesture++
                if (fullAmapEnabled() && width > 0 && height > 0 && service.state.value.pictureReady &&
                    AmapDock.isInSlot(event.x / width, event.y / height)) {
                    dockDown = event.x to event.y
                    parent.requestDisallowInterceptTouchEvent(true)
                    return true
                }
                dragging = send(event, MotionEvent.ACTION_DOWN)
                if (dragging) parent.requestDisallowInterceptTouchEvent(true)
                return dragging
            }
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_POINTER_DOWN -> {
                val down = dockDown
                if (down != null) {
                    if (event.actionMasked == MotionEvent.ACTION_MOVE &&
                        abs(event.x - down.first) <= touchSlop && abs(event.y - down.second) <= touchSlop) return true
                    dockDown = null
                    dragging = service.touch(MotionEvent.ACTION_DOWN, down.first / width, down.second / height)
                }
                if (dragging && event.actionMasked == MotionEvent.ACTION_MOVE) send(event, MotionEvent.ACTION_MOVE)
            }
            MotionEvent.ACTION_UP -> {
                val down = dockDown
                if (down != null) {
                    dockDown = null
                    parent.requestDisallowInterceptTouchEvent(false)
                    handleDockTap(down, event.x, event.y)
                    performClick()
                    return true
                }
                if (!dragging) return false
                send(event, MotionEvent.ACTION_UP)
                dragging = false
                parent.requestDisallowInterceptTouchEvent(false)
                performClick()
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                cancelTouch()
                return true
            }
        }
        return dragging
    }

    override fun performClick(): Boolean = super.performClick()

    private fun handleDockTap(down: Pair<Float, Float>, x: Float, y: Float) {
        val startX = down.first / width
        val startY = down.second / height
        val endX = x / width
        val endY = y / height
        fun forward() {
            service.touch(MotionEvent.ACTION_DOWN, startX, startY)
            service.touch(MotionEvent.ACTION_UP, endX, endY)
        }
        if (!AmapDock.isInSlot(endX, endY) || abs(x - down.first) > touchSlop || abs(y - down.second) > touchSlop) {
            forward()
            return
        }

        val serial = gesture
        // Scale the whole video frame first. The decoder buffer size can differ from the view size.
        val pixels = Bitmap.createBitmap(320, 150, Bitmap.Config.ARGB_8888)
        try {
            PixelCopy.request(this, pixels, { result ->
                val isAmap = result == PixelCopy.SUCCESS && AmapDock.matches(
                    pixels.getPixel(7, 40), pixels.getPixel(10, 44), pixels.getPixel(12, 46))
                pixels.recycle()
                if (gesture == serial && isAttachedToWindow && service.state.value.pictureReady) {
                    if (isAmap && fullAmapEnabled()) openAmap() else forward()
                }
            }, ui)
        } catch (_: IllegalArgumentException) {
            pixels.recycle()
            forward()
        }
    }

    private fun send(event: MotionEvent, action: Int): Boolean {
        if (width <= 0 || height <= 0) return false
        lastX = (event.x / width).coerceIn(0f, 1f)
        lastY = (event.y / height).coerceIn(0f, 1f)
        return service.touch(action, lastX, lastY)
    }

    private fun cancelTouch() {
        if (dockDown != null) {
            dockDown = null
            parent?.requestDisallowInterceptTouchEvent(false)
        }
        if (dragging) {
            service.touch(MotionEvent.ACTION_UP, lastX, lastY)
            parent?.requestDisallowInterceptTouchEvent(false)
            dragging = false
        }
    }
}

    @Composable
private fun NiuAccountSetting(service: ProjectionService?) {
    val context = androidx.compose.ui.platform.LocalContext.current.applicationContext
    var open by remember { mutableStateOf(false) }
    var ready by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<String?>(null) }
    fun refresh() {
        val record = NiuKqiCredentialVault.current()
        selected = record?.vehicleLabel ?: record?.bleName ?: record?.maskedMac()
    }
    androidx.compose.runtime.LaunchedEffect(context) {
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            NiuKqiCredentialVault.install(context)
        }
        refresh()
        ready = true
    }
    Setting(SettingsSymbols.Account, Blue, "小牛账户登录", if (ready) "小牛账号" else "读取中…",
        enabled = ready, subtitle = selected) { open = true }
        if (open) NiuKqiCredentialDialog(standalone = true,
        onApplyRecommendation = { service?.applyNiuRecommendation(it) == true },
        onDismiss = { refresh(); open = false }, onLoaded = { refresh() })
}
