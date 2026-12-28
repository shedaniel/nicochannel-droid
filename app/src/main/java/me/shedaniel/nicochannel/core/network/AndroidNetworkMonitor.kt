package me.shedaniel.nicochannel.core.network

import android.content.*
import android.net.*
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import me.shedaniel.nicochannel.core.model.ConnectionState
import java.io.Closeable

class AndroidNetworkMonitor(context: Context) : NetworkMonitor, Closeable {
    private val app = context.applicationContext
    private val manager = requireNotNull(app.getSystemService(ConnectivityManager::class.java))
    private val state = MutableStateFlow(ConnectionState.OFFLINE)
    override val connectionState = state.asStateFlow()
    private val saver = MutableStateFlow(false)
    override val isDataSaverActive = saver.asStateFlow()
    private var current: Network? = null

    private fun update(caps: NetworkCapabilities?) {
        state.value = when {
            caps == null || !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) -> ConnectionState.OFFLINE
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> ConnectionState.WIFI
            !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_ROAMING) -> ConnectionState.ROAMING
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> ConnectionState.CELLULAR
            else -> ConnectionState.WIFI
        }
    }

    private fun updateSaver() {
        saver.value = manager.restrictBackgroundStatus == ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED
    }

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) { current = network }
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            if (network == current) update(caps)
        }
        override fun onLost(network: Network) {
            if (network == current) {
                current = null
                update(null)
            }
        }
    }
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = updateSaver()
    }

    init {
        current = manager.activeNetwork
        update(manager.getNetworkCapabilities(current))
        manager.registerDefaultNetworkCallback(callback)
        ContextCompat.registerReceiver(app, receiver, IntentFilter(ConnectivityManager.ACTION_RESTRICT_BACKGROUND_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED)
        updateSaver()
    }

    override fun close() {
        manager.unregisterNetworkCallback(callback)
        app.unregisterReceiver(receiver)
    }
}
