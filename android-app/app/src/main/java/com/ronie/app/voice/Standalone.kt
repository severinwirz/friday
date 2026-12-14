package com.ronie.app.voice

import android.content.Context
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Friday without a server: the phone talks to Gemini Live directly with the user's own Gemini API key.
 *
 * Used when this phone has a Gemini key saved and no server pairing. Then voice, the glasses camera and the phone
 * tools (timer, alarm, navigation, calls, calendar, music, photos, video, a small memory) work with nothing else to
 * set up. Food diary, history, web research, TV and laptop need the server (see docs/ANLEITUNG.md).
 * The key stays in this app's private storage on the phone and is only sent to Google.
 */
object Standalone {
    const val LIVE_URL =
        "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"

    /** Tried in order, like the server's live_models (config.py). */
    val MODELS = listOf("gemini-3.8-live", "gemini-3.1-flash-live-preview", "gemini-2.5-flash-native-audio-latest")
    private const val VOICE = "Charon"

    private fun prefs(c: Context) = c.getSharedPreferences("ronie", Context.MODE_PRIVATE)

    fun key(c: Context): String? = prefs(c).getString("gemini_key", null)?.trim()?.takeIf { it.isNotEmpty() }

    fun setKey(c: Context, key: String?) {
        prefs(c).edit().apply { if (key.isNullOrBlank()) remove("gemini_key") else putString("gemini_key", key.trim()) }.apply()
    }

    /** True when Friday runs without a server: a Gemini key is saved and no server is paired. */
    fun active(c: Context): Boolean = !prefs(c).contains("pairing") && key(c) != null

    /** Asks Google whether the key works (lists the models). Null = it works, else a short reason. Blocking: call off the main thread. */
    fun checkKey(key: String): String? = try {
        val http = OkHttpClient.Builder().callTimeout(15, TimeUnit.SECONDS).build()
        val request = Request.Builder()
            .url("https://generativelanguage.googleapis.com/v1beta/models?pageSize=1")
            .header("x-goog-api-key", key.trim())
            .build()
        http.newCall(request).execute().use { r ->
            when {
                r.isSuccessful -> null
                r.code == 400 || r.code == 401 || r.code == 403 -> "Google kennt diesen Schlüssel nicht. Prüfe, ob er ganz kopiert ist."
                else -> "Google antwortet mit Fehler ${r.code}. Versuch es gleich nochmals."
            }
        }
    } catch (e: Exception) {
        "Keine Verbindung zu Google: ${e.message ?: e.javaClass.simpleName}"
    }

    /** What the server's live.start would return: where to connect, with what, and Friday's instructions. */
    fun ready(c: Context, userName: String): JsonObject = buildJsonObject {
        put("token", key(c).orEmpty())
        put("url", LIVE_URL)
        put("auth", "key")
        put("config", buildJsonObject {
            put("mode", "assistant")
            put("models", buildJsonArray { MODELS.forEach { add(it) } })
            put("voice", VOICE)
            put("system", systemPrompt(c, userName))
            put("functions", functions(c))
            put("vocabulary", buildJsonArray { listOf("Friday", "Hey Friday", "Spotify", "WhatsApp").forEach { add(it) } })
        })
    }

    private fun functions(c: Context): JsonArray = runCatching {
        Json.parseToJsonElement(c.assets.open("standalone_tools.json").bufferedReader().use { it.readText() }).jsonArray
    }.getOrDefault(JsonArray(emptyList()))

    private fun systemPrompt(c: Context, userName: String): String {
        val now = SimpleDateFormat("EEEE d MMMM yyyy, HH:mm", Locale.ENGLISH).format(Date())
        val name = if (userName.isNotBlank()) " The user's name is $userName." else ""
        val memory = memories(c).joinToString("\n") { "- ${it.second}" }
        return buildString {
            append(PROMPT)
            append(" You have a man's voice. When this conversation started it was $now (${TimeZone.getDefault().id}).")
            append(name)
            if (memory.isNotEmpty()) append("\n\nWhat you know about the user (saved with remember):\n").append(memory)
        }
    }

