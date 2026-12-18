package app.yomu.ui

import androidx.compose.foundation.LocalScrollbarStyle
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.key
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.yomu.data.AlbumPath
import app.yomu.data.Tag
import kotlinx.coroutines.delay
import java.awt.Desktop
import java.net.URI

fun openInBrowser(url: String) {
    runCatching { Desktop.getDesktop().browse(URI(url)) }
}

@Composable
fun DetailScreen(vm: AppState, model: DetailModel) {
    val clipboard = LocalClipboardManager.current
    val g = model.gallery
    val detail = model.detail
    val pages = model.pages
    val isFav = vm.store.isFavorite(g)
    val resume = vm.store.historyFor(g)?.page ?: 0
    var copied by remember { mutableStateOf(false) }
    // Enter starts reading, or carries on where you stopped.
    DisposableEffect(model) {
        val keys: (KeyEvent) -> Boolean = { e ->
            val d = model.detail
            if ((e.key == Key.Enter || e.key == Key.NumPadEnter) && d != null && d.pageCount > 0) {
                vm.openReader(model, (vm.store.historyFor(model.gallery)?.page ?: 0).coerceIn(0, d.pageCount - 1))
                true
            } else false
        }
        vm.screenKeys = keys
        onDispose { if (vm.screenKeys === keys) vm.screenKeys = null }
    }
    LaunchedEffect(copied) {
        if (copied) {
            delay(1800)
            copied = false
        }
    }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 12.dp, top = 8.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconAction(Icons.AutoMirrored.Filled.ArrowBack, "Back (Esc)") { vm.pop() }
            Text(model.source.name, Modifier.weight(1f).padding(start = 4.dp), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            TextButton(onClick = {
                clipboard.setText(AnnotatedString(model.source.webUrl(g)))
                copied = true
            }, modifier = Modifier.hand()) { Text(if (copied) "Link copied" else "Copy link") }
            TextButton(onClick = { openInBrowser(model.source.webUrl(g)) }, modifier = Modifier.hand()) { Text("Open on ${model.source.name}") }
            IconAction(Icons.Default.Refresh, "Load again") { model.load() }
            FullscreenAction(vm)
            IconAction(
                if (isFav) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                if (isFav) "Remove from favourites" else "Add to favourites",
                tint = if (isFav) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            ) { vm.store.toggleFavorite(g) }
        }

        Box(Modifier.fillMaxSize()) {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(132.dp),
                state = model.gridState,
                contentPadding = PaddingValues(start = 20.dp, end = 24.dp, bottom = 24.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxSize().testTag("detail"),
            ) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Row(Modifier.padding(top = 4.dp)) {
                        Cover(g.thumb, model.source.coverRatio, Modifier.width(if (model.source.coverRatio > 1f) 300.dp else 220.dp))
                        Spacer(Modifier.width(24.dp))
                        Column(Modifier.weight(1f)) {
                            SelectionContainer {
                                Column {
                                    Text(g.title, style = MaterialTheme.typography.headlineSmall, maxLines = 5, overflow = TextOverflow.Ellipsis)
                                    if (detail != null && detail.altTitle.isNotEmpty()) {
                                        Spacer(Modifier.height(4.dp))
                                        Text(detail.altTitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 3, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                            }
                            Spacer(Modifier.height(8.dp))
                            Text(metaLine(g), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                            Spacer(Modifier.height(16.dp))
                            val error = model.error
                            when {
                                error != null -> Column {
                                    Text(error, color = MaterialTheme.colorScheme.error)
                                    Spacer(Modifier.height(8.dp))
                                    Button(onClick = { model.load() }, modifier = Modifier.hand()) { Text("Try again") }
                                }
                                detail == null -> Box(Modifier.padding(24.dp)) { CircularProgressIndicator() }
                                detail.pageCount > 0 -> Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Button(
                                        onClick = { vm.openReader(model, resume.coerceIn(0, detail.pageCount - 1)) },
                                        modifier = Modifier.widthIn(min = 200.dp).hand().testTag("read"),
                                    ) { Text(if (resume > 0) "Continue from page ${resume + 1}" else "Read") }
                                    if (resume > 0) OutlinedButton(onClick = { vm.openReader(model, 0) }, modifier = Modifier.hand()) { Text("Start over") }
                                }
                                else -> Text("There are no pages in this gallery.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }

                            if (detail != null && detail.links.isNotEmpty()) {
                                // Where this comic sits: its artist's album first, then any series it is part of.
                                Column(Modifier.padding(top = 14.dp)) {
                                    detail.links.groupBy { it.role }.forEach { (role, links) ->
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(role, Modifier.width(96.dp), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                links.forEach { link ->
                                                    AssistChip(
                                                        onClick = { vm.openGallery(link.album) },
                                                        label = { Text(link.album.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                                        leadingIcon = if (role == AlbumPath.ARTIST) {
                                                            { Icon(Icons.Default.Person, null, Modifier.size(18.dp)) }
                                                        } else null,
                                                        modifier = Modifier.hand().testTag("album-link"),
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            if (detail != null && detail.info.isNotEmpty()) {
                                SelectionContainer {
                                    Column(Modifier.padding(top = 14.dp)) {
                                        detail.info.forEach { (k, v) ->
                                            Row(Modifier.padding(vertical = 1.dp)) {
                                                Text(k, Modifier.width(96.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                                Text(v, style = MaterialTheme.typography.bodySmall)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                if (detail != null) {
                    if (detail.tags.isNotEmpty()) {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            Column(Modifier.padding(top = 10.dp)) {
                                detail.tags.groupBy { it.ns }.forEach { (ns, tags) ->
                                    Row(Modifier.padding(vertical = 4.dp)) {
                                        Text(ns.ifEmpty { "tag" }, Modifier.width(96.dp).padding(top = 6.dp), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                            tags.forEach { t -> TagWithMenu(vm, model.source.id, t) }
                                        }
                                    }
                                }
                                Text(
                                    "Click a tag to browse it. Right-click it to save or block it.",
                                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp),
                                )
                            }
                        }
                    }
                    if (detail.children.isNotEmpty()) {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            Text("Albums inside", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 12.dp))
                        }
                        items(detail.children, key = { "c" + it.key }, span = { GridItemSpan(maxLineSpan) }) { c ->
                            GalleryRow(c, model.source.coverRatio, onClick = { vm.openGallery(c) })
                        }
                    }
                    if (pages != null && pages.count > 0) {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            Text("Pages", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 12.dp, bottom = 2.dp))
                        }
                        items(pages.count, key = { "p$it" }) { i ->
                            val ref = pages.refs[i]
                            if (ref == null) {
                                // Only ask for this chunk of thumbnails once the user has actually stopped near it.
                                LaunchedEffect(i) {
                                    delay(250)
                                    pages.ensure(i)
                                }
                            }
                            Box(
                                Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .clickable { vm.openReader(model, i) }
                                    .hand()
                                    .testTag("page-thumb"),
                            ) {
                                ThumbImage(ref?.thumb, Modifier.fillMaxWidth().aspectRatio((ref?.thumb?.ratio ?: 0f).takeIf { it > 0.3f && it < 2.5f } ?: 0.7f))
                                Text(
                                    "${i + 1}",
                                    style = MaterialTheme.typography.labelSmall,
                                    modifier = Modifier.align(Alignment.BottomEnd).padding(3.dp).background(Scrim, RoundedCornerShape(4.dp)).padding(horizontal = 5.dp, vertical = 1.dp),
                                    color = Color.White,
                                )
                            }
                        }
                    }
                }
            }
            VerticalScrollbar(rememberScrollbarAdapter(model.gridState), Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(vertical = 4.dp, horizontal = 3.dp), style = LocalScrollbarStyle.current)
        }
    }
}

@Composable
private fun TagWithMenu(vm: AppState, sourceId: String, tag: Tag) {
    var open by remember { mutableStateOf(false) }
    val saved = tag in vm.store.favTags
    val blocked = tag in vm.store.blockedTags
    Box {
        TagPill(tag, mode = if (blocked) -1 else if (saved) 1 else 0, onClick = { vm.openTag(sourceId, tag) }, onRightClick = { open = true })
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(text = { Text("Browse \"${tag.name}\"") }, onClick = { open = false; vm.openTag(sourceId, tag) }, modifier = Modifier.hand())
            DropdownMenuItem(text = { Text(if (saved) "Remove from saved tags" else "Save tag") }, onClick = { open = false; vm.store.toggleFavTag(tag) }, modifier = Modifier.hand())
            DropdownMenuItem(text = { Text(if (blocked) "Unblock tag" else "Block tag (hide from results)") }, onClick = { open = false; vm.store.toggleBlockedTag(tag) }, modifier = Modifier.hand())
        }
    }
}
