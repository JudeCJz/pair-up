package com.pcremote.app.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.VectorGroup
import androidx.compose.ui.graphics.vector.VectorPath
import androidx.compose.ui.graphics.vector.toPath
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
  /** Opens [url] in the PC's default browser. */
  data class OpenUrl(val url: String) : MacroStep
  /** Runs [cmd] on the PC. */
  data class RunCmd(val cmd: String) : MacroStep
  /** Launches [name] ([path]) on the PC with optional [args]. */
  data class LaunchApp(val name: String, val path: String, val args: String = "") : MacroStep
  /** Runs a [PcAction] identified by [actionName]. */
  data class PcAct(val actionName: String, val label: String) : MacroStep

  /** What the step does, in words, for lists. */
  fun describe(): String = when (this) {
    is Text -> "Type \"" + text.replace("\n", "↵").take(30) + (if (text.length > 30) "…" else "") + "\""
    is Key -> "Press " + Vk.name(vk)
    is Combo -> "Press " + Vk.comboName(vks)
    is Wait -> "Wait " + if (ms % 1000 == 0) "${ms / 1000} s" else "%.1f s".format(java.util.Locale.US, ms / 1000f)
    is OpenUrl -> "Open URL · $url"
    is RunCmd -> "Run · $cmd"
    is LaunchApp -> "Launch · $name"
    is PcAct -> "PC · $label"
  }
}

/**
 * A named list of steps, run in order on the PC. [id] is stable (widgets store it).
 * [icon] is an icon key from [MacroIcon.entries]; empty = default (`R.drawable.wic_macro`).
 */
data class Macro(val id: String, val name: String, val steps: List<MacroStep>, val icon: String = "", val locked: Boolean = false)

/** Vast catalog of Material Outlined vector icons for macros (works in Compose and widgets). */
object MacroIcon {
  data class Entry(val key: String, val label: String, val vector: ImageVector, val category: String)

