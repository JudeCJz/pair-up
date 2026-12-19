package com.pcremote.app.net

import android.content.Context
import com.pcremote.app.App
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface

/**
 * Wake-on-LAN. The PC tells us its LAN MAC in every PONG (see PROTOCOL.md); we keep it with the
 * paired PC so the "magic packet" can be sent while the PC is asleep or off.
 * The PC itself must allow it (BIOS / network adapter "Wake on Magic Packet"); we can't check that.
 */
object Wol {
  const val NO_MAC = "Connect once so the app learns this PC's address"

  /** Called by [Connection] for every PONG: stores a new, valid MAC (ignores all-zero = unknown). */
  fun learn(mac: ByteArray) {
    if (mac.size != 6 || mac.all { it.toInt() == 0 }) return
    // Multicast / broadcast bit set: not a real adapter address.
    if (mac[0].toInt() and 1 != 0) return
    val text = mac.joinToString(":") { "%02X".format(it.toInt() and 0xFF) }
    runCatching { App.instance.prefs.savePcMac(text) }
  }

  /** "AA:BB:CC:DD:EE:FF" (or with '-') to 6 bytes, or null. */
  fun parse(mac: String?): ByteArray? {
    val parts = mac?.split(':', '-') ?: return null
    if (parts.size != 6) return null
    return runCatching { ByteArray(6) { parts[it].toInt(16).toByte() } }.getOrNull()
  }

  /** True once a MAC is known for the paired PC. */
  fun ready(): Boolean = parse(App.instance.prefs.pcMac.value) != null

  /**
   * Sends the magic packet (6 x 0xFF then the MAC 16 times) to UDP ports 9 and 7 on
   * 255.255.255.255, every up IPv4 interface's broadcast address and the PC's last address,
   * three times. Blocking (~250 ms): call off the main thread.
   * Returns a short message for a toast.
   */
  fun wake(context: Context): String {
    val prefs = App.instance.prefs
    val pc = prefs.pc.value ?: return "Pair with a PC first"
    val mac = parse(prefs.pcMac.value) ?: return NO_MAC
    val magic = ByteArray(6 + 16 * 6) { i -> if (i < 6) 0xFF.toByte() else mac[(i - 6) % 6] }

    val targets = LinkedHashSet<InetAddress>()
    runCatching { targets += InetAddress.getByName("255.255.255.255") }
    runCatching {
      NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
        .filter { runCatching { it.isUp && !it.isLoopback }.getOrDefault(false) }
        .forEach { ni -> ni.interfaceAddresses.forEach { ia -> if (ia.address is Inet4Address) ia.broadcast?.let { targets += it } } }
    }
    // Unicast to the last address too: works on routers that drop broadcasts while the PC's
    // address is still in their ARP table (a short sleep).
    runCatching { InetAddress.getByName(pc.host) }.getOrNull()?.takeIf { it is Inet4Address }?.let { targets += it }

    // One socket bound to Wi-Fi (Android may route over mobile data otherwise) and one unbound
    // (reaches other interfaces, e.g. a USB tether link). Either may fail; the other still sends.
    val sockets = listOfNotNull(
      runCatching { DatagramSocket().apply { broadcast = true; Discovery.bindToLocal(context, this) } }.getOrNull(),
      runCatching { DatagramSocket().apply { broadcast = true } }.getOrNull(),
    )
    if (sockets.isEmpty()) return "Couldn't send the wake-up signal"
    var sent = 0
    try {
      repeat(3) { round ->
        for (s in sockets) for (t in targets) for (port in intArrayOf(9, 7)) {
          if (runCatching { s.send(DatagramPacket(magic, magic.size, t, port)) }.isSuccess) sent++
        }
        if (round < 2) Thread.sleep(100)
      }
    } catch (_: InterruptedException) {
      Thread.currentThread().interrupt()
    } finally {
      sockets.forEach { runCatching { it.close() } }
    }
    return if (sent > 0) "Wake-up sent to ${pc.name}" else "Couldn't send the wake-up signal. Check Wi-Fi."
  }
}
