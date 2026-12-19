package com.pcremote.app.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

data class FoundPc(val name: String, val host: String)

sealed interface PairResult {
  class Ok(val token: Long, val pcName: String, val key: ByteArray) : PairResult
  data object WrongPin : PairResult
  data object Locked : PairResult
  data object NoReply : PairResult
}

object Discovery {

  /**
   * The Wi-Fi (or Ethernet) network, even when it isn't Android's default. A router without
   * internet makes Android route traffic over mobile data, which can never reach the PC.
   */
  @Suppress("DEPRECATION")
  fun localNetwork(context: Context): Network? {
    val cm = context.getSystemService(ConnectivityManager::class.java) ?: return null
    fun isLocal(n: Network?) = n != null && cm.getNetworkCapabilities(n)?.let {
      it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || it.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    } == true
    val active = cm.activeNetwork
    if (isLocal(active)) return active
    return cm.allNetworks.firstOrNull { isLocal(it) }
  }

  /** True when the phone is on Wi-Fi or Ethernet (discovery can't work over mobile data). */
  fun onLocalNetwork(context: Context): Boolean = localNetwork(context) != null

  /** Makes [s] use Wi-Fi even if Android would send it over mobile data. */
  fun bindToLocal(context: Context, s: DatagramSocket) {
    runCatching { localNetwork(context)?.bindSocket(s) }
  }

  /** 255.255.255.255 plus each local subnet's broadcast address (some routers only pass the latter). */
  private fun broadcastTargets(context: Context): List<InetAddress> {
    val out = mutableListOf<InetAddress>(InetAddress.getByName("255.255.255.255"))
    val cm = context.getSystemService(ConnectivityManager::class.java)
    val props = cm?.getLinkProperties(localNetwork(context) ?: cm.activeNetwork)
    props?.linkAddresses?.forEach { la ->
      val a = la.address
      if (a is Inet4Address && la.prefixLength in 8..30) {
        val ip = ByteBuffer.wrap(a.address).int
        val mask = -1 shl (32 - la.prefixLength)
        val bcast = ip or mask.inv()
        out += InetAddress.getByAddress(ByteBuffer.allocate(4).putInt(bcast).array())
      }
    }
    return out.distinct()
  }

  /** Broadcasts a search and calls [onFound] for every PC that answers, until cancelled. */
  suspend fun scan(context: Context, onFound: (FoundPc) -> Unit) = withContext(Dispatchers.IO) {
    DatagramSocket().use { s ->
      bindToLocal(context, s)
      s.broadcast = true
      s.soTimeout = 300
      val ask = Proto.open(Proto.DISCOVER).array()
      val buf = ByteArray(512)
      while (coroutineContext.isActive) {
        for (t in broadcastTargets(context)) {
          runCatching { s.send(DatagramPacket(ask, ask.size, t, Proto.PORT)) }
        }
        val until = System.currentTimeMillis() + 2000
        while (System.currentTimeMillis() < until && coroutineContext.isActive) {
          try {
            val p = DatagramPacket(buf, buf.size)
            s.receive(p)
            if (Proto.isValid(buf, p.length) && buf[3].toInt() == Proto.DISCOVER_REPLY) {
              val name = String(buf, 4, p.length - 4, Charsets.UTF_8).ifBlank { "PC" }
              onFound(FoundPc(name, p.address.hostAddress ?: continue))
            }
          } catch (_: SocketTimeoutException) {
          }
        }
      }
    }
  }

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
          bindToLocal(context, s)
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
                  val pcName = String(plain, 8, plain.size - 8, Charsets.UTF_8)
                  PairResult.Ok(token, pcName.ifBlank { host }, key)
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
