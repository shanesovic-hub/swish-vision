package com.houseofswish.swishvision

import android.Manifest
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Debug
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Matrix
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.AudioAttributes
import android.media.SoundPool
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.util.Range
import android.util.Size
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.SurfaceOrientedMeteringPointFactory
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.houseofswish.swishvision.core.Box
import com.houseofswish.swishvision.core.Detection
import com.houseofswish.swishvision.core.RimKeeper
import com.houseofswish.swishvision.core.AttemptWatcher
import com.houseofswish.swishvision.core.LowArcWatcher
import com.houseofswish.swishvision.core.Method
import com.houseofswish.swishvision.core.NetShadow
import com.houseofswish.swishvision.core.Phase
import com.houseofswish.swishvision.core.Result
import com.houseofswish.swishvision.core.Roi
import com.houseofswish.swishvision.core.Session
import com.houseofswish.swishvision.core.ShotTracker
import com.houseofswish.swishvision.core.ShotType
import com.houseofswish.swishvision.core.SpotFinder
import com.houseofswish.swishvision.core.TrackPoint
import com.houseofswish.swishvision.core.TrackerConfig
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.max

@androidx.annotation.OptIn(ExperimentalCamera2Interop::class)
/**
 * The camera tracker. Opened from Swish Quest's Log Session screen; when the player
 * taps End -> Save, the session goes back to Swish Quest as JSON (EXTRA_RESULT).
 */
class TrackerActivity : AppCompatActivity() {

    private lateinit var previewView: PreviewView
    private lateinit var overlay: OverlayView
    private lateinit var hint: TextView
    private lateinit var status: TextView
    private lateinit var soundBtn: TextView
    private lateinit var makesTv: TextView
    private lateinit var missesTv: TextView
    private lateinit var pctTv: TextView
    private lateinit var subline: TextView
    private lateinit var chips: Map<ShotType, Button>

    // --- analysis thread state (only touched on analysisExecutor) ---
    private val analysisExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private var detector: BallDetector? = null
    @Volatile private var tracker = ShotTracker()
    private val keeper = RimKeeper()               // keeps the rim box on the hoop, even when the phone moves
    private var keeperEpoch = 0                    // which rim change by the player the keeper has caught up with
    // Shooter spots (shadow mode): a person finder runs a few times a second on its own thread and the
    // review record keeps where everyone stood. The shot-type chips stay the answer for now.
    private val personExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    @Volatile private var personDet: PersonDetector? = null
    private val personBusy = AtomicBoolean(false)
    private val peopleFound = AtomicReference<Pair<Long, List<Detection>>?>(null)
    @Volatile private var peopleShown: List<Detection> = emptyList()
    private var lastPersonAt = Long.MIN_VALUE / 2
    private var frameNoted = ""
    private val spotFinder = SpotFinder()        // where each shot was taken from (analysis thread)
    private var prevPhase = Phase.IDLE
    private var shotStartT = Long.MIN_VALUE / 2  // camera time the current shot went up
    private var lastFrameT = 0L
    private val ballPath = ArrayDeque<TrackPoint>() // the tracked ball over the last few seconds (finds the shooter)
    private var recorder: ReviewRecorder? = null // review record of what the camera saw (analysis thread)
    private var ballFrames = 0 // frames with a ball seen, counted per second by the ticker
    private var frameBmp: Bitmap? = null
    private var tight: ByteBuffer? = null
    private var lastFrameAt = 0L
    private var fpsEma = 0f

    // --- shared ---
    @Volatile private var rim: Box? = null
    @Volatile private var resetTracker = false
    @Volatile private var detectorError: String? = null
    @Volatile private var backend = "…"
    @Volatile private var hot = false          // severe: slow down between shots even more
    @Volatile private var critical = false     // critical: every other frame even during a shot
    @Volatile private var rimEpoch = 0         // bumped (UI thread) each time the player draws the box or taps Rim
    @Volatile private var ballRate = 0
    @Volatile private var shotTypeKey = ShotType.FT.key
    @Volatile private var frameW = 0
    @Volatile private var frameH = 0
    private var showingAdvice = false
    private var frameNo = 0L
    private var lastNearRimAt = Long.MIN_VALUE / 2 // camera time a ball was last seen near the rim

    // --- main thread state ---
    private var session = Session(System.currentTimeMillis())
    private var shotType = ShotType.FT
    private var autoSpots = false     // the camera picks the shot type from where the shooter stands
    private var ftSpotSet = false
    private var firstShotHere = 0     // shots before this were taken with the camera somewhere else (UI thread)
    @Volatile private var courtSetups = org.json.JSONArray() // remembered camera spots: where the rim was in the picture -> court direction
    private var setupTried: Box? = null                       // analysis thread: rim we last looked up
    private var lastSpotText = ""
    private var soundOn = true
    // Game sounds: a net swish for makes, an arena buzzer for misses.
    private var sounds: SoundPool? = null
    private var announcer: Announcer? = null
    private var announcerOn = true
    private var introPlayed = false
    private var playerName: String? = null
    private var swishId = 0
    private var buzzerId = 0
    private var latestFps = 0f
    private var fpsSum = 0f

    // Data collection only (analysis thread). None of this changes a call.
    private val netShadow = NetShadow()          // net-movement measurements after calls / possible shots
    private val attempts = AttemptWatcher()      // spots shots the tracker started on and gave up without a call
    private val lowArcs = LowArcWatcher()        // spots low arcs at the rim the tracker never armed on
    // Performance log (perf.jsonl), one line per ~10 s of camera time
    private var pfStart = -1L
    private var pfCallbacks = 0
    private var pfSkipped = 0
    private var pfProcessed = 0
    private var pfDetectNs = 0L
    private var pfAnalysisNs = 0L
    private var pfRecordNs = 0L
    private var pfNetNs = 0L
    private var pfLastT = -1L
    private var pfMaxGap = 0L
    private val pfDetectHist = IntArray(501)
    private val pfAnalysisHist = IntArray(501)
    @Volatile private var batteryPct = -1
    @Volatile private var batteryTempC = Float.NaN
    @Volatile private var charging = false
    @Volatile private var thermalStatus = -1
    private var batteryReadAt = 0L
    // Battery draw, sampled once a second on the UI thread and summed per perf window (read on the analysis thread)
    private val curSumMa = java.util.concurrent.atomic.AtomicLong(0)     // sum of |current| in mA
    private val curSamples = java.util.concurrent.atomic.AtomicInteger(0)
    private val dimSamples = java.util.concurrent.atomic.AtomicInteger(0)
    private val tickSamples = java.util.concurrent.atomic.AtomicInteger(0)
    @Volatile private var voltageMv = -1
    @Volatile private var chargeUah = -1L
    private var pfCpuMs = -1L
    private var fpsCount = 0
    private var cameraFps = "30"
    private var cameraProvider: ProcessCameraProvider? = null
    private var want60 = true
    private var fellBackTo30 = false
    private val ui = Handler(Looper.getMainLooper())

    // Exposure set from the rim (not the sky): the bound camera, its analysis output and the buffer's shape.
    private var boundCamera: Camera? = null
    private var analysisUse: ImageAnalysis? = null
    @Volatile private var bufW = 0
    @Volatile private var bufH = 0
    @Volatile private var bufRotation = 0
    private var meteredRim: Box? = null
    // Exposure from the rim was tried in 0.1.45 and switched off in 0.1.48: the session after it saw the ball much
    // less often near the rim (72% of frames vs 97%), and it can't be ruled out. Camera exposure is back to normal.
    private val rimExposure = false

