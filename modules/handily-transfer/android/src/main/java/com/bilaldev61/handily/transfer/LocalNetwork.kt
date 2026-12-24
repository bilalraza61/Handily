package com.bilaldev61.handily.transfer

import android.content.Context
import android.net.ConnectivityManager
import android.net.InetAddresses
import android.net.NetworkCapabilities
import java.io.IOException
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket

/** The Wi-Fi network or hotspot this phone shares with the other one. */
@Suppress("DEPRECATION") // allNetworks: the replacement only reports changes, and this needs the state right now.
internal class LocalNetwork(context: Context) {
  private val connectivity = context.getSystemService(ConnectivityManager::class.java)

  /**
   * The addresses at which phones nearby can reach this one, most likely one first.
   *
   * The phone's own hotspot goes before the Wi-Fi it is connected to. When both are on, the hotspot was
   * probably turned on for the other phone.
   */
  fun addresses(): List<String> {
    val joined = connectivity.allNetworks.mapNotNull { network ->
      val name = connectivity.getLinkProperties(network)?.interfaceName
      val capabilities = connectivity.getNetworkCapabilities(network)
      if (name == null || capabilities == null) null else name to capabilities
    }.toMap()

    return NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
      .filter { it.isUp && !it.isLoopback && !it.isPointToPoint }
      .filterNot { card -> NOT_LOCAL.any(card.name::startsWith) || joined[card.name]?.isNotLocal == true }
      .sortedBy { it.name in joined }
      .flatMap { it.inetAddresses.toList() }
      .filter { it is Inet4Address && it.isSiteLocalAddress }
      .mapNotNull { it.hostAddress }
  }

  /**
   * Android sends traffic over mobile data when the Wi-Fi has no internet, as is common with a hotspot, and
   * would never find the other phone there. So this picks the network that leads to [host] itself.
   */
  fun connect(host: String, port: Int): Socket {
    val address = InetAddresses.parseNumericAddress(host)
    if (!address.isSiteLocalAddress) throw IOException("$host is not on a local network")

    val network = connectivity.allNetworks.find { network ->
      connectivity.getLinkProperties(network)?.routes.orEmpty().any { !it.isDefaultRoute && it.matches(address) }
    }
    val socket = Socket()
    try {
      network?.bindSocket(socket)
    } catch (_: IOException) {
      // A VPN can forbid this. The default route may still get there.
    }
    try {
      socket.connect(InetSocketAddress(address, port), CONNECT_TIMEOUT_MS)
    } catch (e: IOException) {
      socket.closeQuietly()
      throw e
    }
    return socket
  }

  private val NetworkCapabilities.isNotLocal
    get() = hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) || hasTransport(NetworkCapabilities.TRANSPORT_VPN)

  private companion object {
    const val CONNECT_TIMEOUT_MS = 4_000

    /** Mobile data and tunnels. Not all of these show up in [ConnectivityManager.getAllNetworks]. */
    val NOT_LOCAL = listOf("rmnet", "ccmni", "pdp", "ppp", "tun", "ipsec", "clat", "v4-", "dummy")
  }
}
