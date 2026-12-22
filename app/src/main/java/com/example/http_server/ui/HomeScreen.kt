package com.example.http_server.ui

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.text.format.DateUtils
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.http_server.server.Playing
import com.example.http_server.server.Problem
import com.example.http_server.ui.theme.Background
import com.example.http_server.ui.theme.Muted
import com.example.http_server.ui.theme.On
import com.example.http_server.ui.theme.Raised
import com.example.http_server.ui.theme.Soft
import com.example.http_server.ui.theme.Surface
import com.example.http_server.util.Libraries
import com.example.http_server.util.Library
import com.example.http_server.util.QrCode
import com.example.http_server.util.filmTitle
import com.example.http_server.util.readableSize
import kotlinx.coroutines.delay
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    viewModel: ServerViewModel,
    onAllowFiles: () -> Unit,
    onStart: () -> Unit,
    onChooseFolder: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val status by viewModel.status.collectAsStateWithLifecycle()
    val hasAccess by viewModel.hasStorageAccess.collectAsStateWithLifecycle()
    val address by viewModel.address.collectAsStateWithLifecycle()
    val port by viewModel.port.collectAsStateWithLifecycle()
    val root by viewModel.rootPath.collectAsStateWithLifecycle()
    val library by viewModel.library.collectAsStateWithLifecycle()
    val playing by viewModel.playing.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var showQr by rememberSaveable { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("HTTP File Server", style = MaterialTheme.typography.titleLarge) },
                actions = {
                    IconButton(onClick = onOpenSettings) { Icon(Icons.Rounded.Settings, contentDescription = "Settings") }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Background, scrolledContainerColor = Background),
            )
        },
        bottomBar = {
            when {
                status.isRunning -> BottomAction("Stop sharing", viewModel::stop, quiet = true)
                !hasAccess -> BottomAction("Allow access to your files", onAllowFiles)
                else -> BottomAction("Start sharing", onStart)
            }
        },
    ) { inner ->
        Centered(Modifier.fillMaxSize().padding(inner).verticalScroll(rememberScrollState())) {
            val film = playing
            when {
                !status.isRunning -> Introduction(hasAccess)
                film != null -> NowPlaying(film) { viewModel.artwork(it, ServerViewModel.WIDE) }
                else -> Ready()
            }

            Column(Modifier.padding(horizontal = Side), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                ProblemNotice(status.problem, onChooseFolder, onOpenSettings)
                val at = address
                if (status.isRunning && at != null) {
                    Address(at, port, onCopy = { copyLink(context, "http://$at:$port") }, onShowQr = { showQr = true })
                } else if (at == null) {
                    Notice(
                        "Not connected to Wi-Fi",
                        "Connect this phone to the same network as your TV.",
                        "Open Wi-Fi settings",
                    ) { openWifiSettings(context) }
                }
                if (status.isRunning && status.canConvert == false) {
                    Notice("Sound can't be converted on this phone", "Films with DTS or TrueHD sound may play without sound on the TV.")
                }
            }

            if (hasAccess) {
                Heading("Shared folder")
                ListRow(
                    title = remember(root) { Libraries.nameOf(context, File(root)) },
                    value = describe(library),
                    icon = Icons.Rounded.Folder,
                    onClick = onChooseFolder,
                )
                val recent = library?.recent.orEmpty()
                if (recent.isNotEmpty()) {
                    Heading("Recently added")
                    LazyRow(contentPadding = PaddingValues(horizontal = Side), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        items(recent, key = { it.path }) { film ->
                            FilmCard(film, { viewModel.artwork(it, ServerViewModel.CARD) }) { context.play(film) }
                        }
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }

    if (showQr && address != null) QrSheet("http://$address:$port") { showQr = false }
}

@Composable
private fun Introduction(hasAccess: Boolean) = Column(Modifier.padding(start = Side, end = Side, top = 40.dp, bottom = 28.dp)) {
    Text(if (hasAccess) "Sharing is off" else "Play your films on the TV", style = MaterialTheme.typography.displayMedium)
    Text(
        if (hasAccess) "Start it, then open StreamDeck on your TV."
        else "First, let this app read the films on your phone. Turn on \"All files access\" on the next screen, then come back.",
        style = MaterialTheme.typography.bodyLarge, color = Muted, modifier = Modifier.padding(top = 10.dp),
    )
}

@Composable
private fun Ready() = Column(Modifier.padding(start = Side, end = Side, top = 40.dp, bottom = 28.dp)) {
    Text("Ready for your TV", style = MaterialTheme.typography.displayMedium)
    StateLine("Sharing. You can close this app and turn the screen off.", on = true)
}

/** The film on the TV, with a picture from it across the full width like in StreamDeck. */
@Composable
private fun NowPlaying(film: Playing, artwork: suspend (File) -> ImageBitmap?) {
    val picture by produceState<ImageBitmap?>(null, film.file) { value = null; value = artwork(film.file) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(5_000); now = System.currentTimeMillis() } }
    val active = now - film.lastRead < 60_000

    Box(Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(Surface)) {
            picture?.let {
                Image(it, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            }
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.35f to Color.Transparent, 1f to Background)))
        }
        Column(Modifier.align(Alignment.BottomStart).padding(start = Side, end = Side, top = 150.dp)) {
            Text(filmTitle(film.file.name), style = MaterialTheme.typography.headlineLarge, maxLines = 3)
            StateLine(
                when {
                    !active -> "Last played ${DateUtils.getRelativeTimeSpanString(film.lastRead, now, DateUtils.MINUTE_IN_MILLIS)}"
                    film.sound != null -> "Playing now, converting its ${soundName(film.sound)} sound"
                    else -> "Playing now"
                },
                on = active,
            )
        }
    }
}

