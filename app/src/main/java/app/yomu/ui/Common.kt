package app.yomu.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import app.yomu.data.Gallery
import app.yomu.data.Tag
import app.yomu.data.Thumb
import coil.compose.AsyncImage
import java.util.Locale
import kotlin.math.roundToInt

fun metaLine(g: Gallery): String = listOfNotNull(
    g.category.takeIf { it.isNotEmpty() },
    g.language.takeIf { it.isNotEmpty() }?.replaceFirstChar { it.uppercase() },
    if (g.pages > 0) "${g.pages} pages" else null,
    if (g.rating >= 0) "★ " + String.format(Locale.US, "%.1f", g.rating) else null,
    if (g.favorites >= 0) "♥ ${g.favorites}" else null,
).joinToString("  ·  ")

@Composable
fun Cover(url: String, ratio: Float, modifier: Modifier = Modifier) {
    AsyncImage(
        model = url.ifEmpty { null },
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = modifier
            .aspectRatio(ratio)
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant),
    )
}

@Composable
fun GalleryRow(g: Gallery, coverRatio: Float, onClick: () -> Unit, onLongClick: (() -> Unit)? = null, extra: String? = null) {
    Row(
        Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Cover(g.thumb, coverRatio, Modifier.width(if (coverRatio > 1f) 128.dp else 96.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(g.title, maxLines = 3, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
            val meta = metaLine(g)
            if (meta.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                Text(meta, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            val sub = listOf(g.posted, g.uploader).filter { it.isNotEmpty() }.joinToString("  ·  ")
            if (sub.isNotEmpty()) {
                Text(sub, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (g.tags.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    g.tags.filter { it.ns != "language" }.take(14).joinToString(", ") { it.name },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (extra != null) {
                Spacer(Modifier.height(4.dp))
                Text(extra, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.tertiary)
            }
        }
    }
}

@Composable
fun GalleryCard(g: Gallery, coverRatio: Float, onClick: () -> Unit, onLongClick: (() -> Unit)? = null) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(4.dp),
    ) {
        Cover(g.thumb, coverRatio, Modifier.fillMaxWidth())
        Spacer(Modifier.height(4.dp))
        Text(g.title, maxLines = 2, minLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
        val meta = listOfNotNull(
            g.language.takeIf { it.isNotEmpty() }?.take(2)?.uppercase(),
            if (g.pages > 0) "${g.pages}p" else null,
            if (g.rating >= 0) "★" + String.format(Locale.US, "%.1f", g.rating) else null,
            if (g.favorites >= 0) "♥${g.favorites}" else null,
            g.category.takeIf { it.isNotEmpty() && g.pages == 0 },
        ).joinToString(" · ")
        if (meta.isNotEmpty()) {
            Text(meta, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** A small rounded label for a tag. [mode] 1 marks it as wanted, -1 as excluded. */
@Composable
fun TagPill(tag: Tag, mode: Int = 0, showNamespace: Boolean = false, onClick: () -> Unit, onLongClick: (() -> Unit)? = null) {
    val colors = MaterialTheme.colorScheme
    val bg = when {
        mode > 0 -> colors.primaryContainer
        mode < 0 -> colors.errorContainer
        else -> colors.surfaceVariant
    }
    val fg = when {
        mode > 0 -> colors.onPrimaryContainer
        mode < 0 -> colors.onErrorContainer
        else -> colors.onSurfaceVariant
    }
    Surface(color = bg, contentColor = fg, shape = RoundedCornerShape(50)) {
        Text(
            (if (mode < 0) "− " else "") + (if (showNamespace) tag.label else tag.name),
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier
                .combinedClickable(onClick = onClick, onLongClick = onLongClick)
                .padding(horizontal = 12.dp, vertical = 7.dp),
        )
    }
}

/** Shows a page thumbnail, cutting it out of its sprite sheet when the site serves thumbnails that way. */
@Composable
fun ThumbImage(thumb: Thumb?, modifier: Modifier = Modifier) {
    val bg = MaterialTheme.colorScheme.surfaceVariant
    if (thumb == null) {
        Box(modifier.background(bg))
    } else if (!thumb.isSprite) {
        AsyncImage(model = thumb.url, contentDescription = null, contentScale = ContentScale.Crop, modifier = modifier.background(bg))
    } else {
        Box(modifier.background(bg).clipToBounds()) {
            AsyncImage(
                model = thumb.url,
                contentDescription = null,
                contentScale = ContentScale.FillBounds,
                modifier = Modifier.layout { measurable, constraints ->
                    val boxW = constraints.maxWidth
                    val boxH = constraints.maxHeight
                    val scale = boxW.toFloat() / thumb.w
                    val placeable = measurable.measure(
                        Constraints.fixed((thumb.sheetW * scale).roundToInt().coerceAtLeast(1), (thumb.sheetH * scale).roundToInt().coerceAtLeast(1)),
                    )
                    layout(boxW, boxH) { placeable.place(-(thumb.x * scale).roundToInt(), 0) }
                },
            )
        }
    }
}

@Composable
fun MessageBox(text: String, button: String? = null, onClick: () -> Unit = {}) {
    Column(Modifier.fillMaxSize().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = androidx.compose.foundation.layout.Arrangement.Center) {
        Text(text, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (button != null) {
            Spacer(Modifier.height(16.dp))
            Button(onClick = onClick) { Text(button) }
        }
    }
}

class ZoomState {
    var scale by mutableFloatStateOf(1f)
    var offset by mutableStateOf(Offset.Zero)
    var size = IntSize.Zero

    val zoomed: Boolean get() = scale > 1.01f

    fun reset() {
        scale = 1f
        offset = Offset.Zero
    }

    fun clamp() {
        val mx = (scale - 1f) * size.width / 2f
        val my = (scale - 1f) * size.height / 2f
        offset = Offset(offset.x.coerceIn(-mx, mx), offset.y.coerceIn(-my, my))
    }

    /** Double tap: zoom in on the tapped point, or back out. */
    fun toggle(pos: Offset) {
        if (zoomed) reset() else {
            scale = 2.5f
            offset = (Offset(size.width / 2f, size.height / 2f) - pos) * (scale - 1f)
            clamp()
        }
    }

    fun transform(centroid: Offset, pan: Offset, zoom: Float) {
        val newScale = (scale * zoom).coerceIn(1f, 5f)
        val z = newScale / scale
        val c = centroid - Offset(size.width / 2f, size.height / 2f)
        // Keep the point under the fingers where it is while the scale changes.
        offset = offset * z + c * (1f - z) + pan
        scale = newScale
        clamp()
    }
}

/**
 * Pinch to zoom, drag to move around while zoomed. Single-finger drags at normal size are left alone so the
 * list or pager underneath keeps scrolling. With [oneFingerPan] false only sideways movement is taken from a
 * one-finger drag, which lets a vertical list keep scrolling while zoomed in.
 */
fun Modifier.zoomable(state: ZoomState, oneFingerPan: Boolean, pass: PointerEventPass): Modifier = this
    .onSizeChanged { state.size = it }
    .pointerInput(state, oneFingerPan) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = pass)
            do {
                val event = awaitPointerEvent(pass)
                val pressed = event.changes.count { it.pressed }
                if (pressed >= 2) {
                    state.transform(event.calculateCentroid(useCurrent = true), event.calculatePan(), event.calculateZoom())
                    event.changes.forEach { if (it.positionChanged()) it.consume() }
                } else if (pressed == 1 && state.zoomed) {
                    val pan = event.calculatePan()
                    val before = state.offset
                    state.offset = if (oneFingerPan) before + pan else Offset(before.x + pan.x, before.y)
                    state.clamp()
                    if (oneFingerPan && state.offset != before) event.changes.forEach { if (it.positionChanged()) it.consume() }
                }
            } while (event.changes.any { it.pressed })
        }
    }
    .graphicsLayer {
        scaleX = state.scale
        scaleY = state.scale
        translationX = state.offset.x
        translationY = state.offset.y
    }

val Scrim = Color(0xCC000000)
