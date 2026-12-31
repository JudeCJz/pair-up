package com.pairup.app.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.SystemClock
import com.pairup.app.data.SavedPc
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

/** A PC that answered DISCOVER. [usb] = it answered over the USB cable (Android USB tethering). */
data class FoundPc(val name: String, val host: String, val usb: Boolean = false)

sealed interface PairResult {
  class Ok(val token: Long, val pcName: String, val key: ByteArray, val relayId: String = "", val relayUrl: String = "") : PairResult
  data object WrongPin : PairResult
  data object Locked : PairResult
  data object NoReply : PairResult
}

object Discovery {

  // ---- links: which local networks the phone is on right now ----

  /**
   * One IPv4 address of an up interface. [usb] = Android USB tethering (rndis/usb/ncm).
   * [direct] = a link that has no Android [Network] object (USB tethering, the phone's own hotspot):
   * sockets must NOT be bound to Wi-Fi to reach it; Android routes it through its local-network table.
   */
  private class Link(val ip: Int, prefix: Int, val usb: Boolean, val direct: Boolean, val bcast: Int) {
    private val mask = if (prefix <= 0) 0 else -1 shl (32 - prefix)
    fun contains(addr: Int) = (addr and mask) == (ip and mask)
  }

  @Volatile private var cachedLinks: List<Link> = emptyList()
  @Volatile private var cachedAt = Long.MIN_VALUE / 2

  /**
   * True while the saved PC is reached over the USB cable. Refreshed whenever the app opens a socket
   * to the PC and every 2 s while the main screen is open; read by the status text.
   */
  @Volatile var viaUsb = false
    private set

  private fun isUsbName(name: String) = name.startsWith("rndis") || name.startsWith("usb") || name.startsWith("ncm")

  /** Interface names that belong to an Android Network (Wi-Fi, Ethernet, mobile data, VPN). */
  @Suppress("DEPRECATION")
  private fun networkIfaces(context: Context): Set<String> {
    val cm = context.getSystemService(ConnectivityManager::class.java) ?: return emptySet()
    return runCatching { cm.allNetworks.mapNotNull { cm.getLinkProperties(it)?.interfaceName }.toSet() }.getOrDefault(emptySet())
  }

  /** Up, non-loopback IPv4 links. Cached for [maxAgeMs] because status text and banners ask often. */
  private fun links(context: Context, maxAgeMs: Long = 1500): List<Link> {
    val now = SystemClock.elapsedRealtime()
    if (now - cachedAt < maxAgeMs) return cachedLinks
    val known = networkIfaces(context)
    val out = mutableListOf<Link>()
    val all = runCatching { NetworkInterface.getNetworkInterfaces()?.toList() }.getOrNull().orEmpty()
    for (ni in all) {
      val up = runCatching { ni.isUp && !ni.isLoopback }.getOrDefault(false)
      val name = ni.name ?: continue
      // v4-* is the mobile 464xlat stub, rmnet* mobile data: never a PC link.
      if (!up || name.startsWith("v4-") || name.startsWith("rmnet") || name.startsWith("dummy")) continue
      val usb = isUsbName(name)
      for (ia in runCatching { ni.interfaceAddresses.toList() }.getOrDefault(emptyList())) {
        val a = ia.address as? Inet4Address ?: continue
        val prefix = ia.networkPrefixLength.toInt()
        if (prefix !in 8..30) continue
        val ip = ipInt(a)
        val mask = -1 shl (32 - prefix)
        val bcast = (ia.broadcast as? Inet4Address)?.let { ipInt(it) } ?: (ip or mask.inv())
        out += Link(ip, prefix, usb, direct = usb || name !in known, bcast = bcast)
      }
    }
    cachedLinks = out
    cachedAt = now
    return out
  }

  private fun ipInt(a: InetAddress) = ByteBuffer.wrap(a.address).int
  private fun ipAddr(v: Int): InetAddress = InetAddress.getByAddress(ByteBuffer.allocate(4).putInt(v).array())

  /** Parses a dotted IPv4 literal without any DNS lookup; null if it isn't one. */
  private fun parseIp(host: String): Int? {
    val parts = host.trim().split('.')
    if (parts.size != 4) return null
    var v = 0
    for (p in parts) {
      val n = p.toIntOrNull() ?: return null
      if (n !in 0..255) return null
      v = (v shl 8) or n
    }
    return v
  }

  /** [host] sits on a link without an Android Network (USB tethering, hotspot) and on no Wi-Fi subnet. */
  private fun isDirect(ls: List<Link>, host: String?): Boolean {
    val ip = host?.let(::parseIp) ?: return false
    return ls.any { it.direct && it.contains(ip) } && ls.none { !it.direct && it.contains(ip) }
  }

