package app.yomu.ui

import androidx.compose.foundation.LocalScrollbarStyle
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import app.yomu.data.Gallery
import app.yomu.data.Paths
import app.yomu.data.Tag

@Composable
fun LibraryScreen(vm: AppState) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var confirmClear by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 16.dp, top = 14.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Library", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(end = 12.dp))
            FilterChip(selected = tab == 0, onClick = { tab = 0 }, label = { Text("Favourites (${vm.store.favorites.size})") }, modifier = Modifier.hand().testTag("tab-favourites"))
            FilterChip(selected = tab == 1, onClick = { tab = 1 }, label = { Text("History (${vm.store.history.size})") }, modifier = Modifier.hand().testTag("tab-history"))
            Spacer(Modifier.weight(1f))
            if (tab == 1 && vm.store.history.isNotEmpty()) TextButton(onClick = { confirmClear = true }, modifier = Modifier.hand()) { Text("Clear history") }
        }
        if (tab == 0) {
            if (vm.store.favorites.isEmpty()) MessageBox("Nothing saved yet.\nClick the heart on a gallery to keep it here.")
            else LibraryGrid {
                items(vm.store.favorites, key = { it.key }) { g -> LibraryRow(vm, g, null, "Remove from favourites") { vm.store.toggleFavorite(g) } }
            }
        } else {
            if (vm.store.history.isEmpty()) MessageBox("Galleries you open in the reader show up here, with the page you stopped on.")
            else LibraryGrid {
                items(vm.store.history, key = { it.gallery.key }) { h ->
                    val of = if (h.gallery.pages > 0) " of ${h.gallery.pages}" else ""
                    LibraryRow(vm, h.gallery, "Stopped on page ${h.page + 1}$of", "Remove from history") { vm.store.removeHistory(h.gallery) }
                }
            }
        }
    }
    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Clear reading history?") },
            text = { Text("This forgets every gallery you have opened and the pages you stopped on. Favourites are kept.") },
            confirmButton = { TextButton(onClick = { confirmClear = false; vm.store.clearHistory() }, modifier = Modifier.hand()) { Text("Clear") } },
            dismissButton = { TextButton(onClick = { confirmClear = false }, modifier = Modifier.hand()) { Text("Cancel") } },
        )
    }
}

@Composable
private fun LibraryGrid(content: androidx.compose.foundation.lazy.grid.LazyGridScope.() -> Unit) {
    val state = rememberLazyGridState()
    Box(Modifier.fillMaxSize()) {
        LazyVerticalGrid(
            columns = GridCells.Adaptive(430.dp),
            state = state,
            contentPadding = PaddingValues(start = 10.dp, end = 18.dp, bottom = 8.dp),
            modifier = Modifier.fillMaxSize().testTag("library"),
            content = content,
        )
        VerticalScrollbar(rememberScrollbarAdapter(state), Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(vertical = 4.dp, horizontal = 3.dp), style = LocalScrollbarStyle.current)
    }
}

@Composable
private fun LibraryRow(vm: AppState, g: Gallery, extra: String?, removeLabel: String, onRemove: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val source = vm.source(g.sourceId)
    Box {
        GalleryRow(
            g, source.coverRatio,
            onClick = { vm.openGallery(g) },
            onRightClick = { menu = true },
            extra = listOfNotNull(source.name, extra).joinToString("  ·  "),
            trailing = { IconAction(Icons.Default.Close, removeLabel, tint = MaterialTheme.colorScheme.onSurfaceVariant, onClick = onRemove) },
        )
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text("Open") }, onClick = { menu = false; vm.openGallery(g) }, modifier = Modifier.hand())
            DropdownMenuItem(text = { Text(removeLabel) }, onClick = { menu = false; onRemove() }, modifier = Modifier.hand())
        }
    }
}

