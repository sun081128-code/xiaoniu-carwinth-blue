package com.example.carwithin

/**
 * Offline, dependency-free JPEG header inspection for the NIU navigation image path.
 * It walks length-prefixed marker segments and the entropy scan for EOI but never decodes
 * pixels, so it is safe to run on the rendered bytes immediately before a send.
 */
internal const val NiuBleJpegSofBaseline = 0xC0
internal const val NiuBleJpegSofProgressive = 0xC2
internal const val NiuBleJpegStandardYuv420Bytes = 135_168

internal enum class NiuBleJpegSampling(val label: String) {
    YUV420("4:2:0"),
    YUV422("4:2:2"),
    YUV444("4:4:4"),
    OTHER("其他采样"),
}

internal data class NiuBleJpegComponent(
    val id: Int,
    val horizontalSampling: Int,
    val verticalSampling: Int,
    val quantizationTable: Int,
)

internal data class NiuBleJpegInspection(
    val valid: Boolean,
    val width: Int = 0,
    val height: Int = 0,
    val precision: Int = 0,
    val componentCount: Int = 0,
    val components: List<NiuBleJpegComponent> = emptyList(),
    val sofMarker: Int = 0,
    val hasSos: Boolean = false,
    val hasEoi: Boolean = false,
    val error: String? = null,
) {
    val baseline: Boolean get() = sofMarker == NiuBleJpegSofBaseline
    val progressive: Boolean get() = sofMarker == NiuBleJpegSofProgressive
    val standardDimensions: Boolean
        get() = width == NiuBleImageWidth && height == NiuBleImageHeight

    val sampling: NiuBleJpegSampling
        get() {
            if (componentCount != 3 || components.size != 3) return NiuBleJpegSampling.OTHER
            val y = components[0]
            val cb = components[1]
            val cr = components[2]
            val chromaUnit = cb.horizontalSampling == 1 && cb.verticalSampling == 1 &&
                cr.horizontalSampling == 1 && cr.verticalSampling == 1
            return when {
                y.horizontalSampling == 2 && y.verticalSampling == 2 && chromaUnit ->
                    NiuBleJpegSampling.YUV420
                y.horizontalSampling == 2 && y.verticalSampling == 1 && chromaUnit ->
                    NiuBleJpegSampling.YUV422
                y.horizontalSampling == 1 && y.verticalSampling == 1 && chromaUnit ->
                    NiuBleJpegSampling.YUV444
                else -> NiuBleJpegSampling.OTHER
            }
        }

    val sofLabel: String
        get() = when (sofMarker) {
            NiuBleJpegSofBaseline -> "SOF0 基线"
            NiuBleJpegSofProgressive -> "SOF2 渐进"
            0xC1 -> "SOF1 扩展顺序"
            0xC3 -> "SOF3 无损"
            0xC5 -> "SOF5 差分"
            0xC6 -> "SOF6 差分渐进"
            0xC7 -> "SOF7 差分无损"
            else -> if (sofMarker == 0) "无 SOF" else "SOF 0x%02X".format(sofMarker)
        }

    val standardCompatible: Boolean
        get() = valid && hasSos && hasEoi && standardDimensions && precision == 8 &&
            baseline && componentCount == 3 && sampling == NiuBleJpegSampling.YUV420

    val detail: String
        get() {
            if (!valid) return "无效 JPEG：${error ?: "未知错误"}"
            return buildString {
                append("$width×$height · $sofLabel · $precision 位 · $componentCount 分量")
                if (componentCount == 3 && components.size == 3) {
                    append(" · Y${components[0].horizontalSampling}×${components[0].verticalSampling}")
                    append(" Cb${components[1].horizontalSampling}×${components[1].verticalSampling}")
                    append(" Cr${components[2].horizontalSampling}×${components[2].verticalSampling}")
                    append("（${sampling.label}）")
                }
                if (!hasEoi) append(" · 缺少 EOI")
            }
        }
}

