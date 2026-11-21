package com.stereopara.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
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
        val network: Network = cm.activeNetwork ?: return null
        val props: LinkProperties = cm.getLinkProperties(network) ?: return null
        for (route in props.routes) {
            if (route.isDefaultRoute && route.gateway is Inet4Address) {
                return route.gateway!!.hostAddress
            }
        }
        // Fallback: first IPv4 address on the interface
        for (addr in props.linkAddresses) {
            val a = addr.address
            if (a is Inet4Address && !a.isLoopbackAddress) {
                return a.hostAddress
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
