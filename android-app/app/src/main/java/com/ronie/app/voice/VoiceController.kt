package com.ronie.app.voice

import android.content.Context
import android.media.AudioManager
import android.os.SystemClock
import android.util.Log
import com.ronie.app.RonieApplication
import com.ronie.app.brain.BrainClient
import com.ronie.app.brain.BrainException
import com.ronie.app.glasses.GlassesCamera
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.first
import com.ronie.app.brain.BrainState
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

enum class VoiceStatus { Off, Starting, Waiting, Listening, Speaking, Error }

data class Line(val who: String, val text: String)

/**
 * Runs Ronie's voice conversation on the phone: asks the brain for a one-use Live token, opens a
 * session, and starts a fresh one whenever a session ends or the voice changes, so it feels continuous.
 */
class VoiceController(private val context: Context, private val brain: BrainClient) {
    private val route = AudioRoute(context)

    /** Clearer voice on the glasses' music link, but Ronie can't be interrupted (its mic is off meanwhile). */
    var clearVoice: Boolean
        get() = route.highQuality
        set(value) { route.highQuality = value }
    private val http = OkHttpClient.Builder().pingInterval(20, TimeUnit.SECONDS).readTimeout(0, TimeUnit.MILLISECONDS).build()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _status = MutableStateFlow(VoiceStatus.Off)
    val status: StateFlow<VoiceStatus> = _status
    private val _detail = MutableStateFlow("")
    val detail: StateFlow<String> = _detail
    private val _lines = MutableStateFlow<List<Line>>(emptyList())
    val lines: StateFlow<List<Line>> = _lines

    private var job: Job? = null
    private var videoJob: Job? = null
    @Volatile private var liveJob: Job? = null
    private var lastMusicCheck = 0L
    private var musicSeenAt = 0L

    /** Live camera: ~1 frame per second to Gemini Live while the user works (repairs, "schau mit"). */
    private fun startLiveCamera(session: LiveSession): String {
        if (liveJob?.isActive == true) return "live camera already on"
        GlassesCamera.stopPeriodicCapture()
        GlassesCamera.startPeriodicCapture(LIVE_FRAME_MS, 768)
        liveJob = scope.launch {
            // To whichever session is current: a reconnect (about every 10 min) replaces it.
            GlassesCamera.newPhotoFlow.collect { (this@VoiceController.session ?: session).sendVideoFrame(it) }
        }
        _detail.value = "Live-Kamera an · „Friday Stopp“ beendet"
        Diag.log("live camera on")
        return "live camera on: you now get about one frame per second from the glasses"
    }

    private fun stopLiveCamera(): String {
        val job = liveJob ?: return "live camera was off"
        job.cancel()
        liveJob = null
        GlassesCamera.stopPeriodicCapture()
        Diag.log("live camera off")
        return "live camera off"
    }
    @Volatile private var activeSpeaker: Speaker? = null
    @Volatile private var session: LiveSession? = null
    @Volatile private var turnDone = false
    /** Lets the next Live connection continue the conversation (Gemini keeps it for 2 h). Null: start fresh. */
    @Volatile private var resumeHandle: String? = null
    @Volatile private var resumeHandleAt = 0L
    @Volatile private var resumeModel: String? = null

    /** The next session starts a fresh conversation (new mode, new voice, new instructions). */
    private fun forgetConversation() {
        resumeHandle = null
        resumeModel = null
    }

    /** Brain voice mode: "assistant", "interview_live" (quiet cues) or "interview_practice". */
    @Volatile var mode = "assistant"
        private set

    /** Switch mode; a running conversation restarts in the new mode straight away. */
    fun setMode(wanted: String) {
        // Interview modes need the server; without one Friday stays in the normal assistant mode.
        val newMode = if (Standalone.active(context)) "assistant" else wanted
        if (newMode == mode) return
        mode = newMode
        awake = false
        forgetConversation()
        GlassesCamera.stopPeriodicCapture()
        session?.close()
    }

    /** Switches the app's mode by name ("Game", "Interview mode"…); returns the mode, or null if there's none. */
    var onModeRequest: ((String) -> String?)? = null

