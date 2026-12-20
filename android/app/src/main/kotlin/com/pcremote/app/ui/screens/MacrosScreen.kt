package com.pcremote.app.ui.screens

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.pcremote.app.R
import com.pcremote.app.actions.ActionRunner
import com.pcremote.app.data.Macro
import com.pcremote.app.data.MacroIcon
import com.pcremote.app.data.MacroStep
import com.pcremote.app.data.Macros
import com.pcremote.app.data.Vk
import com.pcremote.app.ui.Gap
import com.pcremote.app.ui.Jn
import com.pcremote.app.ui.Note
import com.pcremote.app.ui.SectionTitle
import com.pcremote.app.ui.Ui
import com.pcremote.app.widget.ActionsWidget
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * v1.4 A: which sub-page of the More tab is open. Lives outside MoreScreen (a shared file) so
 * AppRoot can show the Macros page in the More tab's place; reset when leaving the tab.
 */
object MoreNav {
  var macros by mutableStateOf(false)
}

/** Macros: list, create, rename, delete, edit steps and run. Saved as soon as anything changes. */
@Composable
fun MacrosScreen(onBack: () -> Unit) {
  val context = LocalContext.current
  val macros by remember { Macros.flow(context) }.collectAsState()
  var editing by rememberSaveable { mutableStateOf<String?>(null) }
  val current = editing?.let { id -> macros.firstOrNull { it.id == id } }

  if (current != null) {
    BackHandler { editing = null }
    MacroEditor(current, onBack = { editing = null })
    return
  }
  BackHandler(onBack = onBack)
  Column(Modifier.fillMaxSize()) {
    Header("Macros", onBack, "Back to More") {
      IconButton(onClick = {
        val m = Macros.newMacro(context)
        Macros.save(context, m)
        editing = m.id
      }) { Icon(Icons.Filled.Add, "New macro") }
    }
    LazyColumn(
      contentPadding = PaddingValues(start = Ui.ScreenPadding, end = Ui.ScreenPadding, bottom = Ui.ScreenPadding),
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      if (macros.isEmpty()) item {
        Column {
          Note("A macro does several things on the PC in a row: type text, press keys and shortcuts, and wait in between. Run it here or from a widget.")
          Gap(12)
          Button(onClick = {
            val m = Macros.newMacro(context)
            Macros.save(context, m)
            editing = m.id
          }) { Text("New macro") }
        }
      }
      items(macros, key = { it.id }) { m -> MacroCard(m, onEdit = { editing = m.id }) }
    }
  }
}

@Composable
private fun Header(title: String, onBack: () -> Unit, backLabel: String, actions: @Composable () -> Unit = {}) {
  Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 4.dp)) {
    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, backLabel) }
    Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, maxLines = 1,
      overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
    actions()
  }
}

/** Runs [macro] off the main thread and toasts the result; returns a "running" flag holder. */
@Composable
private fun rememberMacroRunner(): Pair<Boolean, (Macro) -> Unit> {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  var running by remember { mutableStateOf(false) }
  return running to { m: Macro ->
    if (!running) {
      running = true
      scope.launch {
        val msg = withContext(Dispatchers.IO) { ActionRunner.runMacro(context, m) }
        running = false
        Toast.makeText(context.applicationContext, msg, Toast.LENGTH_SHORT).show()
      }
    }
  }
}

