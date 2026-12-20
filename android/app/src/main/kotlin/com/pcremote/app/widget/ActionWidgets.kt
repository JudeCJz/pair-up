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
import com.pcremote.app.data.MacroIcon
import com.pcremote.app.net.LinkState

// ---------------------------------------------------------------- Actions (v1.4 W)

/**
 * The user's own button row: 1 to 8 slots, each any [com.pcremote.app.actions.PcAction] (macros by
 * name). One card, rounded ripple tap zones, 26dp white icons, optional micro labels.
 * One row up to 4 slots; two rows for 5-8 (or for 3-4 on a tall, narrow widget) when it is tall enough.
 */
class ActionsWidget : AppWidgetProvider() {
  override fun onUpdate(context: Context, mgr: AppWidgetManager, ids: IntArray) = update(context)

  override fun onAppWidgetOptionsChanged(context: Context, mgr: AppWidgetManager, id: Int, options: Bundle) = update(context)

  override fun onDeleted(context: Context, ids: IntArray) {
    WidgetLook.delete(context, ids)
    WidgetSlots.delete(context, ids)
  }

  override fun onReceive(context: Context, intent: Intent) {
    if (WidgetRun.handle(this, context, intent)) return
    super.onReceive(context, intent)
  }

  companion object {
    /** Below this height two rows of icons (plus margins) would be cramped. */
    private const val TWO_ROWS_MIN_DP = 96

    /** How many rows [n] slots get on a [wDp] x [hDp] widget. */
    fun rows(n: Int, wDp: Int, hDp: Int): Int = when {
      n <= 2 || hDp < TWO_ROWS_MIN_DP -> 1
      n >= 5 -> 2
      else -> if (wDp / n < 56) 2 else 1 // 3-4 slots squeezed under 56dp each: make a grid
    }

    /** [clicks] = false for the configure screen's preview, so tapping it does nothing. */
    fun views(context: Context, id: Int, look: WidgetLook, slots: List<WidgetSlot>, wDp: Int, hDp: Int, clicks: Boolean = true): RemoteViews {
      val v = RemoteViews(context.packageName, R.layout.widget_actions)
      val visible = !clicks || ((context.applicationContext as? App)?.conn?.state?.value is LinkState.Online)
      v.setInt(R.id.w_root, "setBackgroundResource", if (visible) look.cardRes else R.drawable.widget_card_none)
      val list = slots.take(WidgetSlots.MAX).ifEmpty { WidgetSlots.DEFAULT_ACTIONS }
      val rows = rows(list.size, wDp, hDp)
      val perRow = (list.size + rows - 1) / rows
      // Auto labels look at the height of one row, so a two-row widget needs to be taller for them.
      val labels = look.showLabels(hDp / rows)
      v.removeAllViews(R.id.w_row1)
      v.removeAllViews(R.id.w_row2)
      v.setViewVisibility(R.id.w_row1, if (visible) View.VISIBLE else View.INVISIBLE)
      v.setViewVisibility(R.id.w_row2, when {
        rows != 2 -> View.GONE
        visible -> View.VISIBLE
        else -> View.INVISIBLE
      })
      for (r in 0 until rows) {
        val row = if (r == 0) R.id.w_row1 else R.id.w_row2
        for (c in 0 until perRow) {
          val i = r * perRow + c
          val slot = list.getOrNull(i)
          // A short last row keeps the grid: blank, invisible cells fill it up.
          v.addView(row, if (slot == null) blank(context) else slotViews(context, id, i, slot, labels, clicks))
        }
      }
      return v
    }

    private fun blank(context: Context) = RemoteViews(context.packageName, R.layout.widget_slot).apply {
      setViewVisibility(R.id.w_slot, View.INVISIBLE)
    }

    private fun slotViews(context: Context, id: Int, index: Int, slot: WidgetSlot, labels: Boolean, clicks: Boolean): RemoteViews {
      val s = RemoteViews(context.packageName, R.layout.widget_slot)
      val px = (28 * context.resources.displayMetrics.density).toInt().coerceIn(48, 128)
      val tint = if (slot.destructive) Widgets.ACCENT else Widgets.INK
      val customBmp = MacroIcon.widgetBitmap(slot.customIcon(context), px, tint)
      if (customBmp != null) {
        s.setImageViewBitmap(R.id.w_slot_icon, customBmp)
      } else {
        s.setImageViewResource(R.id.w_slot_icon, slot.action.icon)
        s.setInt(R.id.w_slot_icon, "setColorFilter", tint)
      }
      s.setTextViewText(R.id.w_slot_label, slot.label(context).uppercase())
      s.setViewVisibility(R.id.w_slot_label, if (labels) View.VISIBLE else View.GONE)
      s.setContentDescription(R.id.w_slot, slot.title(context))
      if (clicks) s.setOnClickPendingIntent(R.id.w_slot, WidgetRun.pending(context, ActionsWidget::class.java, id, index, slot))
      return s
    }

    fun update(context: Context) {
      val mgr = AppWidgetManager.getInstance(context)
      for (id in Widgets.ids(context, ActionsWidget::class.java)) {
        val (w, h) = Widgets.sizeDp(context, id, 250, 60)
        val slots = WidgetSlots.load(context, id, WidgetSlots.DEFAULT_ACTIONS)
        runCatching { mgr.updateAppWidget(id, views(context, id, WidgetLook.load(context, id), slots, w, h)) }
      }
    }
  }
}
