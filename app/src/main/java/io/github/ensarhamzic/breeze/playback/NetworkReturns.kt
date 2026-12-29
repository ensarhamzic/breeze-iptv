package io.github.ensarhamzic.breeze.playback

import android.net.ConnectivityManager
import android.net.Network

/**
 * Calls [returned] when the phone gets a network after having none, or changes to another one. [current]
 * is the one it has now, which Android reports first and which does not count.
 */
class NetworkReturns(private var current: Network?, private val returned: () -> Unit) :
    ConnectivityManager.NetworkCallback() {

    override fun onAvailable(network: Network) {
        if (network == current) return
        current = network
        returned()
    }

    override fun onLost(network: Network) {
        if (network == current) current = null
    }
}
