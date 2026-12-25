package com.pairup.app.chat

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.pairup.app.net.Proto
import com.pairup.app.net.SecureSocket
import com.pairup.app.net.Streams
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.SecureRandom
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/** One message of the chat. [from] is "phone", "pc" or "ai". */
data class ChatMsg(
  val id: Long,
  val ts: Long,
  val from: String,
  val who: String,
  val kind: String,
  val text: String,
  val name: String,
  val mime: String,
  val size: Long,
  val dur: Long,
) {
  val hasFile get() = kind != "text"
}

/** Something this phone is sending that the PC hasn't taken yet. */
data class Outgoing(val cid: Long, val kind: String, val text: String, val name: String, val progress: Float, val failed: String?)

enum class ChatLink { Off, Connecting, On }

/**
 * The phone's side of the chat (stream kinds 38 and 39, see PROTOCOL.md). The PC keeps the history;
 * this keeps a copy so the chat opens at once, asks for what is newer and gets new messages as
 * they happen. It runs while a chat screen is open.
 */
object ChatClient {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private val random = SecureRandom()

  private val _messages = MutableStateFlow<List<ChatMsg>>(emptyList())
  val messages: StateFlow<List<ChatMsg>> = _messages.asStateFlow()
  private val _outgoing = MutableStateFlow<List<Outgoing>>(emptyList())
  val outgoing: StateFlow<List<Outgoing>> = _outgoing.asStateFlow()
  private val _link = MutableStateFlow(ChatLink.Off)
  val link: StateFlow<ChatLink> = _link.asStateFlow()
  /** Message id to how much of its file has arrived (0..1), while it is coming. */
  private val _downloads = MutableStateFlow<Map<Long, Float>>(emptyMap())
  val downloads: StateFlow<Map<Long, Float>> = _downloads.asStateFlow()
  /** Why the last download or upload failed, to show once. */
  private val _problem = MutableStateFlow<String?>(null)
  val problem: StateFlow<String?> = _problem.asStateFlow()

  private lateinit var appContext: Context
  private var users = 0
  private var job: Job? = null
  @Volatile private var socket: SecureSocket? = null
  private var loaded = false
  private val deleted = HashSet<Long>()
  private val texts = HashMap<Long, String>() // cid to text, still waiting for the PC

  @Synchronized fun acquire(context: Context) {
    appContext = context.applicationContext
    if (!loaded) { loaded = true; load() }
    users++
    if (job == null) job = scope.launch { run() }
  }

  @Synchronized fun release() {
    if (--users > 0) return
    users = 0
    job?.cancel(); job = null
    runCatching { socket?.close() }
    socket = null
    _link.value = ChatLink.Off
  }

  fun clearProblem() { _problem.value = null }

  // ---- the stream ---------------------------------------------------------------------------------

  private suspend fun run() {
    var wait = 1000L
    while (scope.isActive) {
      _link.value = ChatLink.Connecting
      try {
        val s = Streams.open(appContext, Proto.STREAM_CHAT, 5000)
        socket = s
        s.setReadTimeout(45_000) // the PC says something at least every 15 s
        val hello = ByteBuffer.allocate(9).order(ByteOrder.LITTLE_ENDIAN).put(1).putLong(lastId()).array()
        s.send(hello)
        listen(s)
        wait = 1000
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        // Lost or not reachable: try again.
      } finally {
        runCatching { socket?.close() }
        socket = null
        _link.value = ChatLink.Connecting
      }
      delay(wait)
      wait = (wait * 2).coerceAtMost(8000)
    }
  }

  private fun lastId() = _messages.value.maxOfOrNull { it.id } ?: 0L

  private fun listen(s: SecureSocket) {
    while (true) {
      val f = s.recv()
      if (f.isEmpty()) continue
      val body = ByteBuffer.wrap(f, 1, f.size - 1).order(ByteOrder.LITTLE_ENDIAN)
      when (f[0].toInt()) {
        1 -> parse(JSONObject(String(f, 1, f.size - 1, Charsets.UTF_8)))?.let(::upsert)
        2 -> {
          val cid = body.long
          synchronized(this) {
            texts.remove(cid)
            _outgoing.value = _outgoing.value.filterNot { it.cid == cid }
          }
        }
        3 -> remove(body.long)
        7 -> {
          val a = JSONArray(String(f, 1, f.size - 1, Charsets.UTF_8))
          for (i in 0 until a.length()) remove(a.getLong(i))
        }
        8 -> { _link.value = ChatLink.On; resendTexts(s) }
        else -> {}
      }
    }
  }

  private fun parse(o: JSONObject): ChatMsg? = runCatching {
    ChatMsg(
      id = o.getLong("id"), ts = o.optLong("ts"), from = o.getString("from"), who = o.optString("who"),
      kind = o.optString("kind", "text"), text = o.optString("text"), name = o.optString("name"),
      mime = o.optString("mime"), size = o.optLong("size"), dur = o.optLong("dur"),
    )
  }.getOrNull()

