package com.pcremote.app.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.pcremote.app.App
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * The PC's lock-screen PIN / password for "Unlock PC". Encrypted with an AES-256-GCM key that
 * lives in the Android Keystore (never leaves secure hardware where the phone has it), so
 * the prefs file only ever holds `iv || ciphertext`. The secret is never logged.
 *
 * Tied to the paired PC's name: after pairing a different PC it reads as "not set", so the
 * wrong password is never typed on another computer. Forgetting the PC deletes it (Prefs.savePc).
 */
object SecretStore {
  private const val ALIAS = "pcremote_unlock"
  private const val MAX_BYTES = 128 // protocol limit (PROTOCOL.md, UNLOCK)

  private fun key(): SecretKey {
    val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
    val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
    gen.init(
      KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
        .setKeySize(256)
        .build(),
    )
    return gen.generateKey()
  }

  /** True when a secret is saved for the currently paired PC. */
  fun has(): Boolean {
    val pc = App.instance.prefs.pc.value ?: return false
    val (_, forPc) = App.instance.prefs.unlockBlob() ?: return false
    return forPc == pc.name
  }

  /** Saves (or replaces) the secret. Returns false if it is empty, too long, or the Keystore failed. */
  fun save(secret: String): Boolean {
    val pc = App.instance.prefs.pc.value ?: return false
    val bytes = secret.toByteArray(Charsets.UTF_8)
    if (bytes.isEmpty() || bytes.size > MAX_BYTES) return false
    return try {
      val c = Cipher.getInstance("AES/GCM/NoPadding")
      c.init(Cipher.ENCRYPT_MODE, key()) // Keystore picks a fresh random IV
      val sealed = c.iv + c.doFinal(bytes)
      App.instance.prefs.saveUnlockBlob(Base64.encodeToString(sealed, Base64.NO_WRAP), pc.name)
      true
    } catch (_: Exception) {
      false
    } finally {
      bytes.fill(0)
    }
  }

  /**
   * The secret as UTF-8 bytes, or null if none is saved for this PC or it can't be decrypted
   * (e.g. the Keystore key was wiped by a phone reset). Callers should zero the array after use.
   */
  fun load(): ByteArray? {
    if (!has()) return null
    val (blob, _) = App.instance.prefs.unlockBlob() ?: return null
    return try {
      val raw = Base64.decode(blob, Base64.NO_WRAP)
      if (raw.size < 12 + 16) return null
      val c = Cipher.getInstance("AES/GCM/NoPadding")
      c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, raw, 0, 12))
      c.doFinal(raw, 12, raw.size - 12)
    } catch (_: Exception) {
      null
    }
  }

  fun clear() = App.instance.prefs.saveUnlockBlob(null, null)
}
