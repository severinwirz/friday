package com.ronie.app.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.ronie.app.ui.GlowCard
import com.ronie.app.ui.GlowFrom
import com.ronie.app.ui.Glows
import com.ronie.app.ui.IconBadge
import com.ronie.app.ui.Note
import com.ronie.app.ui.PillAction
import com.ronie.app.ui.Ronie
import com.ronie.app.ui.SectionLabel
import com.ronie.app.ui.StatusPill
import kotlinx.coroutines.launch

/** Geräte → Google Home: grant access once, see what Friday can switch. */
@Composable
fun GoogleHomeSection() {
    val context = LocalContext.current
    val granted by HomeControl.granted.collectAsState()
    val things by HomeControl.things.collectAsState()
    val scope = rememberCoroutineScope()
    var message by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val ink = Ronie.ink

    LaunchedEffect(Unit) {
        runCatching { HomeControl.refresh(context) }.onFailure { message = "Google Home: ${it.message}" }
    }

    SectionLabel("Google Home")
    GlowCard(Modifier.fillMaxWidth(), glow = Glows.Ice, from = GlowFrom.TopRight, strength = if (granted == true) 0.55f else 0.25f) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            IconBadge(Icons.Outlined.Home)
            StatusPill(if (granted == true) "Verbunden" else "Nicht verbunden", ok = granted == true, warn = granted != true)
        }
        Spacer(Modifier.height(14.dp))
        Text("Smart Home", style = MaterialTheme.typography.titleLarge, color = ink.onCard)
        Text("„Friday, mach das Licht im Wohnzimmer aus“, „Heizung auf 21 Grad“.",
            style = MaterialTheme.typography.bodySmall, color = ink.onCard2)
        Spacer(Modifier.height(14.dp))
        PillAction(if (granted == true) "Geräte neu wählen" else "Zugriff erlauben", {
            busy = true
            scope.launch {
                message = runCatching { HomeControl.requestAccess(context) }.getOrElse { "Fehler: ${it.message}" }
                busy = false
            }
        }, Modifier.fillMaxWidth(), light = granted != true, icon = Icons.Outlined.Home, loading = busy)
        if (things.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                things.forEach { t ->
                    Text("${t.name}${if (t.room.isNotEmpty()) " · " + t.room else ""}",
                        style = MaterialTheme.typography.bodyMedium, color = ink.onCard)
                }
            }
        }
        if (message.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Note(message)
        }
    }
}
