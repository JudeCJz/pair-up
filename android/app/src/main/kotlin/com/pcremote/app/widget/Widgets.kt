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
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.text.TextPaint
import android.text.TextUtils
import android.view.View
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
import kotlin.math.sqrt

/** Shared helpers for the home-screen widgets (JNToolz style: #202121 card, red accent, white ink). */
object Widgets {
  const val CARD = 0xFF202121.toInt()
  const val INK = 0xFFFFFFFF.toInt()
  const val MUTED = 0xFF8E8E8E.toInt()
  const val ACCENT = 0xFFFF2E2E.toInt()
  const val TRACK = 0xFF2E2F2F.toInt()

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

  /** Pin from inside the app ("Add widgets"), like JNToolz. False = launcher can't pin. */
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
    ActionsWidget.update(context)
    OneActionWidget.update(context)
    NowPlayingWidget.update(context)
  }

  /** Every widget kind with a look of its own (all but Speaker, which is the fixed reference look). */
  val LOOK_KINDS: List<Class<out AppWidgetProvider>> = listOf(
    PowerWidget::class.java, ClipboardWidget::class.java, StatsWidget::class.java,
    ActionsWidget::class.java, OneActionWidget::class.java, NowPlayingWidget::class.java,
  )
}

/**
 * Per-widget look, chosen on the configure screen (long-press the widget, then the pencil / "Reconfigure").
 * Stored by widget id, so two Power widgets can look different.
 */
data class WidgetLook(
  val bg: Int = BG_SOLID,
  val labels: Int = LABELS_AUTO,
  /** Power widget: which buttons, bits [B_LOCK]..[B_SHUTDOWN]. */
  val buttons: Int = POWER_ALL,
) {
  val cardRes get() = when (bg) {
    BG_GLASS -> R.drawable.widget_card_glass
    BG_NONE -> R.drawable.widget_card_none
    else -> R.drawable.widget_card
  }

  /** Card alpha for bitmap widgets, matching [cardRes]. */
  val cardAlpha get() = when (bg) { BG_GLASS -> 0xB3; BG_NONE -> 0; else -> 0xFF }

  /** Auto: labels only when the widget is tall enough for icon + label without crowding. */
  fun showLabels(hDp: Int) = when (labels) { LABELS_ON -> true; LABELS_OFF -> false; else -> hDp >= 64 }

  val powerButtons get() = if (buttons and POWER_ALL == 0) POWER_ALL else buttons and POWER_ALL

  companion object {
    const val BG_SOLID = 0
    const val BG_GLASS = 1
    const val BG_NONE = 2
    const val LABELS_AUTO = 0
    const val LABELS_ON = 1
    const val LABELS_OFF = 2
    const val B_LOCK = 1
    const val B_SCREEN = 2
    const val B_SLEEP = 4
    const val B_RESTART = 8
    const val B_SHUTDOWN = 16
    const val POWER_ALL = 31

    private fun prefs(c: Context) = c.getSharedPreferences("widget_look", Context.MODE_PRIVATE)

    fun load(c: Context, id: Int): WidgetLook {
      val p = prefs(c)
      return WidgetLook(p.getInt("$id.bg", BG_SOLID), p.getInt("$id.labels", LABELS_AUTO), p.getInt("$id.buttons", POWER_ALL))
    }

    fun save(c: Context, id: Int, look: WidgetLook) {
      prefs(c).edit().putInt("$id.bg", look.bg).putInt("$id.labels", look.labels).putInt("$id.buttons", look.buttons).apply()
    }

    fun delete(c: Context, ids: IntArray) {
      val e = prefs(c).edit()
      for (id in ids) e.remove("$id.bg").remove("$id.labels").remove("$id.buttons")
      e.apply()
    }
  }
}

// ---------------------------------------------------------------- Power

/** Lock · Screen off · Sleep · Restart · Shut down. The last three ask first (confirm screen). */
class PowerWidget : AppWidgetProvider() {
  override fun onUpdate(context: Context, mgr: AppWidgetManager, ids: IntArray) = update(context)

  override fun onAppWidgetOptionsChanged(context: Context, mgr: AppWidgetManager, id: Int, options: Bundle) = update(context)

