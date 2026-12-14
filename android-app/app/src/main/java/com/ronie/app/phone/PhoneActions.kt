package com.ronie.app.phone

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.ContactsContract
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.ronie.app.voice.Diag
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Phone actions Friday runs by voice: timer, alarm, navigation, calls, calendar.
 * Opening another app from the background needs "Über anderen Apps einblenden" (Geräte → Handy-Funktionen).
 */
object PhoneActions {
    val PERMISSIONS = arrayOf(
        Manifest.permission.READ_CONTACTS,
        Manifest.permission.CALL_PHONE,
        Manifest.permission.READ_CALENDAR,
    )

    fun granted(context: Context, permission: String) =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    fun canOpenApps(context: Context) = Settings.canDrawOverlays(context)

    private const val OPEN_APPS_HINT =
        "Friday darf noch keine Apps öffnen. In der Friday-App unter Geräte → Handy-Funktionen auf 'Erlauben' tippen."

    private fun open(context: Context, intent: Intent): String? {
        if (!canOpenApps(context)) return OPEN_APPS_HINT
        return try {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            null
        } catch (e: Exception) {
            Diag.log("phone: ${intent.action} failed: ${e.message}")
            "Das ging nicht: ${e.message}"
        }
    }

    fun setTimer(context: Context, seconds: Int, label: String?): Map<String, String> {
        if (seconds <= 0) return mapOf("error" to "Dauer fehlt")
        val intent = Intent(AlarmClock.ACTION_SET_TIMER)
            .putExtra(AlarmClock.EXTRA_LENGTH, seconds)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        if (!label.isNullOrBlank()) intent.putExtra(AlarmClock.EXTRA_MESSAGE, label)
        return open(context, intent)?.let { mapOf("error" to it) } ?: mapOf("done" to "Timer ${seconds / 60} min ${seconds % 60} s gestellt")
    }

    fun setAlarm(context: Context, hour: Int, minute: Int, label: String?): Map<String, String> {
        if (hour !in 0..23 || minute !in 0..59) return mapOf("error" to "Ungültige Uhrzeit")
        val intent = Intent(AlarmClock.ACTION_SET_ALARM)
            .putExtra(AlarmClock.EXTRA_HOUR, hour)
            .putExtra(AlarmClock.EXTRA_MINUTES, minute)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        if (!label.isNullOrBlank()) intent.putExtra(AlarmClock.EXTRA_MESSAGE, label)
        return open(context, intent)?.let { mapOf("error" to it) }
            ?: mapOf("done" to "Wecker %02d:%02d gestellt".format(hour, minute))
    }

    /** mode: drive, walk, bike, transit. Google Maps starts navigation right away. */
    fun navigate(context: Context, destination: String, mode: String?): Map<String, String> {
        if (destination.isBlank()) return mapOf("error" to "Ziel fehlt")
        val travel = when (mode) { "walk" -> "walking"; "bike" -> "bicycling"; "transit" -> "transit"; else -> "driving" }
        val uri = Uri.parse("https://www.google.com/maps/dir/?api=1&destination=${Uri.encode(destination)}" +
            "&travelmode=$travel&dir_action=navigate")
        val intent = Intent(Intent.ACTION_VIEW, uri).setPackage("com.google.android.apps.maps")
        if (intent.resolveActivity(context.packageManager) == null) intent.setPackage(null)
        return open(context, intent)?.let { mapOf("error" to it) } ?: mapOf("done" to "Navigation nach $destination gestartet")
    }

    /** Calls only when exactly one contact matches; otherwise returns the candidates. */
    fun call(context: Context, name: String): Map<String, String> {
        if (!granted(context, Manifest.permission.READ_CONTACTS)) {
            return mapOf("error" to "Friday darf deine Kontakte noch nicht lesen (Geräte → Handy-Funktionen).")
        }
        val matches = linkedMapOf<String, String>() // contact name -> number
        context.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER,
                ContactsContract.CommonDataKinds.Phone.IS_SUPER_PRIMARY),
            "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ?", arrayOf("%${name.trim()}%"),
            "${ContactsContract.CommonDataKinds.Phone.IS_SUPER_PRIMARY} DESC",
        )?.use { c ->
            while (c.moveToNext()) {
                val n = c.getString(0) ?: continue
                if (n !in matches) matches[n] = c.getString(1) ?: continue
            }
        }
        val exact = matches.filterKeys { it.equals(name.trim(), ignoreCase = true) }
        val pick = if (exact.size == 1) exact else matches
        return when (pick.size) {
            0 -> mapOf("error" to "Keinen Kontakt '$name' gefunden")
            1 -> {
                val (who, number) = pick.entries.first()
                val direct = granted(context, Manifest.permission.CALL_PHONE)
                val intent = Intent(if (direct) Intent.ACTION_CALL else Intent.ACTION_DIAL, Uri.parse("tel:${Uri.encode(number)}"))
                open(context, intent)?.let { mapOf("error" to it) } ?: mapOf("done" to "Rufe $who an")
            }
            else -> mapOf("error" to "Mehrere passende Kontakte, frag nach welchem", "candidates" to pick.keys.take(6).joinToString("; "))
        }
    }

    /** range: today, tomorrow, week. */
    fun calendar(context: Context, range: String): Map<String, String> {
        if (!granted(context, Manifest.permission.READ_CALENDAR)) {
            return mapOf("error" to "Friday darf deinen Kalender noch nicht lesen (Geräte → Handy-Funktionen).")
        }
        val start = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
            if (range == "tomorrow") add(Calendar.DAY_OF_YEAR, 1)
        }
        val end = (start.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, if (range == "week") 7 else 1) }
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().also {
            android.content.ContentUris.appendId(it, start.timeInMillis)
            android.content.ContentUris.appendId(it, end.timeInMillis)
        }.build()
        val day = SimpleDateFormat("EEE d.M.", Locale.GERMAN)
        val time = SimpleDateFormat("HH:mm", Locale.GERMAN)
        val lines = mutableListOf<String>()
        context.contentResolver.query(
            uri,
            arrayOf(CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN, CalendarContract.Instances.END,
                CalendarContract.Instances.ALL_DAY, CalendarContract.Instances.EVENT_LOCATION),
            null, null, "${CalendarContract.Instances.BEGIN} ASC",
        )?.use { c ->
            while (c.moveToNext() && lines.size < 30) {
                val title = c.getString(0) ?: "(ohne Titel)"
                val begin = Date(c.getLong(1))
                val allDay = c.getInt(3) == 1
                val where = c.getString(4)?.takeIf { it.isNotBlank() }?.let { " @ $it" } ?: ""
                val whenText = if (allDay) "${day.format(begin)} ganztags" else "${day.format(begin)} ${time.format(begin)}–${time.format(Date(c.getLong(2)))}"
                lines += "$whenText $title$where"
            }
        }
        return mapOf("events" to if (lines.isEmpty()) "keine Termine" else lines.joinToString("; "))
    }
}
