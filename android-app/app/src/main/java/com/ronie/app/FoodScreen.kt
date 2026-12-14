package com.ronie.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ronie.app.brain.BrainClient
import com.ronie.app.brain.BrainState
import com.ronie.app.ui.*
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/*
 * Ernährung: what you ate today with calories and macros against your goals, adding and deleting meals by hand,
 * the last 7 days, your daily goals, and your body weight with a goal and a log of weigh-ins. Everything is stored on
 * your brain server (food.db), the same diary Friday fills when you tell it what you ate.
 */

private data class Meal(
    val id: Int, val meal: String, val food: String, val amount: String, val time: String,
    val kcal: Double, val protein: Double, val carbs: Double, val fat: Double,
)

private data class DayTotals(val day: String, val kcal: Double, val protein: Double, val carbs: Double, val fat: Double)

private data class WeighIn(val id: Int, val day: String, val kg: Double)

private data class FoodData(
    val day: String,
    val meals: List<Meal>,
    val total: DayTotals,
    val goalKcal: Double, val goalProtein: Double, val goalCarbs: Double, val goalFat: Double,
    val week: List<DayTotals>,
    val weights: List<WeighIn>,
    val goalKg: Double,
)

private fun JsonElement?.obj(): JsonObject? = this as? JsonObject
private fun JsonElement?.arr(): JsonArray? = this as? JsonArray
private fun JsonObject?.num(key: String): Double = (this?.get(key) as? JsonPrimitive)?.doubleOrNull ?: 0.0
private fun JsonObject?.str(key: String): String = (this?.get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()

private fun totals(o: JsonObject?, day: String = "") = DayTotals(
    day.ifBlank { o.str("day") }, o.num("kcal"), o.num("protein_g"), o.num("carbs_g"), o.num("fat_g"),
)

private fun parseFood(r: JsonObject): FoodData {
    val goals = r["goals"].obj()
    val weight = r["weight"].obj()
    return FoodData(
        day = r.str("day"),
        meals = r["entries"].arr()?.mapNotNull { it.obj() }?.map {
            Meal(it.num("id").toInt(), it.str("meal"), it.str("food"), it.str("amount"), it.str("time"),
                it.num("kcal"), it.num("protein_g"), it.num("carbs_g"), it.num("fat_g"))
        } ?: emptyList(),
        total = totals(r["total"].obj(), r.str("day")),
        goalKcal = goals.num("kcal"), goalProtein = goals.num("protein_g"),
        goalCarbs = goals.num("carbs_g"), goalFat = goals.num("fat_g"),
        week = r["week"].arr()?.mapNotNull { it.obj() }?.map { totals(it) } ?: emptyList(),
        weights = weight?.get("entries").arr()?.mapNotNull { it.obj() }?.map {
            WeighIn(it.num("id").toInt(), it.str("day"), it.num("kg"))
        } ?: emptyList(),
        goalKg = weight.num("goal_kg"),
    )
}

private val MEAL_NAMES = linkedMapOf(
    "breakfast" to "Frühstück", "lunch" to "Mittagessen", "dinner" to "Abendessen", "snack" to "Snack",
)

/** 1234.5 -> "1235", 12.25 -> "12.3" (no ".0"). */
private fun fmt(n: Double, decimals: Int = 0): String =
    if (decimals == 0 || n == Math.rint(n)) Math.round(n).toString()
    else String.format(Locale.ROOT, "%.${decimals}f", n)

/** "82,4" or "82.4" -> 82.4; blank -> null. */
private fun parseNum(text: String): Double? = text.trim().replace(',', '.').toDoubleOrNull()

private val DAY_LABEL = DateTimeFormatter.ofPattern("EEEE, d. MMMM", Locale.GERMAN)
private val SHORT_DAY = DateTimeFormatter.ofPattern("EE", Locale.GERMAN)
private val SHORT_DATE = DateTimeFormatter.ofPattern("d.M.", Locale.GERMAN)

private fun dayLabel(day: String): String {
    val d = runCatching { LocalDate.parse(day) }.getOrNull() ?: return day
    val today = LocalDate.now()
    return when (d) {
        today -> "Heute"
        today.minusDays(1) -> "Gestern"
        else -> d.format(DAY_LABEL)
    }
}

/** A number field: the app's colours, a decimal keyboard. */
@Composable
private fun NumField(value: String, onValueChange: (String) -> Unit, label: String, modifier: Modifier = Modifier) {
    val ink = Ronie.ink
    OutlinedTextField(
        value = value, onValueChange = { v -> onValueChange(v.filter { it.isDigit() || it == '.' || it == ',' }) },
        singleLine = true,
        label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        shape = RoundedCornerShape(20.dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedContainerColor = ink.raised, unfocusedContainerColor = ink.raised,
            focusedBorderColor = ink.onCard2, unfocusedBorderColor = Color.Transparent,
            cursorColor = ink.onCard, focusedTextColor = ink.onCard, unfocusedTextColor = ink.onCard,
            focusedLabelColor = ink.onCard2, unfocusedLabelColor = ink.onCard3,
        ),
        modifier = modifier,
    )
}

/** A slim progress bar; turns coral when you're over the goal. */
@Composable
private fun Bar(value: Double, goal: Double, color: Color, modifier: Modifier = Modifier) {
    val ink = Ronie.ink
    val p = if (goal > 0) (value / goal).toFloat().coerceIn(0f, 1f) else 0f
    val over = goal > 0 && value > goal * 1.02
    Box(modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)).background(ink.raised)) {
        Box(Modifier.fillMaxWidth(p).fillMaxHeight().clip(RoundedCornerShape(4.dp))
            .background(if (over) Ronie.status.danger else color))
    }
}