  @Synchronized private fun upsert(m: ChatMsg) {
    if (m.id in deleted) return
    val l = _messages.value
    _messages.value = if (l.any { it.id == m.id }) l.map { if (it.id == m.id) m else it } else (l + m).sortedBy { it.id }
    save()
  }

  @Synchronized private fun remove(id: Long) {
    deleted += id
    _messages.value = _messages.value.filterNot { it.id == id }
    File(appContext.cacheDir, "pc-open/chat").listFiles { f -> f.name.startsWith("${id}_") }?.forEach { it.delete() }
    save()
  }

  // ---- sending ------------------------------------------------------------------------------------

  fun sendText(text: String) {
    val t = text.trim()
    if (t.isEmpty()) return
    val cid = random.nextLong() and Long.MAX_VALUE
    synchronized(this) {
      texts[cid] = t
      _outgoing.value = _outgoing.value + Outgoing(cid, "text", t, "", 0f, null)
    }
    socket?.takeIf { _link.value == ChatLink.On }?.let { s -> scope.launch { runCatching { sendTextFrame(s, cid, t) } } }
  }

  private fun sendTextFrame(s: SecureSocket, cid: Long, text: String) {
    val b = text.toByteArray(Charsets.UTF_8)
    s.send(ByteBuffer.allocate(9 + b.size).order(ByteOrder.LITTLE_ENDIAN).put(3).putLong(cid).put(b).array())
  }

  private fun resendTexts(s: SecureSocket) {
    val waiting = synchronized(this) { texts.toMap() }
    for ((cid, t) in waiting) sendTextFrame(s, cid, t)
  }

  /** Messages the user just deleted: gone from the screen while the Undo bar waits. */
  private val _hidden = MutableStateFlow<Set<Long>>(emptySet())
  val hidden: StateFlow<Set<Long>> = _hidden.asStateFlow()

  /** Hides the message and asks "Undo?"; it is deleted on the PC and here when the time is up. */
  fun deleteWithUndo(id: Long) {
    _hidden.value = _hidden.value + id
    com.pairup.app.ui.Undo.offer(
      "Message deleted",
      onUndo = { _hidden.value = _hidden.value - id },
      commit = { delete(id); _hidden.value = _hidden.value - id },
    )
  }

  fun delete(id: Long) {
    remove(id)
    socket?.let { s -> scope.launch { runCatching { s.send(ByteBuffer.allocate(9).order(ByteOrder.LITTLE_ENDIAN).put(5).putLong(id).array()) } } }
  }

  fun dismiss(cid: Long) {
    synchronized(this) { texts.remove(cid); _outgoing.value = _outgoing.value.filterNot { it.cid == cid } }
  }

