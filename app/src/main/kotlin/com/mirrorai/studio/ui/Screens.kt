package com.mirrorai.studio.ui

import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.mirrorai.studio.core.ingest.IngestItem
import com.mirrorai.studio.core.ingest.IngestState
import com.mirrorai.studio.relay.NetworkAddresses
import com.mirrorai.studio.relay.RelayStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

// ───────────────────────── shared pieces ─────────────────────────

@Composable
private fun Page(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize().background(Mirror.Noir).safeDrawingPadding().padding(horizontal = 24.dp)) { content() }
}

@Composable
private fun Hairline() = Box(Modifier.fillMaxWidth().height(1.dp).background(Mirror.Line))

@Composable
private fun PrimaryButton(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        Modifier.fillMaxWidth().height(54.dp)
            .background(if (enabled) Mirror.Ivory else Mirror.Line)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Text(text.uppercase(), style = Mirror.Label.copy(color = Mirror.Noir)) }
}

@Composable
private fun QuietButton(text: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier.height(48.dp).border(BorderStroke(1.dp, Mirror.Line)).clickable(onClick = onClick).padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text.uppercase(), style = Mirror.Label.copy(color = Mirror.Ivory)) }
}

@Composable
private fun Field(label: String, value: String, onChange: (String) -> Unit, secret: Boolean = false, keyboard: KeyboardType = KeyboardType.Text) {
    Column(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
        Text(label.uppercase(), style = Mirror.Label)
        Spacer(Modifier.height(8.dp))
        BasicTextField(
            value = value, onValueChange = onChange, singleLine = true,
            textStyle = Mirror.Body, cursorBrush = SolidColor(Mirror.Gold),
            visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
            keyboardOptions = KeyboardOptions(keyboardType = keyboard),
            modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
        )
        Hairline()
    }
}

@Composable
private fun Notice(text: String?) {
    if (text != null) Text(text, style = Mirror.Small.copy(color = Mirror.Held), modifier = Modifier.padding(vertical = 12.dp))
}

// ───────────────────────── sign in ─────────────────────────

@Composable
fun SignInScreen(ui: UiState, vm: MainViewModel) {
    var email by rememberSaveable { mutableStateOf("") }
    var password by rememberSaveable { mutableStateOf("") }
    Page {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            Spacer(Modifier.height(72.dp))
            Text("MIRRORAI", style = Mirror.Label.copy(color = Mirror.Gold))
            Spacer(Modifier.height(20.dp))
            Text("Every frame,\nthe moment\nit’s made.", style = Mirror.Title)
            Spacer(Modifier.height(16.dp))
            Text("Your camera sends to this phone. You choose what guests see.", style = Mirror.Small)
            Spacer(Modifier.height(48.dp))
            Field("Email", email, { email = it }, keyboard = KeyboardType.Email)
            Field("Password", password, { password = it }, secret = true, keyboard = KeyboardType.Password)
            Notice(ui.notice)
            Spacer(Modifier.height(24.dp))
            PrimaryButton(if (ui.busy) "Signing in" else "Sign in", enabled = !ui.busy && email.isNotBlank() && password.isNotBlank()) {
                vm.signIn(email, password)
            }
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                QuietButton("Test camera only", Modifier.weight(1f)) { vm.continueWithoutAccount() }
                QuietButton("Server", Modifier.weight(1f)) { vm.go(Screen.SETTINGS) }
            }
            Spacer(Modifier.height(40.dp))
        }
    }
}

// ───────────────────────── weddings ─────────────────────────

@Composable
fun WeddingsScreen(ui: UiState, vm: MainViewModel) {
    Page {
        Column(Modifier.fillMaxSize()) {
            Spacer(Modifier.height(40.dp))
            Text("CHOOSE THE WEDDING", style = Mirror.Label.copy(color = Mirror.Gold))
            Spacer(Modifier.height(12.dp))
            Text("Where should today’s\nframes go?", style = Mirror.Heading)
            Spacer(Modifier.height(24.dp))
            Notice(ui.notice)
            if (ui.busy && ui.weddings.isEmpty()) Text("Fetching your weddings", style = Mirror.Small)
            LazyColumn(Modifier.weight(1f)) {
                items(ui.weddings, key = { it.id }) { w ->
                    Column(Modifier.fillMaxWidth().clickable { vm.chooseWedding(w) }.padding(vertical = 18.dp)) {
                        Text(w.coupleNames.ifBlank { "Untitled wedding" }, style = Mirror.Heading.copy(fontSize = sp24()))
                        if (w.date != null) Text(w.date!!, style = Mirror.Small)
                    }
                    Hairline()
                }
            }
            QuietButton("Sign out", Modifier.fillMaxWidth().padding(vertical = 16.dp)) { vm.signOut() }
        }
    }
}

