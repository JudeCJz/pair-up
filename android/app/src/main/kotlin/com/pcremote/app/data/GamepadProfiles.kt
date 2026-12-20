package com.pcremote.app.data

import android.content.Context
import com.pcremote.app.App
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * Where one gamepad piece sits (v1.4.1): its centre as fractions of the pad area ([x] of the width,
 * [y] of the height) and its height as a fraction of the pad area's height ([size]). Fractions, so
 * a layout survives other screen sizes and rotation.
 */
data class PieceSpot(val x: Float, val y: Float, val size: Float)

/** A named gamepad layout. [spots] holds only the pieces the user moved; the rest use the defaults. */
data class GamepadProfile(val id: String, val name: String, val spots: Map<String, PieceSpot> = emptyMap())

data class GamepadProfilesState(val profiles: List<GamepadProfile>, val currentId: String) {
  val current: GamepadProfile get() = profiles.firstOrNull { it.id == currentId } ?: profiles.first()
}

/**
 * Gamepad layout profiles, kept in SharedPreferences "gamepad_profiles" as one JSON string:
 * `{"v":1,"current":"<id>","profiles":[{"id":"…","name":"Default","pieces":{"a":{"x":0.8,"y":0.6,"s":0.16},…}}]}`.
 * There is always at least one profile; the current one is remembered across restarts.
 */
object GamepadProfiles {
  private const val KEY = "data"
  private const val MAX_NAME = 24
  private val sp by lazy { App.instance.getSharedPreferences("gamepad_profiles", Context.MODE_PRIVATE) }

  private val _state by lazy { MutableStateFlow(load()) }
  val state: StateFlow<GamepadProfilesState> by lazy { _state.asStateFlow() }

  fun select(id: String) {
    val s = _state.value
    if (s.currentId == id || s.profiles.none { it.id == id }) return
    commit(s.copy(currentId = id))
  }

  /** New profile with the default layout; it becomes the current one. */
  fun create(name: String): String {
    val s = _state.value
    val p = GamepadProfile(UUID.randomUUID().toString(), uniqueName(name, s.profiles))
    commit(GamepadProfilesState(s.profiles + p, p.id))
    return p.id
  }

  /** Copy of a profile ("Racing copy"); the copy becomes the current one. */
  fun duplicate(id: String): String? {
    val s = _state.value
    val src = s.profiles.firstOrNull { it.id == id } ?: return null
    val p = src.copy(id = UUID.randomUUID().toString(), name = uniqueName(src.name.take(MAX_NAME - 5) + " copy", s.profiles))
    val i = s.profiles.indexOf(src)
    commit(GamepadProfilesState(s.profiles.toMutableList().apply { add(i + 1, p) }, p.id))
    return p.id
  }

  fun rename(id: String, name: String) {
    val s = _state.value
    val others = s.profiles.filterNot { it.id == id }
    commit(s.copy(profiles = s.profiles.map { if (it.id == id) it.copy(name = uniqueName(name, others)) else it }))
  }

  /** Deletes a profile, never the last one. Returns false if it was the last. */
  fun delete(id: String): Boolean {
    val s = _state.value
    if (s.profiles.size <= 1) return false
    val i = s.profiles.indexOfFirst { it.id == id }
    if (i < 0) return false
    val left = s.profiles.filterNot { it.id == id }
    val cur = if (s.currentId == id) left[(i - 1).coerceAtLeast(0)].id else s.currentId
    commit(GamepadProfilesState(left, cur))
    return true
  }

  fun saveSpots(id: String, spots: Map<String, PieceSpot>) {
    val s = _state.value
    if (s.profiles.none { it.id == id }) return
    commit(s.copy(profiles = s.profiles.map { if (it.id == id) it.copy(spots = spots) else it }))
  }

  /** "Profile N" with the first N not used yet. */
  fun nextName(): String {
    val used = _state.value.profiles.map { it.name.lowercase() }.toSet()
    return generateSequence(2) { it + 1 }.map { "Profile $it" }.first { it.lowercase() !in used }
  }

