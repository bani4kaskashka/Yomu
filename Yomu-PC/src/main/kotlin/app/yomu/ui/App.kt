package app.yomu.ui

import androidx.compose.foundation.LocalScrollbarStyle
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

private val YomuColors = darkColorScheme(
    primary = Color(0xFFFFB4A2),
    onPrimary = Color(0xFF561F12),
    primaryContainer = Color(0xFF733426),
    onPrimaryContainer = Color(0xFFFFDAD2),
    secondary = Color(0xFFE7BDB4),
    onSecondary = Color(0xFF442A24),
    secondaryContainer = Color(0xFF5D3F39),
    onSecondaryContainer = Color(0xFFFFDAD2),
    tertiary = Color(0xFFD8C58D),
    background = Color(0xFF141110),
    surface = Color(0xFF141110),
    surfaceVariant = Color(0xFF2B2422),
    onSurfaceVariant = Color(0xFFC9BDB9),
    surfaceContainer = Color(0xFF1F1A19),
    surfaceContainerLow = Color(0xFF1B1716),
    surfaceContainerHigh = Color(0xFF2A2423),
)

/** The whole app inside the window. [onLeave] closes the program. */
@Composable
fun App(vm: AppState, onLeave: () -> Unit) {
    MaterialTheme(colorScheme = YomuColors) {
        CompositionLocalProvider(LocalImages provides vm.imageLoader, LocalScrollbarStyle provides YomuScrollbar) {
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                if (!vm.store.ageConfirmed) AgeGate(onConfirm = { vm.store.ageConfirmed = true }, onLeave = onLeave)
                else Screens(vm)
            }
        }
    }
}

@Composable
private fun Screens(vm: AppState) {
    LaunchedEffect(Unit) { vm.start() }
    val top = vm.stack.lastOrNull()
    Box(Modifier.fillMaxSize().onMouseBack { vm.back() }) {
        if (top is Entry.Reader) {
            key(top.key) { ReaderScreen(vm, top.model) }
        } else Row(Modifier.fillMaxSize()) {
            NavigationRail(containerColor = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxHeight()) {
                Spacer(Modifier.height(8.dp))
                val onHome = top == null
                NavigationRailItem(
                    selected = vm.tab == 0, onClick = { if (onHome) vm.tab = 0 else vm.goHome(0) },
                    icon = { Icon(Icons.Default.Home, null) }, label = { Text("Browse") }, modifier = Modifier.hand().testTag("nav-browse"),
                )
                NavigationRailItem(
                    selected = vm.tab == 1, onClick = { if (onHome) vm.tab = 1 else vm.goHome(1) },
                    icon = { Icon(Icons.Default.Favorite, null) }, label = { Text("Library") }, modifier = Modifier.hand().testTag("nav-library"),
                )
                NavigationRailItem(
                    selected = vm.tab == 2, onClick = { if (onHome) vm.tab = 2 else vm.goHome(2) },
                    icon = { Icon(Icons.Default.Settings, null) }, label = { Text("Settings") }, modifier = Modifier.hand().testTag("nav-settings"),
                )
                // Full screen sits on its own at the bottom of the bar. F11 and Alt+Enter do the same.
                Spacer(Modifier.weight(1f))
                NavigationRailItem(
                    selected = vm.fullscreen, onClick = { vm.toggleFullscreen() },
                    icon = { Icon(if (vm.fullscreen) FullscreenExitIcon else FullscreenIcon, null) },
                    label = { Text("Full screen", maxLines = 1) }, modifier = Modifier.hand().testTag("nav-fullscreen"),
                )
                Spacer(Modifier.height(8.dp))
            }
            Box(Modifier.weight(1f).fillMaxHeight()) {
                key(top?.key ?: "home-${vm.tab}") {
                    when (top) {
                        null -> when (vm.tab) {
                            0 -> BrowseScreen(vm, vm.home, onBack = null)
                            1 -> LibraryScreen(vm)
                            else -> SettingsScreen(vm)
                        }
                        is Entry.Browse -> BrowseScreen(vm, top.model, onBack = { vm.pop() })
                        is Entry.Detail -> DetailScreen(vm, top.model)
                        is Entry.Reader -> {}
                    }
                }
            }
        }
    }
}

@Composable
private fun AgeGate(onConfirm: () -> Unit, onLeave: () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 460.dp).padding(32.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            Text("Adults only", style = MaterialTheme.typography.headlineMedium)
            Spacer(Modifier.height(12.dp))
            Text(
                "Yomu shows explicit content from third-party sites. Continue only if you are 18 or older and this content is legal where you live.",
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(28.dp))
            Button(onClick = onConfirm, modifier = Modifier.fillMaxWidth().hand().testTag("age-confirm")) { Text("I am 18 or older") }
            TextButton(onClick = onLeave, modifier = Modifier.hand()) { Text("Leave") }
        }
    }
}