    /** Whether the user is at home (null: not known yet); sent with each voice session for the TV/laptop "show". */
    var atHome: () -> Boolean? = { null }

    /** Only listen after the user says "Ronie" (otherwise Ronie answers everything it hears). */
    @Volatile var wakeWordOn = true
    @Volatile private var awake = false
    val isAwake: Boolean get() = awake
    @Volatile private var replying = false // from Ronie's first audio until its turn ends
    @Volatile private var lastActivityAt = 0L
    // A conversation lasts until the user says bye (end_conversation) or stays quiet even after "Aur kuch?".
    @Volatile private var nudgedAt = 0L
    @Volatile private var sleepAfterReply = false

    private fun shouldStartFastCamera(): Boolean {
        val app = context.applicationContext as? RonieApplication
        return app?.fastCamera ?: true
    }

    init {
        // A voice change on the laptop or in the app ends the session; the loop reopens it with the new voice.
        scope.launch { brain.pushes.collect { (type, _) -> if (type == "live.restart") { forgetConversation(); session?.close() } } }
    }

    val running: Boolean get() = job?.isActive == true

    fun start() {
        if (running) return
        job = scope.launch { runLoop() }
    }

    fun stop() {
        Log.d("RonieVoice", "stop() called", Throwable("who stopped"))
        GlassesCamera.stopPeriodicCapture()
        job?.cancel()
        job = null
        session?.close()
        session = null
        _status.value = VoiceStatus.Off
        _detail.value = ""
    }

