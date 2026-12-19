package com.pcremote.app.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class Settings(
  val pointerSpeed: Float = 1.0f,
  val acceleration: Boolean = true,
  val scrollSpeed: Float = 1.0f,
  val reverseScroll: Boolean = false,
  val tapToClick: Boolean = true,
  val haptics: Boolean = true,
  val keepScreenOn: Boolean = true,
  /** 0 = follow system, 1 = light, 2 = dark. */
  val theme: Int = 0,
  val tiltSteering: Boolean = false,
  val volumeKeysForSlides: Boolean = true,
)

/**
 * The paired PC. [token] is this phone's public id on that PC; [key] the AES-256 key agreed at
 * pairing (null = paired with an older, unencrypted version: pair again).
 */
class SavedPc(val host: String, val name: String, val token: Long, val key: ByteArray?) {
  fun copy(host: String = this.host) = SavedPc(host, name, token, key)
  override fun equals(other: Any?) = other is SavedPc && other.host == host && other.token == token && other.name == name
  override fun hashCode() = host.hashCode() * 31 + token.hashCode()
}

/** Small key-value settings in SharedPreferences, exposed as flows the UI observes. */
class Prefs(context: Context) {
  private val sp = context.getSharedPreferences("pcremote", Context.MODE_PRIVATE)

  private val _settings = MutableStateFlow(readSettings())
  val settings: StateFlow<Settings> = _settings.asStateFlow()

  private val _pc = MutableStateFlow(readPc())
  val pc: StateFlow<SavedPc?> = _pc.asStateFlow()

  private fun readSettings() = Settings(
    pointerSpeed = sp.getFloat("pointerSpeed", 1.0f),
    acceleration = sp.getBoolean("acceleration", true),
    scrollSpeed = sp.getFloat("scrollSpeed", 1.0f),
    reverseScroll = sp.getBoolean("reverseScroll", false),
    tapToClick = sp.getBoolean("tapToClick", true),
    haptics = sp.getBoolean("haptics", true),
    keepScreenOn = sp.getBoolean("keepScreenOn", true),
    theme = sp.getInt("theme", 0),
    tiltSteering = sp.getBoolean("tiltSteering", false),
    volumeKeysForSlides = sp.getBoolean("volumeKeysForSlides", true),
  )

  fun update(change: (Settings) -> Settings) {
    val s = change(_settings.value)
    _settings.value = s
    sp.edit()
      .putFloat("pointerSpeed", s.pointerSpeed)
      .putBoolean("acceleration", s.acceleration)
      .putFloat("scrollSpeed", s.scrollSpeed)
      .putBoolean("reverseScroll", s.reverseScroll)
      .putBoolean("tapToClick", s.tapToClick)
      .putBoolean("haptics", s.haptics)
      .putBoolean("keepScreenOn", s.keepScreenOn)
      .putInt("theme", s.theme)
      .putBoolean("tiltSteering", s.tiltSteering)
      .putBoolean("volumeKeysForSlides", s.volumeKeysForSlides)
      .apply()
  }

  private fun readPc(): SavedPc? {
    val host = sp.getString("pcHost", null) ?: return null
    // Pairings from before encryption have no key: treat as unpaired so the app asks to pair again.
    val key = sp.getString("pcKey", null)?.let { android.util.Base64.decode(it, android.util.Base64.NO_WRAP) } ?: return null
    return SavedPc(host, sp.getString("pcName", host) ?: host, sp.getLong("pcToken", 0), key)
  }

  fun savePc(pc: SavedPc?) {
    _pc.value = pc
    sp.edit().apply {
      if (pc == null) remove("pcHost").remove("pcName").remove("pcToken").remove("pcKey")
      else putString("pcHost", pc.host).putString("pcName", pc.name).putLong("pcToken", pc.token)
        .putString("pcKey", pc.key?.let { android.util.Base64.encodeToString(it, android.util.Base64.NO_WRAP) })
    }.apply()
  }
}