  override fun onDeleted(context: Context, ids: IntArray) = WidgetLook.delete(context, ids)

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

    private class Slot(val bit: Int, val view: Int, val label: Int, val action: Int, val confirm: Boolean)

    private val SLOTS = listOf(
      Slot(WidgetLook.B_LOCK, R.id.w_lock, R.id.w_lock_label, SystemAction.LOCK, false),
      Slot(WidgetLook.B_SCREEN, R.id.w_screen, R.id.w_screen_label, SystemAction.DISPLAY_OFF, false),
      Slot(WidgetLook.B_SLEEP, R.id.w_sleep, R.id.w_sleep_label, SystemAction.SLEEP, true),
      Slot(WidgetLook.B_RESTART, R.id.w_restart, R.id.w_restart_label, SystemAction.RESTART, true),
      Slot(WidgetLook.B_SHUTDOWN, R.id.w_shutdown, R.id.w_shutdown_label, SystemAction.SHUTDOWN, true),
    )

    /** [clicks] = false for the preview on the configure screen, so tapping it does nothing. */
    fun views(context: Context, look: WidgetLook, hDp: Int, clicks: Boolean = true): RemoteViews {
      val v = RemoteViews(context.packageName, R.layout.widget_power)
      v.setInt(R.id.w_root, "setBackgroundResource", look.cardRes)
      val labels = look.showLabels(hDp)
      for (s in SLOTS) {
        v.setViewVisibility(s.view, if (look.powerButtons and s.bit != 0) View.VISIBLE else View.GONE)
        v.setViewVisibility(s.label, if (labels) View.VISIBLE else View.GONE)
        if (clicks) {
          v.setOnClickPendingIntent(
            s.view,
            if (s.confirm) PowerConfirmActivity.intent(context, s.action) else Widgets.broadcast(context, PowerWidget::class.java, ACTION, s.action),
          )
        }
      }
      return v
    }