@Composable
private fun MacroRow(name: String, value: Double, goal: Double, color: Color) {
    val ink = Ronie.ink
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(name, style = MaterialTheme.typography.titleMedium, color = ink.onCard)
            Text(
                if (goal > 0) "${fmt(value)} / ${fmt(goal)} g" else "${fmt(value)} g",
                style = MaterialTheme.typography.bodyMedium, color = ink.onCard2,
            )
        }
        Bar(value, goal, color)
        if (goal > 0) {
            val left = goal - value
            Note(if (left >= 0) "noch ${fmt(left)} g" else "${fmt(-left)} g über dem Ziel",
                color = if (left >= 0) ink.onCard3 else Ronie.status.danger)
        }
    }
}

private val ProteinColor = Color(0xFF9CC9FF)
private val CarbsColor = Color(0xFFF5C25B)
private val FatColor = Color(0xFFE88AA8)

@Composable
fun FoodScreen(brain: BrainClient) {
    val scope = rememberCoroutineScope()
    val state by brain.state.collectAsState()
    val ink = Ronie.ink
    var day by remember { mutableStateOf(LocalDate.now()) }
    var data by remember { mutableStateOf<FoodData?>(null) }
    var status by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    suspend fun load() {
        try {
            val r = brain.callTool("food_day", buildJsonObject { put("day", day.toString()); put("weight_days", 365) })
            if (r["error"] != null) status = "Konnte nicht laden: ${r.str("error")}"
            else data = parseFood(r)
        } catch (e: Exception) {
            status = "Konnte nicht laden: ${e.message}"
        }
    }

    /** Runs a tool, reloads, and shows [ok] (or the error). */
    fun act(tool: String, args: JsonObject, ok: String, after: () -> Unit = {}) {
        scope.launch {
            busy = true
            status = try {
                val r = brain.callTool(tool, args)
                if (r["error"] != null) "Fehler: ${r.str("error")}" else { after(); load(); ok }
            } catch (e: Exception) {
                "Fehler: ${e.message}"
            }
            busy = false
        }
    }

    LaunchedEffect(state, day) { if (state == BrainState.Connected) load() }
    val online = state == BrainState.Connected
    val d = data

    ScreenTitle("Ernährung", "Kalorien, Makros und dein Gewicht. Sag einfach: \"Friday, ich hatte ein Birchermüesli.\"")

    // ---------- today: calories ----------
    GlowCard(Modifier.fillMaxWidth(), glow = Glows.Coral, from = GlowFrom.TopRight, strength = 0.7f) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            RoundIcon(Icons.Outlined.ChevronLeft, "Vorheriger Tag", { day = day.minusDays(1) }, size = 40.dp)
            Text(dayLabel(day.toString()), style = MaterialTheme.typography.titleMedium, color = ink.onCard,
                modifier = Modifier.weight(1f).padding(horizontal = 12.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
            RoundIcon(Icons.Outlined.ChevronRight, "Nächster Tag", { if (day < LocalDate.now()) day = day.plusDays(1) }, size = 40.dp)
        }
        Spacer(Modifier.height(18.dp))
        MonoLabel("Kalorien", icon = Icons.Outlined.LocalFireDepartment, color = ink.onCard)
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            DotNumber(d?.let { Math.round(it.total.kcal).toString() } ?: "-", dot = 7.dp)
            Text(if (d != null && d.goalKcal > 0) "von ${fmt(d.goalKcal)} kcal" else "kcal",
                style = MaterialTheme.typography.titleMedium, color = ink.onCard.copy(alpha = 0.8f))
        }
        Spacer(Modifier.height(14.dp))
        if (d != null && d.goalKcal > 0) {
            Bar(d.total.kcal, d.goalKcal, ink.tick)
            Spacer(Modifier.height(8.dp))
            val left = d.goalKcal - d.total.kcal
            Text(if (left >= 0) "Noch ${fmt(left)} kcal übrig" else "${fmt(-left)} kcal über dem Ziel",
                style = MaterialTheme.typography.bodyMedium, color = if (left >= 0) ink.onCard2 else Ronie.status.danger)
        } else {
            Note(if (online) "Lege unten ein Tagesziel fest, dann siehst du, wie viel noch übrig ist."
                 else "Die Daten erscheinen, sobald dein Server online ist.")
        }
    }

    // ---------- macros ----------
    GlowCard(Modifier.fillMaxWidth(), padding = 18.dp) {
        MonoLabel("Makros")
        Spacer(Modifier.height(14.dp))
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            MacroRow("Protein", d?.total?.protein ?: 0.0, d?.goalProtein ?: 0.0, ProteinColor)
            MacroRow("Kohlenhydrate", d?.total?.carbs ?: 0.0, d?.goalCarbs ?: 0.0, CarbsColor)
            MacroRow("Fett", d?.total?.fat ?: 0.0, d?.goalFat ?: 0.0, FatColor)
        }
    }

    status?.let { Note(it) }

    // ---------- meals of the day ----------
    SectionLabel("Mahlzeiten" + (d?.meals?.size?.let { " · $it" } ?: ""), "Aktualisieren") { scope.launch { load() } }
    when {
        d == null -> Note(if (online) "Wird geladen…" else "Die Mahlzeiten erscheinen, sobald dein Server online ist.")
        d.meals.isEmpty() -> Note("Noch nichts erfasst. Sag \"Friday, ich hatte …\" oder erfasse unten etwas.")
        else -> GlowCard(Modifier.fillMaxWidth(), padding = 6.dp) {
            var first = true
            MEAL_NAMES.forEach { (key, label) ->
                val items = d.meals.filter { (it.meal.ifBlank { "snack" }) == key }
                if (items.isEmpty()) return@forEach
                if (!first) HorizontalDivider(color = ink.line, modifier = Modifier.padding(horizontal = 14.dp))
                first = false
                Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 2.dp),
                    horizontalArrangement = Arrangement.SpaceBetween) {
                    MonoLabel(label)
                    MonoLabel("${fmt(items.sumOf { it.kcal })} kcal")
                }
                items.forEach { m ->
                    Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 2.dp, top = 2.dp, bottom = 2.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f).padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(m.food + (if (m.amount.isNotBlank()) " · ${m.amount}" else ""),
                                style = MaterialTheme.typography.bodyMedium, color = ink.onCard)
                            Text("${fmt(m.kcal)} kcal · P ${fmt(m.protein)} g · K ${fmt(m.carbs)} g · F ${fmt(m.fat)} g" +
                                (if (m.time.isNotBlank()) " · ${m.time}" else ""),
                                style = MaterialTheme.typography.bodySmall, color = ink.onCard2)
                        }
                        IconButton(onClick = { act("food_delete", buildJsonObject { put("id", m.id.toString()) }, "Gelöscht: ${m.food}") },
                            enabled = online && !busy) {
                            Icon(Icons.Outlined.Close, contentDescription = "${m.food} löschen", tint = ink.onCard3, modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }
        }
    }

    // ---------- add a meal by hand ----------
    var food by remember { mutableStateOf("") }
    var amount by remember { mutableStateOf("") }
    var kcal by remember { mutableStateOf("") }
    var protein by remember { mutableStateOf("") }
    var carbs by remember { mutableStateOf("") }
    var fat by remember { mutableStateOf("") }
    var mealKey by remember { mutableStateOf("") }
    GlowCard(Modifier.fillMaxWidth()) {
        Text("Essen erfassen", style = MaterialTheme.typography.titleLarge, color = ink.onCard)
        Spacer(Modifier.height(4.dp))
        Note("Für ${dayLabel(day.toString())}. Ohne Mahlzeit ordnet Friday nach der Uhrzeit zu.")
        Spacer(Modifier.height(12.dp))
        RField(food, { food = it }, "Was hast du gegessen?")
        Spacer(Modifier.height(8.dp))
        RField(amount, { amount = it }, "Menge, z.B. 200 g oder 1 Teller")
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            NumField(kcal, { kcal = it }, "kcal", Modifier.weight(1f))
            NumField(protein, { protein = it }, "Protein g", Modifier.weight(1f))
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            NumField(carbs, { carbs = it }, "Kohlenh. g", Modifier.weight(1f))
            NumField(fat, { fat = it }, "Fett g", Modifier.weight(1f))
        }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            MEAL_NAMES.forEach { (key, label) ->
                Chip(if (key == "breakfast") "Früh" else if (key == "lunch") "Mittag" else if (key == "dinner") "Abend" else label,
                    mealKey == key, { mealKey = if (mealKey == key) "" else key }, Modifier.weight(1f))
            }
        }
        Spacer(Modifier.height(12.dp))
        PillAction("Speichern", light = true, icon = Icons.Outlined.Add, modifier = Modifier.fillMaxWidth(),
            enabled = online && !busy && food.isNotBlank() && parseNum(kcal) != null, loading = busy, onClick = {
                act("log_food", buildJsonObject {
                    put("food", food.trim()); put("amount", amount.trim())
                    put("kcal", parseNum(kcal) ?: 0.0); put("protein_g", parseNum(protein) ?: 0.0)
                    put("carbs_g", parseNum(carbs) ?: 0.0); put("fat_g", parseNum(fat) ?: 0.0)
                    if (mealKey.isNotBlank()) put("meal", mealKey)
                    put("day", day.toString())
                }, "Gespeichert: ${food.trim()}") {
                    food = ""; amount = ""; kcal = ""; protein = ""; carbs = ""; fat = ""; mealKey = ""
                }
            })
    }

    // ---------- last 7 days ----------
    if (d != null && d.week.isNotEmpty()) {
        SectionLabel("Letzte 7 Tage")
        GlowCard(Modifier.fillMaxWidth(), glow = Glows.Violet, from = GlowFrom.Bottom, strength = 0.3f) {
            WeekChart(d.week, d.goalKcal)
            Spacer(Modifier.height(10.dp))
            val logged = d.week.filter { it.kcal > 0 }
            Note(if (logged.isEmpty()) "Diese Woche noch nichts erfasst."
                 else "Durchschnitt ${fmt(logged.sumOf { it.kcal } / logged.size)} kcal · " +
                      "Protein ${fmt(logged.sumOf { it.protein } / logged.size)} g pro Tag (an ${logged.size} Tagen)")
        }
    }

    // ---------- weight ----------
    WeightSection(d, online, busy) { tool, args, ok, after -> act(tool, args, ok, after) }

    // ---------- goals ----------
    GoalsSection(d, online, busy) { args -> act("food_goals", args, "Ziele gespeichert.") }
}

