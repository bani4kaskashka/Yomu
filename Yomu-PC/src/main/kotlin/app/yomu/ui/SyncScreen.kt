package app.yomu.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.yomu.data.SyncStatus
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val onWindows = System.getProperty("os.name").orEmpty().startsWith("Windows")

/** The Sync block on the Settings screen: which devices this one syncs with, and the two ways to connect another. */
@Composable
fun SyncSetting(vm: AppState) {
    val status by vm.sync.status.collectAsState()
    val scope = rememberCoroutineScope()
    var showCode by remember { mutableStateOf(false) }
    var enterCode by remember { mutableStateOf(false) }
    var confirmStop by remember { mutableStateOf(false) }
    var working by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    val gap = Arrangement.spacedBy(8.dp)
    val small = MaterialTheme.typography.bodySmall
    val soft = MaterialTheme.colorScheme.onSurfaceVariant

    // A problem is shown where the person is looking: in the dialog when one is open, otherwise here.
    fun join(text: String, inDialog: Boolean = false, done: (String?) -> Unit = {}) {
        working = true
        scope.launch {
            val problem = vm.sync.join(text)
            working = false
            message = if (problem == null) connectedMessage(vm.sync.status.value) else if (inDialog) "" else problem
            done(problem)
        }
    }

    SettingTitle("Sync")
    Text(
        "Keeps favourites, history, saved tags and blocked tags the same on your devices. It works over your own Wi-Fi while Yomu is open on both. " +
            "No account, and nothing leaves your network.",
        style = small, color = soft,
    )
    if (onWindows) {
        Text(
            "The first time, Windows asks if Yomu may use the network. Choose Allow, so your other devices can reach this computer.",
            style = small, color = soft, modifier = Modifier.padding(top = 2.dp),
        )
    }
    if (status.paired) {
        Spacer(Modifier.height(10.dp))
        if (status.peers.isEmpty()) Text("No other device has joined yet.")
        status.peers.forEach { p -> Text("${p.name}, synced ${ago(p.lastSync)}") }
        if (!status.findable) {
            Text("Other devices cannot find this one right now, but it can still find them.", style = small, color = soft)
        }
        Spacer(Modifier.height(6.dp))
        FlowRow(horizontalArrangement = gap) {
            OutlinedButton(enabled = !working, onClick = {
                working = true
                scope.launch {
                    val n = vm.sync.syncNow()
                    working = false
                    message = if (n == 0) "No other device answered. Yomu must be open on it, on the same Wi-Fi."
                    else "Synced with $n ${if (n == 1) "device" else "devices"}."
                }
            }, modifier = Modifier.hand().testTag("sync-now")) { Text("Sync now") }
            OutlinedButton(onClick = { confirmStop = true }, modifier = Modifier.hand().testTag("sync-stop")) { Text("Stop syncing") }
        }
    }
    Text(
        if (status.paired) "Connect another device" else "Connect a device",
        style = MaterialTheme.typography.labelLarge, color = soft, modifier = Modifier.padding(top = 10.dp, bottom = 4.dp),
    )
    FlowRow(horizontalArrangement = gap) {
        OutlinedButton(onClick = { message = ""; showCode = true }, modifier = Modifier.hand().testTag("sync-show-code")) { Text("Show a code") }
        OutlinedButton(enabled = !working, onClick = { message = ""; enterCode = true }, modifier = Modifier.hand().testTag("sync-enter-code")) { Text("Enter a code") }
    }
    if (working) Text("Working...", style = small, color = soft, modifier = Modifier.padding(top = 4.dp))
    if (message.isNotEmpty()) Text(message, style = small, modifier = Modifier.padding(top = 4.dp).testTag("sync-message"))

    if (showCode) {
        ShowCodeDialog(vm, status) { joined ->
            showCode = false
            if (joined != null) message = "Now syncing with $joined."
        }
    }
    if (enterCode) {
        EnterCodeDialog(working, onDismiss = { enterCode = false }) { text, fail ->
            join(text, inDialog = true) { problem -> if (problem == null) enterCode = false else fail(problem) }
        }
    }
    if (confirmStop) {
        AlertDialog(
            onDismissRequest = { confirmStop = false },
            title = { Text("Stop syncing on this device?") },
            text = { Text("Everything saved on this device stays as it is. Your other devices keep syncing with each other. To sync this one again, connect it with a code.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmStop = false
                    vm.sync.leave()
                    message = "This device no longer syncs."
                }, modifier = Modifier.hand().testTag("sync-stop-confirm")) { Text("Stop syncing") }
            },
            dismissButton = { TextButton(onClick = { confirmStop = false }, modifier = Modifier.hand()) { Text("Cancel") } },
        )
    }
}

private fun connectedMessage(status: SyncStatus): String {
    val name = status.peers.firstOrNull()?.name
    return if (name != null) "Now syncing with $name." else "Connected."
}

