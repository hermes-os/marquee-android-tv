package app.marquee.tv.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicSecureTextField
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.maxLengthTrim
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import kotlinx.coroutines.launch
import marquee.core.SavedServer
import marquee.core.ServerAddress
import marquee.core.api.ApiClient
import marquee.core.api.Remote

/** A text field for the remote's on-screen keyboard. [secret] masks what is typed (a device token). */
@Composable
fun TextEntry(
    label: String,
    state: TextFieldState,
    key: String,
    memory: FocusMemory,
    modifier: Modifier = Modifier,
    secret: Boolean = false,
    maxLength: Int = 512,
    onDone: () -> Unit = {},
) {
    var focused by remember { mutableStateOf(false) }
    val box = Modifier
        .fillMaxWidth()
        .padding(top = 6.dp)
        .focusRequester(memory.requester(key))
        .onFocusChanged { focused = it.isFocused; if (it.isFocused) memory.focused = key }
        .border(BorderStroke(if (focused) 3.dp else 1.dp, if (focused) Palette.accentBright else Palette.textTertiary), RoundedCornerShape(6.dp))
        .background(Palette.surface, RoundedCornerShape(6.dp))
        .padding(14.dp)
        .testTag(key)
    val style = TextStyle(color = Palette.text, fontSize = 20.sp)
    val limit = InputTransformation.maxLengthTrim(maxLength)
    Column(modifier) {
        Text(label, fontSize = 15.sp, color = Palette.textSecondary)
        if (secret) {
            BasicSecureTextField(
                state = state, modifier = box, textStyle = style, cursorBrush = SolidColor(Palette.gold), inputTransformation = limit,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                onKeyboardAction = { onDone() },
            )
        } else {
            BasicTextField(
                state = state, modifier = box, textStyle = style, cursorBrush = SolidColor(Palette.gold), inputTransformation = limit,
                lineLimits = TextFieldLineLimits.SingleLine,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done, autoCorrectEnabled = false),
                onKeyboardAction = { onDone() },
            )
        }
    }
}

/** Six digits on a D-pad: a row of 0 to 9 and Delete, the code shown as it is typed. */
@Composable
fun DigitPad(code: String, onChange: (String) -> Unit, memory: FocusMemory) {
    Column {
        Text(
            (code + "______".drop(code.length)).chunked(1).joinToString(" "), fontSize = 40.sp, fontWeight = FontWeight.Bold,
            color = Palette.gold, letterSpacing = 4.sp, modifier = Modifier.testTag("pair-code"),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 12.dp)) {
            ('1'..'9').plus('0').forEach { d ->
                FocusTile("digit/$d", memory, { if (code.length < 6) onChange(code + d) }, Modifier.size(56.dp)) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text(d.toString(), fontSize = 22.sp) }
                }
            }
            ActionButton("Delete", "digit/del", memory, { onChange(code.dropLast(1)) })
        }
    }
}

private enum class Panel { NONE, ADD, PAIR, TOKEN }

/**
 * Settings: where the library comes from (automatic on the home network, or
 * a saved server at a Tailscale address, MagicDNS name, HTTPS tunnel or a
 * DLNA server's address), pairing with a 6-digit code, a device token as the
 * fallback, the connection test, subtitles and audio, and Refresh. A Kids
 * profile sees the source and the connection test only.
 */
