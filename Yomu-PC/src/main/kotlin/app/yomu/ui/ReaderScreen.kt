package app.yomu.ui

import androidx.compose.foundation.LocalScrollbarStyle
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.nativeKeyCode
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.compose.AsyncImagePainter
import kotlinx.coroutines.launch
import java.awt.event.KeyEvent as AwtKey
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt

private val modes = listOf(
    "vertical" to "Scroll down",
    "ltr" to "Pages, left to right",
    "rtl" to "Pages, right to left",
)

/** What the reading view in front can do, so the keyboard and the buttons can drive either kind the same way. */
private interface ReaderControls {
    /** Moves by whole pages. */
    fun step(pages: Int)
    /** Page Down and Page Up: a screenful in scroll mode, a page in page mode. */
    fun screen(direction: Int)
    /** Arrow down and up: a small scroll, or a page when there is nothing to scroll. */
    fun line(direction: Int)
    /** 1 zooms in, -1 zooms out, 0 goes back to normal. */
    fun zoom(direction: Int)
    val zoomText: String
    /** Esc: returns true when it had something of its own to undo. */
    fun escape(): Boolean
}

/** Clicks without the usual wait for a possible second click, plus dragging. A double click reports both. */
private fun Modifier.readerPointer(
    onClick: (Offset) -> Unit,
    onDoubleClick: (Offset) -> Unit,
    onDrag: (Offset) -> Unit = {},
): Modifier = pointerInput(Unit) {
    var lastTime = 0L
    var lastPos = Offset.Zero
    awaitEachGesture {
        val down = awaitFirstDown()
        if (!currentEvent.buttons.isPrimaryPressed) return@awaitEachGesture
        var moved = false
        while (true) {
            val change = awaitPointerEvent().changes.firstOrNull() ?: break
            if (!change.pressed) break
            if (!moved && (change.position - down.position).getDistance() > viewConfiguration.touchSlop) moved = true
            if (moved) onDrag(change.position - change.previousPosition)
        }
        if (!moved) {
            val now = System.currentTimeMillis()
            val double = now - lastTime < 350 && (down.position - lastPos).getDistance() < 24f
            onClick(down.position)
            if (double) onDoubleClick(down.position)
            lastTime = if (double) 0L else now
            lastPos = down.position
        }
    }
}

@Composable
fun ReaderScreen(vm: AppState, model: ReaderModel) {
    var overlay by remember { mutableStateOf(false) }
    var controls by remember { mutableStateOf<ReaderControls?>(null) }
    var typing by remember { mutableStateOf(false) }
    var goToPage by remember { mutableIntStateOf(0) }
    val mode = vm.store.readerMode

    DisposableEffect(model) {
        val keys: (KeyEvent) -> Boolean = keys@{ e ->
            val c = controls ?: return@keys false
            // While a page number is being typed, the keys belong to the text box.
            if (typing || e.isAltPressed) return@keys false
            val rtl = vm.store.readerMode == "rtl"
            // Plain key codes, so the same keys on the number pad work too.
            when (e.key.nativeKeyCode) {
                AwtKey.VK_RIGHT, AwtKey.VK_KP_RIGHT -> c.step(if (rtl) -1 else 1)
                AwtKey.VK_LEFT, AwtKey.VK_KP_LEFT -> c.step(if (rtl) 1 else -1)
                AwtKey.VK_DOWN, AwtKey.VK_KP_DOWN -> c.line(1)
                AwtKey.VK_UP, AwtKey.VK_KP_UP -> c.line(-1)
                AwtKey.VK_PAGE_DOWN, AwtKey.VK_ENTER -> c.screen(1)
                AwtKey.VK_PAGE_UP, AwtKey.VK_BACK_SPACE -> c.screen(-1)
                AwtKey.VK_SPACE -> c.screen(if (e.isShiftPressed) -1 else 1)
                AwtKey.VK_HOME -> model.jump(0)
                AwtKey.VK_END -> model.jump(model.count - 1)
                AwtKey.VK_EQUALS, AwtKey.VK_PLUS, AwtKey.VK_ADD -> c.zoom(1)
                AwtKey.VK_MINUS, AwtKey.VK_SUBTRACT -> c.zoom(-1)
                AwtKey.VK_0, AwtKey.VK_NUMPAD0 -> c.zoom(0)
                AwtKey.VK_G -> {
                    overlay = true
                    goToPage++
                }
                AwtKey.VK_M -> overlay = !overlay
                AwtKey.VK_F -> vm.fullscreen = !vm.fullscreen
                AwtKey.VK_ESCAPE -> return@keys c.escape()
                else -> return@keys false
            }
            true
        }
        vm.screenFirstKeys = keys
        onDispose { if (vm.screenFirstKeys === keys) vm.screenFirstKeys = null }
    }

    Box(Modifier.fillMaxSize().background(Color.Black).testTag("reader")) {
        if (model.count == 0) {
            MessageBox("There are no pages to read.", "Back") { vm.pop() }
        } else {
            androidx.compose.runtime.key(mode) {
                if (mode == "vertical") VerticalReader(vm, model, onClick = { overlay = !overlay }, onControls = { controls = it })
                else PagedReader(model, rtl = mode == "rtl", onClick = { overlay = !overlay }, onControls = { controls = it })
            }
        }
        if (overlay) ReaderOverlay(vm, model, mode, controls, goToPage, onTyping = { typing = it })
        else Text(
            "${model.current + 1} / ${model.count}",
            style = MaterialTheme.typography.labelMedium,
            color = Color.White,
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp).background(Scrim, MaterialTheme.shapes.small).padding(horizontal = 10.dp, vertical = 3.dp).testTag("page-indicator"),
        )
    }
}

