package app.homebroadcast.net

import android.content.Context
import android.net.ConnectivityManager
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.Collections

/** Finds the phone's LAN IPv4 address so speakers can fetch the recorded clip. */
object NetworkUtils {
    fun localIpv4Address(context: Context): String? {
        try {
            val cm = context.getSystemService(ConnectivityManager::class.java)
            val network = cm?.activeNetwork
            val lp = if (network != null) cm.getLinkProperties(network) else null
            if (lp != null) {
                val v4 = lp.linkAddresses
                    .map { it.address }
                    .filterIsInstance<Inet4Address>()
                    .filter { !it.isLoopbackAddress && !it.isLinkLocalAddress }
                v4.firstOrNull { lp.interfaceName?.startsWith("wlan") == true }?.let { return it.hostAddress }
                v4.firstOrNull { it.isSiteLocalAddress }?.let { return it.hostAddress }
            }
        } catch (_: Exception) {
            // fall through to interface enumeration
        }
        try {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return null
            for (iface in Collections.list(ifaces)) {
                if (!iface.isUp || iface.isLoopback) continue
                for (addr in Collections.list(iface.inetAddresses)) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress && addr.isSiteLocalAddress) {
                        return addr.hostAddress
                    }
                }
            }
        } catch (_: Exception) {
            // ignore
        }
        return null
    }
}
