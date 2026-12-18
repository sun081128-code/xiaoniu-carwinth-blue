package com.example.carwithin

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val NIU_BLE_WARNING =
    "仅连接蓝牙并查看服务。默认不订阅、不写入特征、不发送文件，也不执行车辆授权；只有在“车辆授权会话”中显式启动且适配器已就绪时，才会使用真实能力。发现服务齐全后可手动开启“接收通知”，它只显示链路计数，不代表业务会话、授权或投屏可用。Wi-Fi 投屏可独立使用。"

private data class NiuBlePermissionRequest(
    val scan: Boolean,
    val address: String? = null,
    val enableNotify: Boolean = false,
)

internal data class NiuBlePreset(val digest: String, val name: String)

internal object NiuBlePresets {
    private fun prefs(context: android.content.Context) =
        context.getSharedPreferences("niu_ble_presets", android.content.Context.MODE_PRIVATE)

    fun all(context: android.content.Context) = prefs(context).all.mapNotNull { (key, value) ->
        if (key.length == 64 && value is String) NiuBlePreset(key, value) else null
    }.sortedBy { it.name }

    fun selected(context: android.content.Context): NiuBlePreset? {
        val store = prefs(context)
        val key = store.getString("active", null) ?: return null
        return store.getString(key, null)?.let { NiuBlePreset(key, it) }
    }

    fun select(context: android.content.Context, item: NiuBlePreset?) {
        val edit = prefs(context).edit()
        if (item != null) edit.putString(item.digest, item.name)
        edit.putString("active", item?.digest).apply()
    }

    fun forget(context: android.content.Context, item: NiuBlePreset) {
        val edit = prefs(context).edit().remove(item.digest)
        if (selected(context) == item) edit.remove("active")
        edit.apply()
    }
}

/** The settings sheet can disappear before TCP connects. Retain only the authenticated
 * network link, never a Compose callback, a password, or a disconnected controller. */
internal class NiuWifiBleOwner(private val projecting: () -> Boolean) {
    private val main = Handler(Looper.getMainLooper())
    private var until = 0L
    private var held: Link? = null
    class Link(val controller: NiuBleController, val host: NiuLiveAuthorizationHost,
               val handoff: NiuKqiImageHandoff, val factory: NiuKqiAuthorizedSdkFactory) {
        fun release() {
            host.onStateChanged = null
            handoff.stop()
            host.dispose()
            NiuAuthorizedSdkRegistry.uninstall(factory)
            controller.release()
        }
    }
    private val check = object : Runnable {
        override fun run() {
            val link = held ?: return
            link.host.onObservedConnection(link.controller.liveConnectionContext())
            link.host.tick(500)
            if (!link.host.state.authorized || link.host.state.projection != NiuLiveCapabilityState.BOUND ||
                (!projecting() && SystemClock.elapsedRealtime() >= until)) stop()
            else main.postDelayed(this, 500)
        }
    }
    fun take(): Link? {
        main.removeCallbacks(check)
        val link = held
        held = null
        return link
    }
    fun retain(link: Link) {
        stop()
        held = link
        until = SystemClock.elapsedRealtime() + 120_000L
        main.postDelayed(check, 500)
    }
    fun stop() { take()?.release() }
}

