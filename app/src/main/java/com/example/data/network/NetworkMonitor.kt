package com.example.data.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.Environment
import com.example.data.model.S23LocalInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.Inet4Address
import java.net.NetworkInterface

class NetworkMonitor(private val context: Context) {
    private val connectivityManager =
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    private val _networkEventCounter = MutableStateFlow(0L)
    val networkEventCounter: StateFlow<Long> = _networkEventCounter.asStateFlow()

    private var registered = false

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            bumpEvent()
        }

        override fun onLost(network: Network) {
            bumpEvent()
        }

        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            bumpEvent()
        }

        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
            bumpEvent()
        }
    }

    private fun bumpEvent() {
        _networkEventCounter.value = _networkEventCounter.value + 1L
    }

    fun start() {
        if (registered) return
        runCatching {
            val request = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            connectivityManager.registerNetworkCallback(request, callback)
            registered = true
        }
    }

    fun stop() {
        if (!registered) return
        runCatching {
            connectivityManager.unregisterNetworkCallback(callback)
        }
        registered = false
    }

    fun collectLocalInfo(safTreeUri: String?): S23LocalInfo {
        val transports = mutableListOf<String>()
        runCatching {
            val active = connectivityManager.activeNetwork
            val caps = active?.let { connectivityManager.getNetworkCapabilities(it) }
            if (caps != null) {
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) transports += "Wi-Fi"
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) transports += "Cellular"
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) transports += "VPN/Tailscale"
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) transports += "Ethernet/USB"
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_USB)) transports += "USB"
            }
        }

        val interfaces = mutableListOf<Pair<String, String>>()
        var tailscaleIp = ""
        var lanIp = ""
        runCatching {
            val ifaces = NetworkInterface.getNetworkInterfaces()
            while (ifaces != null && ifaces.hasMoreElements()) {
                val iface = ifaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address) {
                        val ip = addr.hostAddress ?: continue
                        interfaces += iface.name to ip
                        if (ip.startsWith("100.") && tailscaleIp.isEmpty()) {
                            tailscaleIp = ip
                        } else if ((ip.startsWith("192.168.") || ip.startsWith("10.")) && lanIp.isEmpty()) {
                            lanIp = ip
                        }
                    }
                }
            }
        }

        val allFiles = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            true
        }

        return S23LocalInfo(
            model = "${Build.MANUFACTURER} ${Build.MODEL}",
            androidVersion = "Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})",
            activeTransports = transports.distinct().ifEmpty { listOf("Offline") },
            interfaces = interfaces,
            detectedTailscaleIp = tailscaleIp,
            detectedLanIp = lanIp,
            hasAllFilesAccess = allFiles,
            safTreeUri = safTreeUri
        )
    }
}
