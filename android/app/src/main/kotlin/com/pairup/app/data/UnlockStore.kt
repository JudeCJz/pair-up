package com.pairup.app.data

import android.content.SharedPreferences
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Stores the paired PC's Windows PIN/password encrypted with a hardware-backed Android Keystore
 * AES-256-GCM key (StrongBox preferred with fallback to regular TEE keystore).
 *
 * Security guards (adapted from NectarLink):
 * - Unlock key requires user authentication with a short window after DeviceAuth succeeds and
 *   is invalidated if a new biometric is enrolled.
 * - Per-PC rate limiting: 5 failures within 15 minutes locks unlock for 15 minutes.
 */
object UnlockStore {
  private const val KEY_ALIAS = "pairup_pc_unlock_v2"
  private const val LEGACY_KEY_ALIAS = "pairup_pc_unlock_v1"
  private const val DEVICE_KEY_ALIAS = "pairup_device_keys_v1"
  private const val KS_PREFIX = "ks:"
  private const val ANDROID_KEYSTORE = "AndroidKeyStore"
  private const val TRANSFORMATION = "AES/GCM/NoPadding"
  private const val IV_BYTES = 12
  private const val TAG_BITS = 128

  private const val MAX_FAILURES = 5
  private const val WINDOW_MS = 15L * 60_000L
  private const val LOCKOUT_MS = 15L * 60_000L
  private const val AUTH_TIMEOUT_SECS = 15

  private fun prefKey(token: Long) = "pcUnlock_$token"
  private fun failCountKey(token: Long) = "pcUnlockFails_$token"
  private fun failStartKey(token: Long) = "pcUnlockFailStart_$token"
  private fun lockUntilKey(token: Long) = "pcUnlockLockUntil_$token"

  fun hasSecret(sp: SharedPreferences, token: Long): Boolean =
    token != 0L && !sp.getString(prefKey(token), null).isNullOrEmpty()

  fun clearSecret(sp: SharedPreferences, token: Long) {
    if (token != 0L) {
      sp.edit()
        .remove(prefKey(token))
        .remove(failCountKey(token))
        .remove(failStartKey(token))
        .remove(lockUntilKey(token))
        .apply()
    }
  }

  /** Remaining lockout duration in milliseconds (0 if allowed). */
  fun lockoutRemainingMs(sp: SharedPreferences, token: Long, nowMs: Long = System.currentTimeMillis()): Long {
    if (token == 0L) return 0L
    val until = sp.getLong(lockUntilKey(token), 0L)
    return (until - nowMs).coerceAtLeast(0L)
  }

  /** Records a failed unlock attempt; locks out for 15 min after 5 failures in 15 min. */
  fun recordFailure(sp: SharedPreferences, token: Long, nowMs: Long = System.currentTimeMillis()) {
    if (token == 0L) return
    val start = sp.getLong(failStartKey(token), 0L)
    val inWindow = start > 0L && nowMs - start < WINDOW_MS
    val count = if (inWindow) sp.getInt(failCountKey(token), 0) + 1 else 1
    val newStart = if (inWindow) start else nowMs
    val ed = sp.edit().putInt(failCountKey(token), count).putLong(failStartKey(token), newStart)
    if (count >= MAX_FAILURES) {
      ed.putLong(lockUntilKey(token), nowMs + LOCKOUT_MS)
        .putInt(failCountKey(token), 0)
        .putLong(failStartKey(token), 0L)
    }
    ed.apply()
  }

  /** Clears failure counters after a successful unlock. */
  fun recordSuccess(sp: SharedPreferences, token: Long) {
    if (token == 0L) return
    sp.edit()
      .remove(failCountKey(token))
      .remove(failStartKey(token))
      .remove(lockUntilKey(token))
      .apply()
  }

  fun saveSecret(sp: SharedPreferences, token: Long, secret: String): Boolean {
    if (token == 0L || secret.isEmpty()) return false
    val plain = secret.toByteArray(Charsets.UTF_8)
    return try {
      val cipher = Cipher.getInstance(TRANSFORMATION)
      cipher.init(Cipher.ENCRYPT_MODE, getOrCreateUnlockKey())
      val iv = cipher.iv
      val encrypted = cipher.doFinal(plain)
      val blob = ByteArray(iv.size + encrypted.size)
      System.arraycopy(iv, 0, blob, 0, iv.size)
      System.arraycopy(encrypted, 0, blob, iv.size, encrypted.size)
      sp.edit().putString(prefKey(token), Base64.encodeToString(blob, Base64.NO_WRAP)).apply()
      recordSuccess(sp, token)
      true
    } catch (_: KeyPermanentlyInvalidatedException) {
      deleteKey(KEY_ALIAS)
      clearSecret(sp, token)
      false
    } catch (_: Exception) {
      false
    } finally {
      plain.fill(0)
    }
  }

  fun loadSecret(sp: SharedPreferences, token: Long): ByteArray? {
    if (token == 0L || lockoutRemainingMs(sp, token) > 0L) return null
    val encoded = sp.getString(prefKey(token), null) ?: return null
    val blob = runCatching { Base64.decode(encoded, Base64.NO_WRAP) }.getOrNull() ?: return null
    if (blob.size <= IV_BYTES) return null
    val iv = blob.copyOfRange(0, IV_BYTES)
    val encrypted = blob.copyOfRange(IV_BYTES, blob.size)
    // Try hardened v2 key first, then legacy v1 key (so existing saved PINs keep working).
    return try {
      decryptWith(KEY_ALIAS, iv, encrypted)
    } catch (_: KeyPermanentlyInvalidatedException) {
      deleteKey(KEY_ALIAS)
      clearSecret(sp, token)
      null
    } catch (_: Exception) {
      runCatching { decryptWith(LEGACY_KEY_ALIAS, iv, encrypted) }.getOrNull()
    }
  }

  private fun decryptWith(alias: String, iv: ByteArray, encrypted: ByteArray): ByteArray? {
    val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
    val key = ks.getKey(alias, null) as? SecretKey ?: return null
    val cipher = Cipher.getInstance(TRANSFORMATION)
    cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
    return cipher.doFinal(encrypted)
  }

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

  private fun deleteKey(alias: String) {
    runCatching {
      val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
      ks.deleteEntry(alias)
    }
  }

  private fun getOrCreateUnlockKey(): SecretKey {
    val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
    (ks.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
    // Try StrongBox first (API 28+), then fall back to standard TEE hardware keystore.
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
      runCatching { return generateUnlockKey(strongBox = true) }
    }
    return generateUnlockKey(strongBox = false)
  }

  private fun generateUnlockKey(strongBox: Boolean): SecretKey {
    val builder = KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
      .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
      .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
      .setKeySize(256)
      .setUserAuthenticationRequired(true)
      .setInvalidatedByBiometricEnrollment(true)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
      builder.setUserAuthenticationParameters(
        AUTH_TIMEOUT_SECS,
        KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL,
      )
    } else {
      @Suppress("DEPRECATION")
      builder.setUserAuthenticationValidityDurationSeconds(AUTH_TIMEOUT_SECS)
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
      builder.setIsStrongBoxBacked(strongBox)
    }
    val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
    gen.init(builder.build())
    return gen.generateKey()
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
