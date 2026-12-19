package com.pcremote.app.data

import android.content.Context
import com.pcremote.app.net.Connection
import com.pcremote.app.net.Mouse
import java.io.File
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/** Short titles are used everywhere this choice appears (editor tabs, list intro). */
enum class ActionKind(val title: String) {
  SHORTCUT("Keys"),
  TEXT("Text"),
  MOUSE("Mouse"),
}

/** One button in a custom layout. */
data class PadAction(
  val label: String,
  val kind: ActionKind = ActionKind.SHORTCUT,
  val keys: List<Int> = emptyList(),
  val text: String = "",
  val pressEnter: Boolean = false,
  val mouseButton: Int = Mouse.LEFT,
) {
  /** What the button does, in words, shown under its label. */
  fun describe(): String = when (kind) {
    ActionKind.SHORTCUT -> if (keys.isEmpty()) "No key set" else Vk.comboName(keys)
    ActionKind.TEXT -> "Types \"" + text.take(18) + (if (text.length > 18) "…" else "") + "\"" +
      if (pressEnter) " + Enter" else ""
    ActionKind.MOUSE -> when (mouseButton) {
      Mouse.RIGHT -> "Right click"; Mouse.MIDDLE -> "Middle click"
      Mouse.BACK -> "Mouse back (side button)"; Mouse.FORWARD -> "Mouse forward (side button)"; else -> "Left click"
    }
  }

  fun run(conn: Connection) {
    when (kind) {
      ActionKind.SHORTCUT -> conn.combo(keys)
      ActionKind.TEXT -> conn.text(text + if (pressEnter) "\n" else "")
      ActionKind.MOUSE -> conn.click(mouseButton)
    }
  }
}

data class CustomLayout(
  val id: String = UUID.randomUUID().toString(),
  val name: String,
  val columns: Int = 3,
  val buttons: List<PadAction> = emptyList(),
)

/** Custom layouts saved as one small JSON file in app storage. */
class LayoutStore(context: Context) {
  private val file = File(context.filesDir, "layouts.json")
  private val _layouts = MutableStateFlow(load())
  val layouts: StateFlow<List<CustomLayout>> = _layouts.asStateFlow()

  fun upsert(layout: CustomLayout) {
    val list = _layouts.value.toMutableList()
    val i = list.indexOfFirst { it.id == layout.id }
    if (i >= 0) list[i] = layout else list += layout
    commit(list)
  }

  fun delete(id: String) = commit(_layouts.value.filterNot { it.id == id })

  fun restoreExamples() = commit(_layouts.value + examples())

  private val writer = java.util.concurrent.Executors.newSingleThreadExecutor()

  /** Updates the UI at once; the file is written on a background thread (latest wins). */
  private fun commit(list: List<CustomLayout>) {
    _layouts.value = list
    val json = toJson(list)
    writer.execute { runCatching { file.writeText(json) } }
  }

  /** "My layout N" with the first N not already used. */
  fun nextName(): String {
    val used = _layouts.value.map { it.name }.toSet()
    return generateSequence(1) { it + 1 }.map { "My layout $it" }.first { it !in used }
  }

  private fun load(): List<CustomLayout> {
    // Called while _layouts is being initialised, so write the file directly instead of commit().
    if (!file.exists()) return examples().also { runCatching { file.writeText(toJson(it)) } }
    return runCatching { fromJson(file.readText()) }.getOrElse { emptyList() }
  }

  private fun toJson(list: List<CustomLayout>): String = JSONArray().apply {
    list.forEach { l ->
      put(JSONObject().apply {
        put("id", l.id); put("name", l.name); put("columns", l.columns)
        put("buttons", JSONArray().apply {
          l.buttons.forEach { b ->
            put(JSONObject().apply {
              put("label", b.label); put("kind", b.kind.name)
              put("keys", JSONArray(b.keys)); put("text", b.text)
              put("enter", b.pressEnter); put("mouse", b.mouseButton)
            })
          }
        })
      })
    }
  }.toString()

  private fun fromJson(s: String): List<CustomLayout> {
    val arr = JSONArray(s)
    return (0 until arr.length()).map { i ->
      val o = arr.getJSONObject(i)
      val btns = o.getJSONArray("buttons")
      CustomLayout(
        id = o.getString("id"),
        name = o.getString("name"),
        columns = o.optInt("columns", 3).coerceIn(2, 4),
        buttons = (0 until btns.length()).map { j ->
          val b = btns.getJSONObject(j)
          val keys = b.getJSONArray("keys")
          PadAction(
            label = b.getString("label"),
            kind = runCatching { ActionKind.valueOf(b.getString("kind")) }.getOrDefault(ActionKind.SHORTCUT),
            keys = (0 until keys.length()).map { keys.getInt(it) },
            text = b.optString("text"),
            pressEnter = b.optBoolean("enter"),
            mouseButton = b.optInt("mouse", Mouse.LEFT),
          )
        },
      )
    }
  }

  companion object {
    private fun k(label: String, vararg keys: Int) = PadAction(label, ActionKind.SHORTCUT, keys.toList())

    /** Starting points; users can edit or delete them. */
    fun examples() = listOf(
      CustomLayout(
        name = "Video player",
        columns = 3,
        buttons = listOf(
          k("Back 5 s", Vk.LEFT), k("Play / Pause", Vk.SPACE), k("Forward 5 s", Vk.RIGHT),
          k("Volume −", Vk.DOWN), k("Mute", Vk.letter('M')), k("Volume +", Vk.UP),
          k("Fullscreen", Vk.letter('F')), k("Captions", Vk.letter('C')), k("Exit full", Vk.ESC),
        ),
      ),
      CustomLayout(
        name = "Coding (VS Code)",
        columns = 3,
        buttons = listOf(
          k("Save", Vk.CTRL, Vk.letter('S')), k("Find file", Vk.CTRL, Vk.letter('P')),
          k("Commands", Vk.CTRL, Vk.SHIFT, Vk.letter('P')),
          k("Comment", Vk.CTRL, Vk.SLASH), k("Terminal", Vk.CTRL, Vk.BACKTICK), k("Run / Debug", Vk.f(5)),
          k("Undo", Vk.CTRL, Vk.letter('Z')), k("Redo", Vk.CTRL, Vk.letter('Y')), k("Format", Vk.SHIFT, Vk.ALT, Vk.letter('F')),
        ),
      ),
    )
  }
}
