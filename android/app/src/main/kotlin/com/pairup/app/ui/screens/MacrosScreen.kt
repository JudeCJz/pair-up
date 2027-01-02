package com.pairup.app.ui.screens

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.rounded.DragHandle
import com.pairup.app.ui.ReorderableColumn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.pairup.app.R
import com.pairup.app.actions.ActionRunner
import com.pairup.app.actions.PcAction
import com.pairup.app.data.Macro
import com.pairup.app.data.MacroIcon
import com.pairup.app.data.MacroStep
import com.pairup.app.data.Macros
import com.pairup.app.data.Vk
import com.pairup.app.net.PcApp
import com.pairup.app.net.Streams
import com.pairup.app.ui.Gap
import com.pairup.app.ui.Jn
import com.pairup.app.ui.Note
import com.pairup.app.ui.SearchBar
import com.pairup.app.ui.SectionTitle
import com.pairup.app.ui.isPortrait
import com.pairup.app.ui.Ui
import com.pairup.app.ui.neuPressed
import com.pairup.app.ui.neuRaised
import com.pairup.app.widget.ActionsWidget
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * v1.4 A: which sub-page of the More tab is open. Lives outside MoreScreen (a shared file) so
 * AppRoot can show the Macros page in the More tab's place; reset when leaving the tab.
 */
object MoreNav {
  /** A page open in the More tab's place, or null. */
  var page by mutableStateOf<String?>(null)
  var openPhonePictures by mutableStateOf(false)
  /** A tool or card of the More page to start as if it was tapped there. */
  var pending by mutableStateOf<String?>(null)
  /** Pre-loaded PC clipboard history to avoid flicker when opening from popup. */
  var clipboardHistory by mutableStateOf<List<String>?>(null)
  /** Normalized screen origin of the last tapped tile/card so popups and full-screen tools grow from it. */
  var tapOrigin by mutableStateOf(androidx.compose.ui.graphics.TransformOrigin.Center)
}

private data class MacroTemplate(val name: String, val icon: String, val steps: List<MacroStep>)

private val STARTER_TEMPLATES = listOf(
  MacroTemplate(
    name = "Task Manager",
    icon = "terminal",
    steps = listOf(MacroStep.Combo(listOf(Vk.CTRL, Vk.SHIFT, Vk.ESC))),
  ),
  MacroTemplate(
    name = "Lock & Mute",
    icon = "lock",
    steps = listOf(
      MacroStep.Key(Vk.VOL_MUTE),
      MacroStep.Wait(150),
      MacroStep.Combo(listOf(Vk.WIN, Vk.letter('L'))),
    ),
  ),
  MacroTemplate(
    name = "New Browser Tab",
    icon = "globe",
    steps = listOf(MacroStep.Combo(listOf(Vk.CTRL, Vk.letter('T')))),
  ),
)