    private suspend fun runLoop() {
        _status.value = VoiceStatus.Starting
        var wake: WakeWord? = null
        if (wakeWordOn) {
            for (attempt in 1..3) {
                try {
                    wake = WakeWord.load(context) { _detail.value = it }
                    Diag.log("wake word ready")
                    break
                } catch (e: Exception) {
                    Diag.log("wake word didn't load (try $attempt): ${e.message}")
                    if (attempt < 3) delay(3_000)
                }
            }
            if (wake == null) _detail.value = "Wake-Word nicht verfügbar; Friday hört alles mit, bis die App neu startet"
        }
        awake = wake == null
        if (awake && shouldStartFastCamera()) {
            GlassesCamera.startPeriodicCapture(GlassesCamera.FAST_CAMERA_MS)
        }
        val recent = ArrayDeque<ByteArray>() // the last 4 s, so a whole "Ronie, …" sentence reaches the model
        val chime = Chime().also { this.chime = it }
        route.start()
        // Let a camera handshake briefly drop the glasses' call link (HFP/SCO); it comes back after.
        GlassesCamera.pauseCallAudio = route::pauseForCamera
        GlassesCamera.resumeCallAudio = route::resumeAfterCamera
        val speaker = Speaker(
            useMedia = { route.speakingMode },
            mediaDevice = route::musicLink,
            mediaReadyAt = { route.musicReadyAt },
        )
        activeSpeaker = speaker
        val cues = InterviewCues(
            context, brain, scope,
            onLine = { _lines.value = (_lines.value + it).takeLast(20) },
            onStatus = { _detail.value = it },
        )
        val mic = Microphone { chunk ->
            // Interview cues: no chatbot; utterances go to the brain, answers are read out by the phone.
            if (mode == "interview_live") {
                cues.feed(chunk, loud(chunk))
                return@Microphone
            }
            // Ronie's whole turn has been played on the glasses' music link: bring their mic back.
            // (Waiting for the turn to end, not just a quiet moment, stops the link flipping mid-sentence.)
            if (route.speakingMode && turnDone && !speaker.busy()) {
                turnDone = false
                route.forListening()
            }
            val now = SystemClock.elapsedRealtime()
            // Music: while asleep, any app playing music gets the glasses' music link (no muffled call sound).
            // When it stops (tap on the glasses, song list ends) Friday takes the call link back.
            if (!awake && !speaker.busy() && now - lastMusicCheck > 1_000L) {
                lastMusicCheck = now
                val playing = route.musicPlaying
                if (playing) musicSeenAt = now
                if (playing && !route.pausedForMusic) route.pauseForMusic()
                else if (!playing && route.pausedForMusic && now - musicSeenAt > MUSIC_GONE_MS) route.resumeAfterMusic()
            }
            // Interview modes listen all the time: the interviewer won't say "Ronie".
            val needsName = wake != null && mode == "assistant"
            if (needsName && !awake) {
                recent.addLast(chunk)
                if (recent.size > 40) recent.removeFirst()
                val woke = if (session != null) wake!!.heard(chunk) else null
                if (woke == Wake.Music || woke == Wake.Pause) {
                    // "Friday Musik": favourites in Spotify; "Friday Pause": pause. No conversation.
                    recent.clear()
                    chime.wake()
                    scope.launch { MusicControl.run(context, if (woke == Wake.Music) "play_favorites" else "pause") }
                    return@Microphone
                }
                if (woke == Wake.Video || woke == Wake.Stop) {
                    // "Friday Video" starts a recording or ends the running one; "Friday Stopp" ends it.
                    recent.clear()
                    if (GlassesCamera.recording.value) GlassesCamera.stopVideo()
                    else if (woke == Wake.Video) quickVideo()
                    return@Microphone
                }
                if (woke == Wake.Photo) {
                    // "Friday Foto": photo straight to the gallery, no conversation. Two chimes = saved.
                    Diag.log("quick photo")
                    recent.clear()
                    scope.launch { quickPhoto() }
                    return@Microphone
                }
                if (woke != null) {
                    Diag.log("awake ($woke)")
                    awake = true
                    lastActivityAt = now
                    nudgedAt = 0L
                    sleepAfterReply = false
                    chime.wake()
                    if (atHome() == true) scope.launch { glanceAround() }
                    if (shouldStartFastCamera()) {
                        GlassesCamera.startPeriodicCapture(GlassesCamera.FAST_CAMERA_MS)
                    }
                    // Name plus a request in one breath: pass the request on. Name alone ("Hey Ronie"):
                    // send nothing, so there's nothing to reply to; the chime says Ronie is listening.
                    if (woke == Wake.WithRequest) recent.forEach { session?.sendAudio(it) }
                    recent.clear()
                    _status.value = VoiceStatus.Listening
                }
                return@Microphone
            }
            // Activity = Ronie talking or working on a tool (a web search can take 20 s), or anything the user says
            // (from Gemini's live transcript, so a soft voice counts and room noise doesn't). Normal pauses don't end
            // the conversation, and Ronie never asks "Aur kuch?" or falls asleep while the user waits for an answer.
            val busy = speaker.busy() || replying || session?.toolRunning == true
            if (busy) lastActivityAt = now
            if (needsName && !busy) {
                val quietFor = now - lastActivityAt
                when {
                    // The user said bye and Ronie has finished its goodbye. (Not turnDone: switching the glasses back
                    // to their mic clears that flag first, so with glasses on this never fired.)
                    sleepAfterReply -> {
                        goToSleep("conversation ended")
                        return@Microphone
                    }
                    // 8 s quiet after Friday's last words: back to waiting for "Friday" (no "anything else?").
                    quietFor > (if (liveJob?.isActive == true) LIVE_QUIET_MS else SLEEP_AFTER_QUIET_MS) -> {
                        goToSleep("quiet for ${SLEEP_AFTER_QUIET_MS / 1000} s")
                        return@Microphone
                    }
                }
            }
            if (!route.speakingMode) session?.sendAudio(chunk)
            val s = _status.value
            if (s == VoiceStatus.Listening || s == VoiceStatus.Speaking) {
                _status.value = if (speaker.busy()) VoiceStatus.Speaking else VoiceStatus.Listening
            }
        }
        var modelIndex = 0
        try {
            while (scope.isActive && job?.isActive == true) {
                if (mode == "interview_live") {
                    session = null
                    _status.value = VoiceStatus.Listening
                    cues.begin()
                    while (mode == "interview_live" && job?.isActive == true) delay(300)
                    cues.end()
                    continue
                }
                _status.value = VoiceStatus.Starting
                _detail.value = "Verbinde…"
                // Without a server (own Gemini key on the phone) the session starts right here.
                val standalone = Standalone.active(context)
                // After a network change the brain reconnects too: wait for it briefly instead of failing at once.
                if (!standalone && brain.state.value != BrainState.Connected) {
                    withTimeoutOrNull(10_000) { brain.state.first { it == BrainState.Connected } }
                }
                val ready: JsonObject = if (standalone) {
                    Standalone.ready(context, (context.applicationContext as? RonieApplication)?.userName.orEmpty())
                } else try {
                    brain.request("live.start", JsonObject(buildMap {
                        put("mode", JsonPrimitive(mode))
                        atHome()?.let { put("home", JsonPrimitive(it)) }
                    }), 15_000)
                } catch (e: BrainException) {
                    fail(e.message ?: "Server nicht erreichbar"); delay(3_000); continue
                } catch (e: TimeoutCancellationException) {
                    fail("Der Server hat nicht geantwortet"); delay(3_000); continue
                }
                val config = ready["config"]!!.jsonObject
                val models = config["models"]!!.jsonArray.map { it.jsonPrimitive.content }
                if (modelIndex >= models.size) {
                    fail("Kein Sprachmodell konnte starten. Prüfe den Gemini-Schlüssel und sein Gratis-Kontingent.")
                    return
                }
                val ended = CompletableDeferred<Boolean>() // true = the session had started
                val model = models[modelIndex]
                // Resume only with the model that made the handle, and only while Gemini still keeps it.
                val handle = resumeHandle?.takeIf {
                    resumeModel == model && SystemClock.elapsedRealtime() - resumeHandleAt < RESUME_VALID_MS
                }
                if (handle == null) forgetConversation()
                val s = LiveSession(
                    token = ready["token"]!!.jsonPrimitive.content,
                    url = ready["url"]!!.jsonPrimitive.content,
                    model = model,
                    config = config,
                    brain = brain,
                    speaker = speaker,
                    scope = scope,
                    listener = object : LiveSession.Listener {
                        override fun onReady() {
                            _status.value = if (awake || wake == null || mode != "assistant") VoiceStatus.Listening else VoiceStatus.Waiting
                            _detail.value = "Hört zu"
                        }
                        override fun onSetupFailed(reason: String) {
                            _detail.value = "$model startete nicht: $reason"
                            ended.complete(false)
                        }
                        override fun onResumeHandle(handle: String) {
                            resumeHandle = handle
                            resumeHandleAt = SystemClock.elapsedRealtime()
                            resumeModel = model
                        }
                        override fun onClosed() { ended.complete(true) }
                        override fun onTurnComplete() {
                            turnDone = true
                            replying = false
                        }
                        override fun onUserSpeaking() {
                            // Counted while they talk, not only when their turn ends: a long question isn't silence.
                            lastActivityAt = SystemClock.elapsedRealtime()
                            nudgedAt = 0L
                        }
                        override fun onTranscript(who: String, text: String) {
                            _lines.value = (_lines.value + Line(who, text)).takeLast(20)
                            lastActivityAt = SystemClock.elapsedRealtime()
                            if (who == "you") nudgedAt = 0L // they answered: the conversation goes on
                            noticeGoodbye(who, text)
                        }
                    },
                    canInterrupt = { route.canInterrupt },
                    beforePlay = {
                        turnDone = false
                        replying = true
                        route.forSpeaking()
                    },
                    localTool = ::runLocalTool,
                    resumeHandle = handle,
                    authParam = if (ready["auth"]?.jsonPrimitive?.content == "key") "key" else "access_token",
                )
                session = s
                s.open(http)
                val started = ended.await()
                session = null
                if (!started) {
                    // A stale handle can fail the setup: try the same model once more without it first.
                    if (handle != null) { Diag.log("resuming failed; starting a fresh conversation"); forgetConversation() }
                    else modelIndex++ // try the next Live model
                }
            }
        } catch (e: Throwable) {
            Log.w("RonieVoice", "voice loop ended", e)
            throw e
        } finally {
            GlassesCamera.stopPeriodicCapture()
            session?.close()
            session = null
            mic.release()
            cues.end()
            cues.release()
            speaker.release()
            chime.release()
            this.chime = null
            GlassesCamera.pauseCallAudio = null
            GlassesCamera.resumeCallAudio = null
            route.stop()
        }
    }