/** Opens the film on this phone, to see which one it is. */
@Composable
private fun FilmCard(film: File, artwork: suspend (File) -> ImageBitmap?, onClick: () -> Unit) {
    val picture by produceState<ImageBitmap?>(null, film) { value = artwork(film) }
    Column(Modifier.width(184.dp).clip(RoundedCornerShape(8.dp)).clickable(onClickLabel = "Play on this phone", onClick = onClick)) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(8.dp)).background(Surface)) {
            picture?.let {
                Image(it, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            }
        }
        Text(
            filmTitle(film.name), style = MaterialTheme.typography.titleSmall, color = Muted,
            maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(vertical = 8.dp),
        )
    }
}

private fun soundName(codec: String) = when (codec.lowercase()) {
    "dts" -> "DTS"
    "truehd" -> "TrueHD"
    "mlp" -> "MLP"
    "flac" -> "FLAC"
    "opus" -> "Opus"
    "vorbis" -> "Vorbis"
    else -> codec.uppercase()
}

@Composable
private fun StateLine(text: String, on: Boolean) = Row(
    Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp),
) {
    Box(Modifier.padding(top = 8.dp).size(8.dp).clip(CircleShape).background(if (on) On else Soft))
    Text(text, style = MaterialTheme.typography.bodyLarge, color = Muted)
}

/** The two things StreamDeck asks for, under the same names as on the TV. */
@Composable
private fun Address(address: String, port: Int, onCopy: () -> Unit, onShowQr: () -> Unit) = Column {
    BoxWithConstraints {
        val style = fitting(listOf(address, "$port"), maxWidth - ADDRESS_GAP)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(ADDRESS_GAP), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Value("Server address", address, style)
            Value("Port", "$port", style)
        }
    }
    Text(
        "Enter these once in StreamDeck on the TV.",
        style = MaterialTheme.typography.bodyMedium, color = Soft, modifier = Modifier.padding(top = 2.dp, bottom = 14.dp),
    )
    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SmallButton("Copy link", Icons.Rounded.ContentCopy, onCopy)
        SmallButton("QR code", Icons.Rounded.QrCode2, onShowQr)
    }
}

private val ADDRESS_GAP = 32.dp