  val entries: List<Entry> = listOf(
    // PC & System
    Entry("monitor", "Monitor", Icons.Outlined.Computer, "PC & System"),
    Entry("terminal", "Terminal", Icons.Outlined.Terminal, "PC & System"),
    Entry("power", "Power", Icons.Outlined.PowerSettingsNew, "PC & System"),
    Entry("lock", "Lock", Icons.Outlined.Lock, "PC & System"),
    Entry("lock_open", "Unlock", Icons.Outlined.LockOpen, "PC & System"),
    Entry("settings", "Settings", Icons.Outlined.Settings, "PC & System"),
    Entry("wrench", "Tools", Icons.Outlined.Build, "PC & System"),
    Entry("cpu", "Processor", Icons.Outlined.Memory, "PC & System"),
    Entry("storage", "Storage", Icons.Outlined.Storage, "PC & System"),
    Entry("wifi", "Wi-Fi", Icons.Outlined.Wifi, "PC & System"),
    Entry("bluetooth", "Bluetooth", Icons.Outlined.Bluetooth, "PC & System"),
    Entry("usb", "USB", Icons.Outlined.Usb, "PC & System"),
    Entry("keyboard", "Keyboard", Icons.Outlined.Keyboard, "PC & System"),
    Entry("mouse", "Mouse", Icons.Outlined.Mouse, "PC & System"),
    Entry("screenshot", "Screenshot", Icons.Outlined.ScreenshotMonitor, "PC & System"),
    Entry("window", "Window", Icons.Outlined.WebAsset, "PC & System"),
    Entry("refresh", "Refresh", Icons.Outlined.Refresh, "PC & System"),
    Entry("delete", "Delete", Icons.Outlined.Delete, "PC & System"),

    // Media & Sound
    Entry("play", "Play", Icons.Outlined.PlayArrow, "Media"),
    Entry("pause", "Pause", Icons.Outlined.Pause, "Media"),
    Entry("stop", "Stop", Icons.Outlined.Stop, "Media"),
    Entry("skip_next", "Next", Icons.Outlined.SkipNext, "Media"),
    Entry("skip_prev", "Previous", Icons.Outlined.SkipPrevious, "Media"),
    Entry("music", "Music", Icons.Outlined.MusicNote, "Media"),
    Entry("volume_up", "Volume", Icons.Outlined.VolumeUp, "Media"),
    Entry("volume_off", "Mute", Icons.Outlined.VolumeOff, "Media"),
    Entry("mic", "Mic", Icons.Outlined.Mic, "Media"),
    Entry("videocam", "Video", Icons.Outlined.Videocam, "Media"),
    Entry("camera", "Camera", Icons.Outlined.PhotoCamera, "Media"),
    Entry("headphones", "Headphones", Icons.Outlined.Headphones, "Media"),
    Entry("speaker", "Speaker", Icons.Outlined.Speaker, "Media"),
    Entry("tv", "TV", Icons.Outlined.Tv, "Media"),
    Entry("movie", "Movie", Icons.Outlined.Movie, "Media"),

    // Apps & Web
    Entry("globe", "Browser", Icons.Outlined.Language, "Apps & Web"),
    Entry("search", "Search", Icons.Outlined.Search, "Apps & Web"),
    Entry("mail", "Mail", Icons.Outlined.Email, "Apps & Web"),
    Entry("chat", "Chat", Icons.Outlined.Chat, "Apps & Web"),
    Entry("code", "Code", Icons.Outlined.Code, "Apps & Web"),
    Entry("bug", "Debug", Icons.Outlined.BugReport, "Apps & Web"),
    Entry("cloud", "Cloud", Icons.Outlined.Cloud, "Apps & Web"),
    Entry("download", "Download", Icons.Outlined.Download, "Apps & Web"),
    Entry("upload", "Upload", Icons.Outlined.Upload, "Apps & Web"),
    Entry("link", "Link", Icons.Outlined.Link, "Apps & Web"),
    Entry("share", "Share", Icons.Outlined.Share, "Apps & Web"),
    Entry("notifications", "Alerts", Icons.Outlined.Notifications, "Apps & Web"),
    Entry("calendar", "Calendar", Icons.Outlined.CalendarToday, "Apps & Web"),
    Entry("timer", "Timer", Icons.Outlined.Timer, "Apps & Web"),
    Entry("alarm", "Alarm", Icons.Outlined.Alarm, "Apps & Web"),

    // Files & Edit
    Entry("folder", "Folder", Icons.Outlined.Folder, "Files & Edit"),
    Entry("file", "File", Icons.Outlined.Description, "Files & Edit"),
    Entry("clipboard", "Clipboard", Icons.Outlined.Assignment, "Files & Edit"),
    Entry("copy", "Copy", Icons.Outlined.ContentCopy, "Files & Edit"),
    Entry("paste", "Paste", Icons.Outlined.ContentPaste, "Files & Edit"),
    Entry("cut", "Cut", Icons.Outlined.ContentCut, "Files & Edit"),
    Entry("save", "Save", Icons.Outlined.Save, "Files & Edit"),
    Entry("edit", "Edit", Icons.Outlined.Edit, "Files & Edit"),
    Entry("undo", "Undo", Icons.Outlined.Undo, "Files & Edit"),
    Entry("redo", "Redo", Icons.Outlined.Redo, "Files & Edit"),
    Entry("print", "Print", Icons.Outlined.Print, "Files & Edit"),
    Entry("bookmark", "Bookmark", Icons.Outlined.BookmarkBorder, "Files & Edit"),

    // Gaming & General
    Entry("gamepad", "Game", Icons.Outlined.SportsEsports, "General"),
    Entry("zap", "Bolt", Icons.Outlined.Bolt, "General"),
    Entry("flame", "Flame", Icons.Outlined.LocalFireDepartment, "General"),
    Entry("star", "Star", Icons.Outlined.StarOutline, "General"),
    Entry("favorite", "Heart", Icons.Outlined.FavoriteBorder, "General"),
    Entry("coffee", "Coffee", Icons.Outlined.Coffee, "General"),
    Entry("light", "Light", Icons.Outlined.LightMode, "General"),
    Entry("dark", "Night", Icons.Outlined.DarkMode, "General"),
    Entry("home", "Home", Icons.Outlined.Home, "General"),
    Entry("rocket", "Launch", Icons.Outlined.RocketLaunch, "General"),
    Entry("check", "Done", Icons.Outlined.CheckCircle, "General"),
    Entry("warning", "Alert", Icons.Outlined.WarningAmber, "General"),
  )