    // The last words of each side, to notice a goodbye even when the voice model forgets to call end_conversation.
    private var heardTail = ""
    private var saidTail = ""

    private fun noticeGoodbye(who: String, text: String) {
        if (!awake) return
        if (who == "you") heardTail = (heardTail + " " + text).takeLast(120) else saidTail = (saidTail + " " + text).takeLast(120)
        if (who == "you" && USER_STOP.containsMatchIn(heardTail.lowercase())) {
            // "Friday Stopp" / "Danke Friday": end right away, even mid-answer.
            Diag.log("stop heard: ${text.take(40)}")
            session?.mute()
            replying = false
            goToSleep("user said stop/thanks")
            return
        }
        if (USER_GOODBYE.containsMatchIn(heardTail.lowercase()) || RONIE_GOODBYE.containsMatchIn(saidTail.lowercase())) {
            Diag.log("goodbye noticed (${if (who == "you") "user" else "Ronie"}): ${text.take(40)}")
            sleepAfterReply = true // after Ronie's goodbye finishes, back to waiting for "Ronie"
            heardTail = ""
            saidTail = ""
        }
    }

    private var chime: Chime? = null

    /**
     * The phone switched networks (Wi-Fi ↔ mobile). The Live connection would hang until its pings time out, so it
     * is closed now; the loop opens a new one at once and resumes the conversation with the handle.
     */
    fun onNetworkChanged() {
        val s = session ?: return
        Diag.log("network changed: reconnecting the voice session")
        s.close()
    }

