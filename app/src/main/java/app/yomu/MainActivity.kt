package app.yomu

import android.app.Activity
import android.graphics.Color as AndroidColor
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import app.yomu.ui.AppViewModel
import app.yomu.ui.BrowseScreen
import app.yomu.ui.DetailScreen
import app.yomu.ui.Entry
import app.yomu.ui.LibraryScreen
import app.yomu.ui.ReaderScreen
import app.yomu.ui.SettingsScreen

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

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
        )
        setContent {
            MaterialTheme(colorScheme = YomuColors) { AppRoot() }
        }
    }
}

@Composable
private fun AppRoot(vm: AppViewModel = viewModel()) {
    val activity = LocalContext.current as? Activity
    val secure = vm.store.secure
    LaunchedEffect(secure) {
        activity?.window?.let {
            if (secure) it.addFlags(WindowManager.LayoutParams.FLAG_SECURE) else it.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        if (!vm.store.ageConfirmed) {
            AgeGate(onConfirm = { vm.store.ageConfirmed = true }, onLeave = { activity?.finish() })
        } else {
            Screens(vm)
        }
    }
}

@Composable
private fun Screens(vm: AppViewModel) {
    LaunchedEffect(Unit) { vm.start() }
    // Sync runs only while the app is on screen.
    LifecycleStartEffect(Unit) {
        vm.sync.foreground(true)
        onStopOrDispose { vm.sync.foreground(false) }
    }
    val top = vm.stack.lastOrNull()
    BackHandler(enabled = top != null || vm.tab != 0) {
        if (top != null) vm.pop() else vm.tab = 0
    }
    key(top?.key ?: "home") {
        when (top) {
            null -> Home(vm)
            is Entry.Browse -> BrowseScreen(vm, top.model, onBack = { vm.pop() }, modifier = Modifier.systemBarsPadding())
            is Entry.Detail -> DetailScreen(vm, top.model)
            is Entry.Reader -> ReaderScreen(vm, top.model)
        }
    }
}

@Composable
private fun Home(vm: AppViewModel) {
    Scaffold(
        bottomBar = {
            NavigationBar {
                NavigationBarItem(selected = vm.tab == 0, onClick = { vm.tab = 0 }, icon = { Icon(Icons.Default.Home, null) }, label = { Text("Browse") })
                NavigationBarItem(selected = vm.tab == 1, onClick = { vm.tab = 1 }, icon = { Icon(Icons.Default.Favorite, null) }, label = { Text("Library") })
                NavigationBarItem(selected = vm.tab == 2, onClick = { vm.tab = 2 }, icon = { Icon(Icons.Default.Settings, null) }, label = { Text("Settings") })
            }
        },
    ) { padding ->
        when (vm.tab) {
            0 -> BrowseScreen(vm, vm.home, onBack = null, modifier = Modifier.padding(padding))
            1 -> LibraryScreen(vm, Modifier.padding(padding))
            else -> SettingsScreen(vm, Modifier.padding(padding))
        }
    }
}

@Composable
private fun AgeGate(onConfirm: () -> Unit, onLeave: () -> Unit) {
    Column(
        Modifier.fillMaxSize().systemBarsPadding().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("Adults only", style = MaterialTheme.typography.headlineMedium)
        Spacer(Modifier.height(12.dp))
        Text(
            "Yomu shows explicit content from third-party sites. Continue only if you are 18 or older and this content is legal where you live.",
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(28.dp))
        Button(onClick = onConfirm, modifier = Modifier.fillMaxWidth()) { Text("I am 18 or older") }
        TextButton(onClick = onLeave) { Text("Leave") }
    }
}
