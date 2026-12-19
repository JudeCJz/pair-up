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
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.pcremote.app.data.ActionKind
import com.pcremote.app.data.CustomLayout
import com.pcremote.app.data.PadAction
import com.pcremote.app.data.Vk
import com.pcremote.app.net.Mouse
import com.pcremote.app.ui.Gap
import com.pcremote.app.ui.KeyButton
import com.pcremote.app.ui.app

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
        val l = CustomLayout(name = "My layout ${layouts.size + 1}")
        app.layouts.upsert(l)
        editingId = l.id
      },
    )
  }
}

@Composable
private fun LayoutList(layouts: List<CustomLayout>, onOpen: (String) -> Unit, onEdit: (String) -> Unit, onNew: () -> Unit) {
  Box(Modifier.fillMaxSize()) {
    LazyColumn(contentPadding = PaddingValues(16.dp, 16.dp, 16.dp, 96.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
      item {
        Text(
          "Make your own pads of buttons for any app: shortcuts, typed text or mouse clicks.",
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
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
            colors = androidx.compose.material3.ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
            headlineContent = { Text(l.name, fontWeight = FontWeight.SemiBold) },
            supportingContent = {
              Text(
                if (l.buttons.isEmpty()) "Empty. Tap the pencil to add buttons."
                else "${l.buttons.size} buttons · " + l.buttons.take(3).joinToString(", ") { it.label },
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
private fun LayoutRunner(layout: CustomLayout, onBack: () -> Unit, onEdit: () -> Unit) {
  BackHandler(onBack = onBack)
  val conn = app.conn
  Column(Modifier.fillMaxSize()) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 4.dp)) {
      IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "All layouts") }
      Text(layout.name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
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
        contentPadding = PaddingValues(12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        itemsIndexed(layout.buttons) { _, b ->
          KeyButton(b.label, { b.run(conn) }, hint = b.describe(), height = if (layout.columns >= 4) 72 else 88)
        }
      }
    }
  }
}

@Composable
private fun LayoutEditor(layout: CustomLayout, onDone: () -> Unit) {
  BackHandler(onBack = onDone)
  var editIndex by remember { mutableStateOf<Int?>(null) }
  var confirmDelete by remember { mutableStateOf(false) }
  fun save(l: CustomLayout) = app.layouts.upsert(l)

  Column(Modifier.fillMaxSize()) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 4.dp)) {
      IconButton(onClick = onDone) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Done editing") }
      Text("Edit layout", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
      IconButton(onClick = { confirmDelete = true }) { Icon(Icons.Filled.Delete, "Delete layout") }
      Button(onClick = onDone, modifier = Modifier.padding(end = 8.dp)) {
        Icon(Icons.Filled.Check, null, Modifier.size(18.dp))
        Spacer(Modifier.size(6.dp))
        Text("Done")
      }
    }
    Column(Modifier.padding(horizontal = 16.dp)) {
      OutlinedTextField(
        value = layout.name,
        onValueChange = { save(layout.copy(name = it.take(40))) },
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
      Text(
        "Changes save automatically. Tap a button to change it.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(vertical = 8.dp),
      )
    }
    LazyVerticalGrid(
      columns = GridCells.Fixed(layout.columns),
      contentPadding = PaddingValues(12.dp),
      horizontalArrangement = Arrangement.spacedBy(10.dp),
      verticalArrangement = Arrangement.spacedBy(10.dp),
      modifier = Modifier.weight(1f),
    ) {
      itemsIndexed(layout.buttons) { i, b ->
        Card(onClick = { editIndex = i }, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
          Column(Modifier.fillMaxWidth().heightIn(min = 80.dp).padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Text(b.label, fontWeight = FontWeight.Medium, maxLines = 1, textAlign = TextAlign.Center)
            Text(b.describe(), style = MaterialTheme.typography.labelSmall, maxLines = 2, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
          }
        }
      }
      item {
        Box(
          Modifier.heightIn(min = 80.dp).fillMaxWidth()
            .border(2.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(12.dp))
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
      canMoveEarlier = existing != null && i > 0,
      canMoveLater = existing != null && i < layout.buttons.size - 1,
      onDismiss = { editIndex = null },
      onSave = { b ->
        val list = layout.buttons.toMutableList()
        if (existing == null) list += b else list[i] = b
        save(layout.copy(buttons = list))
        editIndex = null
      },
      onDelete = {
        save(layout.copy(buttons = layout.buttons.filterIndexed { j, _ -> j != i }))
        editIndex = null
      },
      onMove = { delta ->
        val list = layout.buttons.toMutableList()
        val j = i + delta
        val tmp = list[i]; list[i] = list[j]; list[j] = tmp
        save(layout.copy(buttons = list))
        editIndex = j
      },
    )
  }

  if (confirmDelete) {
    AlertDialog(
      onDismissRequest = { confirmDelete = false },
      title = { Text("Delete \"${layout.name}\"?") },
      text = { Text("This removes the layout and all its buttons.") },
      confirmButton = {
        Button(onClick = { app.layouts.delete(layout.id); confirmDelete = false; onDone() }) { Text("Delete") }
      },
      dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
    )
  }
}

@Composable
private fun ButtonEditor(
  initial: PadAction,
  isNew: Boolean,
  canMoveEarlier: Boolean,
  canMoveLater: Boolean,
  onDismiss: () -> Unit,
  onSave: (PadAction) -> Unit,
  onDelete: () -> Unit,
  onMove: (Int) -> Unit,
) {
  var label by remember { mutableStateOf(initial.label) }
  var kind by remember { mutableStateOf(initial.kind) }
  var mods by remember { mutableStateOf(initial.keys.filter { it in Vk.modifiers }.toSet()) }
  var mainKey by remember { mutableStateOf(initial.keys.lastOrNull { it !in Vk.modifiers }) }
  var text by remember { mutableStateOf(initial.text) }
  var enter by remember { mutableStateOf(initial.pressEnter) }
  var mouse by remember { mutableIntStateOf(initial.mouseButton) }
  var picking by remember { mutableStateOf(false) }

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
    onDismissRequest = onDismiss,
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
            ) { Text(when (k) { ActionKind.SHORTCUT -> "Keys"; ActionKind.TEXT -> "Text"; ActionKind.MOUSE -> "Mouse" }) }
          }
        }
        Gap(12)
        when (kind) {
          ActionKind.SHORTCUT -> {
            Text("Hold these keys", style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
              Vk.modifiers.forEach { m ->
                FilterChip(
                  selected = m in mods,
                  onClick = { mods = if (m in mods) mods - m else mods + m },
                  label = { Text(Vk.name(m)) },
                )
              }
            }
            Gap(8)
            Text("Then press", style = MaterialTheme.typography.bodySmall)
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
            listOf(Mouse.LEFT to "Left click", Mouse.RIGHT to "Right click", Mouse.MIDDLE to "Middle click",
              Mouse.BACK to "Back button", Mouse.FORWARD to "Forward button").forEach { (b, name) ->
              Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().clickable { mouse = b }) {
                RadioButton(selected = mouse == b, onClick = { mouse = b })
                Text(name)
              }
            }
          }
        }
        if (!isNew) {
          Gap(12)
          HorizontalDivider()
          Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { onMove(-1) }, enabled = canMoveEarlier) { Text("◀ Move") }
            TextButton(onClick = { onMove(1) }, enabled = canMoveLater) { Text("Move ▶") }
            Spacer(Modifier.weight(1f))
            TextButton(onClick = onDelete) { Text("Delete", color = MaterialTheme.colorScheme.error) }
          }
        }
      }
    },
    confirmButton = { Button(onClick = { onSave(finalAction) }, enabled = valid) { Text(if (isNew) "Add" else "Save") } },
    dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
  )

  if (picking) {
    KeyPicker(onDismiss = { picking = false }, onPick = { mainKey = it; picking = false }, onClear = { mainKey = null; picking = false })
  }
}

@Composable
private fun KeyPicker(onDismiss: () -> Unit, onPick: (Int) -> Unit, onClear: () -> Unit) {
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text("Choose a key") },
    text = {
      LazyColumn(Modifier.height(420.dp)) {
        Vk.catalog.forEach { (group, keys) ->
          item(key = group) {
            Text(group, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 12.dp, bottom = 6.dp))
          }
          items(keys.chunked(4), key = { group + it.first() }) { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(bottom = 6.dp)) {
              row.forEach { vk ->
                OutlinedButton(
                  onClick = { onPick(vk) },
                  contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp),
                  modifier = Modifier.weight(1f),
                ) { Text(Vk.name(vk), maxLines = 1, style = MaterialTheme.typography.labelMedium) }
              }
              repeat(4 - row.size) { Spacer(Modifier.weight(1f)) }
            }
          }
        }
      }
    },
    confirmButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    dismissButton = { TextButton(onClick = onClear) { Text("No key (modifiers only)") } },
  )
}
