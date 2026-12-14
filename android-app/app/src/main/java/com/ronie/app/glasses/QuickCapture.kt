package com.ronie.app.glasses

import android.content.ContentValues
import android.content.Context
import android.os.Environment
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** "Friday Foto" / "Friday Video": glasses photos and videos, saved straight to the phone's gallery (Bilder/Friday, Filme/Friday). */
object QuickCapture {
    /** Takes the photo and saves it; returns the file name. Throws with a readable message if it fails. */
    suspend fun photo(context: Context): String {
        val jpeg = GlassesCamera.takePhoto(maxSide = 4096)
        val name = "Friday_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(Date()) + ".jpg"
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Friday")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: error("Die Galerie ist nicht erreichbar")
        withContext(Dispatchers.IO) {
            resolver.openOutputStream(uri)?.use { it.write(jpeg) } ?: error("Das Foto liess sich nicht speichern")
        }
        values.clear()
        values.put(MediaStore.Images.Media.IS_PENDING, 0)
        resolver.update(uri, values, null, null)
        return name
    }

    /** Records until GlassesCamera.stopVideo() or 3 minutes, then saves it; returns the file name. */
    suspend fun video(context: Context, onStarted: () -> Unit = {}): String {
        val temp = File(context.cacheDir, "friday_video.mp4").apply { delete() }
        try {
            if (!GlassesCamera.recordVideo(temp, onStarted = onStarted) || temp.length() == 0L) {
                error("Es kam kein Bild von der Brille an")
            }
            val name = "Friday_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(Date()) + ".mp4"
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, name)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/Friday")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                ?: error("Die Galerie ist nicht erreichbar")
            withContext(Dispatchers.IO) {
                resolver.openOutputStream(uri)?.use { out -> temp.inputStream().use { it.copyTo(out) } }
                    ?: error("Das Video liess sich nicht speichern")
            }
            values.clear()
            values.put(MediaStore.Video.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            return name
        } finally {
            temp.delete()
        }
    }
}
