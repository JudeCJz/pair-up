package com.pairup.app.net

import java.net.InetSocketAddress
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StunTest {
  private val id = ByteArray(12) { 7 }
  /** The same packet as in desktop/src/direct.rs. */
  private val reply = byteArrayOf(1, 1, 0, 20, 0x21, 0x12, 0xA4.toByte(), 0x42) + id +
    byteArrayOf(0x80.toByte(), 0x22, 0, 3, 97, 98, 99, 0) +
    byteArrayOf(0, 0x20, 0, 8, 0, 1) + listOf(0x12 xor 0x21, 0x34 xor 0x12, 9 xor 0x21, 8 xor 0x12, 7 xor 0xA4, 6 xor 0x42).map { it.toByte() }.toByteArray()

  @Test fun readsTheAddress() {
    assertEquals(InetSocketAddress("9.8.7.6", 4660), Stun.answer(reply, reply.size, id))
    assertNull(Stun.answer(reply, reply.size, ByteArray(12)))
    for (n in 0 until reply.size) assertNull(Stun.answer(reply, n, id))
  }

  @Test fun addressLists() {
    val l = listOf(InetSocketAddress("1.2.3.4", 5678), InetSocketAddress("2001:db8::1", 47800))
    val b = Stun.encode(l)
    assertEquals(l, Stun.decode(b))
    assertEquals(l.take(1), Stun.decode(b.copyOf(10)))
    assertEquals(0, Stun.decode(ByteArray(0)).size)
    assertArrayEquals(byteArrayOf(1, 4, 1, 2, 3, 4, 0x2E, 0x16), Stun.encode(l.take(1)))
  }
}
