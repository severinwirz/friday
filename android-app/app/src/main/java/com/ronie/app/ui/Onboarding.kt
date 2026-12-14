package com.ronie.app.ui

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import com.meta.wearable.dat.core.types.RegistrationState
import com.ronie.app.brain.BrainClient
import com.ronie.app.brain.BrainState
import com.ronie.app.glasses.GlassesCamera
import com.ronie.app.voice.Standalone
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

const val SETUP_GUIDE = "https://github.com/severinwirz/friday-glasses/blob/main/docs/ANLEITUNG.md"
private const val GEMINI_KEYS = "https://aistudio.google.com/apikey"

/** Opens Google's QR scanner (Play services; no camera permission needed) and hands back what it read. */
fun scanPairingCode(context: Context, onCode: (String) -> Unit, onError: () -> Unit) {
    val options = GmsBarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build()
    GmsBarcodeScanning.getClient(context, options).startScan()
        .addOnSuccessListener { b -> b.rawValue?.let(onCode) }
        .addOnFailureListener { onError() }
}

private enum class Step { Welcome, Name, Server, Key, Pair, Gemini, Glasses, Done }

/**
 * First run: welcome, then either just your own Gemini key (no server), or your own server: pair with it (scan or
 * paste) and add the free Gemini key there. Then the glasses, done.
 * Everything here can also be changed later from the app's tabs; [onFinish] is called once at the end.
 */
@Composable
fun Onboarding(
    brain: BrainClient, pair: (String) -> Boolean, connectGlasses: () -> Unit,
    name: String, saveName: (String) -> Unit, onFinish: () -> Unit,
) {
    var step by remember { mutableStateOf(Step.Welcome) }
    var standalone by remember { mutableStateOf(false) } // chose "only my Gemini key" (no server)
    val state by brain.state.collectAsState()
    fun back(from: Step): Step = when {
        from == Step.Pair -> Step.Server
        from == Step.Glasses && standalone -> Step.Key
        else -> Step.entries[from.ordinal - 1]
    }
    BackHandler(enabled = step != Step.Welcome) { step = back(step) }

    Box(Modifier.fillMaxSize().background(Ronie.ink.page)) {
        AnimatedContent(step, transitionSpec = {
            // Forward slides in from the right, back from the left, like turning pages.
            val dir = if (targetState.ordinal > initialState.ordinal) 1 else -1
            (fadeIn(tween(360, 80, EaseOutSoft)) + slideInHorizontally(tween(480, easing = EaseOutSoft)) { it / 6 * dir })
                .togetherWith(fadeOut(tween(180)) + slideOutHorizontally(tween(300)) { -it / 10 * dir })
        }, label = "step") { s ->
            RevealScope {
            Column(Modifier.fillMaxSize().systemBarsPadding().padding(horizontal = 20.dp).verticalScroll(rememberScrollState())) {
                if (s != Step.Welcome && s != Step.Done) StepHeader(s.ordinal, Step.entries.size - 2) { step = back(s) }
                when (s) {
                    Step.Welcome -> Welcome { step = Step.Name }
                    Step.Name -> NameStep(name) { saveName(it); step = Step.Server }
                    Step.Server -> ServerStep(
                        onKeyOnly = { standalone = true; step = Step.Key },
                        onServer = { standalone = false; step = Step.Pair },
                    )
                    Step.Key -> KeyStep { step = Step.Glasses }
                    Step.Pair -> PairStep(state, pair) { step = Step.Gemini }
                    Step.Gemini -> GeminiStep(brain, state) { step = Step.Glasses }
                    Step.Glasses -> GlassesStep(connectGlasses) { step = Step.Done }
                    Step.Done -> DoneStep(onFinish)
                }
                Spacer(Modifier.height(32.dp))
            }
            }
        }
    }
}

@Composable
private fun StepHeader(index: Int, total: Int, onBack: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 20.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        RoundIcon(Icons.AutoMirrored.Outlined.ArrowBack, "Zurück", onBack)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            repeat(total) { i ->
                val on = i < index
                val w by animateDpAsState(if (i == index - 1) 22.dp else 6.dp, spring(dampingRatio = 0.7f, stiffness = 400f), label = "dotW")
                val c by animateColorAsState(if (on) Ronie.ink.onCard else Ronie.ink.line, tween(300), label = "dotC")
                Box(Modifier.size(width = w, height = 6.dp).clip(CircleShape).background(c))
            }
        }
        Spacer(Modifier.size(48.dp))
    }
}

