package com.pairup.app.net

import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.Settings
import com.pairup.app.App
import com.pairup.app.data.SavedPc
import com.pairup.app.start
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

/** A scanned pairup://pair?h=<ip,ip>&n=<pc name>&c=<one-time code> link. */
data class QrLink(
  val hosts: List<String>,
  val pcName: String,
  val code: String,
  val relayId: String = "",
  val relayUrl: String = "",
) {
  companion object {
    private val IPV4 = Regex("""\d{1,3}(\.\d{1,3}){3}""")

    fun parse(uri: Uri?): QrLink? {
      if (uri == null || uri.scheme != "pairup" || uri.host != "pair") return null
      val hosts = uri.getQueryParameter("h")?.split(',')?.map { it.trim() }?.filter { it.matches(IPV4) }.orEmpty()
      val code = uri.getQueryParameter("c")?.takeIf { it.length in 8..32 } ?: return null
      if (hosts.isEmpty()) return null
      val relayId = uri.getQueryParameter("rid")?.trim()
        ?: uri.getQueryParameter("relayId")?.trim()
        ?: ""
      val relayUrl = uri.getQueryParameter("rurl")?.trim()
        ?: uri.getQueryParameter("relayUrl")?.trim()
        ?: ""
      return QrLink(hosts, uri.getQueryParameter("n") ?: hosts.first(), code, relayId, relayUrl)
    }

    fun parseJson(raw: String): QrLink? = runCatching {
      val o = JSONObject(raw.trim())
      val hostsList = mutableListOf<String>()
      val arr = o.optJSONArray("hosts") ?: o.optJSONArray("h")
      if (arr != null) {
        for (i in 0 until arr.length()) {
          val s = arr.optString(i).trim()
          if (s.matches(IPV4)) hostsList += s
        }
      } else {
        o.optString("h", "").split(',').map { it.trim() }.filterTo(hostsList) { it.matches(IPV4) }
      }
      val code = (o.optString("code", "").ifEmpty { o.optString("c", "") }).takeIf { it.length in 8..32 } ?: return null
      if (hostsList.isEmpty()) return null
      val name = o.optString("name", "").ifEmpty { o.optString("n", "") }.ifEmpty { hostsList.first() }
      val relayId = o.optString("relayId", "").ifEmpty { o.optString("rid", "") }.trim()
      val relayUrl = o.optString("relayUrl", "").ifEmpty { o.optString("rurl", "") }.trim()
      QrLink(hostsList, name, code, relayId, relayUrl)
    }.getOrNull()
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
    runCatching { App.instance.prefs.phoneNameOverride.value }.getOrNull()?.takeIf { it.isNotBlank() }
      ?: Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME)?.takeIf { it.isNotBlank() }
      ?: "${Build.MANUFACTURER.replaceFirstChar { it.uppercase() }} ${Build.MODEL}"

  suspend fun pair(context: Context, link: QrLink) {
    _state.value = QrState.Pairing(link.pcName)
    val existing = App.instance.prefs.pc.value?.takeIf { it.name.equals(link.pcName, ignoreCase = true) }
    val old = existing?.token ?: 0L
    var last: PairResult = PairResult.NoReply
    for (host in link.hosts) {
      val r = Discovery.pair(context, host, link.code, phoneName(context), old, Discovery.KIND_QR)
      last = r
      if (r is PairResult.Ok) {
        val prev = existing ?: App.instance.prefs.pc.value?.takeIf { it.name.equals(r.pcName, ignoreCase = true) }
        val relayId = r.relayId.ifEmpty { link.relayId }.ifEmpty { prev?.relayId ?: "" }
        val relayUrl = r.relayUrl.ifEmpty { link.relayUrl }.ifEmpty { prev?.relayUrl ?: "" }
        val saved = SavedPc(host, r.pcName, r.token, r.key, relayId, relayUrl)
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
