package com.ronie.app.home

import android.content.Context
import androidx.activity.ComponentActivity
import com.google.home.ConsentScreenOptions
import com.google.home.DeviceType
import com.google.home.FactoryRegistry
import com.google.home.ForcePermissionFlow
import com.google.home.Home
import com.google.home.HomeClient
import com.google.home.HomeConfig
import com.google.home.HomeDevice
import com.google.home.PermissionsResultStatus
import com.google.home.PermissionsState
import com.google.home.matter.standard.ColorTemperatureLightDevice
import com.google.home.matter.standard.DimmableLightDevice
import com.google.home.matter.standard.ExtendedColorLightDevice
import com.google.home.matter.standard.FanDevice
import com.google.home.matter.standard.LevelControl
import com.google.home.matter.standard.LevelControlTrait
import com.google.home.matter.standard.OnOff
import com.google.home.matter.standard.OnOffLightDevice
import com.google.home.matter.standard.OnOffLightSwitchDevice
import com.google.home.matter.standard.OnOffPluginUnitDevice
import com.google.home.matter.standard.Thermostat
import com.google.home.matter.standard.ThermostatDevice
import com.google.home.matter.standard.ThermostatTrait
import com.ronie.app.voice.Diag
import java.text.Normalizer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout

/** One Google Home device as Friday sees it. */
data class HomeThing(val name: String, val room: String, val kind: String)

/**
 * Google Home through the Home APIs: lights, plugs, switches, fans and thermostats.
 * The user grants access once in the app (Geräte → Google Home); voice commands then run on the phone.
 */
object HomeControl {
    private var client: HomeClient? = null

    private val _granted = MutableStateFlow<Boolean?>(null)
    /** null = not checked yet. */
    val granted: StateFlow<Boolean?> = _granted

    private val _things = MutableStateFlow<List<HomeThing>>(emptyList())
    val things: StateFlow<List<HomeThing>> = _things

    private val registry = FactoryRegistry(
        types = listOf(
            OnOffLightDevice, DimmableLightDevice, ColorTemperatureLightDevice, ExtendedColorLightDevice,
            OnOffPluginUnitDevice, OnOffLightSwitchDevice, FanDevice, ThermostatDevice,
        ),
        traits = listOf(OnOff, LevelControl, Thermostat),
    )

    fun init(context: Context): HomeClient = client ?: Home.getClient(
        context.applicationContext,
        homeConfig = HomeConfig(
            coroutineContext = Dispatchers.IO,
            factoryRegistry = registry,
            homePlatformScope = HomeConfig.HomePlatformScope.HOME_PLATFORM_SCOPE_VERSION_1,
        ),
    ).also { client = it }

    /** Call from the activity's onCreate (before it starts) so the consent screen can open later. */
    fun attach(activity: ComponentActivity) {
        try {
            init(activity).registerActivityResultCallerForPermissions(activity)
        } catch (e: Exception) {
            Diag.log("home: attach failed: ${e.message}")
        }
    }

    suspend fun refresh(context: Context) {
        val home = init(context)
        val state = withTimeout(10_000) {
            home.hasPermissions().first { it != PermissionsState.PERMISSIONS_STATE_UNINITIALIZED }
        }
        _granted.value = state == PermissionsState.GRANTED
        if (_granted.value == true) _things.value = list(home).map { it.thing }
    }

    /** Opens Google's consent screen. Returns a German message for the app. */
    suspend fun requestAccess(context: Context): String {
        val result = init(context).requestPermissions(
            forcePermissionFlow = ForcePermissionFlow.FORCE_LAUNCH,
            consentScreenOptions = ConsentScreenOptions(),
        )
        return when (result.status) {
            PermissionsResultStatus.SUCCESS -> {
                refresh(context)
                "Google Home verbunden: ${_things.value.size} Geräte"
            }
            PermissionsResultStatus.CANCELLED -> "Abgebrochen"
            else -> "Google Home hat abgelehnt: ${result.status.name}"
        }
    }

    private class Found(val device: HomeDevice, val type: DeviceType, val thing: HomeThing)

    private suspend fun list(home: HomeClient): List<Found> = withTimeout(15_000) {
        val structure = home.structures().first().firstOrNull() ?: return@withTimeout emptyList()
        val rooms = structure.rooms().first().associate { it.id.id to it.name }
        structure.devices().first().mapNotNull { device ->
            val types = device.types().first()
            val type = types.firstOrNull { it is ThermostatDevice }
                ?: types.firstOrNull { it.traits().any { t -> t is OnOff } }
                ?: return@mapNotNull null
            val kind = when (type) {
                is ThermostatDevice -> "thermostat"
                is OnOffPluginUnitDevice -> "plug"
                is OnOffLightSwitchDevice -> "switch"
                is FanDevice -> "fan"
                else -> if (type.traits().any { it is LevelControl }) "dimmable light" else "light"
            }
            Found(device, type, HomeThing(device.name, device.roomId?.let { rooms[it.id] } ?: "", kind))
        }
    }