/** The page that fills most of the view: the first one that is still at least half on screen. */
private fun currentPage(state: LazyListState): Int {
    val info = state.layoutInfo
    val items = info.visibleItemsInfo
    if (items.isEmpty()) return state.firstVisibleItemIndex
    if (!state.canScrollForward) return items.last().index
    return (items.firstOrNull { it.offset + it.size / 2 >= info.viewportStartOffset } ?: items.last()).index
}

@Composable
private fun VerticalReader(vm: AppState, model: ReaderModel, onClick: () -> Unit, onControls: (ReaderControls) -> Unit) {
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = model.current)
    val scope = rememberCoroutineScope()
    LaunchedEffect(listState) { snapshotFlow { currentPage(listState) }.collect { model.onPage(it) } }
    LaunchedEffect(listState) { model.jumps.collect { listState.scrollToItem(it) } }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        // Pages are kept at a comfortable reading width and can be made wider, up to the whole window.
        val comfortable = minOf(maxWidth, 980.dp)
        val maxZoom = maxWidth / comfortable
        val zoom = vm.store.readerWidth.coerceIn(0.3f, maxZoom)

        fun setZoom(target: Float) {
            val z = target.coerceIn(0.3f, maxZoom)
            if (abs(z - zoom) < 0.001f) return
            // Stay on the same spot of the same page while the pages change size.
            val index = listState.firstVisibleItemIndex
            val offset = listState.firstVisibleItemScrollOffset * (z / zoom)
            vm.store.readerWidth = z
            scope.launch { listState.scrollToItem(index, offset.roundToInt()) }
        }

        val controls = remember {
            object : ReaderControls {
                var zoomNow = zoom
                var change: (Float) -> Unit = {}
                override fun step(pages: Int) {
                    scope.launch { listState.scrollToItem((listState.firstVisibleItemIndex + pages).coerceIn(0, model.count - 1)) }
                }

                override fun screen(direction: Int) {
                    scope.launch { listState.animateScrollBy(direction * listState.layoutInfo.viewportSize.height * 0.9f) }
                }

                override fun line(direction: Int) {
                    scope.launch { listState.scrollBy(direction * 160f) }
                }

                override fun zoom(direction: Int) = change(if (direction == 0) 1f else zoomNow * 1.15f.pow(direction))
                override val zoomText: String get() = "${(zoomNow * 100).roundToInt()}%"
                override fun escape() = false
            }
        }
        controls.zoomNow = zoom
        controls.change = ::setZoom
        LaunchedEffect(controls) { onControls(controls) }
        val click by rememberUpdatedState(onClick)

        Box(
            Modifier
                .fillMaxSize()
                .onWheel { delta, _, ctrl, _ ->
                    if (ctrl && delta.y != 0f) {
                        controls.zoom(if (delta.y < 0) 1 else -1)
                        true
                    } else false
                }
                .readerPointer(
                    onClick = { click() },
                    // A double click switches between the comfortable width and the full window.
                    onDoubleClick = { controls.change(if (controls.zoomNow > 1.01f || maxZoom < 1.01f) 1f else maxZoom) },
                ),
        ) {
            LazyColumn(state = listState, modifier = Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                items(model.count, key = { it }) { i ->
                    PageImage(model, i, Modifier.width(comfortable * zoom).aspectRatio((model.ratios[i] ?: 0.7f).coerceIn(0.05f, 10f)), ContentScale.FillWidth)
                }
            }
            VerticalScrollbar(rememberScrollbarAdapter(listState), Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(3.dp), style = LocalScrollbarStyle.current)
        }
    }
}

