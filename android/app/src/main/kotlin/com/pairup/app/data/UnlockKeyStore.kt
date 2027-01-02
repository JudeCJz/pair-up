package com.pairup.app.data

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec

/**
 * NectarLink-style hardware-backed EC P-256 signing key for PC fingerprint unlock.
 *
 * - Stored inside Android Keystore (StrongBox preferred, TEE fallback).
 * - Requires BIOMETRIC_STRONG on every single use (timeout = 0) via CryptoObject.
 * - Automatically invalidated if a new biometric is enrolled on the phone.
 * - Never stores the user's Windows PIN or password on the phone.
 */
object UnlockKeyStore {
  private const val ANDROID_KEYSTORE = "AndroidKeyStore"
  private const val KEY_ALIAS_PREFIX = "pairup_unlock_ec_"
  private val DOMAIN_TAG = "pairup-unlock-v1".toByteArray(Charsets.UTF_8)

  private fun alias(token: Long) = "$KEY_ALIAS_PREFIX$token"

  fun isEnrolled(token: Long): Boolean {
    if (token == 0L) return false
    return runCatching {
      val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
      ks.containsAlias(alias(token))
    }.getOrDefault(false)
  }

  fun delete(token: Long) {
    if (token == 0L) return
    runCatching {
      val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
      if (ks.containsAlias(alias(token))) ks.deleteEntry(alias(token))
    }
  }

  /**
   * Generates a fresh EC P-256 keypair for [token] and returns its 65-byte SEC1
   * uncompressed public key (`0x04 || X(32) || Y(32)`), or null if generation failed.
   */
  fun generateKeyPair(token: Long): ByteArray? {
    if (token == 0L) return null
    delete(token)
    val pub = try {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        runCatching { generate(token, strongBox = true) }.getOrNull() ?: generate(token, strongBox = false)
      } else {
        generate(token, strongBox = false)
      }
    } catch (_: Exception) {
      return null
    }
    return encodeSec1Uncompressed(pub as? ECPublicKey ?: return null)
  }

  private fun generate(token: Long, strongBox: Boolean): java.security.PublicKey {
    val builder = KeyGenParameterSpec.Builder(alias(token), KeyProperties.PURPOSE_SIGN)
      .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
      .setDigests(KeyProperties.DIGEST_SHA256)
      .setUserAuthenticationRequired(true)
      .setInvalidatedByBiometricEnrollment(true)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
      builder.setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
      builder.setIsStrongBoxBacked(strongBox)
    }
    val kpg = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, ANDROID_KEYSTORE)
    kpg.initialize(builder.build())
    return kpg.generateKeyPair().public
  }

  /** Prepares a `SHA256withECDSA` [Signature] bound to [token]'s hardware key for BiometricPrompt.CryptoObject. */
  fun prepareSignature(token: Long): Signature? {
    if (token == 0L) return null
    return try {
      val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
      val key = ks.getKey(alias(token), null) as? PrivateKey ?: return null
      Signature.getInstance("SHA256withECDSA").apply { initSign(key) }
    } catch (_: KeyPermanentlyInvalidatedException) {
      delete(token)
      null
    } catch (_: Exception) {
      null
    }
  }

  /** Builds the exact message bytes verified by `desktop/src/unlock_key.rs::challenge_message`. */
  fun challengeMessage(sessionId: Long, nonce: ByteArray): ByteArray {
    val buf = ByteBuffer.allocate(DOMAIN_TAG.size + 8 + nonce.size).order(ByteOrder.LITTLE_ENDIAN)
    buf.put(DOMAIN_TAG)
    buf.putLong(sessionId)
    buf.put(nonce)
    return buf.array()
  }

  private fun encodeSec1Uncompressed(pub: ECPublicKey): ByteArray? {
    val w = pub.w ?: return null
    val x = toFixed32(w.affineX) ?: return null
    val y = toFixed32(w.affineY) ?: return null
    return ByteArray(65).apply {
      this[0] = 0x04
      System.arraycopy(x, 0, this, 1, 32)
      System.arraycopy(y, 0, this, 33, 32)
    }
  }

  private fun toFixed32(v: BigInteger): ByteArray? {
    val raw = v.toByteArray()
    return when {
      raw.size == 32 -> raw
      raw.size == 33 && raw[0] == 0.toByte() -> raw.copyOfRange(1, 33)
      raw.size < 32 -> ByteArray(32).apply { System.arraycopy(raw, 0, this, 32 - raw.size, raw.size) }
      else -> null
    }
  }
}