@Composable
internal fun NiuBleSection(
    diagnostics: NiuBleDiagnosticLog,
    wifiOwner: NiuWifiBleOwner? = null,
    homeStream: androidx.compose.runtime.MutableState<Boolean>? = null,
    onLog: (String) -> Unit = {},
    currentPreviewFrame: (() -> Pair<Long, ByteArray>?)? = null,
    photoOptions: NiuPhotoOptions? = null,
    showConnection: Boolean = false,
    homeDismiss: (() -> Unit)? = null,
    pictureReady: Boolean = false,
    singleTest: Boolean = false,
    diagnosticsLayout: Boolean = false,
    diagnosticsExtraExperimental: (@Composable ColumnScope.() -> Unit)? = null,
    onManualConnect: (() -> Unit)? = null,
    requestFrames: (Boolean) -> Unit = {},
    capabilityMode: NiuConnectionMode? = null,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val retained = remember(wifiOwner) { wifiOwner?.take() }
    val selectingPreset = homeDismiss != null && photoOptions == null
    val controller = remember(diagnostics, selectingPreset) {
        retained?.controller ?: NiuBleController(context.applicationContext, diagnostics, preferLink = selectingPreset)
    }
    val state by controller.state.collectAsState()
    val liveMain = remember { Handler(Looper.getMainLooper()) }
    val liveHost = remember {
        retained?.host ?: NiuLiveAuthorizationHost(dispatch = { block -> liveMain.post(block) })
    }
    val imageHandoff = remember(controller) { retained?.handoff ?: NiuKqiImageHandoff(controller) }
    val kqiFactory = remember(controller, imageHandoff) {
        retained?.factory ?: NiuKqiAuthorizedSdkFactory(
            host = object : NiuKqiAuthHost {
                override val networkController = if (wifiOwner != null) controller else null
                override fun authenticate(
                    credentials: NiuKqiCredentials,
                    generation: Long,
                    callback: (NiuKqiAuthResult) -> Unit,
                ): Boolean = controller.authenticateWithKqi(credentials, generation, callback)
            },
            capabilityProvider = imageHandoff,
            windEnabled = photoOptions != null,
        )
    }
    val globalLog by rememberUpdatedState(onLog)
    val logLive: (String) -> Unit = { message ->
        diagnostics.record(message)
        globalLog(NiuBleDiagnosticLog.sanitize(message))
    }
    val logLocal: (String) -> Unit = { message ->
        diagnostics.record(message, offline = true)
        globalLog(NiuBleDiagnosticLog.sanitize(message))
    }
    var logOpen by remember { mutableStateOf(false) }
    var liveAuthState by remember { mutableStateOf(liveHost.state) }
    var open by remember { mutableStateOf(homeDismiss != null) }
    var target by remember { mutableStateOf(if (homeDismiss != null && !selectingPreset) NiuBlePresets.selected(context) else null) }
    var currentVehicle by remember(context) { mutableStateOf(NiuKqiCredentialVault.current()) }
    LaunchedEffect(context) {
        withContext(Dispatchers.IO) { NiuKqiCredentialVault.install(context.applicationContext) }
        currentVehicle = NiuKqiCredentialVault.current()
    }
    // Credentials may have been loaded elsewhere (e.g. account page) since this
    // section first composed; re-read them whenever the connection sheet opens.
    LaunchedEffect(open) {
        if (open) {
            withContext(Dispatchers.IO) { NiuKqiCredentialVault.install(context.applicationContext) }
            currentVehicle = NiuKqiCredentialVault.current()
        }
    }
    val currentVehicleDigest = niuCurrentVehicleDigest(currentVehicle)
    val scanPreference = niuPresetScanPreference(
        selectingPreset,
        currentVehicleDigest,
        if (selectingPreset) NiuBlePresets.selected(context)?.digest else target?.digest,
    )
    var confirmed by remember(state.connectedAddress, liveAuthState.authorized) { mutableStateOf<ByteArray?>(null) }
    var previewOpen by remember { mutableStateOf(false) }
    var streamOpen by remember { mutableStateOf(false) }
    var navTestOpen by remember { mutableStateOf(false) }
    var authTestOpen by remember { mutableStateOf(false) }
    var liveAuthOpen by remember { mutableStateOf(false) }
    var credentialOpen by remember { mutableStateOf(false) }
    var settingsOpen by remember { mutableStateOf(false) }
    var baseSettings by remember { mutableStateOf(NiuBleSettingsStore.load(context)) }
    val settings = photoOptions?.applyTo(baseSettings) ?: baseSettings
    val liveReconnect = remember(controller, liveHost, diagnostics) {
        NiuBleLiveReconnectController(context, controller, liveHost, diagnostics)
    }
    DisposableEffect(liveReconnect) {
        onDispose { liveReconnect.dispose() }
    }
    val selectedBlePresetDigest = NiuBlePresets.selected(context)?.digest
    LaunchedEffect(settings.photoOptions?.model, settings.photoOptions?.autoReconnect, selectedBlePresetDigest) {
        NiuBleTransferStatsStore.reset()
        liveReconnect.onContextChanged(
            settings.photoOptions?.model,
            selectedBlePresetDigest,
            settings.photoOptions?.autoReconnect == true,
        )
    }
    val capture = remember { mutableStateOf<NiuScreenCaptureService.Capture?>(null) }
    val carLifeStream = homeStream ?: remember { mutableStateOf(false) }
    val wantsFrames = streamOpen || (open && photoOptions != null && !singleTest)
    DisposableEffect(wantsFrames) {
        if (wantsFrames) requestFrames(true)
        onDispose { if (wantsFrames) requestFrames(false) }
    }
    var localProfile by remember { mutableStateOf(NiuBleLocalProfileStore.load(context)) }
    var capabilityDraft by remember(localProfile) {
        mutableStateOf(localProfile?.capability ?: NiuBleLocalCapability.UNKNOWN)
    }
    var pendingPermission by remember { mutableStateOf<NiuBlePermissionRequest?>(null) }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        val request = pendingPermission
        pendingPermission = null
        if (request != null && open &&
            lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        ) {
            val permissions = if (request.scan) NiuBleController.scanPermissions()
            else NiuBleController.connectPermissions()
            if (NiuBleController.hasPermissions(context, permissions)) {
                when {
                    request.enableNotify -> controller.startNotifications()
                    request.scan -> controller.startScan(scanPreference)
                    else -> request.address?.let(controller::connect)
                }
            } else {
                logLive("蓝牙：未获得所需权限")
            controller.permissionDenied(
                    when {
                        request.enableNotify -> "通知"
                        request.scan -> "扫描"
                        else -> "连接"
                    },
                )
            }
        }
    }

    val requestScan: () -> Unit = {
        val permissions = NiuBleController.scanPermissions()
        if (NiuBleController.hasPermissions(context, permissions)) {
            controller.startScan(scanPreference)
        } else {
            pendingPermission = NiuBlePermissionRequest(scan = true)
            permissionLauncher.launch(permissions)
        }
    }
    val requestConnect: (String) -> Unit = { address ->
        val permissions = NiuBleController.connectPermissions()
        if (NiuBleController.hasPermissions(context, permissions)) {
            controller.connect(address)
        } else {
            pendingPermission = NiuBlePermissionRequest(scan = false, address = address)
            permissionLauncher.launch(permissions)
        }
    }
    val requestNotifications: () -> Unit = {
        val permissions = NiuBleController.connectPermissions()
        if (NiuBleController.hasPermissions(context, permissions)) {
            controller.startNotifications()
        } else {
            pendingPermission = NiuBlePermissionRequest(scan = false, enableNotify = true)
            permissionLauncher.launch(permissions)
        }
    }

    // Projection intent: CarLife picture is ready (or already streaming / screen
    // capture active). While intent is clear, backgrounding must NOT tear down
    // BLE + vehicle authorization; the foreground ProjectionService keeps the
    // process alive and the auto chain resumes sending on return.
    val latestPictureReady by rememberUpdatedState(pictureReady)
    fun projectionIntent(): Boolean =
        latestPictureReady || carLifeStream.value || capture.value?.active == true
    LaunchedEffect(capture.value, carLifeStream.value, pictureReady) {
        if (!projectionIntent() && capture.value == null && !lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            diagnostics.record("停止蓝牙 · 后台无活动投屏")
            liveHost.stop()
            imageHandoff.stop()
            controller.onBackground()
        }
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_START && projectionIntent() &&
                controller.state.value.connectedAddress == null &&
                controller.state.value.connectingAddress == null &&
                !controller.state.value.scanning
            ) {
                // BLE dropped while backgrounded: rescan for the preset dashboard;
                // the auto chain re-enables notify, re-authorizes and resumes sending.
                val preset = NiuBlePresets.selected(context)
                if (preset != null) {
                    diagnostics.record("回到前台 · 蓝牙已断开，自动重连预设仪表")
                    target = preset
                    requestScan()
                }
            } else if (event == Lifecycle.Event.ON_STOP && projectionIntent()) {
                diagnostics.record("进入后台 · CarLife 投屏意图明确，保留蓝牙连接与车辆授权，仅停止扫描")
                pendingPermission = null
                controller.stopScan()
            } else if (event == Lifecycle.Event.ON_STOP && capture.value?.active != true) {
                diagnostics.record("停止蓝牙 · 页面进入后台")
                pendingPermission = null
                liveHost.stop()
                imageHandoff.stop()
                controller.onBackground()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    val latestOnLog by rememberUpdatedState(logLive)
    DisposableEffect(liveHost, controller, imageHandoff, kqiFactory) {
        // A retained link keeps its own factory until release.
        // Install first, then hook the callback and refresh: the host may have been
        // created before the factory existed, which froze its state at NO_SDK.
        NiuAuthorizedSdkRegistry.install(kqiFactory)
        liveHost.onStateChanged = { next ->
            val previous = liveAuthState
            liveAuthState = next
            if (next.status != previous.status || next.image != previous.image) {
                val detail = if (next.authorized) " · " + next.imageChannelSummary(controller.liveObservedMtu()) else ""
                val v21Note = if (next.authorized && next.context?.protocolVersion == 21) {
                    " · v2.1 图片不发送旧版进入/状态指令，需仪表已进入图片导航"
                } else ""
                latestOnLog("车辆授权会话：state=${next.status.text} · reason=${next.reason}$detail$v21Note")
            }
            val bindingContext = next.context
            if (next.authorized && bindingContext != null) {
                controller.publishLiveAuthorizationBinding(
                    NiuBleLiveAuthorizationBinding(
                        generation = bindingContext.generation,
                        projection = next.projection == NiuLiveCapabilityState.BOUND,
                        image = next.image == NiuLiveCapabilityState.BOUND,
                        navigation = next.navigation == NiuLiveCapabilityState.BOUND,
                    ),
                )
            } else {
                controller.clearLiveAuthorizationBinding()
            }
            imageHandoff.onLiveState(next)
        }
        liveHost.refreshFactoryState()
        liveAuthState = liveHost.state
        onDispose {
            liveHost.onStateChanged = null
            val link = NiuWifiBleOwner.Link(controller, liveHost, imageHandoff, kqiFactory)
            if (wifiOwner != null && liveHost.state.authorized && liveHost.state.projection == NiuLiveCapabilityState.BOUND) {
                wifiOwner.retain(link)
            } else {
                if (liveHost.state.active) diagnostics.record("停止蓝牙 · 连接页面销毁")
                link.release()
            }
        }
    }

    DisposableEffect(liveAuthState.active) {
        if (!liveAuthState.active) return@DisposableEffect onDispose {}
        val ticker = object : Runnable {
            private var last = SystemClock.elapsedRealtime()

            override fun run() {
                val now = SystemClock.elapsedRealtime()
                liveHost.onObservedConnection(controller.liveConnectionContext())
                liveHost.tick((now - last).coerceIn(0L, 1_000L))
                last = now
                liveMain.postDelayed(this, 250L)
            }
        }
        liveMain.postDelayed(ticker, 250L)
        onDispose { liveMain.removeCallbacks(ticker) }
    }

    val connectedDigest = state.connectedAddress?.let(::niuBleDeviceDigest)
    val connectingDigest = state.connectingAddress?.let(::niuBleDeviceDigest)
    val connectionInProgress = state.connectedAddress != null || state.connectingAddress != null
    val localVersionForPreview = niuBleCachedVersionForOfflinePreview(
        localProfile,
        connectionInProgress,
    )
    val candidateMatch = niuBlePrimaryCompleteMatch(
        state.protocolMatches,
        state.detectedProtocolVersion,
    )
    val rememberDigest = state.connectedAddress
        ?.takeIf { candidateMatch != null }
        ?.let(::niuBleDeviceDigest)

    if (homeDismiss == null) {
        if (diagnosticsLayout) {
            Group {
                Setting(SettingsSymbols.Antenna, IconBlue, "蓝牙连接与调试") { open = true }
            }
            Group("实验性功能") {
                Setting(SettingsSymbols.Photo, IconOrange,
                    if (photoOptions != null) "单图预览（实车发送请进入连接页）" else "蓝牙导航图片测试") {
                    previewOpen = true
                }
                Rule()
                Setting(SettingsSymbols.Repeat, IconBlue, "连续导航图片（本地回环）") {
                    streamOpen = true
                }
                Rule()
                Setting(SettingsSymbols.Compass, IconBlue, "蓝牙导航测试（本地）") {
                    navTestOpen = true
                }
                Rule()
                Setting(SettingsSymbols.ShieldCheck, IconGreen, "车辆认证（离线测试）") {
                    authTestOpen = true
                }
                Rule()
                Setting(SettingsSymbols.Key, IconBlue, "车辆授权会话") {
                    liveAuthOpen = true
                }
                Rule()
                Setting(SettingsSymbols.Sliders, IconGray, "蓝牙参数") {
                    settingsOpen = true
                }
                diagnosticsExtraExperimental?.let { extra ->
                    Rule()
                    extra()
                }
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (showConnection) FilledTonalButton(
                    onClick = { open = true },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("蓝牙连接与调试")
                }
                OutlinedButton(
                    onClick = { previewOpen = true },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(if (photoOptions != null) "单图预览（实车发送请进入连接页）" else "蓝牙导航图片测试")
                }
                OutlinedButton(
                    onClick = { streamOpen = true },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("连续导航图片（本地回环）")
                }
                OutlinedButton(
                    onClick = { navTestOpen = true },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("蓝牙导航测试（本地）")
                }
                OutlinedButton(
                    onClick = { authTestOpen = true },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("车辆认证（离线测试）")
                }
                OutlinedButton(
                    onClick = { liveAuthOpen = true },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("车辆授权会话")
                }
                OutlinedButton(
                    onClick = { settingsOpen = true },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("蓝牙参数")
                }
            }
        }
    }

    if (open && homeDismiss != null) {
        var presets by remember { mutableStateOf(NiuBlePresets.all(context)) }
        var selected by remember { mutableStateOf(NiuBlePresets.selected(context)) }
        val currentDigest = currentVehicleDigest
        val verifiedDigest = liveAuthState.context?.peer
            ?.takeIf { liveAuthState.authorized && currentVehicle?.matchesPeer(it) == true }
            ?.let(::niuBleDeviceDigest)
        val liveAvailability = runCatching { NiuAuthorizedIntegration.projectionAvailability() }.getOrNull()
        val liveSetupSession = liveAvailability?.takeIf { it.available }?.session
        val liveNetworkSetup = liveSetupSession?.let(::networkSetupFor)
        val presetCapabilityLabel = niuPresetSetupCapabilityLabel(
            credentials = currentVehicle,
            currentVaultCredentials = NiuKqiCredentialVault.current(),
            mode = capabilityMode,
            sessionAuthorized = liveSetupSession != null,
            setup = liveNetworkSetup,
        )
        val currentSessionDevice = verifiedDigest != null && verifiedDigest == currentDigest
        val currentDeviceDiagnostics = niuCurrentDeviceCapabilityDiagnostics(
            currentVehicle = currentVehicle,
            vaultVehicle = NiuKqiCredentialVault.current(),
            currentDeviceDigest = currentDigest,
            connectedDeviceDigest = connectedDigest,
            authorizedDeviceDigest = verifiedDigest,
            sessionAuthorized = liveAuthState.authorized,
            observedProtocolVersion = when {
                currentSessionDevice -> liveAuthState.context?.protocolVersion
                connectedDigest != null && connectedDigest == currentDigest -> candidateMatch?.protocolVersion
                else -> null
            },
            imageState = if (currentSessionDevice) liveAuthState.image else null,
            imageUnavailableReason = if (currentSessionDevice) liveAuthState.reason else null,
            setupVerifiedLabel = presetCapabilityLabel,
        )
        var candidate by remember { mutableStateOf<NiuBlePreset?>(null) }
        var sawScan by remember { mutableStateOf(false) }
        val close = {
            pendingPermission = null
            target = null
            diagnostics.record("停止蓝牙 · 用户关闭连接页")
            liveHost.stop()
            controller.onScreenExit()
            open = false
            homeDismiss()
        }
        var testIssue by remember { mutableStateOf<String?>(null) }
        var notifyRequested by remember { mutableStateOf(false) }
        var authRequested by remember { mutableStateOf(false) }
        LaunchedEffect(controller) {
            if (singleTest) {
                if (selected == null) {
                    testIssue = "请先在「蓝牙预设」中选择自动连接的仪表。"
                    return@LaunchedEffect
                }
                withContext(Dispatchers.IO) { NiuKqiCredentialVault.install(context.applicationContext) }
                if (NiuKqiCredentialVault.current() == null) {
                    testIssue = "请先登录小牛账户并选择车辆。"
                    return@LaunchedEffect
                }
            }
            if (!selectingPreset) requestScan()
        }
        if (singleTest) {
            LaunchedEffect(state.connectedAddress, state.gattRoles, state.notify.phase) {
                val address = state.connectedAddress ?: return@LaunchedEffect
                if (state.gattRoles == null || testIssue != null) return@LaunchedEffect
                if (NiuBlePresets.selected(context)?.digest != connectedDigest ||
                    NiuKqiCredentialVault.current()?.matchesPeer(address) != true) {
                    testIssue = "预设仪表与账户车辆不匹配，请检查后重试。"
                    return@LaunchedEffect
                }
                if (!notifyRequested && state.notify.phase == NiuBleNotifyPhase.OFF) {
                    notifyRequested = true
                    requestNotifications()
                } else if (state.notify.listening && !authRequested && !liveHost.state.active) {
                    val binding = controller.liveConnectionContext()
                    authRequested = true
                    if (binding == null || !liveHost.start(binding)) testIssue = "车辆授权未启动，请检查连接和账户。"
                }
            }
        }
        // Auto-start vehicle authorization once per connection when credentials are
        // loaded and match the connected dashboard, so the user does not have to
        // open the authorization dialog manually. The attempted key (connection
        // generation + peer + vehicle) prevents restart loops after a failure or
        // a manual stop on the same connection; a reconnect gets a new generation.
        var autoAuthKey by remember { mutableStateOf<String?>(null) }
        if (!selectingPreset && !singleTest) {
            LaunchedEffect(
                state.connectedAddress, state.notify.phase, state.protocolMatches,
                currentVehicle, liveAuthState.status,
            ) {
                if (liveHost.state.active) return@LaunchedEffect
                val vehicle = currentVehicle ?: return@LaunchedEffect
                val binding = controller.liveConnectionContext() ?: return@LaunchedEffect
                if (!vehicle.matchesPeer(binding.peer)) return@LaunchedEffect
                val key = "${binding.generation}:${binding.peer.lowercase()}:$currentVehicleDigest"
                if (autoAuthKey == key) return@LaunchedEffect
                autoAuthKey = key
                logLive("车辆授权会话：凭据已载入且仪表已连接，自动启动")
                liveHost.start(binding)
            }
        }
        // Auto-enable notifications once per connection in the projection flow, so
        // the chain connect -> notify -> authorize -> send needs no manual taps.
        var autoNotifyAddress by remember { mutableStateOf<String?>(null) }
        if (!selectingPreset && !singleTest) {
            LaunchedEffect(state.connectedAddress, state.gattRoles, state.notify.phase) {
                val address = state.connectedAddress
                if (address == null) {
                    autoNotifyAddress = null
                    return@LaunchedEffect
                }
                if (state.gattRoles != null &&
                    state.notify.phase == NiuBleNotifyPhase.OFF &&
                    autoNotifyAddress != address
                ) {
                    autoNotifyAddress = address
                    logLive("蓝牙通知：仪表已连接，自动开启接收")
                    requestNotifications()
                }
            }
        }
        LaunchedEffect(state.scanning, state.phase, state.notify.phase) {
            logLive("蓝牙 · 扫描=${state.scanning} · 连接=${state.phase} · 通知=${state.notify.phase.text}")
            if (state.scanning) sawScan = true
            else if (sawScan && target != null && !connectionInProgress) logLive("蓝牙投屏：扫描结束，未匹配预设")
        }
        LaunchedEffect(state.devices, state.scanning, target) {
            val saved = target ?: return@LaunchedEffect
            if (!state.scanning || connectionInProgress || NiuBlePresets.selected(context) != saved) return@LaunchedEffect
            niuBlePresetConflictMessage(saved.digest, currentDigest)?.let { conflict ->
                controller.stopScan()
                target = null
                sawScan = false
                logLive("蓝牙预设：" + conflict)
                return@LaunchedEffect
            }
            val match = state.devices.firstOrNull { niuBleDeviceDigest(it.address) == saved.digest }
                ?: return@LaunchedEffect
            if (singleTest && NiuKqiCredentialVault.current()?.matchesPeer(match.address) != true) {
                controller.stopScan()
                testIssue = "预设仪表与账户车辆不匹配，请检查后重试。"
                return@LaunchedEffect
            }
            target = null
            sawScan = false
            logLive("蓝牙投屏：已匹配预设仪表，正在连接")
            requestConnect(match.address)
        }
        var expanded by remember { mutableStateOf(true) }
        val ready = liveAuthState.authorized && liveAuthState.image == NiuLiveCapabilityState.BOUND
        if (!selectingPreset && !singleTest) {
            val noPreset = NiuBlePresets.selected(context) == null
            Row(
                Modifier.fillMaxWidth().clickable { expanded = true }.padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(state.status + " · " + liveAuthState.status.text,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("连接详情", style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.primary)
                    if (noPreset) {
                        Text("尚未选择蓝牙预设，请点击上方「蓝牙预设」选择仪表或手动连接。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, "连接详情",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            NiuLivePhotos(settings, diagnostics, currentPreviewFrame, ready, capture, logLive,
                pictureReady = pictureReady, carLifeStream = carLifeStream, onConfirmed = { confirmed = it },
                reconnect = liveReconnect, preview = {
                    val jpeg = confirmed
                    val bitmap = remember(jpeg) { jpeg?.let { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() } }
                    if (bitmap != null && jpeg != null) {
                        Text("蓝牙输出预览 · 最近已确认 JPEG · " + bitmap.width + "×" + bitmap.height +
                            " · " + jpeg.size + " 字节", style = MaterialTheme.typography.bodySmall)
                        Image(bitmap, "最近获仪表回执的蓝牙图片",
                            Modifier.fillMaxWidth().aspectRatio(bitmap.width.toFloat() / bitmap.height))
                    } else Text("蓝牙输出预览 · 等待仪表确认首图", style = MaterialTheme.typography.bodySmall)
                })
            TextButton(onClick = close) { Text("断开并关闭") }
        }
        if (singleTest) {
            val status = testIssue ?: when {
                sawScan && !state.scanning && target != null -> "未找到预设仪表，请检查车辆蓝牙后重新打开测试。"
                !state.notify.listening -> state.gattRoleFailure?.text ?: state.status
                !liveAuthState.authorized -> liveAuthState.status.text
                !ready -> "已授权，图片通道尚未就绪。"
                else -> null
            }
            NiuBleImagePreviewDialog(settings, state.detectedProtocolVersion, localVersionForPreview,
                liveState = liveAuthState, diagnostics = diagnostics, observedMtu = state.observedMtu,
                onLog = logLocal, onLiveLog = logLive, singleTest = true, preparationStatus = status,
                testConnectionValid = {
                    val binding = controller.liveConnectionContext()
                    val auth = liveHost.state
                    binding != null && auth.authorized && auth.image == NiuLiveCapabilityState.BOUND &&
                        binding == auth.context && NiuBlePresets.selected(context)?.digest == niuBleDeviceDigest(binding.peer) &&
                        NiuKqiCredentialVault.current()?.matchesPeer(binding.peer) == true
                },
                onDismiss = close)
        }
        val collapse: () -> Unit = { if (selectingPreset) close() else expanded = false }
        if (expanded && !singleTest) NiuPresetDialog(
            title = if (selectingPreset) "蓝牙预设" else "连接仪表",
            onDismissRequest = collapse,
            confirmText = "完成",
            onConfirm = collapse,
            dismissText = if (selectingPreset && onManualConnect != null) "手动连接" else null,
            onDismiss = { close(); onManualConnect?.invoke() },
        ) {
            Column(Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val presetConflict = niuBlePresetConflictMessage(
                    selected?.digest ?: NiuBlePresets.selected(context)?.digest,
                    currentDigest,
                )
                if (presetConflict != null) {
                    Text(presetConflict, color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall)
                }
                if (selectingPreset) {
                    currentVehicle?.let { vehicle ->
                        Text("当前车辆：" + (vehicle.vehicleLabel ?: vehicle.bleName ?: vehicle.maskedMac()),
                            style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                        Text(niuVehicleDashboardBleLabel(vehicle.projectionFeatures),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("配网能力：$presetCapabilityLabel" +
                            if (presetCapabilityLabel == "支持配网") "（当前会话已核实）"
                            else "（需当前设备授权并按连接方式确认）",
                            style = MaterialTheme.typography.bodySmall,
                            color = if (presetCapabilityLabel == "支持配网") MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("当前设备诊断（账户声明与会话验证分开显示）：",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        currentDeviceDiagnostics.lines.forEach { line ->
                            Text(line, style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Text("会话验证结果只属于当前绑定设备，不会标记给其他候选预设。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (vehicle.projectionFeatures["dashboard_ble"] == true) {
                            Text("仪表蓝牙仅为车辆级声明，不能指认附近某个广播设备就是仪表。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    Text("选择自己的仪表，投屏时会自动连接。", style = MaterialTheme.typography.bodyMedium)
                    Text("已保存", style = MaterialTheme.typography.titleSmall)
                    if (presets.isEmpty()) Text("尚未保存仪表", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    niuOrderPresetsForCurrentVehicle(presets, currentVehicle).forEach { item ->
                        val active = selected?.digest == item.digest
                        val current = niuPresetIsCurrentVehicle(item, currentVehicle)
                        val verified = verifiedDigest != null && verifiedDigest == item.digest
                        val tags = buildList {
                            if (current) add("当前车辆")
                            if (active) add("已选中 · 自动连接")
                            if (verified) add("已验证")
                        }
                        Text(item.name + " · " + niuBleMaskedDigest(item.digest) +
                            if (tags.isEmpty()) "" else " · " + tags.joinToString(" · "),
                            fontWeight = FontWeight.SemiBold)
                        Row {
                            TextButton(onClick = {
                                selected = if (active) null else item
                                NiuBlePresets.select(context, selected)
                            }) { Text(if (active) "关闭自动连接" else "设为自动连接") }
                            TextButton(onClick = {
                                NiuBlePresets.forget(context, item)
                                presets = NiuBlePresets.all(context)
                                selected = NiuBlePresets.selected(context)
                            }) { Text("忘记") }
                        }
                    }
                } else {
                    Text(photoOptions?.model?.title.orEmpty(), fontWeight = FontWeight.SemiBold)
                    target?.let {
                        Text(if (sawScan && !state.scanning) "未发现预设仪表，可重新扫描或手动选择。"
                             else "预设仪表：" + it.name)
                    }
                }
                if (selectingPreset) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically) {
                        Text("附近设备", style = MaterialTheme.typography.titleSmall)
                        TextButton(onClick = { if (state.scanning) controller.stopScan() else requestScan() }) {
                            Text(if (state.scanning) "停止扫描" else "扫描")
                        }
                    }
                    Text(if (state.scanning) "正在查找附近的 NIU Link 和其他设备…" else state.status,
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    val currentDevice = niuFindCurrentVehicleDevice(state.devices, currentVehicle)
                    val groups = state.devices
                        .filter { currentDevice == null || it.address != currentDevice.address }
                        .partition { niuIsLinkName(it.name) }
                    val scanSections = buildList {
                        if (currentDevice != null) add("当前车辆" to listOf(currentDevice))
                        add("NIU Link" to groups.first)
                        add("其他设备" to groups.second)
                    }
                    scanSections.forEach { (title, devices) ->
                        if (devices.isNotEmpty()) {
                            Text(title, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                            androidx.compose.material3.Surface(shape = MaterialTheme.shapes.large,
                                color = MaterialTheme.colorScheme.surface) {
                                Column {
                                    devices.forEachIndexed { index, device ->
                                        val digest = niuBleDeviceDigest(device.address)
                                        val current = currentDigest != null && digest == currentDigest
                                        val selectedItem = selected?.digest == digest
                                        val verified = verifiedDigest != null && digest == verifiedDigest
                                        if (index > 0) HorizontalDivider()
                                        Column(Modifier.fillMaxWidth().clickable {
                                            candidate = NiuBlePreset(digest, device.displayName)
                                        }.padding(horizontal = 16.dp, vertical = 12.dp)) {
                                            Text(device.displayName, style = MaterialTheme.typography.bodyLarge)
                                            Text((if (current) "当前车辆 · " else "") +
                                                (if (selectedItem) "已选中 · 自动连接 · " else "") +
                                                (if (verified) "已验证 · " else "") +
                                                device.shortId + (if (device.rssi == 127) "" else " · " + device.rssi + " dBm"),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                    }
                                }
                            }
                        }
                    }
                } else if (!connectionInProgress) {
                    Text(state.status, color = MaterialTheme.colorScheme.primary)
                    OutlinedButton(onClick = {
                        if (state.scanning) controller.stopScan() else requestScan()
                    }, modifier = Modifier.fillMaxWidth()) {
                        Text(if (state.scanning) "停止扫描" else "扫描附近蓝牙")
                    }
                    state.devices.sortedBy { if (niuBleDeviceDigest(it.address) == selected?.digest) 0 else 1 }
                        .forEach { device ->
                            TextButton(onClick = {
                                target = null
                                requestConnect(device.address)
                            }, modifier = Modifier.fillMaxWidth()) {
                                Text(device.displayName + " · " + device.shortId + " · " + device.rssi + " dBm")
                            }
                        }
                } else {
                    Text(state.status, color = MaterialTheme.colorScheme.primary)
                    TextButton(onClick = { diagnostics.record("停止蓝牙 · 用户断开"); liveHost.stop(); controller.disconnect() }) { Text("断开连接") }
                    if (state.connected) {
                        Text(state.connectedName ?: "蓝牙仪表")
                        if (state.gattRoles == null) {
                            Text(state.gattRoleFailure?.text ?: "等待识别仪表服务…")
                        } else {
                            Text("接收通知 · " + state.notify.phase.text)
                            if (state.notify.phase == NiuBleNotifyPhase.LISTENING) {
                                val vehicle = currentVehicle
                                val address = state.connectedAddress
                                when {
                                    vehicle == null -> {
                                        Text("未登录小牛账户 / 未载入车辆凭据，无法完成车辆授权投屏。",
                                            color = MaterialTheme.colorScheme.error)
                                        Text("登录小牛账户并选择这辆车后，会自动启动车辆授权会话。",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        FilledTonalButton(onClick = { credentialOpen = true },
                                            modifier = Modifier.fillMaxWidth()) {
                                            Text("登录小牛账户导入凭据")
                                        }
                                    }
                                    address != null && !vehicle.matchesPeer(address) -> {
                                        Text("已载入的车辆凭据与当前连接的仪表不匹配，请重新登录并选择这辆车。",
                                            color = MaterialTheme.colorScheme.error)
                                        FilledTonalButton(onClick = { credentialOpen = true },
                                            modifier = Modifier.fillMaxWidth()) {
                                            Text("重新登录小牛账户选车")
                                        }
                                    }
                                    else -> {
                                        Text("车辆授权 · " + liveAuthState.status.text)
                                        if (!liveAuthState.active) {
                                            FilledTonalButton(onClick = { liveAuthOpen = true },
                                                modifier = Modifier.fillMaxWidth()) { Text("车辆授权会话") }
                                        }
                                    }
                                }
                            } else {
                                FilledTonalButton(onClick = requestNotifications,
                                    enabled = state.notify.phase != NiuBleNotifyPhase.ENABLING &&
                                        state.notify.phase != NiuBleNotifyPhase.STOPPING,
                                    modifier = Modifier.fillMaxWidth()) { Text("开启通知") }
                            }
                        }
                    }
                }
                if (!selectingPreset) {
                    if (liveAuthState.authorized && !ready) Text("已授权，图片通道尚未就绪。")
                    if (ready) {
                        OutlinedButton(onClick = { previewOpen = true }, modifier = Modifier.fillMaxWidth()) {
                            Text("单张图片测试")
                        }
                    }
                    Text("点完成回到首页，可刷新画面或连续发送。", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        candidate?.let { item ->
            NiuPresetDialog(
                title = item.name,
                onDismissRequest = { candidate = null },
                confirmText = "保存并自动连接",
                onConfirm = {
                    controller.stopScan()
                    NiuBlePresets.select(context, item)
                    candidate = null
                    close()
                },
                dismissText = "取消",
                onDismiss = { candidate = null },
            ) {
                Text("保存名称和设备标识摘要，启动蓝牙投屏时自动连接此仪表？")
            }
        }
    }
    if (open && homeDismiss == null) {
        val keepNetwork = wifiOwner != null && liveAuthState.authorized &&
            liveAuthState.projection == NiuLiveCapabilityState.BOUND
        val closeDialog = {
            open = false
            pendingPermission = null
            if (!keepNetwork) {
                liveHost.stop()
                controller.onScreenExit()
            }
            Unit
        }
        AlertDialog(
            onDismissRequest = closeDialog,
            title = { Text("蓝牙连接与调试") },
        text = {
            Column(
                Modifier
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                if (photoOptions != null) {
                        Text("${photoOptions.model.title} · 连接仪表、开启通知并启动车辆授权会话。保持本页打开。")
                        OutlinedButton(onClick = { previewOpen = true }, modifier = Modifier.fillMaxWidth()) {
                            Text("单张图片测试")
                        }
                        NiuLivePhotos(settings, diagnostics, currentPreviewFrame,
                            liveAuthState.authorized && liveAuthState.image == NiuLiveCapabilityState.BOUND,
                            capture, logLive)
                    }
                    Text(
                        NIU_BLE_WARNING,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(10.dp))
                OutlinedButton(onClick = { logOpen = true }, modifier = Modifier.fillMaxWidth()) {
                    Text("BLE 诊断日志")
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    "本地仪表",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    "只在本机保存 GATT 连接摘要和协议推断；不保存授权或就绪状态，也不代表业务会话或投屏可用。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (localProfile == null) {
                    Text(
                        "未保存本地仪表。连接并识别小牛服务、配套特征齐全后可显式记住当前设备。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    val profile = localProfile!!
                    Text(
                        "已记住 GATT 设备（未授权） · 摘要 ${profile.maskedDigest}",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        "协议 v${profile.protocolVersion}（按服务推断） · 能力：${profile.capability.title}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    val warning = when {
                        state.connectedAddress == null -> null
                        connectedDigest != profile.digest ->
                            "当前连接的设备不是本地档案；本次不会复用档案版本或能力。"
                        state.services.isEmpty() -> "正在重新校验当前设备的服务与特征…"
                        else -> {
                            val savedMatch = state.protocolMatches.firstOrNull {
                                it.protocolVersion == profile.protocolVersion
                            }
                            when {
                                state.detectedProtocolVersion != null &&
                                    state.detectedProtocolVersion != profile.protocolVersion ->
                                    "当前优先协议版本 v${state.detectedProtocolVersion} 与档案 v${profile.protocolVersion} 不一致；请重新保存或忘记。"
                                savedMatch == null ->
                                    "当前设备未发现档案中的协议版本 ${profile.protocolVersion}；档案已过期，请重新保存或忘记。"
                                savedMatch.hasBothCharacteristics != true ->
                                    "当前设备的配套特征不完整；本地档案不视为可用，请重新保存或忘记。"
                                else ->
                                    "当前设备与本地档案匹配；仍需每次重新发现服务，且不代表授权、业务就绪或投屏可用。"
                            }
                        }
                    }
                    warning?.let {
                        Text(
                            it,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    val canEditSavedProfile = niuBleCanEditLocalCapability(
                        profile,
                        connectedDigest,
                        connectingDigest,
                    )
                    if (canEditSavedProfile) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            FilterChip(
                                selected = capabilityDraft == NiuBleLocalCapability.UNKNOWN,
                                onClick = { capabilityDraft = NiuBleLocalCapability.UNKNOWN },
                                label = { Text(NiuBleLocalCapability.UNKNOWN.title) },
                            )
                            FilterChip(
                                selected = capabilityDraft == NiuBleLocalCapability.WIFI_MIRROR,
                                onClick = { capabilityDraft = NiuBleLocalCapability.WIFI_MIRROR },
                                label = { Text(NiuBleLocalCapability.WIFI_MIRROR.title) },
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            FilterChip(
                                selected = capabilityDraft == NiuBleLocalCapability.BLE_IMAGE,
                                onClick = { capabilityDraft = NiuBleLocalCapability.BLE_IMAGE },
                                label = { Text(NiuBleLocalCapability.BLE_IMAGE.title) },
                            )
                            FilterChip(
                                selected = capabilityDraft == NiuBleLocalCapability.BLE_DIRECTION,
                                onClick = { capabilityDraft = NiuBleLocalCapability.BLE_DIRECTION },
                                label = { Text(NiuBleLocalCapability.BLE_DIRECTION.title) },
                            )
                        }
                        Text(
                            capabilityDraft.guidance,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        TextButton(
                            enabled = capabilityDraft != profile.capability,
                            onClick = {
                                val updated = profile.copy(capability = capabilityDraft)
                                NiuBleLocalProfileStore.save(context, updated)
                                localProfile = NiuBleLocalProfileStore.load(context)
                            },
                        ) {
                            Text("保存本地能力")
                        }
                    } else {
                        Text(
                            "当前连接或正在连接的是另一台设备；先记住或替换当前仪表后才能修改本地能力。仍可忘记已保存档案。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
                if (state.connectedAddress != null) {
                    val completeMatch = candidateMatch
                    val candidateDigest = rememberDigest
                    if (completeMatch != null && candidateDigest != null) {
                        val matchVersion = completeMatch.protocolVersion
                        val rememberLabel = when {
                            localProfile == null -> "记住当前仪表"
                            localProfile?.digest == candidateDigest -> "更新当前仪表"
                            else -> "替换并记住当前仪表"
                        }
                        OutlinedButton(onClick = {
                            val capability = localProfile
                                ?.takeIf { it.digest == candidateDigest }
                                ?.capability ?: NiuBleLocalCapability.UNKNOWN
                            NiuBleLocalProfileStore.save(
                                context,
                                NiuBleLocalProfile(candidateDigest, matchVersion, capability),
                            )
                            localProfile = NiuBleLocalProfileStore.load(context)
                        }) {
                            Text(rememberLabel)
                        }
                    } else {
                        Text(
                            "当前连接尚未完成主协议的小牛服务与配套特征校验，暂不能记住。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (localProfile != null) {
                    TextButton(onClick = {
                        NiuBleLocalProfileStore.clear(context)
                        localProfile = null
                        capabilityDraft = NiuBleLocalCapability.UNKNOWN
                    }) {
                        Text("忘记仪表")
                    }
                }
                Text(
                    "重新扫描后点按标有“已记住 · 点按重连”的同一设备；同名设备不会匹配，也不会自动连接。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            if (state.scanning) controller.stopScan() else requestScan()
                        },
                    ) {
                        Text(if (state.scanning) "停止扫描" else "扫描附近蓝牙")
                    }
                    if (state.connected || state.connectingAddress != null) {
                        TextButton(onClick = {
                            liveHost.stop()
                            controller.disconnect()
                        }) {
                            Text("断开连接")
                        }
                    }
                    TextButton(onClick = { previewOpen = true }) {
                        Text("图片预览")
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { navTestOpen = true }) {
                        Text("导航测试")
                    }
                    TextButton(onClick = { liveAuthOpen = true }) {
                        Text("车辆授权会话")
                    }
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    state.status,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                if (state.connectedAddress != null) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "已连接蓝牙设备：${state.connectedName ?: "蓝牙设备"}（${niuBleShortId(state.connectedAddress!!)}）",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    if (state.services.isNotEmpty()) {
                        Spacer(Modifier.height(6.dp))
                        if (state.protocolMatches.isEmpty()) {
                            Text(
                                "未识别到小牛服务",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            state.protocolMatches.forEach { match ->
                                Text(
                                    "协议版本 ${match.protocolVersion}（按服务推断）",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    match.serviceUuid,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = FontFamily.Monospace,
                                )
                                Text(
                                    niuBleMatchStatus(match),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }

                if (state.connectedAddress != null && state.services.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    HorizontalDivider()
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "实时接收（通知）",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    val roles = state.gattRoles
                    if (roles == null) {
                        Text(
                            "主协议配套特征不完整或重复：${state.gattRoleFailure?.text ?: "未识别"}。通知保持关闭，也不会自动订阅。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        Text(
                            "接收特征（通知）：${roles.notifyUuid}",
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                        )
                        Text(
                            "发送特征（TX）：${roles.txUuid} · ${niuBleTxSupportText(roles)}",
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                        )
                        val notify = state.notify
                        Text(
                            "链路状态：${notify.phase.text} · 已接收 ${notify.packets} 包 / ${notify.bytes} 字节",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            state.observedMtu?.let { "MTU：已观测 $it（GATT 回调，真实值）" }
                                ?: "MTU：未观测（未知）；不把离线估算当作真实值。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (notify.phase == NiuBleNotifyPhase.LISTENING ||
                                notify.phase == NiuBleNotifyPhase.ENABLING ||
                                notify.phase == NiuBleNotifyPhase.STOPPING
                            ) {
                                OutlinedButton(
                                    onClick = {
                                        liveHost.stop()
                                        controller.stopNotifications()
                                    },
                                    enabled = notify.phase != NiuBleNotifyPhase.STOPPING,
                                ) { Text("停止通知") }
                            } else {
                                OutlinedButton(onClick = requestNotifications) {
                                    Text("开启通知")
                                }
                            }
                        }
                        Text(
                            if (state.liveAuthorization?.navigation == true) {
                                "仅接收通知并统计包数与字节数，不保存内容、不显示原始报文。车辆授权会话已绑定导航字段能力；写入仍只由现有授权测试显式触发。"
                            } else {
                                "仅接收通知并统计包数与字节数，不保存内容、不显示原始报文。TX 未注入授权导航会话，保持禁用；本页没有发送入口。"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    val liveBinding = state.liveAuthorization
                    if (liveBinding != null) {
                        Text(
                            "车辆授权会话：已建立（连接代次 ${liveBinding.generation}）· " +
                                "投影 ${if (liveBinding.projection) "已绑定" else "未提供"} · " +
                                "图片 ${if (liveBinding.image) "已绑定" else "未提供"} · " +
                                "导航 ${if (liveBinding.navigation) "已绑定" else "未提供"}。" +
                                "仍不代表仪表已显示、投屏成功或图片已发送。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        if (liveAuthState.context?.protocolVersion == 21) {
                            Text(
                                "协议 v2.1 图片：仅使用无旧版 AES 的图片帧与严格回执，不发送旧版进入/状态指令；请先确认仪表已进入图片导航，停止沿用现有安全退出。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    } else {
                        Text(
                            "业务会话：不可用（无车辆授权，也没有已验证的发送命令）。即使通知已开启，也只代表 GATT 链路可收包，不代表授权、业务就绪或投屏可用。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }

                if (state.devices.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    Text(
                        "附近蓝牙设备（${state.devices.size}）",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    state.devices
                        .sortedBy { device ->
                            if (localProfile?.digest == niuBleDeviceDigest(device.address)) 0 else 1
                        }
                        .forEach { device ->
                        val connected = state.connectedAddress.equals(device.address, ignoreCase = true)
                        val connecting = state.connectingAddress.equals(device.address, ignoreCase = true)
                        val remembered = localProfile?.digest == niuBleDeviceDigest(device.address)
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable(enabled = !connected && !connecting) {
                                    requestConnect(device.address)
                                }
                                .padding(vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    device.displayName,
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    "${device.shortId} · ${device.rssi} dBm",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    fontFamily = FontFamily.Monospace,
                                )
                                if (remembered) {
                                    Text(
                                        "已记住 · 点按重连",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                }
                            }
                            TextButton(
                                onClick = { requestConnect(device.address) },
                                enabled = !connected && !connecting,
                            ) {
                                Text(
                                    when {
                                        connected -> "已连接"
                                        connecting -> "连接中…"
                                        else -> "连接"
                                    },
                                )
                            }
                        }
                    }
                } else if (!state.scanning) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "未发现设备。扫描不按名称过滤，请选择自己的蓝牙设备。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                if (state.connectedAddress != null) {
                    Spacer(Modifier.height(10.dp))
                    HorizontalDivider()
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "GATT 服务（${state.services.size}）",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    if (state.services.isEmpty()) {
                        Text(
                            "正在发现服务…",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        val effectiveVersion = settings.effectiveProtocolVersion(
                            state.detectedProtocolVersion,
                        )
                        val versionLabel = when {
                            settings.protocolVersion != 0 ->
                                "手动覆盖协议 v${settings.protocolVersion}（仅估算）"
                            state.detectedProtocolVersion != null ->
                                "检测协议 v$effectiveVersion（按服务推断）"
                            else -> "未检测到小牛服务，示例假设协议 v$effectiveVersion"
                        }
                        val calculatedBudget = niuBlePayloadBudget(settings.mtu, effectiveVersion)
                        val effectivePayload = settings.effectivePayloadBudget(
                            state.detectedProtocolVersion,
                        )
                        val manualLimit = if (settings.payloadLimit > 0) {
                            "，手动上限 ${settings.payloadLimit}"
                        } else {
                            ""
                        }
                        Text(
                            "仅枚举 UUID 与属性；默认不订阅，也不会自动探测。真实 MTU：" +
                                (state.observedMtu?.let { "已观测 $it（回调）" } ?: "未观测（未知）") +
                                "。离线估算仍使用保存的假设 MTU ${settings.mtu}，$versionLabel；有效 payload $effectivePayload（协议预算 $calculatedBudget$manualLimit），仅为估算，不代表真实连接。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        state.services.forEach { service ->
                            Spacer(Modifier.height(6.dp))
                            Text(
                                service.uuid,
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.SemiBold,
                            )
                            if (service.characteristics.isEmpty()) {
                                Text(
                                    "  无特征",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            } else {
                                service.characteristics.forEach { characteristic ->
                                    Text(
                                        "  ${characteristic.uuid}",
                                        style = MaterialTheme.typography.bodySmall,
                                        fontFamily = FontFamily.Monospace,
                                    )
                                    Text(
                                        "    属性：${niuBlePropertyLabels(characteristic.properties).joinToString(" / ")}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }

                Spacer(Modifier.height(12.dp))
                Text(
                    "配网授权成功后可保留连接返回。诊断页退出会停止测试。主动共享屏幕时可在系统通知中停止。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = closeDialog,
            ) {
                Text(if (keepNetwork) "保留连接并返回配网" else if (liveAuthState.active) "关闭并停止会话" else "关闭")
            }
        },
        )
    }

    if (logOpen) {
        NiuBleDiagnosticDialog(diagnostics) { logOpen = false }
    }

    if (credentialOpen) {
        NiuKqiCredentialDialog(
            onDismiss = { credentialOpen = false },
            onLoaded = { loaded ->
                currentVehicle = loaded
                credentialOpen = false
            },
        )
    }

    if (liveAuthOpen) {
        NiuLiveAuthorizationDialog(
            controller = controller,
            host = liveHost,
            state = liveAuthState,
            onDismiss = { liveAuthOpen = false },
        )
    }

    if (navTestOpen) {
        NiuNavigationTestDialog(onDismiss = { navTestOpen = false }, onLog = logLocal, onLiveLog = logLive)
    }

    if (authTestOpen) {
        NiuVehicleAuthDialog(onDismiss = { authTestOpen = false }, onLog = logLocal)
    }

    if (previewOpen) {
        NiuBleImagePreviewDialog(
            settings,
            state.detectedProtocolVersion,
            localVersionForPreview,
            liveState = liveAuthState,
            diagnostics = diagnostics,
            observedMtu = state.observedMtu,
            onLog = logLocal,
            onLiveLog = logLive,
            onConfirmed = { confirmed = it }, singleTest = singleTest,
        ) { previewOpen = false }
    }

    if (streamOpen) {
        NiuBleStreamDialog(
            settings = settings,
            detectedProtocolVersion = state.detectedProtocolVersion,
            localProfileVersion = localVersionForPreview,
            localCapability = localProfile
                ?.takeIf { niuBleCanEditLocalCapability(it, connectedDigest, connectingDigest) }
                ?.capability,
            currentPreviewFrame = currentPreviewFrame,
            onLog = logLocal,
            onLiveLog = logLive,
            onDismiss = { streamOpen = false },
        )
    }

    if (settingsOpen) {
        NiuBleSettingsDialog(
            initial = baseSettings,
            onDismiss = { settingsOpen = false },
            onSave = { saved ->
                NiuBleSettingsStore.save(context, saved)
                baseSettings = NiuBleSettingsStore.load(context)
                settingsOpen = false
            },
        )
    }
}