  private val byKey = entries.associateBy { it.key }

  /** Valid icon key, or "" (which uses the default macro icon). */
  fun clean(raw: String): String = if (raw in byKey) raw else ""

  /** ImageVector for [icon], or null when [icon] is default / unknown. */
  fun vectorOrNull(icon: String): ImageVector? = byKey[icon]?.vector

  /** Accessible label for [icon]. */
  fun label(icon: String): String = byKey[icon]?.label ?: "Default"

  /** Renders [icon] into a [sizePx] bitmap for home-screen widgets, or null if default. */
  fun widgetBitmap(icon: String, sizePx: Int, color: Int): Bitmap? {
    val vector = byKey[icon]?.vector ?: return null
    val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    canvas.scale(sizePx / vector.viewportWidth, sizePx / vector.viewportHeight)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
      this.color = color
      style = Paint.Style.FILL
    }
    fun drawGroup(g: VectorGroup) {
      canvas.save()
      canvas.translate(g.translationX, g.translationY)
      canvas.rotate(g.rotation, g.pivotX, g.pivotY)
      canvas.scale(g.scaleX, g.scaleY, g.pivotX, g.pivotY)
      for (node in g) {
        when (node) {
          is VectorGroup -> drawGroup(node)
          is VectorPath -> canvas.drawPath(node.pathData.toPath().asAndroidPath(), paint)
        }
      }
      canvas.restore()
    }
    drawGroup(vector.root)
    return bmp
  }
}

/**
 * Saved macros: one JSON array in SharedPreferences ("pcremote_macros"). Safe to call from any
 * thread (widgets, ActionRunner). The list is cached in memory after the first read.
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
        if (m.locked) put("locked", true)
        put("steps", JSONArray().apply {
          m.steps.forEach { s ->
            put(when (s) {
              is MacroStep.Text -> JSONObject().put("t", "text").put("v", s.text)
              is MacroStep.Key -> JSONObject().put("t", "key").put("vk", s.vk)
              is MacroStep.Combo -> JSONObject().put("t", "combo").put("vks", JSONArray(s.vks))
              is MacroStep.Wait -> JSONObject().put("t", "wait").put("ms", s.ms)
              is MacroStep.OpenUrl -> JSONObject().put("t", "url").put("url", s.url)
              is MacroStep.RunCmd -> JSONObject().put("t", "cmd").put("cmd", s.cmd)
              is MacroStep.LaunchApp -> JSONObject().put("t", "app").put("name", s.name).put("path", s.path).put("args", s.args)
              is MacroStep.PcAct -> JSONObject().put("t", "pc").put("action", s.actionName).put("label", s.label)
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
        locked = o.optBoolean("locked", false),
        steps = (0 until steps.length()).mapNotNull { j ->
          val st = steps.optJSONObject(j) ?: return@mapNotNull null
          when (st.optString("t")) {
            "text" -> MacroStep.Text(st.optString("v"))
            "key" -> MacroStep.Key(st.optInt("vk"))
            "combo" -> st.optJSONArray("vks")?.let { a -> MacroStep.Combo((0 until a.length()).map { a.optInt(it) }.filter { it in 1..0xFE }) }
            "wait" -> MacroStep.Wait(st.optInt("ms").coerceIn(0, MAX_WAIT_MS))
            "url" -> MacroStep.OpenUrl(st.optString("url"))
            "cmd" -> MacroStep.RunCmd(st.optString("cmd"))
            "app" -> MacroStep.LaunchApp(st.optString("name"), st.optString("path"), st.optString("args"))
            "pc" -> MacroStep.PcAct(st.optString("action"), st.optString("label"))
            else -> null
          }
        },
      )
    }
  }
}