    /** "Gespräch beenden" in the notification: Friday stops talking and waits for its name again. */
    fun endConversation() {
        if (!awake) return
        session?.mute()
        replying = false
        goToSleep("ended from the notification")
    }

    private fun goToSleep(why: String) {
        stopLiveCamera()
        GlassesCamera.stopPeriodicCapture()
        chime?.sleep() // the falling chime: Ronie is waiting for its name again
        heardTail = ""
        saidTail = ""
        awake = false
        nudgedAt = 0L
        sleepAfterReply = false
        Diag.log("back to waiting for the wake word ($why)")
        _status.value = VoiceStatus.Waiting
    }

    private var lastGlanceAt = 0L

    /**
     * At home, a photo as the user calls Ronie, so the brain knows which screen is in front of them (laptop or TV)
     * and shows things there. At most once a minute; the photo isn't kept.
     */
    private suspend fun glanceAround() {
        val now = SystemClock.elapsedRealtime()
        if (now - lastGlanceAt < 60_000) return
        lastGlanceAt = now
        brain.send("surroundings.pending", JsonObject(emptyMap())) // so "show" waits for this photo
        try {
            val (jpeg, _) = GlassesCamera.getLatestOrTakePhoto(maxAgeMs = 3_000L, maxSide = 640)
            brain.send("surroundings", JsonObject(mapOf(
                "image_b64" to JsonPrimitive(android.util.Base64.encodeToString(jpeg, android.util.Base64.NO_WRAP)))))
            Diag.log("surroundings: photo sent (${jpeg.size / 1024} KB)")
        } catch (e: Exception) {
            brain.send("surroundings", JsonObject(emptyMap())) // no photo: don't keep "show" waiting
            Diag.log("surroundings: no photo (${e.message})")
        }
    }

    /** "look": take a photo with the glasses; "end_conversation": back to waiting for the name after the goodbye. */
    /** "Friday Foto" and the take_photo tool: a glasses photo saved to the gallery (Bilder/Friday). */
    private suspend fun quickPhoto(): String? = try {
        val name = com.ronie.app.glasses.QuickCapture.photo(context)
        chime?.wake(); delay(250); chime?.wake()
        _detail.value = "Foto gespeichert"
        name
    } catch (e: Exception) {
        Diag.log("quick photo failed: ${e.message}")
        chime?.sleep()
        _detail.value = "Foto fehlgeschlagen: ${e.message}"
        null
    }

