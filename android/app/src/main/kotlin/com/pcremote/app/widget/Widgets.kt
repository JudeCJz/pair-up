package com.pcremote.app.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.widget.RemoteViews
import android.widget.Toast
import com.pcremote.app.App
import com.pcremote.app.MainActivity
import com.pcremote.app.R
import com.pcremote.app.SpeakerService
import com.pcremote.app.SpeakerState
import com.pcremote.app.net.OneShot
import com.pcremote.app.net.PcStats
import com.pcremote.app.net.Proto
import com.pcremote.app.net.SystemAction
import com.pcremote.app.ui.NothingFont
import com.pcremote.app.ui.NothingFonts
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Shared helpers for the home-screen widgets (JNToolz style: #202121 card, red accent, white ink). */
object Widgets {
  const val CARD = 0xFF202121.toInt()
  const val INK = 0xFFFFFFFF.toInt()
  const val MUTED = 0xFF8E8E8E.toInt()
  const val ACCENT = 0xFFFF2E2E.toInt()

  fun ids(context: Context, cls: Class<*>): IntArray =
    AppWidgetManager.getInstance(context).getAppWidgetIds(ComponentName(context, cls))

  /** A broadcast to [cls] with [action]; unique per action so PendingIntents don't overwrite each other. */
  fun broadcast(context: Context, cls: Class<*>, action: String, extra: Int = 0): PendingIntent {
    val i = Intent(context, cls).setAction(action).putExtra("arg", extra)
      .setData(android.net.Uri.parse("pcremote://widget/$action/$extra"))
    return PendingIntent.getBroadcast(context, action.hashCode() + extra, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
  }

  fun openApp(context: Context): PendingIntent = PendingIntent.getActivity(
    context, 1, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
  )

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

  /** Pin from inside the app ("+ Add widget"), like JNToolz. False = launcher can't pin. */
  fun requestPin(context: Context, cls: Class<*>): Boolean {
    val mgr = AppWidgetManager.getInstance(context)
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || !mgr.isRequestPinAppWidgetSupported) return false
    return mgr.requestPinAppWidget(ComponentName(context, cls), null, null)
  }

  fun updateAll(context: Context) {
    PowerWidget.update(context)
    SpeakerWidget.update(context)
    ClipboardWidget.update(context)
    StatsWidget.update(context)
  }
}

// ---------------------------------------------------------------- Power

/** Lock · Screen off · Sleep · Restart · Shut down. The last three ask first (confirm screen). */
class PowerWidget : AppWidgetProvider() {
  override fun onUpdate(context: Context, mgr: AppWidgetManager, ids: IntArray) = update(context)

  override fun onReceive(context: Context, intent: Intent) {
    if (intent.action == ACTION) {
      val action = intent.getIntExtra("arg", 0)
      Widgets.async(this) {
        val ok = OneShot.request(context, Proto.SYSTEM, byteArrayOf(action.toByte())) != null
        Widgets.toast(context, if (ok) (if (action == SystemAction.LOCK) "PC locked" else "Screen off") else "Can't reach the PC")
      }
      return
    }
    super.onReceive(context, intent)
  }

  companion object {
    const val ACTION = "com.pcremote.app.widget.POWER"

    fun update(context: Context) {
      val ids = Widgets.ids(context, PowerWidget::class.java)
      if (ids.isEmpty()) return
      val v = RemoteViews(context.packageName, R.layout.widget_power)
      v.setOnClickPendingIntent(R.id.w_lock, Widgets.broadcast(context, PowerWidget::class.java, ACTION, SystemAction.LOCK))
      v.setOnClickPendingIntent(R.id.w_screen, Widgets.broadcast(context, PowerWidget::class.java, ACTION, SystemAction.DISPLAY_OFF))
      for ((id, a) in listOf(R.id.w_sleep to SystemAction.SLEEP, R.id.w_restart to SystemAction.RESTART, R.id.w_shutdown to SystemAction.SHUTDOWN)) {
        v.setOnClickPendingIntent(id, PowerConfirmActivity.intent(context, a))
      }
      AppWidgetManager.getInstance(context).updateAppWidget(ids, v)
    }
  }
}

// ---------------------------------------------------------------- Speaker

/** One tap: PC sound on this phone, on/off. Red when playing. */
class SpeakerWidget : AppWidgetProvider() {
  override fun onUpdate(context: Context, mgr: AppWidgetManager, ids: IntArray) = update(context)

  override fun onReceive(context: Context, intent: Intent) {
    if (intent.action == ACTION) {
      // A widget tap counts as user interaction, so starting the foreground service is allowed.
      if (isOn()) SpeakerService.stop(context) else SpeakerService.start(context)
      return
    }
    super.onReceive(context, intent)
  }

  companion object {
    const val ACTION = "com.pcremote.app.widget.SPEAKER"

    fun isOn() = SpeakerService.state.value.let { it is SpeakerState.Playing || it is SpeakerState.Connecting }

    fun update(context: Context) {
      val ids = Widgets.ids(context, SpeakerWidget::class.java)
      if (ids.isEmpty()) return
      val on = isOn()
      val v = RemoteViews(context.packageName, R.layout.widget_speaker)
      v.setInt(R.id.w_root, "setBackgroundResource", if (on) R.drawable.widget_card_on else R.drawable.widget_card)
      v.setImageViewResource(R.id.w_icon, if (on) R.drawable.wic_speaker_on else R.drawable.wic_speaker_off)
      v.setContentDescription(R.id.w_root, if (on) "PC sound on phone: on" else "PC sound on phone: off")
      v.setOnClickPendingIntent(R.id.w_root, Widgets.broadcast(context, SpeakerWidget::class.java, ACTION))
      AppWidgetManager.getInstance(context).updateAppWidget(ids, v)
    }
  }
}

// ---------------------------------------------------------------- Clipboard

/** → PC and ← PC. Android only lets a visible app read the clipboard, so a tiny screen flashes up. */
class ClipboardWidget : AppWidgetProvider() {
  override fun onUpdate(context: Context, mgr: AppWidgetManager, ids: IntArray) = update(context)

  companion object {
    fun update(context: Context) {
      val ids = Widgets.ids(context, ClipboardWidget::class.java)
      if (ids.isEmpty()) return
      val v = RemoteViews(context.packageName, R.layout.widget_clipboard)
      v.setOnClickPendingIntent(R.id.w_to_pc, ClipActivity.intent(context, toPc = true))
      v.setOnClickPendingIntent(R.id.w_from_pc, ClipActivity.intent(context, toPc = false))
      AppWidgetManager.getInstance(context).updateAppWidget(ids, v)
    }
  }
}

// ---------------------------------------------------------------- PC status

/** CPU · RAM · GPU · battery in Ndot digits, drawn as a bitmap like JNToolz's battery widget. Tap = refresh. */
class StatsWidget : AppWidgetProvider() {
  override fun onUpdate(context: Context, mgr: AppWidgetManager, ids: IntArray) {
    update(context)
    refresh(context)
  }

  override fun onAppWidgetOptionsChanged(context: Context, mgr: AppWidgetManager, id: Int, options: Bundle) = update(context)

  override fun onReceive(context: Context, intent: Intent) {
    if (intent.action == ACTION) {
      Widgets.async(this) { fetch(context) }
      return
    }
    super.onReceive(context, intent)
  }

  private fun refresh(context: Context) = Widgets.async(this) { fetch(context) }

  companion object {
    const val ACTION = "com.pcremote.app.widget.STATS"

    private fun fetch(context: Context) {
      val body = OneShot.request(context, Proto.STATS, answer = Proto.STATS_REPLY)
      val stats = body?.let { PcStats.parse(it) }
      if (stats != null) save(context, stats) else markOffline(context)
      update(context)
    }

    private fun prefs(context: Context) = context.getSharedPreferences("stats_widget", Context.MODE_PRIVATE)

    /** Also called by the app whenever it receives fresh stats, so the widget stays current. */
    fun save(context: Context, s: PcStats) {
      prefs(context).edit()
        .putInt("cpu", s.cpu).putInt("ram", s.ramPercent).putInt("gpu", s.gpu ?: -1).putInt("temp", s.gpuTemp ?: -1)
        .putInt("bat", s.battery ?: -1).putBoolean("chg", s.charging).putLong("at", System.currentTimeMillis())
        .putBoolean("offline", false).apply()
    }

    private fun markOffline(context: Context) = prefs(context).edit().putBoolean("offline", true).apply()

    fun update(context: Context) {
      val mgr = AppWidgetManager.getInstance(context)
      val ids = Widgets.ids(context, StatsWidget::class.java)
      for (id in ids) {
        val o = mgr.getAppWidgetOptions(id)
        val w = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0).takeIf { it > 0 } ?: 250
        val h = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0).takeIf { it > 0 } ?: 110
        val v = RemoteViews(context.packageName, R.layout.widget_stats)
        v.setImageViewBitmap(R.id.w_image, render(context, w, h))
        v.setOnClickPendingIntent(R.id.w_image, Widgets.broadcast(context, StatsWidget::class.java, ACTION))
        mgr.updateAppWidget(id, v)
      }
    }

    private fun render(context: Context, wDp: Int, hDp: Int): Bitmap {
      val d = context.resources.displayMetrics.density.coerceAtMost(3f)
      val w = (wDp * d).toInt().coerceIn(100, 1400)
      val h = (hDp * d).toInt().coerceIn(60, 1000)
      val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
      val c = Canvas(bmp)
      val p = Paint(Paint.ANTI_ALIAS_FLAG)
      p.color = Widgets.CARD
      c.drawRoundRect(RectF(0f, 0f, w.toFloat(), h.toFloat()), 24 * d, 24 * d, p)

      val sp = prefs(context)
      val pc = App.instance.prefs.pc.value?.name ?: "PC"
      val offline = sp.getBoolean("offline", false)
      val at = sp.getLong("at", 0)
      val pad = 14 * d

      // Header: PC name in spaced monospace (JNToolz wordmark style) + live dot.
      p.typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
      p.textSize = 11 * d
      p.letterSpacing = 0.15f
      p.color = Widgets.MUTED
      c.drawText(pc.uppercase(), pad, pad + 10 * d, p)
      p.letterSpacing = 0f
      p.color = if (offline || at == 0L) Widgets.ACCENT else Widgets.INK
      c.drawCircle(w - pad - 3 * d, pad + 6 * d, 3.5f * d, p)

      val tiles = listOfNotNull(
        "CPU" to sp.getInt("cpu", -1).let { if (it < 0) null else "$it" to "%" },
        "RAM" to sp.getInt("ram", -1).let { if (it < 0) null else "$it" to "%" },
        sp.getInt("gpu", -1).takeIf { it >= 0 }?.let { "GPU" to ("$it" to "%") },
        sp.getInt("temp", -1).takeIf { it >= 0 }?.let { "GPU°" to ("$it" to "°") },
        sp.getInt("bat", -1).takeIf { it >= 0 }?.let { "BAT" to ("$it" to if (sp.getBoolean("chg", false)) "+" else "%") },
      ).take(if (wDp < 180) 2 else if (wDp < 260) 3 else 4)

      val dot = if (NothingFonts.available(NothingFont.NDOT_57)) NothingFonts.typeface(NothingFont.NDOT_57) else Typeface.create("sans-serif-light", Typeface.NORMAL)
      val top = pad + 22 * d
      val tileW = (w - 2 * pad) / tiles.size.coerceAtLeast(1)
      val big = ((h - top - pad - 16 * d) * 0.85f).coerceIn(18 * d, 54 * d)
      tiles.forEachIndexed { i, (label, value) ->
        val x = pad + i * tileW
        val (num, unit) = value ?: ("--" to "")
        val n = num.toIntOrNull() ?: 0
        p.typeface = dot
        p.textSize = big
        p.color = if ((unit == "%" && n >= 85) || (unit == "°" && n >= 85)) Widgets.ACCENT else Widgets.INK
        c.drawText(num, x, top + big, p)
        val numW = p.measureText(num)
        p.textSize = big * 0.42f
        p.color = Widgets.MUTED
        c.drawText(unit, x + numW + 2 * d, top + big, p)
        p.typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
        p.textSize = 9.5f * d
        p.letterSpacing = 0.1f
        c.drawText(label, x, top + big + 14 * d, p)
        p.letterSpacing = 0f
      }

      // Footer: when it was measured, or why it's stale.
      p.typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
      p.textSize = 9 * d
      p.color = if (offline) Widgets.ACCENT else Widgets.MUTED
      val foot = when {
        at == 0L -> "TAP TO LOAD"
        offline -> "OFFLINE · TAP TO RETRY"
        else -> "UPDATED " + SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(at))
      }
      val fw = p.measureText(foot)
      c.drawText(foot, w - pad - fw, h - pad + 2 * d, p)
      return bmp
    }
  }
}
