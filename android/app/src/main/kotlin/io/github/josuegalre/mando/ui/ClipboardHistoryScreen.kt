// Modified for Mando from vmd1/gossip.
package io.github.josuegalre.mando.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.BitmapFactory
import android.os.Build
import android.text.format.DateUtils
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.josuegalre.mando.features.clipboard.ClipboardHistoryEntry
import io.github.josuegalre.mando.features.clipboard.ClipboardHistoryStore
import io.github.josuegalre.mando.features.clipboard.ClipboardSyncManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class HistoryFilter(val title: String, val icon: ImageVector) {
    ALL("All", Icons.Default.ContentPaste), LINKS("Links", Icons.Default.Link),
    IMAGES("Images", Icons.Default.Image), FAVORITES("Favorites", Icons.Default.Star)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ColumnScope.ClipboardHistoryContent() {
    val context = LocalContext.current
    val store = ClipboardHistoryStore.getInstance(context)
    val enabled by store.enabled.collectAsState()
    val entries by store.entries.collectAsState()
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf(HistoryFilter.ALL) }
    var previewId by rememberSaveable { mutableStateOf<String?>(null) }
    var confirmClear by remember { mutableStateOf(false) }

    if (!enabled || entries.isEmpty()) {
        HistoryMessage(Icons.Default.ContentPaste, if (enabled) "Nothing copied yet" else "History is off",
            if (enabled) "Text, links and images you copy will appear here." else "Turn on history to save future copies on this device.") {
            if (!enabled) PrimaryAction("Turn on history") { store.setEnabled(true) }
        }
        return
    }

    fun copy(entry: ClipboardHistoryEntry) {
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        scope.launch {
            val copied = if (entry.isImage) withContext(Dispatchers.IO) {
                val png = store.imageBytes(entry) ?: return@withContext false
                ClipboardSyncManager.putPngOnClipboard(context, clipboard, png).isSuccess
            } else {
                clipboard.setPrimaryClip(ClipData.newPlainText("Mando", entry.text))
                true
            }
            if (!copied || Build.VERSION.SDK_INT < 33) {
                Toast.makeText(context, if (copied) "Copied" else "Image unavailable", Toast.LENGTH_SHORT).show()
            }
        }
    }

    TextField(
        value = query, onValueChange = { query = it }, placeholder = { Text("Search clipboard") },
        leadingIcon = { Icon(Icons.Default.Search, null) },
        trailingIcon = if (query.isEmpty()) null else {
            { IconButton(onClick = { query = "" }) { Icon(Icons.Default.Close, "Clear search") } }
        },
        shape = CircleShape, singleLine = true, modifier = Modifier.fillMaxWidth(),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
        colors = TextFieldDefaults.colors(focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent)
    )
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val compact = maxWidth < 304.dp * LocalDensity.current.fontScale
        Row(horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
            HistoryFilter.entries.forEach { option ->
                ToggleButton(checked = filter == option, onCheckedChange = { filter = option },
                    modifier = Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 4.dp),
                    shapes = when (option) {
                        HistoryFilter.ALL -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                        HistoryFilter.LINKS, HistoryFilter.IMAGES -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                        HistoryFilter.FAVORITES -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                    }) {
                    if (compact) Icon(option.icon, option.title, Modifier.size(20.dp)) else Text(option.title)
                }
            }
        }
    }

    val shown = remember(entries, query, filter) {
        val matches = store.filtered(query)
        when (filter) {
            HistoryFilter.ALL -> matches
            HistoryFilter.LINKS -> matches.filter { it.isLink }
            HistoryFilter.IMAGES -> matches.filter { it.isImage }
            HistoryFilter.FAVORITES -> matches.filter { it.pinned }
        }
    }
    if (shown.isEmpty()) {
        when {
            query.isNotBlank() -> HistoryMessage(Icons.Default.Search, "No matches", "Try another search or filter.")
            filter == HistoryFilter.FAVORITES -> HistoryMessage(Icons.Default.StarBorder, "No favorites yet", "Tap the star on a clip to keep it at the top.")
            filter == HistoryFilter.LINKS -> HistoryMessage(Icons.Default.Link, "No links yet", "Copy a web address to see it here.")
            else -> HistoryMessage(Icons.Default.Image, "No images yet", "Copy an image to see it here.")
        }
    } else {
        val listState = key(query, filter) { rememberLazyListState() }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = listState,
            verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
            itemsIndexed(shown, key = { _, entry -> entry.id }) { index, entry ->
                SegmentedListItem(
                    onClick = { copy(entry) }, onLongClick = { previewId = entry.id }, onLongClickLabel = "Preview",
                    modifier = Modifier.animateItem().semantics { onClick(label = "Copy", action = null) },
                    shapes = ListItemDefaults.segmentedShapes(index, shown.size),
                    colors = ListItemDefaults.segmentedColors(containerColor = if (entry.pinned)
                        MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainer),
                    contentPadding = PaddingValues(start = 16.dp, end = 4.dp, top = 12.dp, bottom = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    trailingContent = {
                        Row {
                            IconButton(onClick = { store.togglePin(entry.id) }, modifier = Modifier.size(48.dp), shapes = IconButtonDefaults.shapes()) {
                                Icon(if (entry.pinned) Icons.Default.Star else Icons.Default.StarBorder,
                                    if (entry.pinned) "Remove from favorites" else "Add to favorites",
                                    tint = if (entry.pinned) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            IconButton(onClick = { previewId = entry.id }, modifier = Modifier.size(48.dp), shapes = IconButtonDefaults.shapes()) {
                                Icon(Icons.Default.MoreVert, "Preview and actions")
                            }
                        }
                    },
                    supportingContent = { ClipSource(entry) }
                ) {
                    if (entry.isImage) ClipImage(entry, store, preview = false)
                    else Text(entry.text, maxLines = 3, overflow = TextOverflow.Ellipsis,
                        color = if (entry.isLink) MaterialTheme.colorScheme.primary else LocalContentColor.current)
                }
            }
        }
        if (!WindowInsets.isImeVisible) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (LocalDensity.current.fontScale > 1.25f) "Tap to copy" else "Tap to copy · Hold to preview",
                    Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                TextButton(onClick = { confirmClear = true }) { Text("Clear history") }
            }
        }
    }
    entries.firstOrNull { it.id == previewId }?.let { entry ->
        ClipPreview(entry, store, onCopy = { copy(entry) }, onDismiss = { previewId = null })
    }
    if (confirmClear) {
        var keep by remember { mutableStateOf(true) }
        val hasFavorites = entries.any { it.pinned }
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Clear clipboard history?") },
            text = {
                Column {
                    Text("Clips will be deleted from this device, including those hidden by filters.")
                    if (hasFavorites) {
                        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(keep, role = Role.Checkbox) { keep = it },
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Checkbox(keep, onCheckedChange = null)
                            Text("Keep favorites")
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { store.clear(keepFavorites = keep); confirmClear = false },
                    enabled = !keep || entries.any { !it.pinned },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) { Text("Clear") }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun ColumnScope.HistoryMessage(icon: ImageVector, title: String, detail: String, action: @Composable () -> Unit = {}) {
    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically)) {
        SettingsIcon(icon)
        Text(title, style = MaterialTheme.typography.titleLargeEmphasized, textAlign = TextAlign.Center)
        Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center)
        action()
    }
}

