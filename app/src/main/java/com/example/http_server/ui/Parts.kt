package com.example.http_server.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.http_server.ui.theme.Accent
import com.example.http_server.ui.theme.Background
import com.example.http_server.ui.theme.Muted
import com.example.http_server.ui.theme.Raised
import com.example.http_server.ui.theme.Soft
import com.example.http_server.ui.theme.Surface
import com.example.http_server.ui.theme.Warning

/** Space between the content and the sides of the screen. */
val Side = 20.dp

/** Keeps lines readable on tablets and on a phone held sideways. */
val MaxWidth = 600.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScreenBar(title: String, onBack: () -> Unit, actions: @Composable () -> Unit = {}) = TopAppBar(
    title = { Text(title, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis) },
    navigationIcon = {
        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back") }
    },
    actions = { actions() },
    colors = TopAppBarDefaults.topAppBarColors(containerColor = Background, scrolledContainerColor = Background),
)

/** The one main action of a screen, always within reach of the thumb. */
@Composable
fun BottomAction(text: String, onClick: () -> Unit, quiet: Boolean = false, enabled: Boolean = true) {
    Surface(color = Background, modifier = Modifier.fillMaxWidth()) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.windowInsetsPadding(WindowInsets.navigationBars).padding(horizontal = Side, vertical = 14.dp),
        ) {
            Button(
                onClick = onClick,
                enabled = enabled,
                shape = RoundedCornerShape(10.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (quiet) Raised else Accent,
                    contentColor = Color.White,
                    disabledContainerColor = Raised,
                    disabledContentColor = Soft,
                ),
                modifier = Modifier.widthIn(max = MaxWidth - Side * 2).fillMaxWidth().heightIn(min = 54.dp),
            ) { Text(text, style = MaterialTheme.typography.labelLarge) }
        }
    }
}

/** Something that needs attention, and what to do about it. */
@Composable
fun Notice(title: String, text: String, action: String? = null, onAction: () -> Unit = {}) {
    Surface(color = Surface, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(start = 16.dp, top = 16.dp, end = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(Icons.Rounded.ErrorOutline, contentDescription = null, tint = Warning, modifier = Modifier.size(24.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(
                    text, style = MaterialTheme.typography.bodyMedium, color = Muted,
                    modifier = Modifier.padding(top = 2.dp, bottom = if (action == null) 16.dp else 4.dp),
                )
                if (action != null) {
                    TextButton(
                        onClick = onAction,
                        contentPadding = PaddingValues(horizontal = 12.dp),
                        colors = ButtonDefaults.textButtonColors(contentColor = Color.White),
                        // lines its label up with the text above
                        modifier = Modifier.offset(x = (-12).dp).padding(bottom = 4.dp),
                    ) { Text(action, style = MaterialTheme.typography.labelLarge) }
                }
            }
        }
    }
}

@Composable
fun Heading(text: String) = Text(
    text, style = MaterialTheme.typography.titleSmall, color = Soft,
    modifier = Modifier.fillMaxWidth().padding(start = Side, end = Side, top = 28.dp, bottom = 6.dp),
)

/** A setting or a folder: what it is, its value, and that it can be opened. */
@Composable
fun ListRow(
    title: String,
    value: String? = null,
    icon: ImageVector? = null,
    onClick: (() -> Unit)? = null,
    end: @Composable () -> Unit = {
        if (onClick != null) Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null, tint = Soft)
    },
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .heightIn(min = 60.dp)
            .padding(horizontal = Side, vertical = 10.dp),
    ) {
        if (icon != null) Icon(icon, contentDescription = null, tint = Muted)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (value != null) Text(value, style = MaterialTheme.typography.bodyMedium, color = Soft)
        }
        end()
    }
}

/** Centres a screen's content and limits its width. */
@Composable
fun Centered(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) = Column(
    horizontalAlignment = Alignment.CenterHorizontally, modifier = modifier.fillMaxWidth(),
) { Column(Modifier.widthIn(max = MaxWidth).fillMaxWidth(), content = content) }
