package com.example.http_server.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.http_server.ui.theme.Muted
import com.example.http_server.ui.theme.On
import com.example.http_server.ui.theme.Soft
import com.example.http_server.ui.theme.Surface
import com.example.http_server.util.Libraries
import com.example.http_server.util.PermissionUtils
import java.io.File

private enum class Editing { PORT, SUBTITLES }

@Composable
fun SettingsScreen(
    viewModel: ServerViewModel,
    onAllowFiles: () -> Unit,
    onChooseFolder: () -> Unit,
    onOpenLog: () -> Unit,
    onBack: () -> Unit,
) {
    val port by viewModel.port.collectAsStateWithLifecycle()
    val root by viewModel.rootPath.collectAsStateWithLifecycle()
    val key by viewModel.subtitlesKey.collectAsStateWithLifecycle()
    val hasAccess by viewModel.hasStorageAccess.collectAsStateWithLifecycle()
    val unrestricted by viewModel.runsUnrestricted.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var editing by rememberSaveable { mutableStateOf<Editing?>(null) }

    Scaffold(topBar = { ScreenBar("Settings", onBack) }) { inner ->
        Centered(Modifier.fillMaxSize().padding(inner).verticalScroll(rememberScrollState())) {
            Heading("Sharing")
            ListRow(
                "Shared folder", remember(root) { Libraries.nameOf(context, File(root)) },
                onClick = if (hasAccess) onChooseFolder else onAllowFiles,
            )
            ListRow("Port", "$port", onClick = { editing = Editing.PORT })

            Heading("This phone")
            if (hasAccess) ListRow("Access to your files", "Allowed", end = { Done() })
            else ListRow("Access to your files", "Needed to read your films", onClick = onAllowFiles)
            if (unrestricted) ListRow("Keep running with the screen off", "On", end = { Done() })
            else ListRow(
                "Keep running with the screen off",
                "Some phones stop apps to save battery, even in the middle of a film. Tap to allow this app to keep running.",
                onClick = { context.startFirst(PermissionUtils.runUnrestrictedIntents(context)) },
            )

            Heading("Subtitles")
            ListRow(
                "OpenSubtitles key", if (key.isBlank()) "Using the built-in key" else "Using your own key",
                onClick = { editing = Editing.SUBTITLES },
            )

            Heading("Help")
            Column(Modifier.padding(horizontal = Side, vertical = 6.dp)) {
                Tip("The TV can't find this phone", "Both must be on the same Wi-Fi. If the address on the home screen has changed, enter the new one on the TV.")
                Tip("Films keep stopping to load", "Put the phone and the TV on your router's 5 GHz Wi-Fi if it has one, and keep the phone near the router.")
            }
            ListRow("Log", "What the server has been doing", onClick = onOpenLog)
            Text(
                "Version ${remember { context.packageManager.getPackageInfo(context.packageName, 0).versionName }}",
                style = MaterialTheme.typography.bodySmall, color = Soft,
                modifier = Modifier.padding(horizontal = Side, vertical = 16.dp),
            )
            Spacer(Modifier.height(16.dp))
        }
    }

    when (editing) {
        Editing.PORT -> EditDialog(
            title = "Port",
            text = "The TV must use the same number.",
            label = "Port",
            initial = "$port",
            number = true,
            check = { if ((it.toIntOrNull() ?: 0) in 1024..65535) null else "Use a number from 1024 to 65535" },
            onSave = { if (it.toInt() != port) viewModel.setPort(it.toInt()) },
            onClose = { editing = null },
        )
        Editing.SUBTITLES -> EditDialog(
            title = "OpenSubtitles key",
            text = "The built-in key is shared and has a daily limit. You can get a free key of your own at opensubtitles.com. Leave this empty to use the built-in one.",
            label = "Key",
            initial = key,
            onSave = viewModel::setSubtitlesKey,
            onClose = { editing = null },
        )
        null -> Unit
    }
}

@Composable
private fun Done() = Icon(Icons.Rounded.Check, contentDescription = null, tint = On)

@Composable
private fun Tip(title: String, text: String) = Column(Modifier.padding(bottom = 16.dp)) {
    Text(title, style = MaterialTheme.typography.titleMedium)
    Text(text, style = MaterialTheme.typography.bodyMedium, color = Soft)
}

@Composable
private fun EditDialog(
    title: String,
    text: String,
    label: String,
    initial: String,
    number: Boolean = false,
    check: (String) -> String? = { null },
    onSave: (String) -> Unit,
    onClose: () -> Unit,
) {
    // everything selected, so typing replaces the old value
    var value by rememberSaveable(stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue(initial, TextRange(0, initial.length)))
    }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    val save = {
        val text = value.text.trim()
        error = check(text)
        if (error == null) {
            onSave(text)
            onClose()
        }
    }
    AlertDialog(
        onDismissRequest = onClose,
        containerColor = Surface,
        title = { Text(title, style = MaterialTheme.typography.titleLarge) },
        text = {
            Column {
                Text(text, style = MaterialTheme.typography.bodyMedium, color = Muted, modifier = Modifier.padding(bottom = 14.dp))
                OutlinedTextField(
                    value = value,
                    onValueChange = {
                        if (!number || it.text.length <= 5 && it.text.all(Char::isDigit)) value = it
                        error = null
                    },
                    label = { Text(label) },
                    singleLine = true,
                    isError = error != null,
                    supportingText = error?.let { { Text(it) } },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = if (number) KeyboardType.Number else KeyboardType.Ascii,
                        autoCorrectEnabled = false,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(onDone = { save() }),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = Color.White, focusedLabelColor = Color.White, cursorColor = Color.White,
                    ),
                    modifier = Modifier.fillMaxWidth().focusRequester(focus),
                )
            }
        },
        confirmButton = { DialogButton("Save", save) },
        dismissButton = { DialogButton("Cancel", onClose) },
    )
}

@Composable
private fun DialogButton(text: String, onClick: () -> Unit) = TextButton(
    onClick = onClick, colors = ButtonDefaults.textButtonColors(contentColor = Color.White),
) { Text(text, style = MaterialTheme.typography.labelLarge) }