@Composable
private fun WeekChart(week: List<DayTotals>, goal: Double) {
    val ink = Ronie.ink
    val maxV = maxOf(goal, week.maxOfOrNull { it.kcal } ?: 0.0, 1.0)
    Row(Modifier.fillMaxWidth().height(150.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Bottom) {
        week.forEach { t ->
            val date = runCatching { LocalDate.parse(t.day) }.getOrNull()
            Column(Modifier.weight(1f).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Bottom) {
                Text(if (t.kcal > 0) fmt(t.kcal) else "", style = MaterialTheme.typography.labelSmall, color = ink.onCard3, maxLines = 1)
                Spacer(Modifier.height(4.dp))
                Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.BottomCenter) {
                    val h = (t.kcal / maxV).toFloat().coerceIn(0f, 1f)
                    val over = goal > 0 && t.kcal > goal * 1.02
                    Box(Modifier.fillMaxWidth().fillMaxHeight(maxOf(h, 0.02f)).clip(RoundedCornerShape(6.dp))
                        .background(if (over) Ronie.status.danger else if (t.kcal > 0) ink.onCard else ink.raised))
                }
                Spacer(Modifier.height(6.dp))
                Text(date?.format(SHORT_DAY) ?: "", style = MaterialTheme.typography.labelSmall, color = ink.onCard2, maxLines = 1)
            }
        }
    }
    if (goal > 0) {
        Spacer(Modifier.height(4.dp))
        Note("Ziel ${fmt(goal)} kcal pro Tag. Rot: über dem Ziel.", color = ink.onCard3)
    }
}

