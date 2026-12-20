package com.pcremote.app.data

import android.content.Context
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/** One step of a [Macro]. */
sealed interface MacroStep {
  /** Types [text] as Unicode on the PC ("\n" = Enter). */
  data class Text(val text: String) : MacroStep
  /** Taps one key (Windows virtual-key code, see [Vk]). */
  data class Key(val vk: Int) : MacroStep
  /** Presses [vks] in order and releases them in reverse, e.g. Ctrl+Shift+Esc. */
  data class Combo(val vks: List<Int>) : MacroStep
  /** Pauses [ms] milliseconds (0..60000). */
  data class Wait(val ms: Int) : MacroStep

  /** What the step does, in words, for lists. */
  fun describe(): String = when (this) {
    is Text -> "Type \"" + text.replace("\n", "↵").take(30) + (if (text.length > 30) "…" else "") + "\""
    is Key -> "Press " + Vk.name(vk)
    is Combo -> "Press " + Vk.comboName(vks)
    is Wait -> "Wait " + if (ms % 1000 == 0) "${ms / 1000} s" else "%.1f s".format(java.util.Locale.US, ms / 1000f)
  }
}

/**
 * A named list of steps, run in order on the PC. [id] is stable (widgets store it).
 * [icon] is the user's own icon: an emoji or 1-2 characters, already [MacroIcon.clean]ed;
 * empty = the default macro icon (`R.drawable.wic_macro`).
 */
data class Macro(val id: String, val name: String, val steps: List<MacroStep>, val icon: String = "")

/**
 * The user's own macro icon (the one place the app shows emoji, on request). Any text is allowed,
 * cut to [MAX_GRAPHEMES] user-perceived characters (grapheme clusters), so a flag, a skin tone or
 * a ZWJ family counts as one.
 */
object MacroIcon {
  const val MAX_GRAPHEMES = 2

  /** Hard cap in UTF-16 units: the longest real emoji (tag flags, ZWJ families) are about 14 each. */
  private const val MAX_CHARS = 32

  /** Pieces that belong to the emoji before them: ZWJ, variation selectors, skin tones, tags, keycap. */
  private fun isJoiner(cp: Int) = cp == 0x200D || cp == 0xFE0E || cp == 0xFE0F || cp in 0x1F3FB..0x1F3FF ||
    cp in 0xE0020..0xE007F || cp == 0x20E3

  private fun invisible(cp: Int) = when (Character.getType(cp).toByte()) {
    Character.FORMAT, Character.NON_SPACING_MARK, Character.ENCLOSING_MARK -> true
    else -> false
  }

  /**
   * [raw] as a storable icon: no whitespace, line breaks or control characters, at most
   * [MAX_GRAPHEMES] grapheme clusters. "" when nothing visible is left. Safe on any input.
   */
  fun clean(raw: String): String {
    val src = if (raw.length > 256) raw.substring(0, 256) else raw
    val sb = StringBuilder()
    var i = 0
    while (i < src.length) {
      val cp = src.codePointAt(i)
      i += Character.charCount(cp)
      // Lone surrogates come back from codePointAt as themselves: dropped too.
      if (Character.isWhitespace(cp) || Character.isSpaceChar(cp) || Character.isISOControl(cp) || cp in 0xD800..0xDFFF) continue
      sb.appendCodePoint(cp)
    }
    val s = sb.toString()
    if (s.isEmpty()) return ""
    var end = 0
    runCatching {
      val it = android.icu.text.BreakIterator.getCharacterInstance()
      it.setText(s)
      var count = 0
      while (count < MAX_GRAPHEMES) {
        val next = it.next()
        if (next == android.icu.text.BreakIterator.DONE) break
        if (next > MAX_CHARS) break
        end = next
        count++
      }
    }
    // One absurdly long cluster (or no ICU): keep its first code point rather than nothing.
    if (end == 0) end = Character.charCount(s.codePointAt(0))
    // Older ICU (Android 8) splits some newer ZWJ emoji: never end the icon inside one.
    while (end < s.length) {
      val cp = s.codePointAt(end)
      val n = Character.charCount(cp)
      val prev = s.codePointBefore(end)
      if (!(isJoiner(cp) || prev == 0x200D) || end + n > MAX_CHARS) break
      end += n
    }
    val out = s.substring(0, end)
    var visible = false
    var j = 0
    while (j < out.length) {
      val cp = out.codePointAt(j)
      if (!invisible(cp)) { visible = true; break }
      j += Character.charCount(cp)
    }
    return if (visible) out else ""
  }