/** The largest size at which [texts] fit side by side: long addresses, narrow phones, large letters. */
@Composable
private fun fitting(texts: List<String>, width: Dp): TextStyle {
    val measurer = rememberTextMeasurer()
    val style = MaterialTheme.typography.displayMedium
    val available = with(LocalDensity.current) { width.toPx() }
    return remember(texts, available, style) {
        (48 downTo 18).asSequence().map { style.copy(fontSize = it.sp, lineHeight = (it + 2).sp) }
            .firstOrNull { size -> texts.sumOf { measurer.measure(it, size, softWrap = false).size.width } <= available }
            ?: style.copy(fontSize = 18.sp)
    }
}

@Composable
private fun Value(label: String, value: String, style: TextStyle) = Column(
    Modifier.semantics(mergeDescendants = true) {},
) {
    Text(label, style = MaterialTheme.typography.titleSmall, color = Soft)
    Text(value, style = style, maxLines = 1, softWrap = false)
}

@Composable
private fun SmallButton(text: String, icon: ImageVector, onClick: () -> Unit) = FilledTonalButton(
    onClick = onClick,
    shape = RoundedCornerShape(10.dp),
    colors = ButtonDefaults.filledTonalButtonColors(containerColor = Raised, contentColor = Color.White),
    contentPadding = ButtonDefaults.ButtonWithIconContentPadding,
    modifier = Modifier.heightIn(min = 48.dp),
) {
    Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp))
    Text(text, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(start = 8.dp))
}

@Composable
private fun ProblemNotice(problem: Problem?, onChooseFolder: () -> Unit, onOpenSettings: () -> Unit) {
    when (problem) {
        null, Problem.NoAccess -> Unit
        is Problem.FolderMissing -> Notice(
            "The shared folder is gone", "${problem.path} no longer exists, or its memory card is not in the phone.",
            "Choose a folder", onChooseFolder,
        )
        is Problem.PortTaken -> Notice(
            "Port ${problem.port} is in use", "Another app on this phone is using it. Choose a different port, and enter it on the TV too.",
            "Change the port", onOpenSettings,
        )
        is Problem.Other -> Notice("The server could not start", problem.message)
    }
}

private fun describe(library: Library?): String = when {
    library == null -> "Counting videos"
    library.videos == 0 -> "No videos in this folder"
    library.videos == 1 -> "1 video, ${readableSize(library.bytes)}"
    else -> "${library.videos} videos, ${readableSize(library.bytes)}"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun QrSheet(url: String, onClose: () -> Unit) = ModalBottomSheet(
    onDismissRequest = onClose, containerColor = Surface, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
) {
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = Side, end = Side, bottom = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("Open on another phone or tablet", style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        Text(
            "Scan this to see and play the films in its browser.",
            style = MaterialTheme.typography.bodyMedium, color = Muted, textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 4.dp, bottom = 20.dp),
        )
        remember(url) { QrCode.generate(url) }?.let {
            Image(
                it, contentDescription = "QR code for $url", filterQuality = FilterQuality.None,
                modifier = Modifier.clip(RoundedCornerShape(14.dp)).background(Color.White).padding(10.dp).size(232.dp),
            )
        }
        Text(url, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 16.dp))
    }
}

private fun Context.play(film: File) {
    val uri = FileProvider.getUriForFile(this, "$packageName.files", film)
    val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "video/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    if (!startFirst(listOf(view))) Toast.makeText(this, "There is no video player on this phone", Toast.LENGTH_SHORT).show()
}

private fun openWifiSettings(context: Context) {
    val intents = listOf(Intent(Settings.ACTION_WIFI_SETTINGS), Intent(Settings.ACTION_SETTINGS))
    context.startFirst(intents)
}

private fun copyLink(context: Context, link: String) {
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Link", link))
    // from Android 13 the system shows what was copied
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) Toast.makeText(context, "Link copied", Toast.LENGTH_SHORT).show()
}

/** Opens the first of [intents] this phone knows; false if it knows none. */
fun Context.startFirst(intents: List<Intent>): Boolean = intents.any {
    try {
        startActivity(it)
        true
    } catch (_: ActivityNotFoundException) {
        false
    }
}