    /**
     * The smart_home tool. [target]: device or room name ("Stehlampe", "Wohnzimmer", "alle Lichter").
     * [action]: list, on, off, brightness (value 0–100), temperature (value °C).
     */
    suspend fun run(context: Context, action: String, target: String, value: Double?): Map<String, String> {
        val home = init(context)
        if (_granted.value != true) refresh(context)
        if (_granted.value != true) {
            return mapOf("error" to "Google Home ist noch nicht verbunden. In der Friday-App unter Geräte → Google Home auf 'Zugriff erlauben' tippen.")
        }
        val all = list(home)
        _things.value = all.map { it.thing }
        if (action == "list" || target.isBlank()) {
            return mapOf("devices" to all.joinToString("; ") { "${it.thing.name} (${it.thing.kind}${if (it.thing.room.isNotEmpty()) ", " + it.thing.room else ""})" })
        }
        val picked = match(all, target)
        if (picked.isEmpty()) {
            return mapOf("error" to "Kein Gerät passt zu '$target'.",
                "devices" to all.joinToString("; ") { it.thing.name + if (it.thing.room.isNotEmpty()) " (${it.thing.room})" else "" })
        }
        val done = mutableListOf<String>()
        val failed = mutableListOf<String>()
        for (f in picked) {
            try {
                apply(f, action, value)
                done += f.thing.name
            } catch (e: Exception) {
                Diag.log("home: ${f.thing.name} $action failed: ${e.message}")
                failed += "${f.thing.name}: ${e.message}"
            }
        }
        return buildMap {
            if (done.isNotEmpty()) put("done", "$action → ${done.joinToString(", ")}")
            if (failed.isNotEmpty()) put("error", failed.joinToString("; "))
        }
    }

    private suspend fun apply(f: Found, action: String, value: Double?) {
        val traits = f.type.traits()
        when (action) {
            "on" -> traits.filterIsInstance<OnOff>().first().on()
            "off" -> traits.filterIsInstance<OnOff>().first().off()
            "brightness" -> {
                val level = traits.filterIsInstance<LevelControl>().firstOrNull()
                    ?: error("lässt sich nicht dimmen")
                val percent = (value ?: 100.0).coerceIn(0.0, 100.0)
                level.moveToLevelWithOnOff(
                    level = (percent * 254 / 100).toInt().coerceIn(1, 254).toUByte(),
                    transitionTime = null,
                    optionsMask = LevelControlTrait.OptionsBitmap(),
                    optionsOverride = LevelControlTrait.OptionsBitmap(),
                )
            }
            "temperature" -> {
                val thermostat = traits.filterIsInstance<Thermostat>().firstOrNull() ?: error("ist kein Thermostat")
                val wanted = value ?: error("Temperatur fehlt")
                val current = (thermostat.occupiedHeatingSetpoint ?: error("Sollwert unbekannt")) / 100.0
                // setpointRaiseLower takes tenths of a degree.
                val steps = Math.round((wanted - current) * 10).toInt().coerceIn(-127, 127)
                if (steps != 0) thermostat.setpointRaiseLower(mode = ThermostatTrait.SetpointRaiseLowerModeEnum.Heat, amount = steps.toByte())
            }
            else -> error("unbekannte Aktion $action")
        }
    }

    private fun norm(s: String) = Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD)
        .replace(Regex("\\p{M}"), "").replace("ß", "ss").trim()

    /** Exact name, then room, then "alle Lichter"/"alles", then a name that contains the words. */
    private fun match(all: List<Found>, target: String): List<Found> {
        val t = norm(target)
        all.filter { norm(it.thing.name) == t }.takeIf { it.isNotEmpty() }?.let { return it }
        val wantsLights = Regex("licht|lampe|light").containsMatchIn(t)
        val room = all.filter { it.thing.room.isNotEmpty() && t.contains(norm(it.thing.room)) }
        if (room.isNotEmpty()) {
            return if (wantsLights) room.filter { "light" in it.thing.kind }.ifEmpty { room } else room
        }
        if (Regex("^(alle|alles|ganze)").containsMatchIn(t)) {
            return if (wantsLights) all.filter { "light" in it.thing.kind } else all.filter { it.thing.kind != "thermostat" }
        }
        if (Regex("thermostat|heizung|temperatur").containsMatchIn(t)) return all.filter { it.thing.kind == "thermostat" }
        val words = t.split(Regex("\\s+")).filter { it.length > 2 }
        return all.filter { f -> words.isNotEmpty() && words.all { norm(f.thing.name).contains(it) } }
            .ifEmpty { all.filter { f -> words.any { norm(f.thing.name).contains(it) } } }
    }
}
