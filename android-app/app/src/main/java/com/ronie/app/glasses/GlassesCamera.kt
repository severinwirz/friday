package com.ronie.app.glasses

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.meta.wearable.dat.camera.Camera
import com.meta.wearable.dat.camera.Stream
import com.meta.wearable.dat.camera.addCamera
import com.meta.wearable.dat.camera.photo.Photo
import com.meta.wearable.dat.camera.photo.types.PhotoQuality
import com.meta.wearable.dat.camera.photo.types.PhotoResolution
import com.meta.wearable.dat.camera.photo.types.PhotoState
import com.meta.wearable.dat.camera.types.PhotoData
import com.meta.wearable.dat.camera.types.StreamConfiguration
import com.meta.wearable.dat.camera.types.StreamState
import com.meta.wearable.dat.camera.types.VideoFrame
import com.meta.wearable.dat.camera.types.VideoQuality
import com.meta.wearable.dat.core.Wearables
import com.meta.wearable.dat.core.selectors.AutoDeviceSelector
import com.meta.wearable.dat.core.selectors.DeviceSelector
import com.meta.wearable.dat.core.selectors.SpecificDeviceSelector
import com.meta.wearable.dat.core.session.DeviceSession
import com.meta.wearable.dat.core.session.DeviceSessionState
import com.meta.wearable.dat.core.types.DeviceIdentifier
import com.meta.wearable.dat.core.types.DeviceSessionError
import com.meta.wearable.dat.core.types.DonState
import com.meta.wearable.dat.core.types.HingeState
import com.meta.wearable.dat.core.types.LinkState
import com.meta.wearable.dat.core.types.Permission
import com.meta.wearable.dat.core.types.PermissionStatus
import com.meta.wearable.dat.core.types.RegistrationState
import com.ronie.app.voice.Diag
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

/** [needsGlassesUpdate]: the glasses' software must be updated in the Meta AI app before apps can use the camera. */
class CameraException(message: String, val needsGlassesUpdate: Boolean = false) : Exception(message)

/** What the user should hear or read for each reason the glasses end a session. */
private fun explain(error: DeviceSessionError?): CameraException {
    val deviceId = Wearables.devices.value.firstOrNull()
    val meta = deviceId?.let { Wearables.devicesMetadata[it]?.value }
    return when (error) {
        DeviceSessionError.DAT_APP_ON_THE_GLASSES_UPDATE_REQUIRED, DeviceSessionError.INSUFFICIENT_SDK_VERSION ->
            CameraException("Die Brille braucht ein Software-Update, bevor Friday die Kamera nutzen kann. Tippe auf Software der Brille aktualisieren.", needsGlassesUpdate = true)
        DeviceSessionError.CAPABILITY_DENIED ->
            CameraException("Der Kamerazugriff ist in der Meta AI App nicht erlaubt. Öffne in Friday Geräte und tippe auf Kamera erlauben.")
        DeviceSessionError.NO_ELIGIBLE_DEVICE -> when {
            Wearables.registrationState.value != RegistrationState.REGISTERED ->
                CameraException("Friday ist nicht mit der Meta AI App verbunden. Öffne Geräte und tippe auf Brille verbinden.")
            Wearables.devices.value.isEmpty() ->
                CameraException("Keine Ray-Ban Meta in der Meta AI App gefunden. Setz sie auf und prüfe die Meta AI App.")
            meta?.hingeState == HingeState.CLOSED ->
                CameraException("Die Brille ist zugeklappt. Klappe beide Bügel auf, um sie einzuschalten.")
            meta?.donState == DonState.DOFFED ->
                CameraException("Setz die Brille auf und prüfe, ob sie eingeschaltet ist.")
            meta?.linkState != LinkState.CONNECTED ->
                CameraException("Die Bluetooth-Verbindung der Brille wird neu aufgebaut. Setz sie auf und warte kurz.")
            else ->
                CameraException("Die Brille ist nicht bereit. Setz sie auf, klappe beide Bügel auf und prüfe Bluetooth.")
        }
        DeviceSessionError.DEVICE_DISCONNECTED ->
            CameraException("Die Brille hat die Verbindung verloren. Setz sie auf und prüfe Bluetooth.")
        DeviceSessionError.THERMAL_CRITICAL, DeviceSessionError.THERMAL_EMERGENCY ->
            CameraException("Die Brille ist gerade zu warm für die Kamera.")
        DeviceSessionError.BATTERY_CRITICAL, DeviceSessionError.PEAK_POWER_SHUTDOWN ->
            CameraException("Der Akku der Brille ist zu schwach für die Kamera.")
        DeviceSessionError.SESSION_ALREADY_EXISTS ->
            CameraException("Eine andere App nutzt gerade die Kamera der Brille.")
        DeviceSessionError.SESSION_ENDED_BY_DEVICE ->
            CameraException(
                "Die Brille hat die Kamera beendet. Vielleicht braucht sie ein Update: Tippe auf Software der Brille aktualisieren.",
                needsGlassesUpdate = true,
            )
        null -> CameraException("Die Brille hat die Sitzung beendet.")
        else -> CameraException("Die Brille hat die Sitzung beendet (${error.description}).")
    }
}

