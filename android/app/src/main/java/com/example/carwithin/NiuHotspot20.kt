package com.example.carwithin

internal sealed interface NiuHotspotResult {
    data object Pending : NiuHotspotResult
    data object Success : NiuHotspotResult
    data class StatusCode(val code: Int) : NiuHotspotResult
    data object WifiOccupied : NiuHotspotResult
    data object BluetoothOccupied : NiuHotspotResult
    data class AbnormalCode(val code: Int) : NiuHotspotResult
    data object Rejected : NiuHotspotResult
}

/** Network setup. Never log the wire bytes, including the reversible v21 payload. */
internal class NiuHotspot20 private constructor(
    val frame: ByteArray,
    private val key: String?,
    val protocolVersion: Int = 20,
    val isQuery: Boolean = key != null,
) {
    companion object {
        private fun checked(body: ByteArray) = body + body.sum().toByte()

        /** Raw protocol-21 5A A5 frame; callers must never log or cache credential payloads. */
        internal fun bigFrameBytes(command: Int, payload: ByteArray): ByteArray {
            val length = payload.size + 3
            val frame = ByteArray(length + 4)
            frame[0] = 0x5a
            frame[1] = 0xa5.toByte()
            frame[2] = (length ushr 8).toByte()
            frame[3] = length.toByte()
            frame[4] = command.toByte()
            payload.forEachIndexed { i, b -> frame[5 + i] = (b + 0x33).toByte() }
            payload.fill(0)
            frame[frame.lastIndex - 1] = frame.sum().toByte()
            frame[frame.lastIndex] = 0x96.toByte()
            return frame
        }

        private fun bigFrame(command: Int, payload: ByteArray): NiuHotspot20 =
            NiuHotspot20(bigFrameBytes(command, payload), null, 21, command == 1)

        fun configure(profile: NiuJoinProfile, protocolVersion: Int = 20, vehicleNetwork: Boolean = false): NiuHotspot20 {
            require(protocolVersion == 20 || protocolVersion == 21)
            require(profile.valid() && profile.password.isNotEmpty())
            fun field(tag: Int, bytes: ByteArray) =
                byteArrayOf(tag.toByte(), 0, 0, bytes.size.toByte()) + bytes
            val body = field(9, byteArrayOf(if (vehicleNetwork) 4 else 1)) + field(12, byteArrayOf(1)) +
                field(10, profile.name.toByteArray()) + field(11, profile.password.toByteArray())
            return writeFrame(body, protocolVersion)
        }

        // startScreenNavi(type: 0) uses the dashboard as AP. No SSID or password fields.
        fun prepareDashboard(protocolVersion: Int): NiuHotspot20 =
            writeFrame(byteArrayOf(9, 0, 0, 1, 0, 12, 0, 0, 1, 1), protocolVersion)

        private fun writeFrame(body: ByteArray, protocolVersion: Int): NiuHotspot20 {
            if (protocolVersion == 21) return bigFrame(0x13, body)
            require(protocolVersion == 20)
            return NiuHotspot20(checked(byteArrayOf(1, 0x33, 0, 0, 0, 0, body.size.toByte()) + body), null)
        }

        fun query(key: String, protocolVersion: Int = 20, canBus: Boolean = false): NiuHotspot20 {
            require(protocolVersion == 20 || protocolVersion == 21)
            if (protocolVersion == 21) return bigFrame(1,
                if (canBus) byteArrayOf(5, 0, 0x2f) else byteArrayOf(0x10, 0, 0x56))
            val table = if (canBus) "05002f" else "100056"
            val cipher = NiuKqiCrypto.aesEncryptHex(table.padEnd(32, '0'), key)
            return NiuHotspot20(checked(byteArrayOf(1, 0x21, 0) + NiuKqiCrypto.hexToBytes(cipher)), key)
        }
    }

    private var pending21 = byteArrayOf()
    internal val hasPartialReply: Boolean get() = pending21.isNotEmpty()
    private var received = byteArrayOf()
    private var terminal = false
    var result: NiuHotspotResult = NiuHotspotResult.Pending
        private set
    var channelOccupied = false
        private set

    private fun reject21(): ByteArray? {
        pending21 = byteArrayOf()
        terminal = true
        result = NiuHotspotResult.Rejected
        return byteArrayOf()
    }

    private fun reject20(): ByteArray? {
        result = NiuHotspotResult.Rejected
        return byteArrayOf()
    }

    private fun receive21(bytes: ByteArray): ByteArray? {
        val expected = if (isQuery) 0x81 else 0x93
        if (pending21.isEmpty()) {
            if (bytes.isEmpty()) return null
            if ((bytes[0].toInt() and 255) != 0x5a) return null
            if (bytes.size >= 2 && (bytes[1].toInt() and 255) != 0xa5) return null
            if (bytes.size >= 5) {
                val code = bytes[4].toInt() and 255
                if (code != expected && code != (expected or 0x40)) return null
            }
            if (bytes.size > 47) return reject21()
            pending21 = bytes.copyOf()
        } else {
            if (bytes.isEmpty()) return null
            if (pending21.size + bytes.size > 47) return reject21()
            pending21 += bytes
        }
        val count = pending21.size
        if (count >= 1 && (pending21[0].toInt() and 255) != 0x5a) return reject21()
        if (count >= 2 && (pending21[1].toInt() and 255) != 0xa5) return reject21()
        if (count >= 3 && pending21[2].toInt() != 0) return reject21()
        if (count >= 4) {
            val lengthByte = pending21[3].toInt() and 255
            if (lengthByte != 4 && !(isQuery && lengthByte == 43)) return reject21()
        }
        if (count < 5) return null
        val code = pending21[4].toInt() and 255
        if (code != expected && code != (expected or 0x40)) return reject21()
        val size = if (isQuery && code == expected) 40 else 1
        val total = size + 7
        if ((pending21[3].toInt() and 255) != size + 3) return reject21()
        if (count > total) return reject21()
        if (count < total) return null
        val frame = pending21
        pending21 = byteArrayOf()
        terminal = true
        if ((frame[total - 1].toInt() and 255) != 0x96) return reject20()
        var sum = 0
        for (i in 0 until total - 2) sum += frame[i].toInt() and 255
        if (sum.toByte() != frame[total - 2]) return reject20()
        val data = ByteArray(size) { (frame[it + 5] - 0x33).toByte() }
        val value = data[0].toInt() and 255
        if (code != expected) {
            channelOccupied = value == 9
            result = when (value) {
                9 -> NiuHotspotResult.WifiOccupied
                6 -> NiuHotspotResult.BluetoothOccupied
                else -> NiuHotspotResult.AbnormalCode(value)
            }
            return byteArrayOf()
        }
        if (!isQuery) {
            if (value == 0) {
                result = NiuHotspotResult.Success
                return byteArrayOf(1)
            }
            result = NiuHotspotResult.StatusCode(value)
            return byteArrayOf()
        }
        return if (value == 0x4e && (data[1].toInt() and 255) == 0x57) {
            result = NiuHotspotResult.Success
            data
        } else {
            result = NiuHotspotResult.Rejected
            byteArrayOf()
        }
    }

    // null means still waiting, empty means rejected. Ignore unrelated publications.
    fun receive(bytes: ByteArray): ByteArray? {
        if (!terminal && protocolVersion == 21) return receive21(bytes)
        if (terminal || bytes.size < 2 || bytes[0].toInt() != 1) return null
        val code = bytes[1].toInt() and 255
        if (key == null && code != 0xb3 && code != 0xf0) return null
        if (key != null && code !in setOf(0xa1, 0x81, 0xe1, 0xc1)) return null
        terminal = true
        if (bytes.size !in 20..60 || bytes.size % 20 != 0) return reject20()
        for (i in bytes.indices step 20) {
            val part = bytes.copyOfRange(i, i + 20)
            if (part[0].toInt() != 1 || !NiuKqiCrypto.checksumOk(NiuKqiCrypto.bytesToHex(part))) return reject20()
            val kind = part[1].toInt() and 255
            if (key == null) {
                if (bytes.size != 20 || part[2].toInt() != 0) return reject20()
                val value = part[3].toInt() and 255
                if (kind == 0xb3) {
                    if (value == 0) {
                        result = NiuHotspotResult.Success
                        return byteArrayOf(1)
                    }
                    result = NiuHotspotResult.StatusCode(value)
                    return byteArrayOf()
                }
                channelOccupied = value == 9
                result = when (value) {
                    9 -> NiuHotspotResult.WifiOccupied
                    6 -> NiuHotspotResult.BluetoothOccupied
                    else -> NiuHotspotResult.AbnormalCode(value)
                }
                return byteArrayOf()
            }
            val index = received.size / 16
            if (index > 2 || kind != (if (index == 0) 0xa1 else 0x81) ||
                part[2].toInt() != 2 - index) return reject20()
            val encrypted = NiuKqiCrypto.bytesToHex(part.copyOfRange(3, 19))
            received += NiuKqiCrypto.hexToBytes(NiuKqiCrypto.aesDecryptHex(encrypted, key))
        }
        if (received.size == 48) {
            val ok = received[0].toInt() == 0x4e && received[1].toInt() == 0x57
            result = if (ok) NiuHotspotResult.Success else NiuHotspotResult.Rejected
            return if (ok) received.copyOf(40) else byteArrayOf()
        }
        terminal = false
        return null
    }
}