@Composable
private fun MacroCard(m: Macro, onEdit: () -> Unit) {
  val (running, run) = rememberMacroRunner()
  Card(onClick = onEdit, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
    Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 8.dp, top = 12.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
      MacroIconTile(m.icon, 40.dp)
      Spacer(Modifier.width(12.dp))
      Column(Modifier.weight(1f)) {
        Text(m.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(
          when (m.steps.size) { 0 -> "No steps yet"; 1 -> "1 step"; else -> "${m.steps.size} steps" },
          style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
      IconButton(onClick = onEdit) { Icon(Icons.Filled.Edit, "Edit ${m.name}") }
      Button(onClick = { run(m) }, enabled = !running && m.steps.isNotEmpty(), contentPadding = PaddingValues(horizontal = 14.dp)) {
        Icon(Icons.Filled.PlayArrow, null, Modifier.size(18.dp))
        Spacer(Modifier.width(4.dp))
        Text(if (running) "Running" else "Run")
      }
    }
  }
}

/** Which step dialog is open: kind + index of the step being edited (-1 = new). */
private data class StepEdit(val kind: Int, val index: Int)

private const val K_TEXT = 0
private const val K_KEY = 1
private const val K_COMBO = 2
private const val K_WAIT = 3

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MacroEditor(m: Macro, onBack: () -> Unit) {
  val context = LocalContext.current
  val (running, run) = rememberMacroRunner()
  var name by remember(m.id) { mutableStateOf(m.name) }
  var edit by remember { mutableStateOf<StepEdit?>(null) }
  var askDelete by remember { mutableStateOf(false) }
  var editIcon by remember { mutableStateOf(false) }
  fun save(steps: List<MacroStep> = m.steps, newName: String = m.name) =
    Macros.save(context, m.copy(name = newName.trim().ifEmpty { m.name }, steps = steps))

  // Placed PC actions widgets show the macro's name and icon: refresh them shortly after either
  // changes (debounced while typing a name), and once more on leaving (also covers a delete).
  var shownOnWidgets by remember(m.id) { mutableStateOf(m.name to m.icon) }
  LaunchedEffect(m.name, m.icon) {
    if (shownOnWidgets != (m.name to m.icon)) {
      delay(700)
      shownOnWidgets = m.name to m.icon
      refreshWidgets(context)
    }
  }
  DisposableEffect(m.id) { onDispose { refreshWidgets(context) } }
  fun putStep(index: Int, s: MacroStep) =
    save(if (index < 0) m.steps + s else m.steps.toMutableList().also { it[index] = s })

  Column(Modifier.fillMaxSize()) {
    Header(m.name, onBack, "Back to macros")
    Column(
      Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = Ui.ScreenPadding),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      OutlinedTextField(
        value = name,
        onValueChange = { name = it.take(40); if (name.isNotBlank()) save(newName = name) },
        label = { Text("Name") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
      )
      IconField(m.icon) { editIcon = true }
      SectionTitle("Steps")
      if (m.steps.isEmpty()) Note("No steps yet. Add one below; they run from top to bottom.")
      m.steps.forEachIndexed { i, s ->
        StepRow(
          index = i, step = s, count = m.steps.size,
          onClick = { edit = StepEdit(kindOf(s), i) },
          onMove = { d -> save(m.steps.toMutableList().also { l -> val x = l.removeAt(i); l.add(i + d, x) }) },
          onDelete = { save(m.steps.filterIndexed { j, _ -> j != i }) },
        )
      }
      SectionTitle("Add a step")
      FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { edit = StepEdit(K_TEXT, -1) }) { Text("Type text") }
        OutlinedButton(onClick = { edit = StepEdit(K_KEY, -1) }) { Text("Key") }
        OutlinedButton(onClick = { edit = StepEdit(K_COMBO, -1) }) { Text("Shortcut") }
        OutlinedButton(onClick = { edit = StepEdit(K_WAIT, -1) }) { Text("Wait") }
      }
      Gap(16)
      TextButton(onClick = { askDelete = true }) { Text("Delete this macro", color = MaterialTheme.colorScheme.error) }
      Gap(8)
    }
    Button(
      onClick = { run(m) },
      enabled = !running && m.steps.isNotEmpty(),
      modifier = Modifier.fillMaxWidth().padding(Ui.ScreenPadding).height(52.dp),
    ) {
      Icon(Icons.Filled.PlayArrow, null)
      Spacer(Modifier.width(6.dp))
      Text(if (running) "Running…" else "Run")
    }
  }

  edit?.let { e ->
    val old = m.steps.getOrNull(e.index)
    val close = { edit = null }
    when (e.kind) {
      K_TEXT -> TextStepDialog((old as? MacroStep.Text)?.text ?: "", close) { putStep(e.index, MacroStep.Text(it)); close() }
      K_KEY -> KeyPickerDialog("Key to press", close) { vk -> putStep(e.index, MacroStep.Key(vk)); close() }
      K_COMBO -> ComboStepDialog((old as? MacroStep.Combo)?.vks ?: emptyList(), close) { putStep(e.index, MacroStep.Combo(it)); close() }
      else -> WaitStepDialog((old as? MacroStep.Wait)?.ms ?: 500, close) { putStep(e.index, MacroStep.Wait(it)); close() }
    }
  }
  if (editIcon) {
    IconDialog(m.icon, onDismiss = { editIcon = false }) { icon ->
      editIcon = false
      Macros.save(context, m.copy(icon = MacroIcon.clean(icon)))
    }
  }
  if (askDelete) {
    AlertDialog(
      onDismissRequest = { askDelete = false },
      title = { Text("Delete ${m.name}?") },
      text = { Text("Widgets that run it stop working.") },
      confirmButton = {
        Button(
          onClick = { askDelete = false; Macros.delete(context, m.id); onBack() },
          colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError),
        ) { Text("Delete") }
      },
      dismissButton = { TextButton(onClick = { askDelete = false }) { Text("Cancel") } },
    )
  }
}