    /** "Friday Video" and record_video: records in the background until stopped or 3 minutes pass (Filme/Friday). */
    private fun quickVideo() {
        if (videoJob?.isActive == true) return
        Diag.log("quick video")
        videoJob = scope.launch {
            try {
                val name = com.ronie.app.glasses.QuickCapture.video(context) {
                    chime?.wake()
                    _detail.value = "Video läuft … „Friday Stopp“ beendet"
                }
                chime?.wake(); delay(250); chime?.wake()
                _detail.value = "Video gespeichert: $name"
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Diag.log("quick video failed: ${e.message}")
                chime?.sleep()
                _detail.value = "Video fehlgeschlagen: ${e.message}"
            }
        }
    }

    private suspend fun runLocalTool(name: String, args: JsonObject, session: LiveSession): JsonObject? {
        if (name == "live_camera") {
            val on = (args["action"]?.jsonPrimitive?.content ?: "start") != "stop"
            return JsonObject(mapOf("result" to JsonPrimitive(if (on) startLiveCamera(session) else stopLiveCamera())))
        }
        val p = com.ronie.app.phone.PhoneActions
        fun str(k: String) = args[k]?.jsonPrimitive?.content
        fun num(k: String) = str(k)?.toDoubleOrNull()
        val phone: Map<String, String>? = when (name) {
            "set_timer" -> p.setTimer(context, ((num("minutes") ?: 0.0) * 60 + (num("seconds") ?: 0.0)).toInt(), str("label"))
            "set_alarm" -> p.setAlarm(context, num("hour")?.toInt() ?: -1, num("minute")?.toInt() ?: 0, str("label"))
            "navigate" -> p.navigate(context, str("destination").orEmpty(), str("mode"))
            "call_contact" -> p.call(context, str("name").orEmpty())
            "calendar_events" -> p.calendar(context, str("range") ?: "today")
            else -> null
        }
        if (phone != null) {
            if (name == "navigate" || name == "call_contact") sleepAfterReply = true
            return JsonObject(phone.mapValues { JsonPrimitive(it.value) })
        }
        if (name == "play_music") {
            val action = args["action"]?.jsonPrimitive?.content ?: "play_favorites"
            // Starting music ends the conversation, so Spotify isn't muffled by the call link.
            if (action == "play_favorites" || action == "resume") sleepAfterReply = true
            return JsonObject(mapOf("result" to JsonPrimitive(MusicControl.run(context, action))))
        }
        if (name == "smart_home") {
            val result = com.ronie.app.home.HomeControl.run(
                context,
                action = args["action"]?.jsonPrimitive?.content ?: "list",
                target = args["target"]?.jsonPrimitive?.content.orEmpty(),
                value = args["value"]?.jsonPrimitive?.content?.toDoubleOrNull(),
            )
            return JsonObject(result.mapValues { JsonPrimitive(it.value) })
        }
        if (name == "record_video") {
            val action = args["action"]?.jsonPrimitive?.content ?: "start"
            return if (action == "stop") {
                val running = GlassesCamera.recording.value
                GlassesCamera.stopVideo()
                JsonObject(mapOf("result" to JsonPrimitive(if (running) "stopped, saving to Filme/Friday" else "no recording running")))
            } else {
                quickVideo()
                JsonObject(mapOf("result" to JsonPrimitive("recording started (max 3 minutes)")))
            }
        }
        if (name == "take_photo") {
            val saved = quickPhoto()
            return JsonObject(mapOf(if (saved != null) "saved" to JsonPrimitive("Bilder/Friday/$saved")
                else "error" to JsonPrimitive(_detail.value)))
        }
        if (name == "battery") {
            return JsonObject(Battery.describe(context).mapValues { JsonPrimitive(it.value) })
        }
        if (name == "set_mode") {
            val wanted = args["mode"]?.jsonPrimitive?.content.orEmpty()
            val known = com.ronie.app.MODES.firstOrNull { it.equals(wanted, ignoreCase = true) }
                ?: return JsonObject(mapOf("error" to JsonPrimitive("There's no mode called '$wanted'.")))
            Diag.log("mode change by voice: $known")
            // After Ronie has said so: interview modes restart the voice session.
            scope.launch {
                delay(3_000)
                withContext(Dispatchers.Main) { onModeRequest?.invoke(known) }
            }
            return JsonObject(mapOf("result" to JsonPrimitive("Switching to $known. Say so in a few words.")))
        }
        if (name == "end_conversation") {
            sleepAfterReply = true
            return JsonObject(mapOf("result" to JsonPrimitive("Done. Say your short goodbye now if you haven't.")))
        }
        Standalone.takeIf { it.active(context) }?.runTool(context, name, args)?.let { return it }
        if (name != "look") return null
        brain.event("vision", "Hole Foto von der Brille")
        return try {
            val (jpeg, ageMs) = GlassesCamera.getLatestOrTakePhoto(maxAgeMs = 3500L)
            val note = if (ageMs > 0) "Pulled fresh cached photo (${jpeg.size / 1024} KB, ${ageMs}ms ago)"
                       else "Captured photo (${jpeg.size / 1024} KB)"
            brain.event("vision", note)
            Diag.log(note)
            session.afterNextToolReply {
                session.sendImageTurn(
                    jpeg,
                    "This is a fresh photo from my glasses, taken just now. It replaces any earlier photo. Answer my " +
                        "question only from what is actually in this photo. For any later question about what I'm " +
                        "looking at or holding, call look again for a new photo.",
                )
            }
            JsonObject(mapOf("result" to JsonPrimitive("The photo is coming in the next message. Say nothing until it arrives.")))
        } catch (e: Exception) {
            brain.event("error", "Brillenfoto fehlgeschlagen: ${e.message}")
            JsonObject(mapOf("error" to JsonPrimitive("Couldn't take a photo: ${e.message}")))
        }
    }