private fun sp24() = androidx.compose.ui.unit.TextUnit(24f, androidx.compose.ui.unit.TextUnitType.Sp)

// ───────────────────────── relay home ─────────────────────────

@Composable
fun RelayScreen(ui: UiState, relay: RelayStatus, vm: MainViewModel, onStart: () -> Unit, onStop: () -> Unit) {
    val prefs = vm.prefs
    val counts = ui.items.groupingBy { it.state }.eachCount()
    val held = counts[IngestState.HELD] ?: 0
    val waiting = (counts[IngestState.READY] ?: 0) + (counts[IngestState.RETRY_WAIT] ?: 0) + (counts[IngestState.UPLOADING] ?: 0)
    val inGallery = counts[IngestState.UPLOADED] ?: 0
    val attention = counts[IngestState.NEEDS_ATTENTION] ?: 0
    var addresses by remember { mutableStateOf(NetworkAddresses.cameraReachable()) }
    LaunchedEffect(relay.running) { addresses = NetworkAddresses.cameraReachable() }

    Page {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            Spacer(Modifier.height(32.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(if (prefs.demoMode) "CAMERA TEST" else "LIVE WEDDING", style = Mirror.Label.copy(color = Mirror.Gold), modifier = Modifier.weight(1f))
                Text("CHANGE", style = Mirror.Label, modifier = Modifier.clickable {
                    vm.go(if (prefs.demoMode) Screen.SIGN_IN else Screen.WEDDINGS)
                })
            }
            Spacer(Modifier.height(12.dp))
            Text(prefs.weddingName ?: "", style = Mirror.Title)
            Spacer(Modifier.height(10.dp))
            Text(statusLine(relay, prefs.demoMode), style = Mirror.Small.copy(color = if (relay.running) Mirror.Ivory else Mirror.Muted))
            relay.message?.let { Notice(it) }

            Spacer(Modifier.height(28.dp))
            Row(Modifier.fillMaxWidth()) {
                Stat("Received", ui.items.size, Modifier.weight(1f))
                Stat("To review", held, Modifier.weight(1f), highlight = held > 0)
                Stat(if (prefs.demoMode) "On phone" else "In gallery", if (prefs.demoMode) ui.items.size else inGallery, Modifier.weight(1f))
            }
            if (!prefs.demoMode && waiting > 0) {
                Spacer(Modifier.height(10.dp))
                Text(if (relay.online) "$waiting sending now" else "$waiting waiting for internet. They’re safe on this phone.", style = Mirror.Small)
            }
            if (attention > 0) {
                Spacer(Modifier.height(10.dp))
                Text("$attention need you: ${ui.items.first { it.state == IngestState.NEEDS_ATTENTION }.note}", style = Mirror.Small.copy(color = Mirror.Alert))
                Text("TRY AGAIN", style = Mirror.Label.copy(color = Mirror.Ivory), modifier = Modifier.padding(top = 6.dp).clickable { vm.retryBlocked() })
            }

            Spacer(Modifier.height(28.dp))
            Hairline()
            Spacer(Modifier.height(22.dp))
            Text("ENTER THESE IN YOUR CAMERA’S FTP SETTINGS", style = Mirror.Label)
            Spacer(Modifier.height(14.dp))
            val addr = addresses.firstOrNull()
            KeyValue("Server", addr?.ip ?: "Turn on your hotspot or join the camera’s Wi-Fi")
            if (addresses.size > 1) Text(addresses.drop(1).joinToString("  ·  ") { "${it.ip} (${it.label})" }, style = Mirror.Small)
            KeyValue("Port", prefs.ftpPort.toString())
            KeyValue("User", prefs.ftpUser)
            KeyValue("Password", prefs.ftpPassword)
            KeyValue("Mode", "Passive · plain FTP · no TLS")
            Spacer(Modifier.height(18.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Review before guests see", style = Mirror.Body)
                    Text(if (prefs.reviewFirst) "Frames wait here until you approve them" else "Every JPEG goes straight to the gallery", style = Mirror.Small)
                }
                var review by remember { mutableStateOf(prefs.reviewFirst) }
                Switch(
                    checked = review, onCheckedChange = { review = it; prefs.reviewFirst = it },
                    colors = SwitchDefaults.colors(checkedThumbColor = Mirror.Noir, checkedTrackColor = Mirror.Gold, uncheckedThumbColor = Mirror.Muted, uncheckedTrackColor = Mirror.Ink, uncheckedBorderColor = Mirror.Line),
                )
            }
            Spacer(Modifier.height(28.dp))
            if (relay.running) PrimaryButton("Stop relay", onClick = onStop) else PrimaryButton("Start relay", onClick = onStart)
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                QuietButton(if (held > 0) "Review $held" else "Frames", Modifier.weight(1f)) { vm.go(Screen.FRAMES) }
                QuietButton("Settings", Modifier.weight(1f)) { vm.go(Screen.SETTINGS) }
            }
            TestPhotoButtons(vm, relay.running)
            Spacer(Modifier.height(12.dp))
            Notice(ui.notice)
            Spacer(Modifier.height(40.dp))
        }
    }
}

