// SPDX-License-Identifier: GPL-3.0-only
// Onionz Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.onionzpro

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper

class NetworkGuard(private val context: Context) {
    enum class Hold { NONE, OFFLINE, WIFI, VPN }
    private val connections = context.getSystemService(ConnectivityManager::class.java)
    private val prefs = context.getSharedPreferences("interface", Context.MODE_PRIVATE)
    private val main = Handler(Looper.getMainLooper())
    private val observers = linkedSetOf<() -> Unit>()
    @Volatile private var allowWithoutVpn = false
    // Network events jump the main-thread queue so a VPN drop pauses Tor before other queued work runs.
    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) { urgent() }
        override fun onLost(network: Network) { urgent() }
        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) { urgent() }
        override fun onLinkPropertiesChanged(network: Network, properties: android.net.LinkProperties) { urgent() }
    }

    // A separate watch on the VPN itself reports its loss directly, not only as a later default-network switch.
    private val vpnCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onLost(network: Network) { urgent() }
        override fun onUnavailable() { urgent() }
    }

    init {
        runCatching { connections.registerDefaultNetworkCallback(callback) }
        runCatching {
            connections.registerNetworkCallback(android.net.NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_VPN)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build(), vpnCallback)
        }
    }

    private fun urgent() {
        if (Looper.myLooper() == Looper.getMainLooper()) changed() else main.postAtFrontOfQueue(::changed)
    }

    fun hold(): Hold {
        val network = connections.activeNetwork ?: return Hold.OFFLINE
        val capabilities = connections.getNetworkCapabilities(network) ?: return Hold.OFFLINE
        val vpn = capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
        if (prefs.getBoolean("wifiOnly", false) && !capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
            return Hold.WIFI
        }
        if (prefs.getBoolean("vpnLock", false) &&
            (!vpn || connections.getLinkProperties(network)?.interfaceName.isNullOrBlank())) return Hold.VPN
        val mode = prefs.getString("vpnGuard", "notice")
        if (mode == "strict" && !vpn) return Hold.VPN
        if (mode != "off" && prefs.getBoolean("vpnPauseOnDrop", true) &&
            prefs.getBoolean("vpnSeen", false) && !allowWithoutVpn && !vpn) return Hold.VPN
        return Hold.NONE
    }

    fun allowNetwork(): Boolean = hold() == Hold.NONE

    fun showVpnNotice(): Boolean = prefs.getString("vpnGuard", "notice") == "notice" &&
        !prefs.getBoolean("vpnNoticeHidden", false) && !allowWithoutVpn && !vpnActive() && hold() == Hold.NONE

    fun vpnActive(): Boolean = connections.activeNetwork?.let {
        connections.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
    } == true

    fun mayCarryOn(): Boolean = hold() == Hold.VPN && prefs.getString("vpnGuard", "notice") == "notice" &&
        !prefs.getBoolean("vpnLock", false)

    fun carryOn() {
        if (mayCarryOn()) allowWithoutVpn = true
        changed()
    }

    fun changed() {
        if (vpnActive()) {
            allowWithoutVpn = false
            if (prefs.getString("vpnGuard", "notice") != "off" && !prefs.getBoolean("vpnSeen", false)) {
                prefs.edit().putBoolean("vpnSeen", true).apply()
            }
        }
        // Pause Tor directly as well, so a background crawl with no screen open stops at once.
        uk.jj.onionzpro.engine.BrowserEngine.existing()?.networkChanged()
        observers.toList().forEach { it() }
    }

    fun observe(observer: () -> Unit) { observers.add(observer) }
    fun remove(observer: () -> Unit) { observers.remove(observer) }
}