    private fun loud(pcm: ByteArray): Boolean {
        var i = 0
        while (i + 1 < pcm.size) {
            val s = ((pcm[i + 1].toInt() shl 8) or (pcm[i].toInt() and 0xFF)).toShort().toInt()
            if (s > SPEECH_LEVEL || s < -SPEECH_LEVEL) return true
            i += 2
        }
        return false
    }

    private companion object {
        val USER_GOODBYE = Regex(
            "\\b(bye|bye bye|bye-bye|goodbye|that'?s all|that is all|no thanks|bas itna( hi)?|kuch nahi chahiye|" +
                "aur kuch nahi|chalo bye|alvida|good night)\\b|बाय|अलविदा|कुछ नहीं चाहिए|बस इतना"
        )
        val RONIE_GOODBYE = Regex("\\b(bye|goodbye|tschüss|tschau|ciao|auf wiedersehen|bis bald|bis später|good night)\\b")
        // Ends the conversation at once: "Friday Stopp", "Stopp Friday", "Danke Friday", "Merci Friday", "das wär's".
        val USER_STOP = Regex(
            "\\bfriday[,.!]?\\s+stop+\\b|\\bstop+[,.!]?\\s+friday\\b|\\b(danke|merci|thanks|thank you)[,.!]?\\s+friday\\b|" +
                "\\bdas w[aä]r'?s\\b|\\bdas isch alles\\b|\\bnein,? danke\\b|\\btschüss\\b|\\bciao\\b"
        )
        const val MUSIC_GONE_MS = 3_000L // music silent this long: take the call link back
        const val RESUME_VALID_MS = 110 * 60_000L // Gemini keeps a resumable conversation for 2 h
        const val LIVE_FRAME_MS = 1_000L // live camera: one frame per second, like VisionClaw
        const val LIVE_QUIET_MS = 120_000L // with the live camera on the user may work silently for a while
        const val SLEEP_AFTER_QUIET_MS = 8_000L // this much quiet after Friday's last words: wait for "Friday" again
        const val QUIET_NOTE = "(Note from the app, not the user, don't read it out: the user has been quiet for a " +
            "while. Ask in a few words, in their language, whether they need anything else. If they say no, just say a " +
            "short bye.)"
        const val SPEECH_LEVEL = 1500
    }

    private fun fail(message: String) {
        _status.value = VoiceStatus.Error
        _detail.value = message
    }
}
