package com.example.carwithin

/** Supplied by the owner of this authorized connection. No keys cross this boundary. */
internal interface NiuBleNavigationModule {
    /** null when the adapter has no switch to report. Readiness and replies still apply. */
    val synchronizingBaudRate: Boolean? get() = null
    // Only a session owner with a known vehicle profile may request these operations.
    val hidBacklink: Boolean? get() = null
    val baudPreparation: NiuPhotoPreparation get() = NiuPhotoPreparation.UNKNOWN
    val navigationPreparation: NiuPhotoPreparation get() = NiuPhotoPreparation.UNKNOWN
    // Only an authenticated status read may complete this probe. File ACKs never reach it.
    fun readBaudStatus(probe: NiuBaudProbe): Boolean = false
    val baudReplyTimedOut: Boolean get() = false
    fun requestBaudSync() {}
    fun requestNavigationStart() {}
    fun controlStatus(child: Int, decoded: ByteArray): Int? = null
    val checksum: NiuNavigationChecksumCapability
    val taskMtu: Int? get() = null
    val supportsV21: Boolean get() = false
    fun protect(block: ByteArray): ByteArray? = null
    fun unprotect(block: ByteArray): ByteArray? = null
}

internal fun NiuBleMixedWriteProvider.hasNavigationProfile(): Boolean {
    val module = navigationModule ?: return protocolVersion in setOf(10, 20)
    if (!module.checksum.known || module.checksum.target != target ||
        module.taskMtu?.let { it !in 23..517 } == true) return false
    return protocolVersion in setOf(10, 20) || (protocolVersion == 21 && module.supportsV21 && mtu >= 26)
}

internal fun NiuBleNavigationModule.controlFrame(start: NiuBleFileEvent.TransferStart, child: Int): ByteArray? {
    val file = start.fileChecksum ?: return null
    val version = file.protocolVersion
    val value = file.valueFor(version) ?: return null
    if (file.target != checksum.target || file.kind != checksum.kind || (version == 21 && !supportsV21)) return null
    if (child == 1) return if (version == 21) {
        NiuBleImageFrame.start(version, file.target, start.chunkCount, value)
    } else {
        NiuBleImageFrame.legacyStart(version, file.target, start.chunkCount, value.toInt(), protect = ::protect)
    }
    if (child != 2 || niuBleNavigationFileInfo(start.metadata, start.totalBytes) == null) return null
    val dims = niuBleBeU32(start.metadata, 0)
    val w = (dims ushr 16).toInt()
    val h = dims.toInt() and 65535
    return if (version == 21) NiuBleImageFrame.info(version, file.target, w, h, start.totalBytes)
    else NiuBleImageFrame.legacyInfo(version, file.target, w, h, start.totalBytes, protect = ::protect)
}

internal fun NiuBleNavigationModule.accepts(version: Int, target: Int, child: Int, frame: ByteArray): Boolean {
    if (version == 21 && frame.size != 9 && !(frame.size == 10 && frame[7].toInt() == 0)) return false
    val reply = if (version == 21 && supportsV21) NiuBleImageFrame.reply(version, target, frame, child, null)
    else NiuBleImageFrame.legacyControlReply(version, target, child, frame, ::unprotect)
    return reply == NiuBleImageFrame.Reply.Accepted
}


internal enum class NiuPhotoPreparation { UNKNOWN, REQUIRED, PENDING, READY, FAILED }

/** A new object per read prevents delayed callbacks from satisfying a later request. */
internal class NiuBaudProbe(val generation: Long) {
    @Volatile var enabled: Boolean? = null
        private set
    @Synchronized fun complete(connection: Long, flags: Int) {
        if (generation > 0 && connection == generation && enabled == null)
            enabled = (flags and (1 shl 30)) != 0
    }
}

internal class NiuPhotoStartup(private val generation: Long, private val clock: () -> Long) {
    private var initial: NiuBaudProbe? = null
    private var verification: NiuBaudProbe? = null
    private var verifyAt: Long? = null
    private var baudRequested = false
    private var verified = false
    private var stopped = false
    private var verificationReads = 0
    private var verificationRetries = 0
    var baudNote = "蓝牙速率未验证，当前适配器没有报告速率状态"
        private set

    @Synchronized fun cancelBaud() {
        if (!verified && (initial != null || baudRequested)) stopped = true
        initial = null
        verification = null
    }

    private fun readBaudStatusSafely(module: NiuBleNavigationModule, probe: NiuBaudProbe): Boolean =
        try {
            module.readBaudStatus(probe)
        } catch (_: RuntimeException) {
            false
        }

