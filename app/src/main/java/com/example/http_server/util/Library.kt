package com.example.http_server.util

import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File

/** What there is to watch in the shared folder; [recent] are the newest films, newest first. */
data class Library(val videos: Int, val bytes: Long, val recent: List<File>)

/** The phone's own storage, a memory card or a USB drive. */
data class Volume(val name: String, val root: File)

object Libraries {

    suspend fun scan(root: File): Library {
        val videos = ArrayList<Pair<File, Long>>()
        var bytes = 0L
        val folders = ArrayDeque(listOf(root to 0))
        while (folders.isNotEmpty()) {
            currentCoroutineContext().ensureActive()
            val (folder, depth) = folders.removeLast()
            for (file in folder.listFiles().orEmpty()) {
                if (file.isHidden) continue
                if (file.isDirectory) {
                    // "Android" holds what other apps store for themselves
                    if (depth < MAX_DEPTH && !(depth == 0 && file.name == "Android")) folders += file to depth + 1
                } else if (MimeTypes.isVideo(file.name)) {
                    videos += file to file.lastModified()
                    bytes += file.length()
                }
            }
        }
        return Library(videos.size, bytes, videos.sortedByDescending { it.second }.take(RECENT).map { it.first })
    }

    fun volumes(context: Context): List<Volume> {
        val found = LinkedHashMap<String, Volume>()
        val main = Environment.getExternalStorageDirectory()
        found[main.path] = Volume("Phone storage", main)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            for (v in context.getSystemService(StorageManager::class.java).storageVolumes) {
                val root = v.directory ?: continue
                if (!v.isPrimary) found[root.path] = Volume(v.getDescription(context), root)
            }
        }
        // on older versions the app's own folder on each card shows where the card is
        for (dir in context.getExternalFilesDirs(null)) {
            val root = File(dir?.path?.substringBefore("/Android/") ?: continue)
            found.getOrPut(root.path) { Volume("Memory card", root) }
        }
        return found.values.filter { it.root.isDirectory }
    }

    /** What to call [folder]: its own name, or that of the storage it is the top of. */
    fun nameOf(context: Context, folder: File): String =
        volumes(context).firstOrNull { it.root == folder }?.name ?: folder.name.ifEmpty { folder.path }

    private const val MAX_DEPTH = 12
    private const val RECENT = 12
}

/** "The.Film.2020.1080p.BluRay.mkv" becomes "The Film". */
fun filmTitle(fileName: String): String {
    val name = fileName.substringBeforeLast('.').replace(Regex("[._]+"), " ").trim()
    val named = RELEASE_DETAILS.find(name)?.let { name.substring(0, it.range.first) } ?: name
    // a title can contain a year itself; the last one is when the film came out
    val title = YEAR.findAll(named).lastOrNull()?.let { named.substring(0, it.range.first) } ?: named
    return title.trim(' ', '-', '(', '[').ifEmpty { name }
}

private val YEAR = Regex("(?<=.)[ (\\[](19|20)\\d\\d(?=[ )\\]]|$)")
private val RELEASE_DETAILS = Regex(
    "(?<=.)[ (\\[]((2160|1080|720|576|480)[pi]|4k|uhd|blu-?ray|b[rd]rip|web-?(dl|rip)|hdtv|dvdrip|[xh] ?26[45]|hevc)\\b",
    RegexOption.IGNORE_CASE,
)

fun readableSize(bytes: Long): String = when {
    bytes >= 1_000_000_000_000 -> "%.1f TB".format(bytes / 1e12)
    bytes >= 10_000_000_000 -> "%.0f GB".format(bytes / 1e9)
    bytes >= 1_000_000_000 -> "%.1f GB".format(bytes / 1e9)
    else -> "%.0f MB".format(bytes / 1e6)
}
