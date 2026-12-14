package com.ronie.app

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import com.ronie.app.brain.BrainClient
import com.ronie.app.voice.Diag
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Saves each day's Friday conversations as a Google Doc ("Friday Verlauf 2026-12-14") in the Drive folder
 * "Friday Verlauf". Uses only the drive.file scope: Friday sees nothing in Drive except the files it made itself.
 * The day's Doc is rewritten whenever new sentences came in; the brain stays the source.
 */
object DocsExport {
    private val SCOPE = Scope("https://www.googleapis.com/auth/drive.file")
    private const val PREFS = "docs_export"
    private const val FOLDER_NAME = "Friday Verlauf"
    private val http = OkHttpClient.Builder().callTimeout(60, TimeUnit.SECONDS).build()
    private val zone: ZoneId get() = ZoneId.systemDefault()

    class NeedsConsent(val intent: PendingIntent) : Exception("Google-Freigabe nötig")

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun enabled(context: Context) = prefs(context).getBoolean("enabled", false)
    fun setEnabled(context: Context, on: Boolean) = prefs(context).edit().putBoolean("enabled", on).apply()
    fun lastExport(context: Context): String = prefs(context).getString("last_export", "").orEmpty()

    private fun request() = AuthorizationRequest.builder().setRequestedScopes(listOf(SCOPE)).build()

    /** An access token, without asking once the user has agreed. Throws [NeedsConsent] the first time. */
    suspend fun token(context: Context): String {
        val result: AuthorizationResult = suspendCancellableCoroutine { cont ->
            Identity.getAuthorizationClient(context).authorize(request())
                .addOnSuccessListener { cont.resume(it) }
                .addOnFailureListener { cont.resumeWithException(it) }
        }
        if (result.hasResolution()) throw NeedsConsent(result.pendingIntent!!)
        return result.accessToken ?: throw IllegalStateException("Google hat kein Zugriffstoken geschickt")
    }

    /** The token from the consent screen's answer. */
    fun tokenFromConsent(context: Context, data: Intent?): String? = runCatching {
        Identity.getAuthorizationClient(context).getAuthorizationResultFromIntent(data).accessToken
    }.getOrNull()

    /**
     * Exports today and, until it has been saved once after midnight, yesterday. Skips a day whose newest
     * sentence was already saved. Returns how many Docs were written.
     */
    suspend fun run(context: Context, brain: BrainClient, token: String? = null): Int = withContext(Dispatchers.IO) {
        val today = LocalDate.now(zone)
        val access = token ?: token(context)
        var written = 0
        for (day in listOf(today.minusDays(1), today)) {
            if (exportDay(context, brain, access, day)) written++
        }
        if (written > 0) {
            prefs(context).edit().putString("last_export",
                java.time.LocalTime.now(zone).format(DateTimeFormatter.ofPattern("HH:mm")) + " Uhr").apply()
        }
        written
    }

    private suspend fun exportDay(context: Context, brain: BrainClient, token: String, day: LocalDate): Boolean {
        val start = day.atStartOfDay(zone).toEpochSecond().toDouble()
        val end = day.plusDays(1).atStartOfDay(zone).toEpochSecond().toDouble()
        val r = brain.request("history.list", buildJsonObject {
            put("after", start); put("before", end); put("limit", 50)
        })
        val convs = r["conversations"]?.jsonArray.orEmpty().map { it.jsonObject }.reversed() // oldest first
        if (convs.isEmpty()) return false
        val newest = convs.last()["end"]!!.jsonPrimitive.double
        val key = "saved_$day"
        if (prefs(context).getLong(key, 0L) >= newest.toLong()) return false // nothing new since the last save

        val html = buildString {
            append("<html><body><h1>Friday · ").append(day.format(DateTimeFormatter.ofPattern("EEEE, d. MMMM yyyy", Locale.GERMAN))).append("</h1>")
            convs.forEach { c ->
                append("<h2>").append(clock(c["start"]!!.jsonPrimitive.double)).append(" Uhr</h2>")
                c["turns"]!!.jsonArray.forEach { t ->
                    val o = t.jsonObject
                    val who = if (o["role"]!!.jsonPrimitive.content == "user") "Du" else "Friday"
                    append("<p><b>").append(who).append("</b> <span style=\"color:#888\">")
                        .append(clock(o["ts"]!!.jsonPrimitive.double)).append("</span><br>")
                        .append(escape(o["text"]!!.jsonPrimitive.content)).append("</p>")
                }
            }
            append("</body></html>")
        }
        upload(context, token, "Friday Verlauf $day", "doc_$day", html)
        prefs(context).edit().putLong(key, newest.toLong()).apply()
        Diag.log("docs export: $day saved (${convs.size} conversations)")
        return true
    }

