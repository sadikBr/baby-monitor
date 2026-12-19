package com.babycam

import java.net.Inet4Address
import java.net.NetworkInterface

object Net {
    data class Addr(val ip: String, val tailscale: Boolean)

    fun addresses(): List<Addr> = try {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { ni ->
                ni.inetAddresses.toList().filterIsInstance<Inet4Address>().map {
                    Addr(it.hostAddress ?: "", isTailscale(it))
                }
            }
            .filter { it.ip.isNotEmpty() }
            .sortedByDescending { it.tailscale }
    } catch (e: Exception) {
        emptyList()
    }

    /** Tailscale hands out addresses in 100.64.0.0/10. */
    private fun isTailscale(a: Inet4Address): Boolean {
        val b0 = a.address[0].toInt() and 0xff
        val b1 = a.address[1].toInt() and 0xff
        return b0 == 100 && b1 in 64..127
    }
}
