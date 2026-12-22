package com.example.http_server.util

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LibraryTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun titlesLeaveOutReleaseDetails() {
        mapOf(
            "The.Film.2020.1080p.BluRay.DTS.x264.mkv" to "The Film",
            "Film (1999).mp4" to "Film",
            "Some_Show.S01E02.720p.WEB-DL.mkv" to "Some Show S01E02",
            "2012.2009.1080p.mkv" to "2012",
            "1917.mkv" to "1917",
            "2001 A Space Odyssey.mkv" to "2001 A Space Odyssey",
            "Blade Runner 2049 (2017) 4K HDR.mkv" to "Blade Runner 2049",
            "My holiday.mp4" to "My holiday",
            "VID_20260101_101500.mp4" to "VID 20260101 101500",
            "Мой фильм.2020.mkv" to "Мой фильм",
        ).forEach { (name, title) -> assertEquals(title, filmTitle(name)) }
    }

    @Test
    fun countsVideosInAllFoldersButNotOtherAppsOrHiddenOnes() = runBlocking {
        fun file(path: String, size: Int, modified: Long) = File(folder.root, path).run {
            parentFile!!.mkdirs(); writeBytes(ByteArray(size)); setLastModified(modified); this
        }
        val old = file("Movies/old.mkv", 10, 1_000_000)
        val new = file("Movies/Shows/One/new.mp4", 20, 3_000_000)
        file("Movies/readme.txt", 5, 1_000_000)
        file("Android/data/app/cached.mp4", 40, 4_000_000)
        file("Movies/.trash/gone.mp4", 80, 5_000_000)
        val found = Libraries.scan(folder.root)
        assertEquals(2, found.videos)
        assertEquals(30L, found.bytes)
        assertEquals(listOf(new, old), found.recent)
    }
}
