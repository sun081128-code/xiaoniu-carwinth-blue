package com.example.carwithin

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

internal data class NiuMapHudLayout(val w: Float, val h: Float) {
    // Reserve room for both bottom cards and a clear lane around the vehicle.
    val scale = minOf(w / 390f, h / 230f, max(0.9f, min(w / 800f, h / 260f)))
    val topCardRight = 284f * scale
    val bottomCardLimit = w * 0.5f - 30f * scale
    fun weatherBelow(width: Float) = w - 12f * scale - width < topCardRight + 8f * scale
    fun bottomEdge(lowerWeather: Boolean) = h - (if (lowerWeather) 30f else 12f) * scale
    fun trackEnd(lowerWeather: Boolean) = if (lowerWeather) bottomEdge(true) - 70f * scale else h - 30f * scale
}

internal object NiuDashboardRenderer {
    internal fun fitText(text: String, paint: Paint, maxWidth: Float): String {
        if (paint.measureText(text) <= maxWidth) return text
        var end = text.length
        while (end > 1 && paint.measureText(text.substring(0, end) + "…") > maxWidth) end--
        return text.substring(0, end) + "…"
    }
}

internal class NiuAlternativeRouteStyle(viewportWidth: Float) {
    private val scale = (viewportWidth / 800f).coerceIn(0.6f, 2f)
    val width = max(2.5f, 3.8f * scale)
    val outerWidth = width + max(2f, 2.5f * scale)
    val dash = max(8f, 12f * scale)
    val gap = max(8f, 11f * scale)
}

internal data class NiuNavPalette(
    val mapBackground: Int,
    val card: Int,
    val cardBorder: Int,
    val cardShadow: Int,
    val textPrimary: Int,
    val textSecondary: Int,
    val accentTeal: Int,
    val routeCasing: Int,
    val routeBlue: Int,
    val riderFill: Int,
    val riderEdge: Int,
    val destination: Int,
    val start: Int,
    val warningBackground: Int,
    val warningText: Int,
    val dangerBackground: Int,
    val dangerText: Int,
    val routeAlternative: Int,
    val routeAlternativeEdge: Int,
)

/** Keep route geometry and basemap colors independent from navigation cards. */
internal fun NiuNavPalette.infoBoxes(night: Boolean, transparency: Int): NiuNavPalette {
    val alpha = niuInfoBoxBackgroundAlpha(transparency)
    val ink = if (night) 0xFFFFFF else 0x091321
    val surface = if (night) 0x091321 else 0xFFFFFF
    return copy(
        card = (alpha shl 24) or surface,
        cardBorder = (minOf(56, alpha) shl 24) or ink,
        cardShadow = 0,
        textPrimary = 0xFF000000.toInt() or ink,
        textSecondary = 0xF0000000.toInt() or ink,
        accentTeal = if (night) 0xFF76FFDE.toInt() else 0xFF004C50.toInt(),
    )
}

internal fun niuNavPalette(dark: Boolean): NiuNavPalette = if (dark) {
    NiuNavPalette(
        mapBackground = 0xFF070B12.toInt(),
        card = 0xFF101012.toInt(),
        cardBorder = 0xFF2A2D34.toInt(),
        cardShadow = 0x66000000,
        textPrimary = 0xFFF8FAFC.toInt(),
        textSecondary = 0xFFA8B3C2.toInt(),
        accentTeal = 0xFF2DD4BF.toInt(),
        routeCasing = 0xFFF8FAFC.toInt(),
        routeBlue = 0xFF2F80FF.toInt(),
        riderFill = 0xFF1F6FFF.toInt(),
        riderEdge = 0xFFFFFFFF.toInt(),
        destination = 0xFFEF4444.toInt(),
        start = 0xFF94A3B8.toInt(),
        warningBackground = 0xFF422F0A.toInt(),
        warningText = 0xFFFFD166.toInt(),
        dangerBackground = 0xFF451A1A.toInt(),
        dangerText = 0xFFFF8A8A.toInt(),
        routeAlternative = 0xFF8EE5FF.toInt(),
        routeAlternativeEdge = 0xFF113459.toInt(),
    )
} else {
    NiuNavPalette(
        mapBackground = 0xFFEEF3F8.toInt(),
        card = 0xFFFFFFFF.toInt(),
        cardBorder = 0xFFD8E0EA.toInt(),
        cardShadow = 0x26000000,
        textPrimary = 0xFF101012.toInt(),
        textSecondary = 0xFF5B6470.toInt(),
        accentTeal = 0xFF0D9488.toInt(),
        routeCasing = 0xFF0B1F3A.toInt(),
        routeBlue = 0xFF1769E0.toInt(),
        riderFill = 0xFF1F6FFF.toInt(),
        riderEdge = 0xFFFFFFFF.toInt(),
        destination = 0xFFDC2626.toInt(),
        start = 0xFF64748B.toInt(),
        warningBackground = 0xFFFFF3CD.toInt(),
        warningText = 0xFF7A4B00.toInt(),
        dangerBackground = 0xFFFEE2E2.toInt(),
        dangerText = 0xFFB91C1C.toInt(),
        routeAlternative = 0xFF66D6FF.toInt(),
        routeAlternativeEdge = 0xFF103C69.toInt(),
    )
}

internal object NiuNavRenderer {
    internal fun modeBadgeText(mode: NiuRideVehicleMode): String = "模式：${mode.title}"

    internal fun routeTitleText(route: NiuRoute?): String = route?.label ?: "无路线"

    internal fun previewLabel(mode: NiuRideVehicleMode, route: NiuRoute?): String =
        "当前模式：${mode.title} · 路线：${route?.label ?: "无路线"}"

