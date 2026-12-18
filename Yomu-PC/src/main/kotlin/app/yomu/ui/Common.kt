package app.yomu.ui

import androidx.compose.foundation.ScrollbarStyle
import androidx.compose.foundation.TooltipArea
import androidx.compose.foundation.TooltipPlacement
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material.icons.materialIcon
import androidx.compose.material.icons.materialPath
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.isBackPressed
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.isShiftPressed
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.yomu.data.Gallery
import app.yomu.data.Tag
import app.yomu.data.Thumb
import coil3.ImageLoader
import coil3.compose.AsyncImage
import java.util.Locale
import kotlin.math.roundToInt

/** The picture loader every image on screen goes through. */
val LocalImages = staticCompositionLocalOf<ImageLoader> { error("No image loader") }

val Scrim = Color(0xCC000000)

val YomuScrollbar = ScrollbarStyle(
    minimalHeight = 48.dp,
    thickness = 10.dp,
    shape = RoundedCornerShape(5.dp),
    hoverDurationMillis = 200,
    unhoverColor = Color.White.copy(alpha = 0.18f),
    hoverColor = Color.White.copy(alpha = 0.45f),
)

fun metaLine(g: Gallery): String = listOfNotNull(
    g.category.takeIf { it.isNotEmpty() },
    g.language.takeIf { it.isNotEmpty() }?.replaceFirstChar { it.uppercase() },
    if (g.pages > 0) "${g.pages} pages" else null,
    if (g.rating >= 0) "★ " + String.format(Locale.US, "%.1f", g.rating) else null,
    if (g.favorites >= 0) "♥ ${g.favorites}" else null,
).joinToString("  ·  ")

/** Shows the hand cursor over things that can be clicked. */
fun Modifier.hand(): Modifier = pointerHoverIcon(PointerIcon.Hand)

/** Runs [action] on a right click. */
fun Modifier.onRightClick(action: () -> Unit): Modifier = composed {
    val current by rememberUpdatedState(action)
    pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) {
                val e = awaitPointerEvent()
                if (e.type == PointerEventType.Press && e.buttons.isSecondaryPressed) {
                    e.changes.forEach { it.consume() }
                    current()
                }
            }
        }
    }
}

/** Runs [action] when the "back" side button of the mouse is pressed anywhere inside. */
fun Modifier.onMouseBack(action: () -> Unit): Modifier = composed {
    val current by rememberUpdatedState(action)
    pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) {
                val e = awaitPointerEvent(PointerEventPass.Initial)
                if (e.type == PointerEventType.Press && e.buttons.isBackPressed) {
                    e.changes.forEach { it.consume() }
                    current()
                }
            }
        }
    }
}

/**
 * Sees the mouse wheel before anything inside does. [handler] gets the scroll amount and whether Ctrl and
 * Shift are held, and returns true to keep the event for itself.
 */
fun Modifier.onWheel(handler: (delta: Offset, position: Offset, ctrl: Boolean, shift: Boolean) -> Boolean): Modifier = composed {
    val current by rememberUpdatedState(handler)
    pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) {
                val e = awaitPointerEvent(PointerEventPass.Initial)
                if (e.type == PointerEventType.Scroll) {
                    val change = e.changes.firstOrNull() ?: continue
                    if (current(change.scrollDelta, change.position, e.keyboardModifiers.isCtrlPressed, e.keyboardModifiers.isShiftPressed)) {
                        e.changes.forEach { it.consume() }
                    }
                }
            }
        }
    }
}

@Composable
fun Cover(url: String, ratio: Float, modifier: Modifier = Modifier) {
    AsyncImage(
        model = url.ifEmpty { null },
        contentDescription = null,
        imageLoader = LocalImages.current,
        contentScale = ContentScale.Crop,
        modifier = modifier
            .aspectRatio(ratio)
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .testTag("cover"),
    )
}

/** A gallery as a row: cover on the left, details on the right. [trailing] sits at the far right. */
@Composable
fun GalleryRow(
    g: Gallery,
    coverRatio: Float,
    onClick: () -> Unit,
    onRightClick: (() -> Unit)? = null,
    extra: String? = null,
    trailing: @Composable (() -> Unit)? = null,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(4.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .then(if (onRightClick != null) Modifier.onRightClick(onRightClick) else Modifier)
            .hand()
            .padding(8.dp)
            .testTag("gallery"),
    ) {
        Cover(g.thumb, coverRatio, Modifier.width(if (coverRatio > 1f) 150.dp else 104.dp))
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
        if (trailing != null) trailing()
    }
}