@Composable
private fun Title(text: String, sub: String) {
    Text(text, style = MaterialTheme.typography.displaySmall, color = Ronie.ink.onCard, modifier = Modifier.reveal())
    Spacer(Modifier.height(10.dp))
    Text(sub, style = MaterialTheme.typography.bodyLarge, color = Ronie.ink.onCard2, modifier = Modifier.reveal())
    Spacer(Modifier.height(28.dp))
}

/** The breathing glow orb, used on the welcome and done screens. */
@Composable
fun GlowOrb(glow: Glow, modifier: Modifier = Modifier, breathing: Boolean = true) {
    val t = rememberInfiniteTransition(label = "orb")
    val k by t.animateFloat(0.82f, if (breathing) 1f else 0.82f, infiniteRepeatable(tween(2400), RepeatMode.Reverse), label = "k")
    Box(modifier.drawBehind {
        val r = size.minDimension / 2 * k
        drawCircle(Brush.radialGradient(
            0f to glow.core, 0.35f to glow.edge, 0.7f to glow.edge.copy(alpha = 0.25f), 1f to Color.Transparent,
            center = Offset(size.width / 2, size.height / 2), radius = r,
        ), radius = r)
    })
}

@Composable
private fun Welcome(onNext: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 24.dp), horizontalAlignment = Alignment.Start) {
        Box(Modifier.fillMaxWidth().height(340.dp), contentAlignment = Alignment.Center) {
            GlowOrb(Glows.Magenta, Modifier.fillMaxSize())
        }
        Spacer(Modifier.height(16.dp))
        Text(buildAnnotatedString {
            append("Friday")
            withStyle(SpanStyle(color = Ronie.ink.live)) { append(".") }
        }, style = MaterialTheme.typography.displayLarge, color = Ronie.ink.onCard)
        Spacer(Modifier.height(8.dp))
        Text("Deine Ray-Ban Meta, endlich richtig smart.", style = MaterialTheme.typography.headlineSmall, color = Ronie.ink.onCard)
        Spacer(Modifier.height(12.dp))
        Text("Die Einrichtung dauert ein paar Minuten. Du brauchst nur einen Gratis-Schlüssel von Google Gemini und deine Brille. Ein eigener Server ist freiwillig.",
            style = MaterialTheme.typography.bodyLarge, color = Ronie.ink.onCard2)
        Spacer(Modifier.height(32.dp))
        PillAction("Los geht's", onNext, Modifier.fillMaxWidth(), light = true)
    }
}

@Composable
private fun NameStep(saved: String, onNext: (String) -> Unit) {
    var name by remember { mutableStateOf(saved) }
    Title("Wie soll Friday dich nennen?", "So begrüsst dich Friday auf der Startseite. Der Name bleibt auf diesem Handy.")
    RField(name, { name = it }, "Dein Vorname", leading = Icons.Outlined.Person)
    Spacer(Modifier.height(16.dp))
    PillAction("Weiter", { onNext(name) }, Modifier.fillMaxWidth(), light = true, enabled = name.isNotBlank())
    Spacer(Modifier.height(10.dp))
    GhostPill("Überspringen", { onNext("") }, Modifier.fillMaxWidth())
}

@Composable
private fun ServerStep(onKeyOnly: () -> Unit, onServer: () -> Unit) {
    val context = LocalContext.current
    Title("Wie willst du Friday nutzen?", "Am einfachsten nur mit deinem eigenen Gemini-Schlüssel. Mit einem eigenen Server kann Friday mehr, zum Beispiel Ernährungstagebuch, Verlauf, Websuche, TV und Laptop.")
    GlowCard(Modifier.fillMaxWidth(), glow = Glows.Mint, from = GlowFrom.TopRight, onClick = onKeyOnly) {
        IconBadge(Icons.Outlined.Key, bg = Color.Black.copy(alpha = 0.35f))
        Spacer(Modifier.height(18.dp))
        Text("Nur mit Gemini-Schlüssel", style = MaterialTheme.typography.titleLarge, color = Ronie.ink.onCard)
        Text("Empfohlen. Kein Server nötig: Sprache, Brillenkamera, Timer, Anrufe, Navigation, Musik und ein kleines Gedächtnis auf dem Handy.",
            style = MaterialTheme.typography.bodyMedium, color = Ronie.ink.onCard2)
    }
    Spacer(Modifier.height(12.dp))
    GlowCard(Modifier.fillMaxWidth(), glow = Glows.Violet, from = GlowFrom.BottomLeft, strength = 0.8f, onClick = onServer) {
        IconBadge(Icons.Outlined.CloudDone, bg = Color.Black.copy(alpha = 0.35f))
        Spacer(Modifier.height(18.dp))
        Text("Mit eigenem Server", style = MaterialTheme.typography.titleLarge, color = Ronie.ink.onCard)
        Text("Ich habe einen Pairing-Code oder QR-Code von meinem Friday-Server.", style = MaterialTheme.typography.bodyMedium, color = Ronie.ink.onCard2)
    }
    Spacer(Modifier.height(12.dp))
    GhostPill("Anleitung öffnen", icon = Icons.Outlined.MenuBook, modifier = Modifier.fillMaxWidth(),
        onClick = { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(SETUP_GUIDE))) })
}