@Composable
private fun PagedReader(model: ReaderModel, rtl: Boolean, onClick: () -> Unit, onControls: (ReaderControls) -> Unit) {
    val zoom = remember { ZoomState() }
    var lastTurn by remember { mutableStateOf(0L) }

    fun go(target: Int) {
        val t = target.coerceIn(0, model.count - 1)
        if (t != model.current) {
            zoom.reset()
            model.onPage(t)
        }
    }

    LaunchedEffect(model) {
        // Starts loading the pages after this one.
        model.onPage(model.current)
        model.jumps.collect { go(it) }
    }

    val controls = remember {
        object : ReaderControls {
            override fun step(pages: Int) = go(model.current + pages)
            override fun screen(direction: Int) = go(model.current + direction)
            override fun line(direction: Int) {
                if (zoom.zoomed) zoom.pan(Offset(0f, -direction * 140f)) else go(model.current + direction)
            }

            override fun zoom(direction: Int) {
                if (direction == 0) zoom.reset() else zoom.zoomTo(zoom.scale * 1.25f.pow(direction))
            }

            override val zoomText: String get() = "${(zoom.scale * 100).roundToInt()}%"
            override fun escape(): Boolean = zoom.zoomed.also { if (it) zoom.reset() }
        }
    }
    LaunchedEffect(controls) { onControls(controls) }
    val click by rememberUpdatedState(onClick)
    val rightToLeft by rememberUpdatedState(rtl)

    Box(
        Modifier
            .fillMaxSize()
            .onSizeChanged { zoom.size = it }
            .onWheel { delta, position, ctrl, shift ->
                when {
                    ctrl -> if (delta.y != 0f) zoom.zoomTo(zoom.scale * (if (delta.y < 0) 1.2f else 1 / 1.2f), position)
                    zoom.zoomed -> zoom.pan(if (shift) Offset(-delta.y * 70f, 0f) else Offset(-delta.x * 70f, -delta.y * 70f))
                    delta.y != 0f -> {
                        // One page per turn of the wheel, also when a touchpad sends a burst of small scrolls.
                        val now = System.currentTimeMillis()
                        if (now - lastTurn > 160) {
                            lastTurn = now
                            go(model.current + if (delta.y > 0) 1 else -1)
                        }
                    }
                }
                true
            }
            .readerPointer(
                onClick = { pos ->
                    val f = pos.x / zoom.size.width.coerceAtLeast(1)
                    val step = when {
                        zoom.zoomed -> 0
                        f > 0.72f -> if (rightToLeft) -1 else 1
                        f < 0.28f -> if (rightToLeft) 1 else -1
                        else -> 0
                    }
                    val target = (model.current + step).coerceIn(0, model.count - 1)
                    if (step == 0 || target == model.current) click() else go(target)
                },
                onDoubleClick = { pos ->
                    val f = pos.x / zoom.size.width.coerceAtLeast(1)
                    if (zoom.zoomed || f in 0.28f..0.72f) zoom.toggle(pos)
                },
                onDrag = { if (zoom.zoomed) zoom.pan(it) },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.fillMaxSize().graphicsLayer {
                scaleX = zoom.scale
                scaleY = zoom.scale
                translationX = zoom.offset.x
                translationY = zoom.offset.y
            },
        ) {
            androidx.compose.runtime.key(model.current) {
                PageImage(model, model.current, Modifier.fillMaxSize(), ContentScale.Fit)
            }
        }
    }
}

@Composable
private fun PageImage(model: ReaderModel, index: Int, modifier: Modifier, scale: ContentScale) {
    LaunchedEffect(index) { model.request(index) }
    DisposableEffect(index) {
        model.visible.add(index)
        onDispose { model.visible.remove(index) }
    }
    Box(modifier, contentAlignment = Alignment.Center) {
        when (val s = model.states[index]) {
            is PageState.Ready -> {
                var shown by remember(s) { mutableStateOf(false) }
                if (!shown) PagePlaceholder(index)
                AsyncImage(
                    model = remember(s) { model.imageRequest(s) },
                    contentDescription = "Page ${index + 1}",
                    imageLoader = LocalImages.current,
                    contentScale = scale,
                    filterQuality = FilterQuality.Medium,
                    modifier = Modifier.fillMaxSize(),
                    onState = { st ->
                        when (st) {
                            is AsyncImagePainter.State.Success -> {
                                shown = true
                                val image = st.result.image
                                if (image.width > 0 && image.height > 0) {
                                    val r = image.width.toFloat() / image.height
                                    val old = model.ratios[index]
                                    if (old == null || abs(old - r) / r > 0.03f) model.ratios[index] = r
                                }
                                model.shown.add(index)
                            }
                            is AsyncImagePainter.State.Error -> model.imageFailed(index, s.attempt, st.result.throwable)
                            else -> {}
                        }
                    },
                )
            }
            is PageState.Failed -> Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(24.dp)) {
                Text("Page ${index + 1}", color = Color.White, style = MaterialTheme.typography.titleSmall)
                Text(s.message, color = Color.LightGray, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 8.dp))
                Button(onClick = { model.retry(index) }, modifier = Modifier.hand().focusProperties { canFocus = false }) { Text("Try again") }
            }
            else -> PagePlaceholder(index)
        }
    }
}

