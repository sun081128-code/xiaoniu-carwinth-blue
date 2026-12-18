package com.example.carwithin

import java.util.Locale
import kotlin.math.abs

/**
 * Rotation-only magic-wheel handling for the mirrored NIU video.
 *
 * An authorized adapter decodes DB_PNG_V3/V4 and supplies the already-decoded
 * `db_app_cmd` integer. This file never parses raw notification offsets, never guesses a
 * packet layout and never injects system gestures. Only the two documented rotation
 * commands are accepted; press/hold and every other value are ignored.
 */
internal enum class NiuWheelDirection(val dbAppCmd: Int, val label: String) {
    ZOOM_OUT(1, "缩小"),
    ZOOM_IN(2, "放大"),
    ;

    companion object {
        fun fromDbAppCmd(raw: Int): NiuWheelDirection? =
            entries.firstOrNull { it.dbAppCmd == raw }
    }
}

internal enum class NiuWheelSource {
    AUTHORIZED,
    LOCAL_TEST,
}

internal enum class NiuWheelOutcome {
    APPLIED,
    IGNORED_COMMAND,
    DISABLED,
    NOT_BOUND,
    NOT_READY,
}

internal data class NiuWheelResult(
    val outcome: NiuWheelOutcome,
    val direction: NiuWheelDirection? = null,
    val scale: Float = 1f,
    val changed: Boolean = false,
    val message: String = "",
)

/** Bounded center zoom applied only to the outgoing NIU mirror frames. */
internal class NiuWheelZoomState(
    val enabled: Boolean = false,
    private val inverted: Boolean = false,
    private val maxScale: Float = 2f,
    private val step: Float = 0.25f,
) {
    var scale: Float = 1f
        private set

    val atFullImage: Boolean get() = scale <= 1.0001f

    fun reset() {
        scale = 1f
    }

    /** Returns true only when the visible scale actually changed. */
    fun apply(direction: NiuWheelDirection): Boolean {
        if (!enabled) return false
        val zoomIn = if (inverted) direction == NiuWheelDirection.ZOOM_OUT
        else direction == NiuWheelDirection.ZOOM_IN
        val raw = if (zoomIn) scale + step else scale - step
        val next = raw.coerceIn(1f, maxScale)
        val changed = abs(next - scale) > 0.0001f
        scale = next
        return changed
    }

    fun scaleLabel(): String = String.format(Locale.ROOT, "%.2f×", scale)
}

/** Supplied by an authorized in-process adapter; there is no default implementation. */
internal interface NiuAuthorizedWheelSession {
    fun isReady(): Boolean
    fun stop()
}

/** Sink installed by the projection service so an adapter can deliver typed events. */
internal interface NiuWheelCommandSink {
    fun bindSession(session: NiuAuthorizedWheelSession)
    fun unbindSession()
    fun submit(rawDbAppCmd: Int): NiuWheelResult
}

/**
 * Typed event gate. A local test may exercise a direction without a vehicle session; an
 * authorized event requires both a bound session and a ready session. The two rejection
 * outcomes stay distinct so the UI can say "no bound business session" instead of
 * pretending the wheel rotated.
 */
internal class NiuWheelIntegration(
    private val zoom: NiuWheelZoomState,
    private val onChanged: () -> Unit = {},
) : NiuWheelCommandSink {
    private var session: NiuAuthorizedWheelSession? = null

    var acceptedEvents: Int = 0
        private set
    var ignoredCommands: Int = 0
        private set
    var unboundEvents: Int = 0
        private set
    var notReadyEvents: Int = 0
        private set
    var disabledEvents: Int = 0
        private set

    val bound: Boolean get() = session != null
    val enabled: Boolean get() = zoom.enabled
    val scale: Float get() = zoom.scale

    override fun bindSession(session: NiuAuthorizedWheelSession) {
        this.session = session
    }

    override fun unbindSession() {
        session = null
    }

    override fun submit(rawDbAppCmd: Int): NiuWheelResult =
        submit(rawDbAppCmd, NiuWheelSource.AUTHORIZED)

    fun submit(rawDbAppCmd: Int, source: NiuWheelSource): NiuWheelResult {
        val direction = NiuWheelDirection.fromDbAppCmd(rawDbAppCmd)
        if (direction == null) {
            ignoredCommands++
            return NiuWheelResult(
                NiuWheelOutcome.IGNORED_COMMAND,
                scale = scale,
                message = "已忽略非旋转指令（$rawDbAppCmd）",
            )
        }
        if (!zoom.enabled) {
            disabledEvents++
            return NiuWheelResult(
                NiuWheelOutcome.DISABLED,
                direction = direction,
                scale = scale,
                message = "魔术轮未启用，未旋转",
            )
        }
        if (source == NiuWheelSource.AUTHORIZED) {
            val active = session
            if (active == null) {
                unboundEvents++
                return NiuWheelResult(
                    NiuWheelOutcome.NOT_BOUND,
                    direction = direction,
                    scale = scale,
                    message = "未绑定车辆业务会话，未旋转",
                )
            }
            val ready = runCatching { active.isReady() }.getOrDefault(false)
            if (!ready) {
                notReadyEvents++
                return NiuWheelResult(
                    NiuWheelOutcome.NOT_READY,
                    direction = direction,
                    scale = scale,
                    message = "车辆业务会话未就绪，未旋转",
                )
            }
        }
        val changed = zoom.apply(direction)
        acceptedEvents++
        if (changed) onChanged()
        val prefix = if (source == NiuWheelSource.LOCAL_TEST) "本地测试" else "魔术轮"
        val suffix = if (changed) "" else "（已到边界）"
        return NiuWheelResult(
            NiuWheelOutcome.APPLIED,
            direction = direction,
            scale = scale,
            changed = changed,
            message = "$prefix：${direction.label} → ${zoom.scaleLabel()}$suffix",
        )
    }

    /** Stops the injected session, clears binding and returns the outbound image to 1×. */
    fun stop() {
        session?.let { runCatching { it.stop() } }
        session = null
        zoom.reset()
        onChanged()
    }
}

/** Snapshot exposed to the Compose layer; no packet or vehicle state is included. */
internal data class NiuWheelStatus(
    val active: Boolean = false,
    val enabled: Boolean = false,
    val scale: Float = 1f,
    val message: String = "魔术轮未启动（需先启动小牛投屏）",
) {
    val scaleLabel: String get() = String.format(Locale.ROOT, "%.2f×", scale)
}