@Composable
private fun KeyStep(onNext: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var key by remember { mutableStateOf("") }
    var saved by remember { mutableStateOf(Standalone.key(context) != null) }
    var checking by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    Title("Dein Gemini-Schlüssel.", "Friday spricht über Google Gemini. Der Schlüssel ist gratis und dauert eine Minute. Er bleibt auf diesem Handy und geht nur an Google.")

    GlowCard(Modifier.fillMaxWidth(), glow = if (saved) Glows.Mint else Glows.Ice, from = GlowFrom.TopRight) {
        StatusPill(if (saved) "Gemini bereit" else "Noch kein Schlüssel", ok = saved, warn = !saved)
        Spacer(Modifier.height(16.dp))
        Text(if (saved) "Gemini ist bereit." else "So bekommst du ihn", style = MaterialTheme.typography.headlineMedium, color = Ronie.ink.onCard)
        if (!saved) {
            Spacer(Modifier.height(6.dp))
            Text("Öffne Google AI Studio, melde dich mit deinem Google-Konto an, tippe auf \"Create API key\", kopiere den Schlüssel und füge ihn hier ein.",
                style = MaterialTheme.typography.bodyMedium, color = Ronie.ink.onCard2)
        }
    }
    Spacer(Modifier.height(16.dp))
    if (saved) {
        PillAction("Weiter", onNext, Modifier.fillMaxWidth(), light = true)
        Spacer(Modifier.height(10.dp))
        GhostPill("Anderen Schlüssel eingeben", { saved = false }, Modifier.fillMaxWidth())
        return
    }
    GhostPill("Gratis-Schlüssel holen", icon = Icons.Outlined.OpenInNew, modifier = Modifier.fillMaxWidth(),
        onClick = { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(GEMINI_KEYS))) })
    Spacer(Modifier.height(12.dp))
    RField(key, { key = it; error = null }, "Schlüssel einfügen (beginnt mit AIza…)", secret = true, isError = error != null)
    Spacer(Modifier.height(10.dp))
    GhostPill("Einfügen", icon = Icons.Outlined.ContentPaste, modifier = Modifier.fillMaxWidth(), onClick = {
        val clip = (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip
        clip?.getItemAt(0)?.coerceToText(context)?.toString()?.let { key = it.trim(); error = null }
    })
    Spacer(Modifier.height(12.dp))
    PillAction("Schlüssel prüfen und speichern", modifier = Modifier.fillMaxWidth(), light = true, enabled = key.isNotBlank() && !checking, loading = checking,
        onClick = {
            checking = true
            scope.launch {
                val problem = withContext(Dispatchers.IO) { Standalone.checkKey(key) }
                checking = false
                if (problem == null) { Standalone.setKey(context, key); key = ""; saved = true } else error = problem
            }
        })
    error?.let { Spacer(Modifier.height(10.dp)); Note(it, Ronie.status.danger) }
}

