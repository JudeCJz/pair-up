package com.pairup.app.data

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
  /** v1.4.26: a PC game's gamepad rumble vibrates the phone. */
  val gameRumble: Boolean = true,
  val volumeKeysForSlides: Boolean = true,
)

/**
 * The paired PC. [token] is this phone's public id on that PC; [key] the AES-256 key agreed at
 * pairing (null = paired with an older, unencrypted version: pair again).
 */
class SavedPc(
  val host: String,
  val name: String,
  val token: Long,
  val key: ByteArray?,
  val relayId: String = "",
  val relayUrl: String = "",
) {
  fun copy(host: String = this.host, relayId: String = this.relayId, relayUrl: String = this.relayUrl) =
    SavedPc(host, name, token, key, relayId, relayUrl)
  override fun equals(other: Any?) = other is SavedPc &&
    other.host == host && other.token == token && other.name == name &&
    other.relayId == relayId && other.relayUrl == relayUrl
  override fun hashCode() = ((host.hashCode() * 31 + token.hashCode()) * 31 + relayId.hashCode()) * 31 + relayUrl.hashCode()
}

/** The laser pointer's look: [size] = diameter in 1/1000 of the PC screen's height. */
data class LaserStyle(val size: Int, val opacity: Float, val speed: Float, val color: Int, val ring: Boolean)

/** Small key-value settings in SharedPreferences, exposed as flows the UI observes. */
class Prefs(context: Context) {
  private val sp = context.getSharedPreferences("pairup", Context.MODE_PRIVATE)

  private val _settings = MutableStateFlow(readSettings())
  val settings: StateFlow<Settings> = _settings.asStateFlow()

  private val _pc = MutableStateFlow(readPc())
  /** The PC in use. Every other feature talks to this one. */
  val pc: StateFlow<SavedPc?> = _pc.asStateFlow()

  // v1.4.26: every paired PC (the current one included), so the phone can switch between them
  // without pairing again. Kept as JSON under "pcList"; MACs (Wake-on-LAN) travel with each PC.
  private val pcMacs = HashMap<Long, String>() // before _pcs: readPcList() fills it
  private val _pcs = MutableStateFlow(readPcList())
  val pcs: StateFlow<List<SavedPc>> = _pcs.asStateFlow()

  private fun readPcList(): List<SavedPc> {
    val raw = sp.getString("pcList", null)
    var migrated = false
    val list = raw?.let { s ->
      runCatching {
        val arr = org.json.JSONArray(s)
        (0 until arr.length()).mapNotNull { i ->
          val o = arr.optJSONObject(i) ?: return@mapNotNull null
          val keyRaw = o.optString("key").takeIf { it.isNotEmpty() } ?: return@mapNotNull null
          val (key, wasLegacy) = UnlockStore.decryptDeviceKey(keyRaw) ?: return@mapNotNull null
          if (wasLegacy) migrated = true
          val token = o.optLong("token")
          o.optString("mac").takeIf { it.isNotEmpty() }?.let { pcMacs[token] = it }
          SavedPc(o.optString("host"), o.optString("name"), token, key, o.optString("relayId"), o.optString("relayUrl"))
        }
      }.getOrNull()
    }.orEmpty()
    // First start with the list: it holds the one PC paired before.
    val cur = _pc.value
    val out = if (cur != null && list.none { it.token == cur.token }) list + cur else list
    if (migrated && out.isNotEmpty()) {
      // Scrub legacy plaintext Base64 keys immediately.
      val arr = org.json.JSONArray()
      out.forEach { p ->
        arr.put(org.json.JSONObject().apply {
          put("host", p.host); put("name", p.name); put("token", p.token)
          put("key", p.key?.let { UnlockStore.encryptDeviceKey(it) ?: android.util.Base64.encodeToString(it, android.util.Base64.NO_WRAP) } ?: "")
          put("relayId", p.relayId); put("relayUrl", p.relayUrl)
          put("mac", pcMacs[p.token] ?: "")
        })
      }
      sp.edit().putString("pcList", arr.toString()).apply()
    }
    return out
  }