private data class NiuBleJpegSof(
    val marker: Int,
    val precision: Int,
    val width: Int,
    val height: Int,
    val components: List<NiuBleJpegComponent>,
)

/** Aligned 16-pixel YUV 4:2:0 storage for the default frame: 352×256×3/2 = 135168. */
internal fun niuBleAlignedYuv420Bytes(width: Int, height: Int): Int {
    if (width <= 0 || height <= 0) return 0
    val alignedWidth = (width + 15) / 16 * 16
    val alignedHeight = (height + 15) / 16 * 16
    return alignedWidth * alignedHeight * 3 / 2
}

/**
 * Minimal SOI-to-EOI walk. APP/COM/DQT/DHT payloads are skipped by their declared length,
 * so a fake SOI/SOF embedded in EXIF cannot be mistaken for the real frame header.
 */
internal fun niuBleInspectJpeg(bytes: ByteArray): NiuBleJpegInspection {
    if (bytes.size < 4) return niuBleInvalidJpeg("文件过短")
    if (u8(bytes, 0) != 0xFF || u8(bytes, 1) != 0xD8) {
        return niuBleInvalidJpeg("缺少 SOI")
    }
    var position = 2
    var sof: NiuBleJpegSof? = null
    var hasSos = false
    var hasEoi = false
    var segments = 0

    while (position < bytes.size) {
        segments++
        if (segments > 4096) return niuBleInvalidJpeg("标记段数量异常")
        if (u8(bytes, position) != 0xFF) {
            return niuBleInvalidJpeg("段边界错位（偏移 $position）")
        }
        var markerStart = position
        while (markerStart < bytes.size && u8(bytes, markerStart) == 0xFF) markerStart++
        if (markerStart >= bytes.size) return niuBleInvalidJpeg("截断：标记不完整")
        val marker = u8(bytes, markerStart)
        position = markerStart + 1
        when {
            marker == 0xD9 -> {
                hasEoi = true
                break
            }
            marker == 0xD8 -> return niuBleInvalidJpeg("重复 SOI")
            marker == 0x00 -> return niuBleInvalidJpeg("填充字节非法")
            marker in 0xD0..0xD7 || marker == 0x01 -> Unit
            marker == 0xDA -> {
                if (sof == null) return niuBleInvalidJpeg("SOS 出现在 SOF 之前")
                if (position + 2 > bytes.size) return niuBleInvalidJpeg("SOS 段截断")
                val length = be16(bytes, position)
                if (length < 6 || position + length > bytes.size) {
                    return niuBleInvalidJpeg("SOS 段长度越界")
                }
                val ns = u8(bytes, position + 2)
                if (ns !in 1..4) return niuBleInvalidJpeg("SOS 分量数无效")
                if (length != 6 + 2 * ns) return niuBleInvalidJpeg("SOS 段长度无效")
                val ids = (0 until ns).map { u8(bytes, position + 3 + it * 2) }
                if (ids.size != ids.toSet().size) return niuBleInvalidJpeg("SOS 分量重复")
                if (ids.any { id -> sof!!.components.none { it.id == id } }) {
                    return niuBleInvalidJpeg("SOS 分量不在 SOF 中")
                }
                if (sof!!.marker == NiuBleJpegSofBaseline) {
                    if (ns != sof!!.components.size) {
                        return niuBleInvalidJpeg("基线扫描未包含全部分量")
                    }
                    val spectral = position + 3 + 2 * ns
                    if (u8(bytes, spectral) != 0 || u8(bytes, spectral + 1) != 63 ||
                        u8(bytes, spectral + 2) != 0
                    ) {
                        return niuBleInvalidJpeg("基线扫描参数无效")
                    }
                }
                hasSos = true
                val scanStart = position + length
                if (sof!!.marker == NiuBleJpegSofBaseline) {
                    var first = scanStart
                    while (first < bytes.size && u8(bytes, first) == 0xFF) first++
                    if (first < bytes.size && u8(bytes, first) == 0xD9) {
                        return niuBleInvalidJpeg("基线扫描在 SOS 后立即结束")
                    }
                }
                var scan = scanStart
                var nextMarker = -1
                while (nextMarker < 0 && !hasEoi) {
                    while (scan < bytes.size && u8(bytes, scan) != 0xFF) scan++
                    if (scan >= bytes.size) return niuBleInvalidJpeg("缺少 EOI")
                    var p = scan + 1
                    while (p < bytes.size && u8(bytes, p) == 0xFF) p++
                    if (p >= bytes.size) return niuBleInvalidJpeg("截断：扫描数据后缺少标记")
                    val scanMarker = u8(bytes, p)
                    when {
                        scanMarker == 0x00 -> scan = p + 1
                        scanMarker in 0xD0..0xD7 || scanMarker == 0x01 -> scan = p + 1
                        scanMarker == 0xD9 -> {
                            hasEoi = true
                            position = p + 1
                        }
                        else -> nextMarker = scan
                    }
                }
                if (hasEoi) break
                position = nextMarker
            }
            marker in 0x02..0xBF -> return niuBleInvalidJpeg("保留标记 0x%02X".format(marker))
            else -> {
                if (position + 2 > bytes.size) {
                    return niuBleInvalidJpeg("段长度字段截断（偏移 $position）")
                }
                val length = be16(bytes, position)
                if (length < 2) return niuBleInvalidJpeg("段长度无效")
                if (position + length > bytes.size) {
                    return niuBleInvalidJpeg("段长度越界或文件截断（偏移 $position）")
                }
                if (isSofMarker(marker)) {
                    if (sof != null) return niuBleInvalidJpeg("重复 SOF")
                    sof = parseSof(bytes, position, length, marker)
                        ?: return niuBleInvalidJpeg("SOF 段无效")
                }
                position += length
            }
        }
    }

    if (!hasEoi) return niuBleInvalidJpeg("缺少 EOI")
    if (position != bytes.size) return niuBleInvalidJpeg("EOI 后有尾随数据")
    if (!hasSos) return niuBleInvalidJpeg("缺少 SOS")
    val frame = sof ?: return niuBleInvalidJpeg("缺少 SOF")
    return NiuBleJpegInspection(
        valid = true,
        width = frame.width,
        height = frame.height,
        precision = frame.precision,
        componentCount = frame.components.size,
        components = frame.components,
        sofMarker = frame.marker,
        hasSos = true,
        hasEoi = true,
    )
}

