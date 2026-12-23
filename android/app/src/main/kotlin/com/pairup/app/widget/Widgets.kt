package com.pairup.app.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.RemoteViews
import android.widget.Toast
import com.pairup.app.App
import com.pairup.app.R
import com.pairup.app.SpeakerService
import com.pairup.app.SpeakerState
import com.pairup.app.net.LinkState

/**
 * Shared helpers for the two home-screen widgets, PC sound ([SpeakerWidget]) and PC actions
 * ([ActionsWidget]). JNToolz style: #202121 card, red accent, white ink.
 */
object Widgets {
  const val INK = 0xFFFFFFFF.toInt()
  const val ACCENT = 0xFFFF2E2E.toInt()

  fun ids(context: Context, cls: Class<*>): IntArray =
    AppWidgetManager.getInstance(context).getAppWidgetIds(ComponentName(context, cls))

  /** Portrait size of one widget in dp (min width x max height), with [fw] x [fh] until the launcher reports it. */
  fun sizeDp(context: Context, id: Int, fw: Int, fh: Int): Pair<Int, Int> {
    val o = AppWidgetManager.getInstance(context).getAppWidgetOptions(id)
    val w = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0).takeIf { it > 0 } ?: fw
    val h = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0).takeIf { it > 0 } ?: fh
    return w to h
  }

  /** A broadcast to [cls] with [action]; unique per action so PendingIntents don't overwrite each other. */
  fun broadcast(context: Context, cls: Class<*>, action: String, extra: Int = 0): PendingIntent {
    val i = Intent(context, cls).setAction(action).putExtra("arg", extra)
      .setData(android.net.Uri.parse("pairup://widget/$action/$extra"))
    return PendingIntent.getBroadcast(context, action.hashCode() + extra, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
  }

  /** Runs [work] off the main thread from a widget click, keeping the receiver alive until done. */
  fun async(receiver: AppWidgetProvider, work: () -> Unit) {
    val pending = receiver.goAsync()
    Thread {
      try { work() } finally { pending.finish() }
    }.start()
  }

  fun toast(context: Context, text: String) {
    android.os.Handler(android.os.Looper.getMainLooper()).post { Toast.makeText(context, text, Toast.LENGTH_SHORT).show() }
  }

  /** Pin from inside the app ("Add widgets"), like JNToolz. False = launcher can't pin. */
  fun requestPin(context: Context, cls: Class<*>): Boolean {
    val mgr = AppWidgetManager.getInstance(context)
    if (!mgr.isRequestPinAppWidgetSupported) return false
    return mgr.requestPinAppWidget(ComponentName(context, cls), null, null)
  }

  @Volatile private var lastProbeMs = 0L

  fun isConnected(context: Context): Boolean {
    val app = context.applicationContext as? App ?: return false
    return app.conn.state.value is LinkState.Online || app.pcReachable
  }

  /**
   * Probes PC reachability off the main thread when the live foreground link is stopped
   * (e.g. while on the home screen), updating widgets only if reachability changed.
   */
  fun probe(context: Context, force: Boolean = false) {
    val app = context.applicationContext as? App ?: return
    if (app.conn.state.value is LinkState.Online) {
      if (!app.pcReachable) {
        app.pcReachable = true
        updateAll(app)
      }
      return
    }
    if (app.prefs.pc.value == null) {
      if (app.pcReachable) {
        app.pcReachable = false
        updateAll(app)
      }
      return
    }
    val now = android.os.SystemClock.elapsedRealtime()
    if (!force && now - lastProbeMs < 5000L) return
    lastProbeMs = now
    Thread {
      val ok = com.pairup.app.net.OneShot.ping(app, 600)
      if (app.pcReachable != ok) {
        app.pcReachable = ok
        android.os.Handler(android.os.Looper.getMainLooper()).post { updateAll(app) }
      }
    }.start()
  }

  fun updateAll(context: Context) {
    SpeakerWidget.update(context)
    AirWidget.update(context)
    PageWidget.updateAll(context)
    ActionsWidget.update(context)
  }

  /** Every widget kind with a look of its own (Speaker is the fixed reference look). */
  val LOOK_KINDS: List<Class<out AppWidgetProvider>> = listOf(ActionsWidget::class.java)
}