@Composable
fun SettingsScreen(vm: AppState) {
    val store = vm.store
    var cacheCleared by remember { mutableStateOf(false) }
    val gap = Arrangement.spacedBy(8.dp)
    val scroll = rememberScrollState()
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(horizontal = 24.dp, vertical = 14.dp).widthIn(max = 860.dp)) {
            Text("Settings", style = MaterialTheme.typography.headlineSmall)

            SettingTitle("Reading direction")
            FlowRow(horizontalArrangement = gap) {
                listOf("vertical" to "Scroll down", "ltr" to "Pages, left to right", "rtl" to "Pages, right to left").forEach { (id, label) ->
                    FilterChip(selected = store.readerMode == id, onClick = { store.readerMode = id }, label = { Text(label) }, modifier = Modifier.hand())
                }
            }

            SettingTitle("Preferred language")
            Text("Used as the starting filter on sites that support it.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(6.dp))
            FlowRow(horizontalArrangement = gap) {
                FilterChip(selected = store.defaultLanguage.isEmpty(), onClick = { store.defaultLanguage = "" }, label = { Text("Any") }, modifier = Modifier.hand())
                vm.sources.flatMap { it.languages }.distinct().forEach { l ->
                    FilterChip(selected = store.defaultLanguage == l, onClick = { store.defaultLanguage = l }, label = { Text(l.replaceFirstChar { it.uppercase() }) }, modifier = Modifier.hand())
                }
            }

            SyncSetting(vm)

            SettingTitle("Sites")
            Text(
                "Turn off the ones you do not use to keep the site list short. You can also do this from the site list itself with Edit.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            vm.sourceGroups.forEach { group ->
                Text(group.title, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 10.dp))
                FlowRow(horizontalArrangement = gap) {
                    group.sources.forEach { s ->
                        val hidden = store.isSourceHidden(s.id)
                        FilterChip(selected = !hidden, onClick = { store.setSourceHidden(s.id, !hidden) }, label = { Text(s.name) }, modifier = Modifier.hand())
                    }
                }
            }

            TagListSetting("Blocked tags", "Galleries with these tags are left out of results.", store.blockedTags, mode = -1) { store.toggleBlockedTag(it) }
            TagListSetting("Saved tags", "Shown as shortcuts in the filter panel.", store.favTags, mode = 1) { store.toggleFavTag(it) }

            SettingTitle("Image cache")
            Text(
                "Pictures you have looked at are kept for a while so they do not have to be fetched twice. The cache is limited to 300 MB.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            OutlinedButton(onClick = {
                vm.clearImageCache()
                cacheCleared = true
            }, modifier = Modifier.hand().testTag("clear-cache")) { Text(if (cacheCleared) "Image cache cleared" else "Clear cached images") }

            HorizontalDivider(Modifier.padding(vertical = 20.dp))
            Text(
                "Yomu reads galleries straight from the sites. Nothing is downloaded to this computer apart from the temporary image cache. " +
                    "Your favourites, history and tags stay on this computer, and go to your other devices only if you turn on sync. There are no accounts and no tracking.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                "Your data: ${Paths.data}\nImage cache: ${Paths.cache}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(24.dp))
        }
        VerticalScrollbar(rememberScrollbarAdapter(scroll), Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(vertical = 4.dp, horizontal = 3.dp), style = LocalScrollbarStyle.current)
    }
}

@Composable
internal fun SettingTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 22.dp, bottom = 8.dp))
}

@Composable
private fun TagListSetting(title: String, hint: String, tags: List<Tag>, mode: Int, toggle: (Tag) -> Unit) {
    var text by remember { mutableStateOf("") }
    val gap = Arrangement.spacedBy(8.dp)
    fun add() {
        val t = Tag.parse(text)
        if (t.name.isNotEmpty() && t !in tags) toggle(t)
        text = ""
    }
    SettingTitle(title)
    Text(hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Spacer(Modifier.height(6.dp))
    if (tags.isNotEmpty()) {
        FlowRow(horizontalArrangement = gap, verticalArrangement = gap) {
            tags.forEach { t -> TagPill(t, mode = mode, showNamespace = true, onClick = { toggle(t) }) }
        }
        Text("Click a tag to remove it.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp, bottom = 6.dp))
    }
    OutlinedTextField(
        value = text,
        onValueChange = { text = it },
        modifier = Modifier.widthIn(max = 480.dp).fillMaxWidth().onEnter { add() },
        singleLine = true,
        placeholder = { Text("Add a tag, e.g. female:glasses, then press Enter") },
        trailingIcon = { if (text.isNotBlank()) TextButton(onClick = { add() }, modifier = Modifier.hand()) { Text("Add") } },
    )
}
