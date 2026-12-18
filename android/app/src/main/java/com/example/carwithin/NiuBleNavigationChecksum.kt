package com.example.carwithin

/**
 * Pure whole-JPEG checksum and task-MTU bookkeeping for the authorized NIU navigation
 * projection. Nothing here opens a radio, chooses a live target or grants vehicle
 * capability: the V3/V4 flags must be supplied explicitly by an already-authorized module.
 */
internal enum class NiuNavigationChecksumKind(val title: String) {
    SUM16("sum16"),
    CRC16_MODBUS("CRC16/MODBUS"),
    REFLECTED_CRC32("reflected CRC32"),
}

internal data class NiuNavigationChecksumCapability(
    val v3: Boolean?,
    val v4: Boolean?,
) {
    val known: Boolean get() = v3 != null && v4 != null

    /** V3 true selects 0x12; an explicitly known non-V3 profile selects 0x25. */
    val target: Int? get() = v3?.let { if (it) 0x12 else 0x25 }

    val kind: NiuNavigationChecksumKind?
        get() = when {
            !known -> null
            v4 == true -> NiuNavigationChecksumKind.REFLECTED_CRC32
            v3 == true -> NiuNavigationChecksumKind.SUM16
            else -> NiuNavigationChecksumKind.CRC16_MODBUS
        }

    companion object {
        val UNKNOWN = NiuNavigationChecksumCapability(v3 = null, v4 = null)
    }
}

internal data class NiuNavigationFileChecksum(
    val protocolVersion: Int,
    val target: Int,
    val kind: NiuNavigationChecksumKind,
    /** Full unsigned 32-bit value; legacy start blocks use the low 16 bits. */
    val value: Long,
) {
    fun valueFor(version: Int): Long? = when (version) {
        21 -> value
        10, 20 -> value and 0xFFFFL
        else -> null
    }
}

internal data class NiuNavigationChecksumListing(
    val sum16: Int,
    val crc16Modbus: Int,
    val crc32: Long,
)

/** Computes all three local diagnostics independently of any vehicle capability. */
internal fun niuBleNavigationChecksumListing(bytes: ByteArray): NiuNavigationChecksumListing =
    NiuNavigationChecksumListing(
        sum16 = niuBleSum16(bytes),
        crc16Modbus = niuBleCrc16Modbus(bytes),
        crc32 = niuBleReflectedCrc32(bytes, 0xEDB88320L),
    )

/**
 * Resolves the explicit checksum profile for one already-authorized projection. An unknown
 * V3/V4 flag is never guessed and yields null so the caller can keep the stage blocked.
 */
internal fun NiuNavigationChecksumCapability.resolve(
    protocolVersion: Int,
    jpeg: ByteArray,
): NiuNavigationFileChecksum? {
    if (protocolVersion !in setOf(10, 20, 21)) return null
    if (!known) return null
    val selectedTarget = target ?: return null
    val selectedKind = kind ?: return null
    val value = when (selectedKind) {
        NiuNavigationChecksumKind.SUM16 -> niuBleSum16(jpeg).toLong()
        NiuNavigationChecksumKind.CRC16_MODBUS -> niuBleCrc16Modbus(jpeg).toLong()
        NiuNavigationChecksumKind.REFLECTED_CRC32 ->
            niuBleReflectedCrc32(jpeg, 0xEDB88320L)
    }
    return NiuNavigationFileChecksum(
        protocolVersion = protocolVersion,
        target = selectedTarget,
        kind = selectedKind,
        value = value,
    )
}

/** Reflected CRC16/MODBUS: poly A001, init FFFF, no final XOR. */
internal fun niuBleCrc16Modbus(bytes: ByteArray): Int {
    var crc = 0xFFFF
    for (byte in bytes) {
        crc = crc xor (byte.toInt() and 0xFF)
        repeat(8) {
            crc = if (crc and 1 != 0) (crc ushr 1) xor 0xA001 else crc ushr 1
        }
    }
    return crc and 0xFFFF
}

/** Reflected CRC32 with caller-negotiated polynomial, init 0 and no final XOR. */
internal fun niuBleReflectedCrc32(bytes: ByteArray, polynomial: Long): Long {
    val poly = polynomial and 0xFFFF_FFFFL
    var crc = 0L
    for (byte in bytes) {
        crc = (crc xor (byte.toLong() and 0xFF)) and 0xFFFF_FFFFL
        repeat(8) {
            crc = if (crc and 1L != 0L) {
                (crc ushr 1) xor poly
            } else {
                crc ushr 1
            }
        }
    }
    return crc and 0xFFFF_FFFFL
}

internal const val NiuBleNavigationLegacyTaskOverhead = 16
internal const val NiuBleNavigationV21TaskOverhead = 20
internal const val NiuBleNavigationV21FrameLimit = NiuBleV21MaxPayload
internal const val NiuBleNavigationLegacyFrameLimit = NiuBleLegacyMaxPayload

internal sealed interface NiuBleNavigationBudgetResult {
    data class Usable(
        val budget: Int,
        val taskBudget: Int,
        val gattLimit: Int,
        val frameLimit: Int,
        val userLimit: Int?,
    ) : NiuBleNavigationBudgetResult

    data class Rejected(val reason: String) : NiuBleNavigationBudgetResult
}

/**
 * Explicit task MTU budgeting: the authorized session supplies `mtu_size`; v1/v2 subtract
 * 16, v2.1 subtracts 20. The effective JPEG payload is the minimum of that task budget,
 * the GATT write limit, the protocol frame limit and an optional user limit. Illegal
 * values fail closed instead of being truncated or silently enlarged.
 */
internal fun niuBleNavigationBudget(
    taskMtu: Int,
    protocolVersion: Int,
    gattWriteLimit: Int,
    userLimit: Int = 0,
): NiuBleNavigationBudgetResult {
    if (protocolVersion !in setOf(10, 20, 21)) {
        return NiuBleNavigationBudgetResult.Rejected("协议版本 $protocolVersion 不支持导航图片预算")
    }
    if (taskMtu !in 23..517) {
        return NiuBleNavigationBudgetResult.Rejected("任务 MTU $taskMtu 超出 23–517")
    }
    if (gattWriteLimit <= 0) {
        return NiuBleNavigationBudgetResult.Rejected("GATT 可写上限 $gattWriteLimit 无效")
    }
    if (userLimit < 0) {
        return NiuBleNavigationBudgetResult.Rejected("用户载荷上限不能为负数")
    }
    val taskBudget = taskMtu - if (protocolVersion >= 21) {
        NiuBleNavigationV21TaskOverhead
    } else {
        NiuBleNavigationLegacyTaskOverhead
    }
    if (taskBudget <= 0) {
        return NiuBleNavigationBudgetResult.Rejected("任务 MTU 扣除协议开销后没有可用载荷")
    }
    val frameLimit = if (protocolVersion >= 21) {
        NiuBleNavigationV21FrameLimit
    } else {
        NiuBleNavigationLegacyFrameLimit
    }
    val effective = minOf(
        taskBudget,
        gattWriteLimit - (if (protocolVersion == 21) 15 else 8),
        frameLimit,
        if (userLimit > 0) userLimit else Int.MAX_VALUE,
    )
    if (effective <= 0) {
        return NiuBleNavigationBudgetResult.Rejected("有效载荷预算为 0，已拒绝发送")
    }
    return NiuBleNavigationBudgetResult.Usable(
        budget = effective,
        taskBudget = taskBudget,
        gattLimit = gattWriteLimit,
        frameLimit = frameLimit,
        userLimit = userLimit.takeIf { it > 0 },
    )
}