/** Macros: list, create, duplicate, rename, delete, edit steps and run. Saved as soon as anything changes. */
@Composable
fun MacrosScreen(onBack: () -> Unit, embedded: Boolean = false) {
  val pageBar = com.pairup.app.ui.LocalPageBar.current
  val context = LocalContext.current
  val macros by remember { Macros.flow(context) }.collectAsState()
  var editing by rememberSaveable { mutableStateOf<String?>(null) }
  val current = editing?.let { id -> macros.firstOrNull { it.id == id } }

  if (current != null) {
    BackHandler { editing = null }
    MacroEditor(
      m = current,
      onBack = { editing = null },
      onSelectId = { editing = it },
    )
    return
  }
  if (!embedded) {
    com.pairup.app.ui.LeaveHandler(onBack)
    androidx.compose.runtime.DisposableEffect(Unit) {
      pageBar.title = "Macros"
      pageBar.back = pageBar.leave(onBack)
      pageBar.action = {
        IconButton(onClick = {
          val m = Macros.newMacro(context)
          Macros.save(context, m)
          editing = m.id
        }) { Icon(Icons.Filled.Add, "New macro", tint = Jn.White) }
      }
      onDispose {
        pageBar.clear()
      }
    }
  }
  Column(Modifier.fillMaxSize().background(if (embedded) Jn.Card else Jn.Black)) {
    LazyColumn(
      contentPadding = PaddingValues(Ui.ScreenPadding),
      verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      if (macros.isEmpty()) {
        item {
          Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Note("A macro runs a sequence of keys, shortcuts, text and waits on your PC. Run it here or add it to a home-screen widget.")
            Button(
              onClick = {
                val m = Macros.newMacro(context)
                Macros.save(context, m)
                editing = m.id
              },
              modifier = Modifier.fillMaxWidth().height(48.dp),
            ) {
              Icon(Icons.Filled.Add, null, modifier = Modifier.size(18.dp))
              Spacer(Modifier.width(6.dp))
              Text("New macro")
            }
            SectionTitle("Starter macros")
            STARTER_TEMPLATES.forEach { tpl ->
              val shape = RoundedCornerShape(Ui.KeyRadius)
              Row(
                Modifier
                  .fillMaxWidth()
                  .neuRaised(Ui.KeyRadius, elevation = 4.dp)
                  .clip(shape)
                  .clickable {
                    val m = Macro(UUID.randomUUID().toString(), tpl.name, tpl.steps, tpl.icon)
                    Macros.save(context, m)
                    editing = m.id
                  }
                  .padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
              ) {
                MacroIconTile(tpl.icon, 40.dp)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                  Text(tpl.name, style = MaterialTheme.typography.titleSmall, color = Jn.White)
                  Text(
                    tpl.steps.joinToString(" · ") { it.describe() },
                    style = MaterialTheme.typography.bodySmall,
                    color = Jn.Muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                  )
                }
                Icon(Icons.Filled.Add, "Add ${tpl.name}", tint = Jn.Red)
              }
            }
          }
        }
      } else {
        items(macros, key = { it.id }) { m -> MacroCard(m, onEdit = { editing = m.id }) }
      }
    }
  }
}