/**
 * Per-widget look, chosen on the configure screen (long-press the widget, then the pencil / "Reconfigure").
 * Stored by widget id, so two PC actions widgets can look different.
 */
data class WidgetLook(
  val bg: Int = BG_SOLID,
  val labels: Int = LABELS_AUTO,
) {
  val cardRes get() = when (bg) {
    BG_GLASS -> R.drawable.widget_card_glass
    BG_NONE -> R.drawable.widget_card_none
    else -> R.drawable.widget_card
  }

  /** Auto: labels only when the widget is tall enough for icon + label without crowding. */
  fun showLabels(hDp: Int) = when (labels) { LABELS_ON -> true; LABELS_OFF -> false; else -> hDp >= 64 }

  companion object {
    const val BG_SOLID = 0
    const val BG_GLASS = 1
    const val BG_NONE = 2
    const val LABELS_AUTO = 0
    const val LABELS_ON = 1
    const val LABELS_OFF = 2

    private fun prefs(c: Context) = c.getSharedPreferences("widget_look", Context.MODE_PRIVATE)

    fun load(c: Context, id: Int): WidgetLook {
      val p = prefs(c)
      return WidgetLook(p.getInt("$id.bg", BG_SOLID), p.getInt("$id.labels", LABELS_AUTO))
    }

    fun save(c: Context, id: Int, look: WidgetLook) {
      prefs(c).edit().putInt("$id.bg", look.bg).putInt("$id.labels", look.labels).apply()
    }

    fun delete(c: Context, ids: IntArray) {
      val e = prefs(c).edit()
      // "buttons" was the removed Power widget's option; dropped here too in case an old id lingers.
      for (id in ids) e.remove("$id.bg").remove("$id.labels").remove("$id.buttons")
      e.apply()
    }
  }
}

// ---------------------------------------------------------------- Speaker

/** One tap: PC sound on this phone, on/off. Red when playing. */
class SpeakerWidget : AppWidgetProvider() {
  override fun onUpdate(context: Context, mgr: AppWidgetManager, ids: IntArray) {
    update(context)
    Widgets.probe(context)
  }

  override fun onReceive(context: Context, intent: Intent) {
    if (intent.action == ACTION) {
      // A widget tap counts as user interaction, so starting the foreground service is allowed.
      if (isOn()) SpeakerService.stop(context) else SpeakerService.start(context)
      return
    }
    super.onReceive(context, intent)
  }

  companion object {
    const val ACTION = "com.pairup.app.widget.SPEAKER"

    fun isOn() = SpeakerService.state.value.let { it is SpeakerState.Playing || it is SpeakerState.Connecting }

    fun update(context: Context) {
      val ids = Widgets.ids(context, SpeakerWidget::class.java)
      if (ids.isEmpty()) return
      val online = Widgets.isConnected(context)
      val on = isOn()
      val v = RemoteViews(context.packageName, R.layout.widget_speaker)
      if (!online) {
        v.setInt(R.id.w_root, "setBackgroundResource", R.drawable.widget_card_none)
        v.setViewVisibility(R.id.w_icon, View.INVISIBLE)
      } else {
        v.setInt(R.id.w_root, "setBackgroundResource", if (on) R.drawable.widget_card_on else R.drawable.widget_card)
        v.setViewVisibility(R.id.w_icon, View.VISIBLE)
      }
      v.setImageViewResource(R.id.w_icon, if (on) R.drawable.wic_speaker_on else R.drawable.wic_speaker_off)
      v.setContentDescription(R.id.w_root, if (on) "PC sound on phone: on" else "PC sound on phone: off")
      v.setOnClickPendingIntent(R.id.w_root, Widgets.broadcast(context, SpeakerWidget::class.java, ACTION))
      AppWidgetManager.getInstance(context).updateAppWidget(ids, v)
    }
  }
}