  private fun writePcList(list: List<SavedPc>) {
    _pcs.value = list
    val arr = org.json.JSONArray()
    list.forEach { p ->
      arr.put(org.json.JSONObject().apply {
        put("host", p.host); put("name", p.name); put("token", p.token)
        put("key", p.key?.let { UnlockStore.encryptDeviceKey(it) ?: android.util.Base64.encodeToString(it, android.util.Base64.NO_WRAP) } ?: "")
        put("relayId", p.relayId); put("relayUrl", p.relayUrl)
        put("mac", pcMacs[p.token] ?: "")
      })
    }
    sp.edit().putString("pcList", arr.toString()).apply()
  }

  /** Makes another saved PC the one in use (the caller reconnects). */
  fun switchPc(token: Long) {
    val target = _pcs.value.firstOrNull { it.token == token } ?: return
    if (_pc.value?.token == token) return
    savePc(target)
    savePcMac(pcMacs[token])
  }

  /**
   * Forgets a saved PC. Forgetting the one in use moves on to the next saved PC (returned, so
   * the caller can connect to it), or leaves none.
   */
  fun forgetPc(token: Long): SavedPc? {
    pcMacs.remove(token)
    UnlockStore.clearSecret(sp, token)
    val wasCurrent = _pc.value?.token == token
    writePcList(_pcs.value.filterNot { it.token == token })
    if (!wasCurrent) return _pc.value
    savePc(null)
    val next = _pcs.value.firstOrNull() ?: return null
    switchPc(next.token)
    return _pc.value
  }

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
    gameRumble = sp.getBoolean("gameRumble", true),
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
      .putBoolean("gameRumble", s.gameRumble)
      .putBoolean("volumeKeysForSlides", s.volumeKeysForSlides)
      .apply()
  }

  private fun readPc(): SavedPc? {
    val host = sp.getString("pcHost", null) ?: return null
    val keyRaw = sp.getString("pcKey", null) ?: return null
    val (key, wasLegacy) = UnlockStore.decryptDeviceKey(keyRaw) ?: return null
    if (wasLegacy) {
      UnlockStore.encryptDeviceKey(key)?.let { enc ->
        sp.edit().putString("pcKey", enc).apply()
      }
    }
    return SavedPc(
      host,
      sp.getString("pcName", host) ?: host,
      sp.getLong("pcToken", 0),
      key,
      sp.getString("pcRelayId", "") ?: "",
      sp.getString("pcRelayUrl", "") ?: "",
    )
  }

  fun savePc(pc: SavedPc?) {
    // v1.4 A: the MAC and the unlock secret belong to the PC that was paired: a new pairing
    // (new token) relearns the MAC from its first PONG; forgetting the PC drops the secret.
    val old = _pc.value
    if (pc == null || old == null || pc.token != old.token) savePcMac(null)
    // /v1.4 A
    val merged = if (pc != null && old != null && (pc.token == old.token || pc.name.equals(old.name, ignoreCase = true))) {
      pc.copy(
        relayId = pc.relayId.ifEmpty { old.relayId },
        relayUrl = pc.relayUrl.ifEmpty { old.relayUrl },
      )
    } else {
      pc
    }
    _pc.value = merged
    _unlockSecretSet.value = UnlockStore.hasSecret(sp, merged?.token ?: 0L)
    // v1.4.26: keep the saved list in step. A re-pairing of the same PC (same name, new token)
    // replaces its entry instead of adding a second one.
    if (merged != null) {
      val list = _pcs.value
      val i = list.indexOfFirst { it.token == merged.token }.takeIf { it >= 0 }
        ?: list.indexOfFirst { old != null && it.token == old.token && it.name.equals(merged.name, ignoreCase = true) }.takeIf { it >= 0 }
      writePcList(if (i != null) list.toMutableList().apply { set(i, merged) } else list + merged)
    } else if (old != null) {
      writePcList(_pcs.value.filterNot { it.token == old.token })
    }
    sp.edit().apply {
      if (merged == null) remove("pcHost").remove("pcName").remove("pcToken").remove("pcKey").remove("pcRelayId").remove("pcRelayUrl")
      else putString("pcHost", merged.host).putString("pcName", merged.name).putLong("pcToken", merged.token)
        .putString("pcKey", merged.key?.let { UnlockStore.encryptDeviceKey(it) ?: android.util.Base64.encodeToString(it, android.util.Base64.NO_WRAP) })
        .putString("pcRelayId", merged.relayId)
        .putString("pcRelayUrl", merged.relayUrl)
    }.apply()
  }

  fun savePcRelay(relayId: String, relayUrl: String) {
    val cur = _pc.value ?: return
    if (cur.relayId == relayId && cur.relayUrl == relayUrl) return
    savePc(cur.copy(relayId = relayId, relayUrl = relayUrl))
  }

  // v1.4 A prefs: Wake-on-LAN MAC, app lock, PC unlock, speaker boost.
  // Separate from [Settings] so other agents' Settings fields never conflict with these.

  private val _pcMac = MutableStateFlow(sp.getString("pcMac", null))
  /** The paired PC's LAN MAC as "AA:BB:CC:DD:EE:FF", learned from PONG; null until connected once. */
  val pcMac: StateFlow<String?> = _pcMac.asStateFlow()

  fun savePcMac(mac: String?) {
    if (_pcMac.value == mac) return
    _pcMac.value = mac
    // Remembered per PC; a null here only clears the current slot (switching / re-pairing), the
    // saved PC keeps its MAC until it is forgotten.
    val cur = _pc.value
    if (mac != null && cur != null && pcMacs[cur.token] != mac) {
      pcMacs[cur.token] = mac
      writePcList(_pcs.value)
    }
    sp.edit().apply { if (mac == null) remove("pcMac") else putString("pcMac", mac) }.apply()
  }

  private val _appLock = MutableStateFlow(sp.getBoolean("appLock", false))
  /** "Lock the app": fingerprint or screen lock on cold start and after 30 s in the background. */
  val appLock: StateFlow<Boolean> = _appLock.asStateFlow()
  fun setAppLock(on: Boolean) { _appLock.value = on; sp.edit().putBoolean("appLock", on).apply() }

  private val _phoneNameOverride = MutableStateFlow(sp.getString("phoneNameOverride", "") ?: "")
  /** Custom display name for this phone (blank = use Android device name). */
  val phoneNameOverride: StateFlow<String> = _phoneNameOverride.asStateFlow()
  fun setPhoneNameOverride(name: String) {
    val clean = name.trim().take(60)
    _phoneNameOverride.value = clean
    sp.edit().putString("phoneNameOverride", clean).apply()
  }

  private val _clipShareEnabled = MutableStateFlow(sp.getBoolean("clipShareEnabled", true))
  /** Allow sending this phone's clipboard text to the paired PC. */
  val clipShareEnabled: StateFlow<Boolean> = _clipShareEnabled.asStateFlow()
  fun setClipShareEnabled(on: Boolean) { _clipShareEnabled.value = on; sp.edit().putBoolean("clipShareEnabled", on).apply() }

  private val _clipAcceptEnabled = MutableStateFlow(sp.getBoolean("clipAcceptEnabled", true))
  /** Allow receiving clipboard text from the paired PC. */
  val clipAcceptEnabled: StateFlow<Boolean> = _clipAcceptEnabled.asStateFlow()
  fun setClipAcceptEnabled(on: Boolean) { _clipAcceptEnabled.value = on; sp.edit().putBoolean("clipAcceptEnabled", on).apply() }

  private val _linksFromPcEnabled = MutableStateFlow(sp.getBoolean("linksFromPcEnabled", true))
  /** Allow opening links sent from the paired PC. */
  val linksFromPcEnabled: StateFlow<Boolean> = _linksFromPcEnabled.asStateFlow()
  fun setLinksFromPcEnabled(on: Boolean) { _linksFromPcEnabled.value = on; sp.edit().putBoolean("linksFromPcEnabled", on).apply() }

  private val _awayMode = MutableStateFlow(sp.getBoolean("awayMode", true))
  /** Allow connecting over mobile data / internet relay when away from Wi-Fi. */
  val awayMode: StateFlow<Boolean> = _awayMode.asStateFlow()
  fun setAwayMode(on: Boolean) { _awayMode.value = on; sp.edit().putBoolean("awayMode", on).apply() }

  private val _usbOnly = MutableStateFlow(sp.getBoolean("usbOnly", false))
  /** Connect to PCs only through a USB cable. */
  val usbOnly: StateFlow<Boolean> = _usbOnly.asStateFlow()
  fun setUsbOnly(on: Boolean) { _usbOnly.value = on; sp.edit().putBoolean("usbOnly", on).apply() }

  private val _knownNetworksOnly = MutableStateFlow(sp.getBoolean("knownNetworksOnly", false))
  /** Search for PCs automatically only on Wi-Fi networks where one was reached before. */
  val knownNetworksOnly: StateFlow<Boolean> = _knownNetworksOnly.asStateFlow()
  fun setKnownNetworksOnly(on: Boolean) { _knownNetworksOnly.value = on; sp.edit().putBoolean("knownNetworksOnly", on).apply() }

  private val _knownNetworks = MutableStateFlow(sp.getStringSet("knownNetworks", emptySet())?.toSet() ?: emptySet())
  val knownNetworks: StateFlow<Set<String>> = _knownNetworks.asStateFlow()
  fun recordKnownNetwork(key: String) {
    if (key.isBlank() || key in _knownNetworks.value) return
    val next = _knownNetworks.value + key
    _knownNetworks.value = next
    sp.edit().putStringSet("knownNetworks", next).apply()
  }
  fun clearKnownNetworks() {
    _knownNetworks.value = emptySet()
    sp.edit().remove("knownNetworks").apply()
  }

  private val _stopLookingMinutes = MutableStateFlow(sp.getInt("stopLookingMinutes", 0))
  /** Minutes before stopping background discovery (0 = Never stop). */
  val stopLookingMinutes: StateFlow<Int> = _stopLookingMinutes.asStateFlow()
  fun setStopLookingMinutes(mins: Int) {
    _stopLookingMinutes.value = mins
    sp.edit().putInt("stopLookingMinutes", mins).apply()
  }

  private val _customRelays = MutableStateFlow(
    (sp.getString("customRelays", "") ?: "").split('\n').map { it.trim() }.filter { it.isNotEmpty() },
  )
  val customRelays: StateFlow<List<String>> = _customRelays.asStateFlow()
  fun addCustomRelay(url: String) {
    val clean = url.trim()
    if (clean.isEmpty() || clean in _customRelays.value) return
    val next = _customRelays.value + clean
    _customRelays.value = next
    sp.edit().putString("customRelays", next.joinToString("\n")).apply()
  }
  fun removeCustomRelay(url: String) {
    val next = _customRelays.value.filterNot { it == url }
    _customRelays.value = next
    sp.edit().putString("customRelays", next.joinToString("\n")).apply()
  }

  private val _unlockSecretSet = MutableStateFlow(UnlockStore.hasSecret(sp, _pc.value?.token ?: 0L))
  val unlockSecretSet: StateFlow<Boolean> = _unlockSecretSet.asStateFlow()

  fun refreshUnlockSecret() {
    _unlockSecretSet.value = UnlockStore.hasSecret(sp, _pc.value?.token ?: 0L)
  }

  fun saveUnlockSecret(secret: String): Boolean {
    val tok = _pc.value?.token ?: return false
    val ok = UnlockStore.saveSecret(sp, tok, secret)
    _unlockSecretSet.value = UnlockStore.hasSecret(sp, tok)
    return ok
  }

  fun loadUnlockSecret(): ByteArray? = _pc.value?.token?.let { UnlockStore.loadSecret(sp, it) }

  fun clearUnlockSecret() {
    val tok = _pc.value?.token ?: return
    UnlockStore.clearSecret(sp, tok)
    _unlockSecretSet.value = false
  }

  fun unlockLockoutRemainingMs(): Long = _pc.value?.token?.let { UnlockStore.lockoutRemainingMs(sp, it) } ?: 0L
  fun recordUnlockFailure() { _pc.value?.token?.let { UnlockStore.recordFailure(sp, it) } }
  fun recordUnlockSuccess() { _pc.value?.token?.let { UnlockStore.recordSuccess(sp, it) } }

  // v1.4.1 boost: real software gain in percent (100 = off .. 400), replaces 1.4.0's
  // "speakerBoostDb" (LoudnessEnhancer). First read migrates that old setting: 6 dB -> 200 %, 12 dB -> 400 %.
  private val _speakerBoostPct = MutableStateFlow(
    sp.getInt("speakerBoostPct", -1).let { p ->
      if (p >= 0) p
      else (Math.round(Math.pow(10.0, sp.getInt("speakerBoostDb", 0).coerceIn(0, 12) / 20.0) * 10.0) * 10).toInt()
    }.coerceIn(100, 400),
  )
  /** Phone-speaker gain in %, 100 (untouched) to 400. Read live by SpeakerService. */
  val speakerBoostPct: StateFlow<Int> = _speakerBoostPct.asStateFlow()
  fun setSpeakerBoostPct(percent: Int) {
    val v = percent.coerceIn(100, 400)
    if (_speakerBoostPct.value == v) return
    _speakerBoostPct.value = v
    sp.edit().putInt("speakerBoostPct", v).apply()
  }
  // /v1.4.1 boost

  private val _gamepadOverlayOpacity = MutableStateFlow(sp.getFloat("gamepad_overlay_opacity", 0.7f).coerceIn(0.2f, 1.0f))
  val gamepadOverlayOpacity: StateFlow<Float> = _gamepadOverlayOpacity.asStateFlow()
  fun setGamepadOverlayOpacity(opacity: Float) {
    val v = opacity.coerceIn(0.2f, 1.0f)
    if (_gamepadOverlayOpacity.value == v) return
    _gamepadOverlayOpacity.value = v
    sp.edit().putFloat("gamepad_overlay_opacity", v).apply()
  }

  /** Both file pages (PC files, phone storage): grid instead of list. */
  private val _fileGrid = MutableStateFlow(
    sp.getBoolean("fileGrid", context.getSharedPreferences("file_browser", Context.MODE_PRIVATE).getBoolean("grid_view", false)),
  )
  val fileGrid: StateFlow<Boolean> = _fileGrid.asStateFlow()
  fun setFileGrid(on: Boolean) { _fileGrid.value = on; sp.edit().putBoolean("fileGrid", on).apply() }

  /** Pages in the bottom bar, in order, without More (always last). All others are in More. */
  private val _mainTabs = MutableStateFlow(normalizeTabs(sp.getString("main_tabs", null)?.split(',') ?: MAIN_TABS_DEFAULT))
  val mainTabs: StateFlow<List<String>> = _mainTabs.asStateFlow()
  fun setMainTabs(keys: List<String>) {
    _mainTabs.value = normalizeTabs(keys)
    sp.edit().putString("main_tabs", _mainTabs.value.joinToString(",")).apply()
  }

  /** The tools in the More tab: a list instead of tiles. */
  private val _moreList = MutableStateFlow(sp.getBoolean("moreList", false))
  val moreList: StateFlow<Boolean> = _moreList.asStateFlow()
  fun setMoreList(on: Boolean) { _moreList.value = on; sp.edit().putBoolean("moreList", on).apply() }

  /** How much louder the PC's microphone is played (1 = as it is). */
  private val _micGain = MutableStateFlow(sp.getFloat("micGain", 2f).coerceIn(1f, 8f))
  val micGain: StateFlow<Float> = _micGain.asStateFlow()
  fun setMicGain(v: Float) { _micGain.value = v; sp.edit().putFloat("micGain", v).apply() }

  private val _moreOrder = MutableStateFlow(normalizeMoreOrder(sp.getString("more_order", null)))
  val moreOrder: StateFlow<List<String>> = _moreOrder.asStateFlow()
  fun setMoreOrder(order: List<String>) {
    val norm = normalizeMoreOrder(order.joinToString(","))
    _moreOrder.value = norm
    sp.edit().putString("more_order", norm.joinToString(",")).apply()
  }

  private val _moreHidden = MutableStateFlow(
    sp.getString("more_hidden", null)?.split(',')?.filter { it in MORE_ITEM_LABELS }?.toSet().orEmpty(),
  )
  val moreHidden: StateFlow<Set<String>> = _moreHidden.asStateFlow()
  fun setMoreHidden(key: String, hidden: Boolean) {
    if (key !in MORE_ITEM_LABELS) return
    val next = if (hidden) _moreHidden.value + key else _moreHidden.value - key
    _moreHidden.value = next
    sp.edit().putString("more_hidden", next.joinToString(",")).apply()
  }
  fun resetMoreHidden() {
    _moreHidden.value = emptySet()
    sp.edit().remove("more_hidden").apply()
  }
  // /v1.4 A prefs

  private val _laser = MutableStateFlow(
    LaserStyle(
      size = sp.getInt("laserSize", 220), opacity = sp.getFloat("laserOpacity", 0.35f),
      speed = sp.getFloat("laserSpeed", 1f), color = sp.getInt("laserColor", 0), ring = sp.getBoolean("laserRing", false),
    ),
  )
  val laser: StateFlow<LaserStyle> = _laser.asStateFlow()
  fun setLaser(v: LaserStyle) {
    _laser.value = v
    sp.edit().putInt("laserSize", v.size).putFloat("laserOpacity", v.opacity).putFloat("laserSpeed", v.speed)
      .putInt("laserColor", v.color).putBoolean("laserRing", v.ring).apply()
  }

  /** Terminal: commands kept as one-tap buttons. */
  private val _commands = MutableStateFlow(readStrings("termCommands"))
  val commands: StateFlow<List<String>> = _commands.asStateFlow()
  fun setCommands(list: List<String>) { _commands.value = list; writeStrings("termCommands", list) }

  /** Terminal: every key goes to the PC at once (menus, completion), not a line on Enter. */
  var termLive: Boolean
    get() = sp.getBoolean("termLive", true)
    set(v) = sp.edit().putBoolean("termLive", v).apply()
  var askedNotifications: Boolean
    get() = sp.getBoolean("askedNotifications", false)
    set(v) = sp.edit().putBoolean("askedNotifications", v).apply()
  var updateCheckedAt: Long
    get() = sp.getLong("updateCheckedAt", 0L)
    set(v) = sp.edit().putLong("updateCheckedAt", v).apply()
  var updateSkipped: String
    get() = sp.getString("updateSkipped", "") ?: ""
    set(v) = sp.edit().putString("updateSkipped", v).apply()
  private val _autoUpdate = MutableStateFlow(sp.getBoolean("autoUpdate", true))
  val autoUpdate: StateFlow<Boolean> = _autoUpdate.asStateFlow()
  fun setAutoUpdate(on: Boolean) { _autoUpdate.value = on; sp.edit().putBoolean("autoUpdate", on).apply() }

  private fun readStrings(key: String): List<String> = runCatching {
    val a = org.json.JSONArray(sp.getString(key, "[]"))
    List(a.length()) { a.getString(it) }
  }.getOrDefault(emptyList())

  private fun writeStrings(key: String, list: List<String>) =
    sp.edit().putString(key, org.json.JSONArray(list).toString()).apply()

  // Top header power bar: button order and which buttons are hidden (Settings > Power bar).
  private val _powerOrder = MutableStateFlow(normalizePowerOrder(sp.getString("power_order", null)))
  val powerOrder: StateFlow<List<String>> = _powerOrder.asStateFlow()
  fun setPowerOrder(order: List<String>) {
    val norm = normalizePowerOrder(order.joinToString(","))
    _powerOrder.value = norm
    sp.edit().putString("power_order", norm.joinToString(",")).apply()
  }

  private val _powerHidden = MutableStateFlow(
    sp.getString("power_hidden", null)?.split(',')?.filter { it in POWER_ITEM_LABELS }?.toSet().orEmpty(),
  )
  val powerHidden: StateFlow<Set<String>> = _powerHidden.asStateFlow()
  fun setPowerHidden(key: String, hidden: Boolean) {
    if (key !in POWER_ITEM_LABELS) return
    val next = if (hidden) _powerHidden.value + key else _powerHidden.value - key
    _powerHidden.value = next
    sp.edit().putString("power_hidden", next.joinToString(",")).apply()
  }
  fun resetPowerBar() {
    _powerOrder.value = POWER_ITEMS_DEFAULT
    _powerHidden.value = emptySet()
    sp.edit().remove("power_order").remove("power_hidden").apply()
  }

  companion object {
    val MAIN_TABS_DEFAULT = listOf("touchpad", "screen", "files", "chat")

    /** With More there are six. */
    const val MAX_TABS = 5

    fun normalizeTabs(keys: List<String>): List<String> =
      keys.filter { it in MORE_ITEM_LABELS }.distinct().take(MAX_TABS).ifEmpty { MAIN_TABS_DEFAULT }

    val MORE_ITEMS_DEFAULT = listOf(
      "touchpad",
      "screen",
      "files",
      "screenshot",
      "pc_camera",
      "gamepad",
      "slides",
      "media",
      "phone_storage",
      "speaker",
      "clipboard",
      "macros",
      "tasks",
      "windows",
      "mixer",
      "terminal",
      "webcam",
      "voice",
      "chat",
    )

    val MORE_ITEM_LABELS = mapOf(
      "touchpad" to "Touchpad",
      "screen" to "Display",
      "files" to "PC files",
      "screenshot" to "Take screenshot",
      "pc_camera" to "PC camera",
      "gamepad" to "Gamepad",
      "slides" to "Slides & laser",
      "media" to "Media controls",
      "phone_storage" to "Phone storage",
      "speaker" to "Phone as speaker",
      "clipboard" to "Clipboard",
      "macros" to "Macros",
      "tasks" to "Task manager",
      "windows" to "Windows & apps",
      "mixer" to "Volume mixer",
      "terminal" to "Terminal",
      "webcam" to "Webcam",
      "voice" to "Microphone & voice",
      "chat" to "Chat with PC and AI",
    )

    private fun normalizeMoreOrder(raw: String?): List<String> {
      val parsed = raw?.split(',')?.filter { it in MORE_ITEM_LABELS }.orEmpty()
      val seen = HashSet<String>(parsed.size)
      val out = ArrayList<String>(MORE_ITEMS_DEFAULT.size)
      for (k in parsed) if (seen.add(k)) out.add(k)
      for (k in MORE_ITEMS_DEFAULT) if (seen.add(k)) out.add(k)
      return out
    }

    val POWER_ITEMS_DEFAULT = listOf("lock", "screen_off", "sleep", "sign_out", "restart", "shutdown")

    val POWER_ITEM_LABELS = mapOf(
      "lock" to "Lock / Unlock",
      "screen_off" to "Screen off",
      "sleep" to "Sleep",
      "sign_out" to "Sign out",
      "restart" to "Restart",
      "shutdown" to "Shut down",
    )

    private fun normalizePowerOrder(raw: String?): List<String> {
      val parsed = raw?.split(',')?.filter { it in POWER_ITEM_LABELS }.orEmpty()
      val seen = HashSet<String>(parsed.size)
      val out = ArrayList<String>(POWER_ITEMS_DEFAULT.size)
      for (k in parsed) if (seen.add(k)) out.add(k)
      for (k in POWER_ITEMS_DEFAULT) if (seen.add(k)) out.add(k)
      return out
    }
  }
}
