package com.houseofswish.swishvision

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.hardware.camera2.CaptureRequest
import android.media.AudioAttributes
import android.media.SoundPool
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.util.Range
import android.util.Size
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.houseofswish.swishvision.core.ArcTelemetry
import com.houseofswish.swishvision.core.AudioCue
import com.houseofswish.swishvision.core.AudioCueFusion
import com.houseofswish.swishvision.core.Box as RimBox
import com.houseofswish.swishvision.core.Detection
import com.houseofswish.swishvision.core.KalmanArcTracker
import com.houseofswish.swishvision.core.Method
import com.houseofswish.swishvision.core.Phase
import com.houseofswish.swishvision.core.Result
import com.houseofswish.swishvision.core.RimKeeper
import com.houseofswish.swishvision.core.Roi
import com.houseofswish.swishvision.core.Session
import com.houseofswish.swishvision.core.ShotTracker
import com.houseofswish.swishvision.core.ShotType
import com.houseofswish.swishvision.core.SpotFinder
import com.houseofswish.swishvision.core.TrackPoint
import com.houseofswish.swishvision.core.TrackerConfig
import com.houseofswish.swishvision.ui.components.ArenaHud
import com.houseofswish.swishvision.ui.components.ArenaHudState
import com.houseofswish.swishvision.ui.components.CourtHudOverlay
import com.houseofswish.swishvision.ui.components.FlashBanner
import com.houseofswish.swishvision.ui.components.HudFrameState
import com.houseofswish.swishvision.ui.theme.SwishColors
import com.houseofswish.swishvision.ui.theme.SwishTheme
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.max

@androidx.annotation.OptIn(ExperimentalCamera2Interop::class)
class TrackerActivity : ComponentActivity() {

    companion object {
        const val EXTRA_SHOT_TYPE = "shotType"
        const val EXTRA_PLAYER = "player"
        const val EXTRA_GRADE = "grade"
        const val EXTRA_RESULT = "result"
        private const val TAG = "TrackerActivity"
    }

    private var hudFrame by mutableStateOf(HudFrameState())
    private var arenaState by mutableStateOf(ArenaHudState())
    private var rimState by mutableStateOf<RimBox?>(null)
    private var settingRimState by mutableStateOf(true)
    private var flashState by mutableStateOf<FlashBanner?>(null)
    private var showEndDialog by mutableStateOf(false)

    private var previewView: PreviewView? = null
    private var boundCamera: Camera? = null
    private var cameraProvider: ProcessCameraProvider? = null
    private val analysisExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val personExecutor: ExecutorService = Executors.newSingleThreadExecutor()

    private var detector: BallDetector? = null
    @Volatile private var personDet: PersonDetector? = null
    private val personBusy = AtomicBoolean(false)
    private val peopleFound = AtomicReference<Pair<Long, List<Detection>>?>(null)
    @Volatile private var peopleShown: List<Detection> = emptyList()
    private var lastPersonAt = Long.MIN_VALUE / 2

    @Volatile private var tracker = ShotTracker(TrackerConfig.forCamera(true))
    private val kalman = KalmanArcTracker()
    private val keeper = RimKeeper()
    private var keeperEpoch = 0
    @Volatile private var rimEpoch = 0
    @Volatile private var resetTracker = false

    private val spotFinder = SpotFinder()
    private var audioCue: AudioCueDetector? = null

    private var frameBmp: Bitmap? = null
    private var frameNo = 0L
    private var lastNearRimAt = Long.MIN_VALUE / 2
    private var lastFrameAt = 0L
    private var lastFrameT = 0L
    private var fpsEma = 0f
    private var fpsSum = 0f
    private var fpsCount = 0
    private var shotStartT = Long.MIN_VALUE / 2
    private var prevPhase = Phase.IDLE
    private val ballPath = ArrayDeque<TrackPoint>()

    private var session = Session(System.currentTimeMillis())
    private var shotType = ShotType.FT
    private var soundOn = true
    private var announcerOn = true
    private var autoSpots = false
    private var showProLab = true
    private var showShotChart = false
    private var introPlayed = false
    private var playerName: String? = null

    private var sounds: SoundPool? = null
    private var announcer: Announcer? = null
    private var swishId = 0
    private var buzzerId = 0
    private val ui = Handler(Looper.getMainLooper())

    private val askCamera = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startCamera() else {
            Toast.makeText(this, "Camera permission is required to track shots", Toast.LENGTH_LONG).show()
            finish()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }

        shotType = when (intent.getStringExtra(EXTRA_SHOT_TYPE)) {
            "layups" -> ShotType.LAYUP
            "midrange" -> ShotType.MID
            "three" -> ShotType.THREE
            else -> ShotType.FT
        }
        playerName = intent.getStringExtra(EXTRA_PLAYER)