@Composable
private fun PairStep(state: BrainState, pair: (String) -> Boolean, onNext: () -> Unit) {
    val context = LocalContext.current
    var code by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var tried by remember { mutableStateOf(false) }

    fun use(text: String) {
        error = null
        if (pair(text)) tried = true
        else error = "Das ist kein Friday-Pairing-Code. Er beginnt mit {\"app\": \"ronie\"…"
    }

    val haptics = rememberHaptics()
    LaunchedEffect(state, tried) { if (tried && state == BrainState.Connected) { haptics.confirm(); delay(900); onNext() } }
    if (state == BrainState.Connected) tried = true // already paired (setup run again): nothing to do here

    Title("Mit deinem Server verbinden.", "Scanne den QR-Code auf der Pairing-Seite deines Servers oder füge den ausgegebenen Pairing-Code ein.")

    GlowCard(Modifier.fillMaxWidth(), glow = when (state) {
        BrainState.Connected -> Glows.Mint
        BrainState.Rejected -> Glows.Coral
        else -> Glows.Violet
    }, from = GlowFrom.Top, strength = if (tried) 1f else 0.55f) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            StatusPill(
                when {
                    !tried -> "Nicht gekoppelt"
                    state == BrainState.Connected -> "Verbunden"
                    state == BrainState.Rejected -> "Code nicht akzeptiert"
                    else -> "Verbinde"
                },
                ok = tried && state == BrainState.Connected, warn = tried && state != BrainState.Connected,
            )
        }
        Spacer(Modifier.height(16.dp))
        Text(
            when {
                !tried -> "Warte auf einen Code"
                state == BrainState.Connected -> "Du bist verbunden."
                state == BrainState.Rejected -> "Dein Server hat abgelehnt."
                else -> "Verbinde mit deinem Server…"
            },
            style = MaterialTheme.typography.headlineMedium, color = Ronie.ink.onCard,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            when {
                !tried -> "Führe auf dem Server  ronie-brain pairing-code  aus oder öffne seine Seite /pair."
                state == BrainState.Connected -> "Als Nächstes der KI-Schlüssel."
                state == BrainState.Rejected -> "Der Token in diesem Code ist veraltet. Hol dir einen neuen Code vom Server und versuch es nochmals."
                else -> "Wenn das lange dauert: Prüfe, ob der Server läuft und der Code die wss://-Adresse deines Servers enthält."
            },
            style = MaterialTheme.typography.bodyMedium, color = Ronie.ink.onCard2,
        )
    }
    Spacer(Modifier.height(16.dp))
    PillAction("QR-Code scannen", light = true, icon = Icons.Outlined.QrCodeScanner, modifier = Modifier.fillMaxWidth(), onClick = {
        scanPairingCode(context, ::use) { error = "Der Scanner liess sich nicht öffnen. Füge den Code stattdessen ein." }
    })
    Spacer(Modifier.height(12.dp))
    RField(code, { code = it; error = null }, "Oder Pairing-Code einfügen", singleLine = false, minLines = 2, isError = error != null)
    Spacer(Modifier.height(10.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        GhostPill("Einfügen", icon = Icons.Outlined.ContentPaste, modifier = Modifier.weight(1f), onClick = {
            val clip = (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip
            clip?.getItemAt(0)?.coerceToText(context)?.toString()?.let { code = it }
        })
        GhostPill("Verbinden", enabled = code.isNotBlank(), modifier = Modifier.weight(1f), onClick = { use(code) })
    }
    error?.let { Spacer(Modifier.height(10.dp)); Note(it, Ronie.status.danger) }
    if (tried && state == BrainState.Connected) {
        Spacer(Modifier.height(16.dp))
        PillAction("Weiter", onNext, Modifier.fillMaxWidth())
    }
}

@Composable
private fun GeminiStep(brain: BrainClient, state: BrainState, onNext: () -> Unit) {
    val context = LocalContext.current
    var hasKey by remember { mutableStateOf<Boolean?>(null) }
    var key by remember { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }

    suspend fun check() {
        hasKey = runCatching {
            brain.request("status.get", buildJsonObject {})["providers"]?.jsonObject?.get("gemini")?.jsonObject
                ?.get("has_key")?.jsonPrimitive?.booleanOrNull == true
        }.getOrNull()
    }
    LaunchedEffect(state) { if (state == BrainState.Connected) check() }
    LaunchedEffect(saving) { if (saving) { delay(1200); check(); saving = false; if (hasKey == true) key = "" } }

    Title("Füge deinen Gratis-KI-Schlüssel hinzu.", "Fridays Sprache läuft über Google Gemini. Ein Schlüssel ist gratis und dauert eine Minute. Er wird auf deinem Server gespeichert, nie auf diesem Handy.")

    GlowCard(Modifier.fillMaxWidth(), glow = if (hasKey == true) Glows.Mint else Glows.Ice, from = GlowFrom.TopRight) {
        StatusPill(when (hasKey) { true -> "Gemini bereit"; false -> "Noch kein Schlüssel"; null -> "Prüfe" }, ok = hasKey == true, warn = hasKey == false)
        Spacer(Modifier.height(16.dp))
        Text(if (hasKey == true) "Gemini ist bereit." else "Gemini-Schlüssel einfügen", style = MaterialTheme.typography.headlineMedium, color = Ronie.ink.onCard)
        if (hasKey != true) {
            Spacer(Modifier.height(6.dp))
            Text("Google AI Studio → Get API key → Create. Kopieren und hier einfügen.", style = MaterialTheme.typography.bodyMedium, color = Ronie.ink.onCard2)
        }
    }
    Spacer(Modifier.height(16.dp))
    if (hasKey == true) {
        PillAction("Weiter", onNext, Modifier.fillMaxWidth(), light = true)
        Spacer(Modifier.height(10.dp))
        Note("Auch Groq, OpenRouter, Claude oder ChatGPT? Füge sie jederzeit im Tab KI hinzu.")
        return
    }
    GhostPill("Gratis-Schlüssel holen", icon = Icons.Outlined.OpenInNew, modifier = Modifier.fillMaxWidth(),
        onClick = { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(GEMINI_KEYS))) })
    Spacer(Modifier.height(12.dp))
    RField(key, { key = it }, "Schlüssel einfügen (beginnt mit AIza…)", secret = true)
    Spacer(Modifier.height(12.dp))
    PillAction("Schlüssel speichern", modifier = Modifier.fillMaxWidth(), light = true, enabled = key.isNotBlank() && state == BrainState.Connected, loading = saving,
        onClick = { brain.setKey("gemini", key.trim()); saving = true })
    Spacer(Modifier.height(10.dp))
    GhostPill("Mache ich später", onNext, Modifier.fillMaxWidth())
}

