package io.github.ensarhamzic.breeze.playback

import android.net.Network
import android.net.NetworkCapabilities
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.shadows.ShadowNetworkCapabilities

@RunWith(RobolectricTestRunner::class)
class NetworkReturnsTest {
    private var returned = 0
    private var confirmed = 0
    private val wifi: Network = ShadowNetwork.newInstance(1)
    private val mobile: Network = ShadowNetwork.newInstance(2)

    @Test fun the_network_that_was_there_at_the_start_does_not_count() {
        val callback = callback(wifi)
        callback.onAvailable(wifi)
        assertEquals(0, returned)
    }

    @Test fun a_return_and_a_change_count() {
        val callback = callback(wifi)
        callback.onAvailable(wifi)
        callback.onAvailable(mobile)
        assertEquals(1, returned)
        callback.onLost(mobile)
        callback.onAvailable(mobile)
        assertEquals(2, returned)
    }

    @Test fun starting_without_a_network_the_first_one_counts() {
        callback(null).onAvailable(wifi)
        assertEquals(1, returned)
    }

    @Test fun internet_that_returns_on_the_same_network_counts_once() {
        val callback = callback(wifi, validated = true)
        callback.onAvailable(wifi)
        callback.onCapabilitiesChanged(wifi, capabilities(true))
        assertEquals(0, confirmed)
        callback.onCapabilitiesChanged(wifi, capabilities(false))
        assertEquals(0, confirmed)
        callback.onCapabilitiesChanged(wifi, capabilities(true))
        callback.onCapabilitiesChanged(wifi, capabilities(true))
        assertEquals(1, confirmed)
        assertEquals(0, returned)
    }

    @Test fun a_network_that_is_never_validated_still_returns() {
        val callback = callback(null)
        callback.onAvailable(wifi)
        callback.onCapabilitiesChanged(wifi, capabilities(false))
        assertEquals(1, returned)
        assertEquals(0, confirmed)
    }

    @Test fun a_new_network_starts_unconfirmed() {
        val callback = callback(wifi, validated = true)
        callback.onAvailable(mobile)
        callback.onCapabilitiesChanged(mobile, capabilities(true))
        assertEquals(1, returned)
        assertEquals(1, confirmed)
        // Late news about the old one.
        callback.onCapabilitiesChanged(wifi, capabilities(false))
        callback.onCapabilitiesChanged(mobile, capabilities(true))
        assertEquals(1, confirmed)
    }

    private fun callback(current: Network?, validated: Boolean = false) =
        NetworkReturns(current, validated, returned = { returned++ }, confirmed = { confirmed++ })

    private fun capabilities(validated: Boolean): NetworkCapabilities = ShadowNetworkCapabilities.newInstance().also {
        if (validated) shadowOf(it).addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }
}
