package com.cadence.app.source

import android.content.ContentResolver
import android.os.Build
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import com.cadence.app.playback.QueuedSong

/**
 * Queries MediaStore.Audio.Media on Android 10+ (Q/API 29+) for local audio files.
 * Returns a simple list of [QueuedSong] with needsResolution=false.
 *
 * The projection used is: _ID, TITLE, ARTIST, DURATION, DATA.
 * Results are mapped to [QueuedSong] instances with the appropriate local URI.
 */
object LocalMusicSource {

    @RequiresApi(Build.VERSION_CODES.Q)
    fun queryLocalSongs(resolver: ContentResolver): List<QueuedSong> {
        val cursor = resolver.query(
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
            arrayOf(
                MediaStore.Audio.Media._ID,
                MediaStore.Audio.Media.TITLE,
                MediaStore.Audio.Media.ARTIST,
                MediaStore.Audio.Media.DURATION,
                MediaStore.Audio.Media.DATA
            ),
            null,
            null,
            null
        ) ?: return emptyList()

        return try {
            val ids = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
            val titles = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
            val artists = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
            val durations = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
            val data = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DATA)

            val result = mutableListOf<QueuedSong>()
            while (cursor.moveToNext()) {
                val title = if (titles >= 0) cursor.getString(titles) else ""
                val artist = if (artists >= 0) cursor.getString(artists) else ""
                val duration = if (durations >= 0) cursor.getLong(durations) else 0L
                val path = if (data >= 0) cursor.getString(data) else null
                val id = cursor.getString(ids)

                result.add(QueuedSong(
                    id = id,
                    title = title.ifEmpty { "Untitled" },
                    artist = artist.ifEmpty { "Unknown Artist" },
                    durationMs = duration.toInt(),
                    localUri = path,
                    needsResolution = false
                ))
            }
            result
        } finally {
            cursor.close()
        }
    }
}
