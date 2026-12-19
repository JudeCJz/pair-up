package com.pcremote.app.actions

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts

/**
 * "Prove it's you" with the phone's own lock: fingerprint / face or the screen-lock PIN,
 * pattern or password. Platform APIs only (no androidx.biometric dependency):
 * - Android 11+ (API 30): BiometricPrompt with BIOMETRIC_WEAK | DEVICE_CREDENTIAL.
 * - Android 8-10: KeyguardManager's confirm-credential screen (it also offers the fingerprint).
 *
 * Create it in the Activity's onCreate (it registers an activity-result launcher, which must
 * happen before the Activity is started), then call [prompt].
 */
class DeviceAuth(private val activity: ComponentActivity) {
  enum class Result { OK, CANCELLED, UNAVAILABLE }

  private var pending: ((Result) -> Unit)? = null
  private val launcher = activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
    val cb = pending
    pending = null
    cb?.invoke(if (r.resultCode == Activity.RESULT_OK) Result.OK else Result.CANCELLED)
  }

  /** Shows the system prompt; [onResult] is called once, on the main thread. */
  fun prompt(title: String, subtitle: String?, onResult: (Result) -> Unit) {
    if (!available(activity)) return onResult(Result.UNAVAILABLE)
    var done = false
    val once: (Result) -> Unit = { if (!done) { done = true; onResult(it) } }
    if (Build.VERSION.SDK_INT >= 30) {
      try {
        val p = BiometricPrompt.Builder(activity)
          .setTitle(title)
          .apply { if (subtitle != null) setSubtitle(subtitle) }
          .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL)
          .build()
        p.authenticate(CancellationSignal(), activity.mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
          override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) = once(Result.OK)
          override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) = once(Result.CANCELLED)
          // onAuthenticationFailed = one unrecognised finger; the prompt stays open, nothing to do.
        })
        return
      } catch (_: Exception) {
        // Some OEM builds reject the combination: fall back to the confirm-credential screen.
      }
    }
    confirmCredential(title, subtitle, once)
  }

  @Suppress("DEPRECATION")
  private fun confirmCredential(title: String, subtitle: String?, onResult: (Result) -> Unit) {
    val km = activity.getSystemService(KeyguardManager::class.java)
    val intent = runCatching { km?.createConfirmDeviceCredentialIntent(title, subtitle) }.getOrNull()
      ?: return onResult(Result.UNAVAILABLE)
    pending = onResult
    try {
      launcher.launch(intent)
    } catch (_: Exception) {
      pending = null
      onResult(Result.UNAVAILABLE)
    }
  }

  companion object {
    /** True when the phone has a screen lock (PIN, pattern, password); without one we can't ask. */
    fun available(context: Context): Boolean =
      runCatching { context.getSystemService(KeyguardManager::class.java)?.isDeviceSecure == true }.getOrDefault(false)
  }
}