    internal fun attributionText(route: NiuRoute?, basemapDrawn: Boolean): String {
        if (basemapDrawn) return ""
        if (route == null) return "本地预览 · 需有效定位、自己的高德 Key 与在线同意后显示底图"
        val detail = route.attribution.replace("路线示意（无底图） · ", "").trim()
        return if (detail.isBlank()) "路线示意（无底图）" else "路线示意（无底图） · $detail"
    }

    internal fun routeMapSourceText(route: NiuRoute?, basemapReady: Boolean): String = when {
        route == null -> "路线示意（无底图）"
        route.vehicleMode == null -> "${route.mapLabel} · GPX 离线路线"
        basemapReady -> "底图 · 高德路线"
        else -> "${route.mapLabel} · 高德路线"
    }

    fun render(
        canvas: Canvas,
        width: Int,
        height: Int,
        route: NiuRoute?,
        stats: NiuRideStats,
        headingDeg: Double?,
        status: String,
        vehicleMode: NiuRideVehicleMode? = null,
        navigationActive: Boolean = false,
        darkTheme: Boolean = true,
        nowMs: Long = System.currentTimeMillis(),
        routeAlternatives: List<NiuRoute> = emptyList(),
        weather: NiuWeather? = null,
        basemap: NiuBasemapTile? = null,
        etaAverageSpeedKmh: Double? = null,
        navigationEtaAnchor: NiuNavigationEtaAnchor? = null,
        infoBoxTransparencyPercent: Int = NIU_INFO_BOX_TRANSPARENCY_DEFAULT_PERCENT,
    ) {
        val w = width.coerceAtLeast(1).toFloat()
        val h = height.coerceAtLeast(1).toFloat()
        val hud = NiuMapHudLayout(w, h)
        val s = hud.scale
        val palette = niuNavPalette(darkTheme)
        val infoCardAlpha = niuInfoBoxBackgroundAlpha(infoBoxTransparencyPercent)
        val infoPalette = palette.infoBoxes(darkTheme, infoBoxTransparencyPercent)
        val position = stats.takeIf { it.hasRecentFix }?.position?.takeIf { it.isValid }
        val follow = niuFollowRoute(route, position)
        val alternatives = if (routeAlternatives.size > 1) routeAlternatives else emptyList()
        val basemapUsable = basemap != null && (
            if (route == null) {
                position != null && basemap.isFollowing && niuBasemapCovers(basemap, position, 0.02)
            } else {
                route.vehicleMode != null && basemap.isFollowing == navigationActive &&
                    (!navigationActive || (position != null && niuBasemapCovers(basemap, position, 0.02)))
            }
        )

        canvas.drawColor(palette.mapBackground)
        val basemapDrawn = drawMap(
            canvas, w, h, s, route, stats, headingDeg, status, position, follow, navigationActive, palette,
            alternatives, if (basemapUsable) basemap else null, night = darkTheme,
        )

        drawSpeedCard(canvas, w, h, s, stats, infoPalette)
        drawNextCard(canvas, w, h, s, route, stats, follow, navigationActive, infoPalette)
        val weatherRect = drawWeather(canvas, hud, weather, infoPalette)
        val lowerWeather = weatherRect != null && weatherRect.left <= 12f * s
        drawWarning(canvas, w, h, s, route, stats, follow, navigationActive, infoPalette, palette,
            infoCardAlpha, if (lowerWeather) 0f else weatherRect?.bottom ?: 0f)
        drawProgressTrack(canvas, hud.trackEnd(lowerWeather), s, route, follow, palette)
        val etaReserve = min(w * 0.56f, 200f * s)
        drawAttribution(canvas, w, h, s, route, etaReserve, palette, basemapDrawn, lowerWeather)
        drawEtaPill(canvas, hud, hud.bottomEdge(lowerWeather), route, follow, navigationActive, infoPalette, nowMs,
            etaAverageSpeedKmh, navigationEtaAnchor)
    }

