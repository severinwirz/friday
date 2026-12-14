package com.ronie.app.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.HelpOutline
import androidx.compose.material.icons.outlined.MenuBook
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.ronie.app.voice.Standalone

/** Geräte → Anleitung: the short how-to, right in the app, and the Gemini key when Friday runs without a server. */
@Composable
fun HelpSection(runSetup: () -> Unit) {
    val context = LocalContext.current
    val ink = Ronie.ink
    var open by remember { mutableStateOf(false) }
    val standalone = remember { Standalone.active(context) }

    SectionLabel("Anleitung", if (open) "Schliessen" else "Öffnen") { open = !open }
    GlowCard(Modifier.fillMaxWidth(), glow = Glows.Ice, from = GlowFrom.TopRight, strength = 0.35f, onClick = if (open) null else ({ open = true })) {
        IconBadge(Icons.Outlined.HelpOutline, bg = Color.Black.copy(alpha = 0.35f))
        Spacer(Modifier.height(14.dp))
        Text("So nutzt du Friday", style = MaterialTheme.typography.titleLarge, color = ink.onCard)
        Text(if (standalone) "Du nutzt Friday ohne Server, mit deinem eigenen Gemini-Schlüssel." else "Du nutzt Friday mit deinem eigenen Server.",
            style = MaterialTheme.typography.bodySmall, color = ink.onCard2)
        if (!open) return@GlowCard
        Spacer(Modifier.height(12.dp))
        STEPS.forEachIndexed { i, (title, text) ->
            Row(Modifier.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                DotNumber("${i + 1}", dot = 3.dp, color = ink.onCard)
                androidx.compose.foundation.layout.Column {
                    Text(title, style = MaterialTheme.typography.labelLarge, color = ink.onCard)
                    Text(text, style = MaterialTheme.typography.bodySmall, color = ink.onCard2)
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Text("Probier: \"Hey Friday, was sehe ich gerade?\", \"Timer 10 Minuten\", \"navigier nach Hause\", \"Friday Foto\", " +
            "\"merk dir, ich parke auf Ebene 3\". \"Friday Stopp\" oder \"Danke Friday\" beendet das Gespräch.",
            style = MaterialTheme.typography.bodySmall, color = ink.onCard2)
        Spacer(Modifier.height(14.dp))
        GhostPill("Ganze Anleitung im Browser", icon = Icons.Outlined.MenuBook, modifier = Modifier.fillMaxWidth(), onClick = {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(SETUP_GUIDE)))
        })
        if (standalone) {
            Spacer(Modifier.height(10.dp))
            GhostPill("Gemini-Schlüssel ändern", runSetup, Modifier.fillMaxWidth())
        }
    }
}

private val STEPS = listOf(
    "Gemini-Schlüssel" to "Gratis auf aistudio.google.com/apikey → Create API key. In der Einrichtung einfügen. Er bleibt auf dem Handy.",
    "Entwicklermodus in Meta AI" to "Meta AI App → Einstellungen → Informationen zur App → 5-mal auf die Versionsnummer tippen. Nötig für die Brillenkamera.",
    "Brille verbinden" to "Weiter unten bei Brille auf Brille verbinden tippen und Friday in der Meta AI App erlauben.",
    "Zuhören lassen" to "Weiter unten \"Mit meiner Brille starten\" einschalten. Dann wartet Friday im Hintergrund auf ihren Namen.",
    "Loslegen" to "Brille auf und \"Hey Friday\" sagen. Ein kurzer Ton heisst: Friday hört zu. Ohne Brille: Sprechknopf auf der Startseite.",
)
