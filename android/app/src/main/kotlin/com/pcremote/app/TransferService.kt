package com.pcremote.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.pcremote.app.data.FolderDownload
import com.pcremote.app.data.TransferState
import com.pcremote.app.data.Transfers
import com.pcremote.app.net.releaseRelayIfUnused
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Keeps file transfers going with the app closed or swiped away: shows their progress in a
 * notification with Cancel, holds the CPU and Wi-Fi awake, and ends by itself when nothing is left.
 * The transfers themselves live in [Transfers].
 */
class TransferService : Service() {
  private var scope: CoroutineScope? = null
  private var wifiLock: WifiManager.WifiLock? = null
  private var wakeLock: PowerManager.WakeLock? = null

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    // Every start has to be answered with a notification, also the one from Cancel.
    ServiceCompat.startForeground(
      this, NOTIF_ID, progress(),
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0,
    )
    if (intent?.action == ACTION_CANCEL) Transfers.cancel()
    if (scope == null) begin()
    return START_NOT_STICKY
  }

  private fun begin() {
    @Suppress("DEPRECATION")
    wifiLock = (applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager)
      .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "pcremote:transfer").apply { setReferenceCounted(false); acquire() }
    wakeLock = (getSystemService(Context.POWER_SERVICE) as PowerManager)
      .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "pcremote:transfer").apply { acquire(6 * 60 * 60 * 1000L) }
    val nm = getSystemService(NotificationManager::class.java)
    scope = CoroutineScope(SupervisorJob() + Dispatchers.Main).also { sc ->
      sc.launch { Transfers.results.collect { nm.notify(DONE_ID, result(it)) } }
      sc.launch {
        while (Transfers.isBusy) {
          nm.notify(NOTIF_ID, progress())
          delay(700)
        }
        delay(300) // the last result still comes through
        if (!Transfers.isBusy) {
          ServiceCompat.stopForeground(this@TransferService, ServiceCompat.STOP_FOREGROUND_REMOVE)
          stopSelf()
        } else {
          end(); begin()
        }
      }
    }
  }

  private fun end() {
    scope?.cancel()
    scope = null
    runCatching { wifiLock?.release() }
    runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
  }

  /** Android 15 gives this kind of service 6 hours a day: go on without it for as long as the app lives. */
  override fun onTimeout(startId: Int, fgsType: Int) {
    stopSelf()
  }

  override fun onDestroy() {
    end()
    releaseRelayIfUnused()
    super.onDestroy()
  }

  private fun builder(): NotificationCompat.Builder {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      getSystemService(NotificationManager::class.java)
        .createNotificationChannel(NotificationChannel(CHANNEL, "File transfers", NotificationManager.IMPORTANCE_LOW))
    }
    val open = PendingIntent.getActivity(this, 5, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
    return NotificationCompat.Builder(this, CHANNEL).setContentIntent(open).setSilent(true).setOnlyAlertOnce(true)
  }

  private fun progress(): Notification {
    val f = Transfers.folder.value?.takeIf { it.active }
    val s = Transfers.state.value
    val more = Transfers.queued.value.let { if (it > 0) "$it more waiting" else null }
    var upload = false
    var title = "Transferring files"
    var text = more ?: "Starting"
    var pct = -1
    when {
      s is TransferState.Sending -> {
        upload = true
        title = "Sending ${s.name}" + if (s.count > 1) " (${s.index} of ${s.count})" else ""
        text = s.info.line()
        pct = (s.progress * 100).toInt()
      }
      s is TransferState.Receiving && s.info != null -> {
        title = "Downloading ${s.name}" + if (s.count > 1) " (${s.index} of ${s.count})" else ""
        text = s.info.line()
        pct = (s.progress * 100).toInt()
      }
      f != null -> {
        title = "Downloading ${f.name}"
        when (f.phase) {
          FolderDownload.Phase.SCANNING -> text = "Counting files: ${f.filesTotal}"
          FolderDownload.Phase.CONFIRM -> text = "Open PC Remote to start it"
          else -> {
            text = "${f.filesDone} of ${f.filesTotal} files · ${f.info.line()}"
            pct = (f.info.progress * 100).toInt()
          }
        }
      }
    }
    val cancel = PendingIntent.getService(this, 6, Intent(this, TransferService::class.java).setAction(ACTION_CANCEL), PendingIntent.FLAG_IMMUTABLE)
    return builder()
      .setSmallIcon(if (upload) android.R.drawable.stat_sys_upload else android.R.drawable.stat_sys_download)
      .setContentTitle(title)
      .setContentText(text)
      .setStyle(NotificationCompat.BigTextStyle().bigText(listOfNotNull(text, more.takeIf { it != text }).joinToString("\n")))
      .setProgress(100, pct.coerceAtLeast(0), pct < 0)
      .setOngoing(true)
      .addAction(0, "Cancel", cancel)
      .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
      .build()
  }

  private fun result(r: Transfers.Result): Notification = builder()
    .setSmallIcon(if (r.ok) android.R.drawable.stat_sys_download_done else android.R.drawable.stat_notify_error)
    .setContentTitle(r.title)
    .setContentText(r.text)
    .setStyle(NotificationCompat.BigTextStyle().bigText(r.text))
    .setAutoCancel(true)
    .build()

  companion object {
    private const val CHANNEL = "transfers"
    private const val ACTION_CANCEL = "cancel"
    private const val NOTIF_ID = 47802
    private const val DONE_ID = 47803

    /**
     * [uris] = files other apps let us read: the service gets that right too, because it would
     * otherwise end with the screen that picked or shared them.
     */
    fun start(context: Context, uris: List<Uri>) {
      val plain = Intent(context, TransferService::class.java)
      val foreign = uris.filter { it.scheme == "content" }.take(500)
      val started = foreign.isNotEmpty() && runCatching {
        val clip = ClipData.newRawUri("files", foreign.first())
        foreign.drop(1).forEach { clip.addItem(ClipData.Item(it)) }
        ContextCompat.startForegroundService(context, Intent(plain).apply { clipData = clip; addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION) })
      }.isSuccess
      // Our own saved files can't be granted that way and don't need it.
      if (!started) runCatching { ContextCompat.startForegroundService(context, plain) }
    }
  }
}
