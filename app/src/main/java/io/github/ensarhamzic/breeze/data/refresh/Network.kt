package io.github.ensarhamzic.breeze.data.refresh

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities

/**
 * Whether there is a network to ask a server over. It need not be validated as reaching the
 * internet, because the server can be on the local network.
 */
fun isOnline(context: Context): Boolean {
    val manager = context.getSystemService(ConnectivityManager::class.java)
    val network = manager.getNetworkCapabilities(manager.activeNetwork) ?: return false
    return network.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
}
