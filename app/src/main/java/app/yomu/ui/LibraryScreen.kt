package app.yomu.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import app.yomu.data.Gallery
import app.yomu.data.Tag
import coil.imageLoader

@Composable
fun LibraryScreen(vm: AppViewModel, modifier: Modifier = Modifier) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var confirmClear by remember { mutableStateOf(false) }
    Column(modifier.fillMaxSize()) {
        TabRow(selectedTabIndex = tab) {
            Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("Favourites (${vm.store.favorites.size})") })
            Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("History") })
        }
        if (tab == 0) {
            if (vm.store.favorites.isEmpty()) MessageBox("Nothing saved yet.\nTap the heart on a gallery to keep it here.")
            else LazyColumn(Modifier.fillMaxSize()) {
                items(vm.store.favorites, key = { it.key }) { g -> LibraryRow(vm, g, null, "Remove from favourites") { vm.store.toggleFavorite(g) } }
            }
        } else {
            if (vm.store.history.isEmpty()) MessageBox("Galleries you open in the reader show up here, with the page you stopped on.")
            else LazyColumn(Modifier.fillMaxSize()) {
                item {
                    Box(Modifier.fillMaxWidth().padding(horizontal = 8.dp), contentAlignment = Alignment.CenterEnd) {
                        TextButton(onClick = { confirmClear = true }) { Text("Clear history") }
                    }
                }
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
            confirmButton = { TextButton(onClick = { confirmClear = false; vm.store.clearHistory() }) { Text("Clear") } },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun LibraryRow(vm: AppViewModel, g: Gallery, extra: String?, removeLabel: String, onRemove: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val source = vm.source(g.sourceId)
    Box {
        GalleryRow(g, source.coverRatio, onClick = { vm.openGallery(g) }, onLongClick = { menu = true }, extra = listOfNotNull(source.name, extra).joinToString("  ·  "))
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text(removeLabel) }, onClick = { menu = false; onRemove() })
        }
    }
}

@Composable
fun SettingsScreen(vm: AppViewModel, modifier: Modifier = Modifier) {
    val store = vm.store
    val ctx = LocalContext.current
    var cacheCleared by remember { mutableStateOf(false) }
    val gap = Arrangement.spacedBy(8.dp)
    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp)) {
        Text("Settings", style = MaterialTheme.typography.headlineSmall)

        SettingTitle("Reading direction")
        FlowRow(horizontalArrangement = gap) {
            listOf("vertical" to "Scroll down", "ltr" to "Pages, left to right", "rtl" to "Pages, right to left").forEach { (id, label) ->
                FilterChip(selected = store.readerMode == id, onClick = { store.readerMode = id }, label = { Text(label) })
            }
        }

        SettingTitle("Preferred language")
        Text("Used as the starting filter on sites that support it.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(6.dp))
        FlowRow(horizontalArrangement = gap) {
            FilterChip(selected = store.defaultLanguage.isEmpty(), onClick = { store.defaultLanguage = "" }, label = { Text("Any") })
            vm.sources.flatMap { it.languages }.distinct().forEach { l ->
                FilterChip(selected = store.defaultLanguage == l, onClick = { store.defaultLanguage = l }, label = { Text(l.replaceFirstChar { it.uppercase() }) })
            }
        }

        SettingTitle("Sites")
        Text("Turn off the ones you do not use to keep the site list short. You can also do this from the site list itself with Edit.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        vm.sourceGroups.forEach { group ->
            Text(group.title, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 10.dp))
            FlowRow(horizontalArrangement = gap) {
                group.sources.forEach { s ->
                    val hidden = store.isSourceHidden(s.id)
                    FilterChip(selected = !hidden, onClick = { store.setSourceHidden(s.id, !hidden) }, label = { Text(s.name) })
                }
            }
        }

        SyncSetting(vm)

        SettingTitle("Privacy")
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Hide the app in the recent-apps view")
                Text("Also blocks screenshots while the app is open.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.width(12.dp))
            Switch(checked = store.secure, onCheckedChange = { store.secure = it })
        }
        Spacer(Modifier.height(8.dp))
        OutlinedButton(onClick = {
            ctx.imageLoader.memoryCache?.clear()
            ctx.imageLoader.diskCache?.clear()
            cacheCleared = true
        }) { Text(if (cacheCleared) "Image cache cleared" else "Clear cached images") }

        TagListSetting("Blocked tags", "Galleries with these tags are left out of results.", store.blockedTags, mode = -1) { store.toggleBlockedTag(it) }
        TagListSetting("Saved tags", "Shown as shortcuts in the filter sheet.", store.favTags, mode = 1) { store.toggleFavTag(it) }

        HorizontalDivider(Modifier.padding(vertical = 20.dp))
        Text(
            "Yomu reads galleries straight from the sites. Nothing is downloaded to your phone apart from a temporary image cache. " +
                "Your favourites, history and tags stay on this device, and go to your other devices only if you turn on sync.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(24.dp))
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
        Text("Tap a tag to remove it.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp, bottom = 6.dp))
    }
    OutlinedTextField(
        value = text,
        onValueChange = { text = it },
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        placeholder = { Text("Add a tag, e.g. female:glasses") },
        trailingIcon = { if (text.isNotBlank()) TextButton(onClick = { add() }) { Text("Add") } },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { add() }),
    )
}
