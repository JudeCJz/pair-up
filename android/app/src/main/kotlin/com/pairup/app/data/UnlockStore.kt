package com.pairup.app.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypts paired PC device keys at rest using an Android Keystore AES-256-GCM key.
 * (Legacy PIN/password storage for SendInput unlock was removed in favour of
 * NectarLink-style hardware-backed EC P-256 challenge-response in [UnlockKeyStore].)
 */
object UnlockStore {
  private const val DEVICE_KEY_ALIAS = "pairup_device_keys_v1"
  private const val KS_PREFIX = "ks:"
  private const val ANDROID_KEYSTORE = "AndroidKeyStore"
  private const val TRANSFORMATION = "AES/GCM/NoPadding"
  private const val IV_BYTES = 12
  private const val TAG_BITS = 128

  fun encryptDeviceKey(key: ByteArray): String? {
    if (key.isEmpty()) return null
    return try {
      val cipher = Cipher.getInstance(TRANSFORMATION)
      cipher.init(Cipher.ENCRYPT_MODE, getOrCreateDeviceKey())
      val iv = cipher.iv
      val encrypted = cipher.doFinal(key)
      val blob = ByteArray(iv.size + encrypted.size)
      System.arraycopy(iv, 0, blob, 0, iv.size)
      System.arraycopy(encrypted, 0, blob, iv.size, encrypted.size)
      KS_PREFIX + Base64.encodeToString(blob, Base64.NO_WRAP)
    } catch (_: Exception) {
      null
    }
  }

  fun decryptDeviceKey(stored: String): Pair<ByteArray, Boolean>? {
    if (stored.isEmpty()) return null
    if (!stored.startsWith(KS_PREFIX)) {
      val legacy = runCatching { Base64.decode(stored, Base64.NO_WRAP) }.getOrNull() ?: return null
      return legacy to true // needs migration to Keystore
    }
    return try {
      val blob = Base64.decode(stored.removePrefix(KS_PREFIX), Base64.NO_WRAP)
      if (blob.size <= IV_BYTES) return null
      val iv = blob.copyOfRange(0, IV_BYTES)
      val encrypted = blob.copyOfRange(IV_BYTES, blob.size)
      val cipher = Cipher.getInstance(TRANSFORMATION)
      cipher.init(Cipher.DECRYPT_MODE, getOrCreateDeviceKey(), GCMParameterSpec(TAG_BITS, iv))
      cipher.doFinal(encrypted) to false
    } catch (_: Exception) {
      null
    }
  }

  private fun getOrCreateDeviceKey(): SecretKey {
    val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
    (ks.getKey(DEVICE_KEY_ALIAS, null) as? SecretKey)?.let { return it }
    val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
    gen.init(
      KeyGenParameterSpec.Builder(DEVICE_KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
        .setKeySize(256)
        .build(),
    )
    return gen.generateKey()
  }
}
