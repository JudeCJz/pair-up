@file:OptIn(ExperimentalMaterial3Api::class)

package com.pcremote.app.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pcremote.app.data.ActionKind
import com.pcremote.app.data.CustomLayout
import com.pcremote.app.data.PadAction
import com.pcremote.app.data.Vk
import com.pcremote.app.net.Mouse
import com.pcremote.app.ui.Gap
import com.pcremote.app.ui.KeyButton
import com.pcremote.app.ui.Note
import com.pcremote.app.ui.SectionTitle
import com.pcremote.app.ui.Ui
import com.pcremote.app.ui.app
import kotlinx.coroutines.delay

private fun keyHeight(columns: Int) = if (columns >= 4) 72 else 88

@Composable
fun LayoutsScreen() {
  val layouts by app.layouts.layouts.collectAsState()
  var runningId by rememberSaveable { mutableStateOf<String?>(null) }
  var editingId by rememberSaveable { mutableStateOf<String?>(null) }

  val editing = layouts.firstOrNull { it.id == editingId }
  val running = layouts.firstOrNull { it.id == runningId }
  when {
    editing != null -> LayoutEditor(editing, onDone = { editingId = null })
    running != null -> LayoutRunner(running, onBack = { runningId = null }, onEdit = { editingId = running.id })
    else -> LayoutList(
      layouts,
      onOpen = { runningId = it },
      onEdit = { editingId = it },
      onNew = {
        val l = CustomLayout(name = app.layouts.nextName())
        app.layouts.upsert(l)
        editingId = l.id
      },
    )
  }
}

@Composable
private fun LayoutList(layouts: List<CustomLayout>, onOpen: (String) -> Unit, onEdit: (String) -> Unit, onNew: () -> Unit) {
  Box(Modifier.fillMaxSize()) {
    LazyColumn(contentPadding = PaddingValues(16.dp, 16.dp, 16.dp, 96.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
      item { Note("Make your own pads of buttons for any app. Each button presses keys, types text or clicks the mouse.") }
      if (layouts.isEmpty()) {
        item {
          Column(Modifier.fillMaxWidth().padding(vertical = 32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("No layouts yet", style = MaterialTheme.typography.titleMedium)
            Gap(8)
            OutlinedButton(onClick = { app.layouts.restoreExamples() }) { Text("Add example layouts") }
          }
        }
      }
      items(layouts, key = { it.id }) { l ->
        Card(onClick = { onOpen(l.id) }, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
          ListItem(
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            headlineContent = { Text(l.name, fontWeight = FontWeight.SemiBold) },
            supportingContent = {
              Text(
                if (l.buttons.isEmpty()) "Empty. Tap the pencil to add buttons."
                else "${l.buttons.size} buttons · " + l.buttons.take(3).joinToString(", ") { it.label },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
              )
            },
            trailingContent = { IconButton(onClick = { onEdit(l.id) }) { Icon(Icons.Filled.Edit, "Edit ${l.name}") } },
          )
        }
      }
    }
    ExtendedFloatingActionButton(
      onClick = onNew,
      icon = { Icon(Icons.Filled.Add, null) },
      text = { Text("New layout") },
      modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
    )
  }
}

@Composable
private fun Header(title: String, onBack: () -> Unit, backLabel: String, actions: @Composable () -> Unit) {
  Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 4.dp)) {
    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, backLabel) }
    Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, maxLines = 1,
      overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
    actions()
  }
}

