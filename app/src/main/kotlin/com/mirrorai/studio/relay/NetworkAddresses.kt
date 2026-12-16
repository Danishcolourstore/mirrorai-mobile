package com.mirrorai.studio.relay

import java.net.Inet4Address
import java.net.NetworkInterface

/** The addresses a camera on the same Wi-Fi (or the phone's hotspot) can reach. */
object NetworkAddresses {
    data class Address(val ip: String, val label: String)

    fun cameraReachable(): List<Address> {
        val result = mutableListOf<Address>()
        val ifaces = runCatching { NetworkInterface.getNetworkInterfaces()?.toList().orEmpty() }.getOrDefault(emptyList())
        for (nif in ifaces) {
            if (!nif.isUp || nif.isLoopback) continue
            val name = nif.name.lowercase()
            // rmnet/ccmni are mobile data; cameras can never reach those.
            if (name.startsWith("rmnet") || name.startsWith("ccmni") || name.startsWith("dummy") || name.startsWith("tun")) continue
            for (addr in nif.inetAddresses) {
                if (addr !is Inet4Address || addr.isLoopbackAddress) continue
                val label = when {
                    name.startsWith("ap") || name.startsWith("swlan") || name.startsWith("softap") || name == "wlan1" -> "Phone hotspot"
                    name.startsWith("wlan") -> "Wi-Fi"
                    name.startsWith("eth") || name.startsWith("usb") || name.startsWith("rndis") -> "Cable"
                    else -> name
                }
                result += Address(addr.hostAddress ?: continue, label)
            }
        }
        return result.sortedBy { if (it.label == "Phone hotspot") 0 else if (it.label == "Wi-Fi") 1 else 2 }
    }
}