internal class NiuPhoneHotspot20(
    override val vehicleName: String,
    override val generation: Long,
    private val sessionKey: () -> String?,
    private val idle: () -> Boolean,
    override val protocolVersion: Int = 20,
    private val canBus: Boolean = false,
    override val supportsVehicleNetwork: Boolean = false,
    override val deviceDigest: String? = null,
    private val notificationsReady: () -> Boolean = { true },
    private val exchange: (NiuHotspot20, Long) -> ByteArray?,
) : NiuHotspotBusiness {
    override val notificationsAvailable: Boolean get() = notificationsReady()
    override fun authorized() = sessionKey() != null
    override fun navigationIdle() = idle()
    private fun current(id: Long) = generation == id && authorized() && navigationIdle()

    override fun startHotConfig(profile: NiuJoinProfile, type: Int, generation: Long, timeoutMs: Long) =
        startHotConfigGuarded(profile, type, generation, timeoutMs) { true }

    override fun startHotConfigGuarded(
        profile: NiuJoinProfile,
        type: Int,
        generation: Long,
        timeoutMs: Long,
        stillValid: () -> Boolean,
    ) = // `type` is a protocol hotspot type parameter, not a UI page number.
        if (type == 1 && !supportsVehicleNetwork) submit(profile, generation, timeoutMs, stillValid)
        else NiuNetworkReply.Rejected

    override fun startVehicleNetwork(profile: NiuJoinProfile, generation: Long, timeoutMs: Long) =
        startVehicleNetworkGuarded(profile, generation, timeoutMs) { true }

    override fun startVehicleNetworkGuarded(
        profile: NiuJoinProfile,
        generation: Long,
        timeoutMs: Long,
        stillValid: () -> Boolean,
    ) = if (supportsVehicleNetwork) submit(profile, generation, timeoutMs, stillValid)
    else NiuNetworkReply.Rejected

    override val canPrepareDashboard = true

    override fun prepareDashboard(generation: Long, timeoutMs: Long) = submit(null, generation, timeoutMs)

    private fun submit(
        profile: NiuJoinProfile?,
        generation: Long,
        timeoutMs: Long,
        stillValid: () -> Boolean = { true },
    ): NiuNetworkReply {
        val rejected = NiuNetworkReply.Rejected
        if (timeoutMs <= 0 || !current(generation)) return rejected
        if (profile != null && (!profile.valid() || profile.password.isEmpty())) return rejected
        val start = System.nanoTime()
        val prior = readTcpStatus(1, generation, minOf(2000L, timeoutMs)) ?: return rejected
        // Decide only after the complete structural check inside niuProjectionPreflight.
        val preflight = niuProjectionPreflight(prior.data)
        val left = timeoutMs - (System.nanoTime() - start) / 1_000_000
        if (left <= 0 || !current(generation)) return rejected
        when (preflight) {
            NiuProjectionPreflightVerdict.EXPLICIT_IDLE -> Unit
            NiuProjectionPreflightVerdict.REUSABLE ->
                // Configured/phone profiles may reuse a verified ready service read-only;
                // dashboard AP never switches networks or projects from TCP=2 alone.
                return if (profile == null) NiuNetworkReply.Observing else NiuNetworkReply.Reusing
            NiuProjectionPreflightVerdict.OBSERVING -> return NiuNetworkReply.Observing
            NiuProjectionPreflightVerdict.REJECTED -> return rejected
        }
        val operation = if (profile == null) NiuHotspot20.prepareDashboard(protocolVersion)
            else NiuHotspot20.configure(profile, protocolVersion, supportsVehicleNetwork)
        return try {
            // Recheck authorization, selection and cancellation after the non-sensitive pre-read
            // and immediately before the only write that may carry Wi-Fi credentials.
            if (!stillValid() || !current(generation)) return rejected
            val reply = exchange(operation, left)
            val outcome = operation.result
            when {
                reply == null || !current(generation) -> rejected
                outcome is NiuHotspotResult.Success && profile == null && reply.singleOrNull() == 1.toByte() ->
                    NiuNetworkReply.DashboardRequested
                outcome is NiuHotspotResult.Success && reply.singleOrNull() == 1.toByte() -> NiuNetworkReply.Accepted
                outcome is NiuHotspotResult.StatusCode -> NiuNetworkReply.StatusCode(outcome.code)
                outcome is NiuHotspotResult.WifiOccupied -> NiuNetworkReply.ChannelOccupied
                outcome is NiuHotspotResult.BluetoothOccupied -> NiuNetworkReply.BluetoothOccupied
                outcome is NiuHotspotResult.AbnormalCode -> NiuNetworkReply.Abnormal(outcome.code)
                else -> rejected
            }
        } finally { operation.frame.fill(0) }
    }

    private fun readProjectionStatus(generation: Long, timeoutMs: Long): NiuAuthorizedProjectionStatusReply? {
        if (timeoutMs <= 0 || !current(generation)) return null
        val query = NiuHotspot20.query(sessionKey() ?: return null, protocolVersion, canBus)
        val data = exchange(query, timeoutMs) ?: return null
        if (!current(generation)) return null
        // Only a structurally valid explicit business code is promoted; timeouts/malformed
        // frames stay null (unverified) rather than pretending to be occupancy.
        when (val outcome = query.result) {
            is NiuHotspotResult.WifiOccupied ->
                return NiuAuthorizedProjectionStatusReply(
                    generation, NiuProjectionNavigationReply.BUSY, byteArrayOf(), 9,
                )
            is NiuHotspotResult.BluetoothOccupied ->
                return NiuAuthorizedProjectionStatusReply(
                    generation, NiuProjectionNavigationReply.BUSY, byteArrayOf(), 6,
                )
            is NiuHotspotResult.AbnormalCode ->
                return NiuAuthorizedProjectionStatusReply(
                    generation, NiuProjectionNavigationReply.REJECTED, byteArrayOf(), outcome.code,
                )
            else -> Unit
        }
        if (data.size != 40) return null
        return NiuAuthorizedProjectionStatusReply(generation, NiuProjectionNavigationReply.ALLOWED_IDLE, data)
    }

    // Hotspot and TCP reads share one authorized snapshot query; only the caller's wait
    // route and mode decide which view it needs, never a fabricated second command.
    override fun readTcpStatus(type: Int, generation: Long, timeoutMs: Long) =
        if (type == 1) readProjectionStatus(generation, timeoutMs) else null

    override fun readHotspotStatus(generation: Long, timeoutMs: Long) =
        if (supportsVehicleNetwork) readProjectionStatus(generation, timeoutMs) else null
}
