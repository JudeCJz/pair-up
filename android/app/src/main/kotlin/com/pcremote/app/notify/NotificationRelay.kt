package com.pcremote.app.notify

import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationManagerCompat
import com.pcremote.app.App
import com.pcremote.app.net.OneShot
import com.pcremote.app.net.Proto
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * Shows new phone notifications on the PC (UDP type 0x60), over the local network or the internet
 * relay, also while the app is closed. Android starts this service itself once the user allowed
 * notification access; without the switch in the app it does nothing.
 *
 * Nothing is stored or logged: a notification is sealed for the paired PC and forgotten.
 */
class NotificationRelay : NotificationListenerService() {
  /** Last text sent per notification, so an app refreshing the same one doesn't repeat it. */
  private val sent = object : LinkedHashMap<String, String>(32, 0.75f, true) {
    override fun removeEldestEntry(e: MutableMap.MutableEntry<String, String>?) = size > 60
  }

  override fun onNotificationPosted(sbn: StatusBarNotification?) {
    val prefs = App.instance.prefs
    if (sbn == null || !prefs.notifyPc.value || prefs.pc.value == null || sbn.packageName == packageName) return
    val n = sbn.notification ?: return
    // Progress bars, music players, "running in the background" and group headers aren't news.
    if (sbn.isOngoing || n.flags and (Notification.FLAG_GROUP_SUMMARY or Notification.FLAG_FOREGROUND_SERVICE) != 0) return
    if (n.category == Notification.CATEGORY_TRANSPORT || n.category == Notification.CATEGORY_PROGRESS || n.category == Notification.CATEGORY_SERVICE) return
    val rank = Ranking()
    if (currentRanking?.getRanking(sbn.key, rank) == true && rank.importance < NotificationManager.IMPORTANCE_DEFAULT) return // silent ones

    val pkg = sbn.packageName
    val label = runCatching { packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg.substringAfterLast('.'))
    prefs.sawNotifyApp(pkg, label)
    if (pkg in prefs.notifyMuted.value) return
    val x = n.extras ?: return
    val title = x.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
    val text = (x.getCharSequence(Notification.EXTRA_TEXT) ?: x.getCharSequence(Notification.EXTRA_BIG_TEXT))?.toString().orEmpty()
    if (title.isBlank() && text.isBlank()) return
    val content = "$title\n$text"
    if (sent.put(sbn.key, content) == content) return
    PcNotifier.send(this, label, title, text)
  }

  override fun onNotificationRemoved(sbn: StatusBarNotification?) {
    sbn?.let { sent.remove(it.key) }
  }

  companion object {
    fun allowed(context: Context) = context.packageName in NotificationManagerCompat.getEnabledListenerPackages(context)

    /** Android sometimes leaves the listener unbound after an app update; ask for it again. */
    fun ensureBound(context: Context) {
      if (allowed(context) && App.instance.prefs.notifyPc.value) {
        runCatching { requestRebind(ComponentName(context, NotificationRelay::class.java)) }
      }
    }
  }
}

object PcNotifier {
  /** One thread that goes away when idle; a flood keeps only the newest 20. */
  private val io = ThreadPoolExecutor(1, 1, 10, TimeUnit.SECONDS, LinkedBlockingQueue(20), { r -> Thread(r, "pcremote-notify").apply { isDaemon = true } }, ThreadPoolExecutor.DiscardOldestPolicy())
    .apply { allowCoreThreadTimeOut(true) }
  @Volatile private var retryAt = 0L

  fun send(context: Context, app: String, title: String, text: String, onResult: ((Boolean) -> Unit)? = null) {
    val c = context.applicationContext
    // PC off or unreachable: don't wake the radio for every notification of the next minutes.
    if (onResult == null && SystemClock.elapsedRealtime() < retryAt) return
    runCatching {
      io.execute {
        val ok = OneShot.request(c, Proto.NOTIFY, payload(app, title, text), answer = Proto.ACK, timeoutMs = 2500) != null
        retryAt = if (ok) 0L else SystemClock.elapsedRealtime() + 3 * 60_000L
        onResult?.invoke(ok)
      }
    }
  }

  /** Short enough for one network packet, whatever the language. */
  private fun payload(vararg parts: String): ByteArray {
    val limits = intArrayOf(30, 60, 220)
    val b = parts.mapIndexed { i, s ->
      var t = s.trim().take(limits[i])
      if (t.isNotEmpty() && t.last().isHighSurrogate()) t = t.dropLast(1)
      t.toByteArray(Charsets.UTF_8)
    }
    return ByteBuffer.allocate(b.sumOf { it.size + 2 }).order(ByteOrder.LITTLE_ENDIAN)
      .apply { b.forEach { putShort(it.size.toShort()); put(it) } }.array()
  }
}
