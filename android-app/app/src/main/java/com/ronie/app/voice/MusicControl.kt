package com.ronie.app.voice

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import android.os.SystemClock
import android.view.KeyEvent
import kotlinx.coroutines.delay

/** "Friday, spiel Spotify": Spotify with the user's Liked Songs, plus pause/next/back via media keys. */
object MusicControl {
    private const val SPOTIFY = "com.spotify.music"

    suspend fun run(context: Context, action: String): String = when (action) {
        "play_favorites" -> playFavorites(context)
        "resume" -> key(context, KeyEvent.KEYCODE_MEDIA_PLAY).let { "weiter" }
        "pause" -> key(context, KeyEvent.KEYCODE_MEDIA_PAUSE).let { "pausiert" }
        "next" -> key(context, KeyEvent.KEYCODE_MEDIA_NEXT).let { "nächstes Lied" }
        "previous" -> key(context, KeyEvent.KEYCODE_MEDIA_PREVIOUS).let { "vorheriges Lied" }
        else -> "unbekannte Aktion $action"
    }

    private suspend fun playFavorites(context: Context): String {
        if (context.packageManager.getLaunchIntentForPackage(SPOTIFY) == null) return "Spotify ist nicht installiert"
        // Liked Songs; Spotify opens them but doesn't start, so press play once it is up.
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("spotify:collection:tracks"))
            .setPackage(SPOTIFY)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val opened = try { context.startActivity(intent); true } catch (e: Exception) {
            Diag.log("music: could not open Spotify (${e.message})"); false
        }
        delay(if (opened) 2500L else 300L)
        key(context, KeyEvent.KEYCODE_MEDIA_PLAY)
        return if (opened) "Spotify spielt deine Lieblingssongs" else "Spotify läuft weiter (öffnen war im Hintergrund nicht möglich)"
    }

    private fun key(context: Context, code: Int) {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val now = SystemClock.uptimeMillis()
        audio.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0))
        audio.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, code, 0))
    }
}