    private fun verifyBaud(module: NiuBleNavigationModule, request: Boolean): String? {
        if (stopped) return "速率验证已中止，请重新连接"
        if (verified) return null
        if (!baudRequested) {
            if (initial == null && request) {
                val probe = NiuBaudProbe(generation)
                initial = probe
                if (!readBaudStatusSafely(module, probe)) {
                    stopped = true
                    return "无法读取蓝牙速率状态，未请求切换"
                }
            }
            val enabled = initial?.enabled ?: return pending("等待蓝牙速率状态")
            if (enabled) {
                verified = true
                baudNote = "蓝牙速率状态已开启，无需切换"
                return null
            }
            if (!request) return pending("等待蓝牙速率同步")
            // Never act on an old "off" reading after the adapter's capability changed.
            if (module.hidBacklink == true || module.baudPreparation != NiuPhotoPreparation.REQUIRED) {
                stopped = true
                initial = null
                return "速率同步条件已变化，请重新连接"
            }
            baudRequested = true
            val requestSent = try {
                module.requestBaudSync()
                true
            } catch (_: RuntimeException) {
                false
            }
            if (!requestSent) {
                stopped = true
                return "蓝牙速率切换请求异常，请重新连接"
            }
            return pending("等待蓝牙速率切换回执")
        }
        if (!module.baudReplyTimedOut && module.baudPreparation != NiuPhotoPreparation.READY)
            return pending("等待蓝牙速率切换回执")
        val now = clock()
        if (verifyAt == null) verifyAt = now + if (module.baudReplyTimedOut) 1200L else 2000L
        if (now < requireNotNull(verifyAt)) return pending("等待回读蓝牙速率状态")
        if (verification == null) {
            if (!request) return pending("等待回读蓝牙速率状态")
            val probe = NiuBaudProbe(generation)
            verification = probe
            verificationReads++
            if (!readBaudStatusSafely(module, probe)) {
                stopped = true
                verification = null
                return "蓝牙速率回读未启动，请重新连接"
            }
        }
        val switched = verification?.enabled ?: return pending("等待仪表确认蓝牙速率状态")
        if (switched) {
            verified = true
            baudNote = "蓝牙速率切换已由仪表状态回读确认"
            return null
        }
        val failureEvidence = module.baudReplyTimedOut ||
            module.baudPreparation == NiuPhotoPreparation.FAILED
        // Only an explicit timeout/failure plus a fresh "still off" readback is evidence
        // that the original rate is usable. Re-read at most once; never resend the switch.
        if (failureEvidence && verificationRetries < 1 && module.synchronizingBaudRate != true) {
            verificationRetries++
            verification = null
            verifyAt = now + 300L
            return pending("等待复核蓝牙原速状态")
        }
        if (failureEvidence && verificationReads >= 2) {
            verified = true
            baudNote = "蓝牙速率切换未生效，已按回读回退原速"
            return null
        }
        stopped = true
        verification = null
        return "回读未确认蓝牙速率切换，请重新连接"
    }

    private var navigationRequested = false
    private var baudExpected = false
    private var navigationExpected = false

    var waiting = false
        private set
    private fun pending(reason: String): String {
        waiting = true
        return reason
    }

    private val unconfirmed = setOf(NiuPhotoPreparation.REQUIRED, NiuPhotoPreparation.PENDING)

    // Never infer readiness from an unrelated read/write reply. Requests are scoped
    // to one grant, with completion reported by the module on the next check.
    @Synchronized fun blocked(module: NiuBleNavigationModule, request: Boolean): String? {
        waiting = false
        if (stopped) return "速率验证已中止，请重新连接"
        if (module.synchronizingBaudRate == true) return pending("蓝牙速率同步中")
        if (module.hidBacklink == true && initial == null) {
            baudNote = "HID 回连，无需请求速率切换"
        } else {
            val state = module.baudPreparation
            if (state in unconfirmed) baudExpected = true
            when {
                state == NiuPhotoPreparation.UNKNOWN && baudExpected -> return "蓝牙速率确认丢失，请重新连接"
                state == NiuPhotoPreparation.FAILED && !(baudRequested && module.baudReplyTimedOut) ->
                    return "蓝牙速率同步失败，请重新连接"
                initial != null || state == NiuPhotoPreparation.REQUIRED ->
                    verifyBaud(module, request)?.let { return it }
                state == NiuPhotoPreparation.PENDING -> return pending("等待蓝牙速率同步")
                state == NiuPhotoPreparation.READY -> baudNote = "适配器报告速率就绪，未验证切换"
            }
        }
        if (module.synchronizingBaudRate == true) return pending("蓝牙速率同步中")
        if (module.navigationPreparation in unconfirmed) navigationExpected = true
        if (module.navigationPreparation == NiuPhotoPreparation.REQUIRED && request && !navigationRequested) {
            navigationRequested = true
            module.requestNavigationStart()
        }
        if (module.synchronizingBaudRate == true) return pending("蓝牙速率同步中")
        return when (module.navigationPreparation) {
            NiuPhotoPreparation.UNKNOWN -> if (navigationExpected) "导航启动确认丢失，请重新连接" else null
            NiuPhotoPreparation.REQUIRED, NiuPhotoPreparation.PENDING -> pending("等待仪表确认导航启动")
            NiuPhotoPreparation.FAILED -> "仪表导航启动失败，请重新连接"
            else -> null
        }
    }
}

internal fun niuNavigationActivity(frame: ByteArray): String? {
    if (frame.size != 20 || frame[0].toInt() != 1 || frame[2].toInt() != 0 ||
        (0..18).sumOf { frame[it].toInt() }.toByte() != frame[19]) return null
    return when (frame[1].toInt() and 255) {
        0xA1, 0x81 -> "导航通道 · 收到读取响应"
        0xA2, 0x82 -> "导航通道 · 收到写入响应"
        else -> null
    }
}