private fun parseSof(
    bytes: ByteArray,
    offset: Int,
    length: Int,
    marker: Int,
): NiuBleJpegSof? {
    if (length < 8) return null
    val precision = u8(bytes, offset + 2)
    val height = be16(bytes, offset + 3)
    val width = be16(bytes, offset + 5)
    val count = u8(bytes, offset + 7)
    if (count !in 1..4) return null
    if (length != 8 + 3 * count) return null
    if (width <= 0 || height <= 0) return null
    val components = (0 until count).map { index ->
        val base = offset + 8 + index * 3
        val id = u8(bytes, base)
        val sampling = u8(bytes, base + 1)
        val horizontal = sampling ushr 4
        val vertical = sampling and 0x0F
        if (horizontal !in 1..4 || vertical !in 1..4) return null
        NiuBleJpegComponent(
            id = id,
            horizontalSampling = horizontal,
            verticalSampling = vertical,
            quantizationTable = u8(bytes, base + 2),
        )
    }
    if (components.map { it.id }.toSet().size != components.size) return null
    return NiuBleJpegSof(marker, precision, width, height, components)
}

private fun isSofMarker(marker: Int): Boolean =
    marker in 0xC0..0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC

private fun u8(bytes: ByteArray, index: Int): Int = bytes[index].toInt() and 0xFF

private fun be16(bytes: ByteArray, index: Int): Int =
    (u8(bytes, index) shl 8) or u8(bytes, index + 1)

