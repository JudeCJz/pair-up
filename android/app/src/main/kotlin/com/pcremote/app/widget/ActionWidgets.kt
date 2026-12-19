package com.pcremote.app.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.RemoteViews
import com.pcremote.app.R
import java.util.Collections

// ---------------------------------------------------------------- Actions (v1.4 W)

/**
 * The user's own button row: 1 to 8 slots, each any [com.pcremote.app.actions.PcAction] (macros by
 * name). One card, rounded ripple tap zones, 26dp white icons, optional micro labels, like Power.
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
      v.setInt(R.id.w_root, "setBackgroundResource", look.cardRes)
      val list = slots.take(WidgetSlots.MAX).ifEmpty { WidgetSlots.DEFAULT_ACTIONS }
      val rows = rows(list.size, wDp, hDp)
      val perRow = (list.size + rows - 1) / rows
      // Auto labels look at the height of one row, so a two-row widget needs to be taller for them.
      val labels = look.showLabels(hDp / rows)
      v.removeAllViews(R.id.w_row1)
      v.removeAllViews(R.id.w_row2)
      v.setViewVisibility(R.id.w_row2, if (rows == 2) View.VISIBLE else View.GONE)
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
      s.setImageViewResource(R.id.w_slot_icon, slot.action.icon)
      s.setInt(R.id.w_slot_icon, "setColorFilter", if (slot.destructive) Widgets.ACCENT else Widgets.INK)
      s.setTextViewText(R.id.w_slot_label, slot.label(context).uppercase())
      s.setViewVisibility(R.id.w_slot_label, if (labels) View.VISIBLE else View.GONE)
      s.setContentDescription(R.id.w_slot, slot.title(context))
      if (clicks) s.setOnClickPendingIntent(R.id.w_slot, WidgetRun.pending(context, ActionsWidget::class.java, WidgetRun.KIND_ACTIONS, id, index, slot))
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

// ---------------------------------------------------------------- One action (v1.4 W)

/**
 * A 1x1 tile in the Speaker widget's look: one big icon, one tap. Defaults to a PC screenshot saved
 * straight to the phone's gallery; the configure screen can make it any action (camera photo,
 * Unlock PC, a macro...). The card turns red while the action runs.
 */
class OneActionWidget : AppWidgetProvider() {
  override fun onUpdate(context: Context, mgr: AppWidgetManager, ids: IntArray) = update(context)

  override fun onAppWidgetOptionsChanged(context: Context, mgr: AppWidgetManager, id: Int, options: Bundle) = update(context)

  override fun onDeleted(context: Context, ids: IntArray) {
    WidgetLook.delete(context, ids)
    WidgetSlots.delete(context, ids)
    for (id in ids) busy.remove(id)
  }

  override fun onReceive(context: Context, intent: Intent) {
    if (WidgetRun.handle(this, context, intent)) return
    super.onReceive(context, intent)
  }

  companion object {
    /** Widget ids whose action is running right now (in memory: a restart always shows them idle). */
    private val busy: MutableSet<Int> = Collections.synchronizedSet(HashSet())

    /** Auto labels: only when the tile is tall enough that the label doesn't shrink the icon much. */
    private const val AUTO_LABEL_DP = 100

    fun slot(context: Context, id: Int): WidgetSlot = WidgetSlots.load(context, id, WidgetSlots.DEFAULT_ONE).first()

    fun views(context: Context, id: Int, look: WidgetLook, slot: WidgetSlot, hDp: Int, isBusy: Boolean = false, clicks: Boolean = true): RemoteViews {
      val v = RemoteViews(context.packageName, R.layout.widget_one)
      v.setInt(R.id.w_root, "setBackgroundResource", if (isBusy) R.drawable.widget_card_on else look.cardRes)
      v.setImageViewResource(R.id.w_icon, slot.action.icon)
      // On the red "working" card a red icon would vanish, so it is white then.
      v.setInt(R.id.w_icon, "setColorFilter", if (slot.destructive && !isBusy) Widgets.ACCENT else Widgets.INK)
      val label = when (look.labels) {
        WidgetLook.LABELS_ON -> true
        WidgetLook.LABELS_OFF -> false
        else -> hDp >= AUTO_LABEL_DP
      }
      v.setViewVisibility(R.id.w_label, if (label) View.VISIBLE else View.GONE)
      v.setTextViewText(R.id.w_label, slot.label(context).uppercase())
      v.setTextColor(R.id.w_label, if (isBusy) Widgets.INK else Widgets.MUTED)
      val pad = (16 * context.resources.displayMetrics.density).toInt()
      v.setViewPadding(R.id.w_icon, pad, pad, pad, if (label) pad / 3 else pad)
      v.setContentDescription(R.id.w_root, if (isBusy) "${slot.title(context)}: working" else slot.title(context))
      if (clicks) {
        v.setOnClickPendingIntent(R.id.w_root, WidgetRun.pending(context, OneActionWidget::class.java, WidgetRun.KIND_ONE, id, 0, slot, busyId = id))
      }
      return v
    }

    /** Red card on / off while [id]'s action runs (called by [ActionService] on the main thread). */
    fun setBusy(context: Context, id: Int, on: Boolean) {
      if (on) busy.add(id) else busy.remove(id)
      updateOne(context, id)
    }

    private fun updateOne(context: Context, id: Int) {
      val mgr = AppWidgetManager.getInstance(context)
      val (_, h) = Widgets.sizeDp(context, id, 70, 70)
      runCatching { mgr.updateAppWidget(id, views(context, id, WidgetLook.load(context, id), slot(context, id), h, id in busy)) }
    }

    fun update(context: Context) {
      for (id in Widgets.ids(context, OneActionWidget::class.java)) updateOne(context, id)
    }
  }
}
