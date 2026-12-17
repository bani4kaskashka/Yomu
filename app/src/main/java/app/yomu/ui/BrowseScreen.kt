package app.yomu.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.yomu.data.AlbumPath
import app.yomu.data.SearchSpec
import app.yomu.data.Source
import app.yomu.data.Tag
import kotlinx.coroutines.delay

@Composable
fun BrowseScreen(vm: AppViewModel, model: BrowseModel, onBack: (() -> Unit)?, modifier: Modifier = Modifier) {
    var showFilters by remember { mutableStateOf(false) }
    var showSites by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val source = model.source
    val spec = model.spec
    val inAlbum = spec.parent.isNotEmpty()
    val sort = source.sorts.firstOrNull { it.id == spec.sort } ?: source.sorts.first()

    Column(modifier.fillMaxSize()) {
        Row(Modifier.padding(start = 4.dp, end = 12.dp, top = 6.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            if (onBack != null) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
            } else Spacer(Modifier.width(8.dp))
            if (inAlbum) {
                Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                    Text(spec.parentTitle.ifEmpty { "Album" }, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        if (model.album?.category == AlbumPath.ARTIST) "Artist on ${source.name}" else source.name,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                // Saving an album keeps an artist or a series one tap away in the Library.
                model.album?.let { album ->
                    val isFav = vm.store.isFavorite(album)
                    IconButton(onClick = { vm.store.toggleFavorite(album) }) {
                        Icon(
                            if (isFav) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                            if (isFav) "Remove from favourites" else "Add to favourites",
                            tint = if (isFav) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            } else {
                var text by remember(spec.text) { mutableStateOf(spec.text) }
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    placeholder = { Text("Search ${source.name}", maxLines = 1) },
                    leadingIcon = { Icon(Icons.Default.Search, null) },
                    trailingIcon = {
                        if (text.isNotEmpty()) IconButton(onClick = {
                            text = ""
                            if (spec.text.isNotEmpty()) model.update(spec.copy(text = ""))
                        }) { Icon(Icons.Default.Clear, "Clear search") }
                    },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = {
                        focus.clearFocus()
                        // Searching by words only makes sense on a sort that honours them.
                        val s = if (sort.usesQuery) spec.sort else source.sorts.first().id
                        model.update(spec.copy(text = text.trim(), sort = s))
                    }),
                    shape = RoundedCornerShape(28.dp),
                )
            }
        }

        Row(
            Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (!inAlbum) {
                FilterChip(
                    selected = true,
                    onClick = { showSites = true },
                    label = { Text(source.name, maxLines = 1) },
                    trailingIcon = { Icon(Icons.Default.ArrowDropDown, null, Modifier.size(18.dp)) },
                )
            }
            val sortChoices = if (inAlbum) source.sorts.filter { it.usesQuery } else source.sorts
            MenuChip(sort.label, sortChoices.map { it.id to it.label }, sort.id) { id -> model.update(spec.copy(sort = id)) }
            if (!inAlbum) {
                FilterChip(
                    selected = spec.filterCount > 0,
                    onClick = { showFilters = true },
                    label = { Text(if (spec.filterCount > 0) "Filters · ${spec.filterCount}" else "Filters") },
                )
            }
            FilterChip(
                selected = false,
                onClick = { vm.store.listLayout = !vm.store.listLayout },
                label = { Text(if (vm.store.listLayout) "List" else "Grid") },
            )
            spec.include.forEach { t ->
                TagPill(t, mode = 1, showNamespace = true, onClick = { model.update(spec.copy(include = spec.include - t)) })
            }
            spec.exclude.forEach { t ->
                TagPill(t, mode = -1, showNamespace = true, onClick = { model.update(spec.copy(exclude = spec.exclude - t)) })
            }
        }
        if (!sort.usesQuery && !inAlbum && (spec.text.isNotEmpty() || spec.filterCount > 0)) {
            Text(
                "\"${sort.label}\" is a fixed list on ${source.name}, so the search and filters are ignored for it.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.tertiary,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
            )
        }
        Spacer(Modifier.height(4.dp))

        PullToRefreshBox(isRefreshing = model.refreshing, onRefresh = { model.refresh(userPull = true) }, modifier = Modifier.fillMaxSize()) {
            val error = model.error
            when {
                model.items.isEmpty() && error != null -> MessageBox(error, "Try again") { model.retry() }
                model.items.isEmpty() && model.loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { if (!model.refreshing) CircularProgressIndicator() }
                model.items.isEmpty() && model.ended -> MessageBox("Nothing found. Try fewer filters or different words.")
                else -> ResultGrid(vm, model)
            }
        }
    }

    // When the sheet closes, focus comes back to this screen and would land on the search box,
    // reopening the keyboard over the bottom bar. Drop it instead.
    var sheetCloses by remember { mutableIntStateOf(0) }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(sheetCloses) {
        if (sheetCloses > 0) repeat(5) {
            focus.clearFocus(force = true)
            keyboard?.hide()
            delay(100)
        }
    }

    if (showFilters) {
        FilterSheet(vm, source, spec, onDismiss = { showFilters = false; sheetCloses++ }) {
            showFilters = false
            sheetCloses++
            model.update(it)
        }
    }
    if (showSites) {
        SiteSheet(vm, source.id, onDismiss = { showSites = false; sheetCloses++ }) { id ->
            showSites = false
            sheetCloses++
            val s = vm.source(id)
            model.changeSource(s)
            if (onBack == null) vm.store.defaultSource = s.id
        }
    }
}

/**
 * The site picker. Every site is a chip, grouped by kind, so the whole list fits on one screen.
 * "Edit" turns the same list into switches for which sites are shown here.
 */
@Composable
private fun SiteSheet(vm: AppViewModel, current: String, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    val store = vm.store
    var editing by remember { mutableStateOf(false) }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).navigationBarsPadding()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(if (editing) "Choose your sites" else "Sites", style = MaterialTheme.typography.titleLarge)
                    Text(
                        if (editing) "Tap a site to show or hide it in this list." else "Tap a site to browse it.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                TextButton(onClick = { editing = !editing }) { Text(if (editing) "Done" else "Edit") }
            }
            vm.sourceGroups.forEach { group ->
                // The site in use always stays listed, even when hidden, so the list never looks like it lost it.
                val shown = if (editing) group.sources else group.sources.filter { it.id == current || !store.isSourceHidden(it.id) }
                if (shown.isNotEmpty()) {
                    SectionTitle(group.title)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        shown.forEach { s ->
                            if (editing) {
                                val hidden = store.isSourceHidden(s.id)
                                FilterChip(
                                    selected = !hidden,
                                    onClick = { store.setSourceHidden(s.id, !hidden) },
                                    label = { Text(s.name) },
                                    leadingIcon = if (hidden) null else {
                                        { Icon(Icons.Default.Check, "Shown", Modifier.size(16.dp)) }
                                    },
                                )
                            } else {
                                FilterChip(
                                    selected = s.id == current,
                                    onClick = { if (s.id == current) onDismiss() else onPick(s.id) },
                                    label = { Text(s.name) },
                                )
                            }
                        }
                    }
                }
            }
            val hiddenCount = vm.sources.count { store.isSourceHidden(it.id) }
            if (!editing && hiddenCount > 0) {
                Text(
                    "$hiddenCount hidden. Tap Edit to bring them back.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 16.dp),
                )
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun ResultGrid(vm: AppViewModel, model: BrowseModel) {
    val state = model.gridState
    val list = vm.store.listLayout
    val ratio = model.source.coverRatio
    val nearEnd by remember(state) {
        derivedStateOf {
            val info = state.layoutInfo
            (info.visibleItemsInfo.lastOrNull()?.index ?: 0) >= info.totalItemsCount - 8
        }
    }
    LaunchedEffect(nearEnd, model.loads) { if (nearEnd) model.loadMore() }

    LazyVerticalGrid(
        columns = if (list) GridCells.Fixed(1) else GridCells.Adaptive(if (ratio > 1f) 160.dp else 116.dp),
        state = state,
        contentPadding = PaddingValues(horizontal = if (list) 0.dp else 8.dp, vertical = 4.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        items(model.items, key = { it.key }) { g ->
            if (list) GalleryRow(g, ratio, onClick = { vm.openGallery(g) })
            else GalleryCard(g, ratio, onClick = { vm.openGallery(g) })
        }
        item(span = { GridItemSpan(maxLineSpan) }) {
            Box(Modifier.fillMaxWidth().padding(20.dp), contentAlignment = Alignment.Center) {
                val error = model.error
                when {
                    error != null -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(error, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        TextButton(onClick = { model.retry() }) { Text("Try again") }
                    }
                    model.ended -> Text("That's everything.", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
                    else -> CircularProgressIndicator(Modifier.size(28.dp))
                }
            }
        }
    }
}

/** A chip that opens a menu of choices. */
@Composable
fun MenuChip(label: String, choices: List<Pair<String, String>>, selected: String, onPick: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        FilterChip(
            selected = true,
            onClick = { open = true },
            label = { Text(label, maxLines = 1) },
            trailingIcon = { Icon(Icons.Default.ArrowDropDown, null, Modifier.size(18.dp)) },
        )
        // Long menus (the site list) should open at the top again, not where they were last scrolled to.
        val scroll = rememberScrollState()
        LaunchedEffect(open) { if (open) scroll.scrollTo(0) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, scrollState = scroll) {
            choices.forEach { (id, text) ->
                DropdownMenuItem(
                    text = { Text(text, color = if (id == selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface) },
                    onClick = {
                        open = false
                        if (id != selected) onPick(id)
                    },
                )
            }
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 18.dp, bottom = 8.dp))
}

@Composable
private fun FilterSheet(vm: AppViewModel, source: Source, initial: SearchSpec, onDismiss: () -> Unit, onApply: (SearchSpec) -> Unit) {
    var draft by remember { mutableStateOf(initial) }
    var tagText by remember { mutableStateOf("") }
    var suggestions by remember { mutableStateOf(emptyList<Tag>()) }
    var minPages by remember { mutableStateOf(initial.minPages.takeIf { it > 0 }?.toString().orEmpty()) }
    var maxPages by remember { mutableStateOf(initial.maxPages.takeIf { it > 0 }?.toString().orEmpty()) }
    val chipGap = Arrangement.spacedBy(8.dp)

    LaunchedEffect(tagText) {
        val q = tagText.trim()
        if (q.isEmpty()) {
            suggestions = emptyList()
            return@LaunchedEffect
        }
        delay(350)
        suggestions = try {
            source.suggest(q).take(12)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun include(t: Tag) {
        draft = draft.copy(include = (draft.include + t).distinct(), exclude = draft.exclude - t)
        tagText = ""
    }

    fun exclude(t: Tag) {
        draft = draft.copy(exclude = (draft.exclude + t).distinct(), include = draft.include - t)
        tagText = ""
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .imePadding()
                .navigationBarsPadding(),
        ) {
            Text("Filters for ${source.name}", style = MaterialTheme.typography.titleLarge)

            SectionTitle("Tags")
            OutlinedTextField(
                value = tagText,
                onValueChange = { tagText = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                placeholder = { Text("Type a tag, e.g. full color") },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { if (tagText.isNotBlank()) include(Tag.parse(tagText)) }),
            )
            suggestions.forEach { t ->
                Row(Modifier.fillMaxWidth().clickable { include(t) }.padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(t.label, Modifier.weight(1f).padding(start = 4.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    TextButton(onClick = { include(t) }) { Text("Include") }
                    if (source.supportsExclude) TextButton(onClick = { exclude(t) }) { Text("Exclude") }
                }
            }
            if (draft.include.isNotEmpty() || draft.exclude.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                FlowRow(horizontalArrangement = chipGap, verticalArrangement = chipGap) {
                    draft.include.forEach { t -> TagPill(t, mode = 1, showNamespace = true, onClick = { draft = draft.copy(include = draft.include - t) }) }
                    draft.exclude.forEach { t -> TagPill(t, mode = -1, showNamespace = true, onClick = { draft = draft.copy(exclude = draft.exclude - t) }) }
                }
                Text(
                    "Tap a tag to remove it." + if (!source.supportsExclude) " ${source.name} can only browse one tag at a time." else "",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
            val saved = vm.store.favTags.filter { it !in draft.include && it !in draft.exclude }
            if (saved.isNotEmpty()) {
                Text("Your saved tags", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 12.dp, bottom = 6.dp))
                FlowRow(horizontalArrangement = chipGap, verticalArrangement = chipGap) {
                    saved.forEach { t -> TagPill(t, showNamespace = true, onClick = { include(t) }, onLongClick = { if (source.supportsExclude) exclude(t) }) }
                }
            }

            if (source.categories.isNotEmpty()) {
                SectionTitle("Type")
                FlowRow(horizontalArrangement = chipGap) {
                    FilterChip(selected = draft.categories == null, onClick = { draft = draft.copy(categories = null) }, label = { Text("All") })
                    source.categories.forEach { c ->
                        val on = draft.categories?.contains(c) == true
                        FilterChip(selected = on, onClick = {
                            val set = (draft.categories ?: emptySet()).let { if (on) it - c else it + c }
                            draft = draft.copy(categories = set.takeIf { it.isNotEmpty() && it.size < source.categories.size })
                        }, label = { Text(c) })
                    }
                }
            }

            if (source.languages.isNotEmpty()) {
                SectionTitle("Language")
                FlowRow(horizontalArrangement = chipGap) {
                    FilterChip(selected = draft.language.isEmpty(), onClick = { draft = draft.copy(language = "") }, label = { Text("Any") })
                    source.languages.forEach { l ->
                        FilterChip(selected = draft.language == l, onClick = { draft = draft.copy(language = if (draft.language == l) "" else l) }, label = { Text(l.replaceFirstChar { it.uppercase() }) })
                    }
                }
            }

            if (source.supportsMinRating) {
                SectionTitle("Minimum rating")
                FlowRow(horizontalArrangement = chipGap) {
                    FilterChip(selected = draft.minRating == 0, onClick = { draft = draft.copy(minRating = 0) }, label = { Text("Any") })
                    for (r in 2..5) FilterChip(selected = draft.minRating == r, onClick = { draft = draft.copy(minRating = r) }, label = { Text("$r ★") })
                }
            }

            if (source.supportsPageRange) {
                SectionTitle("Number of pages")
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = minPages, onValueChange = { v -> minPages = v.filter { it.isDigit() }.take(4) },
                        modifier = Modifier.weight(1f), singleLine = true, label = { Text("At least") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    )
                    Spacer(Modifier.width(12.dp))
                    OutlinedTextField(
                        value = maxPages, onValueChange = { v -> maxPages = v.filter { it.isDigit() }.take(4) },
                        modifier = Modifier.weight(1f), singleLine = true, label = { Text("At most") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    )
                }
            }

            if (source.categories.isEmpty() && source.languages.isEmpty() && !source.supportsPageRange) {
                Text(
                    "${source.name} only offers search words, one tag and sorting, so there is nothing else to filter here.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 16.dp),
                )
            }

            Row(Modifier.fillMaxWidth().padding(top = 24.dp, bottom = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = {
                    draft = SearchSpec(text = draft.text, sort = draft.sort)
                    minPages = ""
                    maxPages = ""
                    tagText = ""
                }, modifier = Modifier.weight(1f)) { Text("Clear all") }
                Button(onClick = {
                    var out = draft.copy(minPages = minPages.toIntOrNull() ?: 0, maxPages = maxPages.toIntOrNull() ?: 0)
                    if (tagText.isNotBlank()) out = out.copy(include = (out.include + Tag.parse(tagText)).distinct())
                    // Filters need a sort that honours them.
                    if (out.filterCount > 0 && source.sorts.firstOrNull { it.id == out.sort }?.usesQuery == false) out = out.copy(sort = source.sorts.first().id)
                    onApply(out)
                }, modifier = Modifier.weight(1f)) { Text("Show results") }
            }
        }
    }
}