private fun niuBleInvalidJpeg(reason: String): NiuBleJpegInspection =
    NiuBleJpegInspection(valid = false, error = reason)

/** Result of the single bounded quality retry for a standard-size non-4:2:0 image. */
internal data class NiuBleJpegRetryResult(
    val jpeg: ByteArray,
    val originalBytes: Int,
    val originalQuality: Int,
    val quality: Int,
    val inspection: NiuBleJpegInspection,
    val attempts: Int,
    val adopted: Boolean,
    val retryQuality: Int?,
    val reason: String?,
)

/**
 * One retry at at most 80% of the current quality and strictly below it. A candidate is
 * adopted only when its own header is the exact default 345×255 baseline 4:2:0 profile
 * and it fits the existing per-image budget (when one is configured).
 */
internal fun niuBleRetryStandardJpeg(
    jpeg: ByteArray,
    quality: Int,
    maxBytes: Int,
    encode: (Int) -> ByteArray?,
): NiuBleJpegRetryResult {
    val original = niuBleInspectJpeg(jpeg)
    val safeQuality = quality.coerceIn(1, 100)
    if (!original.valid || !original.standardDimensions || original.standardCompatible) {
        return NiuBleJpegRetryResult(
            jpeg = jpeg,
            originalBytes = jpeg.size,
            originalQuality = safeQuality,
            quality = quality,
            inspection = original,
            attempts = 0,
            adopted = false,
            retryQuality = null,
            reason = null,
        )
    }
    val retryQuality = jpegRetryQuality(safeQuality)
        ?: return NiuBleJpegRetryResult(
            jpeg = jpeg,
            originalBytes = jpeg.size,
            originalQuality = safeQuality,
            quality = quality,
            inspection = original,
            attempts = 0,
            adopted = false,
            retryQuality = null,
            reason = "当前质量 $safeQuality 已无更低的整数质量可重试",
        )
    val candidate = runCatching { encode(retryQuality) }
        .getOrNull()
        ?.takeIf { it.isNotEmpty() }
        ?: return NiuBleJpegRetryResult(
            jpeg = jpeg,
            originalBytes = jpeg.size,
            originalQuality = safeQuality,
            quality = quality,
            inspection = original,
            attempts = 1,
            adopted = false,
            retryQuality = retryQuality,
            reason = "Q$retryQuality 重试编码失败",
        )
    val candidateInspection = niuBleInspectJpeg(candidate)
    val reason = when {
        !candidateInspection.standardCompatible ->
            "Q$retryQuality 重试仍为 ${candidateInspection.detail}"
        maxBytes > 0 && candidate.size > maxBytes ->
            "Q$retryQuality 重试 ${candidate.size} 字节仍超过单图上限 $maxBytes"
        else -> null
    }
    if (reason != null) {
        return NiuBleJpegRetryResult(
            jpeg = jpeg,
            originalBytes = jpeg.size,
            originalQuality = safeQuality,
            quality = quality,
            inspection = original,
            attempts = 1,
            adopted = false,
            retryQuality = retryQuality,
            reason = reason,
        )
    }
    return NiuBleJpegRetryResult(
        jpeg = candidate,
        originalBytes = jpeg.size,
        originalQuality = safeQuality,
        quality = retryQuality,
        inspection = candidateInspection,
        attempts = 1,
        adopted = true,
        retryQuality = retryQuality,
        reason = null,
    )
}

private fun jpegRetryQuality(quality: Int): Int? {
    val eightyPercent = quality * 4 / 5
    val candidate = minOf(80, eightyPercent)
    return candidate.takeIf { it in 1 until quality }
}

internal data class NiuBleJpegPreflight(
    val inspection: NiuBleJpegInspection,
    val expectedWidth: Int,
    val expectedHeight: Int,
    val byteCount: Int,
    val maxBytes: Int,
    val sendable: Boolean,
    val standardCompatible: Boolean,
    val advisory: String?,
    val blockReason: String?,
)

