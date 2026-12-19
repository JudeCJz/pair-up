package com.pcremote.app.net

import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PublicKey
import java.security.SecureRandom
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Same scheme as desktop/src/crypto.rs:
 * pairing = P-256 ECDH, key = SHA-256(shared x || "pcremote v2"); then AES-256-GCM per message,
 * laid out as nonce(12) || ciphertext+tag.
 */
object Crypto {
  private val rnd = SecureRandom()

  fun newKeyPair(): KeyPair =
    KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1"), rnd) }.generateKeyPair()

  /** Uncompressed SEC1 point: 0x04 || X(32) || Y(32). */
  fun encode(pk: PublicKey): ByteArray {
    val w = (pk as ECPublicKey).w
    fun fixed(b: BigInteger): ByteArray {
      val raw = b.toByteArray()
      return when {
        raw.size == 32 -> raw
        raw.size > 32 -> raw.copyOfRange(raw.size - 32, raw.size)
        else -> ByteArray(32 - raw.size) + raw
      }
    }
    return byteArrayOf(4) + fixed(w.affineX) + fixed(w.affineY)
  }

  private fun decode(b: ByteArray, params: ECParameterSpec): PublicKey {
    require(b.size == 65 && b[0].toInt() == 4) { "bad public key" }
    val point = ECPoint(BigInteger(1, b.copyOfRange(1, 33)), BigInteger(1, b.copyOfRange(33, 65)))
    return KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(point, params))
  }

  fun deriveKey(mine: KeyPair, peer: ByteArray): ByteArray {
    val ka = KeyAgreement.getInstance("ECDH")
    ka.init(mine.private)
    ka.doPhase(decode(peer, (mine.public as ECPublicKey).params), true)
    val shared = ka.generateSecret()
    return MessageDigest.getInstance("SHA-256").run {
      update(shared)
      update("pcremote v2".toByteArray())
      digest()
    }
  }

  fun random(n: Int) = ByteArray(n).also { rnd.nextBytes(it) }
}

/** AES-256-GCM with one key. Thread-safe (one Cipher per thread). */
class Sealer(key: ByteArray) {
  private val k = SecretKeySpec(key, "AES")
  private val cipher = ThreadLocal.withInitial { Cipher.getInstance("AES/GCM/NoPadding") }

  fun seal(aad: ByteArray, plain: ByteArray, off: Int = 0, len: Int = plain.size): ByteArray {
    val nonce = Crypto.random(12)
    val c = cipher.get()!!
    c.init(Cipher.ENCRYPT_MODE, k, GCMParameterSpec(128, nonce))
    c.updateAAD(aad)
    return nonce + c.doFinal(plain, off, len)
  }

  /** Null if the data was altered, sealed with another key, or for another purpose. */
  fun open(aad: ByteArray, data: ByteArray, off: Int = 0, len: Int = data.size - off): ByteArray? {
    if (len < 28) return null
    return try {
      val c = cipher.get()!!
      c.init(Cipher.DECRYPT_MODE, k, GCMParameterSpec(128, data, off, 12))
      c.updateAAD(aad)
      c.doFinal(data, off + 12, len - 12)
    } catch (_: AEADBadTagException) {
      null
    } catch (_: Exception) {
      null
    }
  }
}