private fun statusLine(r: RelayStatus, demo: Boolean): String = when {
    !r.running -> "Relay is off"
    r.receivingName != null -> "Receiving ${r.receivingName}"
    r.camerasConnected > 0 -> "Camera connected" + if (r.camerasConnected > 1) " · ${r.camerasConnected} links" else ""
    else -> "Listening on port ${r.port}. Waiting for your camera."
} + if (r.running && !demo && !r.online) " · offline" else ""

@Composable
private fun Stat(label: String, value: Int, modifier: Modifier, highlight: Boolean = false) {
    Column(modifier) {
        Text(value.toString(), style = Mirror.Heading.copy(color = if (highlight) Mirror.Gold else Mirror.Ivory))
        Text(label.uppercase(), style = Mirror.Label)
    }
}

@Composable
private fun KeyValue(key: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.Bottom) {
        Text(key.uppercase(), style = Mirror.Label, modifier = Modifier.width(96.dp))
        Text(value, style = Mirror.Value.copy(fontSize = if (value.length > 24) Mirror.Body.fontSize else Mirror.Value.fontSize))
    }
}

// ───────────────────────── frames / review ─────────────────────────

@Composable
fun FramesScreen(ui: UiState, vm: MainViewModel) {
    Page {
        Column(Modifier.fillMaxSize()) {
            Spacer(Modifier.height(24.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("BACK", style = Mirror.Label, modifier = Modifier.clickable { vm.go(Screen.RELAY) })
                Spacer(Modifier.weight(1f))
                if (ui.items.any { it.state == IngestState.HELD }) {
                    Text("APPROVE ALL", style = Mirror.Label.copy(color = Mirror.Gold), modifier = Modifier.clickable { vm.approveAllHeld() })
                }
            }
            Spacer(Modifier.height(16.dp))
            Text("Frames", style = Mirror.Title)
            Text("Tap to select. Approved frames go to the gallery.", style = Mirror.Small)
            Spacer(Modifier.height(16.dp))
            LazyVerticalGrid(columns = GridCells.Fixed(3), modifier = Modifier.weight(1f)) {
                items(ui.items, key = { it.id }) { item -> FrameTile(item, item.id in ui.selected) { vm.toggleSelect(item.id) } }
            }
            if (ui.selected.isNotEmpty()) {
                Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    QuietButton("Approve ${ui.selected.size}", Modifier.weight(1f)) { vm.approveSelected() }
                    QuietButton("Hold", Modifier.weight(1f)) { vm.holdSelected() }
                    QuietButton("Remove", Modifier.weight(1f)) { vm.rejectSelected() }
                }
            }
        }
    }
}