@Composable
private fun ClipSource(entry: ClipboardHistoryEntry) {
    val source = if (entry.remote) "Paired device" else "This device"
    Text("$source · ${DateUtils.getRelativeTimeSpanString(entry.date)}", Modifier.padding(top = 4.dp),
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun ClipImage(entry: ClipboardHistoryEntry, store: ClipboardHistoryStore, preview: Boolean) {
    val bitmap by produceState<ImageBitmap?>(null, entry.id, preview) {
        value = withContext(Dispatchers.IO) {
            val bytes = store.imageBytes(entry) ?: return@withContext null
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true; inSampleSize = 1 }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
            val maxSide = if (preview) 2048 else 640
            while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize > maxSide) options.inSampleSize *= 2
            options.inJustDecodeBounds = false
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.asImageBitmap()
        }
    }
    Box(Modifier.fillMaxWidth().height(if (preview) 400.dp else 116.dp).clip(MaterialTheme.shapes.medium),
        contentAlignment = Alignment.Center) {
        val image = bitmap
        if (image == null) Text(entry.text)
        else Image(image, entry.text, Modifier.fillMaxSize(), contentScale = if (preview) ContentScale.Fit else ContentScale.Crop)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ClipPreview(entry: ClipboardHistoryEntry, store: ClipboardHistoryStore, onCopy: () -> Unit, onDismiss: () -> Unit) {
    val sheet = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded))
    val scope = rememberCoroutineScope()
    fun dismiss() { scope.launch { sheet.hide(); if (!sheet.isVisible) onDismiss() } }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet) {
        Column(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(when {
                        entry.isImage -> entry.text
                        entry.isLink -> "Link"
                        else -> "Text"
                    }, style = MaterialTheme.typography.titleLargeEmphasized)
                    ClipSource(entry)
                }
                IconButton(onClick = ::dismiss) { Icon(Icons.Default.Close, "Close preview") }
            }
            Box(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                if (entry.isImage) ClipImage(entry, store, preview = true)
                else SelectionContainer { Text(entry.text, style = MaterialTheme.typography.bodyLarge) }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                FilledTonalIconButton(onClick = { store.remove(entry.id); onDismiss() },
                    modifier = Modifier.size(56.dp), shapes = IconButtonDefaults.shapes()) {
                    Icon(Icons.Default.DeleteOutline, "Delete clip")
                }
                Box(Modifier.weight(1f)) {
                    PrimaryAction("Copy") { onCopy(); dismiss() }
                }
            }
        }
    }
}