@Composable
private fun LayoutRunner(layout: CustomLayout, onBack: () -> Unit, onEdit: () -> Unit) {
  BackHandler(onBack = onBack)
  val conn = app.conn
  Column(Modifier.fillMaxSize()) {
    Header(layout.name, onBack, "All layouts") {
      TextButton(onClick = onEdit) {
        Icon(Icons.Filled.Edit, null, Modifier.size(18.dp))
        Spacer(Modifier.size(6.dp))
        Text("Edit")
      }
    }
    if (layout.buttons.isEmpty()) {
      Column(Modifier.fillMaxSize().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Text("This layout has no buttons yet.", textAlign = TextAlign.Center)
        Gap(12)
        Button(onClick = onEdit) { Text("Add buttons") }
      }
    } else {
      LazyVerticalGrid(
        columns = GridCells.Fixed(layout.columns),
        contentPadding = PaddingValues(Ui.ScreenPadding),
        horizontalArrangement = Arrangement.spacedBy(Ui.Gap),
        verticalArrangement = Arrangement.spacedBy(Ui.Gap),
      ) {
        itemsIndexed(layout.buttons) { _, b ->
          KeyButton(b.label, { b.run(conn) }, hint = b.describe(), height = keyHeight(layout.columns))
        }
      }
    }
  }
}

@Composable
private fun LayoutEditor(layout: CustomLayout, onDone: () -> Unit) {
  var editIndex by remember { mutableStateOf<Int?>(null) }
  var confirmDelete by remember { mutableStateOf(false) }
  var name by rememberSaveable(layout.id) { mutableStateOf(layout.name) }
  val startName = remember(layout.id) { layout.name }
  fun save(l: CustomLayout) = app.layouts.upsert(l)

  // Save the name shortly after typing stops, not on every key.
  LaunchedEffect(name) {
    delay(400)
    if (name.isNotBlank() && name != layout.name) save(layout.copy(name = name.trim()))
  }

  fun finish() {
    val latest = app.layouts.layouts.value.firstOrNull { it.id == layout.id }
    // A brand-new layout left untouched is removed instead of cluttering the list.
    if (latest != null && latest.buttons.isEmpty() && name == startName && startName.startsWith("My layout")) {
      app.layouts.delete(layout.id)
    } else if (name.isNotBlank() && latest != null && latest.name != name.trim()) {
      save(latest.copy(name = name.trim()))
    }
    onDone()
  }
  BackHandler(onBack = ::finish)

  Column(Modifier.fillMaxSize()) {
    Header("Edit layout", ::finish, "Done editing") {
      IconButton(onClick = { confirmDelete = true }) { Icon(Icons.Filled.Delete, "Delete layout") }
      Button(onClick = ::finish, modifier = Modifier.padding(end = 8.dp)) {
        Icon(Icons.Filled.Check, null, Modifier.size(18.dp))
        Spacer(Modifier.size(6.dp))
        Text("Done")
      }
    }
    Column(Modifier.padding(horizontal = Ui.ScreenPadding)) {
      OutlinedTextField(
        value = name,
        onValueChange = { name = it.take(40) },
        label = { Text("Layout name") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
      )
      Gap(10)
      Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Buttons per row", modifier = Modifier.weight(1f))
        SingleChoiceSegmentedButtonRow {
          listOf(2, 3, 4).forEachIndexed { i, n ->
            SegmentedButton(
              selected = layout.columns == n,
              onClick = { save(layout.copy(columns = n)) },
              shape = SegmentedButtonDefaults.itemShape(i, 3),
            ) { Text("$n") }
          }
        }
      }
      Note("Changes save automatically. Tap a button to change it.", Modifier.padding(vertical = 8.dp))
    }
    LazyVerticalGrid(
      columns = GridCells.Fixed(layout.columns),
      contentPadding = PaddingValues(Ui.ScreenPadding),
      horizontalArrangement = Arrangement.spacedBy(Ui.Gap),
      verticalArrangement = Arrangement.spacedBy(Ui.Gap),
      modifier = Modifier.weight(1f),
    ) {
      itemsIndexed(layout.buttons) { i, b ->
        // Same size and shape as in use, so what you see here is what you get.
        Surface(
          onClick = { editIndex = i },
          shape = RoundedCornerShape(Ui.KeyRadius),
          color = MaterialTheme.colorScheme.surfaceContainerHigh,
          modifier = Modifier.height(keyHeight(layout.columns).dp),
        ) {
          Column(Modifier.padding(6.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Text(b.label, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
            Text(b.describe(), style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
              color = MaterialTheme.colorScheme.onSurfaceVariant)
            Icon(Icons.Filled.Edit, "Edit ${b.label}", Modifier.size(14.dp), tint = MaterialTheme.colorScheme.primary)
          }
        }
      }
      item {
        Box(
          Modifier.height(keyHeight(layout.columns).dp).fillMaxWidth()
            .border(2.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(Ui.KeyRadius))
            .clickable { editIndex = layout.buttons.size },
          contentAlignment = Alignment.Center,
        ) {
          Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(Icons.Filled.Add, null)
            Text("Add button", style = MaterialTheme.typography.labelMedium)
          }
        }
      }
    }
  }

  editIndex?.let { i ->
    val existing = layout.buttons.getOrNull(i)
    ButtonEditor(
      initial = existing ?: PadAction(label = ""),
      isNew = existing == null,
      index = i,
      count = layout.buttons.size,
      onDismiss = { editIndex = null },
      onSave = { b, pos ->
        val list = layout.buttons.toMutableList()
        if (existing == null) list += b else { list.removeAt(i); list.add(pos.coerceIn(0, list.size), b) }
        save(layout.copy(buttons = list, name = name.trim().ifEmpty { layout.name }))
        editIndex = null
      },
      onDelete = {
        save(layout.copy(buttons = layout.buttons.filterIndexed { j, _ -> j != i }))
        editIndex = null
      },
    )
  }

  if (confirmDelete) {
    AlertDialog(
      onDismissRequest = { confirmDelete = false },
      title = { Text("Delete \"$name\"?") },
      text = { Text("This removes the layout and all its buttons.") },
      confirmButton = {
        Button(
          onClick = { app.layouts.delete(layout.id); confirmDelete = false; onDone() },
          colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError),
        ) { Text("Delete") }
      },
      dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
    )
  }
}