private fun refreshWidgets(context: android.content.Context) {
  runCatching { ActionsWidget.update(context.applicationContext) }
}

/**
 * A macro's icon at [size]: its own text (usually one emoji, in color) or, when it has none, the
 * default macro drawable. Shared with the widget configure screen's lists. Sized in dp (not sp),
 * so a large system font doesn't push it out of its box.
 */
@Composable
fun MacroIconGlyph(icon: String, size: Dp, modifier: Modifier = Modifier, tint: Color = Jn.White) {
  if (icon.isEmpty()) {
    Icon(painterResource(R.drawable.wic_macro), null, tint = tint, modifier = modifier.size(size))
    return
  }
  val two = MacroIcon.count(icon) > 1
  val fontSize = with(LocalDensity.current) { (size * if (two) 0.56f else 0.84f).toSp() }
  Box(modifier.height(size).widthIn(min = size, max = size * 1.7f), contentAlignment = Alignment.Center) {
    Text(
      icon, color = tint, fontSize = fontSize, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center,
      maxLines = 1, softWrap = false, overflow = TextOverflow.Clip,
    )
  }
}

/** [MacroIconGlyph] on a small black rounded tile (macro cards, the editor). */
@Composable
private fun MacroIconTile(icon: String, size: Dp, modifier: Modifier = Modifier, selected: Boolean = false) {
  val shape = RoundedCornerShape(size * 0.3f)
  Box(
    Modifier.size(size).clip(shape).then(modifier).background(Jn.Black, shape)
      .border(1.dp, if (selected) Jn.Red else Jn.Border, shape),
    contentAlignment = Alignment.Center,
  ) { MacroIconGlyph(icon, size * 0.55f) }
}

/** The editor's "Icon" row: current icon, tap to change. */
@Composable
private fun IconField(icon: String, onClick: () -> Unit) {
  Card(onClick = onClick, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
    Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
      MacroIconTile(icon, 48.dp)
      Spacer(Modifier.width(14.dp))
      Column(Modifier.weight(1f)) {
        Text("Icon", style = MaterialTheme.typography.titleSmall)
        Note(if (icon.isEmpty()) "Default. Tap to use an emoji or letters." else "Tap to change it")
      }
      Icon(Icons.Filled.Edit, "Change the icon", tint = Jn.Muted)
    }
  }
}