  /** Grapheme clusters in [s] (for sizing the glyph). */
  fun count(s: String): Int {
    if (s.isEmpty()) return 0
    return runCatching {
      val it = android.icu.text.BreakIterator.getCharacterInstance()
      it.setText(s)
      var n = 0
      while (it.next() != android.icu.text.BreakIterator.DONE) n++
      n
    }.getOrElse { s.codePointCount(0, s.length) }
  }
}

/**
 * Saved macros: one JSON array in SharedPreferences ("pcremote_macros"). Safe to call from any
 * thread (widgets, ActionRunner). The list is cached in memory after the first read.
 *
 * JSON per macro: `{"id","name","icon"?,"steps":[{"t":"text","v":".."},{"t":"key","vk":13},
 * {"t":"combo","vks":[162,160,27]},{"t":"wait","ms":500}]}`; unknown step types are skipped.
 * "icon" (added after 1.4.2) is only written when set; macros saved before it load with no icon.
 */
object Macros {
  private const val FILE = "pcremote_macros"
  private const val KEY = "macros"
  const val MAX_WAIT_MS = 60_000

  private val lock = Any()
  @Volatile private var cache: MutableStateFlow<List<Macro>>? = null

  private fun store(context: Context): MutableStateFlow<List<Macro>> {
    cache?.let { return it }
    synchronized(lock) {
      cache?.let { return it }
      val sp = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
      val list = runCatching { fromJson(sp.getString(KEY, null) ?: "[]") }.getOrElse { emptyList() }
      return MutableStateFlow(list).also { cache = it }
    }
  }

  /** All macros, in the user's order. */
  fun all(context: Context): List<Macro> = store(context).value

  fun get(context: Context, id: String): Macro? = all(context).firstOrNull { it.id == id }

  /** Live list for the UI (and widgets that show macro names). */
  fun flow(context: Context): StateFlow<List<Macro>> = store(context).asStateFlow()

  /** Adds [macro], or replaces the one with the same id. */
  fun save(context: Context, macro: Macro) = edit(context) { list ->
    val i = list.indexOfFirst { it.id == macro.id }
    if (i >= 0) list.toMutableList().also { it[i] = macro } else list + macro
  }

  fun delete(context: Context, id: String) = edit(context) { list -> list.filterNot { it.id == id } }

  /** A new, empty macro named "Macro N" (not saved yet). */
  fun newMacro(context: Context): Macro {
    val used = all(context).map { it.name }.toSet()
    val name = generateSequence(1) { it + 1 }.map { "Macro $it" }.first { it !in used }
    return Macro(UUID.randomUUID().toString(), name, emptyList())
  }

  private fun edit(context: Context, change: (List<Macro>) -> List<Macro>) {
    val flow = store(context)
    synchronized(lock) {
      val next = change(flow.value)
      flow.value = next
      context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        .edit().putString(KEY, toJson(next)).apply()
    }
  }

  private fun toJson(list: List<Macro>): String = JSONArray().apply {
    list.forEach { m ->
      put(JSONObject().apply {
        put("id", m.id)
        put("name", m.name)
        if (m.icon.isNotEmpty()) put("icon", m.icon)
        put("steps", JSONArray().apply {
          m.steps.forEach { s ->
            put(when (s) {
              is MacroStep.Text -> JSONObject().put("t", "text").put("v", s.text)
              is MacroStep.Key -> JSONObject().put("t", "key").put("vk", s.vk)
              is MacroStep.Combo -> JSONObject().put("t", "combo").put("vks", JSONArray(s.vks))
              is MacroStep.Wait -> JSONObject().put("t", "wait").put("ms", s.ms)
            })
          }
        })
      })
    }
  }.toString()

  private fun fromJson(s: String): List<Macro> {
    val arr = JSONArray(s)
    return (0 until arr.length()).mapNotNull { i ->
      val o = arr.optJSONObject(i) ?: return@mapNotNull null
      val steps = o.optJSONArray("steps") ?: JSONArray()
      Macro(
        id = o.optString("id").ifEmpty { UUID.randomUUID().toString() },
        name = o.optString("name").ifEmpty { "Macro" },
        icon = MacroIcon.clean(o.optString("icon")),
        steps = (0 until steps.length()).mapNotNull { j ->
          val st = steps.optJSONObject(j) ?: return@mapNotNull null
          when (st.optString("t")) {
            "text" -> MacroStep.Text(st.optString("v"))
            "key" -> MacroStep.Key(st.optInt("vk"))
            "combo" -> st.optJSONArray("vks")?.let { a -> MacroStep.Combo((0 until a.length()).map { a.optInt(it) }.filter { it in 1..0xFE }) }
            "wait" -> MacroStep.Wait(st.optInt("ms").coerceIn(0, MAX_WAIT_MS))
            else -> null
          }
        },
      )
    }
  }
}