/** The session, camera and running video stream that belong together (photos come from the stream,
 *  as in Meta's CameraAccess sample, which works on the user's glasses). */
private class OpenCamera(
    val session: DeviceSession,
    val camera: Camera,
    val stream: Stream,
    /** Collects the stream's frames (fast camera only); cancelled when the camera closes. */
    val frames: Job? = null,
)

/**
 * Takes photos with the glasses' camera through Meta's Wearables SDK. The user first connects Ronie
 * to the Meta AI app (registration) and allows camera access; both are buttons on the Devices screen.
 *
 * Supports fast periodic capture (taking a picture every second into a live memory cache),
 * allowing Ronie to answer "what am I looking at?" in milliseconds instead of waiting for a 4s camera cycle.
 *
 * Meta's SDK needs BLUETOOTH_SCAN to keep seeing the glasses. Without it the first session can work
 * and every later one fails with "The glasses aren't connected" while the link stays DISCONNECTED.
 * Starting a camera session also fights the glasses' HFP/SCO call link, so [pauseCallAudio] lets the
 * voice controller drop it for the handshake and bring it back afterwards.
 */
object GlassesCamera {
    val registration: StateFlow<RegistrationState> get() = Wearables.registrationState

    suspend fun cameraAllowed(): Boolean =
        Wearables.checkPermissionStatus(Permission.CAMERA).getOrNull() is PermissionStatus.Granted

    private lateinit var appContext: Context

    private val _nearbyGranted = MutableStateFlow(true)
    /** True when both BLUETOOTH_CONNECT and BLUETOOTH_SCAN are granted to Ronie. */
    val nearbyGranted: StateFlow<Boolean> = _nearbyGranted

    /** The voice controller installs these so a camera handshake can briefly drop the glasses' call link. */
    @Volatile
    var pauseCallAudio: (() -> Unit)? = null
    @Volatile
    var resumeCallAudio: (() -> Unit)? = null
    /** Told true while a camera session is open, so the voice route keeps the call link stable. */
    @Volatile
    var onCameraActive: ((Boolean) -> Unit)? = null

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    @Volatile
    private var periodicJob: Job? = null
    @Volatile
    private var lastPeriodicJob: Job? = null
    @Volatile
    private var consecutiveFailures = 0

    /** Last EXIF orientation logged, so a fixed camera rotation is reported once instead of every frame. */
    @Volatile
    private var lastExifOrientation = Int.MIN_VALUE

    // A standalone photo keeps its session open briefly. The glasses can take ~10 s to accept a
    // new session after the previous one closes, so rapid follow-up shots reuse this one.
    @Volatile private var standby: OpenCamera? = null
    @Volatile private var standbyAt = 0L
    @Volatile private var standbyJob: Job? = null

    @Volatile
    var latestPhoto: ByteArray? = null
        private set

    @Volatile
    var latestPhotoAt: Long = 0L
        private set

    /** Recent frames, newest last. The oldest is dropped once [MAX_CACHED_PHOTOS] is reached. */
    private class CachedPhoto(val jpeg: ByteArray, val at: Long)
    private val cacheLock = Any()
    private val photoCache = ArrayDeque<CachedPhoto>()

    // Emits new photos to waiters (replay = 0 guarantees no stale historical photos are ever returned)
    private val _newPhotoFlow = MutableSharedFlow<ByteArray>(replay = 0, extraBufferCapacity = 1)
    val newPhotoFlow: SharedFlow<ByteArray> = _newPhotoFlow.asSharedFlow()

    // Holds the latest photo for UI previews (StateFlow)
    private val _latestPhotoFlow = MutableStateFlow<ByteArray?>(null)
    val latestPhotoFlow: StateFlow<ByteArray?> = _latestPhotoFlow

    private val _isPeriodicActive = MutableStateFlow(false)
    val isPeriodicActive: StateFlow<Boolean> = _isPeriodicActive

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError

    private const val CALL_AUDIO_SETTLE_MS = 350L
    private const val LINK_WAIT_MS = 8_000L
    private const val MAX_VIDEO_MS = 180_000L
    private const val VIDEO_FPS = 24
    private const val STREAM_SETTLE_MS = 700L
    private const val SESSION_START_TIMEOUT_MS = 15_000L
    private const val CAMERA_START_TIMEOUT_MS = 8_000L
    private const val MAX_RETRY_BACKOFF_MS = 3_000L
    /** How long a standalone photo keeps its session open for a quick follow-up shot. */
    private const val STANDBY_IDLE_MS = 45_000L
    /** At most this many recent photos stay in memory; each new frame overwrites the oldest. */
    private const val MAX_CACHED_PHOTOS = 20
    /** Fast camera from the video stream: the SDK decodes 2 frames a second to YUV, we keep the newest. */
    private const val FRAME_STREAM_FPS = 2
    /** No usable stream frame this long after the start: fall back to a photo each second. */
    private const val FRAME_WAIT_MS = 6_000L
    /** Stream frames didn't work on this phone/glasses: stay with photos until the app restarts. */
    @Volatile private var streamFramesBroken = false
    /** The newest decoded frame of the fast-camera stream (I420), replaced 2× a second. */
    private class RawFrame(val yuv: ByteArray, val width: Int, val height: Int, val at: Long)
    @Volatile private var latestFrame: RawFrame? = null
    @Volatile private var lastFrameFormatLog = ""
    /** Fast camera during a conversation: one fresh photo a second, so "what am I looking at?" sees the moment. */
    const val FAST_CAMERA_MS = 1_000L

    fun init(context: Context) {
        appContext = context.applicationContext
        refreshPermissions()
    }

    fun refreshPermissions() {
        _nearbyGranted.value = nearbyPermissionsGranted()
    }

    /** What the Meta SDK reports right now, for the diagnosis line on the Geräte screen. */
    /** What the status pill shows: label and ok (true), warning (false) or neutral (null). */
    fun statusLabel(): Pair<String, Boolean?> {
        if (registration.value != RegistrationState.REGISTERED) return "Nicht verbunden" to false
        val recentPhoto = latestPhotoAt != 0L && SystemClock.elapsedRealtime() - latestPhotoAt < 60_000L
        if (_recording.value) return "Video läuft" to true
        if (standby != null || periodicJob?.isActive == true || recentPhoto) return "Kamera aktiv" to true
        val devices = Wearables.devices.value
        if (devices.isEmpty()) return "Keine Brille" to false
        val meta = devices.mapNotNull { Wearables.devicesMetadata[it]?.value }
        return when {
            meta.any { it.linkState == LinkState.CONNECTED } -> "Brille bereit" to true
            meta.any { it.hingeState == HingeState.CLOSED } -> "Brille zugeklappt" to null
            else -> "Bereit" to null // the link often reports DISCONNECTED until a photo asks for it
        }
    }

    fun debugState(): String {
        val devs = Wearables.devices.value
        val lines = devs.mapIndexed { i, id ->
            val m = Wearables.devicesMetadata[id]?.value
            "Brille ${i + 1}: Verbindung=${m?.linkState ?: "?"} · Bügel=${m?.hingeState ?: "?"} · getragen=${m?.donState ?: "?"}"
        }
        return (listOf(
            "Anmeldung: ${registration.value} · Brillen gemeldet: ${devs.size}",
            "Geräte in der Nähe erlaubt: ${if (nearbyPermissionsGranted()) "ja" else "NEIN"}",
        ) + lines + listOfNotNull(_lastError.value?.let { "Letzter Fehler: $it" })).joinToString("\n")
    }