    fun update(context: Context) {
      val mgr = AppWidgetManager.getInstance(context)
      for (id in Widgets.ids(context, PowerWidget::class.java)) {
        val (_, h) = Widgets.sizeDp(context, id, 250, 60)
        mgr.updateAppWidget(id, views(context, WidgetLook.load(context, id), h))
      }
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

/** To PC and from PC. Android only lets a visible app read the clipboard, so a tiny screen flashes up. */
class ClipboardWidget : AppWidgetProvider() {
  override fun onUpdate(context: Context, mgr: AppWidgetManager, ids: IntArray) = update(context)

  override fun onAppWidgetOptionsChanged(context: Context, mgr: AppWidgetManager, id: Int, options: Bundle) = update(context)

  override fun onDeleted(context: Context, ids: IntArray) = WidgetLook.delete(context, ids)

  companion object {
    fun views(context: Context, look: WidgetLook, hDp: Int, clicks: Boolean = true): RemoteViews {
      val v = RemoteViews(context.packageName, R.layout.widget_clipboard)
      v.setInt(R.id.w_root, "setBackgroundResource", look.cardRes)
      val labels = if (look.showLabels(hDp)) View.VISIBLE else View.GONE
      v.setViewVisibility(R.id.w_to_pc_label, labels)
      v.setViewVisibility(R.id.w_from_pc_label, labels)
      // On a bare wallpaper the hairline floats on its own, so it goes with the card.
      v.setViewVisibility(R.id.w_divider, if (look.bg == WidgetLook.BG_NONE) View.INVISIBLE else View.VISIBLE)
      if (clicks) {
        v.setOnClickPendingIntent(R.id.w_to_pc, ClipActivity.intent(context, toPc = true))
        v.setOnClickPendingIntent(R.id.w_from_pc, ClipActivity.intent(context, toPc = false))
      }
      return v
    }

    fun update(context: Context) {
      val mgr = AppWidgetManager.getInstance(context)
      for (id in Widgets.ids(context, ClipboardWidget::class.java)) {
        val (_, h) = Widgets.sizeDp(context, id, 110, 60)
        mgr.updateAppWidget(id, views(context, WidgetLook.load(context, id), h))
      }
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

  override fun onDeleted(context: Context, ids: IntArray) = WidgetLook.delete(context, ids)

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

    /** Keeps each bitmap well under the 1 MB binder limit for widget updates (4 bytes per pixel). */
    private const val MAX_PIXELS = 200_000f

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

    fun views(context: Context, look: WidgetLook, wDp: Int, hDp: Int, clicks: Boolean = true): RemoteViews {
      val v = RemoteViews(context.packageName, R.layout.widget_stats)
      v.setImageViewBitmap(R.id.w_image, render(context, wDp, hDp, look))
      if (clicks) v.setOnClickPendingIntent(R.id.w_image, Widgets.broadcast(context, StatsWidget::class.java, ACTION))
      return v
    }

    fun update(context: Context) {
      val mgr = AppWidgetManager.getInstance(context)
      for (id in Widgets.ids(context, StatsWidget::class.java)) {
        val (w, h) = Widgets.sizeDp(context, id, 250, 110)
        mgr.updateAppWidget(id, views(context, WidgetLook.load(context, id), w, h))
      }
    }

    private class Metric(val label: String, val value: Int, val unit: String, val fraction: Float, val hot: Boolean)

    private fun metrics(context: Context): List<Metric> {
      val sp = prefs(context)
      fun pct(label: String, key: String, hotAt: Int = 85) =
        sp.getInt(key, -1).takeIf { it >= 0 }?.let { Metric(label, it, "%", it / 100f, it >= hotAt) }
      val bat = sp.getInt("bat", -1).takeIf { it >= 0 }?.let {
        val chg = sp.getBoolean("chg", false)
        Metric(if (chg) "BAT +" else "BAT", it, "%", it / 100f, !chg && it <= 15)
      }
      val temp = sp.getInt("temp", -1).takeIf { it >= 0 }?.let { Metric("TEMP", it, "°", it / 100f, it >= 85) }
      return listOfNotNull(pct("CPU", "cpu"), pct("RAM", "ram"), pct("GPU", "gpu"), temp, bat)
    }

    private fun render(context: Context, wDp: Int, hDp: Int, look: WidgetLook): Bitmap {
      var d = context.resources.displayMetrics.density.coerceAtMost(3f)
      val area = wDp.coerceAtLeast(40).toFloat() * hDp.coerceAtLeast(40)
      if (area * d * d > MAX_PIXELS) d = sqrt(MAX_PIXELS / area)
      val w = (wDp.coerceAtLeast(40) * d).toInt()
      val h = (hDp.coerceAtLeast(40) * d).toInt()
      val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
      val c = Canvas(bmp)
      val p = TextPaint(Paint.ANTI_ALIAS_FLAG)
      val mono = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
      val monoBold = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
      val dot = if (NothingFonts.available(NothingFont.NDOT_57)) NothingFonts.typeface(NothingFont.NDOT_57)
      else Typeface.create("sans-serif-light", Typeface.NORMAL)

      // Card
      p.color = (look.cardAlpha shl 24) or (Widgets.CARD and 0xFFFFFF)
      c.drawRoundRect(RectF(0f, 0f, w.toFloat(), h.toFloat()), 24 * d, 24 * d, p)

      val sp = prefs(context)
      val offline = sp.getBoolean("offline", false)
      val at = sp.getLong("at", 0)
      val compact = hDp < 80
      val pad = (if (compact) 10 else 14) * d

      // Header: PC name in spaced monospace (JNToolz wordmark) and a live dot. Compact widgets keep only the dot.
      val dotR = 3.5f * d
      p.color = if (offline || at == 0L) Widgets.ACCENT else Widgets.INK
      c.drawCircle(w - pad - dotR, pad + dotR + 1 * d, dotR, p)
      var top = pad
      if (!compact) {
        p.typeface = monoBold
        p.textSize = 10.5f * d
        p.letterSpacing = 0.15f
        p.color = Widgets.MUTED
        val name = (App.instance.prefs.pc.value?.name ?: "PC").uppercase()
        val fitted = TextUtils.ellipsize(name, p, w - 2 * pad - 4 * dotR - 8 * d, TextUtils.TruncateAt.END).toString()
        c.drawText(fitted, pad, pad + 9 * d, p)
        p.letterSpacing = 0f
        top = pad + 22 * d
      }

      // Footer: when it was measured, or why it's stale. Only when there's room.
      val showFoot = hDp >= 100
      val bottom = h - pad - if (showFoot) 16 * d else 0f
      if (showFoot) {
        p.typeface = mono
        p.textSize = 9 * d
        p.letterSpacing = 0.1f
        p.color = if (offline) Widgets.ACCENT else Widgets.MUTED
        val foot = when {
          at == 0L -> "TAP TO LOAD"
          offline -> "OFFLINE · TAP TO RETRY"
          else -> "UPDATED " + SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(at))
        }
        c.drawText(foot, w - pad - p.measureText(foot), h - pad, p)
        p.letterSpacing = 0f
      }

      val all = metrics(context)
      if (at == 0L || all.isEmpty()) {
        p.typeface = dot
        p.textSize = (minOf(bottom - top, w - 2 * pad) * 0.32f).coerceIn(14 * d, 26 * d)
        p.color = Widgets.MUTED
        val t = "NO DATA"
        c.drawText(t, (w - p.measureText(t)) / 2, (top + bottom) / 2 + p.textSize * 0.35f, p)
        return bmp
      }

      // Grid: one row of columns at least 58dp wide, or 2 x 2 when the widget is tall and narrow.
      val gap = 10 * d
      val innerW = w - 2 * pad
      val bandH = bottom - top
      val maxCols = ((innerW + gap) / (58 * d + gap)).toInt().coerceIn(1, 5)
      val twoRows = all.size >= 4 && maxCols < 4 && bandH >= 2 * 56 * d + gap
      val cols = if (twoRows) 2 else minOf(all.size, maxCols)
      val rows = if (twoRows) 2 else 1
      val shown = all.take(cols * rows)
      val cw = (innerW - gap * (cols - 1)) / cols
      val ch = (bandH - gap * (rows - 1)) / rows

      // Ndot digit height per text size, measured once, so numbers fill the cell without spilling.
      p.typeface = dot
      p.textSize = 100f
      val probe = Rect().also { p.getTextBounds("0", 0, 1, it) }
      val digitPerSize = probe.height() / 100f

      if (offline) c.saveLayerAlpha(0f, 0f, w.toFloat(), h.toFloat(), 115)
      shown.forEachIndexed { i, m ->
        val x = pad + (i % cols) * (cw + gap)
        val y = top + (i / cols) * (ch + gap)
        val labelSize = 9 * d
        val barH = 3 * d
        val labelBase = y + ch
        val barY = labelBase - labelSize - 6 * d
        val numBase = barY - 7 * d

        // Label
        p.typeface = mono
        p.textSize = labelSize
        p.letterSpacing = 0.12f
        p.color = Widgets.MUTED
        c.drawText(m.label, x, labelBase, p)
        p.letterSpacing = 0f

        // Bar: hairline track, white fill, red when hot.
        p.color = Widgets.TRACK
        c.drawRoundRect(RectF(x, barY, x + cw, barY + barH), barH / 2, barH / 2, p)
        p.color = if (m.hot) Widgets.ACCENT else Widgets.INK
        val f = m.fraction.coerceIn(0f, 1f)
        if (f > 0f) c.drawRoundRect(RectF(x, barY, x + maxOf(cw * f, barH), barY + barH), barH / 2, barH / 2, p)

        // Number + unit, as big as the cell allows.
        val num = m.value.toString()
        var size = ((numBase - y) / digitPerSize).coerceAtMost(46 * d)
        p.typeface = dot
        p.textSize = size
        val unitGap = 2 * d
        val fullW = p.measureText(num) + unitGap + p.measureText(m.unit) * 0.45f
        if (fullW > cw) size *= cw / fullW
        if (size < 8 * d) return@forEachIndexed
        p.textSize = size
        p.color = if (m.hot) Widgets.ACCENT else Widgets.INK
        c.drawText(num, x, numBase, p)
        val nw = p.measureText(num)
        p.textSize = size * 0.45f
        p.color = Widgets.MUTED
        c.drawText(m.unit, x + nw + unitGap, numBase, p)
      }
      if (offline) c.restore()
      return bmp
    }
  }
}