/** A gallery as a card: cover on top, title under it. */
@Composable
fun GalleryCard(g: Gallery, coverRatio: Float, onClick: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(2.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .hand()
            .padding(6.dp)
            .testTag("gallery"),
    ) {
        Cover(g.thumb, coverRatio, Modifier.fillMaxWidth())
        Spacer(Modifier.height(6.dp))
        Text(g.title, maxLines = 2, minLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
        val meta = listOfNotNull(
            g.language.takeIf { it.isNotEmpty() }?.take(2)?.uppercase(),
            if (g.pages > 0) "${g.pages}p" else null,
            if (g.rating >= 0) "★" + String.format(Locale.US, "%.1f", g.rating) else null,
            if (g.favorites >= 0) "♥${g.favorites}" else null,
            g.category.takeIf { it.isNotEmpty() && g.pages == 0 },
        ).joinToString(" · ")
        Text(meta, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** A small rounded label for a tag. [mode] 1 marks it as wanted, -1 as excluded. */
@Composable
fun TagPill(tag: Tag, mode: Int = 0, showNamespace: Boolean = false, onClick: () -> Unit, onRightClick: (() -> Unit)? = null) {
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
            maxLines = 1,
            modifier = Modifier
                .clickable(onClick = onClick)
                .then(if (onRightClick != null) Modifier.onRightClick(onRightClick) else Modifier)
                .hand()
                .padding(horizontal = 12.dp, vertical = 6.dp)
                .testTag("tag"),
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
        AsyncImage(model = thumb.url, contentDescription = null, imageLoader = LocalImages.current, contentScale = ContentScale.Crop, modifier = modifier.background(bg))
    } else {
        Box(modifier.background(bg).clipToBounds()) {
            AsyncImage(
                model = thumb.url,
                contentDescription = null,
                imageLoader = LocalImages.current,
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
    Column(Modifier.fillMaxSize().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Text(text, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (button != null) {
            Spacer(Modifier.height(16.dp))
            Button(onClick = onClick, modifier = Modifier.hand()) { Text(button) }
        }
    }
}

/** Four corners pointing out: go to full screen. Drawn here because the small icon set has none. */
val FullscreenIcon: ImageVector by lazy {
    materialIcon("Yomu.Fullscreen") {
        materialPath {
            moveTo(7f, 14f); horizontalLineTo(5f); verticalLineToRelative(5f); horizontalLineToRelative(5f); verticalLineToRelative(-2f); horizontalLineTo(7f); close()
            moveTo(5f, 10f); horizontalLineToRelative(2f); verticalLineTo(7f); horizontalLineToRelative(3f); verticalLineTo(5f); horizontalLineTo(5f); close()
            moveTo(17f, 17f); horizontalLineToRelative(-3f); verticalLineToRelative(2f); horizontalLineToRelative(5f); verticalLineToRelative(-5f); horizontalLineToRelative(-2f); close()
            moveTo(14f, 5f); verticalLineToRelative(2f); horizontalLineToRelative(3f); verticalLineToRelative(3f); horizontalLineToRelative(2f); verticalLineTo(5f); close()
        }
    }
}

/** Four corners pointing in: leave full screen. */
val FullscreenExitIcon: ImageVector by lazy {
    materialIcon("Yomu.FullscreenExit") {
        materialPath {
            moveTo(5f, 16f); horizontalLineToRelative(3f); verticalLineToRelative(3f); horizontalLineToRelative(2f); verticalLineToRelative(-5f); horizontalLineTo(5f); close()
            moveTo(8f, 8f); horizontalLineTo(5f); verticalLineToRelative(2f); horizontalLineToRelative(5f); verticalLineTo(5f); horizontalLineTo(8f); close()
            moveTo(14f, 19f); horizontalLineToRelative(2f); verticalLineToRelative(-3f); horizontalLineToRelative(3f); verticalLineToRelative(-2f); horizontalLineToRelative(-5f); close()
            moveTo(16f, 8f); verticalLineTo(5f); horizontalLineToRelative(-2f); verticalLineToRelative(5f); horizontalLineToRelative(5f); verticalLineTo(8f); close()
        }
    }
}

/** The full screen button used in the top bars. */
@Composable
fun FullscreenAction(vm: AppState, tint: Color = Color.Unspecified, modifier: Modifier = Modifier) {
    IconAction(
        if (vm.fullscreen) FullscreenExitIcon else FullscreenIcon,
        if (vm.fullscreen) "Leave full screen (F11)" else "Full screen (F11)",
        tint = tint,
        modifier = modifier.testTag("fullscreen"),
    ) { vm.toggleFullscreen() }
}

/** An icon button that says what it does when the mouse rests on it. */
@Composable
fun IconAction(icon: ImageVector, label: String, tint: Color = Color.Unspecified, modifier: Modifier = Modifier, onClick: () -> Unit) {
    TooltipArea(
        tooltip = {
            Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = RoundedCornerShape(6.dp), shadowElevation = 4.dp) {
                Text(label, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp))
            }
        },
        delayMillis = 500,
        tooltipPlacement = TooltipPlacement.CursorPoint(offset = DpOffset(0.dp, 18.dp)),
    ) {
        IconButton(onClick = onClick, modifier = modifier.hand()) {
            if (tint == Color.Unspecified) Icon(icon, label) else Icon(icon, label, tint = tint)
        }
    }
}

/** A panel in the middle of the window, over a dimmed background. Esc or a click outside closes it. */
@Composable
fun Modal(onDismiss: () -> Unit, width: Dp = 620.dp, content: @Composable () -> Unit) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
            tonalElevation = 2.dp,
            shadowElevation = 12.dp,
            modifier = Modifier.padding(24.dp).widthIn(max = width).fillMaxWidth().heightIn(max = 760.dp),
        ) { content() }
    }
}

/** How far a page is zoomed in and moved around in page mode. */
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

    fun pan(by: Offset) {
        offset += by
        clamp()
    }

    /** Double click: zoom in on the clicked point, or back out. */
    fun toggle(pos: Offset) {
        if (zoomed) reset() else zoomTo(2.5f, pos)
    }

    /** Changes the scale while keeping the point at [pos] where it is. */
    fun zoomTo(newScale: Float, pos: Offset = Offset(size.width / 2f, size.height / 2f)) {
        val target = newScale.coerceIn(1f, 6f)
        val z = target / scale
        val c = pos - Offset(size.width / 2f, size.height / 2f)
        offset = offset * z + c * (1f - z)
        scale = target
        if (!zoomed) reset() else clamp()
    }
}