    /** The tools only the server-less mode runs here: the clock and a small memory on the phone. */
    fun runTool(c: Context, name: String, args: JsonObject): JsonObject? {
        fun str(k: String) = args[k]?.jsonPrimitive?.content.orEmpty()
        return when (name) {
            "clock" -> JsonObject(mapOf("now" to JsonPrimitive(
                SimpleDateFormat("EEEE d MMMM yyyy, HH:mm", Locale.ENGLISH).format(Date()) + " (" + TimeZone.getDefault().id + ")")))
            "remember" -> {
                val text = str("text").trim()
                if (text.isEmpty()) return JsonObject(mapOf("error" to JsonPrimitive("nothing to remember")))
                saveMemories(c, memories(c) + (UUID.randomUUID().toString().take(8) to text))
                JsonObject(mapOf("result" to JsonPrimitive("saved")))
            }
            "recall" -> {
                val words = str("query").lowercase().split(Regex("\\W+")).filter { it.length > 2 }
                val hits = memories(c).filter { (_, t) -> words.isEmpty() || words.any { t.lowercase().contains(it) } }
                JsonObject(mapOf("memories" to buildJsonArray {
                    hits.takeLast(20).forEach { (id, t) -> addJsonObject { put("id", id); put("text", t) } }
                }))
            }
            "forget" -> {
                val id = str("id")
                val all = memories(c)
                if (id.isNotEmpty()) {
                    saveMemories(c, all.filterNot { it.first == id })
                    return JsonObject(mapOf("result" to JsonPrimitive("forgotten")))
                }
                val words = str("query").lowercase().split(Regex("\\W+")).filter { it.length > 2 }
                val hits = all.filter { (_, t) -> words.any { t.lowercase().contains(it) } }
                JsonObject(mapOf(
                    "matches" to buildJsonArray { hits.forEach { (i, t) -> addJsonObject { put("id", i); put("text", t) } } },
                    "note" to JsonPrimitive("Ask the user which one to forget, then call forget again with its id."),
                ))
            }
            else -> null
        }
    }

    private fun memories(c: Context): List<Pair<String, String>> = runCatching {
        Json.parseToJsonElement(prefs(c).getString("standalone_memory", "[]")!!).jsonArray.map {
            it.jsonObject["id"]!!.jsonPrimitive.content to it.jsonObject["text"]!!.jsonPrimitive.content
        }
    }.getOrDefault(emptyList())

    private fun saveMemories(c: Context, list: List<Pair<String, String>>) {
        val json = buildJsonArray { list.takeLast(200).forEach { (id, t) -> addJsonObject { put("id", id); put("text", t) } } }
        prefs(c).edit().putString("standalone_memory", json.toString()).apply()
    }

    private const val PROMPT =
        "You are Friday, a hands-free assistant speaking through the user's smart glasses. Everything you say is " +
        "heard through a voice, so talk the way a helpful friend talks. Keep replies to one to three short sentences " +
        "unless the user asks for more. Give the answer first, then at most one useful detail. No markdown, lists or " +
        "emojis. If you don't know, say so briefly instead of guessing. " +
        "Always reply in Standard German, written the Swiss way (ss, never ß), also when the user speaks Swiss German; " +
        "switch to English only when the user's whole latest message is in English. Always say 'du', never 'Sie'. " +
        "Use metric units, 24-hour time and day.month.year dates. " +
        "You are in a live voice conversation, so the user may interrupt you; stop and listen when they do. " +
        "People call you by name: Friday, Hey Friday or Okay Friday. If the user says only your name, don't reply; " +
        "wait for what they say next. Once they've called you it's a conversation: keep answering without needing your " +
        "name again. When the user ends it (tschüss, das wär's, nein danke), say only a very short goodbye such as " +
        "'Tschüss!'. Don't end answers with a question unless you truly need the answer. " +
        "If what you heard is unclear, background noise or sounds like another language, it wasn't meant for you: stay " +
        "quiet, or ask briefly ('Wie bitte?'). Say each thing once, in one language. Never read aloud notes, tool names " +
        "or field names. " +
        "You cannot see anything unless you call look, which takes a photo with the user's glasses. Whenever the user " +
        "asks about something in front of them (was isch das, lies das vor, welche Marke), call look for a fresh photo " +
        "every time, then say nothing until the photo arrives and answer only from what is in it. " +
        "When the user just wants a picture ('mach ein Foto'), call take_photo and say only 'Foto gespeichert.' " +
        "For a video call record_video with start, and with stop when they say 'Video stoppen'. " +
        "Phone: 'Timer 10 Minuten' -> set_timer; 'Wecker um 6' -> set_alarm (24h); 'navigier nach X' -> navigate; " +
        "'ruf X an' -> call_contact (if several match, ask which one); 'was steht heute an' -> calendar_events; " +
        "music ('spiel Musik', 'nächstes Lied', 'Pause') -> play_music; battery questions -> battery; the time or date " +
        "-> clock. When the user wants help while working with their hands ('schau mit', 'Live-Kamera'), call " +
        "live_camera with start and guide them step by step; stop it when they're done. " +
        "When the user asks you to remember something, call remember with one clear sentence; for something from the " +
        "past that isn't below, call recall before saying you don't know; to forget something, call forget. " +
        "You have no way to change anything except by calling these tools. Never say something is done before the " +
        "tool's result says so; if it returns an error, say so simply. You have no web access in this setup: for " +
        "news, scores, weather or prices say that you can't look that up right now."
}