@Composable
fun SettingsScreen(screen: Screen.Settings) {
    val ui = LocalUi.current
    val app = ui.app
    val memory = screen.memory
    val scope = rememberCoroutineScope()
    val s = app.settings
    val kids = app.profile?.kids == true
    val cur = s.current
    var panel by remember { mutableStateOf(Panel.NONE) }
    val address = rememberTextFieldState()
    var error by remember { mutableStateOf<String?>(null) }
    var code by remember { mutableStateOf("") }
    var pairingId by remember { mutableStateOf("") }
    var pairNote by remember { mutableStateOf("") }
    // Not rememberTextFieldState: that one is saved into the activity's state Bundle, and a token stays in this process only.
    val token = remember { TextFieldState() }
    var probe by remember { mutableStateOf<ApiClient.Probe?>(null) }
    var testing by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf("") }

    fun test(rec: SavedServer) {
        testing = true
        probe = null
        scope.launch {
            probe = app.testConnection(rec)
            testing = false
        }
    }

    Row(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.width(720.dp).fillMaxSize(), contentPadding = PaddingValues(start = 48.dp, end = 24.dp, top = 20.dp, bottom = 60.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item { Header("Settings") }
            item { Section("Library") }
            if (kids) {
                item { Text(cur?.let { ServerAddress.label(it) } ?: "Automatic: the home network's media server", fontSize = 18.sp, color = Palette.text) }
            } else {
                item { ActionButton("Automatic (home network)", "src/auto", memory, { app.useAutomatic(); probe = null }, Modifier.fillMaxWidth(), selected = cur == null) }
                s.servers.forEach { srv ->
                    item(key = "srv/" + srv.url) {
                        val kind = when (srv.kind) { "api" -> "Marquee media server"; "dlna" -> "DLNA"; else -> "" }
                        val paired = if (srv.kind == "api" || srv.kind == "") (if (srv.tok.isNotEmpty()) "paired" else "not paired") else ""
                        ActionButton(
                            listOf(ServerAddress.label(srv), ServerAddress.route(srv.url), kind, paired).filter { it.isNotEmpty() }.joinToString("  ·  "),
                            "src/${srv.url}", memory, { app.useServer(srv.url); probe = null }, Modifier.fillMaxWidth(), selected = cur?.url == srv.url,
                        )
                    }
                }
                item { ActionButton("Add a server (Tailscale, tunnel or address)...", "src/add", memory, { panel = Panel.ADD; error = null }, Modifier.fillMaxWidth()) }
            }
            item { ActionButton(if (testing) "Testing..." else "Test connection", "act/test", memory, {
                cur?.let { test(it) } ?: run { probe = null; app.kick(); note = "Looking for the home network's media server..." }
            }, Modifier.fillMaxWidth()) }
            if (!kids && cur != null) {
                item { ActionButton("Pair with a code", "act/pair", memory, {
                    panel = Panel.PAIR
                    code = ""
                    error = null
                    pairNote = "Asking ${ServerAddress.hostLabel(cur.url)} for a code..."
                    scope.launch {
                        val r = app.pairStart(cur.url)
                        pairingId = r.pairingId
                        pairNote = if (r.started) "The code shows on the server's console (or on a phone already paired). Enter it here."
                        else "On Tape Machine, make a code for this TV in its app, then enter it here."
                    }
                }, Modifier.fillMaxWidth()) }
                item { ActionButton("Enter a device token", "act/token", memory, { panel = Panel.TOKEN; token.clearText(); error = null }, Modifier.fillMaxWidth()) }
                item { ActionButton("Forget this server", "act/forget", memory, { app.forgetServer(cur.url); probe = null; note = "Forgot ${ServerAddress.hostLabel(cur.url)}. The library on screen and the progress stay." }, Modifier.fillMaxWidth()) }
            }
            if (!kids) {
                item { Section("Playback") }
                item {
                    val label = when (s.cc) { "on" -> "On"; "off" -> "Off"; else -> "As last set" }
                    ActionButton("Subtitles when a title opens: $label", "pref/cc", memory, {
                        app.updateSettings { it.copy(cc = when (it.cc) { "last" -> "on"; "on" -> "off"; else -> "last" }) }
                    }, Modifier.fillMaxWidth())
                }
                item {
                    val label = if (s.audio == "stereo") "Stereo (the TV or the server converts)" else "Original (passthrough to the TV or receiver)"
                    ActionButton("Audio: $label", "pref/audio", memory, { app.updateSettings { it.copy(audio = if (it.audio == "stereo") "original" else "stereo") } }, Modifier.fillMaxWidth())
                }
                item { Section("Library cache") }
                item { ActionButton("Refresh catalog cache", "act/refresh", memory, {
                    ui.images?.clear()
                    app.refresh()
                    note = "Reading the whole library again. Watch progress is never touched."
                }, Modifier.fillMaxWidth()) }
            }
        }
        Column(Modifier.fillMaxSize().padding(top = 90.dp, end = 48.dp, start = 24.dp)) {
            when (panel) {
                Panel.ADD -> {
                    Text("Add a server", fontSize = 24.sp, color = Palette.text)
                    Text(
                        "Tailscale: http://100.x.y.z:8420 or a MagicDNS name (the Tailscale app runs on this TV). " +
                            "A tunnel: https://marquee.example.com. A DLNA server: http://192.168.1.20:8200.",
                        fontSize = 15.sp, color = Palette.textSecondary, modifier = Modifier.padding(vertical = 10.dp),
                    )
                    TextEntry("Address", address, "add/address", memory, Modifier.fillMaxWidth(), onDone = {
                        error = app.addServer(address.text.toString())
                        if (error == null) { panel = Panel.NONE; address.clearText(); app.settings.current?.let { test(it) } }
                    })
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(top = 12.dp)) {
                        ActionButton("Add", "add/ok", memory, {
                            error = app.addServer(address.text.toString())
                            if (error == null) { panel = Panel.NONE; address.clearText(); app.settings.current?.let { test(it) } }
                        })
                        ActionButton("Cancel", "add/cancel", memory, { panel = Panel.NONE })
                    }
                    LaunchedEffect(Unit) { memory.request("add/address") }
                }
                Panel.PAIR -> {
                    Text("Pair with a code", fontSize = 24.sp, color = Palette.text)
                    Text(pairNote, fontSize = 15.sp, color = Palette.textSecondary, modifier = Modifier.padding(vertical = 10.dp))
                    DigitPad(code, { code = it }, memory)
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(top = 12.dp)) {
                        ActionButton("Pair", "pair/ok", memory, {
                            val url = cur?.url ?: return@ActionButton
                            scope.launch {
                                error = app.pairClaim(url, code, pairingId)
                                if (error == null) { panel = Panel.NONE; code = ""; note = "Paired."; app.settings.current?.let { test(it) } }
                            }
                        })
                        ActionButton("Cancel", "pair/cancel", memory, { panel = Panel.NONE; code = "" })
                    }
                    LaunchedEffect(Unit) { memory.request("digit/1") }
                }
                Panel.TOKEN -> {
                    Text("Enter a device token", fontSize = 24.sp, color = Palette.text)
                    Text("Typed once; kept only on this TV and sent only to this server.", fontSize = 15.sp, color = Palette.textSecondary, modifier = Modifier.padding(vertical = 10.dp))
                    TextEntry("Device token", token, "token/field", memory, Modifier.fillMaxWidth(), secret = true)
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(top = 12.dp)) {
                        ActionButton("Save", "token/ok", memory, {
                            val url = cur?.url ?: return@ActionButton
                            error = app.setToken(url, token.text.toString())
                            token.clearText()
                            if (error == null) { panel = Panel.NONE; note = "Token saved."; app.settings.current?.let { test(it) } }
                        })
                        ActionButton("Cancel", "token/cancel", memory, { panel = Panel.NONE; token.clearText() })
                    }
                    LaunchedEffect(Unit) { memory.request("token/field") }
                }
                Panel.NONE -> Diagnostics(probe, testing)
            }
            error?.let { Text(it, fontSize = 17.sp, color = Palette.warning, modifier = Modifier.padding(top = 14.dp).testTag("settings-error")) }
            if (note.isNotEmpty()) Text(note, fontSize = 16.sp, color = Palette.textSecondary, modifier = Modifier.padding(top = 14.dp))
        }
    }
    LaunchedEffect(Unit) { memory.request(memory.focused ?: if (kids) "act/test" else if (cur == null) "src/auto" else "src/${cur.url}") }
}

