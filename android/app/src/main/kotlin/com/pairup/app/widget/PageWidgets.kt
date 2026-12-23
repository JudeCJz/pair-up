package com.pairup.app.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.RemoteViews
import com.pairup.app.MainActivity
import com.pairup.app.R

/**
 * One button that opens the app right on a page: touchpad, keyboard, the PC's screen or its files.
 * (The other pages have their widgets already: PC sound, Air pointer, and PC actions for the tools.)
 */
abstract class PageWidget(private val key: String, private val layout: Int) : AppWidgetProvider() {
  override fun onUpdate(context: Context, mgr: AppWidgetManager, ids: IntArray) {
    update(context)
    Widgets.probe(context)
  }

  override fun onAppWidgetOptionsChanged(context: Context, mgr: AppWidgetManager, id: Int, options: Bundle) = update(context)

  /** Folder of one widget (only [FilesWidget] has them). */
  protected open fun folder(context: Context, id: Int): String? = null

  fun update(context: Context) {
    val ids = Widgets.ids(context, javaClass)
    if (ids.isEmpty()) return
    val online = Widgets.isConnected(context)
    ids.forEach { id ->
      val v = RemoteViews(context.packageName, layout)
      v.setInt(R.id.w_root, "setBackgroundResource", if (online) R.drawable.widget_card else R.drawable.widget_card_none)
      v.setViewVisibility(R.id.w_icon, if (online) View.VISIBLE else View.INVISIBLE)
      val roomy = Widgets.sizeDp(context, id, 64, 64).second >= 64
      v.setViewVisibility(R.id.w_label, if (!roomy) View.GONE else if (online) View.VISIBLE else View.INVISIBLE)
      val open = Intent(context, MainActivity::class.java).putExtra("open", key)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        .setData(android.net.Uri.parse("pairup-widget://$key/$id")) // one PendingIntent per widget
      folder(context, id)?.let {
        open.putExtra("folder", it)
        val name = it.trimEnd('\\').substringAfterLast('\\')
        v.setTextViewText(R.id.w_label, name)
        v.setContentDescription(R.id.w_root, name)
      }
      v.setOnClickPendingIntent(R.id.w_root, PendingIntent.getActivity(context, id, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
      AppWidgetManager.getInstance(context).updateAppWidget(id, v)
    }
  }

  companion object {
    fun updateAll(context: Context) = listOf(TouchpadWidget(), KeyboardWidget(), ScreenWidget(), FilesWidget()).forEach { it.update(context) }
  }
}

class TouchpadWidget : PageWidget("touchpad", R.layout.widget_touchpad)

class KeyboardWidget : PageWidget("keyboard", R.layout.widget_keyboard)

class ScreenWidget : PageWidget("screen", R.layout.widget_screen)

/** The PC's files, or one folder when it was added from that folder's menu. */
class FilesWidget : PageWidget("files", R.layout.widget_files) {
  override fun folder(context: Context, id: Int): String? = prefs(context).getString("$id", null)

  override fun onReceive(context: Context, intent: Intent) {
    if (intent.action == PINNED) {
      val id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, 0)
      val path = intent.getStringExtra("folder")
      if (id != 0 && path != null) {
        prefs(context).edit().putString("$id", path).commit()
        update(context)
      }
    } else super.onReceive(context, intent)
  }

  override fun onDeleted(context: Context, ids: IntArray) {
    prefs(context).edit().apply { ids.forEach { remove("$it") } }.apply()
  }

  companion object {
    private const val PINNED = "com.pairup.app.FOLDER_PINNED"

    private fun prefs(c: Context) = c.getSharedPreferences("widget_folders", Context.MODE_PRIVATE)

    /** Asks the launcher to add a widget that opens [path]. False = this launcher can't. */
    fun pin(context: Context, path: String): Boolean {
      val mgr = AppWidgetManager.getInstance(context)
      if (!mgr.isRequestPinAppWidgetSupported) return false
      val me = ComponentName(context, FilesWidget::class.java)
      // Mutable: Android puts the new widget's id into it. It can only reach this receiver.
      val done = PendingIntent.getBroadcast(
        context, path.hashCode(), Intent(PINNED).setComponent(me).putExtra("folder", path),
        PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0,
      )
      return mgr.requestPinAppWidget(me, null, done)
    }
  }
}