@Composable
private fun Header(title: String, onBack: () -> Unit, backLabel: String, actions: @Composable () -> Unit = {}) {
  Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 4.dp)) {
    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, backLabel, tint = Jn.White) }
    Text(
      title,
      style = MaterialTheme.typography.titleLarge,
      fontWeight = FontWeight.SemiBold,
      color = Jn.White,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
      modifier = Modifier.weight(1f),
    )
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
  val activity = LocalActivity.current as? com.pairup.app.MainActivity
  val (running, run) = rememberMacroRunner()
  val shape = RoundedCornerShape(Ui.KeyRadius)
  val summary = remember(m.steps, m.locked) {
    when {
      m.locked -> "Protected with fingerprint"
      m.steps.isEmpty() -> "No steps yet"
      m.steps.size == 1 -> m.steps.first().describe()
      else -> "${m.steps.size} steps · ${m.steps.first().describe()}"
    }
  }
  fun withUnlock(title: String, action: () -> Unit) {
    if (!m.locked || activity == null) return action()
    activity.promptAuth(title, "Verify fingerprint") { r ->
      if (r != com.pairup.app.actions.DeviceAuth.Result.CANCELLED) action()
    }
  }
  Row(
    Modifier
      .fillMaxWidth()
      .neuRaised(Ui.KeyRadius, elevation = 4.dp)
      .clip(shape)
      .clickable { withUnlock("Open ${m.name}", onEdit) }
      .padding(start = 12.dp, end = 10.dp, top = 10.dp, bottom = 10.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    MacroIconTile(m.icon, 42.dp)
    Spacer(Modifier.width(12.dp))
    Column(Modifier.weight(1f)) {
      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(m.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = Jn.White, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        if (m.locked) Icon(Icons.Filled.Lock, "Protected", tint = Jn.Red, modifier = Modifier.size(15.dp))
      }
      Text(summary, style = MaterialTheme.typography.bodySmall, color = Jn.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    Spacer(Modifier.width(8.dp))
    Button(
      onClick = { withUnlock("Run ${m.name}") { run(m) } },
      enabled = !running && m.steps.isNotEmpty(),
      contentPadding = PaddingValues(horizontal = 14.dp),
      modifier = Modifier.height(38.dp),
    ) {
      Icon(Icons.Filled.PlayArrow, null, Modifier.size(16.dp))
      Spacer(Modifier.width(4.dp))
      Text(if (running) "Running" else "Run")
    }
  }
}

/** Which step dialog is open: kind + index of the step being edited (-1 = new). */
private data class StepEdit(val kind: Int, val index: Int)

private const val K_TEXT = 0
private const val K_KEY = 1
private const val K_COMBO = 2
private const val K_WAIT = 3
private const val K_URL = 4
private const val K_CMD = 5
private const val K_APP = 6
private const val K_PC = 7

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MacroEditor(m: Macro, onBack: () -> Unit, onSelectId: (String) -> Unit) {
  val pageBar = com.pairup.app.ui.LocalPageBar.current
  val context = LocalContext.current
  val (running, run) = rememberMacroRunner()
  var name by remember(m.id) { mutableStateOf(m.name) }
  var edit by remember { mutableStateOf<StepEdit?>(null) }
  var askDelete by remember { mutableStateOf(false) }
  var editIcon by remember { mutableStateOf(false) }
  fun save(steps: List<MacroStep> = m.steps, newName: String = m.name) =
    Macros.save(context, m.copy(name = newName.trim().ifEmpty { m.name }, steps = steps))

  DisposableEffect(m.id, m.name, m.locked) {
    pageBar.title = m.name
    pageBar.back = onBack
    pageBar.action = {
      Row {
        IconButton(onClick = {
          Macros.save(context, m.copy(locked = !m.locked))
          refreshWidgets(context)
          Toast.makeText(context, if (!m.locked) "Fingerprint lock enabled" else "Fingerprint lock removed", Toast.LENGTH_SHORT).show()
        }) {
          Icon(
            if (m.locked) Icons.Filled.Lock else Icons.Filled.LockOpen,
            if (m.locked) "Protected with fingerprint" else "Protect with fingerprint",
            tint = if (m.locked) Jn.Red else Jn.White,
          )
        }
        IconButton(onClick = {
          val copy = Macros.duplicate(context, m)
          onSelectId(copy.id)
        }) { Icon(Icons.Filled.ContentCopy, "Duplicate macro", tint = Jn.White) }
        IconButton(onClick = { askDelete = true }) {
          Icon(Icons.Filled.Delete, "Delete macro", tint = Jn.Red)
        }
      }
    }
    onDispose { pageBar.clear() }
  }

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

  Column(Modifier.fillMaxSize().background(Jn.Black)) {
    Column(
      Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = Ui.ScreenPadding, vertical = 8.dp),
      verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        MacroIconTile(
          icon = m.icon,
          size = 56.dp,
          modifier = Modifier.clickable(onClickLabel = "Change icon") { editIcon = true },
        )
        Spacer(Modifier.width(12.dp))
        OutlinedTextField(
          value = name,
          onValueChange = { name = it.take(40); if (name.isNotBlank()) save(newName = name) },
          label = { Text("Name") },
          singleLine = true,
          modifier = Modifier.weight(1f),
        )
      }

      SectionTitle("Steps")
      if (m.steps.isEmpty()) Note("No steps yet. Add one below; they run from top to bottom.")
      if (m.steps.isNotEmpty()) {
        ReorderableColumn(
          items = m.steps,
          onMove = { from, to ->
            save(m.steps.toMutableList().also { l -> l.add(to, l.removeAt(from)) })
          },
          verticalArrangement = Arrangement.spacedBy(10.dp),
        ) { i, s, isDragging ->
          StepRow(
            index = i,
            step = s,
            isDragging = isDragging,
            onClick = { edit = StepEdit(kindOf(s), i) },
            onDelete = { save(m.steps.filterIndexed { j, _ -> j != i }) },
          )
        }
      }

      SectionTitle("Add a step")
      FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { edit = StepEdit(K_TEXT, -1) }) { Text("Type text") }
        OutlinedButton(onClick = { edit = StepEdit(K_KEY, -1) }) { Text("Key") }
        OutlinedButton(onClick = { edit = StepEdit(K_COMBO, -1) }) { Text("Shortcut") }
        OutlinedButton(onClick = { edit = StepEdit(K_WAIT, -1) }) { Text("Wait") }
        OutlinedButton(onClick = { edit = StepEdit(K_URL, -1) }) { Text("Open URL") }
        OutlinedButton(onClick = { edit = StepEdit(K_CMD, -1) }) { Text("Run cmd") }
        OutlinedButton(onClick = { edit = StepEdit(K_APP, -1) }) { Text("Launch app") }
        OutlinedButton(onClick = { edit = StepEdit(K_PC, -1) }) { Text("PC action") }
      }
      Gap(12)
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
      K_URL -> UrlStepDialog((old as? MacroStep.OpenUrl)?.url ?: "https://", close) { putStep(e.index, MacroStep.OpenUrl(it)); close() }
      K_CMD -> CmdStepDialog((old as? MacroStep.RunCmd)?.cmd ?: "", close) { putStep(e.index, MacroStep.RunCmd(it)); close() }
      K_APP -> AppStepDialog(old as? MacroStep.LaunchApp, close) { putStep(e.index, it); close() }
      K_PC -> PcActionStepDialog((old as? MacroStep.PcAct)?.actionName, close) { action -> putStep(e.index, MacroStep.PcAct(action.name, action.label)); close() }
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
 * A macro's vector icon at [size], or the default macro drawable when [icon] is empty/unknown.
 * Shared with the widget configure screen's lists.
 */
@Composable
fun MacroIconGlyph(icon: String, size: Dp, modifier: Modifier = Modifier, tint: Color = Jn.White) {
  val vec = MacroIcon.vectorOrNull(icon)
  if (vec != null) {
    Icon(imageVector = vec, contentDescription = null, tint = tint, modifier = modifier.size(size))
  } else {
    Icon(painter = painterResource(R.drawable.wic_macro), contentDescription = null, tint = tint, modifier = modifier.size(size))
  }
}

/** [MacroIconGlyph] on a black rounded tile (macro cards, the editor, the icon picker). */
@Composable
private fun MacroIconTile(icon: String, size: Dp, modifier: Modifier = Modifier, selected: Boolean = false) {
  val shape = RoundedCornerShape(size * 0.28f)
  Box(
    Modifier
      .size(size)
      .then(if (selected) Modifier.neuPressed(size * 0.28f, Jn.Red.copy(alpha = 0.2f)) else Modifier.neuPressed(size * 0.28f))
      .clip(shape)
      .then(modifier)
      .then(if (selected) Modifier.border(1.dp, Jn.Red, shape) else Modifier),
    contentAlignment = Alignment.Center,
  ) {
    MacroIconGlyph(icon, size * 0.52f, tint = if (selected) Jn.Red else Jn.White)
  }
}

/** Pick an icon from the full categorized icon library with search (zero emojis). */
@Composable
private fun IconDialog(initial: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
  var selected by remember { mutableStateOf(MacroIcon.clean(initial)) }
  var query by remember { mutableStateOf("") }
  val filtered = remember(query) {
    val q = query.trim().lowercase()
    if (q.isEmpty()) MacroIcon.entries
    else MacroIcon.entries.filter { it.label.lowercase().contains(q) || it.key.lowercase().contains(q) || it.category.lowercase().contains(q) }
  }
  val grouped = remember(filtered) { filtered.groupBy { it.category } }
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text("Choose macro icon") },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (!isPortrait()) SearchBar(query, { query = it }, "Search ${MacroIcon.entries.size} icons")
        Column(
          modifier = Modifier.height(340.dp).weight(1f, fill = false).verticalScroll(rememberScrollState()),
          verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          if (grouped.isEmpty()) {
            Note("No icons match \"$query\".")
          } else {
            grouped.forEach { (cat, list) ->
              SectionTitle(cat)
              list.chunked(4).forEach { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                  row.forEach { entry ->
                    Column(
                      modifier = Modifier.weight(1f),
                      horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                      MacroIconTile(
                        icon = entry.key,
                        size = 46.dp,
                        selected = selected == entry.key,
                        modifier = Modifier.clickable(onClickLabel = entry.label) { selected = entry.key },
                      )
                      Spacer(Modifier.height(3.dp))
                      Text(
                        entry.label,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (selected == entry.key) Jn.White else Jn.Muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                      )
                    }
                  }
                  repeat(4 - row.size) { Spacer(Modifier.weight(1f)) }
                }
              }
            }
          }
        }
        if (isPortrait()) SearchBar(query, { query = it }, "Search ${MacroIcon.entries.size} icons")
      }
    },
    confirmButton = { Button(onClick = { onSave(selected) }) { Text("Save") } },
    dismissButton = {
      Row {
        TextButton(onClick = { onSave("") }) { Text("Default") }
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
  is MacroStep.OpenUrl -> K_URL
  is MacroStep.RunCmd -> K_CMD
  is MacroStep.LaunchApp -> K_APP
  is MacroStep.PcAct -> K_PC
}

@Composable
private fun StepRow(index: Int, step: MacroStep, isDragging: Boolean, onClick: () -> Unit, onDelete: () -> Unit) {
  val shape = RoundedCornerShape(Ui.KeyRadius)
  Row(
    Modifier
      .fillMaxWidth()
      .neuRaised(Ui.KeyRadius, elevation = 4.dp)
      .clip(shape)
      .clickable(onClick = onClick)
      .padding(start = 14.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Text("${index + 1}", fontFamily = com.pairup.app.ui.dotFamily(), color = Jn.Red, modifier = Modifier.width(24.dp))
    Text(step.describe(), style = MaterialTheme.typography.bodyMedium, color = Jn.White, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
    Icon(Icons.Rounded.DragHandle, "Drag to reorder", tint = if (isDragging) Jn.White else Jn.Muted, modifier = Modifier.padding(horizontal = 8.dp))
    IconButton(onClick = onDelete) { Icon(Icons.Filled.Close, "Remove step ${index + 1}", tint = Jn.Muted) }
  }
}

@Composable
private fun TextStepDialog(initial: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
  var text by remember { mutableStateOf(initial) }
  AlertDialog(
    onDismissRequest = {},
    title = { Text("Type text") },
    text = {
      OutlinedTextField(
        value = text,
        onValueChange = { text = it.take(2000) },
        label = { Text("Text to type on the PC") },
        minLines = 2,
        modifier = Modifier.fillMaxWidth(),
      )
    },
    confirmButton = { Button(onClick = { onSave(text) }, enabled = text.isNotEmpty()) { Text("Save") } },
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
          itemsIndexed(keys.chunked(3), key = { idx, _ -> "$group|$idx" }) { _, row ->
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

@Composable
private fun UrlStepDialog(initial: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
  var url by remember { mutableStateOf(initial) }
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text("Open URL") },
    text = {
      OutlinedTextField(
        value = url,
        onValueChange = { url = it.take(1000) },
        label = { Text("URL") },
        placeholder = { Text("https://example.com") },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
        modifier = Modifier.fillMaxWidth(),
      )
    },
    confirmButton = { Button(onClick = { onSave(url.trim()) }, enabled = url.isNotBlank()) { Text("Save") } },
    dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
  )
}

@Composable
private fun CmdStepDialog(initial: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
  var cmd by remember { mutableStateOf(initial) }
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text("Run command") },
    text = {
      Column {
        OutlinedTextField(
          value = cmd,
          onValueChange = { cmd = it.take(1000) },
          label = { Text("Command") },
          placeholder = { Text("e.g. notepad or ipconfig") },
          singleLine = true,
          modifier = Modifier.fillMaxWidth(),
        )
        Gap(4)
        Note("Runs on the PC.")
      }
    },
    confirmButton = { Button(onClick = { onSave(cmd.trim()) }, enabled = cmd.isNotBlank()) { Text("Save") } },
    dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
  )
}

@Composable
private fun AppStepDialog(initial: MacroStep.LaunchApp?, onDismiss: () -> Unit, onSave: (MacroStep.LaunchApp) -> Unit) {
  val context = LocalContext.current
  var name by remember { mutableStateOf(initial?.name ?: "") }
  var path by remember { mutableStateOf(initial?.path ?: "") }
  var args by remember { mutableStateOf(initial?.args ?: "") }
  var query by remember { mutableStateOf("") }
  var apps by remember { mutableStateOf<List<PcApp>?>(null) }
  var loadError by remember { mutableStateOf(false) }

  LaunchedEffect(Unit) {
    val loaded = withContext(Dispatchers.IO) { runCatching { Streams.listApps(context) }.getOrNull() }
    if (loaded == null) loadError = true
    apps = loaded ?: emptyList()
  }

  val filtered = remember(apps, query) {
    val list = apps ?: return@remember emptyList()
    val q = query.trim().lowercase()
    if (q.isEmpty()) list else list.filter { it.name.lowercase().contains(q) || it.path.lowercase().contains(q) }
  }

  val trimmedPath = path.trim()
  val effectiveName = name.trim().ifEmpty {
    trimmedPath.substringAfterLast('\\').substringAfterLast('/').ifEmpty { trimmedPath }
  }

  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text("Launch app") },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (!isPortrait()) SearchBar(query, { query = it }, "Search PC apps")
        Box(
          modifier = Modifier
            .fillMaxWidth()
            .height(170.dp)
            .clip(RoundedCornerShape(Ui.KeyRadius))
            .background(Jn.Black)
            .border(1.dp, Jn.Muted.copy(alpha = 0.25f), RoundedCornerShape(Ui.KeyRadius)),
        ) {
          when {
            apps == null -> Row(
              Modifier.align(Alignment.Center).padding(12.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
              CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
              Text("Loading PC apps…", style = MaterialTheme.typography.bodySmall, color = Jn.Muted)
            }
            loadError || apps.orEmpty().isEmpty() -> Box(Modifier.align(Alignment.Center).padding(12.dp)) {
              Note("Could not load Start Menu apps. Enter a path manually below.")
            }
            filtered.isEmpty() -> Box(Modifier.align(Alignment.Center).padding(12.dp)) {
              Note("No apps match \"$query\".")
            }
            else -> LazyColumn(
              contentPadding = PaddingValues(6.dp),
              verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
              itemsIndexed(filtered, key = { idx, app -> "$idx|${app.path}|${app.name}" }) { _, app ->
                val selected = trimmedPath == app.path
                val itemShape = RoundedCornerShape(8.dp)
                Column(
                  Modifier
                    .fillMaxWidth()
                    .clip(itemShape)
                    .then(if (selected) Modifier.background(Jn.Red.copy(alpha = 0.18f)).border(1.dp, Jn.Red, itemShape) else Modifier)
                    .clickable {
                      name = app.name
                      path = app.path
                    }
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                ) {
                  Text(app.name, style = MaterialTheme.typography.bodyMedium, color = Jn.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                  Text(app.path, style = MaterialTheme.typography.labelSmall, color = Jn.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
              }
            }
          }
        }
        // Below the list it searches, in reach of the thumb.
        if (isPortrait()) SearchBar(query, { query = it }, "Search PC apps")
        OutlinedTextField(
          value = path,
          onValueChange = {
            path = it.take(500)
            if (apps?.none { a -> a.path == it.trim() && a.name == name } == true) {
              name = ""
            }
          },
          label = { Text("Path") },
          placeholder = { Text("C:\\Program Files\\...") },
          singleLine = true,
          modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
          value = args,
          onValueChange = { args = it.take(500) },
          label = { Text("Args (optional)") },
          singleLine = true,
          modifier = Modifier.fillMaxWidth(),
        )
      }
    },
    confirmButton = {
      Button(
        onClick = { onSave(MacroStep.LaunchApp(effectiveName, trimmedPath, args.trim())) },
        enabled = trimmedPath.isNotEmpty(),
      ) { Text("Save") }
    },
    dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
  )
}

private val MACRO_PC_ACTIONS = listOf(
  PcAction.LOCK,
  PcAction.SLEEP,
  PcAction.RESTART,
  PcAction.SHUTDOWN,
  PcAction.SIGN_OUT,
  PcAction.SCREEN_OFF,
  PcAction.SCREENSHOT,
  PcAction.VOLUME_UP,
  PcAction.VOLUME_DOWN,
  PcAction.MUTE,
  PcAction.PLAY_PAUSE,
  PcAction.NEXT_TRACK,
  PcAction.PREV_TRACK,
  PcAction.SLIDE_NEXT,
  PcAction.SLIDE_PREV,
)

@Composable
private fun PcActionStepDialog(initialActionName: String?, onDismiss: () -> Unit, onSave: (PcAction) -> Unit) {
  var selected by remember {
    mutableStateOf(MACRO_PC_ACTIONS.firstOrNull { it.name == initialActionName })
  }
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text("PC action") },
    text = {
      LazyColumn(
        modifier = Modifier.height(320.dp).fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        items(MACRO_PC_ACTIONS, key = { it.name }) { action ->
          val isSelected = selected == action
          val shape = RoundedCornerShape(Ui.KeyRadius)
          Row(
            Modifier
              .fillMaxWidth()
              .clip(shape)
              .then(
                if (isSelected) Modifier.neuPressed(Ui.KeyRadius, Jn.Red.copy(alpha = 0.2f)).border(1.dp, Jn.Red, shape)
                else Modifier.neuRaised(Ui.KeyRadius, elevation = 2.dp),
              )
              .clickable { selected = action }
              .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
          ) {
            Text(action.title, style = MaterialTheme.typography.bodyMedium, color = Jn.White)
            Text(action.label, style = MaterialTheme.typography.labelSmall, color = if (isSelected) Jn.Red else Jn.Muted)
          }
        }
      }
    },
    confirmButton = {
      Button(onClick = { selected?.let(onSave) }, enabled = selected != null) { Text("Save") }
    },
    dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
  )
}
