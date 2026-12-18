package com.example.carwithin

import android.content.Context
import java.security.MessageDigest
import java.util.Locale

/** A local, non-authorizing preference for one remembered GATT dashboard. */
internal data class NiuBleLocalProfile(
    val digest: String,
    val protocolVersion: Int,
    val capability: NiuBleLocalCapability,
) {
    val maskedDigest: String get() = niuBleMaskedDigest(digest)
}

internal enum class NiuBleLocalCapability(val title: String, val guidance: String) {
    UNKNOWN(
        "未确认",
        "未确认：不推断车辆能力，只保留本机 GATT 标识和协议推断。",
    ),
    WIFI_MIRROR(
        "Wi-Fi 投屏",
        "Wi-Fi 投屏：继续使用现有 Wi-Fi 投屏；蓝牙页不会启动投屏，也不代表车辆授权。",
    ),
    BLE_IMAGE(
        "蓝牙图片",
        "蓝牙图片：仅用于离线预览和本地回环；真实发送仍需授权会话，本页不写入 BLE。",
    ),
    BLE_DIRECTION(
        "蓝牙方向",
        "蓝牙方向：仅记录本地偏好；不读取方向、不写入指令，也不声称车辆支持。",
    ),
}

internal enum class NiuBleVersionSource {
    MANUAL,
    LIVE,
    LOCAL_PROFILE,
    EXAMPLE,
}

internal data class NiuBlePreviewVersion(
    val version: Int,
    val source: NiuBleVersionSource,
)

internal data class NiuBleLocalProfileCheck(
    val sameDevice: Boolean,
    val protocolMatches: Boolean,
    val pairComplete: Boolean,
) {
    /** A local match is still not authorization or a ready business session. */
    val reusableForPreview: Boolean get() = sameDevice && protocolMatches && pairComplete
}

internal fun niuBleDeviceDigest(identifier: String): String {
    // MAC-shaped identifiers compare by the same full normalized address as scanned OS peers.
    // Canonical upper-case colon form preserves every previously saved preset digest.
    val mac = niuNormalizedMacCompact(identifier)
        ?.chunked(2)
        ?.joinToString(":") { it.uppercase(Locale.US) }
    val normalized = (mac ?: identifier.trim().uppercase(Locale.US)).toByteArray(Charsets.UTF_8)
    return MessageDigest.getInstance("SHA-256").digest(normalized)
        .joinToString("") { "%02x".format(it.toInt() and 0xFF) }
}

internal fun niuBleMaskedDigest(digest: String): String = "…" + digest.takeLast(8)

internal fun niuBlePreviewVersion(
    settings: NiuBleSettings,
    detectedVersion: Int?,
    localProfileVersion: Int?,
): NiuBlePreviewVersion = when {
    settings.protocolVersion != 0 -> NiuBlePreviewVersion(
        settings.protocolVersion,
        NiuBleVersionSource.MANUAL,
    )
    detectedVersion != null -> NiuBlePreviewVersion(detectedVersion, NiuBleVersionSource.LIVE)
    localProfileVersion != null -> NiuBlePreviewVersion(
        localProfileVersion,
        NiuBleVersionSource.LOCAL_PROFILE,
    )
    else -> NiuBlePreviewVersion(
        NiuBleExampleProtocolVersion,
        NiuBleVersionSource.EXAMPLE,
    )
}

/** Cached version is offered only with no connected or connecting device. */
internal fun niuBleCachedVersionForOfflinePreview(
    profile: NiuBleLocalProfile?,
    hasConnectedOrConnecting: Boolean,
): Int? = if (profile == null || hasConnectedOrConnecting) null else profile.protocolVersion

internal fun niuBleCanEditLocalCapability(
    profile: NiuBleLocalProfile,
    connectedDigest: String?,
    connectingDigest: String?,
): Boolean {
    if (connectedDigest != null && connectedDigest != profile.digest) return false
    if (connectingDigest != null && connectingDigest != profile.digest) return false
    return true
}

/** Only the primary detected service may be remembered, and only with both paired characteristics. */
internal fun niuBlePrimaryCompleteMatch(
    matches: List<NiuBleServiceMatch>,
    detectedVersion: Int?,
): NiuBleServiceMatch? =
    matches.firstOrNull { it.protocolVersion == detectedVersion }
        ?.takeIf { it.hasBothCharacteristics == true }

internal fun niuBleCheckLocalProfile(
    profile: NiuBleLocalProfile,
    connectedDigest: String?,
    detectedVersion: Int?,
    pairComplete: Boolean?,
): NiuBleLocalProfileCheck = NiuBleLocalProfileCheck(
    sameDevice = connectedDigest == profile.digest,
    protocolMatches = detectedVersion == profile.protocolVersion,
    pairComplete = pairComplete == true,
)

private val niuBleDigestPattern = Regex("^[0-9a-f]{64}$")

internal object NiuBleLocalProfileCodec {
    private const val FORMAT = "v1"

    fun encode(profile: NiuBleLocalProfile): String =
        "$FORMAT|${profile.digest}|${profile.protocolVersion}|${profile.capability.name}"

    fun decode(raw: String?): NiuBleLocalProfile? {
        val parts = raw?.split('|') ?: return null
        if (parts.size != 4 || parts[0] != FORMAT) return null
        val digest = parts[1]
        if (!niuBleDigestPattern.matches(digest)) return null
        val version = parts[2].toIntOrNull()?.takeIf { it == 10 || it == 20 || it == 21 }
            ?: return null
        val capability = NiuBleLocalCapability.entries.firstOrNull { it.name == parts[3] }
            ?: return null
        return NiuBleLocalProfile(digest, version, capability)
    }
}

internal object NiuBleLocalProfileStore {
    private const val PREFERENCES = "niu_ble_local_profile"
    private const val KEY = "profile_v1"

    fun load(context: Context): NiuBleLocalProfile? {
        val raw = runCatching {
            context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).getString(KEY, null)
        }.getOrNull()
        return NiuBleLocalProfileCodec.decode(raw)
    }

    fun save(context: Context, profile: NiuBleLocalProfile) {
        context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY, NiuBleLocalProfileCodec.encode(profile))
            .apply()
    }

    fun clear(context: Context) {
        context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY)
            .apply()
    }
}
