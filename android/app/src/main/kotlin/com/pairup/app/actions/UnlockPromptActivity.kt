package com.pairup.app.actions

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import com.pairup.app.App
import com.pairup.app.data.UnlockKeyStore
import com.pairup.app.net.Proto

/**
 * Lock-screen-capable activity launched when a paired Windows PC sends an `UNLOCK_CHALLENGE`.
 * Requires `BIOMETRIC_STRONG` bound to a hardware-backed EC P-256 `CryptoObject`.
 */
class UnlockPromptActivity : Activity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
      setShowWhenLocked(true)
      setTurnScreenOn(true)
    }

    val token = intent.getLongExtra(EXTRA_TOKEN, 0L)
    val sessionId = intent.getLongExtra(EXTRA_SESSION_ID, 0L)
    val nonce = intent.getByteArrayExtra(EXTRA_NONCE)
    if (token == 0L || sessionId == 0L || nonce == null || nonce.size != 32) {
      finish()
      return
    }

    val sig = UnlockKeyStore.prepareSignature(token)
    if (sig == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
      App.instance.conn.sendUnlockResponse(sessionId, Proto.UNLOCK_RESP_FAILED, ByteArray(0))
      finish()
      return
    }

    val pcName = App.instance.prefs.pc.value?.name ?: "your PC"
    val builder = BiometricPrompt.Builder(this)
      .setTitle("Unlock $pcName")
      .setSubtitle("Touch fingerprint sensor to sign in")
      .setNegativeButton("Cancel", mainExecutor) { _, _ ->
        App.instance.conn.sendUnlockResponse(sessionId, Proto.UNLOCK_RESP_CANCELLED, ByteArray(0))
        finish()
      }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
      builder.setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
    }

    builder.build().authenticate(
      BiometricPrompt.CryptoObject(sig),
      CancellationSignal(),
      mainExecutor,
      object : BiometricPrompt.AuthenticationCallback() {
        override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
          val okSig = result.cryptoObject?.signature
          val signed = runCatching {
            okSig?.update(UnlockKeyStore.challengeMessage(sessionId, nonce))
            okSig?.sign()
          }.getOrNull()
          if (signed != null && signed.isNotEmpty()) {
            App.instance.conn.sendUnlockResponse(sessionId, Proto.UNLOCK_RESP_SIGNED, signed)
          } else {
            App.instance.conn.sendUnlockResponse(sessionId, Proto.UNLOCK_RESP_FAILED, ByteArray(0))
          }
          finish()
        }

        override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
          App.instance.conn.sendUnlockResponse(sessionId, Proto.UNLOCK_RESP_CANCELLED, ByteArray(0))
          finish()
        }
      },
    )
  }

  companion object {
    private const val EXTRA_TOKEN = "token"
    private const val EXTRA_SESSION_ID = "session_id"
    private const val EXTRA_NONCE = "nonce"

    fun launch(context: Context, token: Long, sessionId: Long, nonce: ByteArray) {
      val i = Intent(context, UnlockPromptActivity::class.java).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
        putExtra(EXTRA_TOKEN, token)
        putExtra(EXTRA_SESSION_ID, sessionId)
        putExtra(EXTRA_NONCE, nonce)
      }
      context.startActivity(i)
    }
  }
}
