package app.atomic

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Handler
import android.os.Looper

// Atomic — cover-art gate, Android half (alpha.56).
//
// The decision is the pure coverArtGateState() in CoverArt.kt;
// this file only resolves the facts from ConnectivityManager.
// Two fixes over Poing's exact gate (audit §3 #4):
// - VPN-aware: VPN over Wi-Fi counts as Wi-Fi. The active network
//   is the VPN transport when a VPN is up, so the reader inspects
//   the underlying networks of a VPN transport for Wi-Fi.
// - Validated: a network that has not validated (captive portal)
//   never opens the gate, so it cannot burn the index budget
//   failing.
// Not in the pure JVM runner (android.net) — CI-gated.
// SPDX-License-Identifier: GPL-3.0-or-later

/** The resolved network facts, plus whether the open gate is on mobile data (for the label). */
data class GateReading(val gate: CoverArtGate, val onMobileData: Boolean)

/** Reads the gate from the platform. Never throws: any failure to read is NO_NETWORK. */
fun readCoverArtGate(context: Context, allowMobileData: Boolean): GateReading {
    return try {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return GateReading(CoverArtGate.NO_NETWORK, false)
        val network = manager.activeNetwork ?: return GateReading(CoverArtGate.NO_NETWORK, false)
        val caps = manager.getNetworkCapabilities(network)
            ?: return GateReading(CoverArtGate.NO_NETWORK, false)
        // VPN over Wi-Fi counts as Wi-Fi: the active network is
        // the VPN transport, so look underneath it.
        val isWifi = when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> true
            caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ->
                // There is NO public getUnderlyingNetworks() — it
                // is a hidden system API, absent from the API 36
                // SDK stubs (verified with javap: only
                // getAllNetworks / getNetworkCapabilities exist),
                // so the reader inspects the other
                // currently-available networks instead. The Wi-Fi
                // network a VPN rides stays connected and listed
                // in allNetworks; a remembered-but-disconnected
                // Wi-Fi never appears here. The candidate must be
                // validated too, so captive-portal Wi-Fi under a
                // VPN that actually rides cellular is never
                // claimed as Wi-Fi.
                manager.allNetworks.any { other ->
                    other != network && manager.getNetworkCapabilities(other)?.let { otherCaps ->
                        otherCaps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                            otherCaps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                    } == true
                }
            else -> false
        }
        val isMetered = !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        val isValidated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        val onMobileData = !isWifi &&
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
        val gate = coverArtGateState(
            hasNetwork = true,
            isWifi = isWifi,
            isMetered = isMetered,
            isValidated = isValidated,
            allowMobileData = allowMobileData,
        )
        GateReading(gate, onMobileData)
    } catch (_: Exception) {
        GateReading(CoverArtGate.NO_NETWORK, false)
    }
}

/**
 * Calls [onChanged] when the cover-art gate CHANGES — open→closed
 * included. Debounced (3 s: a burst of network events collapses
 * to one gate check) and transition-only (a flap that leaves the
 * gate where it was is not a retry). Start/stop are the caller's
 * lifecycle; stop cancels a pending debounced check and tolerates
 * an already-unregistered callback.
 */
class CoverConnectivityWatcher(
    context: Context,
    private val gateState: () -> CoverArtGate,
    private val onChanged: () -> Unit,
) {
    private val manager =
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private var lastGate: CoverArtGate? = null
    private val check = Runnable {
        val gate = runCatching { gateState() }.getOrDefault(CoverArtGate.NO_NETWORK)
        if (gate != lastGate) onChanged()
        lastGate = gate
    }
    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            scheduleCheck()
        }

        override fun onLost(network: Network) {
            scheduleCheck()
        }

        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            scheduleCheck()
        }
    }

    private fun scheduleCheck() {
        mainHandler.removeCallbacks(check)
        mainHandler.postDelayed(check, DEBOUNCE_MS)
    }

    fun start() {
        lastGate = runCatching { gateState() }.getOrDefault(CoverArtGate.NO_NETWORK)
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        manager?.registerNetworkCallback(request, callback)
    }

    fun stop() {
        mainHandler.removeCallbacks(check)
        manager?.let { runCatching { it.unregisterNetworkCallback(callback) } }
    }

    companion object {
        /** Network events within one burst collapse to one gate check. */
        const val DEBOUNCE_MS: Long = 3_000L
    }
}