@Composable
private fun ButtonEditor(
  initial: PadAction,
  isNew: Boolean,
  index: Int,
  count: Int,
  onDismiss: () -> Unit,
  onSave: (PadAction, position: Int) -> Unit,
  onDelete: () -> Unit,
) {
  var label by remember { mutableStateOf(initial.label) }
  var kind by remember { mutableStateOf(initial.kind) }
  var mods by remember { mutableStateOf(initial.keys.filter { it in Vk.modifiers }.toSet()) }
  var mainKey by remember { mutableStateOf(initial.keys.lastOrNull { it !in Vk.modifiers }) }
  var text by remember { mutableStateOf(initial.text) }
  var enter by remember { mutableStateOf(initial.pressEnter) }
  var mouse by remember { mutableIntStateOf(initial.mouseButton) }
  var position by remember { mutableIntStateOf(index) }
  var picking by remember { mutableStateOf(false) }
  var askDelete by remember { mutableStateOf(false) }

  val keys = Vk.modifiers.filter { it in mods } + listOfNotNull(mainKey)
  val draft = PadAction(label.trim(), kind, keys, text, enter, mouse)
  val valid = when (kind) {
    ActionKind.SHORTCUT -> keys.isNotEmpty()
    ActionKind.TEXT -> text.isNotEmpty()
    ActionKind.MOUSE -> true
  }
  // An empty label falls back to what the button does, so no button is ever blank.
  val finalAction = if (draft.label.isEmpty()) draft.copy(label = draft.describe().take(24)) else draft

  AlertDialog(
    // Only Cancel / Save close it: a stray tap outside must not throw away the edits.
    onDismissRequest = {},
    title = { Text(if (isNew) "New button" else "Edit button") },
    text = {
      Column(Modifier.verticalScroll(rememberScrollState())) {
        OutlinedTextField(
          value = label,
          onValueChange = { label = it.take(24) },
          label = { Text("Label on the button") },
          placeholder = { Text("e.g. Save") },
          singleLine = true,
          modifier = Modifier.fillMaxWidth(),
        )
        Gap(12)
        Text("When pressed", style = MaterialTheme.typography.labelLarge)
        Gap(4)
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
          ActionKind.entries.forEachIndexed { i, k ->
            SegmentedButton(
              selected = kind == k,
              onClick = { kind = k },
              shape = SegmentedButtonDefaults.itemShape(i, ActionKind.entries.size),
            ) { Text(k.title) }
          }
        }
        Gap(12)
        when (kind) {
          ActionKind.SHORTCUT -> {
            Note("Hold these keys")
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
              Vk.modifiers.forEach { m ->
                FilterChip(selected = m in mods, onClick = { mods = if (m in mods) mods - m else mods + m }, label = { Text(Vk.name(m)) })
              }
            }
            Gap(8)
            Note("Then press")
            OutlinedButton(onClick = { picking = true }, modifier = Modifier.fillMaxWidth()) {
              Text(mainKey?.let { Vk.name(it) } ?: "Choose a key…")
            }
            Gap(8)
            Text(
              if (keys.isEmpty()) "Pick at least one key." else "Sends: ${Vk.comboName(keys)}",
              style = MaterialTheme.typography.bodySmall,
              color = if (keys.isEmpty()) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
            )
          }
          ActionKind.TEXT -> {
            OutlinedTextField(
              value = text,
              onValueChange = { text = it.take(500) },
              label = { Text("Text to type") },
              minLines = 2,
              modifier = Modifier.fillMaxWidth(),
            )
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { enter = !enter }) {
              Checkbox(checked = enter, onCheckedChange = { enter = it })
              Text("Press Enter afterwards")
            }
          }
          ActionKind.MOUSE -> {
            listOf(Mouse.LEFT, Mouse.RIGHT, Mouse.MIDDLE, Mouse.BACK, Mouse.FORWARD).forEach { b ->
              Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().clickable { mouse = b }) {
                RadioButton(selected = mouse == b, onClick = { mouse = b })
                Text(PadAction("", ActionKind.MOUSE, mouseButton = b).describe())
              }
            }
          }
        }
        if (!isNew) {
          Gap(12)
          HorizontalDivider()
          Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { position-- }, enabled = position > 0) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Move earlier") }
            Text("Position ${position + 1} of $count", style = MaterialTheme.typography.bodySmall)
            IconButton(onClick = { position++ }, enabled = position < count - 1) { Icon(Icons.AutoMirrored.Filled.ArrowForward, "Move later") }
            Spacer(Modifier.weight(1f))
            TextButton(onClick = { askDelete = true }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
          }
        }
      }
    },
    confirmButton = { Button(onClick = { onSave(finalAction, position) }, enabled = valid) { Text(if (isNew) "Add" else "Save") } },
    dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
  )

  if (picking) {
    KeyPicker(onDismiss = { picking = false }, onPick = { mainKey = it; picking = false })
  }
  if (askDelete) {
    AlertDialog(
      onDismissRequest = { askDelete = false },
      title = { Text("Delete this button?") },
      confirmButton = {
        Button(
          onClick = { askDelete = false; onDelete() },
          colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError),
        ) { Text("Delete") }
      },
      dismissButton = { TextButton(onClick = { askDelete = false }) { Text("Cancel") } },
    )
  }
}

@Composable
private fun KeyPicker(onDismiss: () -> Unit, onPick: (Int?) -> Unit) {
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text("Choose a key") },
    text = {
      LazyColumn(Modifier.height(420.dp)) {
        item {
          ListItem(
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            modifier = Modifier.clickable { onPick(null) },
            headlineContent = { Text("No main key") },
            supportingContent = { Text("Only the Ctrl / Shift / Alt / Win you ticked") },
          )
        }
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
