package com.example.carwithin

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock

/** One foreground subscription for the currently active map output. Never requests permissions. */
internal object NiuMapSpeed {
    private val main = Handler(Looper.getMainLooper())
    private var owner: Any? = null
    private var app: Context? = null
    private var service: LocationManager? = null
    private var visible = false
    private var listener: LocationListener? = null
    @Volatile private var sample: Pair<Long, Double>? = null

    fun start(context: Context, session: Any) {
        main.post {
            unsubscribe()
            owner = session
            app = context.applicationContext
            service = context.getSystemService(LocationManager::class.java)
            refresh()
        }
    }

    fun stop(session: Any) {
        main.post {
            if (owner === session) {
                unsubscribe()
                owner = null
                service = null
                app = null
            }
        }
    }

    fun foreground(active: Boolean) {
        visible = active
        refresh()
    }

    private fun unsubscribe() {
        listener?.let { old -> runCatching { service?.removeUpdates(old) } }
        listener = null
        sample = null
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun refresh() {
        unsubscribe()
        val manager = service ?: return
        if (!visible || owner == null) return
        if (app?.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) return
        val next = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                if (listener !== this) return
                sample = if (location.hasSpeed()) location.elapsedRealtimeNanos to location.speed * 3.6 else null
            }
            override fun onProviderDisabled(provider: String) { if (listener === this) sample = null }
            override fun onProviderEnabled(provider: String) {}
            @Deprecated("Legacy callback")
            override fun onStatusChanged(provider: String?, status: Int, extras: android.os.Bundle?) {}
        }
        listener = next
        runCatching {
            manager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, next, Looper.getMainLooper())
        }.onFailure { unsubscribe() }
    }

    fun intervalNanos(): Long {
        val speed = sample?.takeIf { SystemClock.elapsedRealtimeNanos() - it.first in 0..5_000_000_000L }?.second
        return niuMapIntervalMs(speed) * 1_000_000L
    }
}
