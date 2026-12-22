package com.example.http_server.ui

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.widthIn
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.http_server.ui.theme.Muted
import com.example.http_server.ui.theme.Soft

@Composable
fun LogScreen(viewModel: ServerViewModel, onBack: () -> Unit) {
    val log by viewModel.log.collectAsStateWithLifecycle()
    val clipboard = LocalContext.current.getSystemService(ClipboardManager::class.java)
    Scaffold(
        topBar = {
            ScreenBar("Log", onBack) {
                if (log.isNotEmpty()) {
                    IconButton(onClick = {
                        clipboard.setPrimaryClip(ClipData.newPlainText("Log", log.joinToString("\n") { "${it.time} ${it.message}" }))
                    }) { Icon(Icons.Rounded.ContentCopy, contentDescription = "Copy the log") }
                    IconButton(onClick = viewModel::clearLog) {
                        Icon(Icons.Rounded.DeleteOutline, contentDescription = "Clear the log")
                    }
                }
            }
        },
    ) { inner ->
        if (log.isEmpty()) {
            Text(
                "Nothing has happened yet. Start sharing, and every request from the TV appears here.",
                style = MaterialTheme.typography.bodyLarge, color = Muted,
                modifier = Modifier.padding(inner).padding(Side),
            )
            return@Scaffold
        }
        LazyColumn(Modifier.fillMaxSize().padding(inner), contentPadding = PaddingValues(horizontal = Side, vertical = 8.dp)) {
            items(log.asReversed()) { entry ->
                // digits of equal width keep the times in one column
                val style: TextStyle = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum")
                Row(Modifier.padding(vertical = 5.dp)) {
                    Text(entry.time, style = style, color = Soft, modifier = Modifier.widthIn(min = 72.dp).padding(end = 12.dp))
                    Text(entry.message, style = style)
                }
            }
        }
    }
}
