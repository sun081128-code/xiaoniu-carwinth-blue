package com.example.carwithin

import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Handler
import android.os.SystemClock
import java.net.Inet4Address
import java.util.ArrayDeque

/** Experimental DNS-SD hints. A service record is not proof of vehicle identity. */
internal val niuDiscoveryTypes = listOf("_niu._tcp", "_niu-link._tcp", "_niu-go._tcp")

// Auto-selection needs agreement between a fresh vehicle status and the unique
// service on the chosen link. Neither observation alone proves TCP readiness.
internal fun niuAgreedDashboard(ip: NiuIpv4?, services: Set<NiuIpv4>): Boolean =
    ip != null && services.singleOrNull() == ip

internal fun niuDiscoveryInterface(
    mode: NiuConnectionMode, ip: NiuIpv4, links: List<NiuSubnetInterface>,
): NiuSubnetInterface? {
    if (mode != NiuConnectionMode.PHONE_HOTSPOT && mode != NiuConnectionMode.CONFIGURED_NETWORK) return null
    if ((ip.value ushr 24) !in 1..223 || links.any { it.local == ip }) return null
    val link = (niuChooseSubnetInterface(links, ip) as? NiuSubnetChoice.Selected)?.candidate ?: return null
    if (link.prefixLength !in 8..30 || ip.value and (-1 ushr link.prefixLength) == 0) return null
    return link
}

/** A status observation never grants navigation or implies the TCP server is ready. */
internal class NiuProjectionHint {
    private var received = 0L
    private var ip: NiuIpv4? = null
    private var serverReady = false
    private var state = NiuVehicleHotspotState.UNKNOWN

    fun observe(bytes: ByteArray, now: Long) {
        val field = niuStatusField(bytes) ?: return
        state = NiuVehicleHotspotState.UNKNOWN
        val snapshot = (niuDecodeProjectionStatus(field) { state = it } as? NiuProjectionStatusDecode.Decoded)?.snapshot
        ip = snapshot?.takeIf { it.hotspotState == NiuVehicleHotspotState.CONNECTED }?.serverAddress
        serverReady = snapshot?.reportsTcpReady == true
        received = now
    }

    fun progress(now: Long) = if (now - received in 0L..15_000L) state else NiuVehicleHotspotState.UNKNOWN

    fun ready(now: Long): Boolean = serverReady && current(now) != null

    fun current(now: Long): NiuIpv4? = ip?.takeIf { now - received in 0L..15_000L }
}

internal object NiuAuthorizedAddressFeed {
    private var owner: NiuKqiAuthorizedSdkSession? = null
    private var hint = NiuProjectionHint()

    @Synchronized fun bind(session: NiuKqiAuthorizedSdkSession) {
        if (owner === session || !session.isAuthorized()) return
        owner = session
        hint = NiuProjectionHint()
    }

    @Synchronized fun clear(session: NiuKqiAuthorizedSdkSession) {
        if (owner !== session) return
        owner = null
        hint = NiuProjectionHint()
    }

    @Synchronized fun observe(context: NiuLiveConnectionContext, bytes: ByteArray) {
        val active = owner ?: return
        if (active.context.sameAs(context) && active.isAuthorized()) {
            hint.observe(bytes, SystemClock.elapsedRealtime())
        }
    }

    @Synchronized fun activeOwner() = owner?.takeIf { it.isAuthorized() }

    @Synchronized fun ready(session: NiuKqiAuthorizedSdkSession, ip: NiuIpv4): Boolean {
        val now = SystemClock.elapsedRealtime()
        return activeOwner() === session && hint.current(now) == ip && hint.ready(now)
    }

    @Synchronized fun progress() = if (activeOwner() != null) hint.progress(SystemClock.elapsedRealtime())
        else NiuVehicleHotspotState.UNKNOWN

    @Synchronized fun current(): Pair<NiuKqiAuthorizedSdkSession, NiuIpv4>? {
        val active = owner?.takeIf { it.isAuthorized() } ?: return null
        return active to (hint.current(SystemClock.elapsedRealtime()) ?: return null)
    }
}

/** One bounded browse. Resolve sequentially on legacy NSD; never dial arbitrary LAN peers. */
@Suppress("DEPRECATION")
internal class NiuDashboardDiscovery(private val nsd: NsdManager, private val main: Handler) {
    private val listeners = mutableListOf<NsdManager.DiscoveryListener>()
    private val queue = ArrayDeque<Pair<String, NsdServiceInfo>>()
    private val announced = mutableMapOf<String, NsdServiceInfo>()
    private val results = mutableMapOf<String, NiuIpv4>()
    private var resolving = false
    private var closed = false
    private var timeout: Runnable? = null

    fun start(waitForNetwork: () -> Boolean, done: (Set<NiuIpv4>) -> Unit) {
        for (type in niuDiscoveryTypes) {
            val listener = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(t: String) = Unit
                override fun onDiscoveryStopped(t: String) = Unit
                override fun onStartDiscoveryFailed(t: String, code: Int) = Unit
                override fun onStopDiscoveryFailed(t: String, code: Int) = Unit
                override fun onServiceFound(service: NsdServiceInfo) {
                    main.post {
                        val key = type + "/" + service.serviceName
                        if (closed || announced.size >= 24 || queue.size >= 24 || key in announced) return@post
                        announced[key] = service
                        queue.addLast(key to service)
                        next()
                    }
                }
                override fun onServiceLost(service: NsdServiceInfo) {
                    main.post {
                        val key = type + "/" + service.serviceName
                        announced.remove(key)
                        results.remove(key)
                    }
                }
            }
            runCatching { nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, listener) }
                .onSuccess { listeners += listener }
        }
        val deadline = SystemClock.elapsedRealtime() + 12_000L
        val finish = object : Runnable {
            override fun run() {
                if (closed) return
                if (SystemClock.elapsedRealtime() < deadline && waitForNetwork()) {
                    main.postDelayed(this, 500L)
                    return
                }
                val addresses = results.values.toSet()
                stop()
                done(addresses)
            }
        }
        timeout = finish
        main.postDelayed(finish, 4500L)
    }

    private fun next() {
        if (closed || resolving) return
        val (key, service) = queue.pollFirst() ?: return
        resolving = true
        fun resolved(info: NsdServiceInfo?) {
            main.post {
                if (closed) return@post
                if (announced[key] === service && info != null && info.port == 11119) {
                    val host = info.host as? Inet4Address
                    if (host != null) results[key] = NiuIpv4.of(host)
                }
                resolving = false
                next()
            }
        }
        runCatching {
            nsd.resolveService(service, object : NsdManager.ResolveListener {
                override fun onResolveFailed(s: NsdServiceInfo, code: Int) = resolved(null)
                override fun onServiceResolved(s: NsdServiceInfo) = resolved(s)
            })
        }.onFailure { resolved(null) }
    }

    fun stop() {
        closed = true
        timeout?.let { main.removeCallbacks(it) }
        listeners.forEach { runCatching { nsd.stopServiceDiscovery(it) } }
        listeners.clear()
        queue.clear()
        announced.clear()
        results.clear()
    }
}