  /**
   * The layout saved by 1.4.0 and older (groups "lsh", "ls", "dp", "rsh", "face", "rs" as
   * [dx, dy, scale]), handed out once so the screen can convert it into the Default profile with
   * the real screen shape. Returns (profile id, groups) or null if there is nothing to migrate.
   */
  fun takeLegacy(): Pair<String, Map<String, FloatArray>>? {
    val forId = sp.getString("legacyFor", null) ?: return null
    sp.edit().remove("legacyFor").apply()
    val old = App.instance.getSharedPreferences("gamepad_layout", Context.MODE_PRIVATE)
    val raw = old.getString("layout", "").orEmpty()
    old.edit().remove("layout").apply()
    val groups = raw.split(';').mapNotNull { e ->
      val parts = e.split(':')
      if (parts.size != 2) return@mapNotNull null
      val n = parts[1].split(',').mapNotNull { it.toFloatOrNull() }
      if (n.size != 3 || n.any { it.isNaN() || it.isInfinite() }) return@mapNotNull null
      parts[0] to floatArrayOf(n[0], n[1], n[2])
    }.toMap()
    if (groups.isEmpty() || _state.value.profiles.none { it.id == forId }) return null
    return forId to groups
  }

  private fun uniqueName(wanted: String, among: List<GamepadProfile>): String {
    val base = wanted.trim().replace(Regex("\\s+"), " ").take(MAX_NAME).ifEmpty { "Profile" }
    val used = among.map { it.name.lowercase() }.toSet()
    if (base.lowercase() !in used) return base
    return generateSequence(2) { it + 1 }.map { "${base.take(MAX_NAME - 3)} $it" }.first { it.lowercase() !in used }
  }

  private fun commit(s: GamepadProfilesState) {
    _state.value = s
    sp.edit().putString(KEY, toJson(s)).apply()
  }

  private fun load(): GamepadProfilesState {
    sp.getString(KEY, null)?.let { raw -> runCatching { fromJson(raw) }.getOrNull()?.let { return it } }
    // First start with profiles: one "Default" profile; an old saved layout is converted later.
    val def = GamepadProfile(UUID.randomUUID().toString(), "Default")
    val s = GamepadProfilesState(listOf(def), def.id)
    val hadLegacy = App.instance.getSharedPreferences("gamepad_layout", Context.MODE_PRIVATE)
      .getString("layout", "").orEmpty().isNotBlank()
    sp.edit().putString(KEY, toJson(s)).apply {
      if (hadLegacy) putString("legacyFor", def.id)
    }.apply()
    return s
  }

  private fun toJson(s: GamepadProfilesState): String = JSONObject().apply {
    put("v", 1)
    put("current", s.currentId)
    put("profiles", JSONArray().apply {
      s.profiles.forEach { p ->
        put(JSONObject().apply {
          put("id", p.id)
          put("name", p.name)
          put("pieces", JSONObject().apply {
            p.spots.forEach { (k, v) ->
              put(k, JSONObject().apply { put("x", v.x.toDouble()); put("y", v.y.toDouble()); put("s", v.size.toDouble()) })
            }
          })
        })
      }
    })
  }.toString()

  private fun fromJson(raw: String): GamepadProfilesState? {
    val o = JSONObject(raw)
    val arr = o.optJSONArray("profiles") ?: return null
    val list = (0 until arr.length()).mapNotNull { i ->
      val p = arr.optJSONObject(i) ?: return@mapNotNull null
      val id = p.optString("id").ifEmpty { return@mapNotNull null }
      val pieces = p.optJSONObject("pieces")
      val spots = HashMap<String, PieceSpot>()
      if (pieces != null) for (k in pieces.keys()) {
        val v = pieces.optJSONObject(k) ?: continue
        val x = v.optDouble("x", Double.NaN).toFloat()
        val y = v.optDouble("y", Double.NaN).toFloat()
        val sz = v.optDouble("s", Double.NaN).toFloat()
        if (x.isFinite() && y.isFinite() && sz.isFinite() && sz > 0f) {
          spots[k] = PieceSpot(x.coerceIn(0f, 1f), y.coerceIn(0f, 1f), sz)
        }
      }
      GamepadProfile(id, p.optString("name").ifBlank { "Profile" }.take(MAX_NAME), spots)
    }.distinctBy { it.id }
    if (list.isEmpty()) return null
    val cur = o.optString("current").takeIf { c -> list.any { it.id == c } } ?: list.first().id
    return GamepadProfilesState(list, cur)
  }
}
