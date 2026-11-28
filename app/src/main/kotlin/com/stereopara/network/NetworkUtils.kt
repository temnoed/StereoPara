package com.stereopara.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Network
import android.net.wifi.WifiManager
import java.net.Inet4Address
import java.net.InetAddress

object NetworkUtils {

    /**
     * When this device is a hotspot host, the gateway IP is the device's own
     * address on the hotspot subnet (usually 192.168.43.1).
     */
    fun getHotspotGatewayIp(context: Context): String? {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        
        // Try all networks, prefer Wi-Fi
        for (network in cm.allNetworks) {
            val props = cm.getLinkProperties(network) ?: continue
            // Check if this is a Wi-Fi network
            val nc = cm.getNetworkCapabilities(network)
            val isWifi = nc?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) == true
            if (!isWifi) continue
            
            for (route in props.routes) {
                if (route.isDefaultRoute && route.gateway is Inet4Address) {
                    return route.gateway!!.hostAddress
                }
            }
            // Fallback: first IPv4 address on the interface that looks like a gateway
            for (addr in props.linkAddresses) {
                val a = addr.address
                if (a is Inet4Address && !a.isLoopbackAddress) {
                    // Try to derive gateway: usually .1 on the subnet
                    val ip = a.hostAddress!!
                    val parts = ip.split(".")
                    if (parts.size == 4) {
                        return "${parts[0]}.${parts[1]}.${parts[2]}.1"
                    }
                }
            }
        }
        
        // Last resort: try active network
        val network = cm.activeNetwork ?: return null
        val props = cm.getLinkProperties(network) ?: return null
        for (route in props.routes) {
            if (route.isDefaultRoute && route.gateway is Inet4Address) {
                return route.gateway!!.hostAddress
            }
        }
        return null
    }

    fun getBroadcastAddress(context: Context): InetAddress? {
        val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        val dhcp = wm.dhcpInfo ?: return null
        val broadcast = (dhcp.ipAddress and dhcp.netmask) or dhcp.netmask.inv()
        val bytes = byteArrayOf(
            (broadcast and 0xFF).toByte(),
            ((broadcast shr 8) and 0xFF).toByte(),
            ((broadcast shr 16) and 0xFF).toByte(),
            ((broadcast shr 24) and 0xFF).toByte()
        )
        return InetAddress.getByAddress(bytes)
    }
}
