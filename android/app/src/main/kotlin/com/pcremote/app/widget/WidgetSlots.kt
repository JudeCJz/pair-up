package com.pcremote.app.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.pcremote.app.SpeakerService
import com.pcremote.app.actions.ActionRunner
import com.pcremote.app.actions.PcAction
import com.pcremote.app.data.Macros
import org.json.JSONArray
import org.json.JSONObject

/** One button of the Actions widget (or the whole One action widget): an action, plus the macro for MACRO. */
data class WidgetSlot(val action: PcAction, val macroId: String? = null) {
  /** Short label under the icon. A macro shows its own name; a deleted macro just "Macro". */
  fun label(context: Context): String =
    if (action == PcAction.MACRO) macroId?.let { Macros.get(context, it)?.name } ?: action.label else action.label

  /** Longer name for lists and accessibility. */
  fun title(context: Context): String =
    if (action == PcAction.MACRO) macroId?.let { Macros.get(context, it)?.name }?.let { "Macro: $it" } ?: "Macro (deleted)" else action.title

  /** Shut down, restart and sign out get a red icon, like the Power widget's shut down. */
  val destructive get() = action == PcAction.SHUTDOWN || action == PcAction.RESTART || action == PcAction.SIGN_OUT
}

/**
 * Which actions each Actions / One action widget shows, stored by widget id (prefs `widget_slots`,
 * a sibling of [WidgetLook]'s `widget_look`, so older look prefs stay exactly as they were).
 * JSON per widget: `[{"a":"screenshot"},{"a":"macro","m":"<macro id>"}]`. Ids from a newer app
 * version that this one doesn't know are skipped.
 */
object WidgetSlots {
  const val MAX = 8

  val DEFAULT_ACTIONS = listOf(
    WidgetSlot(PcAction.SCREENSHOT), WidgetSlot(PcAction.LOCK), WidgetSlot(PcAction.PLAY_PAUSE), WidgetSlot(PcAction.VOLUME_UP),
  )
  val DEFAULT_ONE = listOf(WidgetSlot(PcAction.SCREENSHOT))

  private fun prefs(c: Context) = c.getSharedPreferences("widget_slots", Context.MODE_PRIVATE)

  fun load(c: Context, id: Int, default: List<WidgetSlot>): List<WidgetSlot> {
    val raw = prefs(c).getString("$id.slots", null) ?: return default
    val list = runCatching {
      val arr = JSONArray(raw)
      (0 until arr.length()).mapNotNull { i ->
        val o = arr.optJSONObject(i) ?: return@mapNotNull null
        val a = PcAction.byId(o.optString("a")) ?: return@mapNotNull null
        WidgetSlot(a, o.optString("m").takeIf { a == PcAction.MACRO && it.isNotEmpty() })
      }
    }.getOrElse { emptyList() }
    return list.take(MAX).ifEmpty { default }
  }

  fun save(c: Context, id: Int, slots: List<WidgetSlot>) {
    val arr = JSONArray()
    for (s in slots.take(MAX)) arr.put(JSONObject().put("a", s.action.id).apply { s.macroId?.let { put("m", it) } })
    prefs(c).edit().putString("$id.slots", arr.toString()).apply()
  }

  fun delete(c: Context, ids: IntArray) {
    val e = prefs(c).edit()
    for (id in ids) e.remove("$id.slots")
    e.apply()
  }
}

/** The picker's groups, in order. Any action not listed here (added later) lands in "Other". */
object ActionGroups {
  val GROUPS: List<Pair<String, List<PcAction>>> = listOf(
    "PC" to listOf(
      PcAction.SCREENSHOT, PcAction.PC_PHOTO, PcAction.LOCK, PcAction.UNLOCK_PC, PcAction.SCREEN_OFF,
      PcAction.WAKE_PC, PcAction.TASK_MANAGER,
    ),
    "Power" to listOf(PcAction.SLEEP, PcAction.RESTART, PcAction.SHUTDOWN, PcAction.CANCEL_SHUTDOWN, PcAction.SIGN_OUT),
    "Media" to listOf(
      PcAction.PLAY_PAUSE, PcAction.PREV_TRACK, PcAction.NEXT_TRACK, PcAction.VOLUME_DOWN, PcAction.VOLUME_UP, PcAction.MUTE,
    ),
    "Slides" to listOf(PcAction.SLIDE_PREV, PcAction.SLIDE_NEXT),
    "Phone" to listOf(PcAction.CLIP_TO_PC, PcAction.CLIP_FROM_PC, PcAction.SPEAKER_TOGGLE, PcAction.OPEN_APP),
  )

