package com.example.http_server.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.SdStorage
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.http_server.ui.theme.Soft
import com.example.http_server.util.Libraries
import com.example.http_server.util.MimeTypes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

private class Contents(val folders: List<Pair<File, Int>>, val videos: Int)

/** Walks through the phone's folders to choose the one to share. */
@Composable
fun FolderScreen(current: String, onChoose: (String) -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val volumes = remember { Libraries.volumes(context) }
    // null is the list of storages, which only exists if there is more than one
    var path by rememberSaveable {
        mutableStateOf(current.takeIf { File(it).isDirectory } ?: volumes.singleOrNull()?.root?.path)
    }
    val folder = path?.let(::File)

    val up = {
        when {
            folder == null -> onBack()
            volumes.none { it.root == folder } && folder.parentFile?.canRead() == true -> path = folder.parent
            volumes.size > 1 -> path = null
            else -> onBack()
        }
    }
    BackHandler(onBack = up)

    Scaffold(
        topBar = { ScreenBar(folder?.let { Libraries.nameOf(context, it) } ?: "Choose a storage", up) },
        bottomBar = {
            if (folder != null) BottomAction("Share this folder", { onChoose(folder.path) })
        },
    ) { inner ->
        if (folder == null) {
            Centered(Modifier.fillMaxSize().padding(inner)) {
                volumes.forEachIndexed { n, volume ->
                    ListRow(
                        volume.name, icon = if (n == 0) Icons.Rounded.PhoneAndroid else Icons.Rounded.SdStorage,
                        onClick = { path = volume.root.path },
                    )
                }
            }
            return@Scaffold
        }
        val contents by produceState<Contents?>(null, folder) {
            value = null
            value = withContext(Dispatchers.IO) { read(folder) }
        }
        Centered(Modifier.fillMaxSize().padding(inner)) {
            val here = contents ?: return@Centered
            LazyColumn {
                item {
                    Text(
                        when {
                            here.videos > 0 && here.folders.isEmpty() -> "${count(here.videos)} here."
                            here.videos > 0 -> "${count(here.videos)} here. Folders inside are shared too."
                            here.folders.isEmpty() -> "This folder is empty."
                            else -> "Folders inside the one you choose are shared too."
                        },
                        style = MaterialTheme.typography.bodyMedium, color = Soft,
                        modifier = Modifier.padding(horizontal = Side, vertical = 8.dp),
                    )
                }
                items(here.folders, key = { it.first.path }) { (dir, videos) ->
                    ListRow(
                        dir.name, value = if (videos > 0) count(videos) else null, icon = Icons.Rounded.Folder,
                        onClick = { path = dir.path },
                    )
                }
            }
        }
    }
}

private fun count(videos: Int) = if (videos == 1) "1 video" else "$videos videos"

private fun videosIn(folder: File) =
    folder.list { _, name -> !name.startsWith(".") && MimeTypes.isVideo(name) }?.size ?: 0

private fun read(folder: File) = Contents(
    folders = folder.listFiles { f -> f.isDirectory && !f.isHidden }.orEmpty()
        .sortedBy { it.name.lowercase() }.map { it to videosIn(it) },
    videos = videosIn(folder),
)
