package com.ronie.app.phone

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.ronie.app.ui.GlowCard
import com.ronie.app.ui.GlowFrom
import com.ronie.app.ui.Glows
import com.ronie.app.ui.IconBadge
import com.ronie.app.ui.PillAction
import com.ronie.app.ui.Ronie
import com.ronie.app.ui.SectionLabel
import com.ronie.app.ui.StatusPill
import kotlinx.coroutines.delay

/** Geräte → Handy-Funktionen: permissions for timer/alarm/navigation (open apps), calls, contacts, calendar. */
@Composable
fun PhoneSection() {
    val context = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { tick++ }
    LaunchedEffect(Unit) { while (true) { delay(2_000); tick++ } } // overlay permission returns without a result
    val ink = Ronie.ink

    val perms = remember(tick) { PhoneActions.PERMISSIONS.all { PhoneActions.granted(context, it) } }
    val overlay = remember(tick) { PhoneActions.canOpenApps(context) }
    val ok = perms && overlay

    SectionLabel("Handy-Funktionen")
    GlowCard(Modifier.fillMaxWidth(), glow = Glows.Ice, from = GlowFrom.TopRight, strength = if (ok) 0.5f else 0.25f) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            IconBadge(Icons.Outlined.PhoneAndroid)
            StatusPill(if (ok) "Bereit" else "Erlauben nötig", ok = ok, warn = !ok)
        }
        Spacer(Modifier.height(14.dp))
        Text("Timer, Wecker, Navigation, Anrufe, Kalender", style = MaterialTheme.typography.titleLarge, color = ink.onCard)
        Text("„Friday, Timer 10 Minuten“, „navigier nach Hause“, „ruf Diana an“, „was steht heute an?“",
            style = MaterialTheme.typography.bodySmall, color = ink.onCard2)
        Spacer(Modifier.height(6.dp))
        Text("Kontakte, Telefon, Kalender: ${if (perms) "erlaubt" else "fehlt"} · Apps öffnen: ${if (overlay) "erlaubt" else "fehlt"}",
            style = MaterialTheme.typography.bodySmall, color = ink.onCard2)
        if (!ok) {
            Spacer(Modifier.height(12.dp))
            PillAction("Erlauben", {
                if (!perms) ask.launch(PhoneActions.PERMISSIONS)
                else context.startActivity(
                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }, Modifier.fillMaxWidth(), light = true, icon = Icons.Outlined.PhoneAndroid)
        }
    }
}
