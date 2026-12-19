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
  data class Ok(val token: Long, val pcName: String) : PairResult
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

  /**
   * Sends the PIN to [host]; tries a few times because UDP can drop a packet.
   * [oldToken] is this phone's previous token for that PC (0 if none), so the PC replaces it.
   */
  suspend fun pair(context: Context, host: String, pin: String, phoneName: String, oldToken: Long): PairResult =
    withContext(Dispatchers.IO) {
    runCatching {
      DatagramSocket().use { s ->
        bindToLocal(context, s)
        s.soTimeout = 700
        val name = phoneName.toByteArray(Charsets.UTF_8).take(60).toByteArray()
        val bb = Proto.open(Proto.PAIR, 12 + name.size)
        bb.put(pin.padEnd(4, '0').take(4).toByteArray(Charsets.US_ASCII))
        bb.putLong(oldToken)
        bb.put(name)
        val data = bb.array()
        val addr = InetAddress.getByName(host)
        val buf = ByteArray(512)
        repeat(4) {
          s.send(DatagramPacket(data, data.size, addr, Proto.PORT))
          try {
            val p = DatagramPacket(buf, buf.size)
            s.receive(p)
            if (Proto.isValid(buf, p.length) && buf[3].toInt() == Proto.PAIR_REPLY && p.length >= 5) {
              return@runCatching when (buf[4].toInt()) {
                0 -> {
                  val r = ByteBuffer.wrap(buf, 0, p.length).order(ByteOrder.LITTLE_ENDIAN)
                  val token = r.getLong(5)
                  val pcName = String(buf, 13, (p.length - 13).coerceAtLeast(0), Charsets.UTF_8)
                  PairResult.Ok(token, pcName.ifBlank { host })
                }
                1 -> PairResult.WrongPin
                else -> PairResult.Locked
              }
            }
          } catch (_: SocketTimeoutException) {
          }
        }
        PairResult.NoReply
      }
    }.getOrElse { PairResult.NoReply }
  }
}
