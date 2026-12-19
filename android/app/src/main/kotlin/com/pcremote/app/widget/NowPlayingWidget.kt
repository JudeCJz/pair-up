package com.pcremote.app.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.RemoteViews
import com.pcremote.app.App
import com.pcremote.app.R
import com.pcremote.app.actions.ActionRunner
import com.pcremote.app.actions.PcAction
import com.pcremote.app.net.MediaInfo
import com.pcremote.app.net.OneShot
import com.pcremote.app.net.Proto
import java.nio.ByteBuffer
import java.nio.ByteOrder

// ---------------------------------------------------------------- Now playing (v1.4 W)

/**
 * The song playing on the PC (title, artist, PC volume) with previous / play-pause / next and
 * volume down / up. Every tap sends the key, then asks the PC for MEDIA_INFO again; the app's live
 * connection also pushes fresh media info here (App.kt). Tap the text to refresh.
 * Two layouts: header + title above the controls when tall, everything in one row when short.
 */
class NowPlayingWidget : AppWidgetProvider() {
  override fun onUpdate(context: Context, mgr: AppWidgetManager, ids: IntArray) {
    update(context)
    Widgets.async(this) { fetch(context) }
  }

  override fun onAppWidgetOptionsChanged(context: Context, mgr: AppWidgetManager, id: Int, options: Bundle) = update(context)

  override fun onDeleted(context: Context, ids: IntArray) = WidgetLook.delete(context, ids)

  override fun onReceive(context: Context, intent: Intent) {
    if (intent.action == ACTION) {
      val op = intent.getIntExtra("arg", OP_REFRESH)
      Widgets.async(this) { tap(context, op) }
      return
    }
    super.onReceive(context, intent)
  }

