package app.yomu.ui

import android.app.Activity
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import coil.compose.AsyncImage
import coil.compose.AsyncImagePainter
import kotlinx.coroutines.launch
import kotlin.math.abs

private val modes = listOf(
    "vertical" to "Scroll down (continuous)",
    "ltr" to "Pages, left to right",
    "rtl" to "Pages, right to left (manga)",
)

@Composable
fun ReaderScreen(vm: AppViewModel, model: ReaderModel) {
    val view = LocalView.current
    val activity = LocalContext.current as? Activity
    DisposableEffect(Unit) {
        view.keepScreenOn = true
        val controller = activity?.window?.let { WindowCompat.getInsetsController(it, view) }
        controller?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller?.hide(WindowInsetsCompat.Type.systemBars())
        onDispose {
            view.keepScreenOn = false
            controller?.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    var overlay by remember { mutableStateOf(false) }
    val mode = vm.store.readerMode

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (model.count == 0) {
            MessageBox("There are no pages to read.", "Back") { vm.pop() }
        } else {
            key(mode) {
                if (mode == "vertical") VerticalReader(model) { overlay = !overlay }
                else PagedReader(model, rtl = mode == "rtl") { overlay = !overlay }
            }
        }
        if (overlay) ReaderOverlay(vm, model, mode)
        else Text(
            "${model.current + 1} / ${model.count}",
            style = MaterialTheme.typography.labelSmall,
            color = Color.White,
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 6.dp).background(Scrim, MaterialTheme.shapes.small).padding(horizontal = 8.dp, vertical = 2.dp),
        )
    }
}

@Composable
private fun VerticalReader(model: ReaderModel, onTap: () -> Unit) {
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = model.current)
    val zoom = remember { ZoomState() }
    LaunchedEffect(listState) { snapshotFlow { listState.firstVisibleItemIndex }.collect { model.onPage(it) } }
    LaunchedEffect(listState) { model.jumps.collect { listState.scrollToItem(it) } }
    Box(
        Modifier
            .fillMaxSize()
            .pointerInput(Unit) { detectTapGestures(onTap = { onTap() }, onDoubleTap = { zoom.toggle(it) }) }
            .zoomable(zoom, oneFingerPan = false, pass = PointerEventPass.Initial),
    ) {
        LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
            items(model.count, key = { it }) { i ->
                PageImage(model, i, Modifier.fillMaxWidth().aspectRatio((model.ratios[i] ?: 0.7f).coerceIn(0.05f, 10f)), ContentScale.FillWidth)
            }
        }
    }
}

@Composable
private fun PagedReader(model: ReaderModel, rtl: Boolean, onTap: () -> Unit) {
    val pagerState = rememberPagerState(initialPage = model.current) { model.count }
    val scope = rememberCoroutineScope()
    LaunchedEffect(pagerState) { snapshotFlow { pagerState.currentPage }.collect { model.onPage(it) } }
    LaunchedEffect(pagerState) { model.jumps.collect { pagerState.scrollToPage(it) } }
    HorizontalPager(state = pagerState, reverseLayout = rtl, beyondViewportPageCount = 1, modifier = Modifier.fillMaxSize()) { page ->
        val zoom = remember { ZoomState() }
        LaunchedEffect(pagerState.currentPage) { if (pagerState.currentPage != page) zoom.reset() }
        Box(
            Modifier
                .fillMaxSize()
                .pointerInput(rtl) {
                    detectTapGestures(
                        onTap = { pos ->
                            val f = pos.x / size.width
                            val step = when {
                                zoom.zoomed -> 0
                                f > 0.72f -> if (rtl) -1 else 1
                                f < 0.28f -> if (rtl) 1 else -1
                                else -> 0
                            }
                            val target = (page + step).coerceIn(0, model.count - 1)
                            if (step == 0 || target == page) onTap() else scope.launch { pagerState.animateScrollToPage(target) }
                        },
                        onDoubleTap = { zoom.toggle(it) },
                    )
                }
                .zoomable(zoom, oneFingerPan = true, pass = PointerEventPass.Main),
            contentAlignment = Alignment.Center,
        ) {
            PageImage(model, page, Modifier.fillMaxSize(), ContentScale.Fit)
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
                    contentScale = scale,
                    modifier = Modifier.fillMaxSize(),
                    onState = { st ->
                        when (st) {
                            is AsyncImagePainter.State.Success -> {
                                shown = true
                                val d = st.result.drawable
                                if (d.intrinsicWidth > 0 && d.intrinsicHeight > 0) {
                                    val r = d.intrinsicWidth.toFloat() / d.intrinsicHeight
                                    val old = model.ratios[index]
                                    if (old == null || abs(old - r) / r > 0.03f) model.ratios[index] = r
                                }
                            }
                            is AsyncImagePainter.State.Error -> model.imageFailed(index, s.attempt)
                            else -> {}
                        }
                    },
                )
            }
            is PageState.Failed -> Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(24.dp)) {
                Text("Page ${index + 1}", color = Color.White, style = MaterialTheme.typography.titleSmall)
                Text(s.message, color = Color.LightGray, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 8.dp))
                Button(onClick = { model.retry(index) }) { Text("Try again") }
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

@Composable
private fun ReaderOverlay(vm: AppViewModel, model: ReaderModel, mode: String) {
    var menu by remember { mutableStateOf(false) }
    var dragging by remember { mutableStateOf<Float?>(null) }
    Box(Modifier.fillMaxSize()) {
        Row(
            Modifier.align(Alignment.TopCenter).fillMaxWidth().background(Scrim).statusBarsPadding().padding(horizontal = 4.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = { vm.pop() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Close reader", tint = Color.White) }
            Text(model.title, Modifier.weight(1f), color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Default.Settings, "Reading direction", tint = Color.White) }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    modes.forEach { (id, label) ->
                        DropdownMenuItem(
                            text = { Text(label, color = if (id == mode) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface) },
                            onClick = { menu = false; vm.store.readerMode = id },
                        )
                    }
                }
            }
        }
        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Scrim).navigationBarsPadding().padding(horizontal = 16.dp, vertical = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            val shown = dragging?.toInt() ?: model.current
            Text("Page ${shown + 1} of ${model.count}", color = Color.White, style = MaterialTheme.typography.labelLarge)
            if (model.count > 1) {
                Slider(
                    value = dragging ?: model.current.toFloat(),
                    onValueChange = { dragging = it },
                    onValueChangeFinished = {
                        dragging?.let { model.jump(it.toInt()) }
                        dragging = null
                    },
                    valueRange = 0f..(model.count - 1).toFloat(),
                )
            }
        }
    }
}