/**
 * Combines the parsed header, configured render size and existing JPEG size budget.
 * Only a matching 8-bit baseline 3-component 4:2:0 header at the configured size is
 * fully compatible; a different custom size stays usable with an advisory.
 */
internal fun niuBleJpegPreflight(
    inspection: NiuBleJpegInspection,
    expectedWidth: Int,
    expectedHeight: Int,
    byteCount: Int,
    maxBytes: Int,
): NiuBleJpegPreflight {
    val advisories = mutableListOf<String>()
    val block = when {
        !inspection.valid -> "JPEG 头无法解析：${inspection.error ?: "未知错误"}"
        !inspection.hasSos -> "缺少 SOS 扫描段"
        !inspection.hasEoi -> "缺少 EOI 结束标记"
        inspection.width != expectedWidth || inspection.height != expectedHeight ->
            "尺寸不符：文件 ${inspection.width}×${inspection.height}，设置 ${expectedWidth}×$expectedHeight"
        inspection.precision != 8 -> "${inspection.precision} 位精度不受支持，需要 8 位"
        inspection.componentCount != 3 -> "${inspection.componentCount} 个分量不受支持，需要 3 个"
        inspection.progressive -> "渐进式 JPEG（SOF2）不受支持，需要基线 SOF0"
        !inspection.baseline -> "${inspection.sofLabel} 不受支持，需要基线 SOF0"
        inspection.standardDimensions && inspection.sampling != NiuBleJpegSampling.YUV420 ->
            "标准 345×255 需要 Y2×2 Cb1×1 Cr1×1（4:2:0），当前 ${inspection.sampling.label}"
        maxBytes > 0 && byteCount > maxBytes -> "JPEG $byteCount 字节超过单图上限 $maxBytes"
        else -> null
    }
    if (block == null) {
        if (!inspection.standardDimensions) {
            advisories += "自定义尺寸 ${inspection.width}×${inspection.height}，默认建议 345×255"
        }
        if (inspection.sampling != NiuBleJpegSampling.YUV420) {
            advisories += "当前 ${inspection.sampling.label}，建议 4:2:0"
        }
    }
    return NiuBleJpegPreflight(
        inspection = inspection,
        expectedWidth = expectedWidth,
        expectedHeight = expectedHeight,
        byteCount = byteCount,
        maxBytes = maxBytes,
        sendable = block == null,
        standardCompatible = block == null && inspection.standardCompatible,
        advisory = advisories.takeIf { it.isNotEmpty() }?.joinToString("；"),
        blockReason = block,
    )
}

/**
 * One compact preflight block shown before a send. It describes format only, then the fixed
 * metadata labels, channel readiness with one reason, and an optional retry note.
 */
internal fun niuBleJpegPreflightText(
    preflight: NiuBleJpegPreflight,
    channelAvailable: Boolean,
    channelReason: String,
    formatNote: String? = null,
): String {
    val inspection = preflight.inspection
    val formatLine = when {
        !inspection.valid ->
            "格式：不兼容（无法读取 JPEG 头：${inspection.error ?: "未知错误"}）"
        preflight.blockReason != null ->
            "格式：不兼容（${inspection.detail}）— ${preflight.blockReason}"
        inspection.standardCompatible ->
            "格式：兼容（${inspection.detail}）"
        else ->
            "格式：可用（${inspection.detail}）；仅建议 345×255 4:2:0"
    }
    val channelLine = if (channelAvailable) {
        "通道：可用（授权图片适配器已报告就绪）"
    } else {
        "通道：不可用 — ${channelReason.ifBlank { "未绑定授权图片适配器" }}"
    }
    return buildString {
        appendLine(formatLine)
        appendLine("图片序号 1 · 手机类型 0")
        append(channelLine)
        if (!formatNote.isNullOrBlank()) {
            append('\n')
            append("重试：$formatNote")
        }
    }
}