@Composable
private fun WeightSection(
    d: FoodData?, online: Boolean, busy: Boolean,
    act: (String, JsonObject, String, () -> Unit) -> Unit,
) {
    val ink = Ronie.ink
    var input by remember { mutableStateOf("") }
    var showAll by remember { mutableStateOf(false) }
    val weights = d?.weights ?: emptyList()
    val latest = weights.lastOrNull()
    val goal = d?.goalKg ?: 0.0

    SectionLabel("Gewicht")
    GlowCard(Modifier.fillMaxWidth(), glow = Glows.Mint, from = GlowFrom.TopRight, strength = 0.6f) {
        MonoLabel("Aktuell", icon = Icons.Outlined.MonitorWeight, color = ink.onCard)
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            DotNumber(latest?.let { fmt(it.kg, 1) } ?: "-", dot = 7.dp)
            Text("kg", style = MaterialTheme.typography.titleMedium, color = ink.onCard.copy(alpha = 0.8f))
        }
        Spacer(Modifier.height(10.dp))
        val lines = buildList {
            if (latest != null) add("Zuletzt gewogen: ${dayLabel(latest.day)}")
            if (weights.size > 1) {
                val change = latest!!.kg - weights.first().kg
                add("Seit Beginn: ${if (change > 0) "+" else ""}${fmt(change, 1)} kg")
            }
            if (goal > 0) {
                add("Ziel: ${fmt(goal, 1)} kg" + (latest?.let {
                    val rest = it.kg - goal
                    when {
                        kotlin.math.abs(rest) < 0.05 -> " · erreicht!"
                        rest > 0 -> " · noch ${fmt(rest, 1)} kg abnehmen"
                        else -> " · noch ${fmt(-rest, 1)} kg zunehmen"
                    }
                } ?: ""))
            } else add("Lege unten ein Zielgewicht fest.")
        }
        lines.forEach { Text(it, style = MaterialTheme.typography.bodyMedium, color = ink.onCard2) }
        if (weights.size >= 2) {
            Spacer(Modifier.height(14.dp))
            WeightChart(weights, goal)
        }
        Spacer(Modifier.height(14.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            NumField(input, { input = it }, "Gewicht heute (kg)", Modifier.weight(1f))
            GhostPill("Eintragen", {
                act("log_weight", buildJsonObject { put("kg", parseNum(input) ?: 0.0) }, "Gewicht eingetragen.") { input = "" }
            }, enabled = online && !busy && (parseNum(input) ?: 0.0) in 20.0..400.0)
        }
    }

    if (weights.isNotEmpty()) {
        val shown = if (showAll) weights.reversed() else weights.reversed().take(7)
        SectionLabel("Gewichts-Einträge · ${weights.size}", if (weights.size > 7) (if (showAll) "Weniger" else "Alle") else null) { showAll = !showAll }
        GlowCard(Modifier.fillMaxWidth(), padding = 6.dp) {
            shown.forEachIndexed { i, w ->
                if (i > 0) HorizontalDivider(color = ink.line, modifier = Modifier.padding(horizontal = 14.dp))
                Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(dayLabel(w.day), style = MaterialTheme.typography.bodyMedium, color = ink.onCard2, modifier = Modifier.weight(1f))
                    Text("${fmt(w.kg, 1)} kg", style = MaterialTheme.typography.titleMedium, color = ink.onCard)
                    IconButton(onClick = { act("weight_delete", buildJsonObject { put("id", w.id.toString()) }, "Eintrag gelöscht.") {} },
                        enabled = online && !busy) {
                        Icon(Icons.Outlined.Close, contentDescription = "Eintrag löschen", tint = ink.onCard3, modifier = Modifier.size(18.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun WeightChart(weights: List<WeighIn>, goal: Double) {
    val ink = Ronie.ink
    val values = weights.map { it.kg }
    val lo = minOf(values.min(), if (goal > 0) goal else values.min()) - 1.0
    val hi = maxOf(values.max(), if (goal > 0) goal else values.max()) + 1.0
    val lineColor = ink.onCard
    val goalColor = Ronie.status.success
    Canvas(Modifier.fillMaxWidth().height(120.dp)) {
        fun y(kg: Double) = (size.height * (1 - (kg - lo) / (hi - lo))).toFloat()
        val step = if (values.size > 1) size.width / (values.size - 1) else 0f
        if (goal > 0) {
            drawLine(goalColor, Offset(0f, y(goal)), Offset(size.width, y(goal)), strokeWidth = 2.dp.toPx(),
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 10f)))
        }
        val path = androidx.compose.ui.graphics.Path()
        values.forEachIndexed { i, v ->
            val p = Offset(i * step, y(v))
            if (i == 0) path.moveTo(p.x, p.y) else path.lineTo(p.x, p.y)
        }
        drawPath(path, lineColor, style = Stroke(width = 2.5.dp.toPx()))
        values.forEachIndexed { i, v -> drawCircle(lineColor, 3.5.dp.toPx(), Offset(i * step, y(v))) }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Note(runCatching { LocalDate.parse(weights.first().day).format(SHORT_DATE) }.getOrDefault(""), color = ink.onCard3)
        if (goal > 0) Note("— Ziel ${fmt(goal, 1)} kg", color = Ronie.status.success)
        Note(runCatching { LocalDate.parse(weights.last().day).format(SHORT_DATE) }.getOrDefault(""), color = ink.onCard3)
    }
}

@Composable
private fun GoalsSection(d: FoodData?, online: Boolean, busy: Boolean, save: (JsonObject) -> Unit) {
    val ink = Ronie.ink
    fun show(v: Double?) = if (v != null && v > 0) fmt(v, 1) else ""
    var kcal by remember(d?.goalKcal) { mutableStateOf(show(d?.goalKcal)) }
    var protein by remember(d?.goalProtein) { mutableStateOf(show(d?.goalProtein)) }
    var carbs by remember(d?.goalCarbs) { mutableStateOf(show(d?.goalCarbs)) }
    var fat by remember(d?.goalFat) { mutableStateOf(show(d?.goalFat)) }
    var weight by remember(d?.goalKg) { mutableStateOf(show(d?.goalKg)) }

    SectionLabel("Ziele")
    GlowCard(Modifier.fillMaxWidth(), padding = 18.dp) {
        SettingRow(Icons.Outlined.Flag, "Tagesziele", "Leeres Feld = kein Ziel. Friday sagt dir dann, wie viel noch übrig ist.")
        Spacer(Modifier.height(12.dp))
        NumField(kcal, { kcal = it }, "Kalorien pro Tag (kcal)", Modifier.fillMaxWidth())
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            NumField(protein, { protein = it }, "Protein g", Modifier.weight(1f))
            NumField(carbs, { carbs = it }, "Kohlenh. g", Modifier.weight(1f))
            NumField(fat, { fat = it }, "Fett g", Modifier.weight(1f))
        }
        Spacer(Modifier.height(8.dp))
        NumField(weight, { weight = it }, "Zielgewicht (kg)", Modifier.fillMaxWidth())
        Spacer(Modifier.height(12.dp))
        val macroKcal = (parseNum(protein) ?: 0.0) * 4 + (parseNum(carbs) ?: 0.0) * 4 + (parseNum(fat) ?: 0.0) * 9
        if (macroKcal > 0) {
            Note("Deine Makros ergeben ${fmt(macroKcal)} kcal" +
                (parseNum(kcal)?.let { " (Kalorienziel ${fmt(it)} kcal)" } ?: "") + ".", color = ink.onCard3)
            Spacer(Modifier.height(8.dp))
        }
        PillAction("Ziele speichern", icon = Icons.Outlined.Check, modifier = Modifier.fillMaxWidth(),
            enabled = online && !busy, onClick = {
                save(buildJsonObject {
                    put("kcal", parseNum(kcal) ?: 0.0); put("protein_g", parseNum(protein) ?: 0.0)
                    put("carbs_g", parseNum(carbs) ?: 0.0); put("fat_g", parseNum(fat) ?: 0.0)
                    put("weight_goal_kg", parseNum(weight) ?: 0.0)
                })
            })
    }
}
