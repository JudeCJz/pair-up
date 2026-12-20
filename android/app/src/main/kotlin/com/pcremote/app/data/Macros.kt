package com.pcremote.app.data

import android.content.Context
import com.pcremote.app.R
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
 * [icon] is a Lucide icon key from [MacroIcon.entries]; empty = default (`R.drawable.wic_macro`).
 */
data class Macro(val id: String, val name: String, val steps: List<MacroStep>, val icon: String = "")

/** Registry of Lucide vector icons for macros (no emojis). */
object MacroIcon {
  data class Entry(val key: String, val label: String, val res: Int)

  val entries: List<Entry> = listOf(
    Entry("zap", "Bolt", R.drawable.wic_m_zap),
    Entry("terminal", "Terminal", R.drawable.wic_m_terminal),
    Entry("play", "Play", R.drawable.wic_m_play),
    Entry("folder", "Folder", R.drawable.wic_m_folder),
    Entry("globe", "Browser", R.drawable.wic_m_globe),
    Entry("gamepad", "Game", R.drawable.wic_m_gamepad),
    Entry("music", "Music", R.drawable.wic_m_music),
    Entry("monitor", "Monitor", R.drawable.wic_m_monitor),
    Entry("clipboard", "Clipboard", R.drawable.wic_m_clipboard),
    Entry("lock", "Lock", R.drawable.wic_m_lock),
    Entry("coffee", "Coffee", R.drawable.wic_m_coffee),
    Entry("flame", "Flame", R.drawable.wic_m_flame),
    Entry("star", "Star", R.drawable.wic_m_star),
    Entry("wrench", "Tools", R.drawable.wic_m_wrench),
    Entry("search", "Search", R.drawable.wic_m_search),
    Entry("power", "Power", R.drawable.wic_m_power),
  )

  private val byKey = entries.associateBy { it.key }

  /** Valid Lucide icon key, or "" (which uses the default macro icon). */
  fun clean(raw: String): String = if (raw in byKey) raw else ""

  /** Drawable resource for [icon], falling back to the default macro icon. */
  fun drawable(icon: String): Int = byKey[icon]?.res ?: R.drawable.wic_macro

  /** Drawable resource for [icon], or null when [icon] is default / unknown. */
  fun drawableOrNull(icon: String): Int? = byKey[icon]?.res

  /** Accessible label for [icon]. */
  fun label(icon: String): String = byKey[icon]?.label ?: "Default"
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

  /** A saved copy of [macro] with a fresh id and " (copy)" name. */
  fun duplicate(context: Context, macro: Macro): Macro {
    val used = all(context).map { it.name }.toSet()
    val base = "${macro.name} (copy)"
    val name = if (base !in used) base else generateSequence(2) { it + 1 }.map { "${macro.name} ($it)" }.first { it !in used }
    val copy = macro.copy(id = UUID.randomUUID().toString(), name = name)
    save(context, copy)
    return copy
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