    private fun clock(ts: Double) = Instant.ofEpochMilli((ts * 1000).toLong()).atZone(zone).format(DateTimeFormatter.ofPattern("HH:mm"))

    private fun escape(text: String) = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\n", "<br>")

    /** Rewrites the Doc saved under [idKey], or creates it in the folder (again, if it was deleted in Drive). */
    private fun upload(context: Context, token: String, name: String, idKey: String, html: String) {
        val htmlType = "text/html; charset=utf-8".toMediaType()
        prefs(context).getString(idKey, null)?.let { id ->
            val req = Request.Builder()
                .url("https://www.googleapis.com/upload/drive/v3/files/$id?uploadType=media")
                .header("Authorization", "Bearer $token")
                .patch(html.toRequestBody(htmlType))
                .build()
            http.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) return
                if (resp.code != 404) throw IllegalStateException("Google Drive: ${resp.code} ${resp.body?.string()?.take(200)}")
            }
        }
        val folder = folder(context, token)
        val meta = buildJsonObject {
            put("name", name)
            put("mimeType", "application/vnd.google-apps.document")
            put("parents", kotlinx.serialization.json.JsonArray(listOf(kotlinx.serialization.json.JsonPrimitive(folder))))
        }
        val boundary = "friday${System.nanoTime()}"
        val body = "--$boundary\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n$meta\r\n" +
            "--$boundary\r\nContent-Type: text/html; charset=UTF-8\r\n\r\n$html\r\n--$boundary--"
        val req = Request.Builder()
            .url("https://www.googleapis.com/upload/drive/v3/files?uploadType=multipart&fields=id")
            .header("Authorization", "Bearer $token")
            .post(body.toRequestBody("multipart/related; boundary=$boundary".toMediaType()))
            .build()
        val id = http.newCall(req).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw IllegalStateException("Google Drive: ${resp.code} ${text.take(200)}")
            Json.parseToJsonElement(text).jsonObject["id"]!!.jsonPrimitive.content
        }
        prefs(context).edit().putString(idKey, id).apply()
    }

    /** The "Friday Verlauf" folder Friday made; made again if it's gone. */
    private fun folder(context: Context, token: String): String {
        prefs(context).getString("folder", null)?.let { id ->
            val check = Request.Builder().url("https://www.googleapis.com/drive/v3/files/$id?fields=id,trashed")
                .header("Authorization", "Bearer $token").build()
            http.newCall(check).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                if (resp.isSuccessful && !text.contains("\"trashed\": true")) return id
            }
        }
        val meta = buildJsonObject { put("name", FOLDER_NAME); put("mimeType", "application/vnd.google-apps.folder") }
        val req = Request.Builder().url("https://www.googleapis.com/drive/v3/files?fields=id")
            .header("Authorization", "Bearer $token")
            .post(meta.toString().toRequestBody("application/json".toMediaType()))
            .build()
        val id = http.newCall(req).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw IllegalStateException("Google Drive: ${resp.code} ${text.take(200)}")
            Json.parseToJsonElement(text).jsonObject["id"]!!.jsonPrimitive.content
        }
        prefs(context).edit().putString("folder", id).apply()
        return id
    }
}
