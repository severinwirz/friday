package com.ronie.app

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ronie.app.brain.BrainClient
import com.ronie.app.brain.BrainState
import com.ronie.app.ui.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

data class HistoryTurn(val role: String, val text: String, val ts: Double)
data class Conversation(val start: Double, val end: Double, val turns: List<HistoryTurn>)

private val zone: ZoneId get() = ZoneId.systemDefault()
private val timeFmt = DateTimeFormatter.ofPattern("HH:mm", Locale.GERMAN)
private val dayFmt = DateTimeFormatter.ofPattern("EEEE, d. MMMM yyyy", Locale.GERMAN)

private fun localDate(ts: Double): LocalDate = Instant.ofEpochMilli((ts * 1000).toLong()).atZone(zone).toLocalDate()
private fun clock(ts: Double): String = Instant.ofEpochMilli((ts * 1000).toLong()).atZone(zone).format(timeFmt)

private fun dayLabel(day: LocalDate): String {
    val today = LocalDate.now(zone)
    return when (day) {
        today -> "Heute"
        today.minusDays(1) -> "Gestern"
        else -> day.format(dayFmt)
    }
}

/**
 * Every past conversation with Friday, newest first, grouped by day (like the chat list in the Gemini app).
 * The brain keeps each sentence of every voice and app conversation; this only reads them.
 */
@Composable
fun HistoryScreen(brain: BrainClient, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    val state by brain.state.collectAsState()
    val ink = Ronie.ink
    var items by remember { mutableStateOf<List<Conversation>?>(null) }
    var nextBefore by remember { mutableStateOf<Double?>(null) }
    var query by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var open by remember { mutableStateOf<Double?>(null) } // start of the conversation shown in full

    suspend fun load(more: Boolean) {
        loading = true
        try {
            val r = brain.request("history.list", buildJsonObject {
                put("query", query.trim())
                put("limit", 20)
                if (more) nextBefore?.let { put("before", it) }
            })
            val page = r["conversations"]?.jsonArray.orEmpty().map { c ->
                val o = c.jsonObject
                Conversation(
                    start = o["start"]!!.jsonPrimitive.double,
                    end = o["end"]!!.jsonPrimitive.double,
                    turns = o["turns"]!!.jsonArray.map { t ->
                        val to = t.jsonObject
                        HistoryTurn(to["role"]!!.jsonPrimitive.content, to["text"]!!.jsonPrimitive.content, to["ts"]!!.jsonPrimitive.double)
                    },
                )
            }
            items = if (more) items.orEmpty() + page else page
            nextBefore = r["next_before"]?.jsonPrimitive?.doubleOrNull
            error = null
        } catch (e: Exception) {
            error = "Konnte den Verlauf nicht laden: ${e.message}"
        } finally {
            loading = false
        }
    }

    LaunchedEffect(state) { if (state == BrainState.Connected && items == null) load(false) }
    // Search as you type, a moment after the last key.
    LaunchedEffect(query) {
        if (state != BrainState.Connected) return@LaunchedEffect
        delay(350)
        load(false)
    }

    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        GhostPill("Zurück", onBack, icon = Icons.AutoMirrored.Outlined.ArrowBack)
    }
    ScreenTitle("Verlauf", "Alle Gespräche mit Friday, gespeichert auf deinem Server.")
    DocsExportCard(brain)
    RField(query, { query = it }, "Gespräche durchsuchen", leading = Icons.Outlined.Search)
    error?.let { Note(it) }

    val all = items
    when {
        all == null -> Note(if (state == BrainState.Connected) "Wird geladen…" else "Der Verlauf erscheint, sobald der Server online ist.")
        all.isEmpty() -> Note(if (query.isBlank()) "Noch keine Gespräche. Sag \"Friday\" und leg los." else "Nichts gefunden.")
        else -> {
            all.groupBy { localDate(it.start) }.forEach { (day, convs) ->
                SectionLabel(dayLabel(day))
                convs.forEach { c ->
                    val expanded = open == c.start
                    GlowCard(Modifier.fillMaxWidth(), padding = 16.dp, onClick = { open = if (expanded) null else c.start }) {
                        val first = c.turns.firstOrNull { it.role == "user" } ?: c.turns.first()
                        Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                            MonoLabel(if (c.end - c.start < 60) clock(c.start) else "${clock(c.start)} – ${clock(c.end)}")
                            Note("${c.turns.size} ${if (c.turns.size == 1) "Satz" else "Sätze"}")
                        }
                        Spacer(Modifier.height(6.dp))
                        if (!expanded) {
                            Text(first.text, style = MaterialTheme.typography.bodyLarge, color = ink.onCard,
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                        } else {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                c.turns.forEach { t -> TurnBubble(t) }
                            }
                        }
                    }
                }
            }
            if (nextBefore != null) {
                PillAction("Ältere laden", { scope.launch { load(true) } }, modifier = Modifier.fillMaxWidth(),
                    icon = Icons.Outlined.History, enabled = !loading, loading = loading)
            }
        }
    }
}