private fun ago(time: Long): String {
    val seconds = (System.currentTimeMillis() - time) / 1000
    return when {
        time <= 0 -> "not yet"
        seconds < 60 -> "just now"
        seconds < 3600 -> "${seconds / 60} min ago"
        seconds < 86_400 -> "${seconds / 3600} h ago"
        else -> "${seconds / 86_400} days ago"
    }
}

/** A code as people read it: two groups of four. */
private fun spaced(code: String): String = if (code.length == 8) code.substring(0, 4) + "-" + code.substring(4) else code

@Composable
private fun ShowCodeDialog(vm: AppState, status: SyncStatus, onClose: (joined: String?) -> Unit) {
    // How many devices had joined when the dialog opened, to notice the one that joins while it is up.
    val before = remember { status.joins }
    var attempt by remember { mutableIntStateOf(0) }
    var ready by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }

    LaunchedEffect(attempt) {
        ready = false
        failed = false
        if (vm.sync.openPairing() == null) failed = true
        delay(400)
        ready = true
    }
    DisposableEffect(Unit) { onDispose { vm.sync.closePairing() } }

    val joined = status.joins > before
    LaunchedEffect(joined) { if (joined) onClose(status.joinedName) }
    val offer = status.offer
    val over = ready && !failed && offer == null && !joined

    AlertDialog(
        onDismissRequest = { onClose(null) },
        title = { Text("Connect a device") },
        text = {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                when {
                    failed -> Text("Could not open the network on this device. Check that it is connected to your network and try again.", textAlign = TextAlign.Center)
                    over -> {
                        Text("This code is no longer valid.", textAlign = TextAlign.Center)
                        Spacer(Modifier.height(8.dp))
                        OutlinedButton(onClick = { attempt++ }, modifier = Modifier.hand()) { Text("Show a new code") }
                    }
                    offer == null -> CircularProgressIndicator()
                    else -> {
                        QrCode(offer.qr, Modifier.size(210.dp).testTag("sync-qr"))
                        Spacer(Modifier.height(14.dp))
                        Text(spaced(offer.code), fontFamily = FontFamily.Monospace, fontSize = 30.sp, letterSpacing = 2.sp)
                        Spacer(Modifier.height(12.dp))
                        Text(
                            "On the other device open Settings, go to Sync, then scan this picture or enter the code. Keep this open until it connects.",
                            style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onClose(null) }, modifier = Modifier.hand().testTag("sync-code-close")) { Text("Close") } },
    )
}

@Composable
private fun QrCode(text: String, modifier: Modifier = Modifier) {
    val matrix = remember(text) { QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.MARGIN to 2)) }
    // Always dark on white, whatever the app's colours: scanners expect that.
    Canvas(modifier.background(Color.White)) {
        val cell = size.minDimension / matrix.width
        for (y in 0 until matrix.height) {
            for (x in 0 until matrix.width) {
                if (matrix.get(x, y)) drawRect(Color.Black, Offset(x * cell, y * cell), Size(cell + 0.5f, cell + 0.5f))
            }
        }
    }
}

@Composable
private fun EnterCodeDialog(working: Boolean, onDismiss: () -> Unit, onConnect: (text: String, fail: (String) -> Unit) -> Unit) {
    var text by remember { mutableStateOf("") }
    var problem by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    fun go() {
        if (working || text.isBlank()) return
        problem = ""
        onConnect(text) { problem = it }
    }
    // The box takes the keyboard as soon as the dialog is up, so the code can be typed straight away.
    LaunchedEffect(Unit) {
        repeat(10) {
            delay(50)
            if (runCatching { focus.requestFocus() }.isSuccess) return@LaunchedEffect
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Enter a code") },
        text = {
            Column {
                Text("On the other device open Settings, go to Sync and choose Show a code. Type the code it shows here.", style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it.uppercase().take(12) },
                    modifier = Modifier.fillMaxWidth().focusRequester(focus).testTag("sync-code-field").onPreviewKeyEvent { e ->
                        // Enter connects. Alt+Enter is left alone, it switches full screen.
                        val enter = (e.key == Key.Enter || e.key == Key.NumPadEnter) && !e.isAltPressed
                        if (enter && e.type == KeyEventType.KeyDown) go()
                        enter
                    },
                    singleLine = true,
                    placeholder = { Text("ABCD-EFGH") },
                    textStyle = MaterialTheme.typography.titleLarge.copy(fontFamily = FontFamily.Monospace),
                )
                if (working) Text("Looking for the other device...", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
                if (problem.isNotEmpty()) {
                    Text(problem, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp).testTag("sync-code-problem"))
                }
            }
        },
        confirmButton = { TextButton(enabled = !working && text.isNotBlank(), onClick = { go() }, modifier = Modifier.hand().testTag("sync-code-connect")) { Text("Connect") } },
        dismissButton = { TextButton(onClick = onDismiss, modifier = Modifier.hand()) { Text("Cancel") } },
    )
}
