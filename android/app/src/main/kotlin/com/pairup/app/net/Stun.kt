package com.pairup.app.net

import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** The bits of STUN needed to learn one's own address as seen from the internet (desktop/src/direct.rs). */
object Stun {
  const val HOST = "stun.cloudflare.com"
  const val PORT = 3478
  private const val COOKIE = 0x2112A442

  fun request(id: ByteArray): ByteArray =
    ByteBuffer.allocate(20).putShort(1).putShort(0).putInt(COOKIE).put(id, 0, 12).array()

  fun isStun(b: ByteArray, len: Int) = len >= 20 && ByteBuffer.wrap(b, 4, 4).int == COOKIE

  /** The IPv4 address in an answer to [id], or null. */
  fun answer(b: ByteArray, len: Int, id: ByteArray): InetSocketAddress? {
    if (!isStun(b, len) || b[0].toInt() != 1 || b[1].toInt() != 1) return null
    if ((0 until 12).any { b[8 + it] != id[it] }) return null
    val r = ByteBuffer.wrap(b, 20, len - 20)
    while (r.remaining() >= 4) {
      val type = r.short.toInt()
      val n = r.short.toInt() and 0xFFFF
      if (n > r.remaining()) return null
      val at = r.position()
      if (type == 0x20 && n >= 8 && b[at + 1].toInt() == 1) {
        val port = (ByteBuffer.wrap(b, at + 2, 2).short.toInt() xor (COOKIE ushr 16)) and 0xFFFF
        val ip = ByteBuffer.allocate(4).putInt(ByteBuffer.wrap(b, at + 4, 4).int xor COOKIE).array()
        return InetSocketAddress(InetAddress.getByAddress(ip), port)
      }
      r.position(minOf(at + (n + 3) / 4 * 4, len))
    }
    return null
  }

  fun encode(list: List<InetSocketAddress>): ByteArray {
    val b = ByteBuffer.allocate(1 + list.size * 19).order(ByteOrder.LITTLE_ENDIAN).put(list.size.toByte())
    for (a in list) {
      val ip = a.address.address
      b.put(if (ip.size == 4) 4 else 6).put(ip).putShort(a.port.toShort())
    }
    return b.array().copyOf(b.position())
  }

  fun decode(p: ByteArray): List<InetSocketAddress> = buildList {
    val b = ByteBuffer.wrap(p).order(ByteOrder.LITTLE_ENDIAN)
    if (!b.hasRemaining()) return@buildList
    repeat((b.get().toInt() and 0xFF).coerceAtMost(6)) {
      if (!b.hasRemaining()) return@buildList
      val n = when (b.get().toInt()) { 4 -> 4; 6 -> 16; else -> return@buildList }
      if (b.remaining() < n + 2) return@buildList
      val ip = ByteArray(n).also(b::get)
      val port = b.short.toInt() and 0xFFFF
      if (port != 0) add(InetSocketAddress(InetAddress.getByAddress(ip), port))
    }
  }
}