@Composable
private fun TurnBubble(t: HistoryTurn) {
    val ink = Ronie.ink
    val you = t.role == "user"
    Column(Modifier.fillMaxWidth()) {
        Note((if (you) "Du" else "Friday") + " · " + clock(t.ts), color = ink.onCard3)
        Spacer(Modifier.height(2.dp))
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = if (you) ink.raised else ink.card,
            modifier = Modifier.clip(RoundedCornerShape(14.dp)),
        ) {
            Text(t.text, style = MaterialTheme.typography.bodyMedium, color = ink.onCard,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp))
        }
    }
}

/** "Täglich als Google Doc speichern": asks Google once for access to Friday's own Drive files, then saves right away. */
@Composable
private fun DocsExportCard(brain: BrainClient) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var on by remember { mutableStateOf(DocsExport.enabled(context)) }
    var note by remember { mutableStateOf(DocsExport.lastExport(context).takeIf { it.isNotEmpty() }?.let { "Zuletzt gespeichert: $it" }) }
    var busy by remember { mutableStateOf(false) }

    suspend fun exportNow(token: String?) {
        busy = true
        note = try {
            val n = DocsExport.run(context, brain, token)
            DocsExport.setEnabled(context, true)
            on = true
            if (n > 0) "Gespeichert in Google Drive, Ordner \"Friday Verlauf\"." else "Schon aktuell."
        } catch (e: DocsExport.NeedsConsent) {
            throw e
        } catch (e: Exception) {
            "Speichern fehlgeschlagen: ${e.message}"
        } finally {
            busy = false
        }
    }

    val consent = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        val token = DocsExport.tokenFromConsent(context, result.data)
        if (token == null) {
            note = "Google hat den Zugriff nicht freigegeben."
            return@rememberLauncherForActivityResult
        }
        scope.launch { exportNow(token) }
    }

    fun start() {
        scope.launch {
            try {
                exportNow(null)
            } catch (e: DocsExport.NeedsConsent) {
                busy = false
                consent.launch(IntentSenderRequest.Builder(e.intent.intentSender).build())
            }
        }
    }

    GlowCard(Modifier.fillMaxWidth(), padding = 16.dp) {
        SettingRow(Icons.Outlined.Description, "Täglich als Google Doc speichern",
            "Jeder Tag ein Doc in deinem Google Drive, Ordner \"Friday Verlauf\". Alle 30 Minuten aktualisiert.") {
            RSwitch(on, { want ->
                if (want) start() else { DocsExport.setEnabled(context, false); on = false; note = null }
            }, enabled = !busy)
        }
        if (on) {
            Spacer(Modifier.height(10.dp))
            GhostPill(if (busy) "Speichere…" else "Jetzt speichern", { start() }, enabled = !busy, icon = Icons.Outlined.CloudUpload)
        }
        note?.let { Spacer(Modifier.height(8.dp)); Note(it) }
    }
}