        initAudio()
        initModels()
        syncArenaState()

        setContent {
            SwishTheme {
                BackHandler { showEndDialog = true }

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(SwishColors.Obsidian),
                ) {
                    AndroidView(
                        factory = { ctx ->
                            PreviewView(ctx).apply {
                                scaleType = PreviewView.ScaleType.FIT_CENTER
                                previewView = this
                            }
                        },
                        modifier = Modifier.fillMaxSize(),
                    )

                    CourtHudOverlay(
                        frameState = hudFrame,
                        rim = rimState,
                        settingRim = settingRimState,
                        showProLab = showProLab,
                        flash = flashState,
                        onRimChanged = { box ->
                            rimState = box
                            settingRimState = false
                            rimEpoch++
                            resetTracker = true
                            if (!introPlayed) {
                                introPlayed = true
                                if (soundOn && announcerOn) announcer?.intro()
                            }
                            syncArenaState()
                        },
                    )

                    ArenaHud(
                        state = arenaState,
                        showEndDialog = showEndDialog,
                        onToggleSound = {
                            soundOn = !soundOn
                            if (!soundOn) announcer?.quiet()
                            syncArenaState()
                        },
                        onToggleAnnouncer = {
                            announcerOn = !announcerOn
                            if (!announcerOn) announcer?.quiet()
                            syncArenaState()
                        },
                        onToggleAutoSpots = {
                            autoSpots = !autoSpots
                            syncArenaState()
                        },
                        onToggleProLab = {
                            showProLab = !showProLab
                            syncArenaState()
                        },
                        onToggleShotChart = {
                            showShotChart = !showShotChart
                            syncArenaState()
                        },
                        onSelectShotType = { t ->
                            shotType = t
                            syncArenaState()
                        },
                        onSetFtSpot = {
                            val r = rimState
                            if (r != null && spotFinder.setFreeThrowSpot(lastFrameT, r)) {
                                syncArenaState()
                            } else {
                                Toast.makeText(this@TrackerActivity, "Stand at the FT line first", Toast.LENGTH_SHORT).show()
                            }
                        },
                        onAddMake = { recordManual(Result.MAKE) },
                        onAddMiss = { recordManual(Result.MISS) },
                        onUndo = {
                            session.undo()
                            announcer?.quiet()
                            syncArenaState()
                        },
                        onFlipLast = {
                            session.flipLast()
                            announcer?.quiet()
                            syncArenaState()
                        },
                        onResetRim = {
                            rimState = null
                            settingRimState = true
                            rimEpoch++
                            resetTracker = true
                            kalman.reset()
                            syncArenaState()
                        },
                        onRequestEnd = { showEndDialog = true },
                        onDismissEnd = { showEndDialog = false },
                        onSaveAndExit = { finishWithResult(save = true) },
                        onDiscardAndExit = { finishWithResult(save = false) },
                    )
                }
            }
        }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startCamera()
        } else {
            askCamera.launch(Manifest.permission.CAMERA)
        }

        startClockTicker()
    }

    private fun initAudio() {
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_GAME)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        sounds = SoundPool.Builder().setMaxStreams(3).setAudioAttributes(attrs).build().also { sp ->
            swishId = sp.load(this, R.raw.swish, 1)
            buzzerId = sp.load(this, R.raw.buzzer, 1)
        }
        announcer = Announcer(this)
        audioCue = AudioCueDetector(this).apply { start() }
    }

    private fun initModels() {
        analysisExecutor.execute {
            runCatching { detector = BallDetector(this) }
                .onFailure { Log.e(TAG, "BallDetector failed", it) }
        }
        personExecutor.execute {
            runCatching { personDet = PersonDetector(this) }
                .onFailure { Log.w(TAG, "PersonDetector unavailable", it) }
        }
    }

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val provider = future.get()
            cameraProvider = provider
            val pv = previewView ?: return@addListener

            val resSelector = ResolutionSelector.Builder()
                .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
                .setResolutionStrategy(ResolutionStrategy(Size(1280, 720), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER))
                .build()

            val preview = Preview.Builder()
                .setResolutionSelector(resSelector)
                .build().also { it.setSurfaceProvider(pv.surfaceProvider) }

            val analysisBuilder = ImageAnalysis.Builder()
                .setResolutionSelector(resSelector)
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)

            Camera2Interop.Extender(analysisBuilder).setCaptureRequestOption(
                CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE,
                Range(30, 30),
            )

            val analysis = analysisBuilder.build().also {
                it.setAnalyzer(analysisExecutor) { proxy -> analyzeFrame(proxy) }
            }

            runCatching {
                provider.unbindAll()
                boundCamera = provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
            }.onFailure {
                Log.e(TAG, "Camera bind failed", it)
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun analyzeFrame(proxy: ImageProxy) {
        try {
            val det = detector ?: return
            val t = SystemClock.uptimeMillis()
            lastFrameT = t
            frameNo++

            val active = tracker.phase != Phase.IDLE || (t - lastNearRimAt <= 900L)
            if (!active && (frameNo and 1L) == 1L) return

            val bmp = ensureBitmap(proxy)
            val w = bmp.width
            val h = bmp.height

            val currentEpoch = rimEpoch
            val initialRim = rimState
            if (currentEpoch != keeperEpoch) {
                if (initialRim != null) keeper.setManual(initialRim, t) else keeper.clear(true)
                keeperEpoch = currentEpoch
            }
            if (resetTracker) {
                tracker.reset()
                kalman.reset()
                resetTracker = false
            }

            val roi = initialRim?.let { Roi.aroundRim(it, w, h, BallDetector.INPUT) } ?: Roi.full(w, h, BallDetector.INPUT)
            val found = det.detect(bmp, roi)

            val change = if (keeper.wantLook(t, tracker.phase == Phase.IDLE)) {
                keeper.update(t, found.hoops)
            } else null
            val r = change?.rim ?: initialRim
            if (change != null) {
                ui.post {
                    if (rimEpoch == currentEpoch) rimState = change.rim
                }
            }

            val topBall = found.balls.maxByOrNull { it.score }
            if (topBall != null && r != null && abs(topBall.cx - r.cx) < 2.8f * r.w) {
                lastNearRimAt = t
                kalman.update(t, topBall, r)
            } else if (topBall == null && tracker.phase == Phase.IDLE) {
                kalman.reset()
            }

            if (autoSpots && personDet != null && t - lastPersonAt >= 400L && personBusy.compareAndSet(false, true)) {
                lastPersonAt = t
                val copy = bmp.copy(Bitmap.Config.ARGB_8888, false)
                personExecutor.execute {
                    try {
                        val ppl = personDet?.detect(copy) ?: emptyList()
                        peopleFound.set(t to ppl)
                        peopleShown = ppl
                        spotFinder.add(t, ppl, w, h)
                    } finally {
                        copy.recycle()
                        personBusy.set(false)
                    }
                }
            }

            val res = tracker.update(t, found.balls, r)
            val telemetry = if (res != null) kalman.telemetry(r) else null
            val predicted = if (tracker.phase == Phase.ARMED) kalman.predictFutureArc(r) else emptyList()

            if (tracker.phase == Phase.ARMED && prevPhase == Phase.IDLE) {
                shotStartT = t
            }
            prevPhase = tracker.phase

            tracker.lastBall?.let { b ->
                ballPath.addLast(TrackPoint(t, b.cx, b.cy, b.w))
                while (ballPath.size > 60) ballPath.removeFirst()
            }

            if (res != null) {
                val cue = audioCue?.classifyRecent() ?: AudioCue.NONE
                val verdict = AudioCueFusion.evaluate(
                    trackerResult = res,
                    trackerReason = tracker.lastWhy,
                    telemetry = telemetry,
                    audioCue = cue,
                )
                val spot = if (autoSpots && r != null) {
                    runCatching { spotFinder.spotAt(shotStartT, r, ballPath.toList()) }.getOrNull()
                } else null
                ui.post { onCameraCall(verdict.result, verdict.reason, verdict.telemetry, spot) }
            }

            if (lastFrameAt > 0L) {
                val dt = (t - lastFrameAt).coerceAtLeast(1L)
                val inst = 1000f / dt
                fpsEma = if (fpsEma == 0f) inst else fpsEma * 0.85f + inst * 0.15f
                fpsSum += inst
                fpsCount++
            }
            lastFrameAt = t

            val snapshot = HudFrameState(
                frameW = w,
                frameH = h,
                balls = found.balls,
                tracked = tracker.lastBall,
                trail = tracker.trail.toList(),
                predictedArc = predicted,
                phase = tracker.phase,
                roi = roi,
                people = peopleShown,
            )
            ui.post { hudFrame = snapshot }
        } finally {
            proxy.close()
        }
    }

    private fun ensureBitmap(proxy: ImageProxy): Bitmap {
        val w = proxy.width
        val h = proxy.height
        val b = frameBmp?.takeIf { it.width == w && it.height == h }
            ?: Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { frameBmp = it }
        val plane = proxy.planes[0]
        plane.buffer.rewind()
        b.copyPixelsFromBuffer(plane.buffer)
        return b
    }

    private fun onCameraCall(
        result: Result,
        reason: String,
        telemetry: ArcTelemetry?,
        spot: SpotFinder.Spot?,
    ) {
        val now = System.currentTimeMillis()
        val shot = session.add(now, result, shotType, Method.AUTO)
        if (spot != null) {
            shot.spot = spot
            spotFinder.courtOf(spot)?.let { (cx, cy) ->
                shot.courtX = cx
                shot.courtY = cy
            }
        }
        playFeedback(result)
        triggerFlash(result, telemetry)
        syncArenaState(lastTelemetry = telemetry, lastReason = reason)
    }

    private fun recordManual(result: Result) {
        session.add(System.currentTimeMillis(), result, shotType, Method.MANUAL)
        playFeedback(result)
        triggerFlash(result, null)
        syncArenaState(lastReason = "manual ${result.name.lowercase()}")
    }

    private fun playFeedback(result: Result) {
        if (!soundOn) return
        if (result == Result.MAKE) {
            sounds?.play(swishId, 1f, 1f, 1, 0, 1f)
            if (announcerOn) {
                announcer?.make(session.makes, session.currentStreak, shotType == ShotType.THREE)
            }
        } else {
            sounds?.play(buzzerId, 0.7f, 0.7f, 1, 0, 1f)
            if (announcerOn) {
                announcer?.miss(session.missesInRow)
            }
        }
    }

    private fun triggerFlash(result: Result, telemetry: ArcTelemetry?) {
        val id = SystemClock.uptimeMillis()
        flashState = FlashBanner(result, session.currentStreak, telemetry, id)
        ui.postDelayed({
            if (flashState?.id == id) flashState = null
        }, 1250L)
    }

    private fun syncArenaState(
        lastTelemetry: ArcTelemetry? = arenaState.lastTelemetry,
        lastReason: String = arenaState.lastReason,
    ) {
        val now = System.currentTimeMillis()
        val elapsedSec = max(0L, (now - session.startedAt) / 1000L)
        val elapsedText = "%d:%02d".format(elapsedSec / 60, elapsedSec % 60)
        val statusText = when {
            rimState == null -> "Draw box around rim"
            tracker.phase == Phase.ARMED -> "Shot in flight"
            tracker.phase == Phase.PENDING_MAKE -> "Checking net…"
            else -> "Rim locked · Ready"
        }
        arenaState = ArenaHudState(
            makes = session.makes,
            misses = session.attempts - session.makes,
            pct = session.pct,
            streak = session.currentStreak,
            bestStreak = session.bestStreak,
            recentResults = session.shots.takeLast(10).map { it.result },
            shotType = shotType,
            soundOn = soundOn,
            announcerOn = announcerOn,
            autoSpots = autoSpots,
            showProLab = showProLab,
            showShotChart = showShotChart,
            ftSpotSet = spotFinder.calibrated,
            hasRim = rimState != null,
            statusText = statusText,
            fpsText = "${fpsEma.toInt()} fps",
            elapsedText = elapsedText,
            lastTelemetry = lastTelemetry,
            lastReason = lastReason,
            shots = session.shots.toList(),
            cameraRight = session.cameraRight,
            cameraTotal = session.cameraRight + session.cameraWrong,
            cameraAccuracy = session.cameraAccuracy,
        )
    }

    private fun startClockTicker() {
        ui.postDelayed(object : Runnable {
            override fun run() {
                if (!isFinishing && !isDestroyed) {
                    syncArenaState()
                    ui.postDelayed(this, 1000L)
                }
            }
        }, 1000L)
    }

    private fun finishWithResult(save: Boolean) {
        showEndDialog = false
        if (save && session.attempts > 0) {
            val now = System.currentTimeMillis()
            session.endedAt = now
            val avgFps = if (fpsCount > 0) fpsSum / fpsCount else 0f
            val json = session.toJson(now, avgFps, BallDetector.MODEL_NAME)
            setResult(RESULT_OK, Intent().putExtra(EXTRA_RESULT, json))
        } else {
            setResult(RESULT_CANCELED)
        }
        finish()
    }

    override fun onDestroy() {
        super.onDestroy()
        ui.removeCallbacksAndMessages(null)
        runCatching { cameraProvider?.unbindAll() }
        runCatching { audioCue?.close() }
        runCatching { announcer?.shutdown() }
        runCatching { sounds?.release() }
        analysisExecutor.execute { runCatching { detector?.close() } }
        personExecutor.execute { runCatching { personDet?.close() } }
        analysisExecutor.shutdown()
        personExecutor.shutdown()
    }
}
