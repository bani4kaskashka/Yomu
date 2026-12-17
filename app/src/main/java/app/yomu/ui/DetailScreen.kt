package app.yomu.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.yomu.data.AlbumPath
import app.yomu.data.Tag
import kotlinx.coroutines.delay

private fun openInBrowser(ctx: Context, url: String) {
    runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
}

private fun shareLink(ctx: Context, title: String, url: String) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_SUBJECT, title).putExtra(Intent.EXTRA_TEXT, url)
    runCatching { ctx.startActivity(Intent.createChooser(send, "Share link")) }
}

@Composable
fun DetailScreen(vm: AppViewModel, model: DetailModel) {
    val ctx = LocalContext.current
    val g = model.gallery
    val detail = model.detail
    val pages = model.pages
    val isFav = vm.store.isFavorite(g)
    val resume = vm.store.historyFor(g)?.page ?: 0
    var menu by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize().systemBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { vm.pop() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
            Text(model.source.name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            IconButton(onClick = { vm.store.toggleFavorite(g) }) {
                Icon(if (isFav) Icons.Default.Favorite else Icons.Default.FavoriteBorder, if (isFav) "Remove from favourites" else "Add to favourites",
                    tint = if (isFav) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
            }
            IconButton(onClick = { shareLink(ctx, g.title, model.source.webUrl(g)) }) { Icon(Icons.Default.Share, "Share link") }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "More") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text("Open on ${model.source.name}") }, onClick = { menu = false; openInBrowser(ctx, model.source.webUrl(g)) })
                    DropdownMenuItem(text = { Text("Reload") }, onClick = { menu = false; model.load() })
                }
            }
        }

        LazyVerticalGrid(
            columns = GridCells.Adaptive(96.dp),
            state = model.gridState,
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column {
                    Row {
                        Cover(g.thumb, model.source.coverRatio, Modifier.width(if (model.source.coverRatio > 1f) 150.dp else 120.dp))
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(g.title, style = MaterialTheme.typography.titleMedium, maxLines = 6, overflow = TextOverflow.Ellipsis)
                            if (detail != null && detail.altTitle.isNotEmpty()) {
                                Spacer(Modifier.height(4.dp))
                                Text(detail.altTitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 3, overflow = TextOverflow.Ellipsis)
                            }
                            Spacer(Modifier.height(6.dp))
                            Text(metaLine(g), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                    val error = model.error
                    when {
                        error != null -> Column {
                            Text(error, color = MaterialTheme.colorScheme.error)
                            Spacer(Modifier.height(8.dp))
                            Button(onClick = { model.load() }) { Text("Try again") }
                        }
                        detail == null -> Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                        detail.pageCount > 0 -> Button(onClick = { vm.openReader(model, resume.coerceIn(0, detail.pageCount - 1)) }, modifier = Modifier.fillMaxWidth()) {
                            Text(if (resume > 0) "Continue from page ${resume + 1}" else "Read")
                        }
                        else -> Text("There are no pages in this gallery.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }

            if (detail != null) {
                if (detail.links.isNotEmpty()) {
                    // Where this comic sits: its artist's album first, then any series it is part of.
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Column(Modifier.padding(top = 6.dp)) {
                            detail.links.groupBy { it.role }.forEach { (role, links) ->
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(role, Modifier.width(78.dp), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        links.forEach { link ->
                                            AssistChip(
                                                onClick = { vm.openGallery(link.album) },
                                                label = { Text(link.album.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                                leadingIcon = if (role == AlbumPath.ARTIST) {
                                                    { Icon(Icons.Default.Person, null, Modifier.size(18.dp)) }
                                                } else null,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                if (detail.info.isNotEmpty()) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Column(Modifier.padding(top = 10.dp)) {
                            detail.info.forEach { (k, v) ->
                                Row(Modifier.padding(vertical = 1.dp)) {
                                    Text(k, Modifier.width(92.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Text(v, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                }
                if (detail.tags.isNotEmpty()) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Column(Modifier.padding(top = 10.dp)) {
                            detail.tags.groupBy { it.ns }.forEach { (ns, tags) ->
                                Row(Modifier.padding(vertical = 4.dp)) {
                                    Text(ns.ifEmpty { "tag" }, Modifier.width(78.dp).padding(top = 7.dp), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        tags.forEach { t -> TagWithMenu(vm, model.source.id, t) }
                                    }
                                }
                            }
                            Text("Tap a tag to browse it. Hold it to save or block it.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
                        }
                    }
                }
                if (detail.children.isNotEmpty()) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Text("Albums inside", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 12.dp))
                    }
                    items(detail.children, key = { "c" + it.key }, span = { GridItemSpan(maxLineSpan) }) { c ->
                        GalleryRow(c, model.source.coverRatio, onClick = { vm.openGallery(c) })
                    }
                }
                if (pages != null && pages.count > 0) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Text("Pages", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 12.dp, bottom = 2.dp))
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
                                .clickable { vm.openReader(model, i) },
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
    }
}

@Composable
private fun TagWithMenu(vm: AppViewModel, sourceId: String, tag: Tag) {
    var open by remember { mutableStateOf(false) }
    val saved = tag in vm.store.favTags
    val blocked = tag in vm.store.blockedTags
    Box {
        TagPill(tag, mode = if (blocked) -1 else if (saved) 1 else 0, onClick = { vm.openTag(sourceId, tag) }, onLongClick = { open = true })
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(text = { Text("Browse \"${tag.name}\"") }, onClick = { open = false; vm.openTag(sourceId, tag) })
            DropdownMenuItem(text = { Text(if (saved) "Remove from saved tags" else "Save tag") }, onClick = { open = false; vm.store.toggleFavTag(tag) })
            DropdownMenuItem(text = { Text(if (blocked) "Unblock tag" else "Block tag (hide from results)") }, onClick = { open = false; vm.store.toggleBlockedTag(tag) })
        }
    }
}
