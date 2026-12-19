package com.pcremote.app.widget

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.pcremote.app.R
import com.pcremote.app.actions.ActionRunner
import com.pcremote.app.actions.PcAction

/**
 * Runs one widget action at a time per action (a second tap while it runs is ignored), in a
 * short-lived foreground service: a PC screenshot, a laptop camera photo or a macro with waits can
 * take longer than a broadcast receiver may live (~10 s), and a plain background thread could be
 * killed half way through saving to the gallery.
 *
 * - Android 14+: type `shortService` (no extra permission, ~3 min limit, [onTimeout] stops it).
 * - Android 10-13: type `dataSync`. Android 8-9: no type.
 * The notification ("Running Screenshot…") is silent and deferred, so quick jobs finish before
 * Android ever shows it; it goes away as soon as the last job ends. Results are toasted.
 */
class ActionService : Service() {
  private val main = Handler(Looper.getMainLooper())

  /** Running jobs by key (action + macro). Touched on the main thread only. */
  private val running = LinkedHashMap<String, Job>()
  private var lastStartId = 0

  private class Job(val action: PcAction, val label: String, val busyId: Int)

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    lastStartId = startId
    val action = PcAction.byId(intent?.getStringExtra(EXTRA_ACTION))
    val macroId = intent?.getStringExtra(EXTRA_MACRO)
    val busyId = intent?.getIntExtra(EXTRA_BUSY_ID, NO_WIDGET) ?: NO_WIDGET
    if (action == null) {
      goForeground() // startForegroundService() promised Android a startForeground(): keep it
      stopIfIdle()
      return START_NOT_STICKY
    }
    val key = action.id + "/" + (macroId ?: "")
    val fresh = key !in running
    if (fresh) running[key] = Job(action, WidgetSlot(action, macroId).label(this), busyId)
    // Always keep the startForeground() promise, even for a repeat tap that is ignored below.
    goForeground()
    if (!fresh) return START_NOT_STICKY // same action still running: one job at a time per action
    if (busyId != NO_WIDGET) OneActionWidget.setBusy(this, busyId, true)
    val app = applicationContext
    Thread({
      val msg = try {
        ActionRunner.run(app, action, macroId)
      } catch (e: Throwable) {
        "Something went wrong"
      }
      main.post { finished(key, msg) }
    }, "pcremote-widget-${action.id}").start()
    return START_NOT_STICKY
  }

  private fun finished(key: String, msg: String?) {
    val job = running.remove(key)
    if (job != null && job.busyId != NO_WIDGET) OneActionWidget.setBusy(applicationContext, job.busyId, false)
    msg?.let { Toast.makeText(applicationContext, it, Toast.LENGTH_SHORT).show() }
    if (running.isEmpty()) stopIfIdle() else goForeground()
  }

  private fun stopIfIdle() {
    if (running.isNotEmpty()) return
    runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
    // Only the newest start id stops the service, so a tap that arrived meanwhile still runs.
    stopSelfResult(lastStartId)
  }

  private fun goForeground() {
    val type = when {
      Build.VERSION.SDK_INT >= 34 -> ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE
      Build.VERSION.SDK_INT >= 29 -> ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
      else -> 0
    }
    try {
      ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(), type)
    } catch (e: Exception) {
      // Not allowed right now (e.g. a short service past its limit): the job still runs while
      // the process lives; nothing else to do.
    }
  }

  private fun notification(): Notification {
    val nm = getSystemService(NotificationManager::class.java)
    if (Build.VERSION.SDK_INT >= 26 && nm?.getNotificationChannel(CHANNEL) == null) {
      nm?.createNotificationChannel(
        NotificationChannel(CHANNEL, "Widget actions", NotificationManager.IMPORTANCE_LOW).apply {
          description = "Shown while a widget button is still working, for example saving a PC screenshot"
          setShowBadge(false)
        },
      )
    }
    val jobs = running.values.toList()
    val text = when (jobs.size) {
      0 -> "Working…"
      1 -> "Running ${jobs[0].label}…"
      else -> "Running ${jobs.size} actions…"
    }
    return NotificationCompat.Builder(this, CHANNEL)
      .setSmallIcon(jobs.firstOrNull()?.action?.icon ?: R.drawable.wic_app)
      .setContentTitle(text)
      .setOngoing(true)
      .setSilent(true)
      .setPriority(NotificationCompat.PRIORITY_LOW)
      .setCategory(NotificationCompat.CATEGORY_SERVICE)
      .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_DEFERRED)
      .build()
  }

  /** Android 14+: the short service's time is up. Must stop now or Android treats it as an ANR. */
  override fun onTimeout(startId: Int) = timedOut()

  /** Android 15+: a dataSync time limit (not reached in practice, but stop just the same). */
  override fun onTimeout(startId: Int, fgsType: Int) = timedOut()

  private fun timedOut() {
    if (running.isNotEmpty()) Toast.makeText(applicationContext, "Still working in the background", Toast.LENGTH_SHORT).show()
    clearBusy()
    running.clear()
    runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
    stopSelf()
  }

  override fun onDestroy() {
    clearBusy()
    super.onDestroy()
  }

  /** A One action widget must never stay red because its job outlived this service. */
  private fun clearBusy() {
    for (j in running.values) {
      if (j.busyId != NO_WIDGET) OneActionWidget.setBusy(applicationContext, j.busyId, false)
    }
  }

  companion object {
    private const val CHANNEL = "widget_actions"
    private const val NOTIFICATION_ID = 0x5743
    private const val NO_WIDGET = AppWidgetManager.INVALID_APPWIDGET_ID
    private const val EXTRA_ACTION = "pc_action"
    private const val EXTRA_MACRO = "macro"
    private const val EXTRA_BUSY_ID = "busy_id"

    /** Starts [action] in the service. False when Android refuses a foreground service right now. */
    fun start(context: Context, action: PcAction, macroId: String?, busyId: Int): Boolean {
      val i = Intent(context, ActionService::class.java)
        .putExtra(EXTRA_ACTION, action.id)
        .putExtra(EXTRA_BUSY_ID, busyId)
      macroId?.let { i.putExtra(EXTRA_MACRO, it) }
      return try {
        ContextCompat.startForegroundService(context, i)
        true
      } catch (e: Exception) {
        // ForegroundServiceStartNotAllowedException (Android 12+) or IllegalStateException.
        false
      }
    }
  }
}