@Composable
private fun GlassesStep(connect: () -> Unit, onNext: () -> Unit) {
    val registration by GlassesCamera.registration.collectAsState()
    val done = registration == RegistrationState.REGISTERED
    Title("Jetzt deine Brille.", "Kopple deine Ray-Ban Meta zuerst in der Meta AI App mit dem Handy. Dann erlaube Friday, sie zu nutzen.")

    GlowCard(Modifier.fillMaxWidth(), glow = if (done) Glows.Mint else Glows.Rose, from = GlowFrom.Top, strength = 0.85f) {
        listOf(
            "Öffne die Meta AI App → Einstellungen → Informationen zur App und tippe 5-mal auf die Versionsnummer, um den Entwicklungsmodus einzuschalten.",
            "Tippe unten auf Brille verbinden und erlaube Friday in der Meta AI App.",
            "Komm hierher zurück. Friday kann dich jetzt hören und durch die Brille sehen.",
        ).forEachIndexed { i, t ->
            Row(Modifier.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                DotNumber("${i + 1}", dot = 3.dp, color = Ronie.ink.onCard)
                Text(t, style = MaterialTheme.typography.bodyMedium, color = Ronie.ink.onCard)
            }
        }
        Spacer(Modifier.height(8.dp))
        StatusPill(if (done) "Brille verbunden" else if (registration == RegistrationState.REGISTERING) "Warte auf Meta AI" else "Nicht verbunden", ok = done)
    }
    Spacer(Modifier.height(16.dp))
    if (done) PillAction("Weiter", onNext, Modifier.fillMaxWidth(), light = true)
    else {
        PillAction("Brille verbinden", connect, Modifier.fillMaxWidth(), light = true, icon = Icons.Outlined.Bluetooth,
            loading = registration == RegistrationState.REGISTERING)
        Spacer(Modifier.height(10.dp))
        GhostPill("Überspringen, vorerst das Handy nutzen", onNext, Modifier.fillMaxWidth())
    }
}

@Composable
private fun DoneStep(onFinish: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 24.dp)) {
        Box(Modifier.fillMaxWidth().height(300.dp), contentAlignment = Alignment.Center) {
            GlowOrb(Glows.Mint, Modifier.fillMaxSize())
            Icon48(Icons.Outlined.Check)
        }
        Spacer(Modifier.height(16.dp))
        Text("Alles bereit.", style = MaterialTheme.typography.displaySmall, color = Ronie.ink.onCard)
        Spacer(Modifier.height(10.dp))
        Text("Setz deine Brille auf und sag \"Hey Friday\". Probier zuerst \"Was sehe ich gerade?\".", style = MaterialTheme.typography.bodyLarge, color = Ronie.ink.onCard2)
        Spacer(Modifier.height(32.dp))
        PillAction("Friday starten", onFinish, Modifier.fillMaxWidth(), light = true)
    }
}

@Composable
private fun Icon48(icon: androidx.compose.ui.graphics.vector.ImageVector) {
    Box(Modifier.size(72.dp).clip(CircleShape).background(Ronie.ink.onCard), contentAlignment = Alignment.Center) {
        androidx.compose.material3.Icon(icon, contentDescription = null, tint = Color(0xFF0A0A0B), modifier = Modifier.size(34.dp))
    }
}