@Composable
private fun FrameTile(item: IngestItem, selected: Boolean, onClick: () -> Unit) {
    val thumb by produceState<ImageBitmap?>(null, item.localPath) { value = withContext(Dispatchers.IO) { decodeThumb(item.localPath) } }
    Box(
        Modifier.aspectRatio(1f).padding(1.dp).background(Mirror.Ink).clickable(onClick = onClick)
            .then(if (selected) Modifier.border(BorderStroke(2.dp, Mirror.Gold)) else Modifier),
    ) {
        thumb?.let { Image(it, contentDescription = item.originalName, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
        val (label, color) = when (item.state) {
            IngestState.HELD -> "REVIEW" to Mirror.Held
            IngestState.READY, IngestState.RETRY_WAIT -> "WAITING" to Mirror.Ivory
            IngestState.UPLOADING -> "SENDING" to Mirror.Ivory
            IngestState.UPLOADED -> "IN GALLERY" to Mirror.Gold
            IngestState.REJECTED -> "REMOVED" to Mirror.Muted
            IngestState.KEPT_ON_PHONE -> "ON PHONE" to Mirror.Muted
            IngestState.NEEDS_ATTENTION -> "NEEDS YOU" to Mirror.Alert
        }
        Text(label, style = Mirror.Label.copy(color = color), modifier = Modifier.align(Alignment.BottomStart).background(Mirror.Noir).padding(horizontal = 6.dp, vertical = 3.dp))
    }
}

/** Decode a small preview without loading a 60 MP frame into memory. */
private fun decodeThumb(path: String): ImageBitmap? {
    val f = File(path)
    if (!f.isFile) return null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(path, bounds)
    if (bounds.outWidth <= 0) return null
    var sample = 1
    while (bounds.outWidth / (sample * 2) >= 360 && bounds.outHeight / (sample * 2) >= 360) sample *= 2
    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
    return BitmapFactory.decodeFile(path, opts)?.asImageBitmap()
}

// ───────────────────────── settings ─────────────────────────

@Composable
fun SettingsScreen(ui: UiState, vm: MainViewModel) {
    var url by rememberSaveable { mutableStateOf(vm.prefs.supabaseUrl) }
    var key by rememberSaveable { mutableStateOf(vm.prefs.anonKey) }
    var port by rememberSaveable { mutableStateOf(vm.prefs.ftpPort.toString()) }
    Page {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            Spacer(Modifier.height(24.dp))
            Text("BACK", style = Mirror.Label, modifier = Modifier.clickable {
                vm.go(if (vm.prefs.session == null && vm.prefs.weddingName == null) Screen.SIGN_IN else Screen.RELAY)
            })
            Spacer(Modifier.height(16.dp))
            Text("Settings", style = Mirror.Title)
            Spacer(Modifier.height(24.dp))
            Text("MIRRORAI SERVER", style = Mirror.Label.copy(color = Mirror.Gold))
            Field("Supabase URL", url, { url = it }, keyboard = KeyboardType.Uri)
            Field("Public anon key", key, { key = it })
            Spacer(Modifier.height(12.dp))
            QuietButton("Save server", Modifier.fillMaxWidth()) { vm.saveServer(url, key) }
            Spacer(Modifier.height(32.dp))
            Text("CAMERA LINK", style = Mirror.Label.copy(color = Mirror.Gold))
            Field("FTP port", port, { port = it.filter(Char::isDigit).take(5) }, keyboard = KeyboardType.Number)
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                QuietButton("Save port", Modifier.weight(1f)) {
                    port.toIntOrNull()?.takeIf { it in 1024..65535 }?.let { vm.prefs.ftpPort = it }
                }
                QuietButton("New password", Modifier.weight(1f)) { vm.prefs.resetFtpPassword() }
            }
            Text("Changes apply the next time you start the relay.", style = Mirror.Small, modifier = Modifier.padding(top = 10.dp))
            Notice(ui.notice)
            Spacer(Modifier.height(40.dp))
        }
    }
}

/** Try the relay with this phone's own camera: shots go in over FTP like a real camera's. */
@Composable
private fun TestPhotoButtons(vm: MainViewModel, relayRunning: Boolean) {
    val context = LocalContext.current
    var shotUri by rememberSaveable { mutableStateOf<String?>(null) }
    val takePicture = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val uri = shotUri?.let(Uri::parse)
        if (ok && uri != null) vm.sendTestPhotos(listOf(uri), relayRunning)
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(20)) { uris ->
        vm.sendTestPhotos(uris, relayRunning)
    }
    Spacer(Modifier.height(32.dp))
    Text("TRY WITHOUT A CAMERA", style = Mirror.Label)
    Spacer(Modifier.height(8.dp))
    Text("Photos go through the relay the same way a camera sends them.", style = Mirror.Body)
    Spacer(Modifier.height(12.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        QuietButton("Take test photo", Modifier.weight(1f)) {
            val dir = File(context.cacheDir, "test-shots").apply { mkdirs() }
            val file = File(dir, "shot-${System.currentTimeMillis()}.jpg")
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
            shotUri = uri.toString()
            takePicture.launch(uri)
        }
        QuietButton("Send from gallery", Modifier.weight(1f)) {
            pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        }
    }
}
