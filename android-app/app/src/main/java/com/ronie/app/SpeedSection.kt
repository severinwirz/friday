package com.ronie.app

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.ronie.app.brain.BrainClient
import com.ronie.app.brain.BrainState
import com.ronie.app.ui.*
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

data class ModelSpeed(val model: String, val voiceMs: Int?, val voiceCount: Int, val testMs: Int?)

private fun parseSpeeds(r: JsonObject): Pair<List<ModelSpeed>, String> =
    r["models"]?.jsonArray.orEmpty().map {
        val o = it.jsonObject
        ModelSpeed(
            o["model"]!!.jsonPrimitive.content,
            o["voice_ms"]?.jsonPrimitive?.intOrNull,
            o["voice_count"]?.jsonPrimitive?.intOrNull ?: 0,
            o["test_ms"]?.jsonPrimitive?.intOrNull,
        )
    } to (r["active"]?.jsonPrimitive?.contentOrNull ?: "")

private fun seconds(ms: Int?): String = ms?.let { String.format(java.util.Locale.GERMAN, "%.1f s", it / 1000.0) } ?: "–"

/**
 * How fast Friday answers with each Gemini Live model: real answers of the last 14 days (from the end of your
 * sentence to Friday's first sound) and a test that times every model from the server. The test puts the
 * clearly fastest model first; the next conversation uses it.
 */
@Composable
fun SpeedSection(brain: BrainClient) {
    val scope = rememberCoroutineScope()
    val state by brain.state.collectAsState()
    val ink = Ronie.ink
    var speeds by remember { mutableStateOf<List<ModelSpeed>?>(null) }
    var active by remember { mutableStateOf("") }
    var testing by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<String?>(null) }

    suspend fun load() {
        try {
            val (list, first) = parseSpeeds(brain.request("latency.stats", buildJsonObject {}))
            speeds = list; active = first
        } catch (e: Exception) {
            note = "Antwortzeiten nicht geladen: ${e.message}"
        }
    }
    LaunchedEffect(state) { if (state == BrainState.Connected) load() }

    SectionLabel("Antwortzeit", "Aktualisieren") { scope.launch { load() } }
    GlowCard(Modifier.fillMaxWidth(), padding = 16.dp) {
        SettingRow(Icons.Outlined.Speed, "Wie schnell Friday antwortet",
            "Vom Ende deines Satzes bis Friday spricht. Median der letzten 14 Tage.")
        Spacer(Modifier.height(12.dp))
        val list = speeds
        if (list == null) {
            Note(if (state == BrainState.Connected) "Wird geladen…" else "Erscheint, sobald der Server online ist.")
        } else {
            list.forEachIndexed { i, m ->
                if (i > 0) HorizontalDivider(color = ink.line, modifier = Modifier.padding(vertical = 8.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Column(Modifier.weight(1f)) {
                        Text(m.model, style = MaterialTheme.typography.bodyMedium, color = ink.onCard)
                        Note(if (m.model == active) "In Gebrauch" else "Ersatz", color = if (m.model == active) ink.live else ink.onCard3)
                    }
                    Column(horizontalAlignment = androidx.compose.ui.Alignment.End) {
                        Text("Echt: ${seconds(m.voiceMs)}" + if (m.voiceCount > 0) " (${m.voiceCount})" else "",
                            style = MaterialTheme.typography.bodySmall, color = ink.onCard)
                        Note("Test: ${seconds(m.testMs)}")
                    }
                }
            }
        }
        Spacer(Modifier.height(14.dp))
        PillAction(if (testing) "Teste Modelle…" else "Testen & schnellstes wählen", {
            testing = true
            note = null
            scope.launch {
                note = try {
                    val r = brain.request("latency.test", buildJsonObject {}, timeoutMs = 240_000)
                    val (list, first) = parseSpeeds(r)
                    speeds = list; active = first
                    "Fertig. Friday nutzt jetzt $first (ab dem nächsten Gespräch)."
                } catch (e: Exception) {
                    "Test fehlgeschlagen: ${e.message}"
                } finally {
                    testing = false
                }
            }
        }, modifier = Modifier.fillMaxWidth(), icon = Icons.Outlined.Speed,
            enabled = !testing && state == BrainState.Connected, loading = testing)
        note?.let { Spacer(Modifier.height(8.dp)); Note(it) }
    }
}