    private fun drawMap(
        canvas: Canvas,
        w: Float,
        h: Float,
        s: Float,
        route: NiuRoute?,
        stats: NiuRideStats,
        headingDeg: Double?,
        status: String,
        position: NiuGeoPoint?,
        follow: NiuRouteFollow?,
        navigationActive: Boolean,
        palette: NiuNavPalette,
        alternatives: List<NiuRoute>,
        basemap: NiuBasemapTile?,
        night: Boolean,
    ): Boolean {
        if (route == null || route.points.size < 2) {
            if (route == null && basemap != null && position != null) {
                drawPreRouteBasemap(canvas, w, h, s, stats, headingDeg, position, palette, basemap, night)
                return true
            }
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = palette.textSecondary
                textAlign = Paint.Align.CENTER
                textSize = 15f * s
                typeface = Typeface.DEFAULT_BOLD
            }
            val message = when {
                route != null -> route.label
                position != null -> "已定位 · 等待高德底图\n需自己的 Key 与在线同意"
                status.isNotBlank() && !status.startsWith("定位已停止") -> status
                else -> "尚未规划路线\n规划后显示路线，或允许定位后查看当前位置"
            }
            val lines = message.split('\n')
            val startY = h * 0.5f - (lines.size - 1) * 11f * s
            lines.forEachIndexed { index, line ->
                canvas.drawText(
                    NiuDashboardRenderer.fitText(line, paint, w * 0.82f),
                    w / 2f,
                    startY + index * 22f * s,
                    paint,
                )
            }
            if (position != null) drawRider(canvas, w / 2f, h * 0.68f, s, palette)
            return false
        }
        if (basemap != null && route.vehicleMode != null) {
            if (navigationActive && position != null) {
                drawActiveMapWithBasemap(canvas, w, h, s, route, stats, headingDeg, position, follow, palette, basemap, night)
                return true
            }
            if (!navigationActive) {
                drawOverviewBasemap(canvas, w, h, s, route, position, palette, alternatives, basemap, night)
                return true
            }
        }
        if (navigationActive && position != null) {
            drawActiveMap(canvas, w, h, s, route, stats, headingDeg, position, follow, palette)
        } else {
            drawOverviewMap(canvas, w, h, s, route, position, palette, alternatives)
        }
        return false
    }

    private fun basemapPaint(night: Boolean): Paint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
        if (night) {
            // Night mode only desaturates/dims the static base bitmap; markers and attribution stay intact.
            val desaturate = ColorMatrix().apply { setSaturation(0.35f) }
            val dim = ColorMatrix().apply { setScale(0.78f, 0.78f, 0.82f, 1f) }
            desaturate.postConcat(dim)
            colorFilter = ColorMatrixColorFilter(desaturate)
        }
    }

    private fun drawPreRouteBasemap(
        canvas: Canvas,
        w: Float,
        h: Float,
        s: Float,
        stats: NiuRideStats,
        headingDeg: Double?,
        position: NiuGeoPoint,
        palette: NiuNavPalette,
        tile: NiuBasemapTile,
        night: Boolean,
    ) {
        val heading = niuNavigationHeadingDeg(stats, headingDeg, null) ?: 0.0
        val posGcj = niuWgs84ToGcj02(position)
        val posW = niuProjectMercator(posGcj, tile.zoom)
        val centerW = niuProjectMercator(tile.centerGcj, tile.zoom)
        val centerX = w / 2f
        val centerY = h * 0.68f
        val dxWorld = centerW.x - posW.x
        val dyWorld = centerW.y - posW.y
        val mpp = niuMercatorMetersPerPixel(posGcj.latitude, tile.zoom)
        val k = niuBasemapFollowScale(
            width = w,
            height = h,
            tileWidthPx = tile.widthPx,
            tileHeightPx = tile.heightPx,
            metersPerPixel = mpp,
            desiredSpanMeters = niuBasemapDesiredSpanMeters(stats.speedKmh),
            dxWorldPx = dxWorld,
            dyWorldPx = dyWorld,
        )
        canvas.save()
        canvas.translate(centerX, centerY)
        canvas.rotate((-heading).toFloat())
        val imageRect = RectF(
            ((dxWorld - tile.widthPx / 2.0) * k).toFloat(),
            ((dyWorld - tile.heightPx / 2.0) * k).toFloat(),
            ((dxWorld + tile.widthPx / 2.0) * k).toFloat(),
            ((dyWorld + tile.heightPx / 2.0) * k).toFloat(),
        )
        canvas.drawBitmap(tile.bitmap, null, imageRect, basemapPaint(night))
        canvas.restore()
        drawRider(canvas, centerX, centerY, s, palette)
    }

    private fun drawOverviewBasemap(
        canvas: Canvas,
        w: Float,
        h: Float,
        s: Float,
        route: NiuRoute,
        position: NiuGeoPoint?,
        palette: NiuNavPalette,
        alternatives: List<NiuRoute>,
        tile: NiuBasemapTile,
        night: Boolean,
    ) {
        val worldCenter = niuProjectMercator(tile.centerGcj, tile.zoom)
        val scale = niuBasemapOverviewScale(w, h, tile.widthPx, tile.heightPx)
        val baseLeft = (w - tile.widthPx * scale) / 2f
        val baseTop = (h - tile.heightPx * scale) / 2f
        val dest = RectF(baseLeft, baseTop, baseLeft + tile.widthPx * scale, baseTop + tile.heightPx * scale)
        canvas.drawBitmap(tile.bitmap, null, dest, basemapPaint(night))
        val worldLeft = worldCenter.x - tile.widthPx / 2.0
        val worldTop = worldCenter.y - tile.heightPx / 2.0
        fun project(p: NiuGeoPoint): Pair<Float, Float> {
            val wp = niuProjectMercator(niuWgs84ToGcj02(p), tile.zoom)
            return Pair(
                (baseLeft + (wp.x - worldLeft) * scale).toFloat(),
                (baseTop + (wp.y - worldTop) * scale).toFloat(),
            )
        }
        alternatives.forEach { alt ->
            if (alt !== route) drawRouteGeometryDashed(canvas, w, alt.points.map { project(it) }, palette)
        }
        val selectedPoints = route.points.map { project(it) }
        drawRouteGeometry(canvas, s, selectedPoints, palette)
        val start = selectedPoints.first()
        drawDot(canvas, start.first, start.second, 5f * s, palette.start, palette.riderEdge, 1.5f * s)
        val end = selectedPoints.last()
        drawDestination(canvas, end.first, end.second, s, palette)
        if (position != null) {
            val marker = project(position)
            drawRider(canvas, marker.first, marker.second, s, palette)
        }
    }

    private fun drawActiveMapWithBasemap(
        canvas: Canvas,
        w: Float,
        h: Float,
        s: Float,
        route: NiuRoute,
        stats: NiuRideStats,
        headingDeg: Double?,
        position: NiuGeoPoint,
        follow: NiuRouteFollow?,
        palette: NiuNavPalette,
        tile: NiuBasemapTile,
        night: Boolean,
    ) {
        val heading = niuNavigationHeadingDeg(stats, headingDeg, follow) ?: 0.0
        val posGcj = niuWgs84ToGcj02(position)
        val posW = niuProjectMercator(posGcj, tile.zoom)
        val centerW = niuProjectMercator(tile.centerGcj, tile.zoom)
        val centerX = w / 2f
        val centerY = h * 0.68f
        val dxWorld = centerW.x - posW.x
        val dyWorld = centerW.y - posW.y
        val mpp = niuMercatorMetersPerPixel(posGcj.latitude, tile.zoom)
        val k = niuBasemapFollowScale(
            width = w,
            height = h,
            tileWidthPx = tile.widthPx,
            tileHeightPx = tile.heightPx,
            metersPerPixel = mpp,
            desiredSpanMeters = niuBasemapDesiredSpanMeters(stats.speedKmh),
            dxWorldPx = dxWorld,
            dyWorldPx = dyWorld,
        )
        canvas.save()
        canvas.translate(centerX, centerY)
        canvas.rotate((-heading).toFloat())
        val imageRect = RectF(
            ((dxWorld - tile.widthPx / 2.0) * k).toFloat(),
            ((dyWorld - tile.heightPx / 2.0) * k).toFloat(),
            ((dxWorld + tile.widthPx / 2.0) * k).toFloat(),
            ((dyWorld + tile.heightPx / 2.0) * k).toFloat(),
        )
        canvas.drawBitmap(tile.bitmap, null, imageRect, basemapPaint(night))
        fun project(p: NiuGeoPoint): Pair<Float, Float> {
            val wp = niuProjectMercator(niuWgs84ToGcj02(p), tile.zoom)
            return Pair(
                ((wp.x - posW.x) * k).toFloat(),
                ((wp.y - posW.y) * k).toFloat(),
            )
        }
        val projected = route.points.map { project(it) }
        drawRouteGeometry(canvas, s, projected, palette)
        val dest = projected.last()
        drawDestination(canvas, dest.first, dest.second, s, palette)
        canvas.restore()
        drawRider(canvas, centerX, centerY, s, palette)
    }

    private fun drawOverviewMap(
        canvas: Canvas,
        w: Float,
        h: Float,
        s: Float,
        route: NiuRoute,
        position: NiuGeoPoint?,
        palette: NiuNavPalette,
        alternatives: List<NiuRoute>,
    ) {
        val origin = route.points.first()
        val allPoints = ArrayList<NiuGeoPoint>()
        allPoints.addAll(route.points)
        alternatives.forEach { alt -> if (alt !== route) allPoints.addAll(alt.points) }
        val offsets = allPoints.map { niuLocalOffsetMeters(origin, it) }
        var minE = Double.MAX_VALUE
        var maxE = -Double.MAX_VALUE
        var minN = Double.MAX_VALUE
        var maxN = -Double.MAX_VALUE
        for (p in offsets) {
            minE = min(minE, p.east); maxE = max(maxE, p.east)
            minN = min(minN, p.north); maxN = max(maxN, p.north)
        }
        val rect = RectF(w * 0.08f, h * 0.29f, w * 0.92f, h * 0.72f)
        val spanE = max(maxE - minE, 20.0)
        val spanN = max(maxN - minN, 20.0)
        val scale = min(rect.width() / spanE, rect.height() / spanN)
        val offsetX = rect.left + ((rect.width() - (maxE - minE) * scale) / 2.0).toFloat()
        val offsetY = rect.top + ((rect.height() - (maxN - minN) * scale) / 2.0).toFloat()
        fun project(p: NiuGeoPoint): Pair<Float, Float> {
            val local = niuLocalOffsetMeters(origin, p)
            return Pair(
                (offsetX + ((local.east - minE) * scale)).toFloat(),
                (offsetY + ((maxN - local.north) * scale)).toFloat(),
            )
        }
        // Fit the union of ALL alternatives; outlined sky-blue dashes first, selected blue on top.
        alternatives.forEach { alt ->
            if (alt !== route) drawRouteGeometryDashed(canvas, w, alt.points.map { project(it) }, palette)
        }
        drawRouteGeometry(canvas, s, route.points.map { project(it) }, palette)
        val start = project(route.points.first())
        drawDot(canvas, start.first, start.second, 5f * s, palette.start, palette.riderEdge, 1.5f * s)
        val dest = project(route.points.last())
        drawDestination(canvas, dest.first, dest.second, s, palette)
        if (position != null) {
            val marker = project(position)
            drawRider(canvas, marker.first, marker.second, s, palette)
        }
    }

    private fun drawRouteGeometryDashed(
        canvas: Canvas,
        viewportWidth: Float,
        points: List<Pair<Float, Float>>,
        palette: NiuNavPalette,
    ) {
        if (points.size < 2) return
        val path = Path()
        points.forEachIndexed { index, pair ->
            if (index == 0) path.moveTo(pair.first, pair.second) else path.lineTo(pair.first, pair.second)
        }
        val dashStyle = NiuAlternativeRouteStyle(viewportWidth)
        val dash = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = palette.routeAlternativeEdge
            strokeWidth = dashStyle.outerWidth
            pathEffect = android.graphics.DashPathEffect(floatArrayOf(dashStyle.dash, dashStyle.gap), 0f)
        }
        canvas.drawPath(path, dash)
        dash.color = palette.routeAlternative
        dash.strokeWidth = dashStyle.width
        canvas.drawPath(path, dash)
    }

    private fun drawActiveMap(
        canvas: Canvas,
        w: Float,
        h: Float,
        s: Float,
        route: NiuRoute,
        stats: NiuRideStats,
        headingDeg: Double?,
        position: NiuGeoPoint,
        follow: NiuRouteFollow?,
        palette: NiuNavPalette,
    ) {
        val heading = niuNavigationHeadingDeg(stats, headingDeg, follow) ?: 0.0
        val rad = Math.toRadians(heading)
        val sin = kotlin.math.sin(rad)
        val cos = kotlin.math.cos(rad)
        val centerX = w / 2f
        val centerY = h * 0.68f
        val pxPerMeter = h / NIU_NAV_VIEW_METERS
        fun project(p: NiuGeoPoint): Pair<Float, Float> {
            val local = niuLocalOffsetMeters(position, p)
            val forward = local.east * sin + local.north * cos
            val right = local.east * cos - local.north * sin
            return Pair(
                (centerX + right * pxPerMeter).toFloat(),
                (centerY - forward * pxPerMeter).toFloat(),
            )
        }
        val projected = route.points.map { project(it) }
        drawRouteGeometry(canvas, s, projected, palette)
        val dest = projected.last()
        drawDestination(canvas, dest.first, dest.second, s, palette)
        drawRider(canvas, centerX, centerY, s, palette)
    }

    private fun drawRouteGeometry(
        canvas: Canvas,
        s: Float,
        points: List<Pair<Float, Float>>,
        palette: NiuNavPalette,
    ) {
        if (points.size < 2) return
        val path = Path()
        points.forEachIndexed { index, pair ->
            if (index == 0) path.moveTo(pair.first, pair.second) else path.lineTo(pair.first, pair.second)
        }
        val casing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = palette.routeCasing
            strokeWidth = max(5f, 10f * s)
        }
        val core = Paint(casing).apply {
            color = palette.routeBlue
            strokeWidth = max(3f, 6f * s)
        }
        canvas.drawPath(path, casing)
        canvas.drawPath(path, core)
    }

    private fun drawRider(canvas: Canvas, x: Float, y: Float, s: Float, palette: NiuNavPalette) {
        val r = 11f * s
        val path = Path().apply {
            moveTo(x, y - r * 1.35f)
            lineTo(x + r * 0.92f, y + r * 0.9f)
            lineTo(x, y + r * 0.45f)
            lineTo(x - r * 0.92f, y + r * 0.9f)
            close()
        }
        canvas.drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = palette.riderEdge })
        val inner = Path().apply {
            moveTo(x, y - r * 1.05f)
            lineTo(x + r * 0.68f, y + r * 0.72f)
            lineTo(x, y + r * 0.34f)
            lineTo(x - r * 0.68f, y + r * 0.72f)
            close()
        }
        canvas.drawPath(inner, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = palette.riderFill })
    }

    private fun drawDestination(canvas: Canvas, x: Float, y: Float, s: Float, palette: NiuNavPalette) {
        val radius = 7f * s
        canvas.drawCircle(x, y, radius + 2.5f * s, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = palette.riderEdge })
        canvas.drawCircle(x, y, radius, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = palette.destination })
    }

    private fun drawDot(canvas: Canvas, x: Float, y: Float, radius: Float, fill: Int, edge: Int, edgeWidth: Float) {
        canvas.drawCircle(x, y, radius + edgeWidth, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = edge })
        canvas.drawCircle(x, y, radius, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = fill })
    }

    private fun drawCard(canvas: Canvas, rect: RectF, radius: Float, s: Float, palette: NiuNavPalette) {
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = palette.card }
        canvas.drawRoundRect(rect, radius, radius, fill)
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = palette.cardBorder
            strokeWidth = max(1f, 1f * s)
        }
        canvas.drawRoundRect(rect, radius, radius, stroke)
    }

    private fun drawSpeedCard(canvas: Canvas, w: Float, h: Float, s: Float, stats: NiuRideStats, palette: NiuNavPalette) {
        val cx = 44f * s
        val cy = 44f * s
        val r = 32f * s
        canvas.drawCircle(cx, cy, r, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = palette.card })
        canvas.drawCircle(cx, cy, r, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = palette.cardBorder
            strokeWidth = max(1f, 1f * s)
        })
        val hasSpeed = stats.hasRecentFix && stats.speedKmh != null
        val speed = if (hasSpeed) String.format(Locale.ROOT, "%.0f", stats.speedKmh) else "--"
        val speedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.textPrimary
            typeface = Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.CENTER
            textSize = 23f * s
        }
        while (speedPaint.measureText(speed) > 50f * s && speedPaint.textSize > 11f * s) speedPaint.textSize -= 1f * s
        canvas.drawText(speed, cx, cy + 7f * s, speedPaint)
        val unitPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.textSecondary
            textAlign = Paint.Align.CENTER
            textSize = 9f * s
        }
        canvas.drawText("km/h", cx, cy + 20f * s, unitPaint)
    }

    private fun drawNextCard(
        canvas: Canvas,
        w: Float,
        h: Float,
        s: Float,
        route: NiuRoute?,
        stats: NiuRideStats,
        follow: NiuRouteFollow?,
        navigationActive: Boolean,
        palette: NiuNavPalette,
    ) {
        val left = 86f * s
        val top = 12f * s
        val rect = RectF(left, top, left + 198f * s, top + 58f * s)
        drawCard(canvas, rect, 14f * s, s, palette)
        val hasTurns = route?.hasTurnInstructions == true
        val staleActive = navigationActive && route != null && !stats.hasRecentFix
        val offRoute = follow?.offRoute == true
        val maneuver = if (route != null && hasTurns && !staleActive && !offRoute) follow?.nextManeuver else null
        val instruction = when {
            staleActive -> "定位过期，等待有效 GPS"
            offRoute -> "已偏离路线，请返回路线"
            follow?.nextInstruction != null -> follow.nextInstruction
            route == null -> "尚未规划路线"
            route.vehicleMode == null -> "沿 GPX 路线骑行（无转向提示）"
            !route.hasTurnInstructions -> "沿规划路线骑行（无转向提示）"
            else -> "沿路线骑行"
        }
        val distance = when {
            staleActive || offRoute -> "--"
            follow != null && follow.nextStepRemainingMeters != null && maneuver != null ->
                niuFormatDistance(follow.nextStepRemainingMeters)
            follow != null -> niuFormatDistance(follow.remainingMeters)
            route != null && !navigationActive -> niuFormatDistance(route.totalMeters)
            else -> "--"
        }
        val iconCx = left + 25f * s
        val iconCy = top + 29f * s
        if (route != null && hasTurns && maneuver != null && !staleActive) {
            drawManeuverArrow(canvas, iconCx, iconCy, s, maneuver, palette.accentTeal)
        } else if (route != null && !staleActive && !offRoute) {
            drawNeutralRouteIcon(canvas, iconCx, iconCy, s, palette.accentTeal)
        }
        val textLeft = left + 46f * s
        val textMax = 198f * s - 46f * s - 10f * s
        val distancePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.textPrimary
            typeface = Typeface.DEFAULT_BOLD
            textSize = 19f * s
        }
        canvas.drawText(NiuDashboardRenderer.fitText(distance, distancePaint, textMax), textLeft, top + 27f * s, distancePaint)
        val instructionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.textSecondary
            textSize = 10.5f * s
        }
        canvas.drawText(
            NiuDashboardRenderer.fitText(instruction, instructionPaint, textMax),
            textLeft,
            top + 46f * s,
            instructionPaint,
        )
    }

    private fun drawManeuverArrow(canvas: Canvas, cx: Float, cy: Float, s: Float, maneuver: NiuManeuver, color: Int) {
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            style = Paint.Style.STROKE
            strokeWidth = 3.2f * s
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
        val path = Path()
        fun arrowHead(x: Float, y: Float, dx: Float, dy: Float) {
            val len = kotlin.math.sqrt(dx * dx + dy * dy).coerceAtLeast(0.001f)
            val ux = dx / len
            val uy = dy / len
            val back = 6f * s
            val wing = 5f * s
            path.moveTo(x, y)
            path.lineTo(x - ux * back - uy * wing, y - uy * back + ux * wing)
            path.moveTo(x, y)
            path.lineTo(x - ux * back + uy * wing, y - uy * back - ux * wing)
        }
        when (maneuver) {
            NiuManeuver.STRAIGHT -> {
                path.moveTo(cx, cy + 12f * s); path.lineTo(cx, cy - 12f * s)
                canvas.drawPath(path, stroke)
                arrowHead(cx, cy - 12f * s, 0f, -1f)
                canvas.drawPath(path, stroke)
            }
            NiuManeuver.LEFT -> {
                path.moveTo(cx + 3f * s, cy + 12f * s); path.lineTo(cx + 3f * s, cy - 1f * s)
                path.quadTo(cx + 3f * s, cy - 9f * s, cx - 5f * s, cy - 9f * s)
                path.lineTo(cx - 10f * s, cy - 9f * s)
                canvas.drawPath(path, stroke)
                arrowHead(cx - 10f * s, cy - 9f * s, -1f, 0f)
                canvas.drawPath(path, stroke)
            }
            NiuManeuver.RIGHT -> {
                path.moveTo(cx - 3f * s, cy + 12f * s); path.lineTo(cx - 3f * s, cy - 1f * s)
                path.quadTo(cx - 3f * s, cy - 9f * s, cx + 5f * s, cy - 9f * s)
                path.lineTo(cx + 10f * s, cy - 9f * s)
                canvas.drawPath(path, stroke)
                arrowHead(cx + 10f * s, cy - 9f * s, 1f, 0f)
                canvas.drawPath(path, stroke)
            }
            NiuManeuver.UTURN -> {
                path.moveTo(cx + 5f * s, cy + 12f * s); path.lineTo(cx + 5f * s, cy - 3f * s)
                path.quadTo(cx + 5f * s, cy - 11f * s, cx - 1f * s, cy - 11f * s)
                path.quadTo(cx - 7f * s, cy - 11f * s, cx - 7f * s, cy - 3f * s)
                path.lineTo(cx - 7f * s, cy + 5f * s)
                canvas.drawPath(path, stroke)
                arrowHead(cx - 7f * s, cy + 5f * s, 0f, 1f)
                canvas.drawPath(path, stroke)
            }
            NiuManeuver.ARRIVE -> {
                canvas.drawCircle(cx, cy + 4f * s, 5f * s, fill)
                canvas.drawCircle(cx, cy + 4f * s, 1.6f * s, fill)
            }
        }
    }

    private fun drawNeutralRouteIcon(canvas: Canvas, cx: Float, cy: Float, s: Float, color: Int) {
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            style = Paint.Style.STROKE
            strokeWidth = 3f * s
            strokeCap = Paint.Cap.ROUND
        }
        canvas.drawCircle(cx, cy, 5.5f * s, stroke)
        canvas.drawCircle(cx, cy, 2f * s, Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color })
    }

    private fun drawWarning(
        canvas: Canvas,
        w: Float,
        h: Float,
        s: Float,
        route: NiuRoute?,
        stats: NiuRideStats,
        follow: NiuRouteFollow?,
        navigationActive: Boolean,
        infoPalette: NiuNavPalette,
        warningPalette: NiuNavPalette,
        infoCardAlpha: Int,
        weatherBottomY: Float,
    ) {
        val stale = navigationActive && route != null && !stats.hasRecentFix
        val offRoute = follow?.offRoute == true
        if (!stale && !offRoute) return
        val text = if (stale) "定位过期 · 等待有效 GPS" else "已偏离路线，请返回路线"
        val bg = if (stale) warningPalette.warningBackground else warningPalette.dangerBackground
        val fg = if (stale) warningPalette.warningText else warningPalette.dangerText
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = fg
            typeface = Typeface.DEFAULT_BOLD
            textSize = 10.5f * s
        }
        val maxTextWidth = min(w * 0.38f, 220f * s)
        val shown = NiuDashboardRenderer.fitText(text, paint, maxTextWidth)
        val width = paint.measureText(shown) + 20f * s
        // The next-turn card already contains the warning on narrow displays.
        if (weatherBottomY == 0f && w - width < 304f * s) return
        val top = if (weatherBottomY > 0f) weatherBottomY + 4f * s else 12f * s
        val rect = RectF(w - 12f * s - width, top, w - 12f * s, top + 26f * s)
        drawCard(canvas, rect, 13f * s, s, infoPalette)
        // Keep warning/danger colors while matching the configurable info-box transparency.
        canvas.drawRoundRect(rect, 13f * s, 13f * s, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = bg
            alpha = infoCardAlpha
        })
        canvas.drawText(shown, rect.left + 10f * s, rect.top + 17f * s, paint)
    }

    private fun drawProgressTrack(
        canvas: Canvas,
        bottomY: Float,
        s: Float,
        route: NiuRoute?,
        follow: NiuRouteFollow?,
        palette: NiuNavPalette,
    ) {
        if (route == null) return
        val x = 44f * s
        val topY = 92f * s
        val progress = follow?.progressFraction?.coerceIn(0f, 1f) ?: 0f
        val currentY = bottomY - (bottomY - topY) * progress
        val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.textSecondary
            strokeWidth = max(2f, 4f * s)
            strokeCap = Paint.Cap.ROUND
            alpha = 120
        }
        canvas.drawLine(x, topY, x, bottomY, trackPaint)
        canvas.drawCircle(x, topY, 3.5f * s, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = palette.textSecondary })
        val donePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.accentTeal
            strokeWidth = max(2f, 4f * s)
            strokeCap = Paint.Cap.ROUND
        }
        if (currentY < bottomY) canvas.drawLine(x, bottomY, x, currentY, donePaint)
        val triangle = Path().apply {
            moveTo(x + 9f * s, currentY)
            lineTo(x + 2f * s, currentY - 4.5f * s)
            lineTo(x + 2f * s, currentY + 4.5f * s)
            close()
        }
        canvas.drawPath(triangle, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = palette.accentTeal })
    }

    private fun drawEtaPill(
        canvas: Canvas,
        hud: NiuMapHudLayout,
        bottom: Float,
        route: NiuRoute?,
        follow: NiuRouteFollow?,
        navigationActive: Boolean,
        palette: NiuNavPalette,
        nowMs: Long,
        etaAverageSpeedKmh: Double?,
        navigationEtaAnchor: NiuNavigationEtaAnchor?,
    ) {
        if (route == null) return
        val w = hud.w
        val s = hud.scale
        val anchorDisplay = if (navigationActive) {
            navigationEtaAnchor?.let { niuNavigationEtaDisplay(it, nowMs) }
        } else null
        val overviewDuration = if (!navigationActive) {
            niuEffectiveDurationSeconds(
                route = route,
                navigationActive = false,
                follow = null,
                movingAverageSpeedKmh = null,
            )
        } else null
        val useColumns = navigationActive || overviewDuration != null
        val cardHeight = 58f * s
        val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.textPrimary
            typeface = Typeface.DEFAULT_BOLD
            textSize = 13.5f * s
            textAlign = Paint.Align.CENTER
        }
        val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.textSecondary
            textSize = 8.5f * s
            textAlign = Paint.Align.CENTER
        }
        if (useColumns) {
            val arrival: String
            val minutesText: String
            val km: String
            if (navigationActive) {
                if (anchorDisplay != null) {
                    arrival = anchorDisplay.arrivalClock
                    minutesText = anchorDisplay.minutes.toString()
                    km = anchorDisplay.km
                } else {
                    // No session anchor yet (offline GPX without duration): placeholders only.
                    arrival = "--"
                    minutesText = "--"
                    val meters = follow?.remainingMeters ?: route.totalMeters
                    km = String.format(Locale.ROOT, "%.1f", meters.coerceAtLeast(0.0) / 1000.0)
                }
            } else {
                val seconds = overviewDuration!!.coerceAtLeast(0)
                arrival = niuEtaClock(nowMs, seconds)
                minutesText = ((seconds + 59) / 60).coerceAtLeast(if (seconds > 0) 1 else 0).toString()
                val meters = route.totalMeters
                km = String.format(Locale.ROOT, "%.1f", meters.coerceAtLeast(0.0) / 1000.0)
            }
            val colW = 46f * s
            val width = colW * 3f + 24f * s
            val rect = RectF(w - 12f * s - width, bottom - cardHeight, w - 12f * s, bottom)
            drawOpaquePill(canvas, rect, 16f * s, s, palette)
            val measured = maxOf(valuePaint.measureText(arrival), valuePaint.measureText(minutesText),
                valuePaint.measureText(km))
            if (measured > colW - 2f * s) valuePaint.textSize *= (colW - 2f * s) / measured
            val valueMetrics = valuePaint.fontMetrics
            val labelMetrics = labelPaint.fontMetrics
            val valueHeight = valueMetrics.descent - valueMetrics.ascent
            val labelHeight = labelMetrics.descent - labelMetrics.ascent
            val gap = 1f * s
            val contentTop = rect.centerY() - (valueHeight + gap + labelHeight) / 2f
            val cols = listOf(Triple(arrival, "预计到达", 0), Triple(minutesText, "分钟", 1), Triple(km, "公里", 2))
            cols.forEach { (value, label, index) ->
                val cx = rect.left + 12f * s + colW * index + colW / 2f
                canvas.drawText(value, cx, contentTop - valueMetrics.ascent, valuePaint)
                canvas.drawText(label, cx, contentTop + valueHeight + gap - labelMetrics.ascent, labelPaint)
            }
        } else {
            val meters = route.totalMeters
            val text = "全程 ${niuFormatDistance(meters)}"
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = palette.textPrimary
                typeface = Typeface.DEFAULT_BOLD
                textSize = 11f * s
            }
            val shown = NiuDashboardRenderer.fitText(text, paint, hud.bottomCardLimit - 24f * s)
            val width = paint.measureText(shown) + 24f * s
            val rect = RectF(w - 12f * s - width, bottom - cardHeight, w - 12f * s, bottom)
            drawOpaquePill(canvas, rect, 17f * s, s, palette)
            val baseline = rect.centerY() - (paint.ascent() + paint.descent()) / 2f
            canvas.drawText(shown, rect.left + 12f * s, baseline, paint)
        }
    }

    private fun drawOpaquePill(canvas: Canvas, rect: RectF, radius: Float, s: Float, palette: NiuNavPalette) {
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = palette.card; style = Paint.Style.FILL }
        canvas.drawRoundRect(rect, radius, radius, fill)
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.cardBorder
            style = Paint.Style.STROKE
            strokeWidth = max(1f, 1f * s)
        }
        canvas.drawRoundRect(rect, radius, radius, stroke)
    }

    private fun drawWeather(
        canvas: Canvas,
        hud: NiuMapHudLayout,
        weather: NiuWeather?,
        palette: NiuNavPalette,
    ): RectF? {
        if (weather == null) return null
        val s = hud.scale
        val temp = weather.temperature.trim()
        val desc = weather.weather.trim()
        val label = when {
            temp.isNotEmpty() -> if (temp.endsWith("°") || temp.endsWith("°C") || temp.endsWith("℃")) temp else "${temp}°C"
            desc.isNotEmpty() -> desc
            else -> return null
        }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.textPrimary
            typeface = Typeface.DEFAULT_BOLD
            textSize = 23f * s
        }
        val lower = hud.weatherBelow(72f * s + paint.measureText(label))
        val textLimit = if (lower) hud.bottomCardLimit - 72f * s else 160f * s
        if (temp.isNotBlank() && paint.measureText(label) > textLimit) {
            paint.textSize *= textLimit / paint.measureText(label)
        }
        val shown = NiuDashboardRenderer.fitText(label, paint, textLimit + 0.1f)
        val width = 72f * s + paint.measureText(shown)
        val left = if (lower) 12f * s else hud.w - 12f * s - width
        val right = left + width
        val height = 58f * s
        val top = if (lower) hud.bottomEdge(true) - height else 12f * s
        val rect = RectF(left, top, right, top + height)
        drawOpaquePill(canvas, rect, 28f * s, s, palette)
        val cx = rect.left + 28f * s
        val cy = rect.centerY()
        val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.textPrimary
            style = Paint.Style.STROKE
            strokeWidth = max(2f, 3.6f * s)
            strokeCap = Paint.Cap.ROUND
        }
        val rainy = desc.contains("雨") || desc.contains("雪") || desc.contains("雷")
        val cloudy = desc.contains("云") || desc.contains("阴") || desc.contains("雾") || desc.contains("霾")
        if (rainy) {
            canvas.drawLine(cx - 8f * s, cy + 2f * s, cx - 6f * s, cy + 8f * s, iconPaint)
            canvas.drawLine(cx, cy + 2f * s, cx + 2f * s, cy + 8f * s, iconPaint)
            canvas.drawLine(cx + 8f * s, cy + 2f * s, cx + 10f * s, cy + 8f * s, iconPaint)
            canvas.drawCircle(cx, cy - 4f * s, 8f * s, iconPaint)
        } else if (cloudy) {
            canvas.drawCircle(cx - 4f * s, cy, 6f * s, iconPaint)
            canvas.drawCircle(cx + 4f * s, cy + 1f * s, 7f * s, iconPaint)
            canvas.drawLine(cx - 10f * s, cy + 7f * s, cx + 10f * s, cy + 7f * s, iconPaint)
        } else {
            canvas.drawCircle(cx, cy, 6f * s, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = palette.textPrimary })
            for (i in 0 until 8) {
                val angle = Math.toRadians(i * 45.0)
                val dx = kotlin.math.cos(angle).toFloat()
                val dy = kotlin.math.sin(angle).toFloat()
                canvas.drawLine(cx + dx * 9f * s, cy + dy * 9f * s, cx + dx * 12f * s, cy + dy * 12f * s, iconPaint)
            }
        }
        val baseline = rect.centerY() - (paint.ascent() + paint.descent()) / 2f
        canvas.drawText(shown, rect.left + 48f * s, baseline, paint)
        return rect
    }

    private fun drawAttribution(
        canvas: Canvas,
        w: Float,
        h: Float,
        s: Float,
        route: NiuRoute?,
        etaReserve: Float,
        palette: NiuNavPalette,
        basemapDrawn: Boolean,
        lowerWeather: Boolean,
    ) {
        val text = attributionText(route, basemapDrawn)
        if (text.isNotBlank()) {
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = palette.textSecondary
                textSize = 8.5f * s
            }
            val left = (if (lowerWeather) 12f else 56f) * s
            val reserve = if (lowerWeather) 0f else etaReserve
            val maxWidth = (w - reserve - 8f * s - left).coerceAtLeast(32f * s)
            val y = h - (if (lowerWeather) 10f else 36f) * s
            canvas.drawText(NiuDashboardRenderer.fitText(text, paint, maxWidth), left, y, paint)
        }
    }
}
