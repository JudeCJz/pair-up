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

/** A named list of steps, run in order on the PC. [id] is stable (widgets store it). */
data class Macro(val id: String, val name: String, val steps: List<MacroStep>)

/**
 * Saved macros: one JSON array in SharedPreferences ("pcremote_macros"). Safe to call from any
 * thread (widgets, ActionRunner). The list is cached in memory after the first read.
 *
 * JSON per macro: `{"id","name","steps":[{"t":"text","v":".."},{"t":"key","vk":13},
 * {"t":"combo","vks":[162,160,27]},{"t":"wait","ms":500}]}`; unknown step types are skipped.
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
