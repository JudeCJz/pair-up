package com.pcremote.app.net

import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.Settings
import com.pcremote.app.App
import com.pcremote.app.data.SavedPc
import com.pcremote.app.start
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** A scanned pcremote://pair?h=<ip,ip>&n=<pc name>&c=<one-time code> link. */
data class QrLink(val hosts: List<String>, val pcName: String, val code: String) {
  companion object {
    fun parse(uri: Uri?): QrLink? {
      if (uri == null || uri.scheme != "pcremote" || uri.host != "pair") return null
      val hosts = uri.getQueryParameter("h")?.split(',')?.map { it.trim() }?.filter { it.matches(Regex("""\d{1,3}(\.\d{1,3}){3}""")) }.orEmpty()
      val code = uri.getQueryParameter("c")?.takeIf { it.length in 8..32 } ?: return null
      if (hosts.isEmpty()) return null
      return QrLink(hosts, uri.getQueryParameter("n") ?: hosts.first(), code)
    }
  }
}

sealed interface QrState {
  data object Idle : QrState
  data class Pairing(val pcName: String) : QrState
  data class Done(val pcName: String) : QrState
  data class Failed(val message: String) : QrState
}

/** Pairs from a scanned QR code: tries each address the PC listed until one answers. */
object QrPairing {
  private val _state = MutableStateFlow<QrState>(QrState.Idle)
  val state: StateFlow<QrState> = _state.asStateFlow()

  fun phoneName(context: Context): String =
    Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME)?.takeIf { it.isNotBlank() }
      ?: "${Build.MANUFACTURER.replaceFirstChar { it.uppercase() }} ${Build.MODEL}"

  suspend fun pair(context: Context, link: QrLink) {
    _state.value = QrState.Pairing(link.pcName)
    val old = App.instance.prefs.pc.value?.takeIf { it.name.equals(link.pcName, ignoreCase = true) }?.token ?: 0L
    var last: PairResult = PairResult.NoReply
    for (host in link.hosts) {
      val r = Discovery.pair(context, host, link.code, phoneName(context), old, Discovery.KIND_QR)
      last = r
      if (r is PairResult.Ok) {
        val saved = SavedPc(host, r.pcName, r.token, r.key)
        App.instance.prefs.savePc(saved)
        App.instance.conn.start(saved)
        _state.value = QrState.Done(r.pcName)
        return
      }
      if (r != PairResult.NoReply) break // the PC answered: no point trying other addresses
    }
    _state.value = QrState.Failed(
      when (last) {
        PairResult.WrongPin -> "This QR code was already used or has expired. Open a new one from the PC's tray menu."
        PairResult.Locked -> "Too many tries. Wait a minute, then try again."
        else -> "Couldn't reach ${link.pcName}. Make sure this phone is on the same Wi-Fi."
      },
    )
  }

  fun clear() {
    _state.value = QrState.Idle
  }
}