@Composable
private fun PagePlaceholder(index: Int) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        CircularProgressIndicator(Modifier.size(30.dp), color = Color.Gray, strokeWidth = 3.dp)
        Text("${index + 1}", color = Color.Gray, style = MaterialTheme.typography.labelMedium)
    }
}

/**
 * The bars over the page: back, reading direction and zoom on top, the page slider at the bottom.
 * Nothing here takes the keyboard except the page number box, so the reading keys keep working after a click.
 */
@Composable
private fun ReaderOverlay(vm: AppState, model: ReaderModel, mode: String, controls: ReaderControls?, goToPage: Int, onTyping: (Boolean) -> Unit) {
    var dragging by remember { mutableStateOf<Float?>(null) }
    val noFocus = Modifier.focusProperties { canFocus = false }
    val focus = LocalFocusManager.current
    val pageBox = remember { FocusRequester() }
    DisposableEffect(Unit) { onDispose { onTyping(false) } }

    Box(Modifier.fillMaxSize()) {
        Row(
            Modifier.align(Alignment.TopCenter).fillMaxWidth().background(Scrim).pointerInput(Unit) {}.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            IconAction(Icons.AutoMirrored.Filled.ArrowBack, "Close the reader (Esc)", tint = Color.White, modifier = noFocus) { vm.pop() }
            Text(model.title, Modifier.weight(1f), color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
            modes.forEach { (id, label) ->
                FilterChip(selected = id == mode, onClick = { vm.store.readerMode = id }, label = { Text(label, maxLines = 1) }, modifier = noFocus.hand().testTag("mode-$id"))
            }
            Spacer(Modifier.width(4.dp))
            TextButton(onClick = { controls?.zoom(-1) }, modifier = noFocus.hand()) { Text("−", style = MaterialTheme.typography.titleLarge) }
            TextButton(onClick = { controls?.zoom(0) }, modifier = noFocus.hand()) { Text(controls?.zoomText ?: "100%", color = Color.White) }
            TextButton(onClick = { controls?.zoom(1) }, modifier = noFocus.hand()) { Text("+", style = MaterialTheme.typography.titleLarge) }
            TextButton(onClick = { vm.fullscreen = !vm.fullscreen }, modifier = noFocus.hand()) { Text(if (vm.fullscreen) "Leave full screen" else "Full screen") }
        }
        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Scrim).pointerInput(Unit) {}.padding(horizontal = 24.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            val shown = dragging?.roundToInt() ?: model.current
            if (model.count > 1) {
                Slider(
                    value = dragging ?: model.current.toFloat(),
                    onValueChange = { dragging = it },
                    onValueChangeFinished = {
                        dragging?.let { model.jump(it.roundToInt()) }
                        dragging = null
                    },
                    valueRange = 0f..(model.count - 1).toFloat(),
                    modifier = noFocus.testTag("page-slider"),
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Page", color = Color.White, style = MaterialTheme.typography.labelLarge)
                var text by remember(shown) { mutableStateOf("${shown + 1}") }
                fun go() {
                    text.toIntOrNull()?.let { model.jump(it - 1) }
                    focus.clearFocus()
                }
                OutlinedTextField(
                    value = text,
                    onValueChange = { v -> text = v.filter { it.isDigit() }.take(5) },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(textAlign = TextAlign.Center, color = Color.White),
                    modifier = Modifier.width(92.dp).focusRequester(pageBox).onFocusChanged { onTyping(it.isFocused) }.onEnter { go() }.testTag("page-box"),
                )
                Text("of ${model.count}", color = Color.White, style = MaterialTheme.typography.labelLarge)
                LaunchedEffect(goToPage) { if (goToPage > 0) runCatching { pageBox.requestFocus() } }
            }
            Text(
                "Arrow keys or Space: next and previous page  ·  + and −: zoom  ·  G: go to a page  ·  F: full screen  ·  Esc: close",
                color = Color.LightGray,
                style = MaterialTheme.typography.labelSmall,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
    }
}
