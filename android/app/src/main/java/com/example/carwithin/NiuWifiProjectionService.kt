package com.example.carwithin

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.view.WindowManager
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

/**
 * One MediaProjection consent -> one foreground mediaProjection service -> one virtual display.
 * Frames are held only in memory for the independent H.264 sender; nothing is recorded or stored.
 */
class NiuWifiProjectionService : Service() {
    companion object {
        private const val CHANNEL = "niu_wifi_projection"
        private const val NOTIFICATION_ID = 8704
        private const val ACTION_STOP = "com.example.carwithin.NIU_WIFI_PROJECTION_STOP"
        private val active = AtomicBoolean(false)
        private val lock = Any()
        private var latestTime = 0L
        private var latestBitmap: Bitmap? = null
        private var activeToken = 0L
        private var nextToken = 0L

        fun isActive(): Boolean = active.get()

        /** Returns the current service session token, or 0 when no projection is active. */
        fun activeToken(): Long = synchronized(lock) { if (active.get()) activeToken else 0L }

        fun isTokenActive(token: Long): Boolean = token != 0L && active.get() && synchronized(lock) { activeToken == token }

        fun start(context: Context, consent: Intent, targetWidth: Int, targetHeight: Int): Boolean {
            return runCatching {
                context.startForegroundService(
                    Intent(context, NiuWifiProjectionService::class.java)
                        .putExtra("consent", consent)
                        .putExtra("target_width", targetWidth)
                        .putExtra("target_height", targetHeight),
                )
                true
            }.getOrDefault(false)
        }

        fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, NiuWifiProjectionService::class.java)) }
        }

        /** Draws the newest frame for this projection token under the swap/recycle lock. */
        fun withLatestFrame(token: Long, block: (Long, Bitmap) -> Unit): Boolean = synchronized(lock) {
            val bitmap = latestBitmap
            if (token == 0L || activeToken != token || bitmap == null || bitmap.isRecycled) false
            else {
                block(latestTime, bitmap)
                true
            }
        }

        private fun publishFrame(token: Long, time: Long, bitmap: Bitmap) {
            synchronized(lock) {
                if (!active.get() || activeToken != token) {
                    if (!bitmap.isRecycled) bitmap.recycle()
                    return
                }
                val old = latestBitmap
                latestBitmap = bitmap
                latestTime = time
                if (old != null && old !== bitmap && !old.isRecycled) old.recycle()
            }
        }

        private fun clearFrames(token: Long) {
            synchronized(lock) {
                if (token != 0L && activeToken != token) return
                latestBitmap?.let { if (!it.isRecycled) it.recycle() }
                latestBitmap = null
                latestTime = 0L
                activeToken = 0L
            }
        }

        private fun endSession(token: Long) {
            active.set(false)
            clearFrames(token)
        }
    }

    private var serviceToken = 0L
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var projection: MediaProjection? = null
    private var worker: HandlerThread? = null
    private var callback: MediaProjection.Callback? = null
    private var displayListener: DisplayManager.DisplayListener? = null
    private var targetWidth = 800
    private var targetHeight = 480
    private var captureWidth = 0
    private var captureHeight = 0
    private var lastPublished = 0L

    private val callbackHandler = Handler(Looper.getMainLooper())

    override fun onBind(intent: Intent?) = null

    @Suppress("DEPRECATION")
    private fun consentExtra(intent: Intent): Intent? =
        if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra("consent", Intent::class.java)
        else intent.getParcelableExtra("consent")

    private fun screenBounds(): Rect {
        val wm = getSystemService(WindowManager::class.java)
        if (Build.VERSION.SDK_INT >= 30 && wm != null) {
            val bounds = wm.maximumWindowMetrics.bounds
            if (bounds.width() > 0 && bounds.height() > 0) return bounds
        }
        val metrics = resources.displayMetrics
        return Rect(0, 0, metrics.widthPixels, metrics.heightPixels)
    }

    private fun captureSize(bounds: Rect): Pair<Int, Int> {
        val longSide = maxOf(bounds.width(), bounds.height()).coerceAtLeast(1)
        val scale = minOf(1f, 1280f / longSide)
        val w = (bounds.width() * scale).toInt().let { if (it % 2 == 0) it else it + 1 }.coerceAtLeast(2)
        val h = (bounds.height() * scale).toInt().let { if (it % 2 == 0) it else it + 1 }.coerceAtLeast(2)
        return w to h
    }

    @Suppress("DEPRECATION")
    private fun createReader(token: Long, w: Int, h: Int): ImageReader {
        val input = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
        input.setOnImageAvailableListener({ source ->
            try {
                source.acquireLatestImage()?.use { image ->
                    val now = SystemClock.elapsedRealtime()
                    if (!isTokenActive(token) || now - lastPublished < 33L) return@use
                    lastPublished = now
                    val plane = image.planes[0]
                    if (plane.pixelStride != 4 || plane.rowStride < w * 4) return@use
                    val buffer = plane.buffer
                    val packed = ByteBuffer.allocate(w * h * 4)
                    for (row in 0 until h) {
                        buffer.limit(row * plane.rowStride + w * 4)
                        buffer.position(row * plane.rowStride)
                        packed.put(buffer)
                    }
                    packed.flip()
                    val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                    bitmap.copyPixelsFromBuffer(packed)
                    publishFrame(token, now, bitmap)
                }
            } catch (_: Exception) {
                if (isTokenActive(token)) stopSelf()
            }
        }, Handler(requireNotNull(worker).looper))
        return input
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            endSession(serviceToken)
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (display != null || active.get()) {
            // Reject a duplicate consent request without tearing down the live projection.
            return START_NOT_STICKY
        }
        targetWidth = intent.getIntExtra("target_width", 800).coerceIn(2, 4096)
        targetHeight = intent.getIntExtra("target_height", 480).coerceIn(2, 4096)
        try {
            val consent = consentExtra(intent) ?: throw IllegalArgumentException("缺少录屏授权结果")
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel(CHANNEL, "小牛手机整屏发送", NotificationManager.IMPORTANCE_LOW))
            val stop = PendingIntent.getService(
                this, 1,
                Intent(this, javaClass).setAction(ACTION_STOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val open = PendingIntent.getActivity(
                this, 0,
                Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val notification: Notification = Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_menu_camera)
                .setContentTitle("正在向小牛仪表发送手机整屏")
                .setContentText("仅内存编码发送，不录音、不保存画面；点击停止")
                .setContentIntent(open)
                .addAction(Notification.Action.Builder(null, "停止", stop).build())
                .setOngoing(true)
                .build()
            val token = synchronized(lock) {
                nextToken++
                activeToken = nextToken
                nextToken
            }
            serviceToken = token
            lastPublished = 0L
            active.set(true)
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
            } else startForeground(NOTIFICATION_ID, notification)

            val mp = requireNotNull(
                getSystemService(MediaProjectionManager::class.java).getMediaProjection(Activity.RESULT_OK, consent)
            )
            projection = mp
            val cb = object : MediaProjection.Callback() {
                override fun onStop() {
                    endSession(token)
                    stopSelf()
                }
            }
            callback = cb
            // Android 14+: register callback before creating the virtual display.
            mp.registerCallback(cb, callbackHandler)

            val source = captureSize(screenBounds())
            captureWidth = source.first
            captureHeight = source.second
            val thread = HandlerThread("NiuWifiProjection").also { worker = it; it.start() }
            val imageReader = createReader(token, captureWidth, captureHeight)
            reader = imageReader
            val bounds = screenBounds()
            display = requireNotNull(
                mp.createVirtualDisplay(
                    "NIU Wifi screen",
                    captureWidth, captureHeight,
                    resources.displayMetrics.densityDpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    imageReader.surface,
                    null,
                    Handler(thread.looper),
                )
            )
            val dm = getSystemService(DisplayManager::class.java)
            val listener = object : DisplayManager.DisplayListener {
                override fun onDisplayAdded(displayId: Int) {}
                override fun onDisplayRemoved(displayId: Int) {}
                override fun onDisplayChanged(displayId: Int) {
                    if (displayId == android.view.Display.DEFAULT_DISPLAY) callbackHandler.post { resizeForRotation() }
                }
            }
            displayListener = listener
            dm?.registerDisplayListener(listener, callbackHandler)
        } catch (_: Exception) {
            stopSelf()
        }
        return START_NOT_STICKY
    }

    /** Keeps the same VirtualDisplay and MediaProjection; swaps only the surface after rotation. */
    private fun resizeForRotation() {
        val currentDisplay = display ?: return
        val oldReader = reader ?: return
        val thread = worker ?: return
        try {
            val size = captureSize(screenBounds())
            if (size.first == captureWidth && size.second == captureHeight) return
            val nextReader = createReader(serviceToken, size.first, size.second)
            currentDisplay.resize(size.first, size.second, resources.displayMetrics.densityDpi)
            currentDisplay.surface = nextReader.surface
            reader = nextReader
            captureWidth = size.first
            captureHeight = size.second
            oldReader.close()
        } catch (_: Exception) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        endSession(serviceToken)
        display?.release()
        display = null
        reader?.close()
        reader = null
        worker?.quitSafely()
        worker = null
        displayListener?.let { listener ->
            runCatching { getSystemService(DisplayManager::class.java)?.unregisterDisplayListener(listener) }
        }
        displayListener = null
        callback?.let { cb -> runCatching { projection?.unregisterCallback(cb) } }
        callback = null
        runCatching { projection?.stop() }
        projection = null
        clearFrames(serviceToken)
        serviceToken = 0L
        super.onDestroy()
    }
}