@Composable
private fun Section(title: String) {
    Text(title.uppercase(), fontSize = 14.sp, color = Palette.gold, letterSpacing = 3.sp, modifier = Modifier.padding(top = 16.dp))
}

/** What the connection test found, and where the library stands now. */
@Composable
private fun Diagnostics(probe: ApiClient.Probe?, testing: Boolean) {
    val app = LocalUi.current.app
    Column(Modifier.fillMaxWidth().background(Palette.surface, RoundedCornerShape(8.dp)).padding(20.dp).testTag("diagnostics")) {
        Text("Connection", fontSize = 22.sp, color = Palette.text)
        val status = app.status
        Text("Library: " + status.notice.ifEmpty { "connected to ${status.name.ifEmpty { "the media server" }}" }, fontSize = 16.sp, color = Palette.textSecondary, modifier = Modifier.padding(top = 8.dp))
        app.catalog?.let { cat ->
            Text("On screen: ${cat.movies.size} movies, ${cat.shows.size} shows (from ${cat.server.name.ifEmpty { ServerAddress.hostLabel(cat.root) }})", fontSize = 16.sp, color = Palette.textSecondary)
        }
        app.settings.current?.let { Text("Route: ${ServerAddress.route(it.url)}", fontSize = 16.sp, color = Palette.textSecondary) }
        if (testing) Text("Testing...", fontSize = 18.sp, color = Palette.text, modifier = Modifier.padding(top = 14.dp))
        probe?.let { p ->
            val lines = ArrayList<String>()
            lines += if (p.reach) "Reachable in ${p.ms} ms" else "Not reachable"
            when (p.kind) {
                "api" -> lines += listOf(Remote.serverTitle(p.server), p.name, p.version.takeIf { it.isNotEmpty() }?.let { "version $it" }).filterNotNull().filter { it.isNotEmpty() }.joinToString(", ")
                "dlna" -> lines += "DLNA media server: ${p.name}"
            }
            when (p.auth) {
                "ok" -> if (p.kind == "api") lines += "Paired" + if (p.scope == "kids") " (Kids titles only)" else ""
                "needed" -> lines += "Not paired: pair with a code"
                "refused" -> lines += "The server refused this TV's token: pair again"
            }
            if (p.movies >= 0) lines += "${p.movies} movies, ${p.shows} shows, ${p.episodes} episodes"
            if (p.kind == "api") lines += listOfNotNull(if (p.hls) "converts for the TV (HLS)" else null, if (p.cloud) "cloud library" else null).joinToString(", ")
            if (p.error.isNotEmpty()) lines += app.redact(p.error)
            lines.filter { it.isNotEmpty() }.forEach { Text(it, fontSize = 18.sp, color = Palette.text, modifier = Modifier.padding(top = 6.dp)) }
        }
        Box(Modifier.height(1.dp))
    }
}