  private fun isUsb(ls: List<Link>, host: String?): Boolean {
    val ip = host?.let(::parseIp) ?: return false
    return ls.any { it.usb && it.contains(ip) }
  }

  /** True when a USB tethering link is up (cable in, USB tethering on). */
  fun usbLinkUp(context: Context): Boolean = links(context).any { it.usb }

  private fun savedHost(): String? = runCatching { com.pairup.app.App.instance.prefs.pc.value?.host }.getOrNull()

  // ---- which network sockets use ----

  /**
   * The Wi-Fi (or Ethernet) network, even when it isn't Android's default. A router without
   * internet makes Android route traffic over mobile data, which can never reach the PC.
   */
  @Suppress("DEPRECATION")
  private fun wifiNetwork(context: Context): Network? {
    val cm = context.getSystemService(ConnectivityManager::class.java) ?: return null
    fun isLocal(n: Network?) = n != null && cm.getNetworkCapabilities(n)?.let {
      it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || it.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    } == true
    val active = cm.activeNetwork
    if (isLocal(active)) return active
    return cm.allNetworks.firstOrNull { isLocal(it) }
  }

  /**
   * The network to bind sockets to for the saved PC (Connection, OneShot and Streams use this):
   * Wi-Fi as before, but null (= don't bind) when the PC is on the USB cable or the phone's hotspot.
   * Those links have no Android Network; a socket bound to Wi-Fi could never reach them.
   */
  fun localNetwork(context: Context): Network? = networkFor(context, savedHost(), remember = true)

  private fun networkFor(context: Context, host: String?, remember: Boolean = false): Network? {
    val ls = links(context)
    if (remember) viaUsb = isUsb(ls, host)
    if (isDirect(ls, host)) return null
    return wifiNetwork(context)
  }

  /** True when the phone is on Wi-Fi/Ethernet or has a USB/hotspot link (discovery can't work over mobile data). */
  fun onLocalNetwork(context: Context): Boolean = wifiNetwork(context) != null || links(context).any { it.direct }

  /** Makes [s] use Wi-Fi even if Android would send it over mobile data (not for a USB-cable PC). */
  fun bindToLocal(context: Context, s: DatagramSocket) {
    runCatching { localNetwork(context)?.bindSocket(s) }
  }

  /** Same as [bindToLocal] for a [host] that isn't saved yet (pairing). */
  private fun bindFor(context: Context, s: DatagramSocket, host: String) {
    runCatching { networkFor(context, host)?.bindSocket(s) }
  }

  /** 255.255.255.255 plus each Wi-Fi-side subnet's broadcast address (some routers only pass the latter). */
  private fun wifiTargets(context: Context, ls: List<Link>): List<InetAddress> {
    val out = mutableListOf<InetAddress>(InetAddress.getByName("255.255.255.255"))
    val cm = context.getSystemService(ConnectivityManager::class.java)
    val props = runCatching { cm?.getLinkProperties(wifiNetwork(context) ?: cm.activeNetwork) }.getOrNull()
    props?.linkAddresses?.forEach { la ->
      val a = la.address
      if (a is Inet4Address && la.prefixLength in 8..30) {
        val mask = -1 shl (32 - la.prefixLength)
        out += ipAddr(ipInt(a) or mask.inv())
      }
    }
    // Every other up interface too (Ethernet adapters, a second Wi-Fi); direct links (USB cable,
    // hotspot) go out on the unbound socket instead.
    ls.filter { !it.direct }.forEach { out += ipAddr(it.bcast) }
    return out.distinct()
  }

  // ---- searching ----

  /**
   * One search round: DISCOVER on every link, replies collected for [windowMs].
   * Wi-Fi targets go out on a socket bound to Wi-Fi (as before); USB/hotspot links on an unbound
   * socket, because binding to Wi-Fi would route them away from the cable.
   */
  private suspend fun round(context: Context, windowMs: Long, usbOnly: Boolean, onFound: (FoundPc) -> Unit) {
    val ls = links(context, maxAgeMs = 0)
    val wifi = DatagramSocket()
    val direct = try { DatagramSocket() } catch (e: Exception) { wifi.close(); throw e }
    try {
      runCatching { wifiNetwork(context)?.bindSocket(wifi) }
      for (s in listOf(wifi, direct)) { s.broadcast = true; s.soTimeout = 120 }
      val ask = Proto.open(Proto.DISCOVER).array()
      if (!usbOnly) {
        for (t in wifiTargets(context, ls)) runCatching { wifi.send(DatagramPacket(ask, ask.size, t, Proto.PORT)) }
      }
      for (l in ls.filter { if (usbOnly) it.usb else it.direct }) {
        runCatching { direct.send(DatagramPacket(ask, ask.size, ipAddr(l.bcast), Proto.PORT)) }
      }
      val buf = ByteArray(512)
      val until = SystemClock.elapsedRealtime() + windowMs
      while (SystemClock.elapsedRealtime() < until && coroutineContext.isActive) {
        for (s in listOf(wifi, direct)) {
          try {
            val p = DatagramPacket(buf, buf.size)
            s.receive(p)
            if (Proto.isValid(buf, p.length) && buf[3].toInt() == Proto.DISCOVER_REPLY) {
              val host = p.address?.hostAddress ?: continue
              val name = String(buf, 4, p.length - 4, Charsets.UTF_8).ifBlank { "PC" }
              onFound(FoundPc(name, host, usb = isUsb(ls, host)))
            }
          } catch (_: SocketTimeoutException) {
          } catch (_: Exception) {
            // An error on one link (its interface just went away) must not end the search.
          }
        }
      }
    } finally {
      wifi.close()
      direct.close()
    }
  }