  /** Sends something the user picked (pictures, videos, sound, any file). */
  fun sendUri(context: Context, uri: Uri, caption: String = "") {
    val cr = context.contentResolver
    var name = "file"
    var size = -1L
    cr.query(uri, null, null, null, null)?.use { c ->
      if (c.moveToFirst()) {
        c.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 }?.let { name = c.getString(it) ?: name }
        c.getColumnIndex(OpenableColumns.SIZE).takeIf { it >= 0 }?.let { size = c.getLong(it) }
      }
    }
    val mime = cr.getType(uri).orEmpty()
    upload(name, mime, size, 0, caption) { cr.openInputStream(uri) ?: throw IOException("Can't read that file") }
  }

  /** Sends a recording or any file on this phone. */
  fun sendFile(file: File, name: String, mime: String, durMs: Long, caption: String = "") =
    upload(name, mime, file.length(), durMs, caption) { file.inputStream() }

  private fun kindOf(name: String, mime: String): String = when {
    mime.startsWith("image/") -> "image"
    mime.startsWith("video/") -> "video"
    mime.startsWith("audio/") -> "audio"
    else -> "file"
  }

  private fun upload(name: String, mime: String, knownSize: Long, durMs: Long, caption: String, open: () -> InputStream) {
    val cid = random.nextLong() and Long.MAX_VALUE
    fun update(progress: Float, failed: String? = null) = synchronized(this) {
      _outgoing.value = _outgoing.value.map { if (it.cid == cid) it.copy(progress = progress, failed = failed) else it }
    }
    synchronized(this) { _outgoing.value = _outgoing.value + Outgoing(cid, kindOf(name, mime), "", name, 0f, null) }
    scope.launch {
      try {
        val size = if (knownSize > 0) knownSize else open().use { it.available().toLong() }
        if (size <= 0) throw IOException("That file is empty")
        val s = Streams.openAnywhere(appContext, Proto.STREAM_CHAT_MEDIA)
        s.use { sock ->
          sock.setReadTimeout(45_000)
          val j = JSONObject().put("name", name).put("mime", mime).put("size", size).put("dur", durMs).put("caption", caption)
          sock.send(byteArrayOf(1) + j.toString().toByteArray(Charsets.UTF_8))
          val r = sock.recv()
          if (r.isEmpty() || r[0].toInt() != 0) throw IOException(if (r.size > 1) String(r, 1, r.size - 1, Charsets.UTF_8) else "The PC refused it")
          var sent = 0L
          var outstanding = 0
          open().use { input ->
            val buf = ByteArray(128 * 1024)
            while (true) {
              val n = input.read(buf)
              if (n <= 0) break
              sock.send(buf, 0, n)
              sent += n
              outstanding++
              // Few frames unanswered at a time: a slow link never builds a long queue.
              while (outstanding >= 4) { expectAck(sock); outstanding-- }
              update(sent.toFloat() / size)
            }
          }
          while (outstanding > 0) { expectAck(sock); outstanding-- }
          val done = sock.recv()
          if (done.isEmpty() || done[0].toInt() != 3) throw IOException("The PC didn't confirm")
        }
        synchronized(this) { _outgoing.value = _outgoing.value.filterNot { it.cid == cid } }
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        update(0f, e.message ?: "Couldn't send")
      }
    }
  }

  private fun expectAck(s: SecureSocket) {
    val r = s.recv()
    if (r.isNotEmpty() && r[0].toInt() == 1) throw IOException(if (r.size > 1) String(r, 1, r.size - 1, Charsets.UTF_8) else "The PC couldn't save it")
    if (r.isEmpty() || r[0].toInt() != 2) throw IOException("Unexpected answer from the PC")
  }

  // ---- files of messages ----------------------------------------------------------------------------

  private val running = HashMap<Long, CompletableDeferred<File?>>()

  private fun fileFor(m: ChatMsg): File {
    val safe = m.name.replace(Regex("[^A-Za-z0-9._-]"), "_").ifEmpty { "file" }
    return File(File(appContext.cacheDir, "pc-open/chat").apply { mkdirs() }, "${m.id}_$safe")
  }

  /** The file if it is on this phone already. */
  fun cached(m: ChatMsg): File? = fileFor(m).takeIf { it.isFile && it.length() == m.size }

  /** Brings the file of a message to this phone (once, however many ask) and returns it, or null. */
  suspend fun fetch(m: ChatMsg): File? {
    cached(m)?.let { return it }
    var mine: CompletableDeferred<File?>? = null
    val existing = synchronized(running) {
      running[m.id] ?: run {
        val d = CompletableDeferred<File?>()
        running[m.id] = d
        mine = d
        null
      }
    }
    if (existing != null) return existing.await()
    val result = try {
      download(m)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      _problem.value = e.message ?: "Couldn't get the file"
      null
    } finally {
      _downloads.value = _downloads.value - m.id
      synchronized(running) { running.remove(m.id) }
    }
    mine?.complete(result)
    return result
  }

  private fun download(m: ChatMsg): File {
    val target = fileFor(m)
    val part = File(target.path + ".part")
    Streams.openAnywhere(appContext, Proto.STREAM_CHAT_MEDIA).use { s ->
      s.setReadTimeout(45_000)
      s.send(ByteBuffer.allocate(17).order(ByteOrder.LITTLE_ENDIAN).put(2).putLong(m.id).putLong(0).array())
      val head = s.recv()
      if (head.size < 9 || head[0].toInt() != 0) throw IOException("The PC no longer has that file")
      val size = ByteBuffer.wrap(head, 1, 8).order(ByteOrder.LITTLE_ENDIAN).long
      var have = 0L
      part.outputStream().use { out ->
        while (have < size) {
          val chunk = s.recv()
          out.write(chunk)
          have += chunk.size
          s.send(byteArrayOf(2))
          _downloads.value = _downloads.value + (m.id to have.toFloat() / size.coerceAtLeast(1))
        }
      }
      if (have != size) throw IOException("The file arrived incomplete")
    }
    if (target.exists()) target.delete()
    if (!part.renameTo(target)) throw IOException("Can't save the file on this phone")
    return target
  }

  // ---- the copy on this phone ----------------------------------------------------------------------

  private fun cacheFile() = File(appContext.filesDir, "chat.json")

  private fun load() {
    runCatching {
      val o = JSONObject(cacheFile().readText())
      val a = o.getJSONArray("msgs")
      val list = (0 until a.length()).mapNotNull { parse(a.getJSONObject(it)) }
      _messages.value = list.sortedBy { it.id }
    }
  }

  private var saving = false

  @Synchronized private fun save() {
    if (saving) return
    saving = true
    scope.launch {
      delay(400)
      val snap = synchronized(this@ChatClient) { saving = false; _messages.value.takeLast(1000) }
      runCatching {
        val a = JSONArray()
        for (m in snap) a.put(JSONObject().put("id", m.id).put("ts", m.ts).put("from", m.from).put("who", m.who).put("kind", m.kind)
          .put("text", m.text).put("name", m.name).put("mime", m.mime).put("size", m.size).put("dur", m.dur))
        val tmp = File(cacheFile().path + ".tmp")
        tmp.writeText(JSONObject().put("msgs", a).toString())
        tmp.renameTo(cacheFile())
      }
    }
  }
}
