package io.github.ensarhamzic.breeze.playback

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities

/**
 * Calls [returned] when the phone gets a network after having none, or changes to another one, and
 * [confirmed] when Android finds that the internet can be reached over it, also again after a pause.
 *
 * [current] and [validated] say how it is now, which Android reports first and which does not count.
 */
class NetworkReturns(
    private var current: Network?,
    private var validated: Boolean,
    private val returned: () -> Unit,
    private val confirmed: () -> Unit,
) : ConnectivityManager.NetworkCallback() {

    override fun onAvailable(network: Network) {
        if (network == current) return
        current = network
        validated = false
        returned()
    }

    override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
        if (network != current) return
        val now = networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        val changed = now != validated
        validated = now
        if (now && changed) confirmed()
    }

    override fun onLost(network: Network) {
        if (network != current) return
        current = null
        validated = false
    }
}

/** Tells [player] about the network for as long as the callback, which is returned, is registered. */
fun ConnectivityManager.watchFor(player: PlayerController): ConnectivityManager.NetworkCallback {
    val network = activeNetwork
    val validated = getNetworkCapabilities(network)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
    return NetworkReturns(network, validated, player::networkReturned, player::networkConfirmed)
        .also(::registerDefaultNetworkCallback)
}
