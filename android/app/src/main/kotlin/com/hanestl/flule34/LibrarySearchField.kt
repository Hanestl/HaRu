package com.hanestl.flule34

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
internal fun LibrarySearchField(
    query: String, hint: Int, modifier: Modifier, clearLabel: Int? = R.string.libscope_clear_search,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    update: (String) -> Unit,
) {
    SearchField(query, stringResource(hint), modifier, clearLabel, keyboardOptions, keyboardActions, update)
}

@Composable
internal fun SearchField(
    query: String, hint: String, modifier: Modifier, clearLabel: Int?,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    update: (String) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val style = MaterialTheme.typography.bodyLarge
    BasicTextField(value = query, onValueChange = update, singleLine = true,
        modifier = modifier.background(colors.surfaceContainerLow, RoundedCornerShape(18.dp)),
        keyboardOptions = keyboardOptions, keyboardActions = keyboardActions,
        textStyle = style.copy(color = colors.onSurface), cursorBrush = SolidColor(colors.primary),
        decorationBox = { input ->
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Search, null, tint = colors.onSurfaceVariant)
                Spacer(Modifier.width(8.dp))
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    if (query.isEmpty()) Text(hint, style = style,
                        color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    input()
                }
                if (clearLabel != null && query.isNotBlank()) {
                    IconButton(onClick = { update("") }) {
                        Icon(Icons.Default.Close, stringResource(clearLabel), tint = colors.onSurfaceVariant)
                    }
                }
            }
        })
}
