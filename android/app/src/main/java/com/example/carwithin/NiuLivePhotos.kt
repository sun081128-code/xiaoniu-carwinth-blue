package com.example.carwithin

import android.app.Activity
import android.media.projection.MediaProjectionManager
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.*

/** Serial sampling deliberately leaves no pending images behind a slow receiver. */
@Composable
internal fun NiuLivePhotos(
    settings: NiuBleSettings,
    diagnostics: NiuBleDiagnosticLog,
    currentFrame: (() -> Pair<Long, ByteArray>?)?,
    ready: Boolean,
    capture: MutableState<NiuScreenCaptureService.Capture?>,
    onLog: (String) -> Unit,
    pictureReady: Boolean = false,
    onConfirmed: (ByteArray) -> Unit = {},
    carLifeStream: MutableState<Boolean>? = null,
    preview: (@Composable () -> Unit)? = null,
    reconnect: NiuBleLiveReconnectController? = null,
) {
    val options = settings.photoOptions ?: return
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    var status by remember { mutableStateOf("请先确认单图出图。共享屏幕会发送可见内容，建议只共享地图应用。") }
    var sending by remember { mutableStateOf<Job?>(null) }
    var pending by remember { mutableStateOf<NiuBleFileSession?>(null) }
    var transferringSession by remember { mutableStateOf<NiuBleFileSession?>(null) }

    var refreshPending by remember { mutableStateOf(false) }
    var single by remember { mutableStateOf(false) }
    var transmitting by remember { mutableStateOf(false) }
    var stopping by remember { mutableStateOf(false) }
    fun cancelTransferSession(reason: String) {
        val active = transferringSession
        transferringSession = null
        if (active == null) return
        // Cancel this exact transfer session only: never perform a global registry lookup then
        // stop another (possibly replacement-generation) session. Mixed sessions clear queued
        // frames, timers, in-flight callbacks and run the existing provider abort path.
        (active as? NiuBleMixedWriteSession)?.cancel(reason)
    }

    fun stop(reason: String) {
        pending = null
        reconnect?.cancel(reason)
        cancelTransferSession(reason)
        if (sending == null) return
        diagnostics.record("停止图片发送 · $reason · 已取消当前在途发送与计时器")
        capture.value?.stop(context)
        capture.value = null
        sending?.cancel()
        status = "连续发送已停止 · $reason"
    }

    fun start(session: NiuBleFileSession, screen: NiuScreenCaptureService.Capture?, once: Boolean = false) {
        if (sending != null || session !== NiuAuthorizedIntegration.imageAvailability().session) {
            screen?.stop(context)
            status = "授权会话已变化，未发送"
            return
        }
        single = once
        stopping = false
        carLifeStream?.value = !once && screen == null
        refreshPending = false
        capture.value = screen
        reconnect?.arm(options.model, session, options.autoReconnect && !once && screen == null)
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val adaptive = NiuBleAdaptiveTransfer(
                settings.subsequentQuality.coerceIn(1, 100),
                upperBytes = settings.photoMaxBytes,
            )
            if (!once) NiuBleTransferStatsStore.reset()
            var previous: ByteArray? = null
            var count = 0
            var serial: Long? = null
            var missingSince = SystemClock.elapsedRealtime()
            var activeSession = session
            var reconnectAttempted = false
            var lastEncodedQuality: Int? = null
            status = "等待首张画面…"

            suspend fun recoverAfterUnexpectedDisconnect(): Boolean {
                reconnectAttempted = false
                if (!once) NiuBleTransferStatsStore.reset()
                val bridge = reconnect ?: return false
                if (once || stopping || screen != null || !options.autoReconnect) return false
                if (!bridge.beginUnexpectedDisconnect(true, screenCapture = false)) {
                    when (val state = bridge.readStatus()) {
                        is NiuBleReconnectStatus.Failed -> {
                            status = state.message
                            reconnectAttempted = true
                        }
                        is NiuBleReconnectStatus.Cancelled -> {
                            status = state.message
                            reconnectAttempted = true
                        }
                        else -> Unit
                    }
                    return false
                }
                reconnectAttempted = true
                status = "蓝牙意外断开，正在自动重连并等待重新授权…"
                onLog("连续投屏意外断连 · 开始有限自动重连")
                val waitStartedAt = SystemClock.elapsedRealtime()
                var resumedAt: Long? = null
                while (isActive) {
                    if (stopping) {
                        bridge.cancel("用户停止")
                        status = "已完成当前图片，按要求停止"
                        return false
                    }
                    val now = SystemClock.elapsedRealtime()
                    val waitState = bridge.readStatus()
                    val liveNow = NiuAuthorizedIntegration.imageAvailability()
                    val nextSession = liveNow.session
                    val freshSessionReady = liveNow.available && nextSession != null &&
                        nextSession.ready && nextSession !== activeSession
                    when (val decision = niuBleReconnectWaitDecision(
                        status = waitState,
                        nowMs = now,
                        startedAtMs = waitStartedAt,
                        resumedAtMs = resumedAt,
                        freshSessionReady = freshSessionReady,
                    )) {
                        NiuBleReconnectWaitDecision.Resume -> {
                            val readySession = nextSession
                            if (readySession == null) {
                                bridge.cancel("恢复等待结束")
                                status = "自动重连已恢复但图片会话不可用，请手动重试"
                                return false
                            }
                            activeSession = readySession
                            previous = null
                            count = 0
                            serial = null
                            missingSince = SystemClock.elapsedRealtime()
                            refreshPending = false
                            lastEncodedQuality = null
                            adaptive.reset(settings.subsequentQuality, settings.photoMaxBytes)
                            if (!once) NiuBleTransferStatsStore.reset()
                            status = "蓝牙已恢复并重新授权，从首图继续…"
                            onLog("自动重连恢复 · 已重新授权，从首图继续")
                            return true
                        }
                        is NiuBleReconnectWaitDecision.Stop -> {
                            bridge.cancel("恢复等待结束")
                            status = decision.message
                            return false
                        }
                        is NiuBleReconnectWaitDecision.Continue -> {
                            if (waitState is NiuBleReconnectStatus.Resumed && resumedAt == null) {
                                resumedAt = now
                            }
                            delay(decision.delayMs)
                        }
                    }
                }
                return false
            }

            try {
                while (isActive) {
                    val start = SystemClock.elapsedRealtime()
                    val live = NiuAuthorizedIntegration.imageAvailability()
                    if (!live.available || live.session !== activeSession || screen?.active == false) {
                        if (screen?.active == false) {
                            status = "屏幕共享已结束"
                            break
                        }
                        if (recoverAfterUnexpectedDisconnect()) continue
                        if (!reconnectAttempted) {
                            status = when {
                                options.autoReconnect && screen == null && !once ->
                                    "蓝牙连接已断开，无法自动恢复，请手动重试"
                                options.autoReconnect && screen != null && !once ->
                                    "蓝牙或屏幕共享已断开，不会自动续开屏幕录制，请手动重试"
                                else -> "共享已结束或车辆会话失效，已停止"
                            }
                        }
                        break
                    }
                    val frame = withContext(Dispatchers.Default) {
                        if (screen != null) screen.latest.get() else currentFrame?.invoke()
                    }
                    if (frame == null) {
                        if (start - missingSince > 5000) {
                            status = "没有可用画面，已停止。请先启动本机 CarLife 或重新授权共享。"
                            break
                        }
                        delay(60)
                        continue
                    }
                    missingSince = start
                    val force = refreshPending
                    refreshPending = false
                    if (!force && serial == frame.first) {
                        delay(40)
                        continue
                    }
                    serial = frame.first
                    adaptive.updateUpperQuality(settings.subsequentQuality)
                    adaptive.updateUpperBytes(settings.photoMaxBytes)
                    val adaptiveFrame = options.adaptiveTransfer && count > 0 && !force && !once
                    val qualityOverride = when {
                        adaptiveFrame -> adaptive.qualityForNextFrame()
                        count > 0 && !force && !once -> lastEncodedQuality?.let {
                            (it + 2).coerceAtMost(settings.subsequentQuality.coerceIn(1, 100))
                        }
                        else -> null
                    }
                    var usedAdaptiveLimit = false
                    var prepareSettings = settings
                    if (adaptiveFrame) {
                        val target = adaptive.byteTargetForNextFrame()
                        if (target < settings.photoMaxBytes) {
                            prepareSettings = settings.withPhotoLimit(target)
                            usedAdaptiveLimit = true
                        }
                    }
                    var prepared = withContext(Dispatchers.Default) {
                        niuBlePrepareNavigationImage(
                            frame.second,
                            prepareSettings,
                            subsequent = count > 0,
                            qualityOverride = qualityOverride,
                            fitEntireFrame = screen == null,
                        )
                    }
                    if (prepared !is NiuBleImagePreparation.Ready && usedAdaptiveLimit) {
                        adaptive.fallbackToUpperBytes()
                        onLog("自适应单图目标过低，已回退用户上限 ${settings.photoMaxBytes} 字节")
                        prepared = withContext(Dispatchers.Default) {
                            niuBlePrepareNavigationImage(
                                frame.second,
                                settings,
                                subsequent = count > 0,
                                qualityOverride = qualityOverride,
                                fitEntireFrame = screen == null,
                            )
                        }
                    }
                    val image = prepared as? NiuBleImagePreparation.Ready
                    if (image == null) {
                        val reason = (prepared as? NiuBleImagePreparation.Failed)?.reason
                        status = "图片准备失败" + (reason?.let { "：$it" } ?: "") + "，已停止"
                        break
                    }
                    val jpeg = image.image.jpeg
                    if (!force && options.skipSame && jpeg.contentEquals(previous)) {
                        delay(100)
                        continue
                    }
                    if (screen?.active == false) {
                        status = "屏幕共享已结束"
                        break
                    }
                    status = if (count == 0) "等待首图启动、图片信息和分组确认…" else "已确认 $count 张，发送下一张…"
                    transmitting = true
                    transferringSession = activeSession
                    val result = try {
                        withContext(Dispatchers.IO) {
                            val transfer = coroutineContext.job
                            NiuBleFileTransfer.transfer(jpeg, settings, activeSession, diagnostics = diagnostics,
                                isCancelled = { !transfer.isActive || screen?.active == false })
                        }
                    } finally {
                        if (transferringSession === activeSession) transferringSession = null
                        transmitting = false
                    }
                    if (activeSession !== NiuAuthorizedIntegration.imageAvailability().session) {
                        val liveNow = NiuAuthorizedIntegration.imageAvailability()
                        if (!liveNow.available || liveNow.session !== activeSession) {
                            reconnectAttempted = false
                            if (recoverAfterUnexpectedDisconnect()) continue
                            if (reconnectAttempted) break
                            status = if (options.autoReconnect && screen == null && !once) {
                                "蓝牙连接已断开，无法自动恢复，请手动重试"
                            } else if (options.autoReconnect && screen != null) {
                                "蓝牙或屏幕共享已断开，不会自动续开屏幕录制，请手动重试"
                            } else {
                                "车辆会话已变化，已停止"
                            }
                            break
                        }
                        status = "车辆会话已变化，已停止"
                        break
                    }
                    if (!result.success || result.skipped || result.ackGroups < 1) {
                        val liveNow = NiuAuthorizedIntegration.imageAvailability()
                        val sessionLost = !liveNow.available || liveNow.session !== activeSession
                        // Non-skipped failures already fail/abort this exact mixed session in
                        // finishPhoto; do not globally stop a replacement session. Skipped small
                        // images keep the session usable for the next frame.
                        reconnectAttempted = false
                        if (sessionLost && recoverAfterUnexpectedDisconnect()) continue
                        if (reconnectAttempted) break
                        status = if (sessionLost && options.autoReconnect && screen == null && !once) {
                            "蓝牙连接已断开，无法自动恢复，请手动重试"
                        } else if (sessionLost && options.autoReconnect && screen != null) {
                            "蓝牙或屏幕共享已断开，不会自动续开屏幕录制，请手动重试"
                        } else {
                            "第 ${count + 1} 张未获完整确认，已停止 · ${result.reason ?: "未确认"}"
                        }
                        break
                    }
                    lastEncodedQuality = image.image.quality
                    onConfirmed(jpeg)
                    previous = jpeg
                    count++
                    val elapsed = SystemClock.elapsedRealtime() - start
                    val confirmDuration = result.durationMillis.takeIf { it > 0L } ?: elapsed
                    if (options.adaptiveTransfer && !once) {
                        adaptive.record(confirmDuration, result.retransmits, jpeg.size)
                    }
                    if (!once) {
                        val nextTarget = if (options.adaptiveTransfer) {
                            adaptive.byteTargetForNextFrame()
                        } else {
                            settings.photoMaxBytes
                        }
                        NiuBleTransferStatsStore.record(
                            nowMs = SystemClock.elapsedRealtime(),
                            bytes = jpeg.size,
                            durationMs = confirmDuration,
                            retransmits = result.retransmits,
                            chunks = result.chunks,
                            targetBytes = nextTarget,
                        )
                    }
                    status = "已确认 $count 张 · ${jpeg.size} 字节 · $elapsed ms · ${result.chunks} 片 · 补发 ${result.retransmits} 片 · 请核对仪表显示"
                    val baseInterval = options.intervalMs(result.chunks)
                    val effectiveInterval = if (options.adaptiveTransfer) {
                        adaptive.intervalMs(baseInterval, forceFull = refreshPending)
                    } else {
                        baseInterval
                    }
                    if (count == 1 || count % 10 == 0) {
                        val adaptiveNote = if (options.adaptiveTransfer) {
                            " · 自适应 Q${adaptive.quality} · 目标 ${adaptive.byteTargetForNextFrame()} 字节 · 退避 ${adaptive.backoffMs} ms"
                        } else {
                            ""
                        }
                        onLog("$status · 目标间隔 $effectiveInterval ms$adaptiveNote")
                    }
                    if (stopping) {
                        status = "已完成当前图片，按要求停止"
                        break
                    }
                    if (once) break
                    val delayMs = if (options.adaptiveTransfer) {
                        adaptive.remainingDelayMs(
                            baseInterval,
                            SystemClock.elapsedRealtime() - start,
                            forceFull = refreshPending,
                        )
                    } else {
                        options.remainingDelayMs(result.chunks, SystemClock.elapsedRealtime() - start)
                    }
                    delay(delayMs)
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                status = "画面获取或传输异常，已停止"
            } finally {
                if (!once) NiuBleTransferStatsStore.reset()
                reconnect?.cancel("连续发送结束")
                screen?.stop(context)
                capture.value = null
                sending = null
                carLifeStream?.value = false
                stopping = false
                single = false
                refreshPending = false
                onLog("连续图片结束 · 已确认 $count 张 · $status")
            }
        }
        sending = job
        job.start()
    }

    val consent = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val session = pending
        pending = null
        val data = result.data
        if (session != null && result.resultCode == Activity.RESULT_OK && data != null &&
            session === NiuAuthorizedIntegration.imageAvailability().session) {
            val source = NiuScreenCaptureService.start(context, data)
            if (source != null) start(session, source) else status = "无法启动屏幕共享"
        } else status = "未授权共享或车辆会话已变化"
    }
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP && capture.value == null && carLifeStream?.value != true) {
                stop("页面进入后台")
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            stop("离开发送页面")
        }
    }
    LaunchedEffect(ready) {
        if (!ready && sending != null) {
            val deferToReconnect = options.autoReconnect && carLifeStream?.value == true
            if (!deferToReconnect) stop("授权或图片通道失效")
        }
    }
    // Full-auto chain: once authorized with the image channel bound and a CarLife
    // frame available, start continuous sending without a manual tap. Guarded to
    // once per authorized session (no restart loop after a failure) and suppressed
    // after the user manually stops, until authorization drops and is re-established.
    var autoStartedSession by remember { mutableStateOf<NiuBleFileSession?>(null) }
    var userStopped by remember { mutableStateOf(false) }
    LaunchedEffect(ready, pictureReady, sending) {
        if (!ready) {
            userStopped = false
            autoStartedSession = null
            return@LaunchedEffect
        }
        if (pictureReady && sending == null && !userStopped && currentFrame != null) {
            val live = NiuAuthorizedIntegration.imageAvailability()
            val session = live.session
            if (live.available && session != null && autoStartedSession !== session) {
                autoStartedSession = session
                status = "车辆授权完成，自动开始连续发送 CarLife 画面…"
                onLog("蓝牙投屏：授权与图片通道就绪，自动开始连续发送")
                start(session, null)
            }
        }
    }
    if (preview != null) {
        OutlinedButton(
            enabled = ready && pending == null && !single && !refreshPending &&
                (sending != null || (pictureReady && currentFrame != null)),
            modifier = Modifier.fillMaxWidth(), onClick = {
                if (sending != null) {
                    refreshPending = true
                } else {
                    val live = NiuAuthorizedIntegration.imageAvailability()
                    if (live.available && live.session != null) start(live.session, null, once = true)
                    else status = live.reason
                }
            }) { Text(if (refreshPending) "等待刷新…" else "刷新画面") }
        preview()
        if (!ready && sending == null) {
            Text("发送状态：等待车辆授权与图片通道绑定，绑定后将自动开始连续发送。",
                style = androidx.compose.material3.MaterialTheme.typography.bodyMedium,
                fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
            return
        }
    }
    Text("发送状态：$status",
        style = androidx.compose.material3.MaterialTheme.typography.bodyMedium,
        fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
    if (sending != null) {
        OutlinedButton(enabled = !stopping, onClick = { userStopped = true; stop("用户停止") },
            modifier = Modifier.fillMaxWidth()) { Text(if (single) "停止发送" else "停止连续发送") }
    } else {
        OutlinedButton(enabled = ready && pending == null && currentFrame != null && (preview == null || pictureReady),
            modifier = Modifier.fillMaxWidth(), onClick = {
                val live = NiuAuthorizedIntegration.imageAvailability()
                if (live.available && live.session != null) start(live.session, null) else status = live.reason
            }) { Text("已停车，连续发送 CarLife 画面") }
        OutlinedButton(enabled = ready && pending == null, modifier = Modifier.fillMaxWidth(), onClick = {
            val live = NiuAuthorizedIntegration.imageAvailability()
            if (live.available && live.session != null) {
                pending = live.session
                try {
                    consent.launch(context.getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent())
                } catch (_: Exception) {
                    pending = null
                    status = "系统无法启动屏幕共享"
                }
            } else status = live.reason
        }) { Text("共享手机屏幕并连续发送…") }
    }
}