    private fun nearbyPermissionsGranted(): Boolean {
        if (!::appContext.isInitialized) return true
        return ContextCompat.checkSelfPermission(appContext, Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(appContext, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
    }

    /** Adds a frame to the rolling cache, overwriting the oldest once 20 are stored. */
    private fun rememberPhoto(jpeg: ByteArray) {
        val now = SystemClock.elapsedRealtime()
        synchronized(cacheLock) {
            photoCache.addLast(CachedPhoto(jpeg, now))
            while (photoCache.size > MAX_CACHED_PHOTOS) photoCache.removeFirst()
            latestPhoto = jpeg
            latestPhotoAt = now
        }
        _latestPhotoFlow.value = jpeg
        _newPhotoFlow.tryEmit(jpeg)
    }

    private fun newestPhoto(): CachedPhoto? = synchronized(cacheLock) { photoCache.lastOrNull() }

    /** A frame has been handed to a caller; the older frames are no longer needed. */
    private fun clearPhotoCache() = synchronized(cacheLock) {
        photoCache.clear()
        latestPhoto = null
        latestPhotoAt = 0L
    }

    /**
     * Start capturing pictures periodically (default every [FAST_CAMERA_MS]) in the background.
     * Keeps an open DeviceSession and Photo capability to avoid the 2-3s session negotiation delay
     * on every shot.
     */
    fun startPeriodicCapture(intervalMs: Long = FAST_CAMERA_MS, maxSide: Int = 1024) {
        if (periodicJob?.isActive == true) return
        consecutiveFailures = 0
        _isPeriodicActive.value = true
        Diag.log("starting periodic camera capture (every ${intervalMs}ms)")
        val previous = lastPeriodicJob
        val job = scope.launch {
            val self = coroutineContext[Job]
            try {
                // The previous session may still be shutting down; a new session can't start until it has.
                previous?.join()
                while (isActive) {
                    if (registration.value != RegistrationState.REGISTERED) {
                        delay(2000L)
                        continue
                    }
                    if (!nearbyPermissionsGranted()) {
                        _lastError.value = "Berechtigung für Geräte in der Nähe nötig"
                        Diag.log("periodic camera: Nearby Devices permission is not granted")
                        delay(5_000L)
                        continue
                    }

                    var open: OpenCamera? = null
                    try {
                        val useFrames = !streamFramesBroken
                        latestFrame = null
                        open = if (useFrames) {
                            // Frames from the running video stream: no photo is triggered, so the glasses' camera
                            // and Bluetooth do far less work than a full photo every second.
                            openCamera(
                                maxWaitMs = 12_000L,
                                config = StreamConfiguration(videoQuality = VideoQuality.HIGH, frameRate = FRAME_STREAM_FPS),
                                onFrame = ::keepFrame,
                            )
                        } else {
                            openCamera(maxWaitMs = 12_000L)
                        }
                        consecutiveFailures = 0
                        _lastError.value = null
                        Diag.log("glasses camera session active; ${if (useFrames) "stream frames" else "photo"} every ${intervalMs}ms")
                        val openedAt = SystemClock.elapsedRealtime()
                        var usedAt = 0L

                        while (isActive) {
                            val shotAt = SystemClock.elapsedRealtime()
                            try {
                                val frame = latestFrame
                                val jpeg = when {
                                    !useFrames -> capture(open.stream)
                                    frame != null && frame.at > usedAt -> {
                                        usedAt = frame.at
                                        frameToJpeg(frame)
                                    }
                                    usedAt == 0L && shotAt - openedAt > FRAME_WAIT_MS -> {
                                        // Never got a frame we can read: photos from now on.
                                        streamFramesBroken = true
                                        Diag.log("fast camera: no stream frames after ${FRAME_WAIT_MS}ms; using photos")
                                        break
                                    }
                                    usedAt != 0L && shotAt - usedAt > FRAME_WAIT_MS ->
                                        throw CameraException("Der Kamera-Stream der Brille liefert keine Bilder mehr")
                                    else -> null // no new frame yet
                                }
                                if (jpeg == null) {
                                    delay(200L)
                                    continue
                                }
                                val scaled = shrink(jpeg, maxSide)
                                rememberPhoto(scaled)
                                _lastError.value = null
                                consecutiveFailures = 0
                                if (!useFrames) Diag.log("fast camera: photo captured (${scaled.size / 1024} KB)")
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                _lastError.value = e.message
                                Diag.log("periodic photo error: ${e.message}")
                                break // re-establish session on stream error
                            }
                            // The interval counts from the start of the shot, so "every second" really is one per second.
                            delay((intervalMs - (SystemClock.elapsedRealtime() - shotAt)).coerceAtLeast(100L))
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        consecutiveFailures++
                        _lastError.value = e.message
                        Diag.log("periodic camera session error ($consecutiveFailures): ${e.message}")
                        delay(minOf(MAX_RETRY_BACKOFF_MS, 1_000L * consecutiveFailures))
                    } finally {
                        open?.let { closeCamera(it) }
                    }
                }
            } finally {
                if (periodicJob === self) {
                    _isPeriodicActive.value = false
                    Diag.log("periodic camera capture stopped")
                }
            }
        }
        periodicJob = job
        lastPeriodicJob = job
    }

    /** Stop periodic background capture to save battery and release camera hardware. */
    fun stopPeriodicCapture() {
        val job = periodicJob ?: return
        if (job.isActive) Diag.log("periodic camera capture stopped")
        job.cancel()
        periodicJob = null
        _isPeriodicActive.value = false
        consecutiveFailures = 0
    }

    /**
     * Retrieves the most recent photo taken within [maxAgeMs] (default 3500ms).
     * Returns immediately (0ms) if a cached photo is ready, or waits for an in-flight
     * periodic capture, or falls back to a standalone capture.
     * Returns (jpegBytes, ageInMilliseconds).
     */
    suspend fun getLatestOrTakePhoto(
        maxAgeMs: Long = 3500L,
        waitInFlightMs: Long = 8_000L,
        maxSide: Int = 1024,
    ): Pair<ByteArray, Long> {
        val cached = newestPhoto()
        val age = cached?.let { SystemClock.elapsedRealtime() - it.at } ?: Long.MAX_VALUE
        if (cached != null && age <= maxAgeMs) {
            Diag.log("getLatestOrTakePhoto: using fresh cached photo (${age}ms old)")
            // Hand over the newest frame; older frames from the same moment aren't needed.
            clearPhotoCache()
            return cached.jpeg to age
        }

        // If periodic capture is running, wait for the next frame. A session that is still
        // reconnecting can take longer than the old 2.5 s, so give it up to 8 s before falling back.
        if (_isPeriodicActive.value && periodicJob?.isActive == true) {
            val next = withTimeoutOrNull(waitInFlightMs) {
                _newPhotoFlow.first()
            }
            if (next != null) {
                Diag.log("getLatestOrTakePhoto: received fresh in-flight periodic photo")
                clearPhotoCache()
                return next to 0L
            }
            Diag.log("getLatestOrTakePhoto: no periodic photo after ${waitInFlightMs}ms; trying standalone")
        }

        // Standalone fallback: clean capture directly
        Diag.log("getLatestOrTakePhoto: no fresh cached photo, capturing standalone photo")
        val photo = takePhoto(maxSide)
        return photo to 0L
    }

    /** One photo from the glasses, as a JPEG at most [maxSide] pixels on its longest side. */
    suspend fun takePhoto(maxSide: Int = 1024): ByteArray = withTimeout(45_000) {
        mutex.withLock {
            val wasPeriodic = _isPeriodicActive.value
            // If periodic capture is running, pause it and wait for its session to close
            val periodic = periodicJob
            if (periodic?.isActive == true) {
                Diag.log("takePhoto: temporarily pausing periodic capture for standalone shot")
                periodic.cancel()
                try { periodic.join() } catch (_: Exception) {}
                periodicJob = null
            }

            try {
                if (!nearbyPermissionsGranted()) {
                    throw CameraException(
                        "Friday braucht die Berechtigung für Geräte in der Nähe, um die Brille zu finden und neu zu verbinden. " +
                            "Öffne Geräte und tippe auf Geräte in der Nähe erlauben."
                    )
                }
                if (registration.value != RegistrationState.REGISTERED) {
                    throw CameraException("Friday ist noch nicht mit der Meta AI App verbunden (Geräte)")
                }

                val open = reusableOrOpenCamera()
                var keep = false
                try {
                    val jpeg = capture(open.stream)
                    val scaled = shrink(jpeg, maxSide)
                    rememberPhoto(scaled)
                    _lastError.value = null
                    keep = true
                    Diag.log("takePhoto: standalone photo captured (${scaled.size / 1024} KB)")
                    scaled
                } finally {
                    if (keep) keepStandby(open) else closeCamera(open)
                }
            } finally {
                // If periodic capture was active before standalone capture, resume it
                if (wasPeriodic) {
                    closeStandby()
                    startPeriodicCapture()
                }
            }
        }
    }

    private val _recording = MutableStateFlow(false)
    /** True while "Friday Video" records. */
    val recording: StateFlow<Boolean> = _recording
    @Volatile private var stopVideoSignal: CompletableDeferred<Unit>? = null

    /** Ends a running [recordVideo]; does nothing when none runs. */
    fun stopVideo() {
        stopVideoSignal?.complete(Unit)
    }

    /**
     * Records the glasses camera (HEVC, no sound) into [file] until [stopVideo] or [maxMs].
     * Holds the camera for the whole recording, so photos wait until it ends.
     * Returns false if no frame was written.
     */
    suspend fun recordVideo(file: File, maxMs: Long = MAX_VIDEO_MS, onStarted: () -> Unit = {}): Boolean = mutex.withLock {
        val periodic = periodicJob
        if (periodic?.isActive == true) {
            periodic.cancel()
            try { periodic.join() } catch (_: Exception) {}
            periodicJob = null
        }
        if (!nearbyPermissionsGranted()) {
            throw CameraException("Friday braucht die Berechtigung für Geräte in der Nähe (Geräte → Geräte in der Nähe erlauben).")
        }
        if (registration.value != RegistrationState.REGISTERED) {
            throw CameraException("Friday ist noch nicht mit der Meta AI App verbunden (Geräte)")
        }
        closeStandby()
        val session = openSession(pickDevice())
        val stop = CompletableDeferred<Unit>()
        val writer = VideoCaptureHandler()
        var camera: Camera? = null
        var written = false
        stopVideoSignal = stop
        _recording.value = true
        try {
            camera = session.addCamera(
                StreamConfiguration(videoQuality = VideoQuality.HIGH, frameRate = VIDEO_FPS, compressVideo = true),
            ).getOrNull() ?: throw CameraException("Die Kamera der Brille liess sich nicht nutzen. Ist der Kamerazugriff erlaubt?")
            val stream = camera.stream
            writer.prepare(file.canonicalPath, false)
            coroutineScope {
                val frames = launch(Dispatchers.IO) {
                    stream.videoStream.collect { frame ->
                        if (!frame.isCompressed) return@collect
                        val buffer = frame.buffer
                        val bytes = ByteArray(buffer.remaining())
                        val start = buffer.position()
                        buffer.get(bytes)
                        buffer.position(start)
                        writer.writeVideoFrame(bytes, frame.presentationTimeUs, frame.width, frame.height, frame.isCodecConfig)
                    }
                }
                var failure: String? = null
                stream.start().onFailure { error, _ -> failure = error.description }
                failure?.let { throw CameraException("Die Videoaufnahme liess sich nicht starten: $it") }
                Diag.log("video: recording")
                onStarted()
                withTimeoutOrNull(maxMs) { stop.await() }
                frames.cancel()
            }
        } finally {
            withContext(NonCancellable) {
                try { camera?.stop() } catch (_: Exception) {}
                stopSession(session)
                written = runCatching { writer.stopRecording() }.getOrDefault(false)
                stopVideoSignal = null
                _recording.value = false
            }
        }
        Diag.log("video: stopped (${file.length() / 1024} KB, written=$written)")
        written
    }

    /** Reuses the session left open by a recent standalone photo, or opens a new one. */
    private suspend fun reusableOrOpenCamera(): OpenCamera {
        val existing = standby
        if (existing != null &&
            SystemClock.elapsedRealtime() - standbyAt < STANDBY_IDLE_MS &&
            existing.session.state.value == DeviceSessionState.STARTED &&
            existing.stream.state.value == StreamState.STREAMING
        ) {
            Diag.log("takePhoto: reusing open camera session")
            standbyJob?.cancel()
            standbyJob = null
            return existing
        }
        closeStandby()
        return openCamera(maxWaitMs = 25_000L)
    }

    /** Keeps a successful standalone session open for [STANDBY_IDLE_MS]. */
    private fun keepStandby(open: OpenCamera) {
        standby = open
        standbyAt = SystemClock.elapsedRealtime()
        standbyJob?.cancel()
        standbyJob = scope.launch {
            delay(STANDBY_IDLE_MS)
            mutex.withLock {
                if (standby === open) {
                    standby = null
                    standbyJob = null
                    Diag.log("takePhoto: closing idle camera session")
                    closeCamera(open)
                }
            }
        }
    }

    /** Closes the standby session. The caller must hold [mutex]. */
    private suspend fun closeStandby() {
        val open = standby ?: return
        standby = null
        standbyJob?.cancel()
        standbyJob = null
        closeCamera(open)
    }

    private suspend fun openCamera(
        maxWaitMs: Long,
        config: StreamConfiguration = StreamConfiguration(videoQuality = VideoQuality.HIGH, frameRate = VIDEO_FPS, compressVideo = true),
        onFrame: ((VideoFrame) -> Unit)? = null,
    ): OpenCamera {
        val deadline = SystemClock.elapsedRealtime() + maxWaitMs
        var attempt = 0
        var lastError: Exception? = null

        while (SystemClock.elapsedRealtime() < deadline) {
            attempt++
            val paused = pauseCallAudio
            paused?.invoke()
            try {
                // The call link (HFP/SCO) and the camera link share the glasses' Bluetooth
                // connection; give Android a moment to actually tear SCO down.
                if (paused != null) delay(CALL_AUDIO_SETTLE_MS)

                // No waiting for linkState: Meta's sample opens the session straight away, and on the
                // user's glasses the link only reports CONNECTED once a session asks for it.
                val session = openSession(pickDevice())
                try {
                    val camera = session.addCamera(config).getOrNull()
                        ?: throw CameraException("Die Kamera der Brille liess sich nicht nutzen. Ist der Kamerazugriff erlaubt?")
                    val stream = camera.stream
                    // Listen before start(), so the first frames aren't missed.
                    val frames = onFrame?.let { handler -> scope.launch { stream.videoStream.collect { handler(it) } } }
                    var failure: String? = null
                    stream.start().onFailure { error, _ -> failure = error.description }
                    failure?.let {
                        frames?.cancel()
                        try { camera.stop() } catch (_: Exception) {}
                        throw CameraException("Die Kamera der Brille startet nicht: $it")
                    }
                    val started = withTimeoutOrNull(CAMERA_START_TIMEOUT_MS) {
                        stream.state.first { it == StreamState.STREAMING }
                    }
                    if (started == null) {
                        frames?.cancel()
                        try { camera.stop() } catch (_: Exception) {}
                        throw CameraException("Die Kamera der Brille ist nicht rechtzeitig gestartet.")
                    }
                    delay(STREAM_SETTLE_MS) // first frames are dark until exposure settles
                    Diag.log("camera: stream running (attempt $attempt)")
                    return OpenCamera(session, camera, stream, frames)
                } catch (e: Exception) {
                    stopSession(session)
                    throw e
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = e
                Diag.log("camera: attempt $attempt failed: ${e.message}")
            } finally {
                resumeCallAudio?.invoke()
            }

            val remaining = deadline - SystemClock.elapsedRealtime()
            if (remaining > 0) {
                delay(minOf(MAX_RETRY_BACKOFF_MS, 500L * attempt).coerceAtMost(remaining))
            }
        }

        throw lastError ?: CameraException(unavailableMessage())
    }

    /** Waits until a paired glasses device reports a connected link. */
    private suspend fun awaitConnectedDevice(timeoutMs: Long): DeviceIdentifier? {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        var last: LinkState? = null
        while (SystemClock.elapsedRealtime() < deadline) {
            val deviceId = pickDevice()
            if (deviceId == null) {
                if (last != null) Diag.log("camera: no glasses paired; waiting")
                last = null
                delay(500L)
                continue
            }
            val meta = Wearables.devicesMetadata[deviceId]?.value
            if (meta?.hingeState == HingeState.CLOSED) {
                if (last != LinkState.DISCONNECTED) Diag.log("camera: glasses hinges closed; waiting for them to open")
                last = LinkState.DISCONNECTED
                delay(500L)
                continue
            }
            val link = meta?.linkState
            if (link == LinkState.CONNECTED) {
                if (last != LinkState.CONNECTED) Diag.log("camera: glasses link CONNECTED")
                return deviceId
            }
            if (link != last) {
                Diag.log("camera: glasses link ${link ?: "unknown"}; waiting for CONNECTED")
                last = link
            }
            delay(500L)
        }
        // linkState can stay DISCONNECTED until a session asks for the glasses (seen with worn, open glasses).
        // Like Meta's sample, try the session anyway; openSession reports a real failure.
        val fallback = pickDevice() ?: return null
        val meta = Wearables.devicesMetadata[fallback]?.value
        if (meta?.hingeState == HingeState.CLOSED) return null
        Diag.log("camera: link still ${meta?.linkState}; opening a session anyway")
        return fallback
    }

    /** The connected glasses if there are several; otherwise the first paired one. */
    private fun pickDevice(): DeviceIdentifier? {
        val devices = Wearables.devices.value
        return devices.firstOrNull { Wearables.devicesMetadata[it]?.value?.linkState == LinkState.CONNECTED }
            ?: devices.firstOrNull()
    }

    /** Creates and starts a session. First like Meta's own sample (AutoDeviceSelector: works on the
     *  user's glasses even when Friday's device list is stale after a re-pair), then pinned to [deviceId]
     *  (Auto can answer NO_ELIGIBLE_DEVICE before the don-sensor signal has arrived). */
    private suspend fun openSession(deviceId: DeviceIdentifier?): DeviceSession {
        return try {
            startSession(AutoDeviceSelector())
        } catch (e: CameraException) {
            if (deviceId == null) throw e
            Diag.log("camera: auto selector failed (${e.message}); trying the pinned device")
            startSession(SpecificDeviceSelector(deviceId))
        }
    }

    private suspend fun startSession(selector: DeviceSelector): DeviceSession {
        val created = Wearables.createSession(selector)
        val session = created.getOrNull() ?: throw explain(created.errorOrNull())

        var lastError: DeviceSessionError? = null
        val errors = scope.launch { session.errors.collect { lastError = it } }
        try {
            session.start()
            val state = withTimeoutOrNull(SESSION_START_TIMEOUT_MS) {
                session.state.first { it == DeviceSessionState.STARTED || it == DeviceSessionState.STOPPED }
            }
            when (state) {
                DeviceSessionState.STARTED -> return session
                DeviceSessionState.STOPPED -> throw explain(lastError)
                else -> throw CameraException("Die Brille hat sich nicht rechtzeitig verbunden. Setz sie auf und prüfe Bluetooth.")
            }
        } catch (e: Exception) {
            stopSession(session)
            throw e
        } finally {
            errors.cancel()
        }
    }

    private suspend fun stopSession(session: DeviceSession?) {
        if (session == null) return
        withContext(NonCancellable) {
            try { session.stop() } catch (_: Exception) {}
            withTimeoutOrNull(3_000L) {
                session.state.first { it == DeviceSessionState.STOPPED }
            }
        }
    }

    private suspend fun closeCamera(open: OpenCamera) {
        open.frames?.cancel()
        try { open.camera.stop() } catch (_: Exception) {}
        stopSession(open.session)
    }

    /** Keeps a copy of the newest decoded stream frame (only a buffer copy here; JPEG happens once a second). */
    private fun keepFrame(frame: VideoFrame) {
        if (frame.isCompressed) return
        val w = frame.width
        val h = frame.height
        val buffer = frame.buffer
        val size = buffer.remaining()
        val format = "${w}x$h, $size bytes"
        if (format != lastFrameFormatLog) {
            lastFrameFormatLog = format
            Diag.log("fast camera: stream frame $format")
        }
        if (w <= 0 || h <= 0 || size < w * h * 3 / 2) return // not the YUV 4:2:0 we expect
        val bytes = ByteArray(w * h * 3 / 2)
        val start = buffer.position()
        buffer.get(bytes)
        buffer.position(start)
        latestFrame = RawFrame(bytes, w, h, SystemClock.elapsedRealtime())
    }

    /** I420 (Y, then U, then V) to JPEG via NV21, which Android's YuvImage reads. */
    private fun frameToJpeg(frame: RawFrame): ByteArray {
        val w = frame.width
        val h = frame.height
        val ySize = w * h
        val quarter = ySize / 4
        val i420 = frame.yuv
        val nv21 = ByteArray(ySize + 2 * quarter)
        System.arraycopy(i420, 0, nv21, 0, ySize)
        var o = ySize
        for (i in 0 until quarter) {
            nv21[o++] = i420[ySize + quarter + i] // V
            nv21[o++] = i420[ySize + i] // U
        }
        return ByteArrayOutputStream().use { out ->
            android.graphics.YuvImage(nv21, android.graphics.ImageFormat.NV21, w, h, null)
                .compressToJpeg(android.graphics.Rect(0, 0, w, h), 90, out)
            out.toByteArray()
        }
    }

    /** One photo from a running stream, as JPEG (Meta's sample: stream.capturePhoto()). */
    private suspend fun capture(stream: Stream): ByteArray {
        var data: PhotoData? = null
        var error: String? = null
        stream.capturePhoto()
            .onSuccess { data = it }
            .onFailure { e, _ -> error = e.description }
        return when (val photo = data ?: throw CameraException("Foto fehlgeschlagen: ${error ?: "kein Bild"}")) {
            // HEIC keeps the glasses' EXIF orientation; shrink() reads it from the JPEG we write.
            is PhotoData.HEIC -> {
                val buf = photo.data.duplicate().apply { rewind() }
                val bytes = ByteArray(buf.remaining()).also { buf.get(it) }
                val orientation = try {
                    android.media.ExifInterface(java.io.ByteArrayInputStream(bytes))
                        .getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, android.media.ExifInterface.ORIENTATION_NORMAL)
                } catch (_: Exception) { android.media.ExifInterface.ORIENTATION_NORMAL }
                val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    ?: throw CameraException("Die Brille hat ein Foto geschickt, das Friday nicht lesen konnte")
                toJpeg(rotateForExif(bitmap, orientation))
            }
            is PhotoData.Bitmap -> toJpeg(photo.bitmap)
        }
    }

    private fun toJpeg(bitmap: Bitmap): ByteArray = ByteArrayOutputStream().use { out ->
        bitmap.compress(Bitmap.CompressFormat.JPEG, 95, out)
        out.toByteArray()
    }

    /** The most useful explanation for the current device state. */
    private fun unavailableMessage(): String {
        val meta = pickDevice()?.let { Wearables.devicesMetadata[it]?.value }
        return when {
            meta?.hingeState == HingeState.CLOSED ->
                "Die Brille ist zugeklappt. Klappe beide Bügel auf, um sie einzuschalten."
            meta?.donState == DonState.DOFFED ->
                "Setz die Brille auf und prüfe, ob sie eingeschaltet ist."
            meta?.linkState != LinkState.CONNECTED ->
                "Die Brille ist nicht verbunden. Setz sie auf, klappe beide Bügel auf und prüfe Bluetooth."
            else ->
                "Die Brille ist nicht bereit. Setz sie auf, klappe beide Bügel auf und prüfe Bluetooth."
        }
    }

    /** Scale down for the AI model: smaller uploads, faster answers, same understanding. */
    private fun shrink(image: ByteArray, maxSide: Int): ByteArray {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(image, 0, image.size, bounds)
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) sample *= 2
        val decoded = BitmapFactory.decodeByteArray(image, 0, image.size, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: throw CameraException("Die Brille hat ein Foto geschickt, das Friday nicht lesen konnte")

        // The glasses send the sensor image as-is and record the camera's rotation in EXIF.
        // BitmapFactory ignores that tag, so a photo taken in portrait arrives landscape and
        // sideways. Rotate it before scaling so the preview and the vision model see it upright.
        val orientation = exifOrientation(image)
        if (orientation != lastExifOrientation) {
            lastExifOrientation = orientation
            Diag.log("camera: photo ${bounds.outWidth}x${bounds.outHeight}, EXIF orientation $orientation")
        }
        val bitmap = rotateForExif(decoded, orientation)
        if (bitmap !== decoded) decoded.recycle()

        val scale = maxSide.toFloat() / maxOf(bitmap.width, bitmap.height)
        val sized = if (scale < 1f) {
            Bitmap.createScaledBitmap(bitmap, (bitmap.width * scale).toInt(), (bitmap.height * scale).toInt(), true)
        } else bitmap
        val out = ByteArrayOutputStream().also { sized.compress(Bitmap.CompressFormat.JPEG, 82, it) }.toByteArray()
        if (sized !== bitmap) sized.recycle()
        bitmap.recycle()
        return out
    }

    private fun exifOrientation(image: ByteArray): Int = try {
        ExifInterface(ByteArrayInputStream(image))
            .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
    } catch (_: Exception) {
        ExifInterface.ORIENTATION_NORMAL
    }

    /** Turns the decoded bitmap upright according to its EXIF orientation tag. */
    private fun rotateForExif(bitmap: Bitmap, orientation: Int): Bitmap {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.setScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.setRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.setScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.setRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.setRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.setRotate(-90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.setRotate(-90f)
            else -> return bitmap
        }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }
}
