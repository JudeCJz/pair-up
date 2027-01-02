package com.pairup.app.data

import android.content.ComponentName
import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.service.notification.NotificationListenerService
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Lightweight listener used solely so MediaSessionManager.getActiveSessions() can read
 * the phone's currently playing media and send Play/Pause/Next/Prev from the PC Hero Card.
 */
class PairUpMediaListener : NotificationListenerService()

object PhoneMedia {
  const val CMD_PLAY_PAUSE = 15
  const val CMD_NEXT = 16
  const val CMD_PREV = 17

  private fun activeController(context: Context): MediaController? {
    val app = context.applicationContext
    val msm = app.getSystemService(MediaSessionManager::class.java) ?: return null
    val cn = ComponentName(app, PairUpMediaListener::class.java)
    val sessions = runCatching { msm.getActiveSessions(cn) }.getOrNull() ?: return null
    return sessions.firstOrNull {
      it.playbackState?.state == PlaybackState.STATE_PLAYING
    } ?: sessions.firstOrNull()
  }

  private fun trimUtf8(text: String, maxBytes: Int): ByteArray {
    val bytes = text.toByteArray(Charsets.UTF_8)
    if (bytes.size <= maxBytes) return bytes
    var end = maxBytes
    while (end > 0 && (bytes[end].toInt() and 0xC0) == 0x80) end--
    return bytes.copyOf(end)
  }

  /** Builds PHONE_MEDIA (0x64): [playing u8, titleLen u8, title..., artistLen u8, artist...]. */
  fun snapshot(context: Context): ByteArray {
    val ctrl = activeController(context)
    val playing = ctrl?.playbackState?.state == PlaybackState.STATE_PLAYING
    val meta = ctrl?.metadata
    val title = trimUtf8(meta?.getString(MediaMetadata.METADATA_KEY_TITLE).orEmpty().trim(), 96)
    val artist = trimUtf8(
      (meta?.getString(MediaMetadata.METADATA_KEY_ARTIST)
        ?: meta?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)).orEmpty().trim(),
      96,
    )
    val buf = ByteBuffer.allocate(3 + title.size + artist.size).order(ByteOrder.LITTLE_ENDIAN)
    buf.put(if (playing) 1 else 0)
    buf.put(title.size.toByte())
    buf.put(title)
    buf.put(artist.size.toByte())
    buf.put(artist)
    return buf.array()
  }

  fun control(context: Context, cmd: Int) {
    val ctrl = activeController(context) ?: return
    val tc = ctrl.transportControls
    runCatching {
      when (cmd) {
        CMD_PLAY_PAUSE -> {
          if (ctrl.playbackState?.state == PlaybackState.STATE_PLAYING) tc.pause() else tc.play()
        }
        CMD_NEXT -> tc.skipToNext()
        CMD_PREV -> tc.skipToPrevious()
      }
    }
  }
}
