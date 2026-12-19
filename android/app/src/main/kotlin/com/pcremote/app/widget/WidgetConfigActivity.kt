package com.pcremote.app.widget

import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Bundle
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import com.pcremote.app.R
import com.pcremote.app.actions.PcAction
import com.pcremote.app.data.Macro
import com.pcremote.app.data.Macros
import com.pcremote.app.ui.Jn
import com.pcremote.app.ui.PcRemoteTheme

/**
 * Options for every widget but Speaker: background, labels, Power's buttons, the Actions widget's
 * buttons (1 to 8, any action or macro) and the One action widget's action. Opens when a widget is
 * placed (older launchers) or from long-press, "Reconfigure". The Speaker widget has no options on
 * purpose: it already is the look the others follow.
 */
class WidgetConfigActivity : ComponentActivity() {
  private enum class Kind(val title: String, val fw: Int, val fh: Int) {
    POWER("Power widget", 250, 60),
    CLIPBOARD("Clipboard widget", 110, 60),
    STATS("PC status widget", 250, 110),
    ACTIONS("Actions widget", 250, 60),
    ONE("One action widget", 70, 70),
    NOW("Now playing widget", 250, 140),
  }

  /** What the action picker is choosing for: a new Actions button, or replacing button [index]. */
  private sealed interface Pick {
    data object Add : Pick
    data class Replace(val index: Int) : Pick
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    val id = intent?.extras?.getInt(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
      ?: AppWidgetManager.INVALID_APPWIDGET_ID
    if (id == AppWidgetManager.INVALID_APPWIDGET_ID) { finish(); return }
    // Backing out keeps the widget with its current look (never removes it).
    val result = Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
    setResult(RESULT_OK, result)

    val kind = when (AppWidgetManager.getInstance(this).getAppWidgetInfo(id)?.provider?.className) {
      ClipboardWidget::class.java.name -> Kind.CLIPBOARD
      StatsWidget::class.java.name -> Kind.STATS
      PowerWidget::class.java.name -> Kind.POWER
      ActionsWidget::class.java.name -> Kind.ACTIONS
      OneActionWidget::class.java.name -> Kind.ONE
      NowPlayingWidget::class.java.name -> Kind.NOW
      else -> { finish(); return }
    }
    val (wDp, hDp) = Widgets.sizeDp(this, id, kind.fw, kind.fh)
    val defaultSlots = if (kind == Kind.ONE) WidgetSlots.DEFAULT_ONE else WidgetSlots.DEFAULT_ACTIONS
    val ctx = this

    enableEdgeToEdge()
    setContent {
      PcRemoteTheme {
        var look by remember { mutableStateOf(WidgetLook.load(ctx, id)) }
        val slots = remember { mutableStateListOf<WidgetSlot>().apply { addAll(WidgetSlots.load(ctx, id, defaultSlots)) } }
        var pick by remember { mutableStateOf<Pick?>(null) }
        // Live list, so a macro renamed in the app while this is open shows its new name.
        val macros by remember { Macros.flow(ctx) }.collectAsState()

        fun save() {
          WidgetLook.save(ctx, id, look)
          if (kind == Kind.ACTIONS || kind == Kind.ONE) WidgetSlots.save(ctx, id, slots.toList())
        }

        Column(Modifier.fillMaxSize().background(Jn.Black).safeDrawingPadding().padding(16.dp)) {
          Text(kind.title, style = MaterialTheme.typography.titleLarge, color = Jn.White)
          Text("Long-press the widget later to change this again.", style = MaterialTheme.typography.bodySmall, color = Jn.Muted)
          Box(Modifier.height(16.dp))
          Preview(kind, id, look, slots.toList(), macros, wDp, hDp)
          Box(Modifier.height(20.dp))
          Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(18.dp)) {
            if (kind == Kind.ACTIONS) {
              Group("BUTTONS  ${slots.size} / ${WidgetSlots.MAX}") {
                slots.forEachIndexed { i, slot ->
                  SlotRow(
                    slot,
                    onClick = { pick = Pick.Replace(i) },
                    onUp = if (i > 0) ({ slots.add(i - 1, slots.removeAt(i)) }) else null,
                    onDown = if (i < slots.lastIndex) ({ slots.add(i + 1, slots.removeAt(i)) }) else null,
                    onRemove = if (slots.size > 1) ({ slots.removeAt(i) }) else null, // at least one button stays
                  )
                }
                if (slots.size < WidgetSlots.MAX) {
                  ListRow(icon = Icons.Filled.Add, text = "Add a button", muted = true) { pick = Pick.Add }
                }
              }
            }
            if (kind == Kind.ONE) {
              Group("ACTION") {
                SlotRow(slots.firstOrNull() ?: WidgetSlots.DEFAULT_ONE[0], onClick = { pick = Pick.Replace(0) })
                Text("Tap to pick another: PC camera photo, Unlock PC, a macro…", color = Jn.Muted, fontSize = 12.sp)
              }
            }
            Group("BACKGROUND") {
              Pills(listOf("Solid", "Glass", "None"), look.bg) { look = look.copy(bg = it) }
            }
            if (kind != Kind.STATS && kind != Kind.NOW) {
              Group("LABELS") {
                Pills(listOf("Auto", "On", "Off"), look.labels) { look = look.copy(labels = it) }
              }
            }
            if (kind == Kind.POWER) {
              Group("BUTTONS") {
                val names = listOf("Lock", "Screen", "Sleep", "Restart", "Power")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                  names.forEachIndexed { i, name ->
                    val bit = 1 shl i
                    val on = look.powerButtons and bit != 0
                    Pill(name, on, Modifier.weight(1f)) {
                      val next = look.powerButtons xor bit
                      if (next != 0) look = look.copy(buttons = next) // at least one button stays
                    }
                  }
                }
              }
            }
            Group("ALL WIDGETS") {
              OutlinedButton(
                onClick = {
                  save()
                  val n = applyLookToAll(id, look)
                  Widgets.updateAll(ctx)
                  val msg = when (n) {
                    0 -> "No other widgets yet"
                    1 -> "Look applied to 1 more widget"
                    else -> "Look applied to $n more widgets"
                  }
                  Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
                },
                modifier = Modifier.fillMaxWidth(),
              ) { Text("Apply look to all my widgets", color = Jn.White) }
              Text("Copies the background and labels to every widget except PC sound.", color = Jn.Muted, fontSize = 12.sp)
            }
          }
          Button(
            onClick = {
              save()
              Widgets.updateAll(ctx)
              setResult(RESULT_OK, result)
              finish()
            },
            modifier = Modifier.fillMaxWidth().padding(top = 12.dp).height(52.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Jn.Red, contentColor = Jn.White),
          ) { Text("APPLY", fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, letterSpacing = 1.5.sp) }
        }

        pick?.let { p ->
          ActionPicker(
            macros = macros,
            onDismiss = { pick = null },
            onPick = { chosen ->
              when (p) {
                Pick.Add -> if (slots.size < WidgetSlots.MAX) slots.add(chosen)
                is Pick.Replace -> if (p.index in slots.indices) slots[p.index] = chosen else slots.add(chosen)
              }
              pick = null
            },
          )
        }
      }
    }
  }

  /** Copies background + labels from [look] to every placed widget except Speaker. Returns how many others changed. */
  private fun applyLookToAll(self: Int, look: WidgetLook): Int {
    var n = 0
    for (cls in Widgets.LOOK_KINDS) {
      for (other in Widgets.ids(this, cls)) {
        if (other == self) continue
        // Keeps each widget's own extras (Power's buttons).
        WidgetLook.save(this, other, WidgetLook.load(this, other).copy(bg = look.bg, labels = look.labels))
        n++
      }
    }
    return n
  }

  /** The real widget, built from the same RemoteViews as on the home screen, over a wallpaper-like backdrop. */
  @Composable
  private fun Preview(kind: Kind, id: Int, look: WidgetLook, slots: List<WidgetSlot>, macros: List<Macro>, wDp: Int, hDp: Int) {
    val context = LocalContext.current
    val w = wDp.coerceIn(60, 340)
    val h = hDp.coerceIn(48, 220)
    Box(
      Modifier.fillMaxWidth().height((h + 40).dp)
        .background(Brush.linearGradient(listOf(Color(0xFF2B2F3A), Color(0xFF14161C))), RoundedCornerShape(20.dp)),
      contentAlignment = Alignment.Center,
    ) {
      AndroidView(
        factory = { FrameLayout(it) },
        update = { frame ->
          // Kept on the view so the block re-runs (with fresh macro names) when the macro list changes.
          frame.tag = macros
          val rv = when (kind) {
            Kind.POWER -> PowerWidget.views(context, look, h, clicks = false)
            Kind.CLIPBOARD -> ClipboardWidget.views(context, look, h, clicks = false)
            Kind.STATS -> StatsWidget.views(context, look, w, h, clicks = false)
            Kind.ACTIONS -> ActionsWidget.views(context, id, look, slots, w, h, clicks = false)
            Kind.ONE -> OneActionWidget.views(context, id, look, slots.firstOrNull() ?: WidgetSlots.DEFAULT_ONE[0], h, clicks = false)
            Kind.NOW -> NowPlayingWidget.views(context, look, w, h, clicks = false)
          }
          frame.removeAllViews()
          runCatching {
            frame.addView(rv.apply(context, frame), FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
          }
        },
        modifier = Modifier.size(w.dp, h.dp),
      )
    }
  }

  /** One button of the widget: its icon and name, tap to change; optional move up / down and remove. */
  @Composable
  private fun SlotRow(slot: WidgetSlot, onClick: () -> Unit, onUp: (() -> Unit)? = null, onDown: (() -> Unit)? = null, onRemove: (() -> Unit)? = null) {
    val context = LocalContext.current
    val shape = RoundedCornerShape(14.dp)
    Row(
      Modifier.fillMaxWidth().heightIn(min = 52.dp).background(Jn.Card, shape).border(1.dp, Jn.Border, shape)
        .clickable(onClick = onClick).padding(start = 14.dp, end = 4.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Icon(painterResource(slot.action.icon), null, tint = if (slot.destructive) Jn.Red else Jn.White, modifier = Modifier.size(22.dp))
      Spacer(Modifier.width(14.dp))
      Text(slot.title(context), color = Jn.White, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
      if (onUp != null || onDown != null) {
        IconButton(onClick = { onUp?.invoke() }, enabled = onUp != null) {
          Icon(Icons.Filled.KeyboardArrowUp, "Move up", tint = if (onUp != null) Jn.White else Jn.Border)
        }
        IconButton(onClick = { onDown?.invoke() }, enabled = onDown != null) {
          Icon(Icons.Filled.KeyboardArrowDown, "Move down", tint = if (onDown != null) Jn.White else Jn.Border)
        }
      }
      if (onRemove != null) {
        IconButton(onClick = onRemove) { Icon(Icons.Filled.Close, "Remove", tint = Jn.Muted) }
      }
    }
  }

  @Composable
  private fun ListRow(icon: ImageVector? = null, res: Int? = null, text: String, muted: Boolean = false, tint: Color = Jn.White, onClick: () -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    Row(
      Modifier.fillMaxWidth().heightIn(min = 48.dp).background(Jn.Card, shape).border(1.dp, Jn.Border, shape)
        .clickable(onClick = onClick).padding(horizontal = 14.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      when {
        icon != null -> Icon(icon, null, tint = if (muted) Jn.Muted else tint, modifier = Modifier.size(22.dp))
        res != null -> Icon(painterResource(res), null, tint = tint, modifier = Modifier.size(22.dp))
      }
      Spacer(Modifier.width(14.dp))
      Text(text, color = if (muted) Jn.Muted else Jn.White, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
  }

  /** Every action, grouped: PC, Power, Media, Slides, Phone, then the user's macros by name. */
  @Composable
  private fun ActionPicker(macros: List<Macro>, onDismiss: () -> Unit, onPick: (WidgetSlot) -> Unit) {
    Dialog(onDismissRequest = onDismiss) {
      val shape = RoundedCornerShape(24.dp)
      Column(Modifier.fillMaxWidth().heightIn(max = 600.dp).background(Jn.Dialog, shape).border(1.dp, Jn.Border, shape).padding(16.dp)) {
        Text("Pick an action", style = MaterialTheme.typography.titleMedium, color = Jn.White)
        Spacer(Modifier.height(12.dp))
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
          val other = ActionGroups.OTHER
          val groups = if (other.isEmpty()) ActionGroups.GROUPS else ActionGroups.GROUPS + ("Other" to other)
          for ((name, actions) in groups) {
            Group(name.uppercase()) {
              for (a in actions) {
                val slot = WidgetSlot(a)
                ListRow(res = a.icon, text = a.title, tint = if (slot.destructive) Jn.Red else Jn.White) { onPick(slot) }
              }
            }
          }
          Group("MACROS") {
            if (macros.isEmpty()) Text("No macros yet. Make one in the app: More, Macros.", color = Jn.Muted, fontSize = 13.sp)
            for (m in macros) {
              ListRow(res = R.drawable.wic_macro, text = m.name) { onPick(WidgetSlot(PcAction.MACRO, m.id)) }
            }
          }
        }
      }
    }
  }

  @Composable
  private fun Group(title: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
      Text(title, color = Jn.Muted, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 11.sp, letterSpacing = 1.5.sp)
      content()
    }
  }

  @Composable
  private fun Pills(options: List<String>, selected: Int, onPick: (Int) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      options.forEachIndexed { i, label -> Pill(label, i == selected, Modifier.weight(1f)) { onPick(i) } }
    }
  }

  @Composable
  private fun Pill(label: String, on: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(50)
    Box(
      modifier.height(40.dp).background(if (on) Jn.Red else Jn.Card, shape)
        .border(1.dp, if (on) Jn.Red else Jn.Border, shape).clickable(onClick = onClick),
      contentAlignment = Alignment.Center,
    ) {
      Text(label, color = if (on) Jn.White else Jn.Muted, fontSize = 12.sp, maxLines = 1)
    }
  }
}