  val OTHER: List<PcAction> get() {
    val listed = GROUPS.flatMap { it.second }.toSet() + PcAction.MACRO
    return PcAction.entries.filter { it !in listed }
  }
}

/**
 * Click routing shared by the Actions and One action widgets.
 *
 * - Actions that need a screen (clipboard, confirm dialogs, fingerprint, opening the app) are a
 *   PendingIntent straight to that Activity.
 * - Everything else is a broadcast back to the widget's own provider, which hands it to
 *   [ActionService] (a short foreground service), because a screenshot, camera photo or a macro
 *   with waits can outlast a receiver's ~10 s goAsync window.
 * - The phone speaker toggles right in the receiver (no network, starts its own service).
 *
 * Request codes are unique per widget kind + widget id + slot, so PendingIntents never overwrite
 * each other; broadcasts also carry a unique data URI.
 */
object WidgetRun {
  const val ACTION = "com.pcremote.app.widget.RUN"
  private const val EXTRA_ACTION = "pc_action"
  private const val EXTRA_MACRO = "macro"
  private const val EXTRA_BUSY_ID = "busy_id"

  const val KIND_ACTIONS = 7
  const val KIND_ONE = 8

  private fun requestCode(kind: Int, widgetId: Int, slot: Int) = kind * 1_000_000 + widgetId * 16 + slot

  /** [busyId]: a One action widget id to turn red while the action runs, or INVALID. */
  fun pending(
    context: Context, provider: Class<out AppWidgetProvider>, kind: Int, widgetId: Int, slotIndex: Int, slot: WidgetSlot,
    busyId: Int = AppWidgetManager.INVALID_APPWIDGET_ID,
  ): PendingIntent {
    val code = requestCode(kind, widgetId, slotIndex)
    val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    if (ActionRunner.needsActivity(slot.action)) {
      ActionRunner.activityIntent(context, slot.action, slot.macroId)?.let {
        return PendingIntent.getActivity(context, code, it, flags)
      }
    }
    val i = Intent(context, provider).setAction(ACTION)
      .setData(Uri.parse("pcremote://widget/run/$kind/$widgetId/$slotIndex"))
      .putExtra(EXTRA_ACTION, slot.action.id)
      .putExtra(EXTRA_BUSY_ID, busyId)
    slot.macroId?.let { i.putExtra(EXTRA_MACRO, it) }
    return PendingIntent.getBroadcast(context, code, i, flags)
  }

  /** Call from the provider's onReceive. True when it was one of ours. */
  fun handle(receiver: AppWidgetProvider, context: Context, intent: Intent): Boolean {
    if (intent.action != ACTION) return false
    val action = PcAction.byId(intent.getStringExtra(EXTRA_ACTION))
    if (action == null) {
      Widgets.toast(context, "Long-press the widget to pick an action")
      return true
    }
    val macroId = intent.getStringExtra(EXTRA_MACRO)
    val busyId = intent.getIntExtra(EXTRA_BUSY_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
    when {
      action == PcAction.SPEAKER_TOGGLE -> {
        // Same as the Speaker widget: a widget tap may start the speaker's foreground service.
        if (SpeakerService.isOn) SpeakerService.stop(context) else SpeakerService.start(context)
      }
      // Belt and braces: an activity action reaching here (an old PendingIntent) gets opened properly.
      ActionRunner.needsActivity(action) -> ActionRunner.activityIntent(context, action, macroId)?.let {
        runCatching { context.startActivity(it) }.onFailure { Widgets.toast(context, "Open PC Remote to do that") }
      }
      !ActionService.start(context, action, macroId, busyId) -> {
        // Android refused the foreground service (rare): run within the receiver's own time window.
        Widgets.async(receiver) { ActionRunner.run(context, action, macroId)?.let { Widgets.toast(context, it) } }
      }
    }
    return true
  }
}