  /** Broadcasts a search and calls [onFound] for every PC that answers, until cancelled. */
  suspend fun scan(context: Context, onFound: (FoundPc) -> Unit) = withContext(Dispatchers.IO) {
    while (coroutineContext.isActive) {
      try {
        round(context, 2000, usbOnly = false, onFound)
      } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
      } catch (_: Exception) {
        delay(1000) // no sockets right now (airplane mode): try again shortly
      }
    }
  }

  /** One round looking for the PC called [name]; an answer over the USB cable wins over Wi-Fi. */
  private suspend fun findPc(context: Context, name: String, windowMs: Long, usbOnly: Boolean): FoundPc? {
    var best: FoundPc? = null
    try {
      round(context, windowMs, usbOnly) { f ->
        if (f.name.equals(name, ignoreCase = true) && (best == null || (f.usb && best?.usb != true))) best = f
      }
    } catch (e: kotlinx.coroutines.CancellationException) {
      throw e
    } catch (_: Exception) {
      delay(1000)
    }
    return best
  }

  /**
   * Keeps [pc]'s address on the best link while the app is visible (run it inside repeatOnLifecycle).
   * The PC is recognised by name, as before; [onMove] gets the same pairing with the new address.
   *  - [lost]: searches every link and moves to the answer (routers hand out new addresses);
   *    a reply over the USB cable wins.
   *  - online over Wi-Fi while a USB tethering link is up: probes the cable every 5 s and moves to it.
   *  - online over the cable and its link vanished (cable pulled, tethering off): searches at once
   *    and moves back to Wi-Fi instead of waiting for the connection to time out.
   *  - [roaming] (reached over the internet): the PC may be on this network too, at a new address.
   *    Searches when [networkChanges] moved, and every 30 s.
   * Returns after [onMove]; the caller starts it again for the new address.
   */
  suspend fun followPc(
    context: Context,
    pc: SavedPc,
    lost: () -> Boolean,
    roaming: () -> Boolean,
    networkChanges: () -> Int,
    onMove: (SavedPc) -> Unit,
  ) = withContext(Dispatchers.IO) {
    var seenChange = networkChanges()
    var lastRoam = 0L
    var wasUsb = isUsb(links(context, 0), pc.host)
    var lastProbe = 0L
    var lostSince = 0L
    while (coroutineContext.isActive) {
      val ls = links(context, 0)
      val onUsb = isUsb(ls, pc.host)
      viaUsb = onUsb
      val ip = parseIp(pc.host)
      val cablePulled = wasUsb && !onUsb && ip != null && ls.none { it.contains(ip) }
      if (onUsb) wasUsb = true
      val now = SystemClock.elapsedRealtime()
      val curChange = networkChanges()
      val networkChanged = curChange != seenChange
      if (networkChanged) {
        seenChange = curChange
        lostSince = 0L
      }
      val searchAll = lost() || cablePulled
      val prefs = com.pairup.app.App.instance.prefs
      if (searchAll) {
        if (lostSince == 0L) lostSince = now
        val limitMins = prefs.stopLookingMinutes.value
        if (limitMins > 0 && now - lostSince >= limitMins * 60_000L) {
          delay(2000)
          continue
        }
      } else {
        lostSince = 0L
      }
      val onlyUsb = prefs.usbOnly.value
      val netKey = if (!onUsb && ls.isNotEmpty()) ls.firstOrNull { !it.direct }?.let { "lan:${it.bcast}" } else null
      val knownSet = prefs.knownNetworks.value
      val allowedByNetwork = onlyUsb || !prefs.knownNetworksOnly.value || knownSet.isEmpty() || (netKey != null && netKey in knownSet)
      if (!allowedByNetwork && !searchAll) {
        delay(2000)
        continue
      }
      val found = when {
        searchAll -> if (allowedByNetwork) findPc(context, pc.name, 1500, usbOnly = onlyUsb) else null
        roaming() && !onlyUsb && onLocalNetwork(context) && (networkChanged || now - lastRoam >= 30_000) -> {
          lastRoam = now
          findPc(context, pc.name, 1500, usbOnly = false)
        }
        !onUsb && ls.any { it.usb } && now - lastProbe >= 5000 -> {
          lastProbe = now
          findPc(context, pc.name, 800, usbOnly = true)?.takeIf { it.usb }
        }
        else -> null
      }
      if (found != null) {
        if (!found.usb && netKey != null) prefs.recordKnownNetwork(netKey)
        if (found.host != pc.host) {
          viaUsb = found.usb
          onMove(pc.copy(host = found.host))
          return@withContext
        }
      }
      if (!searchAll) delay(2000)
    }
  }

  // ---- pairing ----

  const val KIND_PIN = 0
  const val KIND_QR = 1

  /**
   * Encrypted pairing with [host] (see desktop/src/server.rs):
   *  1. swap one-time P-256 public keys (PAIR_HELLO) → both derive the same AES key (ECDH);
   *  2. send the PIN or QR code sealed with that key (PAIR) → get the new id, sealed.
   * Nothing secret ever crosses the network in the clear. Retries whole attempts because UDP
   * can drop packets (each attempt uses fresh keys).
   * [oldToken] is this phone's previous id for that PC (0 if none), so the PC replaces it.
   */
  suspend fun pair(context: Context, host: String, secret: String, phoneName: String, oldToken: Long, kind: Int = KIND_PIN): PairResult =
    withContext(Dispatchers.IO) {
      runCatching {
        DatagramSocket().use { s ->
          bindFor(context, s, host)
          s.soTimeout = 800
          val addr = InetAddress.getByName(host)
          val buf = ByteArray(1024)
          fun exchange(data: ByteArray, want: Int): Int? {
            s.send(DatagramPacket(data, data.size, addr, Proto.PORT))
            val p = DatagramPacket(buf, buf.size)
            s.receive(p)
            return if (Proto.isValid(buf, p.length) && (buf[3].toInt() and 0xFF) == want) p.length else null
          }
          repeat(3) {
            try {
              val kp = Crypto.newKeyPair()
              val pub = Crypto.encode(kp.public)
              val hello = Proto.open(Proto.PAIR_HELLO, pub.size).put(pub).array()
              val n1 = exchange(hello, Proto.PAIR_HELLO_REPLY) ?: return@repeat
              if (n1 < 4 + 65) return@repeat
              val key = Crypto.deriveKey(kp, buf.copyOfRange(4, 69))
              val sealer = Sealer(key)

              val sec = secret.toByteArray(Charsets.UTF_8).take(64).toByteArray()
              val name = phoneName.toByteArray(Charsets.UTF_8).take(60).toByteArray()
              val body = ByteBuffer.allocate(2 + sec.size + 8 + name.size).order(ByteOrder.LITTLE_ENDIAN)
                .put(kind.toByte()).put(sec.size.toByte()).put(sec).putLong(oldToken).put(name).array()
              val hdr = Proto.open(Proto.PAIR).array()
              val n2 = exchange(hdr + pub + sealer.seal(hdr, body), Proto.PAIR_REPLY) ?: return@repeat
              if (n2 < 5) return@repeat
              return@runCatching when (buf[4].toInt()) {
                0 -> {
                  val plain = sealer.open(buf.copyOfRange(0, 5), buf, 5, n2 - 5) ?: return@repeat
                  val token = ByteBuffer.wrap(plain, 0, 8).order(ByteOrder.LITTLE_ENDIAN).long
                  val rawReply = String(plain, 8, plain.size - 8, Charsets.UTF_8)
                  var pcName = rawReply
                  var relayId = ""
                  var relayUrl = ""
                  if (rawReply.startsWith("{")) {
                    runCatching {
                      val obj = org.json.JSONObject(rawReply)
                      pcName = obj.optString("name", rawReply)
                      relayId = obj.optString("relayId", "")
                      relayUrl = obj.optString("relayUrl", "")
                    }
                  }
                  PairResult.Ok(token, pcName.ifBlank { host }, key, relayId, relayUrl)
                }
                1 -> PairResult.WrongPin
                2 -> PairResult.Locked
                else -> return@repeat // expired: start again with fresh keys
              }
            } catch (_: SocketTimeoutException) {
            }
          }
          PairResult.NoReply
        }
      }.getOrElse { PairResult.NoReply }
    }
}