/** Quick picks in the icon dialog: a few emoji, then plain symbols (drawn in white). */
private val ICON_PICKS: List<String> = listOf(
  // rocket, lightning, game pad, music, laptop, globe, folder, memo, fire, lock, coffee, speech bubble
  0x1F680, 0x26A1, 0x1F3AE, 0x1F3B5, 0x1F4BB, 0x1F310, 0x1F4C1, 0x1F4DD, 0x1F525, 0x1F512, 0x2615, 0x1F4AC,
).map { String(Character.toChars(it)) } + listOf(
  "\u2605", "\u266A", "\u2713", "\u25B6\uFE0E", "\u2192", "#", // star, note, check, play (text style), arrow, hash
)

/** Pick the icon: type anything (the keyboard's emoji key works), tap a quick pick, or go back to the default. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun IconDialog(initial: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
  var text by remember { mutableStateOf(initial) }
  val focus = remember { FocusRequester() }
  val icon = MacroIcon.clean(text)
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text("Macro icon") },
    text = {
      Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
          MacroIconTile(icon, 64.dp)
          Spacer(Modifier.width(12.dp))
          OutlinedTextField(
            value = text,
            onValueChange = { text = MacroIcon.clean(it) },
            label = { Text("Emoji or letters") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { onSave(icon) }),
            trailingIcon = if (text.isEmpty()) null else {
              { IconButton(onClick = { text = "" }) { Icon(Icons.Filled.Close, "Clear") } }
            },
            modifier = Modifier.weight(1f).focusRequester(focus),
          )
        }
        Gap(6)
        Note("One emoji, or up to ${MacroIcon.MAX_GRAPHEMES} characters. Your keyboard's emoji key has them all. Empty uses the default icon.")
        Gap(12)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
          ICON_PICKS.forEach { pick ->
            MacroIconTile(pick, 40.dp, Modifier.clickable(onClickLabel = "Use this icon") { text = pick }, selected = icon == pick)
          }
        }
      }
      LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    },
    confirmButton = { Button(onClick = { onSave(icon) }) { Text("Save") } },
    dismissButton = {
      Row {
        TextButton(onClick = { onSave("") }) { Text("Default icon") }
        TextButton(onClick = onDismiss) { Text("Cancel") }
      }
    },
  )
}

private fun kindOf(s: MacroStep) = when (s) {
  is MacroStep.Text -> K_TEXT
  is MacroStep.Key -> K_KEY
  is MacroStep.Combo -> K_COMBO
  is MacroStep.Wait -> K_WAIT
}

@Composable
private fun StepRow(index: Int, step: MacroStep, count: Int, onClick: () -> Unit, onMove: (Int) -> Unit, onDelete: () -> Unit) {
  Card(onClick = onClick, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
    Row(Modifier.fillMaxWidth().padding(start = 14.dp), verticalAlignment = Alignment.CenterVertically) {
      Text("${index + 1}", fontFamily = com.pcremote.app.ui.dotFamily(), color = MaterialTheme.colorScheme.primary, modifier = Modifier.width(24.dp))
      Text(step.describe(), style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
      IconButton(onClick = { onMove(-1) }, enabled = index > 0) { Icon(Icons.Filled.KeyboardArrowUp, "Move up") }
      IconButton(onClick = { onMove(1) }, enabled = index < count - 1) { Icon(Icons.Filled.KeyboardArrowDown, "Move down") }
      IconButton(onClick = onDelete) { Icon(Icons.Filled.Close, "Remove step ${index + 1}") }
    }
  }
}

@Composable
private fun TextStepDialog(initial: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
  val endsWithEnter = initial.endsWith("\n")
  var text by remember { mutableStateOf(if (endsWithEnter) initial.dropLast(1) else initial) }
  var enter by remember { mutableStateOf(endsWithEnter) }
  AlertDialog(
    onDismissRequest = {},
    title = { Text("Type text") },
    text = {
      Column {
        OutlinedTextField(
          value = text,
          onValueChange = { text = it.take(2000) },
          label = { Text("Text to type on the PC") },
          minLines = 2,
          modifier = Modifier.fillMaxWidth(),
        )
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { enter = !enter }) {
          Checkbox(checked = enter, onCheckedChange = { enter = it })
          Text("Press Enter afterwards")
        }
      }
    },
    confirmButton = { Button(onClick = { onSave(text + if (enter) "\n" else "") }, enabled = text.isNotEmpty() || enter) { Text("Save") } },
    dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
  )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ComboStepDialog(initial: List<Int>, onDismiss: () -> Unit, onSave: (List<Int>) -> Unit) {
  var mods by remember { mutableStateOf(initial.filter { it in Vk.modifiers }.toSet()) }
  var main by remember { mutableStateOf(initial.lastOrNull { it !in Vk.modifiers }) }
  var picking by remember { mutableStateOf(false) }
  val keys = Vk.modifiers.filter { it in mods } + listOfNotNull(main)
  AlertDialog(
    onDismissRequest = {},
    title = { Text("Shortcut") },
    text = {
      Column {
        Note("Hold these keys")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
          Vk.modifiers.forEach { k ->
            FilterChip(selected = k in mods, onClick = { mods = if (k in mods) mods - k else mods + k }, label = { Text(Vk.name(k)) })
          }
        }
        Gap(8)
        Note("Then press")
        OutlinedButton(onClick = { picking = true }, modifier = Modifier.fillMaxWidth()) { Text(main?.let { Vk.name(it) } ?: "Choose a key…") }
        Gap(8)
        Text(
          if (keys.isEmpty()) "Pick at least one key." else "Sends: ${Vk.comboName(keys)}",
          style = MaterialTheme.typography.bodySmall,
          color = if (keys.isEmpty()) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
        )
      }
    },
    confirmButton = { Button(onClick = { onSave(keys) }, enabled = keys.isNotEmpty()) { Text("Save") } },
    dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
  )
  if (picking) KeyPickerDialog("Then press", { picking = false }) { main = it; picking = false }
}

@Composable
private fun WaitStepDialog(initialMs: Int, onDismiss: () -> Unit, onSave: (Int) -> Unit) {
  var text by remember { mutableStateOf(formatSeconds(initialMs)) }
  val ms = text.replace(',', '.').toFloatOrNull()?.let { (it * 1000).toInt() }?.takeIf { it in 0..Macros.MAX_WAIT_MS }
  AlertDialog(
    onDismissRequest = {},
    title = { Text("Wait") },
    text = {
      Column {
        OutlinedTextField(
          value = text,
          onValueChange = { text = it.take(6) },
          label = { Text("Seconds") },
          singleLine = true,
          keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
          isError = ms == null,
          modifier = Modifier.fillMaxWidth(),
        )
        Gap(4)
        Note("Up to 60 s, e.g. 0.5 while an app opens.")
        Gap(8)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
          listOf(250, 500, 1000, 3000).forEach { v ->
            FilterChip(selected = ms == v, onClick = { text = formatSeconds(v) }, label = { Text(formatSeconds(v) + " s") })
          }
        }
      }
    },
    confirmButton = { Button(onClick = { ms?.let(onSave) }, enabled = ms != null) { Text("Save") } },
    dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
  )
}

private fun formatSeconds(ms: Int): String =
  if (ms % 1000 == 0) "${ms / 1000}" else "%.2f".format(java.util.Locale.US, ms / 1000f).trimEnd('0').trimEnd('.')

/** Every key from the app's key table ([Vk.catalog]), grouped, three per row. */
@Composable
private fun KeyPickerDialog(title: String, onDismiss: () -> Unit, onPick: (Int) -> Unit) {
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(title) },
    text = {
      LazyColumn(Modifier.height(420.dp)) {
        Vk.catalog.forEach { (group, keys) ->
          item(key = group) { SectionTitle(group) }
          items(keys.chunked(3), key = { group + it.first() }) { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(bottom = 6.dp)) {
              row.forEach { vk ->
                OutlinedButton(
                  onClick = { onPick(vk) },
                  contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp),
                  modifier = Modifier.weight(1f),
                ) { Text(Vk.name(vk), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelMedium) }
              }
              repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
            }
          }
        }
      }
    },
    confirmButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
  )
}