    // A Bluetooth camera remote (or the volume buttons) = Wrong call.
    private var lastRemoteAt = 0L

    // The screen dims while tracking to keep the phone cool; a tap brightens it.
    private var dimmed = false
    private var dimToldOnce = false
    private val dimNow = Runnable { if (rim != null) setDim(true) else scheduleDim() }

    private val askCamera = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) startCamera() else {
            hint.text = getString(R.string.camera_needed)
            hint.visibility = View.VISIBLE
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        hideSystemBars()

        previewView = findViewById(R.id.preview)
        overlay = findViewById(R.id.overlay)
        hint = findViewById(R.id.hint)
        status = findViewById(R.id.status)
        soundBtn = findViewById(R.id.soundBtn)
        makesTv = findViewById(R.id.makes)
        missesTv = findViewById(R.id.misses)
        pctTv = findViewById(R.id.pct)
        subline = findViewById(R.id.subline)
        chips = mapOf(
            ShotType.LAYUP to findViewById<Button>(R.id.chipLayup),
            ShotType.MID to findViewById<Button>(R.id.chipMid),
            ShotType.FT to findViewById<Button>(R.id.chipFt),
            ShotType.THREE to findViewById<Button>(R.id.chipThree),
        )
        overlay.ringLineFrac = tracker.cfg.ringLineFrac
        playerName = intent.getStringExtra(EXTRA_PLAYER)
        // How tall the shooter is (sets the distance scale): learned the last time the FT spot was set for this
        // player, else a typical height for their grade. Court directions remembered for each camera spot.
        val sp = getSharedPreferences("swishvision", MODE_PRIVATE)
        val learned = sp.getFloat(heightKey(), 0f)
        spotFinder.shooterHeightM = if (learned in 1.0f..2.3f) learned else gradeHeight(intent.getStringExtra(EXTRA_GRADE))
        courtSetups = runCatching { org.json.JSONArray(sp.getString("courtSetups", "[]")) }.getOrDefault(org.json.JSONArray())
        intent.getStringExtra(EXTRA_SHOT_TYPE)?.let { key ->
            ShotType.values().firstOrNull { it.key == key }?.let { shotType = it }
        }
        // Back: don't lose a session by accident.
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (session.shots.isEmpty()) finish() else endSession()
            }
        })

        overlay.onRimDrawn = { box ->
            // The player placed it: the box keeps that shape and spot on the hoop, wherever the hoop goes.
            rim = box
            val e = ++rimEpoch
            onAnalysis { keeper.setManual(box, lastFrameT); keeperEpoch = e }
            resetTracker = true
            meterOnRim(box)
            scheduleDim()
            playIntro()
            if (hint.visibility == View.VISIBLE) {
                Toast.makeText(this, "Drag the box to move it, or a corner to resize", Toast.LENGTH_LONG).show()
            }
            hint.visibility = View.GONE
        }
        shotTypeKey = shotType.key
        chips.forEach { (type, btn) ->
            btn.setOnClickListener {
                shotType = type
                shotTypeKey = type.key
                if (autoSpots) {
                    // Auto spots: tapping a chip fixes where the last shot was taken from.
                    val last = session.shots.lastOrNull()
                    if (last != null && last.type != type) {
                        session.retypeLast(type)
                        onAnalysis { recorder?.note("retype", type.key) }
                        Toast.makeText(this, "Last shot changed to ${type.label}", Toast.LENGTH_SHORT).show()
                    }
                } else {
                    onAnalysis { recorder?.note("shot_type", type.key) }
                }
                refresh()
            }
        }
        val prefs = getSharedPreferences("swishvision", MODE_PRIVATE)
        autoSpots = prefs.getBoolean("autoSpots", false)
        val autoBtn = findViewById<TextView>(R.id.autoSpots)
        val ftBtn = findViewById<Button>(R.id.setFtSpot)
        autoBtn.setOnClickListener {
            autoSpots = !autoSpots
            prefs.edit().putBoolean("autoSpots", autoSpots).apply()
            val on = autoSpots
            onAnalysis { recorder?.note("auto_spots", if (on) "on" else "off") }
            Toast.makeText(this,
                if (on) "Auto spot ON: the camera picks the shot type from where you stand. Wrong? Tap the right chip." +
                    (if (ftSpotSet) "" else " For the shot chart at a new camera spot, set the FT spot once (any time in the session).")
                else "Auto spot off: pick the shot type with the chips", Toast.LENGTH_LONG).show()
            refresh()
        }
        ftBtn.setOnClickListener {
            // A 5 second countdown, so a player on their own can tap it and walk to the line.
            ftBtn.isEnabled = false
            for (i in 5 downTo 1) ui.postDelayed({ ftBtn.text = "Get on the line… $i" }, (5 - i) * 1000L)
            ui.postDelayed({ measureFtSpot(ftBtn) }, 5000L)
        }
        for (id in listOf(R.id.makes, R.id.misses, R.id.pct)) findViewById<View>(id).setOnClickListener { showChart() }
        findViewById<Button>(R.id.addMake).setOnClickListener { addShot(Result.MAKE, Method.MANUAL) }
        findViewById<Button>(R.id.addMiss).setOnClickListener { addShot(Result.MISS, Method.MANUAL) }
        findViewById<Button>(R.id.undo).setOnClickListener {
            val undone = session.undo()
            if (undone != null) announcer?.quiet()
            if (undone != null && undone.method == Method.AUTO && !undone.flipped) onAnalysis { recorder?.undoneAuto() }
            refresh()
        }
        findViewById<Button>(R.id.wrong).setOnClickListener { wrongCall() }
        findViewById<Button>(R.id.redraw).setOnClickListener {
            // Look for the hoop again (it usually takes under a second); drawing a box still works too.
            rim = null
            val e = ++rimEpoch
            onAnalysis { keeper.clear(); keeperEpoch = e }
            resetTracker = true
            overlay.rim = null
            overlay.settingRim = true
            hint.text = getString(R.string.find_hint)
            hint.visibility = View.VISIBLE
        }
        findViewById<Button>(R.id.end).setOnClickListener { endSession() }
        val announcerBtn = findViewById<TextView>(R.id.announcerBtn)
        announcerBtn.setOnClickListener {
            announcerOn = !announcerOn
            announcerBtn.alpha = if (announcerOn) 1f else 0.35f
            if (!announcerOn) announcer?.quiet()
            Toast.makeText(this, if (announcerOn) "Announcer on" else "Announcer off", Toast.LENGTH_SHORT).show()
        }
        announcer = runCatching { Announcer(this) }.getOrNull()
        soundBtn.setOnClickListener {
            soundOn = !soundOn
            soundBtn.text = if (soundOn) "🔊" else "🔇"
        }
        status.setOnClickListener { overlay.showDebug = !overlay.showDebug }
        hint.setOnClickListener {
            if (!hasCamera()) askCamera.launch(Manifest.permission.CAMERA)
        }

        sounds = runCatching {
            SoundPool.Builder()
                .setMaxStreams(3)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_GAME)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                .build()
        }.getOrNull()?.also { pool ->
            swishId = pool.load(this, R.raw.swish, 1)
            buzzerId = pool.load(this, R.raw.buzzer, 1)
        }

        // Build the detector on the analysis thread: the GPU delegate must run where it was created.
        analysisExecutor.execute {
            try {
                val d = BallDetector(this)
                detector = d
                tracker = ShotTracker(TrackerConfig.forCamera(experimental = true)) // rules tuned for the retrained detector
                backend = d.backend
                recorder = if (resources.getBoolean(R.bool.store_build)) null else runCatching {
                    ReviewRecorder(File(cacheDir, "review/" + System.currentTimeMillis()).apply { mkdirs() })
                }.getOrNull()
                personDet = runCatching { PersonDetector(this) }.onFailure { Log.w(TAG, "person finder", it) }.getOrNull()
            } catch (t: Throwable) {
                Log.e(TAG, "Detector failed", t)
                detectorError = t.message ?: t.javaClass.simpleName
            }
        }

        if (hasCamera()) startCamera() else askCamera.launch(Manifest.permission.CAMERA)
        refresh()
        ui.post(ticker)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    override fun onDestroy() {
        ui.removeCallbacks(dimNow)
        ui.removeCallbacksAndMessages(null)
        analysisExecutor.execute {
            recorder?.abandon() // only reached if the session wasn't ended with Save or Discard
            recorder = null
            detector?.close()
            detector = null
            val pd = personDet
            personDet = null
            if (pd != null) runCatching { personExecutor.execute { pd.close() } }
            personExecutor.shutdown()
        }
        analysisExecutor.shutdown()
        sounds?.release()
        sounds = null
        announcer?.shutdown()
        announcer = null
        super.onDestroy()
    }

    private fun hasCamera() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    private fun hideSystemBars() {
        WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    // ---------------- Camera ----------------

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            cameraProvider = future.get()
            bindCamera()
        }, ContextCompat.getMainExecutor(this))
    }

    /** A fixed 60 fps range if the back camera offers one: shorter exposures = less motion blur on the ball. */
    private fun sixtyFpsRange(): Range<Int>? {
        try {
            val cm = ContextCompat.getSystemService(this, CameraManager::class.java) ?: return null
            val back = cm.cameraIdList.firstOrNull {
                cm.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
            } ?: return null
            val ranges = cm.getCameraCharacteristics(back)
                .get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES) ?: return null
            return ranges.firstOrNull { it.lower == 60 && it.upper == 60 }
                ?: ranges.filter { it.upper == 60 }.maxByOrNull { it.lower }
        } catch (t: Throwable) {
            return null
        }
    }

    private fun bindCamera() {
        val provider = cameraProvider ?: return
        provider.unbindAll()

        val selector = ResolutionSelector.Builder()
            .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
            .setResolutionStrategy(
                ResolutionStrategy(Size(1920, 1080), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER)
            )
            .build()

        val previewBuilder = Preview.Builder().setResolutionSelector(selector)
        val analysisBuilder = ImageAnalysis.Builder()
            .setResolutionSelector(selector)
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)

        val range = if (want60) sixtyFpsRange() else null
        if (range != null) {
            Camera2Interop.Extender(previewBuilder)
                .setCaptureRequestOption(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, range)
            Camera2Interop.Extender(analysisBuilder)
                .setCaptureRequestOption(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, range)
        }

        val preview = previewBuilder.build()
        preview.setSurfaceProvider(previewView.surfaceProvider)
        val analysis = analysisBuilder.build()
        analysis.setAnalyzer(analysisExecutor) { proxy -> analyze(proxy) }

        try {
            val camera = provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
            boundCamera = camera
            analysisUse = analysis
            meteredRim = null
            rim?.let { r -> ui.postDelayed({ meterOnRim(r) }, 500) }
            cameraFps = if (range != null) "60" else "30"
            camera.cameraInfo.cameraState.observe(this) { state ->
                if (state.error != null && want60 && !fellBackTo30) {
                    fellBackTo30 = true
                    want60 = false
                    bindCamera()
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Camera bind failed (60fps=$want60)", e)
            if (want60) {
                want60 = false
                bindCamera()
            } else {
                hint.text = "Couldn't open the camera: ${e.message}"
                hint.visibility = View.VISIBLE
            }
        }
    }

    /** Copy the RGBA frame into a reused bitmap (no per-frame allocation). */
    private fun frameBitmap(proxy: ImageProxy): Bitmap {
        val w = proxy.width
        val h = proxy.height
        var bmp = frameBmp
        if (bmp == null || bmp.width != w || bmp.height != h) {
            bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            frameBmp = bmp
        }
        val plane = proxy.planes[0]
        val buf = plane.buffer
        val rowStride = plane.rowStride
        buf.rewind()
        if (rowStride == w * 4) {
            bmp.copyPixelsFromBuffer(buf)
        } else {
            var t = tight
            if (t == null || t.capacity() != w * h * 4) {
                t = ByteBuffer.allocateDirect(w * h * 4)
                tight = t
            }
            t.clear()
            for (row in 0 until h) {
                buf.limit(row * rowStride + w * 4)
                buf.position(row * rowStride)
                t.put(buf)
            }
            buf.limit(buf.capacity())
            t.rewind()
            bmp.copyPixelsFromBuffer(t)
        }
        return bmp
    }

    /**
     * Where is everyone standing? Between shots only (a shot in the air gets the phone's full attention),
     * about 4 times a second (2 when the phone is warm, 1 when it's hot). The frame is shrunk here and the
     * person finder runs on its own thread, so ball tracking never waits for it.
     */
    private fun findPeople(frame: Bitmap, tMs: Long, r: Box?) {
        val pd = personDet ?: return
        if (r == null || tracker.phase != Phase.IDLE) return
        val gap = if (critical) 1000L else if (hot) 500L else 250L
        if (tMs - lastPersonAt < gap || !personBusy.compareAndSet(false, true)) return
        lastPersonAt = tMs
        val input = try {
            pd.prepare(frame)
        } catch (t: Throwable) {
            personBusy.set(false); return
        }
        try {
            personExecutor.execute {
                try {
                    val found = pd.run(input)
                    peopleFound.set(tMs to found)
                    peopleShown = found
                } catch (t: Throwable) {
                    Log.w(TAG, "person finder", t)
                } finally {
                    personBusy.set(false)
                }
            }
        } catch (t: Throwable) {
            personBusy.set(false) // shutting down
        }
    }

    private fun analyze(proxy: ImageProxy) {
        val aStart = SystemClock.elapsedRealtimeNanos()
        pfCallbacks++
        val det = detector
        frameNo++
        val tMs = proxy.imageInfo.timestamp / 1_000_000L
        // Save heat (a hot phone slows everything down): between shots, check every other frame (every
        // third when the phone is hot). Once a ball is near the rim or a shot is up, check every frame.
        val busy = tracker.phase != Phase.IDLE || tMs - lastNearRimAt < 800
        val every = when {
            busy -> if (critical) 2L else 1L
            hot -> 3L
            else -> 2L
        }
        if (det == null || frameNo % every != 0L) {
            proxy.close()
            pfSkipped++
            return
        }
        val rotation = proxy.imageInfo.rotationDegrees
        bufRotation = rotation
        bufW = proxy.width
        bufH = proxy.height
        val raw: Bitmap = try {
            frameBitmap(proxy)
        } finally {
            proxy.close()
        }
        val frame: Bitmap = if (rotation != 0) {
            val m = Matrix().apply { postRotate(rotation.toFloat()) }
            Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, m, false)
        } else {
            raw
        }

        if (resetTracker) {
            resetTracker = false
            tracker.reset()
        }
        val epoch = keeperEpoch
        val r = keeper.rim
        val w = frame.width
        val h = frame.height
        frameW = w
        frameH = h
        // Between shots, once the hoop hasn't been seen at the box for a second, look at the whole
        // picture now and then: after the phone is moved the hoop can be outside the crop.
        val look = keeper.wantLook(tMs, quiet = tracker.phase == Phase.IDLE && tMs - lastNearRimAt > 800)
        val roi = if (r != null && !look) Roi.aroundRim(r, w, h, BallDetector.INPUT) else Roi.full(w, h, BallDetector.INPUT)
        val dStart = SystemClock.elapsedRealtimeNanos()
        val found = try {
            det.detect(frame, roi)
        } catch (t: Throwable) {
            Log.e(TAG, "detect failed", t)
            Found(emptyList(), emptyList())
        }
        val dNs = SystemClock.elapsedRealtimeNanos() - dStart
        pfDetectNs += dNs
        pfDetectHist[(dNs / 1_000_000L).toInt().coerceIn(0, 500)]++
        val balls = found.balls
        if (balls.isNotEmpty()) ballFrames++
        if (r != null && balls.any { abs(it.cx - r.cx) < 3f * r.w && it.cy < r.bottom + r.w }) lastNearRimAt = tMs
        // Find the hoop, and keep the box on it however the phone gets moved.
        val change = runCatching { keeper.update(tMs, found.hoops) }.getOrNull()
        val jumped = change != null && change.kind != RimKeeper.Kind.FOLLOW
        if (jumped) {
            tracker.reset() // a new view of the hoop: start fresh
            ballPath.clear()
            if (change!!.kind == RimKeeper.Kind.MOVED) {
                // New camera spot: the shot chart setup (court direction, scale) has to be found again.
                spotFinder.reset()
                setupTried = null
                ui.post { ftSpotSet = false; firstShotHere = session.shots.size; refresh() }
            }
            recorder?.note("rim", change.kind.name.lowercase())
        }
        val rNow = keeper.rim
        val raw0 = if (jumped) null else tracker.update(tMs, balls, r)
        val call = if (raw0 != null && !keeper.callsTrusted(tMs)) {
            recorder?.note("call_dropped", "rim moved") // the box is off the hoop: not a real shot
            null
        } else raw0
        lastFrameT = tMs
        tracker.lastBall?.let { b -> ballPath.addLast(TrackPoint(tMs, b.cx, b.cy, b.w)) }
        while (ballPath.isNotEmpty() && tMs - ballPath.first().t > 4000) ballPath.removeFirst()
        val people = peopleFound.getAndSet(null)
        if (people != null) spotFinder.add(people.first, people.second, w, h)
        val phaseNow = tracker.phase
        if (prevPhase == Phase.IDLE && phaseNow != Phase.IDLE) shotStartT = tMs
        prevPhase = phaseNow
        if (rNow != null && !spotFinder.calibrated && setupTried !== rNow) { setupTried = rNow; matchSetup(rNow, w, h) }
        val spot = if (call != null && r != null) {
            // Where the shooter stood just before the ball went up.
            val start = if (tMs - shotStartT in 0..6000) shotStartT else tMs - 1500
            runCatching { spotFinder.spotAt(start, r, ballPath.toList()) }.getOrNull()
        } else null
        val recStart = SystemClock.elapsedRealtimeNanos()
        recorder?.let { rec ->
            runCatching {
                rec.onFrame(tMs, frame, roi, r, balls, found.hoops, tracker.lastBall, tracker.phase, call, shotTypeKey, det.modelInput,
                    busy = tracker.phase != Phase.IDLE || tMs - lastNearRimAt < 800, why = if (call != null) tracker.lastWhy else "",
                    people = people)
                val size = "${w}x$h"
                if (frameNoted != size) { frameNoted = size; rec.note("frame", size) }
            }.onFailure { Log.w(TAG, "review recorder", it) }
        }
        if (spot != null) recorder?.note("spot", "${spot.type.key} %.1f ft".format(java.util.Locale.US, spot.feet))
        pfRecordNs += SystemClock.elapsedRealtimeNanos() - recStart
        collectData(tMs, frame, r, balls, phaseNow, called = raw0 != null, logged = call)
        findPeople(frame, tMs, r)
        if (frame !== frameBmp) frame.recycle()

        val now = SystemClock.elapsedRealtime()
        if (lastFrameAt > 0) {
            val inst = 1000f / max(1L, now - lastFrameAt)
            fpsEma = if (fpsEma == 0f) inst else fpsEma * 0.9f + inst * 0.1f
        }
        lastFrameAt = now

        perfTick(tMs, SystemClock.elapsedRealtimeNanos() - aStart)
        val snap = OverlayView.Snapshot(w, h, balls, tracker.lastBall, tracker.trail.toList(), tracker.phase, roi, if (r != null) peopleShown else emptyList())
        val fps = fpsEma
        runOnUiThread {
            overlay.update(snap)
            latestFps = fps
            if (r != null && fps > 0f) { fpsSum += fps; fpsCount++ }
            if (epoch != rimEpoch) return@runOnUiThread // the player changed the rim since: this frame is stale
            if (call != null) addShot(call, Method.AUTO, spot)
            if (rNow != null) showRim(rNow, change?.kind)
        }
    }

    /**
     * Data collection for improving the tracker (analysis thread). Never changes a call:
     * - a "possible shot": the tracker started on a ball at the rim and gave up without a call. It gets a picture
     *   sheet and a rim close-up in the review record, so shots the app misses can be found and judged later.
     * - net movement after each call / possible shot, measured in shadow mode (net.jsonl).
     */
    private fun collectData(tMs: Long, frame: Bitmap, r: Box?, balls: List<Detection>, phaseNow: Phase, called: Boolean, logged: Result?) {
        val rec = recorder ?: return
        runCatching {
            val nb = tracker.lastBall
            val atRim = r != null && nb != null && abs(nb.cx - r.cx) < 1.2f * r.w && nb.cy > r.y - 1.5f * r.w && nb.cy < r.bottom + r.w
            if (logged != null && rec.lastCallId > 0) netShadow.mark(rec.lastCallId, "call", tMs, logged.name)
            if (called) lowArcs.call(tMs)
            // Low arcs near the rim with no call: maybe short shots the tracker never armed on (review only).
            for (a in lowArcs.update(tMs, r, balls)) {
                val id = rec.possibleShot(a.t, frame, shotTypeKey,
                    String.format(java.util.Locale.US, "low arc, top %.2f rim widths below the rim top, %d points", a.y, a.points), "lowarc")
                netShadow.mark(id, "lowarc", a.t)
            }
            attempts.update(tMs, phaseNow, called, atRim)?.let { u ->
                if (u.nearRim) {
                    val id = rec.possibleShot(u.t, frame, shotTypeKey, "tracker gave up without a call")
                    netShadow.mark(id, "nocall", u.t)
                } else rec.note("armed_nocall", "ball never at the rim")
            }
        }.onFailure { Log.w(TAG, "possible shot", it) }
        val n0 = SystemClock.elapsedRealtimeNanos()
        runCatching {
            val quietNow = r != null && phaseNow == Phase.IDLE && tMs - attempts.lastCallT > 1500 &&
                balls.none { abs(it.cx - r.cx) < 3f * r.w && abs(it.cy - r.cy) < 3f * r.w }
            val nearRim = phaseNow != Phase.IDLE || tMs - lastNearRimAt < 800
            if (netShadow.wants(tMs, quietNow, nearRim)) {
                netShadow.frame(tMs, frame.width, frame.height, r, quietNow, nearRim, frame::getPixels).forEach { rec.net(it) }
            }
        }.onFailure { Log.w(TAG, "net shadow", it) }
        pfNetNs += SystemClock.elapsedRealtimeNanos() - n0
    }

    /** Performance log: every ~10 s of camera time, how fast frames are being handled, battery, heat and memory. */
    private fun perfTick(tMs: Long, analysisNs: Long) {
        pfProcessed++
        pfAnalysisNs += analysisNs
        pfAnalysisHist[(analysisNs / 1_000_000L).toInt().coerceIn(0, 500)]++
        if (pfLastT >= 0) pfMaxGap = max(pfMaxGap, tMs - pfLastT)
        pfLastT = tMs
        if (pfStart < 0) pfStart = tMs
        val span = tMs - pfStart
        if (span < 10_000) return
        val rec = recorder
        val cs = curSamples.getAndSet(0); val csum = curSumMa.getAndSet(0)
        val ticks = tickSamples.getAndSet(0); val dims = dimSamples.getAndSet(0)
        val currentMa = if (cs > 0) csum / cs else -1L
        val dimPct = if (ticks > 0) dims * 100 / ticks else -1
        val cpuNow = android.os.Process.getElapsedCpuTime()   // this app's CPU time, all threads, ms
        val cpuMs = if (pfCpuMs >= 0) cpuNow - pfCpuMs else -1L
        pfCpuMs = cpuNow
        if (rec != null) runCatching {
            fun p95(h: IntArray, n: Int): Int { var c = 0; for (i in h.indices) { c += h[i]; if (c * 100 >= 95 * n) return i }; return 500 }
            val n = max(1, pfProcessed)
            val rt = Runtime.getRuntime()
            val line = String.format(java.util.Locale.US,
                "{\"t\":%d,\"sec\":%.1f,\"callbacks\":%d,\"skipped\":%d,\"processed\":%d,\"fps\":%.1f," +
                    "\"detectMs\":%.1f,\"detectP95\":%d,\"analysisMs\":%.1f,\"analysisP95\":%d,\"recordMs\":%.2f,\"netMs\":%.3f," +
                    "\"maxGapMs\":%d,\"battery\":%d,\"charging\":%b,\"batteryC\":%.1f,\"thermal\":%d,\"hot\":%b,\"critical\":%b," +
                    "\"heapMB\":%.1f,\"nativeMB\":%.1f,\"backend\":\"%s\",\"currentMa\":%d,\"voltageMv\":%d,\"chargeUah\":%d," +
                    "\"powerMw\":%d,\"cpuMs\":%d,\"cpuPct\":%.1f,\"dimmedPct\":%d}",
                tMs, span / 1000f, pfCallbacks, pfSkipped, pfProcessed, pfProcessed * 1000f / span,
                pfDetectNs / n / 1e6, p95(pfDetectHist, n), pfAnalysisNs / n / 1e6, p95(pfAnalysisHist, n),
                pfRecordNs / n / 1e6, pfNetNs / n / 1e6, pfMaxGap, batteryPct, charging, batteryTempC, thermalStatus, hot, critical,
                (rt.totalMemory() - rt.freeMemory()) / 1e6, Debug.getNativeHeapAllocatedSize() / 1e6, backend,
                currentMa, voltageMv, chargeUah, if (currentMa >= 0 && voltageMv > 0) (currentMa * voltageMv / 1000L).toInt() else -1,
                cpuMs, if (cpuMs >= 0) cpuMs * 100f / span else -1f, dimPct)
            rec.perf(line)
        }
        pfStart = tMs; pfCallbacks = 0; pfSkipped = 0; pfProcessed = 0
        pfDetectNs = 0; pfAnalysisNs = 0; pfRecordNs = 0; pfNetNs = 0; pfMaxGap = 0
        pfDetectHist.fill(0); pfAnalysisHist.fill(0)
    }

    /** "Wrong call": flip the last shot, from the button, a Bluetooth remote or the volume buttons. */
    private fun wrongCall(fromRemote: Boolean = false) {
        val shot = session.flipLast()
        if (shot == null) {
            if (fromRemote) Toast.makeText(this, "No shot to change yet", Toast.LENGTH_SHORT).show()
            return
        }
        // Confirm the change the same way a shot sounds: swish (and the count) for a make, buzzer for a miss.
        overlay.flash(shot.result)
        playShotSound(shot.result)
        if (announcerOn && shot.result == Result.MAKE) {
            announcer?.make(session.makes, session.currentStreak, shot.type == ShotType.THREE)
        } else {
            announcer?.quiet()
        }
        if (shot.method == Method.AUTO) onAnalysis { recorder?.wrongCall() }
        refresh()
    }

    /**
     * Bluetooth camera remotes send a volume, camera, Enter or play key: any of them is Wrong call, so
     * nobody has to walk back to the phone. The phone's own volume buttons still change the volume.
     */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // Caught here, before the on-screen buttons: otherwise Enter or Space would press whichever has focus.
        if (event.keyCode !in REMOTE_KEYS) return super.dispatchKeyEvent(event)
        // The phone's own volume buttons keep changing the volume. Only a volume press from a Bluetooth
        // remote (many send volume up) means Wrong call.
        if (event.keyCode in VOLUME_KEYS && !fromExternalDevice(event)) return super.dispatchKeyEvent(event)
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            val now = SystemClock.uptimeMillis()
            // Some remotes send two keys per press (e.g. volume up and Enter): count it once.
            if (now - lastRemoteAt > 700) {
                lastRemoteAt = now
                wrongCall(fromRemote = true)
            }
        }
        return true
    }

    /** True when the key came from a separate device (a Bluetooth remote), not the phone's own buttons. */
    private fun fromExternalDevice(event: KeyEvent): Boolean {
        if (Build.VERSION.SDK_INT < 29) return false // can't tell on older Android: leave volume alone
        return runCatching { event.device?.isExternal == true }.getOrDefault(false)
    }

    /** Any touch brightens a dimmed screen (that first tap does nothing else) and restarts the dim timer. */
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            val wasDim = dimmed
            if (wasDim) setDim(false)
            scheduleDim()
            if (wasDim) return true
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun scheduleDim() {
        ui.removeCallbacks(dimNow)
        ui.postDelayed(dimNow, DIM_AFTER_MS)
    }

    private fun setDim(on: Boolean) {
        if (dimmed == on) return
        dimmed = on
        runCatching {
            window.attributes = window.attributes.apply {
                screenBrightness = if (on) DIM_LEVEL else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            }
        }
        if (on && !dimToldOnce) {
            dimToldOnce = true
            Toast.makeText(this, "Screen dimmed to keep the phone cool. Tap to brighten.", Toast.LENGTH_LONG).show()
        }
    }

    /**
     * Set the camera's exposure from the rim and net instead of the whole picture. With a bright sky
     * behind the hoop the whole-picture exposure leaves the rim, net and ball dark.
     */
    private fun meterOnRim(box: Box) {
        if (!rimExposure) return
        val cam = boundCamera ?: return
        val use = analysisUse ?: return
        val bw = bufW
        val bh = bufH
        if (bw <= 0 || bh <= 0) return
        val m = meteredRim
        if (m != null && kotlin.math.abs(m.cx - box.cx) < 0.3f * box.w && kotlin.math.abs(m.cy - box.cy) < 0.3f * box.w &&
            kotlin.math.abs(m.w - box.w) < 0.2f * box.w) return // same spot: leave it
        meteredRim = box
        // Centre of the rim and net, in the upright frame -> the camera buffer (before rotation).
        val x = box.cx
        val y = box.y + 0.7f * box.w
        val (bx, by) = when (bufRotation) {
            90 -> y to (bh - x)
            180 -> (bw - x) to (bh - y)
            270 -> (bw - y) to x
            else -> x to y
        }
        val size = (3f * box.w / maxOf(bw, bh)).coerceIn(0.06f, 0.3f)
        runCatching {
            val point = SurfaceOrientedMeteringPointFactory(bw.toFloat(), bh.toFloat(), use).createPoint(bx, by, size)
            val action = FocusMeteringAction.Builder(point, FocusMeteringAction.FLAG_AE).disableAutoCancel().build()
            cam.cameraControl.startFocusAndMetering(action)
        }.onFailure { Log.w(TAG, "rim exposure", it) }
    }

    /** UI thread: put the box where the rim keeper has it. */
    private fun showRim(box: Box, kind: RimKeeper.Kind?) {
        if (overlay.isEditing) return // the player is moving it: theirs wins when they let go
        meterOnRim(box)
        if (overlay.rim == box && !overlay.settingRim) return
        val first = overlay.rim == null || overlay.settingRim
        rim = box
        overlay.rim = box
        overlay.settingRim = false
        if (first) {
            playIntro()
            scheduleDim()
            hint.visibility = View.GONE
            Toast.makeText(this, "Found the rim. It follows the hoop if you move the phone.", Toast.LENGTH_LONG).show()
        } else if (kind == RimKeeper.Kind.MOVED || kind == RimKeeper.Kind.BUMPED) {
            Toast.makeText(this, "Found the rim again", Toast.LENGTH_SHORT).show()
        }
    }

    // ---------------- Session ----------------

    /** "We talkin' bout practice" once, when tracking first gets going. */
    private fun heightKey() = "height_" + (playerName?.trim()?.lowercase() ?: "")

    /** Typical height for Swish Quest's grade bands (3rd-4th ... 9th-12th); adults 1.75 m. */
    private fun gradeHeight(grade: String?): Float = when {
        grade == null -> 1.75f
        grade.startsWith("3") -> 1.33f
        grade.startsWith("5") -> 1.46f
        grade.startsWith("7") -> 1.60f
        grade.startsWith("9") -> 1.72f
        else -> 1.75f
    }

    /** Analysis thread: same camera spot as an earlier session (rim in the same place in the picture)? Reuse its court direction. */
    private fun matchSetup(r: Box, w: Int, h: Int) {
        val list = courtSetups
        var best: org.json.JSONObject? = null
        var bestD = Float.MAX_VALUE
        for (i in 0 until list.length()) {
            val o = list.optJSONObject(i) ?: continue
            val dx = r.cx / w - o.optDouble("x").toFloat()
            val dy = r.cy / h - o.optDouble("y").toFloat()
            val dw = (r.w / w) / o.optDouble("w").toFloat()
            if (kotlin.math.abs(dx) > 0.05f || kotlin.math.abs(dy) > 0.06f || dw !in 0.85f..1.18f) continue
            val dist = dx * dx + dy * dy
            if (dist < bestD) { bestD = dist; best = o }
        }
        val o = best ?: return
        spotFinder.useCourtDirection(o.optDouble("ux").toFloat(), o.optDouble("uz").toFloat())
        recorder?.note("court_direction", "remembered")
        replaceShots()
        ui.post {
            ftSpotSet = true
            Toast.makeText(this, "Same camera spot as before: shot chart ready (no FT spot needed)", Toast.LENGTH_LONG).show()
            refresh()
        }
    }

    /** Remember this player's height and this camera spot's court direction (UI thread). */
    private fun rememberSetup(r: Box, height: Float, dir: Pair<Float, Float>?) {
        val sp = getSharedPreferences("swishvision", MODE_PRIVATE)
        val e = sp.edit()
        if (playerName != null && height in 1.0f..2.3f) e.putFloat(heightKey(), height)
        val fw = frameW; val fh = frameH
        if (dir != null && fw > 0 && fh > 0) {
            val o = org.json.JSONObject().put("x", (r.cx / fw).toDouble()).put("y", (r.cy / fh).toDouble())
                .put("w", (r.w / fw).toDouble()).put("ux", dir.first.toDouble()).put("uz", dir.second.toDouble())
                .put("t", System.currentTimeMillis())
            val old = courtSetups
            val keep = org.json.JSONArray()
            for (i in 0 until old.length()) {
                val p = old.optJSONObject(i) ?: continue
                val same = kotlin.math.abs(p.optDouble("x") - o.optDouble("x")) < 0.03 && kotlin.math.abs(p.optDouble("y") - o.optDouble("y")) < 0.04
                if (!same) keep.put(p)
            }
            keep.put(o)
            while (keep.length() > 12) keep.remove(0)
            courtSetups = keep
            e.putString("courtSetups", keep.toString())
        }
        e.apply()
    }

    /** Analysis thread: the court direction or scale just became known; put this session's earlier shots on the chart. */
    private fun replaceShots() {
        ui.post {
            val shots = session.shots.toList()
            // Shots from before the phone moved to a new spot were seen from a different angle: leave them be.
            val spots = shots.mapIndexed { i, it -> if (it.retyped || i < firstShotHere) null else it.spot }
            onAnalysis {
                val courts = spots.map { s -> s?.let { spotFinder.courtOf(it) } }
                ui.post {
                    shots.forEachIndexed { i, shot -> courts[i]?.let { (x, y) -> shot.courtX = x; shot.courtY = y } }
                    refresh()
                }
            }
        }
    }

    /** The player is on the free-throw line now: measure where they stand. */
    private fun measureFtSpot(ftBtn: Button) {
        ftBtn.text = "Measuring…"
        onAnalysis {
            val r = rim
            val ok = r != null && spotFinder.setFreeThrowSpot(lastFrameT, r)
            if (ok) recorder?.note("ft_spot", "%.2f".format(java.util.Locale.US, spotFinder.scale))
            if (ok && r != null) {
                val height = spotFinder.learnedHeight()
                val dir = spotFinder.courtDirection()
                ui.post { rememberSetup(r, height, dir) }
                replaceShots()
            }
            ui.post {
                ftBtn.isEnabled = true
                if (ok) ftSpotSet = true
                Toast.makeText(this,
                    when {
                        ok -> "Free-throw spot set"
                        r == null -> "Find the rim first"
                        else -> "Couldn't see you. Stand on the free-throw line with your whole body (feet too) in view, then tap again."
                    }, Toast.LENGTH_LONG).show()
                refresh()
            }
        }
    }

    private fun playIntro() {
        if (introPlayed || session.shots.isNotEmpty()) return
        introPlayed = true
        if (announcerOn) announcer?.intro()
    }

    private fun addShot(result: Result, method: Method, spot: SpotFinder.Spot? = null) {
        val now = System.currentTimeMillis()
        if (session.shots.isEmpty() && session.phantoms == 0) session = Session(now) // clock starts at the first shot
        // Auto spot: where the camera saw the shooter. If it couldn't see them (or the player added the shot),
        // assume the same spot as the last shot.
        val type = if (autoSpots) spot?.type ?: session.shots.lastOrNull()?.type ?: shotType else shotType
        lastSpotText = if (!autoSpots) "" else if (spot != null) "📍 ${spot.type.label} ${spot.feet.toInt()} ft" else "📍 ${type.label} (same spot)"
        val shot = session.add(now, result, type, method)
        shot.spot = spot
        if (spot?.courtX != null && spot.courtY != null && !(autoSpots && spot.type != type)) {
            shot.courtX = spot.courtX; shot.courtY = spot.courtY
        }
        if (method == Method.MANUAL) {
            val key = type.key
            onAnalysis { recorder?.manualShot(result == Result.MAKE, key) } // the camera missed this one
        }
        overlay.flash(result)
        playShotSound(result)
        when {
            !announcerOn -> announcer?.quiet()
            result == Result.MAKE -> announcer?.make(session.makes, session.currentStreak, type == ShotType.THREE)
            else -> announcer?.miss(session.missesInRow)
        }
        refresh()
    }

    /** The swish for a make, the buzzer for a miss (unless sounds are switched off). */
    private fun playShotSound(result: Result) {
        if (soundOn) sounds?.play(if (result == Result.MAKE) swishId else buzzerId, 1f, 1f, 1, 0, 1f)
    }

    private fun refresh() {
        val s = session
        makesTv.text = s.makes.toString()
        missesTv.text = (s.attempts - s.makes).toString()
        pctTv.text = if (s.attempts == 0) "–" else "${s.pct}"
        val secs = if (s.shots.isEmpty()) 0L else (System.currentTimeMillis() - s.startedAt) / 1000
        val last10 = s.last10Pct?.let { "$it%" } ?: "–"
        subline.text = "Streak ${s.currentStreak} · Best ${s.bestStreak} · Last 10 $last10 · ${secs / 60}:${"%02d".format(secs % 60)}" +
            if (lastSpotText.isNotEmpty() && s.shots.isNotEmpty()) " · $lastSpotText" else ""
        val lines = s.byType()
        findViewById<TextView>(R.id.autoSpots).alpha = if (autoSpots) 1f else 0.35f
        val ftBtn = findViewById<Button>(R.id.setFtSpot)
        // Shown while auto spots is on and the free-throw spot isn't set yet (or until the first shots).
        ftBtn.visibility = if (autoSpots && (!ftSpotSet || s.shots.isEmpty())) View.VISIBLE else View.GONE
        if (ftBtn.isEnabled) ftBtn.text = if (ftSpotSet) "📍 FT SPOT ✓" else "📍 SET FT SPOT"
        // In auto mode the lit chip is where the last shot came from (tap another to fix it).
        val litType = if (autoSpots) s.shots.lastOrNull()?.type else shotType
        chips.forEach { (type, btn) ->
            val l = lines.getValue(type)
            btn.text = if (l.attempted == 0) type.label else "${type.label} ${l.made}/${l.attempted}"
            val on = type == litType
            btn.setBackgroundResource(if (on) R.drawable.chip_on else R.drawable.btn_ghost)
            btn.setTextColor(ContextCompat.getColor(this, if (on) R.color.amber else R.color.net))
        }
    }

    private val ticker = object : Runnable {
        override fun run() {
            refresh()
            val err = detectorError
            val hot = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val pm = ContextCompat.getSystemService(this@TrackerActivity, PowerManager::class.java)
                val st = pm?.currentThermalStatus ?: 0
                this@TrackerActivity.hot = st >= PowerManager.THERMAL_STATUS_SEVERE
                this@TrackerActivity.critical = st >= PowerManager.THERMAL_STATUS_CRITICAL
                thermalStatus = st
                st >= PowerManager.THERMAL_STATUS_SEVERE
            } else false
            val nowMs = SystemClock.elapsedRealtime()
            runCatching {
                val bm = getSystemService(BatteryManager::class.java)
                val ua = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW) ?: Int.MIN_VALUE
                if (ua != Int.MIN_VALUE && ua != 0) {
                    // Phones differ: most report microamps, a few milliamps. With the camera running the draw is far
                    // above 10 mA, so a reading under 10,000 is taken as milliamps already.
                    val ma = if (abs(ua) < 10_000) abs(ua).toLong() else abs(ua) / 1000L
                    curSumMa.addAndGet(ma); curSamples.incrementAndGet()
                }
                tickSamples.incrementAndGet()
                if (dimmed) dimSamples.incrementAndGet()
            }
            if (nowMs - batteryReadAt > 10_000) {
                batteryReadAt = nowMs
                runCatching {
                    val b = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                    if (b != null) {
                        val level = b.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                        val scale = b.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
                        batteryPct = if (level >= 0 && scale > 0) level * 100 / scale else -1
                        batteryTempC = b.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE).let { if (it == Int.MIN_VALUE) Float.NaN else it / 10f }
                        charging = b.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
                        voltageMv = b.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1)
                    }
                    val bm = getSystemService(BatteryManager::class.java)
                    val c = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER) ?: Int.MIN_VALUE
                    chargeUah = if (c == Int.MIN_VALUE || c <= 0) -1L else c.toLong()
                }
            }
            analysisExecutor.execute { ballRate = ballFrames; ballFrames = 0 }
            status.text = when {
                err != null -> "Model error"
                detector == null -> "Loading…"
                else -> "$backend · ${latestFps.toInt()}/s · ball ${ballRate}/s" + if (hot) " · HOT" else ""
            }
            status.setTextColor(ContextCompat.getColor(this@TrackerActivity, if (hot || err != null) R.color.miss else R.color.muted))
            setupCheck()
            ui.postDelayed(this, 1000)
        }
    }

    /** Before the first shot: warn about framing that makes calls unreliable. */
    private fun setupCheck() {
        val r = rim
        if (r == null) { showingAdvice = false; return } // the hoop-finding / draw-the-box hint owns the banner
        val fw = frameW
        val fh = frameH
        val advice = if (fw == 0 || session.shots.isNotEmpty()) null else setupAdvice(r, fw, fh)
        if (advice != null) {
            hint.text = advice
            hint.visibility = View.VISIBLE
            showingAdvice = true
        } else if (showingAdvice) {
            hint.visibility = View.GONE
            showingAdvice = false
        }
    }

    private fun setupAdvice(r: Box, fw: Int, fh: Int): String? {
        val u = r.w
        return when {
            u < fw * 0.03f -> "Setup: the rim looks small. Move the phone closer to the hoop."
            u > fw * 0.20f -> "Setup: the rim looks too big. Move the phone back so there's room around it."
            r.y < 2.5f * u -> "Setup: not enough room above the rim. Tilt the phone down a bit or move it back, so the ball is visible as it comes down."
            r.bottom > fh - 1.5f * u -> "Setup: the net is near the bottom edge. Tilt the phone up a little so the whole net is in view."
            r.x < 1.5f * u || r.right > fw - 1.5f * u -> "Setup: the rim is near the side edge. Turn the phone so the rim is more centered."
            else -> null
        }
    }

    private fun endSession() {
        val s = session
        val now = System.currentTimeMillis()
        if (s.shots.isEmpty()) {
            Toast.makeText(this, "No shots yet", Toast.LENGTH_SHORT).show()
            return
        }
        s.endedAt = now
        val avgFps = if (fpsCount > 0) fpsSum / fpsCount else 0f
        val json = s.toJson(now, avgFps, detector?.modelName ?: BallDetector.MODEL_NAME)
        val types = s.byType().filterValues { it.attempted > 0 }
            .entries.joinToString("   ") { (t, l) -> "${t.label} ${l.made}/${l.attempted}" }
        val cam = s.cameraAccuracy?.let {
            "Camera: ${s.cameraRight} right, ${s.cameraWrong} wrong ($it%)\n" +
                "  ${s.cameraFlipped} flipped · ${s.cameraMissed} it didn't see · ${s.phantoms} it made up"
        } ?: "Camera: no auto calls"
        val msg = buildString {
            append("${s.makes} of ${s.attempts}  (${s.pct}%)\n")
            append("$types\n")
            append("Best streak ${s.bestStreak} · ${s.minutes(now)} min\n\n")
            append("$cam\n")
            append("Speed: ${avgFps.toInt()} checks/sec on $backend")
        }
        AlertDialog.Builder(this)
            .setTitle("Session")
            .setView(sessionView(msg, s))
            .setPositiveButton("Save to Swish Quest") { _, _ ->
                // Keep shot charts only after the player explicitly saves the session.
                runCatching {
                    val dir = File(requireNotNull(getExternalFilesDir(null)), "sessions").apply { mkdirs() }
                    File(dir, "session-${s.startedAt}.json").writeText(json)
                }.onFailure {
                    Toast.makeText(this, "Could not save the local shot chart", Toast.LENGTH_LONG).show()
                }
                if (!resources.getBoolean(R.bool.store_build)) saveReview(json)
                setResult(RESULT_OK, Intent().putExtra(EXTRA_RESULT, json))
                finish()
            }
            .setNegativeButton("Keep going") { _, _ -> s.endedAt = null }
            .setNeutralButton("Discard") { _, _ -> confirmDiscard(s) }
            .show()
    }

    /** The session summary next to its shot chart (landscape: side by side). */
    private fun sessionView(msg: String, s: Session): View {
        val pad = (16 * resources.displayMetrics.density).toInt()
        val row = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            setPadding(pad, pad / 2, pad, 0)
        }
        val chartBox = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.VERTICAL }
        chartBox.addView(ShotChartView(this).apply { setShots(s.shots) })
        chartBox.addView(TextView(this).apply {
            textSize = 11f
            text = chartNote(s)
        })
        row.addView(chartBox, android.widget.LinearLayout.LayoutParams(0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1.1f))
        row.addView(TextView(this).apply {
            text = msg
            textSize = 14f
            setPadding(pad, 0, 0, 0)
        }, android.widget.LinearLayout.LayoutParams(0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        return android.widget.ScrollView(this).apply { addView(row) }
    }

    private fun chartNote(s: Session): String {
        val onChart = com.houseofswish.swishvision.core.ShotChart.charted(s.shots).size
        val fts = s.byType().getValue(ShotType.FT)
        val ft = if (fts.attempted > 0) "Free throws ${fts.made}/${fts.attempted} (not on the chart). " else ""
        return when {
            !ftSpotSet && onChart == 0 -> "${ft}New camera spot: set the FT spot once (any time) and the chart fills in. The app remembers this spot after that."
            onChart < s.attempts - fts.attempted -> "$ft${s.attempts - fts.attempted - onChart} shots aren't on the chart (camera couldn't see where the shooter stood)."
            else -> ft
        }
    }

    /** Tap the score during a session: the shot chart so far. */
    private fun showChart() {
        val s = session
        AlertDialog.Builder(this)
            .setTitle("Shot chart · ${s.makes}/${s.attempts}")
            .setView(android.widget.ScrollView(this).apply {
                val pad = (16 * resources.displayMetrics.density).toInt()
                addView(android.widget.LinearLayout(this@TrackerActivity).apply {
                    orientation = android.widget.LinearLayout.VERTICAL
                    setPadding(pad, pad / 2, pad, 0)
                    addView(ShotChartView(this@TrackerActivity).apply { setShots(s.shots) })
                    addView(TextView(this@TrackerActivity).apply { textSize = 11f; text = chartNote(s) })
                })
            })
            .setPositiveButton("Close", null)
            .show()
    }

    private fun confirmDiscard(s: Session) {
        AlertDialog.Builder(this)
            .setTitle("Discard this session?")
            .setMessage("${s.makes} of ${s.attempts} won't be saved to Swish Quest.")
            .setPositiveButton("Discard") { _, _ ->
                if (!resources.getBoolean(R.bool.store_build)) saveReview(s.toJson(System.currentTimeMillis(), 0f, detector?.modelName ?: BallDetector.MODEL_NAME))
                setResult(RESULT_CANCELED)
                finish()
            }
            .setNegativeButton("Keep it") { _, _ -> s.endedAt = null }
            .show()
    }

    private fun onAnalysis(block: () -> Unit) {
        runCatching { analysisExecutor.execute(block) }
    }

    /** Bundle the review record into Downloads/SwishVision (runs after this screen closes). */
    private fun saveReview(summaryJson: String) {
        val app = applicationContext
        onAnalysis {
            val rec = recorder
            recorder = null
            val name = rec?.finish(app, summaryJson)
            if (name != null) {
                val msg = if (rec?.trainSaved == true) "Saved 2 files to Downloads/SwishVision: review + training pictures"
                else "Review file saved to Downloads/SwishVision"
                Handler(Looper.getMainLooper()).post { Toast.makeText(app, msg, Toast.LENGTH_LONG).show() }
            }
        }
    }

    companion object {
        private const val TAG = "SwishVision"
        const val EXTRA_SHOT_TYPE = "shotType"
        const val EXTRA_PLAYER = "playerName"
        const val EXTRA_GRADE = "playerGrade"
        const val EXTRA_RESULT = "sessionJson"

        /** Keys a Bluetooth camera remote can send: all mean Wrong call (volume only from the remote, not the phone). */
        private val REMOTE_KEYS = setOf(
            KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_CAMERA,
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK, KeyEvent.KEYCODE_SPACE,
        )
        private val VOLUME_KEYS = setOf(KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN)
        private const val DIM_AFTER_MS = 45_000L // no touches for this long while tracking: dim the screen
        private const val DIM_LEVEL = 0.03f
    }
}
