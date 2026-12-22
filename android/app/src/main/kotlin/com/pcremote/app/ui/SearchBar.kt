package com.pcremote.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** The one search box of the app. [trailing] = extra buttons behind it. */
@Composable
fun SearchBar(
  query: String,
  onQuery: (String) -> Unit,
  hint: String,
  modifier: Modifier = Modifier,
  field: Modifier = Modifier,
  onGo: (() -> Unit)? = null,
  trailing: @Composable RowScope.() -> Unit = {},
) {
  Row(
    modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Jn.Card).heightIn(min = 48.dp).padding(start = 12.dp, end = 2.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Icon(Icons.Filled.Search, null, tint = Jn.Muted, modifier = Modifier.size(20.dp))
    BasicTextField(
      value = query,
      onValueChange = { onQuery(it.take(60)) },
      singleLine = true,
      textStyle = TextStyle(color = Jn.White, fontSize = 15.sp),
      cursorBrush = SolidColor(Jn.Red),
      keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = if (onGo != null) ImeAction.Go else ImeAction.Search),
      keyboardActions = KeyboardActions(onGo = { onGo?.invoke() }),
      modifier = field.weight(1f).padding(horizontal = 10.dp, vertical = 13.dp).semantics { contentDescription = hint },
      decorationBox = { inner ->
        Box(contentAlignment = Alignment.CenterStart) {
          if (query.isEmpty()) Text(hint, color = Jn.Muted, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
          inner()
        }
      },
    )
    if (query.isNotEmpty()) IconButton(onClick = { onQuery("") }) { Icon(Icons.Filled.Close, "Clear search", tint = Jn.Muted) }
    trailing()
  }
}

/** Upright phone: the thumb is at the bottom. */
@Composable
fun isPortrait(): Boolean = LocalWindowInfo.current.containerSize.let { it.height >= it.width }

/** [bar] below [content] when the phone is held upright, above it when it lies on its side. */
@Composable
fun WithSearchBar(modifier: Modifier = Modifier, bar: @Composable () -> Unit, content: @Composable (Modifier) -> Unit) {
  val below = isPortrait()
  Column(modifier) {
    if (!below) bar()
    content(Modifier.weight(1f).fillMaxWidth())
    if (below) bar()
  }
}