  companion object {
    const val ACTION = "com.pcremote.app.widget.NOW"

    private const val OP_REFRESH = 0
    private const val OP_PREV = 1
    private const val OP_PLAY = 2
    private const val OP_NEXT = 3
    private const val OP_VOL_DOWN = 4
    private const val OP_VOL_UP = 5

    /** Tall layout from this height; below it, the one-row layout. */
    private const val TALL_DP = 130

    /** One-row layout shows the volume zones only when there is room for five 44dp zones and the text. */
    private const val ROW_VOLUME_DP = 320

    private fun prefs(context: Context) = context.getSharedPreferences("now_widget", Context.MODE_PRIVATE)

    /** Runs on the receiver's goAsync thread: at most ~1.5 s for the key + ~1.5 s for the answer. */
    private fun tap(context: Context, op: Int) {
      val action = when (op) {
        OP_PREV -> PcAction.PREV_TRACK
        OP_PLAY -> PcAction.PLAY_PAUSE
        OP_NEXT -> PcAction.NEXT_TRACK
        OP_VOL_DOWN -> PcAction.VOLUME_DOWN
        OP_VOL_UP -> PcAction.VOLUME_UP
        else -> null
      }
      if (action != null) {
        val msg = ActionRunner.run(context, action)
        if (msg != null) {
          // Key taps are silent on success, so any message means it didn't get through.
          Widgets.toast(context, msg)
          markOffline(context)
          update(context)
          return
        }
        // Give the PC's media session a moment to switch songs / apply the volume before asking.
        Thread.sleep(if (action == PcAction.VOLUME_DOWN || action == PcAction.VOLUME_UP) 150 else 400)
      }
      fetch(context)
    }

    private fun fetch(context: Context) {
      val body = runCatching { OneShot.request(context, Proto.MEDIA_INFO, answer = Proto.MEDIA_INFO_REPLY) }.getOrNull()
      val info = body?.let { parse(it) }
      if (info != null) save(context, info) else markOffline(context)
      update(context)
    }

    /** MEDIA_INFO_REPLY: volume u8, muted u8, playing u8, title (u16 len + UTF-8), artist (u16 len + UTF-8). Same as Connection. */
    fun parse(p: ByteArray): MediaInfo? = runCatching {
      if (p.size < 7) return null
      val bb = ByteBuffer.wrap(p).order(ByteOrder.LITTLE_ENDIAN)
      val vol = bb.get().toInt() and 0xFF
      val muted = bb.get().toInt() != 0
      val playing = bb.get().toInt() != 0
      fun str(): String {
        if (bb.remaining() < 2) return ""
        val n = (bb.getShort().toInt() and 0xFFFF).coerceAtMost(bb.remaining())
        val s = String(p, bb.position(), n, Charsets.UTF_8)
        bb.position(bb.position() + n)
        return s
      }
      MediaInfo(vol, muted, playing, str(), str())
    }.getOrNull()

    /** Also called by the app whenever its live connection gets media info. */
    fun save(context: Context, m: MediaInfo) {
      prefs(context).edit()
        .putInt("vol", m.volume).putBoolean("muted", m.muted).putBoolean("playing", m.playing)
        .putString("title", m.title).putString("artist", m.artist)
        .putLong("at", System.currentTimeMillis()).putBoolean("offline", false).apply()
    }

    private fun markOffline(context: Context) = prefs(context).edit().putBoolean("offline", true).apply()

    private class Shown(val title: String, val artist: String, val vol: String, val playing: Boolean, val dim: Boolean)

    private fun shown(context: Context): Shown {
      val sp = prefs(context)
      val paired = runCatching { App.instance.prefs.pc.value?.key != null }.getOrDefault(false)
      val at = sp.getLong("at", 0)
      val offline = sp.getBoolean("offline", false)
      val title = sp.getString("title", "").orEmpty().trim()
      val artist = sp.getString("artist", "").orEmpty().trim()
      val vol = sp.getInt("vol", -1)
      val volText = when {
        offline || at == 0L || vol < 0 -> "VOL --"
        sp.getBoolean("muted", false) -> "MUTED"
        else -> "VOL $vol"
      }
      val playing = !offline && sp.getBoolean("playing", false)
      return when {
        !paired -> Shown("Not paired", "Pair with a PC in the app", "VOL --", false, true)
        offline -> Shown("PC offline", "Tap to retry", volText, false, true)
        at == 0L -> Shown("Now playing", "Tap to load", volText, false, true)
        title.isEmpty() -> Shown("Nothing playing", "", volText, playing, true)
        else -> Shown(title, artist, volText, playing, false)
      }
    }

    fun views(context: Context, look: WidgetLook, wDp: Int, hDp: Int, clicks: Boolean = true): RemoteViews {
      val tall = hDp >= TALL_DP
      val v = RemoteViews(context.packageName, if (tall) R.layout.widget_now else R.layout.widget_now_row)
      v.setInt(R.id.w_root, "setBackgroundResource", look.cardRes)
      val s = shown(context)
      v.setTextViewText(R.id.w_title, s.title)
      v.setTextColor(R.id.w_title, if (s.dim) Widgets.MUTED else Widgets.INK)
      v.setTextViewText(R.id.w_artist, s.artist)
      v.setViewVisibility(R.id.w_artist, if (s.artist.isEmpty() && tall) View.GONE else View.VISIBLE)
      v.setTextViewText(R.id.w_vol, s.vol)
      v.setImageViewResource(R.id.w_play_icon, if (s.playing) R.drawable.wic_pause else R.drawable.wic_play)
      v.setContentDescription(R.id.w_play, if (s.playing) "Pause" else "Play")
      val volume = if (tall || wDp >= ROW_VOLUME_DP) View.VISIBLE else View.GONE
      v.setViewVisibility(R.id.w_vol_down, volume)
      v.setViewVisibility(R.id.w_vol_up, volume)
      v.setContentDescription(R.id.w_info, if (s.dim) "${s.title}. ${s.artist}" else "Now playing: ${s.title}, ${s.artist}. Tap to refresh.")
      if (clicks) {
        val cls = NowPlayingWidget::class.java
        v.setOnClickPendingIntent(R.id.w_info, Widgets.broadcast(context, cls, ACTION, OP_REFRESH))
        v.setOnClickPendingIntent(R.id.w_prev, Widgets.broadcast(context, cls, ACTION, OP_PREV))
        v.setOnClickPendingIntent(R.id.w_play, Widgets.broadcast(context, cls, ACTION, OP_PLAY))
        v.setOnClickPendingIntent(R.id.w_next, Widgets.broadcast(context, cls, ACTION, OP_NEXT))
        v.setOnClickPendingIntent(R.id.w_vol_down, Widgets.broadcast(context, cls, ACTION, OP_VOL_DOWN))
        v.setOnClickPendingIntent(R.id.w_vol_up, Widgets.broadcast(context, cls, ACTION, OP_VOL_UP))
      }
      return v
    }

    fun update(context: Context) {
      val mgr = AppWidgetManager.getInstance(context)
      for (id in Widgets.ids(context, NowPlayingWidget::class.java)) {
        val (w, h) = Widgets.sizeDp(context, id, 250, 140)
        runCatching { mgr.updateAppWidget(id, views(context, WidgetLook.load(context, id), w, h)) }
      }
    }
  }
}
